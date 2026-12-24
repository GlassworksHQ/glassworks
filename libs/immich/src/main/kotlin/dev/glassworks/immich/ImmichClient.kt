/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Why a call to Immich failed, as a [reason] an app words for people, and a message for its log. Never holds the key.
 *
 * @property reason What went wrong, as one of [Reason].
 */
public class ImmichException(public val reason: Reason, message: String) : IOException(message) {
    /** The kinds of failure, stable across releases, so an app can word each one. */
    public enum class Reason {
        /** The server didn't answer: offline, a wrong address, a timeout. */
        UNREACHABLE,

        /** Something answered, but not Immich's API (no version where Immich has one). */
        NOT_IMMICH,

        /** Immich older than [ImmichClient.MIN_VERSION]. */
        TOO_OLD,

        /** The API key was refused (401): wrong, deleted, or not set. */
        BAD_KEY,

        /** The key lacks a permission the call needs (403): see [ImmichClient.PERMISSIONS]. */
        MISSING_PERMISSION,

        /** No such album or asset, or not one the key's user can see (404). */
        NOT_FOUND,

        /** A preview larger than the cap the caller gave. */
        TOO_LARGE,

        /** The server answered with a redirect, which this client never follows. */
        REDIRECTED,

        /** Any other answer the client can't use. */
        BAD_RESPONSE,
    }
}

/**
 * An Immich server's version, as `GET /api/server/version` gives it.
 *
 * @property major The major version: 2 in 2.1.0.
 * @property minor The minor version: 1 in 2.1.0.
 * @property patch The patch version: 0 in 2.1.0.
 */
public class ImmichVersion(public val major: Int, public val minor: Int, public val patch: Int) : Comparable<ImmichVersion> {
    /** Older is less: by major, then minor, then patch, as numbers. */
    override fun compareTo(other: ImmichVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    /** The same version. */
    override fun equals(other: Any?): Boolean = other is ImmichVersion && compareTo(other) == 0

    /** From all three parts, as [equals] compares them. */
    override fun hashCode(): Int = (major * 1000 + minor) * 1000 + patch

    /** `2.0.0`. */
    override fun toString(): String = "$major.$minor.$patch"
}

/**
 * One album the key's user can see.
 *
 * @property id Its id, a UUID: what [ImmichClient.albumImages] takes, and what to save as the chosen album.
 * @property name Its name, as people gave it.
 * @property assetCount How many assets it holds, videos among them.
 * @property coverAssetId Its cover's asset id, or null for an album without one.
 */
public class ImmichAlbum(public val id: String, public val name: String, public val assetCount: Int, public val coverAssetId: String?)

/**
 * One photo or video of an album.
 *
 * @property id Its id, a UUID: what [ImmichClient.preview] and [ImmichClient.video] take.
 * @property video Whether it's a video. A video has a preview too, a still of it.
 */
public class ImmichAsset(public val id: String, public val video: Boolean)

/**
 * A video's bytes from where [ImmichClient.video] was asked to start, read once. [close] ends the download.
 *
 * @property body The bytes, from the position asked for.
 * @property length The whole video's size in bytes, or -1 when the server didn't say.
 */
public class ImmichVideo internal constructor(
    public val body: InputStream,
    public val length: Long,
    private val response: ImmichHttp.Response,
) : Closeable {
    /** Cuts the connection, from any thread, which ends a read that waits for the server. [close] is still due after it. */
    public fun disconnect(): Unit = response.disconnect()

    /** Ends the download, however much of it was read. Not while another thread reads [body]. */
    override fun close(): Unit = response.close()
}

/**
 * An Immich server's photos, for a screensaver: its version, the albums the API key's user can see, an album's images,
 * and each image's preview, the JPEG Immich resizes on the server, so a panel never decodes a 40-megapixel original.
 * For an album's videos too, the copy Immich plays in a browser.
 *
 * Every call but [version] sends [apiKey] as `x-api-key`, and needs the key's permissions in [PERMISSIONS]. Nothing
 * here logs or returns the key. Calls block: make them off the main thread. Redirects are refused
 * ([ImmichException.Reason.REDIRECTED]), and answers are capped, so a server can't make a panel read without end.
 *
 * It works with Immich [MIN_VERSION] (2.0.0) and later; CI checks it against 2.0.0 and 3.4.2. [connect] refuses an
 * older server.
 *
 * @property server The server it calls ([ImmichServer.parse]).
 */
public class ImmichClient(
    public val server: ImmichServer,
    private val apiKey: String,
    private val http: ImmichHttp = ImmichHttp.urlConnection(USER_AGENT),
) {
    init {
        require(apiKey.isNotBlank() && apiKey.none { it.isWhitespace() || it.code < 0x20 }) { "an API key is one word" }
    }

    /** The server's version. Needs no key. */
    public fun version(): ImmichVersion {
        val o = json("GET", "/server/version", key = false, notFound = ImmichException.Reason.NOT_IMMICH) as? Map<*, *>
            ?: throw ImmichException(ImmichException.Reason.NOT_IMMICH, "no version object")
        fun part(k: String) = (o[k] as? Long)?.toInt() ?: throw ImmichException(ImmichException.Reason.NOT_IMMICH, "no $k in the version")
        return ImmichVersion(part("major"), part("minor"), part("patch"))
    }

    /**
     * The server's version, refused when it's older than [MIN_VERSION], then the key checked with a call that needs
     * `album.read`. Returns the version, for a settings page's "Connected to Immich 2.1.0".
     */
    public fun connect(): ImmichVersion {
        val v = version()
        if (v < MIN_VERSION) throw ImmichException(ImmichException.Reason.TOO_OLD, "Immich $v is older than $MIN_VERSION")
        albums()
        return v
    }

    /** The albums the key's user owns or has been shared, in the server's order. Needs `album.read`. */
    public fun albums(): List<ImmichAlbum> {
        val list = json("GET", "/albums") as? List<*> ?: throw bad("albums aren't a list")
        return list.take(MAX_ALBUMS).mapNotNull { a ->
            val o = a as? Map<*, *> ?: return@mapNotNull null
            val id = (o["id"] as? String)?.takeIf(ID::matches) ?: return@mapNotNull null
            ImmichAlbum(id, o["albumName"] as? String ?: "", (o["assetCount"] as? Long)?.toInt() ?: 0,
                (o["albumThumbnailAssetId"] as? String)?.takeIf(ID::matches))
        }
    }

    /**
     * The ids of album [albumId]'s images, videos left out, at most [max], in pages of [PAGE_SIZE]. Needs `asset.read`
     * (Immich lists an album's assets through its metadata search).
     */
    public fun albumImages(albumId: String, max: Int = MAX_IMAGES): List<String> = list(albumId, max, videos = false).map { it.id }

    /**
     * Album [albumId]'s photos and videos together, in the server's order, at most [max], in pages of [PAGE_SIZE].
     * Needs `asset.read`, as [albumImages] does.
     */
    public fun albumAssets(albumId: String, max: Int = MAX_IMAGES): List<ImmichAsset> = list(albumId, max, videos = true)

    private fun list(albumId: String, max: Int, videos: Boolean): List<ImmichAsset> {
        requireId(albumId)
        val found = ArrayList<ImmichAsset>()
        val type = if (videos) "" else "\"type\":\"IMAGE\","
        var page = 1
        // A server whose nextPage doesn't move forward, with pages of only videos, would otherwise never let go:
        // each page must be later than the last, and there are at most as many pages as max needs, and a few more.
        val maxPages = (max + PAGE_SIZE - 1) / PAGE_SIZE + EXTRA_PAGES
        var pages = 0
        while (found.size < max && pages++ < maxPages) {
            val body = "{\"albumIds\":[${Json.quote(albumId)}],$type\"page\":$page,\"size\":$PAGE_SIZE}"
            val o = json("POST", "/search/metadata", body = body.toByteArray(Charsets.UTF_8)) as? Map<*, *> ?: throw bad("no search answer")
            val assets = o["assets"] as? Map<*, *> ?: throw bad("no assets in the search answer")
            val items = assets["items"] as? List<*> ?: throw bad("no items in the search answer")
            for (item in items) {
                val a = item as? Map<*, *> ?: continue
                // Without videos the search asks for images only; a server that ignores the filter still gets its videos
                // skipped. Sound recordings and other files never count.
                val video = a["type"] == "VIDEO"
                if (a["type"] != null && a["type"] != "IMAGE" && !(video && videos)) continue
                (a["id"] as? String)?.takeIf(ID::matches)?.let { found += ImmichAsset(it, video) }
                if (found.size >= max) break
            }
            val next = assets["nextPage"]
            if (next == null || items.isEmpty()) break
            val following = (next as? String)?.toIntOrNull() ?: (next as? Long)?.toInt() ?: break
            if (following <= page) break
            page = following
        }
        return found
    }

    /**
     * Copies asset [assetId]'s preview (the server's resized JPEG, `size=preview`) to [out], at most [maxBytes]. Returns
     * the bytes copied. Needs `asset.view`. Throws [ImmichException.Reason.TOO_LARGE] past [maxBytes]; [out] may then
     * hold part of it, so write to a file of its own and discard it.
     */
    public fun preview(assetId: String, out: OutputStream, maxBytes: Long = MAX_PREVIEW): Long {
        requireId(assetId)
        send("GET", "/assets/$assetId/thumbnail?size=preview", key = true, body = null).use { r ->
            check(r, ImmichException.Reason.NOT_FOUND)
            val declared = r.headers["content-length"]?.toLongOrNull()
            if (declared != null && declared > maxBytes) throw ImmichException(ImmichException.Reason.TOO_LARGE, "the preview is $declared bytes")
            return copyCapped(r.body, out, maxBytes)
        }
    }

    /**
     * Opens video [assetId] at byte [from], to read as it plays: the copy Immich made for browsers when it has one, else
     * the original. The caller closes it. Needs `asset.view`, as [preview] does. Nothing is capped here, because a player
     * reads only what it plays.
     */
    public fun video(assetId: String, from: Long = 0): ImmichVideo {
        requireId(assetId)
        require(from >= 0) { "a position in the video" }
        val r = send("GET", "/assets/$assetId/video/playback", key = true, body = null, range = "bytes=$from-")
        try {
            check(r, ImmichException.Reason.NOT_FOUND)
            // Without a range the whole video comes from its start, which is right only when that's what was asked for.
            val length = when {
                r.status == 206 -> {
                    val (start, size) = RANGE.matchEntire(r.headers["content-range"].orEmpty().trim())?.destructured
                        ?: throw bad("no range in the server's answer")
                    if (start.toLongOrNull() != from) throw bad("another part of the video than asked for")
                    size.toLongOrNull()
                }
                r.status == 200 && from == 0L -> r.headers["content-length"]?.toLongOrNull()?.takeIf { it >= 0 }
                else -> throw bad("the server doesn't send part of a video")
            }
            return ImmichVideo(r.body, length ?: -1, r)
        } catch (e: ImmichException) {
            r.close()
            throw e
        }
    }

    private fun json(method: String, path: String, key: Boolean = true, body: ByteArray? = null,
                     notFound: ImmichException.Reason = ImmichException.Reason.NOT_FOUND): Any? =
        send(method, path, key, body).use { r ->
            check(r, notFound)
            val bytes = ByteArrayOutputStream()
            copyCapped(r.body, bytes, MAX_JSON)
            try {
                Json.parse(bytes.toString("UTF-8"))
            } catch (e: Json.Error) {
                throw ImmichException(if (notFound == ImmichException.Reason.NOT_IMMICH) notFound else ImmichException.Reason.BAD_RESPONSE,
                    "not JSON from $path: ${e.message}")
            }
        }

    private fun send(method: String, path: String, key: Boolean, body: ByteArray?, range: String? = null): ImmichHttp.Response {
        val headers = LinkedHashMap<String, String>()
        headers["accept"] = "application/json"
        if (key) headers["x-api-key"] = apiKey
        if (body != null) headers["content-type"] = "application/json"
        if (range != null) {
            headers["range"] = range
            // Android asks for gzip by itself, and a proxy that packs its answer sends no ranges.
            headers["accept-encoding"] = "identity"
        }
        return try {
            http.send(ImmichHttp.Request(method, server.api + path, headers, body))
        } catch (e: ImmichException) {
            throw e
        } catch (e: IOException) {
            throw ImmichException(ImmichException.Reason.UNREACHABLE, "${server.host} didn't answer: ${e.javaClass.simpleName}")
        }
    }

    private fun check(r: ImmichHttp.Response, notFound: ImmichException.Reason) {
        val reason = when (r.status) {
            in 200..299 -> return
            in 300..399 -> ImmichException.Reason.REDIRECTED
            401 -> ImmichException.Reason.BAD_KEY
            403 -> ImmichException.Reason.MISSING_PERMISSION
            404 -> notFound
            else -> if (notFound == ImmichException.Reason.NOT_IMMICH) ImmichException.Reason.NOT_IMMICH else ImmichException.Reason.BAD_RESPONSE
        }
        throw ImmichException(reason, "HTTP ${r.status}")
    }

    private fun bad(what: String) = ImmichException(ImmichException.Reason.BAD_RESPONSE, what)

    private fun requireId(id: String) = require(ID.matches(id)) { "not an Immich id" }

    private fun copyCapped(input: InputStream, out: OutputStream, max: Long): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return total
            total += n
            if (total > max) throw ImmichException(ImmichException.Reason.TOO_LARGE, "more than $max bytes")
            out.write(buf, 0, n)
        }
    }

    /** The client's limits and what it needs. */
    public companion object {
        /** The oldest Immich this client talks to. CI checks it against this and 3.4.2. */
        public val MIN_VERSION: ImmichVersion = ImmichVersion(2, 0, 0)

        /** The API key permissions the calls need: albums, an album's assets, and their previews and videos. */
        public val PERMISSIONS: List<String> = listOf("album.read", "asset.read", "asset.view")

        /** The largest preview [preview] copies by default. */
        public const val MAX_PREVIEW: Long = 20L * 1024 * 1024

        /** Assets asked for in each page of [albumImages]. */
        public const val PAGE_SIZE: Int = 250

        /** The most [albumImages] and [albumAssets] return by default. */
        public const val MAX_IMAGES: Int = 10_000

        /** Pages [albumImages] reads beyond what its max needs, for pages thinned by videos. */
        private const val EXTRA_PAGES = 4

        /** The most albums [albums] returns. */
        public const val MAX_ALBUMS: Int = 1_000

        /** The largest JSON answer read: a page of 250 assets is well under it. */
        private const val MAX_JSON = 8L * 1024 * 1024

        private const val USER_AGENT = "glassworks-immich/0.1"

        /** Immich's ids are UUIDs: only they go into a path. */
        private val ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        /** `bytes 500-509/510`, with a star for a size the server doesn't know: the start and the size. */
        private val RANGE = Regex("""bytes (\d+)-\d+/(\d+|\*)""", RegexOption.IGNORE_CASE)
    }
}
