package ture.dashphonera.record

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.system.Os
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ture.dashphonera.DashState
import ture.dashphonera.DashphoneraApp
import ture.dashphonera.Settings
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Save the last N minutes": joins the buffer segments into one MP4 per camera, trimmed to the exact length.
 * Progress is in [DashState.saveProgress]; [cancel] stops a save and removes what it had written.
 */
object ClipSaver {
    private val mutex = Mutex()
    @Volatile private var job: Job? = null
    @Volatile private var cancelled = false

    /** Starts saving the last [minutes] minutes in the background (default: the length used last time). */
    fun start(context: Context, minutes: Int = Settings(context).defaultSaveMinutes, remember: Boolean = true): Job? {
        if (DashState.saving.value) return null
        val app = context.applicationContext
        if (remember) Settings(app).defaultSaveMinutes = minutes   // the Save button keeps the length used last
        return DashphoneraApp.scope.launch { save(app, minutes) }.also { job = it }
    }

    /** Saves everything recorded since [sinceMs] (a manual recording) as one clip. */
    fun startManual(context: Context, sinceMs: Long): Job {
        val app = context.applicationContext
        return DashphoneraApp.scope.launch { save(app, Settings(app).defaultSaveMinutes, sinceMs) }.also { job = it }
    }

    fun cancel() {
        cancelled = true
        job?.cancel()
    }

    private class Cancelled : Exception()

    suspend fun save(context: Context, minutes: Int = Settings(context).defaultSaveMinutes, sinceMs: Long? = null): Clip? = mutex.withLock {
        withContext(Dispatchers.IO) {
            cancelled = false
            DashState.saving.value = true
            DashState.savingManual.value = sinceMs != null
            DashState.saveProgress.value = 0f
            try {
                saveNow(context.applicationContext, minutes.coerceIn(1, Settings(context).bufferMinutes), sinceMs)
            } catch (e: Cancelled) {
                DashState.messages.tryEmit("Saving cancelled")
                null
            } catch (e: CancellationException) {
                DashState.messages.tryEmit("Saving cancelled")
                null
            } catch (e: Exception) {
                Log.e(TAG, "save failed", e)
                DashState.messages.tryEmit("Saving failed: ${e.message}")
                null
            } finally {
                DashState.saving.value = false
                DashState.saveProgress.value = null
            }
        }
    }

    private fun videoSize(f: File): Pair<Int, Int>? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(f.path)
            (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                .first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
                .let { it.getInteger(MediaFormat.KEY_WIDTH) to it.getInteger(MediaFormat.KEY_HEIGHT) }
        } finally { ex.release() }
    }.getOrNull()

    private fun checkCancelled() { if (cancelled) throw Cancelled() }

    private fun saveNow(context: Context, minutes: Int, sinceMs: Long?): Clip? {
        // close the segments being written right now, so the clip runs up to this moment
        DashState.recorder?.finishCurrentSegments(5000)
        checkCancelled()

        val byCam = Cam.entries.associateWith { Segments.list(Storage.bufferDir(context, it)) }
        // a manual recording runs from when it was started up to the newest footage; otherwise the last N minutes
        val lengthMs = if (sinceMs != null) {
            ((byCam.values.flatten().maxOfOrNull { it.endMs } ?: sinceMs) - sinceMs).coerceAtLeast(1000)
        } else minutes * 60_000L
        val (cutoff, picked) = Segments.forClip(byCam, lengthMs) ?: run {
            DashState.messages.tryEmit("Nothing recorded yet")
            return null
        }

        // Only pieces with the same picture size can be joined (settings may have changed in between):
        // keep the newest run of same-size pieces.
        val chosen = picked.mapValues { (_, list) ->
            val newest = list.lastOrNull()?.let { videoSize(it.file) }
            list.takeLastWhile { videoSize(it.file) == newest }
        }.filterValues { it.isNotEmpty() }

        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val clipsDir = Storage.clipsDir(context)
        // Hard-link the segments first: the buffer may delete them while we are still copying.
        val pending = File(clipsDir, ".pending_$stamp")
        val out = File(clipsDir, stamp)
        var done = false
        try {
            val linked = chosen.mapValues { (cam, list) ->
                list.map { s ->
                    val dst = File(pending, "${cam.key}/${s.file.name}").apply { parentFile!!.mkdirs() }
                    try { Os.link(s.file.path, dst.path) } catch (e: Exception) { s.file.copyTo(dst, overwrite = true) }
                    s.copy(file = dst)
                }
            }
            out.mkdirs()
            val total = linked.values.sumOf { it.size }.coerceAtLeast(1)
            var finished = 0
            // when each file's first frame was filmed, so the players and exporter can line the cameras up
            val starts = linked.mapNotNull { (cam, list) ->
                val before = finished
                val start = join(list, cutoff, File(out, "${cam.key}.mp4")) { segDone ->
                    DashState.saveProgress.value = ((before + segDone) / total).coerceIn(0f, 1f)
                }
                finished += list.size
                start?.let { cam to it }
            }
            ClipStore.writeStarts(out, starts.toMap())
            SpeedLog.saveForClip(context, out, cutoff - 3000, cutoff + lengthMs + 3000)
            done = true
        } finally {
            pending.deleteRecursively()
            if (!done) out.deleteRecursively()   // cancelled or failed: no half clip left behind
        }
        if (out.listFiles().orEmpty().none { it.name.endsWith(".mp4") }) {
            out.deleteRecursively()
            DashState.messages.tryEmit("Saving failed: no usable footage")
            return null
        }
        ClipStore.refresh(context)
        DashState.messages.tryEmit(
            if (sinceMs != null) "Saved the recording (${formatDuration(lengthMs)})"
            else if (minutes == 1) "Saved the last minute" else "Saved the last $minutes minutes")
        return ClipStore.clips.value.firstOrNull { it.dir == out }
    }

    /**
     * Copies the samples of [segments] one after another into [out] (no re-encoding). The first segment is trimmed to
     * start at the first key frame after [cutoffMs]. Time stamps are renumbered so the parts follow each other even
     * when they come from different drives.
     */
    /** Returns the wall-clock time (ms) of the output's first frame, or null if nothing was written. */
    private fun join(segments: List<Segment>, cutoffMs: Long, out: File, onProgress: (Float) -> Unit): Long? {
        var startWall: Long? = null
        var muxer: MediaMuxer? = null
        var outVideo = -1
        var outAudio = -1
        val lastOut = HashMap<Int, Long>()
        var offsetUs = 0L
        val buf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        try {
            for ((segIndex, seg) in segments.withIndex()) {
                val segUs = maxOf(1L, (seg.endMs - seg.startMs) * 1000)
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(seg.file.path)
                } catch (e: Exception) {
                    Log.w(TAG, "skipping unreadable ${seg.file.name}", e); ex.release(); continue
                }
                var vIdx = -1
                var aIdx = -1
                for (i in 0 until ex.trackCount) {
                    val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && vIdx < 0) vIdx = i
                    if (mime.startsWith("audio/") && aIdx < 0) aIdx = i
                }
                if (vIdx < 0) { ex.release(); continue }
                if (muxer == null) {
                    muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    outVideo = muxer.addTrack(ex.getTrackFormat(vIdx))
                    if (aIdx >= 0) outAudio = muxer.addTrack(ex.getTrackFormat(aIdx))
                    muxer.start()
                }
                ex.selectTrack(vIdx)
                val useAudio = aIdx >= 0 && outAudio >= 0
                if (useAudio) ex.selectTrack(aIdx)

                val skipUs = if (cutoffMs > seg.startMs) (cutoffMs - seg.startMs) * 1000 else 0L
                var base = -1L
                var started = skipUs == 0L
                var shift = 0L
                var maxOut = offsetUs
                while (true) {
                    val track = ex.sampleTrackIndex
                    if (track < 0) break
                    val pts = ex.sampleTime
                    if (base < 0) base = pts
                    val rel = pts - base
                    val isVideo = track == vIdx
                    val sync = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    if (!started) {
                        if (isVideo && sync && rel >= skipUs) { started = true; shift = rel } else { ex.advance(); continue }
                    }
                    if (rel < shift) { ex.advance(); continue }   // sound from before the first picture
                    if (startWall == null && isVideo) startWall = seg.startMs + rel / 1000   // the output's time 0
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    if (cancelled) throw Cancelled()
                    onProgress(segIndex + (rel.toFloat() / segUs).coerceIn(0f, 1f))
                    val outTrack = if (isVideo) outVideo else outAudio
                    var outPts = offsetUs + rel - shift
                    lastOut[outTrack]?.let { if (outPts <= it) outPts = it + 1 }
                    lastOut[outTrack] = outPts
                    info.set(0, size, outPts, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(outTrack, buf, info)
                    if (outPts > maxOut) maxOut = outPts
                    ex.advance()
                }
                ex.release()
                offsetUs = maxOut + 33_000
            }
        } finally {
            muxer?.let { m ->
                val ok = runCatching { m.stop() }.isSuccess
                runCatching { m.release() }
                if (!ok) { out.delete(); startWall = null }
            }
        }
        return startWall
    }

    private const val TAG = "ClipSaver"
}
