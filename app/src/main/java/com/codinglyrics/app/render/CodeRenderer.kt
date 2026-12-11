package com.codinglyrics.app.render

import android.graphics.Typeface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Draws the generated TypeScript as glowing text on a pure black plane.
 *
 * Pipeline per frame:
 *   1. Render sharp syntax-colored glyphs (plus white hot characters and the
 *      cursor) into an off-screen texture with either a flat orthographic
 *      camera or a yaw/pitch perspective camera.
 *   2. Separable Gaussian blur of that texture at half resolution.
 *   3. Add the bloom back on top of the sharp text.
 *
 * In the default flat mode the camera is a critically damped spring that
 * scrolls vertically with the cursor. The cinematic mode adds the perspective
 * tilt and eases out to frame the whole file when the song ends.
 */
class CodeRenderer(private val typeface: Typeface? = null) {

    @Volatile
    private var layout: CodeLayout? = null

    @Volatile
    private var timeMs: Long = 0L

    @Volatile
    var flatMode: Boolean = true
        private set

    @Volatile
    var fixedDelta: Float? = null

    private var pendingAtlas: GlyphAtlas? = null
    private var atlas: GlyphAtlas? = null

    private var width = 0
    private var height = 0
    private var aspect = 9f / 16f

    private var textProgram = 0
    private var blurProgram = 0
    private var compositeProgram = 0

    private var textMvpLoc = -1
    private var textAtlasLoc = -1
    private var blurTexLoc = -1
    private var blurDirLoc = -1
    private var compositeSharpLoc = -1
    private var compositeBloomLoc = -1
    private var compositeStrengthLoc = -1

    private var atlasTexture = 0
    private var textVbo = 0
    private var fullscreenVbo = 0

    private var sharpFbo = 0
    private var sharpTexture = 0
    private var bloomFboA = 0
    private var bloomTextureA = 0
    private var bloomFboB = 0
    private var bloomTextureB = 0

    private val staticVertices = VertexSink()
    private val dynamicVertices = VertexSink()
    private var lastCounts: IntArray? = null
    private var lastLayout: CodeLayout? = null

    private val cameraX = Spring(0f, 0f, 8.5f)
    private val cameraY = Spring(0f, 0f, 8.5f)
    private val cameraZoom = Spring(1f, 0f, 6f)
    private var cameraInitialized = false
    private var lastFrameNanos = 0L

    private val projection = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val viewModel = FloatArray(16)
    private val mvp = FloatArray(16)

    @Synchronized
    fun setLayout(newLayout: CodeLayout?) {
        if (newLayout === layout) return
        layout = newLayout
        pendingAtlas?.bitmap?.recycle()
        pendingAtlas = newLayout?.let { GlyphAtlas.build(it.uniqueChars, typeface) }
        lastCounts = null
        lastLayout = null
        cameraInitialized = false
    }

    @Synchronized
    fun setFlatMode(enabled: Boolean) {
        if (flatMode == enabled) return
        flatMode = enabled
        cameraInitialized = false
    }

    fun setTime(ms: Long) {
        timeMs = ms
    }

    fun onSurfaceCreated() {
        textProgram = link(
            compile(GLES30.GL_VERTEX_SHADER, TEXT_VERTEX),
            compile(GLES30.GL_FRAGMENT_SHADER, TEXT_FRAGMENT)
        )
        blurProgram = link(
            compile(GLES30.GL_VERTEX_SHADER, FULLSCREEN_VERTEX),
            compile(GLES30.GL_FRAGMENT_SHADER, BLUR_FRAGMENT)
        )
        compositeProgram = link(
            compile(GLES30.GL_VERTEX_SHADER, FULLSCREEN_VERTEX),
            compile(GLES30.GL_FRAGMENT_SHADER, COMPOSITE_FRAGMENT)
        )

        textMvpLoc = GLES30.glGetUniformLocation(textProgram, "uMvp")
        textAtlasLoc = GLES30.glGetUniformLocation(textProgram, "uAtlas")
        blurTexLoc = GLES30.glGetUniformLocation(blurProgram, "uTex")
        blurDirLoc = GLES30.glGetUniformLocation(blurProgram, "uDir")
        compositeSharpLoc = GLES30.glGetUniformLocation(compositeProgram, "uSharp")
        compositeBloomLoc = GLES30.glGetUniformLocation(compositeProgram, "uBloom")
        compositeStrengthLoc = GLES30.glGetUniformLocation(compositeProgram, "uBloomStrength")

        atlasTexture = createTexture()
        textVbo = createBuffer()
        fullscreenVbo = createBuffer()

        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val buffer = directFloatBuffer(quad.size)
        buffer.put(quad).flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, fullscreenVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            quad.size * 4,
            buffer,
            GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        lastFrameNanos = 0L
        cameraInitialized = false
        lastCounts = null
        lastLayout = null

        // A fresh EGL context loses every texture, so rebuild the atlas.
        if (atlas != null) {
            atlas = null
            layout?.let { current ->
                pendingAtlas?.bitmap?.recycle()
                pendingAtlas = GlyphAtlas.build(current.uniqueChars, typeface)
            }
        }
    }

    fun onSurfaceChanged(w: Int, h: Int) {
        width = w
        height = h
        aspect = if (h > 0) w.toFloat() / h else 9f / 16f
        releaseFramebuffers()
        if (w > 0 && h > 0) {
            createFramebuffers(w, h)
        }
        cameraInitialized = false
    }

    fun drawFrame() {
        if (width <= 0 || height <= 0) return
        val now = System.nanoTime()
        val dt = fixedDelta ?: if (lastFrameNanos == 0L) {
            1f / 60f
        } else {
            ((now - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        }
        lastFrameNanos = now

        ensureAtlas()
        updateCamera(dt)

        val currentLayout = layout
        if (currentLayout == null || atlas == null || sharpFbo == 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }

        val counts = currentLayout.typedCounts(timeMs)
        if (lastLayout !== currentLayout || lastCounts?.contentEquals(counts) != true) {
            buildStaticVertices(currentLayout, counts)
            lastCounts = counts
            lastLayout = currentLayout
        }
        buildDynamicVertices(currentLayout)

        // 1. Sharp text (and hot white chars/cursor) into an off-screen texture.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sharpFbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFuncSeparate(
            GLES30.GL_SRC_ALPHA, GLES30.GL_ONE,
            GLES30.GL_ONE, GLES30.GL_ONE
        )
        GLES30.glUseProgram(textProgram)
        GLES30.glUniformMatrix4fv(textMvpLoc, 1, false, mvp, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glUniform1i(textAtlasLoc, 0)
        drawTextVertices(staticVertices)
        drawTextVertices(dynamicVertices)
        GLES30.glDisable(GLES30.GL_BLEND)

        // 2. Bloom: horizontal then vertical blur at half resolution.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomFboA)
        GLES30.glViewport(0, 0, width / 2, height / 2)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(blurProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sharpTexture)
        GLES30.glUniform1i(blurTexLoc, 0)
        GLES30.glUniform2f(blurDirLoc, 2.2f / (width / 2f), 0f)
        drawFullscreen()

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, bloomFboB)
        GLES30.glViewport(0, 0, width / 2, height / 2)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomTextureA)
        GLES30.glUniform1i(blurTexLoc, 0)
        GLES30.glUniform2f(blurDirLoc, 0f, 2.2f / (height / 2f))
        drawFullscreen()

        // 3. Composite sharp + bloom over pure black.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(compositeProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sharpTexture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bloomTextureB)
        GLES30.glUniform1i(compositeSharpLoc, 0)
        GLES30.glUniform1i(compositeBloomLoc, 1)
        GLES30.glUniform1f(compositeStrengthLoc, 1.55f)
        drawFullscreen()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUseProgram(0)
    }

    private fun buildStaticVertices(layout: CodeLayout, counts: IntArray) {
        staticVertices.reset()
        val activeLine = layout.cursorAt(timeMs).lineIndex
        for (lineIndex in layout.lines.indices) {
            val line = layout.lines[lineIndex]
            val typed = counts[lineIndex]
            if (typed <= 0) continue
            val distance = abs(lineIndex - activeLine)
            val lineAlpha = when {
                distance <= 2 -> 1f
                distance <= 5 -> 0.8f
                distance <= 9 -> 0.6f
                else -> 0.4f
            }
            val y = -(lineIndex + 0.5f) * CodeLayout.LINE_HEIGHT
            for (col in 0 until typed) {
                val styled = line.chars[col]
                if (styled.ch.isWhitespace()) continue
                staticVertices.glyph(
                    ch = styled.ch,
                    x = col * CodeLayout.CHAR_WIDTH,
                    y = y,
                    color = styled.color,
                    alpha = lineAlpha,
                    scale = 1f
                )
            }
        }
    }

    private fun buildDynamicVertices(layout: CodeLayout) {
        dynamicVertices.reset()
        layout.recentGlyphs(timeMs).forEach { recent ->
            dynamicVertices.glyph(
                ch = recent.ch,
                x = recent.x,
                y = recent.y,
                color = 0xFFFFFFFF.toInt(),
                alpha = recent.alpha * 0.95f,
                scale = 1.12f
            )
        }
        val cursor = layout.cursorAt(timeMs)
        val pulse = 0.78f + 0.22f * sin((timeMs % 1000L) / 1000f * 6.2831855f)
        dynamicVertices.glyph(
            ch = GlyphAtlas.BLOCK_CHAR,
            x = cursor.x,
            y = cursor.y,
            color = 0xFFFFFFFF.toInt(),
            alpha = 0.95f * pulse,
            scale = 1f
        )
    }

    private fun updateCamera(dt: Float) {
        val layout = layout ?: return
        val cursor = layout.cursorAt(timeMs)

        if (flatMode) {
            val viewWidth = max(layout.codeWidth * 1.55f, 16f)
            val viewHeight = viewWidth / aspect
            val targetX = layout.codeWidth / 2f
            val lastLine = (layout.lines.size - 1).coerceAtLeast(1)
            val progress = (cursor.lineIndex.toFloat() / lastLine).coerceIn(0f, 1f)
            val targetFraction = 0.33f + 0.27f * progress
            val targetY = cursor.y - (0.5f - targetFraction) * viewHeight
            if (!cameraInitialized) {
                cameraX.snap(targetX)
                cameraY.snap(targetY)
                cameraZoom.snap(1f)
                cameraInitialized = true
            } else {
                cameraX.update(targetX, dt)
                cameraY.update(targetY, dt)
                cameraZoom.snap(1f)
            }
            Matrix.orthoM(
                projection, 0,
                cameraX.value - viewWidth / 2f,
                cameraX.value + viewWidth / 2f,
                cameraY.value - viewHeight / 2f,
                cameraY.value + viewHeight / 2f,
                -1f, 1f
            )
            Matrix.setIdentityM(viewMatrix, 0)
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.multiplyMM(viewModel, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvp, 0, projection, 0, viewModel, 0)
            return
        }

        val endStart = layout.endMs + 700L
        val progress = if (timeMs <= endStart) {
            0f
        } else {
            smoothstep(((timeMs - endStart).toFloat() / 1500f).coerceIn(0f, 1f))
        }
        val viewWidth = VIEW_WIDTH
        val viewHeight = VIEW_WIDTH / aspect
        val fit = min(
            0.95f,
            min(
                viewWidth * 0.9f / max(layout.codeWidth, 1f),
                viewHeight * 0.9f / max(layout.codeHeight, 1f)
            )
        )
        val targetZoom = 1f + (fit - 1f) * progress
        val centerX = layout.maxColumns * CodeLayout.CHAR_WIDTH / 2f
        val centerY = -layout.codeHeight / 2f
        val targetX = cursor.x + (centerX - cursor.x) * progress
        val targetY = cursor.y + (centerY - cursor.y) * progress

        if (!cameraInitialized) {
            cameraX.snap(targetX)
            cameraY.snap(targetY)
            cameraZoom.snap(targetZoom)
            cameraInitialized = true
        } else {
            cameraX.update(targetX, dt)
            cameraY.update(targetY, dt)
            cameraZoom.update(targetZoom, dt)
        }

        val fov = 45f
        val distance = VIEW_WIDTH / (2f * tan(Math.toRadians(fov.toDouble() / 2.0)).toFloat() * aspect)
        Matrix.perspectiveM(projection, 0, fov, aspect, 0.1f, distance * 4f)
        Matrix.setLookAtM(
            viewMatrix, 0,
            0f, 0f, distance,
            0f, 0f, 0f,
            0f, 1f, 0f
        )
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.rotateM(modelMatrix, 0, PITCH_DEGREES, 1f, 0f, 0f)
        Matrix.rotateM(modelMatrix, 0, YAW_DEGREES, 0f, 1f, 0f)
        Matrix.scaleM(modelMatrix, 0, cameraZoom.value, cameraZoom.value, 1f)
        Matrix.translateM(modelMatrix, 0, -cameraX.value, -cameraY.value, 0f)
        Matrix.multiplyMM(viewModel, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, viewModel, 0)
    }

    private fun drawTextVertices(sink: VertexSink) {
        if (sink.floats == 0) return
        sink.prepare()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, textVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            sink.floats * 4,
            sink.buffer,
            GLES30.GL_DYNAMIC_DRAW
        )
        val stride = VERTEX_FLOATS * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 4 * 4)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, sink.floats / VERTEX_FLOATS)
    }

    private fun drawFullscreen() {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, fullscreenVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 2 * 4, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    @Synchronized
    private fun ensureAtlas() {
        val pending = pendingAtlas ?: return
        pendingAtlas = null
        if (atlasTexture == 0) atlasTexture = createTexture()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlasTexture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, pending.bitmap, 0)
        pending.bitmap.recycle()
        atlas = pending
    }

    private fun createFramebuffers(w: Int, h: Int) {
        val sharp = createFbo(w, h)
        sharpFbo = sharp.first
        sharpTexture = sharp.second
        val bloomA = createFbo(max(1, w / 2), max(1, h / 2))
        bloomFboA = bloomA.first
        bloomTextureA = bloomA.second
        val bloomB = createFbo(max(1, w / 2), max(1, h / 2))
        bloomFboB = bloomB.first
        bloomTextureB = bloomB.second
    }

    private fun createFbo(w: Int, h: Int): Pair<Int, Int> {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER,
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D,
            texture[0],
            0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            throw IllegalStateException("Framebuffer incomplete: $status")
        }
        return fbo[0] to texture[0]
    }

    private fun releaseFramebuffers() {
        if (sharpFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(sharpFbo), 0)
            GLES30.glDeleteTextures(1, intArrayOf(sharpTexture), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(bloomFboA), 0)
            GLES30.glDeleteTextures(1, intArrayOf(bloomTextureA), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(bloomFboB), 0)
            GLES30.glDeleteTextures(1, intArrayOf(bloomTextureB), 0)
            sharpFbo = 0
            bloomFboA = 0
            bloomFboB = 0
        }
    }

    private fun createTexture(): Int {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        return texture[0]
    }

    private fun createBuffer(): Int {
        val buffer = IntArray(1)
        GLES30.glGenBuffers(1, buffer, 0)
        return buffer[0]
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw IllegalStateException("Shader compile failed: $log")
        }
        return shader
    }

    private fun link(vertex: Int, fragment: Int): Int {
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vertex)
        GLES30.glAttachShader(program, fragment)
        GLES30.glLinkProgram(program)
        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vertex)
        GLES30.glDeleteShader(fragment)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw IllegalStateException("Program link failed: $log")
        }
        return program
    }

    private class Spring(var value: Float, var velocity: Float, private val omega: Float) {
        fun snap(target: Float) {
            value = target
            velocity = 0f
        }

        fun update(target: Float, dt: Float) {
            val step = dt.coerceIn(0f, 0.05f)
            val acceleration = omega * omega * (target - value) - 2f * omega * velocity
            velocity += acceleration * step
            value += velocity * step
        }
    }

    private inner class VertexSink {
        private var capacityFloats = 32_768
        var buffer: FloatBuffer = directFloatBuffer(capacityFloats)
        var floats = 0
            private set

        fun reset() {
            floats = 0
            buffer.clear()
        }

        fun prepare() {
            buffer.position(0)
            buffer.limit(floats)
        }

        fun glyph(ch: Char, x: Float, y: Float, color: Int, alpha: Float, scale: Float) {
            val uv = atlas?.uvRect(ch) ?: return
            val quadWidth = CodeLayout.CHAR_WIDTH * scale
            val quadHeight = CodeLayout.LINE_HEIGHT * scale
            val x0 = x - (quadWidth - CodeLayout.CHAR_WIDTH) / 2f
            val x1 = x0 + quadWidth
            val y0 = y - quadHeight / 2f
            val y1 = y + quadHeight / 2f
            val u0 = uv[0]
            val u1 = uv[2]
            // GLUtils.texImage2D places the bitmap's first (top) row at v = 0.
            val vTop = uv[1]
            val vBottom = uv[3]
            val r = ((color shr 16) and 0xFF) / 255f
            val g = ((color shr 8) and 0xFF) / 255f
            val b = (color and 0xFF) / 255f

            ensure(VERTEX_FLOATS * 6)
            vertex(x0, y0, u0, vBottom, r, g, b, alpha)
            vertex(x1, y0, u1, vBottom, r, g, b, alpha)
            vertex(x1, y1, u1, vTop, r, g, b, alpha)
            vertex(x0, y0, u0, vBottom, r, g, b, alpha)
            vertex(x1, y1, u1, vTop, r, g, b, alpha)
            vertex(x0, y1, u0, vTop, r, g, b, alpha)
        }

        private fun vertex(
            x: Float, y: Float, u: Float, v: Float,
            r: Float, g: Float, b: Float, a: Float
        ) {
            buffer.put(x).put(y).put(u).put(v).put(r).put(g).put(b).put(a)
            floats += VERTEX_FLOATS
        }

        private fun ensure(extra: Int) {
            if (floats + extra <= capacityFloats) return
            var newCapacity = capacityFloats
            while (newCapacity < floats + extra) newCapacity *= 2
            val next = directFloatBuffer(newCapacity)
            buffer.position(0)
            buffer.limit(floats)
            next.put(buffer)
            buffer = next
            capacityFloats = newCapacity
        }
    }

    companion object {
        private const val VIEW_WIDTH = 15f
        private const val YAW_DEGREES = -22f
        private const val PITCH_DEGREES = 8f
        private const val VERTEX_FLOATS = 8

        private fun smoothstep(value: Float): Float = value * value * (3f - 2f * value)

        private fun directFloatBuffer(size: Int): FloatBuffer =
            ByteBuffer.allocateDirect(size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()

    private val TEXT_VERTEX = """
        #version 300 es
        layout(location = 0) in vec2 aPos;
        layout(location = 1) in vec2 aUv;
        layout(location = 2) in vec4 aColor;
        uniform mat4 uMvp;
        out vec2 vUv;
        out vec4 vColor;
        void main() {
            vUv = aUv;
            vColor = aColor;
            gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    private val TEXT_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        in vec4 vColor;
        uniform sampler2D uAtlas;
        out vec4 fragColor;
        void main() {
            float a = texture(uAtlas, vUv).a;
            fragColor = vec4(vColor.rgb, vColor.a * a);
        }
    """.trimIndent()

    private val FULLSCREEN_VERTEX = """
        #version 300 es
        layout(location = 0) in vec2 aPos;
        out vec2 vUv;
        void main() {
            vUv = aPos * 0.5 + 0.5;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    private val BLUR_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uTex;
        uniform vec2 uDir;
        out vec4 fragColor;
        void main() {
            vec4 sum = texture(uTex, vUv) * 0.227027;
            sum += texture(uTex, vUv + uDir * 1.384615) * 0.316216;
            sum += texture(uTex, vUv - uDir * 1.384615) * 0.316216;
            sum += texture(uTex, vUv + uDir * 3.230769) * 0.070270;
            sum += texture(uTex, vUv - uDir * 3.230769) * 0.070270;
            fragColor = sum;
        }
    """.trimIndent()

    private val COMPOSITE_FRAGMENT = """
        #version 300 es
        precision mediump float;
        in vec2 vUv;
        uniform sampler2D uSharp;
        uniform sampler2D uBloom;
        uniform float uBloomStrength;
        out vec4 fragColor;
        void main() {
            vec4 sharp = texture(uSharp, vUv);
            vec4 bloom = texture(uBloom, vUv);
            fragColor = vec4(sharp.rgb + bloom.rgb * uBloomStrength, 1.0);
        }
    """.trimIndent()
    }
}
