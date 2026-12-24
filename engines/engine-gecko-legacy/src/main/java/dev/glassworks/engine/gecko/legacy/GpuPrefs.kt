/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko.legacy

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.util.Log

/**
 * Gecko prefs for one graphics chip: the PowerVR SGX 530 and 540 (#3963, the Galaxy Tab 2). Gecko 144 draws in software
 * there and uploads the page in 1024x512 tiles. An old speed workaround for exactly these two chips sends the whole tile
 * where only a part changed (`ShouldUploadSubTextures`, gfx/gl/GLUploadHelpers.cpp), but Gecko has only that part at hand,
 * refuses the upload, and draws the old tile with red and blue swapped. Only a tile that lies on the screen whole updates.
 *
 * Gecko has one switch for its driver workarounds, so it goes off, on these chips alone
 * (docs/research/legacy-engine.md says what else it turns off there). The chip's name comes from OpenGL and is kept for
 * this build of Android. When it can't be had, Gecko starts as on every other panel.
 */
internal class GpuPrefs(
    private val logTag: String,
    private val build: String = Build.FINGERPRINT,
    private val ask: () -> String? = ::askOpenGl,
) {
    fun forThisDevice(context: Context): Map<String, Any> {
        val name = renderer(context)
        return forRenderer(name).also { if (it.isNotEmpty()) Log.i(logTag, "Graphics chip $name: Gecko's driver workarounds are off (#3963)") }
    }

    /** The chip's name, asked once for each build of Android; null when it isn't known. */
    private fun renderer(context: Context): String? {
        val kept = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (kept.getString(BUILD, null) == build) return kept.getString(NAME, null)
        if (kept.getString(ASKING, null) == build) {
            // The question ended the app the last time. Never again on this build.
            Log.w(logTag, "Asking for the graphics chip didn't return; it stays unknown")
            kept.edit().putString(BUILD, build).remove(NAME).remove(ASKING).commit()
            return null
        }
        kept.edit().putString(ASKING, build).commit() // written before a driver can crash
        // EGL14 throws only this. Anything else ends the app once, and the note above keeps the question from coming back.
        val name = try { ask()?.takeIf { it.isNotBlank() } } catch (e: IllegalArgumentException) { Log.w(logTag, "No answer from OpenGL", e); null }
        val e = kept.edit().remove(ASKING)
        // No answer is asked for again at the next start.
        if (name != null) e.putString(BUILD, build).putString(NAME, name)
        e.commit()
        return name
    }

    companion object {
        private const val FILE = "gecko-gpu"
        private const val BUILD = "build"
        private const val NAME = "renderer"
        private const val ASKING = "asking"

        /** Named as Gecko matches them (`GLContext::InitImpl`): the whole words, so no SGX 540's namesake counts. */
        private val STALE_TILES = Regex("""\bPowerVR\sSGX\s5[3-4]0\b""")

        fun forRenderer(renderer: String?): Map<String, Any> =
            if (renderer != null && STALE_TILES.containsMatchIn(renderer)) mapOf("gfx.work-around-driver-bugs" to false) else emptyMap()

        /**
         * GL_RENDERER, from a context of its own on a one-pixel surface. The display stays initialized: Android's own
         * drawing uses the same one.
         */
        private fun askOpenGl(): String? {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) return null
            val configs = arrayOfNulls<EGLConfig>(1)
            val want = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            val found = IntArray(1)
            if (!EGL14.eglChooseConfig(display, want, 0, configs, 0, 1, found, 0) || found[0] == 0) return null
            val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (context == null || context == EGL14.EGL_NO_CONTEXT) return null
            val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            try {
                if (surface == null || surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) return null
                return GLES20.glGetString(GLES20.GL_RENDERER)
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != null && surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
            }
        }
    }
}
