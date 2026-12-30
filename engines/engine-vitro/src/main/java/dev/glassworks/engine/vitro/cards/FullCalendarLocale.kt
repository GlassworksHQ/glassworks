/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject
import java.util.Locale

/**
 * FullCalendar's own words in HA's calendar card, in the language HA's page gets them: "All-day" in a list row and "No
 * events to display" in an empty list.
 *
 * HA hands FullCalendar all of its locales and the profile's language (frontend 20261125.1,
 * `src/panels/calendar/ha-full-calendar.ts`: `import allLocales from "fullcalendar/locales-all"` at line 8,
 * `locales: allLocales` at line 105, `locale: this.hass.language` at line 432, and `setOption("locale", …)` when the
 * language changes, line 420). FullCalendar 7.1.5 (`queryRawLocale`) lowercases the language and tries it, then each
 * shorter prefix: "pt-BR" finds "pt-br", "es-419" finds "es", "sr-Latn" finds "sr". A language with no match gets
 * English, so HA's Chinese ("zh-Hans", "zh-Hant", where FullCalendar has "zh-cn" and "zh-tw"), Armenian ("hy", it has
 * "hy-am"), Norwegian "no" and Tamil "ta" (it has "nb" and "ta-in") stay English there, as do "fy", "ga", "gsw", "ml",
 * "te" and "ur", which it has no locale for. A locale without one of the words gets English for it (`parseLocale`
 * merges the locale over `MINIMAL_RAW_EN_LOCALE`): Uyghur's empty list.
 *
 * The words come from the pinned frontend's build of FullCalendar, by `tools/vitro-parity/fullcalendar-locales.mjs`.
 */
object FullCalendarLocale {
    /** The words as the list view and month overflow links show them. */
    data class Words(val allDay: String, val noEvents: String, val moreLink: String = "more", val moreLinkTemplate: String? = null) {
        /** Formats FullCalendar's month-view overflow link for [count] hidden events. */
        fun moreLinkText(count: Int): String =
            moreLinkTemplate?.replace("{n}", count.toString()) ?: "+$count $moreLink"
    }

    private const val RESOURCE = "/dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json"

    private val table: JSONObject by lazy {
        val text = FullCalendarLocale::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) }
        text?.let { JSONObject(it) } ?: JSONObject()
    }

    /** Each FullCalendar locale code's words; "en" is FullCalendar's English base. */
    private val locales: JSONObject by lazy { table.optJSONObject("locales") ?: JSONObject() }

    /** The HA frontend build the words were read from. */
    val frontend: String get() = table.optString("frontend")

    /** FullCalendar's `queryRawLocale`: the locale code [language] resolves to, or null for its English. */
    fun code(language: String): String? {
        val parts = language.lowercase(Locale.ROOT).split('-')
        for (j in parts.size downTo 1) {
            val id = parts.subList(0, j).joinToString("-")
            if (locales.has(id)) return id
        }
        return null
    }

    /**
     * The words for HA's [language]. Some locales break "All-day" in two for the week grid's all-day slot, which keeps
     * line breaks ("Toute la\njournée"); the list's time cell doesn't (`white-space: nowrap`), so it reads "Toute la
     * journée" there, and so does this.
     */
    fun of(language: String, renamed: Boolean = false): Words {
        val en = locales.optJSONObject("en")
        val resolved = code(if (renamed) RENAMED[language] ?: language else language)
        val raw = resolved?.let { locales.optJSONObject(it) }
        fun word(key: String, fallback: String): String =
            (raw?.optString(key)?.takeIf { it.isNotEmpty() } ?: en?.optString(key)?.takeIf { it.isNotEmpty() } ?: fallback)
                .replace(WHITESPACE, " ")
        val more = word("moreLink", "more")
        val moreTemplate = raw?.text("moreLinkTemplate")
        return Words(word("allDay", "All-day"), word("noEvents", "No events to display"), more, moreTemplate)
    }

    private val WHITESPACE = Regex("\\s+")

    /** 2027.1's `fullcalendar-locale.ts`: HA languages FullCalendar has under another code, or in another script. */
    private val RENAMED = mapOf("hy" to "hy-am", "sr" to "sr-cyrl", "ta" to "ta-in", "zh-Hans" to "zh-cn", "zh-Hant" to "zh-tw")
}
