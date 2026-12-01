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
        // Drawn into the card's padding, uncut: ha-card clips at its padding edge.
        assertTrue((icon.parent as ViewGroup).clipToPadding.not())
        // A full-size icon fills its line from the top: no drop.
        val big = show(ButtonCardView(ctx("sections"), LovelaceParser.parseCard(JSONObject(
            """{"type": "button", "entity": "light.desk"}""",
        ))), 150, 120)
        val bigIcon = all(big).filterIsInstance<MdiIconView>().single()
        assertEquals(0, (bigIcon.layoutParams as ViewGroup.MarginLayoutParams).topMargin)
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
}
