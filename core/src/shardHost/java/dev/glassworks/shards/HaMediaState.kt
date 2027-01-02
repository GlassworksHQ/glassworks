/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.auth.HaAuth
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState
import java.io.OutputStream
import java.net.HttpURLConnection
import java.util.Calendar
import java.util.TimeZone

/** A Home Assistant media player's state and attributes, as text over ESPHome, as a [MediaPlayerState]. */
internal object HaMediaState {
    const val NAME = "friendly_name"
    const val FEATURES = "supported_features"
    const val TITLE = "media_title"
    const val ARTIST = "media_artist"
    const val ALBUM = "media_album_name"
    const val TYPE = "media_content_type"
    const val DURATION = "media_duration"
    const val POSITION = "media_position"
    const val POSITION_AT = "media_position_updated_at"
    const val PICTURE = "entity_picture"

    /** Home Assistant's own copy, when [PICTURE] is an address on the internet. */
    const val PICTURE_LOCAL = "entity_picture_local"

    val UNKNOWN = MediaPlayerState(MediaPlayback.UNAVAILABLE)

    // Home Assistant's MediaPlayerEntityFeature.
    private const val PAUSE = 1
    private const val SEEK = 2
    private const val PREVIOUS = 16
    private const val NEXT = 32
    private const val PLAY = 16384

    /** [values] by attribute, the state under null. */
    fun of(values: Map<String?, String>, artwork: String?, positionTime: Long): MediaPlayerState {
        val playback = when (values[null]) {
            "playing" -> MediaPlayback.PLAYING
            "buffering" -> MediaPlayback.BUFFERING
            "paused" -> MediaPlayback.PAUSED
            "idle", "on" -> MediaPlayback.IDLE
            "off", "standby" -> MediaPlayback.OFF
            else -> return if (values.isEmpty()) UNKNOWN else MediaPlayerState(MediaPlayback.UNAVAILABLE, name = values[NAME])
        }
        val features = values[FEATURES]?.toDoubleOrNull()?.toInt() ?: 0
        val position = ms(values[POSITION])
        return MediaPlayerState(
            playback, values[NAME], values[TITLE], values[ARTIST], values[ALBUM], values[TYPE], artwork,
            durationMs = ms(values[DURATION])?.takeIf { it > 0 },
            positionAtMs = position,
            positionTimeMs = if (position == null) 0 else positionTime,
            commands = buildSet {
                if (features and PLAY != 0) add(MediaCommand.PLAY)
                if (features and PAUSE != 0) add(MediaCommand.PAUSE)
                if (features and NEXT != 0) add(MediaCommand.NEXT)
                if (features and PREVIOUS != 0) add(MediaCommand.PREVIOUS)
            },
            canSeek = features and SEEK != 0,
        )
    }

    fun same(a: MediaPlayerState, b: MediaPlayerState) = a.playback == b.playback && a.name == b.name && a.title == b.title &&
        a.artist == b.artist && a.album == b.album && a.contentType == b.contentType && a.artwork == b.artwork &&
        a.durationMs == b.durationMs && a.positionAtMs == b.positionAtMs && a.positionTimeMs == b.positionTimeMs &&
        a.commands == b.commands && a.canSeek == b.canSeek

    private fun ms(seconds: String?): Long? =
        seconds?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..1e8 }?.let { (it * 1000).toLong() }

    // Python's str() of a datetime: 2026-12-24 15:04:05.123456+00:00, with or without the fraction.
    private val TIME = Regex("(\\d{4})-(\\d\\d)-(\\d\\d)[ T](\\d\\d):(\\d\\d):(\\d\\d)(?:\\.(\\d{1,6})\\d*)?(?:Z|([+-])(\\d\\d):(\\d\\d))")

    /** [text] in ms since 1970, or null when it isn't a time with a zone. */
    fun time(text: String?): Long? {
        val m = TIME.matchEntire(text ?: return null)?.groupValues ?: return null
        val at = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(m[1].toInt(), m[2].toInt() - 1, m[3].toInt(), m[4].toInt(), m[5].toInt(), m[6].toInt())
        }.timeInMillis + (m[7].padEnd(3, '0').take(3).toLongOrNull() ?: 0)
        val zone = if (m[8].isEmpty()) 0 else (m[9].toInt() * 60 + m[10].toInt()) * 60_000L
        return if (m[8] == "-") at + zone else at - zone
    }
}

/**
 * A media player's picture from the panel's own Home Assistant, as [HaPhotos] fetches photos: no other server, no redirects,
 * no sign-in sent. Home Assistant's address for a picture carries its own short-lived token, so it's never logged.
 */
internal object HaArtwork {
    /** [base]: the panel's Home Assistant, when it isn't signed in. Off the main thread. */
    fun fetch(base: String?, picture: String, out: OutputStream, wanted: () -> Boolean): Boolean {
        val home = HaAuth.stored?.haBase ?: base ?: return false
        val url = HaPhotos.sameOrigin(home, picture) ?: return false
        return try {
            HaPhotos.download(url.openConnection() as HttpURLConnection, out, wanted)
        } catch (_: java.io.IOException) {
            false
        }
    }
}
