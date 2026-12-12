/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.widget.HorizontalScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** hui-root, ha-tab-group and ha-tab-group-tab, frontend 20261125.1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardHeaderTest {
    private val tabs = """
        {"title":"Home","icon":"mdi:home"},
        {"title":"Rooms","icon":"mdi:sofa","show_icon_and_title":true},
        {"title":"Energy"},{"title":"Cameras"},{"title":"Lights"},
        {"title":"Garage","path":"garage","subview":true}
    """

    private fun dashboard(views: String, dark: Boolean = true, admin: Boolean = true, test: VitroView.() -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val view = VitroView(controller.get(), EntityStore(), 0xFF000000.toInt()).apply {
                useTestSession(haUser = { JSONObject().put("is_admin", admin) })
                holdFirstBuildForStatesMs = 0
                darkMode = dark
                hideHeader = false
            }
            controller.get().setContentView(view)
            val config = JSONObject("""{"title":"Dashboard","views":[$views]}""")
            view.setDashboard(LovelaceParser.parseDashboard(config), null)
            view.test()
        }
    }

    private fun VitroView.measureAt(w: Int) {
        ShadowLooper.idleMainLooper()
        measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY))
        layout(0, 0, w, 300)
    }

    private fun VitroView.tab(i: Int) = ParityViews.all(this).first { it.tag == i && it.isClickable }
    private fun VitroView.label(s: String) = ParityViews.all(this).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == s }

    @Test
    fun singleViewTitleAndFullScreenSwitch() {
        dashboard("""{"title":"Living room"},{"title":"Garage","subview":true}""") {
            measureAt(498)
            assertEquals(56, contentHost.top)
            assertEquals(20f, label("Living room").textSize)
            val built = viewCache[currentViewIndex]
            hideHeader = true
            measureAt(498)
            assertEquals(0, contentHost.top)
            hideHeader = false
            measureAt(498)
            assertEquals(56, contentHost.top)
            assertSame(built, viewCache[currentViewIndex])
        }
        dashboard("{}") {
            measureAt(498)
            assertTrue(label("Dashboard").isShown)
        }
    }

    @Test
    fun tabGeometryAndSelectionFollowHuiRoot() {
        for (dark in listOf(false, true)) for (admin in listOf(false, true)) dashboard(tabs, dark, admin) {
            for (w in listOf(150, 324, 498, 672, 960)) {
                measureAt(w)
                assertEquals(56, contentHost.top)
                assertEquals(56, tab(0).width)
                assertEquals(24, ParityViews.all(tab(0)).filterIsInstance<MdiIconView>().single().width)
                assertEquals(14f, label("Rooms").textSize)
                assertEquals(1f, tab(0).alpha)
                assertEquals(.8f, tab(1).alpha)
                assertTrue(tab(0).isSelected)
                assertEquals("Home", tab(0).contentDescription)
            }
            assertTrue(tab(1).performClick())
            measureAt(324)
            assertEquals(1, currentViewIndex)
            assertTrue(tab(1).isSelected)
            assertFalse(tab(0).isSelected)
        }
    }

    @Test
    fun aDeepLinkRevealsTheSelectedTabAndASubviewHasOnlyItsBackRow() = dashboard(tabs) {
        measureAt(150)
        navigateToView("4")
        measureAt(150)
        val scroll = ParityViews.all(this).filterIsInstance<HorizontalScrollView>().first()
        assertTrue(scroll.scrollX > 0)
        assertTrue(scroll.scrollX + scroll.width >= tab(4).right)
        navigateToView("garage")
        measureAt(150)
        assertEquals(0, contentHost.top)
        assertTrue(label("Garage").isShown)
        assertTrue(goBack())
        measureAt(150)
        assertEquals(56, contentHost.top)
        assertTrue(tab(4).isSelected)
    }

    @Test
    fun headerMockups() {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        for (dark in listOf(false, true)) dashboard(tabs, dark) {
            measureAt(498)
            val image = Bitmap.createBitmap(498, 80, Bitmap.Config.ARGB_8888)
            draw(Canvas(image))
            File(dir, "toolbar-${if (dark) "dark" else "light"}.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
