/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.camera.CameraZoom
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class CameraZoomTest {
    @Test fun followsThePinnedPlayersFitZoomClampPanRefitAndMinimap() {
        val rows = JSONArray(File("src/test/resources/dev/glassworks/engine/vitro/camera-zoom.json").readText())
        fun JSONArray.value(i: Int) = getDouble(i).toFloat()
        fun check(expected: JSONArray, actual: FloatArray) {
            // The browser uses doubles. Allow sub-thousandth pixel roundoff from Android view transforms.
            actual.forEachIndexed { i, v -> assertEquals(expected.value(i), v, 0.0005f) }
        }
        assertEquals(3, rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val zoom = CameraZoom()
            with(row.getJSONArray("size")) { zoom.fit(value(0), value(1), value(2), value(3)) }
            val steps = row.getJSONArray("steps")
            assertEquals(6, steps.length())
            for (j in 0 until steps.length()) {
                val step = steps.getJSONObject(j)
                with(step.getJSONArray("op")) {
                    when (getString(0)) {
                        "zoom" -> zoom.zoomAt(value(1), value(2), value(3))
                        "pan" -> zoom.pan(value(1), value(2))
                        "refit" -> zoom.fit(value(1), value(2), value(3), value(4))
                        else -> error("unexpected zoom step")
                    }
                }
                check(step.getJSONArray("transform"), floatArrayOf(zoom.scale, zoom.x, zoom.y))
                check(step.getJSONArray("area"), zoom.visiblePart())
            }
        }
    }
}
