package ture.dashphonera.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import ture.dashphonera.DashState

/**
 * Android Auto takes a while to start after the car's Bluetooth connects, and it doesn't show notifications that were
 * posted before it was up. So after the Bluetooth offer, wait for the projection to actually start and post the
 * "Start the dash cam?" offer again, so it appears on the car screen.
 */
object CarOfferWatcher {
    private const val WAIT_MS = 3 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var connection: CarConnection? = null
    private var observer: Observer<Int>? = null
    private val giveUp = Runnable { stop() }

    fun start(context: Context) {
        val app = context.applicationContext
        main.post {
            stop()
            val obs = Observer<Int> { type ->
                if (type == CarConnection.CONNECTION_TYPE_PROJECTION) {
                    if (DashState.mode.value == DashState.Mode.IDLE) {
                        // small delay: the car UI isn't ready to show heads-up notifications the instant it connects
                        main.postDelayed({
                            if (DashState.mode.value == DashState.Mode.IDLE) Notifications.carConnected(app)
                        }, 3_000)
                    }
                    stop()
                }
            }
            observer = obs
            connection = CarConnection(app).also { it.type.observeForever(obs) }
            main.postDelayed(giveUp, WAIT_MS)
        }
    }

    private fun stop() {
        main.removeCallbacks(giveUp)
        observer?.let { connection?.type?.removeObserver(it) }
        observer = null
        connection = null
    }
}
