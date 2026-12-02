package ture.dashphonera.record

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import java.io.File
import java.io.FileWriter
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/** A GPS fix: when (wall clock ms), speed (km/h) and where (null in clips recorded before positions were kept). */
data class SpeedSample(val wallMs: Long, val kmh: Float, val lat: Double? = null, val lon: Double? = null)

/**
 * GPS speed recorded next to the video: one line per GPS fix in buffer/speed.csv while recording; each saved clip
 * gets the part that covers it (speed.csv in the clip folder).
 */
object SpeedLog {
    private const val NAME = "speed.csv"
    private val clipCache = ConcurrentHashMap<String, List<SpeedSample>>()

    private fun bufferFile(c: Context) = File(Storage.root(c), "buffer/$NAME").apply { parentFile?.mkdirs() }

    @Synchronized
    fun add(c: Context, wallMs: Long, metersPerSecond: Float, lat: Double, lon: Double) {
        runCatching { FileWriter(bufferFile(c), true).use { it.write(line(SpeedSample(wallMs, metersPerSecond * 3.6f, lat, lon))) } }
    }

    private fun line(s: SpeedSample) = buildString {
        append(s.wallMs).append(',').append(String.format(java.util.Locale.US, "%.2f", s.kmh))
        if (s.lat != null && s.lon != null) {
            append(',').append(String.format(java.util.Locale.US, "%.6f", s.lat))
            append(',').append(String.format(java.util.Locale.US, "%.6f", s.lon))
        }
        append('\n')
    }

    /** Drops samples older than [keepMs] (the buffer keeps only the last few minutes of video too). */
    @Synchronized
    fun prune(c: Context, keepMs: Long) {
        val f = bufferFile(c)
        if (!f.exists()) return
        val from = System.currentTimeMillis() - keepMs
        val kept = read(f).filter { it.wallMs >= from }
        runCatching { write(f, kept) }
    }

    /** Copies the samples between [fromMs] and [toMs] into a saved clip's folder. */
    @Synchronized
    fun saveForClip(c: Context, clipDir: File, fromMs: Long, toMs: Long) {
        val f = bufferFile(c)
        if (!f.exists()) return
        val part = read(f).filter { it.wallMs in fromMs..toMs }
        if (part.isNotEmpty()) runCatching { write(File(clipDir, NAME), part) }
    }

    /** The speed track of a saved clip (empty if none was recorded). */
    fun forClip(clip: Clip): List<SpeedSample> = clipCache.getOrPut(clip.dir.path) {
        File(clip.dir, NAME).takeIf { it.exists() }?.let { read(it) } ?: emptyList()
    }

    private fun read(f: File): List<SpeedSample> = runCatching {
        f.readLines().mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size < 2) null else {
                val t = parts[0].toLongOrNull()
                val v = parts[1].toFloatOrNull()
                if (t != null && v != null) SpeedSample(t, v, parts.getOrNull(2)?.toDoubleOrNull(), parts.getOrNull(3)?.toDoubleOrNull()) else null
            }
        }.sortedBy { it.wallMs }
    }.getOrDefault(emptyList())

    private fun write(f: File, samples: List<SpeedSample>) {
        val tmp = File(f.path + ".tmp")
        tmp.bufferedWriter().use { w -> samples.forEach { w.write(line(it)) } }
        tmp.renameTo(f)
    }

    /** Position at [wallMs] (straight line between fixes); null if there's no fix with a position within 5 s. */
    fun positionAt(track: List<SpeedSample>, wallMs: Long): Pair<Double, Double>? {
        val withPos = track.filter { it.lat != null && it.lon != null }
        if (withPos.isEmpty()) return null
        val i = withPos.indexOfFirst { it.wallMs >= wallMs }
        val after = if (i >= 0) withPos[i] else withPos.last()
        val before = if (i > 0) withPos[i - 1] else null
        if (before != null && after.wallMs > before.wallMs && after.wallMs - before.wallMs <= 5000) {
            val f = ((wallMs - before.wallMs).toDouble() / (after.wallMs - before.wallMs)).coerceIn(0.0, 1.0)
            return (before.lat!! + (after.lat!! - before.lat) * f) to (before.lon!! + (after.lon!! - before.lon) * f)
        }
        return if (kotlin.math.abs(after.wallMs - wallMs) <= 5000) after.lat!! to after.lon!! else null
    }

    /** Speed at [wallMs], straight line between fixes; null if there's no fix within 5 s. */
    fun speedAt(track: List<SpeedSample>, wallMs: Long): Float? {
        if (track.isEmpty()) return null
        var lo = 0
        var hi = track.size - 1
        while (lo < hi) {   // first sample at or after wallMs
            val mid = (lo + hi) / 2
            if (track[mid].wallMs < wallMs) lo = mid + 1 else hi = mid
        }
        val after = track[lo]
        val before = if (lo > 0) track[lo - 1] else null
        return when {
            before != null && after.wallMs >= wallMs && after.wallMs - before.wallMs <= 5000 -> {
                val f = (wallMs - before.wallMs).toFloat() / (after.wallMs - before.wallMs).coerceAtLeast(1)
                before.kmh + (after.kmh - before.kmh) * f.coerceIn(0f, 1f)
            }
            kotlin.math.abs(after.wallMs - wallMs) <= 5000 -> after.kmh
            before != null && kotlin.math.abs(wallMs - before.wallMs) <= 5000 -> before.kmh
            else -> null
        }
    }
}

/** Draws the round speedometer (used on screen and burned into exports, so both look the same). */
object Speedo {
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 10, 12, 16) }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(90, 255, 255, 255); strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(229, 72, 77); strokeCap = Paint.Cap.ROUND }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 255, 255, 255); textAlign = Paint.Align.CENTER }

    /** Draws a gauge [size] px wide with its top-left at (x, y). [kmh] null = no GPS fix. */
    @Synchronized
    fun draw(canvas: Canvas, x: Float, y: Float, size: Float, kmh: Float?) {
        val r = size / 2
        val cx = x + r
        val cy = y + r
        canvas.drawCircle(cx, cy, r, back)
        val stroke = size * 0.07f
        track.strokeWidth = stroke
        fill.strokeWidth = stroke
        val inset = stroke / 2 + size * 0.06f
        val oval = RectF(x + inset, y + inset, x + size - inset, y + size - inset)
        canvas.drawArc(oval, 135f, 270f, false, track)
        val v = kmh ?: 0f
        val scale = if (v > 160f) 240f else 160f
        if (kmh != null && v > 0.5f) canvas.drawArc(oval, 135f, 270f * (v / scale).coerceIn(0f, 1f), false, fill)
        number.textSize = size * 0.3f
        unit.textSize = size * 0.11f
        canvas.drawText(if (kmh == null) "–" else v.roundToInt().toString(), cx, cy + number.textSize * 0.35f, number)
        canvas.drawText("km/h", cx, cy + size * 0.3f, unit)
    }
}
