/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.Window
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageCapture
import dev.glassworks.engine.ShowsPrivate
import dev.glassworks.platform.WindowPicture
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The panel's screen as one picture: the dashboard, and the panel's layers over it. The window is copied as it shows
 * ([WindowPicture]); a browser engine draws its page on a surface of its own, which that copy leaves see-through, so the
 * page's own picture ([PageCapture]) goes behind it. Where Android can't copy the window (Android 6 and 7, a dark
 * screen), the page and then each layer are drawn instead.
 */
class ScreenPicture(
    private val window: Window,
    private val root: ViewGroup,
    private val page: () -> Page?,
    /** The layer that makes a sleeping screen black: never part of a picture. */
    private val blackout: () -> View?,
    /** Something a picture leaves out is on screen: the settings menu, setup, a QR code. What [ShowsPrivate] is looked for here. */
    private val private: () -> Boolean,
) {
    private fun leftOut() = private() || ShowsPrivate.on(root)

    private val main = Handler(Looper.getMainLooper())

    /** Main thread. [asleep]: the screen is dark. [front]: the app is what the screen shows. [done] on any thread, once. */
    fun take(maxSide: Int, asleep: Boolean, front: Boolean, done: (PanelScreen.Shot) -> Unit) {
        if (leftOut()) return done(PanelScreen.Shot.Private)
        val w = root.width
        val h = root.height
        if ((!front && !asleep) || w <= 0 || h <= 0) return done(PanelScreen.Shot.Nothing)
        var once = false
        fun behind(below: Bitmap?) {
            // Too late: the picture went on without it.
            if (once) { below?.recycle(); return }
            once = true
            // Asleep with no page to show, there's only black.
            if (asleep && below == null) return done(PanelScreen.Shot.Nothing)
            val scale = (maxSide.toFloat() / max(w, h)).coerceAtMost(1f)
            // A panel short of memory gives no picture, and goes on: nothing here is worth the dashboard.
            val out = try {
                Bitmap.createBitmap((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            } catch (e: OutOfMemoryError) {
                Log.w(AppManage.TAG, "no memory for the screen's picture", e)
                below?.recycle()
                return done(PanelScreen.Shot.Nothing)
            }
            fun finish() {
                below?.recycle()
                // Looked at again: a menu that opened while the picture was taken may be in it.
                if (leftOut()) { out.recycle(); return done(PanelScreen.Shot.Private) }
                Thread({ done(encode(out, asleep)) }, "glassworks-picture").start()
            }
            if (asleep) { layers(out, scale, below); return finish() }
            WindowPicture.copy(window, root, out, main) { copied ->
                if (copied) under(out, scale, below) else layers(out, scale, below)
                finish()
            }
        }
        PageCapture.capture(page(), ::behind)
        // An engine whose page isn't drawing may never answer: go on without it.
        main.postDelayed({ behind(null) }, PAGE_MS)
    }

    private fun place(v: View) = RectF(v.left + v.translationX, v.top + v.translationY, v.right + v.translationX, v.bottom + v.translationY)

    /** The page's picture [below] what's in [out] already, in the page's place. */
    private fun under(out: Bitmap, scale: Float, below: Bitmap?) {
        val c = Canvas(out)
        c.scale(scale, scale)
        val behind = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OVER) }
        page()?.view?.let { v -> below?.let { c.drawBitmap(it, null, place(v), behind) } }
        c.drawColor(GROUND, PorterDuff.Mode.DST_OVER)
    }

    /** Everything drawn by hand, in the order the screen stacks it. */
    private fun layers(out: Bitmap, scale: Float, below: Bitmap?) {
        val c = Canvas(out)
        c.scale(scale, scale)
        c.drawColor(GROUND)
        val view = page()?.view
        val skip = blackout()
        val all = (0 until root.childCount).map(root::getChildAt).sortedBy { it.z }
        for (v in all) {
            if (v === skip || v.visibility != View.VISIBLE || v.alpha <= 0f) continue
            if (v === view) {
                below?.let { c.drawBitmap(it, null, place(v), Paint(Paint.FILTER_BITMAP_FLAG)) }
                continue
            }
            val saved = c.save()
            runCatching {
                c.translate(v.left.toFloat(), v.top.toFloat())
                c.concat(v.matrix)
                if (v.alpha < 1f) c.saveLayerAlpha(RectF(0f, 0f, v.width.toFloat(), v.height.toFloat()), (v.alpha * 255).roundToInt())
                v.draw(c)
            }.onFailure {
                // A layer only the graphics chip can draw (a hardware picture): the rest still shows.
                Log.w(AppManage.TAG, "a layer is missing from the screen's picture", it)
            }
            c.restoreToCount(saved)
        }
    }

    private fun encode(b: Bitmap, asleep: Boolean): PanelScreen.Shot = try {
        val out = ByteArrayOutputStream(64 * 1024)
        b.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        PanelScreen.Shot.Picture(out.toByteArray(), b.width, b.height, asleep)
    } catch (e: OutOfMemoryError) {
        Log.w(AppManage.TAG, "no memory for the screen's picture", e)
        PanelScreen.Shot.Nothing
    } finally {
        b.recycle()
    }

    private companion object {
        const val QUALITY = 82
        const val PAGE_MS = 3_000L
        val GROUND = 0xFF0A0B0F.toInt()
    }
}
