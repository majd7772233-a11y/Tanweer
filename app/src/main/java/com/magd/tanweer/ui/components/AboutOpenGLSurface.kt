package com.magd.tanweer.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Build
import android.view.MotionEvent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.magd.tanweer.ui.theme.CyanAccent
import com.magd.tanweer.ui.theme.ElectricBlue
import com.magd.tanweer.ui.theme.EmeraldGreen
import com.magd.tanweer.ui.theme.PurpleAccent
import com.magd.tanweer.ui.theme.RubyRed
import com.magd.tanweer.ui.theme.WarmAmber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Flagship hardware-accelerated OpenGL ES 2.0 hero animation for Tanweer's About screen.
 *
 * Renders a luminous 3D faceted crystal icosahedron surrounded by colorful orbiting energy rings
 * cycling across Tanweer's palette (Electric Blue, Cyan, Emerald Green, Warm Amber, Ruby Red,
 * and Purple), with interactive touch-drag rotation and safe fallback rendering on Robolectric/preview.
 */
@Composable
fun AboutOpenGLSurface(
    modifier: Modifier = Modifier
) {
    val isInspection = LocalInspectionMode.current
    val isRobolectric = remember {
        Build.FINGERPRINT.contains("robolectric", ignoreCase = true) ||
            Build.HARDWARE.equals("robolectric", ignoreCase = true)
    }

    if (isInspection || isRobolectric) {
        AboutCrystalCanvasFallback(modifier = modifier.testTag("about_opengl_fallback"))
        return
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val glViewRef = remember { HolderRef<TanweerCrystalGLSurfaceView?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glViewRef.value?.onResume()
                Lifecycle.Event.ON_PAUSE -> glViewRef.value?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glViewRef.value?.onPause()
        }
    }

    Box(modifier = modifier.testTag("about_opengl_surface")) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TanweerCrystalGLSurfaceView(ctx).also { view ->
                    glViewRef.value = view
                }
            }
        )
    }
}

private class HolderRef<T>(var value: T)

@Composable
private fun AboutCrystalCanvasFallback(modifier: Modifier = Modifier) {
    var dragYaw by remember { mutableFloatStateOf(0f) }
    var dragPitch by remember { mutableFloatStateOf(0f) }
    val infiniteTransition = rememberInfiniteTransition(label = "about-crystal-fallback")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 8000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "crystal-phase"
    )

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            detectDragGestures { change, dragAmount ->
                change.consume()
                dragYaw += dragAmount.x * 0.015f
                dragPitch = (dragPitch + dragAmount.y * 0.015f).coerceIn(-1.2f, 1.2f)
            }
        }
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val baseRadius = size.minDimension * 0.31f
        val angle = phase + dragYaw

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    ElectricBlue.copy(alpha = 0.28f),
                    PurpleAccent.copy(alpha = 0.14f),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = baseRadius * 1.9f
            ),
            radius = baseRadius * 1.9f,
            center = Offset(cx, cy)
        )

        val facetColors = listOf(
            CyanAccent,
            ElectricBlue,
            EmeraldGreen,
            WarmAmber,
            RubyRed,
            PurpleAccent
        )
        val sides = 6
        val outerPts = (0 until sides).map { idx ->
            val a = angle + idx * (2f * PI.toFloat() / sides)
            val tilt = 0.78f + 0.18f * sin(dragPitch + a)
            Offset(
                x = cx + cos(a) * baseRadius,
                y = cy + sin(a) * baseRadius * tilt
            )
        }
        val apex = Offset(cx + sin(angle) * baseRadius * 0.18f, cy - baseRadius * 0.28f)
        for (i in 0 until sides) {
            val next = (i + 1) % sides
            val path = Path().apply {
                moveTo(apex.x, apex.y)
                lineTo(outerPts[i].x, outerPts[i].y)
                lineTo(outerPts[next].x, outerPts[next].y)
                close()
            }
            val color = facetColors[i % facetColors.size]
            drawPath(path, brush = Brush.linearGradient(listOf(color.copy(alpha = 0.75f), MidnightOverlay)))
            drawPath(path, color = color.copy(alpha = 0.9f), style = Stroke(width = 1.6.dp.toPx()))
        }
    }
}

private val MidnightOverlay = Color(0xFF10203E)

@SuppressLint("ViewConstructor")
private class TanweerCrystalGLSurfaceView(context: Context) : GLSurfaceView(context) {
    private val renderer = TanweerCrystalRenderer()
    private var previousX = 0f
    private var previousY = 0f

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        setZOrderOnTop(false)
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                previousX = event.x
                previousY = event.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - previousX
                val dy = event.y - previousY
                previousX = event.x
                previousY = event.y
                renderer.addSpinImpulse(dx * 0.42f, dy * 0.34f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }
}

private class TanweerCrystalRenderer : GLSurfaceView.Renderer {
    private val projectionMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    @Volatile private var userYawOffset = 0f
    @Volatile private var userPitchOffset = 14f
    @Volatile private var spinVelocityX = 0f
    @Volatile private var spinVelocityY = 0f

    private var startTimeNs = System.nanoTime()

    private var crystalProgram = 0
    private var ringProgram = 0

    private lateinit var crystalVertexBuffer: FloatBuffer
    private lateinit var crystalNormalBuffer: FloatBuffer
    private lateinit var crystalColorBuffer: FloatBuffer
    private var crystalVertexCount = 0

    private lateinit var ringBuffers: List<RingMesh>

    private data class RingMesh(
        val vertexBuffer: FloatBuffer,
        val colorBuffer: FloatBuffer,
        val vertexCount: Int,
        val tiltX: Float,
        val tiltZ: Float,
        val speed: Float
    )

    fun addSpinImpulse(dx: Float, dy: Float) {
        userYawOffset += dx
        userPitchOffset = (userPitchOffset + dy).coerceIn(-65f, 65f)
        spinVelocityX = dx * 0.25f
        spinVelocityY = dy * 0.2f
    }

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.03f, 0.055f, 0.11f, 0.0f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        crystalProgram = buildProgram(CRYSTAL_VERTEX_SHADER, CRYSTAL_FRAGMENT_SHADER)
        ringProgram = buildProgram(RING_VERTEX_SHADER, RING_FRAGMENT_SHADER)
        buildIcosahedronMesh()
        buildOrbitRings()
        startTimeNs = System.nanoTime()
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
        val aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        Matrix.perspectiveM(projectionMatrix, 0, 40f, aspect, 1f, 30f)
    }

    override fun onDrawFrame(unused: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val elapsed = ((System.nanoTime() - startTimeNs) / 1_000_000_000.0).toFloat()
        userYawOffset += spinVelocityX
        userPitchOffset = (userPitchOffset + spinVelocityY).coerceIn(-65f, 65f)
        spinVelocityX *= 0.94f
        spinVelocityY *= 0.94f

        Matrix.setLookAtM(
            viewMatrix, 0,
            0f, 0.15f, 4.95f,
            0f, 0f, 0f,
            0f, 1f, 0f
        )

        // Draw orbiting iridescent ribbons
        GLES20.glUseProgram(ringProgram)
        val ringMvpHandle = GLES20.glGetUniformLocation(ringProgram, "uMVPMatrix")
        val ringTimeHandle = GLES20.glGetUniformLocation(ringProgram, "uTime")
        val ringPosHandle = GLES20.glGetAttribLocation(ringProgram, "aPosition")
        val ringColorHandle = GLES20.glGetAttribLocation(ringProgram, "aColor")

        ringBuffers.forEach { ring ->
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.rotateM(modelMatrix, 0, userPitchOffset * 0.35f + ring.tiltX, 1f, 0f, 0f)
            Matrix.rotateM(modelMatrix, 0, ring.tiltZ, 0f, 0f, 1f)
            Matrix.rotateM(modelMatrix, 0, elapsed * ring.speed + userYawOffset * 0.45f, 0f, 1f, 0f)
            Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

            GLES20.glUniformMatrix4fv(ringMvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniform1f(ringTimeHandle, elapsed)

            ring.vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(ringPosHandle)
            GLES20.glVertexAttribPointer(ringPosHandle, 3, GLES20.GL_FLOAT, false, 0, ring.vertexBuffer)

            ring.colorBuffer.position(0)
            GLES20.glEnableVertexAttribArray(ringColorHandle)
            GLES20.glVertexAttribPointer(ringColorHandle, 4, GLES20.GL_FLOAT, false, 0, ring.colorBuffer)

            GLES20.glLineWidth(4.5f)
            GLES20.glDrawArrays(GLES20.GL_LINE_LOOP, 0, ring.vertexCount)

            GLES20.glDisableVertexAttribArray(ringPosHandle)
            GLES20.glDisableVertexAttribArray(ringColorHandle)
        }

        // Draw floating crystal icosahedron
        GLES20.glUseProgram(crystalProgram)
        val mvpHandle = GLES20.glGetUniformLocation(crystalProgram, "uMVPMatrix")
        val modelHandle = GLES20.glGetUniformLocation(crystalProgram, "uModelMatrix")
        val timeHandle = GLES20.glGetUniformLocation(crystalProgram, "uTime")
        val posHandle = GLES20.glGetAttribLocation(crystalProgram, "aPosition")
        val normalHandle = GLES20.glGetAttribLocation(crystalProgram, "aNormal")
        val colorHandle = GLES20.glGetAttribLocation(crystalProgram, "aColor")

        val floatY = sin(elapsed * 1.9f) * 0.08f
        val pulse = 1.0f + sin(elapsed * 2.4f) * 0.03f
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, floatY, 0f)
        Matrix.scaleM(modelMatrix, 0, pulse, pulse, pulse)
        Matrix.rotateM(modelMatrix, 0, userPitchOffset, 1f, 0f, 0f)
        Matrix.rotateM(modelMatrix, 0, elapsed * 26f + userYawOffset, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, sin(elapsed * 0.9f) * 10f, 0f, 0f, 1f)

        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

        GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(modelHandle, 1, false, modelMatrix, 0)
        GLES20.glUniform1f(timeHandle, elapsed)

        crystalVertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, 0, crystalVertexBuffer)

        crystalNormalBuffer.position(0)
        GLES20.glEnableVertexAttribArray(normalHandle)
        GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, 0, crystalNormalBuffer)

        crystalColorBuffer.position(0)
        GLES20.glEnableVertexAttribArray(colorHandle)
        GLES20.glVertexAttribPointer(colorHandle, 4, GLES20.GL_FLOAT, false, 0, crystalColorBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, crystalVertexCount)

        GLES20.glDisableVertexAttribArray(posHandle)
        GLES20.glDisableVertexAttribArray(normalHandle)
        GLES20.glDisableVertexAttribArray(colorHandle)
    }

    private fun buildIcosahedronMesh() {
        val phi = ((1.0 + sqrt(5.0)) / 2.0).toFloat()
        val rawVerts = arrayOf(
            floatArrayOf(-1f, phi, 0f), floatArrayOf(1f, phi, 0f), floatArrayOf(-1f, -phi, 0f), floatArrayOf(1f, -phi, 0f),
            floatArrayOf(0f, -1f, phi), floatArrayOf(0f, 1f, phi), floatArrayOf(0f, -1f, -phi), floatArrayOf(0f, 1f, -phi),
            floatArrayOf(phi, 0f, -1f), floatArrayOf(phi, 0f, 1f), floatArrayOf(-phi, 0f, -1f), floatArrayOf(-phi, 0f, 1f)
        ).map { v ->
            val len = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(0.001f)
            floatArrayOf(v[0] / len * 1.05f, v[1] / len * 1.05f, v[2] / len * 1.05f)
        }

        val faces = arrayOf(
            intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7), intArrayOf(0, 7, 10), intArrayOf(0, 10, 11),
            intArrayOf(1, 5, 9), intArrayOf(5, 11, 4), intArrayOf(11, 10, 2), intArrayOf(10, 7, 6), intArrayOf(7, 1, 8),
            intArrayOf(3, 9, 4), intArrayOf(3, 4, 2), intArrayOf(3, 2, 6), intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
            intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10), intArrayOf(8, 6, 7), intArrayOf(9, 8, 1)
        )

        // Multi-color prism palette: Cyan, ElectricBlue, EmeraldGreen, WarmAmber, RubyRed, PurpleAccent
        val palette = arrayOf(
            floatArrayOf(0.00f, 0.90f, 1.00f, 0.92f),
            floatArrayOf(0.16f, 0.47f, 1.00f, 0.92f),
            floatArrayOf(0.00f, 0.90f, 0.46f, 0.92f),
            floatArrayOf(1.00f, 0.70f, 0.00f, 0.92f),
            floatArrayOf(1.00f, 0.20f, 0.40f, 0.92f),
            floatArrayOf(0.49f, 0.30f, 1.00f, 0.92f)
        )

        crystalVertexCount = faces.size * 3
        val posArray = FloatArray(crystalVertexCount * 3)
        val normArray = FloatArray(crystalVertexCount * 3)
        val colArray = FloatArray(crystalVertexCount * 4)

        var pIdx = 0
        var cIdx = 0
        faces.forEachIndexed { faceIdx, face ->
            val a = rawVerts[face[0]]
            val b = rawVerts[face[1]]
            val c = rawVerts[face[2]]
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            var nx = uy * vz - uz * vy
            var ny = uz * vx - ux * vz
            var nz = ux * vy - uy * vx
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.001f)
            nx /= nLen; ny /= nLen; nz /= nLen

            val baseColor = palette[faceIdx % palette.size]
            val verts = arrayOf(a, b, c)
            verts.forEachIndexed { cornerIdx, vert ->
                posArray[pIdx] = vert[0]
                posArray[pIdx + 1] = vert[1]
                posArray[pIdx + 2] = vert[2]
                normArray[pIdx] = nx
                normArray[pIdx + 1] = ny
                normArray[pIdx + 2] = nz
                pIdx += 3

                val blend = palette[(faceIdx + cornerIdx) % palette.size]
                colArray[cIdx] = baseColor[0] * 0.7f + blend[0] * 0.3f
                colArray[cIdx + 1] = baseColor[1] * 0.7f + blend[1] * 0.3f
                colArray[cIdx + 2] = baseColor[2] * 0.7f + blend[2] * 0.3f
                colArray[cIdx + 3] = 0.90f
                cIdx += 4
            }
        }

        crystalVertexBuffer = toFloatBuffer(posArray)
        crystalNormalBuffer = toFloatBuffer(normArray)
        crystalColorBuffer = toFloatBuffer(colArray)
    }

    private fun buildOrbitRings() {
        val configs = listOf(
            RingConfig(radius = 1.48f, tiltX = 62f, tiltZ = 18f, speed = 34f, c1 = floatArrayOf(0f, 0.9f, 1f, 0.95f), c2 = floatArrayOf(0.16f, 0.47f, 1f, 0.85f)),
            RingConfig(radius = 1.66f, tiltX = -54f, tiltZ = -26f, speed = -27f, c1 = floatArrayOf(0f, 0.9f, 0.46f, 0.90f), c2 = floatArrayOf(1f, 0.7f, 0f, 0.85f)),
            RingConfig(radius = 1.82f, tiltX = 24f, tiltZ = 68f, speed = 21f, c1 = floatArrayOf(1f, 0.2f, 0.4f, 0.88f), c2 = floatArrayOf(0.49f, 0.3f, 1f, 0.88f))
        )
        val segments = 96
        ringBuffers = configs.map { cfg ->
            val pos = FloatArray(segments * 3)
            val col = FloatArray(segments * 4)
            for (i in 0 until segments) {
                val theta = (2.0 * PI * i / segments).toFloat()
                val wobble = sin(theta * 3f) * 0.04f
                pos[i * 3] = cos(theta) * (cfg.radius + wobble)
                pos[i * 3 + 1] = sin(theta * 2f) * 0.05f
                pos[i * 3 + 2] = sin(theta) * (cfg.radius + wobble)

                val t = 0.5f + 0.5f * sin(theta)
                col[i * 4] = cfg.c1[0] * (1f - t) + cfg.c2[0] * t
                col[i * 4 + 1] = cfg.c1[1] * (1f - t) + cfg.c2[1] * t
                col[i * 4 + 2] = cfg.c1[2] * (1f - t) + cfg.c2[2] * t
                col[i * 4 + 3] = cfg.c1[3]
            }
            RingMesh(
                vertexBuffer = toFloatBuffer(pos),
                colorBuffer = toFloatBuffer(col),
                vertexCount = segments,
                tiltX = cfg.tiltX,
                tiltZ = cfg.tiltZ,
                speed = cfg.speed
            )
        }
    }

    private data class RingConfig(
        val radius: Float,
        val tiltX: Float,
        val tiltZ: Float,
        val speed: Float,
        val c1: FloatArray,
        val c2: FloatArray
    )

    private fun toFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vShader)
        GLES20.glAttachShader(program, fShader)
        GLES20.glLinkProgram(program)
        return program
    }

    private fun compileShader(type: Int, code: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, code)
        GLES20.glCompileShader(shader)
        return shader
    }

    companion object {
        private const val CRYSTAL_VERTEX_SHADER = """
            uniform mat4 uMVPMatrix;
            uniform mat4 uModelMatrix;
            uniform float uTime;
            attribute vec4 aPosition;
            attribute vec3 aNormal;
            attribute vec4 aColor;
            varying vec4 vColor;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vNormal = normalize((uModelMatrix * vec4(aNormal, 0.0)).xyz);
                vWorldPos = (uModelMatrix * aPosition).xyz;
                float shimmer = 0.08 * sin(uTime * 2.2 + aPosition.y * 3.0 + aPosition.x * 2.0);
                vColor = vec4(clamp(aColor.rgb + shimmer, 0.0, 1.0), aColor.a);
            }
        """

        private const val CRYSTAL_FRAGMENT_SHADER = """
            precision mediump float;
            uniform float uTime;
            varying vec4 vColor;
            varying vec3 vNormal;
            varying vec3 vWorldPos;
            void main() {
                vec3 light1 = normalize(vec3(0.7, 0.9, 1.0));
                vec3 light2 = normalize(vec3(-0.8, -0.4, 0.6));
                vec3 viewDir = normalize(vec3(0.0, 0.0, 1.0));
                vec3 n = normalize(vNormal);
                float diff1 = max(dot(n, light1), 0.15);
                float diff2 = max(dot(n, light2), 0.0) * 0.45;
                float rim = pow(1.0 - max(dot(n, viewDir), 0.0), 2.3);
                vec3 rimTint = vec3(
                    0.4 + 0.5 * sin(uTime * 1.2 + vWorldPos.x),
                    0.75,
                    0.9 + 0.1 * cos(uTime * 1.5)
                );
                vec3 finalRgb = vColor.rgb * (0.42 + diff1 * 0.72 + diff2) + rim * rimTint * 0.65;
                gl_FragColor = vec4(clamp(finalRgb, 0.0, 1.0), vColor.a);
            }
        """

        private const val RING_VERTEX_SHADER = """
            uniform mat4 uMVPMatrix;
            attribute vec4 aPosition;
            attribute vec4 aColor;
            varying vec4 vColor;
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vColor = aColor;
            }
        """

        private const val RING_FRAGMENT_SHADER = """
            precision mediump float;
            uniform float uTime;
            varying vec4 vColor;
            void main() {
                float pulse = 0.8 + 0.2 * sin(uTime * 3.0);
                gl_FragColor = vec4(vColor.rgb * pulse, vColor.a);
            }
        """
    }
}
