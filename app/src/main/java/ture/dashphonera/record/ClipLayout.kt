package ture.dashphonera.record

import ture.dashphonera.record.ClipExporter.Corner
import ture.dashphonera.record.ClipExporter.Layout
import ture.dashphonera.record.ClipExporter.SplitArrangement

/**
 * Where everything goes in a clip's picture, shared by the player preview and the exporter so they always match.
 * All positions are fractions of the canvas, measured from the top left.
 */
object ClipLayout {
    /**
     * One camera's tile. [cropW]/[cropH]: the part of the camera picture that is shown (1 = all of it; less = cropped
     * around the middle). [radius]: corner rounding as a fraction of the canvas width. [floating]: the face cam.
     */
    data class Tile(
        val cam: Cam, val x: Float, val y: Float, val w: Float, val h: Float,
        val cropW: Float = 1f, val cropH: Float = 1f, val radius: Float = 0f, val floating: Boolean = false,
    )

    data class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    /** [aspect]: canvas width / height. [tiles]: in drawing order (the face cam last, on top). */
    data class Result(val aspect: Float, val tiles: List<Tile>, val speedo: Box?, val minimap: Box? = null)

    private fun inCorner(c: Corner, w: Float, h: Float, area: Box, mx: Float, my: Float): Pair<Float, Float> {
        val left = c == Corner.TOP_LEFT || c == Corner.BOTTOM_LEFT
        val top = c == Corner.TOP_LEFT || c == Corner.TOP_RIGHT
        return (if (left) area.x + mx else area.x + area.w - mx - w) to (if (top) area.y + my else area.y + area.h - my - h)
    }

    /** [sizes]: picture size (width to height) of each camera in the clip. */
    fun compute(o: ClipExporter.Options, sizes: Map<Cam, Pair<Int, Int>>, withSpeedo: Boolean, withMinimap: Boolean = false): Result {
        fun aspect(c: Cam) = sizes[c]?.let { it.first.toFloat() / it.second } ?: (16f / 9f)
        val big = if (o.main in sizes) o.main else sizes.keys.first()
        val other = sizes.keys.firstOrNull { it != big }
        val layout = if (other == null) Layout.SINGLE else o.layout
        val bigAspect = aspect(big)

        val result = when (layout) {
            Layout.SINGLE -> Result(bigAspect, listOf(Tile(big, 0f, 0f, 1f, 1f)), null)
            Layout.PIP -> {
                // the face cam: 30% of the width (18% if it's portrait), 4% margin, rounded corners
                val sa = aspect(other!!)
                val w0 = (if (sa >= 1f) 0.3f else 0.18f) * o.faceScale
                // never taller than 90% of the frame
                val w = minOf(w0, 0.9f * sa / bigAspect)
                val h = w * bigAspect / sa
                val m = 0.04f * minOf(bigAspect, 1f)            // in canvas-height units
                val (x, y) = inCorner(o.corner, w, h, Box(0f, 0f, 1f, 1f), m / bigAspect, m)
                Result(bigAspect, listOf(
                    Tile(big, 0f, 0f, 1f, 1f),
                    Tile(other, x, y, w, h, radius = w * 0.08f, floating = true),
                ), null)
            }
            Layout.SPLIT -> {
                val a1 = bigAspect
                val a2 = aspect(other!!)
                val stacked = o.split == SplitArrangement.STACKED
                val target = o.splitAspect.ratio
                if (target == null) {
                    // keep every picture whole: stacked share the width, side by side share the height
                    if (stacked) {
                        val h1 = 1f / a1; val h2 = 1f / a2
                        val canvas = 1f / (h1 + h2)
                        Result(canvas, listOf(Tile(big, 0f, 0f, 1f, h1 / (h1 + h2)), Tile(other, 0f, h1 / (h1 + h2), 1f, h2 / (h1 + h2))), null)
                    } else {
                        val canvas = a1 + a2
                        Result(canvas, listOf(Tile(big, 0f, 0f, a1 / canvas, 1f), Tile(other, a1 / canvas, 0f, a2 / canvas, 1f)), null)
                    }
                } else {
                    // fixed frame shape: two equal halves, each picture cropped around its middle to fill its half
                    val tileAspect = if (stacked) target * 2 else target / 2
                    fun crop(c: Cam, x: Float, y: Float, w: Float, h: Float): Tile {
                        val s = aspect(c)
                        return if (s > tileAspect) Tile(c, x, y, w, h, cropW = tileAspect / s)
                        else Tile(c, x, y, w, h, cropH = s / tileAspect)
                    }
                    val tiles = if (stacked) listOf(crop(big, 0f, 0f, 1f, 0.5f), crop(other, 0f, 0.5f, 1f, 0.5f))
                    else listOf(crop(big, 0f, 0f, 0.5f, 1f), crop(other, 0.5f, 0f, 0.5f, 1f))
                    Result(target, tiles, null)
                }
            }
        }
        // speedometer (22%) and minimap (32%) of the short side of the big picture (the whole frame for split screen)
        val area = if (layout == Layout.SPLIT) Box(0f, 0f, 1f, 1f) else result.tiles.first().let { Box(it.x, it.y, it.w, it.h) }
        val short = minOf(area.w * result.aspect, area.h)   // in canvas-height units
        val m = short * 0.04f
        fun square(corner: Corner, share: Float): Box {
            val sizeH = short * share
            val (x, y) = inCorner(corner, sizeH / result.aspect, sizeH, area, m / result.aspect, m)
            return Box(x, y, sizeH / result.aspect, sizeH)
        }
        return result.copy(
            speedo = if (withSpeedo) square(o.speedoCorner, minOf(0.22f * o.speedoScale, 0.9f)) else null,
            minimap = if (withMinimap) square(o.minimapCorner, minOf(0.32f * o.minimapScale, 0.9f)) else null,
        )
    }
}
