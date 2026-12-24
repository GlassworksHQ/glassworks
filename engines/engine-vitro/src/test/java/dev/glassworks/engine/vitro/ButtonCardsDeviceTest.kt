/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleRow
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.roundToInt

/**
 * HA's button card and Bubble Card's button where the device parity run (GeckoView on an API 29 emulator at the S1's
 * 1.5x) found Vitro off: #1195, #1196 (Bubble's icon and name a px off), #1197 and the button's empty and lowered icons.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ButtonCardsDeviceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx(viewType: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).also { it.viewType = viewType }

    private val dp get() = activity.resources.displayMetrics.density

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun <T : View> show(card: T, widthDp: Int, heightDp: Int? = null): T {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams((widthDp * dp).roundToInt(), heightDp?.let { (it * dp).roundToInt() } ?: ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    /** [v]'s top and left against [card], device px. */
    private fun at(card: View, v: View): Pair<Int, Int> {
        val a = IntArray(2).also(card::getLocationInWindow)
        val b = IntArray(2).also(v::getLocationInWindow)
        return (b[0] - a[0]) to (b[1] - a[1])
    }

    @Test
    fun geckoSplitsALineWithItsAscentAndDescentRoundedUpAndKeepsTheHalfPixel() {
        // 13 px Roboto at 1.5 (19.5 px): 18.09 up, 4.76 down, on an 18 px line (27 px). GeckoView: 19 + 5, 1.5 over
        // each, the baseline 20.5 under the top (drawn at 21); Blink's split: 12 + 3 CSS px, 1 over, 19.5 (drawn at 20).
        assertEquals(20.5f, CssLineBoxSpan.geckoAbove(18.09f, 4.76f, 27f), 0.001f)
        assertEquals(19.5f, CssLineBoxSpan.above(18.09f, 4.76f, 27f, 1.5f), 0.001f)
        // 12 px (18 px): 17 + 5, 2.5 over each: 19.5, where Blink lands too.
        assertEquals(19.5f, CssLineBoxSpan.geckoAbove(16.70f, 4.39f, 27f), 0.001f)
    }

    @Test
    fun bubblesIconCircleAndGlyphSnapAsGeckoViewSnapsThem() {
        store.putLocal(EntityState("switch.patio_heater", "off", mapOf("friendly_name" to "Patio Heater")))
        val card = show(BubbleCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": "switch.patio_heater"}""",
        ))), 324)
        val row = all(card).filterIsInstance<BubbleRow>().single()
        val circle = row.iconBox!!
        val glyph = all(card).filterIsInstance<MdiIconView>().single()
        // The 84 px row holds the 63 px circle 9 px in from its 12 px start: 10.5 from the top, drawn from 11.
        assertEquals(12 to 11, at(card, circle))
        // The 36 px glyph 13.5 into it, at 25.5 and 24: GeckoView draws it at 26 and 24.
        assertEquals(26 to 24, at(card, glyph))
    }

    @Test
    fun aButtonWithNeitherEntityNorIconDrawsNoIcon() {
        val card = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject("""{"type": "button"}"""))), 324, 120)
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        // HA's ha-state-icon renders nothing: the column keeps it 0 px tall, not a home icon.
        assertEquals(0, icon.height)
        val withIcon = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject("""{"type": "button", "icon": "mdi:lamp"}"""))), 324, 120)
        assertTrue(all(withIcon).filterIsInstance<MdiIconView>().single().height > 0)
    }

    @Test
    fun aShortButtonsSmallIconSitsWhereItsLineDrawsIt() {
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        // One grid row without its name (s-button-show_name-false at 498): the icon is 80% of the 14.75 px left inside.
        val card = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
            """{"type": "button", "entity": "light.desk", "show_name": false}""",
        ))), 498, 56)
        val icon = all(card).filterIsInstance<MdiIconView>().single()
        val (_, top) = at(card, icon)
        val center = (top + icon.height / 2f) / dp
        // GeckoView: ha-state-icon centered (28 px), its 12 px glyph on the strut's line about 5 px lower.
        assertEquals(33f, center, 1f)
        // Drawn into the card's padding, uncut: ha-card clips at its padding edge, which the column fills.
        val column = icon.parent as ViewGroup
        val border = at(card, column).second
        assertEquals(card.height - 2 * border, column.height)
        // A full-size icon fills its line from the top: no drop. 150 x 120: the 59.2 px icon starts 16.67 px (25 device
        // px) down, where the column starts.
        val big = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
            """{"type": "button", "entity": "light.desk"}""",
        ))), 150, 120)
        val bigIcon = all(big).filterIsInstance<MdiIconView>().single()
        assertEquals(25, at(big, bigIcon).second)
    }

    /**
     * The device run's widths (#1153, #1224, #1225, #1231): GeckoView keeps the column's 4% padding, the icon and the
     * name's line box in fractions of a px. At 324 x 120 the content is 139.12 px tall, so the icon is 111.3 px (80% of
     * it), the column 152.1 px, and the icon starts 13.95 px down; rounding the padding to 19 px first made a 112 px icon.
     * The name's baseline sits 22.9 px under its line's top (Inter's 23 + 6 px rounded, half the rest each side), drawn
     * on the nearest px. Device px at 1.5, against the card's top: what the run's GeckoView side draws.
     */
    @Test
    fun theColumnIsLaidOutInFractionsAndRoundedOnceAsGeckoViewDrawsIt() {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Pendant", "brightness" to 180)))
        // width: icon top, icon size, name baseline.
        val expected = mapOf(150 to Triple(25, 89, 149), 324 to Triple(14, 111, 160), 498 to Triple(22, 95, 152), 672 to Triple(31, 78, 143))
        for ((width, want) in expected) {
            val card = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
                """{"type": "button", "entity": "light.kitchen"}""",
            ))), width, 120)
            val icon = all(card).filterIsInstance<MdiIconView>().single()
            val name = all(card).filterIsInstance<android.widget.TextView>().first { it.text.toString() == "Kitchen Pendant" }
            val got = Triple(at(card, icon).second, icon.height, at(card, name).second + name.baseline)
            assertEquals("at $width", want, got)
        }
    }

    /** `.with-fixed-footer .footer { bottom: 0 }`: three rows of buttons in a 150 px card end at its bottom, whole. */
    @Test
    @Config(qualifiers = "w960dp-h900dp-hdpi")
    fun anEntityCardsFooterButtonsEndAtItsBottomHoweverManyRows() {
        for (id in listOf("light.desk", "switch.fan", "scene.movie")) store.putLocal(EntityState(id, "on", mapOf("friendly_name" to "A longer name")))
        store.putLocal(EntityState("sensor.living", "21.4", mapOf("friendly_name" to "Living room", "unit_of_measurement" to "°C")))
        val card = show(dev.glassworks.engine.vitro.cards.EntityCardView(ctx("sections").also { it.cardLayout = "grid" }, LovelaceParser.parseCard(JSONObject(
            """{"type": "entity", "entity": "sensor.living", "footer": {"type": "buttons", "entities": [
                {"entity": "light.desk", "show_name": true}, {"entity": "switch.fan", "show_name": true}, {"entity": "scene.movie", "show_name": true}]}}""",
        ))), 150, 120)
        val chips = all(card).filterIsInstance<android.widget.TextView>().filter { it.text.toString() == "A longer name" }.map { it.parent as View }
        assertEquals(3, chips.size)
        // 32 px each, 8 px apart, 8 px over the bottom border; the first row runs over the top of the card's content.
        val bottom = card.height - 1 - 12
        assertEquals(listOf(bottom - 168, bottom - 108, bottom - 48), chips.map { at(card, it).second })
        assertEquals(listOf(48, 48, 48), chips.map { it.height })
    }

    /**
     * A wrapped name's and state's lines, each where GeckoView centers it by its own width, its left rounded to a device px.
     * In a 45 px button ("December 5, 2026" at 150 px in the device run's `button-state-times`) they were drawn a px right,
     * and the cut word showed other letters.
     */
    @Test
    fun aWrappedSpansLinesAreEachCenteredByTheirOwnWidth() {
        store.putLocal(EntityState("sensor.trip", "December 5, 2026", mapOf("friendly_name" to "The long way home")))
        for (width in listOf(44.667f, 45f, 60f, 90f)) {
            val card = ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject("""{"type": "button", "entity": "sensor.trip", "show_state": true}""")))
            val px = (width * dp).roundToInt()
            show(card, 90) // attached, then at its own width
            card.layoutParams = FrameLayout.LayoutParams(px, ViewGroup.LayoutParams.WRAP_CONTENT)
            repeat(3) { idle() }
            assertEquals(px, card.width)
            for (tv in all(card).filterIsInstance<android.widget.TextView>()) {
                val layout = tv.layout
                val exact = tv as dev.glassworks.engine.vitro.ui.ExactTextClip
                assertTrue("${tv.text} wraps in $width", layout.lineCount > 1)
                val pixels = android.graphics.Bitmap.createBitmap(tv.width + 40, tv.height, android.graphics.Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(pixels).let { it.translate(20f, 0f); tv.draw(it) }
                for (line in 0 until layout.lineCount) {
                    val start = layout.getLineStart(line)
                    val left = at(card, tv).first + (exact.drawnX(start) ?: (tv.totalPaddingLeft + layout.getPrimaryHorizontal(start)))
                    assertEquals("$width px, line $line of ${tv.text}", px / 2f - layout.getLineMax(line) / 2f, left, 0.52f)
                    // And that's where its first letter is drawn: its ink starts up to 3 px into it.
                    val rows = layout.getLineTop(line) until layout.getLineBottom(line)
                    val ink = (0 until pixels.width).first { x -> rows.any { y -> android.graphics.Color.alpha(pixels.getPixel(x, y)) > 60 } } - 20 + at(card, tv).first
                    assertTrue("$width px, line $line of ${tv.text}: drawn from $ink, placed at $left", ink - left in -0.6f..3f)
                }
            }
        }
    }

    /**
     * hui-button-card's `color`, `state_color` and `icon_height` (frontend 20261125.1): `setConfig` makes
     * `state_color: false` a `color: none`, `_computeColor` gives `color` only while the entity is active, the
     * unavailable rule of `iconColorCSS` outranks `--state-color`, and the brightness filter applies whatever the color.
     */
    @Test
    fun colorStateColorAndIconHeightDrawAsHasButtonCard() {
        val on = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128))
        store.putLocal(on)
        store.putLocal(EntityState("light.hall", "off", mapOf("friendly_name" to "Hall")))
        store.putLocal(EntityState("light.porch", "unavailable", mapOf("friendly_name" to "Porch")))
        val c = ctx("sections")
        fun tint(json: String): Int {
            val card = show(ButtonCardView(c, LovelaceParser.parseCard(JSONObject(json))), 324, 120)
            return all(card).filterIsInstance<MdiIconView>().single().tintColor
        }
        val iconColor = c.theme.stateIconColor
        val red = dev.glassworks.engine.vitro.cards.HaStateColor.cssColor(c, "red")!!
        val dimmed = { color: Int -> dev.glassworks.engine.vitro.cards.stateColorBrightness(on, color) }
        assertEquals(dimmed(iconColor), tint("""{"type": "button", "entity": "light.desk", "state_color": false}"""))
        assertEquals(dimmed(iconColor), tint("""{"type": "button", "entity": "light.desk", "color": "none"}"""))
        assertEquals(dimmed(red), tint("""{"type": "button", "entity": "light.desk", "color": "red", "state_color": false}"""))
        // An empty color is none at all: the light's own amber.
        assertEquals(tint("""{"type": "button", "entity": "light.desk"}"""), tint("""{"type": "button", "entity": "light.desk", "color": ""}"""))
        assertEquals(iconColor, tint("""{"type": "button", "entity": "light.hall", "color": "red"}"""))
        assertEquals(c.theme.disabledTextColor, tint("""{"type": "button", "entity": "light.porch", "color": "red"}"""))
        // No entity: the color applies.
        assertEquals(red, tint("""{"type": "button", "icon": "mdi:lamp", "color": "red"}"""))

        fun iconSize(json: String): Int {
            val card = show(ButtonCardView(c, LovelaceParser.parseCard(JSONObject(json))), 324, 120)
            return all(card).filterIsInstance<MdiIconView>().single().height
        }
        // 40 px is 60 device px, under the 111.3 px max-height; 200 px is held to it; a word CSS rejects sets nothing.
        assertEquals(60, iconSize("""{"type": "button", "entity": "light.desk", "icon_height": "40px"}"""))
        assertEquals(111, iconSize("""{"type": "button", "entity": "light.desk", "icon_height": "200px"}"""))
        assertEquals(111, iconSize("""{"type": "button", "entity": "light.desk", "icon_height": "Lounge"}"""))
    }

    @Test
    fun aNameWrapsOnlyBetweenWordsAndAWordWiderThanTheButtonSpillsCentered() {
        store.putLocal(EntityState("light.bedroom_accent", "off", mapOf("friendly_name" to "Bedroom Accent")))
        fun button(name: String, widthDp: Int): Pair<ButtonCardView, TextView> {
            val card = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
                """{"type": "button", "entity": "light.bedroom_accent", "name": "$name"}""",
            ))), widthDp)
            return card to all(card).filterIsInstance<TextView>().single { it.text.toString() == name }
        }
        // The grid case at 150: three buttons 44.7 px wide. hui-button-card's name is a flex item of a centered column,
        // never narrower than its longest word, so "Accent" stays on one line (GeckoView: "Accen" inside the card,
        // the rest cut) where Android broke it into "Acce" / "nt" and the card grew a line taller.
        val (narrow, accent) = button("Accent", 44)
        assertEquals(1, accent.lineCount)
        assertTrue("the word is wider than the card", accent.width > narrow.width)
        val (left, _) = at(narrow, accent)
        assertEquals(narrow.width / 2f, left + accent.width / 2f, 1f)
        // A name of two such words breaks between them, never inside one, as `white-space: normal` does.
        val (_, two) = button("Accent Accent", 44)
        assertEquals(2, two.lineCount)
        assertEquals("Accent ".length, two.layout.getLineEnd(0))
        // A name that fits keeps the card's width, centered as before.
        val (wide, fits) = button("Accent", 200)
        assertEquals(1, fits.lineCount)
        assertTrue(fits.width <= wide.width)
    }

    @Test
    fun aSizedButtonCardIconIsCenteredAsGeckoViewHalvesAndSnapsIt() {
        // x-census-button-card-icon-name-size (batch 8's device run, 1.5x): a 50 px icon (75 device px) in the card's
        // `#img-cell`, 1 px of border a side (floored). At 324 the cell is 484 px, the room 409: GeckoView halves it in app
        // units (204.5) and draws the icon at the nearest device px, 205 in (206 from the card's edge), where halving whole
        // px gave 204, a px left of HA's. Likewise at 672 (465.5); at 150 and 498 the room is even (#1436).
        fun iconLeft(widthDp: Int): Int {
            val card = show(dev.glassworks.engine.vitro.cards.CustomButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
                """{"type": "custom:button-card", "icon": "mdi:power", "size": "50px", "name": "All off", "tap_action": {"action": "none"}}""",
            ))), widthDp)
            val icon = all(card).filterIsInstance<MdiIconView>().single { it.width == 75 }
            return at(card, icon).first
        }
        assertEquals(75, iconLeft(150))
        assertEquals(206, iconLeft(324))
        assertEquals(336, iconLeft(498))
        assertEquals(467, iconLeft(672))
    }
}
