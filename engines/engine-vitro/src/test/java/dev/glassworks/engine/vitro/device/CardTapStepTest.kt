/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A case's `card_tap` lands where `tools/vitro-parity/lib/cardtap.mjs` puts it (test/cardtap.test.mjs), on both sides. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardTapStepTest {
    private fun tap(json: String) = CardTapStep.of(JSONObject(json))
    private val slot = JSONObject("""{"x": 10, "y": 20, "w": 400, "h": 200}""")

    @Test
    fun itLandsAtAShareOfTheHeightOrSoManyWidthsOverTheBottom() {
        fun at(json: String) = tap(json).point(10f, 20f, 400f, 200f).let { it.x to it.y }
        assertEquals(110f to 120f, at("""{"x": 0.25, "y": 0.5}"""))
        assertEquals(110f to 180f, at("""{"x": 0.25, "up": 0.1}"""))
        assertEquals("the top edge isn't the bottom's", 110f to 20f, at("""{"x": 0.25, "y": 0}"""))
    }

    @Test
    fun aPagesSlotIsInCssPxInItsViewAndVitrosInPxOnTheScreen() {
        val tap = tap("""{"x": 0.25, "up": 0.1}""")
        val page = JSONObject("""{"viewX": 5, "viewY": 7, "dpr": 1.5}""")
        assertEquals(170f to 277f, tap.onScreen(page, slot).let { it.x to it.y })
        assertEquals(110f to 180f, tap.onScreen(JSONObject(), slot).let { it.x to it.y })
    }

    @Test
    fun aTapIsAFingerDownAndUpThere() {
        val sent = ArrayList<List<Any>>()
        CardTapStep.send(tap("""{"x": 0, "y": 0}""").point(3f, 4f, 10f, 10f)) { sent += listOf(it.actionMasked, it.x, it.y, it.source) }
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).map { listOf(it, 3f, 4f, InputDevice.SOURCE_TOUCHSCREEN) }, sent)
    }
}
