/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState

// mini-media-player's text and progress helpers, apart from its view (MiniMediaPlayerCard.kt).

/**
 * `.entity__info__media { word-break: break-word }` (style.ts:317-324) as GeckoView lays it out in [boxPx] (device px,
 * [density]): words go on a line while they fit, and a word wider than the box breaks between letters, as many on each
 * line as fit (at least one). Null when no word is wider than the box, where Android's own breaker already breaks at the
 * spaces as Gecko does. Widths are Gecko's: each char's advance in app units ([GeckoTextCut.advances]) against the box in
 * app units. Android's float advances are wider by a fraction at the edge: the device run's w150
 * mini-media-player-long-title had GeckoView keep "at" on a line of the 12 px info where Android's measure broke it
 * "a", "t".
 */
internal fun breakWordLines(text: String, paint: android.graphics.Paint, boxPx: Float, density: Float): List<String>? {
    val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(density)
    val adv = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(text, paint, au)
    val box = dev.glassworks.engine.vitro.ui.GeckoTextCut.toAppUnits(boxPx, au)
    // Prefix sums: any range's width in one step, so a long unbroken title breaks in linear time.
    val pre = LongArray(adv.size + 1).also { p -> for (k in adv.indices) p[k + 1] = p[k] + adv[k] }
    fun width(from: Int, to: Int): Long { BreakWordStats.widthCalls++; return pre[to] - pre[from] }
    // The words, as [start, end) ranges between spaces.
    val words = ArrayList<IntArray>()
    var i = 0
    while (i < text.length) {
        while (i < text.length && text[i] == ' ') i++
        val s = i
        while (i < text.length && text[i] != ' ') i++
        if (i > s) words += intArrayOf(s, i)
    }
    if (words.none { width(it[0], it[1]) > box }) return null
    val space = adv[text.indexOf(' ').takeIf { it >= 0 } ?: 0].toLong().takeIf { text.contains(' ') } ?: 0L
    val lines = ArrayList<String>()
    var line = StringBuilder()
    var lineW = 0L
    for ((s, e) in words.map { it[0] to it[1] }) {
        val ww = width(s, e)
        if (line.isNotEmpty() && lineW + space + ww <= box) {
            line.append(' ').append(text, s, e); lineW += space + ww
            continue
        }
        if (line.isNotEmpty()) { lines += line.toString(); line = StringBuilder(); lineW = 0L }
        var from = s
        while (width(from, e) > box) {
            // Whole characters (a surrogate pair is one), at least one a line.
            var n = from + Character.charCount(text.codePointAt(from))
            while (n < e) {
                val next = n + Character.charCount(text.codePointAt(n))
                if (width(from, next) > box) break
                n = next
            }
            lines += text.substring(from, n)
            from = n
        }
        line.append(text, from, e); lineW = width(from, e)
    }
    if (line.isNotEmpty()) lines += line.toString()
    return lines
}

/** translations.ts's `state.idle` and `state.unavailable` for each language the card ships (mini-media-player 1.16.12). */
internal val MMP_STATE_LABELS: Map<String, Pair<String, String>> = mapOf(
    "en" to ("Idle" to "Unavailable"), "de" to ("Pause" to "Nicht verfügbar"), "fi" to ("Tauko" to "Ei käytettävissä"),
    "fr" to ("Inactif" to "Indisponible"), "he" to ("לא פעיל" to "לא זמין"), "hu" to ("Tétlen" to "Nem elérhető"),
    "it" to ("Inattivo" to "Non disponibile"), "is" to ("Aðgerðalaus" to "Ekki tiltækt"), "no" to ("Inaktiv" to "Utilgjengelig"),
    "pl" to ("brak aktywności" to "niedostępny"), "sv" to ("Inaktiv" to "Otillgänglig"), "uk" to ("бездіяльність" to "недоступний"),
    "cz" to ("Nečinný" to "Nedostupný"), "ru" to ("Бездействие" to "Недоступен"), "es" to ("Inactivo" to "No disponible"),
    "zh" to ("空闲" to "不可用"), "sk" to ("Nečinný" to "Nedostupné"), "ca" to ("Inactiu" to "No disponible"),
    "nl" to ("Inactief" to "Niet beschikbaar"), "pt" to ("Ocioso" to "Indisponível"), "cs" to ("Nečinný" to "Nedostupné"),
)

/** How far through its track a media player is (0..1), advanced live while playing; null without duration. */
internal fun mediaProgressFraction(s: EntityState?, nowMs: Long = VitroClock.now()): Float? {
    if (s == null || s.state == "off" || s.isUnavailable) return null
    val attrs = s.attributes
    val duration = (attrs["media_duration"] as? Number)?.toDouble() ?: return null
    val position = (attrs["media_position"] as? Number)?.toDouble() ?: return null
    if (duration <= 0.0) return null
    var pos = position
    if (s.state == "playing") {
        val updatedAt = (attrs["media_position_updated_at"] as? String)?.let { raw ->
            runCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
        }
        if (updatedAt != null) pos += (nowMs - updatedAt).coerceAtLeast(0L) / 1000.0
    }
    return (pos / duration).toFloat().coerceIn(0f, 1f)
}

/** How many range widths [breakWordLines] took (tests: one each, not one per char). */
internal object BreakWordStats {
    @Volatile var widthCalls = 0L
}

/** Gecko's TextOverflow keeps no character of [tv]'s line in [boxCss]: its first one and the "…" are wider. */
internal fun noLetterFits(tv: android.widget.TextView, boxCss: Float, dp: Float): Boolean {
    val t = tv.text
    if (t.isEmpty()) return false
    val first = Character.charCount(Character.codePointAt(t, 0))
    return (tv.paint.measureText(t, 0, first) + tv.paint.measureText("\u2026")) / dp > boxCss
}

/** translations.ts `state.idle` / `state.unavailable` in the user's language, else English. */
internal fun mmpStateLabel(key: String): String {
    val lang = dev.glassworks.engine.vitro.data.HaLocale.current.language
    val t = MMP_STATE_LABELS[lang] ?: MMP_STATE_LABELS[lang.substringBefore('-')] ?: MMP_STATE_LABELS.getValue("en")
    return if (key == "idle") t.first else t.second
}

/** progress.js:140-143 calcProgress: [f] of [d], kept in 0.1..duration (min/max: no throw under 0.1 s). */
internal fun mmpSeekPosition(f: Float, d: Double): Double = kotlin.math.min(kotlin.math.max((f * d).toDouble(), 0.1), d)
