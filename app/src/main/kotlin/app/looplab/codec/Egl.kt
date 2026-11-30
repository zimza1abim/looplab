package app.looplab.codec

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

private const val EGL_RECORDABLE_ANDROID = 0x3142

/** One GLES 3 context shared by the video decoder's readback and the video encoder's input. */
class Egl : AutoCloseable {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: EGLContext

    init {
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL을 초기화할 수 없습니다" }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT or EGL14.EGL_WINDOW_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "사용할 수 있는 EGL 설정이 없습니다"
        }
        config = configs[0]!!
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        check(context != EGL14.EGL_NO_CONTEXT) { "GL 컨텍스트를 만들 수 없습니다" }
    }

    fun pbuffer(width: Int, height: Int): EGLSurface =
        EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0,
        ).also { check(it != EGL14.EGL_NO_SURFACE) { "오프스크린 표면을 만들 수 없습니다" } }

    fun window(surface: Surface): EGLSurface =
        EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            .also { check(it != EGL14.EGL_NO_SURFACE) { "인코더 표면을 만들 수 없습니다" } }

    fun makeCurrent(surface: EGLSurface) {
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "GL 컨텍스트를 전환할 수 없습니다" }
    }

    fun swap(surface: EGLSurface, presentationTimeNs: Long) {
        EGLExt.eglPresentationTimeANDROID(display, surface, presentationTimeNs)
        EGL14.eglSwapBuffers(display, surface)
    }

    fun destroy(surface: EGLSurface) {
        EGL14.eglDestroySurface(display, surface)
    }

    override fun close() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }
}

internal val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

internal fun newTexture(target: Int, minFilter: Int = GLES20.GL_LINEAR): Int {
    val id = IntArray(1)
    GLES20.glGenTextures(1, id, 0)
    GLES20.glBindTexture(target, id[0])
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, minFilter)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    return id[0]
}

/**
 * Draws a texture over the whole viewport. Translucent texels are blended onto [background],
 * since neither a video frame nor a readback has anywhere to keep alpha.
 */
internal class Blitter(external: Boolean) {
    private val target = if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
    private val program: Int
    private val aPos: Int
    private val uTex: Int
    private val uFlip: Int
    private val uBg: Int
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0) }

    init {
        val vertex = """
            attribute vec2 aPos;
            uniform mat4 uTex;
            uniform float uFlip;
            varying vec2 vUv;
            void main() {
                vUv = (uTex * vec4(aPos * 0.5 + 0.5, 0.0, 1.0)).xy;
                gl_Position = vec4(aPos.x, aPos.y * uFlip, 0.0, 1.0);
            }
        """
        val sampler = if (external) "samplerExternalOES" else "sampler2D"
        val fragment = """
            ${if (external) "#extension GL_OES_EGL_image_external : require" else ""}
            precision mediump float;
            uniform $sampler sTex;
            uniform vec3 uBg;
            varying vec2 vUv;
            void main() {
                vec4 c = texture2D(sTex, vUv);
                gl_FragColor = vec4(mix(uBg, c.rgb, c.a), 1.0);
            }
        """
        program = GLES20.glCreateProgram()
        for ((type, source) in listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source.trimIndent().trim())
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "셰이더 오류: ${GLES20.glGetShaderInfoLog(shader)}" }
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        uFlip = GLES20.glGetUniformLocation(program, "uFlip")
        uBg = GLES20.glGetUniformLocation(program, "uBg")
    }

    /** [flip] is -1 to turn the image upside down, which is what a top-down pixel buffer needs. */
    fun draw(texture: Int, matrix: FloatArray, flip: Float, background: Int = 0) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniformMatrix4fv(uTex, 1, false, matrix, 0)
        GLES20.glUniform1f(uFlip, flip)
        GLES20.glUniform3f(
            uBg,
            (background shr 16 and 255) / 255f, (background shr 8 and 255) / 255f, (background and 255) / 255f,
        )
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}
