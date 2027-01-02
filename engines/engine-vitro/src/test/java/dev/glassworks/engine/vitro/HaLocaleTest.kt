/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaFormat.NumberOptions
import dev.glassworks.engine.vitro.data.HaIntl
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.TableIntlSource
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.TimeZone

/** `newer-en.json`: the English of keys that came with a release after the pinned frontend's, by that release. */
internal fun newerWords() = JSONObject(HaLocaleTest::class.java.getResource("locale/newer-en.json")!!.readText())

/** `older-en.json`: the English of keys the pinned frontend dropped, by the last release that has them. */
internal fun olderWords() = JSONObject(HaLocaleTest::class.java.getResource("locale/older-en.json")!!.readText())

/**
 * Vitro's text, numbers, dates and times follow the signed-in HA user's profile the way HA frontend 2026.11 does
 * (claim 4d of the exp/vitro review). The expected strings follow HA's Intl options. The locale generator uses
 * Chromium and, for Hebrew relative times, Node's newer CLDR patterns to match GeckoView (#3115).
 */
class HaLocaleTest {
    private val utc = TimeZone.getTimeZone("UTC")
    // 2023-01-05 21:07:03 UTC, a Thursday.
    private val evening = java.util.GregorianCalendar(utc).apply { clear(); set(2023, 0, 5, 21, 7, 3) }.timeInMillis
    private val savedDevice = HaLocale.deviceLocale
    private val savedZone = HaLocale.deviceTimeZone

    @Before fun setUp() {
        HaLocale.deviceLocale = { Locale.US }
        HaLocale.deviceTimeZone = { utc }
        HaLocale.reset()
        HaDisplay.reset()
    }

    /** HA's strings for [language] (the tests' copy of the pinned frontend's), as HaFrontend installs them. */
    private fun strings(language: String): Map<String, String> {
        val o = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-$language.json")!!.readBytes().toString(Charsets.UTF_8))
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    private fun installStrings(language: String) = HaText.install(language, strings(language))

    @After fun tearDown() {
        HaText.reset()
        HaLocale.deviceLocale = savedDevice
        HaLocale.deviceTimeZone = savedZone
        HaLocale.reset()
        HaDisplay.reset()
    }

    @Test fun theDeviceZoneIsReadOnceAndReplacedWhenTheDeviceSaysItChanged() {
        HaLocale.deviceTimeZone = savedZone
        HaLocale.deviceZoneChanged(null)
        // TimeZone.getDefault() copies the zone every time: it's read once and kept.
        val first = HaLocale.deviceTimeZone()
        org.junit.Assert.assertSame(first, HaLocale.deviceTimeZone())
        // The device's broadcast names the new zone.
        HaLocale.deviceZoneChanged("Asia/Tokyo")
        assertEquals("Asia/Tokyo", HaLocale.deviceTimeZone().id)
        // One that doesn't: the device's default, read afresh.
        HaLocale.deviceZoneChanged(null)
        assertEquals(TimeZone.getDefault().id, HaLocale.deviceTimeZone().id)
    }

    /** `TimeZone.getTimeZone` copies the zone every time, and every date and time shown asks (#3889). */
    @Test fun homeAssistantsZoneIsReadOnceAndReplacedWhenItChanges() {
        val local = locale(zone = "local")
        val server = locale(zone = "server")
        // Not known yet: the panel's.
        org.junit.Assert.assertSame(utc, HaLocale.timeZone(server))

        HaLocale.applyConfig(JSONObject().put("time_zone", "America/New_York"))
        val newYork = HaLocale.timeZone(server)
        assertEquals("America/New_York", newYork.id)
        org.junit.Assert.assertSame(newYork, HaLocale.timeZone(server))
        // What the panel's own zone writes isn't Home Assistant's, however often either is asked.
        org.junit.Assert.assertSame(utc, HaLocale.timeZone(local))
        assertEquals("21:07 16:07", listOf(local, server).joinToString(" ") { HaFormat.formatTime24h(evening, it) })

        // Home Assistant's settings name another one: the next date is written in it.
        HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
        assertEquals("Asia/Tokyo", HaLocale.timeZone(server).id)
        assertEquals("06:07", HaFormat.formatTime24h(evening, server))

        // Another connection: nothing of the last one's.
        HaLocale.reset()
        org.junit.Assert.assertSame(utc, HaLocale.timeZone(server))
    }

    private fun locale(language: String = "en", number: String = "language", time: String = "language", date: String = "language", zone: String = "local", week: String = "language") =
        FrontendLocale(language, number, time, date, week, zone)

    // ---- which settings apply

    @Test
    fun beforeTheProfileAnswersTheLanguageIsTheBrowsersAndEveryFormatFollowsIt() {
        HaLocale.deviceLocale = { Locale.GERMANY }
        HaLocale.reset()
        assertEquals(FrontendLocale(language = "de"), HaLocale.current)
        HaLocale.deviceLocale = { Locale.forLanguageTag("xx-YY") }
        HaLocale.reset()
        assertEquals("en", HaLocale.current.language)
    }

    @Test
    fun theProfileReplacesOnlyWhatItSets() {
        assertTrue(HaLocale.applyUserData(JSONObject().put("language", "de").put("number_format", "decimal_comma")))
        assertEquals(locale("de", number = "decimal_comma"), HaLocale.current)
        // A later value without a language keeps it, as HA's hassConnected does; unknown languages are ignored.
        assertTrue(HaLocale.applyUserData(JSONObject().put("language", "xx").put("time_format", "24")))
        assertEquals(locale("de", number = "decimal_comma", time = "24"), HaLocale.current)
        assertFalse("nothing new", HaLocale.applyUserData(JSONObject().put("time_format", "24")))
        assertFalse(HaLocale.applyUserData(null))
        // An empty or null field is "not set".
        assertFalse(HaLocale.applyUserData(JSONObject().put("number_format", JSONObject.NULL).put("date_format", "")))
    }

    @Test
    fun aChangeTellsTheListenersAndCountsAVersion() {
        var heard = 0
        val l = { heard++; Unit }
        HaLocale.addListener(l)
        try {
            val v = HaLocale.version
            HaLocale.applyUserData(JSONObject().put("language", "fr"))
            assertEquals(1, heard)
            assertTrue(HaLocale.version > v)
            HaLocale.applyUserData(JSONObject().put("language", "fr"))
            assertEquals(1, heard)
        } finally {
            HaLocale.removeListener(l)
        }
    }

    @Test
    fun languagesAreMatchedAsTheFrontendMatchesThem() {
        assertEquals("pt-BR", HaLocale.findAvailableLanguage("pt-BR"))
        assertEquals("pt", HaLocale.findAvailableLanguage("pt-PT"))
        assertEquals("zh-Hans", HaLocale.findAvailableLanguage("zh-CN"))
        assertEquals("zh-Hant", HaLocale.findAvailableLanguage("zh-TW"))
        assertEquals("en-GB", HaLocale.findAvailableLanguage("en-gb"))
        assertEquals("de", HaLocale.findAvailableLanguage("de-AT"))
        assertNull(HaLocale.findAvailableLanguage("xx"))
        assertEquals("zh-CN", HaLocale.browserTag(Locale.forLanguageTag("zh-Hans-CN")))
        // Android before 15 reports Java's old codes: a browser says he and id.
        assertEquals("he-IL", HaLocale.browserTag(Locale("iw", "IL")))
        assertEquals("id", HaLocale.browserTag(Locale("in")))
    }

    @Test
    fun theTimeZoneIsThePanelsForLocalAndHasForServer() {
        HaLocale.applyConfig(JSONObject().put("time_zone", "America/New_York"))
        assertEquals("9:07 PM", HaFormat.formatTime(evening, locale()))
        assertEquals("4:07 PM", HaFormat.formatTime(evening, locale(zone = "server")))
    }

    @Test
    fun aMorningTimeOnA24HourClockIsGeckoViews() {
        // Read off Firefox 159, the GeckoView pin's version, with HA's formatTime options: Chromium 141 writes "9:07" for the
        // first seven, and so did Vitro.
        val morning = evening - 12 * 3_600_000L
        fun at(ms: Long, vararg tags: String) = tags.map { HaFormat.formatTime(ms, locale(it, time = "24")) }.toSet()
        assertEquals(setOf("09:07"), at(morning, "de", "fr", "it", "en-GB", "pt-BR", "ru", "nl"))
        assertEquals(setOf("00:07"), at(morning - 9 * 3_600_000L, "de", "fr", "en"))
        assertEquals("languages that write one digit in both", setOf("9:07"), at(morning, "es", "he", "cs"))
        assertEquals(setOf("21:07"), at(evening, "de", "es", "he"))
    }

    // ---- numbers, one per number_format

    @Test
    fun aNumberPastADoublesDigitsReadsAsJavaScriptsNumber() {
        // #3667: HA formats `Number(state)`.
        assertEquals("12,345,678,901,234,567,000", HaFormat.formatNumber("12345678901234567890", locale()))
        assertEquals("0.12345678901234568", HaFormat.formatNumber("0.12345678901234567890", locale()).trimEnd('0'))
        assertEquals("123,456,789,012,345", HaFormat.formatNumber("123456789012345", locale()))
        assertEquals("21.50", HaFormat.formatNumber("21.50", locale()))
    }

    @Test
    fun numberFormatsWriteHasOwnLocales() {
        val n = "1234567.891"
        assertEquals("1,234,567.891", HaFormat.formatNumber(n, locale()))
        assertEquals("1,234,567.891", HaFormat.formatNumber(n, locale("de", "comma_decimal")))
        assertEquals("1.234.567,891", HaFormat.formatNumber(n, locale("en", "decimal_comma")))
        assertEquals("1 234 567,891", HaFormat.formatNumber(n, locale("en", "space_comma")))
        assertEquals("1'234'567.891", HaFormat.formatNumber(n, locale("en", "quote_decimal")))
        assertEquals("1234567.891", HaFormat.formatNumber(n, locale("de", "none")))
        assertEquals("1.234.567,891", HaFormat.formatNumber(n, locale("de")))
        // "system" is the browser's: the panel's locale.
        HaLocale.deviceLocale = { Locale.GERMANY }
        assertEquals("1.234.567,891", HaFormat.formatNumber(n, locale("en", "system")))
    }

    @Test
    fun formatNumberFollowsHasRules() {
        val en = locale()
        // A string keeps its decimals; a number gets up to two.
        assertEquals("0.10", HaFormat.formatNumber("0.10", en))
        assertEquals("3.14", HaFormat.formatNumber(3.14159, en))
        assertEquals("21.46", HaFormat.formatNumber("21.456", en, NumberOptions(2, 2)))
        // Intl rounds half away from zero.
        assertEquals("3", HaFormat.formatNumber("2.5", en, NumberOptions(maximumFractionDigits = 0)))
        assertEquals("-3", HaFormat.formatNumber("-2.5", en, NumberOptions(maximumFractionDigits = 0)))
        // Not a number: as it is; "none" leaves an empty string empty.
        assertEquals("abc", HaFormat.formatNumber("abc", en))
        assertEquals("", HaFormat.formatNumber("", locale(number = "none")))
        // Grouping: Spanish only from five digits, Hindi in twos after the first three, Swedish's minus sign.
        assertEquals("1234", HaFormat.formatNumber("1234", locale("es")))
        assertEquals("12.345", HaFormat.formatNumber("12345", locale("es")))
        assertEquals("12,34,567", HaFormat.formatNumber("1234567", locale("hi")))
        assertEquals("−1 234,5", HaFormat.formatNumber(-1234.5, locale("sv")))
        // Bengali's own digits.
        assertEquals("১,২৩৪.৫", HaFormat.formatNumber(1234.5, locale("bn")))
    }

    @Test
    fun getNumberFormatOptionsUsesThePrecisionThenAWholeStep() {
        assertEquals(NumberOptions(1, 1), HaFormat.numberOptions("21.46", null, 1))
        assertEquals(NumberOptions(maximumFractionDigits = 0), HaFormat.numberOptions("5", 1, null))
        assertNull(HaFormat.numberOptions("5.5", 1, null))
        assertNull(HaFormat.numberOptions("5", 0.5, null))
    }

    @Test
    fun theUnitFollowsBlankBeforeUnit() {
        assertEquals("45%", HaFormat.formatNumberWithUnit("45", "%", locale()))
        assertEquals("45\u00A0%", HaFormat.formatNumberWithUnit("45", "%", locale("de")))
        assertEquals("21,5\u00A0°C", HaFormat.formatNumberWithUnit("21.5", "°C", locale("de")))
        assertEquals("1.82\u00A0kWh", HaFormat.formatNumberWithUnit("1.82", "kWh", locale()))
        assertEquals("21°", HaFormat.formatNumberWithUnit("21", "°", locale("de")))
        for (lang in listOf("cs", "de", "fi", "fr", "sk", "sv")) {
            assertEquals("language $lang", "\u00A0", HaFormat.blankBeforePercent(locale(lang)))
            assertEquals("language $lang", "\u00A0", HaFormat.blankBeforeUnit("%", locale(lang)))
        }
        assertEquals("", HaFormat.blankBeforePercent(locale("en")))
        assertEquals("\u00A0", HaFormat.blankBeforeUnit("%", null))
        assertEquals("", HaFormat.blankBeforeUnit("°", null))
        assertEquals("\u00A0", HaFormat.blankBeforeUnit("kWh", locale("en")))
    }

    // ---- time formats

    @Test
    fun useAmPmFollowsTheLanguageTheBrowserOrTheChoice() {
        assertTrue(HaFormat.useAmPm(locale()))
        assertFalse(HaFormat.useAmPm(locale("de")))
        assertFalse(HaFormat.useAmPm(locale(time = "24")))
        assertTrue(HaFormat.useAmPm(locale("de", time = "12")))
        assertTrue(HaFormat.useAmPm(locale("de", time = "system")))
        HaLocale.deviceLocale = { Locale.GERMANY }
        assertFalse(HaFormat.useAmPm(locale(time = "system")))
    }

    @Test
    fun timesAndDatesAreTheLanguages() {
        assertEquals("9:07 PM", HaFormat.formatTime(evening, locale()))
        assertEquals("21:07", HaFormat.formatTime(evening, locale(time = "24")))
        assertEquals("21:07", HaFormat.formatTime(evening, locale("de")))
        assertEquals("9:07 PM", HaFormat.formatTime(evening, locale("de", time = "12")))
        assertEquals("January 5, 2023", HaFormat.formatDate(evening, locale()))
        assertEquals("5. Januar 2023", HaFormat.formatDate(evening, locale("de")))
        assertEquals("5 janvier 2023", HaFormat.formatDate(evening, locale("fr")))
        assertEquals("5. Januar 2023 um 21:07", HaFormat.formatDateTime(evening, locale("de")))
        assertEquals("Do", HaFormat.formatDateWeekdayShort(evening, locale("de")))
        assertEquals("jeu.", HaFormat.formatDateWeekdayShort(evening, locale("fr")))
    }

    @Test
    fun persianAndThaiDatesAreInTheirOwnCalendars() {
        // fa: the Persian calendar's day, month and year together (2026-03-21 is 1 Farvardin 1405).
        val nowruz = java.util.GregorianCalendar(utc).apply { clear(); set(2026, 2, 21, 12, 0) }.timeInMillis
        assertEquals(FA_NOWRUZ, HaFormat.formatDate(nowruz, locale("fa")))
        assertEquals(FA_EVENING, HaFormat.formatDate(evening, locale("fa")))
        // th: the Buddhist year with its era, also on a panel whose own calendar is Buddhist.
        val saved = Locale.getDefault()
        Locale.setDefault(Locale("th", "TH"))
        try {
            assertEquals("พ.ศ. 2566", HaFormat.formatDateYear(evening, locale("th")))
            assertEquals("5 มกราคม 2566", HaFormat.formatDate(evening, locale("th")))
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun aChineseSystemLocaleIsItsScriptsTable() {
        HaLocale.deviceLocale = { Locale.SIMPLIFIED_CHINESE }
        assertEquals("2023/1/5", HaFormat.formatDateNumeric(evening, locale(date = "system")))
        assertEquals("zh-Hans", TableIntlSource.resolve("zh-CN"))
        assertEquals("zh-Hant", TableIntlSource.resolve("zh-TW"))
        assertEquals("en", TableIntlSource.resolve("xx-YY"))
    }

    @Test
    fun dateFormatOrdersTheNumericDate() {
        assertEquals("1/5/2023", HaFormat.formatDateNumeric(evening, locale()))
        assertEquals("5.1.2023", HaFormat.formatDateNumeric(evening, locale("de")))
        assertEquals("5/1/2023", HaFormat.formatDateNumeric(evening, locale(date = "DMY")))
        assertEquals("2023/1/5", HaFormat.formatDateNumeric(evening, locale(date = "YMD")))
        assertEquals("1.5.2023", HaFormat.formatDateNumeric(evening, locale("de", date = "MDY")))
    }

    @Test
    fun theFirstWeekdayIsTheLanguagesOrTheChoice() {
        assertEquals(0, HaFormat.firstWeekdayIndex(locale()))
        assertEquals(1, HaFormat.firstWeekdayIndex(locale("de")))
        assertEquals(6, HaFormat.firstWeekdayIndex(locale(week = "saturday")))
    }

    @Test
    fun relativeTimesAreTheLanguages() {
        val now = evening
        assertEquals("gestern", HaFormat.relativeTime(now - 86_400_000L, now, locale("de")))
        assertEquals("il y a 3 heures", HaFormat.relativeTime(now - 3 * 3_600_000L, now, locale("fr")))
        assertEquals("vor 5 Minuten", HaFormat.relativeTime(now - 300_000L, now, locale("de")))
        assertEquals("jetzt", HaFormat.relativeTime(now, now, locale("de")))
        assertEquals("avant-hier", HaFormat.relativeTime(now - 2 * 86_400_000L, now, locale("fr")))
        assertEquals("5 Minuten", HaFormat.relativeTime(now - 300_000L, now, locale("de"), includeTense = false))
    }

    @Test
    fun hebrewRelativeTimesUseTheSameCldrPatternsAcrossUnits() {
        val minute = 60_000L
        val hour = 60 * minute
        fun relative(offset: Long) = HaFormat.relativeTime(evening + offset, evening, locale("he"))
        assertEquals("לפני שעה (1)", relative(-hour))
        assertEquals("לפני שעתיים (2)", relative(-2 * hour))
        assertEquals("לפני 2 דקות", relative(-2 * minute))
        // January 5 to March 5, 2023.
        assertEquals("בעוד חודשיים (2)", relative(59 * 24 * hour))
    }

    @Test
    fun hebrewRelativeWeeksIncludeTheNumberInTheDualForm() {
        // rtl-he-todo-list: from Thursday, a due date 12 days ahead falls two calendar weeks later.
        fun weeksAway(days: Int) = HaFormat.relativeTime(evening + days * 86_400_000L, evening, locale("he"))
        assertEquals("בעוד שבועיים (2)", weeksAway(12))
        assertEquals("לפני שבועיים (2)", weeksAway(-14))
        assertEquals("השבוע הבא", weeksAway(7))
        assertEquals("בעוד 3 שבועות", weeksAway(21))
    }

    @Test
    fun russianPicksItsOneFewAndManyFormsAsHaDoes() {
        // #2971: Russian's plural forms by the last digits (1, 21: one; 2-4, 22: few; 5-20, 11: many), which HA
        // 20261125.1-.3 lost to an English-only polyfill and 20261125.4 has again. HA's own message, from its strings.
        installStrings("ru")
        val issues = { n: Int -> HaText.ui("ui.card.repairs.count_issues", "count" to n, language = "ru") }
        assertEquals("1 проблема", issues(1))
        assertEquals("3 проблемы", issues(3))
        assertEquals("5 проблем", issues(5))
        assertEquals("11 проблем", issues(11))
        assertEquals("21 проблема", issues(21))
        assertEquals("22 проблемы", issues(22))
        assertEquals("111 проблем", issues(111))
        // Past the table's 0-199, by the last two digits as CLDR's rules go.
        assertEquals("211 проблем", issues(211))
        assertEquals("221 проблема", issues(221))
        // HA's Russian messages give many and other the same words; each category is its own.
        val categories = "{count, plural, one {# one} few {# few} many {# many} other {# other}}"
        assertEquals(listOf("1 one", "2 few", "5 many", "11 many"), listOf(1, 2, 5, 11).map { HaText.format(categories, mapOf("count" to it), "ru") })
        // Relative times, from the tables.
        val now = evening
        assertEquals("1 минуту назад", HaFormat.relativeTime(now - 60_000L, now, locale("ru")))
        assertEquals("2 минуты назад", HaFormat.relativeTime(now - 2 * 60_000L, now, locale("ru")))
        assertEquals("5 минут назад", HaFormat.relativeTime(now - 5 * 60_000L, now, locale("ru")))
        assertEquals("21 минуту назад", HaFormat.relativeTime(now - 21 * 60_000L, now, locale("ru")))
        assertEquals("5 часов назад", HaFormat.relativeTime(now - 5 * 3_600_000L, now, locale("ru")))
    }

    // ---- the frontend's own words

    @Test
    fun uiStringsAreHasInTheUsersLanguage() {
        assertEquals("Unavailable", HaText.ui("state.default.unavailable"))
        installStrings("de")
        assertEquals("Nicht verfügbar", HaText.ui("state.default.unavailable"))
        installStrings("fr")
        assertEquals("Indisponible", HaText.ui("state.default.unavailable"))
        // A key HA doesn't have is empty, as HA's localize writes it.
        assertEquals("", HaText.ui("not.a.key"))
        assertEquals("1 item", HaText.format("{count, plural, one {# item} other {# items}}", mapOf("count" to 1), "en"))
        assertEquals("1.234 items", HaText.format("{count, plural, one {# item} other {# items}}", mapOf("count" to 1234), "de"))
        assertEquals("Lamp on", HaText.format("{name} on", mapOf("name" to "Lamp"), "en"))
    }

    @Test
    fun everyKeyVitroUsesIsInHasEnglish() {
        val src = File("src/main/java")
        val key = Regex("\"((?:state|state_badge|ui)\\.[A-Za-z0-9_\\-]+(?:\\.[A-Za-z0-9_\\-]+)+|panel\\.[A-Za-z0-9_\\-]+)\"")
        val used = src.walkTopDown().filter { it.extension == "kt" }.flatMap { f -> key.findAll(f.readText()).map { it.groupValues[1] } }.toSet()
        assertTrue("the scan found keys", used.size > 20)
        val english = strings("en")
        fun listed(all: JSONObject) = all.keys().asSequence().flatMap { all.getJSONObject(it).keys().asSequence() }.toSet()
        val newer = listed(newerWords())
        val older = listed(olderWords())
        val missing = used.filterNot { it in english || it in newer || it in older }
        assertTrue("keys missing from strings-en.json (rerun tools/vitro-parity/locale-data.mjs), or from newer-en.json or older-en.json for a release after or before it: $missing", missing.isEmpty())
        assertEquals("newer-en.json's keys the pinned frontend has by now, or nothing uses", emptySet<String>(), newer.filterTo(HashSet<String>()) { it in english || it !in used })
        assertEquals("older-en.json's keys the pinned frontend has, or nothing uses", emptySet<String>(), older.filterTo(HashSet<String>()) { it in english || it !in used })
    }

    @Test
    fun everyFrontendLanguageHasItsTable() {
        assertTrue(TableIntlSource.languages.size > 50)
        for (l in TableIntlSource.languages) {
            assertEquals(l, TableIntlSource.resolve(l))
            assertTrue("$l has a time format", HaIntl.of(l).dateFormat("time.h23") != null)
        }
    }

    // ---- an entity's state, end to end

    /** The narrow no-break space (U+202F) of the browser's locale data: plain in `format()`, kept in `formatToParts()`. */
    @Test
    fun aTimeHasABrowsersPlainSpaceBeforeItsPm() {
        val at = 1_794_496_080_000L // 2026-11-12T15:08Z
        fun time(tag: String) = HaIntl.of(tag).dateFormat("time.h12")!!
        assertEquals("3:08 PM", time("en").format(at, utc))
        assertEquals("3:08 p.m.", time("es-419").format(at, utc).replace('\u00A0', ' '))
        assertTrue("GeckoView's parts have a plain one too", time("en").parts(at, utc).none { '\u202F' in it.second })
        assertEquals("November 12, 2026 at 3:08 PM", HaFormat.formatDateTime(at, locale()))
    }

    @Test
    fun aStateIsWrittenInTheUsersLanguageAndFormat() {
        HaLocale.set(locale("de", number = "decimal_comma"), notify = false)
        installStrings("de")
        val temp = EntityState("sensor.t", "21.5", mapOf("unit_of_measurement" to "°C", "state_class" to "measurement"))
        assertEquals("21,5\u00A0°C", temp.formattedState())
        val hum = EntityState("sensor.h", "45", mapOf("unit_of_measurement" to "%"))
        assertEquals("45\u00A0%", hum.formattedState())
        assertEquals("Nicht verfügbar", EntityState("sensor.t", "unavailable", emptyMap()).formattedState())
        assertEquals("Unbekannt", EntityState("sensor.t", "unknown", emptyMap()).formattedState())
        HaLocale.set(locale("fr", number = "space_comma"), notify = false)
        assertEquals("1\u202F012,5\u00A0hPa", EntityState("sensor.p", "1012.5", mapOf("unit_of_measurement" to "hPa")).formattedState())
    }

    @Test
    fun theStateWordsComeFromHasTranslationsInTheUsersLanguage() {
        HaLocale.set(locale("de"), notify = false)
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject().put("component.light.entity_component._.state.off", "Aus")), true, listOf("light"))
        assertEquals("Aus", EntityState("light.a", "off", emptyMap()).formattedState())
    }

    @Test
    fun jsNumberRejectsSignsAndNonAsciiInRadixLiterals() {
        // #1683: JS Number() rejects signs after radix prefixes and non-ASCII radix digits.
        assertNull(HaFormat.jsNumber("0x-1"))
        assertNull(HaFormat.jsNumber("0x+1"))
        assertNull(HaFormat.jsNumber("0o-7"))
        assertNull(HaFormat.jsNumber("0b-1"))
        assertNull(HaFormat.jsNumber("-0x1"))
        assertNull(HaFormat.jsNumber("0x"))
        assertNull(HaFormat.jsNumber("0x\u0661"))
        assertEquals(31.0, HaFormat.jsNumber("0x1f")!!, 0.0)
        assertEquals(7.0, HaFormat.jsNumber("0o7")!!, 0.0)
        assertEquals(5.0, HaFormat.jsNumber("0b101")!!, 0.0)
    }

    @Test
    fun jsNumberUsesJavaScriptWhitespaceForTrim() {
        // #1683: JS StrWhiteSpace trims BOM, NBSP and line/paragraph separators, never ASCII controls U+0000..U+0008 / U+000E..U+001F.
        assertEquals(12.0, HaFormat.jsNumber("\uFEFF12")!!, 0.0)
        assertEquals(0.0, HaFormat.jsNumber("\uFEFF")!!, 0.0)
        assertEquals(12.0, HaFormat.jsNumber("\u00A012\u2028")!!, 0.0)
        assertNull(HaFormat.jsNumber("\u00001"))
        assertNull(HaFormat.jsNumber("\u001F"))
        assertNull(HaFormat.jsNumber("1\u0007"))
    }

    @Test
    fun theIslandGetsTheUsersLocale() {
        val json = locale("de", number = "decimal_comma", time = "24").toJson()
        assertEquals("de", json.getString("language"))
        assertEquals("decimal_comma", json.getString("number_format"))
        assertEquals("24", json.getString("time_format"))
        assertEquals("local", json.getString("time_zone"))
    }

    private companion object {
        const val FA_NOWRUZ = "۱ فروردین ۱۴۰۵"
        const val FA_EVENING = "۱۵ دی ۱۴۰۱"
    }

    /** `formatTimeWithMilliseconds`, for the logbook's detail (#3989): three digits always, with the language's own mark and digits. */
    @Test
    fun aTimeWithMilliseconds() {
        // 09:07:03.045 UTC, in the locale's own zone.
        val at = 1_672_909_623_045L
        val zone = java.util.TimeZone.getTimeZone("UTC")
        fun said(language: String, clock: String) = HaIntl.of(language).dateFormat("timeMillis.$clock")!!.format(at, zone)
        assertEquals("9:07:03.045 AM", said("en", "h12"))
        assertEquals("09:07:03.045", said("en", "h23"))
        assertEquals("09:07:03,045", said("de", "h23"))
        assertEquals("\u06f0\u06f9:\u06f0\u06f7:\u06f0\u06f3\u066b\u06f0\u06f4\u06f5", said("fa", "h23"))
        assertEquals("\u5348\u524d9:07:03.045", said("ja", "h12"))
        // The user's clock: 9:07 in the evening.
        val seconds = HaFormat.formatTimeWithSeconds(evening, locale(time = "24"))
        assertTrue(seconds, seconds.startsWith("21:07:"))
        assertEquals("$seconds.045", HaFormat.formatTimeWithMilliseconds(evening - evening % 1000 + 45, locale(time = "24")))
    }
}
