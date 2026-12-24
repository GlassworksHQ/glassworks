/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** LRC lines and looking them up. The words here are made up. */
@RunWith(RobolectricTestRunner::class)
class LyricsTest {
    private val lrc = "[ar:The Example Trio]\n[00:12.50]Paper lanterns on the line\r\n[00:17.1] Every window wears a sign\n[00:21]\n[01:02.345]Come home slow"

    @Test fun `timed lines are read in order, and tags and untimed lines aren't`() {
        val l = Lyrics.parse("Not timed\n$lrc")!!
        assertEquals(listOf(12_500L, 17_100L, 21_000L, 62_345L), l.lines.map { it.atMs })
        assertEquals(listOf("Paper lanterns on the line", "Every window wears a sign", "", "Come home slow"), l.lines.map { it.text })
        assertEquals(listOf(-1, 0, 0, 1, 3), listOf(0L, 12_500L, 17_099L, 17_100L, 999_999L).map(l::at))
    }

    @Test fun `a chorus has several times, words their own, and an offset moves them all`() {
        val l = Lyrics.parse("[offset:+500]\n[00:10.00][00:30.00]Come <00:10.50>home\n[00:20.00]slow\n[00:00.10]early")!!
        assertEquals(listOf(0L to "early", 9_500L to "Come home", 19_500L to "slow", 29_500L to "Come home"), l.lines.map { it.atMs to it.text })
    }

    @Test fun `text without times, or times without text, is no lyrics`() {
        for (none in listOf("", "Come home slow", "[00:10.00]\n[00:20.00]", "[ar:The Example Trio]")) assertNull(none, Lyrics.parse(none))
        assertNull("far too long", Lyrics.parse((0..1_100).joinToString("\n") { "[00:01.00]a" }))
    }

    private val song = Song("Paper Lanterns", "The Example Trio", "Window Seat", 214_000)
    private fun entry(duration: Double = 214.4, synced: Any? = lrc, artist: String = "The Example Trio") = JSONObject()
        .put("trackName", "Paper Lanterns").put("artistName", artist).put("duration", duration).put("syncedLyrics", synced ?: JSONObject.NULL)

    private val asked = ArrayList<String>()
    private fun source(vararg answers: Pair<String, String?>) = LyricsSource { path ->
        asked += path
        answers.toMap()[path.substringBefore('?')]
    }

    @Test fun `the exact song is asked for once, by what it is and nothing more`() {
        val s = source("get" to entry().toString())
        assertNotNull(s.find(song))
        assertNotNull(s.find(song.copy()))
        assertEquals(listOf("get?artist_name=The+Example+Trio&track_name=Paper+Lanterns&album_name=Window+Seat&duration=214"), asked)
    }

    @Test fun `one from another album counts when it's as long and by the same artist`() {
        val found = JSONArray(listOf(entry(300.0), entry(artist = "Someone Else"), entry(212.0, null), entry(216.0)))
        assertNotNull(source("search" to found.toString()).find(song))
        assertTrue("without the album", asked.last().startsWith("search?") && "album" !in asked.last())
        assertNull(source("search" to JSONArray(listOf(entry(300.0))).toString()).find(song))
    }

    @Test fun `a song without timed words is remembered as such, and an outage isn't`() {
        val s = source("get" to entry(synced = null).toString())
        assertNull(s.find(song))
        val before = asked.size
        assertNull(s.find(song))
        assertEquals(before, asked.size)
        var down = true
        val flaky = LyricsSource { if (down) throw IOException("down") else entry().toString() }
        assertThrows(IOException::class.java) { flaky.find(song) }
        down = false
        assertNotNull(flaky.find(song))
    }

    @Test fun `an answer that isn't what it should be is no lyrics`() {
        for (odd in listOf("", "<html>", "[]", "null", "{}")) assertNull(odd, source("get" to odd, "search" to odd).find(song))
    }

    @Test fun `whatever a song is called, only LRCLIB is asked`() {
        val asked = ArrayList<String>()
        for (name in listOf("@example.com/", "//example.com", "../../x?y=z#", "a&artist_name=b", "Café del Mar")) {
            LyricsSource { asked += it; null }.find(Song(name, name, name, 200_000))
        }
        assertEquals(10, asked.size)
        for (path in asked) {
            val url = LyricsSource.address(path)
            assertEquals(listOf("https", "lrclib.net", null), listOf(url.protocol, url.host, url.userInfo))
            assertTrue(path, url.path == "/api/get" || url.path == "/api/search")
            assertEquals("one artist: $path", 1, Regex("artist_name=").findAll(url.query).count())
        }
    }
}
