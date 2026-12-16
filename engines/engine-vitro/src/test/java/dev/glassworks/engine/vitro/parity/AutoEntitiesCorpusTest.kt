/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import dev.glassworks.engine.vitro.cards.AutoEntitiesFilter
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** #1258: a native config can still hand off as soon as the filter fills its rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutoEntitiesCorpusTest {
    @Test fun nativeRowsAreFilteredAndSortedByName() =
        checkRows("sorted", "switch.study", "switch.desk")

    @Test fun theDefaultInnerCardKeepsRepeatedMatches() =
        checkRows("repeated", "switch.desk", "switch.study", "switch.desk")

    @Test fun uniqueKeepsTheFirstMatch() =
        checkRows("unique", "switch.desk", "switch.study")

    private fun checkRows(suffix: String, vararg expected: String) {
        val root = File("src/test/parity")
        val id = "auto-entities-native-$suffix"
        val file = root.resolve("corpus/$id.json")
        assertTrue("missing device case $id", file.isFile)
        val doc = JSONObject(file.readText())
        val case = ParityCase.parse(id, doc)
        assertEquals(ParityRoute.NATIVE, case.route)
        assertFalse(case.compareRouteOnly)
        assertTrue(doc.optBoolean("device", true))
        val view = LovelaceParser.parseView(0, case.dashboardJson(root).getJSONArray("views").getJSONObject(0))
        assertTrue(view.hasAutoEntities)
        assertEquals(ParityRoute.NATIVE, ParityRoute.of(case, root)?.first)

        val data = doc.getJSONObject("fixture").getJSONObject("states")
        val states = data.keys().asSequence().associateWith { key ->
            val state = data.getJSONObject(key)
            val attrs = state.getJSONObject("attributes")
            EntityState(key, state.getString("state"), attrs.keys().asSequence().associateWith { attrs.get(it) })
        }
        assertNull(WebFallback.matchedRowsReason(view, IslandScripts.ANY, states.values, states::get))
        val matches = AutoEntitiesFilter.evaluate(case.card!!, states.values, states::get)
        assertEquals(expected.toList(), matches.map { it.entityId })
    }
}
