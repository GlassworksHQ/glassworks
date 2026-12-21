/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A More Info case opens its dialog over a card's view, or (#3056) over its own `view_config` when it has no card: an
 * empty view keeps the dashboard out of the 8 CSS px the comparison crops around the dialog. A case with neither has
 * nothing to open the dialog over, and still fails to load.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoOverViewParityTest {
    private val emptyView = JSONObject().put("type", "sections").put("sections", JSONArray())

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theHistoryButtonFollowsTheHomesLoadedComponents() {
        val root = ParityFiles.committed
        val shared = ParityShared.load(root)
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val id = "rtl-he-more-info-header-admin"
        val json = JSONObject(File(root, "corpus/$id.json").readText())
        fun historyVisibility(): Int = ParityActivity.use(frame) { activity ->
            val case = ParityCase.parse(id, json)
            val render = ParityRenderer(activity, frame, root, shared).render(case, ParityReference.find(root, frame, case), drawBitmap = false)
            checkNotNull((render.root as VitroView).openSheet).historyTabButton.visibility
        }
        assertEquals(View.GONE, historyVisibility())
        json.getJSONObject("fixture").remove("components")
        assertEquals(View.VISIBLE, historyVisibility())
    }

    @Test
    fun aMoreInfoCaseNeedsACardOrAView() {
        val bare = JSONObject().put("more_info", "climate.salon")
        val e = assertThrows(IllegalArgumentException::class.java) { ParityCase.parse("more-info-bare", bare) }
        assertTrue(e.message, e.message.orEmpty().contains("more-info-bare: `more_info` opens over"))
    }

    @Test
    fun aNullViewConfigIsNoViewAndFailsToLoad() {
        // `"view_config": null` has the key but no view: it must not quietly make the case a card case (Revix r4986406133).
        val bare = JSONObject().put("more_info", "climate.salon").put("view_config", JSONObject.NULL)
        val e = assertThrows(IllegalArgumentException::class.java) { ParityCase.parse("more-info-null-view", bare) }
        assertTrue(e.message, e.message.orEmpty().contains("`view_config` is a view object"))
        val withCard = JSONObject(bare.toString()).put("card", JSONObject().put("type", "tile").put("entity", "climate.salon"))
        assertThrows(IllegalArgumentException::class.java) { ParityCase.parse("more-info-card-null-view", withCard) }
    }

    @Test
    fun aMoreInfoCaseOpensOverItsOwnViewWhenItHasNoCard() {
        val case = ParityCase.parse("more-info-over-view", JSONObject().put("more_info", "climate.salon").put("view_config", emptyView))
        assertEquals("climate.salon", case.moreInfo)
        assertNull(case.card)
        // The view Vitro draws is the case's own, as written: no section, so nothing behind the dialog.
        val views = case.dashboardJson(File(".")).getJSONArray("views")
        assertEquals(1, views.length())
        assertEquals(0, views.getJSONObject(0).getJSONArray("sections").length())
        assertEquals("more-info-over-view", views.getJSONObject(0).getString("path"))
    }

    @Test
    fun aMoreInfoCaseWithACardStillOpensOverTheCardsView() {
        val card = JSONObject().put("type", "tile").put("entity", "climate.salon")
        val case = ParityCase.parse("more-info-over-card", JSONObject().put("more_info", "climate.salon").put("card", card))
        assertNotNull(case.card)
        val sections = case.dashboardJson(File(".")).getJSONArray("views").getJSONObject(0).getJSONArray("sections")
        assertEquals("tile", sections.getJSONObject(0).getJSONArray("cards").getJSONObject(0).getString("type"))
    }

    @Test
    fun theRightToLeftClimateCasesOpenOverAnEmptyView() {
        // The first RTL More Info cases: HA mirrors the dashboard behind the dialog and Vitro doesn't yet (#3065), so
        // their dialog opens over a view with nothing in it, on both sides.
        val corpus = File(RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus")
        for (id in listOf("more-info-climate-rtl-select", "more-info-climate-rtl-select-light")) {
            val case = ParityCase.parse(id, JSONObject(File(corpus, "$id.json").readText()))
            assertEquals(id, "climate.salon", case.moreInfo)
            assertNull(id, case.card)
            assertEquals(id, 0, case.viewConfig!!.getJSONArray("sections").length())
        }
    }
}
