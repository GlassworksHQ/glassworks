/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.SharedPreferences
import dev.glassworks.shard.Words
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL

/**
 * A ringtone of the owner's, by the address of a sound file. It's downloaded once and kept on the panel, so a ring never
 * waits for the network. A new address replaces the sound only once its file is here and plays; a try that fails keeps the
 * one before and says why. [set], [resume] and [stop] on one thread; the rest from any.
 */
class OwnSound(
    private val prefs: SharedPreferences,
    private val folder: File,
    /** The state moved, on the download's thread or [set]'s: the settings show it. */
    private val changed: () -> Unit,
    /** Whether Android can play a file. Blocks. */
    private val plays: (File) -> Boolean,
    private val log: (String) -> Unit = {},
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    private class Try(val address: String) {
        @Volatile var stopped = false
            private set
        @Volatile private var connection: HttpURLConnection? = null

        /** [c] is this try's connection now; one that was stopped already ends here. */
        fun on(c: HttpURLConnection) {
            connection = c
            if (stopped) throw IOException("stopped")
        }

        fun stop() {
            stopped = true
            // Closes the connection under a read that waits. Some HTTP clients throw at that; the try is over anyway.
            runCatching { connection?.disconnect() }
        }
    }

    /** Why a try failed: the end of its `intercom.ringtone.problem.` word. */
    private class Failed(val why: String) : Exception(why)

    private val kept = File(folder, "ringtone")
    private val lock = Any()
    private var running: Try? = null
    private var problem: String? = null

    /** The sound, or null while there's none. */
    val file: File? get() = kept.takeIf { prefs.getString(KEPT, null) != null && it.isFile }

    /** The address in the settings changed: downloads it, or forgets the sound when it's empty. */
    fun set() {
        val address = prefs.getString(ADDRESS, "").orEmpty().trim()
        val next = if (address.isEmpty()) null else Try(address)
        val before = synchronized(lock) {
            val before = running
            running = next
            problem = null
            if (next == null) {
                prefs.edit().remove(KEPT).apply()
                kept.delete()
            }
            before
        }
        // Without the lock, which the settings take on the main thread: closing a connection can wait for the network.
        before?.stop()
        changed()
        if (next != null) Thread({ run(next) }, "intercom-ringtone").apply { isDaemon = true }.start()
    }

    /**
     * At the start, and when the network changes: an address whose download never finished (the panel restarted, or its
     * Wi-Fi wasn't up yet) is tried again.
     */
    fun resume() {
        synchronized(lock) {
            if (running != null || (problem != null && problem != DOWNLOAD)) return
            // What a power cut left of a download.
            folder.listFiles { f -> f.name.startsWith(PART_START) && f.name.endsWith(PART_END) }?.forEach { it.delete() }
        }
        val address = prefs.getString(ADDRESS, "").orEmpty().trim()
        if (address.isNotEmpty() && (file == null || address != prefs.getString(KEPT, null))) set()
    }

    /** Drops a download still going; the next start resumes it. */
    fun stop() {
        synchronized(lock) { running.also { running = null } }?.stop()
    }

    /** What the settings say: whether there's a sound, one on its way, or why there isn't. */
    fun line(w: Words): String {
        val (busy, why) = synchronized(lock) { (running != null) to problem }
        return when {
            busy -> w("intercom.ringtone.downloading")
            why != null -> w("intercom.ringtone.failed", "why" to w("intercom.ringtone.problem.$why", "size" to MAX_BYTES / 1_000_000))
            file != null -> w("intercom.ringtone.ready")
            else -> w("intercom.ringtone.none")
        }
    }

    private fun run(t: Try) {
        val part = File(folder, PART_START + System.nanoTime() + PART_END)
        val why = try {
            folder.mkdirs()
            download(t, part)
            if (!plays(part)) throw Failed("not_audio")
            synchronized(lock) {
                if (running !== t) return
                if (!part.renameTo(kept)) throw Failed("storage")
                prefs.edit().putString(KEPT, t.address).apply()
            }
            null
        } catch (e: Failed) {
            e.why
        } finally {
            part.delete()
        }
        synchronized(lock) {
            if (running !== t) return
            running = null
            problem = why
        }
        // Never the address: it can hold a token.
        log(if (why == null) "the owner's ringtone is ready" else "the owner's ringtone wasn't added: $why")
        changed()
    }

    /** Downloads [t] into [part], or throws [Failed]. */
    // Android's HTTP client throws more than IOException: at an address java.net.URL took (IllegalArgumentException), and at
    // a connection closed under it.
    @Suppress("TooGenericExceptionCaught")
    private fun download(t: Try, part: File) {
        val url = url(t.address) ?: throw Failed("address")
        var c: HttpURLConnection? = null
        try {
            c = open(url)
            c.connectTimeout = CONNECT_MS
            c.readTimeout = READ_MS
            t.on(c)
            if (c.responseCode != HttpURLConnection.HTTP_OK) throw Failed(DOWNLOAD)
            c.inputStream.use { from -> copy(t, from, part) }
        } catch (e: Failed) {
            throw e
        } catch (e: Exception) {
            log("downloading the owner's ringtone failed: ${e.javaClass.simpleName}")
            throw Failed(DOWNLOAD)
        } finally {
            c?.let { runCatching { it.disconnect() } }
        }
    }

    private fun copy(t: Try, from: java.io.InputStream, part: File) {
        val until = System.nanoTime() + WHOLE_MS * 1_000_000
        val out = try { part.outputStream() } catch (e: IOException) { throw Failed("storage") }
        out.use {
            val buffer = ByteArray(16 * 1024)
            var size = 0L
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                size += n
                if (size > MAX_BYTES) throw Failed("too_large")
                if (t.stopped || System.nanoTime() > until) throw Failed(DOWNLOAD)
                try { out.write(buffer, 0, n) } catch (e: IOException) { throw Failed("storage") }
            }
            // On the disk before its address is saved: a power cut mustn't leave half a sound as the ringtone.
            try { out.fd.sync() } catch (e: IOException) { throw Failed("storage") }
        }
    }

    companion object {
        /** A download on its way: its file's name, with a number of its own in the middle. */
        const val PART_START = "ringtone."
        const val PART_END = ".part"

        /** The address as the owner typed it: a setting. */
        const val ADDRESS = "ringtone_address"
        /** The address [file] came from. */
        const val KEPT = "ringtone_kept"
        const val MAX_BYTES = 10_000_000L
        /** The one problem another try can solve. */
        private const val DOWNLOAD = "download"
        private const val CONNECT_MS = 10_000
        private const val READ_MS = 15_000
        private const val WHOLE_MS = 120_000L

        /** [address] if it's a web address the panel takes: http or https, with a host, and no password in it. */
        fun url(address: String): URL? = try {
            URL(address).takeIf { it.protocol in setOf("http", "https") && it.host.isNotEmpty() && it.userInfo == null }
        } catch (e: MalformedURLException) {
            null
        }
    }
}
