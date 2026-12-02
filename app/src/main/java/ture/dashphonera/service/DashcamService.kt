package ture.dashphonera.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.car.app.connection.CarConnection
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import kotlinx.coroutines.launch
import ture.dashphonera.DashState
import ture.dashphonera.DashState.Mode
import ture.dashphonera.DashphoneraApp
import ture.dashphonera.Settings
import ture.dashphonera.record.ClipSaver
import ture.dashphonera.record.Cam
import ture.dashphonera.record.DashRecorder
import ture.dashphonera.record.Storage
import ture.dashphonera.record.SpeedLog
import java.util.concurrent.TimeUnit

/**
 * Keeps the dash cam recording with the screen off (foreground service: camera + microphone + location, with an
 * ongoing notification the whole time).
 *
 * - ACTION_START: record now. Always started from something the user tapped: the phone app (or its notification)
 *   or Dashphonera's car screen. Android doesn't allow starting the camera from the background, and we don't try.
 * - Stops by itself once Android Auto has been gone for the auto-stop time and the car hasn't moved quickly.
 */
class DashcamService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private var recorder: DashRecorder? = null
    private var policy: AutoStopPolicy? = null
    private var carConnection: CarConnection? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotifText = ""
    private var inForeground = false

    private val carObserver = Observer<Int> { type ->
        val connected = type == CarConnection.CONNECTION_TYPE_PROJECTION
        DashState.carConnected.value = connected
        policy?.onConnection(connected, now())
        DashState.autoStopArmed.value = policy?.armed == true
        updateNotification()
    }

    private val locationListener = LocationListener { loc: Location ->
        if (loc.hasSpeed()) {
            DashState.speedKmh.value = loc.speed * 3.6f
            policy?.onSpeed(loc.speed, now())
            // kept next to the video for the speed graph and speedometer of saved clips
            if (recorder != null) SpeedLog.add(applicationContext, now(), loc.speed, loc.latitude, loc.longitude)
        }
    }

    private var ticks = 0L

    private val tick = object : Runnable {
        override fun run() {
            when (DashState.mode.value) {
                Mode.RECORDING -> {
                    // every ~5 min: drop speed samples older than the buffer
                    if (++ticks % 150 == 0L) SpeedLog.prune(applicationContext, TimeUnit.MINUTES.toMillis(settings.bufferMinutes + 5L))
                    val p = policy
                    DashState.autoStopInMs.value = if (DashState.manualSince.value != null) null else p?.remainingMs(now())
                    if (p != null && DashState.manualSince.value == null && p.shouldStop(now())) {
                        Log.i(TAG, "auto stop: Android Auto gone and not moving")
                        shutdown(); return
                    }
                }
                Mode.IDLE -> Unit
            }
            updateNotification()
            main.postDelayed(this, 2000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); return START_NOT_STICKY }
            ACTION_RESTART -> {
                // recording settings changed: start over with them (same drive, same auto-stop state)
                val r = recorder ?: return START_NOT_STICKY
                DashState.recorder = null
                recorder = null
                runCatching { r.stop() }
                if (intent.getBooleanExtra(EXTRA_CLEAR, false) && DashState.manualSince.value == null) {
                    Cam.entries.forEach { cam -> Storage.bufferDir(applicationContext, cam).listFiles()?.forEach { it.delete() } }
                }
                startRecording(restart = true)
                return START_NOT_STICKY
            }
            ACTION_MANUAL_START -> {
                if (!goForeground()) return START_NOT_STICKY
                begin()
                if (DashState.mode.value != Mode.RECORDING) startRecording()
                if (DashState.mode.value == Mode.RECORDING && DashState.manualSince.value == null) {
                    DashState.manualSince.value = now()
                    recorder?.holdBuffer = true
                    DashState.messages.tryEmit("Recording started")
                    updateNotification()
                }
            }
            ACTION_MANUAL_STOP -> {
                stopManual()
                if (!inForeground) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SAVE -> {
                // from a notification button; the save runs in the app's background scope
                ClipSaver.start(applicationContext, intent.getIntExtra(EXTRA_MINUTES, settings.defaultSaveMinutes))
                if (!inForeground) stopSelf()
                return START_NOT_STICKY
            }
            else -> {   // ACTION_START
                if (!goForeground()) return START_NOT_STICKY
                begin()
                if (DashState.mode.value != Mode.RECORDING) startRecording()
            }
        }
        return START_NOT_STICKY
    }

    /** Ends a manual recording and saves it as a clip. The buffer goes back to rolling. */
    private fun stopManual() {
        val since = DashState.manualSince.value ?: return
        DashState.manualSince.value = null
        recorder?.holdBuffer = false
        ClipSaver.startManual(applicationContext, since)
        updateNotification()
    }

    /** startForeground with every type we're allowed. False (and a "tap to start" note) if Android refuses. */
    private fun goForeground(): Boolean {
        if (inForeground) return true
        fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (settings.recordAudio && granted(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        return try {
            ServiceCompat.startForeground(this, Notifications.ID_ONGOING,
                Notifications.ongoing(this, "Dashphonera", "Starting…", false), types)
            inForeground = true
            true
        } catch (e: Exception) {
            // Android only gives the camera to a service started while Dashphonera is in use (e.g. not from the
            // car screen). We still owe Android a startForeground() call after startForegroundService(), or it
            // kills the app: make it a plain short service and end it right away.
            Log.w(TAG, "camera foreground service refused", e)
            runCatching {
                val shortType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE else 0
                ServiceCompat.startForeground(this, Notifications.ID_ONGOING,
                    Notifications.ongoing(this, "Dashphonera", "Couldn't start", false), shortType)
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            Notifications.tapToStart(this, "Android only lets the dash cam start while Dashphonera is open.")
            DashState.messages.tryEmit("Couldn't start here. Start it on the phone.")
            stopSelf()
            false
        }
    }

    /** Things that run for as long as the service is up (waiting or recording). */
    private fun begin() {
        if (carConnection != null) return
        carConnection = CarConnection(this).also { it.type.observeForever(carObserver) }
        startLocation()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Dashphonera:recording").apply { acquire(TimeUnit.HOURS.toMillis(12)) }
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun startRecording(restart: Boolean = false) {
        if (recorder != null) return
        val r = DashRecorder(applicationContext, settings)
        r.holdBuffer = DashState.manualSince.value != null   // a restart in the middle of a manual recording
        val started = try {
            r.start(
                onProblem = { problem -> main.post { DashState.notice.value = problem } },
                onHeat = { heat -> main.post { DashState.heatNotice.value = heat; updateNotification() } },
            )
        } catch (e: Exception) {
            Log.e(TAG, "start failed", e)
            DashState.messages.tryEmit("Couldn't start recording: ${e.message}")
            Notifications.alert(this, "Dash cam couldn't start", e.message ?: "Camera error", withSave = false)
            shutdown(); return
        }
        recorder = r
        DashState.recorder = r
        SpeedLog.prune(applicationContext, TimeUnit.MINUTES.toMillis(settings.bufferMinutes + 5L))
        DashState.activeCams.value = started.cams
        DashState.camAspects.value = started.aspects
        DashState.notice.value = started.notice
        DashState.mode.value = Mode.RECORDING
        if (restart) {
            DashState.messages.tryEmit("New recording settings applied")
            updateNotification(); return
        }
        DashState.recordingSince.value = System.currentTimeMillis()
        policy = AutoStopPolicy(
            TimeUnit.MINUTES.toMillis(settings.autoStopMinutes.toLong()),
            settings.fastSpeedKmh / 3.6f,
        ).also { it.onConnection(DashState.carConnected.value, now()) }
        DashState.autoStopArmed.value = policy?.armed == true
        Notifications.clearAlert(this)   // the "start the dash cam?" offer is done
        val what = started.cams.joinToString(" + ") { it.label.lowercase() }
        Notifications.alert(this, "Dash cam buffering", "Recording $what. Press Save to keep what just happened.", withSave = true)
        updateNotification()
    }

    private fun updateNotification() {
        if (!inForeground) return
        val mode = DashState.mode.value
        val (title, text) = when (mode) {
            Mode.RECORDING -> {
                val left = DashState.autoStopInMs.value
                val cams = DashState.activeCams.value.joinToString(" + ") { it.label }
                val stopping = when {
                    left != null -> "Android Auto gone: stops in ${(left + 59_999) / 60_000} min unless you drive on"
                    DashState.autoStopArmed.value -> "Stops by itself after Android Auto disconnects"
                    else -> "Runs until you press Stop"
                }
                if (DashState.manualSince.value != null) "Recording · $cams" to (DashState.heatNotice.value ?: "Stop recording in the app to save it as a clip")
                else "Buffering · $cams" to (DashState.heatNotice.value ?: stopping)
            }
            Mode.IDLE -> "Dashphonera" to "Saving…"
        }
        val key = "$title|$text"
        if (key == lastNotifText) return
        lastNotifText = key
        getSystemService(NotificationManager::class.java)
            .notify(Notifications.ID_ONGOING, Notifications.ongoing(this, title, text, mode == Mode.RECORDING))
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        val ok = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!ok) return
        val lm = getSystemService(LocationManager::class.java)
        runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locationListener, Looper.getMainLooper()) }
    }

    private fun shutdown() {
        main.removeCallbacks(tick)
        val manualSince = DashState.manualSince.value   // a manual recording still running is saved, not thrown away
        DashState.manualSince.value = null
        policy = null
        recorder?.let { r ->
            DashState.recorder = null
            recorder = null
            runCatching { r.stop() }
        }
        if (manualSince != null) ClipSaver.startManual(applicationContext, manualSince)
        carConnection?.type?.removeObserver(carObserver)
        carConnection = null
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(locationListener) }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        DashState.mode.value = Mode.IDLE
        DashState.activeCams.value = emptyList()
        DashState.autoStopInMs.value = null
        DashState.autoStopArmed.value = false
        DashState.heatNotice.value = null
        DashState.speedKmh.value = null
        DashState.notice.value = null
        inForeground = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (DashState.mode.value != Mode.IDLE || recorder != null) shutdown()
        super.onDestroy()
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TAG = "DashcamService"
        const val ACTION_START = "ture.dashphonera.START"
        const val ACTION_STOP = "ture.dashphonera.STOP"
        const val ACTION_SAVE = "ture.dashphonera.SAVE"
        const val ACTION_MANUAL_START = "ture.dashphonera.MANUAL_START"
        const val ACTION_MANUAL_STOP = "ture.dashphonera.MANUAL_STOP"
        const val EXTRA_MINUTES = "minutes"
        const val ACTION_RESTART = "ture.dashphonera.RESTART"
        const val EXTRA_CLEAR = "clear_buffer"

        /** Restarts a running recording with the current settings; [clearBuffer] empties the buffer first. */
        fun restart(c: Context, clearBuffer: Boolean) {
            if (DashState.mode.value != Mode.RECORDING) return
            c.startService(Intent(c, DashcamService::class.java).setAction(ACTION_RESTART).putExtra(EXTRA_CLEAR, clearBuffer))
        }

        fun send(c: Context, action: String) {
            val i = Intent(c, DashcamService::class.java).setAction(action)
            when (action) {
                ACTION_STOP, ACTION_MANUAL_STOP -> c.startService(i)
                ACTION_START, ACTION_MANUAL_START -> {
                    if (ContextCompat.checkSelfPermission(c, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        DashState.messages.tryEmit("Camera permission is missing")
                        Notifications.tapToStart(c, "Camera permission is missing. Open Dashphonera to grant it.")
                        return
                    }
                    ContextCompat.startForegroundService(c, i)
                }
                else -> c.startService(i)
            }
        }
    }
}
