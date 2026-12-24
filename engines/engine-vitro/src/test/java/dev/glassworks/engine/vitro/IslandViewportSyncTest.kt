/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The window an island's media queries answer for is baked into its page when it starts ([WebIslandCardView.hostViewportScript]),
 * so a rotation or a multi-window resize on the generic app has to tell the pages that are already open: they rewrite
 * their rules for it and fire `change` on their `matchMedia` lists (IslandViewportTest runs that side under node).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandViewportSyncTest {
    private lateinit var activity: Activity
    private val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        runCatching { islands.stop() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun context() = VitroCardContext(
        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = islands, openIslandPage = { RecordingPage(activity) },
    )

    private fun connect(): CopyOnWriteArrayList<JSONObject> {
        @Suppress("UNCHECKED_CAST")
        val handler = (islands.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(islands) as Map<String, VitroIslandServer.SlotHandler>).values.last()
        val sent = CopyOnWriteArrayList<JSONObject>()
        handler.onConnected { sent += it }
        idle()
        return sent
    }

    private fun show(v: View, widthPx: Int = 600) {
        val root = FrameLayout(activity)
        root.addView(v, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        idle()
        root.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, widthPx, root.measuredHeight)
    }

    private fun viewports(sent: List<JSONObject>) = sent.filter { it.optString("type") == "viewport" }

    @Test
    fun theMessageCarriesTheWindowInCssPixels() {
        val m = WebIslandCardView.viewportMessage(720f, 1600.0004f)
        assertEquals("viewport", m.getString("type"))
        assertEquals(720.0, m.getDouble("width"), 0.0)
        assertEquals(1600.0, m.getDouble("height"), 0.0)
    }

    @Test
    fun aPageThatConnectsIsToldTheWindowAsItIsNow() {
        val island = WebIslandCardView(context(), LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}""")))
        show(island)
        val sent = connect()
        val m = viewports(sent).single()
        assertEquals(720.0, m.getDouble("width"), 0.0)
        assertEquals(1600.0, m.getDouble("height"), 0.0)
    }

    @Test
    fun aRotationTellsTheOpenPagesOnceAndAnUnchangedWindowTellsThemNothing() {
        val island = WebIslandCardView(context(), LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-lock-card", "entity": "lock.front_door"}""")))
        show(island)
        val sent = connect()
        sent.clear()
        // A layout at the same window size: no message.
        island.dispatchConfigurationChanged(activity.resources.configuration)
        island.requestLayout()
        idle()
        assertTrue(viewports(sent).isEmpty())
        // The window turns to landscape: the activity's display metrics change, and its views hear the configuration.
        val dm = activity.resources.displayMetrics
        dm.widthPixels = 1600
        dm.heightPixels = 720
        island.dispatchConfigurationChanged(activity.resources.configuration)
        val m = viewports(sent).single()
        assertEquals(1600.0, m.getDouble("width"), 0.0)
        assertEquals(720.0, m.getDouble("height"), 0.0)
        // Once: the size is the same on the next hear of it.
        island.dispatchConfigurationChanged(activity.resources.configuration)
        assertEquals(1, viewports(sent).size)
        // And the card's own resize (a multi-window drag) reaches the page the same way.
        dm.widthPixels = 900
        island.layout(0, 0, 500, 300)
        assertEquals(900.0, viewports(sent).last().getDouble("width"), 0.0)
    }
}
