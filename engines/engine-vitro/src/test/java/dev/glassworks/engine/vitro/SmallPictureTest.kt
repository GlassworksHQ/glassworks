/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.SmallPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.ByteArrayOutputStream

/** A picture read small doesn't stay stretched: drawn larger, it's read again (#4039). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallPictureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val ctx by lazy { testContext(activity, EntityStore()) }
    private val got = ArrayList<Int>()
    private val picture = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.rgb(200, 120, 60)) }
        .let { b -> ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray() }
        .let { "data:image/jpeg;base64," + Base64.encodeToString(it, Base64.NO_WRAP) }

    private fun settle() {
        val end = System.nanoTime() + 10_000_000_000L
        do { idleMainLooper(); Thread.sleep(10) } while (VitroCardContext.pendingImageLoads.get() > 0 && System.nanoTime() < end)
        idleMainLooper()
    }

    private fun size(v: View, px: Int) {
        v.layoutParams = FrameLayout.LayoutParams(px, px)
        settle()
    }

    @Test fun oneThatGrowsIsReadAgainAndOneThatShrinksIsNot() {
        val view = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        SmallPicture(ctx, view) { view.width to view.height }.load(picture) { got += it!!.width }
        settle()
        assertEquals(listOf(64), got)
        size(view, 200)
        assertEquals("larger: read again, at no less than it's drawn", listOf(64, 256), got)
        size(view, 50)
        size(view, 180)
        assertEquals("smaller, and back within what it has", listOf(64, 256), got)
        size(view, 500)
        assertEquals(listOf(64, 256, 512), got)
    }

    /** Hidden until it has a picture, it has no size yet: read for the usual one, then for its own. */
    @Test fun oneWithoutASizeStartsAtTheUsualOne() {
        val view = View(activity)
        var side = 0
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        val small = SmallPicture(ctx, view, usual = 48f) { side to side }
        small.load(picture) { got += it!!.width }
        settle()
        assertTrue("$got", got.single() in ctx.px(48f)..2 * ctx.px(48f))
        side = 400
        small.look()
        settle()
        assertEquals(512, got.last())
    }

    @Test fun oneLetGoOfShowsNothingMore() {
        val view = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(60, 60)) })
        idleMainLooper()
        val small = SmallPicture(ctx, view) { view.width to view.height }
        small.load(picture) { got += it?.width ?: 0 }
        small.clear()
        settle()
        assertEquals(emptyList<Int>(), got)
    }
}
