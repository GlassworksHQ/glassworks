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
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GapCardView
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.GeckoSnap
import kotlin.math.floor

/**
 * The exact heights of Mushroom's template, entity and title cards (#3493), against the CSS sizes of Mushroom 5.5.1's `template-card.ts`,
 * `state-item.ts`, `state-info.ts`, `title-card.ts` and `theme.ts`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomExactHeightTest {
    private lateinit var activity: Activity
    private val store = EntityStore()
    private val replies = mutableMapOf<String, (String) -> Unit>()
    private var answer: ((String) -> Unit)? = null

    private fun at(dpi: Int, vars: Map<String, String> = emptyMap(), layout: String? = null): VitroCardContext {
        RuntimeEnvironment.setQualifiers("+${dpi}dpi")
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk", "brightness" to 128, "supported_color_modes" to listOf("brightness"))))
        val theme = if (vars.isEmpty()) ThemeResolver.resolve(ThemeCatalog(), true)
            else ThemeResolver.resolve(ThemeCatalog(themes = mapOf("t" to ThemeCatalog.ThemeDefinition(base = vars))), dark = true, overrideTheme = "t")
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { sent, onText ->
                answer = onText
                replies[sent] = onText
                {}
            },
        )
        return if (layout == null) ctx else VitroCardContext(ctx.session, ctx.scope.forChild(emptyMap(), layout))
    }

    private fun build(ctx: VitroCardContext, json: String): View {
        val config = LovelaceParser.parseCard(JSONObject(json))
        return when (config.type) {
            "custom:mushroom-title-card" -> MushroomTitleCardView(ctx, config)
            "custom:gap-card" -> GapCardView(ctx.context, config.raw.getInt("height") * ctx.dp)
            else -> TileCardView(ctx, config).also { it.applyCardMod(config) }
        }
    }

    private fun View.lay(width: Int) {
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        layout(0, 0, width, measuredHeight)
    }

    /** Each border as GeckoView draws it, a whole px, less the 1 px the content runs past the card by. */
    private fun border(dp: Float) = 2 * (floor(dp) - dp)

    /** [json]'s card is [css] CSS px of content high at every density, and drawn as that rounds. */
    private fun highAs(css: Float, json: String, vars: Map<String, String> = emptyMap(), bordered: Boolean = true, width: Int = 324) {
        for (dpi in DENSITIES) {
            val ctx = at(dpi, vars)
            val card = build(ctx, json)
            activity.setContentView(card)
            ShadowLooper.idleMainLooper()
            card.lay((width * ctx.dp).toInt())
            val want = css * ctx.dp + if (bordered) border(ctx.dp) else 0f
            assertEquals("$dpi dpi: $json", want, (card as ExactHeight).exactHeightPx, 0.02f)
            assertEquals("$dpi dpi, drawn: $json", ExactOrigin.roundHalfUp(want.toDouble()), card.measuredHeight)
        }
    }

    private fun template(rest: String) = """{"type": "custom:mushroom-template-card", $rest}"""

    @Test fun templateLinesUseTheTileThemeAtTheirDrawnHeight() {
        val vars = mapOf(
            "ha-font-size-s" to "13px", "ha-font-weight-normal" to "600",
            "ha-line-height-normal" to "1.5", "ha-line-height-condensed" to "1.25",
        )
        // 10 + 36 + 10 + 14 × 1.5 + 13 × 1.25 + 10.
        highAs(103.25f, template(""""vertical": true, "primary": "Desk", "secondary": "On", "icon": "mdi:desk""""),
            vars)
        for (multiline in listOf(false, true)) {
            val ctx = at(240, vars)
            val card = build(ctx, template(""""primary": "Desk", "secondary": "On", "multiline_secondary": $multiline""")) as TileCardView
            val info = requireNotNull(card.mushroom)
            assertEquals(13f * ctx.dp, info.secondary.textSize, 0.001f)
            assertEquals(600, card.infoStyle.secondary.weight)
        }
    }

    private fun largeText(dpi: Int = 240) = at(dpi, mapOf(
        "ha-font-size-m" to "18px", "ha-font-size-s" to "15px",
        "ha-font-weight-medium" to "700", "ha-font-weight-normal" to "600",
        "ha-line-height-normal" to "1.8", "ha-line-height-condensed" to "1.6",
    ))

    private data class TextSizes(val m: Int, val normal: Double, val s: Int, val condensed: Double) {
        val first = m * normal
        val second = s * condensed
        val vars = mapOf(
            "ha-font-size-m" to "${m}px", "ha-line-height-normal" to normal.toString(),
            "ha-font-size-s" to "${s}px", "ha-line-height-condensed" to condensed.toString(),
        )
    }

    @Test fun fractionalPaddingMovesTheFirstLineFromItsExactTop() {
        val ctx = largeText()
        val card = build(ctx, template(""""primary":"Desk","secondary":"On","card_mod":{"style":"ha-card { padding: 5px; }"}""")) as TileCardView
        activity.setContentView(card)
        card.lay(486)
        val title = requireNotNull(card.mushroom).primary
        // 7.5 px of padding, -0.5 of border overlap, 33.8 to the baseline.
        assertEquals(41, GeckoSnap.topIn(title, card) + title.baseline)
    }

    @Test fun explicitlySettingTheDefaultRatiosKeepsTheOrdinaryBaselines() {
        // 12f * 1.2f differs very slightly from 14.4f. Both match GeckoView's 24 and 43 at 1x (#4754).
        val ctx = at(160, mapOf("ha-line-height-normal" to "1.6", "ha-line-height-condensed" to "1.2"))
        val card = build(ctx, template(""""primary":"Desk","secondary":"On","icon":"mdi:desk",${borderStyle(0)}""")) as TileCardView
        activity.setContentView(card)
        card.lay(324)
        val m = requireNotNull(card.mushroom)
        assertEquals(24, GeckoSnap.topIn(m.primary, card) + m.primary.baseline)
        assertEquals(43, GeckoSnap.topIn(m.secondary, card) + m.secondary.baseline)
    }

    @Test fun sweepTileLines() {
        val ordinary = TextSizes(14, 1.6, 12, 1.2)
        val sizes = listOf(
            ordinary, TextSizes(18, 1.8, 15, 1.6), TextSizes(26, 1.4, 17, 1.2),
            // Both 56, with different rounding, and 55.9.
            TextSizes(20, 1.6, 20, 1.2), TextSizes(25, 1.34, 15, 1.5), TextSizes(25, 1.336, 15, 1.5),
        )
        for (dpi in DENSITIES) for (size in sizes) {
            val defaults = size == ordinary
            val ctx = at(dpi, if (defaults) emptyMap() else size.vars)
            val scale = dpi / 160.0
            for (border in listOf(0, 1, 4)) for (vertical in listOf(false, true)) {
                val id = "$dpi dpi, border $border, vertical=$vertical, $size"
                val outside = floor(border * scale) - scale
                val tile = build(ctx, """{"type":"tile","entity":"light.desk","vertical":$vertical,${borderStyle(border)}}""") as TileCardView
                activity.setContentView(tile)
                ShadowLooper.idleMainLooper()
                tile.lay((324 * scale).toInt())
                val lines = (size.first + size.second) * scale
                val row = if (vertical) 66 * scale + lines else maxOf(56 * scale, lines)
                val state = tile.stateView
                val info = state.parent as View
                val statePx = if (vertical || !defaults) snap(lines) - snap(size.first * scale) else snap(size.second * scale)
                assertEquals(id, statePx, state.height)
                if (!vertical) assertEquals(id, maxOf(floor(56 * scale).toInt(), snap(lines)), (info.parent as View).height)
                val height = row + 2 * outside
                checkCard(id, tile, height)
                if (vertical) {
                    val top = outside + 56 * scale
                    checkBaseline("$id name", tile, tile.titleView, top, size.first * scale)
                    checkBaseline("$id state", tile, state, top + size.first * scale, size.second * scale)
                }
                for (multi in listOf(false, true)) {
                    val options = """"primary":"{{ first }}","secondary":"{{ second }}","icon":"{{ shape }}","vertical":$vertical"""
                    val card = build(ctx, template("""$options,"multiline_secondary":$multi,${borderStyle(border)}""")) as TileCardView
                    activity.setContentView(card)
                    val m = requireNotNull(card.mushroom)
                    // Bits 1, 2, 4 are primary, secondary and icon. Change one at a time to exercise
                    // late replies without invalidating an unchanged sibling through a second reply.
                    var previous = -1
                    for (mask in listOf(0, 1, 3, 7, 5, 4, 6, 2, 0, 4, 5, 7, 3, 2, 6, 7)) {
                        val primary = mask and 1 != 0
                        val secondary = mask and 2 != 0
                        val icon = mask and 4 != 0
                        val changed = mask xor previous
                        if (changed and 1 != 0) replies.getValue("{{ first }}")(if (primary) "Desk" else "")
                        if (changed and 2 != 0) replies.getValue("{{ second }}")(if (secondary) "On" else "")
                        if (changed and 4 != 0) replies.getValue("{{ shape }}")(if (icon) "mdi:desk" else "")
                        ShadowLooper.idleMainLooper()
                        card.lay((324 * scale).toInt())
                        val key = "$id multiline=$multi, $previous to $mask"
                        previous = mask
                        val a = if (primary) size.first else 0.0
                        val b = if (secondary) size.second else 0.0
                        val labels = a + b
                        val content = when {
                            mask == 0 -> 0.0
                            vertical && icon && labels > 0 -> 66 + labels
                            vertical || multi -> maxOf(56.0, 20 + labels)
                            else -> maxOf(56.0, labels)
                        }
                        checkCard(key, card, maxOf(2 * floor(border * scale), content * scale + 2 * outside))
                        val start = if (vertical && icon) 56.0 else (content - labels) / 2
                        val top = outside + start * scale
                        if (primary) checkBaseline("$key primary", card, m.primary, top, a * scale)
                        if (secondary) checkBaseline("$key secondary", card, m.secondary, top + a * scale, b * scale)
                    }
                }
            }
        }
    }

    @Test fun defaultVerticalTileKeepsExactHeightAndStacksCardsBelowAtAllDensities() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            val scale = dpi / 160.0
            for (border in listOf(0, 1, 4)) {
                val outside = floor(border * scale) - scale
                val stack = ExactStackColumn(activity)
                val vert = build(ctx, """{"type":"tile","entity":"light.desk","vertical":true,${borderStyle(border)}}""") as TileCardView
                val below = build(ctx, """{"type":"tile","entity":"light.desk",${borderStyle(border)}}""") as TileCardView
                stack.addView(vert, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT))
                stack.addView(below, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = ctx.px(8f)
                    exactTopMarginPx = 8f * ctx.dp
                })
                activity.setContentView(stack)
                ShadowLooper.idleMainLooper()
                stack.lay((324 * scale).toInt())
                val id = "$dpi dpi border=$border"
                val vertH = 102.8 * scale + 2 * outside
                val belowH = 56.0 * scale + 2 * outside
                assertEquals("$id vert exact", vertH, ExactHeight.of(vert, vert.height), 0.01)
                assertEquals("$id vert height", snap(vertH), vert.height)
                assertEquals("$id below top", snap(vertH + 8.0 * scale), below.top)
                assertEquals("$id stack exact", vertH + 8.0 * scale + belowH, stack.exactHeightPx.toDouble(), 0.02)
            }
        }
    }

    private fun snap(px: Double) = Math.round(Math.round(px * 1000) / 1000.0).toInt()

    private fun checkCard(id: String, card: TileCardView, height: Double) {
        assertEquals(id, snap(height), card.height)
        assertEquals(id, height, ExactHeight.of(card, card.height), 0.001)
    }

    private fun checkBaseline(id: String, card: View, tv: TextView, top: Double, height: Double) {
        val fm = tv.paint.fontMetrics
        val (ascent, descent) = CssLineBoxSpan.geckoAscentDescent(-fm.ascent, fm.descent, tv.textSize, tv.typeface)
        val expected = snap(top + (height + ascent - descent) / 2)
        assertEquals(id, expected, GeckoSnap.topIn(tv, card) + tv.baseline + tv.translationY.toInt())
    }

    private fun checkLabels(card: TileCardView, first: Float, second: Float, border: Int, vertical: Boolean, wrapped: Boolean) {
        val dp = card.resources.displayMetrics.density
        card.lay((324 * dp).toInt())
        val info = requireNotNull(card.mushroom)
        val a = if (info.primary.visibility == View.GONE) 0f else first * dp
        val b = if (info.secondary.visibility == View.GONE) 0f else second * dp
        val lines = a + b * info.secondary.lineCount
        val inset = floor(border * dp) - dp
        val row = when {
            vertical -> 66 * dp + lines
            wrapped -> maxOf(56 * dp, 20 * dp + lines)
            else -> maxOf(56 * dp, lines)
        }
        val id = "dp=$dp border=$border vertical=$vertical wrapped=$wrapped first=$a second=$b"
        val top = inset + if (vertical) 56 * dp else (row - lines) / 2
        fun checkLine(tv: TextView, origin: Float, height: Float) {
            if (height == 0f) return
            val fm = tv.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, height, tv.typeface)
            for (i in 0 until tv.lineCount) {
                val expected = ExactOrigin.roundHalfUp((origin + i * height + above).toDouble())
                val actual = GeckoSnap.topIn(tv, card) + tv.baseline + tv.layout.getLineBaseline(i) - tv.layout.getLineBaseline(0)
                assertEquals("$id ${tv.text} baseline $i", expected, actual)
            }
        }
        checkLine(info.primary, top, a)
        checkLine(info.secondary, top + a, b)
        assertEquals(id, (row + 2 * inset).toDouble(), ExactHeight.of(card, card.measuredHeight), 0.01)
    }

    private fun borderStyle(width: Int) = """"card_mod":{"style":"ha-card { border-width: ${width}px; }"}"""

    @Test fun tallTemplateLinesSnapFromTheCardEvenWhenAReplyHidesOne() {
        for (dpi in DENSITIES) {
            val ctx = largeText(dpi)
            for (border in listOf(1, 0, 4)) for (vertical in listOf(false, true)) {
                val card = build(ctx, template(""""primary":"Attic","secondary":"{{ text }}","icon":"mdi:desk","vertical":$vertical,${borderStyle(border)}""")) as TileCardView
                activity.setContentView(card)
                for (text in listOf("On", "", "Off")) {
                    answer!!(text)
                    ShadowLooper.idleMainLooper()
                    checkLabels(card, 32.4f, 24f, border, vertical, false)
                }
                val state = build(ctx, template(""""secondary":"On","icon":"mdi:desk","vertical":$vertical,${borderStyle(border)}""")) as TileCardView
                activity.setContentView(state)
                checkLabels(state, 32.4f, 24f, border, vertical, false)
            }
        }
    }

    @Test fun wrappedTemplateLinesCountTheBorderOnlyOnce() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            for (border in listOf(4, 0, 1)) for (vertical in listOf(false, true)) {
                val card = build(ctx, template(""""primary":"Desk","secondary":"On\nDim","multiline_secondary":true,"icon":"mdi:desk","vertical":$vertical,${borderStyle(border)}""")) as TileCardView
                activity.setContentView(card)
                checkLabels(card, 22.4f, 14.4f, border, vertical, true)
                assertEquals(2, card.mushroom!!.secondary.lineCount)
            }
        }
    }

    @Test fun twoTallLinesRoundTogetherInTheTile() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi, mapOf("ha-font-size-m" to "26px", "ha-line-height-normal" to "1.4", "ha-font-size-s" to "17px"))
            val dp = ctx.dp
            for (border in listOf(1, 0, 4)) for (vertical in listOf(false, true)) {
                val card = build(ctx, """{"type":"tile","entity":"light.desk","vertical":$vertical,${borderStyle(border)}}""") as TileCardView
                activity.setContentView(card)
                card.lay((324 * dp).toInt())
                val height = (56.8f + if (vertical) 66 else 0) * dp + 2 * (floor(border * dp) - dp)
                val id = "dpi=$dpi border=$border vertical=$vertical"
                val lines = snap(56.8 * dp)
                val row = (card.stateView.parent as View).parent as View
                assertEquals(id, lines - snap(36.4 * dp), card.stateView.height)
                val iconAndGaps = if (vertical) (36 * dp).toInt() + 3 * (10 * dp).toInt() else 0
                assertEquals(id, lines + iconAndGaps, row.height)
                assertEquals(id, height.toDouble(), ExactHeight.of(card, card.measuredHeight), 0.01)
            }
        }
    }

    @Test fun tallTilesAndTemplatesKeepTheirFractionalHeightsInAStack() {
        val ctx = largeText()
        val stack = ExactStackColumn(activity)
        for (type in listOf("tile", "custom:mushroom-template-card")) {
            for (vertical in listOf(false, true)) {
                val card = build(ctx, """{"type":"$type","entity":"light.desk","primary":"Desk","secondary":"On","icon":"mdi:desk","vertical":$vertical}""")
                stack.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (stack.childCount > 0) topMargin = ctx.px(8f)
                })
            }
        }
        activity.setContentView(stack)
        ShadowLooper.idleMainLooper()
        stack.lay(486)
        // Two 56.4 px rows and two with 66 px of padding, icon and gap, three 8 px gaps and four border overlaps.
        val height = (4 * 56.4f + 2 * 66 + 3 * 8) * ctx.dp + 4 * border(ctx.dp)
        assertEquals(height, stack.exactHeightPx, 0.01f)
        // The last card starts at 385.8 px and needs all 183 of its own pixels to fit.
        assertEquals(386, stack.getChildAt(3).top)
        // The third card starts 290.2 px down. Losing its .2 puts the name a pixel high at 1.5x.
        for (index in 2..3) {
            val m = requireNotNull((stack.getChildAt(index) as TileCardView).mushroom)
            val top = (if (index == 2) 290.2 else 385.8 + 84) - 0.5
            checkBaseline("stack-$index-name", stack, m.primary, top, 48.6)
            checkBaseline("stack-$index-state", stack, m.secondary, top + 48.6, 36.0)
        }
        assertEquals(height, stack.height.toFloat(), 1f)
    }

    @Test fun aHorizontalTemplateGrowsPastItsMinimumForTallerLines() {
        val two = template(""""primary": "Desk", "secondary": "On"""")
        highAs(56.4f, two, mapOf("ha-line-height-normal" to "3"))
        highAs(73.6f, two, mapOf("vitro-font-scale" to "2"))
    }

    @Test fun templateLinesRespectTheSectionsSlotAndVerticalFixedInfo() {
        val ctx = at(160, mapOf("vitro-font-scale" to "2"), layout = "grid")
        fun inGrid(vertical: Boolean, rows: Int?): TileCardView {
            val json = template(""""primary": "Desk", "secondary": "On", "vertical": $vertical, "grid_options": {"rows": ${rows ?: "\"auto\""}}""")
            val card = build(ctx, json) as TileCardView
            val grid = HaGridLayout(activity, 12, 8, 8, stretch = false)
            grid.addView(card, HaGridLayout.LayoutParams(12, fixedHeight = rows?.let { it * 64 - 8 }))
            grid.lay(324)
            return card
        }
        val fixed = inGrid(false, 1)
        assertEquals(56, fixed.height)
        assertEquals(56, requireNotNull(fixed.mushroom).row.height)
        val vertical = inGrid(true, 2)
        assertEquals(120, vertical.height)
        val primary = requireNotNull(vertical.mushroom).primary
        assertEquals(32, (primary.parent as View).height)
        assertEquals(16, primary.height)
        val auto = inGrid(false, null)
        assertEquals(74, auto.height)
        assertEquals(74, requireNotNull(auto.mushroom).row.height)
    }

    @Test fun aTemplateCardInEachOfItsLayouts() {
        highAs(56f, template(""""primary": "One", "secondary": "Two", "icon": "mdi:sofa""""))
        highAs(56f, template(""""primary": "One""""))
        highAs(56f, template(""""icon": "mdi:sofa""""))
        // `.vertical`: 10 px over and under, 10 between the icon and the lines of 22.4 and 14.4 px.
        highAs(102.8f, template(""""vertical": true, "primary": "One", "secondary": "Two", "icon": "mdi:sofa""""))
        highAs(88.4f, template(""""layout": "vertical", "primary": "One", "icon": "mdi:sofa""""))
        highAs(80.4f, template(""""vertical": true, "secondary": "Two", "icon": "mdi:sofa""""))
        highAs(56f, template(""""vertical": true, "icon": "mdi:sofa""""))
        highAs(56.8f, template(""""vertical": true, "primary": "One", "secondary": "Two""""))
        highAs(56f, template(""""vertical": true, "primary": "One""""))
        // `fill_container` is no option of it, and changes nothing.
        highAs(56f, template(""""primary": "One", "fill_container": true"""))
    }

    @Test fun aTemplateCardsLinesOfText() {
        // `.content:has(.multiline)`: 10 px over and under the lines, never less than the 56.
        highAs(56.8f, template(""""primary": "One", "secondary": "Two", "multiline_secondary": true"""))
        highAs(71.2f, template(""""primary": "One", "secondary": "Two\nThree", "multiline_secondary": true, "icon": "mdi:sofa""""))
        highAs(100f, template(""""primary": "One", "secondary": "1\n2\n3\n4", "multiline_secondary": true"""))
        highAs(117.2f, template(""""vertical": true, "primary": "One", "secondary": "Two\nThree", "multiline_secondary": true, "icon": "mdi:sofa""""))
    }

    @Test fun aTemplateCardsFeatures() {
        val slider = """{"type": "light-brightness"}"""
        highAs(56f + 54, template(""""entity": "light.desk", "primary": "One", "features": [$slider]"""))
        highAs(56f + 108, template(""""entity": "light.desk", "primary": "One", "features": [$slider, $slider]"""))
        // `.feature-only`: 12 px all round.
        highAs(12f + 54, template(""""entity": "light.desk", "features": [$slider]"""))
        highAs(56f, template(""""entity": "light.desk", "primary": "One", "features_position": "inline", "features": [$slider]"""))
    }

    @Test fun anEntityCardInEachOfItsLayouts() {
        fun entity(rest: String) = """{"type": "custom:mushroom-entity-card", "entity": "light.desk"$rest}"""
        highAs(56f, entity(""))
        highAs(56f, entity(""", "fill_container": true"""))
        highAs(102f, entity(""", "layout": "vertical""""))
        highAs(56f, entity(""", "hide_state": true"""))
        highAs(86f, entity(""", "hide_state": true, "layout": "vertical""""))
        val sizes = mapOf("mush-spacing" to "7px", "mush-icon-size" to "27px", "mush-card-primary-line-height" to "19px", "mush-card-secondary-line-height" to "13px")
        // The lines' 32 px are more than the icon's 27.
        highAs(46f, entity(""), sizes)
        highAs(80f, entity(""", "layout": "vertical""""), sizes)
    }

    @Test fun aTitleCardsLines() {
        fun title(rest: String) = """{"type": "custom:mushroom-title-card", $rest}"""
        // `--title-padding: 24px 12px 8px`, lines of 32 and 24 px, `--title-spacing: 8px` between them alone.
        highAs(96f, title(""""title": "Hall", "subtitle": "Upstairs""""), bordered = false)
        highAs(64f, title(""""title": "Hall""""), bordered = false)
        highAs(56f, title(""""subtitle": "Upstairs""""), bordered = false)
        highAs(120f, title(""""title": "Hall", "subtitle": "Up\nstairs""""), bordered = false)
        // With the arrow of a tap action too.
        val tap = """{"action": "navigate", "navigation_path": "/hall"}"""
        highAs(120f, title(""""title": "Hall", "title_tap_action": $tap, "subtitle": "Up\nstairs", "subtitle_tap_action": $tap"""), bordered = false)
        highAs(79f, title(""""title": "Hall", "subtitle": "Upstairs""""),
            mapOf("mush-title-padding" to "13px 5px 7px", "mush-title-spacing" to "3px"), bordered = false)
    }

    /** The second line of a title starts where it does in CSS, rounded once. */
    @Test fun aSubtitleStandsUnderItsTitle() {
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            val card = build(ctx, """{"type": "custom:mushroom-title-card", "title": "Hall", "subtitle": "Upstairs"}""") as ViewGroup
            card.lay((324 * ctx.dp).toInt())
            assertEquals("$dpi dpi", ExactOrigin.roundHalfUp(24.0 * ctx.dp), card.getChildAt(0).top)
            assertEquals("$dpi dpi", ExactOrigin.roundHalfUp((24 + 32 + 8.0) * ctx.dp), card.getChildAt(1).top)
        }
    }

    /** Nothing is kept: another width wraps the text again, and a template's new text or none counts at the next measure. */
    @Test fun theHeightFollowsTheWidthAndTheTemplate() {
        val ctx = at(420)
        fun css(card: View) = ((card as ExactHeight).exactHeightPx - border(ctx.dp)) / ctx.dp
        val card = build(ctx, template(""""primary": "One", "secondary": "{{ text }}", "multiline_secondary": true""")) as TileCardView
        activity.setContentView(card)
        fun say(text: String) { answer!!(text); ShadowLooper.idleMainLooper() }
        say("a few words that need more than a single line in a narrow card")
        card.lay((324 * ctx.dp).toInt())
        val wide = card.mushroom!!.secondary.lineCount
        assertEquals(42.4f + 14.4f * wide, css(card), 0.02f)
        card.lay((150 * ctx.dp).toInt())
        val narrow = card.mushroom!!.secondary.lineCount
        assertTrue("$wide lines, then $narrow", narrow > wide)
        assertEquals(42.4f + 14.4f * narrow, css(card), 0.02f)
        say("short")
        card.lay((150 * ctx.dp).toInt())
        assertEquals(56.8f, css(card), 0.02f)
        say("")
        card.lay((150 * ctx.dp).toInt())
        assertEquals(56f, css(card), 0.02f)
    }

    /** A card_mod height decides instead, as do a sections grid's fixed rows for a vertical card. A missing entity's card is an ordinary one. */
    @Test fun whereTheHeightIsntItsContents() {
        fun exact(ctx: VitroCardContext, json: String) = build(ctx, json).let { it.lay((324 * ctx.dp).toInt()); (it as ExactHeight).exactHeightPx }
        fun mod(css: String) = template(""""primary": "One", "card_mod": {"style": "ha-card { $css }"}""")
        assertTrue(exact(at(420), mod("height: 90px")).isNaN())
        assertTrue(exact(at(420), mod("min-height: 90px")).isNaN())
        assertTrue(exact(at(420), mod("max-height: 40px")).isNaN())
        assertEquals(56 * 2.625f + border(2.625f), exact(at(420), mod("height: 100%")), 0.02f)
        assertEquals((56 + 9) * 2.625f + border(2.625f), exact(at(420), mod("padding: 5px 0 4px")), 0.02f)
        assertTrue(exact(at(420, layout = "grid"), template(""""vertical": true, "primary": "One", "icon": "mdi:sofa"""")).isNaN())
        assertEquals(56 * 2.625f + border(2.625f), exact(at(420), """{"type": "custom:mushroom-entity-card", "entity": "light.gone"}"""), 0.02f)
    }

    /**
     * A stack of unwrapped Mushroom and HA cards adds up and measures each unwrapped card once per pass.
     * Multiline templates use `CssLinesColumn.FromOrigin` and re-measure once when a stack shifts their origin
     * fraction (measured explicitly in [multilineTemplateInStackMeasuresAtMostTwice]).
     */
    @Test fun aStackAddsUpAndMeasuresEachCardOnce() {
        val kinds = listOf(
            template(""""primary": "One", "secondary": "Two", "icon": "mdi:sofa""""),
            template(""""vertical": true, "primary": "One", "secondary": "Two", "icon": "mdi:sofa""""),
            """{"type": "custom:mushroom-entity-card", "entity": "light.desk", "layout": "vertical"}""",
            """{"type": "custom:mushroom-title-card", "title": "Hall", "subtitle": "Upstairs"}""",
            """{"type": "tile", "entity": "light.desk"}""",
            """{"type": "custom:gap-card", "height": 25}""",
        )
        for (dpi in DENSITIES) {
            val ctx = at(dpi)
            val stack = ExactStackColumn(activity)
            val cards = List(40) { build(ctx, kinds[it % kinds.size]) }
            cards.forEach { stack.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            stack.lay((324 * ctx.dp).toInt())
            var top = 0.0
            for ((i, c) in cards.withIndex()) {
                assertEquals("$dpi dpi: card $i", ExactOrigin.roundHalfUp(top), c.top)
                top += (c as ExactHeight).exactHeightPx
                if (c is CardSurface) assertEquals("$dpi dpi: measures of card $i", 1, c.measures)
            }
            assertEquals("$dpi dpi", top.toFloat(), stack.exactHeightPx, 0.1f)
        }
    }

    @Test fun multilineTemplateInStackMeasuresAtMostTwice() {
        for (dpi in listOf(160, 213, 240, 420)) {
            val ctx = at(dpi)
            val stack = ExactStackColumn(activity)
            val spacer = build(ctx, template(""""vertical": true, "primary": "Spacer", "secondary": "On", "icon": "mdi:desk""""))
            val multi = build(ctx, template(""""primary": "Multi", "secondary": "One\nTwo", "multiline_secondary": true, "icon": "mdi:desk"""")) as CardSurface
            stack.addView(spacer, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            stack.addView(multi, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(8f) })
            stack.lay((324 * ctx.dp).toInt())
            // FromOrigin triggers one extra measure inside the stack when the fractional origin changes (2 total).
            assertEquals("$dpi dpi multiline measures", 2, multi.measures)
        }
    }

    private companion object {
        val DENSITIES = listOf(160, 213, 240, 320, 420, 480)
    }
}
