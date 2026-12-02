package ture.dashphonera

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import ture.dashphonera.record.ClipStore

class DashphoneraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // map tiles from older versions aren't used any more
        Thread { java.io.File(cacheDir, "maptiles").deleteRecursively() }.start()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RECORDING, "Recording", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while the dash cam is recording or waiting for Android Auto" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Dash cam alerts", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Recording started, clip saved (also shown in Android Auto)" }
        )
        ClipStore.refresh(this)
    }

    companion object {
        const val CH_RECORDING = "recording"
        const val CH_ALERTS = "alerts"

        /** Work that must outlive a screen (saving a clip). */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
