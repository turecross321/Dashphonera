package ture.dashphonera.record

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.tan

typealias LatLon = Pair<Double, Double>

/**
 * The minimap: the shape of the road you drove, drawn from the clip's own GPS positions (no map tiles, nothing
 * downloaded). The road is drawn grey, the part already driven red, with the car as a dot. Drawn with Android's
 * Canvas so the player preview and the exported video look exactly the same.
 *
 * Follow mode: a few hundred metres around the car, moving with it (a faint grid shows the movement); start/end
 * outside the view are pinned to the edge as arrows pointing at them. Overview: the whole route.
 */
object Minimap {
    private const val FOLLOW_ZOOM = 16
    /** How many world pixels (Web Mercator, 256 px tiles) the minimap shows across. */
    private const val VIEW = 320.0

    private val bg = Paint().apply { color = Color.rgb(17, 20, 26) }
    private val grid = Paint().apply { color = Color.argb(22, 255, 255, 255) }
    private fun stroke(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; this.color = color; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val roadEdge = stroke(Color.rgb(8, 9, 12))
    private val road = stroke(Color.rgb(58, 65, 80))
    private val centre = stroke(Color.argb(110, 139, 147, 167))
    private val driven = stroke(Color.rgb(229, 72, 77))
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.argb(215, 255, 255, 255) }

    private fun world(p: LatLon, z: Int): Pair<Double, Double> {
        val size = 256.0 * (1 shl z)
        val x = (p.second + 180.0) / 360.0 * size
        val r = p.first * PI / 180.0
        val y = (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * size
        return x to y
    }

    private class View(val zoom: Int, val cx: Double, val cy: Double, val scaleUp: Double)

    private fun view(route: List<LatLon>, current: LatLon?, follow: Boolean): View {
        if (follow && current != null) {
            val (x, y) = world(current, FOLLOW_ZOOM)
            return View(FOLLOW_ZOOM, x, y, 1.0)
        }
        var z = 18
        while (z > 3) {
            val xs = route.map { world(it, z) }
            if (xs.maxOf { it.first } - xs.minOf { it.first } <= VIEW * 0.8 &&
                xs.maxOf { it.second } - xs.minOf { it.second } <= VIEW * 0.8) break
            z--
        }
        val xs = route.map { world(it, z) }
        val w = xs.maxOf { it.first } - xs.minOf { it.first }
        val h = xs.maxOf { it.second } - xs.minOf { it.second }
        // fill the square instead of jumping in powers of two
        val up = (VIEW * 0.8 / maxOf(w, h, 1.0)).coerceIn(1.0, 2.0)
        return View(z, (xs.maxOf { it.first } + xs.minOf { it.first }) / 2, (xs.maxOf { it.second } + xs.minOf { it.second }) / 2, up)
    }

    /** Index of the route point closest to [p] (how far along the route the car is). */
    private fun progress(route: List<LatLon>, p: LatLon): Int {
        var best = 0
        var bestD = Double.MAX_VALUE
        route.forEachIndexed { i, q ->
            val d = (q.first - p.first) * (q.first - p.first) + (q.second - p.second) * (q.second - p.second)
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** Draws the minimap, [size] px square, at (0,0) of [c]. */
    fun draw(c: Canvas, size: Float, route: List<LatLon>, current: LatLon?, follow: Boolean) {
        if (route.size < 2) return
        val v = view(route, current, follow)
        val scale = size / VIEW * v.scaleUp
        fun screen(p: LatLon): Pair<Float, Float> {
            val (x, y) = world(p, v.zoom)
            return ((x - v.cx) * scale + size / 2).toFloat() to ((y - v.cy) * scale + size / 2).toFloat()
        }
        val radius = size * 0.14f
        val shape = Path().apply { addRoundRect(RectF(0f, 0f, size, size), radius, radius, Path.Direction.CW) }
        c.save()
        c.clipPath(shape)
        c.drawRect(0f, 0f, size, size, bg)
        if (follow && current != null) {
            // a grid fixed to the ground, so the map visibly moves as the car drives
            val step = 64.0 * scale
            val ox = (((-v.cx * scale + size / 2) % step) + step) % step
            val oy = (((-v.cy * scale + size / 2) % step) + step) % step
            grid.strokeWidth = maxOf(1f, size * 0.004f)
            var gx = ox; while (gx < size) { c.drawLine(gx.toFloat(), 0f, gx.toFloat(), size, grid); gx += step }
            var gy = oy; while (gy < size) { c.drawLine(0f, gy.toFloat(), size, gy.toFloat(), grid); gy += step }
        }
        // the road
        fun pathOf(points: List<LatLon>, extra: Pair<Float, Float>? = null) = Path().apply {
            points.forEachIndexed { i, p -> val (x, y) = screen(p); if (i == 0) moveTo(x, y) else lineTo(x, y) }
            extra?.let { lineTo(it.first, it.second) }
        }
        val whole = pathOf(route)
        val w = if (follow) size * 0.075f else size * 0.045f
        roadEdge.strokeWidth = w * 1.35f; road.strokeWidth = w
        c.drawPath(whole, roadEdge)
        c.drawPath(whole, road)
        if (follow) {
            centre.strokeWidth = maxOf(1f, w * 0.08f)
            centre.pathEffect = android.graphics.DashPathEffect(floatArrayOf(w * 0.5f, w * 0.6f), 0f)
            c.drawPath(whole, centre)
        }
        // what's been driven so far
        current?.let {
            val i = progress(route, it)
            driven.strokeWidth = w * 0.42f
            c.drawPath(pathOf(route.subList(0, i + 1), screen(it)), driven)
        }
        marker(c, size, screen(route.first()), Color.rgb(70, 167, 88))
        marker(c, size, screen(route.last()), Color.WHITE)
        current?.let {
            val (x, y) = screen(it)
            fill.color = Color.WHITE
            c.drawCircle(x, y, size * 0.042f, fill)
            fill.color = Color.rgb(229, 72, 77)
            c.drawCircle(x, y, size * 0.027f, fill)
        }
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
            val tip = Pair(px + (cos(ang) * r * 1.6).toFloat(), py + (sin(ang) * r * 1.6).toFloat())
            val a1 = ang + 2.5; val a2 = ang - 2.5
            val tri = Path().apply {
                moveTo(tip.first, tip.second)
                lineTo(px + (cos(a1) * r).toFloat(), py + (sin(a1) * r).toFloat())
                lineTo(px + (cos(a2) * r).toFloat(), py + (sin(a2) * r).toFloat())
                close()
            }
            c.drawPath(tri, ring)
            c.drawPath(tri, fill)
        }
    }

}
