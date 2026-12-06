package com.magd.tanweer.ui.components

import android.app.ActivityManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.magd.tanweer.R
import androidx.compose.ui.res.stringResource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Decorative, non-interactive GLES2 layer. Compose Canvas remains visible beneath it. */
class LessonStudioAuraView(context: Context) : GLSurfaceView(context) {
    private val frameHandler = Handler(Looper.getMainLooper())
    private val frameRequest = object : Runnable {
        override fun run() {
            requestRender()
            frameHandler.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderMediaOverlay(true)
        setRenderer(LessonStudioAuraRenderer())
        renderMode = RENDERMODE_WHEN_DIRTY
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        preserveEGLContextOnPause = false
    }

    fun resumeRendering() {
        onResume()
        frameHandler.removeCallbacks(frameRequest)
        requestRender()
        frameHandler.postDelayed(frameRequest, FRAME_INTERVAL_MS)
    }

    fun pauseRendering() {
        frameHandler.removeCallbacks(frameRequest)
        onPause()
    }

    override fun onDetachedFromWindow() {
        frameHandler.removeCallbacks(frameRequest)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val FRAME_INTERVAL_MS = 33L
    }
}

private class LessonStudioAuraRenderer : GLSurfaceView.Renderer {
    private var program = 0
    private var timeHandle = -1
    private var resolutionHandle = -1
    private var startedAt = 0L
    private var positionHandle = -1
    private var width = 1
    private var height = 1
    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(32)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        program = runCatching {
            createProgram(VERTEX_SHADER, FRAGMENT_SHADER).also {
                positionHandle = GLES20.glGetAttribLocation(it, "aPosition")
                timeHandle = GLES20.glGetUniformLocation(it, "uTime")
                resolutionHandle = GLES20.glGetUniformLocation(it, "uResolution")
                startedAt = System.nanoTime()
            }
        }.onFailure { error ->
            Log.w("LessonStudioAura", "OpenGL effect unavailable; keeping the Compose fallback", error)
        }.getOrDefault(0)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width.coerceAtLeast(1)
        this.height = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, this.width, this.height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (program == 0 || positionHandle < 0) return
        GLES20.glUseProgram(program)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glUniform1f(timeHandle, (now - startedAt) / 1_000_000_000f)
        GLES20.glUniform2f(resolutionHandle, width.toFloat(), height.toFloat())
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionHandle)
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertex = compileShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        var fragment = 0
        var result = 0
        try {
            fragment = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
            result = GLES20.glCreateProgram()
            check(result != 0) { "Could not create the shader program" }
            GLES20.glAttachShader(result, vertex)
            GLES20.glAttachShader(result, fragment)
            GLES20.glLinkProgram(result)
            val status = IntArray(1)
            GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GLES20.glGetProgramInfoLog(result) }
            return result
        } catch (error: Exception) {
            if (result != 0) GLES20.glDeleteProgram(result)
            throw error
        } finally {
            GLES20.glDeleteShader(vertex)
            if (fragment != 0) GLES20.glDeleteShader(fragment)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val error = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException(error)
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
                float wave = sin(angle * 3.0 + uTime * 0.42) * 0.018;
                float ring = exp(-pow((radius - 0.34 - wave) * 25.0, 2.0));
                float outer = exp(-pow((radius - 0.52 + cos(angle * 2.0 - uTime * 0.24) * 0.012) * 38.0, 2.0));
                float haze = exp(-radius * radius * 4.2) * 0.25;
                vec3 cyan = vec3(0.08, 0.82, 0.98);
                vec3 blue = vec3(0.28, 0.38, 1.0);
                vec3 color = mix(cyan, blue, 0.5 + 0.5 * sin(angle + uTime * 0.16));
                float alpha = ring * 0.20 + outer * 0.12 + haze * 0.08;
                gl_FragColor = vec4(color, clamp(alpha, 0.0, 0.30));
            }
        """
    }
}

@Composable
fun LessonStudioVisualHeader(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val supportsGl = remember(context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val glVersion = manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        val lowRam = manager?.isLowRamDevice != false
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val powerSaveMode = powerManager?.isPowerSaveMode != false
        val thermalThrottling = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                powerManager?.currentThermalStatus?.let { it >= PowerManager.THERMAL_STATUS_SEVERE } ?: true
            }.getOrDefault(true)
        } else {
            false
        }
        val animationsEnabled = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(false)
        LessonStudioRenderingPolicy.shouldUseOpenGl(
            openGlEsVersion = glVersion,
            isLowRamDevice = lowRam,
            animationsEnabled = animationsEnabled,
            powerSaveMode = powerSaveMode,
            thermalThrottling = thermalThrottling
        )
    }
    var glView by remember { mutableStateOf<LessonStudioAuraView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView?.resumeRendering()
                Lifecycle.Event.ON_PAUSE -> glView?.pauseRendering()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView?.pauseRendering()
            glView = null
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(124.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF112844), Color(0xFF0A192D), Color(0xFF132D43))))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = androidx.compose.ui.geometry.Offset(size.width * 0.82f, size.height * 0.46f)
            val radius = size.height * 0.82f
            drawCircle(
                brush = Brush.radialGradient(listOf(Color(0xFF13CDE7).copy(alpha = 0.18f), Color(0xFF576CF6).copy(alpha = 0.05f), Color.Transparent), center, radius),
                radius = radius,
                center = center
            )
            drawCircle(color = Color(0xFF69E9F4).copy(alpha = 0.15f), radius = radius * 0.65f, center = center, style = Stroke(1.dp.toPx()))
            drawCircle(color = Color(0xFF69E9F4).copy(alpha = 0.08f), radius = radius * 0.43f, center = center, style = Stroke(1.dp.toPx()))
        }
        if (supportsGl) {
            AndroidView(
                factory = { viewContext ->
                    runCatching {
                        LessonStudioAuraView(viewContext).also {
                            glView = it
                            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) it.resumeRendering()
                        }
                    }.getOrElse { View(viewContext).also { fallback -> fallback.visibility = View.INVISIBLE } }
                },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(124.dp)
                    .clearAndSetSemantics { }
            )
        }
        Column(
            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(5.dp)
        ) {
            Text(stringResource(R.string.lesson_upload_title), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.lesson_upload_subtitle), color = Color(0xFFB6D8E9), fontSize = 12.sp)
        }
    }
}