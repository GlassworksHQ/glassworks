/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.icons

import android.os.SystemClock
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL

/**
 * The scripts of one Home Assistant ([base]) in which icon sets may be (#3350), for one run of [IconSets]: the dashboard's
 * [resources] and those its start page loads (an integration's, or `extra_module_url`). Only from [base]'s own address,
 * also after a redirect, and without the panel's token: they're files anybody may read.
 *
 * A run reads at most [MAX_FILES] files and [MAX_BYTES], for [MAX_MS], and goes on only while [carryOn]. A file that breaks
 * off, or takes more than [FILE_MS], is passed over ([failed]); [IN_A_ROW] of them, or the start page alone, mean that Home
 * Assistant doesn't answer. Blocking.
 */
internal class IconSetFiles(
    private val base: String,
    private val resources: List<String>,
    private val carryOn: () -> Boolean,
) {
    enum class Why { IN_USE, UNANSWERED, TOO_MUCH }

    /** The run ends here: someone uses the panel, Home Assistant doesn't answer, or a limit is reached. */
    class Stopped(val why: Why) : IOException(why.name)

    /** One file's own trouble. */
    private class Failed : IOException()

    /** The addresses that didn't answer. */
    val failed = HashSet<String>()
    private var inARow = 0

    private val until = clock() + MAX_MS
    private var fileUntil = 0L
    private var files = 0
    private var bytes = 0L

    /** The scripts' addresses: the resources first, those that name themselves an icon set before the others. */
    fun scripts(): List<String> {
        val start = "$base/"
        val page = read(start) { imports(it) }.orEmpty()
        if (start in failed) throw Stopped(Why.UNANSWERED)
        return (resources + page).mapNotNull(::address).distinct().sortedByDescending { "icon" in it.substringAfterLast('/').lowercase() }
    }

    /** [file] in the folder of [script], or null if that leaves it. */
    fun beside(script: String, file: String): String? =
        runCatching { URL(URL(script), file).toString() }.getOrNull()?.takeIf { it.substringBefore('?').substringBeforeLast('/') == script.substringBefore('?').substringBeforeLast('/') }

    /**
     * What [use] makes of the text at [address], a broken byte read as `\uFFFD`, or null when there is none to read or it
     * didn't answer ([failed]). Throws [Stopped].
     */
    fun <T : Any> read(address: String, use: (Reader) -> T?): T? {
        if (++files > MAX_FILES) throw Stopped(Why.TOO_MUCH)
        fileUntil = clock() + FILE_MS
        check()
        val result = try {
            fetch(address, use)
        } catch (e: Stopped) {
            throw e
        } catch (e: IOException) {
            failed += address
            if (++inARow >= IN_A_ROW) throw Stopped(Why.UNANSWERED)
            return null
        }
        inARow = 0
        return result
    }

    private fun <T : Any> fetch(address: String, use: (Reader) -> T?): T? {
        val conn = open(address) ?: return null
        try {
            if (conn.contentLength > IconSetText.MAX_TEXT) return null
            return use(Counted(conn.inputStream, conn.contentLength).reader(Charsets.UTF_8))
        } finally {
            conn.disconnect()
        }
    }

    /** Each address, the first and where a redirect leads, is asked only when it's on Home Assistant's own origin ([ours]). */
    private fun open(address: String): HttpURLConnection? {
        var target = URL(address)
        repeat(MAX_REDIRECTS + 1) {
            if (!ours(target)) return null
            val conn = (target.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 8_000
                instanceFollowRedirects = false
            }
            var kept = false
            try {
                when (val code = conn.responseCode) {
                    200 -> { kept = true; return conn }
                    in 502..504 -> throw Failed()
                    301, 302, 303, 307, 308 -> target = runCatching { URL(target, conn.getHeaderField("location")) }.getOrNull() ?: return null
                    else -> return null
                }
            } finally {
                if (!kept) conn.disconnect()
            }
        }
        return null
    }

    /** [url] in full, or null when it isn't on [base]. */
    private fun address(url: String): String? =
        runCatching { URL(URL("$base/"), url) }.getOrNull()?.takeIf(::ours)?.toString()

    private fun ours(url: URL): Boolean =
        (url.protocol == "http" || url.protocol == "https") && VitroCardContext.sameOrigin(url.toString(), base)

    private fun check() {
        if (!carryOn()) throw Stopped(Why.IN_USE)
        val now = clock()
        if (now > until || bytes > MAX_BYTES) throw Stopped(Why.TOO_MUCH)
        if (now > fileUntil) throw Failed()
    }

    /** Counts what's read, and fails when it ends before all [length] bytes came (-1 when that isn't known). */
    private inner class Counted(input: InputStream, private val length: Int) : FilterInputStream(input) {
        private var came = 0

        override fun read(): Int = super.read().also { count(if (it < 0) -1 else 1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also(::count)

        private fun count(n: Int) {
            if (n < 0 && came < length) throw Failed()
            if (n <= 0) return
            came += n
            bytes += n
            check()
        }
    }

    internal companion object {
        const val MAX_FILES = 40
        const val MAX_BYTES = 16L shl 20
        const val MAX_MS = 60_000L
        const val FILE_MS = 20_000L
        const val IN_A_ROW = 3

        /** Another one in tests. */
        @Volatile var clock: () -> Long = SystemClock::elapsedRealtime
        private const val MAX_REDIRECTS = 3
        private const val MAX_PAGE = 1 shl 20
        private const val IMPORT = "import(\""

        /** What HA's start page imports (`index.html.template`): `import("/hacsfiles/…")`. */
        fun imports(page: Reader): List<String> {
            val text = CharArray(MAX_PAGE)
            var length = 0
            while (length < text.size) length += page.read(text, length, text.size - length).takeIf { it > 0 } ?: break
            return String(text, 0, length).split(IMPORT).drop(1).mapNotNull { it.substringBefore('"', "").takeIf { url -> url.length in 1..500 && '\n' !in url } }
        }
    }
}
