/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject

/**
 * What Bubble Card 3.4.3's media player shows and sends for a player in one state (`cards/media-player`: `helpers.js`,
 * the rules of `changes.js`, the services of `create.js`). No views: [dev.glassworks.engine.vitro.cards] draws it.
 */
internal class BubbleMedia(card: JSONObject, private val s: EntityState?) {
    private val hide = card.optJSONObject("hide")
    private val state = s?.state.orEmpty()

    /** `getSupportedFeatures`: 0 for anything that isn't a number. */
    private val features: Int = when (val f = s?.attributes?.get("supported_features")) {
        is Number -> f.toInt()
        is String -> f.trim().toDoubleOrNull()?.toInt() ?: 0
        else -> 0
    }
    private fun can(feature: Int) = features and feature != 0

    /** `state !== "off" && state !== "unknown"`: an unavailable or idle player counts as on. */
    private val on = state != "off" && state != "unknown"

    /** `hasMediaControl`. */
    private val controls = state == "playing" || state == "paused" || state == "unknown" || state == "on"

    // ---- which buttons show (`changeStyle`)

    private fun hidden(button: String) = hide?.truthyText(button) != null

    val showsPower = !hidden("power_button") && (can(TURN_ON) || can(TURN_OFF))
    val showsPrevious = !hidden("previous_button") && can(PREVIOUS) && controls
    val showsNext = !hidden("next_button") && can(NEXT) && controls
    val showsVolume = !hidden("volume_button") && (can(VOLUME_SET) || can(VOLUME_STEP) || can(VOLUME_MUTE)) && (controls || on)
    val showsPlay = !hidden("play_pause_button") && (controls || on)

    /**
     * Whether any does: an off player whose power button is hidden has none, and an unavailable one neither
     * (`.is-unavailable .bubble-buttons-container { display: none }`).
     */
    val showsButtons = state != "unavailable" && !(!on && hidden("power_button")) &&
        (showsPower || showsPrevious || showsNext || showsVolume || showsPlay)

    /** The power icon is in the accent color. */
    val powered: Boolean get() = on
    val muted: Boolean = s?.attributes?.get("is_volume_muted").let { it == true || it == 1 || it == "1" }

    // ---- what they send

    class Control(val icon: String, val service: String)

    /** `computePlaybackControl`. */
    val play: Control = when {
        state == "playing" && can(PAUSE) -> Control("mdi:pause", "media_pause")
        state == "playing" && can(STOP) -> Control("mdi:stop", "media_stop")
        state == "playing" -> Control("mdi:pause", "media_play_pause")
        can(PLAY) -> Control("mdi:play", "media_play")
        else -> Control("mdi:play", "media_play_pause")
    }
    val powerService: String get() = if (on) "turn_off" else "turn_on"

    /** `is_volume_muted` to send: only a real `true` counts as muted here, where the icon takes any like it. */
    val muteTo: Boolean = s?.attributes?.get("is_volume_muted") != true

    // ---- the text (`changeMediaInfo`, `changeDisplayedInfo`)

    val title: String = s.words("media_title")

    /** The line under the title. */
    val description: String = describe(withApp = true)

    /**
     * The title and its line show instead of the name and the state: something is known of what plays, beyond the
     * source's own name, and the player isn't idle. An app's name alone doesn't count.
     */
    val showsMedia: Boolean = run {
        val t = title.trim()
        val source = s.words("source").trim()
        (t + describe(withApp = false)).isNotEmpty() && !(t.isNotEmpty() && t == source) && state != "idle"
    }

    /** `computeMediaDescription`. */
    private fun describe(withApp: Boolean): String {
        fun read(name: String) = s.words(name).trim()
        val artist = read("media_artist")
        val described = when (read("media_content_type")) {
            "music", "image" -> artist
            "playlist" -> read("media_playlist").ifEmpty { artist }
            "tvshow" -> {
                val series = read("media_series_title")
                val season = read("media_season")
                val episode = read("media_episode")
                when {
                    series.isEmpty() || season.isEmpty() -> series
                    episode.isEmpty() -> "$series S$season"
                    else -> "$series S${season}E$episode"
                }
            }
            "channel" -> read("media_channel")
            else -> ""
        }
        return described.ifEmpty { artist }.ifEmpty { if (withApp) read("app_name") else "" }
    }

    /** What tells one cover from the next at the same address (`evaluateCoverState`'s fingerprint). */
    val playing: String = s.words("media_content_id") + title + s.words("media_artist")

    companion object {
        const val PAUSE = 1
        const val VOLUME_SET = 4
        const val VOLUME_MUTE = 8
        const val PREVIOUS = 16
        const val NEXT = 32
        const val TURN_ON = 128
        const val TURN_OFF = 256
        const val VOLUME_STEP = 1024
        const val STOP = 4096
        const val PLAY = 16384

        /** An attribute as JavaScript writes it into a text: a whole number without its `.0`, "" for none. */
        private fun EntityState?.words(name: String): String = when (val v = this?.attributes?.get(name)) {
            null, JSONObject.NULL -> ""
            is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
            else -> v.toString()
        }
    }
}

/**
 * `evaluateCoverState`: the picture a media player shows, which outlives the entity's own a little. A picture stays
 * through a state that names none, goes with the player's being off, and two seconds after it turns idle ([fadesAt]).
 */
internal class BubbleCover(private val forceIcon: Boolean) {
    private var kept: Picture? = null
    private var lastState = ""
    private var lastPlaying = ""

    /** The uptime an idle player's picture goes at, or null. */
    var fadesAt: Long? = null
        private set

    /** [playing] tells a new picture at the same address ([BubbleMedia.playing]). */
    data class Picture(val url: String, val playing: String)

    /** The picture for [url] (the entity's, or null), [state] and [playing] at [now]. */
    fun show(url: String?, state: String, playing: String, now: Long): Picture? {
        val at = state.lowercase(java.util.Locale.ROOT)
        val idle = at == "idle"
        val given = url?.takeIf { it.isNotEmpty() && !forceIcon }?.let { Picture(it, playing) }
        // Read only with a picture to tell apart: else it stays what it was, an empty one (`rawCover || cachedUrl`).
        val print = if (given != null || kept != null) playing else ""
        val another = given == null && !idle && print.isNotEmpty() && print != lastPlaying
        lastPlaying = print
        if (at != lastState) {
            fadesAt = if (idle && kept != null) now + FADE_AFTER_MS else null
            lastState = at
        }
        val reset = forceIcon || at in RESETS
        if (given != null && given != kept) {
            fadesAt = null
            kept = given
        } else if ((reset || another) && given == null && kept != null) {
            fadesAt = null
            kept = null
        }
        if (fadesAt?.let { now >= it } == true) {
            fadesAt = null
            kept = null
        }
        return kept
    }

    companion object {
        const val FADE_AFTER_MS = 2_000L
        private val RESETS = setOf("off", "unavailable", "unknown", "standby")
    }
}
