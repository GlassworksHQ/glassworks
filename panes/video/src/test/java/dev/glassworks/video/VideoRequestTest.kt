/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VideoRequestTest {
    private val ha = "http://homeassistant.local:8123"

    @Test fun onlyBooleanFalseHidesVideoControls() {
        fun parse(data: String) = VideoRequest.parse("/local/welcome.mp4", "Welcome", data, ha)
        assertFalse(parse("""{"controls":false}""").controls)
        assertTrue(parse("").controls)
        assertTrue(parse("{}").controls)
        for (value in listOf("true", "\"false\"", "0", "null", "[]", "{}")) {
            assertTrue(value, parse("""{"controls":$value}""").controls)
        }
    }

    private fun refused(url: String, data: String = "", base: String? = ha): String = try {
        VideoRequest.parse(url, "", data, base)
        fail("took $url $data"); ""
    } catch (e: IllegalArgumentException) { e.message.orEmpty() }

    @Test fun anyHttpUrlPlays() {
        val i = VideoRequest.parse(" https://cdn.example.com/clip.mp4 ", " Trailer ", "", ha)
        assertEquals("https://cdn.example.com/clip.mp4", i.url)
        assertEquals("Trailer", i.title)
        assertEquals("", i.subtitle)
        assertNull(i.artwork)
        assertEquals(0L, i.startMs)
        assertEquals(VideoSource.HOME_ASSISTANT, i.source)
    }

    @Test fun aPathIsOnThepanelsHomeAssistant() {
        val i = VideoRequest.parse("/media/local/door.mp4?authSig=abc", "", "{}", "$ha/lovelace/0")
        assertEquals("$ha/media/local/door.mp4?authSig=abc", i.url)
    }

    @Test fun dataCarriesSubtitleArtworkAndStart() {
        val i = VideoRequest.parse("http://192.0.2.10/a.m3u8", "News", """{"subtitle":"Channel 1","artwork":"/local/cover.png","start":12.5}""", ha)
        assertEquals("Channel 1", i.subtitle)
        assertEquals("$ha/local/cover.png", i.artwork)
        assertEquals(12_500L, i.startMs)
    }

    @Test fun jsonNullsAreLeftOut() {
        val i = VideoRequest.parse("https://cdn.example.com/a.mp4", "", """{"subtitle":null,"artwork":null,"start":null}""", ha)
        assertEquals("", i.subtitle)
        assertNull(i.artwork)
        assertEquals(0L, i.startMs)
    }

    @Test fun aPathGoesOnAnUnderscoreHomeAssistantToo() {
        assertEquals("http://my_nas.local:8123/local/a.mp4", VideoRequest.parse("/local/a.mp4", "", "", "http://my_nas.local:8123").url)
    }

    @Test fun aLanNameWithAnUnderscorePlays() {
        assertEquals("http://my_nas.local/a.mp4", VideoRequest.parse("http://my_nas.local/a.mp4", "", "", ha).url)
    }

    @Test fun refusesWhatItCantPlay() {
        assertTrue(refused("").contains("empty"))
        assertTrue(refused("ftp://192.0.2.1/a.mp4").contains("http"))
        assertTrue(refused("javascript:alert(1)").contains("http"))
        assertTrue(refused("//cdn.example.com/a.mp4").contains("scheme"))
        assertTrue(refused("https://cdn.example.com/a b.mp4").contains("spaces"))
        assertTrue(refused("/media/a.mp4", base = null).contains("no Home Assistant address"))
        assertTrue(refused("https://cdn.example.com/a.mp4", data = "[1]").contains("JSON object"))
        assertTrue(refused("https://cdn.example.com/a.mp4", data = """{"start":-1}""").contains("start"))
        assertTrue(refused("https://" + "a".repeat(VideoRequest.MAX_URL)).contains("longer"))
    }

    @Test fun audioLinksStartAsTheCard() {
        assertTrue(VideoItem("https://cdn.example.com/show/ep1.MP3?x=1", "").looksLikeAudio)
        assertTrue(VideoItem("http://192.0.2.5/radio.opus#t=3", "").looksLikeAudio)
        assertFalse(VideoItem("https://cdn.example.com/clip.mp4", "").looksLikeAudio)
        assertFalse(VideoItem("https://cdn.example.com/live.m3u8", "").looksLikeAudio)
    }
}
