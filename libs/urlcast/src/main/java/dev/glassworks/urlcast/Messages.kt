package dev.glassworks.urlcast

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What a sender asked the receiver to play. Play [url] if it's set, else [content] (a DASH or HLS manifest, or a
 * playlist), as the MIME type [container] says. When [container] is `application/json`, [playlist] is the playlist
 * [content] holds; a playlist sent by [url] is yours to fetch and read with [Playlist.parse].
 */
public data class PlayRequest(
    /** The MIME type, such as `video/mp4`, `application/x-mpegURL` or `application/json` (a playlist). */
    val container: String,
    /** Where to fetch the media, or null when it comes in [content]. */
    val url: String? = null,
    /** The media itself when there's no [url]: a DASH or HLS manifest, or a playlist's JSON. */
    val content: String? = null,
    /** Where to start, in seconds. */
    val time: Double? = null,
    /** 0 to 1. */
    val volume: Double? = null,
    /** 1 is normal speed. */
    val speed: Double? = null,
    /** HTTP headers the sender wants on the request for [url]. */
    val headers: Map<String, String> = emptyMap(),
    /** The title and picture to show, if the sender sent them. */
    val metadata: Metadata? = null,
) {
    /** The playlist in [content], or null if this isn't one or it doesn't parse. */
    val playlist: Playlist? by lazy { if (isPlaylist(container)) content?.let(Playlist::parse) else null }
}

/** What to show for an item: the sender's title and a picture to go with it. */
public data class Metadata(
    /** The item's title. */
    val title: String? = null,
    /** Where to fetch a picture for it. */
    val thumbnailUrl: String? = null,
)

/** One item of a [Playlist]. Its fields mean what [PlayRequest]'s do. */
public data class MediaItem(
    /** The MIME type, such as `video/mp4` or `image/jpeg`. */
    val container: String,
    /** Where to fetch it, or null when it comes in [content]. */
    val url: String? = null,
    /** The media itself when there's no [url]: a DASH or HLS manifest. */
    val content: String? = null,
    /** Where to start, in seconds. */
    val time: Double? = null,
    /** 0 to 1. */
    val volume: Double? = null,
    /** 1 is normal speed. */
    val speed: Double? = null,
    /** Load it ahead of time. */
    val cache: Boolean? = null,
    /** How long to show it, in seconds: for images. */
    val showDuration: Double? = null,
    /** HTTP headers the sender wants on the request for [url]. */
    val headers: Map<String, String> = emptyMap(),
    /** The title and picture to show, if the sender sent them. */
    val metadata: Metadata? = null,
)

/** A list of items to play in turn, starting at [offset]. */
public data class Playlist(
    /** The items, in the order they play. */
    val items: List<MediaItem>,
    /** The index in [items] to start at. */
    val offset: Int = 0,
    /** 0 to 1, for the whole list. */
    val volume: Double? = null,
    /** 1 is normal speed, for the whole list. */
    val speed: Double? = null,
    /** How many items after the current one to load ahead of time. */
    val forwardCache: Int? = null,
    /** How many items before the current one to keep loaded. */
    val backwardCache: Int? = null,
    /** The title and picture for the list as a whole. */
    val metadata: Metadata? = null,
) {
    /** Holds [parse]. */
    public companion object {
        /** Reads a playlist from its JSON, or returns null if it isn't one. */
        @JvmStatic
        public fun parse(json: String): Playlist? = try {
            Codec.playlist(JSONObject(json))
        } catch (_: JSONException) {
            null
        }
    }
}

/** Whether the player is playing, paused, or has nothing to play. */
public enum class PlaybackState(internal val wire: Int) { IDLE(0), PLAYING(1), PAUSED(2) }

/** Where playback is, as the receiver reports it to senders. */
public data class Playback(
    /** Playing, paused, or nothing to play. */
    val state: PlaybackState,
    /** Seconds into the item. */
    val time: Double = 0.0,
    /** The item's length in seconds, 0 if unknown (a live stream). */
    val duration: Double = 0.0,
    /** How fast it plays: 1 is normal speed. */
    val speed: Double = 1.0,
    /** Which playlist item is playing, or null outside a playlist. */
    val itemIndex: Int? = null,
) {
    /** Holds [IDLE]. */
    public companion object {
        /** Nothing playing: what senders hear before the first [UrlcastReceiver.playbackChanged]. */
        @JvmField public val IDLE: Playback = Playback(PlaybackState.IDLE)
    }
}

/** A connected sender. [displayName] and [appName] come from senders that speak version 3, null before that. */
public data class Sender(
    /** This connection's number, unique while the receiver runs. */
    val id: Int,
    /** The sender's IP address, as text. */
    val address: String,
    /** The protocol version this connection speaks: 2 or 3. */
    val version: Int,
    /** The name the sender's device goes by, from its Initial message. */
    val displayName: String? = null,
    /** The sending app's name, from its Initial message. */
    val appName: String? = null,
    /** The sending app's version, from its Initial message. */
    val appVersion: String? = null,
)

/** The media events a sender can subscribe to; [UrlcastReceiver.mediaItemEvent] sends them. */
public enum class MediaItemEvent(internal val wire: Int) { START(0), END(1), CHANGE(2) }

internal fun isPlaylist(container: String) = container.substringBefore(';').trim().equals("application/json", ignoreCase = true)

/** The JSON bodies of FCast versions 2 and 3. Strict about types, lenient about what's missing. */
internal object Codec {
    fun play(o: JSONObject) = PlayRequest(
        container = o.string("container") ?: throw JSONException("container missing"),
        url = o.string("url"),
        content = o.string("content"),
        time = o.double("time"),
        volume = o.double("volume"),
        speed = o.double("speed"),
        headers = o.headers(),
        metadata = o.metadata(),
    )

    fun playlist(o: JSONObject): Playlist? {
        if (o.long("contentType") != 0L) return null
        val items = o.optJSONArray("items") ?: return null
        return Playlist(
            items = (0 until items.length()).map { item(items.getJSONObject(it)) },
            offset = o.int("offset") ?: 0,
            volume = o.double("volume"),
            speed = o.double("speed"),
            forwardCache = o.int("forwardCache"),
            backwardCache = o.int("backwardCache"),
            metadata = o.metadata(),
        )
    }

    private fun item(o: JSONObject) = MediaItem(
        container = o.string("container") ?: throw JSONException("container missing"),
        url = o.string("url"),
        content = o.string("content"),
        time = o.double("time"),
        volume = o.double("volume"),
        speed = o.double("speed"),
        cache = if (o.isNull("cache")) null else o.getBoolean("cache"),
        showDuration = o.double("showDuration"),
        headers = o.headers(),
        metadata = o.metadata(),
    )

    /** The body of a version 3 Play, PlayUpdate or Initial's play data. */
    fun playJson(p: PlayRequest): JSONObject = JSONObject().apply {
        put("container", p.container)
        p.url?.let { put("url", it) }
        p.content?.let { put("content", it) }
        p.time?.let { put("time", it) }
        p.volume?.let { put("volume", it) }
        p.speed?.let { put("speed", it) }
        if (p.headers.isNotEmpty()) put("headers", JSONObject(p.headers))
        p.metadata?.let { put("metadata", metadataJson(it)) }
    }

    fun itemJson(i: MediaItem): JSONObject = JSONObject().apply {
        put("container", i.container)
        i.url?.let { put("url", it) }
        i.content?.let { put("content", it) }
        i.time?.let { put("time", it) }
        i.volume?.let { put("volume", it) }
        i.speed?.let { put("speed", it) }
        i.cache?.let { put("cache", it) }
        i.showDuration?.let { put("showDuration", it) }
        if (i.headers.isNotEmpty()) put("headers", JSONObject(i.headers))
        i.metadata?.let { put("metadata", metadataJson(it)) }
    }

    private fun metadataJson(m: Metadata) = JSONObject().apply {
        put("type", 0)
        put("title", m.title ?: JSONObject.NULL)
        put("thumbnailUrl", m.thumbnailUrl ?: JSONObject.NULL)
    }

    /** Version 2 makes every field required; version 3 leaves out what isn't known. */
    fun playbackJson(p: Playback, version: Int, now: Long): JSONObject = JSONObject().apply {
        put("generationTime", now)
        put("state", p.state.wire)
        put("time", p.time)
        put("duration", p.duration)
        put("speed", p.speed)
        if (version >= 3) p.itemIndex?.let { put("itemIndex", it) }
    }

    fun volumeJson(volume: Double, now: Long): JSONObject = JSONObject().put("generationTime", now).put("volume", volume)

    fun versionJson(version: Int): JSONObject = JSONObject().put("version", version)

    fun initialJson(name: String, appName: String, appVersion: String, playing: PlayRequest?): JSONObject = JSONObject().apply {
        put("displayName", name)
        put("appName", appName)
        put("appVersion", appVersion)
        playing?.let { put("playData", playJson(it)) }
    }

    fun playUpdateJson(playing: PlayRequest?, now: Long): JSONObject = JSONObject().apply {
        put("generationTime", now)
        playing?.let { put("playData", playJson(it)) }
    }

    fun errorJson(message: String): JSONObject = JSONObject().put("message", message)

    fun mediaEventJson(event: MediaItemEvent, item: MediaItem, now: Long): JSONObject =
        JSONObject().put("generationTime", now).put("event", JSONObject().put("type", event.wire).put("item", itemJson(item)))

    fun keyEventJson(down: Boolean, key: String, repeat: Boolean, handled: Boolean, now: Long): JSONObject =
        JSONObject().put("generationTime", now).put(
            "event",
            JSONObject().put("type", if (down) 3 else 4).put("key", key).put("repeat", repeat).put("handled", handled),
        )

    /** A SubscribeEvent or UnsubscribeEvent body: the event type (0 to 4) and, for keys, which keys. */
    fun subscription(o: JSONObject): Pair<Int, Set<String>> {
        val e = o.getJSONObject("event")
        val type = e.int("type") ?: throw JSONException("type missing")
        if (type !in 0..4) throw JSONException("unknown event type $type")
        val keys = if (type >= 3) e.getJSONArray("keys").strings() else emptySet()
        return type to keys
    }

    private fun JSONArray.strings(): Set<String> = (0 until length()).mapTo(LinkedHashSet()) { get(it) as? String ?: throw JSONException("not a string") }

    private fun JSONObject.metadata(): Metadata? {
        if (isNull("metadata")) return null
        val m = getJSONObject("metadata")
        if (m.long("type") != 0L) return null // a kind of metadata this version doesn't know
        return Metadata(m.string("title"), m.string("thumbnailUrl"))
    }

    private fun JSONObject.headers(): Map<String, String> {
        if (isNull("headers")) return emptyMap()
        val h = getJSONObject("headers")
        return h.keys().asSequence().associateWith { h.get(it) as? String ?: throw JSONException("header $it is not a string") }
    }
}

/** The field as a string, null if missing or null, and an error if it's another type. */
internal fun JSONObject.string(name: String): String? =
    if (isNull(name)) null else get(name) as? String ?: throw JSONException("$name is not a string")

internal fun JSONObject.double(name: String): Double? =
    if (isNull(name)) null else (get(name) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: throw JSONException("$name is not a number")

internal fun JSONObject.long(name: String): Long? {
    if (isNull(name)) return null
    val n = get(name) as? Number ?: throw JSONException("$name is not a number")
    val d = n.toDouble()
    if (d != Math.floor(d) || d < 0 || d > Long.MAX_VALUE) throw JSONException("$name is not a whole number")
    return n.toLong()
}

internal fun JSONObject.int(name: String): Int? = long(name)?.let {
    if (it !in 0L..Int.MAX_VALUE.toLong()) throw JSONException("$name is out of range")
    it.toInt()
}
