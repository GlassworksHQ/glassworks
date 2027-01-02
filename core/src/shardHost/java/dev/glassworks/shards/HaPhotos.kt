/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Looper
import android.os.SystemClock
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import dev.glassworks.shard.HomeAssistantImage
import dev.glassworks.shard.HomeAssistantMedia
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shared across views in one shard session. Six slides a minute can each list and fetch. */
internal class PhotoRate(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val recent = ArrayDeque<Long>()

    @Synchronized fun admit(): Boolean {
        val time = now()
        while (recent.isNotEmpty() && time - recent.first() >= 60_000) recent.removeFirst()
        if (recent.size >= 12) return false
        recent.addLast(time)
        return true
    }
}

/** A listing is bound to one visible view and one sign-in. Neither credentials nor HA IDs leave Core. */
internal class HaPhotos(
    private val rate: PhotoRate,
    private val visible: (HomeAssistantMedia) -> Boolean,
) : HomeAssistantMedia {
    private val gateway by lazy { HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { WsHaSocket.connect(it) } }
    private var generation = 0L
    private var listing = emptyMap<String, String>()
    private var epoch = -1L

    private fun active() = visible(this) && !Thread.currentThread().isInterrupted

    @Synchronized override fun list(folderId: String): List<HomeAssistantImage> {
        listing = emptyMap()
        val folder = Companion.folderId(folderId) ?: return emptyList()
        return request { base, grant ->
            val items = gateway.photos(base, grant.accessToken, folder).orEmpty()
            if (!active() || grant.signIn != HaAuth.signInGeneration) return@request emptyList()
            epoch = grant.signIn
            val (photos, ids) = handles(folder, items, ++generation)
            listing = ids
            photos
        }.orEmpty()
    }

    @Synchronized override fun copy(id: String, destination: OutputStream): Boolean {
        val mediaId = listing[id] ?: return false
        return request { base, grant ->
            fun current() = active() && grant.signIn == epoch && HaAuth.signInGeneration == epoch
            if (!current()) return@request false
            // HA supplies the signed URL. Never attach a bearer token to a source's chosen path.
            val resolved = gateway.resolvePhoto(base, grant.accessToken, mediaId) ?: return@request false
            val url = sameOrigin(base, resolved) ?: return@request false
            if (!current()) return@request false
            download(url.openConnection() as HttpURLConnection, destination, ::current)
        } == true
    }

    private fun <T> request(read: (String, HaAuth.Access.Ok) -> T): T? {
        if (!active() || Looper.myLooper() == Looper.getMainLooper() || !rate.admit()) return null
        val auth = HaAuth.stored ?: return null
        val ready = CountDownLatch(1)
        var access: HaAuth.Access.Ok? = null
        HaAuth.accessToken(false) {
            access = it as? HaAuth.Access.Ok
            ready.countDown()
        }
        return try {
            if (!ready.await(10, TimeUnit.SECONDS)) return null
            val grant = access ?: return null
            if (!active() || auth != HaAuth.stored || grant.signIn != HaAuth.signInGeneration) return null
            read(auth.haBase, grant)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        const val ROOT = "media-source://media_source/local"
        const val MAX_BYTES = 20 * 1024 * 1024
        private val source = Regex("media-source://[a-z0-9_]+/.*")

        private val escaped = Regex("%[0-9a-fA-F]{2}")

        /**
         * Whether a folder's or file's id is only names. Up to 2026.12 Home Assistant puts it into the picture's address as it is, where a "?" or "#"
         * ends the path, and what looks escaped is another character. "50% off" is a name.
         */
        private fun plain(id: String) = id.none { it in "?#\\" || it.isISOControl() } && !escaped.containsMatchIn(id)

        private fun named(path: String) = path.split('/').all { it.isNotBlank() && it != "." && it != ".." }

        /** A name to show, and not an address, a query or an id. */
        private fun label(s: String) = plain(s) && s.isNotBlank() && s.none { it in "/:=" }

        fun folderId(folder: String): String? {
            // As people type a folder: "/Trips", "Trips/", with a space after it.
            val typed = folder.trim()
            if (typed.trim('/').isEmpty()) return ROOT
            val full = if (typed.startsWith("media-source://")) typed.trimEnd('/') else "$ROOT/${typed.trim('/')}"
            return full.takeIf { plain(it) && source.matches(it) && named(it.substringAfter("://")) }
        }

        /** Titles are labels only. Don't forward URLs, query strings or raw media IDs posing as titles. */
        fun handles(folder: String, items: List<Pair<String, String>>, generation: Long):
            Pair<List<HomeAssistantImage>, Map<String, String>> {
            val ids = mutableMapOf<String, String>()
            val photos = items.mapNotNull { (id, label) ->
                if (!id.startsWith("$folder/")) return@mapNotNull null
                val file = id.removePrefix("$folder/")
                if (!plain(id) || '/' in file || !named(file)) return@mapNotNull null
                val key = "$generation-${ids.size}"
                ids[key] = id
                HomeAssistantImage(key, listOf(label, file).firstOrNull(::label).orEmpty())
            }
            return photos to ids
        }

        fun sameOrigin(base: String, resolved: String): URL? {
            val origin = OAuth.origin(base) ?: return null
            if (resolved.isBlank() || '\\' in resolved || resolved.startsWith("//")) return null
            val target = if (resolved.startsWith('/')) origin + resolved else resolved
            if (OAuth.origin(target) != origin) return null
            return URL(target).takeIf { it.userInfo == null }
        }

        fun download(connection: HttpURLConnection, out: OutputStream, current: () -> Boolean): Boolean {
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 8_000
                connection.useCaches = false
                if (connection.responseCode != 200 || connection.contentType?.startsWith("image/") != true ||
                    connection.contentLength > MAX_BYTES) return false
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (current()) {
                        val n = input.read(buffer)
                        if (n < 0) return total > 0 && current()
                        total += n
                        if (total > MAX_BYTES || !current()) return false
                        out.write(buffer, 0, n)
                    }
                }
            } catch (_: IOException) {
                // Offline, aborted or unreadable. Never log a signed URL.
            } finally {
                connection.disconnect()
            }
            return false
        }
    }
}
