package dev.glassworks.voice

import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * One file downloaded from an address a person typed, under the rules [CustomWords] holds a wake word's to: `http://` or
 * `https://`, no password in it and no token over plain `http://`, and redirects followed only to addresses that pass too.
 * For the sounds an app plays around a voice run. Use it once.
 *
 * @param address  The address, as it was typed.
 * @param maxBytes The largest file taken.
 */
public class AddressDownload(private val address: String, private val maxBytes: Long) {
    private val attempt = Attempt()
    @Volatile private var stopped = false

    /**
     * Downloads into [file], on the calling thread. Returns null once the whole file is there, else why it isn't: then
     * [file] may hold a part, which is the caller's to delete. A file larger than [maxBytes] is [ModelFailure.CheckFailed].
     */
    @Throws(CancellationException::class)
    public fun to(file: File): CustomFailure? {
        val failure = try {
            CustomWords.httpFetch(CustomWords.address(address.trim()), attempt).use { copy(it, file) }
        } catch (e: ManifestException) {
            CustomFailure.Manifest(e.problem)
        } catch (e: IOException) {
            CustomFailure.Download(modelFailureOf(e))
        } catch (_: IllegalArgumentException) {
            // What Android's HTTP client says of an address java.net.URL took.
            CustomFailure.Manifest(ManifestProblem.Address)
        } catch (e: IllegalStateException) {
            // Android's HTTP client can answer a connection closed under it with this. Not stopped, it is a real one.
            if (!stopped) throw e
            null
        }
        // Stopping closes the connection, which reads as a failed download: it is a stop.
        if (stopped) throw CancellationException()
        return failure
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
