/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** A module's catalog (test resources: dev/glassworks/i18n/demo/en.json, de.json, pl.json). */
class CatalogTest {
    private val T = Catalog("demo")

    @Before fun setUp() {
        Language.android = { Locale.ENGLISH }
        Language.reset()
    }

    @After fun tearDown() {
        Language.android = { Locale.getDefault() }
        Language.reset()
        Catalog.onMissing = defaultMissing
    }

    @Test
    fun englishByDefault() {
        assertEquals("Hello Ana", T("demo.hello", "name" to "Ana"))
        assertEquals("No steps", T("demo.steps", "n" to 0))
        assertEquals("1 step", T("demo.steps", "n" to 1))
        assertEquals("1,200 steps", T("demo.steps", "n" to 1200))
    }

    @Test
    fun theProfilesLanguageAndBackLive() {
        Language.setProfile("de-CH")
        assertEquals("de", T.language())
        assertEquals("Hallo Ana", T("demo.hello", "name" to "Ana"))
        assertEquals("1.200 Schritte", T("demo.steps", "n" to 1200))
        assertEquals("1,200 steps", T.english("demo.steps", mapOf("n" to 1200)))
        Language.setProfile(null)
        assertEquals("Hello Ana", T("demo.hello", "name" to "Ana"))
    }

    @Test
    fun aKeyTheLanguageLacksOrGetsWrongIsEnglishsWithEnglishRules() {
        Language.setProfile("de")
        assertEquals("Only in English", T("demo.english_only"))
        // de's text doesn't parse: English's, with English's grouping.
        assertEquals("1,200 panels", T("demo.broken_in_de", "n" to 1200))
    }

    @Test
    fun aLanguageTheModuleLacksFallsToAndroidsThenEnglish() {
        // French is one of Glassworks's languages, but this module has no fr.json.
        Language.android = { Locale.forLanguageTag("de-DE") }
        Language.setProfile("fr")
        assertEquals("fr", Language.current)
        assertEquals("de", T.language())
        assertEquals("Hallo Ana", T("demo.hello", "name" to "Ana"))
        Language.android = { Locale.JAPANESE }
        Language.refresh()
        assertEquals("en", T.language())
    }

    @Test
    fun polishPlurals() {
        Language.setProfile("pl")
        assertEquals(listOf("1 krok", "2 kroki", "5 kroków", "22 kroki", "1,5 kroku"),
            listOf(1, 2, 5, 22, 1.5).map { T("demo.steps", "n" to it) })
    }

    @Test
    fun aKeyEnglishLacksFailsATestAndIsTheKeyOnAPanel() {
        assertThrows(IllegalStateException::class.java) { T("demo.nope") }
        val missing = ArrayList<String>()
        Catalog.onMissing = { m, k -> missing += "$m/$k" }
        assertEquals("demo.nope", T("demo.nope"))
        assertEquals(listOf("demo/demo.nope"), missing)
    }

    @Test
    fun onlyRealKeysAreLookedUp() {
        val missing = ArrayList<String>()
        Catalog.onMissing = { _, k -> missing += k }
        assertEquals("toString", T("toString"))
        assertEquals("constructor", T("constructor"))
        assertEquals(listOf("toString", "constructor"), missing)
    }

    @Test
    fun theLanguagesItHas() {
        assertEquals(listOf("en", "de", "pl"), T.languages())
        assertEquals(emptyList<String>(), Catalog("none").languages())
    }

    private companion object {
        val defaultMissing = Catalog.onMissing
    }
}
