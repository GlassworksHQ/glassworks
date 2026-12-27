/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.theme.ElementThemes
import dev.glassworks.engine.vitro.theme.HaRootVars
import dev.glassworks.engine.vitro.theme.ProfileTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.DashboardThemes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DashboardThemesTest {
    private val catalog = ThemeCatalog(
        themes = (0..8).associate { "View $it" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-border-width" to "${it}px")) } + mapOf(
            "Page" to ThemeCatalog.ThemeDefinition(mapOf("brand" to "#112233", "alias" to "var(--brand)", "invalid" to "red")),
            "Child" to ThemeCatalog.ThemeDefinition(mapOf("brand" to "#abcdef", "invalid" to "var(--missing)", "copy" to "var(--alias)")),
            "Empty" to ThemeCatalog.ThemeDefinition(emptyMap()),
            "Blue" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#123456", "rgb-primary-color" to "1,2,3")),
        ),
    )

    @Test fun anEmptySelectionClearsLocalRulesAndOnlyASpecifiedNameSetsDarkRules() {
        for (dark in listOf(false, true)) {
            val cache = DashboardThemes(catalog, dark, "Page")
            val page = cache.profile
            for (name in listOf(null, "")) assertSame(page, cache.view(name))
            for (name in listOf("Absent", "Empty", "default")) {
                val local = cache.view(name)
                if (dark) {
                    assertEquals("#e1e1e1", local.vars["primary-text-color"])
                    assertTrue("ha-color-focus" in local.localRules)
                    assertEquals("#112233", local.vars["brand"])
                } else assertSame(page, local)
                assertSame(page, cache.view(null))
            }
        }
    }

    @Test fun invalidNamesShadowOuterValuesAndAliasesStayWhereTheyWereDeclared() {
        val cache = DashboardThemes(catalog, false, "Page")
        val child = cache.view("Child")
        assertNull(child.vars["invalid"])
        assertTrue("invalid" in child.localRules)
        assertEquals("#abcdef", child.vars["brand"])
        assertEquals("#112233", child.vars["alias"])
        assertEquals("#112233", child.vars["copy"])
        val vars = mapOf("brand" to "#987654", "invalid" to "green")
        val card = cache.card(child, "Child", vars)
        assertNull(card.vars["invalid"])
        assertEquals("#112233", card.vars["copy"])
        assertSame(card, cache.card(child, "Child", vars.toMap()))
        assertNotSame(card, cache.card(cache.profile, "Child", vars))
        assertNotSame(card, cache.card(child, "Child", emptyMap()))
    }

    @Test fun localInitialMasksAnInheritedValueEvenInsideAFallback() {
        val page = DashboardThemes(catalog, false, "Page").profile
        val local = mapOf("brand" to "initial", "fallback" to "var(--brand, red)", "bad" to "var(--brand)", "alias" to "inherit")
        val theme = ElementThemes.resolve(page, "Local", local, emptyMap())
        assertNull(theme.vars["brand"])
        assertEquals("red", theme.vars["fallback"])
        assertNull(theme.vars["bad"])
        assertEquals("#112233", theme.vars["alias"])
    }

    @Test fun elementDeclarationsAndTheDocumentUseTheSameFrontend() {
        val file = ElementThemes::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/theme/ha-element-vars.json")!!
        val table = file.bufferedReader().use { JSONObject(it.readText()) }
        assertEquals("run node tools/vitro-parity/ha-element-vars.mjs after moving the pin", HaRootVars.frontend, table.getString("frontend"))
    }

    @Test fun declarationsFollowTheReleaseAndRgbIsDerivedOnlyWhenMissing() {
        for (version in listOf("2026.10.4", "2026.11.3", "2026.12.2")) {
            val cat = catalog.copy(haVersion = version)
            for (dark in listOf(false, true)) {
                val local = ElementThemes.rules(cat, dark, "Blue")
                assertEquals("1,2,3", local["rgb-primary-color"])
                assertEquals(!version.startsWith("2026.10"), "ha-picture-border-radius" in local)
                assertEquals(version.startsWith("2026.12"), "ha-content-gutter" in local)
                assertEquals(version.startsWith("2026.12"), "ha-color-primary-40" in local)
                assertEquals(if (dark) "225,225,225" else null, local["rgb-primary-text-color"])
                assertTrue("ha-color-text-disabled" in local)
            }
        }
    }

    @Test fun eightViewsReuseTheirResolutionAndTheNinthEvictsTheLeastRecentlyUsed() {
        val cache = DashboardThemes(catalog, false, "Page")
        val first = List(8) { cache.view("View $it") }
        repeat(2) { for (i in first.indices) assertSame(first[i], cache.view("View $i")) }
        assertSame(first[0], cache.view("View 0"))
        cache.view("View 8")
        assertSame(first[0], cache.view("View 0"))
        assertNotSame(first[1], cache.view("View 1"))
        assertSame(cache.profile, cache.view(null))
        assertTrue(cache.matches(catalog, false, "Page"))
        assertFalse(cache.matches(catalog, true, "Page"))
        assertFalse(cache.matches(catalog, false, "Blue"))
        assertFalse(cache.matches(catalog.copy(haVersion = "2026.10.4"), false, "Page"))
        assertFalse(cache.matches(catalog.copy(profile = ProfileTheme("Page", false)), false, "Page"))
    }

    @Test fun aBackgroundChangeGetsAFreshViewAndTheHeaderKeepsTheProfile() {
        val cache = DashboardThemes(catalog, true, "Page")
        val a = cache.view("Child", "#123456")
        val b = cache.view("Child", "#654321")
        assertNotSame(a, b)
        assertEquals("#654321", b.backgroundCss)
        val image = JSONObject().put("image", "/local/one.png")
        val c = cache.view("Child", image = image)
        assertSame(c, cache.view("Child", image = JSONObject(image.toString())))
        image.put("image", "/local/two.png")
        assertNotSame(c, cache.view("Child", image = image))
        assertSame(a, cache.view("Child", "#123456"))
        assertEquals(ThemeResolver.resolve(catalog, true, "Page"), cache.profile)
    }
}
