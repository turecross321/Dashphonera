package ture.dashphonera.record

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Loudness over a video's sound, for the waveform on the timeline (decoded once per file, then cached). */
object AudioPeaks {
    private val cache = ConcurrentHashMap<String, FloatArray>()

    /** [buckets] peak levels 0..1 across the whole file, or null if it has no sound. Call off the main thread. */
    fun compute(file: File, buckets: Int = 300): FloatArray? {
        cache[file.path]?.let { return it }
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(file.path)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return null
            val format = ex.getTrackFormat(track)
            ex.selectTrack(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else return null
            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            val peaks = FloatArray(buckets)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var floatPcm = false
            while (true) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(c.getInputBuffer(i)!!, 0)
                        if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val b = (info.presentationTimeUs.toFloat() / durationUs * buckets).toInt().coerceIn(0, buckets - 1)
                    val buf = c.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buf.position(info.offset).limit(info.offset + info.size)
                    var peak = peaks[b]
                    if (floatPcm) {
                        val fb = buf.asFloatBuffer()
                        var k = 0
                        while (k < fb.limit()) { peak = maxOf(peak, abs(fb.get(k))); k += 4 }
                    } else {
                        val sb = buf.asShortBuffer()
                        var k = 0
                        while (k < sb.limit()) { peak = maxOf(peak, abs(sb.get(k).toInt()) / 32768f); k += 4 }
                    }
                    peaks[b] = peak
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            // gentle scaling so quiet cabins still show something
            val top = peaks.maxOrNull()?.takeIf { it > 0f } ?: 1f
            for (i in peaks.indices) peaks[i] = kotlin.math.sqrt(peaks[i] / top)
            cache[file.path] = peaks
            return peaks
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }; runCatching { codec?.release() }
            ex.release()
        }
    }
}
