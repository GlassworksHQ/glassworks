/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What an island page puts inside its bridge module (`<script type="module">`): a card's config, HA's config and user,
 * the theme's name, the card's tag. A string in one that holds `<!--<script` put the HTML parser in its double-escaped
 * state, where the module's own `</script>` no longer ends it: the page (the one that holds the token) broke. Every
 * `<` in them is `\u003c` now, as the base already was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandScriptEscapeTest {
    private fun ctx() = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), false),
        resources = emptyList(),
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val hostile = "<!--<script>alert(1)</script>\u2028\u2029"

    @Test
    fun aConfigStringCantEndOrEscapeTheBridgeModule() {
        val card = LovelaceParser.parseCard(
            JSONObject().put("type", "custom:hostile-card").put("name", hostile).put("entity", "light.kitchen"),
        )
        val html = WebIslandCardView.buildIslandHtml(ctx(), card)
        val module = html.substringAfterLast("<script type=\"module\">")
        val body = module.substringBefore("</script>")
        // The module runs to its own end: nothing in the config ends it or opens a comment the parser reads.
        assertFalse("no `<!--` in the module", "<!--" in body)
        assertFalse("no `<script` in the module", body.contains("<script", ignoreCase = true))
        assertEquals("one end tag, the module's own", "</body>", module.substringAfter("</script>").trim().lines().first())
        assertFalse("no raw U+2028/U+2029", body.contains('\u2028') || body.contains('\u2029'))
        // The config still reads the same once JavaScript parses the string.
        assertTrue(body.contains("\\u003c!--\\u003cscript>alert(1)\\u003c"))
    }

    @Test
    fun scriptSafeEscapesOnlyWhatEndsAScriptOrALine() {
        val json = JSONObject().put("a", hostile).toString()
        val safe = dev.glassworks.engine.vitro.cards.WebIslandPage.scriptSafe(json)
        assertFalse(safe.contains('<') || safe.contains('\u2028') || safe.contains('\u2029'))
        assertEquals(hostile, JSONObject(safe).getString("a"))
    }
}
