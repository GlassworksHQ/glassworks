/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.cards.GapRow
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomHumidifierCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomLockCardView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.MushroomPersonCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlin.math.floor

/**
 * The exact heights of Mushroom's cards with controls and its chips (#3493), against the CSS sizes of Mushroom 5.5.1's `card.ts`, `state-item.ts` and
 * `card-styles.ts`: the state item (10 px around 36), and the actions under it, 42 px over 12, or beside it, 36 px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomShellHeightTest {
    private lateinit var activity: Activity
    private val store = EntityStore()

    private fun at(dpi: Int, vars: Map<String, String> = emptyMap(), layout: String? = null): VitroCardContext {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        for ((id, state) in STATES) store.putLocal(EntityState(id, state.first, state.second))
        val theme = if (vars.isEmpty()) ThemeResolver.resolve(ThemeCatalog(), true)
            else ThemeResolver.resolve(ThemeCatalog(themes = mapOf("t" to ThemeCatalog.ThemeDefinition(base = vars))), dark = true, overrideTheme = "t")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return if (layout == null) ctx else VitroCardContext(ctx.session, ctx.scope.forChild(emptyMap(), layout))
    }

    private fun View.texts(): List<GeckoCutText> = if (this is GeckoCutText) listOf(this) else (this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).texts() } }.orEmpty()

    /** How far the letters of [card]'s name and state stand under its top. */
    private fun baselines(card: View) = card.texts().filter { it.text.isNotEmpty() }.take(2).map { l ->
        generateSequence(l as View) { it.parent as View }.takeWhile { it !== card }.sumOf { it.top } + l.drawnBaseline
    }

    private fun card(ctx: VitroCardContext, name: String, rest: String = ""): CardSurface {
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-$name-card", "entity": "${ENTITIES.getValue(name)}"${CONTROLS[name].orEmpty()}$rest}"""))
        return when (name) {
            "light" -> MushroomLightCardView(ctx, config)
            "fan" -> MushroomFanCardView(ctx, config)
            "cover" -> MushroomCoverCardView(ctx, config)
            "climate" -> MushroomClimateCardView(ctx, config)
            "lock" -> MushroomLockCardView(ctx, config)
            "alarm-control-panel" -> MushroomAlarmControlPanelCardView(ctx, config)
            "vacuum" -> MushroomVacuumCardView(ctx, config)
            "humidifier" -> MushroomHumidifierCardView(ctx, config)
            "number" -> MushroomNumberCardView(ctx, config)
            "select" -> MushroomSelectCardView(ctx, config)
            "media-player" -> MushroomMediaPlayerCardView(ctx, config)
            "person" -> MushroomPersonCardView(ctx, config)
            else -> error(name)
        }
    }

    private fun View.lay(width: Int) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }

    /** Each border as GeckoView draws it, a whole px, less the 1 px the content runs past the card by. */
    private fun border(dp: Float) = 2 * (floor(dp) - dp)

    private fun highAs(css: Float, name: String, rest: String = "", vars: Map<String, String> = emptyMap()) {
        for (dpi in DENSITIES) {
            val ctx = at(dpi, vars)
            val view = card(ctx, name, rest)
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            view.lay((324 * ctx.dp).toInt())
            val want = css * ctx.dp + border(ctx.dp)
            assertEquals("$dpi dpi, drawn: $name $rest", ExactOrigin.roundHalfUp(want.toDouble()), view.measuredHeight)
            assertEquals("$dpi dpi: $name $rest", want.toDouble(), ExactHeight.of(view, view.measuredHeight), 0.02)
        }
    }

    @Test fun theActionsUnderTheStateItem() {
        for (name in CONTROLS.keys) highAs(56f + 42 + 12, name)
    }

    @Test fun theActionsUnderAVerticalStateItem() {
        for (name in CONTROLS.keys) highAs(102f + 42 + 12, name, """, "layout": "vertical"""")
    }

    @Test fun theActionsBesideTheStateItem() {
        for (name in CONTROLS.keys) highAs(56f, name, """, "layout": "horizontal"""")
    }

    @Test fun whatACardHides() {
        highAs(56f, "person")
        highAs(102f, "person", """, "layout": "vertical"""")
        // No icon and no gap to it, one line, no line: the item is as high as what's left.
        highAs(110f, "cover", """, "icon_type": "none"""")
        highAs(56f + 54, "cover", """, "icon_type": "none", "layout": "vertical"""")
        highAs(86f + 54, "cover", """, "secondary_info": "none", "layout": "vertical"""")
        highAs(56f + 54, "cover", """, "primary_info": "none", "secondary_info": "none", "layout": "vertical"""")
        // `.no-content`: the actions alone, 36 px in 10 px.
        highAs(56f, "cover", """, "primary_info": "none", "secondary_info": "none", "icon_type": "none"""")
        // The actions of a card that's off, put away.
        highAs(56f, "fan", """, "collapsible_controls": true""")
    }

    @Test fun theThemesSizes() {
        val sizes = mapOf(
            "mush-spacing" to "7px", "mush-icon-size" to "27px", "mush-control-height" to "39px", "mush-control-spacing" to "5px",
            "mush-card-primary-line-height" to "19px", "mush-card-secondary-line-height" to "13px",
        )
        highAs(46f + 44, "cover", vars = sizes)
        highAs(80f + 44, "cover", """, "layout": "vertical"""", sizes)
        highAs(46f, "cover", """, "layout": "horizontal"""", sizes)
    }

    /**
     * The letters stand on their exact baselines. In a slot of 120 CSS px GeckoView has the name's at 40 and the state's at 63 px at 1.33x,
     * and at 79 and 124 px at 2.625x: a line's box and its letters, each cut, had them a px too high.
     */
    @Test fun theLinesStandOnTheirExactBaselines() {
        for ((dpi, css, want) in listOf(Triple(213, 120, listOf(40, 63)), Triple(420, 120, listOf(79, 124)), Triple(420, -164, listOf(197, 242)))) {
            val ctx = at(dpi)
            // Under the icon, in a slot a little higher than the card.
            val vertical = if (css < 0) """, "layout": "vertical"""" else ""
            val view = MushroomCoverCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type": "custom:mushroom-cover-card", "entity": "cover.a", "name": "Blind", "show_buttons_control": true, "fill_container": true$vertical}""")))
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            val h = Math.round(kotlin.math.abs(css) * ctx.dp)
            view.measure(MeasureSpec.makeMeasureSpec((324 * ctx.dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            view.layout(0, 0, view.measuredWidth, h)
            fun texts(v: View): List<TextView> = if (v is TextView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()
            val lines = texts(view).filter { it.text.isNotEmpty() }.take(2)
            assertEquals("Blind", lines[0].text.toString())
            // The controls end where their row does: from 88.4 to 144.4 px at 1.33x, 56 px of the 55 they measured.
            fun rows(v: View): List<GapRow> = if (v is GapRow) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { rows(g.getChildAt(it)) } }.orEmpty()
            val row = rows(view).single()
            if (dpi == 213) assertEquals(listOf(88, 56), listOf(generateSequence(row as View) { it.parent as View }.takeWhile { it !== view }.sumOf { it.top }, row.height))
            for (i in 0 until row.childCount) assertEquals("$dpi dpi: control $i", listOf(0, row.height), listOf(row.getChildAt(i).top, row.getChildAt(i).bottom))
            assertEquals("$dpi dpi, $css high", want, lines.map { l -> generateSequence(l as View) { it.parent as View }.takeWhile { it !== view }.sumOf { it.top } + l.baseline })
        }
    }

    /** Hebrew letters come from another, taller font. The lines stand where Latin ones do, both or one of the two, as far apart as ever. */
    @Test fun hebrewLinesStandOnTheSameBaselines() {
        fun texts(v: View): List<GeckoCutText> = if (v is GeckoCutText) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()
        for (dpi in DENSITIES) {
            fun drawn(name: String, state: String): List<Int> {
                val ctx = at(dpi)
                store.putLocal(EntityState("select.a", state, mapOf("options" to listOf(state, "Two"))))
                val view = card(ctx, "select", """, "name": "$name"""")
                activity.setContentView(view)
                ShadowLooper.idleMainLooper()
                view.lay((324 * ctx.dp).toInt())
                return texts(view).filter { it.text.isNotEmpty() }.take(2).map { it.top + it.drawnBaseline }
            }
            val latin = drawn("Blind", "Open")
            for ((name, state) in listOf("Blind" to "פתוח", "תריס" to "Open", "תריס" to "פתוח")) assertEquals("$dpi dpi: $name, $state", latin, drawn(name, state))
        }
    }

    /**
     * card_mod's padding, 5 CSS px over the content and 3 under it: 118 high, its lines 5 further down. In a slot of 140 (`fill_container`,
     * or a sections grid) they're in the middle of what the paddings and the actions leave. Worked out from the CSS sizes.
     */
    @Test fun aCardsOwnPadding() {
        val pad = """, "card_mod": {"style": "ha-card { padding: 5px 0 3px }"}"""
        fun build(ctx: VitroCardContext, rest: String): CardSurface {
            val json = """{"type": "custom:mushroom-cover-card", "entity": "cover.a", "name": "Blind", "show_buttons_control": true$rest}"""
            val config = LovelaceParser.parseCard(JSONObject(json))
            return MushroomCoverCardView(ctx, config).also { it.applyCardMod(config); activity.setContentView(it); ShadowLooper.idleMainLooper() }
        }
        for ((dpi, own, slot) in listOf(Triple(160, listOf(30, 48), listOf(41, 59)), Triple(213, listOf(39, 62), listOf(54, 77)), Triple(420, listOf(78, 123), listOf(108, 153)))) {
            val ctx = at(dpi)
            val card = build(ctx, pad)
            card.lay((324 * ctx.dp).toInt())
            val want = 118 * ctx.dp + border(ctx.dp)
            assertEquals("$dpi dpi", want.toDouble(), ExactHeight.of(card, card.measuredHeight), 0.02)
            assertEquals("$dpi dpi, drawn", ExactOrigin.roundHalfUp(want.toDouble()), card.measuredHeight)
            assertEquals("$dpi dpi", own, baselines(card))
            for (layout in listOf(null, "grid")) {
                val c = at(dpi, layout = layout)
                val filled = build(c, pad + if (layout == null) """, "fill_container": true""" else "")
                val h = Math.round(140 * c.dp)
                filled.measure(MeasureSpec.makeMeasureSpec((324 * c.dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                filled.layout(0, 0, filled.measuredWidth, h)
                assertEquals("$dpi dpi, in a slot, layout $layout", slot, baselines(filled))
            }
        }
        // `layout: horizontal` keeps its own 10 px over and under, and stands in the middle of the whole slot.
        for ((dpi, own, slot) in listOf(Triple(160, listOf(30, 48), listOf(68, 86)), Triple(213, listOf(39, 62), listOf(90, 113)), Triple(420, listOf(78, 123), listOf(179, 224)))) {
            val ctx = at(dpi)
            val beside = """$pad, "layout": "horizontal""""
            val card = build(ctx, beside)
            card.lay((324 * ctx.dp).toInt())
            assertEquals("$dpi dpi, horizontal", (64 * ctx.dp + border(ctx.dp)).toDouble(), ExactHeight.of(card, card.measuredHeight), 0.02)
            assertEquals("$dpi dpi, horizontal", own, baselines(card))
            val filled = build(ctx, """$beside, "fill_container": true""")
            val h = Math.round(140 * ctx.dp)
            filled.measure(MeasureSpec.makeMeasureSpec((324 * ctx.dp).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            filled.layout(0, 0, filled.measuredWidth, h)
            assertEquals("$dpi dpi, horizontal, in a slot", slot, baselines(filled))
        }
        // `layout: vertical`: the 24 px icon in its 36, under 5 and 10 px.
        val ctx = at(160)
        val card = build(ctx, """$pad, "layout": "vertical"""")
        card.lay(324)
        fun icon(v: View): View? = if (v is MdiIconView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { icon(g.getChildAt(it)) } }
        assertEquals(21, generateSequence(icon(card)!!) { it.parent as View }.takeWhile { it !== card }.sumOf { it.top })
    }

    /**
     * The controls end a px from where they measured, and are measured again for it. The lines stand where their exact height has them all the
     * same, when the card only moves too, and its rows stay as they are when they're laid out once more.
     */
    @Test fun itsTheSameLaidOutTwice() {
        // Sizes at which the actions measure a px more or less than there is between their edges: 58.6 px at 1.33x, 59 of 58.
        val sizes = mapOf("mush-control-height" to "39px", "mush-control-spacing" to "5px")
        var again = 0
        for (dpi in DENSITIES + listOf(280, 440, 560)) for (more in 0..5) {
            val ctx = at(dpi, sizes)
            val view = card(ctx, "cover", """, "name": "Blind", "fill_container": true""")
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            val (w, h) = (324 * ctx.dp).toInt() to Math.round(130 * ctx.dp) + more
            view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
            val column = view.getChildAt(0) as CssColumn
            fun rows() = (0 until column.childCount).map { column.getChildAt(it).top to column.getChildAt(it).bottom }
            val (lines, was) = baselines(view) to rows()
            val actions = column.getChildAt(1) as CssColumn
            if (actions.height != actions.measuredHeight) again++
            assertEquals("$dpi dpi: the actions' 44 CSS px", 44 * ctx.dp, actions.exactHeightPx, 0.01f)
            view.layout(0, 7, w, 7 + h)
            assertEquals("$dpi dpi, $h high, moved", lines, baselines(view))
            for (by in listOf(1, -1)) column.layout(column.left, column.top + by, column.right, column.bottom + by)
            assertEquals("$dpi dpi, $h high, its rows again", was, rows())
        }
        assertTrue("measured again in $again of them", again > 0)
    }

    /** A card that is as high as it's told. */
    private class Above(context: android.content.Context, override var exactHeightPx: Float) : View(context), ExactHeight {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ExactOrigin.roundHalfUp(exactHeightPx.toDouble()))
    }

    @Test fun oneSectionsRowKeepsItsFractionWhenCenteringTheLines() {
        val ctx = at(384, layout = "grid")
        // A 56 CSS px slot is 134.4 px. Centering in just 134 puts the second line one pixel too high.
        for (c in listOf(card(ctx, "person"), card(ctx, "light", """, "layout": "horizontal""""))) {
            val grid = HaGridLayout(activity, 12, 0, 0, stretch = true)
            grid.addView(c, HaGridLayout.LayoutParams.slot(12, 56f, ctx.dp))
            activity.setContentView(grid)
            ShadowLooper.idleMainLooper()
            grid.lay(778)
            assertEquals(134, c.height)
            assertEquals(listOf(59, 101), baselines(c))
        }
    }

    @Test fun aNewFractionAloneMovesBothBaselines() {
        val ctx = at(384)
        val above = Above(activity, 99.6f)
        val cover = card(ctx, "cover")
        val stack = ExactStackColumn(activity)
        for (c in listOf(above, cover)) stack.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        activity.setContentView(stack)
        fun lines(y: Float): List<Int> {
            above.exactHeightPx = y
            above.requestLayout()
            stack.lay(778)
            assertEquals(100, cover.top)
            return baselines(cover)
        }
        // At 2.4x the line centers are 47.6 and 90.8 px down. The font adds whole or half pixels.
        val first = lines(99.51f)
        assertEquals(2, first.size)
        // GeckoView at 2.4x, 0.4 px into the pixel: only the state moves. The name's half leading
        // loses half an app unit, putting its baseline just above the tie.
        assertEquals(listOf(first[0], first[1] + 1), lines(100.4f))
        assertEquals(first.map { it + 1 }, lines(100.49f))
        assertEquals(first, lines(99.51f))
    }

    /** Chips round their rows from the card's own exact top: 7.5 px of padding at 1.5x end at 8 from a whole px, at 7 from 0.4 under one. */
    @Test fun chipsRoundFromWhereTheirCardStands() {
        val ctx = at(240)
        val above = Above(activity, 100f)
        val chips = MushroomChipsCardView(ctx, LovelaceParser.parseCard(JSONObject(
            """{"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": "lock.a"}], "card_mod": {"style": "ha-card { padding: 5px 0 0 }"}}""")))
        val stack = ExactStackColumn(activity)
        for (c in listOf(above, chips)) stack.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        activity.setContentView(stack)
        for ((exact, top) in listOf(100f to 8, 99.6f to 7, 100f to 8)) {
            above.exactHeightPx = exact
            above.requestLayout()
            stack.lay(486)
            assertEquals("$exact px over it", listOf(100, top), listOf(chips.top, chips.getChildAt(0).top))
        }
    }

    /** A light's actions come with it as it turns on: the card and its stack grow by them, and shrink again. */
    @Test fun aStackGrowsWithTheActionsOfALightThatTurnsOn() {
        val ctx = at(420)
        val stack = ExactStackColumn(activity)
        val light = card(ctx, "light", """, "collapsible_controls": true""")
        for (c in listOf(light, card(ctx, "person"))) stack.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        activity.setContentView(stack)
        for ((state, css) in listOf("off" to 56f, "on" to 110f, "off" to 56f)) {
            store.putLocal(EntityState("light.a", state, STATES.getValue("light.a").second))
            ShadowLooper.idleMainLooper()
            stack.lay((324 * ctx.dp).toInt())
            assertEquals(state, (css + 56) * ctx.dp + 2 * border(ctx.dp), stack.exactHeightPx, 0.05f)
            assertEquals(state, ExactOrigin.roundHalfUp((css * ctx.dp + border(ctx.dp)).toDouble()), stack.getChildAt(1).top)
        }
    }

    /** A page that reads from right to left has the same heights and lines. */
    @Test fun aPageFromRightToLeft() {
        for (dpi in DENSITIES) {
            fun drawn(rtl: Boolean): Pair<Int, List<Int>> {
                val ctx = at(dpi)
                val view = card(ctx, "cover")
                view.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                activity.setContentView(view)
                ShadowLooper.idleMainLooper()
                view.lay((324 * ctx.dp).toInt())
                return view.measuredHeight to baselines(view)
            }
            assertEquals("$dpi dpi", drawn(false), drawn(true))
        }
    }

    /** `--chip-height` between two borders of whole px, `--chip-spacing` between the rows, and card_mod's padding. */
    @Test fun rowsOfChips() {
        for (dpi in DENSITIES) {
            val themed = at(dpi, mapOf("mush-chip-height" to "31px", "mush-chip-spacing" to "5px"))
            val chip = """{"type": "entity", "entity": "lock.a", "content_info": "none"}"""
            val two = MushroomChipsCardView(themed, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-chips-card", "chips": [$chip, $chip]}""")))
            two.lay((50 * themed.dp).toInt())
            assertEquals("$dpi dpi, the theme's sizes in two rows", 67 * themed.dp + 4 * floor(themed.dp), two.exactHeightPx, 0.02f)
            val ctx = at(dpi)
            fun check(css: Float, rows: Int, chips: Int, rest: String = "") {
                val list = List(chips) { """{"type": "entity", "entity": "lock.a", "content_info": "none"}""" }.joinToString()
                val view = MushroomChipsCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-chips-card", "chips": [$list]$rest}""")))
                activity.setContentView(view)
                view.lay((100 * ctx.dp).toInt())
                val want = css * ctx.dp + rows * 2 * floor(ctx.dp)
                assertEquals("$dpi dpi: $chips chips $rest", want, view.exactHeightPx, 0.02f)
                assertEquals("$dpi dpi, drawn: $chips chips $rest", ExactOrigin.roundHalfUp(want.toDouble()), view.measuredHeight)
                if (rest.isEmpty()) assertEquals("$dpi dpi, the last row's end", view.measuredHeight, view.getChildAt(chips - 1).bottom)
            }
            check(36f, 1, 2)
            check(36f + 8 + 36, 2, 4)
            check(3 * 36f + 2 * 8 + 8, 3, 6, """, "card_mod": {"style": "ha-card { padding: 5px 0 3px }"}""")
        }
    }

    /** HA's tile with a feature beside its lines is as high as without: `.content` is at least 56 px. */
    @Test fun aTileWithAFeatureBesideItsLines() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            val view = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type": "tile", "entity": "light.a", "features_position": "inline", "features": [{"type": "light-brightness"}]}""")))
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()
            view.lay((324 * ctx.dp).toInt())
            assertEquals("$dpi dpi", 56 * ctx.dp + border(ctx.dp), view.exactHeightPx, 0.02f)
        }
    }

    /** A stack of them adds up, and each card is measured as often as before: once a pass. */
    @Test fun aStackAddsUpAndMeasuresEachCardOnce() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            val stack = ExactStackColumn(activity)
            val cards = CONTROLS.keys.flatMap { n -> listOf("", """, "layout": "vertical"""", """, "layout": "horizontal"""").map { card(ctx, n, it) } }
            for (c in cards) stack.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            stack.lay((324 * ctx.dp).toInt())
            var top = 0.0
            for ((i, c) in cards.withIndex()) {
                assertEquals("$dpi dpi: card $i", ExactOrigin.roundHalfUp(top), c.top)
                top += ExactHeight.of(c, c.measuredHeight)
                assertEquals("$dpi dpi: measures of card $i", 1, c.measures)
            }
            assertEquals("$dpi dpi", top.toFloat(), stack.exactHeightPx, 0.1f)
        }
    }

    private companion object {
        val DENSITIES = listOf(160, 213, 240, 320, 420, 480)

        /** Each card's options that draw its actions. */
        val CONTROLS = linkedMapOf(
            "light" to """, "show_brightness_control": true""",
            "fan" to """, "show_percentage_control": true""",
            "cover" to """, "show_buttons_control": true""",
            "climate" to """, "show_temperature_control": true, "hvac_modes": ["heat"]""",
            "lock" to "",
            "alarm-control-panel" to """, "states": ["armed_home", "armed_away"]""",
            "vacuum" to """, "commands": ["start_pause", "stop"]""",
            "humidifier" to """, "show_target_humidity_control": true""",
            "number" to "",
            "select" to "",
            "media-player" to """, "media_controls": ["play_pause_stop"]""",
        )
        val ENTITIES = mapOf(
            "light" to "light.a", "fan" to "fan.a", "cover" to "cover.a", "climate" to "climate.a", "lock" to "lock.a",
            "alarm-control-panel" to "alarm_control_panel.a", "vacuum" to "vacuum.a", "humidifier" to "humidifier.a", "number" to "number.a",
            "select" to "select.a", "media-player" to "media_player.a", "person" to "person.a",
        )
        val STATES: Map<String, Pair<String, Map<String, Any?>>> = mapOf(
            "light.a" to ("on" to mapOf("brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")),
            "fan.a" to ("off" to mapOf("percentage" to 0, "supported_features" to 1)),
            "cover.a" to ("open" to mapOf("supported_features" to 11, "current_position" to 100)),
            "climate.a" to ("heat" to mapOf("temperature" to 20, "min_temp" to 7, "max_temp" to 30, "hvac_modes" to listOf("off", "heat"), "supported_features" to 1)),
            "lock.a" to ("locked" to emptyMap()),
            "alarm_control_panel.a" to ("disarmed" to mapOf("supported_features" to 3)),
            "vacuum.a" to ("docked" to mapOf("supported_features" to 8204)),
            "humidifier.a" to ("on" to mapOf("humidity" to 50, "min_humidity" to 30, "max_humidity" to 80)),
            "number.a" to ("5" to mapOf("min" to 0, "max" to 10, "step" to 1)),
            "select.a" to ("One" to mapOf("options" to listOf("One", "Two"))),
            "media_player.a" to ("playing" to mapOf("supported_features" to 16385)),
            "person.a" to ("home" to emptyMap()),
        )
    }
}
