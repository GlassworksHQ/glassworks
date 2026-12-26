/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.app.Application
import dev.glassworks.audio.Loudness
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.platform.AppBuild
import dev.glassworks.raop.RaopReceiver
import dev.glassworks.syncedaudio.AudioSink
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Random

/** AirPlay in the music pane: its id, its switch, its volume and how it shares the speaker with Sendspin. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AirPlaySpeakerTest {
    private val app = RuntimeEnvironment.getApplication()
    private val gains = mutableListOf<Float>()
    private val sink = object : AudioSink {
        override fun open(sampleRate: Int, channels: Int) {}
        override fun write(buf: ShortArray, frames: Int): Int { Thread.sleep(10); return frames }
        override fun timestamp(out: LongArray) = false
        override fun setGain(gain: Float) { synchronized(gains) { gains += gain } }
        override fun close() {}
    }
    private val speaker = AirPlaySpeaker(
        app, { "Kitchen panel" }, { byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x55) },
        onPlaying = {}, onChanged = {}, newSink = { sink }, announce = false,
    )

    @After fun stop() = speaker.stop()

    private fun lastGain() = synchronized(gains) { gains.last() }

    @Test fun theMeterOnlyHearsFramesTheOutputAccepted() {
        val loudness = Loudness()
        val output = object : AudioSink by sink {
            var result = 0
            override fun write(buf: ShortArray, frames: Int) = result
        }
        val metered = MeteredSink(output, loudness)
        metered.open(48_000, 2)
        val samples = shortArrayOf(0, 0, 20_000, 20_000)
        for (result in listOf(0, -6)) {
            output.result = result
            assertEquals(result, metered.write(samples, 2))
            assertNull(loudness.take())
        }
        output.result = 1
        assertEquals(1, metered.write(samples, 2))
        assertEquals(0f, loudness.take())
        assertEquals(1, metered.write(shortArrayOf(20_000, 20_000), 1))
        assertEquals(1f, loudness.take())
    }

    @Test fun theHardwareIdIsMadeUpNeverAMac() {
        repeat(50) { n ->
            val id = AirPlaySpeaker.newHardwareId(Random(n.toLong()))
            assertEquals(6, id.size)
            assertEquals("locally administered", 0x02, id[0].toInt() and 0x02)
            assertEquals("unicast", 0, id[0].toInt() and 0x01)
        }
        assertFalse(AirPlaySpeaker.newHardwareId().contentEquals(AirPlaySpeaker.newHardwareId()))
    }

    @Test fun theHardwareIdIsKept() {
        val prefs = SendspinPrefs(app.getSharedPreferences("airplay-id-test", 0))
        val first = prefs.airplayId()
        assertArrayEquals("senders know the panel again", first, prefs.airplayId())
        assertArrayEquals(first, SendspinPrefs(app.getSharedPreferences("airplay-id-test", 0)).airplayId())
    }

    @Test fun itStartsAndStops() {
        assertEquals("Off", AirPlaySpeaker.statusText(speaker.status))
        speaker.start()
        assertTrue(speaker.started)
        assertEquals("Ready", AirPlaySpeaker.statusText(speaker.status))
        speaker.stop()
        assertFalse(speaker.started)
        assertEquals("Off", AirPlaySpeaker.statusText(speaker.status))
        speaker.start() // again, as when the switch goes back on
        assertTrue(speaker.started)
    }

    @Test fun theVolumeIsTheSendersUnderTheMasterAndAClaimSilencesIt() {
        speaker.start()
        assertEquals(1f, lastGain())
        speaker.setOutputGain(0.5f)
        assertEquals(0.5f, lastGain())
        speaker.setDucked(true)
        assertEquals(0f, lastGain())
        speaker.setDucked(false)
        assertEquals(0.5f, lastGain())
    }

    @Test fun theStatusLineNamesTheTrack() {
        val track = RaopReceiver.Metadata("Clair de lune", "Claude Debussy", null)
        assertEquals("Playing: Claude Debussy – Clair de lune", AirPlaySpeaker.statusText(AirPlaySpeaker.Status(true, "192.0.2.40", track)))
        assertEquals("Playing", AirPlaySpeaker.statusText(AirPlaySpeaker.Status(true, "192.0.2.40")))
        assertEquals("Paused: Claude Debussy – Clair de lune", AirPlaySpeaker.statusText(AirPlaySpeaker.Status(true, "192.0.2.40", track, paused = true)))
        assertEquals("Stopped: the audio output failed", AirPlaySpeaker.statusText(AirPlaySpeaker.Status(false, problem = "the audio output failed")))
        assertTrue(AirPlaySpeaker.statusText(AirPlaySpeaker.Status(true, announced = false)).startsWith("Ready, but not announced"))
        // Home Assistant refuses a state over 255 characters.
        val long = RaopReceiver.Metadata("x".repeat(300), "y".repeat(300), null)
        assertEquals(255, AirPlaySpeaker.statusText(AirPlaySpeaker.Status(true, "192.0.2.40", long)).length)
    }

    @Test fun theNewestSourceHasTheSpeaker() {
        val a = SpeakerArbiter()
        fun d(claimed: Boolean = false, airplay: Boolean, sendspin: Boolean) = a.decide(claimed, airplay, sendspin)
        assertEquals("Sendspin alone", SpeakerArbiter.Quiet(sendspin = false, airplay = false), d(airplay = false, sendspin = true))
        assertEquals("AirPlay starts: Sendspin goes quiet", SpeakerArbiter.Quiet(sendspin = true, airplay = false), d(airplay = true, sendspin = true))
        assertEquals("asked again, nothing changes", SpeakerArbiter.Quiet(sendspin = true, airplay = false), d(airplay = true, sendspin = true))
        assertEquals("AirPlay pauses: Sendspin is back", SpeakerArbiter.Quiet(sendspin = false, airplay = false), d(airplay = false, sendspin = true))
        assertEquals("AirPlay resumes: it has the speaker again", SpeakerArbiter.Quiet(sendspin = true, airplay = false), d(airplay = true, sendspin = true))
        assertEquals("Sendspin stops", SpeakerArbiter.Quiet(sendspin = false, airplay = false), d(airplay = true, sendspin = false))
        assertEquals("Sendspin starts later: AirPlay goes quiet", SpeakerArbiter.Quiet(sendspin = false, airplay = true), d(airplay = true, sendspin = true))
        assertEquals("voice quiets both", SpeakerArbiter.Quiet(sendspin = true, airplay = true), d(claimed = true, airplay = true, sendspin = true))
        assertEquals("and gives the speaker back", SpeakerArbiter.Quiet(sendspin = false, airplay = true), d(airplay = true, sendspin = true))
        assertEquals("AirPlay ends", SpeakerArbiter.Quiet(sendspin = false, airplay = false), d(airplay = false, sendspin = true))

        val b = SpeakerArbiter()
        assertEquals("both start at once: AirPlay", SpeakerArbiter.Quiet(sendspin = true, airplay = false), b.decide(false, airplay = true, sendspin = true))
    }

    @Test fun thePaneRunsEachSourceByItsOwnSwitch() {
        val ctx = PaneContext(
            app, { app.getSharedPreferences("music-pane-test-$it", 0) },
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = SendspinPane(ctx, haBase = { null })
        val switches = pane.entities().filterIsInstance<SwitchEntity>().map { it.objectId }
        assertEquals("Home Assistant's switches (what they call)", listOf(SENDSPIN_SWITCH, AIRPLAY_SWITCH, CARD_SWITCH), switches)
        assertEquals("Sendspin is on by default", true, pane.view.sendspinOn)
        assertEquals("AirPlay is off by default", false, pane.view.airplayOn)
        assertEquals("the card is off by default", false, pane.view.cardOn)
        pane.setSendspin(false) // keep the test off the network
        try {
            pane.start()
            assertFalse(pane.player.started)
            assertFalse(pane.airplay.started)
            pane.setAirplay(true)
            waitFor { pane.airplay.started }
            assertTrue(pane.view.airplayOn)
            pane.onEvent(PanelEvent.SpeakerClaimed(true)) // reaches AirPlay without a sender playing
            pane.onEvent(PanelEvent.SpeakerClaimed(false))
            pane.setAirplay(false)
            waitFor { !pane.airplay.started }
            pane.setAirplay(true)
            waitFor { pane.airplay.started }
        } finally {
            pane.stop()
        }
        assertFalse("the pane's stop stops AirPlay", pane.airplay.started)
        assertNotEquals(null, pane.entities().single { it.objectId == "airplay_status" })
    }

    private fun waitFor(cond: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            assertTrue("timed out", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }
}
