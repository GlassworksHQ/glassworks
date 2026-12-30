/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which texts the report leaves unweighed because a shape hides them on both sides. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CoveredTextTest {
    private val web = intArrayOf(10, 20, 300, 200)
    private val vitro = intArrayOf(12, 20, 300, 200)

    private fun run(slot: IntArray, covered: Boolean, text: String = "12", dx: Int = 0, dy: Int = 0) =
        ParityGates.Run(text, text, 1, intArrayOf(slot[0] + 100 + dx, slot[1] + 50 + dy, 21, 22), 12.0, 400, covered = covered)

    private fun hidden(w: ParityGates.Run, v: ParityGates.Run?, vararg problems: String) =
        CoveredText.hidden(ParityGates.TextPair(w, v, problems.toList()), web, vitro)

    @Test fun onlyATextHiddenOnBothSidesIsLeftOut() {
        assertTrue(hidden(run(web, true), run(vitro, true)))
        assertFalse("on the web alone", hidden(run(web, true), run(vitro, false)))
        assertFalse("in Vitro alone", hidden(run(web, false), run(vitro, true)))
        assertFalse(hidden(run(web, false), run(vitro, false)))
    }

    @Test fun itStillHasToBeThereWithTheSameWordsAtTheSamePlace() {
        assertFalse("missing", hidden(run(web, true), null))
        assertFalse("other words", hidden(run(web, true), run(vitro, true, "13")))
        assertFalse("a text problem", hidden(run(web, true), run(vitro, true), "missing: “12”"))
        assertTrue("two pixels", hidden(run(web, true), run(vitro, true, dx = 2, dy = -2)))
        assertFalse("three", hidden(run(web, true), run(vitro, true, dx = 3)))
        assertFalse("three down", hidden(run(web, true), run(vitro, true, dy = 3)))
    }

    @Test fun theDumpsMarkReachesTheRun() {
        val text = JSONObject().put("slot", 0).put("text", "12").put("visible", "12").put("box", JSONObject().put("x", 1).put("y", 2).put("w", 3).put("h", 4))
        for (covered in listOf(true, false)) {
            val dump = JSONObject().put("px", true).put("texts", JSONArray().put(JSONObject(text.toString()).apply { if (covered) put("covered", true) }))
            assertEquals(covered, DeviceTextRuns.read(dump, 0, emptyList()) { intArrayOf(it.getInt("x"), it.getInt("y"), it.getInt("w"), it.getInt("h")) }.single().covered)
        }
    }
}
