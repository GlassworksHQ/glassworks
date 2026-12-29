/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import dev.glassworks.engine.vitro.cards.ButtonChip
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h900dp-mdpi")
class ViewportResizeTest {
    private val tile = """{"type":"tile","entity":"light.test"}"""
    private val pinned = """{"type":"tile","entity":"light.test","card_mod":{
        "style":"ha-card { position: fixed; bottom: 24px; left: 25%; width: 50%; }"}}"""
    private val buttons = """{"type":"entities","entities":[{"type":"buttons",
        "entities":[${List(10) { "\"light.test\"" }.joinToString()}]}]}"""

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun VitroView.resize(w: Int, h: Int) {
        layoutParams = layoutParams.apply {
            width = w
            height = h
        }
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals(w, width)
        assertEquals(h, height)
    }

    private fun Activity.page(w: Int, h: Int, card: String): VitroView {
        val states = EntityStore().apply { putLocal(EntityState("light.test", "on", mapOf("friendly_name" to "Lamp"))) }
        val owner = VitroView(this, states, 0xff111111.toInt()).apply {
            useTestSession(testSession(store = states))
            applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", true))
        }
        setContentView(owner, ViewGroup.LayoutParams(w, h))
        owner.resize(w, h)
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""
            {"views":[{"type":"sections","max_columns":4,"sections":[
              {"type":"grid","cards":[$card,$tile]},
              {"type":"grid","cards":[$tile]},
              {"type":"grid","cards":[$tile]}]}]}
        """)), null)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        return owner
    }

    private fun VitroView.snapshot() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    private fun VitroView.buttonScroller() = generateSequence<View>(views(this).filterIsInstance<ButtonChip>().first()) {
        it.parent as? View
    }.filterIsInstance<HorizontalScrollView>().firstOrNull()

    private fun compare(card: String, from: Int, to: Int, height: Int, finalHeight: Int = height) {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = ctrl.get().page(from, height, card)
            val frame = views(owner).filterIsInstance<SectionsViewLayout>().single()
            val original = views(owner).filter { it is TileCardView || it is ButtonChip }.toList()
            owner.resize(to, finalHeight)
            assertSame(frame, views(owner).filterIsInstance<SectionsViewLayout>().single())
            assertEquals(original, views(owner).filter { it is TileCardView || it is ButtonChip }.toList())
            if (card == pinned) {
                val pin = views(owner.overlayLayer).filterIsInstance<TileCardView>().single()
                assertEquals(to / 2, pin.width)
                assertEquals(to / 4, pin.left)
                assertEquals(finalHeight, pin.height)
            } else {
                assertEquals(10, original.filterIsInstance<ButtonChip>().size)
                assertEquals(to <= 450 || finalHeight <= 500, owner.buttonScroller() != null)
            }
            val actual = owner.snapshot()
            try {
                Robolectric.buildActivity(Activity::class.java).setup().use { freshCtrl ->
                    val fresh = freshCtrl.get().page(to, finalHeight, card)
                    val expected = fresh.snapshot()
                    try {
                        assertTrue("resized page must match a fresh load at $to × $finalHeight", expected.sameAs(actual))
                    } finally {
                        expected.recycle()
                    }
                }
            } finally {
                actual.recycle()
            }
        }
    }

    @Test fun pinnedTileTracksItsWindowWithThreeColumns() = compare(pinned, 1280, 1200, 800)
    @Test fun buttonsWrapWhenLeavingPhoneWidth() = compare(buttons, 400, 500, 900)
    @Test fun buttonsScrollWhenEnteringPhoneWidth() = compare(buttons, 500, 400, 900)
    @Test fun rotationUpdatesBothPinnedAxesInOneColumn() = compare(pinned, 400, 580, 580, 400)
    @Test fun shortWindowUsesThePhoneRow() = compare(buttons, 500, 500, 900, 500)

    @Test
    fun theKeyboardAndAnUnchangedSizeLeaveTheRowAlone() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = ctrl.get().page(500, 900, buttons)
            val chip = views(owner).filterIsInstance<ButtonChip>().first()
            var changes = 0
            val stop = owner.viewport.watch { changes++ }
            owner.viewport.keyboardOpen = { true }
            owner.resize(500, 400)
            assertNull(owner.buttonScroller())
            owner.viewport.keyboardOpen = { false }
            owner.resize(500, 900)
            owner.resize(500, 900)
            stop()
            assertEquals(0, changes)
            assertSame(chip, views(owner).filterIsInstance<ButtonChip>().first())
        }
    }

    @Test
    fun stablePhoneModeKeepsTheScrollerAndItsPosition() {
        Robolectric.buildActivity(Activity::class.java).setup().use { ctrl ->
            val owner = ctrl.get().page(400, 900, buttons)
            fun scroller() = checkNotNull(owner.buttonScroller())
            val row = scroller()
            row.scrollTo(42, 0)
            assertEquals(42, row.scrollX)
            owner.resize(450, 900)
            assertSame(row, scroller())
            assertEquals(42, row.scrollX)
            owner.resize(450, 900)
            assertSame(row, scroller())
            assertEquals(42, row.scrollX)
        }
    }
}
