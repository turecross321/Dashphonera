package ture.dashphonera.record

import android.view.Surface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Places that want to show a live camera feed (the phone screen, the Android Auto screen). The camera renderers
 * draw into every target that asks for their camera. Targets can come and go without touching the recording.
 */
object PreviewHub {
    data class Target(val surface: Surface, val width: Int, val height: Int, val cam: Cam)

    private val targets = ConcurrentHashMap<String, Target>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun snapshot(): Map<String, Target> = HashMap(targets)

    fun set(key: String, target: Target) {
        targets[key] = target
        listeners.forEach { it() }
    }

    /** Returns once no renderer draws into that surface any more, so the caller may hand it to someone else. */
    fun remove(key: String) {
        if (targets.remove(key) != null) listeners.forEach { it() }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
}
