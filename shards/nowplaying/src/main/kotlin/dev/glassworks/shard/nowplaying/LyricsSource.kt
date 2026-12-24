/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/** A song, as lyrics are looked up. */
internal data class Song(val title: String, val artist: String, val album: String?, val durationMs: Long?)

/**
 * Lyrics from LRCLIB (lrclib.net), an open library that needs no account. It gets the song's title, artist, album and
 * length, and nothing about the panel or the home. Only timed lyrics count. The last songs' stay in memory, and nothing is
 * kept on disk. For worker threads: one that a closed screen left behind may still ask while the next screen's does.
 */
internal class LyricsSource(private val get: (path: String) -> String? = ::request) {
    /** What was found, null inside for a song it has no timed lyrics for. Its own lock: reading one moves it to the end. */
    private val known = object : LinkedHashMap<Song, Array<Lyrics?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Song, Array<Lyrics?>>?) = size > MAX_KNOWN
    }

    /** [song]'s lyrics, or null when there are none. Throws [IOException] when it couldn't ask: worth another try. */
    @Throws(IOException::class)
    fun find(song: Song): Lyrics? {
        synchronized(known) { known[song] }?.let { return it[0] }
        val found = exact(song) ?: search(song)
        synchronized(known) { known[song] = arrayOf(found) }
        return found
    }

    private fun exact(song: Song): Lyrics? {
        val answer = get("get?" + query(song) + (song.durationMs?.let { "&duration=${(it + 500) / 1000}" } ?: "")) ?: return null
        return parsed { lyrics(JSONObject(answer), song) }
    }

    /** The same song on another album, when it's as long: another length is another recording, and out of step. */
    private fun search(song: Song): Lyrics? {
        if (song.durationMs == null) return null
        val answer = get("search?" + query(song.copy(album = null))) ?: return null
        return parsed {
            val found = JSONArray(answer)
            (0 until found.length()).mapNotNull { found.optJSONObject(it) }
                .filter { same(it.optString("artistName"), song.artist) && same(it.optString("trackName"), song.title) }
                .sortedBy { apart(it, song) }
                .firstNotNullOfOrNull { lyrics(it, song) }
        }
    }

    private fun lyrics(entry: JSONObject, song: Song): Lyrics? =
        if (apart(entry, song) > MAX_APART_S || entry.isNull("syncedLyrics")) null else Lyrics.parse(entry.optString("syncedLyrics"))

    private fun apart(entry: JSONObject, song: Song): Double {
        val length = entry.optDouble("duration", 0.0)
        return if (song.durationMs == null || length <= 0) 0.0 else abs(length - song.durationMs / 1000.0)
    }

    private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    private inline fun parsed(read: () -> Lyrics?): Lyrics? = try { read() } catch (_: JSONException) { null }

    private fun query(song: Song) = listOfNotNull(
        "artist_name" to song.artist, "track_name" to song.title, song.album?.let { "album_name" to it },
    ).joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    companion object {
        private const val HOST = "lrclib.net"
        private const val MAX_KNOWN = 20
        private const val MAX_APART_S = 3.0
        private const val MAX_BYTES = 1024 * 1024

        /** Where [path] is asked: LRCLIB and nobody else, whatever a song is called. */
        fun address(path: String) = URL("https", HOST, "/api/$path")

        /** The answer to [path], null when LRCLIB doesn't know the song. */
        private fun request(path: String): String? {
            val url = address(path)
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "NowPlayingShard/1.0.0")
                when (val code = connection.responseCode) {
                    200 -> {}
                    in 400..499 -> if (code == 429) throw IOException("asked too often") else return null
                    else -> throw IOException("answered $code")
                }
                val out = ByteArrayOutputStream()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_BYTES) return null
                    }
                }
                return out.toString("UTF-8")
            } finally {
                connection.disconnect()
            }
        }
    }
}
