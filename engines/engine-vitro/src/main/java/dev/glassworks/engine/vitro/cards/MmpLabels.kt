/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject

/**
 * mini-media-player 1.16.12's own words (translations.ts) for its text field and speaker list, by language and key, in the
 * languages it ships, and its shortcuts' label, which is English alone (const.ts). Read with the first card that shows one.
 */
private val WORDS: JSONObject by lazy {
    MmpConfig::class.java.getResourceAsStream("/dev/glassworks/engine/vitro/mini-media/words.json")!!.use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
}

/**
 * utils/translation.ts for [key] in [lang], the user's language: the card's own word for it, Home Assistant's (which has one
 * for the text field alone), the card's for the plain language ("pt" for "pt-BR"), and its English.
 */
internal fun mmpLabel(key: String, lang: String = HaLocale.current.language): String {
    fun own(l: String) = MmpConfig.text(WORDS.optJSONObject(l)?.opt(key))
    return own(lang)
        ?: (if (key == "tts") HaText.ui("ui.card.media_player.text_to_speak").ifEmpty { null } else null)
        ?: own(lang.substringBefore('-'))
        ?: own("en")!!
}
