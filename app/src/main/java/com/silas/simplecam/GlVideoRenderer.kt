package com.silas.simplecam

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * UM decoder por camera: o MediaCodec desenha o quadro inteiro (2 lentes empilhadas) numa textura, e a placa de
 * video (OpenGL) recorta a metade de cima e a de baixo e desenha cada uma no seu retangulo, numa TextureView so.
 * Antes eram 2 decoders (um por lente), cada um decodificando o quadro inteiro: o dobro do trabalho, e no Rockchip
 * o decoder de hardware nao aguentava 2 instancias (uma saia verde).
 */
class GlVideoRenderer(private val split: Boolean) : TextureView.SurfaceTextureListener {
    /** Chamado (na thread principal) com a Surface onde o decoder deve desenhar; null = sumiu. */
    var onInput: (Surface?) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("gl-video").also { it.start() }
    private val gl = Handler(thread.looper)

    private var display = EGL14.EGL_NO_DISPLAY
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uTexM = 0
    private var tex = 0
    private var input: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var hasFrame = false
    private var w = 1
    private var h = 1
    private val texM = FloatArray(16)
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** left, top, right, bottom da lente 1 e da lente 2, em pixels da TextureView. */
    @Volatile private var rects = FloatArray(8)

    fun setRects(l1: FloatArray, l2: FloatArray) {
        val r = l1 + l2
        if (r.contentEquals(rects)) return
        rects = r
        gl.post { draw() }
    }

    // ---------------- TextureView ----------------
    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        gl.post {
            try { init(st, width, height) } catch (e: Exception) { Log.e(T, "falha ao iniciar o OpenGL", e) }
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        gl.post { w = maxOf(1, width); h = maxOf(1, height); draw() }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        onInput(null) // o decoder para de desenhar antes de a Surface ir embora
        if (thread.isAlive) {
            val done = CountDownLatch(1)
            gl.post { release(); done.countDown() }
            runCatching { done.await(1500, TimeUnit.MILLISECONDS) }
        }
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    /** Libera tudo e encerra a thread do OpenGL (a tela da camera saiu). */
    fun quit() {
        gl.post { release(); thread.quitSafely() }
    }

    // ---------------- OpenGL ----------------
    private fun init(st: SurfaceTexture, width: Int, height: Int) {
        release()
        w = maxOf(1, width); h = maxOf(1, height)
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(display, ver, 0, ver, 1)) { "eglInitialize" }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, attrs, 0, cfgs, 0, 1, n, 0) && n[0] > 0) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(display, cfgs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        window = EGL14.eglCreateWindowSurface(display, cfgs[0], st, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "eglMakeCurrent" }

        program = buildProgram()
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uTexM = GLES20.glGetUniformLocation(program, "uTexM")

        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val st2 = SurfaceTexture(tex)
        st2.setOnFrameAvailableListener({ onFrame() }, gl)
        input = st2
        hasFrame = false
        val s = Surface(st2)
        inputSurface = s
        main.post { onInput(s) }
        draw()
    }

    private fun onFrame() {
        val st = input ?: return
        if (window == EGL14.EGL_NO_SURFACE) return
        try { st.updateTexImage() } catch (e: Exception) { return }
        hasFrame = true
        draw()
    }

    private fun draw() {
        if (window == EGL14.EGL_NO_SURFACE) return
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 0f) // transparente fora das lentes (varias cameras se sobrepoem)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val st = input
        if (hasFrame && st != null) {
            st.getTransformMatrix(texM)
            GLES20.glUseProgram(program)
            GLES20.glUniformMatrix4fv(uTexM, 1, false, texM, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            val r = rects
            // coordenada de textura t: 1 = topo do quadro. Lente 1 = metade de cima, lente 2 = metade de baixo
            val l1 = floatArrayOf(r[0], r[1], r[2], r[3], if (split) 0.5f else 0f, 1f)
            val l2 = floatArrayOf(r[4], r[5], r[6], r[7], 0f, 0.5f)
            val area1 = (r[2] - r[0]) * (r[3] - r[1])
            val area2 = (r[6] - r[4]) * (r[7] - r[5])
            // a lente maior primeiro: no modo "sobreposta" a pequena fica por cima
            val order = if (!split) listOf(l1) else if (area1 >= area2) listOf(l1, l2) else listOf(l2, l1)
            for (l in order) drawLens(l)
        }
        EGL14.eglSwapBuffers(display, window)
    }

    private fun drawLens(l: FloatArray) {
        val (left, top, right, bottom) = l
        val t0 = l[4]; val t1 = l[5]
        if (right - left < 1f || bottom - top < 1f) return
        val x0 = left / w * 2f - 1f; val x1 = right / w * 2f - 1f
        val y0 = 1f - bottom / h * 2f; val y1 = 1f - top / h * 2f
        quad.clear()
        quad.put(floatArrayOf(x0, y0, 0f, t0, x1, y0, 1f, t0, x0, y1, 0f, t1, x1, y1, 1f, t1))
        quad.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun release() {
        runCatching { inputSurface?.release() }; inputSurface = null
        runCatching { input?.release() }; input = null
        hasFrame = false
        if (display != EGL14.EGL_NO_DISPLAY) {
            if (tex != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(tex), 0) }
            if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            // sem eglTerminate: o display e compartilhado com o renderer das outras cameras
        }
        tex = 0; program = 0
        window = EGL14.EGL_NO_SURFACE; context = EGL14.EGL_NO_CONTEXT; display = EGL14.EGL_NO_DISPLAY
    }

    private fun buildProgram(): Int {
        val vs = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexM;
            varying vec2 vTex;
            void main() { gl_Position = aPos; vTex = (uTexM * aTex).xy; }
        """.trimIndent()
        val fs = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vTex); }
        """.trimIndent()
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    private companion object { const val T = "SimpleCam" }
}
