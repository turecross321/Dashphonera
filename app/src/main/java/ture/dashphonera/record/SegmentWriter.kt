package ture.dashphonera.record

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch

/**
 * Writes one camera's encoded video (plus the shared audio) into back-to-back MP4 segments. A new segment starts
 * on a key frame, so no frame is lost between segments. Finished segments older than the buffer are deleted.
 */
class SegmentWriter(
    private val dir: File,
    private val segmentUs: Long,
    private val keepMs: () -> Long,
    private val withAudio: Boolean,
) {
    private val lock = Any()
    private var muxer: MediaMuxer? = null
    private var tmpFile: File? = null
    private var segStartPts = 0L
    private var videoTrack = -1
    private var audioTrack = -1
    private var lastAudioPts = Long.MIN_VALUE
    private var waitAudioSince = 0L
    private var rotateRequested = false
    private val rotateWaiters = mutableListOf<CountDownLatch>()
    private var closed = false

    @Volatile var videoFormat: MediaFormat? = null
    @Volatile var audioFormat: MediaFormat? = null
    /** Asks the encoder for a key frame (so a requested rotation happens right away). */
    @Volatile var requestKeyFrame: () -> Unit = {}

    init {
        // leftovers of a crash can't be opened (no MP4 index), drop them
        dir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
    }

    fun writeVideo(buf: ByteBuffer, info: MediaCodec.BufferInfo) { synchronized(lock) {
        if (closed) return
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (key && (muxer == null || rotateRequested || info.presentationTimeUs - segStartPts >= segmentUs)) {
            if (muxer == null && withAudio && audioFormat == null) {
                // give the microphone a moment to deliver its format; record without sound if it never does
                val now = SystemClock.elapsedRealtime()
                if (waitAudioSince == 0L) waitAudioSince = now
                if (now - waitAudioSince < 3000) return
            }
            closeSegmentLocked()
            openSegmentLocked(info.presentationTimeUs)
        }
        val m = muxer ?: return
        runCatching { m.writeSampleData(videoTrack, buf, info) }.onFailure { Log.w(TAG, "video write", it) }
    } }

    fun writeAudio(buf: ByteBuffer, info: MediaCodec.BufferInfo) { synchronized(lock) {
        val m = muxer ?: return
        if (audioTrack < 0 || info.presentationTimeUs <= lastAudioPts) return
        lastAudioPts = info.presentationTimeUs
        runCatching { m.writeSampleData(audioTrack, buf, info) }.onFailure { Log.w(TAG, "audio write", it) }
    } }

    /** Closes the current segment at the next key frame. The latch opens when it is a finished file. */
    fun requestRotation(): CountDownLatch {
        val latch = CountDownLatch(1)
        synchronized(lock) {
            if (muxer == null || closed) {
                latch.countDown(); return latch
            }
            rotateRequested = true
            rotateWaiters += latch
        }
        requestKeyFrame()
        return latch
    }

    fun close() { synchronized(lock) {
        closeSegmentLocked()
        closed = true
        rotateWaiters.forEach { it.countDown() }
        rotateWaiters.clear()
    } }

    private fun openSegmentLocked(pts: Long) {
        val vf = videoFormat ?: return
        segStartPts = pts
        val f = File(dir, Segments.fileName(System.currentTimeMillis()) + ".tmp")
        val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        videoTrack = m.addTrack(vf)
        val af = audioFormat
        audioTrack = if (withAudio && af != null) m.addTrack(af) else -1
        lastAudioPts = Long.MIN_VALUE
        m.start()
        muxer = m
        tmpFile = f
    }

    private fun closeSegmentLocked() {
        val m = muxer ?: return
        val f = tmpFile
        muxer = null
        tmpFile = null
        val ok = runCatching { m.stop() }.isSuccess
        runCatching { m.release() }
        if (f != null) {
            if (ok) f.renameTo(File(dir, f.name.removeSuffix(".tmp"))) else f.delete()
        }
        rotateRequested = false
        rotateWaiters.forEach { it.countDown() }
        rotateWaiters.clear()
        Segments.expired(Segments.list(dir), System.currentTimeMillis(), keepMs()).forEach { it.file.delete() }
    }

    companion object { private const val TAG = "SegmentWriter" }
}
