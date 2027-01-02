/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import dev.glassworks.engine.vitro.cards.AnalogClockCardView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.EdgeInsetsDp
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.borderSurface
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `!important` in `card_mod` across shorthands, optional-surface cards, seamless/borderless containers, and shadow sheets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardModImportantTest {
    private val pendingImagesBefore = VitroCardContext.pendingImageLoads.get()

    @After fun imageLoadsSettle() = awaitImageLoads(pendingImagesBefore)

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore = EntityStore(), catalog: ThemeCatalog = ThemeCatalog()) =
        VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(catalog, true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> ({}) },
        )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun styled(view: CardSurface, json: String): CardSurface = view.apply { applyCardMod(card(json)) }

    @Test
    fun marginShorthandImportantBeatsEarlierSideLonghandAndLaterShorthand() {
        val impShorthand = ThemeResolver.parseCardMod("ha-card { margin-top: 20px; margin: 0 !important; }")
        assertEquals(EdgeInsetsDp(0f, 0f, 0f, 0f), impShorthand.marginInsets)

        val impSide = ThemeResolver.parseCardMod("ha-card { margin-top: 20px !important; margin: 0; }")
        assertEquals(EdgeInsetsDp(0f, 20f, 0f, 0f), impSide.marginInsets)

        val laterShorthand = ThemeResolver.parseCardMod("ha-card { margin: 10px; margin-top: 20px; margin: 4px; }")
        assertEquals(EdgeInsetsDp(4f, 4f, 4f, 4f), laterShorthand.marginInsets)

        val autoImp = ThemeResolver.parseCardMod("ha-card { margin-left: 12px; margin: 0 auto !important; }")
        assertEquals(EdgeInsetsDp(0f, 0f, 0f, 0f), autoImp.marginInsets)
    }

    @Test
    fun gapImportantAndOrderCompeteAcrossGapAliases() {
        assertEquals(20f, ThemeResolver.parseCardMod("ha-card { gap: 8px; row-gap: 20px !important; }").gapDp)
        assertEquals(12f, ThemeResolver.parseCardMod("ha-card { row-gap: 20px; gap: 12px !important; }").gapDp)
        assertEquals(16f, ThemeResolver.parseCardMod("ha-card { gap: 8px; row-gap: 16px; }").gapDp)
        assertEquals(14f, ThemeResolver.parseCardMod("ha-card { gap: 8px; grid-gap: 14px !important; row-gap: 20px; }").gapDp)
    }

    @Test
    fun emptyHeightImportantDoesNotClaimHeightImportant() {
        val empty = ThemeResolver.parseCardMod("ha-card { height: !important; }")
        assertFalse(empty.heightImportant)
        assertNull(empty.fixedHeight)

        val valid = ThemeResolver.parseCardMod("ha-card { height: 120px !important; height: 80px; }")
        assertTrue(valid.heightImportant)
        assertEquals("120px", valid.fixedHeight)
    }

    @Test
    fun markdownTextOnlyHonorsImportantAndClassSelectorButRejectsPlain() {
        val ctx = context()
        val plainJson = """{"type":"markdown","text_only":true,"content":"Hi","card_mod":{"style":"ha-card { background: #ff0000; border: 2px solid #0000ff; }"}}"""
        val plain = styled(MarkdownCardView(ctx, card(plainJson)), plainJson)
        assertNull("plain ha-card loses to .text-only", plain.background)
        assertEquals(0, plain.drawnBorderSides[1])

        val impJson = """{"type":"markdown","text_only":true,"content":"Hi","card_mod":{"style":"ha-card { background: #ff0000 !important; border: 2px solid #0000ff !important; }"}}"""
        val imp = styled(MarkdownCardView(ctx, card(impJson)), impJson)
        assertEquals("!important fill beats .text-only", Color.RED, imp.surfaceFill())
        assertTrue("!important border beats .text-only", imp.drawnBorderSides[1] > 0)

        val clsJson = """{"type":"markdown","text_only":true,"content":"Hi","card_mod":{"style":"ha-card.text-only { background: #00aa00; border: 2px solid #0000ff; }"}}"""
        val cls = styled(MarkdownCardView(ctx, card(clsJson)), clsJson)
        assertEquals("ha-card.text-only (0,1,1) beats .text-only (0,1,0)", Color.rgb(0, 170, 0), cls.surfaceFill())
        assertTrue("ha-card.text-only border beats .text-only", cls.drawnBorderSides[1] > 0)

        val themePlain = ThemeCatalog(
            defaultTheme = "t",
            themes = mapOf("t" to ThemeCatalog.ThemeDefinition(base = mapOf("card-mod-theme" to "t", "card-mod-card" to "ha-card { background: #112233; }"))),
        )
        val bareJson = """{"type":"markdown","text_only":true,"content":"Hi"}"""
        val fromPlainTheme = styled(MarkdownCardView(context(catalog = themePlain), card(bareJson)), bareJson)
        assertNull("plain theme card-mod-card loses to .text-only", fromPlainTheme.background)

        val themeImp = ThemeCatalog(
            defaultTheme = "t",
            themes = mapOf("t" to ThemeCatalog.ThemeDefinition(base = mapOf("card-mod-theme" to "t", "card-mod-card" to "ha-card { background: #112233 !important; }"))),
        )
        val fromImpTheme = styled(MarkdownCardView(context(catalog = themeImp), card(bareJson)), bareJson)
        assertEquals("!important theme card-mod-card beats .text-only", Color.rgb(0x11, 0x22, 0x33), fromImpTheme.surfaceFill())
    }

    @Test
    fun optionalSurfaceCardsHonorImportantOverTheirOwnReset() {
        val store = EntityStore().apply {
            putLocal(EntityState("media_player.desk", "playing", mapOf("friendly_name" to "Desk")))
        }
        val ctx = context(store)

        val clockPlainJson = """{"type":"clock","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000; }"}}"""
        assertNull("digital clock plain loses", styled(ClockCardView(ctx, card(clockPlainJson)), clockPlainJson).background)
        val clockImpJson = """{"type":"clock","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; border: 2px solid #0000ff !important; }"}}"""
        val clockImp = styled(ClockCardView(ctx, card(clockImpJson)), clockImpJson)
        assertEquals("digital clock !important wins", Color.RED, clockImp.surfaceFill())
        assertTrue(clockImp.drawnBorderSides[1] > 0)
        val clockClsJson = """{"type":"clock","no_background":true,"card_mod":{"style":"ha-card.no-background { background: #00aa00; }"}}"""
        assertEquals("digital clock ha-card.no-background wins", Color.rgb(0, 170, 0), styled(ClockCardView(ctx, card(clockClsJson)), clockClsJson).surfaceFill())

        val analogPlainJson = """{"type":"clock","clock_style":"analog","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000; }"}}"""
        assertNull("analog clock plain loses", styled(AnalogClockCardView(ctx, card(analogPlainJson)), analogPlainJson).background)
        val analogImpJson = """{"type":"clock","clock_style":"analog","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; }"}}"""
        assertEquals("analog clock !important wins", Color.RED, styled(AnalogClockCardView(ctx, card(analogImpJson)), analogImpJson).surfaceFill())

        val datePlainJson = """{"type":"date","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000; }"}}"""
        assertNull("date plain loses", styled(DateCardView(ctx, card(datePlainJson)), datePlainJson).background)
        val dateImpJson = """{"type":"date","no_background":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; }"}}"""
        assertEquals("date !important wins", Color.RED, styled(DateCardView(ctx, card(dateImpJson)), dateImpJson).surfaceFill())

        val emptyPlainJson = """{"type":"empty-state","icon":"mdi:home","content_only":true,"card_mod":{"style":"ha-card { background: #ff0000; }"}}"""
        assertNull("empty-state plain loses", styled(EmptyStateCardView(ctx, card(emptyPlainJson)), emptyPlainJson).background)
        val emptyImpJson = """{"type":"empty-state","icon":"mdi:home","content_only":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; }"}}"""
        assertEquals("empty-state !important wins", Color.RED, styled(EmptyStateCardView(ctx, card(emptyImpJson)), emptyImpJson).surfaceFill())

        val iframeClsJson = """{"type":"iframe","url":"http://192.0.2.20/p","hide_background":true,"card_mod":{"style":"ha-card.hide-background { background: #ff0000; }"}}"""
        assertNull("iframe ha-card.hide-background loses to adopted sheet", styled(IframeCardView(ctx, card(iframeClsJson)), iframeClsJson).background)
        val iframeImpJson = """{"type":"iframe","url":"http://192.0.2.20/p","hide_background":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; }"}}"""
        assertEquals("iframe !important wins", Color.RED, styled(IframeCardView(ctx, card(iframeImpJson)), iframeImpJson).surfaceFill())

        val mmpPlainJson = """{"type":"custom:mini-media-player","entity":"media_player.desk","group":true,"card_mod":{"style":"ha-card { background: #ff0000; border: 2px solid #0000ff; }"}}"""
        assertNull("mini-media-player group plain loses", styled(MiniMediaPlayerCardView(ctx, card(mmpPlainJson)), mmpPlainJson).background)
        val mmpImpJson = """{"type":"custom:mini-media-player","entity":"media_player.desk","group":true,"card_mod":{"style":"ha-card { background: #ff0000 !important; border: 2px solid #0000ff !important; }"}}"""
        val mmpImp = styled(MiniMediaPlayerCardView(ctx, card(mmpImpJson)), mmpImpJson)
        assertEquals("mini-media-player group !important wins", Color.RED, mmpImp.surfaceFill())
        assertTrue(mmpImp.drawnBorderSides[1] > 0)
    }

    @Test
    fun seamlessAndBorderlessContainersHonorImportantBackgroundRadiusAndShadow() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "Lamp")))
        }
        val ctx = context(store)

        val plainJson = """{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { background: #ff0000; border-radius: 20px; box-shadow: inset 0 0 0 6px #0000ff; }"}}"""
        val plainSeamless = styled(TileCardView(ctx, card(plainJson)), plainJson).apply { makeSeamless() }
        assertEquals("plain fill cleared by stack-in-card", Color.TRANSPARENT, plainSeamless.surfaceFill())
        assertEquals("plain radius cleared by stack-in-card", 0f, (plainSeamless.background as HaCardDrawable).cornerRadius)
        assertNull("plain inset shadow cleared by stack-in-card", plainSeamless.borderSurface?.insetShadows)

        val impJson = """{"type":"tile","entity":"light.a","card_mod":{"style":"ha-card { background: #ff0000 !important; border-radius: 20px !important; box-shadow: inset 0 0 0 6px #0000ff !important; }"}}"""
        val impSeamless = styled(TileCardView(ctx, card(impJson)), impJson).apply { makeSeamless() }
        assertEquals("!important fill beats stack-in-card", Color.RED, impSeamless.surfaceFill())
        assertTrue("!important radius beats stack-in-card", (impSeamless.background as HaCardDrawable).cornerRadius > 0f)
        assertNotNull("!important inset shadow beats stack-in-card", impSeamless.borderSurface?.insetShadows)

        val plainBorderless = styled(TileCardView(ctx, card(plainJson)), plainJson).apply { makeBorderless() }
        assertNull("plain inset shadow cleared by vertical-stack-in-card", plainBorderless.borderSurface?.insetShadows)

        val impBorderless = styled(TileCardView(ctx, card(impJson)), impJson).apply { makeBorderless() }
        assertNotNull("!important inset shadow beats vertical-stack-in-card", impBorderless.borderSurface?.insetShadows)
    }

    @Test
    fun markdownAndClockShadowSheetsEmitNoImportantGapNote() {
        val md = CardCompat.check(card("""{"type":"markdown","content":"## Hi","card_mod":{"style":{"ha-markdown$":"h2 { color: #ff0000 !important; }"}}}"""))
        assertTrue(md.notes.toString(), md.notes.none { "!important" in it })
        val clk = CardCompat.check(card("""{"type":"clock","no_background":true,"card_mod":{"style":{"hui-clock-card-digital$":".time-parts { color: #fde047 !important; }"}}}"""))
        assertTrue(clk.notes.toString(), clk.notes.none { "!important" in it })
    }
}
