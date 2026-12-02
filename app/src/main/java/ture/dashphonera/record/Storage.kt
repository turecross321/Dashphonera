package ture.dashphonera.record

import android.content.Context
import java.io.File

enum class Cam(val key: String, val label: String) {
    ROAD("road", "Road"),
    CABIN("cabin", "Cabin"),
}

object Storage {
    fun root(c: Context): File = c.getExternalFilesDir(null) ?: c.filesDir
    fun bufferDir(c: Context, cam: Cam) = File(root(c), "buffer/${cam.key}").apply { mkdirs() }
    fun clipsDir(c: Context) = File(root(c), "clips").apply { mkdirs() }
}

/** A finished piece of the rolling buffer. Times are wall clock (ms). */
data class Segment(val file: File, val startMs: Long, val endMs: Long)

/** The pure rules for the rolling buffer, kept separate so they can be unit tested. */
object Segments {
    private val NAME = Regex("""seg_(\d+)\.mp4""")

    fun fileName(startMs: Long) = "seg_$startMs.mp4"

    /** Finished segments in [dir], oldest first. A segment ends when its file was last written. */
    fun list(dir: File): List<Segment> =
        (dir.listFiles() ?: emptyArray()).mapNotNull { f ->
            NAME.matchEntire(f.name)?.let { m -> Segment(f, m.groupValues[1].toLong(), f.lastModified()) }
        }.sortedBy { it.startMs }

    /** Segments that are completely older than the buffer and can be deleted. */
    fun expired(segments: List<Segment>, nowMs: Long, keepMs: Long) = segments.filter { it.endMs < nowMs - keepMs }

    /**
     * The segments that make up the last [lengthMs] of footage, counted back from the newest footage across all
     * cameras (so saving after the drive has ended still gets the end of the drive). Returns the cutoff time too.
     */
    fun forClip(byCam: Map<Cam, List<Segment>>, lengthMs: Long): Pair<Long, Map<Cam, List<Segment>>>? {
        val newestEnd = byCam.values.flatten().maxOfOrNull { it.endMs } ?: return null
        val cutoff = newestEnd - lengthMs
        return cutoff to byCam.mapValues { (_, list) -> list.filter { it.endMs > cutoff } }.filterValues { it.isNotEmpty() }
    }
}
