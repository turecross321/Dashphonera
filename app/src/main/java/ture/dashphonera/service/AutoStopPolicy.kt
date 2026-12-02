package ture.dashphonera.service

/**
 * When to stop by itself: once Android Auto has been disconnected for [idleMs] AND the car hasn't gone at least
 * [fastMps] in that time. A short disconnect (cable wiggle, Bluetooth hiccup) or driving on without Android Auto
 * keeps the recording going. A recording that never saw Android Auto (started by hand) is never stopped here.
 */
class AutoStopPolicy(private val idleMs: Long, private val fastMps: Float) {
    private var connected = false
    private var everConnected = false
    private var disconnectedAt = 0L
    private var lastFastAt = 0L

    /** True once Android Auto was seen: from then on this recording stops by itself. */
    val armed: Boolean get() = everConnected

    fun onConnection(isConnected: Boolean, nowMs: Long) {
        if (isConnected) everConnected = true
        else if (connected || disconnectedAt == 0L) disconnectedAt = nowMs
        connected = isConnected
    }

    fun onSpeed(metersPerSecond: Float, nowMs: Long) {
        if (metersPerSecond >= fastMps) lastFastAt = nowMs
    }

    /** Time left before stopping, or null while no countdown runs. */
    fun remainingMs(nowMs: Long): Long? {
        if (!everConnected || connected) return null
        return (idleMs - (nowMs - maxOf(disconnectedAt, lastFastAt))).coerceAtLeast(0)
    }

    fun shouldStop(nowMs: Long) = remainingMs(nowMs) == 0L
}
