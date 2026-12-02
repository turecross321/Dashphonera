package ture.dashphonera

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** How the phone sits in the car. Decides how the camera images are rotated before they're recorded. */
enum class Mount(val label: String, val displayDegrees: Int) {
    AUTO("Automatic (checks which way is up when recording starts)", -1),
    LANDSCAPE_LEFT("Landscape, top of phone to the left", 90),
    LANDSCAPE_RIGHT("Landscape, top of phone to the right", 270),
    PORTRAIT("Portrait", 0),
}

/** Recording resolution (16:9; the nearest size the camera supports at or below it is used). */
enum class Resolution(val label: String, val width: Int, val height: Int) {
    P480("480p", 864, 480),
    P720("720p", 1280, 720),
    P1080("1080p", 1920, 1080),
    P1440("1440p", 2560, 1440),
    P2160("4K", 3840, 2160);

    companion object {
        /** Android guarantees about this much per camera when both run at once. */
        val MAX_WITH_BOTH_CAMERAS = P1080

        /** H.264 bitrate for a given resolution and frame rate (~0.16 bits per pixel, like 1080p30 at 10 Mbit/s). */
        fun bitrate(width: Int, height: Int, fps: Int): Int =
            (width.toLong() * height * fps * 16 / 100).coerceIn(1_000_000, 45_000_000).toInt()
    }
}

class Settings(context: Context) {
    companion object {
        /** Quick choices for the rolling buffer (minutes); any length up to [MAX_BUFFER_MINUTES] can be typed in. */
        val BUFFER_CHOICES = listOf(1, 2, 5, 10, 15, 30)
        const val MAX_BUFFER_MINUTES = 120
        val ROAD_FPS_CHOICES = listOf(15, 24, 30, 60)
        val CABIN_FPS_CHOICES = listOf(5, 10, 15, 24, 30, 60)
        val ROAD_RESOLUTIONS = Resolution.entries.filter { it != Resolution.P480 }
        val CABIN_RESOLUTIONS = listOf(Resolution.P480, Resolution.P720, Resolution.P1080)
    }

    private val p: SharedPreferences = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** How much the rolling buffer holds, and so the longest clip that can be saved. */
    var bufferMinutes: Int
        get() = p.getInt("buffer_minutes", 5).coerceIn(1, MAX_BUFFER_MINUTES)
        set(v) = p.edit { putInt("buffer_minutes", v.coerceIn(1, MAX_BUFFER_MINUTES)) }

    /** Lengths offered when saving: the usual short ones that fit in the buffer, plus the whole buffer. */
    val saveChoices: List<Int>
        get() = (BUFFER_CHOICES.filter { it < bufferMinutes } + bufferMinutes)

    /** What the big Save button keeps (minutes): the length used last time. Other lengths are one tap away. */
    var defaultSaveMinutes: Int
        get() = p.getInt("save_min", 1).coerceIn(1, bufferMinutes)
        set(v) = p.edit { putInt("save_min", v.coerceIn(1, bufferMinutes)) }

    var roadFps: Int
        get() = p.getInt("road_fps", 30)
        set(v) = p.edit { putInt("road_fps", v) }

    /** Which rear lens films the road ("main", "zoom:0.70", "id:2"; see CameraSelection.rearLenses). */
    var roadLens: String
        get() = p.getString("road_lens", "main") ?: "main"
        set(v) = p.edit { putString("road_lens", v) }

    var roadResolution: Resolution
        get() = runCatching { Resolution.valueOf(p.getString("road_res", null)!!) }.getOrDefault(Resolution.P1080)
        set(v) = p.edit { putString("road_res", v.name) }

    var cabinResolution: Resolution
        get() = runCatching { Resolution.valueOf(p.getString("cabin_res", null)!!) }.getOrDefault(Resolution.P720)
        set(v) = p.edit { putString("cabin_res", v.name) }

    var cabinFps: Int
        get() = p.getInt("cabin_fps", 15)
        set(v) = p.edit { putInt("cabin_fps", v) }

    /** Lower the frame rates while Android says the phone is warm or hot. */
    var coolDownWhenHot: Boolean
        get() = p.getBoolean("cool_down", true)
        set(v) = p.edit { putBoolean("cool_down", v) }

    /** Stop this long after Android Auto disconnects, if the car hasn't moved quickly in the meantime. */
    var autoStopMinutes: Int
        get() = p.getInt("auto_stop_min", 10)
        set(v) = p.edit { putInt("auto_stop_min", v) }

    /** "Moving quickly": at or above this speed the auto-stop countdown starts over. */
    var fastSpeedKmh: Int
        get() = p.getInt("fast_kmh", 20)
        set(v) = p.edit { putInt("fast_kmh", v) }

    var mount: Mount
        get() = runCatching { Mount.valueOf(p.getString("mount", null)!!) }.getOrDefault(Mount.AUTO)
        set(v) = p.edit { putString("mount", v.name) }

    var recordCabin: Boolean
        get() = p.getBoolean("cabin", true)
        set(v) = p.edit { putBoolean("cabin", v) }

    var recordAudio: Boolean
        get() = p.getBoolean("audio", true)
        set(v) = p.edit { putBoolean("audio", v) }

    /** Start automatically when Android Auto connects. */
    var autoStart: Boolean
        get() = p.getBoolean("auto_start", true)
        set(v) = p.edit { putBoolean("auto_start", v) }

    /** Bluetooth addresses of the user's car(s). Empty = any device that says it is car audio / hands-free. */
    var carDevices: Set<String>
        get() = p.getStringSet("car_devices", emptySet())!!.toSet()
        set(v) = p.edit { putStringSet("car_devices", v) }
}
