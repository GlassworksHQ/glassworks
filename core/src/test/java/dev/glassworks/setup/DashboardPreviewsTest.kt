/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package dev.glassworks.setup

import dev.glassworks.dashboard.DashboardOutline
import dev.glassworks.dashboard.DashboardOutline.Form
import dev.glassworks.dashboard.DashboardOutline.Group
import dev.glassworks.dashboard.DashboardOutline.Item
import dev.glassworks.dashboard.DashboardOutline.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What Kiln gets to draw has each card where the panel's own picture has it (kiln/apps/kiln/test/dashboard.test.tsx reads the same). */
@RunWith(RobolectricTestRunner::class)
class DashboardPreviewsTest {
    private fun groups(form: Form, vararg groups: Group): List<String>? =
        DashboardPreviews(mapOf("Room" to DashboardOutline(groups.toList(), 1, form))).toJson(listOf("Room"))
            ?.getJSONObject("views")?.getJSONObject("0")?.getJSONArray("groups")?.let { g -> List(g.length(), g::getString) }

    private fun tiles(n: Int, columns: Int = DashboardOutline.FULL) = Group(List(n) { Item(Kind.TILE, columns = columns) })

    @Test fun everyWidthHasItsOwnLetter() {
        val wide = listOf(2, 9, 10, 12, 14, 15, 18, 35, 48, DashboardOutline.FULL)
        assertEquals(listOf("2to2to9toatoctoetogtojtoAtoNtof"), groups(Form.SECTIONS, Group(wide.map { Item(Kind.TILE, columns = it) }, span = 2)))
    }

    @Test fun whatIsBesideTheRestStaysThere() {
        assertEquals(listOf("1", "1tof"), groups(Form.SIDEBAR, tiles(0), tiles(1)))
        assertEquals("as many as the picture has room for", listOf("1" + "tof".repeat(24), "1"), groups(Form.SIDEBAR, tiles(24), tiles(3)))
        assertEquals("an empty section has no place", listOf("1tof"), groups(Form.SECTIONS, tiles(0), tiles(1)))
        assertNull(groups(Form.SIDEBAR, tiles(0), tiles(0)))
    }

    /** Kiln has none of its own but the brand's. */
    @Test fun theColorsAreAlwaysSaid() {
        val look = DashboardPreviews(mapOf("Room" to DashboardOutline.STAND_IN)).toJson(listOf("Room"))!!.getJSONObject("look")
        val own = mapOf("page" to "#111111", "card" to "#1c1c1c", "header" to "#101e24", "text" to "#e1e1e1", "headerText" to "#e1e1e1",
            "primary" to "#009ac7", "accent" to "#ff9800", "climate" to "#f59e5b")
        assertEquals(own, look.keys().asSequence().associateWith(look::getString))
    }
}
