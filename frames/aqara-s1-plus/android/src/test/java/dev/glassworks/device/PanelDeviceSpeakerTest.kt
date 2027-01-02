/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

import android.app.Application
import android.os.Handler
import dev.glassworks.assist.ExoAudioPlayer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.MediaCommand
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PanelEvent
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PanelDeviceSpeakerTest {

    private val claims = Collections.synchronizedList(ArrayList<PanelEvent.SpeakerClaimed>())
    private val exec = ManualExecutor()
    private val mdns = RecordingMdns()
    private lateinit var device: PanelDevice

    private val identity = DeviceIdentity(
        name = "aqara-s1-plus-000001", friendlyName = "Aqara S1 Plus", macAddress = "02:00:00:00:00:01",
        esphomeVersion = PanelDevice.ESPHOME_VERSION, compilationTime = "test", manufacturer = "Aqara",
        model = "test", voiceFeatures = PanelDevice.VOICE_FEATURES,
    )

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val recorder = object : Pane {
            override val id = "recorder"
            override fun entities() = emptyList<dev.glassworks.esphome.ApiEntity>()
            override fun onEvent(event: PanelEvent) {
                if (event is PanelEvent.SpeakerClaimed) claims += event
            }
        }
        device = PanelDevice(
            app, runtime, buildPanes = { listOf(recorder) }, onApiHello = { _, _ -> },
            exec = exec, mdns = mdns, apiPort = 0, apiBindAddress = InetAddress.getLoopbackAddress(),
        )
        device.initEntities(identity)
    }

    @After fun tearDown() {
        device.stop()
    }

    private fun speaker() = device.entityList().single { it.objectId == "speaker" }
    private fun mediaPlayer(): ExoAudioPlayer = ReflectionHelpers.getField(device, "mediaPlayer")
    private fun voicePlayer(): ExoAudioPlayer = ReflectionHelpers.getField(device, "voicePlayer")
    private fun announcing(): Boolean = ReflectionHelpers.getField(device, "announcing")

    private fun drain(player: ExoAudioPlayer) {
        val h = ReflectionHelpers.getField<Handler>(player, "handler")
        val done = CountDownLatch(1)
        h.post { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    /** What the players were asked, what they say about it on esphome-main, and what comes of that. */
    private fun settle() {
        drain(voicePlayer())
        exec.runDue()
        drain(mediaPlayer())
    }

    private fun finishVoice(ok: Boolean) {
        val vp = voicePlayer()
        val h = ReflectionHelpers.getField<Handler>(vp, "handler")
        val finish = ExoAudioPlayer::class.java.getDeclaredMethod("finish", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val done = CountDownLatch(1)
        h.post {
            finish.invoke(vp, ok, true)
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        exec.runDue()
    }

    private fun sendMedia(url: String, announce: Boolean) {
        val s = speaker()
        val w = ProtoWriter().fixed32(1, s.key, true).bool(6, true).string(7, url)
        if (announce) w.bool(8, true).bool(9, true)
        s.command(ProtoMessage(w.toByteArray()))
        exec.runDue()
    }

    private fun sendCmd(cmd: Int) {
        val s = speaker()
        s.command(ProtoMessage(ProtoWriter().fixed32(1, s.key, true).bool(2, true).uint32(3, cmd).toByteArray()))
        exec.runDue()
    }

    /** A pane takes the speaker, or lets go of it. */
    private fun claim(owner: String, on: Boolean) {
        PanelDevice::class.java.getDeclaredMethod("emit", PanelEvent::class.java).apply { isAccessible = true }.invoke(device, PanelEvent.SpeakerClaimed(on, owner))
        exec.runDue()
        drain(mediaPlayer())
    }

    @Test fun overlappingAnnouncementsCountAsOneAndResumeConnectingMusicOnce() {
        // Music is connecting/buffering when the first announcement arrives.
        sendMedia("http://192.0.2.1:1/music.mp3", announce = false)
        sendMedia("http://192.0.2.1:1/ann1.mp3", announce = true)
        drain(mediaPlayer())
        assertTrue("connecting music was paused", mediaPlayer().isPaused)
        assertFalse(mediaPlayer().isActive)
        assertTrue(announcing())
        assertEquals(listOf(PanelEvent.SpeakerClaimed(true, PanelDevice.ANNOUNCE_OWNER)), claims)

        // A second announcement overlaps: the first's onDone(false) must not release the speaker or resume music.
        sendMedia("http://192.0.2.1:1/ann2.mp3", announce = true)
        settle()
        assertTrue("still announcing for the second announcement", announcing())
        assertTrue("music remains paused during second announcement", mediaPlayer().isPaused)
        assertFalse(mediaPlayer().isActive)
        assertEquals("overlapping announcements count as one claim", listOf(PanelEvent.SpeakerClaimed(true, PanelDevice.ANNOUNCE_OWNER)), claims)

        // Finishing the second announcement releases once and resumes music once.
        finishVoice(true)
        drain(mediaPlayer())
        assertFalse(announcing())
        assertTrue("music resumed after last announcement", mediaPlayer().isActive)
        assertFalse(mediaPlayer().isPaused)
        assertEquals(
            listOf(
                PanelEvent.SpeakerClaimed(true, PanelDevice.ANNOUNCE_OWNER),
                PanelEvent.SpeakerClaimed(false, PanelDevice.ANNOUNCE_OWNER),
            ),
            claims,
        )
    }

    @Test fun stopCancelsSecondOverlappingAnnouncementAndDoesNotResumeMusic() {
        sendMedia("http://192.0.2.1:1/music.mp3", announce = false)
        sendMedia("http://192.0.2.1:1/ann1.mp3", announce = true)
        sendMedia("http://192.0.2.1:1/ann2.mp3", announce = true)
        settle()
        assertTrue(announcing())

        sendCmd(MediaCommand.STOP)
        settle()

        assertFalse("second announcement stopped", announcing())
        assertFalse("music stayed stopped", mediaPlayer().isActive)
        assertFalse(mediaPlayer().isPaused)
        assertEquals(
            listOf(
                PanelEvent.SpeakerClaimed(true, PanelDevice.ANNOUNCE_OWNER),
                PanelEvent.SpeakerClaimed(false, PanelDevice.ANNOUNCE_OWNER),
            ),
            claims,
        )
    }

    @Test fun overlappingAnnouncementsWithoutMusicDoNotStartMusic() {
        sendMedia("http://192.0.2.1:1/ann1.mp3", announce = true)
        sendMedia("http://192.0.2.1:1/ann2.mp3", announce = true)
        drain(voicePlayer())
        finishVoice(true)
        drain(mediaPlayer())

        assertFalse(announcing())
        assertFalse(mediaPlayer().isActive)
        assertFalse(mediaPlayer().isPaused)
        assertEquals(
            listOf(
                PanelEvent.SpeakerClaimed(true, PanelDevice.ANNOUNCE_OWNER),
                PanelEvent.SpeakerClaimed(false, PanelDevice.ANNOUNCE_OWNER),
            ),
            claims,
        )
    }

    /** The announcement ends while the assistant still talks, or a notification sounds in between: the music waits for the last of them. */
    @Test fun theMusicGoesOnAfterTheLastWhoHoldsTheSpeaker() {
        sendMedia("http://192.0.2.1:1/music.mp3", announce = false)
        sendMedia("http://192.0.2.1:1/ann1.mp3", announce = true)
        claim("assist", true)
        finishVoice(true)
        settle()
        assertFalse(announcing())
        assertTrue("the assistant still has the speaker", mediaPlayer().isPaused)
        claim("notifications", true)
        claim("assist", false)
        assertTrue("and now the notification", mediaPlayer().isPaused)
        claim("notifications", false)
        assertTrue(mediaPlayer().isActive && !mediaPlayer().isPaused)
        claim("notifications", false) // nobody left to go
        assertTrue(mediaPlayer().isActive)
    }

    /** What a person does with the music during a reply stands after it. */
    @Test fun aPersonsPauseStopAndOtherMusicStandAfterAReply() {
        sendMedia("http://192.0.2.1:1/music.mp3", announce = false)
        claim("assist", true)
        sendCmd(MediaCommand.PAUSE)
        claim("assist", false)
        assertTrue("paused stays paused", mediaPlayer().isPaused && !mediaPlayer().isActive)

        sendCmd(MediaCommand.PLAY)
        claim("assist", true)
        sendCmd(MediaCommand.STOP)
        claim("assist", false)
        assertFalse("stopped stays stopped", mediaPlayer().isPaused || mediaPlayer().isActive)

        // "Play some jazz": it starts while the assistant works on it, waits for the spoken reply, and goes on.
        claim("assist", true)
        sendMedia("http://192.0.2.1:1/jazz.mp3", announce = false)
        drain(mediaPlayer())
        assertTrue(mediaPlayer().isActive)
        claim("assist", true)
        assertTrue(mediaPlayer().isPaused)
        claim("assist", false)
        assertTrue(mediaPlayer().isActive)
    }
}
