/* SPDX-License-Identifier: MIT
 *
 * Ported from android-ip-camera: aguilaair/android-ip-camera, branch onvif-rtsp-motion, commit
 * 7b5e6f28; a fork of DigitallyRefined/android-ip-camera. Copyright (c) 2025 DigitallyRefined and
 * contributors. The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: package; tests for frames smaller than the grid, sizes that don't divide by it, and
 * realistic lighting changes (AE with clipping, turning lights off, dimmer ramps, localized lamps). */

package dev.glassworks.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.PI
import kotlin.math.sin

class MotionDetectorCoreTest {
    private val w = MotionDetectorCore.GRID_W
    private val h = MotionDetectorCore.GRID_H

    private fun flat(v: Double) = DoubleArray(w * h) { v }
    private fun withBlob(base: Double, x0: Int, y0: Int, size: Int, v: Double) = flat(base).also { g ->
        for (y in y0 until y0 + size) for (x in x0 until x0 + size) g[y * w + x] = v
    }

    @Test fun staticSceneNeverTriggers() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        repeat(50) { d.processGrid(flat(100.0), it * 200L) }
        assertTrue(events.isEmpty())
    }

    @Test fun movingBlobTriggersThenClearsAfterHold() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(holdMs = 1_000, onMotion = { events += it })
        d.processGrid(flat(100.0), 0)
        // A person-sized blob moving across the frame for a few frames.
        for (i in 1..5) d.processGrid(withBlob(100.0, i * 4, 8, 6, 200.0), i * 200L)
        assertEquals(listOf(true), events)
        assertTrue(d.active)
        for (i in 6..20) d.processGrid(flat(100.0), i * 200L)
        assertEquals(listOf(true, false), events)
        assertFalse(d.active)
    }

    @Test fun globalBrightnessShiftIsIgnored() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(100.0), 0)
        for (i in 1..10) d.processGrid(flat(100.0 + i * 8), i * 200L)   // auto-exposure ramp
        assertTrue(events.isEmpty())
    }

    @Test fun lightSwitchReseedsInsteadOfTriggering() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(40.0), 0)
        // Lamp on: most of the frame brightens unevenly (left much more than right).
        val lit = DoubleArray(w * h) { i -> if (i % w < w * 3 / 4) 200.0 else 60.0 }
        for (i in 1..5) d.processGrid(lit, i * 200L)
        assertTrue(events.isEmpty())
    }

    @Test fun offFrameTvScenesAreIgnored() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(40.0), 0)
        // TV light flickering across the room: big, uneven brightness jumps frame to frame.
        val levels = listOf(40.0, 15.0, 15.0, 95.0, 90.0, 25.0, 40.0, 110.0, 30.0, 40.0)
        levels.forEachIndexed { i, v ->
            val g = DoubleArray(w * h) { c -> v * (0.6 + 0.8 * (c % w) / w) }   // falls off across the room
            d.processGrid(g, (i + 1) * 200L)
        }
        assertTrue(events.isEmpty())
    }

    @Test fun motionStillDetectedAfterLightingChange() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(40.0), 0)
        d.processGrid(flat(90.0), 200)                       // lamp on
        for (i in 2..8) d.processGrid(flat(90.0), i * 200L)  // settle past the hold-off
        for (i in 9..12) d.processGrid(withBlob(90.0, i * 3, 8, 6, 200.0), i * 200L)
        assertEquals(listOf(true), events)
    }

    @Test fun singleNoisyFrameIsNotMotion() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(100.0), 0)
        d.processGrid(withBlob(100.0, 10, 10, 6, 220.0), 200)
        d.processGrid(flat(100.0), 400)
        assertTrue(events.isEmpty())
    }

    /** A [w]x[h] luma frame, row stride [w], [px] at each pixel. */
    private fun run(d: MotionDetectorCore, w: Int, h: Int, t: Long, px: (Int, Int) -> Int) {
        val f = ByteArray(w * h) { i -> px(i % w, i / w).toByte() }
        d.process({ i -> f[i].toInt() and 0xff }, w, h, w, 1, t)
    }

    @Test fun framesTooSmallForTheGridEndMotion() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(100.0), 0)
        for (i in 1..3) d.processGrid(withBlob(100.0, i * 4, 8, 6, 200.0), i * 200L)
        assertTrue(d.active)
        run(d, 40, 20, 1_000) { _, _ -> 100 }
        assertFalse("a 40x20 frame can't be judged: motion ends rather than staying on", d.active)
        assertEquals(listOf(true, false), events)
    }

    @Test fun theEdgesOfASizeThatDoesntDivideAreSampled() {
        // 95x53: integer cells of 1x1 would only cover the top-left 48x27 pixels.
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        run(d, 95, 53, 0) { _, _ -> 100 }
        for (i in 1..3) run(d, 95, 53, i * 200L) { x, y -> if (x >= 70 && y >= 36) 220 else 100 }
        assertEquals("motion in the bottom-right corner is seen", listOf(true), events)
    }

    @Test fun aSizeThatDividesIsSampledExactlyAsUpstreamDid() {
        // Upstream's sampling, written out: cells of width/48 by height/27, four points each way.
        fun upstreamGrid(f: ByteArray, width: Int, height: Int): DoubleArray {
            val cw = width / w; val ch = height / h
            return DoubleArray(w * h) { c ->
                val gx = c % w; val gy = c / w
                var sum = 0
                for (sy in 0 until 4) for (sx in 0 until 4) {
                    val y = gy * ch + (sy * ch) / 4 + ch / 8; val x = gx * cw + (sx * cw) / 4 + cw / 8
                    sum += f[y * width + x].toInt() and 0xff
                }
                sum / 16.0
            }
        }
        val rnd = java.util.Random(117)
        val ours = MotionDetectorCore(onMotion = {})
        val theirs = MotionDetectorCore(onMotion = {})
        for (size in listOf(48 to 27, 480 to 270, 1920 to 1080)) {
            val (fw, fh) = size
            repeat(6) { t ->
                val f = ByteArray(fw * fh) { (60 + rnd.nextInt(40) + if (t % 2 == 1 && it % fw < fw / 5) 120 else 0).toByte() }
                ours.process({ i -> f[i].toInt() and 0xff }, fw, fh, fw, 1, t * 200L)
                theirs.processGrid(upstreamGrid(f, fw, fh), t * 200L)
                assertEquals("${fw}x$fh frame $t", theirs.lastChangedFraction, ours.lastChangedFraction, 0.0)
                assertEquals(theirs.active, ours.active)
            }
        }
    }

    @Test fun aResetDropsTheLightingPause() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        d.processGrid(flat(40.0), 0)
        d.processGrid(flat(120.0), 200) // a lamp: re-seed and a 5-frame pause
        d.reset()                       // the camera is lost and comes back
        d.processGrid(flat(120.0), 400) // seeds
        for (i in 3..4) d.processGrid(withBlob(120.0, i * 4, 8, 6, 220.0), i * 200L)
        assertEquals("someone in the first frames after a restart is seen", listOf(true), events)
    }

    /** A textured room with a bright window, dark doorway, furniture and wall art. */
    private fun texturedRoom(base: Double = 80.0): DoubleArray {
        val rnd = java.util.Random(42)
        return DoubleArray(w * h) { i ->
            val x = i % w; val y = i / w
            var v = when {
                x >= 34 && y <= 14 -> minOf(230.0, base * 2.2) // bright window
                x <= 10 && y >= 5 -> base * 0.4                 // dark doorway
                x in 12..32 && y >= 17 -> base * 0.55           // furniture
                x in 18..26 && y in 5..12 -> if ((x + y) % 2 == 0) base * 1.45 else base * 0.75
                else -> base
            }
            v += (x - w / 2.0) * 0.3 + (h / 2.0 - y) * 0.4 + (rnd.nextDouble() * 12.0 - 6.0)
            v.coerceIn(0.0, 255.0)
        }
    }

    private fun DoubleArray.scale(f: (x: Int, y: Int, v: Double) -> Double) = DoubleArray(size) { i ->
        f(i % w, i / w, this[i]).coerceIn(0.0, 255.0)
    }

    @Test fun autoExposureStepsOnHighContrastRoomWithClippingAreIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(110.0)
            // +25% exposure step pushes the bright window (~230) past 255 so clipping actually occurs.
            val unclippedBright = DoubleArray(room.size) { i -> room[i] * 1.25 }
            val brighter = DoubleArray(room.size) { i -> unclippedBright[i].coerceIn(0.0, 255.0) }
            assertTrue("brighter frame must clip highlights at 255", brighter.count { it >= 255.0 } > 50)
            // -25% exposure step back down from the clipped highlight (true unclipped radiance drops from
            // ~287 to ~215, higher than 255 * 0.75 = 191, exercising the saturation-aware residual).
            val darker = DoubleArray(room.size) { i -> (unclippedBright[i] * 0.75).coerceIn(0.0, 255.0) }
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(4) { d.processGrid(room, t); t += 200 }
            repeat(10) { d.processGrid(brighter, t); t += 200 }
            repeat(10) { d.processGrid(darker, t); t += 200 }
            assertTrue("AE step with clipped highlights should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun switchingASecondaryLampOnAndOffInALitRoomIsIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(120.0)
            val lampOn = room.scale { x, _, v -> v * if (x < w / 2) 1.45 else 1.08 }
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(4) { d.processGrid(room, t); t += 200 }
            repeat(10) { d.processGrid(lampOn, t); t += 200 }
            repeat(10) { d.processGrid(room, t); t += 200 }
            assertTrue("secondary lamp toggle should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun lampSwitchFollowedBySlowCameraExposureSettlingIsIgnored() {
        for (s in listOf(5, 8, 10)) {
            val dark = texturedRoom(40.0)
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(3) { d.processGrid(dark, t); t += 200 }
            // Lamp turns on: frame 1 is overexposed, then camera AE settles smoothly over 8 frames
            // (longer than the 5-frame hold) to a lower final exposure.
            var last = dark
            for (k in 1..8) {
                val gain = 1.8 + 1.7 * exp(-k * 0.35)
                last = dark.scale { x, _, v -> v * gain * if (x < w / 2) 1.2 else 0.9 }
                d.processGrid(last, t); t += 200
            }
            repeat(10) { d.processGrid(last, t); t += 200 }
            assertTrue("slow AE settle after lamp on should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun smartBulbDimmerFadingOnAndOffIsIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(80.0)
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(3) { d.processGrid(room, t); t += 200 }
            // 3-second (15-frame) uneven smart bulb fade up, then fade down.
            var last = room
            for (k in 1..15) {
                val frac = k / 15.0
                last = room.scale { x, _, v -> v * (1.0 + frac * (0.9 * (1.0 - x.toDouble() / w) + 0.15)) }
                d.processGrid(last, t); t += 200
            }
            repeat(8) { d.processGrid(last, t); t += 200 }
            for (k in 1..15) {
                val frac = 1.0 - k / 15.0
                last = room.scale { x, _, v -> v * (1.0 + frac * (0.9 * (1.0 - x.toDouble() / w) + 0.15)) }
                d.processGrid(last, t); t += 200
            }
            repeat(8) { d.processGrid(last, t); t += 200 }
            assertTrue("smart bulb dimmer ramp should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun passingCloudOverWindowIsIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(80.0)
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(3) { d.processGrid(room, t); t += 200 }
            for (k in 1..20) {
                val wave = sin(PI * k / 20.0)
                val frame = room.scale { x, _, v -> v * (1.0 + wave * (0.65 * x.toDouble() / w + 0.08)) }
                d.processGrid(frame, t); t += 200
            }
            repeat(8) { d.processGrid(room, t); t += 200 }
            assertTrue("passing cloud should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun localizedLampWithImmediateAutoExposureDarkeningOtherSideIsIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(120.0)
            val lampAe = room.scale { x, _, v ->
                val cone = maxOf(0.0, 1.0 - x / 20.0).let { it * it }
                v * (0.88 + 0.95 * cone)
            }
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(4) { d.processGrid(room, t); t += 200 }
            repeat(10) { d.processGrid(lampAe, t); t += 200 }
            assertTrue("lamp on left + AE darkening right should not trigger at s=$s", events.isEmpty())
        }
    }

    @Test fun localizedHallwayLightAndSlowLightConeAreIgnored() {
        for (s in listOf(5, 8, 10)) {
            val room = texturedRoom(80.0)
            val events = mutableListOf<Boolean>()
            val d = MotionDetectorCore(sensitivity = { s }, onMotion = { events += it })
            var t = 0L
            repeat(3) { d.processGrid(room, t); t += 200 }
            // Hallway light ramping smoothly over 20 frames on only the left quarter of a textured room.
            for (k in 1..20) {
                val amp = 0.85 * k / 20.0
                val hall = room.scale { x, _, v ->
                    if (x < 18) v * (1.0 + amp * Math.pow(cos(PI * 0.5 * x / 18.0), 1.5)) else v
                }
                d.processGrid(hall, t); t += 200
            }
            assertTrue("slow localized hallway light should not trigger at s=$s", events.isEmpty())

            // Smooth light cone on a flat wall.
            val flatEvents = mutableListOf<Boolean>()
            val dFlat = MotionDetectorCore(sensitivity = { s }, onMotion = { flatEvents += it })
            var tf = 0L
            repeat(3) { dFlat.processGrid(flat(80.0), tf); tf += 200 }
            val cone = DoubleArray(w * h) { i ->
                val dx = (i % w - 8) / 10.0; val dy = (i / w - 13) / 10.0
                (80.0 + 55.0 * exp(-(dx * dx + dy * dy) * 1.5)).coerceIn(0.0, 255.0)
            }
            repeat(10) { dFlat.processGrid(cone, tf); tf += 200 }
            assertTrue("smooth light cone on flat wall should not trigger at s=$s", flatEvents.isEmpty())
        }
    }

    @Test fun sharpSunbeamPreservingBackgroundTextureIsIgnored() {
        val room = texturedRoom(80.0)
        val sunbeam = room.scale { x, y, v -> if (x in 10..24 && y in 4..18) v * 1.7 else v }
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        var t = 0L
        repeat(4) { d.processGrid(room, t); t += 200 }
        repeat(10) { d.processGrid(sunbeam, t); t += 200 }
        assertTrue("sunbeam preserving textured room structure should not trigger", events.isEmpty())
    }

    @Test fun closeUpPersonAndPersonWithAutoExposureStillTrigger() {
        // Close-up person covering ~30% of a dim room (previously rejected by mean-shift check).
        val dim = texturedRoom(40.0)
        val events1 = mutableListOf<Boolean>()
        val d1 = MotionDetectorCore(onMotion = { events1 += it })
        var t = 0L
        repeat(3) { d1.processGrid(dim, t); t += 200 }
        for (k in 0 until 6) {
            val f = dim.copyOf()
            val x0 = 10 + k * 2
            for (y in 3 until 25) for (x in x0 until minOf(w, x0 + 16)) f[y * w + x] = if (y > 8) 140.0 else 60.0
            d1.processGrid(f, t); t += 200
        }
        assertEquals("close-up person in dim room should trigger", listOf(true), events1)

        // Bright-shirted person triggering mild -8% camera AE on the rest of the room.
        val room = texturedRoom(80.0)
        val events2 = mutableListOf<Boolean>()
        val d2 = MotionDetectorCore(onMotion = { events2 += it })
        t = 0L
        repeat(3) { d2.processGrid(room, t); t += 200 }
        for (k in 0 until 6) {
            val f = room.scale { _, _, v -> v * 0.92 }
            val x0 = 8 + k * 4
            for (y in 5 until 23) for (x in x0 until minOf(w, x0 + 10)) f[y * w + x] = if (y > 9) 210.0 else 55.0
            d2.processGrid(f, t); t += 200
        }
        assertEquals("person triggering mild AE should still trigger", listOf(true), events2)
    }

    @Test fun lowContrastPersonStillTriggersAtDefaultSensitivity() {
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        var t = 0L
        repeat(3) { d.processGrid(flat(80.0), t); t += 200 }
        for (k in 0 until 6) {
            val f = flat(80.0)
            val x0 = 6 + k * 4
            for (y in 5 until 23) for (x in x0 until minOf(w, x0 + 8)) f[y * w + x] = 106.0
            d.processGrid(f, t); t += 200
        }
        assertEquals("low-contrast (+26) person should still trigger", listOf(true), events)
    }

    @Test fun personWalkingInAfterLampAndSlowExposureSettleIsDetected() {
        val dark = texturedRoom(40.0)
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        var t = 0L
        repeat(3) { d.processGrid(dark, t); t += 200 }
        var settled = dark
        for (k in 1..6) {
            val gain = 1.8 + 1.5 * exp(-k * 0.5)
            settled = dark.scale { _, _, v -> v * gain }
            d.processGrid(settled, t); t += 200
        }
        repeat(5) { d.processGrid(settled, t); t += 200 }
        assertTrue("lighting transition itself must not trigger", events.isEmpty())
        for (k in 0 until 6) {
            val f = settled.copyOf()
            val x0 = 6 + k * 4
            for (y in 5 until 23) for (x in x0 until minOf(w, x0 + 8)) {
                f[y * w + x] = (if (y < 9) 45.0 else if (y < 17) 165.0 else 60.0)
            }
            d.processGrid(f, t); t += 200
        }
        assertEquals("person walking up after AE settles should trigger", listOf(true), events)
    }

    @Test fun closePersonEnteringFromFrameEdgeIsStillDetected() {
        // Close person covering the leftmost 11 columns and all 27 rows (297 cells, only 27 on the outline):
        // the large flat interior must not hide the sharp boundary and re-seed bg.
        val edgePerson = DoubleArray(w * h) { i -> if (i % w < 11) 160.0 else 80.0 }
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        var t = 0L
        repeat(3) { d.processGrid(flat(80.0), t); t += 200 }
        repeat(4) { d.processGrid(edgePerson, t); t += 200 }
        assertEquals("close person entering from left edge should trigger", listOf(true), events)

        // Same edge entry with a 2-cell soft boundary.
        val softEdgePerson = DoubleArray(w * h) { i ->
            val k = ((12.0 - (i % w)) / 2.0).coerceIn(0.0, 1.0)
            80.0 + 80.0 * k
        }
        val softEvents = mutableListOf<Boolean>()
        val dSoft = MotionDetectorCore(onMotion = { softEvents += it })
        t = 0L
        repeat(3) { dSoft.processGrid(flat(80.0), t); t += 200 }
        repeat(4) { dSoft.processGrid(softEdgePerson, t); t += 200 }
        assertEquals("soft-edged close person entering from edge should trigger", listOf(true), softEvents)
    }

    @Test fun personArrivingDuringLightingPauseAndStoppingIsDetected() {
        // Seed a flat room at 40, switch to 90 (starts lighting pause), then introduce a stationary
        // 6x6 person-sized patch at 180 on the very next frame and hold it past the pause.
        val events = mutableListOf<Boolean>()
        val d = MotionDetectorCore(onMotion = { events += it })
        var t = 0L
        d.processGrid(flat(40.0), t); t += 200
        d.processGrid(flat(90.0), t); t += 200
        val arrived = withBlob(90.0, 10, 10, 6, 180.0)
        repeat(10) { d.processGrid(arrived, t); t += 200 }
        assertEquals("person arriving during lighting pause and stopping should trigger once pause ends", listOf(true), events)

        // Also when arriving while camera AE is actively settling down after a lamp switches on.
        val dark = texturedRoom(40.0)
        val aeEvents = mutableListOf<Boolean>()
        val dAe = MotionDetectorCore(onMotion = { aeEvents += it })
        t = 0L
        dAe.processGrid(dark, t); t += 200
        dAe.processGrid(dark.scale { _, _, v -> v * 2.4 }, t); t += 200
        var last = dark
        for (k in 1..4) {
            val gain = 2.4 - 0.15 * k
            last = dark.scale { _, _, v -> v * gain }.also { f ->
                for (y in 10 until 18) for (x in 16 until 24) f[y * w + x] = 220.0
            }
            dAe.processGrid(last, t); t += 200
        }
        repeat(8) { dAe.processGrid(last, t); t += 200 }
        assertEquals("person arriving during AE settling and stopping should trigger once settled", listOf(true), aeEvents)
    }
}
