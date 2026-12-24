/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MarginCardFrame
import dev.glassworks.engine.vitro.ui.StackMarginFrame
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.applyStackBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A stack's fill, border and corners from its card_mod `:host { }`: it has none of its own (#4011's sample cards). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StackBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun box(css: String): View {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return View(activity).also { applyStackBox(it, ThemeResolver.parseCardMod(css, emptyMap()), ctx); it.layout(0, 0, 100, 60) }
    }

    private fun paddings(v: View) = listOf(v.paddingLeft, v.paddingTop, v.paddingRight, v.paddingBottom)

    @Test fun aHostsFillBorderAndCornersAreDrawnUnderItsPadding() {
        val v = box(":host { display: block; background: #102030; border: 2px solid #ff0000; border-radius: 20px; padding: 4px 6px; }")
        assertEquals("the border takes its room", listOf(8, 6, 8, 6), paddings(v))
        val b = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        assertEquals("the fill", Color.parseColor("#102030"), b.getPixel(50, 30))
        assertEquals("the border", Color.RED, b.getPixel(50, 0))
        assertEquals("the corner", 0, b.getPixel(1, 1))
    }

    @Test fun aStackWithoutThemHasNone() {
        val v = box(":host { padding: 4px 6px; border-radius: 20px; }")
        assertEquals(listOf(6, 4, 6, 4), paddings(v))
        assertNull(v.background)
        val none = box(":host { margin: 4px; }")
        assertEquals(listOf(0, 0, 0, 0), paddings(none))
        assertNull(none.background)
        assertNull("a border of none", box(":host { border: none; }").background)
    }

    /** Device parity run, `x-census-horizontal-stack-cardmod-mushroom-nav`: 16 px of margin, and the cell's height over 10 px of its own. */
    @Test fun aSectionsStackKeepsItsCellsHeightUnderItsMargin() {
        fun frame(chrome: Int?): Pair<MarginCardFrame, View> {
            val stack = View(activity)
            val f = (if (chrome == null) MarginCardFrame(activity, stack) else StackMarginFrame(activity, stack, chrome)).apply { setPadding(0, 16, 0, 0); addView(stack) }
            f.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY))
            f.layout(0, 0, f.measuredWidth, f.measuredHeight)
            return f to stack
        }
        val (f, stack) = frame(10)
        assertEquals(128, f.height)
        assertEquals(listOf(16, 16 + 138), listOf(stack.top, stack.bottom))
        assertEquals("nothing cuts it", false, f.clipChildren || f.clipToPadding)
        assertEquals("nor a hardware layer", true, dev.glassworks.engine.vitro.ui.LayerPool.spillsPastCard(f))
        // A row that fits its cards: 60 px of content and the margin make the cell.
        val tall = View(activity).apply { minimumHeight = 60 }
        val auto = StackMarginFrame(activity, tall, 10).apply { setPadding(0, 16, 0, 0); addView(tall, android.widget.FrameLayout.LayoutParams(-1, -1)) }
        auto.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(listOf(76, 86), listOf(auto.measuredHeight, tall.measuredHeight))
        assertEquals("another card gets what the margin leaves", listOf(16, 128), frame(null).second.let { listOf(it.top, it.bottom) })
    }
}
