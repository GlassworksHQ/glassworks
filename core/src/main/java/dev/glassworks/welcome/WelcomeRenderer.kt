/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.opengl.EGL14
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws one moment of a [WelcomeShow]: its glass into a picture, that picture's bright parts blurred small, and both over
 * the night with the light. Needs an OpenGL ES 3 context that is current; everything it makes there goes with [free].
 */
class WelcomeRenderer {
    private class Program(val id: Int) {
        private val at = HashMap<String, Int>()
        operator fun get(name: String): Int = at.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    }

    /** A picture to draw into. */
    private class Sheet(val width: Int, val height: Int, format: Int = GLES30.GL_RGBA8) {
        val texture: Int
        val frame: Int
        init {
            val n = IntArray(1)
            GLES30.glGenTextures(1, n, 0); texture = n[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
            for (p in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_LINEAR)
            for (p in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glGenFramebuffers(1, n, 0); frame = n[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        }

        /** All of it is drawn anew: the chip needn't fetch what was there. */
        fun into() {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
            GLES30.glViewport(0, 0, width, height)
            GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, COLOR, 0)
        }

        fun free() { GLES30.glDeleteTextures(1, intArrayOf(texture), 0); GLES30.glDeleteFramebuffers(1, intArrayOf(frame), 0) }
        private companion object { val COLOR = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0) }
    }

    /** The pictures one size of the scene needs. */
    private class Set(val width: Int, val height: Int) {
        val scene = Sheet(width, height)
        val near = List(2) { Sheet(maxOf(width / 4, 1), maxOf(height / 4, 1)) }
        val far = List(2) { Sheet(maxOf(width / 14, 1), maxOf(height / 14, 1)) }
        /** Ten bits a color: it's dark, and read at four times its brightness. */
        val glow = Sheet(near[0].width, near[0].height, GLES30.GL_RGB10_A2)
        fun free() { scene.free(); glow.free(); (near + far).forEach { it.free() } }
    }

    private val instances: FloatBuffer = ByteBuffer.allocateDirect(4 * WelcomeShow.FLOATS * WelcomeShow.MOST).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var level = WelcomeLevel.FULL
    private lateinit var piece: Program
    private lateinit var soften: Program
    private lateinit var glow: Program
    private lateinit var calm: Program
    private lateinit var burst: Program
    private val bursts = HashMap<Boolean, Program>()
    private val buffers = IntArray(3)
    private val arrays = IntArray(2)
    private var set: Set? = null

    /** Why it can't draw here, or null. */
    var problem: String? = null
        private set

    /** Makes what doesn't depend on the size. False, with [problem], where the chip or its driver won't. */
    fun make(): Boolean = try {
        piece = program(WelcomeShaders.pieceVertex(), WelcomeShaders.piece())
        soften = program(WelcomeShaders.wholeVertex(), WelcomeShaders.blur())
        glow = program(WelcomeShaders.wholeVertex(), WelcomeShaders.glow())
        calm = program(WelcomeShaders.wholeVertex(), WelcomeShaders.light(burst = false))
        GLES30.glGenBuffers(3, buffers, 0)
        GLES30.glGenVertexArrays(2, arrays, 0)
        still(buffers[0], floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        still(buffers[1], floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f))
        GLES30.glBindVertexArray(arrays[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        corner()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[2])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instances.capacity() * 4, null, GLES30.GL_STREAM_DRAW)
        var o = 0
        intArrayOf(3, 3, 3, 4, 4, 4).forEachIndexed { i, n ->
            GLES30.glEnableVertexAttribArray(i + 1)
            GLES30.glVertexAttribPointer(i + 1, n, GLES30.GL_FLOAT, false, WelcomeShow.FLOATS * 4, o * 4)
            GLES30.glVertexAttribDivisor(i + 1, 1)
            o += n
        }
        GLES30.glBindVertexArray(arrays[1])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[1])
        corner()
        GLES30.glBindVertexArray(0)
        checked("made")
    } catch (e: IllegalStateException) { problem = e.message; false }

    private fun still(buffer: Int, v: FloatArray) {
        val b = ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(v).apply { position(0) }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffer)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, v.size * 4, b, GLES30.GL_STATIC_DRAW)
    }

    private fun corner() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
    }

    private fun program(vertex: String, fragment: String): Program {
        val p = GLES30.glCreateProgram()
        val shaders = listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment).map { (kind, source) ->
            val s = GLES30.glCreateShader(kind)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            GLES30.glAttachShader(p, s)
            s
        }
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { shaders.joinToString(" ") { GLES30.glGetShaderInfoLog(it).orEmpty() } + GLES30.glGetProgramInfoLog(p) }
        shaders.forEach { GLES30.glDeleteShader(it) }
        return Program(p)
    }

    private fun checked(what: String): Boolean {
        val e = GLES30.glGetError()
        if (e != GLES30.GL_NO_ERROR) problem = "$what-${Integer.toHexString(e)}"
        return e == GLES30.GL_NO_ERROR
    }

    /** From now on this much is drawn, [width] by [height] pixels. */
    fun use(level: WelcomeLevel, width: Int, height: Int): Boolean = try {
        burst = bursts.getOrPut(level.split) { program(WelcomeShaders.wholeVertex(), WelcomeShaders.light(burst = true, split = level.split)) }
        if (set?.let { it.width == width && it.height == height } != true) {
            set?.free()
            set = Set(width, height)
        }
        this.level = level
        checked("$level-$width-$height")
    } catch (e: IllegalStateException) { problem = e.message; false }

    private val size = IntArray(2)

    /** Draws [m] into the [target] framebuffer, 0 the surface's own. [grain] changes the dither from frame to frame. */
    fun draw(m: WelcomeShow, grain: Int, target: Int = 0): Boolean {
        val set = set ?: return false
        // TextureView can restore a full-size buffer on wake even when the view's size never changed.
        // Only the last pass goes there. Its viewport must fill the actual buffer, even for half-size glass.
        if (target == 0) {
            val display = EGL14.eglGetCurrentDisplay()
            val surface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
            if (!EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, size, 0) ||
                !EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, size, 1) || size[0] <= 0 || size[1] <= 0) return false
        }
        val w = m.layout.width; val h = m.layout.height
        set.scene.into()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(piece.id)
        GLES30.glUniform2f(piece["Z"], w, h)
        GLES30.glUniform2f(piece["O"], m.cx, m.cy)
        GLES30.glUniform1f(piece["P"], m.depth)
        GLES30.glUniform1f(piece["V"], m.sweep)
        GLES30.glUniform1f(piece["W"], m.merge)
        GLES30.glBindVertexArray(arrays[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[2])
        instances.clear()
        instances.put(m.pieces, 0, m.count * WelcomeShow.FLOATS).flip()
        // Made anew, so the chip can still read the last frame's.
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instances.capacity() * 4, null, GLES30.GL_STREAM_DRAW)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, instances.limit() * 4, instances)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, m.count)

        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(arrays[1])
        GLES30.glUseProgram(soften.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        val (n0, n1) = set.near
        blur(set.scene, n0, 1f, 0f, bright = true); blur(n0, n1, 0f, 1f); blur(n1, n0, 2f, 0f); blur(n0, n1, 0f, 2f)
        val (f0, f1) = set.far
        blur(n1, f0, 1f, 0f); blur(f0, f1, 0f, 1f); blur(f1, f0, 2f, 0f); blur(f0, f1, 0f, 2f)

        set.glow.into()
        GLES30.glUseProgram(glow.id)
        texture(0, n1); texture(1, f1)
        GLES30.glUniform1i(glow["G"], 0); GLES30.glUniform1i(glow["H"], 1)
        GLES30.glUniform2f(glow["C"], m.cx / w, 1f - m.cy / h)
        GLES30.glUniform1f(glow["W"], m.halo)
        GLES30.glUniform1f(glow["Y"], m.rays)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        val bursting = m.flare > 0.004f || m.flash > 0.004f || (0..3).any { m.rings[it * 4 + 3] > 0.004f || m.rings[it * 4 + 2] > 0.05f }
        val p = if (bursting) burst else calm
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        if (target == 0) GLES30.glViewport(0, 0, size[0], size[1]) else GLES30.glViewport(0, 0, set.width, set.height)
        GLES30.glUseProgram(p.id)
        texture(0, set.scene); texture(1, set.glow)
        GLES30.glUniform1i(p["T"], 0); GLES30.glUniform1i(p["G"], 1)
        GLES30.glUniform2f(p["Z"], w, h)
        GLES30.glUniform2f(p["C"], m.cx, m.cy)
        GLES30.glUniform4fv(p["L"], 1, m.lights, 0)
        GLES30.glUniform3fv(p["J"], 1, m.lit, 0)
        GLES30.glUniform1f(p["X"], m.exposure)
        GLES30.glUniform1f(p["B"], m.through)
        GLES30.glUniform1f(p["M"], (grain % 97).toFloat())
        if (bursting) {
            GLES30.glUniform1f(p["I"], m.flare)
            GLES30.glUniform1f(p["F"], m.flash)
            GLES30.glUniform4fv(p["N"], 4, m.rings, 0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
        return true
    }

    private fun texture(unit: Int, s: Sheet) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, s.texture) }

    private fun blur(from: Sheet, to: Sheet, x: Float, y: Float, bright: Boolean = false) {
        to.into()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, from.texture)
        GLES30.glUniform2f(soften["S"], x / to.width, y / to.height)
        GLES30.glUniform1f(soften["K"], if (bright) 1f else 0f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /**
     * What [m] costs, in milliseconds: drawn [times] times out of sight, until the chip is done with it. The first one,
     * which also gets the driver ready, isn't counted.
     */
    fun cost(m: WelcomeShow, times: Int = 3, active: () -> Boolean = { true }): Float {
        val set = set ?: return Float.MAX_VALUE
        val out = Sheet(set.width, set.height)
        try {
            var sum = 0L
            for (i in 0..times) {
                if (!active()) return Float.MAX_VALUE
                val from = System.nanoTime()
                draw(m, i, out.frame)
                finish(out.frame)
                if (i > 0) sum += System.nanoTime() - from
            }
            return sum / times / 1e6f
        } finally { out.free() }
    }

    private val one: ByteBuffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())

    /** Reading a dot back is the one wait every driver keeps. */
    private fun finish(frame: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frame)
        GLES30.glReadPixels(0, 0, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, one)
    }

    /** All it made on the chip, now. */
    fun free() {
        set?.free()
        set = null
        if (::piece.isInitialized) GLES30.glDeleteProgram(piece.id)
        if (::soften.isInitialized) GLES30.glDeleteProgram(soften.id)
        if (::calm.isInitialized) GLES30.glDeleteProgram(calm.id)
        if (::glow.isInitialized) GLES30.glDeleteProgram(glow.id)
        bursts.values.forEach { GLES30.glDeleteProgram(it.id) }
        bursts.clear()
        GLES30.glDeleteBuffers(3, buffers, 0)
        GLES30.glDeleteVertexArrays(2, arrays, 0)
    }
}
