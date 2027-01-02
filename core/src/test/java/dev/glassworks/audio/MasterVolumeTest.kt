/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.audio

import android.content.Context
import android.media.AudioManager
import dev.glassworks.KioskPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The master volume: one level on Android's media stream for everything the panel plays, whichever panes are on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MasterVolumeTest {

    private class FakeStream(override var max: Int = 15, var at: Int = 10, override var fixed: Boolean = false) : MediaStream {
        val writes = ArrayList<Int>()
        /** Android refuses to move the stream (Do Not Disturb on some devices). */
        var refuse = false
        override var index: Int
            get() = at
            set(v) { if (!refuse) at = v; writes += v }
    }

    private inner class FakeStore(override var level: Float = -1f, override var muted: Boolean = false, var old: Float? = null) : VolumeStore {
        /** The stream's index each time the mark was cleared. */
        val clearedAt = ArrayList<Int>()
        override var raised = false
            set(v) { if (field && !v) clearedAt += stream.at; field = v }
        override fun takeOldVolume() = old.also { old = null }
    }

    private val timers = ArrayList<Pair<Long, () -> Unit>>()
    private val stream = FakeStream()
    private val store = FakeStore()
    private val volume = MasterVolume(stream, store) { ms, action -> timers += ms to action }

    @Test fun aFirstStartReadsAndroidsVolumeAndChangesNothing() {
        assertEquals(10 / 15f, volume.level, 0.001f)
        assertTrue("nothing written", stream.writes.isEmpty())
    }

    @Test fun aMuteSavedBeforeTheFirstStartHolds() {
        store.muted = true
        assertTrue(volume.muted)
        assertEquals(0, stream.at)
        assertEquals("the level unmuting goes back to", 10 / 15f, volume.level, 0.001f)
    }

    @Test fun soundsAreAudibleFromTenPercent() {
        assertTrue(volume.audible)
        volume.mute(true)
        assertFalse(volume.audible)
        volume.mute(false)
        volume.set(2 / 15f)
        assertTrue(volume.audible)
        volume.set(1 / 15f)
        assertFalse("6.7 %", volume.audible)
        val end = volume.full(1_000)
        assertTrue("a critical alert", volume.audible)
        end()
        assertFalse(volume.audible)
    }

    @Test fun onAFixedVolumeTheLevelSaysWhatIsAudible() {
        stream.fixed = true
        volume.set(0.1f)
        assertTrue("the players scale themselves", volume.audible)
        volume.set(0.02f)
        assertFalse(volume.audible)
        volume.set(0f)
        assertFalse(volume.audible)
        volume.set(0.5f)
        volume.mute(true)
        assertFalse(volume.audible)
    }

    @Test fun settingTheLevelMovesTheStream() {
        volume.set(0.5f)
        assertEquals("7.5 rounds to 8 of 15", 8, stream.at)
        assertEquals("the level stays as set while the stream agrees", 0.5f, volume.level, 0.001f)
        volume.set(2f)
        assertEquals(15, stream.at)
        assertEquals(1f, volume.level, 0f)
    }

    @Test fun theVolumeKeysMoveTheLevelAndEveryoneHearsIt() {
        var heard = 0
        volume.start()
        volume.onChange = { heard++ }
        stream.at = 3
        assertEquals(3 / 15f, volume.level, 0.001f)
        assertEquals(1, heard)
        assertEquals("seen once", 3 / 15f, volume.level, 0.001f)
        assertEquals(1, heard)
    }

    @Test fun muteGoesToZeroAndKeepsTheLevel() {
        volume.set(0.6f)
        volume.mute(true)
        assertEquals(0, stream.at)
        assertTrue(volume.muted)
        assertEquals("the level unmuting goes back to", 0.6f, volume.level, 0.001f)
        volume.set(0.4f)
        assertEquals("muted, a new level waits", 0, stream.at)
        volume.mute(false)
        assertEquals(6, stream.at)
    }

    @Test fun turningItUpFromOutsideUnmutes() {
        volume.mute(true)
        stream.at = 2
        assertFalse(volume.muted)
        assertEquals(2 / 15f, volume.level, 0.001f)
    }

    @Test fun onA15StepStreamAStepIsOneOfItsSteps() {
        volume.step(up = true)
        assertEquals(11, stream.at)
        volume.step(up = false)
        volume.step(up = false)
        assertEquals(9, stream.at)
        stream.at = 0
        volume.step(up = false)
        assertEquals(0, stream.at)
        assertEquals(0f, volume.level, 0f)
    }

    @Test fun onA100StepStreamAStepIsAFifteenthNotOnePercent() {
        stream.max = 100
        stream.at = 50
        volume.step(up = true)
        assertEquals("100 / 15 rounds to 7", 57, stream.at)
        assertEquals(0.57f, volume.level, 0.001f)
        volume.step(up = false)
        volume.step(up = false)
        assertEquals(43, stream.at)
        stream.at = 96
        volume.step(up = true)
        assertEquals("stops at the top", 100, stream.at)
        stream.at = 3
        volume.step(up = false)
        assertEquals("and at the bottom", 0, stream.at)
    }

    @Test fun onAShortStreamAStepIsStillOneStep() {
        stream.max = 7
        stream.at = 3
        volume.step(up = true)
        assertEquals("7 / 15 rounds to 0: at least one", 4, stream.at)
        volume.step(up = false)
        assertEquals(3, stream.at)
    }

    @Test fun whereTheVolumeIsFixedAStepIsAFifteenthOfTheLevel() {
        stream.fixed = true
        volume.set(0.5f)
        volume.step(up = true)
        assertEquals(0.5f + 1f / 15, volume.level, 0.001f)
        volume.set(0.02f)
        volume.step(up = false)
        assertEquals(0f, volume.level, 0f)
    }

    @Test fun aCriticalAlertPlaysAtFullEvenMutedAndTheVolumeComesBack() {
        volume.set(0.2f)
        volume.mute(true)
        val end = volume.full(3_000)
        assertEquals(15, stream.at)
        assertTrue("on disk, for a crash mid-alert", store.raised)
        assertEquals("Home Assistant still sees the panel's own level", 0.2f, volume.level, 0.001f)
        assertTrue(volume.muted)
        end()
        assertEquals(0, stream.at)
        assertFalse(store.raised)
        volume.mute(false)
        assertEquals(3, stream.at)
    }

    @Test fun overlappingAlertsShareOneRaiseAndChangesMeanwhileWait() {
        volume.set(0.2f)
        val a = volume.full(3_000)
        val b = volume.full(3_000)
        volume.set(0.4f)
        assertEquals("held at full", 15, stream.at)
        a()
        a()
        assertEquals("one still plays", 15, stream.at)
        b()
        assertEquals("the level set meanwhile", 6, stream.at)
    }

    @Test fun aSoundThatNeverCallsBackEndsAtItsTimeout() {
        volume.set(0.2f)
        volume.full(2_950)
        assertEquals(2_950L, timers.single().first)
        timers.single().second()
        assertEquals(3, stream.at)
    }

    @Test fun aStartAfterACrashMidAlertPutsTheLevelBack() {
        store.level = 0.2f
        store.raised = true
        stream.at = 15
        volume.start()
        assertEquals(3, stream.at)
        assertFalse(store.raised)
        assertEquals("the mark went once the stream was back: a stop in between retries", listOf(3), store.clearedAt)
    }

    @Test fun theMarkGoesOnlyOnceTheStreamIsBack() {
        volume.set(0.2f)
        volume.full(3_000)()
        assertEquals(listOf(3), store.clearedAt)
    }

    @Test fun aRestoreAndroidRefusesIsTriedAgainAndFullIsNeverTakenForTheLevel() {
        volume.set(0.2f)
        volume.mute(true)
        val end = volume.full(3_000)
        stream.refuse = true
        end()
        assertEquals("still at full", 15, stream.at)
        assertTrue("the mark stays", store.raised)
        assertEquals("the level isn't full", 0.2f, volume.level, 0.001f)
        assertTrue("nor unmuted", volume.muted)
        volume.full(3_000)()
        assertTrue(store.raised)
        stream.refuse = false
        assertTrue(volume.muted)
        assertEquals("the next read put it back", 0, stream.at)
        assertFalse(store.raised)
    }

    @Test fun aStartAfterARefusedRestoreTriesAgain() {
        store.level = 0.2f
        store.raised = true
        stream.at = 15
        stream.refuse = true
        volume.start()
        assertTrue(store.raised)
        stream.refuse = false
        assertEquals(0.2f, volume.level, 0.001f)
        assertEquals(3, stream.at)
        assertFalse(store.raised)
    }

    @Test fun whereTheVolumeIsFixedACriticalAlertPlaysAtFullGainAndThePlayersHear() {
        stream.fixed = true
        volume.set(0.3f)
        volume.mute(true)
        var heard = 0
        volume.onChange = { heard++ }
        val a = volume.full(3_000)
        val b = volume.full(3_000)
        assertEquals("told once, at the start", 1, heard)
        assertEquals(1f, volume.gain, 0f)
        a()
        assertEquals("one still plays", 1f, volume.gain, 0f)
        b()
        assertEquals("and at the end", 2, heard)
        assertEquals("muted again", 0f, volume.gain, 0f)
        assertTrue(stream.writes.isEmpty())
    }

    @Test fun theOldSpeakerVolumeKeepsVoiceAsLoudAsItWas() {
        store.old = 0.5f
        stream.at = 12
        volume.start()
        assertEquals("12 of 15 at half the speaker volume", 6, stream.at)
        assertEquals(0.4f, volume.level, 0.001f)
    }

    @Test fun whereTheVolumeIsFixedThePlayersScaleThemselves() {
        stream.fixed = true
        volume.set(0.3f)
        assertTrue("the stream isn't touched", stream.writes.isEmpty())
        assertEquals(0.3f, volume.gain, 0.001f)
        volume.mute(true)
        assertEquals(0f, volume.gain, 0f)
        volume.full(1_000)()
        assertTrue(stream.writes.isEmpty())
    }

    @Test fun theStreamCarriesTheVolumeSoThePlayersPlayAtFull() {
        volume.set(0.3f)
        assertEquals(1f, volume.gain, 0f)
    }

    @Test fun nonFiniteVolumeIsRefusedAndAStoredNaNHealsOnStart() {
        volume.set(0.4f)
        var changes = 0
        volume.onChange = { changes++ }
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            volume.set(bad)
        }
        assertEquals(0, changes)
        assertEquals(0.4f, volume.level, 0.001f)
        assertEquals(6, stream.at)

        // Simulate a panel whose prefs already hold a stored NaN across restart.
        val stuckStore = FakeStore(level = Float.NaN)
        val stuckStream = FakeStream(max = 15, at = 9)
        val mended = MasterVolume(stuckStream, stuckStore) { _, _ -> }
        mended.start()
        assertTrue(stuckStore.level.isFinite())
        assertEquals(9 / 15f, mended.level, 0.001f)
        mended.set(0.5f)
        assertEquals(8, stuckStream.at)

        // Also heal when the stored NaN coincided with an interrupted critical alert.
        val raisedStore = FakeStore(level = Float.NaN).apply { raised = true }
        val raisedStream = FakeStream(max = 15, at = 15)
        val healedRaised = MasterVolume(raisedStream, raisedStore) { _, _ -> }
        healedRaised.start()
        assertTrue(raisedStore.level.isFinite())
        assertFalse(raisedStore.raised)
    }

    // --- on Android's own AudioManager and the app's settings file

    @Test fun onAndroidItIsTheMediaStream() {
        val ctx = RuntimeEnvironment.getApplication()
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audio).setStreamMaxVolume(15)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 12, 0)
        val prefs = KioskPrefs(ctx)
        RuntimeEnvironment.getApplication().getSharedPreferences("kiosk", Context.MODE_PRIVATE).edit().putFloat("speaker_volume", 0.5f).commit()
        val v = MasterVolume.of(ctx)
        v.start()
        assertEquals("the old speaker volume moved over", 6, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals("and is gone", null, prefs.takeOldSpeakerVolume())
        v.set(1f)
        assertEquals(15, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(1f, prefs.masterLevel, 0f)
        v.mute(true)
        assertEquals(0, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertTrue(prefs.speakerMuted)
    }

    private fun healed(s: FakeStream, muted: Boolean = false, raisedBefore: Boolean = false): MasterVolume {
        val st = FakeStore(level = Float.NaN, muted = muted).apply { raised = raisedBefore }
        return MasterVolume(s, st) { _, _ -> }.also { it.start() }
    }

    @Test fun aBrokenLevelAfterAnInterruptedAlertIsNotFull() {
        val s = FakeStream(max = 15, at = 15)
        val v = healed(s, raisedBefore = true)
        assertTrue("level ${v.level}, stream ${s.at} of 15", v.level < 1f && s.at < 15)
    }

    @Test fun aBrokenLevelWhereTheVolumeIsFixedIsNotFull() {
        val v = healed(FakeStream(max = 15, at = 15, fixed = true))
        assertTrue("gain ${v.gain}", v.gain < 1f)
    }

    @Test fun aBrokenLevelThatWasMutedUnmutesToSomethingAudible() {
        val s = FakeStream(max = 15, at = 0)
        val v = healed(s, muted = true)
        v.mute(false)
        assertTrue("level ${v.level}, stream ${s.at} of 15", v.audible)
    }
}
