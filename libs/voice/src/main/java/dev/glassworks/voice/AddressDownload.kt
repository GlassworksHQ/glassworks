package dev.glassworks.voice

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

/**
 * One file downloaded from an address a person typed, under the rules [CustomWords] holds a wake word's to: `http://` or
 * `https://`, no password in it and no token over plain `http://`, and redirects followed only to addresses that pass too.
 * For the sounds an app plays around a voice run. Use it once.
 *
 * @param address  The address, as it was typed.
 * @param maxBytes The largest file taken.
 */
public class AddressDownload internal constructor(
    private val address: String, private val maxBytes: Long, private val open: (URL) -> HttpURLConnection,
) {
    public constructor(address: String, maxBytes: Long) : this(address, maxBytes, { it.openConnection() as HttpURLConnection })

    private val attempt = Attempt()
    @Volatile private var stopped = false

    /**
     * Downloads into [file], on the calling thread. Returns null once the whole file is there, else why it isn't: then
     * [file] may hold a part, which is the caller's to delete. A file larger than [maxBytes] is [ModelFailure.CheckFailed].
     */
    @Throws(CancellationException::class)
    public fun to(file: File): CustomFailure? {
        val got = runCatching { download(file) }
        // Stopping closes the connection under whatever the download is doing. An HTTP client can answer that with nearly
        // anything: a failed read, Android's IllegalStateException, or, while Java's still opens the answer, a
        // NullPointerException in a RuntimeException (#3979). Once stopped, it is a stop. Not stopped, it is a real one.
        if (stopped && got.exceptionOrNull() !is Error) throw CancellationException()
        return got.getOrThrow()
    }

    private fun download(file: File): CustomFailure? = try {
        CustomWords.httpFetch(CustomWords.address(address.trim()), attempt, open).use { copy(it, file) }
    } catch (e: ManifestException) {
        CustomFailure.Manifest(e.problem)
    } catch (e: IOException) {
        CustomFailure.Download(modelFailureOf(e))
    } catch (_: IllegalArgumentException) {
        // What Android's HTTP client says of an address java.net.URL took.
        CustomFailure.Manifest(ManifestProblem.Address)
    }

    /** Stops the download, from any thread: [to] throws a [CancellationException]. */
    public fun stop() {
        stopped = true
        attempt.stop()
    }

    private fun copy(from: Fetch, file: File): CustomFailure? {
        val tooLarge = CustomFailure.Download(ModelFailure.CheckFailed)
        if (from.length > maxBytes) return tooLarge
        val out = try { file.outputStream() } catch (_: IOException) { return CustomFailure.Download(ModelFailure.Storage) }
        out.use {
            val buf = ByteArray(16 * 1024)
            var done = 0L
            while (!stopped) {
                val n = from.stream.read(buf)
                if (n < 0) break
                done += n
                // Counted, not taken from the header: a server can say less than it sends, or nothing.
                if (done > maxBytes) return tooLarge
                try { out.write(buf, 0, n) } catch (_: IOException) { return CustomFailure.Download(ModelFailure.Storage) }
            }
        }
        return null
    }
}
