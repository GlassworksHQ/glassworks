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
    fun aKeyTheLanguageLacksOrGetsWrongIsEnglishsWithEnglishRules() {
        Language.setProfile("de")
        assertEquals("Only in English", T("demo.english_only"))
        // de's text doesn't parse: English's, with English's grouping.
        assertEquals("1,200 panels", T("demo.broken_in_de", "n" to 1200))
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
        assertEquals(listOf("en"), T.languages())
        assertEquals(emptyList<String>(), Catalog("none").languages())
    }

    private companion object {
        val defaultMissing = Catalog.onMissing
    }
}
