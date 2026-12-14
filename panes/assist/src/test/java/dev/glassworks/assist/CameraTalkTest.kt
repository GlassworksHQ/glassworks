/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CameraTalkTest {
    private var muted = false
    private val answers = mutableListOf<Boolean>()
    private val pending = mutableListOf<(Boolean) -> Unit>()
    private var resumes = 0
    private val mic = CameraTalk({ muted }, { pending += it }, { resumes++ })

    @Test fun aBlockedVoiceExecutorTimesOutAndCannotGrantLate() {
        mic.acquire { answers += it }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(3, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf(false), answers)
        assertFalse(mic.held)
        pending.single()(true)
        assertEquals(listOf(false), answers)
        assertEquals(1, resumes)
    }

    @Test fun stoppingRevokesAGrantedOwnerAndItsReleaseBecomesInert() {
        val release = mic.acquire { answers += it }
        pending.single()(true)
        mic.beginStop { it() }
        assertFalse(mic.held)
        release()
        assertEquals(0, resumes)
    }

    @Test fun talkWaitsForTheRecorderAndReleasesExactlyOnce() {
        val release = mic.acquire { answers += it }
        assertTrue(mic.held)
        assertTrue(answers.isEmpty())
        pending.single()(true)
        assertEquals(listOf(true), answers)
        assertEquals(0, resumes)
        release()
        release()
        assertFalse(mic.held)
        assertEquals(1, resumes)
    }

    @Test fun lateReleaseAndLateAnswerCannotAffectANewerRequest() {
        val stop = mic.acquire { answers += it }
        stop()
        val latest = mic.acquire { answers += it }
        pending.first()(true)
        stop()
        assertTrue(answers.isEmpty())
        assertTrue(mic.held)
        pending.last()(true)
        assertEquals(listOf(true), answers)
        latest()
        assertEquals(2, resumes)
    }

    @Test fun muteDuringHandoverNeverGrantsOrRestartsTheRecorder() {
        val release = mic.acquire { answers += it }
        muted = true
        pending.single()(true)
        release()
        assertEquals(listOf(false), answers)
        assertFalse(mic.held)
        assertEquals(0, resumes)
        mic.acquire { answers += it }
        assertEquals(listOf(false, false), answers)
        assertEquals(1, pending.size)
    }

    @Test fun aSecondRequestCannotStealTheFirstOrReleaseIt() {
        val first = mic.acquire { answers += it }
        val second = mic.acquire { answers += it }
        second()
        assertEquals(listOf(false), answers)
        assertTrue(mic.held)
        pending.single()(true)
        first()
        assertEquals(listOf(false, true), answers)
        assertEquals(1, resumes)
    }

    @Test fun aFailedStopReturnsTheMicrophoneToAssist() {
        mic.acquire { answers += it }
        pending.single()(false)
        assertFalse(mic.held)
        assertEquals(listOf(false), answers)
        assertEquals(1, resumes)
    }

    @Test fun stoppingAnOldPaneCannotCancelTheNextRequest() {
        val stop = mic.acquire { answers += it }
        lateinit var cancel: () -> Unit
        mic.beginStop { cancel = it }
        mic.endStop()
        stop()
        mic.acquire { answers += it }
        cancel()
        assertTrue(answers.isEmpty())
        mic.beginStop { it() }
        pending.last()(true)
        assertEquals(listOf(false), answers)
        assertFalse(mic.held)
    }
}
