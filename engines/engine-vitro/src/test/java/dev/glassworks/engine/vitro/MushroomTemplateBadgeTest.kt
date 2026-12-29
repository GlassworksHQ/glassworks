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
import dev.glassworks.engine.vitro.ui.HaGridLayout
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
        // Avatar-relative badge inset (3 CSS px) and digit baseline (16 CSS px line) measured on
        // GeckoView across all ten densities, plus today's card-relative circle top and baseline on a
        // horizontal content-sized card (1 px border). Where card-relative differs from GeckoView by
        // 1 px (240/360/560 dpi circle from .container's negative border margin), Part B (#4746) removes
        // it once tile vertical geometry comes from one shared function.
        // Entry: dpi -> listOf(avatarBadgeTop, avatarBaseline, cardCircleTop, cardBaseline)
        val expected = mapOf(
            160 to listOf(3, 15, 7, 19),
            213 to listOf(4, 20, 9, 25),
            240 to listOf(5, 22, 11, 28), // GeckoView circle 10 (+1 px for #4746)
            280 to listOf(5, 26, 11, 32), // GeckoView 12 / 33 (-1 px for #4746)
            320 to listOf(6, 30, 14, 38),
            360 to listOf(7, 33, 16, 42), // GeckoView circle 15 (+1 px for #4746)
            420 to listOf(8, 39, 17, 48), // GeckoView 18 / 49 (-1 px for #4746)
            480 to listOf(9, 45, 21, 57),
            520 to listOf(10, 49, 23, 62),
            560 to listOf(11, 52, 25, 66), // GeckoView circle 24 (+1 px for #4746)
        )
        for ((dpi, vals) in expected) {
            val (avTop, avBase, cardTop, cardBase) = vals
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                for (dark in listOf(false, true)) for (language in listOf("en", "he")) {
                    HaLocale.set(FrontendLocale(language = language), notify = false)
                    val ctx = testContext(controller.get(), theme = ThemeResolver.resolve(ThemeCatalog(), dark))
                    checkBadge(ctx, dpi, "2", avTop, avBase, cardTop, cardBase)
                    checkBadge(ctx, dpi, "22", avTop, avBase, cardTop, cardBase)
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
            listOf(420, 18, 49, 18, 19, 36, 67), // GeckoView b4: 18
            listOf(520, 23, 62, 23, 23, 45, 84), // GeckoView hBase: 63, vertical: 46/85
            listOf(560, 25, 66, 25, 25, 49, 90),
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

                if (dpi == 240) {
                    val vIcon = buildGridCard(base, """{"badge_icon":"mdi:home","vertical":true}""", rows = 2)
                    assertEquals("240 dpi vertical icon badge matches text badge", vTop, badgeTop(vIcon))
                    val modCard = buildGridCard(base, """{"badge_text":"2","card_mod":{"style":"ha-card { border-width: 4px; }"}}""", rows = 1)
                    // GeckoView card_mod 4px border circle is 15, baseline 33 (+1 px circle for #4746).
                    assertEquals("240 dpi card_mod 4px border circle", 16, badgeTop(modCard))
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
            assertEquals("0.8rem stays 11.2 CSS px (16.8 px at 1.5x)", 16.8f, largeLabel.textSize, 0.1f)
            // GeckoView shifts the circle to 12 (baseline 30) with taller content; #4746 supplies card-origin snapping.
            assertEquals("240 dpi large theme text circle", 11, badgeTop(largeCard))
            assertEquals("240 dpi large theme text baseline", 28, badgeBaseline(largeCard))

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

    private fun checkBadge(
        ctx: VitroCardContext,
        dpi: Int,
        digits: String,
        expectedAvatarTop: Int,
        expectedAvatarBaseline: Int,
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
            assertEquals(case, expectedAvatarTop, badge.top)
            assertEquals(case, expectedAvatarBaseline, badge.top + label.top + label.baseline)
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
        card.layoutParams = lp
        val wPx = ctx.px(324f)
        val hPx = lp.fixedHeight ?: ctx.px(heightCss)
        card.measure(MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY))
        card.layout(0, 0, wPx, hPx)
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
