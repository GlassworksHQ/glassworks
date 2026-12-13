/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.net.Uri
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaGatewayClient
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.auth.WsHaSocket
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** My media only. The panel's sign-in stays in Core, even on redirects and a mid-request change of server. */
internal object HaPhotos {
    const val ROOT = "media-source://media_source/local"
    private const val MAX_BYTES = 20 * 1024 * 1024
    private val extensions = setOf("jpeg", "jpg", "webp", "png")

    private fun segment(s: String) = s.isNotBlank() && s != "." && s != ".." &&
        s.none { it == '/' || it == '\\' || it == '%' || it.isISOControl() }

    internal fun folderId(folder: String): String? = when {
        folder.isEmpty() -> ROOT
        folder.split('/').all(::segment) -> "$ROOT/$folder"
        else -> null
    }

    internal fun imagePath(folder: String, id: String): String? {
        if (!id.startsWith("$folder/")) return null
        val filename = id.removePrefix("$folder/")
        if (!segment(filename) || filename.substringAfterLast('.', "").lowercase() !in extensions) return null
        return "/media/local/" + id.removePrefix("$ROOT/").split('/').joinToString("/") { Uri.encode(it) }
    }

    fun copy(folder: String, index: Int, destination: OutputStream, visible: () -> Boolean): Boolean {
        if (!visible() || index < 0) return false
        val id = folderId(folder) ?: return false
        val auth = HaAuth.stored ?: return false
        fun current() = visible() && !Thread.currentThread().isInterrupted && auth == HaAuth.stored
        val ready = CountDownLatch(1)
        var access: String? = null
        HaAuth.accessToken(false) {
            access = (it as? HaAuth.Access.Ok)?.accessToken
            ready.countDown()
        }
        try {
            if (!ready.await(10, TimeUnit.SECONDS) || !current()) return false
            val token = access ?: return false
            val gateway = HaGatewayClient(HaTokenClient(UrlConnectionPoster())) { WsHaSocket.connect(it) }
            val paths = gateway.photos(auth.haBase, token, id)?.mapNotNull { imagePath(id, it) }.orEmpty()
            if (paths.isEmpty() || !current()) return false
            val url = URL(auth.haBase.trimEnd('/') + paths[index % paths.size])
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 8_000
                connection.useCaches = false
                connection.setRequestProperty("authorization", dev.glassworks.manage.HaTokenCheck.BEARER + token)
                if (connection.responseCode != 200 || connection.contentType?.startsWith("image/") != true) return false
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (current()) {
                        val n = input.read(buffer)
                        if (n < 0) return total > 0 && current()
                        total += n
                        if (total > MAX_BYTES || !current()) return false
                        destination.write(buffer, 0, n)
                    }
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: IOException) {
            // Offline, aborted or unreadable. Don't log media IDs or credentials.
        }
        return false
    }
}
