/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.camera.CameraMicrophone.State
import dev.glassworks.engine.vitro.camera.CameraTalk
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroView
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CameraTalkTest {
    private val log = mutableListOf<String>()
    private var mute: (() -> Unit)? = null
    private lateinit var permission: (Boolean) -> Unit
    private lateinit var grant: (Boolean) -> Unit
    private lateinit var reply: (State) -> Unit
    private lateinit var meter: (Float) -> Unit
    private lateinit var stopped: () -> Unit
    private var state = State.OFF
    private var level = 0f
    private val mic = object : CameraMicrophone {
        override fun start(state: (State) -> Unit, level: (Float) -> Unit) {
            log += "record"
            reply = state
            meter = level
        }
        override fun stop(stopped: () -> Unit) {
            log += "stop"
            this@CameraTalkTest.stopped = stopped
        }
    }
    private val talk = CameraTalk(
        permission = { permission = it },
        acquire = { grant = it; log += "pause"; { log += "resume" } },
        watchMute = { mute = it; { mute = null } },
        render = { s, l -> state = s; level = l },
    ).apply { attach(mic) }

    private fun start() {
        talk.toggle()
        assertEquals(State.CONNECTING, state)
        assertTrue(log.isEmpty())
        permission(true)
        assertEquals(listOf("pause"), log)
        grant(true)
        assertEquals(listOf("pause", "record"), log)
    }

    @Test fun stopWaitsForRecorderAndLateEventsCannotRestartIt() {
        start()
        reply(State.ON)
        meter(.55f)
        assertEquals(.55f, level)
        talk.toggle()
        assertEquals("stop", log.last())
        reply(State.ON)
        meter(.9f)
        assertEquals(State.OFF, state)
        assertEquals(0f, level)
        stopped()
        talk.close()
        assertEquals(listOf("pause", "record", "stop", "resume"), log)
        assertNull(mute)
    }

    @Test fun muteWhileConnectingAndChangingPlayerDuringRetryBothStopCapture() {
        start()
        mute!!()
        assertEquals("stop", log.last())
        stopped()
        log.clear()
        start()
        reply(State.ON)
        reply(State.CONNECTING)
        talk.attach(null)
        assertEquals("stop", log.last())
        stopped()
        assertEquals("resume", log.last())
    }

    @Test fun aRevokedGrantStopsTheRecorderBeforeReleasingAssist() {
        start()
        reply(State.ON)
        grant(false)
        assertEquals("stop", log.last())
        stopped()
        assertEquals("resume", log.last())
    }

    @Test fun permissionDenialSticksAndNeverTouchesAssist() {
        talk.toggle()
        permission(false)
        assertEquals(State.DENIED, state)
        talk.toggle()
        assertEquals(State.DENIED, state)
        assertTrue(log.isEmpty())
    }

    @Test fun cancellationAndCloseInvalidateBothPendingAnswers() {
        talk.toggle()
        talk.toggle()
        permission(true)
        assertTrue(log.isEmpty())
        talk.toggle()
        permission(true)
        talk.close()
        grant(true)
        assertEquals(listOf("pause", "resume"), log)
    }

    @Test fun rejectedOfferShowsFailureAndRestoresVoiceAfterStop() {
        start()
        reply(State.FAILED)
        assertEquals(State.FAILED, state)
        assertEquals("stop", log.last())
        stopped()
        assertEquals("resume", log.last())
    }

    @Test fun synchronousRefusalReleasesTheReturnedHandleWithoutStarting() {
        val sync = CameraTalk({ it(true) }, { it(false); { log += "release" } }, { {} }, { s, _ -> state = s })
        sync.attach(mic)
        sync.toggle()
        assertEquals(State.FAILED, state)
        assertEquals(listOf("release"), log)
    }

    private val host = object : dev.glassworks.engine.PageHost by RecordingHost() {
        override fun trusts(url: String) = url == FakeHaServer.BASE
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) { permission = answer }
        override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
            log += "pause"
            ready(true)
            return { log += "resume" }
        }
    }

    private val cover by lazy { VitroView(Robolectric.buildActivity(android.app.Activity::class.java).setup().get(), EntityStore(), 0).cover }

    @Test fun webCardCanAskOnFingerDownWhileNativeTalkWaitsForFingerUp() {
        val talk = CameraTalkPage(host, cover)
        val changes = mutableListOf<Boolean>()
        val inner = RecordingPage(Robolectric.buildActivity(android.app.Activity::class.java).setup().get())
        val card = talk.watch(object : Page by inner {
            override fun setCovered(covered: Boolean) { changes += covered }
        })
        cover.setDark(true)
        cover.set(true)
        assertTrue(changes.last())
        cover.set(false)
        assertFalse(changes.last())
        assertTrue(talk.quiet)
        cover.setDark(false)
        assertFalse(talk.quiet)
        card.close()
    }

    @Test fun webCardsFollowOverlappingCoversIncludingWhenOpenedDuringSleep() {
        val talk = CameraTalkPage(host, cover)
        val changes = mutableListOf<Boolean>()
        val inner = RecordingPage(Robolectric.buildActivity(android.app.Activity::class.java).setup().get())
        cover.set(true)
        val card = talk.watch(object : Page by inner {
            override fun setCovered(covered: Boolean) { changes += covered }
        })
        assertEquals(listOf(true), changes)
        cover.assistCovering = true
        cover.set(false)
        talk.setScreenOn(false)
        cover.assistCovering = false
        talk.setActive(false)
        talk.setScreenOn(true)
        assertTrue(changes.all { it })
        talk.setActive(true)
        assertFalse(changes.last())
        val count = changes.size
        talk.setResumed(false) // Android's permission prompt
        talk.setResumed(true)
        card.close()
        cover.setDark(true)
        assertEquals(count, changes.size)
        assertTrue(inner.closed)
        assertTrue(inner.actives.isEmpty())
        assertEquals(0, inner.reloads)
    }

    @Test fun assistStopsTalkAndOnlyAnotherTapStartsItAgain() {
        val page = CameraTalkPage(host, cover)
        val call = page.open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        call.toggle()
        permission(true)
        reply(State.ON)
        cover.assistCovering = true
        assertEquals(State.OFF, state)
        assertTrue(page.quiet)
        assertEquals(listOf("pause", "record", "stop"), log)
        stopped()
        cover.assistCovering = false
        assertFalse(page.quiet)
        assertEquals(State.OFF, state)
        assertEquals(listOf("pause", "record", "stop", "resume"), log)
        call.toggle()
        permission(true)
        assertEquals(listOf("pause", "record"), log.takeLast(2))
        page.dismiss(call)
        stopped()
    }

    @Test fun evenABriefScreensaverCancelsAPendingPermission() {
        val page = CameraTalkPage(host, cover)
        val call = page.open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        call.toggle()
        cover.set(true)
        cover.set(false)
        permission(true)
        assertEquals(State.OFF, state)
        assertTrue(log.isEmpty())
        page.dismiss(call)
    }

    @Test fun aStartIsRefusedUntilTheLastCoverGoes() {
        val page = CameraTalkPage(host, cover)
        val call = page.open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        cover.setDark(true)
        call.toggle()
        assertEquals(State.FAILED, state)
        cover.assistCovering = true
        cover.setDark(false)
        call.toggle()
        assertEquals(State.FAILED, state)
        assertFalse(::permission.isInitialized)
        cover.assistCovering = false
        call.toggle()
        assertEquals(State.CONNECTING, state)
        page.dismiss(call)
    }

    @Test fun aLostStopReplyCannotPermanentlyHoldAssistOrReleaseANewerGrant() {
        val page = CameraTalkPage(host)
        fun open() = page.open(FakeHaServer.BASE) { _, _ -> }.apply { attach(mic) }
        val first = open()
        first.toggle()
        permission(true)
        reply(State.ON)
        page.dismiss(first)
        val late = stopped
        val main = shadowOf(android.os.Looper.getMainLooper())
        main.idleFor(Duration.ofSeconds(1))
        val waiting = log.toList()
        main.idleFor(Duration.ofSeconds(2))
        val expired = log.toList()
        val second = open()
        second.toggle()
        permission(true)
        late()
        assertEquals(listOf("pause", "record", "stop"), waiting)
        assertEquals(listOf("pause", "record", "stop", "resume"), expired)
        assertEquals(listOf("pause", "record"), log.takeLast(2))
        val third = open()
        third.toggle()
        permission(true)
        assertEquals("the second recorder is still stopping", "stop", log.last())
        stopped()
        assertEquals(2, log.count { it == "resume" })
        page.dismiss(third)
    }

    @Test fun aThrowingHostReleaseDoesNotWedgeTheNextPage() {
        val broken = object : dev.glassworks.engine.PageHost by host {
            override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
                ready(true)
                return { error("host is gone") }
            }
        }
        val page = CameraTalkPage(broken)
        val first = page.open(FakeHaServer.BASE) { _, _ -> }.apply { attach(mic) }
        first.toggle()
        permission(true)
        page.dismiss(first)
        assertThrows(IllegalStateException::class.java) { stopped() }
        val next = CameraTalkPage(host).open(FakeHaServer.BASE) { _, _ -> }.apply { attach(mic) }
        next.toggle()
        permission(true)
        assertEquals(listOf("pause", "record"), log.takeLast(2))
        next.close()
        stopped()
    }

    /**
     * `held` is one flag for every page, freed only by its grant's release: a test that ends with a page's microphone
     * taken and never dismissed would leave the next test's pages unable to talk (#2984). resetForTests() forgets it.
     */
    @After
    fun forgetGrants() {
        CameraTalkPage.resetForTests()
    }

    @Test fun aGrantATestNeverReleasedIsForgottenForTheNextTest() {
        val abandoned = CameraTalkPage(host).open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        abandoned.toggle()
        permission(true)
        assertEquals("the abandoned page records", listOf("pause", "record"), log)
        CameraTalkPage.resetForTests()
        log.clear()
        val next = CameraTalkPage(host).open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        next.toggle()
        permission(true)
        assertEquals("the next page takes the microphone for its own recorder", listOf("pause", "record"), log)
    }

    @Test fun aReplacementWithoutAssistCannotRecordBeforeTheOldRecorderStops() {
        val page = CameraTalkPage(host)
        fun open() = page.open(FakeHaServer.BASE) { s, _ -> state = s }.apply { attach(mic) }
        open().toggle()
        permission(true)
        reply(State.ON)
        val next = open()
        next.toggle()
        permission(true)
        assertEquals(listOf("pause", "record", "stop"), log)
        stopped()
        assertEquals("resume", log.last())
        next.toggle()
        permission(true)
        assertEquals(listOf("pause", "record"), log.takeLast(2))
        page.dismiss(next)
        stopped()
    }

    @Test fun sleepDuringInlineAcquireReturnsTheHandleAndDoesNotStartOnWake() {
        lateinit var page: CameraTalkPage
        val inlineHost = object : dev.glassworks.engine.PageHost by host {
            override fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit {
                ready(true)
                page.setScreenOn(false)
                return { log += "release" }
            }
        }
        page = CameraTalkPage(inlineHost)
        val dialog = page.open(FakeHaServer.BASE) { s, _ -> state = s }
        dialog.attach(mic)
        dialog.toggle()
        permission(true)
        page.setScreenOn(true)
        assertEquals(listOf("release"), log)
        assertEquals(State.OFF, state)
    }

    @Test fun anAndroidPermissionPromptMayPauseTheActivityUntilAfterItsResult() {
        val page = CameraTalkPage(host)
        val dialog = page.open(FakeHaServer.BASE) { s, _ -> state = s }
        dialog.attach(mic)
        dialog.toggle()
        page.setResumed(false)
        permission(true)
        assertTrue(log.isEmpty())
        page.setResumed(true)
        assertEquals(listOf("pause", "record"), log)
        page.setResumed(false)
        stopped()
        page.setResumed(true)
        assertEquals(listOf("pause", "record", "stop", "resume"), log)
    }

    @Test fun losingThePageDuringPermissionOrOpeningAnUntrustedPageCannotStartAudio() {
        val page = CameraTalkPage(host)
        val dialog = page.open(FakeHaServer.BASE) { s, _ -> state = s }
        dialog.attach(mic)
        dialog.toggle()
        page.setResumed(false)
        permission(true)
        page.setActive(false)
        page.setActive(true)
        page.setResumed(true)
        assertTrue(log.isEmpty())
        val other = page.open("https://untrusted.invalid") { s, _ -> state = s }
        other.attach(mic)
        other.toggle()
        assertEquals(State.FAILED, state)
        assertTrue(log.isEmpty())
    }
}
