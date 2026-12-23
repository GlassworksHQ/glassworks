/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.BubbleCover
import dev.glassworks.engine.vitro.model.BubbleMedia
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bubble Card 3.4.3's media player: what shows in each state and what each control sends (`cards/media-player`). */
class BubbleMediaTest {
    private val all = 1 + 4 + 8 + 16 + 32 + 128 + 256 + 4096 + 16384

    private fun media(state: String, features: Any? = all, card: String = "{}", more: Map<String, Any?> = emptyMap()) =
        BubbleMedia(JSONObject(card), EntityState("media_player.tv", state, more + mapOf("supported_features" to features)))

    /** The buttons that show, in their order: power, previous, next, volume, play. */
    private fun shown(m: BubbleMedia): String = if (!m.showsButtons) "none" else listOf(
        "power" to m.showsPower, "previous" to m.showsPrevious, "next" to m.showsNext, "volume" to m.showsVolume, "play" to m.showsPlay,
    ).filter { it.second }.joinToString(" ") { it.first }

    @Test fun eachStateShowsItsButtons() {
        val everything = "power previous next volume play"
        for (state in listOf("playing", "paused", "on", "unknown")) assertEquals(state, everything, shown(media(state)))
        for (state in listOf("idle", "standby", "buffering")) assertEquals(state, "power volume play", shown(media(state)))
        assertEquals("power", shown(media("off")))
        assertEquals("none", shown(media("unavailable")))
    }

    @Test fun aButtonNeedsItsFeature() {
        assertEquals("play can always be asked for", "play", shown(media("playing", 0)))
        assertEquals("power play", shown(media("playing", 256)))
        for (feature in listOf(4, 8, 1024)) assertEquals("volume play", shown(media("playing", feature)))
        assertEquals("previous play", shown(media("playing", "16")))
        assertEquals("not a number", "play", shown(media("playing", "many")))
        assertEquals("none", shown(media("off", 0)))
    }

    @Test fun hideTakesAButtonAway() {
        for (name in listOf("power", "previous", "next", "volume")) {
            assertEquals(name, "power previous next volume play".replace("$name ", ""), shown(media("playing", card = """{"hide": {"${name}_button": true}}""")))
        }
        assertEquals("power previous next volume", shown(media("playing", card = """{"hide": {"play_pause_button": true}}""")))
        assertEquals("false hides nothing", "power previous next volume play", shown(media("playing", card = """{"hide": {"play_pause_button": false}}""")))
        for (state in listOf("off", "unknown")) assertEquals("$state with its power hidden has none", "none", shown(media(state, card = """{"hide": {"power_button": true}}""")))
        assertEquals("volume play", shown(media("idle", card = """{"hide": {"power_button": true}}""")))
    }

    @Test fun playSendsWhatThePlayerSupports() {
        fun play(state: String, features: Int) = media(state, features).play.let { "${it.icon} ${it.service}" }
        assertEquals("mdi:pause media_pause", play("playing", 1 + 4096))
        assertEquals("mdi:stop media_stop", play("playing", 4096))
        assertEquals("mdi:pause media_play_pause", play("playing", 16384))
        for (state in listOf("paused", "idle", "on", "unknown", "standby")) {
            assertEquals(state, "mdi:play media_play", play(state, 1 + 16384))
            assertEquals(state, "mdi:play media_play_pause", play(state, 1))
        }
    }

    @Test fun powerAndMuteSendTheOtherWay() {
        for ((state, service) in listOf("off" to "turn_on", "unknown" to "turn_on", "playing" to "turn_off", "idle" to "turn_off", "standby" to "turn_off")) {
            assertEquals(state, service, media(state).powerService)
            assertEquals(state, service == "turn_off", media(state).powered)
        }
        fun mute(v: Any?) = media("playing", more = mapOf("is_volume_muted" to v)).let { it.muted to it.muteTo }
        assertEquals(true to false, mute(true))
        assertEquals(false to true, mute(false))
        assertEquals(false to true, mute(null))
    }

    private fun line(vararg attrs: Pair<String, Any?>) = media("playing", more = attrs.toMap()).description

    @Test fun theSecondLineSaysWhatKindOfThingPlays() {
        // Bubble's own cases (helpers.test.js).
        for (kind in listOf("music", "image", "video", "track", "album", null)) {
            assertEquals("$kind", "Nina Simone", line("media_content_type" to kind, "media_artist" to "Nina Simone", "app_name" to "Plex"))
        }
        assertEquals("Severance S2E5", line("media_content_type" to "tvshow", "media_series_title" to "Severance", "media_season" to "2", "media_episode" to 5.0))
        assertEquals("Severance S2", line("media_content_type" to "tvshow", "media_series_title" to "Severance", "media_season" to 2))
        assertEquals("Severance", line("media_content_type" to "tvshow", "media_series_title" to "Severance", "media_episode" to 5))
        assertEquals("Plex", line("media_content_type" to "tvshow", "media_season" to "2", "media_episode" to "5", "app_name" to "Plex"))
        assertEquals("FIP", line("media_content_type" to "channel", "media_channel" to "FIP"))
        assertEquals("TuneIn", line("media_content_type" to "channel", "app_name" to "TuneIn"))
        assertEquals("Road trip", line("media_content_type" to "playlist", "media_playlist" to "Road trip", "media_artist" to "Nina Simone"))
        assertEquals("Nina Simone", line("media_content_type" to "playlist", "media_artist" to " Nina Simone "))
        assertEquals("Netflix", line("media_content_type" to "video", "app_name" to "Netflix"))
        assertEquals("", line())
        assertEquals("no entity", "", BubbleMedia(JSONObject(), null).description)
    }

    @Test fun theTitleShowsOnlyWhenSomethingIsKnownOfWhatPlays() {
        fun shows(state: String, vararg attrs: Pair<String, Any?>) = media(state, more = attrs.toMap()).showsMedia
        assertTrue(shows("playing", "media_title" to "Feeling Good"))
        assertTrue("whatever the state", shows("off", "media_title" to "Feeling Good"))
        assertTrue("an artist alone", shows("paused", "media_artist" to "Nina Simone"))
        assertFalse("idle", shows("idle", "media_title" to "Feeling Good"))
        assertFalse("an app alone", shows("playing", "app_name" to "Netflix"))
        assertFalse("the source's name", shows("playing", "media_title" to "HDMI 1", "source" to "HDMI 1 ", "media_artist" to "Nina Simone"))
        assertTrue(shows("playing", "media_title" to "News", "source" to "HDMI 1"))
        assertFalse(shows("playing", "media_title" to " "))
        assertEquals("a number as JavaScript writes it", "1989", media("playing", more = mapOf("media_title" to 1989.0)).title)
    }

    // ---- the cover

    private val cover = BubbleCover(forceIcon = false)
    private fun show(url: String?, state: String = "playing", track: String = "a", now: Long = 0) = cover.show(url, state, track, now)?.let { it.url + "/" + it.playing }

    @Test fun aCoverStaysThroughAMomentWithoutOneAndGoesWithItsTrack() {
        assertEquals("one/a", show("one"))
        assertEquals("the same track names none for a moment", "one/a", show(null))
        assertNull("another track without one", show(null, track = "b"))
        assertEquals("two/b", show("two", track = "b"))
        assertEquals("another track at the same address is another picture", "two/c", show("two", track = "c"))
    }

    @Test fun aPlayerThatIsOffHasNoCover() {
        for (state in listOf("off", "unavailable", "unknown", "standby")) {
            assertEquals("one/a", show("one"))
            assertNull(state, show(null, state = state))
        }
        assertEquals("one it still names shows", "one/a", show("one", state = "off"))
        assertNull(BubbleCover(forceIcon = true).show("one", "playing", "a", 0))
    }

    @Test fun anIdlePlayersCoverGoesAfterTwoSeconds() {
        show("one")
        assertEquals("one/a", show(null, "idle", track = "", now = 1_000))
        assertEquals(3_000L, cover.fadesAt)
        assertEquals("one/a", show(null, "idle", track = "", now = 2_999))
        assertNull(show(null, "idle", track = "", now = 3_000))
        assertNull(cover.fadesAt)
        // One that plays again in time keeps it.
        show("one"); show(null, "idle", track = "a", now = 10_000)
        assertEquals("one/a", show(null, "playing", track = "a", now = 11_000))
        assertNull(cover.fadesAt)
    }
}
