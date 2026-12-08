/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A picture-entity card with a fixed number of grid rows in a sections view (HA's Home overview's favorite camera) sends
 * the view to HA's frontend, whole (#1685): Vitro draws it at its image's height, HA in those rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PictureEntityFixedRowsTest {
    private fun camera(grid: JSONObject?) = JSONObject().put("type", "picture-entity").put("entity", "camera.door")
        .put("show_name", false).put("show_state", false).also { c -> grid?.let { c.put("grid_options", it) } }

    private fun sections(card: JSONObject) = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
        JSONObject().put("type", "sections").put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray().put(card))))))).views.single()

    private fun masonry(card: JSONObject) = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
        JSONObject().put("cards", JSONArray().put(card))))).views.single()

    @Test fun fixedRowsInASectionsViewAreHAsFrontends() {
        assertEquals(
            "a picture-entity card with a fixed number of grid rows (Vitro draws it at its image's height: #1685)",
            WebFallback.viewReason(sections(camera(JSONObject().put("rows", 2).put("columns", 6)))),
        )
        assertEquals("three rows too", WebFallback.viewReason(sections(camera(JSONObject().put("rows", 2)))),
            WebFallback.viewReason(sections(camera(JSONObject().put("rows", 3)))))
    }

    @Test fun legacyGridRowsAreFixedRowsToo() {
        // hui-card's migrateLayoutToGridOptions: `layout_options.grid_rows` is `grid_options.rows`.
        val legacy = camera(null).put("layout_options", JSONObject().put("grid_rows", 2).put("grid_columns", 2))
        assertEquals(WebFallback.viewReason(sections(camera(JSONObject().put("rows", 2)))), WebFallback.viewReason(sections(legacy)))
        assertNull("legacy auto rows", WebFallback.viewReason(sections(camera(null).put("layout_options", JSONObject().put("grid_rows", "auto")))))
        // grid_options wins when there is one: its columns alone, no rows, so the legacy rows don't count.
        assertNull("grid_options first", WebFallback.viewReason(sections(camera(JSONObject().put("columns", 6)).put("layout_options", JSONObject().put("grid_rows", 2)))))
        // A null grid_options is none (HA tests it for truth): the legacy rows count.
        val nullGrid = camera(null).put("grid_options", JSONObject.NULL).put("layout_options", JSONObject().put("grid_rows", 2))
        assertEquals("a null grid_options", WebFallback.viewReason(sections(camera(JSONObject().put("rows", 2)))), WebFallback.viewReason(sections(nullGrid)))
    }

    @Test fun theViewHeadersPictureKeepsItsAspectInHA() {
        // hui-view-header never lays its card out on the grid: fixed rows there change nothing, in HA as in Vitro.
        val view = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("type", "sections")
            .put("header", JSONObject().put("card", camera(JSONObject().put("rows", 2))))
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", JSONArray()
                .put(JSONObject().put("type", "heading").put("heading", "Home")))))))).views.single()
        assertNull(WebFallback.viewReason(view))
    }

    @Test fun withoutFixedRowsOrOutsideASectionPictureEntityStaysVitros() {
        assertNull("no grid options", WebFallback.viewReason(sections(camera(null))))
        assertNull("auto rows", WebFallback.viewReason(sections(camera(JSONObject().put("rows", "auto").put("columns", 6)))))
        assertNull("columns alone", WebFallback.viewReason(sections(camera(JSONObject().put("columns", 6)))))
        assertNull("a masonry view (grid options place nothing there)", WebFallback.viewReason(masonry(camera(JSONObject().put("rows", 2)))))
        val stacked = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(camera(JSONObject().put("rows", 2))))
        assertNull("inside a stack (the stack is the section's card)", WebFallback.viewReason(sections(stacked)))
    }
}
