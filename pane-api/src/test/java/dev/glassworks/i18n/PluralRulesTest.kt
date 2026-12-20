package dev.glassworks.i18n

import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CLDR's plural categories from languages.json. */
class PluralRulesTest {

    @Test
    fun englishRulesApplyToEveryLanguage() {
        assertEquals("other", PluralRules.select("en", 0))
        assertEquals("one", PluralRules.select("en", 1))
        assertEquals("other", PluralRules.select("en", 1.5))
        assertEquals("other", PluralRules.select("en", 1_000_000))
        // A language not in the table reads English's rules.
        assertEquals("one", PluralRules.select("ja", 1))
        assertEquals("other", PluralRules.select("ja", 0))
    }

    @Test
    fun eachLanguagesCountsAreWhatTheRulesGiveACount() {
        for ((tag, info) in Languages.all) {
            val reached = (0L..999L).map { PluralRules.select(tag, it) }.toSet() + "other"
            assertEquals("$tag: languages.json `counts`", reached, info.counts)
            assertTrue("$tag: `counts` within its categories", info.categories.containsAll(info.counts))
        }
    }

    /** Vitro's locale tables hold the categories of 0 to 199 as browsers' Intl.PluralRules gave them. */
    @Test
    fun theRulesAgreeWithTheBrowsersCaptures() {
        val code = mapOf('z' to "zero", '1' to "one", '2' to "two", 'f' to "few", 'm' to "many", 'o' to "other")
        for (tag in Languages.tags) {
            val table = JSONObject(RepoFiles.file("engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale/$tag.json").readText())
            val captured = table.getString("plural")
            for (n in 0 until minOf(200, captured.length)) {
                assertEquals("$tag: $n", code.getValue(captured[n]), PluralRules.select(tag, n.toLong()))
            }
        }
    }

    @Test
    fun englishIsTheOnlyLanguage() {
        assertEquals(listOf("en"), Languages.tags)
        assertEquals("English", Languages.all.getValue("en").name)
    }
}
