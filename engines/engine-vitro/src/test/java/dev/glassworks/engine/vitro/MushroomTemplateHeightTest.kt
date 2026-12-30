/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A Mushroom template card whose height is its content's (in a grid card or a stack) is as tall as GeckoView draws
 * it at density 1.5 (device parity run, `mushroom-template-empty-parts`: HA's grid 179.2 px tall, Vitro's 182):
 * `.container`'s `margin: -1px` against the 1 px border GeckoView draws, snapped as ha-tile-container's, and a
 * vertical card's 22.4 and 14.4 px info lines at their fractional tops (`template-card.ts`, `ha-tile-info.ts`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class MushroomTemplateHeightTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** The card's height at its content's, 150 CSS px wide. */
    private fun height(json: String): Int {
        val c = TileCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(c)
        ShadowLooper.idleMainLooper()
        c.measure(View.MeasureSpec.makeMeasureSpec(225, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return c.measuredHeight
    }

    @Test
    fun aHorizontalCardIsItsRowLessTheContainersMargin() {
        // 56 px content (84 device px), -1.5 px of margin on each side over a 1 px border: 83.
        assertEquals(83, height("""{"type": "custom:mushroom-template-card", "primary": "Living Room", "secondary": "Lights off"}"""))
    }

    @Test
    fun aVerticalCardStacksItsLinesAtTheirFractionalTops() {
        // 10 + 22.4 + 14.4 + 10 px (85.2 device px) less 1: 84.2, drawn 84, where whole lines gave 86.
        assertEquals(84, height("""{"type": "custom:mushroom-template-card", "vertical": true, "primary": "Kitchen", "secondary": "2 lights on"}"""))
    }

    /** The card laid out [width] px wide and [minHeight] px tall at least (a grid row's height), card-mod applied. */
    private fun laidOut(json: String, width: Int, minHeight: Int): TileCardView {
        val cfg = LovelaceParser.parseCard(JSONObject(json))
        val c = TileCardView(ctx(), cfg)
        activity.setContentView(c)
        c.applyCardMod(cfg)
        ShadowLooper.idleMainLooper()
        val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        c.measure(wSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = maxOf(c.measuredHeight, minHeight)
        c.measure(wSpec, View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        c.layout(0, 0, width, h)
        return c
    }

    private val verticalWithPadding = """{"type": "custom:mushroom-template-card", "layout": "vertical", "icon": "mdi:sofa", "primary": "Living",
        "secondary": "Lights off", "card_mod": {"style": "ha-card { padding: 12px 10px; border: 1px solid rgba(255,255,255,0.07); }"}}"""
    private val verticalPlain = """{"type": "custom:mushroom-template-card", "layout": "vertical", "icon": "mdi:bed", "primary": "Bedroom", "secondary": "1 of 2 on"}"""

    @Test
    fun aPaddedVerticalCardsContentSitsAtItsPadding() {
        // Device parity run, `mushroom-template-vertical-grid` (w498, density 1.5): GeckoView puts the content's top at
        // 1 px border + 18 padding - 1.5 margin = 17.5, drawn at 18, and the 54 px shape 15 px under it at 33. The
        // row's margins are 0 and -1 here, which FrameLayout's centering turned into 19 and 34: the sofa a px low.
        val card = laidOut(verticalWithPadding, 367, 0)
        assertEquals(189, card.measuredHeight)
        assertEquals(18, card.mushroom!!.row.top)
        val shape = android.graphics.Rect().also { card.mushroom!!.avatar.getDrawingRect(it); card.offsetDescendantRectToMyCoords(card.mushroom!!.avatar, it) }
        assertEquals(33, shape.top)
    }

    @Test
    fun aVerticalCardStretchedByItsNeighborCentersItsMarginBox() {
        // mushroom-template-vertical-grid, w498 at 1.5x. The padded neighbor sets a 189.2 px track.
        // Both rows start at 17.5 px, snapped to 18. Passing just the rounded 189 loses the tie.
        val grid = GridCardLayout(activity, columns = 2, gap = 12, square = false)
        activity.setContentView(grid)
        val cards = listOf(verticalWithPadding, verticalPlain).map { json ->
            val cfg = LovelaceParser.parseCard(JSONObject(json))
            TileCardView(ctx(), cfg).also {
                grid.addView(it)
                it.applyCardMod(cfg)
            }
        }
        ShadowLooper.idleMainLooper()
        grid.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        grid.layout(0, 0, 747, grid.measuredHeight)
        assertEquals(189.2f, grid.exactHeightPx, 0.001f)
        for (card in cards) {
            assertEquals(189, card.height)
            val template = requireNotNull(card.mushroom)
            assertEquals(18, template.row.top)
            val shape = android.graphics.Rect()
            template.avatar.getDrawingRect(shape)
            card.offsetDescendantRectToMyCoords(template.avatar, shape)
            assertEquals(33, shape.top)
        }
    }

    @Test
    fun aWholePixelSlotCentersTheUnroundedVerticalContent() {
        // Without a grid fraction the slot really is 189 px. The 102.8 CSS px content is 154.2 px,
        // so its top is (189 - 154.2) / 2 = 17.4, snapped to 17.
        val card = laidOut(verticalPlain, 367, 189)
        assertEquals(189, card.measuredHeight)
        assertEquals(17, card.mushroom!!.row.top)
    }

    /**
     * Device parity run, `x-census-mushroom-template-cardmod-nav-vertical` (density 1.5): two grid rows with 8 px of card_mod
     * padding leave the content 2 px short. The icon keeps its place, centered 52 px down, and the name at 117.
     */
    @Test
    fun aTightVerticalCardInAGridKeepsItsIconUp() {
        val cfg = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-template-card", "layout": "vertical", "icon": "mdi:floor-plan", "primary": "Rooms",
            "card_mod": {"style": "ha-card { border: none !important; padding: 8px 2px !important; }"}}"""))
        val page = ctx()
        val c = TileCardView(VitroCardContext(page.session, page.scope.forChild(emptyMap(), "grid")), cfg)
        activity.setContentView(c)
        c.applyCardMod(cfg)
        ShadowLooper.idleMainLooper()
        repeat(2) {
            c.measure(View.MeasureSpec.makeMeasureSpec(747, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
            c.layout(0, 0, 747, 180)
        }
        fun middle(v: View): Float {
            val r = android.graphics.Rect().also { v.getDrawingRect(it); c.offsetDescendantRectToMyCoords(v, it) }
            return r.exactCenterY() + v.translationY + ((v.parent as View).parent as View).translationY
        }
        assertEquals("the icon", 52f, middle(c.mushroom!!.avatar), 2.5f)
        assertEquals("the name", 117f, middle(c.mushroom!!.primary), 2.5f)
    }
}
