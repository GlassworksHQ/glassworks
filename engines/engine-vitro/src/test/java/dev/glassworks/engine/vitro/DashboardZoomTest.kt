/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.dashboardContext
import dev.glassworks.engine.vitro.ui.densityAlone
import dev.glassworks.engine.vitro.ui.displayHeightDp
import dev.glassworks.engine.vitro.ui.displayWidthDp
import dev.glassworks.engine.vitro.ui.displayWidthPx
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** The app's Zoom sizes the native dashboard as it does a web page (#4239): here on 1280 x 800 dp at 1.5x. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30, 34], qualifiers = "w1280dp-h800dp-hdpi")
class DashboardZoomTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity: Activity = controller.get()

    private fun at(zoom: Float): Context = dashboardContext(activity, EngineSettings(emptyList(), zoom, remoteDebugging = false))

    @After fun automatic() { at(0f) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }

    /** Six tall stacks over the whole screen: a column for every one there's room for. */
    private fun page(zoom: Float): VitroView {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        val vv = VitroView(at(zoom), store, Color.BLACK).apply { holdFirstBuildForStatesMs = 0; useTestSession() }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(1920, 1200)) })
        val stack = """{"type": "vertical-stack", "cards": [${List(6) { """{"type": "tile", "entity": "light.desk"}""" }.joinToString()}]}"""
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [${List(6) { stack }.joinToString()}]}]}""")), null)
        settle()
        return vv
    }

    private fun columns(vv: VitroView) = all(vv).filterIsInstance<MasonryColumnsLayout>().single { it.isShown }.childCount
    private fun tile(vv: VitroView) = all(vv).filterIsInstance<TileCardView>().first { it.isShown && it.height > 0 }.height

    @Test fun aZoomSizesTheCardsAndHowManyFit() {
        val plain = page(0f).let { columns(it) to tile(it) }
        val large = page(3f).let { columns(it) to tile(it) }
        val small = page(1f).let { columns(it) to tile(it) }
        assertEquals("twice the density, to a pixel's rounding", plain.second * 2f, large.second.toFloat(), 2f)
        assertEquals(plain.second * 2 / 3f, small.second.toFloat(), 1f)
        assertTrue("$large $plain $small columns", large.first < plain.first && small.first >= plain.first)
    }

    @Test fun automaticHasTheActivitysOwnResources() {
        assertSame(activity.resources, at(0f).resources)
        assertSame("the screen's own too", activity.resources, at(1.5f).resources)
        assertSame(activity.resources, dashboardContext(activity, null).resources)
    }

    @Test fun whatAsksForTheDisplayGetsItAtTheZoom() {
        val zoomed = at(2f).resources
        assertEquals(1920, zoomed.displayWidthPx)
        assertEquals(960f, zoomed.displayWidthDp, 0f)
        assertEquals(600f, zoomed.displayHeightDp, 0f)
        assertEquals("the app's own screens stay as they are", 1280f, activity.resources.displayWidthDp, 0f)
        at(0f)
        assertEquals(1280f, activity.resources.displayWidthDp, 0f)
    }

    @Test fun aTurnReachesIt() {
        val zoomed = at(2f)
        RuntimeEnvironment.setQualifiers("w800dp-h1280dp-port-hdpi")
        controller.configurationChange()
        assertEquals(320, zoomed.resources.displayMetrics.densityDpi)
        assertEquals(activity.resources.configuration.orientation, zoomed.resources.configuration.orientation)
        assertEquals(600f to 960f, zoomed.resources.let { it.displayWidthDp to it.displayHeightDp })
    }

    /** Text keeps Android's own font size beside the Zoom, and what else the panel is set to. */
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-hdpi")
    @Test fun thePanelsOwnSettingsStay() {
        RuntimeEnvironment.setFontScale(1.3f)
        RuntimeEnvironment.setQualifiers("+night")
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val zoomed = dashboardContext(activity, EngineSettings(emptyList(), 2f, remoteDebugging = false)).resources
        assertEquals("the panel's", 1.3f, activity.resources.configuration.fontScale, 0f)
        assertEquals("the dashboard's", 1.3f, zoomed.configuration.fontScale, 0f)
        assertEquals(26f, TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, zoomed.displayMetrics), 0.1f)
        assertEquals(activity.resources.configuration.uiMode, zoomed.configuration.uiMode)
        assertEquals(activity.resources.configuration.locales, zoomed.configuration.locales)
    }

    /** Robolectric has no other font size on Android 6, where a new Configuration would undo it: so what the override says itself. */
    @Config(sdk = [23, 34])
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Test fun theOverrideSaysTheDensityAndNothingElse() {
        val panel = Configuration(activity.resources.configuration).apply { fontScale = 1.3f }
        val zoomed = Configuration(panel).apply { updateFrom(densityAlone(320)) }
        assertEquals(320, zoomed.densityDpi)
        assertEquals(panel, zoomed.apply { densityDpi = panel.densityDpi })
    }

    /** Its size comes from the view's own resources: the system's, or a page made with the bare activity, know no Zoom. */
    @Test fun nothingInTheEngineGoesPastIt() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.associate { it.name to it.readText() }
        assertEquals(emptySet<String>(), sources.filterValues { "Resources.getSystem()" in it }.keys)
        assertTrue("VitroView(dev.glassworks.engine.vitro.ui.dashboardContext(activity" in sources.getValue("VitroEngine.kt"))
        val own = Regex("""\bactivity\.resources\b""")
        assertEquals(setOf("DisplaySize.kt"), sources.filterValues { own.containsMatchIn(it) }.keys)
    }
}
