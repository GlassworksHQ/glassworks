/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** How the app's updaters ask GitHub: the wall panel's [UpdateManager] and Glassworks Pocket's. [agent]: the app and its version. */
internal open class UpdateHttp(private val agent: String) {

    open fun open(url: String): HttpURLConnection {
        val target = URL(url)
        if (target.protocol != "https") throw IOException("refusing non-HTTPS download $url")
        val c = target.openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true // https -> https only (HttpURLConnection never switches protocol)
        c.setRequestProperty("User-Agent", agent)
        return c
    }

    /** A release download: HTTPS only, GitHub redirects to its CDN (also HTTPS). */
    fun get(url: String): HttpURLConnection {
        if (!url.startsWith("https://")) throw IOException("refusing non-HTTPS download $url")
        return open(url).apply { setRequestProperty("Accept", "application/octet-stream") }
    }

    fun checkOk(c: HttpURLConnection) {
        val code = c.responseCode
        if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code for ${c.url.path.substringAfterLast('/')}")
        if (c.url.protocol != "https") throw IOException("redirected to ${c.url.protocol}")
    }

    /** A small text file of a release. */
    fun text(url: String, max: Int): String {
        val c = get(url)
        try {
            checkOk(c)
            return readCapped(c.inputStream, max).toString(Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    /** The repo's release list, unless it's still the one [etag] is for. Throws [IOException] when nobody answers. */
    fun releases(etag: String?): Answer {
        val c = open(Releases.LIST_URL)
        try {
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            etag?.let { c.setRequestProperty("If-None-Match", it) }
            val code = c.responseCode
            GithubHttp.rateLimitWaitMs(code, { c.getHeaderField(it) }, System.currentTimeMillis())?.let {
                return Answer.Failed("GitHub rate limit (HTTP $code)", it)
            }
            return when (code) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> Answer.Same
                HttpURLConnection.HTTP_NOT_FOUND -> Answer.None
                HttpURLConnection.HTTP_OK -> Answer.Listed(readCapped(c.inputStream, UpdateManager.MAX_JSON_BYTES).toString(Charsets.UTF_8), c.getHeaderField("ETag"))
                else -> Answer.Failed("HTTP $code")
            }
        } finally {
            c.disconnect()
        }
    }

    sealed class Answer {
        /** The list as GitHub sent it ([Releases.parseList]), and the ETag to ask with next time if it's usable. */
        class Listed(val body: String, val etag: String?) : Answer()
        /** Nothing changed since the ETag asked with. */
        data object Same : Answer()
        /** No release yet. */
        data object None : Answer()
        class Failed(val reason: String, val retryAfterMs: Long? = null) : Answer()
    }

    companion object {
        fun of(line: ReleaseLine, version: String) = UpdateHttp("${line.id}/$version (+https://github.com/${Releases.REPO})")

        fun readCapped(input: InputStream, max: Int): ByteArray = input.use {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8 * 1024)
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > max) throw IOException("response larger than $max bytes")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }
}
