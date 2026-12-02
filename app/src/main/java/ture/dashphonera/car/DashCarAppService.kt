package ture.dashphonera.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Dashphonera on Android Auto (IoT category, template screens only): recording status, Save, Start/Stop and the
 * list of saved clips. No video is shown on the car screen; clips are watched on the phone.
 */
class DashCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable) return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        return HostValidator.Builder(applicationContext)
            .addAllowedHosts(ture.dashphonera.R.array.car_hosts_allowlist)
            .build()
    }

    override fun onCreateSession(): Session = DashSession()
}

class DashSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen = StatusScreen(carContext)
}
