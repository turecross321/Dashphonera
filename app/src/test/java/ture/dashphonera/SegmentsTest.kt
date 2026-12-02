package ture.dashphonera

import ture.dashphonera.record.Cam
import ture.dashphonera.record.Segment
import ture.dashphonera.record.Segments
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SegmentsTest {
    private val min = 60_000L
    private fun seg(startMin: Long) = Segment(File("seg_${startMin * min}.mp4"), startMin * min, (startMin + 1) * min)

    @Test fun expiredOnlyDropsSegmentsFullyOutsideTheBuffer() {
        val segs = (0L..20L).map { seg(it) }
        val gone = Segments.expired(segs, nowMs = 21 * min, keepMs = 12 * min)
        // keep everything that ends after minute 9
        assertEquals((0L..7L).map { it * min }, gone.map { it.startMs })
    }

    @Test fun clipTakesLastTenMinutesFromNewestFootage() {
        val road = (0L..19L).map { seg(it) }          // ends at minute 20
        val cabin = (5L..19L).map { seg(it) }
        val (cutoff, chosen) = Segments.forClip(mapOf(Cam.ROAD to road, Cam.CABIN to cabin), 10 * min)!!
        assertEquals(10 * min, cutoff)
        assertEquals((10L..19L).toList(), chosen.getValue(Cam.ROAD).map { it.startMs / min })
        assertEquals((10L..19L).toList(), chosen.getValue(Cam.CABIN).map { it.startMs / min })
    }

    @Test fun partialSegmentAtCutoffIsIncluded() {
        val road = listOf(Segment(File("a"), 0, 90_000), Segment(File("b"), 90_000, 690_000))
        val (cutoff, chosen) = Segments.forClip(mapOf(Cam.ROAD to road), 10 * min)!!
        assertEquals(90_000, cutoff)
        assertEquals(1, chosen.getValue(Cam.ROAD).size)
    }

    @Test fun nothingRecorded() {
        assertNull(Segments.forClip(mapOf(Cam.ROAD to emptyList()), 10 * min))
    }
}
