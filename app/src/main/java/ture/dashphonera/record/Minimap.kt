package ture.dashphonera.record

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

typealias LatLon = Pair<Double, Double>

/**
 * Dark map tiles (CARTO "Dark Matter", made from OpenStreetMap data), kept in memory and in the app's cache folder.
 * They are only downloaded while a clip with a route is shown or exported.
 */
object MapTiles {
    private val memory = object : LruCache<String, Bitmap>(80) {}
    private lateinit var dir: File

    fun init(context: Context) { if (!::dir.isInitialized) dir = File(context.cacheDir, "maptiles") }

    private fun key(z: Int, x: Int, y: Int) = "$z/$x/$y"

    /** A tile if it's already here (memory or disk); never touches the network. */
    fun cached(z: Int, x: Int, y: Int): Bitmap? {
        memory.get(key(z, x, y))?.let { return it }
        if (!::dir.isInitialized) return null
        val f = File(dir, "${key(z, x, y)}.png")
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.path)?.also { memory.put(key(z, x, y), it) }
    }

    /** Downloads a tile if needed (blocking; call off the main thread). */
    fun fetch(z: Int, x: Int, y: Int): Bitmap? {
        cached(z, x, y)?.let { return it }
        if (!::dir.isInitialized) return null
        val f = File(dir, "${key(z, x, y)}.png")
        return runCatching {
            val conn = URL("https://basemaps.cartocdn.com/dark_all/$z/$x/$y.png").openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "Dashphonera/0.1 (Android dash cam app; personal use)")
            conn.connectTimeout = 8000; conn.readTimeout = 8000
            try {
                if (conn.responseCode != 200) return@runCatching null
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                tmp.renameTo(f)
            } finally { conn.disconnect() }
            cached(z, x, y)
        }.getOrNull()
    }
}

/**
 * The minimap: a small dark map with the route, start and end, and where the car is. Drawn with Android's Canvas so
 * the player preview and the exported video look exactly the same.
 *
 * Follow mode: street level, centred on the car; start/end markers outside the view are pinned to the edge,
 * pointing towards where they are. Overview: the whole route.
 */
object Minimap {
    private const val FOLLOW_ZOOM = 15
    /** How many map pixels the minimap shows across (the drawing is scaled to the minimap's real size). */
    private const val VIEW = 320.0

    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        // nudge the tiles towards the app's blue-black
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            0.95f, 0f, 0f, 0f, 2f,
            0f, 1.0f, 0f, 0f, 4f,
            0f, 0f, 1.12f, 0f, 9f,
            0f, 0f, 0f, 1f, 0f,
        )))
    }
    private val bg = Paint().apply { color = Color.rgb(15, 17, 21) }
    private val casing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(200, 0, 0, 0); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(229, 72, 77); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(215, 255, 255, 255) }
    private val credit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }

    private fun world(p: LatLon, z: Int): Pair<Double, Double> {
        val size = 256.0 * (1 shl z)
        val x = (p.second + 180.0) / 360.0 * size
        val r = p.first * PI / 180.0
        val y = (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * size
        return x to y
    }

    private class View(val zoom: Int, val cx: Double, val cy: Double)

    private fun view(route: List<LatLon>, current: LatLon?, follow: Boolean): View {
        if (follow && current != null) {
            val (x, y) = world(current, FOLLOW_ZOOM)
            return View(FOLLOW_ZOOM, x, y)
        }
        var z = 17
        while (z > 3) {
            val xs = route.map { world(it, z) }
            if (xs.maxOf { it.first } - xs.minOf { it.first } <= VIEW * 0.78 &&
                xs.maxOf { it.second } - xs.minOf { it.second } <= VIEW * 0.78) break
            z--
        }
        val xs = route.map { world(it, z) }
        return View(z, (xs.maxOf { it.first } + xs.minOf { it.first }) / 2, (xs.maxOf { it.second } + xs.minOf { it.second }) / 2)
    }

    private fun tilesIn(v: View): List<Triple<Int, Int, Int>> {
        val n = 1 shl v.zoom
        val x0 = floor((v.cx - VIEW / 2) / 256).toInt(); val x1 = floor((v.cx + VIEW / 2) / 256).toInt()
        val y0 = floor((v.cy - VIEW / 2) / 256).toInt(); val y1 = floor((v.cy + VIEW / 2) / 256).toInt()
        return buildList { for (tx in x0..x1) for (ty in y0..y1) if (ty in 0 until n) add(Triple(v.zoom, ((tx % n) + n) % n, ty)) }
    }

    /** Tiles the minimap needs right now (so the screen can fetch the missing ones). */
    fun tilesNeeded(route: List<LatLon>, current: LatLon?, follow: Boolean): List<Triple<Int, Int, Int>> =
        if (route.size < 2) emptyList() else tilesIn(view(route, current, follow))

    /** Every tile a whole export can need (follow mode moves along the route). */
    fun tilesForExport(route: List<LatLon>, follow: Boolean): Set<Triple<Int, Int, Int>> =
        if (route.size < 2) emptySet()
        else if (!follow) tilesIn(view(route, null, false)).toSet()
        else route.flatMap { tilesIn(view(route, it, true)) }.toSet()

    /** Draws the minimap, [size] px square, at (0,0) of [c]. Missing tiles just show the background. */
    fun draw(c: Canvas, size: Float, route: List<LatLon>, current: LatLon?, follow: Boolean) {
        if (route.size < 2) return
        val v = view(route, current, follow)
        val scale = (size / VIEW).toFloat()
        fun screen(p: LatLon): Pair<Float, Float> {
            val (x, y) = world(p, v.zoom)
            return ((x - v.cx) * scale + size / 2).toFloat() to ((y - v.cy) * scale + size / 2).toFloat()
        }
        val radius = size * 0.14f
        val shape = Path().apply { addRoundRect(RectF(0f, 0f, size, size), radius, radius, Path.Direction.CW) }
        c.save()
        c.clipPath(shape)
        c.drawRect(0f, 0f, size, size, bg)
        // tiles
        val n = 1 shl v.zoom
        for ((z, tx, ty) in tilesIn(v)) {
            val bmp = MapTiles.cached(z, tx, ty) ?: continue
            // the tile's left edge in world pixels (tx may have wrapped round the globe)
            var wx = tx * 256.0
            if (abs(wx - v.cx) > n * 128.0) wx += if (wx < v.cx) n * 256.0 else -n * 256.0
            val left = ((wx - v.cx) * scale + size / 2).toFloat()
            val top = ((ty * 256.0 - v.cy) * scale + size / 2).toFloat()
            c.drawBitmap(bmp, null, RectF(left, top, left + 256 * scale, top + 256 * scale), tilePaint)
        }
        // route
        val path = Path()
        route.forEachIndexed { i, p -> val (x, y) = screen(p); if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        casing.strokeWidth = size * 0.035f
        line.strokeWidth = size * 0.02f
        c.drawPath(path, casing)
        c.drawPath(path, line)
        // start (green) and end (white) — pinned to the edge, pointing at them, when outside the view
        marker(c, size, screen(route.first()), Color.rgb(70, 167, 88))
        marker(c, size, screen(route.last()), Color.WHITE)
        // the car
        current?.let {
            val (x, y) = screen(it)
            fill.color = Color.WHITE
            c.drawCircle(x, y, size * 0.04f, fill)
            fill.color = Color.rgb(229, 72, 77)
            c.drawCircle(x, y, size * 0.026f, fill)
        }
        credit.textSize = size * 0.042f
        val text = "© OpenStreetMap © CARTO"
        c.drawText(text, size - credit.measureText(text) - radius * 0.5f, size - size * 0.03f, credit)
        c.restore()
        border.strokeWidth = maxOf(1.5f, size * 0.008f)
        c.drawPath(shape, border)
    }

    private fun marker(c: Canvas, size: Float, at: Pair<Float, Float>, color: Int) {
        val r = size * 0.032f
        val m = size * 0.06f
        val (x, y) = at
        val inside = x in m..(size - m) && y in m..(size - m)
        val px = x.coerceIn(m, size - m)
        val py = y.coerceIn(m, size - m)
        fill.color = color
        ring.color = Color.argb(220, 15, 17, 21)
        ring.strokeWidth = r * 0.45f
        if (inside) {
            c.drawCircle(px, py, r, fill)
            c.drawCircle(px, py, r, ring)
        } else {
            // a little arrow on the edge, pointing towards the marker
            val ang = kotlin.math.atan2((y - py).toDouble(), (x - px).toDouble())
            val tip = Pair(px + (cos(ang) * r * 1.6).toFloat(), py + (kotlin.math.sin(ang) * r * 1.6).toFloat())
            val a1 = ang + 2.5; val a2 = ang - 2.5
            val tri = Path().apply {
                moveTo(tip.first, tip.second)
                lineTo(px + (cos(a1) * r).toFloat(), py + (kotlin.math.sin(a1) * r).toFloat())
                lineTo(px + (cos(a2) * r).toFloat(), py + (kotlin.math.sin(a2) * r).toFloat())
                close()
            }
            c.drawPath(tri, ring)
            c.drawPath(tri, fill)
        }
    }
}
