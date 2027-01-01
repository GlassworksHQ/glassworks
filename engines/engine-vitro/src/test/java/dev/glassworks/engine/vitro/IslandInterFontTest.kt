/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.WebIslandPage
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.fonts.CssFontFaces
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * An island page draws Inter where Vitro's own native cards draw it ([VitroFonts.usesBundledInter], Android 10 / API
 * 29 up, #1349, #1406, #1404, #1409). Below Android 10, native cards fall back to system Roboto, so islands omit the
 * bundled `@font-face` too: an island and the native card beside it draw the same letters, and on Android 6
 * (GeckoView 144, where `layout.css.font-variations.enabled` is locked off below API 24) islands get real Roboto
 * weights instead of variable Inter stuck at one weight (#1474).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandInterFontTest {

    private val locale = HaLocale.current

    @Before
    fun freshGlobals() {
        HaText.reset()
        HaDisplay.reset()
        VitroClock.reset()
        HaLocale.reset()
    }

    @After
    fun putBack() {
        VitroClock.reset()
        HaLocale.set(locale)
    }

    /** The Vitro Glass theme's font (engines/engine-vitro/src/test/parity/home.json). */
    private val glass = ThemeCatalog(
        defaultTheme = "Vitro Glass",
        themes = mapOf(
            "Vitro Glass" to ThemeCatalog.ThemeDefinition(
                base = mapOf(
                    "ha-font-family-body" to "\"Google Sans\", \"Product Sans\", Inter, system-ui, sans-serif",
                    "primary-font-family" to "\"Google Sans\", \"Product Sans\", Inter, system-ui, sans-serif",
                ),
            ),
        ),
    )

    private fun ctx(resources: List<LovelaceResource> = emptyList()) = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(glass, true),
        resources = resources,
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun goldenFillCtx() = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), false),
        resources = emptyList(),
        accessToken = { "made-up-token" },
        haConfig = { JSONObject().put("version", "2026.11.0").put("components", JSONArray().put("light")) },
        haUser = { JSONObject().put("id", "made-up-user").put("name", "Wall").put("is_admin", true) },
        pageUrl = { "http://homeassistant.local:8123/dashboard-wall/0" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}"""))

    @Test
    @Config(sdk = [29, 34])
    fun theIslandPageDeclaresTheInterVitroBundles() {
        val ctx = ctx()
        assertTrue(VitroFonts.usesBundledInter)
        // Vitro's own cards draw this theme's text in Inter.
        assertEquals(VitroFonts.Face.INTER, VitroFonts.faceFor(ctx.theme))
        val html = WebIslandCardView.buildIslandHtml(ctx, card)
        val origin = "http://127.0.0.1:40000"
        val faces = CssFontFaces.parse(html.substringAfter("<head>").substringBefore("</head>"), "$origin/0123/__vitro/island/s0").faces
        val inter = faces.singleOrNull { it.family == "inter" }
        assertTrue("an @font-face for Inter in the page's head: $faces", inter != null)
        inter!!
        // Every weight of the variable font, upright, from the island server's own path (outside the capability, as
        // the icons: nothing secret), which serves the bundled file.
        assertEquals(100, inter.weightMin)
        assertEquals(900, inter.weightMax)
        assertEquals(false, inter.italic)
        assertEquals(listOf("$origin/__vitro/font/inter.ttf"), inter.supportedUrls)
        // The face is in the document's stylesheet before the rule that sets the page's font, so it is the Inter that
        // `font-family: var(--ha-font-family-body)` finds, in the page and in every card's shadow tree.
        val face = html.indexOf("@font-face { font-family: \"Inter\"")
        val body = html.indexOf("font-family: var(--ha-font-family-body")
        assertTrue("the face ($face) before the body's font ($body)", face in 0 until body)
    }

    @Test
    @Config(sdk = [29, 34])
    fun newerAndroidIslandPageMatchesTheGoldenByteForByte() {
        val golden = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/island-golden/fill.html")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
        assertNotNull("fill.html golden missing", golden)
        val html = WebIslandCardView.buildIslandHtml(
            goldenFillCtx(),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-panel-card"}""")),
            fillViewport = true,
        )
        assertEquals(golden, html)
    }

    @Test
    @Config(sdk = [23, 25, 26, 28])
    fun belowAndroid10TheIslandOmitsBundledInterAndMatchesNativeFallback() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(VitroFonts.usesBundledInter)
        // Native cards on this API fall back to system Roboto for Inter, matching the island.
        assertSame(
            VitroFonts.typeface(app, 400, 14f, fontFamily = "Roboto, sans-serif"),
            VitroFonts.typeface(app, 400, 14f, fontFamily = "Inter, sans-serif"),
        )
        // A theme or card that brings its own Inter via a Lovelace CSS resource keeps its stylesheet link.
        val customCss = LovelaceResource("/local/custom-inter.css", "css")
        val html = WebIslandCardView.buildIslandHtml(ctx(listOf(customCss)), card)
        val origin = "http://127.0.0.1:40000"
        val faces = CssFontFaces.parse(html.substringAfter("<head>").substringBefore("</head>"), "$origin/0123/__vitro/island/s0").faces
        assertTrue("no bundled @font-face for Inter: $faces", faces.none { it.family == "inter" })
        assertFalse("no inter.ttf reference anywhere in island HTML", html.contains("inter.ttf", ignoreCase = true))
        assertFalse("no /__vitro/font/ request anywhere in island HTML", html.contains("/__vitro/font/"))
        // The theme's font stack stays intact so CSS falls through to system-ui (or a card's own Inter).
        assertTrue(html.contains("--ha-font-family-body: \"Google Sans\", \"Product Sans\", Inter, system-ui, sans-serif;"))
        assertTrue(html.contains("font-family: var(--ha-font-family-body, var(--primary-font-family, Roboto, Noto, sans-serif))"))
        assertTrue(html.contains("""<link rel="stylesheet" href="/local/custom-inter.css">"""))

        // And the only difference from the newer Android golden is the omitted @font-face line.
        val golden = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/island-golden/fill.html")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
        assertNotNull("fill.html golden missing", golden)
        val oldFillHtml = WebIslandCardView.buildIslandHtml(
            goldenFillCtx(),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-panel-card"}""")),
            fillViewport = true,
        )
        assertEquals(golden!!.replace("${WebIslandPage.INTER_FONT_FACE}\n", ""), oldFillHtml)
    }
}
