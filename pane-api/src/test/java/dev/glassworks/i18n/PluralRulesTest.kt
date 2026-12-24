/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CLDR's plural categories from languages.json. */
class PluralRulesTest {

    @Test
    fun polishHasOneFewAndMany() {
        val got = listOf(0, 1, 2, 4, 5, 11, 12, 14, 21, 22, 25, 102, 112, 122).associateWith { PluralRules.select("pl", it.toLong()) }
        assertEquals(
            mapOf(0 to "many", 1 to "one", 2 to "few", 4 to "few", 5 to "many", 11 to "many", 12 to "many", 14 to "many",
                21 to "many", 22 to "few", 25 to "many", 102 to "few", 112 to "many", 122 to "few"),
            got,
        )
        // A fraction is `other`.
        assertEquals("other", PluralRules.select("pl", 1.5))
    }

    @Test
    fun zeroIsOneInFrenchAndBrazilianPortugueseOnly() {
        assertEquals("one", PluralRules.select("fr", 0))
        assertEquals("one", PluralRules.select("pt-BR", 0))
        for (l in listOf("en", "de", "es", "nl", "it", "sv")) assertEquals(l, "other", PluralRules.select(l, 0))
        // A language not in the table reads its language's rules ("pt" is pt-BR's), else English's.
        assertEquals("one", PluralRules.select("pt", 0))
        assertEquals("one", PluralRules.select("de-CH", 1))
        assertEquals("other", PluralRules.select("ja", 0))
    }

    @Test
    fun manyForAMillionWhereCldrHasIt() {
        for (l in listOf("fr", "es", "it", "pt-BR")) assertEquals(l, "many", PluralRules.select(l, 1_000_000))
        assertEquals("other", PluralRules.select("de", 1_000_000))
        assertEquals("one", PluralRules.select("es", 1.0)) // n = 1: 1.0 is read as 1, as JavaScript's numbers are
        assertEquals("other", PluralRules.select("en", 1.5))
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
    fun englishFirstAndTheNineLanguages() {
        assertEquals(listOf("en", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "sv"), Languages.tags)
        assertEquals("Português (Brasil)", Languages.all.getValue("pt-BR").name)
    }
}
