package ture.dashphonera.record

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * A rear lens the road camera can use. Either a zoom setting on the phone's combined rear camera (how Pixels and
 * many others switch to the ultra-wide or telephoto lens), or a separate camera.
 */
data class RearLens(val key: String, val label: String, val cameraId: String, val zoom: Float?, val ratio: Float)

/** Picks the cameras: rear camera films the road, selfie camera films the cabin (when the phone can run both). */
object CameraSelection {
    /** [roadZoom]: zoom ratio to set on the road camera to use the chosen lens (null = leave as is). */
    data class Choice(
        val roadId: String?,
        val cabinId: String?,
        val bothSupported: Boolean,
        val roadZoom: Float? = null,
        val lensNote: String? = null,
    )

    /** 35 mm-equivalent focal length, to compare lenses with different sensors. */
    private fun equivalentFocal(c: CameraCharacteristics): Float? {
        val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val size = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val diag = kotlin.math.sqrt(size.width * size.width + size.height * size.height)
        return if (diag > 0) f * 43.27f / diag else null
    }

    private fun lensLabel(ratio: Float): String {
        val kind = when {
            ratio < 0.9f -> "Ultra-wide"
            ratio > 1.3f -> "Telephoto"
            else -> "Main"
        }
        val x = String.format(java.util.Locale.US, "%.1f", ratio).removeSuffix(".0")
        return "$kind $x×"
    }

    /** The rear lenses this phone lets apps use, widest first. The "main" entry is always there. */
    fun rearLenses(m: CameraManager): List<RearLens> {
        fun facing(id: String) = runCatching { m.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) }.getOrNull()
        val backs = m.cameraIdList.filter { facing(it) == CameraMetadata.LENS_FACING_BACK }
        val main = backs.firstOrNull() ?: return emptyList()
        val mainChars = m.getCameraCharacteristics(main)
        val mainLens = RearLens("main", "Main 1×", main, null, 1f)
        val mainEq = equivalentFocal(mainChars) ?: return listOf(mainLens)
        val lenses = mutableListOf(mainLens)
        // lenses inside the combined camera, reached by zooming
        val zoomRange = mainChars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val physical = runCatching { mainChars.physicalCameraIds }.getOrDefault(emptySet())
        if (zoomRange != null) {
            for (pid in physical) {
                val eq = runCatching { equivalentFocal(m.getCameraCharacteristics(pid)) }.getOrNull() ?: continue
                val ratio = eq / mainEq
                if (abs(ratio - 1f) < 0.15f) continue
                if (ratio < zoomRange.lower - 0.05f || ratio > zoomRange.upper) continue
                val zoom = ratio.coerceIn(zoomRange.lower, zoomRange.upper)
                lenses += RearLens(String.format(java.util.Locale.US, "zoom:%.2f", zoom), lensLabel(zoom), main, zoom, zoom)
            }
        }
        // lenses listed as cameras of their own
        for (id in backs.drop(1)) {
            if (id in physical) continue
            val eq = runCatching { equivalentFocal(m.getCameraCharacteristics(id)) }.getOrNull() ?: continue
            val ratio = eq / mainEq
            if (abs(ratio - 1f) < 0.15f) continue
            lenses += RearLens("id:$id", lensLabel(ratio), id, null, ratio)
        }
        return lenses.distinctBy { String.format(java.util.Locale.US, "%.1f", it.ratio) }.sortedBy { it.ratio }
    }

    fun choose(m: CameraManager, wantCabin: Boolean, lensKey: String = "main"): Choice {
        val lens = runCatching { rearLenses(m) }.getOrDefault(emptyList()).firstOrNull { it.key == lensKey }
        val base = chooseIds(m, wantCabin, lens?.cameraId)
        return when {
            lens == null || lensKey == "main" -> base
            base.roadId == lens.cameraId -> base.copy(roadZoom = lens.zoom)
            else -> base.copy(lensNote = "The ${lens.label} lens can’t run together with the cabin camera on this phone: using the main lens.")
        }
    }

    private fun chooseIds(m: CameraManager, wantCabin: Boolean, preferredRoad: String?): Choice {
        fun facing(id: String) = m.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
        val ids = m.cameraIdList.toList()
        val backs = ids.filter { facing(it) == CameraMetadata.LENS_FACING_BACK }
        val fronts = ids.filter { facing(it) == CameraMetadata.LENS_FACING_FRONT }
        val combos = runCatching { m.concurrentCameraIds }.getOrDefault(emptySet())
        var both: Choice? = null
        for (set in combos) {
            // prefer the chosen lens, else the main cameras (the first listed of each)
            val b = preferredRoad?.takeIf { it in set } ?: backs.firstOrNull { it in set }
            val f = fronts.firstOrNull { it in set }
            if (b != null && f != null) { both = Choice(b, f, true); break }
        }
        val road = preferredRoad?.takeIf { it in backs } ?: backs.firstOrNull() ?: ids.firstOrNull()
        return when {
            !wantCabin -> Choice(road, null, both != null)
            both != null -> both
            else -> Choice(road, null, false)
        }
    }

    /**
     * The 16:9 size closest to [want] that the camera can stream to a SurfaceTexture and [encodable] accepts.
     * Closest, not "at most": phones often lack exact sizes (a Pixel 6 has 2688x1512 but no 2560x1440).
     */
    fun pickSize(chars: CameraCharacteristics, want: Size, encodable: (Int, Int) -> Boolean = { _, _ -> true }): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return want
        val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.filter { encodable(it.width, it.height) } ?: return want
        val wide = sizes.filter { abs(it.width * 9 - it.height * 16) <= it.height }
        return (wide.ifEmpty { sizes }).minByOrNull { abs(it.height - want.height) * 2 + if (it.height > want.height) 1 else 0 }
            ?: want
    }

    /**
     * Size of the camera picture as the GL texture holds it. The camera service already turns frames sent to a
     * SurfaceTexture upright for a phone held in its natural (portrait) orientation, so a landscape sensor stream
     * (1920x1080) arrives as a portrait picture (1080x1920).
     */
    fun uprightSize(chars: CameraCharacteristics, stream: Size): Size {
        val sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        return if (sensor % 180 != 0) Size(stream.height, stream.width) else stream
    }

    /**
     * Clockwise degrees to turn the (already portrait-upright) picture so it is upright with the phone turned
     * [displayDegrees] (Surface.ROTATION_* in degrees) from portrait.
     */
    fun extraRotation(chars: CameraCharacteristics, displayDegrees: Int): Int {
        val front = chars.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
        return if (front) displayDegrees % 360 else (360 - displayDegrees) % 360
    }

    /** The camera service mirrors selfie-camera pictures for SurfaceTextures; from Android 13 we can turn that off. */
    fun texturesMirrored(chars: CameraCharacteristics) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
            chars.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT

    /** Fastest steady frame rate the camera offers (for telling the user when a choice isn't possible). */
    fun maxFps(chars: CameraCharacteristics): Int =
        chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty().maxOfOrNull { it.upper } ?: 30

    /** Converts camera timestamps to the System.nanoTime clock that the audio uses. */
    fun timestampConverter(chars: CameraCharacteristics): (Long) -> Long {
        val realtime = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        val offset = if (realtime) SystemClock.elapsedRealtimeNanos() - System.nanoTime() else 0L
        // Cameras that don't say which clock they use: check on the first frame. A frame can't be from the
        // future or more than a second old, so if it looks like that, line it up with "now" (minus the usual
        // ~30 ms from sensor to app) instead.
        var fix: Long? = null
        return { ts ->
            val t = ts - offset
            val f = fix ?: run {
                val lag = System.nanoTime() - t
                (if (lag in 0..1_000_000_000L) 0L else System.nanoTime() - 30_000_000L - t).also { fix = it }
            }
            t + f
        }
    }
}

/** Which way the phone is turned, from gravity: 0 (portrait), 90 (top left), 180, 270 (top right); null if lying flat. */
object MountDetector {
    fun detectDegrees(context: Context): Int? {
        val sm = context.getSystemService(SensorManager::class.java) ?: return null
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return null
        val thread = HandlerThread("gravity").apply { start() }
        val latch = CountDownLatch(1)
        var reading: FloatArray? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { reading = e.values.clone(); latch.countDown() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
        }
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI, Handler(thread.looper))
        latch.await(600, TimeUnit.MILLISECONDS)
        sm.unregisterListener(listener)
        thread.quitSafely()
        val (x, y, z) = reading ?: return null
        if (abs(z) > maxOf(abs(x), abs(y)) * 1.5f) return null   // flat on a table: can't tell
        return if (abs(x) > abs(y)) { if (x > 0) 90 else 270 } else { if (y > 0) 0 else 180 }
    }
}

/** Keeps one camera streaming into [target]; reopens it if another app takes it away or it errors. */
class CameraSource(
    private val manager: CameraManager,
    private val cameraId: String,
    private val target: Surface,
    fps: Int,
    /** Zoom ratio that selects the lens (e.g. 0.7 = ultra-wide on a Pixel); null = default. */
    private val zoom: Float? = null,
    private val onProblem: (String?) -> Unit,
) {
    private val thread = HandlerThread("cam-$cameraId").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var threadGone = false
    // after close() the camera still reports "closed"; run that inline instead of posting to a finished thread
    private val executor = Executor { r -> if (threadGone) r.run() else handler.post(r) }
    private val chars = manager.getCameraCharacteristics(cameraId)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    @Volatile private var closed = false
    @Volatile private var fps = fps

    fun open() = handler.post { openNow() }

    /** Changes the frame rate without interrupting the session (used to cool the phone down). */
    fun setFps(value: Int) = handler.post {
        if (value == fps) return@post
        fps = value
        val d = device
        val s = session
        if (d != null && s != null) runCatching { s.setRepeatingRequest(buildRequest(d), null, handler) }
    }

    @SuppressLint("MissingPermission")
    private fun openNow() {
        if (closed) return
        try {
            manager.openCamera(cameraId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (closed) { d.close(); return }
                    device = d
                    startSession(d)
                }
                override fun onDisconnected(d: CameraDevice) = lost(d, "camera taken by another app")
                override fun onError(d: CameraDevice, error: Int) = lost(d, "camera error $error")
            })
        } catch (e: Exception) {
            Log.w(TAG, "open $cameraId", e)
            onProblem("can't open camera: ${e.message}")
            retry()
        }
    }

    private fun buildRequest(d: CameraDevice): CaptureRequest =
        d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(target)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val best = ranges.filter { it.lower == it.upper && it.upper <= fps }.maxByOrNull { it.upper }
                ?: ranges.filter { it.upper <= fps }.maxByOrNull { it.upper }
                ?: ranges.minByOrNull { it.upper }
            best?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(it.lower, it.upper)) }
            zoom?.let { set(CaptureRequest.CONTROL_ZOOM_RATIO, it) }
            // A dash cam sits in a fixed mount: stabilization costs a lot of power and heat for little gain.
            // (optical stabilization, which is cheap, stays at the camera's default)
            set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }.build()

    private fun startSession(d: CameraDevice) {
        val cb = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (closed) { s.close(); return }
                session = s
                try {
                    s.setRepeatingRequest(buildRequest(d), null, handler)
                    onProblem(null)
                } catch (e: Exception) {
                    Log.w(TAG, "repeating request", e)
                    lost(d, "camera stopped: ${e.message}")
                }
            }
            override fun onConfigureFailed(s: CameraCaptureSession) = lost(d, "camera setup failed")
        }
        val output = OutputConfiguration(target).apply {
            // record what the camera sees, not a selfie mirror image
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) mirrorMode = OutputConfiguration.MIRROR_MODE_NONE
        }
        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(output), executor, cb))
    }

    private fun lost(d: CameraDevice, why: String) {
        Log.w(TAG, "$cameraId: $why")
        runCatching { session?.close() }
        runCatching { d.close() }
        session = null
        device = null
        if (!closed) {
            onProblem(why)
            retry()
        }
    }

    private fun retry() {
        if (!closed) handler.postDelayed({ openNow() }, 3000)
    }

    fun close() {
        closed = true
        val done = CountDownLatch(1)
        handler.post {
            handler.removeCallbacksAndMessages(null)
            runCatching { session?.close() }
            runCatching { device?.close() }
            session = null
            device = null
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        threadGone = true
        thread.quitSafely()
    }

    companion object { private const val TAG = "CameraSource" }
}
