package ture.dashphonera.record

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One camera's frames → OpenGL → the video encoder, and the same frame to every live view (phone, car) that wants
 * this camera. Live views come and go without touching the camera session, so recording never stutters.
 *
 * The texture arrives already upright for a phone held in portrait (the camera service does that for SurfaceTextures).
 * Here it is turned a further [rotation] degrees clockwise for how the phone is mounted, and un-mirrored if
 * [unmirror], so the files are upright and need no rotation flag. [outWidth]x[outHeight] must match the turned picture.
 */
class CameraRenderer(
    private val cam: Cam,
    private val srcWidth: Int,
    private val srcHeight: Int,
    private val rotation: Int,
    private val unmirror: Boolean,
    private val encoderSurface: Surface,
    private val outWidth: Int,
    private val outHeight: Int,
    /** Camera frame timestamp (ns) → System.nanoTime clock, so video lines up with the audio. */
    private val toPtsNs: (Long) -> Long,
) {
    private val thread = HandlerThread("gl-${cam.key}").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private lateinit var config: EGLConfig
    private var encEgl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texId = 0
    private lateinit var surfaceTexture: SurfaceTexture
    private lateinit var cameraSurface: Surface
    private val stMatrix = FloatArray(16)
    private val mvp = FloatArray(16)
    private var lastPts = 0L
    private var loggedMatrix = false
    @Volatile private var released = false

    private class Preview(val target: PreviewHub.Target, val egl: EGLSurface)
    private val previews = HashMap<String, Preview>()

    private val hubListener: () -> Unit = { onGl(wait = true) { reconcilePreviews() } }

    private val quad: FloatBuffer = floatArrayOf(
        // x, y, u, v
        -1f, -1f, 0f, 0f,
        1f, -1f, 1f, 0f,
        -1f, 1f, 0f, 1f,
        1f, 1f, 1f, 1f,
    ).let { ByteBuffer.allocateDirect(it.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(it).apply { position(0) } }

    /** Sets everything up and returns the Surface the camera should fill. */
    fun start(): Surface {
        onGl(wait = true) {
            setupEgl()
            setupGl()
            surfaceTexture = SurfaceTexture(texId).apply {
                setDefaultBufferSize(srcWidth, srcHeight)
                setOnFrameAvailableListener({ onFrame() }, handler)
            }
            cameraSurface = Surface(surfaceTexture)
            reconcilePreviews()
        }
        PreviewHub.addListener(hubListener)
        return cameraSurface
    }

    fun release() {
        PreviewHub.removeListener(hubListener)
        onGl(wait = true) {
            released = true
            previews.keys.toList().forEach { dropPreview(it) }
            runCatching { surfaceTexture.release() }
            runCatching { cameraSurface.release() }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, encEgl)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        thread.quitSafely()
    }

    private fun onGl(wait: Boolean, block: () -> Unit) {
        if (Looper.myLooper() == thread.looper) { block(); return }
        val latch = CountDownLatch(1)
        val posted = handler.post {
            try { block() } catch (e: Exception) { Log.w(TAG, "gl task", e) } finally { latch.countDown() }
        }
        if (wait && posted) latch.await(2, TimeUnit.SECONDS)
    }

    private fun setupEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "eglChooseConfig" }
        config = configs[0]!!
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        encEgl = EGL14.eglCreateWindowSurface(display, config, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(encEgl != EGL14.EGL_NO_SURFACE) { "encoder surface" }
        EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
    }

    private fun setupGl() {
        program = linkProgram(VERTEX, FRAGMENT)
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        texId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        // negative angle = clockwise on screen; the mirror (if any) is undone before turning
        val rot = FloatArray(16)
        Matrix.setRotateM(rot, 0, -rotation.toFloat(), 0f, 0f, 1f)
        val flip = FloatArray(16)
        Matrix.setIdentityM(flip, 0)
        if (unmirror) Matrix.scaleM(flip, 0, -1f, 1f, 1f)
        Matrix.multiplyMM(mvp, 0, rot, 0, flip, 0)
    }

    /** Frames drawn so far and the time spent drawing them (for the performance readout). */
    @Volatile var framesDrawn = 0L
        private set
    @Volatile var drawNanos = 0L
        private set

    private fun onFrame() {
        if (released) return
        val began = System.nanoTime()
        try {
            EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)
            if (!loggedMatrix) {
                loggedMatrix = true
                Log.i(TAG, "${cam.key}: stream ${srcWidth}x$srcHeight -> out ${outWidth}x$outHeight, turn $rotation, " +
                    "unmirror $unmirror, texture matrix ${stMatrix.joinToString(",") { "%.2f".format(it) }}")
            }
            var pts = toPtsNs(surfaceTexture.timestamp)
            if (pts <= lastPts) pts = lastPts + 1000
            lastPts = pts

            GLES20.glViewport(0, 0, outWidth, outHeight)
            draw()
            EGLExt.eglPresentationTimeANDROID(display, encEgl, pts)
            EGL14.eglSwapBuffers(display, encEgl)

            val broken = mutableListOf<String>()
            for ((key, p) in previews) {
                if (!EGL14.eglMakeCurrent(display, p.egl, p.egl, context)) { broken += key; continue }
                GLES20.glViewport(0, 0, p.target.width, p.target.height)
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                letterbox(p.target.width, p.target.height)
                draw()
                if (!EGL14.eglSwapBuffers(display, p.egl)) broken += key
            }
            broken.forEach { dropPreview(it) }
            framesDrawn++
            drawNanos += System.nanoTime() - began
        } catch (e: Exception) {
            Log.w(TAG, "frame", e)
        }
    }

    private fun letterbox(w: Int, h: Int) {
        val content = outWidth.toFloat() / outHeight
        val target = w.toFloat() / h
        if (target > content) {
            val vw = (h * content).toInt()
            GLES20.glViewport((w - vw) / 2, 0, vw, h)
        } else {
            val vh = (w / content).toInt()
            GLES20.glViewport(0, (h - vh) / 2, w, vh)
        }
    }

    private fun draw() {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        val aPos = GLES20.glGetAttribLocation(program, "aPos")
        val aTex = GLES20.glGetAttribLocation(program, "aTex")
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, stMatrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Brings our EGL surfaces in line with what PreviewHub wants for this camera. Runs on the GL thread. */
    private fun reconcilePreviews() {
        if (released || display == EGL14.EGL_NO_DISPLAY) return
        val wanted = PreviewHub.snapshot().filterValues { it.cam == cam }
        for (key in previews.keys.toList()) {
            val have = previews[key]!!.target
            val want = wanted[key]
            if (want == null || want.surface !== have.surface) dropPreview(key)
            else if (want != have) previews[key] = Preview(want, previews[key]!!.egl)   // size change only
        }
        for ((key, t) in wanted) {
            if (key in previews || !t.surface.isValid) continue
            val egl = runCatching {
                EGL14.eglCreateWindowSurface(display, config, t.surface, intArrayOf(EGL14.EGL_NONE), 0)
            }.getOrNull()
            if (egl == null || egl == EGL14.EGL_NO_SURFACE) { Log.w(TAG, "can't draw to preview $key"); continue }
            EGL14.eglMakeCurrent(display, egl, egl, context)
            EGL14.eglSwapInterval(display, 0)   // a slow screen must never hold up the recording
            previews[key] = Preview(t, egl)
        }
        EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
    }

    private fun dropPreview(key: String) {
        val p = previews.remove(key) ?: return
        // not current while destroying, so the window is let go right away (it may go to a video player next)
        EGL14.eglMakeCurrent(display, encEgl, encEgl, context)
        EGL14.eglDestroySurface(display, p.egl)
    }

    private fun linkProgram(vs: String, fs: String): Int {
        fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src)
            GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(it)
        }
    }

    companion object {
        private const val TAG = "CameraRenderer"
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val VERTEX = """
            uniform mat4 uMvp;
            uniform mat4 uTex;
            attribute vec4 aPos;
            attribute vec4 aTex;
            varying vec2 vTex;
            void main() {
                gl_Position = uMvp * aPos;
                vTex = (uTex * aTex).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vTex); }
        """
    }
}
