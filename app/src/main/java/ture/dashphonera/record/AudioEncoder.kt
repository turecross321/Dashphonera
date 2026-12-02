package ture.dashphonera.record

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Microphone → AAC. The same audio goes into every camera's segments. Timestamps use System.nanoTime, like video. */
class AudioEncoder {
    val sinks = CopyOnWriteArrayList<SegmentWriter>()
    private val record: AudioRecord
    private val codec: MediaCodec
    @Volatile private var running = true
    private var thread: Thread? = null

    init {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        @SuppressLint("MissingPermission")
        val r = AudioRecord(
            MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192) * 2,
        )
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            error("microphone unavailable")
        }
        record = r
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    fun start() {
        codec.start()
        record.startRecording()
        thread = Thread({ loop() }, "audio-enc").apply { start() }
    }

    private fun loop() {
        val info = MediaCodec.BufferInfo()
        val stamp = AudioTimestamp()
        var framesRead = 0L        // frames handed to us so far = position of the next frame we read
        var anchorUs = -1L         // fallback only: for phones that can't give capture timestamps
        var lastPts = -1L
        try {
            while (running) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    buf.clear()
                    val n = record.read(buf, minOf(buf.capacity(), 4096))
                    if (n > 0) {
                        // When was the first sample of this chunk captured? Android knows: a capture timestamp
                        // maps a frame position to System.nanoTime (the clock the video uses too). Working it out
                        // from when *we* read it would be late by however long it waited in the buffer.
                        val pts = if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                            (stamp.nanoTime + (framesRead - stamp.framePosition) * 1_000_000_000L / RATE) / 1000
                        } else {
                            if (anchorUs < 0) anchorUs = System.nanoTime() / 1000 - (n / 2) * 1_000_000L / RATE
                            anchorUs + framesRead * 1_000_000L / RATE
                        }.let { if (it <= lastPts) lastPts + 1 else it }
                        lastPts = pts
                        framesRead += n / 2
                        codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                    } else {
                        codec.queueInputBuffer(inIdx, 0, 0, maxOf(lastPts, 0), 0)
                    }
                }
                drainOutput(info)
            }
        } catch (e: Exception) {
            Log.w("AudioEncoder", "stopped", e)
        }
    }

    private fun drainOutput(info: MediaCodec.BufferInfo) {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    sinks.forEach { it.audioFormat = f }
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        for (s in sinks) {
                            buf.position(info.offset).limit(info.offset + info.size)
                            s.writeAudio(buf, info)
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                }
                else -> return
            }
        }
    }

    fun stop() {
        running = false
        thread?.join(1000)
        runCatching { record.stop() }
        record.release()
        runCatching { codec.stop() }
        codec.release()
    }

    companion object { const val RATE = 48_000 }
}
