/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException

/** Who sent what plays: the source chip's words. DLNA comes as its own source. */
enum class VideoSource(val label: String) {
    HOME_ASSISTANT("Home Assistant"),
    /** A phone or computer that cast it ([FcastSource]). FCast is FUTO's name for the protocol: the chip says it as senders do. */
    FCAST("FCast"),
}

/**
 * One thing to play: the [url] the player fetches, the words it shows ([title], [subtitle]), a picture for audio
 * ([artwork]) and where to start ([startMs]).
 */
data class VideoItem(
    val url: String,
    val title: String,
    val subtitle: String = "",
    val artwork: String? = null,
    val startMs: Long = 0,
    val source: VideoSource = VideoSource.HOME_ASSISTANT,
    /** Request headers a sender asked for (FCast); none from Home Assistant. */
    val headers: Map<String, String> = emptyMap(),
    /** The stream's MIME type as a sender gave it (FCast); null from Home Assistant. */
    val mimeType: String? = null,
    /** Show video controls automatically. A tap can always bring them back. */
    val controls: Boolean = true,
) {
    /**
     * The link looks like audio (its MIME type is audio, or its path ends in an audio file's extension): the player
     * starts as the audio halo, instead of full screen until the stream shows it has no picture.
     */
    val looksLikeAudio: Boolean get() {
        if (mimeType?.trim()?.startsWith("audio/", ignoreCase = true) == true) return true
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        return AUDIO.any { path.endsWith(".$it") }
    }

    private companion object {
        val AUDIO = listOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav")
    }
}

/**
 * Reads the `play_media` action's fields into a [VideoItem], or throws [IllegalArgumentException] with the problem in
 * words, which the script's trace shows.
 *
 * Any http or https URL plays (maintainer, 2026-12-05): the action comes only from Home Assistant with the API key, and
 * the panel fetches it as it would any other media. A path (`/media/local/clip.mp4?authSig=…`) is on the panel's own
 * Home Assistant. Nothing is sent with the request: no token, no cookie.
 */
object VideoRequest {
    /** The longest URL taken: Home Assistant's signed paths are a few hundred characters. */
    const val MAX_URL = 4096

    fun parse(url: String, title: String, data: String, haBase: String?): VideoItem {
        val target = resolve(url, haBase, "url")
        val json = data.trim()
        val o = if (json.isEmpty()) JSONObject() else try {
            JSONObject(json)
        } catch (_: JSONException) {
            throw IllegalArgumentException("data isn't a JSON object. Pass \"{}\" for none.")
        }
        // A JSON null (Home Assistant's `tojson` writes them) is the same as leaving the field out.
        fun text(key: String) = if (o.isNull(key)) "" else o.optString(key, "").trim()
        val subtitle = text("subtitle")
        val artwork = text("artwork").takeIf { it.isNotEmpty() }?.let { resolve(it, haBase, "artwork") }
        val start = if (!o.isNull("start")) {
            val s = o.optDouble("start", Double.NaN)
            if (!s.isFinite() || s < 0) throw IllegalArgumentException("start is a number of seconds from 0.")
            (s * 1000).toLong()
        } else 0L
        // optBoolean also accepts the string "false". Only the JSON boolean opts out.
        return VideoItem(target, title.trim(), subtitle, artwork, start, controls = o.opt("controls") != false)
    }

    /** [ref] as an absolute http(s) URL; a path goes on [haBase]'s origin. */
    fun resolve(ref: String, haBase: String?, field: String): String {
        val r = ref.trim()
        if (r.isEmpty()) throw IllegalArgumentException("$field is empty.")
        if (r.length > MAX_URL) throw IllegalArgumentException("$field is longer than $MAX_URL characters.")
        if (r.any { it.code < 0x21 || it.code == 0x7F || it == '\\' }) throw IllegalArgumentException("$field has spaces or control characters.")
        val absolute = when {
            r.startsWith("//") -> throw IllegalArgumentException("$field needs its scheme: http:// or https://.")
            r.startsWith("/") -> (origin(haBase) ?: throw IllegalArgumentException("$field is a path, and the panel has no Home Assistant address.")) + r
            else -> r
        }
        val u = parse(absolute) ?: throw IllegalArgumentException("$field isn't a valid URL.")
        val scheme = u.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") throw IllegalArgumentException("$field must start with http:// or https://.")
        // A LAN name with an underscore (my_nas.local) has no host to java.net.URI, but an authority the player resolves.
        if (u.host.isNullOrEmpty() && u.rawAuthority.isNullOrEmpty()) throw IllegalArgumentException("$field has no host.")
        return absolute
    }

    private fun origin(base: String?): String? {
        val u = base?.trim()?.let(::parse) ?: return null
        val scheme = u.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        // An underscore LAN name (my_nas.local) has no host to java.net.URI but an authority, as absolute links do.
        if ((u.host == null && u.rawAuthority.isNullOrEmpty()) || u.rawUserInfo != null) return null
        return "$scheme://${u.rawAuthority}"
    }

    private fun parse(s: String): URI? = try { URI(s) } catch (_: URISyntaxException) { null }
}
