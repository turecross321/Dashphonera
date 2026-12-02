package ture.dashphonera.record

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import android.view.Surface

/** H.264 encoder fed through a Surface; hands every encoded frame to the segment writer. */
class VideoEncoder(width: Int, height: Int, bitrate: Int, fps: Int, private val writer: SegmentWriter) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    val inputSurface: Surface
    @Volatile private var running = true
    private val drainThread: Thread

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)   // a segment or clip can start at most ~1 s off
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        writer.requestKeyFrame = {
            runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        }
        codec.start()
        drainThread = Thread({ drain() }, "venc-drain").apply { start() }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> writer.videoFormat = codec.outputFormat
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)
                        if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            buf.position(info.offset).limit(info.offset + info.size)
                            writer.writeVideo(buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                    !running -> return   // end of stream was asked for and never came
                }
            }
        } catch (e: Exception) {
            Log.w("VideoEncoder", "drain stopped", e)
        }
    }

    companion object {
        /**
         * How many frames per second this phone's hardware H.264 encoder can do at this size, as the phone itself
         * reports (measured "achievable" rate when available, else the rated maximum). Null if unknown.
         */
        fun maxFrameRate(width: Int, height: Int): Double? =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && !it.isSoftwareOnly && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes.map { t -> t.lowercase() } }
                .mapNotNull { info ->
                    runCatching {
                        val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities!!
                        runCatching { caps.getAchievableFrameRatesFor(width, height)?.upper }.getOrNull()
                            ?: caps.getSupportedFrameRatesFor(width, height).upper
                    }.getOrNull()
                }.maxOrNull()

        /** Whether this phone's H.264 encoder takes this size (landscape or portrait). */
        fun supports(width: Int, height: Int): Boolean =
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in info.supportedTypes.map { it.lowercase() } &&
                    runCatching {
                        val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities!!
                        caps.isSizeSupported(width, height) && caps.isSizeSupported(height, width)
                    }.getOrDefault(false)
            }
    }

    fun stop() {
        runCatching { codec.signalEndOfInputStream() }
        drainThread.join(2000)
        running = false
        drainThread.join(1000)
        runCatching { codec.stop() }
        runCatching { codec.release() }
        inputSurface.release()
    }
}
