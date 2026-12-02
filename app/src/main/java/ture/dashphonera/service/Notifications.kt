package ture.dashphonera.service

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ture.dashphonera.DashphoneraApp
import ture.dashphonera.R
import ture.dashphonera.Settings
import ture.dashphonera.car.DashCarAppService
import ture.dashphonera.ui.MainActivity

object Notifications {
    const val ID_ONGOING = 1
    const val ID_ALERT = 2

    private fun openApp(c: Context, startRecording: Boolean = false) = PendingIntent.getActivity(
        c, if (startRecording) 6 else 0,
        Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_START_RECORDING, startRecording),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(c: Context, action: String, code: Int) = PendingIntent.getService(
        c, code, Intent(c, DashcamService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun saveAction(c: Context, minutes: Int, code: Int) = PendingIntent.getService(
        c, code,
        Intent(c, DashcamService::class.java).setAction(DashcamService.ACTION_SAVE).putExtra(DashcamService.EXTRA_MINUTES, minutes),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun minLabel(m: Int) = "Save $m min"

    /** Opens Dashphonera's screen on the car display. */
    private fun openCarApp(c: Context) = CarPendingIntent.getCarApp(
        c, 3, Intent(Intent.ACTION_VIEW).setComponent(ComponentName(c, DashCarAppService::class.java)), 0,
    )

    /** The quiet, always-there notification of the foreground service. */
    fun ongoing(c: Context, title: String, text: String, recording: Boolean): Notification =
        NotificationCompat.Builder(c, DashphoneraApp.CH_RECORDING)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(c))
            .apply {
                if (recording) {
                    val default = Settings(c).defaultSaveMinutes
                    addAction(R.drawable.ic_save, minLabel(default), saveAction(c, default, 1))
                    val all = Settings(c).bufferMinutes
                    if (default < all) addAction(R.drawable.ic_save, minLabel(all), saveAction(c, all, 7))
                }
                addAction(R.drawable.ic_stop, "Stop", serviceAction(c, DashcamService.ACTION_STOP, 2))
            }
            .build()

    /** A heads-up alert on the phone and on the Android Auto screen (CarAppExtender). */
    fun alert(c: Context, title: String, text: String, withSave: Boolean) {
        val car = CarAppExtender.Builder()
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notif)
            .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
            .setContentIntent(openCarApp(c))
            .apply {
                if (withSave) {
                    val default = Settings(c).defaultSaveMinutes
                    addAction(R.drawable.ic_save, minLabel(default), saveAction(c, default, 4))
                }
            }
            .build()
        post(c, NotificationCompat.Builder(c, DashphoneraApp.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(15_000)
            .setContentIntent(openApp(c))
            .extend(car)
            .build())
    }

    /**
     * The car connected: offer to start. On the phone, tapping opens Dashphonera, which starts recording.
     * In Android Auto, tapping opens Dashphonera's car screen, which starts recording.
     */
    fun carConnected(c: Context) {
        val car = CarAppExtender.Builder()
            .setContentTitle("Start the dash cam?")
            .setContentText("Tap to open Dashphonera and start recording")
            .setSmallIcon(R.drawable.ic_notif)
            .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
            .setContentIntent(openCarApp(c))
            .build()
        post(c, NotificationCompat.Builder(c, DashphoneraApp.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Car connected: start the dash cam?")
            .setContentText("Tap to start recording")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .setContentIntent(openApp(c, startRecording = true))
            .addAction(R.drawable.ic_record, "Start recording", openApp(c, startRecording = true))
            .extend(car)
            .build())
    }

    /** Android didn't allow starting from where the user tapped (e.g. the car screen): one tap on the phone does it. */
    fun tapToStart(c: Context, why: String) {
        post(c, NotificationCompat.Builder(c, DashphoneraApp.CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Tap to start the dash cam")
            .setContentText(why)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp(c, startRecording = true))
            .build())
    }

    fun clearAlert(c: Context) = NotificationManagerCompat.from(c).cancel(ID_ALERT)

    private fun post(c: Context, n: Notification) {
        val nm = NotificationManagerCompat.from(c)
        if (!nm.areNotificationsEnabled()) return
        @Suppress("MissingPermission")   // areNotificationsEnabled() is false without the permission
        runCatching { nm.notify(ID_ALERT, n) }
    }
}
