/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.HeaderActions
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The header of a dashboard without views, its + by release, what a tap in it says is opening, and Android's Display size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class HeaderAndDensityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun page(views: String, version: String = "2026.11.0"): VitroView = VitroView(activity, EntityStore(), 0xFF000000.toInt()).apply {
        hideHeader = false
        useTestSession(haUser = { JSONObject().put("id", "me").put("is_admin", true) }, haConfig = { JSONObject().put("version", version) })
        panelTitle = { "My empty one" }
        activity.setContentView(this)
        open(views)
    }

    private fun VitroView.open(views: String) {
        setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$views]}""")), null)
        settle()
    }

    private fun VitroView.settle(width: Int = 1280) = repeat(3) {
        ShadowLooper.idleMainLooper()
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, 800)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    @Test
    fun aDashboardWithoutViewsHasItsHeader() {
        val vv = page(HOME)
        assertTrue("Living room" in texts(vv.header))
        vv.open("")
        assertEquals(View.VISIBLE, vv.header.visibility)
        assertEquals("its own name, and nothing of the one before", listOf("My empty one"), texts(vv.header))
        val buttons = all(vv.header).filterIsInstance<MdiIconView>().filter { it.isShown && it.isClickable }.map { it.contentDescription }
        assertTrue("$buttons", HeaderAction.EDIT.label in buttons)
    }

    /** hui-root.ts: `menu.add_device` in 20260930.5 and 20261028.8, `menu.add_device_or_integration` from 20261125.1. */
    @Test
    fun whatPlusOffersFollowsTheRelease() {
        for ((version, key) in listOf("2026.10.4" to "add_device", "2026.11.3" to "add_device", "2026.12.0" to "add_device_or_integration", "2027.1.0" to "add_device_or_integration")) {
            val add = HeaderActions.forView(page(HOME, version), narrow = false).add
            assertEquals(version, "ui.panel.lovelace.menu.$key", add.first().key)
            assertEquals(4, add.size)
            assertTrue("an administrator's alone", HeaderActions.addItems.containsAll(add))
        }
    }

    @Test
    fun whatOpensIsNamedByWhatWasTapped() {
        val vv = page(HOME)
        val view = vv.dashboard!!.views.single()
        fun says(action: HeaderAction?) = FrontendVisit(view, WebFallback.Decision("test"), action = action).title(vv)
        for (action in listOf(HeaderAction.NOTIFICATIONS, HeaderAction.AUTOMATION)) assertEquals(action.label, says(action))
        assertEquals(dev.glassworks.engine.vitro.data.HaText.ui("ui.common.search"), says(HeaderAction.SEARCH))
        assertTrue(says(HeaderAction.SEARCH)!!.isNotEmpty())
        assertEquals("its editor", "Living room", says(HeaderAction.EDIT))
        assertEquals("Living room", says(null))
    }

    private fun VitroView.density(dpi: Int) {
        val c = Configuration(activity.resources.configuration).apply { densityDpi = dpi }
        @Suppress("DEPRECATION") activity.resources.updateConfiguration(c, activity.resources.displayMetrics.apply { density = dpi / 160f; densityDpi = dpi })
        dispatchConfigurationChanged(c)
        settle()
    }

    @Test
    fun anotherDisplaySizeIsFollowedByTheHeaderAndTheCards() {
        val vv = page("""$HOME,{"title":"Other","cards":[]}""")
        val before = vv.viewCache[vv.currentViewIndex]
        fun sizes() = vv.header.height to vv.header.navigationView!!.width
        assertEquals(56 to 48, sizes())
        for ((dpi, scale) in listOf(320 to 2f, 420 to 2.625f, 240 to 1.5f, 213 to 1.33f, 160 to 1f)) {
            vv.density(dpi)
            val d = activity.resources.displayMetrics.density
            assertEquals("the test's own density", scale, d, 0.01f)
            assertEquals("the header at $dpi dpi", 56 * vv.dp, vv.header.height.toFloat(), 1f)
            assertEquals(d, vv.dp, 0.02f)
            assertNotSame("the cards are made again", before, vv.viewCache[vv.currentViewIndex])
        }
        assertEquals(56 to 48, sizes())
    }

    @Test
    fun anythingElseThatChangesMakesNothingAgain() {
        val vv = page(HOME)
        val before = vv.viewCache[vv.currentViewIndex]
        val c = Configuration(activity.resources.configuration).apply { orientation = Configuration.ORIENTATION_PORTRAIT }
        vv.dispatchConfigurationChanged(c)
        vv.settle()
        assertEquals(before, vv.viewCache[vv.currentViewIndex])
    }

    private companion object {
        const val HOME = """{"title":"Living room","path":"home","cards":[{"type":"markdown","content":"Hello"}]}"""
    }
}
