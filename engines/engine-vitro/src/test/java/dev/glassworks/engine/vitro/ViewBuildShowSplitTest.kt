/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class ViewBuildShowSplitTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun makeVitro(store: EntityStore): VitroView {
        val vv = VitroView(activity, store, Color.BLACK)
        vv.session = VitroSession(
            haBase = FakeHaServer.BASE,
            store = store,
            accessToken = { null },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { _, _ -> {} },
        )
        activity.setContentView(vv, FrameLayout.LayoutParams(1024, 600))
        val w = View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        vv.measure(w, h)
        vv.layout(0, 0, 1024, 600)
        return vv
    }

    private fun twoViewDashboard(): JSONObject {
        val home = JSONObject()
            .put("type", "sections")
            .put("title", "Home")
            .put("path", "home")
            .put(
                "sections",
                JSONArray().put(
                    JSONObject().put("type", "grid").put(
                        "cards",
                        JSONArray().put(JSONObject().put("type", "tile").put("entity", "light.home")),
                    ),
                ),
            )
        val subview = JSONObject()
            .put("type", "sections")
            .put("title", "Kitchen")
            .put("path", "kitchen")
            .put("subview", true)
            .put("theme", "serif_room")
            .put(
                "sections",
                JSONArray().put(
                    JSONObject().put("type", "grid").put(
                        "cards",
                        JSONArray().put(JSONObject().put("type", "tile").put("entity", "light.kitchen")),
                    ),
                ),
            )
        return JSONObject().put("views", JSONArray().put(home).put(subview))
    }

    private fun textsIn(v: View): List<String> =
        (if (v is TextView && !v.text.isNullOrEmpty()) listOf(v.text.toString()) else emptyList()) +
            ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { textsIn(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun renderViewKeepsExactOrderOnBuildAndRevisit() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.home", "on", mapOf("friendly_name" to "Home Lamp")))
            putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Kitchen Lamp")))
        }
        val vv = makeVitro(store)
        val events = ArrayList<String>()
        vv.onThemeResolved = { events += "theme" }
        vv.onViewSelected = { events += "select:${it.path}" }
        vv.onMetrics = { events += "metrics:${it.viewIndex}:cache=${it.cacheHit}" }

        vv.setDashboard(LovelaceParser.parseDashboard(twoViewDashboard()), "home")
        assertEquals(listOf("theme", "select:home", "metrics:0:cache=false"), events)
        assertEquals(0, vv.currentViewIndex)
        assertTrue(vv.viewBackStack.isEmpty())

        events.clear()
        vv.navigateToView("kitchen")
        assertEquals(listOf("theme", "select:kitchen", "metrics:1:cache=false"), events)
        assertEquals(1, vv.currentViewIndex)
        assertEquals(listOf(0), vv.viewBackStack.toList())
        assertEquals(View.GONE, vv.viewCache[0]?.visibility)
        assertEquals(View.VISIBLE, vv.viewCache[1]?.visibility)

        events.clear()
        vv.navigateToView("home")
        assertEquals(listOf("theme", "select:home", "metrics:0:cache=true"), events)
        assertEquals(0, vv.currentViewIndex)
        assertEquals(listOf(0, 1), vv.viewBackStack.toList())
        assertEquals(View.VISIBLE, vv.viewCache[0]?.visibility)
        assertEquals(View.GONE, vv.viewCache[1]?.visibility)
    }

    @Test
    fun buildViewOffscreenLeavesCurrentViewAndCallbacksUntouchedUntilShown() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.home", "on", mapOf("friendly_name" to "Home Lamp")))
            putLocal(EntityState("light.kitchen", "off", mapOf("friendly_name" to "Kitchen Lamp")))
        }
        val vv = makeVitro(store)
        val catalog = ThemeCatalog(
            themes = mapOf(
                "serif_room" to ThemeCatalog.ThemeDefinition(
                    base = mapOf("ha-font-family-body" to "serif"),
                ),
            ),
        )
        vv.setThemes(catalog)
        vv.setDashboard(LovelaceParser.parseDashboard(twoViewDashboard()), "home")

        val events = ArrayList<String>()
        vv.onThemeResolved = { events += "theme" }
        vv.onViewSelected = { events += "select:${it.path}" }
        vv.onMetrics = { events += "metrics:${it.viewIndex}:cache=${it.cacheHit}" }
        val fontBefore = VitroFonts.family

        val subviewCfg = vv.dashboard!!.views[1]
        val built = vv.buildView(1, subviewCfg, vv.resolveViewTheme(subviewCfg))
        assertNotNull(built)

        // Foreground state, history, global font and callbacks are untouched.
        assertEquals(emptyList<String>(), events)
        assertEquals(0, vv.currentViewIndex)
        assertTrue(vv.viewBackStack.isEmpty())
        assertEquals(fontBefore, VitroFonts.family)
        assertEquals(View.VISIBLE, vv.viewCache[0]?.visibility)
        assertEquals(View.GONE, built!!.root.visibility)
        assertEquals(true, vv.viewCache.cardsHidden[built.root])

        // An entity update arriving while the built subview is hidden waits, then shows when opened.
        assertTrue("Kitchen Lamp" in textsIn(built.root))
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Updated")))
        ShadowLooper.idleMainLooper()
        assertTrue("old text stays while hidden", "Kitchen Lamp" in textsIn(built.root))
        assertFalse("new text waits while hidden", "Kitchen Updated" in textsIn(built.root))
        assertTrue(vv.navigateToView("kitchen"))
        assertEquals(listOf("theme", "select:kitchen", "metrics:1:cache=true"), events)
        assertEquals(1, vv.currentViewIndex)
        assertEquals(listOf(0), vv.viewBackStack.toList())
        assertEquals("serif", VitroFonts.family)
        assertEquals(View.GONE, vv.viewCache[0]?.visibility)
        assertEquals(View.VISIBLE, built.root.visibility)
        assertFalse(vv.viewCache.cardsHidden[built.root] == true)
        assertTrue("new text appears after opening", "Kitchen Updated" in textsIn(built.root))
    }
}
