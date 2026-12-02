package ture.dashphonera.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import ture.dashphonera.DashState
import ture.dashphonera.Settings

/**
 * When the car's Bluetooth connects, offer to start the dash cam with a notification (phone and Android Auto).
 *
 * Android doesn't let an app start the camera from the background, so recording starts from a user action:
 * tapping the notification (opens Dashphonera) or opening Dashphonera on the car screen.
 */
class CarBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val settings = Settings(context)
        if (!settings.autoStart || DashState.mode.value != DashState.Mode.IDLE) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        if (isCar(device, settings)) {
            Notifications.carConnected(context)      // on the phone right away
            CarOfferWatcher.start(context)           // and again on the car screen once Android Auto is up
        }
    }

    @SuppressLint("MissingPermission")   // checked in onReceive
    private fun isCar(device: BluetoothDevice, settings: Settings): Boolean {
        val chosen = settings.carDevices
        if (chosen.isNotEmpty()) return device.address in chosen
        val cls = runCatching { device.bluetoothClass?.deviceClass }.getOrNull() ?: return false
        return cls == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO || cls == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE
    }
}
