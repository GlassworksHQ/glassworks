/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.Backdrop
import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The island page, byte for byte: three pages that between them take every part the page is built from (a resource of
 * each kind, an inline module with `</script` in it, a plain card_mod style, HA's config, user and storage, a grid slot,
 * a stack's backdrop, a full-viewport island, a held clock and a right-to-left language), each compared with the copy
 * in `src/test/resources/dev/glassworks/engine/vitro/island-golden/`.
 *
 * The goldens were captured from the page as it was built in one Kotlin string, before its scripts moved to resources
 * (`src/main/resources/dev/glassworks/engine/vitro/island/`): the page's JavaScript and HTML are the same bytes since.
 * A change to the page changes them on purpose: regenerate them and review the diff.
 *
 *     ./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageGoldenTest*' -Ps1RegenGolden=true
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandPageGoldenTest {

    private val locale = HaLocale.current

    /**
     * The page's global inputs as a fresh process has them: HA's strings and display data none (the goldens name the
     * strings file of `{}`), the clock running and the locale the default. Another test in the same sandbox can leave any
     * of them behind, and the three pages would then differ for a reason that isn't theirs.
     */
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

    private fun ctx(dark: Boolean, resources: List<LovelaceResource> = emptyList(), seed: JSONObject? = null) = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), dark),
        resources = resources,
        accessToken = { "made-up-token" },
        haConfig = { JSONObject().put("version", "2026.11.0").put("components", org.json.JSONArray().put("light")) },
        haUser = { JSONObject().put("id", "made-up-user").put("name", "Wall").put("is_admin", true) },
        pageUrl = { "http://homeassistant.local:8123/dashboard-wall/0" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        pageStorage = { seed },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    /** A card with a plain card_mod style, its scripts of every kind (an inline module among them), HA's storage. */
    @Test
    fun aCardWithItsResources() {
        val inline = "export const x = '</script><b>'; customElements.define('acme-inline', class extends HTMLElement {});"
        val resources = listOf(
            LovelaceResource("/hacsfiles/acme/acme-card.js", "module"),
            LovelaceResource("/local/acme.css", "css"),
            LovelaceResource("https://cdn.example.com/old-card.js", "js"),
            LovelaceResource("data:text/javascript;base64," + android.util.Base64.encodeToString(inline.toByteArray(), android.util.Base64.NO_WRAP), "module"),
            LovelaceResource("data:text/javascript,console.log(%22a+b%22)", "module"),
        )
        val seed = JSONObject().put("acme_snooze", """{"h":1}""").put("note", "</script><!--")
        val html = WebIslandCardView.buildIslandHtml(
            ctx(dark = true, resources = resources, seed = seed),
            card("""{"type": "custom:acme-card", "entity": "light.desk", "card_mod": {"style": "ha-card { --acme: 1px; }"}}"""),
            slotId = "s7",
            base = "/__vitro/cap-golden",
            inherited = mapOf("--primary-text-color" to "#fafafa"),
        )
        assertGolden("card.html", html)
    }

    /** A card that fills the view, in the light theme. */
    @Test
    fun aFullViewportIsland() {
        val html = WebIslandCardView.buildIslandHtml(ctx(dark = false), card("""{"type": "custom:acme-panel-card"}"""), fillViewport = true)
        assertGolden("fill.html", html)
    }

    /** A Bubble card in a sections grid's fixed slot, over a stack's fill, with a held clock and a right-to-left language. */
    @Test
    fun aGridSlotWithAHeldClockRightToLeft() {
        VitroClock.freeze(1_764_000_000_000L)
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val c = ctx(dark = true)
        c.viewType = "sections"
        val html = WebIslandCardView.buildIslandHtml(
            c,
            card("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.desk"}"""),
            grid = IslandGrid(120f, rowSize = 2.0, columns = 6),
            backdrop = Backdrop(0xFF223344.toInt(), emptyList()),
        )
        assertGolden("grid-held-rtl.html", html)
    }

    private fun assertGolden(name: String, actual: String) {
        val path = "dev/glassworks/engine/vitro/island-golden/$name"
        if (System.getProperty("s1.regenGolden") == "true") {
            File(RepoFiles.root, "engines/engine-vitro/src/test/resources/$path").apply { parentFile.mkdirs() }.writeText(actual)
            return
        }
        val golden = javaClass.getResourceAsStream("/$path")?.use { it.readBytes().toString(Charsets.UTF_8) }
        assertNotNull("$name missing; regenerate it (see the class KDoc)", golden)
        if (golden == actual) return
        val at = golden!!.indices.firstOrNull { it >= actual.length || golden[it] != actual[it] } ?: golden.length
        val line = golden.substring(0, at).count { it == '\n' } + 1
        fail(
            "$name differs from its golden at char $at (line $line; lengths ${golden.length} and ${actual.length}):\n" +
                "golden: ${golden.substring(maxOf(0, at - 60), minOf(golden.length, at + 60))}\n" +
                "actual: ${actual.substring(maxOf(0, at - 60), minOf(actual.length, at + 60))}",
        )
    }
}
