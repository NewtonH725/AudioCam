package com.audiocam.camera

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
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Pipeline OpenGL ES per Action (OIS + Gyro GPU) con Horizon Lock:
 * Camera2 scrive su `cameraInputSurface` (SurfaceTexture OES) ->
 * Shader GPU applica crop + rotazione roll + compensazione pitch/yaw ->
 * Disegna in tempo reale su Preview Surface e (opzionalmente) Encoder Surface.
 */
class GlGyroStabilizerPipeline(
    private val stabilizerState: GyroStabilizerState
) {
    companion object {
        private const val TAG = "AudioCamGL"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTexMatrix;
            uniform mat4 uStabMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vec4 st = uStabMatrix * aTexCoord;
                vTexCoord = (uTexMatrix * vec4(st.xy, 0.0, 1.0)).xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            uniform sampler2D sLutTexture;
            uniform float uLutEnabled;
            uniform float uLutSize;
            uniform float uHalationStrength;

            vec3 applyLut3D(vec3 color) {
                float N = uLutSize;
                float maxIdx = N - 1.0;
                vec3 c = clamp(color, 0.0, 1.0);
                float blueSlice = c.b * maxIdx;
                float slice0 = floor(blueSlice);
                float slice1 = min(slice0 + 1.0, maxIdx);
                float fracB = blueSlice - slice0;

                float uOffset = (c.r * maxIdx + 0.5) / (N * N);
                float vCoord = (c.g * maxIdx + 0.5) / N;

                float u0 = slice0 / N + uOffset;
                float u1 = slice1 / N + uOffset;

                vec3 col0 = texture2D(sLutTexture, vec2(u0, vCoord)).rgb;
                vec3 col1 = texture2D(sLutTexture, vec2(u1, vCoord)).rgb;
                return mix(col0, col1, fracB);
            }

            float highlightWeight(vec2 uv) {
                vec3 c = texture2D(sTexture, clamp(uv, 0.0, 1.0)).rgb;
                float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                return smoothstep(0.76, 1.0, luma);
            }

            void main() {
                vec4 src = texture2D(sTexture, vTexCoord);
                vec3 graded = (uLutEnabled > 0.5) ? applyLut3D(src.rgb) : src.rgb;
                if (uHalationStrength > 0.01) {
                    float d = 0.0045;
                    float glow = 0.25 * (
                        highlightWeight(vTexCoord + vec2( d, 0.0)) +
                        highlightWeight(vTexCoord + vec2(-d, 0.0)) +
                        highlightWeight(vTexCoord + vec2(0.0,  d)) +
                        highlightWeight(vTexCoord + vec2(0.0, -d))
                    );
                    graded = clamp(graded + vec3(1.0, 0.36, 0.12) * glow * uHalationStrength, 0.0, 1.0);
                }
                gl_FragColor = vec4(graded, src.a);
            }
        """

        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
    }

    @Volatile
    var horizonLock: Boolean = true

    @Volatile
    var gyroStabilizationEnabled: Boolean = true

    @Volatile
    var lutEnabled: Boolean = false

    @Volatile
    var halationStrength: Float = 0f

    @Volatile
    var sensorOrientation: Int = 90

    @Volatile
    var isFrontCamera: Boolean = false

    @Volatile
    private var pendingLutData: Lut3DLoader.Lut3DData? = null
    private var uploadedLutSize: Float = 0f

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var oesTexId: Int = 0
    private var lutTexId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    var cameraInputSurface: Surface? = null
        private set

    private var programId: Int = 0
    private var aPositionLoc: Int = 0
    private var aTexCoordLoc: Int = 0
    private var uTexMatrixLoc: Int = 0
    private var uStabMatrixLoc: Int = 0
    private var uTextureLoc: Int = 0
    private var uLutTextureLoc: Int = 0
    private var uLutEnabledLoc: Int = 0
    private var uLutSizeLoc: Int = 0
    private var uHalationStrengthLoc: Int = 0

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(QUAD_COORDS)
        .apply { position(0) }

    private val texMatrix = FloatArray(16)
    private val stabMatrix = FloatArray(16)
    private val auxRotMatrix = FloatArray(16)
    private val combinedMatrix = FloatArray(16)
    private val surfaceSize = IntArray(2)
    private var loggedFirstFrame = false
    private var loggedPreviewSize = false
    private var loggedEncoderSize = false

    @Volatile
    private var active = false

    fun start(
        previewSurface: Surface,
        width: Int,
        height: Int,
        onReady: (Surface) -> Unit,
        onError: (String) -> Unit
    ) {
        release()
        val thread = HandlerThread("AudioCam-GL").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        handler.post {
            try {
                initEglAndProgram(previewSurface)
                val tex = SurfaceTexture(oesTexId).apply {
                    setDefaultBufferSize(width, height)
                    setOnFrameAvailableListener({ st -> drawFrame(st) }, handler)
                }
                surfaceTexture = tex
                val camSurface = Surface(tex)
                cameraInputSurface = camSurface
                active = true
                onReady(camSurface)
            } catch (t: Throwable) {
                Log.e(TAG, "Errore init GL pipeline: ${t.message}", t)
                onError("Errore GPU stabilizzazione: ${t.message}")
            }
        }
    }

    fun setLutData(lutData: Lut3DLoader.Lut3DData?, halationStrength: Float = 0f) {
        pendingLutData = lutData
        lutEnabled = lutData != null
        this.halationStrength = if (lutData != null) halationStrength else 0f
        val handler = glHandler ?: return
        handler.post {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY && lutTexId != 0 && lutData != null) {
                if (EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)) {
                    uploadLutTexture(lutData)
                    Log.i(TAG, "3D LUT caricata in GPU (${lutData.size}^3 -> ${lutData.width}x${lutData.height}, halation=${this.halationStrength})")
                }
            }
        }
    }

    fun isRunning(): Boolean = active && glThread != null

    fun setEncoderSurface(encoderSurface: Surface?) {
        val handler = glHandler ?: return
        handler.post {
            destroyEncoderSurfaceInternal()
            if (encoderSurface != null && encoderSurface.isValid && eglDisplay != EGL14.EGL_NO_DISPLAY) {
                val attribs = intArrayOf(EGL14.EGL_NONE)
                val surf = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, encoderSurface, attribs, 0)
                if (surf == EGL14.EGL_NO_SURFACE) {
                    Log.e(TAG, "eglCreateWindowSurface(encoder) fallita: err=0x${Integer.toHexString(EGL14.eglGetError())}")
                } else {
                    encoderEglSurface = surf
                    loggedEncoderSize = false
                }
            }
        }
    }

    fun clearEncoderSurfaceSync(timeoutMs: Long = 1000L) {
        val handler = glHandler ?: return
        val thread = glThread ?: return
        if (Thread.currentThread() === thread) {
            destroyEncoderSurfaceInternal()
            return
        }
        val latch = CountDownLatch(1)
        if (handler.post {
                try {
                    destroyEncoderSurfaceInternal()
                } finally {
                    latch.countDown()
                }
            }
        ) {
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun destroyEncoderSurfaceInternal() {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (pbufferSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            }
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
        }
        encoderEglSurface = EGL14.EGL_NO_SURFACE
    }

    fun release() {
        active = false
        val handler = glHandler
        val thread = glThread
        glHandler = null
        glThread = null

        if (handler != null && thread != null) {
            handler.post {
                releaseInternal()
                thread.quitSafely()
            }
            try {
                thread.join(800)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun initEglAndProgram(previewSurface: Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)) {
            "eglChooseConfig failed"
        }
        eglConfig = configs[0]!!

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

        pbufferSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            eglConfig,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0
        )
        previewEglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay,
            eglConfig,
            previewSurface,
            intArrayOf(EGL14.EGL_NONE),
            0
        )
        check(EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
            "eglMakeCurrent failed"
        }

        val texIds = IntArray(2)
        GLES20.glGenTextures(2, texIds, 0)
        oesTexId = texIds[0]
        lutTexId = texIds[1]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        pendingLutData?.let { uploadLutTexture(it) }

        programId = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uStabMatrixLoc = GLES20.glGetUniformLocation(programId, "uStabMatrix")
        uTextureLoc = GLES20.glGetUniformLocation(programId, "sTexture")
        uLutTextureLoc = GLES20.glGetUniformLocation(programId, "sLutTexture")
        uLutEnabledLoc = GLES20.glGetUniformLocation(programId, "uLutEnabled")
        uLutSizeLoc = GLES20.glGetUniformLocation(programId, "uLutSize")
        uHalationStrengthLoc = GLES20.glGetUniformLocation(programId, "uHalationStrength")
        Matrix.setIdentityM(stabMatrix, 0)
    }

    private fun uploadLutTexture(lutData: Lut3DLoader.Lut3DData) {
        val buf = ByteBuffer.allocateDirect(lutData.rgbBytes.size).apply {
            put(lutData.rgbBytes)
            position(0)
        }
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGB,
            lutData.width,
            lutData.height,
            0,
            GLES20.GL_RGB,
            GLES20.GL_UNSIGNED_BYTE,
            buf
        )
        uploadedLutSize = lutData.size.toFloat()
    }

    private fun drawFrame(st: SurfaceTexture) {
        if (!active || eglDisplay == EGL14.EGL_NO_DISPLAY) return
        try {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        } catch (_: Throwable) {
            return
        }

        if (gyroStabilizationEnabled) {
            val cropZoom = if (horizonLock) 1.26f else 1.18f
            GyroStabilizerState.computeStabilizationMatrix(
                corrYawRad = stabilizerState.corrYaw,
                corrPitchRad = stabilizerState.corrPitch,
                corrRollRad = stabilizerState.corrRoll,
                cropZoom = cropZoom,
                outMatrix = stabMatrix
            )
        } else {
            Matrix.setIdentityM(stabMatrix, 0)
        }

        val texSwapsAxes = abs(texMatrix[1]) > 0.5f || abs(texMatrix[4]) > 0.5f
        if (!loggedFirstFrame) {
            loggedFirstFrame = true
            Log.i(
                TAG,
                "First GL frame texMatrix=[${texMatrix[0]}, ${texMatrix[1]}, ${texMatrix[4]}, ${texMatrix[5]}, tx=${texMatrix[12]}, ty=${texMatrix[13]}] swapsAxes=$texSwapsAxes sensorOri=$sensorOrientation front=$isFrontCamera"
            )
        }

        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            drawToSurface(previewEglSurface, presentationTimeNs = null, isPreview = true, texSwapsAxes = texSwapsAxes)
        }
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            drawToSurface(encoderEglSurface, presentationTimeNs = st.timestamp, isPreview = false, texSwapsAxes = texSwapsAxes)
        }
    }

    /**
     * Ruota le coordinate UV attorno al centro (0.5, 0.5).
     */
    private fun computeRotationAroundCenter(angleDeg: Float, out: FloatArray) {
        Matrix.setIdentityM(out, 0)
        Matrix.translateM(out, 0, 0.5f, 0.5f, 0f)
        Matrix.rotateM(out, 0, angleDeg, 0f, 0f, 1f)
        Matrix.translateM(out, 0, -0.5f, -0.5f, 0f)
    }

    private fun drawToSurface(
        surface: EGLSurface,
        presentationTimeNs: Long?,
        isPreview: Boolean,
        texSwapsAxes: Boolean
    ) {
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) return
        EGL14.eglQuerySurface(eglDisplay, surface, EGL14.EGL_WIDTH, surfaceSize, 0)
        EGL14.eglQuerySurface(eglDisplay, surface, EGL14.EGL_HEIGHT, surfaceSize, 1)
        if (isPreview && !loggedPreviewSize) {
            loggedPreviewSize = true
            Log.i(TAG, "GL preview surfaceSize=${surfaceSize[0]}x${surfaceSize[1]}")
        } else if (!isPreview && !loggedEncoderSize) {
            loggedEncoderSize = true
            Log.i(TAG, "GL encoder surfaceSize=${surfaceSize[0]}x${surfaceSize[1]}")
        }
        GLES20.glViewport(0, 0, surfaceSize[0], surfaceSize[1])

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glUniform1i(uTextureLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glUniform1i(uLutTextureLoc, 1)

        val applyLut = lutEnabled && uploadedLutSize >= 2f
        GLES20.glUniform1f(uLutEnabledLoc, if (applyLut) 1f else 0f)
        GLES20.glUniform1f(uLutSizeLoc, if (uploadedLutSize >= 2f) uploadedLutSize else 33f)
        GLES20.glUniform1f(uHalationStrengthLoc, if (applyLut) halationStrength else 0f)

        val activeStabMatrix = when {
            texSwapsAxes && isPreview -> stabMatrix
            texSwapsAxes && !isPreview -> {
                computeRotationAroundCenter(-sensorOrientation.toFloat(), auxRotMatrix)
                Matrix.multiplyMM(combinedMatrix, 0, stabMatrix, 0, auxRotMatrix, 0)
                combinedMatrix
            }
            !texSwapsAxes && isPreview -> {
                computeRotationAroundCenter(sensorOrientation.toFloat(), auxRotMatrix)
                Matrix.multiplyMM(combinedMatrix, 0, stabMatrix, 0, auxRotMatrix, 0)
                combinedMatrix
            }
            else -> stabMatrix
        }

        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniformMatrix4fv(uStabMatrixLoc, 1, false, activeStabMatrix, 0)

        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aPositionLoc)

        vertexBuffer.position(2)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        if (presentationTimeNs != null) {
            EGLExt.eglPresentationTimeANDROID(eglDisplay, surface, presentationTimeNs)
        }
        EGL14.eglSwapBuffers(eglDisplay, surface)
    }

    private fun buildProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES20.glGetProgramInfoLog(prog)}")
        }
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compileStatus = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] == 0) {
            Log.e(TAG, "Shader compile error (type=$type): ${GLES20.glGetShaderInfoLog(shader)}")
        }
        return shader
    }

    private fun releaseInternal() {
        try {
            cameraInputSurface?.release()
        } catch (_: Throwable) {
        }
        cameraInputSurface = null
        try {
            surfaceTexture?.release()
        } catch (_: Throwable) {
        }
        surfaceTexture = null

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            if (programId != 0) GLES20.glDeleteProgram(programId)
            if (oesTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
            if (lutTexId != 0) GLES20.glDeleteTextures(1, intArrayOf(lutTexId), 0)
            if (encoderEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            if (previewEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        programId = 0
        oesTexId = 0
        lutTexId = 0
        uploadedLutSize = 0f
        loggedFirstFrame = false
        loggedPreviewSize = false
        loggedEncoderSize = false
        encoderEglSurface = EGL14.EGL_NO_SURFACE
        previewEglSurface = EGL14.EGL_NO_SURFACE
        pbufferSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }
}
