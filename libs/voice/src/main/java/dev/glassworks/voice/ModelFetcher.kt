package dev.glassworks.voice

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/**
 * Downloads the wake word models the panel is missing from where their authors publish them, and
 * checks each against a pinned SHA-256, like tools/voice/fetch-models.sh does on a computer. No
 * model ships in the APK.
 *
 * - [micro]: the microWakeWord models (Apache-2.0) from esphome/micro-wake-word-models at a pinned
 *   commit, into the `micro/` subdirectory.
 * - [FILES] (the default): the legacy openWakeWord models from the official v0.5.1 GitHub release.
 *   They are CC BY-NC-SA 4.0, so they can't ship in the APK or be hosted by the web installer.
 */
internal class ModelFetcher(
    private val base: String = BASE,
    private val files: Map<String, String> = FILES,
    private val open: (URL) -> InputStream = ::httpGet,
) {
    companion object {
        const val VERSION = "v0.5.1"
        private const val BASE = "https://github.com/dscripka/openWakeWord/releases/download/$VERSION"

        const val MICRO_BASE =
            "https://raw.githubusercontent.com/esphome/micro-wake-word-models/${WakeWords.MODELS_COMMIT}/models/v2"
        val MICRO_FILES: Map<String, String> = WakeWords.MICRO.associate { "${it.id}.tflite" to it.sha256 }

        /** The microWakeWord models, into `<models dir>/micro`. */
        fun micro(open: (URL) -> InputStream = ::httpGet) = ModelFetcher(MICRO_BASE, MICRO_FILES, open)

        /** File -> SHA-256 of the v0.5.1 release asset (the copies tools/voice/fetch-models.sh verified). */
        val FILES: Map<String, String> = linkedMapOf(
            TfliteWakeWord.MELSPEC_FILE to "96fa0adccb6e8cf95cb14465409a1a2898ee4a96a85bb9ed3c7eb0e68bf163e8",
            TfliteWakeWord.EMBEDDING_FILE to "c0aea21eb84a4ce90a08c870da41b7a7173b45269e6a3207c71d67c40f3a59d8",
            "hey_jarvis_v0.1.tflite" to "14bff778604985e1b5c19f0f7bbe477a69cf281d8db34b232b3b972411f710e2",
            "alexa_v0.1.tflite" to "7333a317a790070a7f3432b81d9439c779481cc4ebd67c73da7174ea3cf48397",
            "hey_mycroft_v0.1.tflite" to "bf9e43136afd3ca323698820a6e32a47f885ef4c30a3b8b577ec71688a9d64d8",
        )
        internal const val MAX_BYTES = 8L * 1024 * 1024
        private const val STALE_PART_MS = 10 * 60_000L

        fun httpGet(url: URL): InputStream {
            val c = url.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true // github.com -> release-assets.githubusercontent.com (both https)
            if (c.responseCode != 200) throw HttpStatusException(c.responseCode)
            return c.inputStream
        }

        /**
         * Deletes the `.part` files in [dir] older than 10 minutes: what a killed download left. A live download's
         * part is younger. A custom word's `.old` too: a replaced model a killed add left aside ([CustomWords]), which
         * keeps the model's own age, so it goes at the next add. The age comes from the wall clock, and the S1 has no RTC battery: if NTP moves the clock
         * forward at boot while a download runs, its part can look old and go. That download then fails, and the
         * engine retries it.
         */
        fun sweep(dir: File) {
            val stale = System.currentTimeMillis() - STALE_PART_MS
            dir.listFiles { f -> (f.name.endsWith(".part") || f.name.endsWith(".old")) && f.lastModified() < stale }?.forEach { it.delete() }
        }

        fun sha256(f: File): String = f.inputStream().use { input ->
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            md.digest().joinToString("") { "%02x".format(it) }
        }

        /** The SHA-256 of [bytes]' remaining bytes, as [sha256] of a file gives it. Reads [bytes] to its end. */
        fun sha256(bytes: java.nio.ByteBuffer): String =
            MessageDigest.getInstance("SHA-256").apply { update(bytes) }.digest().joinToString("") { "%02x".format(it) }
    }

    /** Files of this fetcher's set that are absent or don't match their hash. */
    fun missing(dir: File): List<String> = files.filter { (name, sha) ->
        val f = File(dir, name)
        !f.isFile || f.length() < 8 || sha256(f) != sha
    }.keys.toList()

    /**
     * Fetches whatever [missing] reports. Each file goes to a `.part` file first and is renamed only
     * after its SHA-256 matched, so a half download never looks like a model. Returns the names fetched.
     * A failure is a [ModelDownloadException] that says why ([modelFailureOf]).
     */
    @Throws(IOException::class)
    fun ensure(dir: File): List<String> {
        val need = missing(dir)
        if (need.isEmpty()) return need
        if (!dir.isDirectory && !dir.mkdirs()) throw ModelDownloadException("cannot create $dir", ModelFailure.Storage)
        for (name in need) {
            // Its own .part: an engine stopped mid-download (voice off and on) may still be writing one.
            val part = File(dir, "$name.${UUID.randomUUID()}.part")
            try {
                val input = download { open(URL("$base/$name")) }
                input.use {
                    val out = save { part.outputStream() }
                    save { out.use {
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = download { input.read(buf) }
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw ModelDownloadException("$name is larger than expected", ModelFailure.CheckFailed)
                            save { out.write(buf, 0, n) }
                        }
                    } }
                }
                val got = save { sha256(part) }
                if (got != files.getValue(name)) {
                    throw ModelDownloadException("$name failed its SHA-256 check (got ${got.take(16)}…)", ModelFailure.CheckFailed)
                }
                if (!part.renameTo(File(dir, name))) throw ModelDownloadException("cannot rename $part", ModelFailure.Storage)
                VoiceLog.i("Downloaded wake word model $name")
            } finally {
                part.delete()
            }
        }
        return need
    }

    private inline fun <T> download(block: () -> T): T = try { block() } catch (e: IOException) {
        throw e as? ModelDownloadException ?: ModelDownloadException(e.message ?: e.toString(), modelFailureOf(e), e)
    }

    /** A local file step: its failure is Storage, unless it is already a classified download failure inside it. */
    private inline fun <T> save(block: () -> T): T = try { block() } catch (e: IOException) {
        throw e as? ModelDownloadException ?: ModelDownloadException(e.message ?: e.toString(), ModelFailure.Storage, e)
    }
}
