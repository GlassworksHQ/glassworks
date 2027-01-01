/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CSS_TEXT_FLAGS
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.ceil

/** A name that fits its box only by a fraction of a px, which the view's whole px leave out, isn't cut (#4293). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExactBoxCutTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun shown(t: TextView): String {
        val l = t.layout
        val text = l.text.toString()
        return if (l.getEllipsisCount(0) > 0) text.take(l.getEllipsisStart(0)) + "…" else text.trimEnd()
    }

    /** [text]'s width as GeckoView adds it up, device px. */
    private fun width(t: TextView, text: String) = GeckoTextCut.advances(text, t.paint, 40).sum() / 40f

    @Test fun aNameIsCutAtItsExactBox() {
        fun name(text: String, past: Float): String {
            val t = GeckoCutText(activity).apply { textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; this.text = text }
            t.paint.flags = t.paint.flags or CSS_TEXT_FLAGS
            t.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            val box = width(t, text) + past
            t.exactBox = box
            // The view has the whole px its parent could give it.
            t.measure(MeasureSpec.makeMeasureSpec(ceil(box).toInt() - 1, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            t.layout(0, 0, t.measuredWidth, t.measuredHeight)
            return shown(t)
        }
        for (text in listOf("Inside Door", "Pause all pumps", "Living Room Temperature")) {
            assertEquals("its box has room", text, name(text, 0.1f))
            assertTrue("its box hasn't", "…" in name(text, -0.5f))
        }
    }

    private val store = EntityStore().apply { putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "A"))) }

    /** What the texts [name] of a card show, [w] px wide, and how wide their views are. */
    private fun names(name: String, w: Int, json: String, make: (VitroCardContext, CardConfig) -> View): List<Pair<String, Int>> {
        val card = make(testContext(activity, store, theme = testTheme()), LovelaceParser.parseCard(JSONObject(json)))
        val host = LinearLayout(activity).apply { addView(card, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        repeat(2) {
            host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            host.layout(0, 0, w, host.measuredHeight)
        }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(card).filterIsInstance<GeckoCutText>().filter { it.text.toString() == name }.map { shown(it) to it.width - it.compoundPaddingLeft - it.compoundPaddingRight }
    }

    /** Where [view]'s own text shows ink in what [root] draws, px across the root: null where it draws none. */
    private fun ink(root: View, view: View): IntRange? {
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        val at = Rect(0, 0, view.width, view.height).also { (root as ViewGroup).offsetDescendantRectToMyCoords(view, it) }
        val back = bmp.getPixel(at.left, at.top)
        val columns = (maxOf(at.left - 2, 0) until minOf(at.right + 2, bmp.width)).filter { x -> (at.top until at.bottom).any { y -> bmp.getPixel(x, y).let { abs(Color.red(it) - Color.red(back)) > 60 } } }
        return if (columns.isEmpty()) null else columns.first()..columns.last()
    }

    /** What's laid out is painted too, centered as it was: a centered line on an endless one is far out of its view. */
    @Test fun aCenteredNameIsPainted() {
        val item = """{"entity":"switch.a","name":"Inside Door"}"""
        val cards = listOf<Pair<View, Int>>(
            GlanceCardView(testContext(activity, store, theme = testTheme()), LovelaceParser.parseCard(JSONObject("""{"type":"glance","entities":[$item,$item,$item]}"""))) to 405,
            GeckoCutText(activity).apply { textSize = 14f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER; text = "Inside Door"; paint.flags = paint.flags or CSS_TEXT_FLAGS; exactBox = width(this, "Inside Door") + 0.1f } to 0,
        )
        for ((card, wide) in cards) {
            val w = if (wide > 0) wide else kotlin.math.floor((card as GeckoCutText).exactBox!!).toInt()
            val host = LinearLayout(activity).apply { addView(card, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            repeat(3) {
                host.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                host.layout(0, 0, w, host.measuredHeight)
            }
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            for (name in all(card).filterIsInstance<GeckoCutText>().filter { it.text.toString() == "Inside Door" }) {
                val shows = ink(host, name)
                assertNotNull("$w px, ${name.width} px of view", shows)
                val left = Rect().also { host.offsetDescendantRectToMyCoords(name, it) }.left
                assertEquals("its middle", left + name.width / 2.0, (shows!!.first + shows.last + 1) / 2.0, 1.6)
                assertTrue("all of it: $shows", shows.last - shows.first > name.width - 6)
            }
        }
    }

    /** 157.775 px of name in a box of 158, as the container runs past the 1.5 px border GeckoView draws 1 px wide. */
    @Test fun aMushroomCardsName() = assertEquals(
        listOf("Pause all pumps" to 157),
        names("Pause all pumps", 256, """{"type":"custom:mushroom-entity-card","entity":"switch.a","name":"Pause all pumps","icon":"mdi:pause"}""", ::TileCardView),
    )

    /** In a card 170.67 CSS px wide, GeckoView cuts it at 213 and 420 dpi, where the paddings, icon and gap aren't whole px, and not at 1.5x (#4293). */
    @Test fun aMushroomCardsNameThatJustDoesntFit() {
        for ((qualifiers, w, cut) in listOf(Triple("213dpi", 227, true), Triple("420dpi", 445, true), Triple("240dpi", 256, false))) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+$qualifiers")
            val page = dev.glassworks.engine.vitro.ui.dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
            val card = TileCardView(testContext(page, store, theme = testTheme()), LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-entity-card","entity":"switch.a","name":"Pause all pumps","icon":"mdi:pause"}""")))
            repeat(2) { card.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); card.layout(0, 0, w, card.measuredHeight) }
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val name = shown(all(card).filterIsInstance<GeckoCutText>().first { it.text.startsWith("Pause") })
            assertEquals("$qualifiers: $name", cut, "\u2026" in name)
        }
    }

    /** 106.27 px of name in columns of 106.33 and 106.67. */
    /** Three across a 270 CSS px card at 420 and 213 dpi: 184.75 px of room for a name of 184.78, and 94.44 for 94.51. GeckoView cuts it there and not at 1.5x. */
    @Test fun aGlancesNamesThatJustDontFit() {
        val item = """{"entity":"switch.a","name":"Inside Door"}"""
        for ((qualifiers, slot, cut) in listOf(Triple("420dpi", 704.348, true), Triple("213dpi", 360.0, true), Triple("240dpi", 405.0, false))) {
            org.robolectric.RuntimeEnvironment.setQualifiers("+$qualifiers")
            val page = dev.glassworks.engine.vitro.ui.dashboardContext(Robolectric.buildActivity(Activity::class.java).setup().get(), null)
            val card = GlanceCardView(testContext(page, store, theme = testTheme()), LovelaceParser.parseCard(JSONObject("""{"type":"glance","entities":[$item,$item,$item]}""")))
            val w = slot.toInt()
            val grid = dev.glassworks.engine.vitro.ui.HaGridLayout(page, 12, 0f, 0f, stretch = false).apply { addView(card, dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(12)) }
            repeat(2) { grid.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED); grid.layout(0, 0, w, grid.measuredHeight) }
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val shown = all(card).filterIsInstance<GeckoCutText>().filter { it.text.startsWith("Inside") }.map(::shown)
            assertEquals("$qualifiers: $shown", List(3) { cut }, shown.map { "\u2026" in it })
        }
    }

    @Test fun aGlancesNames() {
        val item = """{"entity":"switch.a","name":"Inside Door"}"""
        for (w in 405..406) {
            val shown = names("Inside Door", w, """{"type":"glance","entities":[$item,$item,$item]}""", ::GlanceCardView)
            assertEquals("$w px: $shown", List(3) { "Inside Door" }, shown.map { it.first })
            assertTrue("some view is narrower: $shown", shown.any { it.second == 106 })
        }
    }
}
