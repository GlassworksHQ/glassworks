/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class PanelEmptyStateTest {
    private val empty = """{"type":"empty-state","title":"No devices"}"""
    private fun conditional(child: String) = """{"type":"conditional","conditions":[],"card":$child}"""

    private fun panel(card: String, check: (PanelScrollView, EmptyStateCardView) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt()).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$card]}]}""")), null)
            }
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 480)
            val scroll = ParityViews.all(view).filterIsInstance<PanelScrollView>().single()
            check(scroll, ParityViews.all(scroll).filterIsInstance<EmptyStateCardView>().single())
        }
    }

    @Test
    fun nestedConditionsKeepTheFullPanelHeight() = panel(conditional(conditional(empty))) { _, card ->
        assertEquals(480, card.height)
    }

    @Test
    fun aSingleHorizontalStackChildStretchesToThePanel() =
        panel("""{"type":"horizontal-stack","cards":[${conditional(empty)}]}""") { _, card ->
            assertEquals(480, card.height)
        }

    @Test
    fun aGridRowSharesTheAvailablePanelHeight() =
        panel("""{"type":"grid","columns":1,"square":false,"cards":[${conditional(empty)}]}""") { _, card ->
            assertEquals(480, card.height)
        }

    @Test
    fun aVerticalStackFillsThePanelButKeepsItsChildAtContentHeight() =
        panel("""{"type":"vertical-stack","cards":[$empty]}""") { frame, card ->
            assertEquals(480, frame.getChildAt(0).height)
            assertTrue(card.height in 1 until 480)
        }

    @Test
    fun modCardKeepsItsContentHeight() = panel("""{"type":"custom:mod-card","card":$empty}""") { frame, card ->
        assertTrue(frame.getChildAt(0).height in 1 until 480)
        assertTrue(card.height in 1 until 480)
    }
}
