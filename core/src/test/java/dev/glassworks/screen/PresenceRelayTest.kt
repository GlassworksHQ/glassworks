/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PresenceRelayTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    private class Sensor(val present: Boolean, override val seesRoom: Boolean = true) : PresenceSource {
        var listener: ((Boolean, Float) -> Unit)? = null
        var range: Float? = null
        override fun start(context: Context, onReading: (Boolean, Float) -> Unit) { listener = onReading }
        override fun stop(context: Context) { listener = null }
        override fun setRange(context: Context, metres: Float): String? { range = metres; return "why" }
        override fun available(context: Context) = present
    }

    @Test fun theFramesSensorPassesThroughUnchanged() {
        val s = Sensor(present = true)
        val r = PresenceRelay(s)
        val got = mutableListOf<Boolean>()
        r.start(ctx) { near, _ -> got += near }
        s.listener!!(true, 1f)
        assertEquals("why", r.setRange(ctx, 1.5f))
        assertEquals(1.5f, s.range)
        r.stop(ctx)
        assertNull(s.listener)
        assertEquals(listOf(true), got)
        assertTrue(r.ownSensor(ctx))
    }

    @Test fun offersReachThePolicyOnlyWhileItListens() {
        val r = PresenceRelay(Sensor(present = false))
        val got = mutableListOf<Pair<Boolean, Float>>()
        r.offer(true, 0.2f) // before start: dropped
        r.start(ctx) { near, raw -> got += near to raw }
        r.offer(true, 0.2f)
        r.stop(ctx)
        r.offer(false, 0f)
        assertEquals(listOf(true to 0.2f), got)
        assertFalse(r.ownSensor(ctx))
    }

    @Test fun aSensorThatSeesOnlyAHandIsNoRoomSensor() {
        // #1922: a phone's proximity sensor is the frame's own, but the camera pane still watches beside it.
        val hand = PresenceRelay(Sensor(present = true, seesRoom = false))
        assertTrue(hand.ownSensor(ctx))
        assertFalse(hand.roomSensor(ctx))
        assertTrue(PresenceRelay(Sensor(present = true)).roomSensor(ctx))
        assertFalse("not on this device", PresenceRelay(Sensor(present = false)).roomSensor(ctx))
        assertFalse(PresenceRelay(null).roomSensor(ctx))
    }

    @Test fun someoneIsNearWhileEitherTheSensorOrThePaneSaysSo() {
        val s = Sensor(present = true, seesRoom = false)
        val r = PresenceRelay(s)
        val got = mutableListOf<Boolean>()
        r.start(ctx) { near, _ -> got += near }
        r.offer(true, 0.4f) // the camera sees someone across the room
        s.listener!!(false, 5f) // the proximity sensor sees no hand: still near
        s.listener!!(true, 0f) // a hand over the sensor
        r.offer(false, 0f) // the camera sees nobody, the hand is still there
        s.listener!!(false, 5f) // the hand goes
        assertEquals(listOf(true, true, true, true, false), got)
        r.stop(ctx)
        r.start(ctx) { near, _ -> got += near }
        s.listener!!(false, 5f)
        assertEquals("a new start forgets the old readings", false, got.last())
    }

    @Test fun theCameraArrivingWhileTheProximitySensorIsStuckOnNearIsAnArrival() {
        // #1922: a Galaxy A41's proximity sensor reads near for as long as the screen is off.
        val s = Sensor(present = true, seesRoom = false)
        val r = PresenceRelay(s)
        var arrivals = 0
        r.onArrival = { arrivals++ }
        val got = mutableListOf<Boolean>()
        r.start(ctx) { near, _ -> got += near }
        s.listener!!(true, 0f) // the screen went off: the sensor reads near
        assertEquals("a change of the combined reading is the policy's own edge", 0, arrivals)
        r.offer(true, 0.2f) // the camera sees someone walk up: still near, but an arrival
        assertEquals(1, arrivals)
        r.offer(true, 0.3f) // still there: no second arrival
        assertEquals(1, arrivals)
        r.offer(false, 0f)
        r.offer(true, 0.2f) // they come back while the sensor still reads near
        assertEquals(2, arrivals)
        s.listener!!(false, 5f)
        s.listener!!(true, 0f) // the sensor goes near again (the screen turning off) while the camera sees someone
        assertEquals("the frame's sensor going near is no arrival: it would wake the screen it just turned off", 2, arrivals)
        assertEquals(listOf(true, true, true, true, true, true, true), got)
        r.stop(ctx)
        r.offer(true, 0.2f)
        assertEquals("nothing while stopped", 2, arrivals)
    }

    @Test fun aFrameWithNoSensorHasNoneOfItsOwn() {
        val r = PresenceRelay(null)
        assertFalse(r.ownSensor(ctx))
        assertNull(r.setRange(ctx, 1f))
    }
}
