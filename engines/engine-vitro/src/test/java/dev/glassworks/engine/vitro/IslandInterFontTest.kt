/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.CssFontFaces
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * An island page draws Inter where the theme names it, as Vitro's own cards do (#1349, #1406, #1404, #1409). The Vitro
 * Glass theme's body font is `"Google Sans", "Product Sans", Inter, system-ui, sans-serif`: Vitro bundles Inter and
 * draws its cards in it ([VitroFonts]), and the parity run gives HA's page the same file. Android has no Inter, so an
 * island page that declared none took `system-ui`, Roboto: CI's strips (run 46917921912, `b119`) have the island's
 * "Front Door Lock" 151 device px wide where HA's dump says 108.3 CSS px (162.5), and a layout-card's tile beside the
 * island 7 CSS px to the left, as the island's min-content was Roboto's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandInterFontTest {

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

    private fun ctx() = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(glass, true),
        resources = emptyList(),
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}"""))

    @Test
    fun theIslandPageDeclaresTheInterVitroBundles() {
        val ctx = ctx()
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
}
