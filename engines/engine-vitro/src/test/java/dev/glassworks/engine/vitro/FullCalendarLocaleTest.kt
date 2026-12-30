/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.FullCalendarLocale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FullCalendar's words in HA's calendar card: its locales, picked by HA's language as FullCalendar 7.1.5 picks them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FullCalendarLocaleTest {
    private val english = FullCalendarLocale.Words("All-day", "No events to display")

    @Test
    fun germanAndFrenchAreTranslated() {
        assertEquals(FullCalendarLocale.Words("Ganztägig", "Keine Ereignisse anzuzeigen", moreLinkTemplate = "+ weitere {n}"), FullCalendarLocale.of("de"))
        // French's "Toute la\njournée" is two lines in the week grid; the list's time cell runs it on one.
        assertEquals(FullCalendarLocale.Words("Toute la journée", "Aucun évènement à afficher", "en plus"), FullCalendarLocale.of("fr"))
        assertEquals("נוספים", FullCalendarLocale.of("he").moreLink)
        assertEquals("أخرى", FullCalendarLocale.of("ar").moreLink)
    }

    @Test
    fun functionMoreLinkLocalesFormatCountFromTemplates() {
        assertEquals("+ weitere 2", FullCalendarLocale.of("de").moreLinkText(2))
        assertEquals("+2 بیشتر", FullCalendarLocale.of("fa").moreLinkText(2))
        assertEquals("他 2 件", FullCalendarLocale.of("ja").moreLinkText(2))
        assertEquals("mais +2", FullCalendarLocale.of("pt-BR").moreLinkText(2))
        assertEquals("+2개 더보기", FullCalendarLocale.of("ko").moreLinkText(2))
        assertEquals("+ ещё 2", FullCalendarLocale.of("ru").moreLinkText(2))
        assertEquals("+ще 2...", FullCalendarLocale.of("uk").moreLinkText(2))
        assertEquals("+2 أخرى", FullCalendarLocale.of("ar").moreLinkText(2))
        assertEquals("+2 więcej", FullCalendarLocale.of("pl").moreLinkText(2))
        assertEquals("+2 נוספים", FullCalendarLocale.of("he").moreLinkText(2))
        assertEquals("+2 more", FullCalendarLocale.of("en").moreLinkText(2))
    }

    @Test
    fun chineseAndArmenianStayEnglishAsInHa() {
        // FullCalendar has "zh-cn", "zh-tw" and "hy-am"; HA's codes match none of them.
        for (language in listOf("zh-Hans", "zh-Hant", "hy")) {
            assertNull(language, FullCalendarLocale.code(language))
            assertEquals(language, english, FullCalendarLocale.of(language))
        }
    }

    @Test
    fun from202701FiveMoreLanguagesFindTheirWords() {
        fun allDay(language: String, renamed: Boolean) = FullCalendarLocale.of(language, renamed).allDay
        for ((language, before, after) in listOf(
            Triple("hy", "All-day", "Ամբողջ օր"), Triple("ta", "All-day", "நாள் முழுவதும்"), Triple("zh-Hans", "All-day", "全天"),
            Triple("zh-Hant", "All-day", "整天"), Triple("sr", "Cеo dan", "Цео дан"), Triple("sr-Latn", "Cеo dan", "Cеo dan"),
            Triple("de", "Ganztägig", "Ganztägig"),
        )) {
            assertEquals("$language before", before, allDay(language, false))
            assertEquals("$language from 2027.1", after, allDay(language, true))
        }
    }

    @Test
    fun aLanguageFindsItsLongestLowercasePrefix() {
        assertEquals("pt-br", FullCalendarLocale.code("pt-BR"))
        assertEquals("Dia inteiro", FullCalendarLocale.of("pt-BR").allDay)
        assertEquals("es", FullCalendarLocale.code("es-419"))
        // HA's Serbian is Cyrillic, but FullCalendar's "sr" is its Latin one, and "sr-Latn" falls back to it too.
        assertEquals("sr", FullCalendarLocale.code("sr"))
        assertEquals("sr", FullCalendarLocale.code("sr-Latn"))
        // en-GB has a locale that sets neither word, so both are English.
        assertEquals("en-gb", FullCalendarLocale.code("en-GB"))
        assertEquals(english, FullCalendarLocale.of("en-GB"))
    }

    @Test
    fun aLocaleWithoutOneWordGetsEnglishForIt() {
        assertEquals(FullCalendarLocale.Words("پۈتۈن كۈن", "No events to display"), FullCalendarLocale.of("ug"))
    }

    @Test
    fun theWordsComeFromThePinnedFrontend() {
        // The parity harness's own release (frontend_pin.py's DEFAULT), the HA release Vitro follows.
        val pin = java.io.File(dev.glassworks.testing.RepoFiles.root, "tools/vitro-parity/frontend_pin.py").readText()
        val release = Regex("^DEFAULT = \"([^\"]+)\"", RegexOption.MULTILINE).find(pin)!!.groupValues[1]
        val frontend = Regex("\"" + Regex.escape(release) + "\": \\(\"([^\"]+)\"").find(pin)!!.groupValues[1]
        assertEquals("run node tools/vitro-parity/fullcalendar-locales.mjs after moving the pin", frontend, FullCalendarLocale.frontend)
    }

    @Test
    fun everyHaLanguageThatFullCalendarDoesNotMatchIsKnown() {
        val text = javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/languages.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }
        val languages = JSONObject(text).getJSONArray("languages").let { a -> (0 until a.length()).map { a.getString(it) } }
        val english = languages.filter { FullCalendarLocale.code(it) == null }.toSet()
        assertEquals(setOf("fy", "ga", "gsw", "hy", "ml", "no", "ta", "te", "ur", "zh-Hans", "zh-Hant"), english)
    }
}
