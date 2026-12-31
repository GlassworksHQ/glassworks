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
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A card_mod border on one side of Mushroom's cards (#4013). Measured in Home Assistant's page (Mushroom 5.3.0): with
 * `border-left: 4px` the icon and the texts move 3 px, what the side is wider than `--ha-card-border-width`, and the card
 * stays 56 px high.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomSideBorderTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Kitchen", "supported_color_modes" to listOf("brightness"), "brightness" to 128)))
    }
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    private fun card(type: String, css: String, extra: String = "", height: Int = 0, grid: Boolean = height > 0): CardSurface {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        ).apply { if (grid) cardLayout = "grid" }
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-$type-card", "entity": "light.a", "primary": "Kitchen", "secondary": "On", "icon": "mdi:lamp"$extra}""")
            .put("card_mod", JSONObject().put("style", css)))
        val v: CardSurface = if (type == "light") MushroomLightCardView(ctx, config) else TileCardView(ctx, config)
        v.applyCardMod(config)
        shadowOf(Looper.getMainLooper()).idle()
        repeat(2) {
            v.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), if (height > 0) MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, 300, v.measuredHeight)
        }
        return v
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())

    /** The box of the text that starts with "Kitchen" in the card. */
    private fun name(card: CardSurface): Rect {
        val t = views(card).filterIsInstance<TextView>().first { it.text.startsWith("Kitchen") && it.visibility == View.VISIBLE }
        return Rect(0, 0, t.width, t.height).also { card.offsetDescendantRectToMyCoords(t, it) }
    }

    @Test fun theContentMovesInByWhatASideIsWider() {
        for (type in listOf("template", "entity", "light")) {
            val plain = card(type, "")
            val at = name(plain)
            val left = card(type, "ha-card { border-left: 4px solid red; }")
            assertEquals("$type: the text starts 3 px later", at.left + 3, name(left).left)
            assertEquals("$type: and ends where it did", at.right, name(left).right)
            assertEquals("$type: on the same line", at.top, name(left).top)
            assertEquals("$type: the card's height stays", plain.height, left.height)
            val right = card(type, "ha-card { border-right: 4px solid red; }")
            assertEquals("$type: a right side leaves the start", at.left, name(right).left)
            assertEquals("$type: and takes its px at the end", at.right - 3, name(right).right)
            val none = card(type, "ha-card { border-left: none; }")
            assertEquals("$type: no left side gives its px back", at.left - 1, name(none).left)
        }
    }

    /** A feature beside the info takes half of what's inside the border, not half of the card. */
    /** `--ha-card-border-width` set by the card's own card_mod (#3992) is what the content runs back by. */
    @Test fun theCardsOwnBorderWidthCounts() {
        for (type in listOf("template", "entity", "light")) {
            val at = name(card(type, ""))
            val own = name(card(type, "ha-card { --ha-card-border-width: 3px; border-left: 5px solid red; }"))
            assertEquals("$type: a left side 2 px wider than the variable moves the text 2 px", at.left + 2, own.left)
            assertEquals("$type: the other sides are as wide as it", at.right, own.right)
            assertEquals("$type: and so is the top", at.top, own.top)
        }
    }

    @Test fun anInlineFeatureTakesHalfOfWhatsInside() {
        val feature = """, "features_position": "inline", "features": [{"type": "light-brightness"}]"""
        fun slot(css: String): Rect = (card("template", css, extra = feature) as TileCardView).let { c ->
            val s = c.inlineFeatures!!
            Rect(0, 0, s.width, s.height).also { c.offsetDescendantRectToMyCoords(s, it) }
        }
        val plain = slot("")
        val left = slot("ha-card { border-left: 7px solid red; }") // 6 px more than the others
        assertEquals("half of the 6 px", listOf(plain.left + 3, plain.right), listOf(left.left, left.right))
        val right = slot("ha-card { border-right: 7px solid red; }")
        assertEquals(listOf(plain.left - 3, plain.right - 6), listOf(right.left, right.right))
    }

    /** Mushroom's `.container` holds the content and the features: both move in. */
    @Test fun featuresUnderTheContentMoveInToo() {
        val feature = """, "features": [{"type": "light-brightness"}]"""
        fun slider(css: String): Pair<Rect, Rect> = card("template", css, extra = feature).let { c ->
            val v = views(c).first { it is HaHorizontalSliderView }
            Rect(0, 0, v.width, v.height).also { c.offsetDescendantRectToMyCoords(v, it) } to name(c)
        }
        val (plain, text) = slider("")
        val (left, moved) = slider("ha-card { border-left: 7px solid red; }")
        assertEquals("the slider starts 6 px later", plain.left + 6, left.left)
        assertEquals("and ends where it did", plain.right, left.right)
        assertEquals("the text moves once, not twice", text.left + 6, moved.left)
        val (right, _) = slider("ha-card { border-right: 7px solid red; }")
        assertEquals(plain.left to plain.right - 6, right.left to right.right)
    }

    /** The symbol stays in the middle of its disc, on a card drawn as a tile and on one with a shell of its own. */
    @Test fun aVerticalCardsSymbolStaysInItsDisc() {
        for (type in listOf("template", "entity", "light")) for (css in listOf("", "ha-card { border-left: 7px solid red; }", "ha-card { border-right: 9px solid red; }")) {
            val c = card(type, css, """, "layout": "vertical"""")
            val symbol = views(c).first { it is MdiIconView && it.visibility == View.VISIBLE && it.width > 0 }
            fun middle(v: View) = Rect(0, 0, v.width, v.height).also { c.offsetDescendantRectToMyCoords(v, it) }.exactCenterX()
            val disc = generateSequence(symbol.parent as View) { it.parent as? View }.first { it.width >= 36 }
            assertEquals("$type $css", middle(disc), middle(symbol), 0.6f)
        }
    }

    @Test fun theTopAndBottomMoveItToo() {
        for (type in listOf("template", "entity", "light")) {
            val at = name(card(type, "", height = 80))
            val top = name(card(type, "ha-card { border-top: 5px solid red; }", height = 80))
            val bottom = name(card(type, "ha-card { border-bottom: 5px solid red; }", height = 80))
            // The content is centered in a taller cell: the template card's too (`.container` and `.content { flex: 1 }`, #3904).
            assertEquals("$type: down by half of the top's 4 px", at.top + 2, top.top)
            assertEquals("$type: up by half of the bottom's", at.top - 2, bottom.top)
            assertEquals("$type: not sideways", at.left to at.right, top.left to top.right)
        }
    }

    @Test fun theSidesAreDrawn() {
        val v = card("template", "ha-card { border-left: 4px solid red; border-radius: 0; }")
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        assertEquals(listOf(Color.RED, Color.RED, theme.cardBackgroundColor), listOf(0, 3, 4).map { b.getPixel(it, v.height / 2) })
    }

    /** A declaration whose variable doesn't exist still wins, and is `unset`: no border there, not the theme's. */
    @Test fun aVariableThatDoesntExistLeavesNoBorder() {
        fun sides(css: String) = card("template", css).drawnBorderSides.toList()
        assertEquals(listOf(0, 1, 1, 1), sides("ha-card { border-left: 4px solid var(--nope); }"))
        assertEquals(listOf(4, 1, 1, 1), sides("ha-card { border-left: 4px solid var(--nope, red); }"))
        assertEquals("a later one wins", listOf(2, 1, 1, 1), sides("ha-card { border-left: 4px solid var(--nope); border-left: 2px solid red; }"))
        assertEquals("only the color falls back, to the text's", listOf(4, 1, 1, 1), sides("ha-card { border-left: 4px solid red; border-left-color: var(--nope); }"))
        assertEquals(listOf(4, 0, 0, 0), sides("ha-card { border: 1px solid var(--nope); border-left: 4px solid red; }"))
    }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    /** Hebrew as a panel has it: Android lays out left to right, and the cards mirror themselves. The template card didn't (#4106). */
    @Test fun rightToLeftMirrorsTheCardAndKeepsTheSide() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        for (type in listOf("template", "entity", "light")) {
            val at = name(card(type, ""))
            assertTrue("$type: the icon is right of the text, which ends at ${at.right}", at.right < 260)
            val left = name(card(type, "ha-card { border-left: 4px solid red; }"))
            assertEquals("$type: `border-left` moves the text's end", at.left + 3, left.left)
            assertEquals("$type: not its start", at.right, left.right)
        }
    }

    /**
     * GeckoView at 1.5x (`cardmod-border-missing-variable`): the initial 3 px is painted 5 device px wide and laid out at 4.5,
     * where a written 3 px, and `medium`, are 4.
     */
    @Test @Config(qualifiers = "hdpi") fun aWidthSetBackToItsInitialIsPaintedWider() {
        val at = name(card("template", ""))
        fun left(css: String) = card("template", "ha-card { $css }").let { it.drawnBorderSides[0] to name(it).left - at.left }
        assertEquals("4.5 px less the 1.5 of the variable", 5 to 3, left("border-left: 4px solid red; border-left-width: var(--nope);"))
        assertEquals(4 to 3, left("border-left: 4px solid red; border-left-width: 3px;"))
        assertEquals(4 to 3, left("border-left: solid red;"))
        assertEquals("all round", 5 to 3, left("border-width: var(--nope);"))
        val right = card("template", "ha-card { border-right: 4px solid red; border-right-width: var(--nope); }")
        assertEquals("the text ends 4 px sooner than with 1 px", at.right - 4, name(right).right)
    }

    /** A variable holding an evaluable `calc()` draws that width; a width Vitro can't evaluate falls back to Home Assistant's own width, in the side's color. */
    @Test fun aVariableWidthDrawsEvaluableCalcAndFallsBackWhenUnread() {
        val calc = card("entity", "ha-card { --w: calc(2px + 2px); border-left: var(--w) solid red; border-radius: 0; }")
        assertEquals(listOf(4, 1, 1, 1), calc.drawnBorderSides.toList())
        val calcBmp = Bitmap.createBitmap(calc.width, calc.height, Bitmap.Config.ARGB_8888).also { calc.draw(Canvas(it)) }
        assertEquals(listOf(Color.RED, Color.RED, theme.cardBackgroundColor), listOf(0, 3, 4).map { calcBmp.getPixel(it, calc.height / 2) })

        val unread = card("entity", "ha-card { --w: min(4px, 1vw); border-left: var(--w) solid red; border-radius: 0; }")
        assertEquals(listOf(1, 1, 1, 1), unread.drawnBorderSides.toList())
        val unreadBmp = Bitmap.createBitmap(unread.width, unread.height, Bitmap.Config.ARGB_8888).also { unread.draw(Canvas(it)) }
        assertEquals(Color.RED, unreadBmp.getPixel(0, unread.height / 2))
    }

    /** On a border that is one all round too, on every card. */
    @Test fun aBorderWithAVariableThatDoesntExistIsNone() {
        for (type in listOf("template", "entity", "light")) {
            fun sides(css: String) = card(type, "ha-card { $css }").drawnBorderSides.toList()
            assertEquals(type, listOf(0, 0, 0, 0), sides("border: 2px solid var(--nope);"))
            assertEquals("$type: its fallback", listOf(2, 2, 2, 2), sides("border: 2px solid var(--nope, red);"))
            assertEquals("$type: a later one wins", listOf(2, 2, 2, 2), sides("border: 1px solid var(--nope); border: 2px solid red;"))
            assertEquals("$type: `medium`", listOf(3, 3, 3, 3), sides("border-width: var(--nope);"))
            assertEquals("$type: a color alone keeps the width", listOf(1, 1, 1, 1), sides("border-color: var(--nope);"))
        }
    }

    /** Device parity run, `mushroom-side-borders`: the entity card was a px taller than Home Assistant's 83 at 1.5x, a plain one too (#4107). */
    @Test @Config(qualifiers = "hdpi") fun aCardInAStackIsAsHighAsHomeAssistants() {
        for (css in listOf("", "ha-card { border-right: 3px solid red; }")) for (type in listOf("template", "entity")) assertEquals("$type $css", 83, card(type, css).height)
    }

    /** A card in a sections grid cell: measured at a free height first, then at the cell's. */
    @Test @Config(qualifiers = "hdpi") fun aCardGivenAHeightLaterKeepsItsContentWhereItWas() {
        for (layout in listOf("horizontal", "vertical")) {
            val extra = """, "layout": "$layout""""
            val given = card("entity", "", extra, height = 150)
            val later = card("entity", "", extra, grid = true)
            later.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY))
            later.layout(0, 0, 300, later.measuredHeight)
            assertEquals(layout, 150, later.height)
            assertEquals(layout, name(given), name(later))
        }
    }
}
