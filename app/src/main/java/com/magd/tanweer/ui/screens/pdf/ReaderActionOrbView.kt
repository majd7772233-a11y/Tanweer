package com.magd.tanweer.ui.screens.pdf

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/** Small, transparent OpenGL ES 2.0 command orb used by the PDF reader's custom tools launcher. */
class ReaderActionOrbView(context: Context) : GLSurfaceView(context) {
    private val orbRenderer = ReaderActionOrbRenderer()

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderMediaOverlay(true)
        setRenderer(orbRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        preserveEGLContextOnPause = true
    }

    fun setExpanded(expanded: Boolean) {
        orbRenderer.setExpanded(expanded)
    }
}

private class ReaderActionOrbRenderer : GLSurfaceView.Renderer {
    private val expanded = AtomicBoolean(false)
    private var program = 0
    private var positionHandle = 0
    private var colorHandle = 0
    private var startedAtNanos = 0L
    private var surfaceWidth = 1
    private var surfaceHeight = 1
    private val reusableVertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(96 * 3 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun setExpanded(value: Boolean) {
        expanded.set(value)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
        colorHandle = GLES20.glGetUniformLocation(program, "uColor")
        startedAtNanos = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (program == 0) return
        GLES20.glUseProgram(program)
        val elapsed = (System.nanoTime() - startedAtNanos) / 1_000_000_000f
        val isExpanded = expanded.get()
        val speed = if (isExpanded) 1.35f else 0.48f
        val angle = elapsed * speed
        val pulse = 0.5f + 0.5f * sin(elapsed * if (isExpanded) 3.2f else 1.8f)
        val scale = (minOf(surfaceWidth, surfaceHeight).toFloat() / maxOf(surfaceWidth, surfaceHeight).toFloat())

        // A soft layered core creates a glass-like bloom without textures or image assets.
        drawCircle(0f, 0f, 0.48f, scale, floatArrayOf(0.02f, 0.62f, 0.95f, 0.07f + pulse * 0.035f), filled = true)
        drawCircle(0f, 0f, 0.34f, scale, floatArrayOf(0.18f, 0.31f, 0.9f, 0.1f + pulse * 0.04f), filled = true)

        // Two tilted orbital tracks make the icon read as a tiny, dimensional instrument.
        drawOrbit(0.76f, 0.34f, angle * 0.72f, 0.24f, scale, floatArrayOf(0.0f, 0.82f, 1.0f, 0.72f), 2.0f)
        drawOrbit(0.63f, 0.54f, -angle * 0.58f + 0.45f, -0.2f, scale, floatArrayOf(0.64f, 0.34f, 1.0f, 0.58f), 1.65f)
        drawOrbit(0.51f, 0.51f, angle * 0.34f, 0.04f, scale, floatArrayOf(1.0f, 0.72f, 0.34f, 0.34f), 1.1f)

        val firstX = 0.72f * cos(angle)
        val firstY = 0.33f * sin(angle)
        val secondAngle = -angle * 0.82f + 2.1f
        val secondX = 0.6f * cos(secondAngle)
        val secondY = 0.48f * sin(secondAngle)
        val thirdAngle = angle * 0.58f + 4.0f
        val thirdX = 0.51f * cos(thirdAngle)
        val thirdY = 0.51f * sin(thirdAngle)

        drawSatellite(firstX, firstY, 0.075f, scale, floatArrayOf(0.06f, 0.88f, 1.0f, 0.96f))
        drawSatellite(secondX, secondY, 0.06f, scale, floatArrayOf(0.68f, 0.42f, 1.0f, 0.9f))
        drawSatellite(thirdX, thirdY, 0.048f, scale, floatArrayOf(1.0f, 0.74f, 0.34f, 0.92f))

        drawCircle(0f, 0f, 0.22f + pulse * 0.018f, scale, floatArrayOf(0.12f, 0.76f, 1.0f, 0.18f), filled = true)
        drawCircle(0f, 0f, 0.145f + pulse * 0.012f, scale, floatArrayOf(0.4f, 0.92f, 1.0f, 0.28f), filled = true)
        drawCircle(0f, 0f, 0.09f, scale, floatArrayOf(0.76f, 0.97f, 1.0f, 0.96f), filled = true)
        drawCircle(0f, 0f, 0.24f, scale, floatArrayOf(0.35f, 0.9f, 1.0f, 0.85f), filled = false, lineWidth = 1.35f)
    }

    private fun drawSatellite(x: Float, y: Float, radius: Float, aspectScale: Float, color: FloatArray) {
        drawCircle(x, y, radius * 2.5f, aspectScale, color.copyOf().also { it[3] *= 0.13f }, filled = true)
        drawCircle(x, y, radius, aspectScale, color, filled = true)
        drawCircle(x, y, radius * 1.35f, aspectScale, color.copyOf().also { it[3] *= 0.62f }, filled = false, lineWidth = 1f)
    }

    private fun drawOrbit(
        radiusX: Float,
        radiusY: Float,
        rotation: Float,
        tilt: Float,
        aspectScale: Float,
        color: FloatArray,
        lineWidth: Float,
    ) {
        val points = FloatArray(96 * 3)
        for (index in 0 until 96) {
            val theta = (index / 96f) * (Math.PI.toFloat() * 2f)
            val x = radiusX * cos(theta)
            val y = radiusY * sin(theta)
            val rotatedX = x * cos(rotation) - y * sin(rotation)
            val rotatedY = x * sin(rotation) + y * cos(rotation)
            val depth = sin(theta + rotation) * 0.025f + tilt * 0.01f
            points[index * 3] = rotatedX * aspectScale
            points[index * 3 + 1] = rotatedY * aspectScale
            points[index * 3 + 2] = depth
        }
        drawVertices(points, color, GLES20.GL_LINE_LOOP, lineWidth)
    }

    private fun drawCircle(
        centerX: Float,
        centerY: Float,
        radius: Float,
        aspectScale: Float,
        color: FloatArray,
        filled: Boolean,
        lineWidth: Float = 1f,
    ) {
        val segments = 40
        val points = if (filled) FloatArray((segments + 2) * 3) else FloatArray(segments * 3)
        var offset = 0
        if (filled) {
            points[offset++] = centerX * aspectScale
            points[offset++] = centerY * aspectScale
            points[offset++] = 0f
        }
        for (index in 0 until segments) {
            val theta = index / segments.toFloat() * (Math.PI.toFloat() * 2f)
            points[offset++] = (centerX + cos(theta) * radius) * aspectScale
            points[offset++] = (centerY + sin(theta) * radius) * aspectScale
            points[offset++] = 0f
        }
        if (filled) {
            val firstX = (centerX + radius) * aspectScale
            val firstY = centerY
            points[offset++] = firstX
            points[offset] = firstY * aspectScale
        }
        drawVertices(points, color, if (filled) GLES20.GL_TRIANGLE_FAN else GLES20.GL_LINE_LOOP, lineWidth)
    }

    private fun drawVertices(points: FloatArray, color: FloatArray, mode: Int, lineWidth: Float) {
        reusableVertexBuffer.clear()
        reusableVertexBuffer.put(points)
        reusableVertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 0, reusableVertexBuffer)
        GLES20.glUniform4fv(colorHandle, 1, color, 0)
        GLES20.glLineWidth(lineWidth)
        GLES20.glDrawArrays(mode, 0, points.size / 3)
        GLES20.glDisableVertexAttribArray(positionHandle)
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val result = GLES20.glCreateProgram()
        GLES20.glAttachShader(result, vertex)
        GLES20.glAttachShader(result, fragment)
        GLES20.glLinkProgram(result)
        val status = IntArray(1)
        GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val message = GLES20.glGetProgramInfoLog(result)
            GLES20.glDeleteProgram(result)
            throw IllegalStateException("Reader orb OpenGL program failed to link: $message")
        }
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        return result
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
            throw IllegalStateException("Reader orb OpenGL shader failed to compile: $message")
        }
        return shader
    }

    private companion object {
        const val VERTEX_SHADER = """
            attribute vec3 aPosition;
            void main() {
                float perspective = 1.0 + aPosition.z * 0.32;
                gl_Position = vec4(aPosition.x * perspective, aPosition.y * perspective, aPosition.z * 0.18, 1.0);
            }
        """
        const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            void main() {
                gl_FragColor = uColor;
            }
        """
    }
}
