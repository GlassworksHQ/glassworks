/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.platform.AppBuild
import dev.glassworks.raop.RaopReceiver
import dev.glassworks.sendspin.SendspinPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The music pane's Now playing card: when it shows, what it says, and its switch. The titles are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MusicCardTest {
    private val track = MusicNow(MusicNow.Source.SENDSPIN, playing = true, title = "Harbour Lights", artist = "The Example Trio", album = "Night Ferry")

    @Test fun itShowsWhileMusicPlaysAndOnlyWhenAsked() {
        val c = MusicCard()
        assertNull("off by default: the setting is off", c.update(track, 0, enabled = false, covered = false))
        assertNotNull(c.update(track, 10, enabled = true, covered = false))
        assertNull("nothing plays", MusicCard().update(MusicNow(), 0, enabled = true, covered = false))
        assertNull("a paused track at the start doesn't show", MusicCard().update(track.copy(playing = false), 0, enabled = true, covered = false))
    }

    @Test fun itLingersAfterTheMusicStopsThenGoes() {
        val c = MusicCard()
        c.update(track, 0, enabled = true, covered = false)
        val paused = track.copy(playing = false)
        assertNotNull("still there right after the pause", c.update(paused, 1_000, enabled = true, covered = false))
        assertTrue(c.live)
        assertNotNull(c.update(paused, 1_000 + MusicCard.LINGER_MS - 1, enabled = true, covered = false))
        assertNull("gone a few seconds later", c.update(paused, 1_000 + MusicCard.LINGER_MS, enabled = true, covered = false))
        assertFalse("nothing left to tick for", c.live)
        assertNotNull("back when it plays again", c.update(track, 20_000, enabled = true, covered = false))
    }

    @Test fun anOpenSheetKeepsAPausedTrackAndTheWaitStartsWhenItCloses() {
        val c = MusicCard()
        c.update(track, 0, enabled = true, covered = false, held = true)
        val paused = track.copy(playing = false)
        c.update(paused, 1_000, enabled = true, covered = false, held = true) // Pause, pressed on the sheet
        assertNotNull("someone may press Play", c.update(paused, 30_000, enabled = true, covered = false, held = true))
        // The sheet closes 900 ms after the last held update: the full wait runs from the first update after that.
        assertNotNull("the sheet closed: it lingers from here", c.update(paused, 30_900, enabled = true, covered = false))
        assertNotNull("a whole wait after it closed", c.update(paused, 30_900 + MusicCard.LINGER_MS - 1, enabled = true, covered = false))
        assertNull("then it goes", c.update(paused, 30_900 + MusicCard.LINGER_MS, enabled = true, covered = false))
        assertNull(c.update(paused, 31_000 + MusicCard.LINGER_MS, enabled = true, covered = false))
        assertEquals("the position stands where the music stopped", 1_000, c.positionTime(40_000))
        assertNull("a paused track at the start doesn't show, held or not", MusicCard().update(paused, 0, enabled = true, covered = false, held = true))
    }

    @Test fun closeHidesItUntilTheNextTrackOrStart() {
        val c = MusicCard()
        c.update(track, 0, enabled = true, covered = false)
        c.close()
        assertNull(c.shown)
        assertNull("the same track: still closed", c.update(track, 1_000, enabled = true, covered = false))
        assertTrue("it keeps checking for the next track", c.live)
        assertNotNull("the next track", c.update(track.copy(title = "Low Tide"), 2_000, enabled = true, covered = false))
        c.close()
        c.update(track.copy(title = "Low Tide", playing = false), 3_000, enabled = true, covered = false)
        assertNotNull("the next start", c.update(track.copy(title = "Low Tide"), 4_000, enabled = true, covered = false))
        c.close()
        assertNotNull("another source is another track", c.update(track.copy(source = MusicNow.Source.AIRPLAY), 5_000, enabled = true, covered = false))
    }

    @Test fun theVideoPaneCoversIt() {
        val c = MusicCard()
        assertNull(c.update(track, 0, enabled = true, covered = true))
        assertTrue("it comes back when the video goes", c.live)
        assertNotNull(c.update(track, 1_000, enabled = true, covered = false))
    }

    @Test fun whatItSays() {
        assertEquals("Harbour Lights", MusicCard.title(track))
        assertEquals("The Example Trio · Night Ferry", MusicCard.subtitle(track))
        val titleOnly = MusicNow(MusicNow.Source.AIRPLAY, true, title = "Harbour Lights")
        assertEquals("where it comes from, under a bare title", "AirPlay", MusicCard.subtitle(titleOnly))
        val nothing = MusicNow(MusicNow.Source.SENDSPIN, true)
        assertEquals("Music Assistant", MusicCard.title(nothing))
        assertEquals("", MusicCard.subtitle(nothing))
        assertEquals("AirPlay", MusicCard.title(MusicNow(MusicNow.Source.AIRPLAY, true, artist = "The Example Trio")))
        assertEquals("The Example Trio", MusicCard.subtitle(MusicNow(MusicNow.Source.AIRPLAY, true, artist = "The Example Trio")))
    }

    @Test fun whereItIs() {
        val n = track.copy(positionMs = 60_000, durationMs = 240_000, speed = 1f, atMs = 1_000)
        assertEquals(0.25f, MusicCard.progress(n, 1_000)!!, 0.0001f)
        assertEquals("it moves", 0.5f, MusicCard.progress(n, 61_000)!!, 0.0001f)
        assertEquals("never past the end", 1f, MusicCard.progress(n, 10_000_000)!!, 0.0001f)
        assertNull("no length: no line", MusicCard.progress(track.copy(positionMs = 5_000, durationMs = 0), 0))
        assertNull("no position: no line", MusicCard.progress(track.copy(durationMs = 240_000), 0))
        // After a pause the line stands where it stopped.
        val c = MusicCard()
        c.update(track, 0, enabled = true, covered = false)
        c.update(track.copy(playing = false), 3_000, enabled = true, covered = false)
        assertEquals(3_000, c.positionTime(5_000))
    }

    @Test fun eachSourceAsTheCardSeesIt() {
        val ss = sendspinNow(
            SendspinPlayer.Track("Harbour Lights", "The Example Trio", "Night Ferry", "http://192.0.2.30:8095/imageproxy?path=a.jpg",
                SendspinPlayer.Progress(61_000, 245_000, 1f, 9_000_000_000)),
            playing = true,
        )
        assertEquals(MusicNow.Source.SENDSPIN, ss.source)
        assertEquals("Night Ferry", ss.album)
        assertEquals(Cover.Link("http://192.0.2.30:8095/imageproxy?path=a.jpg"), ss.cover)
        assertEquals(61_000, ss.positionAt(9_000))
        assertEquals("no metadata yet", MusicNow(MusicNow.Source.SENDSPIN, true), sendspinNow(null, true))
        assertEquals("no controller role: nothing to ask", emptySet<MusicNow.Command>(), ss.commands)
        val controlled = sendspinNow(null, true, SendspinPlayer.Command.entries.toSet())
        assertEquals("Music Assistant's transport, less Stop (the halo pauses)",
            setOf(MusicNow.Command.PLAY, MusicNow.Command.PAUSE, MusicNow.Command.PREVIOUS, MusicNow.Command.NEXT), controlled.commands)

        val image = Cover.Image(3, byteArrayOf(1, 2, 3))
        val status = AirPlaySpeaker.Status(true, "192.0.2.40", RaopReceiver.Metadata("Low Tide", "The Example Trio", "Night Ferry"),
            cover = image, progress = AirPlaySpeaker.Progress(30_000, 200_000, 2_000_000_000))
        val ap = airplayNow(status, playing = true)
        assertEquals("Low Tide", ap.title)
        assertEquals("airplay:3", ap.cover?.id)
        assertEquals("no remote control found: nothing to ask", emptySet<MusicNow.Command>(), ap.commands)
        assertEquals(AIRPLAY_COMMANDS, airplayNow(status, playing = true, controllable = true).commands)
        assertEquals(31_000, ap.positionAt(3_000))
        // Paused: the card holds the line where the music stopped.
        val card = MusicCard()
        card.update(ap, 2_500, enabled = true, covered = false)
        val paused = airplayNow(status, playing = false)
        card.update(paused, 3_000, enabled = true, covered = false)
        assertEquals(31_000, paused.positionAt(card.positionTime(6_000)))
    }

    @Test fun theSwitchIsOffByDefaultAndTheHubHearsIt() {
        val app = RuntimeEnvironment.getApplication()
        val ctx = PaneContext(
            app, { app.getSharedPreferences("music-card-test-$it", 0) },
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val hub = MusicHub()
        var heard = 0
        hub.addListener { heard++ }
        val pane = SendspinPane(ctx, haBase = { null }, hub = hub)
        // What the assistant knows this panel's own players by, so that no reply comes back to it (#5423).
        val ids = pane.playerIds
        assertEquals(setOf(43, 12), ids.map { it.length }.toSet())
        assertEquals("the same ones each time", ids, pane.playerIds)
        assertTrue(pane.player.clientId in ids)
        val switch = pane.entities().filterIsInstance<SwitchEntity>().single { it.objectId == CARD_SWITCH }
        assertEquals("music_card", CARD_SWITCH)
        assertTrue("disabled in Home Assistant until someone enables it", switch.disabledByDefault)
        assertTrue("an encrypted connection only", switch.authOnly)
        assertFalse(pane.view.cardOn)
        pane.view.setCard(true)
        assertTrue(SendspinPrefs(app.getSharedPreferences("music-card-test-sendspin", 0)).card)
        assertTrue("the card hears the change", heard > 0)
        val before = heard
        pane.onEvent(PanelEvent.SettingChanged(SendspinPrefs.KEY_CARD))
        assertTrue("an adb extra reaches the card too", heard > before)
        assertEquals("nothing plays while the pane is off", MusicNow(), hub.now())
    }

    @Test fun aPausedAirPlayTrackDoesntCountThePauseAsPlayed() {
        val ms = 1_000_000L
        val start = AirPlaySpeaker.Progress(positionMs = 30_000, durationMs = 200_000, atNanos = 0)
        val paused = start.pausedAt(10_000 * ms)
        assertEquals("it stands where the audio stopped", 40_000, paused.positionAt(70_000 * ms))
        assertEquals("pausing again changes nothing", paused, paused.pausedAt(90_000 * ms))
        val resumed = paused.resumedAt(70_000 * ms)
        assertEquals("a minute paused isn't a minute played", 45_000, resumed.positionAt(75_000 * ms))
        val status = AirPlaySpeaker.Status(true, "192.0.2.40", RaopReceiver.Metadata("Low Tide", null, null), paused = true, progress = paused)
        assertEquals("the card's line stands too", 40_000, airplayNow(status, playing = false).positionAt(500_000))
    }

    @Test fun aClosedCardStaysClosedWhenTheSenderLetsGoOfTheTrack() {
        val last = LastPlayed()
        val playing = MusicNow(MusicNow.Source.AIRPLAY, playing = true, title = "Low Tide", artist = "Juniper Avenue", cover = Cover.Image(1, byteArrayOf(1)))
        val card = MusicCard()
        card.update(last.next(playing), 0, enabled = true, covered = false)
        card.close()
        // The sender tears down: AirPlay's status has no title, cover or position any more, and nothing plays.
        val stopped = last.next(null)
        assertEquals("the track as it was", "Low Tide", stopped.title)
        assertEquals("airplay:1", stopped.cover?.id)
        assertFalse(stopped.playing)
        assertNull("still closed", card.update(stopped, 1_000, enabled = true, covered = false))
        // And one that wasn't closed lingers with its title, not as a bare AirPlay card.
        val open = MusicCard()
        open.update(playing, 0, enabled = true, covered = false)
        assertEquals("Low Tide", open.update(stopped, 1_000, enabled = true, covered = false)?.title)
        last.forget()
        assertEquals(MusicNow(), last.next(null))
    }
}
