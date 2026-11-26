package krazy.books.reader.ui.reader.viewers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * OpenGL ES 2.0 skeletal-mesh page curl with sinusoidal paper wrinkle, drop shadow,
 * tinted mirrored back-face, and guaranteed frame-driven invalidation + safety timeout
 * so the WebView is never left obscured.
 */
@Composable
fun PageTurnWrinkleGLView(
    bitmap: Bitmap?,
    turnDirection: Int,
    enableWrinkleMesh: Boolean,
    meshPoints: Int,
    durationMs: Int,
    tintColor: Color = Color.White,
    onAnimationFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (bitmap == null || bitmap.isRecycled) return

    var finished by remember(bitmap) { mutableStateOf(false) }
    val progress = remember(bitmap) { Animatable(0f) }
    val clampedDuration = durationMs.coerceIn(180, 900)

    LaunchedEffect(bitmap) {
        progress.snapTo(0f)
        progress.animateTo(1f, animationSpec = tween(durationMillis = clampedDuration))
        if (!finished) {
            finished = true
            onAnimationFinished()
        }
    }

    // Safety timeout guard so the GL surface never lingers over active text
    LaunchedEffect(bitmap, clampedDuration) {
        delay(clampedDuration + 250L)
        if (!finished) {
            finished = true
            onAnimationFinished()
        }
    }

    // Read progress.value directly in Composable scope so every animation frame drives update()
    val currentProgress = progress.value

    val renderer = remember(meshPoints) {
        PageWrinkleRenderer(targetVertexCount = meshPoints.coerceIn(128, 256))
    }

    DisposableEffect(bitmap) {
        renderer.setPageBitmap(bitmap)
        onDispose {
            renderer.releaseBitmap()
        }
    }

    AndroidView(
        factory = { ctx: Context ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(2)
                setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                holder.setFormat(PixelFormat.TRANSLUCENT)
                setZOrderMediaOverlay(true)
                setRenderer(renderer)
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
        },
        update = { glView ->
            renderer.progress = currentProgress
            renderer.direction = if (turnDirection < 0) -1f else 1f
            renderer.wrinkleEnabled = enableWrinkleMesh
            renderer.setTint(tintColor.red, tintColor.green, tintColor.blue)
            renderer.updateBonesCpu(currentProgress, renderer.direction)
            glView.requestRender()
        },
        onRelease = { glView ->
            glView.onPause()
            renderer.releaseBitmap()
        },
        modifier = modifier
    )
}

internal class PageWrinkleRenderer(targetVertexCount: Int = 128) : GLSurfaceView.Renderer {

    companion object {
        const val NUM_BONES = 16

        /**
         * Resolves grid dimensions inside [128, 256]:
         * 128 -> 16x8, 192 -> 24x8, 256 -> 32x8.
         */
        fun resolveMeshGrid(targetPoints: Int): Pair<Int, Int> {
            return when {
                targetPoints <= 159 -> 16 to 8
                targetPoints <= 223 -> 24 to 8
                else -> 32 to 8
            }
        }

        private const val VERTEX_SHADER = """
            attribute vec2 aPos;
            attribute vec2 aTex;
            uniform float uProgress;
            uniform float uDirection;
            uniform float uWrinkle;
            uniform vec2 uBonePos[16];
            uniform float uBoneAngle[16];
            varying vec2 vTex;
            varying float vShade;
            varying float vAlpha;
            varying float vBackFace;
            varying float vShadow;

            vec3 evalBonesAndCurl(float u, float v) {
                float bCoord = clamp(u * 15.0, 0.0, 15.0);
                vec2 skel = vec2(0.0, 0.0);
                float angleSum = 0.0;
                for (int i = 0; i < 16; i++) {
                    float w = max(0.0, 1.0 - abs(bCoord - float(i)));
                    skel += uBonePos[i] * w;
                    angleSum += uBoneAngle[i] * w;
                }

                float foldLine = uDirection > 0.0 ? (1.0 - uProgress * 1.25) : (uProgress * 1.25);
                float dist = uDirection > 0.0 ? (u - foldLine) : (foldLine - u);
                float x = (u - 0.5) * 2.0 + skel.x * 0.14;
                float y = (0.5 - v) * 2.0;
                float z = skel.y;
                float isBack = 0.0;
                float dropShadow = 0.0;

                if (dist > 0.0) {
                    float curlRadius = 0.22;
                    float theta = min(dist / curlRadius, 3.14159);
                    float localArc = curlRadius * sin(theta);
                    float sweep = uDirection > 0.0 ? (foldLine + localArc) : (foldLine - localArc);
                    float backFold = uDirection > 0.0 ? (foldLine - (dist - localArc)) : (foldLine + (dist - localArc));
                    float blendedU = mix(sweep, backFold, smoothstep(1.2, 3.14159, theta));
                    x = (blendedU - 0.5) * 2.0;
                    z = max(z, curlRadius * (1.0 - cos(theta)));
                    if (theta > 1.5708) {
                        isBack = 1.0;
                    }
                    dropShadow = clamp(0.32 * sin(theta), 0.0, 0.35);
                }

                float wAmp = uWrinkle * sin(uProgress * 3.14159) * 0.048;
                float wrinkle = sin(u * 18.0 + uProgress * 7.5 + angleSum * 0.2) * cos(v * 11.0 - uProgress * 5.0) * wAmp;
                z += wrinkle;
                return vec3(x, y, z);
            }

            void main() {
                float u = aTex.x;
                float v = aTex.y;
                vec3 p = evalBonesAndCurl(u, v);
                vec3 px = evalBonesAndCurl(u + 0.02, v);
                vec3 py = evalBonesAndCurl(u, v + 0.02);
                vec3 n = normalize(cross(px - p, py - p));

                float foldLine = uDirection > 0.0 ? (1.0 - uProgress * 1.25) : (uProgress * 1.25);
                float dist = uDirection > 0.0 ? (u - foldLine) : (foldLine - u);
                float curlTheta = dist > 0.0 ? min(dist / 0.22, 3.14159) : 0.0;

                vBackFace = curlTheta > 1.5708 ? 1.0 : 0.0;
                vShadow = dist > 0.0 ? clamp(0.30 * sin(curlTheta), 0.0, 0.30) : clamp((1.0 - abs(dist) * 8.0) * 0.18, 0.0, 0.18);

                float diffuse = 0.76 + 0.24 * abs(n.z);
                float creaseShadow = clamp(1.0 - p.z * 0.38, 0.56, 1.0);
                vShade = diffuse * creaseShadow;
                vTex = vBackFace > 0.5 ? vec2(1.0 - aTex.x, aTex.y) : aTex;
                vAlpha = 1.0 - smoothstep(0.84, 1.0, uProgress);
                float persp = 1.0 + p.z * 0.30;
                gl_Position = vec4(p.x / persp, p.y / persp, clamp(p.z * 0.2, -0.9, 0.9), 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform vec3 uTintRgb;
            varying vec2 vTex;
            varying float vShade;
            varying float vAlpha;
            varying float vBackFace;
            varying float vShadow;
            void main() {
                vec4 texel = texture2D(uTexture, vTex);
                vec3 lit = texel.rgb * vShade * uTintRgb;
                if (vBackFace > 0.5) {
                    vec3 paperTint = mix(uTintRgb, vec3(0.93, 0.95, 0.98), 0.45);
                    lit = mix(lit, paperTint * 0.88, 0.68);
                }
                lit *= (1.0 - vShadow * 0.25);
                gl_FragColor = vec4(lit, texel.a * vAlpha);
            }
        """
    }

    private val gridCols: Int
    private val gridRows: Int
    val vertexCount: Int

    @Volatile var progress: Float = 0f
    @Volatile var direction: Float = 1f
    @Volatile var wrinkleEnabled: Boolean = true
    private val tintRgb = floatArrayOf(1f, 1f, 1f)
    private val bonePos = FloatArray(NUM_BONES * 2)
    private val boneAngle = FloatArray(NUM_BONES)

    @Volatile private var pendingBitmap: Bitmap? = null
    @Volatile private var textureDirty = false
    private var textureId: Int = 0
    private var programId: Int = 0

    private val vertexBuffer: FloatBuffer
    private val indexBuffer: ShortBuffer
    private val indexCount: Int

    init {
        val (cols, rows) = resolveMeshGrid(targetVertexCount)
        gridCols = cols
        gridRows = rows
        vertexCount = cols * rows

        val floats = FloatArray(vertexCount * 4)
        var ptr = 0
        for (r in 0 until rows) {
            val v = r.toFloat() / (rows - 1).coerceAtLeast(1)
            for (c in 0 until cols) {
                val u = c.toFloat() / (cols - 1).coerceAtLeast(1)
                floats[ptr++] = (u - 0.5f) * 2f
                floats[ptr++] = (0.5f - v) * 2f
                floats[ptr++] = u
                floats[ptr++] = v
            }
        }
        vertexBuffer = ByteBuffer.allocateDirect(floats.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floats)
                position(0)
            }

        val indicesList = ShortArray((rows - 1) * (cols - 1) * 6)
        var iPtr = 0
        for (r in 0 until rows - 1) {
            for (c in 0 until cols - 1) {
                val tl = (r * cols + c).toShort()
                val tr = (r * cols + c + 1).toShort()
                val bl = ((r + 1) * cols + c).toShort()
                val br = ((r + 1) * cols + c + 1).toShort()
                indicesList[iPtr++] = tl
                indicesList[iPtr++] = bl
                indicesList[iPtr++] = tr
                indicesList[iPtr++] = tr
                indicesList[iPtr++] = bl
                indicesList[iPtr++] = br
            }
        }
        indexCount = indicesList.size
        indexBuffer = ByteBuffer.allocateDirect(indicesList.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(indicesList)
                position(0)
            }
        updateBonesCpu(0f, 1f)
    }

    fun setTint(r: Float, g: Float, b: Float) {
        tintRgb[0] = r.coerceIn(0f, 1f)
        tintRgb[1] = g.coerceIn(0f, 1f)
        tintRgb[2] = b.coerceIn(0f, 1f)
    }

    /**
     * Computes 16-bone spline positions and bend angles along the page width on CPU.
     */
    fun updateBonesCpu(p: Float, dir: Float) {
        val clamped = p.coerceIn(0f, 1f)
        val foldU = if (dir > 0f) 1f - clamped * 1.25f else clamped * 1.25f
        val radius = 0.22f
        for (i in 0 until NUM_BONES) {
            val u = i.toFloat() / (NUM_BONES - 1)
            val dist = if (dir > 0f) u - foldU else foldU - u
            if (dist > 0f) {
                val theta = min(dist / radius, PI.toFloat())
                bonePos[i * 2] = -dir * 0.15f * sin(theta)
                bonePos[i * 2 + 1] = radius * (1f - cos(theta))
                boneAngle[i] = theta
            } else {
                bonePos[i * 2] = 0f
                bonePos[i * 2 + 1] = 0f
                boneAngle[i] = 0f
            }
        }
    }

    fun setPageBitmap(bmp: Bitmap) {
        pendingBitmap = bmp
        textureDirty = true
    }

    fun releaseBitmap() {
        pendingBitmap = null
        textureDirty = false
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        programId = GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
        }
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        textureId = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val bmp = pendingBitmap
        if (textureDirty && bmp != null && !bmp.isRecycled) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            textureDirty = false
        }
        if (programId == 0 || textureId == 0 || bmp == null || bmp.isRecycled) return

        GLES20.glUseProgram(programId)

        val stride = 4 * 4
        val posHandle = GLES20.glGetAttribLocation(programId, "aPos")
        val texHandle = GLES20.glGetAttribLocation(programId, "aTex")

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posHandle)
        GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(texHandle)
        GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

        GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uProgress"), progress.coerceIn(0f, 1f))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uDirection"), direction)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(programId, "uWrinkle"), if (wrinkleEnabled) 1f else 0f)
        GLES20.glUniform2fv(GLES20.glGetUniformLocation(programId, "uBonePos"), NUM_BONES, bonePos, 0)
        GLES20.glUniform1fv(GLES20.glGetUniformLocation(programId, "uBoneAngle"), NUM_BONES, boneAngle, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(programId, "uTintRgb"), tintRgb[0], tintRgb[1], tintRgb[2])

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(programId, "uTexture"), 0)

        indexBuffer.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indexBuffer)

        GLES20.glDisableVertexAttribArray(posHandle)
        GLES20.glDisableVertexAttribArray(texHandle)
    }

    private fun compileShader(type: Int, code: String): Int {
        return GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
        }
    }
}
