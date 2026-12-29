/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomTemplateBadgeTest {
    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    @Test fun digitsOnTheTileBadge() {
        // GeckoView badge circle and digit baseline on a horizontal content-sized card, 1 px border.
        // The border minus the negative margin shifts the circle to floor(dp) + 6 * dp.
        // Entry: dpi -> listOf(cardCircleTop, cardBaseline)
        val expected = mapOf(
            160 to listOf(7, 19),
            213 to listOf(9, 25),
            240 to listOf(10, 28),
            280 to listOf(12, 33),
            320 to listOf(14, 38),
            360 to listOf(16, 42), // Android: 2 + 6 * 2.25 = 15.5. GeckoView: 15.
            420 to listOf(18, 49),
            480 to listOf(21, 57),
            520 to listOf(23, 62),
            560 to listOf(24, 66),
        )
        for ((dpi, vals) in expected) {
            val (cardTop, cardBase) = vals
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                for (dark in listOf(false, true)) for (language in listOf("en", "he")) {
                    HaLocale.set(FrontendLocale(language = language), notify = false)
                    val ctx = testContext(controller.get(), theme = ThemeResolver.resolve(ThemeCatalog(), dark))
                    checkBadge(ctx, dpi, "2", cardTop, cardBase)
                    checkBadge(ctx, dpi, "22", cardTop, cardBase)
                }
            }
        }
    }

    @Test fun iconBadgeBordersAndVerticalLayouts() {
        // HA 20261125.5 hui-grid-section: 2 * 56 + 8 = 120 CSS px. Mushroom 5.3.0 template-card.ts
        // centers a 36 px shape, 2 px gap and ha-tile-info (32 + 2 + 12 * 1.2 = 48.4). The badge
        // starts 3 px inside the icon's 6 px padding: (120 - 86.4) / 2 - 6 + 3 = 13.8 CSS px.
        // At 213 dpi GeckoView draws the circle at round(13.8 * 4/3) = 18 and the digit at 34.
        // Values from the GeckoView captures except where noted. Vitro centers in its Android slot
        // (#4880): at 520 dpi 13.8 * 3.25 rounds to 45, while Gecko's 13.8 * 60/18 gives 46.
        // Entry: listOf(dpi, hGridTop, hGridBase, b0Top, b4Top, vGridTop, vGridBase)
        val gridCases = listOf(
            listOf(213, 9, 25, 9, 9, 18, 34),
            listOf(240, 11, 28, 11, 11, 21, 38),
            listOf(360, 16, 42, 16, 16, 31, 57),
            listOf(420, 18, 49, 18, 18, 36, 67),
            listOf(520, 23, 62, 23, 23, 45, 84), // GeckoView hBase: 63, vertical: 46/85
            listOf(560, 25, 66, 25, 25, 48, 90), // GeckoView vertical: 49/90. Android: 13.8 * 3.5 = 48.3.
        )
        for (row in gridCases) {
            val (dpi, hTop, hBase, b0Top, b4Top) = row
            val vTop = row[5]
            val vBase = row[6]
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val base = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(), dark = true), cardLayout = "grid")
                val iconCard = buildGridCard(base, """{"badge_icon":"mdi:home"}""", rows = 1)
                val textCard = buildGridCard(base, """{"badge_text":"2"}""", rows = 1)
                assertEquals("$dpi dpi icon badge top", hTop, badgeTop(iconCard))
                assertEquals("$dpi dpi icon and text badge share top", badgeTop(iconCard), badgeTop(textCard))
                assertEquals("$dpi dpi grid text baseline", hBase, badgeBaseline(textCard))

                for ((border, wantTop) in listOf("0px" to b0Top, "4px" to b4Top)) {
                    val bTheme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("""{"themes":{"b":{"ha-card-border-width":"$border"}}}""")), dark = true, overrideTheme = "b")
                    val bCtx = testContext(activity, theme = bTheme, cardLayout = "grid")
                    val bIcon = buildGridCard(bCtx, """{"badge_icon":"mdi:home"}""", rows = 1)
                    val bCard = buildGridCard(bCtx, """{"badge_text":"2"}""", rows = 1)
                    assertEquals("$dpi dpi border $border circle", wantTop, badgeTop(bCard))
                    assertEquals("$dpi dpi border $border icon shares top", badgeTop(bCard), badgeTop(bIcon))
                }

                val vCard = buildGridCard(base, """{"badge_text":"2","vertical":true}""", rows = 2)
                assertEquals("$dpi dpi vertical grid circle", vTop, badgeTop(vCard))
                assertEquals("$dpi dpi vertical grid baseline", vBase, badgeBaseline(vCard))
                if (dpi == 213) {
                    // GeckoView's ha-svg-icon is 32 x 32 inside a 48 px shape at 4/3.
                    val views = requireNotNull(vCard.mushroom)
                    assertEquals(64, (views.avatar.parent as View).width)
                    assertEquals(48, views.avatar.width)
                    assertEquals(32, views.icon.width)
                    assertEquals(32, views.icon.height)
                    assertEquals("3 CSS px inside the icon box", 4, (views.avatar.parent as View).width - views.badge.right)
                }

                if (dpi == 240) {
                    val vIcon = buildGridCard(base, """{"badge_icon":"mdi:home","vertical":true}""", rows = 2)
                    assertEquals("240 dpi vertical icon badge matches text badge", vTop, badgeTop(vIcon))
                    val modCard = buildGridCard(base, """{"badge_text":"2","card_mod":{"style":"ha-card { border-width: 4px; }"}}""", rows = 1)
                    assertEquals("240 dpi card_mod 4px border circle", 15, badgeTop(modCard))
                    assertEquals("240 dpi card_mod 4px border baseline", 33, badgeBaseline(modCard))
                }

                if (dpi == 213) {
                    val natCtx = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(), dark = true))
                    val natV = buildNaturalCard(natCtx, """{"badge_text":"2","vertical":true}""")
                    // Natural height leaves the shape at the 10 px padding. GeckoView draws the badge at 9/25.
                    assertEquals("213 dpi natural vertical circle", 9, badgeTop(natV))
                    assertEquals("213 dpi natural vertical baseline", 25, badgeBaseline(natV))
                }
            }
        }
    }

    @Test fun largeThemeTextAndSystemFontScale() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            // HA's ha-tile-badge span uses 0.8rem (root 14 px), unaffected by --ha-font-size-m.
            val largeTheme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("""{"themes":{"big":{"ha-font-size-m":"28px"}}}""")), dark = true, overrideTheme = "big")
            val largeCtx = testContext(activity, theme = largeTheme, cardLayout = "grid")
            val largeCard = buildGridCard(largeCtx, """{"badge_text":"2"}""", rows = 1)
            val largeLabel = badgeLabel(largeCard)
            assertEquals("only the primary grows", 42f, largeCard.mushroom!!.primary.textSize, 0.01f)
            assertEquals("secondary keeps 12 CSS px", 18f, largeCard.mushroom!!.secondary.textSize, 0.01f)
            assertEquals("0.8rem stays 11.2 CSS px (16.8 px at 1.5x)", 16.8f, largeLabel.textSize, 0.1f)
            assertEquals("240 dpi large theme text circle", 12, badgeTop(largeCard))
            assertEquals("240 dpi large theme text baseline", 30, badgeBaseline(largeCard))

            // The root stays 14 CSS px even when the panel doubles Android text.
            val cfg = android.content.res.Configuration(activity.resources.configuration).apply { fontScale = 2f }
            val scaledContext = activity.createConfigurationContext(cfg)
            val scaleCtx = testContext(scaledContext, theme = ThemeResolver.resolve(ThemeCatalog(), dark = true))
            val scaleCard = buildNaturalCard(scaleCtx, """{"badge_text":"2"}""")
            val label = badgeLabel(scaleCard)
            assertEquals(11.2f * scaleCtx.dp, label.textSize, 0.01f)
            assertTrue("fontScale=2 digit fits inside TextView (${label.height} >= ${label.layout.height})", label.height >= label.layout.height)
        }
    }

    @Test fun onlyTheAppliedHeightReplacesTheSlotWhenPositioningBadges() {
        RuntimeEnvironment.setQualifiers("+160dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val ctx = testContext(controller.get(), theme = ThemeResolver.resolve(ThemeCatalog(), dark = true), cardLayout = "grid")
            fun inSlot(css: String) = buildGridCard(ctx, """{"badge_text":"2","card_mod":{"style":"ha-card { $css }"}}""", rows = 2)
            fun top(css: String): Int {
                val card = inSlot(css)
                assertEquals(css, 120, card.measuredHeight)
                (card.layoutParams as HaGridLayout.LayoutParams).originFractionY = 0.4f
                card.layOutFromOriginY()
                return badgeTop(card)
            }
            // Only the 120.4 px height rounds to the allocated slot and survives min-height.
            // Its extra 0.2 px at the center takes the badge from 39.4 to 39.6.
            assertEquals(40, top("height: 120.4px;"))
            assertEquals(39, top("height: 120.4px; min-height: 121px;"))
            assertEquals(39, top("height: 200px;"))
        }
    }

    @Test fun badgeSnapsWithFractionalCardTop() {
        RuntimeEnvironment.setQualifiers("+240dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val ctx = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(), dark = true))
            val json = JSONObject("""{"type":"custom:mushroom-template-card","icon":"mdi:mailbox","primary":"Mail","secondary":"Letters","badge_text":"2","badge_color":"red"}""")
            val card = TileCardView(ctx, LovelaceParser.parseCard(json))
            val above = object : View(activity), ExactHeight {
                var exact = 86f
                override val exactHeightPx get() = exact
                override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(exact))
            }
            val stack = ExactStackColumn(activity).apply {
                addView(above, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(card, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            fun lay() {
                ShadowLooper.idleMainLooper()
                stack.measure(MeasureSpec.makeMeasureSpec(486, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                stack.layout(0, 0, 486, stack.measuredHeight)
            }
            // At 1.5x the circle begins at 10 px and the baseline at 27.5 px. Moving the card
            // up half a pixel changes only the baseline. The circle still snaps from 9.5 to 10.
            lay()
            assertEquals(86, card.top)
            assertEquals(10, badgeTop(card))
            assertEquals(28, badgeBaseline(card))
            above.exact = 85.5f
            above.requestLayout()
            lay()
            assertEquals(86, card.top)
            assertEquals(10, badgeTop(card))
            assertEquals(27, badgeBaseline(card))
        }
    }

    @Test fun mushroomTemplateClipsLabelsToExactInfoBox() {
        fun inkRows(v: View, draw: (android.graphics.Canvas) -> Unit): IntRange {
            val bmp = android.graphics.Bitmap.createBitmap(v.width.coerceAtLeast(1), (v.height + 8).coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
            draw(android.graphics.Canvas(bmp))
            var first = -1
            var last = -1
            for (y in 0 until bmp.height) {
                for (x in 0 until bmp.width) {
                    if (android.graphics.Color.alpha(bmp.getPixel(x, y)) != 0) {
                        if (first < 0) first = y
                        last = y
                        break
                    }
                }
            }
            return first..last
        }
        fun check(dpi: Int, vertical: Boolean, expectClippedBottom: Boolean) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                val ctx = testContext(activity, theme = ThemeResolver.resolve(ThemeCatalog(), dark = true))
                val card = buildNaturalCard(ctx, """{"primary":"Living room","secondary":"Playing","vertical":$vertical}""", width = 300)
                val m = requireNotNull(card.mushroom)
                m.primary.visibility = View.INVISIBLE
                val group = m.secondary.parent as View
                val actual = inkRows(group) { group.draw(it) }
                val unclipped = inkRows(group) {
                    val y = m.secondary.top + m.secondary.translationY + m.secondary.baseline
                    it.translate(m.secondary.left.toFloat(), y - m.secondary.layout.getLineBaseline(0))
                    m.secondary.layout.draw(it)
                }
                val id = "$dpi dpi vertical=$vertical"
                assertTrue(id, actual.first >= 0)
                if (expectClippedBottom) {
                    // At 1x the horizontal info box spans [9.6, 46.4), snapped to [10, 46).
                    assertEquals(id, 35, actual.last)
                    assertTrue(id, unclipped.last >= 36)
                } else {
                    assertEquals(id, unclipped.last, actual.last)
                }
                assertEquals("$id outline", null, OutlineClip.needsClip(card))
            }
        }
        // Measured in GeckoView (rtl-quick-measurements.md): 160 dpi horizontal 56 px clips Playing's bottom row,
        // 160 dpi vertical shows it, 240 dpi horizontal shows it.
        check(160, vertical = false, expectClippedBottom = true)
        check(160, vertical = true, expectClippedBottom = false)
        check(240, vertical = false, expectClippedBottom = false)
    }

    private fun checkBadge(
        ctx: VitroCardContext,
        dpi: Int,
        digits: String,
        expectedCardTop: Int,
        expectedCardBaseline: Int,
    ) {
        val widths = if (dpi == 213 || dpi == 240) listOf(150, 324, 498, 672) else listOf(324)
        for (width in widths) {
            val card = buildNaturalCard(ctx, """{"badge_text":"$digits"}""", width = width)
            val badge = card.mushroom!!.badge
            val label = badgeLabel(card)
            val case = "$dpi dpi, dark=${ctx.theme.dark}, $digits, width=$width"
            assertEquals(case, View.VISIBLE, badge.visibility)
            assertEquals(case, digits, label.text.toString())
            assertEquals(case, expectedCardTop, badgeTop(card))
            assertEquals(case, expectedCardBaseline, badgeBaseline(card))
        }
    }

    private fun buildNaturalCard(ctx: VitroCardContext, extraJson: String, width: Int = 324): TileCardView {
        val json = JSONObject("""{"type":"custom:mushroom-template-card","icon":"mdi:mailbox","primary":"Mail","secondary":"Letters waiting","badge_color":"red"}""")
        val extra = JSONObject(extraJson)
        for (k in extra.keys()) json.put(k, extra.get(k))
        val card = TileCardView(ctx, LovelaceParser.parseCard(json))
        ShadowLooper.idleMainLooper()
        val px = ctx.px(width.toFloat())
        card.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        card.layout(0, 0, px, card.measuredHeight)
        return card
    }

    private fun buildGridCard(ctx: VitroCardContext, extraJson: String, rows: Int): TileCardView {
        val json = JSONObject("""{"type":"custom:mushroom-template-card","icon":"mdi:mailbox","primary":"Mail","secondary":"Letters waiting","badge_color":"red"}""")
        val extra = JSONObject(extraJson)
        for (k in extra.keys()) json.put(k, extra.get(k))
        val parsed = LovelaceParser.parseCard(json)
        val card = TileCardView(ctx, parsed)
        if (parsed.raw.has("card_mod")) card.applyCardMod(parsed)
        ShadowLooper.idleMainLooper()
        val heightCss = rows * 64f - 8f
        val lp = HaGridLayout.LayoutParams.slot(6, heightCss, ctx.dp, rows, full = false)
        // Let the grid supply its fractional slot height as well as the snapped drawing bounds.
        val gap = ctx.px(8f)
        val grid = HaGridLayout(ctx.context, 6, gap, gap, stretch = true)
        grid.addView(card, lp)
        grid.measure(MeasureSpec.makeMeasureSpec(ctx.px(324f), MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        assertEquals(heightCss * ctx.dp, lp.exactHeightPx, 0f)
        return card
    }

    private fun badgeLabel(card: TileCardView): TextView =
        (0 until card.mushroom!!.badge.childCount).map { card.mushroom!!.badge.getChildAt(it) }.filterIsInstance<TextView>().single()

    private fun badgeTop(card: TileCardView): Int = GeckoSnap.topIn(card.mushroom!!.badge, card)

    private fun badgeBaseline(card: TileCardView): Int {
        val label = badgeLabel(card)
        return badgeTop(card) + label.top + label.baseline
    }
}
