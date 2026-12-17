package org.oceanlive.nova.dashcam

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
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
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * The camera's frames go into a texture in Nova's own process ([texture], like any camera preview) and Nova draws
 * them into the encoder's input surface with the GPU ([draw]). On the ICC the camera service is not allowed to talk
 * to the video encoder directly (SELinux: cameraserver -> mediacodec is denied, which ended every MediaRecorder
 * session with camera error 4); this way only Nova talks to each of them.
 *
 * Every call must come from the one thread that made it (the dashcam's thread).
 */
class GlCamera(width: Int, height: Int) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private lateinit var config: EGLConfig
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var texId = 0
    val texture: SurfaceTexture
    private val matrix = FloatArray(16)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(QUAD).also { it.position(0) }

    init {
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "EGL init failed" }
        // Anything failing after eglInitialize tears down what was made, so a retry every 15 s leaks nothing.
        var tex: SurfaceTexture? = null
        try {
            val attrs = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "No recordable EGL config" }
            config = configs[0]!!
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "No EGL context" }
            pbuffer = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(pbuffer != EGL14.EGL_NO_SURFACE) { "No EGL pbuffer" }
            check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)) { "EGL makeCurrent failed" }
            program = link(VERTEX, FRAGMENT)
            val t = IntArray(1); GLES20.glGenTextures(1, t, 0); texId = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            tex = SurfaceTexture(texId).apply { setDefaultBufferSize(width, height) }
        } catch (t: Throwable) {
            if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (pbuffer != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, pbuffer)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread(); EGL14.eglTerminate(display)
            throw t
        }
        texture = tex!!
    }

    /** An EGL surface that draws into [encoderInput]. */
    fun windowSurface(encoderInput: Surface): EGLSurface {
        val s = EGL14.eglCreateWindowSurface(display, config, encoderInput, intArrayOf(EGL14.EGL_NONE), 0)
        check(s != EGL14.EGL_NO_SURFACE) { "Can't draw into the encoder" }
        return s
    }

    fun releaseSurface(s: EGLSurface) {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        EGL14.eglDestroySurface(display, s)
    }

    /** Takes the newest camera frame into the texture; returns its time in ns (0 if the camera gives none). */
    fun latch(): Long {
        EGL14.eglMakeCurrent(display, pbuffer, pbuffer, context)
        texture.updateTexImage()
        texture.getTransformMatrix(matrix)
        return texture.timestamp
    }

    /** Draws the latched frame into [target] with presentation time [ptsNs]. */
    fun draw(target: EGLSurface, width: Int, height: Int, ptsNs: Long) {
        EGL14.eglMakeCurrent(display, target, target, context)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPos"); val uv = GLES20.glGetAttribLocation(program, "aUv")
        quad.position(0); GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(pos)
        quad.position(2); GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uTex"), 1, false, matrix, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGLExt.eglPresentationTimeANDROID(display, target, ptsNs)
        EGL14.eglSwapBuffers(display, target)
    }

    fun release() {
        runCatching { texture.release() }
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        runCatching { GLES20.glDeleteProgram(program) }
        EGL14.eglDestroySurface(display, pbuffer)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
    }

    private fun link(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
            val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(it)}" }
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program: ${GLES20.glGetProgramInfoLog(p)}" }
        return p
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private val QUAD = floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)
        private const val VERTEX = "attribute vec4 aPos; attribute vec4 aUv; uniform mat4 uTex; varying vec2 vUv;\n" +
            "void main() { gl_Position = aPos; vUv = (uTex * aUv).xy; }"
        private const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;\n" +
            "varying vec2 vUv; uniform samplerExternalOES sTex; void main() { gl_FragColor = texture2D(sTex, vUv); }"
    }
}

/**
 * One clip: an H.264 encoder fed through its input surface, written by MediaMuxer to [fd]. [drain] after each frame;
 * [finish] ends the file and says whether it holds any video.
 */
class ClipEncoder(val width: Int, val height: Int, bitrate: Int, fd: FileDescriptor) {
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    var samples = 0; private set
    val input: Surface

    init {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        var m: MediaMuxer? = null; var sf: Surface? = null
        try {
            m = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            sf = codec.createInputSurface()
            codec.start()
        } catch (t: Throwable) {
            runCatching { codec.release() }; runCatching { sf?.release() }; runCatching { m?.release() }; throw t
        }
        muxer = m; input = sf
    }

    /** Writes what the encoder has ready; with [end], waits (up to about 2 s) for the end of the stream. */
    fun drain(end: Boolean) {
        var idle = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> { if (!end || ++idle > 200) return }
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { if (track < 0) { track = muxer.addTrack(codec.outputFormat); muxer.start() } }
                i >= 0 -> {
                    val buf = codec.getOutputBuffer(i)
                    if (buf != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && track >= 0) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info); samples++
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    /** Ends the clip; true if the file holds video. */
    fun finish(): Boolean {
        runCatching { codec.signalEndOfInputStream(); drain(true) }
        runCatching { codec.stop() }; runCatching { codec.release() }; runCatching { input.release() }
        val ok = samples > 0 && track >= 0 && runCatching { muxer.stop() }.isSuccess
        runCatching { muxer.release() }
        return ok
    }
}
