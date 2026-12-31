/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.GridPlaces
import dev.glassworks.engine.vitro.model.GridTemplateAreas
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The cells [GridPlaces] puts cards in (#5568), against Chromium's in `layout-grid-cases.json` (tools/vitro-parity/grid-oracle.mjs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GridPlacesTest {
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun JSONArray.ints() = (0 until length()).map { getInt(it) }

    @Test fun everyCardIsInTheCellsChromiumPutsItIn() {
        val cases = JSONObject(
            javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/compat/layout-grid-cases.json")!!.use { it.readBytes().toString(Charsets.UTF_8) },
        )
        for (c in cases.getJSONArray("places").objects()) {
            val placed = GridPlaces.place(GridTemplateAreas.parse(c.optString("areas")), c.optInt("cols"), c.optInt("rows"), c.getJSONArray("cards").objects().map(GridPlaces::of))
            val what = c.getString("what")
            val want = c.getJSONArray("cells").let { a -> (0 until a.length()).map { a.getJSONArray(it).ints() } }
            assertEquals(what, want, placed.cells.map { listOf(it.r0, it.c0, it.r1, it.c1) })
            assertEquals(what, c.getJSONArray("size").ints(), listOf(placed.rows, placed.columns))
        }
    }
}
