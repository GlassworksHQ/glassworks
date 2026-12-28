/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.clarity.ClarityCameras
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Narrow-viewport camera window regression test: when live camera cards (including a 3-column grid of them) sit below
 * the fold and CameraRest closes/detaches their player views during interact(), Clarity positions on the attached card
 * views, waits for woken players to render, and checks visibility on the current active players.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h640dp-mdpi")
class ClarityNarrowCameraTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private class FakeStream(ctx: android.content.Context) : CameraStream {
        override val view: View = View(ctx)
        override var listener: CameraStream.Listener? = null
        override fun start() {}
        override fun setActive(active: Boolean) {}
        override fun close() {
            (view.parent as? ViewGroup)?.removeView(view)
        }
    }

    @Test
    fun restedOffScreenCamerasIncludingGridAreScrolledIntoViewWokenAndMeasured() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val camIds = listOf("camera.clarity_cam_0", "camera.clarity_cam_1", "camera.clarity_cam_2", "camera.clarity_cam_3")
        for (id in camIds) store.putLocal(EntityState(id, "idle", mapOf("friendly_name" to id)))
        for (i in 0 until 14) store.putLocal(EntityState("sensor.s$i", "10", mapOf("friendly_name" to "Sensor $i")))

        val cards = JSONArray()
        for (i in 0 until 14) cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i"))
        cards.put(JSONObject().put("type", "picture-entity").put("entity", camIds[0]).put("camera_view", "live").put("aspect_ratio", "16:9"))
        cards.put(JSONObject().put("type", "grid").put("columns", 3).put("cards", JSONArray().apply {
            for (id in camIds.drop(1)) {
                put(JSONObject().put("type", "picture-entity").put("entity", id).put("camera_view", "live").put("aspect_ratio", "16:9"))
            }
        }))

        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        val lines = CopyOnWriteArrayList<String>()
        val harness = VitroClarity("http://homeassistant.local", view, store, "heavy", log = { lines += it })
        view.attachClarity(harness)
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "heavy").put("cards", cards)
        ))), null)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        // Locate all 4 built PictureCardViews (1 top-level + 3 inside the grid card).
        val picCards = LinkedHashMap<String, PictureCardView>()
        fun collect(v: View) {
            if (v is PictureCardView && v.hasLiveCamera && v.cameraForTests != null) picCards[v.cameraForTests!!] = v
            if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
        }
        collect(view)
        assertEquals(camIds.toSet(), picCards.keys)

        // Wire ClarityCameras with our fake measured factory.
        val clarityCams = ReflectionHelpers.getField<ClarityCameras>(harness, "cameras")
        ClarityCameras.current = clarityCams
        val rawStreams = LinkedHashMap<String, FakeStream>()
        val activeStreams = LinkedHashMap<String, CameraStream>()
        val factory = ClarityCameras.measured(object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream =
                FakeStream(activity).also { rawStreams[entityId] = it }
        })
        fun openInCard(id: String) {
            val s = factory.create(id, CameraStreamKind.WEB_RTC)!!
            val card = picCards.getValue(id)
            card.addView(s.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Ensure layout matches the attached card so getGlobalVisibleRect works under Robolectric.
            s.view.layout(0, 0, card.width.coerceAtLeast(100), card.height.coerceAtLeast(100))
            s.start()
            activeStreams[id] = s
        }

        try {
            // Configure Clarity's minimal CAMERA / PHASES config.
            val cfg = JSONObject("""{"CAMERA":{"windowMs":250,"fps":15},"PHASES":{"repositionStillMs":50}}""")
            ReflectionHelpers.setField(harness, "c", cfg)

            // Initial streams play at nav (before interact), as on main today.
            for (id in camIds) {
                openInCard(id)
                rawStreams.getValue(id).listener!!.onFirstFrame(100)
            }

            // Verify scroll starts at 0 and cameras are below the fold.
            val scroll = checkNotNull(view.currentScroll())
            assertEquals(0, scroll.scrollY)

            val planClass = Class.forName("${VitroClarity::class.java.name}\$CamPlan")
            val plan = planClass.getDeclaredConstructor(
                List::class.java, Int::class.javaPrimitiveType, String::class.java, Double::class.javaPrimitiveType, Set::class.java,
            ).apply { isAccessible = true }.newInstance(camIds, camIds.size, "web_rtc", 0.0, emptySet<String>())

            var woke = false
            val done = CountDownLatch(1)
            val err = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    val interact: () -> Unit = {
                        // Simulate CameraRest closing & detaching all 4 off-screen players during interact().
                        val closed = CountDownLatch(1)
                        view.post {
                            for (id in camIds) activeStreams.remove(id)?.close()
                            closed.countDown()
                        }
                        closed.await(5, TimeUnit.SECONDS)
                    }
                    ReflectionHelpers.callInstanceMethod<Unit>(
                        harness, "cameraWindow",
                        ClassParameter.from(planClass, plan),
                        ClassParameter.from(Double::class.javaPrimitiveType, 0.0),
                        ClassParameter.from(Function0::class.java, interact),
                    )
                } finally {
                    done.countDown()
                }
            }.apply {
                setUncaughtExceptionHandler { _, t -> err.set(t) }
                start()
            }

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!done.await(15, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                // Once positionGroup scrolls the camera cards into view, wake and reopen streams, then deliver frames.
                if (!woke && scroll.scrollY > 0) {
                    woke = true
                    for (id in camIds) {
                        openInCard(id)
                        rawStreams.getValue(id).listener!!.onFirstFrame(80)
                    }
                } else if (woke) {
                    for (id in camIds) rawStreams[id]?.listener?.onFrameRendered()
                }
            }
            worker.join(2000)
            err.get()?.let { throw AssertionError("cameraWindow threw", it) }
            assertTrue("cameraWindow did not finish", done.count == 0L)
            assertTrue("expected scroll down to bring off-screen camera cards into view", scroll.scrollY > 0)

            val byKey = LinkedHashMap<String, MutableMap<Int, String>>()
            val parsed = ArrayList<JSONObject>()
            for (l in lines) {
                when {
                    l.startsWith("GWPERF {") -> parsed += JSONObject(l.removePrefix("GWPERF "))
                    l.startsWith("GWPERF+ ") -> {
                        val parts = l.split(' ', limit = 4)
                        val idx = parts[2].substringBefore('/').toInt()
                        byKey.getOrPut(parts[1]) { sortedMapOf() }[idx] = parts[3]
                    }
                }
            }
            for (chunks in byKey.values) parsed += JSONObject(chunks.values.joinToString(""))
            val camLine = parsed.single { it.optString("t") == "camera" }
            assertEquals(4, camLine.getInt("found"))
            val streams = camLine.getJSONArray("streams")
            assertEquals(4, streams.length())
            for (i in 0 until 4) {
                val s = streams.getJSONObject(i)
                assertTrue("cam $i separate", s.getBoolean("separate"))
                assertFalse("cam $i must not be occluded after scrolling cards into view", s.getBoolean("occluded"))
                assertEquals("cam $i transport", "web_rtc", s.getString("transport"))
                assertTrue("cam $i frames counted", s.getInt("frames") > 0)
            }
        } finally {
            ClarityCameras.current = null
            harness.stop()
        }
    }

    @Test
    fun deferredOffScreenCamerasGradeFirstFrameFromScrollPositionNotNavigation() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val camId = "camera.clarity_cam_0"
        store.putLocal(EntityState(camId, "idle", mapOf("friendly_name" to camId)))
        for (i in 0 until 14) store.putLocal(EntityState("sensor.s$i", "10", mapOf("friendly_name" to "Sensor $i")))

        val cards = JSONArray()
        for (i in 0 until 14) cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i"))
        cards.put(JSONObject().put("type", "picture-entity").put("entity", camId).put("camera_view", "live").put("aspect_ratio", "16:9"))

        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        val lines = CopyOnWriteArrayList<String>()
        val harness = VitroClarity("http://homeassistant.local", view, store, "heavy", log = { lines += it })
        view.attachClarity(harness)
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "heavy").put("cards", cards)
        ))), null)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        var camCard: PictureCardView? = null
        fun find(v: View) {
            if (v is PictureCardView && v.cameraForTests == camId) camCard = v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(view)
        val card = checkNotNull(camCard)

        val clarityCams = ReflectionHelpers.getField<ClarityCameras>(harness, "cameras")
        ClarityCameras.current = clarityCams
        var raw: FakeStream? = null
        val factory = ClarityCameras.measured(object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream =
                FakeStream(activity).also { raw = it }
        })
        try {
            ReflectionHelpers.setField(harness, "c", JSONObject("""{"CAMERA":{"windowMs":200,"fps":15},"PHASES":{"repositionStillMs":50}}"""))
            val scroll = checkNotNull(view.currentScroll())
            val planClass = Class.forName("${VitroClarity::class.java.name}\$CamPlan")
            // nav = -10_000 ms (simulating 10 s spent before interact/scroll); camId was deferred off screen at cameraPlan.
            val plan = planClass.getDeclaredConstructor(
                List::class.java, Int::class.javaPrimitiveType, String::class.java, Double::class.javaPrimitiveType, Set::class.java,
            ).apply { isAccessible = true }.newInstance(listOf(camId), 1, "web_rtc", -10_000.0, setOf(camId))

            var opened = false
            val done = CountDownLatch(1)
            val err = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    ReflectionHelpers.callInstanceMethod<Unit>(
                        harness, "cameraWindow",
                        ClassParameter.from(planClass, plan),
                        ClassParameter.from(Double::class.javaPrimitiveType, -500.0),
                        ClassParameter.from(Function0::class.java, {}),
                    )
                } finally {
                    done.countDown()
                }
            }.apply {
                uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t -> err.set(t) }
                start()
            }

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!done.await(15, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                if (!opened && scroll.scrollY > 0) {
                    opened = true
                    val s = factory.create(camId, CameraStreamKind.WEB_RTC)!!
                    card.addView(s.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    s.view.layout(0, 0, card.width.coerceAtLeast(100), card.height.coerceAtLeast(100))
                    s.start()
                    raw!!.listener!!.onFirstFrame(80)
                } else if (opened) {
                    raw?.listener?.onFrameRendered()
                }
            }
            worker.join(2000)
            err.get()?.let { throw AssertionError("cameraWindow threw", it) }
            assertTrue("cameraWindow did not finish", done.count == 0L)

            val parsed = lines.filter { it.startsWith("GWPERF {") }.map { JSONObject(it.removePrefix("GWPERF ")) }
            val s = parsed.single { it.optString("t") == "camera" }.getJSONArray("streams").getJSONObject(0)
            assertTrue("deferred flag set", s.getBoolean("deferred"))
            assertTrue("graded first_frame_ms < 4000 (was ${s.getDouble("first_frame_ms")})", s.getDouble("first_frame_ms") < 4000.0)
            assertTrue("first_frame_from_nav_ms > 10000 (was ${s.getDouble("first_frame_from_nav_ms")})", s.getDouble("first_frame_from_nav_ms") > 10_000.0)
        } finally {
            ClarityCameras.current = null
            harness.stop()
        }
    }

    @Test
    fun positionLiveScrollingDeferredCameraIntoWakeBandGradesFromLiveScroll() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val camId = "camera.clarity_cam_0"
        store.putLocal(EntityState(camId, "idle", mapOf("friendly_name" to camId)))
        for (i in 0 until 14) store.putLocal(EntityState("sensor.s$i", "10", mapOf("friendly_name" to "Sensor $i")))

        val cards = JSONArray()
        for (i in 0 until 14) cards.put(JSONObject().put("type", "tile").put("entity", "sensor.s$i"))
        cards.put(JSONObject().put("type", "picture-entity").put("entity", camId).put("camera_view", "live").put("aspect_ratio", "16:9"))

        val view = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        val lines = CopyOnWriteArrayList<String>()
        val harness = VitroClarity("http://homeassistant.local", view, store, "heavy", log = { lines += it })
        view.attachClarity(harness)
        activity.setContentView(view)
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("path", "heavy").put("cards", cards)
        ))), null)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)

        var camCard: PictureCardView? = null
        fun find(v: View) {
            if (v is PictureCardView && v.cameraForTests == camId) camCard = v
            if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))
        }
        find(view)
        val card = checkNotNull(camCard)

        val clarityCams = ReflectionHelpers.getField<ClarityCameras>(harness, "cameras")
        ClarityCameras.current = clarityCams
        var raw: FakeStream? = null
        val factory = ClarityCameras.measured(object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream =
                FakeStream(activity).also { raw = it }
        })
        try {
            ReflectionHelpers.setField(harness, "c", JSONObject("""{"CAMERA":{"windowMs":200,"fps":15},"PHASES":{"repositionStillMs":50}}"""))
            val scroll = checkNotNull(view.currentScroll())
            val liveScrollAt = ReflectionHelpers.callInstanceMethod<Double>(harness, "now")
            // Simulate positionLive scrolling the view BEFORE cameraWindow, waking the deferred camera into view.
            scroll.scrollTo(0, card.top)
            val s = factory.create(camId, CameraStreamKind.WEB_RTC)!!
            card.addView(s.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            s.view.layout(0, 0, card.width.coerceAtLeast(100), card.height.coerceAtLeast(100))
            s.start()
            raw!!.listener!!.onFirstFrame(90)

            val planClass = Class.forName("${VitroClarity::class.java.name}\$CamPlan")
            val plan = planClass.getDeclaredConstructor(
                List::class.java, Int::class.javaPrimitiveType, String::class.java, Double::class.javaPrimitiveType, Set::class.java,
            ).apply { isAccessible = true }.newInstance(listOf(camId), 1, "web_rtc", liveScrollAt - 10_000.0, setOf(camId))

            val done = CountDownLatch(1)
            val err = AtomicReference<Throwable?>()
            val worker = Thread {
                try {
                    ReflectionHelpers.callInstanceMethod<Unit>(
                        harness, "cameraWindow",
                        ClassParameter.from(planClass, plan),
                        ClassParameter.from(Double::class.javaPrimitiveType, liveScrollAt),
                        ClassParameter.from(Function0::class.java, {}),
                    )
                } finally {
                    done.countDown()
                }
            }.apply {
                uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, t -> err.set(t) }
                start()
            }

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!done.await(15, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                raw?.listener?.onFrameRendered()
            }
            worker.join(2000)
            err.get()?.let { throw AssertionError("cameraWindow threw", it) }
            assertTrue("cameraWindow did not finish", done.count == 0L)

            val parsed = lines.filter { it.startsWith("GWPERF {") }.map { JSONObject(it.removePrefix("GWPERF ")) }
            val st = parsed.single { it.optString("t") == "camera" }.getJSONArray("streams").getJSONObject(0)
            assertTrue("deferred flag set even when positionLive scrolled first", st.getBoolean("deferred"))
            assertTrue("graded first_frame_ms < 4000 (was ${st.getDouble("first_frame_ms")})", st.getDouble("first_frame_ms") < 4000.0)
            assertTrue("first_frame_from_nav_ms >= 10000 (was ${st.getDouble("first_frame_from_nav_ms")})", st.getDouble("first_frame_from_nav_ms") >= 10_000.0)
        } finally {
            ClarityCameras.current = null
            harness.stop()
        }
    }
}
