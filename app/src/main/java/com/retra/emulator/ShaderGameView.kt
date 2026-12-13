package com.retra.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Build
import android.view.Surface
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.View
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min

/**
 * On-demand OpenGL ES 2.0 gameplay renderer.
 *
 * The GL thread is the only consumer of GameplayFrameMailbox. Normal gameplay and
 * shader gameplay therefore share the same producer/consumer presentation path;
 * the Android UI thread only schedules VSync-sized draws and never copies pixels.
 * RENDERMODE_WHEN_DIRTY keeps idle/background GPU work at zero.
 */
class ShaderGameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {
    /** OpenGL ES 3 is needed for RetroArch .slang shaders; ES 2 shaders keep working in an ES 3 context. */
    internal val supportsEs3: Boolean = (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)
        ?.deviceConfigurationInfo?.reqGlEsVersion?.let { it >= 0x30000 } == true
    private val rendererImpl = GameRenderer(supportsEs3) { post { updateDsSurfaceEnabled() } }

    init {
        setEGLContextClientVersion(if (supportsEs3) 3 else 2)
        setRenderer(rendererImpl)
        renderMode = RENDERMODE_WHEN_DIRTY
        preserveEGLContextOnPause = true
    }

    internal fun attachFrameMailbox(mailbox: GameplayFrameMailbox) {
        rendererImpl.attachFrameMailbox(mailbox)
    }

    internal fun setDsDrawTiming(timing: DsGlDrawTiming?) {
        queueEvent { rendererImpl.setDsDrawTiming(timing) }
    }

    // DS HD frames: the core draws them into this view's SurfaceTexture, and
    // only while the view is on screen with a live surface (otherwise the core
    // reads them back into the frame array instead).
    @Volatile private var surfaceAlive = false

    private fun updateDsSurfaceEnabled() {
        val enabled = surfaceAlive && isShown && rendererImpl.hasDsSurface()
        runCatching { DsNative.dsSetSurfaceEnabled(enabled) }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        surfaceAlive = true
        updateDsSurfaceEnabled()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceAlive = false
        updateDsSurfaceEnabled()
        super.surfaceDestroyed(holder)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateDsSurfaceEnabled()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateDsSurfaceEnabled()
    }

    override fun onDetachedFromWindow() {
        surfaceAlive = false
        runCatching {
            DsNative.dsSetSurfaceEnabled(false)
            DsNative.dsSetSurface(null)
        }
        super.onDetachedFromWindow()
    }

    /** Schedule one GL draw; the render thread will consume only the newest frame. */
    fun requestLatestFrame() {
        requestRender()
    }

    /**
     * Give Android a stable surface cadence hint without switching display modes when
     * Speed Mode changes. The hint is advisory; older Android versions simply ignore it.
     */
    fun setPresentationFrameRate(frameRateHz: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val rate = frameRateHz.coerceIn(30f, 120f)
        post {
            runCatching {
                holder.surface?.takeIf { it.isValid }?.setFrameRate(
                    rate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
                )
            }
        }
    }

    /** Legacy/snapshot path used outside the hot emulator producer path. */
    fun submitFrame(pixels: IntArray, width: Int, height: Int) {
        rendererImpl.submitFrame(pixels, width, height)
        requestRender()
    }

    fun usePassthrough(onResult: (Boolean, String?) -> Unit = { _, _ -> }) {
        rendererImpl.stagePassthrough { ok, detail -> post { onResult(ok, detail) } }
        requestRender()
    }

    fun configure(stretch: Boolean, linearFiltering: Boolean) {
        rendererImpl.configure(stretch, linearFiltering)
        requestRender()
    }

    fun setColorTransform(androidColorMatrix: FloatArray) {
        queueEvent {
            rendererImpl.setColorTransform(androidColorMatrix)
            requestRender()
        }
    }

    fun setFragmentShader(source: String, onResult: (Boolean, String?) -> Unit) {
        // Stage the request and let onDrawFrame compile it. onDrawFrame is only
        // called with a current EGL context, unlike queueEvent while a hidden
        // SurfaceView is between surface-destroy/create transitions on some OEMs.
        rendererImpl.stageFragmentShader(source) { ok, detail ->
            post { onResult(ok, detail) }
        }
        requestRender()
    }

    /** Runs a RetroArch preset pipeline instead of a single fragment shader. */
    internal fun setRetroArchPipeline(pipeline: RetroArchShaders.Pipeline, onResult: (Boolean, String?) -> Unit) {
        rendererImpl.stagePipeline(pipeline) { ok, detail -> post { onResult(ok, detail) } }
        requestRender()
    }

    private class GameRenderer(
        private val es3: Boolean,
        /** Called on the GL thread after a new DS surface was handed to the core. */
        private val onDsSurface: () -> Unit
    ) : GLSurfaceView.Renderer {
        @Volatile
        private var frameMailbox: GameplayFrameMailbox? = null
        private val reusableMailboxFrame = GameplayFrameMailbox.RenderFrame()
        private val frameLock = Any()
        private var pendingPixels = IntArray(0)
        private var frameWidth = 0
        private var frameHeight = 0
        private var frameDirty = false
        private var frameBitmap: Bitmap? = null

        private var viewportWidth = 1
        private var viewportHeight = 1
        private var stretch = false
        private var linearFiltering = false
        private var textureId = 0
        private var textureWidth = 0
        private var textureHeight = 0
        private var program = 0
        private var fragmentSource = PASSTHROUGH_FRAGMENT
        private val shaderRequestLock = Any()
        private var pendingFragmentSource: String? = null
        private var pendingFragmentResult: ((Boolean, String?) -> Unit)? = null
        private var pendingPipeline: RetroArchShaders.Pipeline? = null
        /** Active RetroArch pipeline; kept so it can be rebuilt after the EGL context is recreated. */
        private var activePipeline: RetroArchShaders.Pipeline? = null
        private var pipelineRenderer: RetroArchShaderRenderer? = null
        private var positionLocation = -1
        private var texCoordLocation = -1
        private var textureLocation = -1
        private var textureSizeLocation = -1
        private var outputSizeLocation = -1
        private var timeLocation = -1
        private var colorMatrixLocation = -1
        private var colorOffsetLocation = -1
        private var appliedTextureFilter = -1
        private val colorMatrix = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f
        )
        private val colorOffset = floatArrayOf(0f, 0f, 0f, 0f)
        private val startedAtNanos = System.nanoTime()
        private val vertexData = FloatArray(16)
        private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(vertexData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        // DS HD: the core's GL context draws whole frames into dsSurfaceTexture
        // (an external OES texture); each one is copied GPU-side into textureId,
        // the same input the passthrough and RetroArch pipelines sample.
        private var dsOesTexture = 0
        private var dsSurfaceTexture: SurfaceTexture? = null
        @Volatile private var dsSurface: Surface? = null
        private var dsBlitProgram = 0
        private var dsBlitPosition = -1
        private var dsBlitTransform = -1
        private var dsFramebuffer = 0
        private val dsTransform = FloatArray(16)
        private val dsQuad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        fun hasDsSurface(): Boolean = dsSurface != null

        internal fun attachFrameMailbox(mailbox: GameplayFrameMailbox) {
            frameMailbox = mailbox
        }

        fun submitFrame(pixels: IntArray, width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            synchronized(frameLock) {
                val size = width * height
                if (pendingPixels.size != size) pendingPixels = IntArray(size)
                System.arraycopy(pixels, 0, pendingPixels, 0, min(size, pixels.size))
                frameWidth = width
                frameHeight = height
                frameDirty = true
            }
        }

        fun configure(stretch: Boolean, linearFiltering: Boolean) {
            this.stretch = stretch
            if (this.linearFiltering != linearFiltering) {
                this.linearFiltering = linearFiltering
                appliedTextureFilter = -1
            }
        }

        fun setColorTransform(androidMatrix: FloatArray) {
            if (androidMatrix.size < 20) return
            // Android ColorMatrix is row-major 4x5. GLSL mat4 uniforms are
            // column-major, with the translation carried separately in 0..1.
            colorMatrix[0] = androidMatrix[0]
            colorMatrix[1] = androidMatrix[5]
            colorMatrix[2] = androidMatrix[10]
            colorMatrix[3] = androidMatrix[15]
            colorMatrix[4] = androidMatrix[1]
            colorMatrix[5] = androidMatrix[6]
            colorMatrix[6] = androidMatrix[11]
            colorMatrix[7] = androidMatrix[16]
            colorMatrix[8] = androidMatrix[2]
            colorMatrix[9] = androidMatrix[7]
            colorMatrix[10] = androidMatrix[12]
            colorMatrix[11] = androidMatrix[17]
            colorMatrix[12] = androidMatrix[3]
            colorMatrix[13] = androidMatrix[8]
            colorMatrix[14] = androidMatrix[13]
            colorMatrix[15] = androidMatrix[18]
            colorOffset[0] = androidMatrix[4] / 255f
            colorOffset[1] = androidMatrix[9] / 255f
            colorOffset[2] = androidMatrix[14] / 255f
            colorOffset[3] = androidMatrix[19] / 255f
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            textureId = createTexture()
            program = buildCompatibleProgram(fragmentSource).first
            cacheProgramLocations()
            appliedTextureFilter = -1
            textureWidth = 0
            textureHeight = 0
            // A new context invalidates every GL object of the old pipeline: rebuild, never release.
            pipelineRenderer = activePipeline?.let { pipeline ->
                RetroArchShaderRenderer(pipeline, es3).takeIf { it.init() == null }
            }
            if (pipelineRenderer == null) activePipeline = null
            createDsSurface()
        }

        /** A new EGL context: a new SurfaceTexture for the DS core (the old one died with it). */
        private fun createDsSurface() {
            if (!es3) return
            val available = runCatching { DsNative.isDsCoreAvailable() }.getOrDefault(false)
            if (!available) return
            dsSurface?.release()
            dsSurfaceTexture?.release()
            dsSurface = null
            dsSurfaceTexture = null
            dsBlitProgram = 0
            dsFramebuffer = 0
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            dsOesTexture = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dsOesTexture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            val texture = SurfaceTexture(dsOesTexture)
            val surface = Surface(texture)
            dsSurfaceTexture = texture
            dsSurface = surface
            val program = buildProgram(DS_BLIT_VERTEX, DS_BLIT_FRAGMENT).first
            if (program != 0) {
                dsBlitProgram = program
                dsBlitPosition = GLES20.glGetAttribLocation(program, "aPosition")
                dsBlitTransform = GLES20.glGetUniformLocation(program, "uTransform")
                val fbo = IntArray(1)
                GLES20.glGenFramebuffers(1, fbo, 0)
                dsFramebuffer = fbo[0]
            }
            runCatching { DsNative.dsSetSurface(surface) }
            onDsSurface()
        }

        /** Latches the newest DS frame and copies it into textureId at [width] x [height]. */
        private fun copyDsFrame(width: Int, height: Int): Boolean {
            val texture = dsSurfaceTexture ?: return false
            if (dsBlitProgram == 0 || dsFramebuffer == 0 || width <= 0 || height <= 0) return false
            try {
                texture.updateTexImage()
            } catch (_: RuntimeException) {
                return false
            }
            texture.getTransformMatrix(dsTransform)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (textureWidth != width || textureHeight != height) {
                GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
                textureWidth = width
                textureHeight = height
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dsFramebuffer)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, textureId, 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(dsBlitProgram)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, dsOesTexture)
            GLES20.glUniformMatrix4fv(dsBlitTransform, 1, false, dsTransform, 0)
            dsQuad.position(0)
            GLES20.glEnableVertexAttribArray(dsBlitPosition)
            GLES20.glVertexAttribPointer(dsBlitPosition, 2, GLES20.GL_FLOAT, false, 0, dsQuad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(dsBlitPosition)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
            frameWidth = width
            frameHeight = height
            return true
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            if (dsDrawTiming != null) DsNative.dsStopPresentationTiming()
            viewportWidth = width.coerceAtLeast(1)
            viewportHeight = height.coerceAtLeast(1)
            GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
        }

        private var dsDrawTiming: DsGlDrawTiming? = null

        fun setDsDrawTiming(timing: DsGlDrawTiming?) {
            if (dsDrawTiming != null) DsNative.dsStopPresentationTiming()
            dsDrawTiming = timing
        }

        override fun onDrawFrame(gl: GL10?) {
            val timing = dsDrawTiming
            val startNs = if (timing != null) System.nanoTime() else 0L
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            applyPendingFragmentShaderIfNeeded()
            if (program == 0 || textureId == 0) return

            val newFrame = uploadLatestFrameIfNeeded()
            if (textureWidth <= 0 || textureHeight <= 0) return
            pipelineRenderer?.let { pipeline ->
                drawPipeline(pipeline, textureWidth, textureHeight)
                if (newFrame) timing?.onDraw(startNs, reusableMailboxFrame.generation)
                return
            }

            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            val filter = if (linearFiltering) GLES20.GL_LINEAR else GLES20.GL_NEAREST
            if (filter != appliedTextureFilter) {
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
                appliedTextureFilter = filter
            }

            val xScale: Float
            val yScale: Float
            if (stretch) {
                xScale = 1f
                yScale = 1f
            } else {
                val sourceAspect = textureWidth.toFloat() / textureHeight.coerceAtLeast(1).toFloat()
                val outputAspect = viewportWidth.toFloat() / viewportHeight.coerceAtLeast(1).toFloat()
                if (outputAspect > sourceAspect) {
                    xScale = sourceAspect / outputAspect
                    yScale = 1f
                } else {
                    xScale = 1f
                    yScale = outputAspect / sourceAspect
                }
            }

            vertexData[0] = -xScale; vertexData[1] = -yScale; vertexData[2] = 0f; vertexData[3] = 1f
            vertexData[4] =  xScale; vertexData[5] = -yScale; vertexData[6] = 1f; vertexData[7] = 1f
            vertexData[8] = -xScale; vertexData[9] =  yScale; vertexData[10] = 0f; vertexData[11] = 0f
            vertexData[12] = xScale; vertexData[13] = yScale; vertexData[14] = 1f; vertexData[15] = 0f
            vertexBuffer.clear()
            vertexBuffer.put(vertexData)
            vertexBuffer.position(0)
            val stride = 4 * 4
            val pos = positionLocation
            val tex = texCoordLocation
            if (pos < 0 || tex < 0) return
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)
            vertexBuffer.position(2)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            if (textureLocation >= 0) GLES20.glUniform1i(textureLocation, 0)
            if (textureSizeLocation >= 0) {
                GLES20.glUniform2f(textureSizeLocation, textureWidth.toFloat(), textureHeight.toFloat())
            }
            if (outputSizeLocation >= 0) {
                GLES20.glUniform2f(outputSizeLocation, viewportWidth.toFloat(), viewportHeight.toFloat())
            }
            if (timeLocation >= 0) {
                val elapsed = (System.nanoTime() - startedAtNanos) / 1_000_000_000f
                GLES20.glUniform1f(timeLocation, elapsed)
            }
            if (colorMatrixLocation >= 0) {
                GLES20.glUniformMatrix4fv(colorMatrixLocation, 1, false, colorMatrix, 0)
            }
            if (colorOffsetLocation >= 0) {
                GLES20.glUniform4fv(colorOffsetLocation, 1, colorOffset, 0)
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(pos)
            GLES20.glDisableVertexAttribArray(tex)
            if (newFrame) timing?.onDraw(startNs, reusableMailboxFrame.generation)
        }

        private fun drawPipeline(pipeline: RetroArchShaderRenderer, sourceWidth: Int, sourceHeight: Int) {
            var width = viewportWidth
            var height = viewportHeight
            if (!stretch) {
                val sourceAspect = sourceWidth.toFloat() / sourceHeight.coerceAtLeast(1).toFloat()
                val outputAspect = viewportWidth.toFloat() / viewportHeight.toFloat()
                if (outputAspect > sourceAspect) width = (viewportHeight * sourceAspect).toInt().coerceAtLeast(1)
                else height = (viewportWidth / sourceAspect).toInt().coerceAtLeast(1)
            }
            pipeline.draw(textureId, sourceWidth, sourceHeight, (viewportWidth - width) / 2, (viewportHeight - height) / 2,
                width, height, viewportWidth, viewportHeight, linearFiltering)
            // The pipeline changes the input texture's sampling; re-apply ours next time.
            appliedTextureFilter = -1
        }

        fun stagePipeline(pipeline: RetroArchShaders.Pipeline, onResult: (Boolean, String?) -> Unit) {
            synchronized(shaderRequestLock) {
                pendingPipeline = pipeline
                pendingFragmentSource = null
                pendingFragmentResult = onResult
            }
        }

        fun stagePassthrough(onResult: (Boolean, String?) -> Unit) {
            stageFragmentShader(PASSTHROUGH_FRAGMENT, onResult)
        }

        fun stageFragmentShader(source: String, onResult: (Boolean, String?) -> Unit) {
            synchronized(shaderRequestLock) {
                // Only the most recent selection matters. Settings closes the
                // picker immediately, so replacing an older uncompiled request
                // prevents unnecessary GPU work when users tap presets quickly.
                pendingFragmentSource = source
                pendingPipeline = null
                pendingFragmentResult = onResult
            }
        }

        private fun applyPendingFragmentShaderIfNeeded() {
            var pipeline: RetroArchShaders.Pipeline? = null
            val request = synchronized(shaderRequestLock) {
                pipeline = pendingPipeline
                val source = pendingFragmentSource
                if (source == null && pipeline == null) return
                val callback = pendingFragmentResult
                pendingFragmentSource = null
                pendingPipeline = null
                pendingFragmentResult = null
                source to callback
            }
            val requested = pipeline
            if (requested != null) {
                val next = RetroArchShaderRenderer(requested, es3)
                val error = next.init()
                if (error == null) {
                    pipelineRenderer?.release()
                    pipelineRenderer = next
                    activePipeline = requested
                }
                request.second?.invoke(error == null, error)
                return
            }

            val result = replaceFragmentShader(request.first ?: return)
            if (result.first) {
                pipelineRenderer?.release()
                pipelineRenderer = null
                activePipeline = null
            }
            request.second?.invoke(result.first, result.second)
        }

        private fun replaceFragmentShader(source: String): Pair<Boolean, String?> {
            val result = buildCompatibleProgram(source)
            val newProgram = result.first
            if (newProgram == 0) {
                return false to (result.second?.trim().takeUnless { it.isNullOrEmpty() }
                    ?: "shader compiler rejected this preset")
            }

            val old = program
            program = newProgram
            fragmentSource = source
            cacheProgramLocations()
            if (old != 0) GLES20.glDeleteProgram(old)
            return true to result.second
        }

        private fun buildCompatibleProgram(source: String): Pair<Int, String?> {
            val safeSource = ensureFragmentPrecision(source)
            val decorated = decorateFragmentShader(safeSource)
            val primary = buildProgram(VERTEX_SHADER, decorated)
            if (primary.first != 0) return primary.first to null

            // Retra's color-transform wrapper is standards-compliant GLES2, but
            // a small number of vendor compilers are stricter around rewritten
            // entry points. Retry the original preset verbatim before rejecting
            // it. Built-in presets are authored as standalone GLES2 shaders, so
            // this is a safe device-compatibility path. The same path is used
            // after EGL/context recreation, not only on the first selection.
            if (decorated != safeSource) {
                val fallback = buildProgram(VERTEX_SHADER, safeSource)
                if (fallback.first != 0) return fallback.first to COMPATIBILITY_MODE

                val primaryDetail = primary.second?.trim().orEmpty()
                val fallbackDetail = fallback.second?.trim().orEmpty()
                val detail = listOf(primaryDetail, fallbackDetail).firstOrNull { it.isNotEmpty() }
                    ?: "shader compiler rejected this preset"
                return 0 to detail
            }

            return 0 to (primary.second?.trim().takeUnless { it.isNullOrEmpty() }
                ?: "shader compiler rejected this preset")
        }

        private fun cacheProgramLocations() {
            if (program == 0) {
                positionLocation = -1
                texCoordLocation = -1
                textureLocation = -1
                textureSizeLocation = -1
                outputSizeLocation = -1
                timeLocation = -1
                colorMatrixLocation = -1
                colorOffsetLocation = -1
                return
            }
            positionLocation = GLES20.glGetAttribLocation(program, "aPosition")
            texCoordLocation = GLES20.glGetAttribLocation(program, "aTexCoord")
            textureLocation = GLES20.glGetUniformLocation(program, "uTexture")
            textureSizeLocation = GLES20.glGetUniformLocation(program, "uTextureSize")
            outputSizeLocation = GLES20.glGetUniformLocation(program, "uOutputSize")
            timeLocation = GLES20.glGetUniformLocation(program, "uTime")
            colorMatrixLocation = GLES20.glGetUniformLocation(program, "uRetraColorMatrix")
            colorOffsetLocation = GLES20.glGetUniformLocation(program, "uRetraColorOffset")
        }

        private fun ensureFragmentPrecision(source: String): String {
            if (PRECISION_LINE.containsMatchIn(source)) return source
            val version = VERSION_LINE.find(source)
            return if (version != null) {
                val end = version.range.last + 1
                source.substring(0, end) + "\nprecision mediump float;\n" + source.substring(end)
            } else {
                "precision mediump float;\n" + source
            }
        }

        private fun decorateFragmentShader(source: String): String {
            val safeSource = ensureFragmentPrecision(source)
            if ("uRetraColorMatrix" in safeSource || "retraUserMain" in safeSource) return safeSource
            val match = MAIN_FUNCTION.find(safeSource) ?: return safeSource
            val renamed = safeSource.replaceRange(
                match.range,
                match.value.replaceFirst(Regex("main\\s*\\("), "retraUserMain(")
            )
            val uniforms = "\nuniform mat4 uRetraColorMatrix;\nuniform vec4 uRetraColorOffset;\n"
            val precision = PRECISION_LINE.findAll(renamed).lastOrNull()
            val version = VERSION_LINE.find(renamed)
            val insertionEnd = precision?.range?.last ?: version?.range?.last
            val withUniforms = if (insertionEnd != null) {
                renamed.substring(0, insertionEnd + 1) + uniforms + renamed.substring(insertionEnd + 1)
            } else {
                uniforms + renamed
            }
            return withUniforms + """

                void main() {
                    retraUserMain();
                    gl_FragColor = clamp(uRetraColorMatrix * gl_FragColor + uRetraColorOffset, vec4(0.0), vec4(1.0));
                }
            """
        }

        private fun uploadLatestFrameIfNeeded(): Boolean {
            // Hot path: the GL thread acquires the newest completed frame directly
            // from the four-buffer mailbox. No UI-thread System.arraycopy and no
            // backlog of stale turbo frames can form.
            val mailbox = frameMailbox
            if (mailbox != null && mailbox.acquireLatestForRender(reusableMailboxFrame)) {
                if (reusableMailboxFrame.external) {
                    return copyDsFrame(reusableMailboxFrame.width, reusableMailboxFrame.height)
                }
                uploadPixels(
                    reusableMailboxFrame.pixels,
                    reusableMailboxFrame.width,
                    reusableMailboxFrame.height
                )
                return true
            }

            // Compatibility path for one-off snapshots submitted outside the normal
            // emulator producer/consumer flow (for example after a shader change).
            val bitmap = synchronized(frameLock) {
                if (!frameDirty || frameWidth <= 0 || frameHeight <= 0) return false
                val reusable = frameBitmap?.takeIf {
                    it.width == frameWidth && it.height == frameHeight && !it.isRecycled
                } ?: Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888).also {
                    frameBitmap?.recycle()
                    frameBitmap = it
                }
                reusable.setPixels(pendingPixels, 0, frameWidth, 0, 0, frameWidth, frameHeight)
                frameDirty = false
                reusable
            }
            uploadBitmap(bitmap)
            return false
        }

        private fun uploadPixels(pixels: IntArray, width: Int, height: Int) {
            if (width <= 0 || height <= 0 || pixels.size < width * height) return
            val reusable = frameBitmap?.takeIf {
                it.width == width && it.height == height && !it.isRecycled
            } ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                frameBitmap?.recycle()
                frameBitmap = it
            }
            // This conversion now happens on GLSurfaceView's dedicated render thread,
            // never on Android's UI/Choreographer thread.
            reusable.setPixels(pixels, 0, width, 0, 0, width, height)
            frameWidth = width
            frameHeight = height
            uploadBitmap(reusable)
        }

        private fun uploadBitmap(bitmap: Bitmap) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (textureWidth != bitmap.width || textureHeight != bitmap.height) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                textureWidth = bitmap.width
                textureHeight = bitmap.height
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            }
        }

        private fun createTexture(): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            return ids[0]
        }

        private fun buildProgram(vertex: String, fragment: String): Pair<Int, String?> {
            val v = compileShader(GLES20.GL_VERTEX_SHADER, vertex)
            if (v.first == 0) return 0 to v.second
            val f = compileShader(GLES20.GL_FRAGMENT_SHADER, fragment)
            if (f.first == 0) {
                GLES20.glDeleteShader(v.first)
                return 0 to f.second
            }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, v.first)
            GLES20.glAttachShader(p, f.first)
            GLES20.glLinkProgram(p)
            val status = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
            val error = if (status[0] == 0) GLES20.glGetProgramInfoLog(p)?.trim().takeUnless { it.isNullOrEmpty() } else null
            GLES20.glDeleteShader(v.first)
            GLES20.glDeleteShader(f.first)
            if (status[0] == 0) {
                GLES20.glDeleteProgram(p)
                return 0 to (error ?: "Shader link failed on this GPU")
            }
            return p to null
        }

        private fun compileShader(type: Int, source: String): Pair<Int, String?> {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val error = GLES20.glGetShaderInfoLog(shader)?.trim().takeUnless { it.isNullOrEmpty() }
                GLES20.glDeleteShader(shader)
                return 0 to (error ?: "Shader compile failed on this GPU")
            }
            return shader to null
        }

        companion object {
            private const val COMPATIBILITY_MODE = "compatibility-mode"
            private val MAIN_FUNCTION = Regex("""void\s+main\s*\(\s*(?:void)?\s*\)\s*\{""")
            private val VERSION_LINE = Regex("""(?m)^\s*#version[^\n]*""")
            private val PRECISION_LINE = Regex("""(?m)^\s*precision\s+\w+\s+\w+\s*;\s*$""")

            private const val VERTEX_SHADER = """
                attribute vec2 aPosition;
                attribute vec2 aTexCoord;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = vec4(aPosition, 0.0, 1.0);
                    vTexCoord = aTexCoord;
                }
            """
            private const val PASSTHROUGH_FRAGMENT = """
                precision mediump float;
                uniform sampler2D uTexture;
                uniform vec2 uTextureSize;
                uniform vec2 uOutputSize;
                uniform float uTime;
                varying vec2 vTexCoord;
                void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }
            """
            // Copies the DS SurfaceTexture into the pipeline's input texture with
            // the image's top row at row 0, as a Bitmap upload leaves it.
            private const val DS_BLIT_VERTEX = """
                attribute vec2 aPosition;
                uniform mat4 uTransform;
                varying vec2 vTexCoord;
                void main() {
                    vec2 uv = aPosition * 0.5 + 0.5;
                    vTexCoord = (uTransform * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
                    gl_Position = vec4(aPosition, 0.0, 1.0);
                }
            """
            private const val DS_BLIT_FRAGMENT = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES uTexture;
                varying vec2 vTexCoord;
                void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }
            """
        }
    }
}
