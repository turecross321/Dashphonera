package ture.dashphonera.record

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ture.dashphonera.Resolution
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt

/**
 * Makes a shareable video from a clip: one camera as it is, picture-in-picture (one camera full, the other small in a
 * corner) or split screen (both cameras, stacked or side by side). Both-camera layouts are decoded, drawn together
 * with OpenGL and encoded again; the sound is copied over unchanged.
 */
object ClipExporter {
    enum class Layout { SINGLE, PIP, SPLIT }
    enum class Corner(val label: String) { TOP_LEFT("Top left"), TOP_RIGHT("Top right"), BOTTOM_LEFT("Bottom left"), BOTTOM_RIGHT("Bottom right") }
    enum class SplitArrangement { STACKED, SIDE_BY_SIDE }
    /** Frame shape for split screen; [ratio] null = keep both pictures whole. */
    enum class SplitAspect(val label: String, val ratio: Float?) {
        ORIGINAL("Original", null), WIDE("16:9", 16f / 9f), TALL("9:16", 9f / 16f), SQUARE("1:1", 1f), PORTRAIT("4:5", 0.8f)
    }

    /** What to make. [speedo]: draw the speedometer (from the clip's GPS speed) into the video. */
    data class Options(
        val layout: Layout,
        val main: Cam = Cam.ROAD,
        val corner: Corner = Corner.TOP_RIGHT,
        val speedo: Boolean = false,
        /** Part of the clip to export, in the player's time (ms); null = from the start / to the end. */
        val inMs: Long? = null,
        val outMs: Long? = null,
        /** Where the speedometer goes (within the big picture; within the whole frame for split screen). */
        val speedoCorner: Corner = Corner.BOTTOM_LEFT,
        val split: SplitArrangement = SplitArrangement.STACKED,
        val splitAspect: SplitAspect = SplitAspect.ORIGINAL,
        /** The minimap (route from the clip's GPS positions), its corner, and whether it follows the car. */
        val minimap: Boolean = false,
        val minimapCorner: Corner = Corner.BOTTOM_RIGHT,
        val minimapFollow: Boolean = true,
        /** Size of the face cam, speedometer and minimap relative to normal (pinch to resize in the player). */
        val faceScale: Float = 1f,
        val speedoScale: Float = 1f,
        val minimapScale: Float = 1f,
    ) {
        val trimmed get() = inMs != null || outMs != null
    }

    /** Returns the finished file. One camera without a speedometer is the clip's own file (nothing to render). */
    suspend fun export(context: Context, clip: Clip, options: Options, onProgress: (Float) -> Unit): File {
        val main = clip.files[options.main] ?: clip.files.values.first()
        val single = options.layout == Layout.SINGLE || clip.files.size < 2
        val speedo = options.speedo && SpeedLog.forClip(clip).isNotEmpty() && clip.startMs.isNotEmpty()
        val route = SpeedLog.forClip(clip).mapNotNull { s -> s.lat?.let { la -> s.lon?.let { lo -> la to lo } } }
        val minimap = options.minimap && route.size >= 2 && clip.startMs.isNotEmpty()
        if (single && !speedo && !minimap && !options.trimmed) return main
        if (minimap) {
            // make sure every map tile is here before rendering (follow mode moves along the whole route)
            withContext(Dispatchers.IO) { Minimap.tilesForExport(route, options.minimapFollow).forEach { (z, x, y) -> MapTiles.fetch(z, x, y) } }
        }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }   // only ever keep the latest export around
        val name = when {
            single -> options.main.key
            options.layout == Layout.PIP -> "pip_${options.main.key}"
            else -> "split"
        } + (if (speedo) "_speed" else "") + (if (minimap) "_map" else "") + (if (options.trimmed) "_${(options.inMs ?: 0) / 1000}s" else "")
        val out = File(dir, "Dashphonera_${clip.id}_$name.mp4")
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            try {
                Compositor(clip, options.copy(layout = if (single) Layout.SINGLE else options.layout, speedo = speedo, minimap = minimap), out, onProgress, ctx).run()
            } catch (e: Throwable) {
                out.delete()
                throw e
            }
        }
        return out
    }

    private class Rect(val x: Int, val y: Int, val w: Int, val h: Int)

    /** The decoding, drawing and encoding. Everything runs on the calling thread (GL context current there). */
    private class Compositor(
        val clip: Clip,
        val options: Options,
        val out: File,
        val onProgress: (Float) -> Unit,
        val job: CoroutineContext,
    ) {
        private val callbacks = HandlerThread("export-frames").apply { start() }
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0

        fun run() {
            val single = options.layout == Layout.SINGLE
            val big = if (options.main in clip.files) options.main else clip.files.keys.first()
            // One camera: it sets the pace. Two: the road camera (higher frame rate) does; the cabin follows.
            val driverCam = if (single) big else if (Cam.ROAD in clip.files) Cam.ROAD else big
            val otherCam = if (single) null else clip.files.keys.first { it != driverCam }
            setupEgl()
            val driver = Source(clip.files.getValue(driverCam), callbacks)
            val other = otherCam?.let { Source(clip.files.getValue(it), callbacks) }
            val sources = buildMap { put(driverCam, driver); if (otherCam != null && other != null) put(otherCam, other) }
            // the chosen part: player time is the road camera's (or the only camera's); convert to the driver's time
            val playerCam = if (Cam.ROAD in clip.files) Cam.ROAD else clip.files.keys.first()
            val toDriverUs = clip.offsetMs(driverCam, playerCam) * 1000
            val otherOffsetUs = otherCam?.let { clip.offsetMs(it, driverCam) * 1000 } ?: 0L
            val inUs = ((options.inMs ?: 0L) * 1000 + toDriverUs).coerceAtLeast(0)
            val outUs = options.outMs?.let { it * 1000 + toDriverUs } ?: Long.MAX_VALUE
            if (inUs > 0) {
                driver.seekTo(inUs)
                other?.seekTo((inUs + otherOffsetUs).coerceAtLeast(0))
            }
            // the same layout the player shows (ClipLayout), at most 1920 px on the long side
            val wantSpeedo = options.speedo && SpeedLog.forClip(clip).isNotEmpty() && clip.startMs[driverCam] != null
            val plan = ClipLayout.compute(options, sources.mapValues { it.value.width to it.value.height }, wantSpeedo, options.minimap)
            fun even16(v: Float) = maxOf(16, (v / 16).roundToInt() * 16)
            val canvasW = even16(if (plan.aspect >= 1f) 1920f else 1920f * plan.aspect)
            val canvasH = even16(canvasW / plan.aspect)
            fun glRect(x: Float, y: Float, w: Float, h: Float) =
                Rect((x * canvasW).roundToInt(), canvasH - ((y + h) * canvasH).roundToInt(), (w * canvasW).roundToInt(), (h * canvasH).roundToInt())

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, canvasW, canvasH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, Resolution.bitrate(canvasW, canvasH, 30))
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val input = encoder.createInputSurface()
            eglSurface = EGL14.eglCreateWindowSurface(display, config, input, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)
            program = linkProgram(VERTEX, FRAGMENT)
            solidProgram = linkProgram(VERTEX_SOLID, FRAGMENT_SOLID)
            driver.start(); other?.start()
            encoder.start()

            // speedometer: drawn with Android's Canvas into a bitmap, uploaded as a texture when the number changes
            val track = if (options.speedo || options.minimap) SpeedLog.forClip(clip) else emptyList()
            val driverStart = clip.startMs[driverCam]
            val speedoRect = if (track.isNotEmpty() && driverStart != null) plan.speedo?.let { glRect(it.x, it.y, it.w, it.h) } else null
            val speedo = speedoRect?.let { BitmapOverlay(it.w) }
            // minimap: the route around the car (or the whole route), redrawn as the car moves
            val route = if (options.minimap) track.mapNotNull { s -> s.lat?.let { la -> s.lon?.let { lo -> la to lo } } } else emptyList()
            val mapRect = if (route.size >= 2 && driverStart != null) plan.minimap?.let { glRect(it.x, it.y, it.w, it.h) } else null
            val mapOverlay = mapRect?.let { BitmapOverlay(it.w) }

            // audio: from the driver's file if it has sound, else from the other one (shifted to line up)
            val audioFile = clip.files.getValue(driverCam).takeIf { hasAudio(it) }
                ?: otherCam?.let { clip.files.getValue(it) }?.takeIf { hasAudio(it) }
            val audioShiftUs = if (otherCam != null && audioFile == clip.files[otherCam]) -clip.offsetMs(otherCam, driverCam) * 1000 else 0L
            val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var videoTrack = -1
            var audioTrack = -1
            var muxing = false
            val info = MediaCodec.BufferInfo()

            fun drainEncoder(endOfStream: Boolean) {
                if (endOfStream) encoder.signalEndOfInputStream()
                while (true) {
                    val idx = encoder.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                    when {
                        idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoTrack = muxer.addTrack(encoder.outputFormat)
                            if (audioFile != null) audioTrack = muxer.addTrack(audioFormat(audioFile))
                            muxer.start(); muxing = true
                        }
                        idx >= 0 -> {
                            val buf = encoder.getOutputBuffer(idx)!!
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && muxing) {
                                buf.position(info.offset).limit(info.offset + info.size)
                                muxer.writeSampleData(videoTrack, buf, info)
                            }
                            encoder.releaseOutputBuffer(idx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                        !endOfStream -> return
                    }
                }
            }

            try {
                val lengthUs = maxOf(1L, minOf(outUs, driver.durationUs) - inUs)
                // the big picture first, the small one (with a thin border) on top
                val order = listOfNotNull(big, otherCam?.takeIf { it != big } ?: driverCam.takeIf { it != big })
                while (true) {
                    job.ensureActive()
                    val t = driver.nextFrame() ?: break
                    if (t > outUs) break
                    other?.showFrameAt(t + otherOffsetUs)
                    if (t < inUs) continue   // decoding up to the start point (from the key frame before it)
                    GLES20.glViewport(0, 0, canvasW, canvasH)
                    GLES20.glClearColor(0f, 0f, 0f, 1f)
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                    for (tile in plan.tiles) {
                        val r = glRect(tile.x, tile.y, tile.w, tile.h)
                        val radius = tile.radius * canvasW
                        if (tile.floating) {
                            // modern face cam: soft shadow, thin light border, rounded corners
                            val shadow = canvasW * 0.012f
                            solidRound(r, radius, Rect(r.x, r.y - (shadow * 0.4f).toInt(), r.w, r.h), shadow * 1.6f, floatArrayOf(0f, 0f, 0f, 0.45f), shadow)
                            val b = maxOf(2f, canvasW / 640f)
                            solidRound(r, radius + b, Rect(r.x - b.toInt(), r.y - b.toInt(), r.w + 2 * b.toInt(), r.h + 2 * b.toInt()), 0f, floatArrayOf(1f, 1f, 1f, 0.85f), 0f)
                        }
                        GLES20.glViewport(r.x, r.y, r.w, r.h)
                        GLES20.glEnable(GLES20.GL_BLEND)
                        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                        sources.getValue(tile.cam).draw(program, tile.cropW, tile.cropH, r, radius)
                        GLES20.glDisable(GLES20.GL_BLEND)
                    }
                    if (speedo != null && speedoRect != null && driverStart != null) {
                        val kmh = SpeedLog.speedAt(track, driverStart + t / 1000)
                        speedo.draw(speedoRect, kmh?.roundToInt()) { c, px -> Speedo.draw(c, 0f, 0f, px, kmh) }
                    }
                    if (mapOverlay != null && mapRect != null && driverStart != null) {
                        val at = SpeedLog.positionAt(track, driverStart + t / 1000)
                        val key = at?.let { (it.first * 2e5).roundToInt() to (it.second * 2e5).roundToInt() }
                        val shadow = canvasW * 0.01f
                        solidRound(mapRect, mapRect.w * 0.14f, Rect(mapRect.x, mapRect.y - (shadow * 0.4f).toInt(), mapRect.w, mapRect.h), shadow * 1.6f, floatArrayOf(0f, 0f, 0f, 0.45f), shadow)
                        mapOverlay.draw(mapRect, key) { c, px -> Minimap.draw(c, px, route, at, options.minimapFollow) }
                    }
                    EGLExt.eglPresentationTimeANDROID(display, eglSurface, (t - inUs) * 1000)
                    EGL14.eglSwapBuffers(display, eglSurface)
                    drainEncoder(false)
                    onProgress(((t - inUs).toFloat() / lengthUs).coerceIn(0f, 0.99f))
                }
                drainEncoder(true)
                if (audioFile != null && muxing) copyAudio(audioFile, muxer, audioTrack, audioShiftUs, inUs, outUs)
                onProgress(1f)
            } finally {
                runCatching { if (muxing) muxer.stop() }
                runCatching { muxer.release() }
                runCatching { encoder.stop() }; runCatching { encoder.release() }
                driver.release(); other?.release()
                speedo?.release()
                mapOverlay?.release()
                input.release()
                releaseEgl()
                callbacks.quitSafely()
            }
        }

        /** Something drawn with Android's Canvas (speedometer, minimap) as a GL texture, redrawn only when [key] changes. */
        private inner class BitmapOverlay(val px: Int) {
            private val bitmap = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888)
            private val canvas = android.graphics.Canvas(bitmap)
            private val tex = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
            private val prog = linkProgram(VERTEX_2D, FRAGMENT_2D)
            private var shown: Any? = Unit

            init {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }

            fun draw(r: Rect, key: Any?, paint: (android.graphics.Canvas, Float) -> Unit) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                if (key != shown) {
                    shown = key
                    bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
                    paint(canvas, px.toFloat())
                    android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                }
                GLES20.glViewport(r.x, r.y, r.w, r.h)
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)   // bitmaps are premultiplied
                GLES20.glUseProgram(prog)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                val aPos = GLES20.glGetAttribLocation(prog, "aPos")
                val aTex = GLES20.glGetAttribLocation(prog, "aTex")
                QUAD.position(0)
                GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, QUAD)
                GLES20.glEnableVertexAttribArray(aPos)
                QUAD.position(2)
                GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, QUAD)
                GLES20.glEnableVertexAttribArray(aTex)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glDisable(GLES20.GL_BLEND)
            }

            fun release() {
                GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
                bitmap.recycle()
            }
        }

        private var solidProgram = 0

        /**
         * A rounded rectangle [shape] in one colour, drawn inside [area] (which must be big enough for [extra] px of
         * soft edge): used for the face cam's shadow ([soft] > 0) and border.
         */
        private fun solidRound(shape: Rect, radius: Float, area: Rect, soft: Float, rgba: FloatArray, extra: Float) {
            val pad = (soft + extra + 2).toInt()
            GLES20.glViewport(area.x - pad, area.y - pad, area.w + 2 * pad, area.h + 2 * pad)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glUseProgram(solidProgram)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(solidProgram, "uRect"), area.x.toFloat(), area.y.toFloat(), area.w.toFloat(), area.h.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(solidProgram, "uRadius"), radius)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(solidProgram, "uSoft"), soft)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(solidProgram, "uColor"), rgba[0], rgba[1], rgba[2], rgba[3])
            val aPos = GLES20.glGetAttribLocation(solidProgram, "aPos")
            QUAD.position(0)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, QUAD)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        private fun hasAudio(f: File) = runCatching {
            val ex = MediaExtractor(); ex.setDataSource(f.path)
            try { (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") } } finally { ex.release() }
        }.getOrDefault(false)

        private fun audioFormat(f: File): MediaFormat {
            val ex = MediaExtractor(); ex.setDataSource(f.path)
            try {
                val i = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
                return ex.getTrackFormat(i)
            } finally { ex.release() }
        }

        /** Copies the sound between [fromUs] and [toUs] (driver time); [shiftUs] turns the file's time into driver time. */
        private fun copyAudio(f: File, muxer: MediaMuxer, track: Int, shiftUs: Long, fromUs: Long, toUs: Long) {
            val ex = MediaExtractor(); ex.setDataSource(f.path)
            try {
                val i = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
                ex.selectTrack(i)
                if (fromUs > 0) ex.seekTo((fromUs - shiftUs).coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val buf = ByteBuffer.allocateDirect(256 * 1024)
                val info = MediaCodec.BufferInfo()
                var last = -1L
                while (true) {
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    val driverTime = ex.sampleTime + shiftUs
                    if (driverTime > toUs) break
                    val pts = driverTime - fromUs
                    if (pts >= 0 && pts > last) {
                        info.set(0, size, pts, 0)
                        muxer.writeSampleData(track, buf, info)
                        last = pts
                    }
                    ex.advance()
                }
            } finally { ex.release() }
        }

        private lateinit var config: EGLConfig

        private fun setupEgl() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142, 1, EGL14.EGL_NONE,
            ), 0, configs, 0, 1, num, 0)
            check(num[0] > 0) { "eglChooseConfig" }
            config = configs[0]!!
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            // a tiny offscreen surface so textures can be made before the encoder exists
            val pb = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, pb, pb, context)
        }

        private fun releaseEgl() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }

        private fun linkProgram(vertex: String, fragment: String): Int {
            fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vertex))
                GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
                GLES20.glLinkProgram(it)
            }
        }
    }

    /** One video file decoded into a GL texture, frame by frame on request. */
    private class Source(file: File, callbacks: HandlerThread) {
        private val extractor = MediaExtractor().apply { setDataSource(file.path) }
        private val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        private val format = extractor.getTrackFormat(track).also { extractor.selectTrack(track) }
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        private val texId = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        private val texture = SurfaceTexture(texId)
        private val surface = Surface(texture)
        private val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        private val lock = Object()
        private var frameReady = false
        private var inputDone = false
        private var outputDone = false
        private var hasFrame = false
        private val info = MediaCodec.BufferInfo()
        private var pendingIndex = -1
        private var pendingPts = 0L
        private val stMatrix = FloatArray(16)

        init {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            texture.setOnFrameAvailableListener({ synchronized(lock) { frameReady = true; lock.notifyAll() } }, Handler(callbacks.looper))
            decoder.configure(format, surface, null, 0)
        }

        fun start() = decoder.start()

        /** Starts decoding from the key frame at or before [us] (call before [start]). */
        fun seekTo(us: Long) = extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        private fun feed() {
            if (inputDone) return
            val idx = decoder.dequeueInputBuffer(0)
            if (idx < 0) return
            val size = extractor.readSampleData(decoder.getInputBuffer(idx)!!, 0)
            if (size < 0) {
                decoder.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
            } else {
                decoder.queueInputBuffer(idx, 0, size, extractor.sampleTime, 0); extractor.advance()
            }
        }

        /** Waits for the next decoded frame (without showing it). False at the end of the video. */
        private fun peek(): Boolean {
            if (pendingIndex >= 0) return true
            while (!outputDone) {
                feed()
                val idx = decoder.dequeueOutputBuffer(info, 5_000)
                if (idx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (info.size > 0 || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0) {
                        pendingIndex = idx; pendingPts = info.presentationTimeUs; return true
                    }
                    decoder.releaseOutputBuffer(idx, false)
                }
            }
            return false
        }

        private fun showPending() {
            synchronized(lock) { frameReady = false }
            decoder.releaseOutputBuffer(pendingIndex, true)
            pendingIndex = -1
            synchronized(lock) {
                val until = System.currentTimeMillis() + 2500
                while (!frameReady) {
                    val left = until - System.currentTimeMillis()
                    check(left > 0) { "video decoder stalled" }
                    lock.wait(left)
                }
            }
            texture.updateTexImage()
            texture.getTransformMatrix(stMatrix)
            hasFrame = true
        }

        /** Shows the next frame; returns its time (µs) or null at the end. */
        fun nextFrame(): Long? {
            if (!peek()) return null
            val t = pendingPts
            showPending()
            return t
        }

        /** Shows the latest frame at or before [tUs] (keeps the current one if none is due yet). */
        fun showFrameAt(tUs: Long) {
            while (peek() && pendingPts <= tUs) showPending()
        }

        /** Draws the current frame into the viewport, showing the middle [cropW] x [cropH] of it, rounded by [radius] px. */
        fun draw(program: Int, cropW: Float = 1f, cropH: Float = 1f, rect: Rect? = null, radius: Float = 0f) {
            if (!hasFrame) return
            GLES20.glUseProgram(program)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uCrop"), cropW, cropH, (1f - cropW) / 2f, (1f - cropH) / 2f)
            if (rect != null) GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uRect"), rect.x.toFloat(), rect.y.toFloat(), rect.w.toFloat(), rect.h.toFloat())
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uRadius"), if (rect != null) radius else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aTex = GLES20.glGetAttribLocation(program, "aTex")
            QUAD.position(0)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, QUAD)
            GLES20.glEnableVertexAttribArray(aPos)
            QUAD.position(2)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, QUAD)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }

        fun release() {
            runCatching { decoder.stop() }; runCatching { decoder.release() }
            extractor.release()
            surface.release(); texture.release()
        }
    }

    private val QUAD: FloatBuffer = floatArrayOf(
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f,
    ).let { ByteBuffer.allocateDirect(it.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(it).apply { position(0) } }

    private const val VERTEX = """
        uniform mat4 uTex;
        uniform vec4 uCrop;   // xy: part of the picture shown, zw: where that part starts
        attribute vec4 aPos;
        attribute vec4 aTex;
        varying vec2 vTex;
        void main() { gl_Position = aPos; vTex = (uTex * vec4(aTex.xy * uCrop.xy + uCrop.zw, 0.0, 1.0)).xy; }
    """
    // a rounded rectangle in one colour, with an optional soft (blurred) edge; uRect in window pixels
    private const val VERTEX_SOLID = """
        attribute vec4 aPos;
        void main() { gl_Position = aPos; }
    """
    private const val FRAGMENT_SOLID = """
        precision mediump float;
        uniform vec4 uRect;
        uniform float uRadius;
        uniform float uSoft;
        uniform vec4 uColor;
        void main() {
            vec2 hs = uRect.zw * 0.5;
            vec2 p = gl_FragCoord.xy - (uRect.xy + hs);
            vec2 q = abs(p) - hs + vec2(uRadius);
            float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
            float a = 1.0 - smoothstep(-0.5, 0.5 + uSoft, d);
            gl_FragColor = vec4(uColor.rgb * uColor.a * a, uColor.a * a);
        }
    """
    // plain 2D texture (the speedometer bitmap; flipped because bitmaps start at the top)
    private const val VERTEX_2D = """
        attribute vec4 aPos;
        attribute vec4 aTex;
        varying vec2 vTex;
        void main() { gl_Position = aPos; vTex = vec2(aTex.x, 1.0 - aTex.y); }
    """
    private const val FRAGMENT_2D = """
        precision mediump float;
        varying vec2 vTex;
        uniform sampler2D sTex;
        void main() { gl_FragColor = texture2D(sTex, vTex); }
    """
    private const val FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vTex;
        uniform samplerExternalOES sTex;
        uniform vec4 uRect;     // the tile in window pixels (for rounded corners)
        uniform float uRadius;  // 0 = square corners
        void main() {
            vec4 c = texture2D(sTex, vTex);
            float a = 1.0;
            if (uRadius > 0.0) {
                vec2 hs = uRect.zw * 0.5;
                vec2 p = gl_FragCoord.xy - (uRect.xy + hs);
                vec2 q = abs(p) - hs + vec2(uRadius);
                float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
                a = 1.0 - smoothstep(-0.5, 0.5, d);
            }
            gl_FragColor = vec4(c.rgb * a, a);
        }
    """
}
