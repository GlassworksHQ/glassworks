package dev.glassworks.avtransport

/** Where playback is, as control points see it. */
public enum class TransportState(internal val wire: String) {
    /** Nothing to play: no URI set, or it was cleared. */
    NO_MEDIA("NO_MEDIA_PRESENT"),

    /** A URI is set and not playing. */
    STOPPED("STOPPED"),

    /** Loading or buffering before it plays. */
    TRANSITIONING("TRANSITIONING"),

    /** Playing. */
    PLAYING("PLAYING"),

    /** Paused where it is. */
    PAUSED("PAUSED_PLAYBACK"),
}

/**
 * What a control point said about the media, read from the DIDL-Lite it sent with the URI. Every field may be
 * missing: control points send as little as nothing, and the library never fails an action over metadata it
 * can't read.
 */
public data class MediaMetadata(
    /** The title (`dc:title`). */
    val title: String? = null,
    /** The artist (`upnp:artist`, else `dc:creator`). */
    val artist: String? = null,
    /** The album (`upnp:album`). */
    val album: String? = null,
    /** Where to fetch a picture for it (`upnp:albumArtURI`). */
    val albumArtUri: String? = null,
    /** What it is, such as `object.item.audioItem.musicTrack` or `object.item.videoItem` (`upnp:class`). */
    val upnpClass: String? = null,
    /** The MIME type from the resource's protocol info, such as `audio/mpeg` or `video/mp4`. */
    val mimeType: String? = null,
    /** How long it is, in milliseconds, when the resource says. */
    val durationMs: Long? = null,
    /** The DIDL-Lite document as the control point sent it. */
    val didl: String = "",
) {
    /** True when [upnpClass] or [mimeType] say it's audio. */
    val isAudio: Boolean get() = upnpClass?.startsWith("object.item.audioItem") == true || mimeType?.startsWith("audio/") == true

    /** True when [upnpClass] or [mimeType] say it's video. */
    val isVideo: Boolean get() = upnpClass?.startsWith("object.item.videoItem") == true || mimeType?.startsWith("video/") == true

    /** True when [upnpClass] or [mimeType] say it's a picture. */
    val isImage: Boolean get() = upnpClass?.startsWith("object.item.imageItem") == true || mimeType?.startsWith("image/") == true
}

/** DIDL-Lite, the metadata UPnP AV control points send along with a URI. */
internal object Didl {
    /**
     * Reads the first item (or container) of [didl]. [uri] picks the `res` element that names it, for the MIME type
     * and duration; without a match the first `res` is used. Null when [didl] is blank or isn't DIDL-Lite.
     */
    fun parse(didl: String, uri: String?): MediaMetadata? {
        if (didl.isBlank()) return null
        val root = Xml.parse(didl) ?: return null
        if (Xml.localName(root) != "DIDL-Lite") return null
        val item = Xml.children(root).firstOrNull { Xml.localName(it) == "item" || Xml.localName(it) == "container" }
            ?: return MediaMetadata(didl = didl)
        val res = Xml.children(item).filter { Xml.localName(it) == "res" }
        val main = res.firstOrNull { uri != null && it.textContent.trim() == uri } ?: res.firstOrNull()
        val protocolInfo = main?.getAttribute("protocolInfo").orEmpty()
        val mime = protocolInfo.split(':').getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() && it != "*" }
        return MediaMetadata(
            title = Xml.childText(item, "title"),
            artist = Xml.childText(item, "artist") ?: Xml.childText(item, "creator"),
            album = Xml.childText(item, "album"),
            albumArtUri = Xml.childText(item, "albumArtURI"),
            upnpClass = Xml.childText(item, "class"),
            mimeType = mime,
            durationMs = main?.getAttribute("duration")?.let(Times::parse)?.takeIf { it > 0 },
            didl = didl,
        )
    }
}

/** UPnP AV's time strings: `H+:MM:SS[.F+]` or `H+:MM:SS[.F0/F1]`. */
internal object Times {
    private val TIME = Regex("""^\s*\+?(\d{1,6}):(\d{1,2}):(\d{1,2})(?:\.(\d{1,9})(?:/(\d{1,9}))?)?\s*$""")

    /** Milliseconds, or null when [text] isn't a time. */
    fun parse(text: String): Long? {
        val m = TIME.matchEntire(text) ?: return null
        val (h, mm, ss, f0, f1) = m.destructured
        val minutes = mm.toLong()
        val seconds = ss.toLong()
        if (minutes > 59 || seconds > 59) return null
        val fraction = when {
            f0.isEmpty() -> 0L
            f1.isNotEmpty() -> f1.toLong().let { d -> if (d == 0L) return null else f0.toLong() * 1000 / d }
            else -> (f0 + "00").take(3).toLong()
        }
        if (fraction >= 1000) return null
        return ((h.toLong() * 60 + minutes) * 60 + seconds) * 1000 + fraction
    }

    /** `H:MM:SS`, whole seconds. */
    fun format(ms: Long): String {
        val s = (ms.coerceAtLeast(0)) / 1000
        return "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    }
}
