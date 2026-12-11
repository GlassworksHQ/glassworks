/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The language the panel speaks, one for the process (docs/i18n.md, "Which language you see"):
 *
 * 1. The Home Assistant user's profile language ([profile]) once the panel is signed in, if Glassworks has it.
 * 2. Else the Android language ([android]), if Glassworks has it.
 * 3. Else English.
 *
 * "Has it" is a language in languages.json, matched by tag, then by language alone ([pick]: `de-CH` is `de`, `pt` is
 * `pt-BR`). HA's server-wide language is never used: HA's frontend doesn't use it either. The core sets [profile]
 * (dev.glassworks.i18n.PanelLanguage); a pane only reads, through [Catalog].
 *
 * A change of [current] tells each listener once ([addListener]), on the thread that made it: the settings menu and
 * the Manage page draw their sections again then. Safe on any thread.
 */
object Language {

    /** The device's language. Tests replace it. */
    @Volatile var android: () -> Locale = { Locale.getDefault() }

    /** The HA user's profile language as HA gave it ("de", "pt-BR"), or null: not signed in, or none saved. */
    @Volatile var profile: String? = null
        private set

    @Volatile private var resolved: String? = null

    /** The language in use, a tag from languages.json. */
    val current: String get() = resolved ?: resolve().also { resolved = it }

    /** [current] as a [Locale], for upper-casing a label the way its language does. */
    val locale: Locale get() = Locale.forLanguageTag(current)

    /** The Android language as a browser would say it ("de-CH", "pt-BR"): language and region, Java's old codes made new. */
    val androidTag: String get() = tagOf(android())

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /**
     * The HA profile's language is [tag] now (null: signed out, or the profile has none). Tells the listeners when
     * [current] changes.
     */
    fun setProfile(tag: String?) = update { profile = tag?.trim()?.takeIf { it.isNotEmpty() } }

    /** Works [current] out again (after a new Android language), and tells the listeners if it moved. */
    fun refresh() = update {}

    /**
     * [change], then [current] worked out again, as one step: two updates on two threads can't leave an older
     * answer last. The listeners hear it after, outside the lock.
     */
    private fun update(change: () -> Unit) {
        val changed = synchronized(this) {
            change()
            val before = resolved
            val next = resolve()
            resolved = next
            before != null && before != next
        }
        if (changed) listeners.forEach { runCatching { it() } }
    }

    /** Back to the Android language, with no profile and no listeners told: tests. */
    fun reset() {
        synchronized(this) { profile = null; resolved = null }
    }

    private fun resolve(): String = pick(listOf(profile, androidTag), Languages.tags)

    /**
     * Which of [available] to use for [preferred] (most wanted first): for each preference in turn, the same tag
     * (any case), else the same language (`de-CH` gives `de`; `pt` and `pt-PT` give `pt-BR`, Glassworks's only
     * Portuguese); [fallback] when none matches. kiln/packages/i18n's `pickLanguage` is the same rule.
     */
    fun pick(preferred: List<String?>, available: Collection<String>, fallback: String = "en"): String {
        for (want in preferred) {
            if (want.isNullOrBlank()) continue
            val w = want.trim().replace('_', '-')
            available.firstOrNull { it.equals(w, ignoreCase = true) }?.let { return it }
            val base = base(w)
            available.firstOrNull { base(it) == base }?.let { return it }
        }
        return fallback
    }

    private fun base(tag: String) = tag.lowercase(Locale.ROOT).substringBefore('-')

    /**
     * [locale] as `navigator.language` says it: language and region ("pt-BR"), without the script Android's tags carry
     * ("zh-Hans-CN"). Android before 15 keeps Java's old codes for Hebrew, Indonesian and Yiddish; a browser says he,
     * id, yi. As Vitro's HaLocale.browserTag.
     */
    fun tagOf(locale: Locale): String {
        val language = when (val l = locale.language) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; else -> l }.ifEmpty { "en" }
        return if (locale.country.isEmpty()) language else "$language-${locale.country}"
    }
}
