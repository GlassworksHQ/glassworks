/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraVideoBudget
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.NativePanels
import dev.glassworks.engine.vitro.panels.closeNativePanel
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The page under a native panel (History, Activity, To-do lists, Calendar): not drawn, and its cameras paused, while the
 * panel hides it, and all of it still there under a panel that a theme makes see-through.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h700dp-mdpi")
class NativePanelCoverTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private class Stream(context: android.content.Context) : CameraStream {
        override val view = View(context)
        override var listener: CameraStream.Listener? = null
        override val closeWhenHidden = true
        val calls = ArrayList<String>()
        override fun start() { calls += "start" }
        override fun setActive(active: Boolean) = Unit
        override fun setRendering(rendering: Boolean) { calls += "rendering $rendering" }
        override fun close() { calls += "close" }
    }

    private val now = 1_765_382_400_000L
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().visible().get() }
    private val streams = ArrayList<Stream>()
    private val store = EntityStore().apply {
        putLocal(EntityState("camera.porch", "streaming", mapOf("supported_features" to 2, "entity_picture" to "/api/camera_proxy/camera.porch?token=t")))
    }
    private val camera = JSONObject("""{"type":"picture-entity","entity":"camera.porch","camera_view":"live","aspect_ratio":"16:9"}""")

    @Before @After fun noCameras() {
        LiveCameraFeed.stopAllForTests()
        CameraVideoBudget.reset()
    }

    private fun page(background: String): Pair<VitroView, VitroCardContext> {
        val factory = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind) = Stream(activity).also { streams += it }
        }
        val ctx = testContext(activity, store, session = testSession(store,
            haUser = { JSONObject("""{"id":"sam","name":"Sam Rivera","is_admin":true}""") },
            pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") },
            callWs = { msg, done ->
                if (msg.optString("type") == "camera/capabilities") done(true, JSONObject("""{"frontend_stream_types":["web_rtc"]}"""), null) else done(false, null, null)
            },
            cameraPlayers = CameraPlayers(CameraStreamKind.values().associateWith { factory }),
        ))
        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(ctx.session)
            applyKiosk(JSONObject("""{"hideHeader":false,"hideSidebar":false}"""))
        }
        OpenWindows.page(view)
        activity.setContentView(view, ViewGroup.LayoutParams(1000, 700))
        view.setThemes(ThemeCatalog.parse(JSONObject().put("default_theme", "P").put("default_dark_theme", "P")
            .put("themes", JSONObject().put("P", JSONObject().put("primary-background-color", background)))))
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject().put("path", "home").put("cards", JSONArray().put(camera))))), null)
        showWindow(view)
        ShadowLooper.idleMainLooper()
        return view to ctx
    }

    private fun VitroView.openHistory() {
        assertTrue(showRecorderPanel("https://homeassistant.local/history", now, {}, {}, {}))
        ShadowLooper.idleMainLooper()
        val alpha = (nativePanel!!.background as ColorDrawable).alpha
        assertEquals("see-through as the theme has it", alpha == 255, nativePanel!!.hidesPage)
    }

    private fun VitroView.closeHistory() {
        assertTrue(closeNativePanel())
        ShadowLooper.idleMainLooper()
    }

    /** How often the page is drawn as all of the view is. */
    private fun VitroView.pageDraws(): Int {
        var draws = 0
        shell.foreground = object : ColorDrawable(0) { override fun draw(canvas: Canvas) { draws++ } }
        draw(Canvas(Bitmap.createBitmap(1000, 700, Bitmap.Config.ARGB_8888)))
        return draws
    }

    @Test fun anOpaquePanelHidesThePageBesideTheDockedSidebar() {
        val (view, _) = page("#101010")
        assertEquals(1, view.pageDraws())
        view.openHistory()
        assertTrue("a docked sidebar", view.shell.left > 0)
        assertEquals("the page isn't drawn", 0, view.pageDraws())
        assertFalse("the panel is", NativePanels.occludes(view, view.nativePanel!!))
        assertFalse("and so is the sidebar", NativePanels.occludes(view, view.sidebar))
        view.closeHistory()
        assertEquals("back again", 1, view.pageDraws())
    }

    @Test fun aSeeThroughPanelStillShowsThePage() {
        val (view, _) = page("rgba(16, 16, 16, 0.3)")
        view.openHistory()
        assertEquals(1, view.pageDraws())
    }

    /** The page's camera from before the panel, and one that comes while it's open. */
    private fun cameras(background: String): Triple<VitroView, Stream, Stream> {
        val (view, ctx) = page(background)
        val before = streams.single()
        before.listener!!.onFirstFrame(50)
        ShadowLooper.idleMainLooper()
        view.openHistory()
        view.addView(PictureCardView(ctx, LovelaceParser.parseCard(camera)), 0, FrameLayout.LayoutParams(360, 200))
        showWindow(view)
        ShadowLooper.idleMainLooper()
        assertEquals("one more camera", 2, streams.size)
        return Triple(view, before, streams.last())
    }

    @Test fun camerasRestBehindAnOpaquePanelAlsoOneThatComesLater() {
        val (view, before, late) = cameras("#101010")
        assertEquals("rendering false", before.calls.last())
        assertTrue("the late one: ${late.calls}", "rendering false" in late.calls)
        view.closeHistory()
        assertEquals("rendering true", before.calls.last())
    }

    @Test fun camerasGoOnBehindASeeThroughPanelAlsoOneThatComesLater() {
        val (_, before, late) = cameras("rgba(16, 16, 16, 0.3)")
        assertFalse("${before.calls}", "rendering false" in before.calls)
        assertFalse("the late one: ${late.calls}", "rendering false" in late.calls)
    }
}
