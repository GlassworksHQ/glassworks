/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.clarity.ClarityCameras
import dev.glassworks.engine.vitro.clarity.MeasuredCameraStream
import dev.glassworks.engine.vitro.clarity.MirrorCameraOutput
import dev.glassworks.engine.vitro.clarity.MirrorCameraTrial
import dev.glassworks.engine.vitro.clarity.MirrorFrameTotals
import dev.glassworks.engine.vitro.clarity.hierarchyProblem
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h640dp-mdpi")
class MirrorCameraTrialTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private class Output(activity: Activity) : CameraStream, MirrorCameraOutput {
        override val view = FrameLayout(activity)
        override var listener: CameraStream.Listener? = null
        var available = true
        var switched = false
        override fun start() = Unit
        override fun setActive(active: Boolean) = Unit
        override fun close() = Unit
        override fun trialSurface(enabled: Boolean, onPicture: ((Boolean) -> Unit)?): Boolean {
            if (!available) return false
            switched = enabled
            if (enabled) onPicture?.invoke(true)
            return true
        }
    }

    @Test fun onlyTheExplicitSingleCameraSessionIsEligible() {
        assertNull(MirrorCameraTrial.create(JSONObject().put("view", "typical").put("mirror_camera", "surface")))
        assertTrue(MirrorCameraTrial.requested(true, "typical", "surface"))
        assertTrue(MirrorCameraTrial.requested(true, "typical", "texture"))
        assertFalse(MirrorCameraTrial.requested(false, "typical", "surface"))
        assertFalse(MirrorCameraTrial.requested(true, "heavy", "surface"))
        assertFalse(MirrorCameraTrial.requested(true, "typical-hls", "surface"))
        assertFalse(MirrorCameraTrial.requested(true, "typical", ""))
    }

    @Test fun aDroppedReportCanStraddleEitherWindowBoundary() {
        val totals = MirrorFrameTotals(100.0)
        totals.frame(-10.0, 400, 3)
        totals.frame(10.0, 100, 0)
        totals.frame(50.0, 200, 1)
        assertEquals(1, totals.result().getInt("missed"))
        totals.frame(120.0, 300, 1)
        assertTrue(totals.result().isNull("missed"))
        assertEquals(2, totals.result().getInt("window_frames"))
        val start = MirrorFrameTotals(100.0)
        start.frame(-20.0, 400, 3)
        start.frame(10.0, 400, 1)
        assertTrue(start.result().isNull("missed"))
    }

    @Test fun squareTrialRestoresOnExitAndFallsBackWhenCovered() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val entity = "camera.one"
            val store = EntityStore().apply { putLocal(EntityState(entity, "idle", emptyMap())) }
            val view = VitroView(activity, store, android.graphics.Color.BLACK).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
            }
            val raw = JSONObject().put("type", "picture-entity").put("camera_view", "live").put("entity", entity)
                .put("show_name", false).put("show_state", false)
            activity.setContentView(view)
            val page = JSONObject().put("path", "typical").put("cards", JSONArray().put(raw))
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(page))), null)
            controller.visible().windowFocusChanged(true)
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            fun find(v: View): PictureCardView? {
                if (v is PictureCardView) return v
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
                return null
            }
            val card = checkNotNull(find(view))
            val output = Output(activity)
            card.addView(output.view, 40, 40)
            val streams = ClarityCameras { 1.0 }.apply { viewOfCard = { if (it === card) view.currentViewIndex else null } }
            val player = MeasuredCameraStream(output, entity, CameraStreamKind.WEB_RTC)
            streams.firstFrame(player, 1)
            fun prepare(mode: String = "surface", style: JSONObject = raw): MirrorCameraTrial {
                val trial = try {
                    MirrorCameraTrial.supported = true
                    checkNotNull(MirrorCameraTrial.create(JSONObject().put("view", "typical").put("mirror_camera", mode)))
                } finally {
                    MirrorCameraTrial.supported = false
                }
                trial.square(listOf(LovelaceParser.parseCard(style) to card))
                ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                trial.arm(view, streams)
                return trial
            }
            for (key in listOf("filter", "state_filter", "card_mod")) {
                val invalid = prepare(style = JSONObject(raw.toString()).put(key, JSONObject()))
                assertEquals("card_style", invalid.finish().getString("fallback"))
                assertFalse(output.switched)
            }
            val clip = card.outlineClip
            output.available = false
            for (arm in listOf("texture", "surface")) {
                val rejected = prepare(arm)
                rejected.start(view, 30000.0)
                val result = rejected.finish()
                assertEquals("output_unavailable", result.getString("fallback"))
                assertFalse(result.has("start_ns"))
                assertFalse(card.stripRadius)
                assertEquals(clip, card.outlineClip)
            }
            output.available = true
            val control = prepare("texture")
            assertTrue(card.stripRadius)
            assertFalse(output.switched)
            assertTrue(control.finish().isNull("fallback"))
            assertFalse(card.stripRadius)
            assertEquals(clip, card.outlineClip)
            val interrupted = prepare()
            interrupted.close()
            interrupted.close()
            assertFalse(card.stripRadius)
            assertEquals(clip, card.outlineClip)
            assertFalse(output.switched)
            val scroll = prepare()
            assertTrue(output.switched)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(output.view.viewTreeObserver, "dispatchOnScrollChanged")
            assertFalse(output.switched)
            assertEquals("scroll", scroll.finish().getString("fallback"))
            val trial = prepare()
            assertTrue(output.switched)
            trial.start(view, 30000.0)
            view.overlayLayer.addView(View(activity))
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
            assertFalse(card.stripRadius)
            assertFalse(output.switched)
            assertEquals("covered", trial.finish().getString("fallback"))
        }
    }

    @Test fun failClosedOnEveryOcclusionOrChangeOfOwner() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val card = FrameLayout(activity)
            val player = View(activity)
            card.addView(player, 100, 100)
            val cover = View(activity).apply { visibility = View.INVISIBLE }
            card.addView(cover, 100, 100)
            activity.setContentView(card)
            controller.visible().windowFocusChanged(true)
            val bounds = Rect()
            assertTrue(player.getGlobalVisibleRect(bounds))
            fun safe() = hierarchyProblem(player, card, bounds) == null
            assertNull(hierarchyProblem(player, card, bounds))
            assertTrue(hierarchyProblem(player, cover, bounds) != null)
            cover.visibility = View.VISIBLE
            assertFalse(safe())
            cover.visibility = View.GONE
            card.clipToOutline = true
            assertFalse(safe())
            card.clipToOutline = false
            card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            assertFalse(safe())
            card.setLayerType(View.LAYER_TYPE_NONE, null)
            card.alpha = 0.8f
            assertFalse(safe())
            card.alpha = 1f
            player.translationX = 10f
            assertFalse(safe())
            player.translationX = 0f
            card.scrollTo(0, 20)
            assertFalse(safe())
            card.scrollTo(0, 0)
            assertTrue(safe())
            controller.windowFocusChanged(false)
            assertFalse(safe())
        }
    }
}
