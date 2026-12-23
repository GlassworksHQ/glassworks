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
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Mushroom's media buttons on a narrow card. `mushroom-button-group` gives each button `width: 0; flex-shrink: 1`
 * (shared/button-group.ts), so six of them with their 10 px gaps in a 150 px card are a few px wide each, and nothing
 * clips the 21 px icon inside: each draws whole, over its button's edges (device parity run 47894086359,
 * `w150/mushroom-media-paused-every-control`: Vitro cut each icon to its sliver, ink 38.2 %).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomMediaPlayerNarrowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /**
     * The official catalog, loaded before any card is built. [MdiIcons.init] parses it on a background thread, and until
     * it's in, an icon draws the built-in stand-in, whose speaker's ink ends a column further right: each width built
     * before the catalog landed read +1 at the right edge (CI, 2026-12-20: #3221 at all four widths, #3178 at three,
     * #3161 at two). [MdiIcons.catalogSize] waits for it, as [MushroomButtonIconTest] does (#1882).
     */
    @Before fun icons() {
        MdiIcons.init(activity)
        assertTrue("the official MDI catalog loaded", MdiIcons.catalogSize() > 0)
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The card drawn at 150 px, paused, with every media control and a mute volume control. */
    private fun narrowCard(ctx: VitroCardContext): Pair<MushroomMediaPlayerCardView, Bitmap> {
        store.putLocal(EntityState("media_player.den", "paused", mapOf("friendly_name" to "Den Speaker", "supported_features" to 0x7FFFFF,
            "shuffle" to true, "repeat" to "one")))
        val card = MushroomMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
               "media_controls": ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"], "volume_controls": ["volume_mute"]}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(150f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        return card to bmp
    }

    private fun MushroomMediaPlayerCardView.button(icon: String): FrameLayout =
        all(this).filterIsInstance<FrameLayout>().single { b -> b.childCount == 1 && (b.getChildAt(0) as? MdiIconView)?.icon == icon }

    /** [v]'s left and top in [card]'s coordinates. */
    private fun origin(card: View, v: View): Pair<Int, Int> {
        var x = 0; var y = 0; var c = v
        while (c !== card) { x += c.left; y += c.top; c = c.parent as View }
        return x to y
    }

    private fun lit(bmp: Bitmap, xs: IntRange, cy: Int): Int =
        xs.count { x -> x in 0 until bmp.width && (cy - 3..cy + 3).any { y -> bmp.getPixel(x, y).let { Color.red(it) > 150 && Color.green(it) > 150 } } }

    /**
     * `.actions` (utils/card-styles.ts) clips only at its padding box (`overflow-x: auto`), so the first button's icon
     * spills into the actions' 12 px padding and the last one's into the gap before the volume button, as GeckoView
     * draws them (device parity run 47904899667, `w150/mushroom-media-paused-every-control`: the power and repeat icons
     * cut at the button group's edges, shape SSIM 0.04).
     */
    @Test fun theEndIconsSpillPastTheButtonGroupIntoTheActionsPadding() {
        val ctx = ctx()
        val (card, bmp) = narrowCard(ctx)
        val icon = ctx.dp * 21f
        val power = card.button("mdi:power")
        val group = power.parent as View
        val (gx, _) = origin(card, group)
        val (px, py) = origin(card, power)
        val cy = py + power.height / 2
        val left = lit(bmp, (px + power.width / 2 - (icon / 2).toInt() + 1) until gx, cy)
        assertTrue("the power icon draws left of the button group, in the actions' padding ($left lit columns)", left >= 3)
        val repeat = card.button("mdi:repeat-once")
        val (rx, _) = origin(card, repeat)
        val right = lit(bmp, (gx + group.width + 1)..(rx + repeat.width / 2 + (icon / 2).toInt() - 1), cy)
        assertTrue("the repeat icon draws right of the button group, in the gap before the volume button ($right lit columns)", right >= 3)
    }

    private fun mediaCard(track: Float, vertical: Boolean): MushroomMediaPlayerCardView =
        mediaCard(track, if (vertical) "vertical" else null)

    private fun mediaCard(track: Float, layout: String?, rtl: Boolean = false): MushroomMediaPlayerCardView {
        store.putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "supported_features" to 152511,
            "volume_level" to 0.3)))
        val extra = if (layout != null) ""","layout":"$layout","volume_controls":["volume_set"]""" else ""
        val power = if (layout != null) "" else "\"on_off\","
        val card = MushroomMediaPlayerCardView(ctx(), LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:mushroom-media-player-card","entity":"media_player.den",
                "media_controls":[${power}"previous","play_pause_stop","next"]$extra}""")))
        if (rtl) card.layoutDirection = View.LAYOUT_DIRECTION_RTL
        card.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
        ShadowLooper.idleMainLooper()
        val w = Math.round(track * 1.5f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        return card
    }

    @Test fun theFixedSwitchSharesTheExactEndOfTheActionsRow() {
        // GeckoView's mushroom-media-vertical, measured at the middle of the switch, right exclusive.
        for ((track, left) in listOf(150f to 145, 324f to 406, 497.8f to 666, 672f to 928)) {
            val card = mediaCard(track, true)
            fun checkSwitch(icon: String): View {
                val button = card.button(icon)
                assertEquals(View.VISIBLE, button.visibility)
                val x = origin(card, button).first
                assertEquals("$icon at $track", left to left + 63, x to x + button.width)
                return button
            }
            val volume = checkSwitch("mdi:volume-high")
            assertTrue(volume.performClick())
            relayout(card)
            checkSwitch("mdi:play-pause")
        }
    }

    @Test fun theSpeakerGlyphSnapsFromTheExactSwitchCenter() {
        // First and last lit columns (end exclusive) on the four GeckoView volume switches.
        val ink = listOf(150f, 324f, 497.8f, 672f).map { track ->
            val card = mediaCard(track, true)
            val button = card.button("mdi:volume-high")
            val (x, y) = origin(card, button)
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bitmap))
            val columns = (x until x + button.width).filter { col ->
                (y until y + button.height).any { row -> Color.red(bitmap.getPixel(col, row)) > 126 }
            }
            columns.first() to columns.last() + 1
        }
        assertEquals(listOf(164 to 188, 425 to 449, 686 to 710, 947 to 971), ink)
    }

    @Test fun theFixedSwitchStaysAtTheLeftInRtl() {
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val bounds = listOf(497.8f, 324f).map { track ->
                val card = mediaCard(track, "vertical", rtl = true)
                assertEquals(View.LAYOUT_DIRECTION_RTL, (card.button("mdi:volume-high").parent as View).layoutDirection)
                switchBounds(card)
            }
            assertEquals(listOf(18 to 81, 18 to 81), bounds)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    private fun switchBounds(card: MushroomMediaPlayerCardView): Pair<Int, Int> {
        val button = card.button("mdi:volume-high")
        assertEquals(View.VISIBLE, button.visibility)
        val left = origin(card, button).first
        return left to left + button.width
    }

    @Test fun theHorizontalSwitchKeepsItsTenCssPixelEndMargin() {
        // Beside the state item the switch is 36 CSS px wide, with 10 CSS px after it.
        assertEquals(679 to 733, switchBounds(mediaCard(497.8f, "horizontal")))
    }

    @Test fun theOverflowingSwitchKeepsTheGapAfterTheCollapsedGroup() {
        // 70 device px of room for the 18 px gap and 63 px switch. Keep the gap even when the button spills.
        assertEquals(36 to 99, switchBounds(mediaCard(70f, "vertical")))
    }

    @Test fun filledMediaHitBoxesMatchGeckoAtWholeAndFractionalTrackWidths() {
        // Opaque button edges on the center scanline of the two GeckoView fixtures, right exclusive.
        fun bounds(track: Float, vertical: Boolean): List<Pair<Int, Int>> {
            val card = mediaCard(track, vertical)
            val transport = listOf("mdi:skip-previous", "mdi:pause", "mdi:skip-next")
            val icons = if (vertical) transport else listOf("mdi:power") + transport
            return icons.map {
                val button = card.button(it)
                val left = origin(card, button).first
                left to left + button.width
            }
        }
        assertEquals(listOf(18 to 131, 146 to 259, 274 to 388), bounds(324f, true))
        assertEquals(listOf(18 to 119, 134 to 236, 251 to 352, 367 to 469), bounds(324f, false))
        assertEquals(listOf(18 to 218, 233 to 433, 448 to 648), bounds(497.8f, true))
        assertEquals(listOf(18 to 184, 199 to 366, 381 to 548, 563 to 729), bounds(497.8f, false))
    }

    private fun relayout(row: ViewGroup) {
        row.measure(View.MeasureSpec.makeMeasureSpec(row.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(row.height, View.MeasureSpec.EXACTLY))
        row.layout(row.left, row.top, row.right, row.bottom)
    }

    @Test fun aHiddenPowerButtonTakesNoCellOrLeadingGap() {
        val card = mediaCard(324f, false)
        val power = card.button("mdi:power")
        power.visibility = View.GONE
        val row = power.parent as ViewGroup
        relayout(row)
        val buttons = listOf("mdi:skip-previous", "mdi:pause", "mdi:skip-next").map { card.button(it) }
        assertEquals(listOf(0 to 140, 155 to 295, 310 to 451), buttons.map { (it.left - row.paddingLeft) to (it.right - row.paddingLeft) })
    }

    @Test fun unequalWeightsKeepTheAndroidLayout() {
        val card = mediaCard(324f, false)
        val power = card.button("mdi:power")
        val row = power.parent as ViewGroup
        power.layoutParams = (power.layoutParams as LinearLayout.LayoutParams).apply { weight = 2f }
        relayout(row)
        // Two of five shares of 451 px less three 15 px gaps.
        assertEquals(162, power.width)
    }

    @Test fun transportGlyphsSnapAtTheirOwnCenters() {
        fun leftEdges(track: Float, vertical: Boolean): List<Int> {
            val card = mediaCard(track, vertical)
            val w = card.width
            val bmp = Bitmap.createBitmap(w, card.height, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bmp))
            return listOf("mdi:skip-previous", "mdi:pause", "mdi:skip-next").map {
                val button = card.button(it)
                val (x, y) = origin(card, button)
                (x until x + button.width).first { u -> Color.red(bmp.getPixel(u, y + button.height / 2)) > 130 }
            }
        }
        // First bright columns on each glyph's middle scanline in the GeckoView captures.
        assertEquals(listOf(66, 195, 323), leftEdges(324f, true))
        assertEquals(listOf(177, 294, 410), leftEdges(324f, false))
        assertEquals(listOf(275, 456, 638), leftEdges(497.8f, false))
        assertEquals(listOf(153, 456, 758), leftEdges(672f, true))
    }

    /**
     * A filled button group whose buttons come out a fraction of a px wide: at a 324 px card (density 1.5) mushroom-card's
     * host starts at -0.5 px and is 487 px wide, so the actions' content runs from 17.5 px for 451 px and its four buttons
     * are (451 - 3 x 15) / 4 = 101.5 px. GeckoView snaps each box's edges to the nearest px (half up): from the group's
     * left, 0, 116, 233 and 349 (HA's icons 116, 117 and 116 px apart on the device). Android's weights truncate each
     * share and give the rest to the last cell: 0, 116, 232 and 349, the third button and its icon a px left of HA's
     * (device parity run 47921266114, `w324/s-mushroom-media-player-media_controls-…`, ink 19.5 %).
     */
    @Test fun filledButtonsSnapTheirEdgesAsGeckoViewDoes() {
        store.putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den Speaker", "supported_features" to 152511)))
        val ctx = ctx()
        val card = MushroomMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
               "media_controls": ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"]}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(324f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val icons = listOf("mdi:power", "mdi:skip-previous", "mdi:pause", "mdi:skip-next")
        val buttons = icons.map { card.button(it) }
        val group = buttons.first().parent as ViewGroup
        assertEquals("the group's width", 451, group.width - group.paddingLeft - group.paddingRight)
        assertEquals("each button's edges, snapped half up", listOf(0 to 101, 116 to 218, 233 to 334, 349 to 451),
            buttons.map { (it.left - group.paddingLeft) to (it.right - group.paddingLeft) })
        // Each icon is laid out in its button's snapped width.
        buttons.forEach { b -> assertEquals(b.width, b.getChildAt(0).width) }
    }

    /**
     * The same snapping beside the other control's button: the group gives up that button (`--control-height`) and the
     * `--control-spacing` before it, whose exact sizes aren't whole px at every density. At 1.75, a 324 px card's host
     * starts at -0.75 px and is 568.5 px wide, its actions' content 526.5 px from 20.25 px; the volume button (73.5 px)
     * and its 21 px gap leave the group 432 px, four 94.875 px buttons 17.5 px apart from 0.25 px in: 0, 113, 225 and
     * 337 from the group's left. Vitro reserves a 73 px button, so a group sized from the whole actions' correction is
     * half a px wider and its last button starts at 338 (Greptile on #1641).
     */
    @Test @Config(qualifiers = "280dpi")
    fun filledButtonsBesideTheOtherControlsButtonSnapFromTheGroupsExactWidth() {
        store.putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den Speaker", "supported_features" to 152511,
            "volume_level" to 0.3)))
        val ctx = ctx()
        assertEquals("the test runs at density 1.75", 1.75f, ctx.dp, 0f)
        val card = MushroomMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
               "media_controls": ["on_off", "previous", "play_pause_stop", "next"], "volume_controls": ["volume_set"]}""")))
        ShadowLooper.idleMainLooper()
        val w = (324 * ctx.dp).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val buttons = listOf("mdi:power", "mdi:skip-previous", "mdi:pause", "mdi:skip-next").map { card.button(it) }
        val group = buttons.first().parent as ViewGroup
        assertEquals("each button's edges, snapped half up", listOf(0 to 95, 113 to 208, 225 to 320, 337 to 432),
            buttons.map { (it.left - group.paddingLeft) to (it.right - group.paddingLeft) })
    }

    @Test fun aSliverOfAButtonStillDrawsItsWholeIcon() {
        // Paused, with every feature: power, shuffle, previous, play, next and repeat.
        store.putLocal(EntityState("media_player.den", "paused", mapOf("friendly_name" to "Den Speaker", "supported_features" to 0x7FFFFF,
            "shuffle" to true, "repeat" to "one")))
        val ctx = ctx()
        val card = MushroomMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
               "media_controls": ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"], "volume_controls": ["volume_mute"]}""")))
        ShadowLooper.idleMainLooper()
        val w = ctx.px(150f)
        card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, w, card.measuredHeight)
        val play = all(card).filterIsInstance<FrameLayout>().single { b -> b.childCount == 1 && (b.getChildAt(0) as? MdiIconView)?.icon == "mdi:play" }
        val icon = ctx.dp * 21f
        assertTrue("the button is a sliver narrower than its icon (${play.width} px)", play.width < icon / 2)

        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bmp))
        // The play button's center in the card, and the band its icon covers if it draws whole.
        val loc = IntArray(2).also { var v: View = play; var x = 0; var y = 0
            while (v !== card) { x += v.left; y += v.top; v = v.parent as View }; it[0] = x; it[1] = y }
        val cx = loc[0] + play.width / 2
        val cy = loc[1] + play.height / 2
        // Light pixels (the white glyph) beside the sliver, where only the icon's overflow can draw.
        val beside = ((cx - (icon / 2).toInt() + 1)..(cx - play.width / 2 - 2)) + ((cx + play.width / 2 + 2)..(cx + (icon / 2).toInt() - 1))
        val lit = beside.count { x -> (cy - 3..cy + 3).any { y -> bmp.getPixel(x, y).let { Color.red(it) > 150 && Color.green(it) > 150 } } }
        assertTrue("the icon draws past its button's edges as in HA ($lit lit columns beside a ${play.width} px button)", lit >= 4)
    }
}
