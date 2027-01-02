/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichAlbum
import dev.glassworks.immich.ImmichAsset
import dev.glassworks.immich.ImmichClient
import dev.glassworks.immich.ImmichException
import dev.glassworks.immich.ImmichHttp
import dev.glassworks.immich.ImmichServer
import dev.glassworks.immich.ImmichVersion
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Photos from an Immich album, light on a wall panel: the album's image list is fetched at most every
 * [LIST_EVERY_MS], one request runs at a time (the caller's single worker), requests are paced to [CALLS_PER_MINUTE],
 * and only previews come down, each capped at [ImmichClient.MAX_PREVIEW] (20 MiB), as Core's HaPhotos caps its own. A
 * video that plays ([video]) is read as it goes.
 *
 * The settings' connection and the screensaver's worker share it, one call at a time. Every call blocks.
 */
internal class ImmichSource(
    private val http: (ImmichServer) -> ImmichHttp = { ImmichHttp.urlConnection(USER_AGENT) },
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    /** What the settings show: connected (with the version and albums), or why not. */
    sealed interface Status {
        /** No address or key yet. */
        object NotSet : Status

        /** Connected to [version]; [albums] the key's user can see. [plainHttp]: the key travels unencrypted on the LAN. */
        class Connected(val version: ImmichVersion, val albums: List<ImmichAlbum>, val plainHttp: Boolean) : Status

        /** The address isn't one Photos uses: not https, or plain http to a host off the local network. */
        object BadAddress : Status

        /** Immich refused or failed, for [reason]; [version] when the server was too old. */
        class Failed(val reason: ImmichException.Reason, val version: ImmichVersion?) : Status
    }

    private var client: ImmichClient? = null
    private var clientFor: Pair<String, String>? = null
    private var images: List<ImmichAsset> = emptyList()
    private var imagesFor: Pair<String, Boolean>? = null
    private var listedAt = 0L
    private val calls = ArrayDeque<Long>()
    private val again = AtomicBoolean()

    /** Whether the last address couldn't be looked up, so nobody knows if it's one to use. */
    private var unresolved = false

    /**
     * Connects to [url] with [key]: the version (refused below 2.0.0), the key, then the album list. For the settings.
     * Blocks; never logs or returns the key.
     */
    @Synchronized fun connect(url: String, key: String?): Status {
        if (url.isBlank() || key.isNullOrBlank()) return Status.NotSet
        val c = client(url, key) ?: return if (unresolved) Status.Failed(ImmichException.Reason.UNREACHABLE, null) else Status.BadAddress
        return try {
            pace()
            val version = c.connect()
            pace()
            Status.Connected(version, c.albums(), c.server.plainHttp)
        } catch (e: ImmichException) {
            val version = if (e.reason == ImmichException.Reason.TOO_OLD) runCatching { c.version() }.getOrNull() else null
            Status.Failed(e.reason, version)
        }
    }

    /**
     * Copies the [position]th image of [album] (in the album's order, wrapping), or with [videos] the still of a video
     * among them, to a temp file in [cache] and decodes it with [decode], which gets the file and must be done with it before returning: the file goes after. Returns
     * null for no image, or a failure (quiet: the screensaver keeps the picture it has). [cancelled] is asked once this
     * has the source (a settings connection may have held it) and again before the download: a screensaver closed
     * meanwhile starts no network call. [missing] hears why there's nothing, and [count] how many there are in the album.
     */
    @Synchronized fun <T> photo(
        url: String, key: String?, album: String, cache: File, position: Int, videos: Boolean = false,
        cancelled: () -> Boolean = { false }, missing: (Missing) -> Unit = {}, count: (Int) -> Unit = {}, decode: (File, ImmichAsset) -> T?,
    ): T? {
        if (cancelled()) return null
        if (url.isBlank() || key.isNullOrBlank()) return null.also { missing(Missing.NotSet) }
        if (album.isBlank()) return null.also { missing(Missing.NoAlbum) }
        val c = client(url, key) ?: return null.also { missing(if (unresolved) Missing.Immich(ImmichException.Reason.UNREACHABLE) else Missing.BadAddress) }
        if (again.getAndSet(false)) imagesFor = null
        return try {
            if (imagesFor != album to videos || now() - listedAt >= LIST_EVERY_MS || images.isEmpty() && now() - listedAt >= EMPTY_RETRY_MS) {
                pace()
                images = if (videos) c.albumAssets(album) else c.albumImages(album).map { ImmichAsset(it, video = false) }
                imagesFor = album to videos
                listedAt = now()
            }
            count(images.size)
            if (images.isEmpty()) missing(Missing.EmptyAlbum)
            if (images.isEmpty() || cancelled()) return null
            val asset = images[position % images.size]
            val file = File.createTempFile("immich", ".tmp", cache)
            try {
                pace()
                file.outputStream().use { c.preview(asset.id, it) }
                decode(file, asset).also { if (it == null) missing(Missing.Broken) }
            } catch (e: ImmichException) {
                // Only this one: deleted since the list came, too large, or nothing an image comes as.
                if (e.reason !in ABOUT_ONE) throw e
                missing(Missing.Broken)
                null
            } finally {
                file.delete()
            }
        } catch (e: ImmichException) {
            missing(Missing.Immich(e.reason))
            null
        } catch (_: IllegalArgumentException) {
            missing(Missing.NoAlbum)
            null
        }
    }

    /**
     * The bytes of video [id], which [photo] just gave the still of; the caller opens and closes them. Null when the
     * address or key isn't one to use. Its first call counts with the others. The ones a player needs to jump about in it
     * come as it plays, and [VideoBytes] limits those. [cancelled] as for [photo].
     */
    @Synchronized fun video(url: String, key: String?, id: String, cancelled: () -> Boolean = { false }): VideoBytes? {
        if (key.isNullOrBlank() || cancelled()) return null
        val c = client(url, key) ?: return null
        pace()
        return VideoBytes { from -> c.video(id, from) }
    }

    /**
     * The next picture lists its album again, for somebody who just changed it in Immich and asks for it. Any thread, and
     * never waits: the others hold this object through the network, and for up to a minute while they pace their calls.
     */
    fun listAgain() = again.set(true)

    /** One client per address and key; a change of either makes a new one and forgets the list. */
    private fun client(url: String, key: String): ImmichClient? {
        if (clientFor == url to key) return client
        unresolved = false
        // A name that can't be looked up, as before the Wi-Fi is up, isn't a bad address: it's worth another try.
        val server = ImmichServer.parse(url) { host ->
            try { resolve(host) } catch (_: IOException) { unresolved = true; emptyList() }
        } ?: return null
        images = emptyList()
        imagesFor = null
        listedAt = 0L
        client = ImmichClient(server, key, http(server))
        clientFor = url to key
        return client
    }

    /** At most [CALLS_PER_MINUTE] calls in any minute: waits for the oldest to age out. */
    private fun pace() {
        while (calls.size >= CALLS_PER_MINUTE) {
            val wait = calls.first() + 60_000L - now()
            if (wait <= 0) calls.removeFirst() else sleep(wait)
        }
        calls.addLast(now())
    }

    companion object {
        /** The album's image list is fetched again at most this often. */
        const val LIST_EVERY_MS = 15 * 60 * 1000L

        /** An empty album is looked at again sooner, so photos added to it show without waiting a quarter hour. */
        const val EMPTY_RETRY_MS = 60 * 1000L

        /** Calls to Immich in any minute, as Core paces Home Assistant's media. */
        const val CALLS_PER_MINUTE = 12

        /** Failures of a picture that say nothing about the others. */
        private val ABOUT_ONE = setOf(ImmichException.Reason.NOT_FOUND, ImmichException.Reason.TOO_LARGE, ImmichException.Reason.BAD_RESPONSE)

        private const val USER_AGENT = "glassworks-photos/1.2"
    }
}
