package com.magd.tanweer.ui.components

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * A single lightweight OpenGL ES 2.0 aurora layer for the attendance hero.
 * It is decorative only; the Compose Canvas underneath is the guaranteed fallback.
 */
class AttendanceOpenGlAuraView(context: Context) : GLSurfaceView(context) {
    private val auraRenderer = AttendanceAuraRenderer()

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderMediaOverlay(true)
        setRenderer(auraRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        preserveEGLContextOnPause = false
    }
}

private class AttendanceAuraRenderer : GLSurfaceView.Renderer {
    private var program = 0
    private var timeHandle = -1
    private var resolutionHandle = -1
    private var startNanos = 0L
    private var width = 1
    private var height = 1

    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(
                -1f, -1f,
                 1f, -1f,
                -1f,  1f,
                 1f,  1f
            ))
            position(0)
        }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        try {
            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            timeHandle = GLES20.glGetUniformLocation(program, "uTime")
            resolutionHandle = GLES20.glGetUniformLocation(program, "uResolution")
            startNanos = System.nanoTime()
        } catch (_: RuntimeException) {
            // Leave the surface transparent; the Compose Canvas remains fully visible.
            program = 0
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, this.width, this.height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (program == 0) return

        GLES20.glUseProgram(program)
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, vertices)

        val elapsed = (System.nanoTime() - startNanos) / 1_000_000_000f
        GLES20.glUniform1f(timeHandle, elapsed)
        GLES20.glUniform2f(resolutionHandle, width.toFloat(), height.toFloat())
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(position)
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, vertex)
        GLES20.glAttachShader(linked, fragment)
        GLES20.glLinkProgram(linked)
        val status = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        if (status[0] == 0) {
            val message = GLES20.glGetProgramInfoLog(linked)
            GLES20.glDeleteProgram(linked)
            throw IllegalStateException("Attendance aura program failed to link: $message")
        }
        return linked
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val message = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Attendance aura shader failed: $message")
        }
        return shader
    }

    private companion object {
        const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            varying vec2 vUv;
            void main() {
                vUv = aPosition * 0.5 + 0.5;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vUv;
            uniform float uTime;
            uniform vec2 uResolution;

            void main() {
                vec2 p = (gl_FragCoord.xy - 0.5 * uResolution) / min(uResolution.x, uResolution.y);
                float angle = atan(p.y, p.x);
                float radius = length(p);

                float pulse = 0.5 + 0.5 * sin(uTime * 0.72);
                float flow = sin(angle * 3.0 + uTime * 0.42) * 0.025
                           + cos(angle * 5.0 - uTime * 0.28) * 0.012;

                float core = exp(-pow((radius - (0.23 + flow)) * 7.0, 2.0));
                float orbitA = exp(-pow((radius - (0.41 + sin(angle * 2.0 + uTime * 0.3) * 0.018)) * 34.0, 2.0));
                float orbitB = exp(-pow((radius - (0.55 + cos(angle * 3.0 - uTime * 0.22) * 0.014)) * 54.0, 2.0));
                float haze = exp(-radius * radius * 5.0) * 0.34;

                vec3 cyan = vec3(0.08, 0.82, 0.96);
                vec3 blue = vec3(0.20, 0.42, 1.0);
                vec3 mint = vec3(0.18, 0.96, 0.74);
                vec3 color = mix(cyan, blue, 0.5 + 0.5 * sin(angle + uTime * 0.18));
                color = mix(color, mint, orbitB * 0.48);

                float alpha = core * (0.14 + pulse * 0.09)
                            + orbitA * 0.18
                            + orbitB * 0.11
                            + haze * 0.12;
                gl_FragColor = vec4(color, clamp(alpha, 0.0, 0.42));
            }
        """
    }
}
