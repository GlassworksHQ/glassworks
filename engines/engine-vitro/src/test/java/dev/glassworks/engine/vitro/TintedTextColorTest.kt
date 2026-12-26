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
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.cards.CoverFavoritesView
import dev.glassworks.engine.vitro.cards.CoverMode
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs

/**
 * The colors texts are drawn in, read from the drawing (#4408). HA lays a positioned `::before` over some texts, so they
 * take part of its tint; the expected values are those of HA's captures (frontend 20261125.1).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-land-xxhdpi")
class TintedTextColorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx(dark: Boolean = true) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), dark),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun View.text(text: String): TextView = all(this).filterIsInstance<TextView>().single { it.text.toString() == text && it.visibility == View.VISIBLE }

    private fun card(view: View, cssWidth: Int): View = view.apply {
        ShadowLooper.idleMainLooper()
        measure(View.MeasureSpec.makeMeasureSpec((cssWidth * resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun sheet(id: String, dark: Boolean = true) = MoreInfoSheet(ctx(dark)) {}.also {
        activity.setContentView(it)
        it.show(id)
        ShadowLooper.idleMainLooper()
    }

    /** The color of [text]'s strokes as [root] draws them on [page]: the px of its box furthest from the box's corner. */
    private fun ink(root: View, text: View, page: Int = Color.BLACK): Int {
        val drawn = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(drawn).apply { drawColor(page) })
        val (left, top) = generateSequence(text) { if (it === root) null else it.parent as View }.takeWhile { it !== root }
            .fold(0 to 0) { (x, y), v -> x + v.left to y + v.top }
        val px = (maxOf(0, top) until minOf(root.height, top + text.height)).flatMap { y ->
            (maxOf(0, left) until minOf(root.width, left + text.width)).map { x -> drawn.getPixel(x, y) }
        }
        fun far(c: Int) = maxOf(abs(Color.red(c) - Color.red(px[0])), abs(Color.green(c) - Color.green(px[0])), abs(Color.blue(c) - Color.blue(px[0])))
        return px.maxBy(::far)
    }

    private fun assertColor(what: String, r: Int, g: Int, b: Int, drawn: Int) {
        val off = maxOf(abs(Color.red(drawn) - r), abs(Color.green(drawn) - g), abs(Color.blue(drawn) - b))
        assertTrue("$what: ($r,$g,$b) in HA, drawn (${Color.red(drawn)},${Color.green(drawn)},${Color.blue(drawn)})", off <= 3)
    }

    private fun assertLabel(what: String, r: Int, g: Int, b: Int, label: TextView, page: Int = Color.BLACK) =
        assertColor(what, r, g, b, ink(generateSequence(label as View) { it.parent as? View }.first { it.isClickable }, label, page))

    /** A state's 0.7 is there once, whether its line fits or scrolls: not on the view too, which goes over the marquee's mask. */
    @Test fun aBubbleStateIsAsStrongScrollingAsStandingStill() {
        put("light.k", "on", "friendly_name" to "Kitchen", "effect" to "A rather long effect that scrolls")
        val drawn = listOf(600, 150).map { width ->
            val json = """{"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "light.k", "show_attribute": true, "attribute": "effect", "show_state": true}"""
            val view = card(BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))), width)
            val line = all(view).filterIsInstance<BubbleTextLine>().single { "effect" in it.wholeText && it.visibility == View.VISIBLE }
            assertEquals("scrolls at $width", width == 150, line.clipRightPx != null)
            assertEquals("the view's own opacity", 1f, line.alpha, 0f)
            ink(line, line)
        }
        // 0.7 of --primary-text-color's 225, on black.
        for (c in drawn) assertColor("the state", 158, 158, 158, c)
    }

    @Test fun aLocksButtonsTintTheirLabels() {
        for (dark in listOf(true, false)) {
            val page = if (dark) Color.BLACK else Color.WHITE
            put("lock.d", "jammed", "friendly_name" to "Door", "supported_features" to 1)
            val grey = if (dark) 194 else 54
            sheet("lock.d", dark).let { s -> for (t in listOf("Lock", "Unlock")) assertLabel(t, grey, grey, grey, s.text(t), page) }
            put("lock.d", "unlocked", "friendly_name" to "Door", "supported_features" to 1)
            // The open lock's red.
            val (r, g, b) = if (dark) listOf(229, 193, 191) else listOf(65, 29, 27)
            assertLabel("Open door", r, g, b, sheet("lock.d", dark).text("Open door"), page)
        }
    }

    @Test fun aButtonsPressTintsItsLabel() {
        for (domain in listOf("button", "input_button")) {
            put("$domain.b", "2026-12-25T10:00:00+00:00", "friendly_name" to "Restart")
            assertLabel(domain, 194, 194, 194, sheet("$domain.b").text("Press"))
        }
    }

    @Test fun anAlarmsDisarmTintsItsLabel() {
        put("alarm_control_panel.a", "triggered", "friendly_name" to "Alarm", "supported_features" to 3)
        assertLabel("Disarm", 194, 194, 194, sheet("alarm_control_panel.a").text("Disarm"))
    }

    @Test fun aCoversFavoritePositionsTintTheirLabels() {
        for (dark in listOf(true, false)) {
            val view = CoverFavoritesView(ctx(dark))
            view.bind(listOf(25.0, 75.0), current = 75.0, disabled = false, mode = CoverMode.POSITION)
            activity.setContentView(view)
            card(view, 384)
            val page = if (dark) Color.BLACK else Color.WHITE
            val grey = if (dark) 194 else 54
            assertLabel("25%", grey, grey, grey, view.text("25%"), page)
            // Where the cover is: the open cover's purple.
            val tint = ctx(dark).theme.activeColor("cover")
            fun part(of: (Int) -> Int) = (0.8f * of(ctx(dark).theme.primaryTextColor) + 0.2f * of(tint)).toInt()
            assertLabel("75%", part(Color::red), part(Color::green), part(Color::blue), view.text("75%"), page)
        }
    }

    @Test fun aGlanceItemWithoutItsEntityTintsItsTextsUntilItsBack() {
        put("light.k", "on", "friendly_name" to "Kitchen")
        val view = GlanceCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": ["light.k", "light.gone"]}""")))
        activity.setContentView(view)
        store.markSnapshot(emptySet())
        card(view, 600)
        for (t in listOf("Entity not found", "light.gone")) assertColor(t, 229, 218, 198, ink(view, view.text(t)))
        assertColor("the one that's there", 225, 225, 225, ink(view, view.text("Kitchen")))
        put("light.gone", "on", "friendly_name" to "Found")
        card(view, 600)
        assertColor("found again", 225, 225, 225, ink(view, view.text("Found")))
    }

    @Test fun aHeadingBadgeTakesTheCardsOwnTextColor() {
        put("sensor.t", "21.4", "friendly_name" to "Temperature")
        fun state(ctx: VitroCardContext, style: String?): Int {
            val json = JSONObject("""{"type": "heading", "heading": "Lounge", "badges": [{"type": "entity", "entity": "sensor.t", "show_icon": false}]}""")
            style?.let { json.put("card_mod", JSONObject().put("style", it)) }
            val view = card(HeadingCardView(ctx, LovelaceParser.parseCard(json)), 324)
            return ink(view, view.text("21.4"))
        }
        assertColor("the theme's", 155, 155, 155, state(ctx(), null))
        assertColor("its card_mod's", 111, 123, 144, state(ctx(), "ha-card { --secondary-text-color: #6f7b90; }"))
        assertColor("the badge's own variable", 255, 0, 0, state(ctx(), "ha-card { --secondary-text-color: #6f7b90; --ha-heading-badge-text-color: #f00; }"))
        assertColor("a card's around it", 111, 123, 144, state(ctx().apply { cardVars = mapOf("secondary-text-color" to "#6f7b90") }, null))
    }
}
