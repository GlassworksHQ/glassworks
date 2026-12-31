/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Color
import android.os.Looper
import android.view.View.MeasureSpec
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.DashboardThemes
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.engine.vitro.ui.viewChecks
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Settings → Labs tells of a view that isn't open what opening it does ([dev.glassworks.engine.vitro.ui.ViewChecks]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class ViewChecksTest {
    private val grid = """{"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr",
        "grid-template-areas": "\"b\"", "grid-gap": "var(--my-gap)"}, "cards": [{"type": "markdown", "content": "Hi", "view_layout": {"grid-area": "b"}}]}"""
    private val narrow = """{"type": "custom:grid-layout", "title": "Narrow", "cards": [{"type": "markdown", "content": "Hi", "view_layout": {"grid-area": "b"}}],
        "layout": {"grid-template-columns": "1fr 1fr", "grid-template-areas": "\"a b\"", "mediaquery": {"(max-width: 800px)": {"grid-template-areas": "\"a\""}}}}"""
    private val clock = """{"type": "clock", "clock_style": "analog", "card_mod": {"style": "ha-card { --ha-clock-card-analog-face-background: var(--dial, url(/local/dial.png)); }"}}"""

    private fun view(title: String, card: String) = """{"title": "$title", "cards": [$card]}"""
    private val views = listOf(
        view("Native", """{"type": "markdown", "content": "Hi"}"""),
        view("Color", """{"type": "glance", "color": "red", "entities": ["switch.patio"]}"""),
        view("Clock", clock), view("Gap", grid), narrow,
        view("New", """{"type": "brand-new-card"}"""),
        view("Many", """{"type": "markdown", "content": "All"}"""),
    )

    private fun host(theme: Map<String, String>, version: String): VitroView {
        val vv = VitroView(Robolectric.buildActivity(Activity::class.java).setup().get(), EntityStore(), Color.BLACK)
        vv.onWebView = { _, _ -> }
        vv.useTestSession(haBase = "http://192.0.2.1:8123", accessToken = { "" }, haConfig = { JSONObject().put("version", version) })
        vv.setThemes(ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(theme))))
        vv.entityReason = { v -> VitroDrawing.EVERY_ENTITY.takeIf { v.title == "Many" } }
        size(vv, 1280)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": $views}""")), null)
        shadowOf(Looper.getMainLooper()).idle()
        return vv
    }

    private fun size(vv: VitroView, width: Int) {
        vv.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
        vv.layout(0, 0, width, 800)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Labs' list as Settings reads it: on another thread. */
    private fun labs(vv: VitroView): Map<String, String?> {
        val page = PageDrawing(vv, FrontendDashboards(), { null }, { true }, { null }).also { it.publish() }
        var list = emptyList<ViewDrawing>()
        thread { list = page.drawing.views }.join()
        return list.associate { it.name to it.frontend }
    }

    private fun opening(vv: VitroView) = vv.dashboard!!.views.associate { v -> v.title to vv.fallbackReason(v)?.let(VitroDrawing::plain) }

    @Test fun labsSaysWhatOpeningEachViewDoes() {
        val vv = host(mapOf("red-color" to "oklch(60% 0.2 30)", "my-gap" to "2vw"), "2099.1.0")
        val told = labs(vv)
        assertEquals(opening(vv), told)
        assertEquals(setOf("Color", "Clock", "Gap", "New", "Many"), told.filterValues { it != null }.keys)
        size(vv, 700)
        assertNotNull("the narrow layout has no place for the card", labs(vv)["Narrow"])
    }

    @Test fun aThemeAndAReleaseVitroKnowsKeepThemNative() {
        val vv = host(mapOf("red-color" to "tomato", "my-gap" to "6px", "dial" to "#123456"), "2026.12.4")
        val told = labs(vv)
        assertEquals(opening(vv), told)
        assertEquals("too many entities whatever the theme", setOf("Many"), told.filterValues { it != null }.keys)
    }

    /** The page's theme cache belongs to its main thread. */
    @Test fun anotherAskerBringsItsOwnThemes() {
        val vv = host(mapOf("red-color" to "tomato"), "2026.12.4")
        val own = DashboardThemes(vv.themeCatalog, vv.darkMode, vv.userThemeName)
        val checks = vv.viewChecks { own }
        assertEquals(own.identity, checks.themes().identity)
        assertNull(checks.decision(vv.dashboard!!.views[1]))
    }
}
