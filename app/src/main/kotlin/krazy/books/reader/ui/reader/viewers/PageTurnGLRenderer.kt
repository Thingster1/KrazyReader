package krazy.books.reader.ui.reader.viewers

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.graphics.Bitmap
import android.graphics.Bitmap.Config
import android.util.Log
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL ES 2.0 renderer for page turn (cylinder curl) animation using textures.
 *
 * Renders two page textures (left/right or current/next) with a cylinder page curl
 * deformation between them, producing a realistic page-turn effect.
 *
 * Texture units:
 *   0 = current page texture
 *   1 = next page texture
 */
class PageTurnGLRenderer(
    private val context: Context
) : GLSurfaceView.Renderer {

    private val TAG = "PageTurnGLRenderer"

    // Shader sources
    private val VERTEX_SHADER = """
        uniform mat4 uMVPMatrix;
        uniform mat4 uTexMatrix;
        attribute vec4 aPosition;
        attribute vec2 aTexCoord;
        varying vec2 vTexCoord;
        varying vec4 vPosition;
        void main() {
            vPosition = uMVPMatrix * aPosition;
            gl_Position = vPosition;
            vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
        }
    """.trimIndent()

    private val FRAGMENT_SHADER = """
        precision mediump float;
        uniform sampler2D uTexture0;
        uniform sampler2D uTexture1;
        uniform float uCurl;         // 0.0 = flat current page, 1.0 = fully turned next page
        uniform float uDirection;    // 1.0 = forward (right-to-left), -1.0 = backward
        varying vec2 vTexCoord;
        varying vec4 vPosition;
        vec2 denorm(float x) {
            return vec2(uDirection >= 0.0 ? x : 1.0 - x, vTexCoord.y);
        }
        void main() {
            float x = uDirection >= 0.0 ? vTexCoord.x : 1.0 - vTexCoord.x;
            float fold = 1.0 - uCurl * 1.25;
            float radius = 0.10;
            float pi = 3.14159;
            vec4 color;
            float backLen = clamp(1.0 - fold - pi * radius, 0.0, 1.0);
            if (x < fold) {
                if (backLen > 0.001 && x > fold - backLen) {
                    float src = clamp(fold + pi * radius + (fold - x), 0.0, 1.0);
                    float shade = 0.72;
                    color = texture2D(uTexture0, denorm(src));
                    color.rgb = mix(color.rgb, vec3(0.96, 0.95, 0.92), 0.72) * shade;
                } else {
                    color = texture2D(uTexture0, vTexCoord);
                }
            } else if (x <= fold + radius) {
                float s = clamp((x - fold) / radius, 0.0, 1.0);
                float theta = pi - asin(s);
                float src = clamp(fold + radius * theta, 0.0, 1.0);
                float shade = 0.62 + 0.28 * sin(theta);
                color = texture2D(uTexture0, denorm(src));
                if (theta > 1.5708) {
                    color.rgb = mix(color.rgb, vec3(0.96, 0.95, 0.92), 0.65);
                }
                color.rgb *= shade;
            } else {
                color = texture2D(uTexture1, vTexCoord);
                float shadow = exp(-(x - fold - radius) / 0.10);
                color.rgb *= 1.0 - 0.22 * shadow;
            }
            gl_FragColor = color;
        }
    """.trimIndent()

    private var programId: Int = -1
    private var uMVPMatrixLoc: Int = -1
    private var uTexMatrixLoc: Int = -1
    private var uTexture0Loc: Int = -1
    private var uTexture1Loc: Int = -1
    private var uCurlLoc: Int = -1
    private var uDirectionLoc: Int = -1
    private var aPositionLoc: Int = -1
    private var aTexCoordLoc: Int = -1

    private val mvpMatrix = FloatArray(16)
    private val texMatrix = FloatArray(16)
    @Volatile
    private var curlProgress: Float = 0f
    @Volatile
    private var turnDirection: Float = 1f

    private var texture0Id: Int = -1
    private var texture1Id: Int = -1
    @Volatile
    private var currentBitmap: Bitmap? = null
    @Volatile
    private var nextBitmap: Bitmap? = null
    @Volatile
    private var textureEpoch: Int = Int.MIN_VALUE
    private var uploadedCurrent: Bitmap? = null
    private var uploadedNext: Bitmap? = null
    private var uploadedEpoch: Int = Int.MIN_VALUE

    private val vertexCoords = floatArrayOf(
        -1f, -1f, 0f,
         1f, -1f, 0f,
        -1f,  1f, 0f,
         1f,  1f, 0f
    )
    private val texCoords = floatArrayOf(
        0f, 1f,
        1f, 1f,
        0f, 0f,
        1f, 0f
    )

    private var vertexBuffer: java.nio.FloatBuffer? = null
    private var texBuffer: java.nio.FloatBuffer? = null

    init {
        val size = vertexCoords.size * 4
        vertexBuffer = java.nio.ByteBuffer.allocateDirect(size)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(vertexCoords); position(0) }
        texBuffer = java.nio.ByteBuffer.allocateDirect(size)
            .order(java.nio.ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(texCoords); position(0) }
    }

    override fun onSurfaceCreated(gl: GL10, config: EGLConfig) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        if (programId < 0) {
            Log.e(TAG, "Failed to create GL program")
            return
        }
        uMVPMatrixLoc = GLES20.glGetUniformLocation(programId, "uMVPMatrix")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uTexture0Loc = GLES20.glGetUniformLocation(programId, "uTexture0")
        uTexture1Loc = GLES20.glGetUniformLocation(programId, "uTexture1")
        uCurlLoc = GLES20.glGetUniformLocation(programId, "uCurl")
        uDirectionLoc = GLES20.glGetUniformLocation(programId, "uDirection")
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")

        texture0Id = createTexture()
        texture1Id = createTexture()
    }

    override fun onSurfaceChanged(gl: GL10, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        Matrix.setIdentityM(mvpMatrix, 0)
        Matrix.setIdentityM(texMatrix, 0)
    }

    override fun onDrawFrame(gl: GL10) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if (programId < 0) return

        GLES20.glUseProgram(programId)

        // Upload textures only when the page bitmaps or turn epoch change. The epoch matters because
        // CREngine reuses the same Bitmap object and redraws it in place for the next page.
        val epoch = textureEpoch
        val current = currentBitmap
        val next = nextBitmap
        if (epoch != uploadedEpoch || current !== uploadedCurrent) {
            uploadTexture(texture0Id, current, 0)
            uploadedCurrent = current
        }
        if (epoch != uploadedEpoch || next !== uploadedNext) {
            uploadTexture(texture1Id, next, 1)
            uploadedNext = next
        }
        uploadedEpoch = epoch

        GLES20.glUniformMatrix4fv(uMVPMatrixLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform1f(uCurlLoc, curlProgress)
        GLES20.glUniform1f(uDirectionLoc, turnDirection)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture0Id)
        GLES20.glUniform1i(uTexture0Loc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture1Id)
        GLES20.glUniform1i(uTexture1Loc, 1)

        GLES20.glEnableVertexAttribArray(aPositionLoc)
        GLES20.glVertexAttribPointer(aPositionLoc, 3, GLES20.GL_FLOAT, false, 0, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 0, texBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
    }

    fun setPageTextures(current: Bitmap?, next: Bitmap?, epoch: Int = 0) {
        currentBitmap = current
        nextBitmap = next
        textureEpoch = epoch
    }

    fun setCurlProgress(progress: Float) {
        curlProgress = progress.coerceIn(0f, 1f)
    }

    fun setTurnDirection(direction: Float) {
        turnDirection = direction
    }

    fun release() {
        currentBitmap = null
        nextBitmap = null
        if (texture0Id >= 0) {
            GLES20.glDeleteTextures(1, java.nio.IntBuffer.wrap(intArrayOf(texture0Id)))
            texture0Id = -1
        }
        if (texture1Id >= 0) {
            GLES20.glDeleteTextures(1, java.nio.IntBuffer.wrap(intArrayOf(texture1Id)))
            texture1Id = -1
        }
        if (programId >= 0) {
            GLES20.glDeleteProgram(programId)
            programId = -1
        }
    }

    private fun createTexture(): Int {
        val textureIds = IntArray(1)
        GLES20.glGenTextures(1, textureIds, 0)
        val id = textureIds[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE.toFloat())
        GLES20.glTexParameterf(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE.toFloat())
        return id
    }

    private fun uploadTexture(textureId: Int, bitmap: Bitmap?, unit: Int) {
        if (textureId < 0 || bitmap == null || bitmap.isRecycled) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        // Use GLUtils to upload bitmap
        try {
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to upload texture $unit", e)
        }
    }

    private fun loadShader(type: Int, source: String): Int {
        val shaderId = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shaderId, source)
        GLES20.glCompileShader(shaderId)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shaderId, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shaderId)}")
            GLES20.glDeleteShader(shaderId)
            return -1
        }
        return shaderId
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        if (vertexShader < 0 || fragmentShader < 0) return -1
        val program = GLES20.glCreateProgram()
        if (program == 0) return -1
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            GLES20.glDeleteProgram(program)
            GLES20.glDeleteShader(vertexShader)
            GLES20.glDeleteShader(fragmentShader)
            return -1
        }
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        return program
    }
}

/**
 * GLSurfaceView wrapper that displays page turn animation using OpenGL ES textures.
 */
class PageTurnGLSurfaceView(context: Context) : GLSurfaceView(context) {

    private val renderer = PageTurnGLRenderer(context)

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY)
        setPreserveEGLContextOnPause(true)
    }

    fun setPageTextures(current: Bitmap?, next: Bitmap?, epoch: Int = 0) {
        renderer.setPageTextures(current, next, epoch)
        requestRender()
    }

    fun setCurlProgress(progress: Float) {
        renderer.setCurlProgress(progress)
        requestRender()
    }

    fun setTurnDirection(direction: Float) {
        renderer.setTurnDirection(direction)
        requestRender()
    }

    fun release() {
        // GL objects must be deleted on the GL thread.
        queueEvent { renderer.release() }
    }
}
