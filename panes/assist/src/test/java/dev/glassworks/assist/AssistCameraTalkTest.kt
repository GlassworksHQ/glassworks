/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.platform.AppBuild
import dev.glassworks.voice.VoiceAssistantController
import dev.glassworks.voice.VoiceEvent
import dev.glassworks.voice.VoiceInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AssistCameraTalkTest {
    private val app = RuntimeEnvironment.getApplication()
    private val starts = mutableListOf<Boolean>()
    private val changes = mutableListOf<Boolean>()
    private var stopping = {}
    private var chime = {}
    private var beforeMute = {}
    private var broadcast: (PanelEvent) -> Unit = {}
    private val pane = AssistPane(
        ctx = PaneContext(
            app, { app.getSharedPreferences(it, 0) }, DeviceIdentity("test", "Test", "", "x", "x", "x", "x", 0),
            AppBuild("1.0", 1, debug = false), publishStates = {}, emit = { broadcast(it) },
            entitiesChanged = {}, sendEvent = { _, _ -> },
        ),
        player = object : UrlPlayer {
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
            override fun stop() {}
        },
        speaker = object : SpeakerMedia {
            override val playing = false
            override val announcing = false
            override fun pause() {}
            override fun resume() {}
        },
        resolveUrl = { it }, wakeChime = { chime() }, onVoiceEvent = {},
        createInput = { _, _, _ ->
            object : VoiceInput.Releasable {
                override fun muteAndAwaitRelease(onReleased: (Boolean) -> Unit) {
                    beforeMute()
                    setMuted(true)
                    onReleased(true)
                }
                override var controller: VoiceAssistantController? = null
                override var threshold = 0.5f
                override var onError: ((String) -> Unit)? = null
                override fun start(muted: Boolean) { starts += muted }
                override fun stop() { stopping() }
                override fun setMuted(m: Boolean) { changes += m }
                override fun setGain(g: Float) {}
                override fun available() = emptyList<WakeWordInfo>()
                override fun activeIds() = emptyList<String>()
                override fun setActive(ids: List<String>) {}
            }
        },
    )

    @Test fun wakeDispatchCanFinishWhileMainHoldsTheCameraLock() {
        val inChime = CountDownLatch(1)
        val acquiring = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val claims = mutableListOf<PanelEvent.SpeakerClaimed>()
        chime = {
            inChime.countDown()
            assertTrue(acquiring.await(5, TimeUnit.SECONDS))
        }
        broadcast = { event ->
            if (event is PanelEvent.SpeakerClaimed) {
                pane.onEvent(event) // PanelDevice fans this back to Assist on the mic thread.
                claims += event
            }
        }
        beforeMute = {
            // Stand in for waiting on VoiceEngine's wakeAdmission, while still in CameraTalk.acquire.
            acquiring.countDown()
            assertTrue("wake dispatch waited on main or CameraTalk", delivered.await(5, TimeUnit.SECONDS))
        }
        pane.start()
        try {
            val wake = FutureTask {
                pane.dispatch(VoiceEvent.WakeDetected)
                delivered.countDown()
            }
            Thread(wake, "assist-wake-test").apply { isDaemon = true; start() }
            assertTrue(inChime.await(5, TimeUnit.SECONDS))
            val answers = mutableListOf<Boolean>()
            val release = pane.acquireCameraMicrophone { answers += it }
            wake.get(5, TimeUnit.SECONDS)
            assertEquals(listOf(PanelEvent.SpeakerClaimed(true, AssistPane.OWNER)), claims)
            assertEquals(listOf(true), changes)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf(true), answers)
            release()
        } finally {
            acquiring.countDown()
            pane.stop()
        }
    }

    @Test fun runningAssistOnlyMutesForTheDurationOfTalk() {
        pane.start()
        try {
            assertEquals(listOf(false), starts)
            val answers = mutableListOf<Boolean>()
            val release = pane.acquireCameraMicrophone { answers += it }
            assertEquals(listOf(true), changes)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf(true), answers)
            release()
            assertEquals(listOf(true, false), changes)
        } finally {
            pane.stop()
        }
    }

    @Test fun voiceStartingOrUnmutingDuringTalkStaysMutedUntilRelease() {
        val release = pane.acquireCameraMicrophone { assertTrue(it) }
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use {
                assertTrue("handle Assist here instead of opening a second microphone", pane.openAssist(it.get(), true) {})
            }
            pane.start()
            assertEquals(listOf(true), starts)
            pane.onEvent(PanelEvent.SettingChanged(VoicePrefs.KEY_MIC_MUTED))
            assertEquals(listOf(true), changes)
            release()
            assertEquals(listOf(true, false), changes)
        } finally {
            pane.stop()
        }
    }

    @Test fun shutdownRefusesAcquisitionAndRestartDropsTheOldOwner() {
        val old = pane.acquireCameraMicrophone { assertTrue(it) }
        pane.start()
        val granted = mutableListOf<Boolean>()
        stopping = { pane.acquireCameraMicrophone { granted += it } }
        pane.stop()
        assertEquals(listOf(false), granted)
        stopping = {}
        pane.start()
        try {
            assertEquals(listOf(true, false), starts)
            old()
            assertTrue(changes.isEmpty())
        } finally {
            pane.stop()
        }
    }

    @Test fun aCameraCanFinishStoppingAfterVoiceRestarts() {
        val answers = mutableListOf<Boolean>()
        val release = pane.acquireCameraMicrophone(revoked = { answers += false }) { answers += it }
        pane.start()
        pane.stop()
        pane.start()
        try {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(listOf(true, false), answers)
            assertEquals(listOf(true, true), starts)
            release()
            assertEquals(listOf(false), changes)
        } finally {
            pane.stop()
        }
    }
}
