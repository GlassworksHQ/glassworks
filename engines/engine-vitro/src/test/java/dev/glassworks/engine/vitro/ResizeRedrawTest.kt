/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.HaRipple
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardShadows
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** What got another size is drawn once for it, not again in the next frame (#4784). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h500dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResizeRedrawTest {
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun VitroView.card() = all(this).filterIsInstance<TileCardView>().single()
    private fun VitroView.asks() = all(card()).filter { it.isInvalidated() }.map { it.javaClass.simpleName }

    private fun page(theme: Map<String, String>? = null, check: (VitroView) -> Unit) {
        val store = EntityStore().apply { putLocal(EntityState("light.lounge", "on", mapOf("friendly_name" to "Lounge"))) }
        val tile = JSONObject().put("type", "tile").put("entity", "light.lounge")
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().put(tile))
        val view = JSONObject().put("title", "Home").put("type", "sections").put("max_columns", 1).put("sections", JSONArray().put(section))
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val owner = VitroView(controller.get(), store, 0xFF000000.toInt()).apply {
                useTestSession(testSession(store = store))
                if (theme != null) setThemes(ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(theme))))
            }
            controller.get().setContentView(owner)
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
            owner.rootView.invalidate()
            repeat(4) {
                hardwareFrame(owner)
                owner.viewTreeObserver.dispatchOnGlobalLayout()
                owner.viewTreeObserver.dispatchOnPreDraw()
            }
            hardwareFrame(owner)
            check(owner)
        }
    }

    private fun narrow(card: View) {
        val before = card.width
        val spec = MeasureSpec.makeMeasureSpec(before - 60, MeasureSpec.EXACTLY)
        card.measure(spec, MeasureSpec.makeMeasureSpec(card.height, MeasureSpec.EXACTLY))
        card.layout(card.left, card.top, card.left + before - 60, card.bottom)
        assertNotEquals(before, card.width)
    }

    @Test
    fun aResizedCardAsksForNoSecondFrame() = page { owner ->
        assertEquals("at rest", emptyList<String>(), owner.asks())
        narrow(owner.card())
        hardwareFrame(owner, idle = false)
        assertEquals("after the frame that drew it at its new size", emptyList<String>(), owner.asks())
    }

    @Test
    fun norDoesOneThatWasTouchedBefore() = page { owner ->
        val card = owner.card()
        card.drawableHotspotChanged(8f, 8f)
        assertTrue("it has its ripple now", (card.foreground as HaRipple).drawable != null)
        repeat(2) { hardwareFrame(owner) }
        assertEquals("at rest", emptyList<String>(), owner.asks())
        narrow(card)
        hardwareFrame(owner, idle = false)
        assertEquals("after the frame that drew it at its new size", emptyList<String>(), owner.asks())
        assertEquals("the ripple has the new size too", card.width, (card.foreground as HaRipple).drawable!!.bounds.width())
    }

    @Test
    @Config(sdk = [30])
    fun aRippleGoesOnThroughAResize() = page { owner ->
        val card = owner.card()
        val ripple = card.foreground as HaRipple
        card.drawableHotspotChanged(8f, 8f)
        ripple.state = intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed)
        hardwareFrame(owner, idle = false)
        narrow(card)
        hardwareFrame(owner, idle = false)
        assertEquals("the resize asks for nothing", emptyList<String>(), owner.asks())

        fun picture() = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { ripple.draw(Canvas(it)) }
        val early = picture()
        ShadowLooper.idleMainLooper(120, TimeUnit.MILLISECONDS)
        assertFalse("the ripple moved on", early.sameAs(picture()))
        hardwareFrame(owner, idle = false)
        ripple.drawable!!.invalidateSelf()
        assertTrue("and its next step is drawn", card.isInvalidated())
    }

    private val shadows = mapOf("ha-card-background" to "white", "ha-card-box-shadow" to "0 0 0 6px rgb(255,0,0)", "ha-card-border-width" to "0px")
    private fun VitroView.grounds() = all(this).filter { it.background is CardShadows.Sheet || it.foreground is CardShadows.Sheet }

    @Test
    fun norDoesAPageThatDrawsItsCardsShadows() = page(shadows) { owner ->
        val grounds = owner.grounds()
        assertTrue("the page draws the shadows", grounds.isNotEmpty())
        val before = grounds.map { it.width }
        owner.measure(MeasureSpec.makeMeasureSpec(owner.width - 200, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(owner.height, MeasureSpec.EXACTLY))
        owner.layout(0, 0, owner.measuredWidth, owner.measuredHeight)
        owner.viewTreeObserver.dispatchOnGlobalLayout()
        owner.viewTreeObserver.dispatchOnPreDraw()
        assertTrue("it got another size", grounds.zip(before).all { (ground, width) -> ground.width < width })
        hardwareFrame(owner, idle = false)
        assertEquals("after the frame that drew it at its new size", emptyList<View>(), grounds.filter { it.isInvalidated() })
    }

    @Test
    fun aShadowThatChangesIsDrawnAgain() = page(shadows) { owner ->
        val grounds = owner.grounds()
        repeat(2) { hardwareFrame(owner) }
        assertEquals("at rest", emptyList<View>(), grounds.filter { it.isInvalidated() })
        owner.card().applyStyleCss("ha-card { box-shadow: 0 0 0 9px rgb(0,0,255); }")
        ShadowLooper.idleMainLooper()
        owner.viewTreeObserver.dispatchOnPreDraw()
        assertTrue(grounds.any { it.isInvalidated() })
    }

    @Test
    fun aSheetStillAsksForWhatReallyChanged() {
        var asked = 0
        val callback = object : Drawable.Callback {
            override fun invalidateDrawable(who: Drawable) { asked++ }
            override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) = Unit
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
        }
        val sheet = CardShadows.Sheet {}.apply { inner = ColorDrawable(0xFF00FF00.toInt()); this.callback = callback }
        fun asks(change: () -> Unit): Int { asked = 0; change(); return asked }
        sheet.setBounds(0, 0, 100, 100)
        assertEquals("a new size", 0, asks { sheet.setBounds(0, 0, 80, 100) })
        assertEquals("a new color under the shadows", 1, asks { (sheet.inner as ColorDrawable).color = 0xFF0000FF.toInt() })
        assertEquals("new shadows", 1, asks(sheet::renew))
        sheet.inner = object : GradientDrawable() {
            override fun onBoundsChange(r: Rect) {
                super.onBoundsChange(r)
                sheet.renew()
            }
        }
        assertEquals("new shadows found while it's resized", 1, asks { sheet.setBounds(0, 0, 60, 100) })
    }
}
