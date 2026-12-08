/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState

// mini-media-player's text and progress helpers, apart from its view (MiniMediaPlayerCard.kt).

/**
 * `.entity__info__media { word-break: break-word }` (style.ts:317-324) as GeckoView lays it out in [boxPx]: words go
 * on a line while they fit, and a word wider than the box breaks between letters, as many on each line as fit (at
 * least one). Null when no word is wider than the box, where Android's own breaker already breaks at the spaces as
 * Gecko does. The lines are measured with the paint the line draws with, so each holds as many letters as that paint fits
 * (mini-media-player-long-title w150, where Android's breaker drew "a", "t" and GeckoView "at").
 */
internal fun breakWordLines(text: String, paint: android.graphics.Paint, boxPx: Float): List<String>? {
    val words = text.split(' ').filter { it.isNotEmpty() }
    if (words.none { paint.measureText(it) > boxPx }) return null
    val space = paint.measureText(" ")
    val lines = ArrayList<String>()
    var line = StringBuilder()
    var width = 0f
    for (word in words) {
        val ww = paint.measureText(word)
        if (line.isNotEmpty() && width + space + ww <= boxPx) {
            line.append(' ').append(word); width += space + ww
            continue
        }
        if (line.isNotEmpty()) { lines += line.toString(); line = StringBuilder(); width = 0f }
        var rest = word
        while (paint.measureText(rest) > boxPx) {
            // Whole characters (a surrogate pair is one), at least one a line.
            var n = Character.charCount(rest.codePointAt(0))
            while (n < rest.length) {
                val next = n + Character.charCount(rest.codePointAt(n))
                if (paint.measureText(rest, 0, next) > boxPx) break
                n = next
            }
            lines += rest.substring(0, n)
            rest = rest.substring(n)
        }
        line.append(rest); width = paint.measureText(rest)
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
