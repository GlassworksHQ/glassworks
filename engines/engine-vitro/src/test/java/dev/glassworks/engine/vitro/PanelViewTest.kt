/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.compat.CompatChecker
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.PanelWarning
import dev.glassworks.engine.vitro.ui.SubviewToolbar
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** A panel view with more than one card (`hui-panel-view`, #3781), and a view without a title (`hui-root`, #3780). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h640dp-mdpi")
class PanelViewTest {
    private val store = EntityStore()
    private val empty = """{"type":"empty-state","title":"No devices","content":"Your devices are organized."}"""
    private val markdown = """{"type":"markdown","content":"Second"}"""
    private val warning = "This view contains more than one card, but a panel view can only show 1 card."

    private fun open(views: String, check: (VitroView, () -> Unit) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), store, 0xFF000000.toInt()).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$views]}""")), null)
            }
            activity.get().setContentView(view)
            fun settle() {
                ShadowLooper.idleMainLooper()
                view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                view.layout(0, 0, 960, 480)
            }
            settle()
            check(view, ::settle)
        }
    }

    private fun shown(v: View) = ParityViews.all(v).toList().filter { it.isShown }
    private fun alerts(v: View) = shown(v).filterIsInstance<HaAlert>().map { it.contentDescription.toString() }

    @Test fun aSecondCardBringsTheWarningOverTheFirst() = open("""{"type":"panel","cards":[$empty,$markdown]}""") { view, _ ->
        assertEquals(listOf(warning), alerts(view))
        val scroll = ParityViews.all(view).filterIsInstance<PanelScrollView>().single()
        val alert = shown(view).filterIsInstance<HaAlert>().single()
        val card = shown(view).filterIsInstance<EmptyStateCardView>().single()
        assertEquals("the card is as tall as the view under the warning, and the page scrolls by it", scroll.height, card.height)
        assertEquals(scroll.height + alert.height, scroll.getChildAt(0).height)
        assertFalse("the second card isn't drawn", shown(view).any { (it as? TextView)?.text?.toString() == "Second" })
    }

    @Test fun oneCardHasNone() = open("""{"type":"panel","cards":[$empty]}""") { view, _ ->
        assertEquals(emptyList<String>(), alerts(view))
        assertTrue(ParityViews.all(view).none { it is PanelWarning })
    }

    @Test fun aHiddenFirstCardLeavesOnlyTheWarningAndAHiddenSecondStillCounts() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        fun hidden(card: String) = card.dropLast(1) + ""","visibility":[{"condition":"state","entity":"light.a","state":"off"}]}"""
        open("""{"type":"panel","cards":[${hidden(empty)},$markdown]}""") { view, settle ->
            assertEquals(listOf(warning), alerts(view))
            assertTrue("not the second card in its place", shown(view).none { it is EmptyStateCardView || (it as? TextView)?.text?.toString() == "Second" })
            store.putLocal(EntityState("light.a", "off", emptyMap()))
            settle()
            assertTrue("back with its condition", shown(view).any { it is EmptyStateCardView && it.height > 0 })
        }
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        open("""{"type":"panel","cards":[$empty,${hidden(markdown)}]}""") { view, _ -> assertEquals(listOf(warning), alerts(view)) }
    }

    @Test fun aSubviewHasItUnderItsToolbar() = open("""{"type":"panel","title":"Room","subview":true,"cards":[$empty,$markdown]}""") { view, _ ->
        val bar = shown(view).filterIsInstance<SubviewToolbar>().single()
        val alert = shown(view).filterIsInstance<HaAlert>().single()
        val at = IntArray(2).also(alert::getLocationInWindow)[1]
        assertEquals(IntArray(2).also(bar::getLocationInWindow)[1] + bar.height, at)
    }

    @Test fun anIslandGetsWhatTheWarningLeaves() = open("""{"type":"panel","cards":[$empty]}""") { view, _ ->
        val card = View(RuntimeEnvironment.getApplication())
        val warned = PanelWarning(view.cardContext(ThemeResolver.resolve(ThemeCatalog(), true), 0, "panel")!!, card, scrolls = false)
        warned.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        assertEquals(480, warned.measuredHeight)
        assertEquals(480 - warned.getChildAt(0).measuredHeight, card.measuredHeight)
        assertTrue(card.measuredHeight in 1 until 480)
    }

    private fun toolbarTexts(title: String) = ArrayList<String>().also { out ->
        open("""{$title"subview":true,"cards":[$markdown]}""") { view, _ ->
            val bar = shown(view).filterIsInstance<SubviewToolbar>().single()
            shown(bar).filterIsInstance<TextView>().mapTo(out) { it.text.toString() }
            assertTrue("the way back stays", shown(bar).any { it.isClickable && it.contentDescription == HaText.ui("ui.common.back") })
        }
    }.filter { it.isNotEmpty() }

    @Test fun aSubviewWithoutATitleHasNone() {
        assertEquals(listOf("Room"), toolbarTexts(""""title":"Room","""))
        assertEquals(emptyList<String>(), toolbarTexts(""))
        assertEquals(emptyList<String>(), toolbarTexts(""""title":"","""))
        assertEquals(emptyList<String>(), toolbarTexts(""""title":null,"""))
    }

    @Test fun elsewhereAViewWithoutATitleKeepsItsName() {
        val views = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"","cards":[$empty]},{"title":null,"cards":[]},{"path":"room","cards":[]}]}""")).views
        assertEquals("the settings' list", listOf("View 1", "View 2", "room"), views.map(VitroDrawing::name))
        assertEquals("a report's place", "View 1 › card 1 (empty-state)", CompatChecker.check(views[0]).entries.single().path)
        val unnamed = HaText.ui("ui.panel.lovelace.views.unnamed_view")
        assertEquals("its tab", listOf(unnamed, unnamed, unnamed), views.map { v -> v.tab { unnamed }.text })
    }

    @Test fun openingAViewWithoutATitleInHomeAssistantNamesItsDashboard() = open("""{"title":"Home","cards":[]}""") { view, _ ->
        fun opening(title: String) = FrontendVisit(LovelaceParser.parseDashboard(JSONObject("""{"views":[{$title"cards":[]}]}""")).views[0], WebFallback.Decision("a card")).title(view)
        assertEquals("Room", opening(""""title":"Room","""))
        // Null: "Opening" and the dashboard's own name from Home Assistant's list, or just a page. Never an empty name.
        for (title in listOf("", """"title":"",""", """"title":null,""")) assertEquals(null, opening(title))
    }
}
