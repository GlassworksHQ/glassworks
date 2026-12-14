/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.audio.MasterVolume
import dev.glassworks.audio.MediaStream
import dev.glassworks.audio.VolumeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A shard's view of the master volume (#940): the same level, set and step as the Sound page and Home Assistant's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShardVolumeTest {
    private class Stream(override var max: Int = 15, override var index: Int = 9, override var fixed: Boolean = false) : MediaStream

    private class Store(override var level: Float = -1f, override var muted: Boolean = false) : VolumeStore {
        override var raised = false
        override fun takeOldVolume(): Float? = null
    }

    private val stream = Stream()
    private val store = Store()
    private val master = MasterVolume(stream, store) { _, _ -> }
    private val volume = ShardVolume(master)

    @Test fun itIsTheMasterLevelAndMovesTheMasterStream() {
        assertEquals(9 / 15f, volume.level, 0.001f)
        volume.set(0.4f)
        assertEquals(0.4f, master.level, 0.001f)
        assertEquals("the stream moved with it", 6, stream.index)
        volume.step(up = true)
        assertEquals(7, stream.index)
        volume.step(up = false)
        volume.step(up = false)
        assertEquals(5, stream.index)
        assertEquals(master.level, volume.level, 0.001f)
    }

    @Test fun mutedReadsAsZeroAndTurningItUpUnmutes() {
        master.mute(true)
        assertEquals(0f, volume.level, 0f)
        volume.step(up = false)
        assertTrue("down keeps it muted", master.muted)
        volume.step(up = true)
        assertFalse("up unmutes, as the volume keys do", master.muted)
        assertEquals(master.level, volume.level, 0.001f)

        master.mute(true)
        volume.set(0.7f)
        assertFalse(master.muted)
        assertEquals(0.7f, volume.level, 0.001f)
    }

    @Test fun onAFixedVolumeDeviceItStepsByATenth() {
        val fixed = Stream(fixed = true)
        val v = ShardVolume(MasterVolume(fixed, Store(level = 0.5f)) { _, _ -> })
        v.step(up = true)
        assertEquals(0.6f, v.level, 0.001f)
    }
}
