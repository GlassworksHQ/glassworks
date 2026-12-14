/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import dev.glassworks.shard.PanelVolume
import org.junit.Assert.assertEquals
import org.junit.Test

/** The call's volume is the panel's: its level as the call's gain, its steps from the card's − and +. */
class CallVolumeTest {
    private val steps = ArrayList<String>()
    private val panel = object : PanelVolume {
        override var level = 0.5f
        override fun set(level: Float) { this.level = level }
        override fun stepUp() { steps += "up" }
        override fun stepDown() { steps += "down" }
    }
    private val gains = ArrayList<Float>()
    private val shown = ArrayList<Float>()
    private val volume = CallVolume(panel, apply = { gains += it }, shown = { shown += it })

    @Test fun `the level becomes the call's gain, squared, and silence at zero`() {
        volume.start()
        assertEquals(0.25f, gains.last(), 0.0001f)
        assertEquals(1f, CallVolume.gain(1f), 0f)
        assertEquals(0f, CallVolume.gain(0f), 0f)
        assertEquals("out of range clamps", 0f, CallVolume.gain(-0.3f), 0f)
    }

    @Test fun `it follows the panel's volume mid-call, and the card hears each change`() {
        volume.start()
        volume.changed(0.8f)
        volume.changed(0f) // the panel muted
        assertEquals(listOf(0.25f, 0.64f, 0f), gains.map { Math.round(it * 100) / 100f })
        assertEquals(listOf(0.8f, 0f), shown)
        assertEquals(0, volume.percent)
        volume.changed(0.61f)
        assertEquals(61, volume.percent)
    }

    @Test fun `the card's minus and plus step the panel's volume itself`() {
        volume.step(up = true)
        volume.step(up = false)
        assertEquals(listOf("up", "down"), steps)
    }
}
