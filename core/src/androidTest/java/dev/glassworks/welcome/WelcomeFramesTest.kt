/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The welcome's frames as a graphics driver draws them, out of sight: the tests on a computer never run its shaders. A
 * number that isn't one (a division by an empty ring's width) comes out black, over all of the picture; the night behind
 * the scene never is.
 */
@RunWith(AndroidJUnit4::class)
class WelcomeFramesTest {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var surface = EGL14.EGL_NO_SURFACE

    @Before fun aContextOfItsOwn() {
        EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
        val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        val want = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        assumeTrue("no OpenGL ES 3 here: the plain welcome", EGL14.eglChooseConfig(display, want, 0, configs, 0, 1, n, 0) && n[0] > 0)
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, W, EGL14.EGL_HEIGHT, H, EGL14.EGL_NONE), 0)
        assumeTrue("no context", context != EGL14.EGL_NO_CONTEXT && EGL14.eglMakeCurrent(display, surface, surface, context))
    }

    @After fun gone() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
    }

    @Test fun halfSizeGlassStillFillsAFullSizeSurface() {
        val r = WelcomeRenderer()
        assertTrue(r.problem.orEmpty(), r.make())
        try {
            val m = WelcomeMotion().apply { layout = WelcomeShow.Layout.about(W.toFloat(), H.toFloat()); level = WelcomeLevel.BARE }
            assertTrue(r.use(m.level, W / 2, H / 2))
            m.at(WelcomeMotion.BURST)
            assertTrue(r.draw(m, 0))
            val viewport = IntArray(4)
            GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, viewport, 0)
            assertArrayEquals(intArrayOf(0, 0, W, H), viewport)
        } finally {
            r.free()
        }
    }

    @Test fun everyMomentIsAPicture() {
        val r = WelcomeRenderer()
        assertTrue(r.problem.orEmpty(), r.make())
        val m = WelcomeMotion().apply { layout = WelcomeShow.Layout.about(W * 1.5f, H * 1.5f) }
        val dots = ByteBuffer.allocateDirect(W * H * 4).order(ByteOrder.nativeOrder())
        for (l in WelcomeLevel.entries) {
            assertTrue("$l ${r.problem}", r.use(l, W, H))
            m.level = l
            // The boot's picture, the breath, the burst and after it, on the way back, the lock and after it, at rest, on the way out.
            for ((t, gone, least) in listOf(Triple(m.start, -1f, 8f), Triple(1.9f, -1f, 9f), Triple(WelcomeMotion.BURST, -1f, 60f), Triple(2.3f, -1f, 60f), Triple(3.2f, -1f, 16f),
                Triple(4.5f, -1f, 12f), Triple(WelcomeMotion.LOCK, -1f, 20f), Triple(4.9f, -1f, 14f), Triple(7f, -1f, 12f), Triple(7.4f, 0.4f, 12f))) {
                m.at(t, gone)
                assertTrue(r.draw(m, 0))
                dots.clear()
                GLES30.glReadPixels(0, 0, W, H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, dots)
                var sum = 0L; var black = 0; var invalid = 0
                for (i in 0 until W * H) {
                    val alpha = dots.get(i * 4 + 3).toInt() and 255
                    // After the burst the glass lets setup's night and lamp through. Read it over the night alone.
                    val c = (0..2).sumOf {
                        val channel = dots.get(i * 4 + it).toInt() and 255
                        if (channel > alpha) invalid++
                        channel
                    } + (10 + 11 + 15) * (255 - alpha) / 255
                    sum += c
                    if (c < 6) black++
                }
                val mean = sum / (3f * W * H)
                Log.i(WelcomeGlass.TAG, "frame $l at $t${if (gone >= 0) " and $gone" else ""}: mean $mean, $black black")
                assertTrue("$l at $t, $gone: mean $mean", mean >= least)
                assertTrue("$l at $t, $gone: $invalid channels exceed alpha", invalid == 0)
                assertTrue("$l at $t, $gone: $black dots are black, the night is 10, 11, 15", black < W * H / 500)
                assertTrue("$l at $t: ${GLES30.glGetError()}", GLES30.glGetError() == GLES30.GL_NO_ERROR)
            }
        }
        r.free()
    }

    private companion object {
        const val W = 480
        const val H = 240
    }
}
