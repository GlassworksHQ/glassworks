/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.CoverTiltPositionSlider
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.LEGACY_TILT_SLATS
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.modernTiltSlats
import dev.glassworks.engine.vitro.cards.normalizeFavoritePositions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileCoverValveFeaturesTest {
    private data class ServiceCall(val domain: String, val service: String, val data: JSONObject?)

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun featureView(tile: View, type: String): View =
        all(tile).first { it.tag == "tile-feature:$type" }

    private fun mount(activity: Activity, vararg views: View, widthPx: Int = 360) {
        val root = FrameLayout(activity)
        for (v in views) root.addView(v, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)
        root.measure(
            MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(800, MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, widthPx, root.measuredHeight)
        ShadowLooper.idleMainLooper()
    }

    private fun newSession(
        store: EntityStore,
        calls: MutableList<ServiceCall>,
        haVersion: String = "2026.12.0",
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
        subscribeWs: (JSONObject, (JSONObject) -> Unit, (JSONObject?) -> Unit) -> () -> Unit = { _, _, _ -> {} },
    ): VitroSession = testSession(
        store = store,
        haConfig = { JSONObject().put("version", haVersion) },
        callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
        callServiceThen = { d, s, data, _, done ->
            calls += ServiceCall(d, s, data)
            done(true)
        },
        callWs = callWs,
        subscribeWs = subscribeWs,
    )

    private fun tile(activity: Activity, store: EntityStore, session: VitroSession, json: String): TileCardView {
        val ctx: VitroCardContext = testContext(activity, store, session = session)
        return TileCardView(ctx, LovelaceParser.parseCard(JSONObject(json)))
    }

    @Test
    fun anOpenGarageDoorWithoutStopHasItsOpenButtonOffFrom202701() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("cover.garage", "open", mapOf("supported_features" to 3)))
            putLocal(EntityState("cover.shade", "open", mapOf("supported_features" to 11)))
        }
        for ((version, garage) in listOf("2026.11.3" to false, "2026.12.4" to true, "2027.1.0" to false)) {
            for ((id, can) in listOf("cover.garage" to garage, "cover.shade" to (version != "2026.11.3"))) {
                val calls = mutableListOf<ServiceCall>()
                val session = newSession(store, calls, version)
                val t = tile(activity, store, session, """{"type":"tile","entity":"$id","features":[{"type":"cover-open-close"}]}""")
                val row = dev.glassworks.engine.vitro.cards.EntitiesCardView(testContext(activity, store, session = session),
                    LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["$id"]}""")))
                mount(activity, t, row)
                for (v in listOf(t, row)) {
                    val open = all(v).single { it.isShown && it.contentDescription?.toString() == HaText.ui("ui.card.cover.open_cover") }
                    assertEquals("$version $id ${v.javaClass.simpleName}", can, open.isEnabled)
                    open.performClick()
                }
                assertEquals("$version $id", if (can) listOf("open_cover", "open_cover") else emptyList<String>(), calls.map { it.service })
            }
        }
    }

    @Test
    fun wrongDomainIsHiddenForEveryCoverAndValveFeature() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("lock.front", "locked", mapOf("supported_features" to 255)))
            putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 255, "current_position" to 50)))
            putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 255, "current_position" to 50, "current_tilt_position" to 50)))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        val coverFeatures = listOf("cover-tilt", "cover-tilt-position", "cover-position-favorite", "cover-tilt-favorite")
        val valveFeatures = listOf("valve-open-close", "valve-position", "valve-position-favorite")

        for (feature in coverFeatures) {
            for (wrong in listOf("lock.front", "valve.main")) {
                val t = tile(activity, store, session, """{"type":"tile","entity":"$wrong","features":[{"type":"$feature"}]}""")
                assertEquals("$feature must hide on $wrong", View.GONE, featureView(t, feature).visibility)
            }
        }
        for (feature in valveFeatures) {
            for (wrong in listOf("lock.front", "cover.blinds")) {
                val t = tile(activity, store, session, """{"type":"tile","entity":"$wrong","features":[{"type":"$feature"}]}""")
                assertEquals("$feature must hide on $wrong", View.GONE, featureView(t, feature).visibility)
            }
        }
        assertTrue("no service calls fired during wrong-domain bind", calls.isEmpty())
    }

    @Test
    fun coverTiltButtonsRespectFeatureBitsServiceCallsAndReleaseGate() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()

        // STOP_TILT alone (64) without OPEN_TILT (16) or CLOSE_TILT (32) hides the feature.
        store.putLocal(EntityState("cover.stop_only", "open", mapOf("supported_features" to 64)))
        val session12 = newSession(store, calls, haVersion = "2026.12.0")
        val stopOnly = tile(activity, store, session12, """{"type":"tile","entity":"cover.stop_only","features":[{"type":"cover-tilt"}]}""")
        assertEquals(View.GONE, featureView(stopOnly, "cover-tilt").visibility)

        // All three tilt buttons enabled at tilt 50 (default open=100, closed=[0]).
        store.putLocal(
            EntityState(
                "cover.slats",
                "open",
                mapOf("supported_features" to (16 or 32 or 64), "current_tilt_position" to 50),
            ),
        )
        val t12 = tile(activity, store, session12, """{"type":"tile","entity":"cover.slats","features":[{"type":"cover-tilt"}]}""")
        val group = featureView(t12, "cover-tilt") as ButtonGroup
        assertEquals(View.VISIBLE, group.visibility)
        assertEquals(3, group.childCount)
        group.getChildAt(0).performClick()
        group.getChildAt(1).performClick()
        group.getChildAt(2).performClick()
        assertEquals(
            listOf("open_cover_tilt", "stop_cover_tilt", "close_cover_tilt"),
            calls.map { it.service },
        )
        assertTrue(calls.all { it.domain == "cover" && it.data?.optString("entity_id") == "cover.slats" })

        // Custom open_tilt_position = 50: 2026.12 disables Open Tilt at 50, while 2026.11 keeps it enabled.
        store.putLocal(
            EntityState(
                "cover.custom_tilt",
                "open",
                mapOf(
                    "supported_features" to (16 or 32),
                    "current_tilt_position" to 50,
                    "open_tilt_position" to 50,
                    "closed_tilt_positions" to listOf(0, 100),
                ),
            ),
        )
        val tCustom12 = tile(activity, store, session12, """{"type":"tile","entity":"cover.custom_tilt","features":[{"type":"cover-tilt"}]}""")
        val group12 = featureView(tCustom12, "cover-tilt") as ButtonGroup
        assertFalse("2026.12 disables open tilt at custom open_tilt_position", group12.getChildAt(0).isEnabled)
        assertTrue(group12.getChildAt(1).isEnabled)

        val session11 = newSession(store, calls, haVersion = "2026.11.3")
        val tCustom11 = tile(activity, store, session11, """{"type":"tile","entity":"cover.custom_tilt","features":[{"type":"cover-tilt"}]}""")
        val group11 = featureView(tCustom11, "cover-tilt") as ButtonGroup
        assertTrue("2026.11 keeps open tilt enabled at 50", group11.getChildAt(0).isEnabled)

        // Unavailable disables all buttons and sends nothing.
        calls.clear()
        store.putLocal(EntityState("cover.slats", "unavailable", mapOf("supported_features" to (16 or 32 or 64))))
        ShadowLooper.idleMainLooper()
        for (i in 0 until group.childCount) {
            assertFalse(group.getChildAt(i).isEnabled)
            group.getChildAt(i).performClick()
        }
        assertTrue(calls.isEmpty())
    }

    @Test
    fun coverTiltPositionHandlesNullTextCommitAndGradientVersions() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        store.putLocal(EntityState("cover.venetian", "open", mapOf("supported_features" to 128, "current_tilt_position" to 42)))
        val t = tile(activity, store, session, """{"type":"tile","entity":"cover.venetian","features":[{"type":"cover-tilt-position"}]}""")
        val slider = featureView(t, "cover-tilt-position") as CoverTiltPositionSlider
        assertEquals(View.VISIBLE, slider.visibility)
        assertEquals(42, slider.displayedPosition)
        assertTrue(calls.isEmpty())

        // Keyboard step (ha-control-slider: ArrowRight increases value in LTR regardless of `inverted`).
        slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(1, calls.size)
        assertEquals("cover", calls[0].domain)
        assertEquals("set_cover_tilt_position", calls[0].service)
        assertEquals("cover.venetian", calls[0].data?.optString("entity_id"))
        assertEquals(43, calls[0].data?.optInt("tilt_position"))

        // Null attribute -> 0, sends nothing by itself.
        calls.clear()
        store.putLocal(EntityState("cover.venetian", "open", mapOf("supported_features" to 128, "current_tilt_position" to null)))
        ShadowLooper.idleMainLooper()
        assertEquals(0, slider.displayedPosition)
        assertTrue(calls.isEmpty())

        // Numeric text -> parsed and rounded, sends nothing by itself.
        store.putLocal(EntityState("cover.venetian", "open", mapOf("supported_features" to 128, "current_tilt_position" to "65")))
        ShadowLooper.idleMainLooper()
        assertEquals(65, slider.displayedPosition)
        assertTrue(calls.isEmpty())

        // Non-numeric text -> null displayed position, sends nothing by itself.
        store.putLocal(EntityState("cover.venetian", "open", mapOf("supported_features" to 128, "current_tilt_position" to "invalid")))
        ShadowLooper.idleMainLooper()
        assertNull(slider.displayedPosition)
        assertTrue(calls.isEmpty())

        // 2026.12 modernTiltSlats narrows around open_tilt_position = 50, unlike LEGACY_TILT_SLATS.
        val midOpen = EntityState(
            "cover.venetian",
            "open",
            mapOf("supported_features" to 128, "open_tilt_position" to 50),
        )
        val modern = modernTiltSlats(midOpen)
        val midWidth = modern[12 * 2 + 1] - modern[12 * 2]
        val endWidth = modern[23 * 2 + 1] - modern[23 * 2]
        assertTrue("modern tilt slats are narrowest near open_tilt_position=50", midWidth < endWidth)
        val legacyMidWidth = LEGACY_TILT_SLATS[12 * 2 + 1] - LEGACY_TILT_SLATS[12 * 2]
        val legacyEndWidth = LEGACY_TILT_SLATS[23 * 2 + 1] - LEGACY_TILT_SLATS[23 * 2]
        assertTrue("legacy tilt slats grow monotonically", legacyMidWidth < legacyEndWidth)
    }

    @Test
    fun favoriteFeaturesShareOneRegistryReadAndFollowUpdatesAcrossTiles() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "cover.shade",
                    "open",
                    mapOf("supported_features" to (4 or 128), "current_position" to 25, "current_tilt_position" to 75),
                ),
            )
            putLocal(
                EntityState(
                    "valve.water",
                    "open",
                    mapOf("supported_features" to 4, "current_position" to null),
                ),
            )
        }
        val calls = mutableListOf<ServiceCall>()
        val wsGets = mutableListOf<String>()
        val pendingGets = mutableListOf<Pair<String, (Boolean, Any?, JSONObject?) -> Unit>>()
        var eventSubCount = 0
        var eventUnsubCount = 0
        var emitRegistryEvent: ((JSONObject) -> Unit)? = null

        val session = newSession(
            store = store,
            calls = calls,
            callWs = { msg, done ->
                if (msg.optString("type") == "config/entity_registry/get") {
                    val id = msg.optString("entity_id")
                    wsGets += id
                    pendingGets += id to done
                } else {
                    done(false, null, null)
                }
            },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("type") == "subscribe_events" && msg.optString("event_type") == "entity_registry_updated") {
                    eventSubCount++
                    emitRegistryEvent = onEvent
                    ({ eventUnsubCount++ })
                } else {
                    ({ })
                }
            },
        )

        val tile1 = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"cover.shade","features":[{"type":"cover-position-favorite"},{"type":"cover-tilt-favorite"}]}""",
        )
        val tile2 = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"cover.shade","features":[{"type":"cover-position-favorite"}]}""",
        )
        val valveTile = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"valve.water","features":[{"type":"valve-position-favorite"}]}""",
        )
        mount(activity, tile1, tile2, valveTile, widthPx = 360)

        // Two tiles + three cover features on cover.shade issue ONLY ONE get, and ONLY ONE event subscription for the session.
        assertEquals(listOf("cover.shade", "valve.water"), wsGets)
        assertEquals(1, eventSubCount)

        // Before registry answers, default favorites [0%, 25%, 75%, 100%] render.
        fun labelsOf(view: View): List<String> =
            all(view).filterIsInstance<TextView>().map { it.text.toString() }

        val pos1 = featureView(tile1, "cover-position-favorite")
        val tilt1 = featureView(tile1, "cover-tilt-favorite")
        val pos2 = featureView(tile2, "cover-position-favorite")
        val vPos = featureView(valveTile, "valve-position-favorite")
        assertEquals(listOf("0%", "25%", "75%", "100%"), labelsOf(pos1))
        assertEquals(listOf("0%", "25%", "75%", "100%"), labelsOf(tilt1))
        assertEquals(listOf("0%", "25%", "75%", "100%"), labelsOf(vPos))

        // Deliver registry entries for both entities.
        val coverEntry = JSONObject().put(
            "options",
            JSONObject().put(
                "cover",
                JSONObject()
                    .put("favorite_positions", JSONArray(listOf(10, 50, 90)))
                    .put("favorite_tilt_positions", JSONArray(listOf(0, 50, 100))),
            ),
        )
        val valveEntry = JSONObject().put(
            "options",
            JSONObject().put(
                "valve",
                JSONObject().put("favorite_positions", JSONArray(listOf(0, 40, 100))),
            ),
        )
        pendingGets.first { it.first == "cover.shade" }.second(true, coverEntry, null)
        pendingGets.first { it.first == "valve.water" }.second(true, valveEntry, null)
        pendingGets.clear()
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("10%", "50%", "90%"), labelsOf(pos1))
        assertEquals(listOf("10%", "50%", "90%"), labelsOf(pos2))
        assertEquals(listOf("0%", "50%", "100%"), labelsOf(tilt1))
        assertEquals(listOf("0%", "40%", "100%"), labelsOf(vPos))

        // Tapping favorite buttons sends exact service payloads.
        val pos1Select = all(pos1).filterIsInstance<HaControlSelect>().first()
        val tilt1Select = all(tilt1).filterIsInstance<HaControlSelect>().first()
        val vPosSelect = all(vPos).filterIsInstance<HaControlSelect>().first()
        pos1Select.getChildAt(1).performClick() // 50%
        tilt1Select.getChildAt(2).performClick() // 100%
        vPosSelect.getChildAt(1).performClick() // 40%
        assertEquals(3, calls.size)
        assertEquals("cover", calls[0].domain)
        assertEquals("set_cover_position", calls[0].service)
        assertEquals(50, calls[0].data?.optInt("position"))
        assertEquals("cover", calls[1].domain)
        assertEquals("set_cover_tilt_position", calls[1].service)
        assertEquals(100, calls[1].data?.optInt("tilt_position"))
        assertEquals("valve", calls[2].domain)
        assertEquals("set_valve_position", calls[2].service)
        assertEquals(40, calls[2].data?.optInt("position"))

        // Tapping already-current position sends nothing.
        calls.clear()
        store.putLocal(EntityState("cover.shade", "open", mapOf("supported_features" to (4 or 128), "current_position" to 50)))
        ShadowLooper.idleMainLooper()
        pos1Select.getChildAt(1).performClick()
        assertTrue("tapping current favorite sends nothing", calls.isEmpty())

        // entity_registry_updated refetches cover.shade ONCE and updates both tiles.
        wsGets.clear()
        emitRegistryEvent?.invoke(
            JSONObject().put("data", JSONObject().put("action", "update").put("entity_id", "cover.shade")),
        )
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("cover.shade"), wsGets)
        pendingGets.single().second(
            true,
            JSONObject().put("options", JSONObject().put("cover", JSONObject().put("favorite_positions", JSONArray(listOf(20, 80))))),
            null,
        )
        pendingGets.clear()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("20%", "80%"), labelsOf(pos1))
        assertEquals(listOf("20%", "80%"), labelsOf(pos2))

        // Removing the registry entry falls back to defaults without refetching.
        wsGets.clear()
        emitRegistryEvent?.invoke(
            JSONObject().put("data", JSONObject().put("action", "remove").put("entity_id", "cover.shade")),
        )
        ShadowLooper.idleMainLooper()
        assertTrue(wsGets.isEmpty())
        assertEquals(listOf("0%", "25%", "75%", "100%"), labelsOf(pos1))

        // Detaching all tiles tears down the session event subscription.
        (tile1.parent as ViewGroup).removeAllViews()
        ShadowLooper.idleMainLooper()
        assertEquals(1, eventUnsubCount)

        // Normalization edge cases.
        assertEquals(listOf(0.0, 25.0, 100.0), normalizeFavoritePositions(listOf(-5, "25", "bad", 25, 150, 100)))
    }

    @Test
    fun valveOpenCloseSwitchAndUncertainButtonGroupMatchHa() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // STOP alone (8) hides valve-open-close.
        store.putLocal(EntityState("valve.stop_only", "open", mapOf("supported_features" to 8)))
        val stopOnly = tile(activity, store, session, """{"type":"tile","entity":"valve.stop_only","features":[{"type":"valve-open-close"}]}""")
        assertEquals(View.GONE, featureView(stopOnly, "valve-open-close").visibility)

        // Known state -> switch mode.
        store.putLocal(EntityState("valve.garden", "closed", mapOf("supported_features" to (1 or 2 or 8))))
        val t = tile(activity, store, session, """{"type":"tile","entity":"valve.garden","features":[{"type":"valve-open-close"}]}""")
        val holder = featureView(t, "valve-open-close") as FrameLayout
        val switchBar = holder.getChildAt(0)
        val buttonRow = holder.getChildAt(1) as ViewGroup
        assertEquals(View.VISIBLE, switchBar.visibility)
        assertEquals(View.GONE, buttonRow.visibility)
        switchBar.performClick()
        assertEquals(1, calls.size)
        assertEquals("valve", calls[0].domain)
        assertEquals("open_valve", calls[0].service)
        assertEquals("valve.garden", calls[0].data?.optString("entity_id"))

        // Switch toggles back to close_valve when open.
        calls.clear()
        store.putLocal(EntityState("valve.garden", "open", mapOf("supported_features" to (1 or 2 or 8))))
        ShadowLooper.idleMainLooper()
        switchBar.performClick()
        assertEquals(1, calls.size)
        assertEquals("close_valve", calls[0].service)

        // Unknown state -> button group in Close, Stop, Open order.
        calls.clear()
        store.putLocal(EntityState("valve.garden", "unknown", mapOf("supported_features" to (1 or 2 or 8))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, switchBar.visibility)
        assertEquals(View.VISIBLE, buttonRow.visibility)
        buttonRow.getChildAt(0).performClick() // close
        buttonRow.getChildAt(1).performClick() // stop
        buttonRow.getChildAt(2).performClick() // open
        assertEquals(listOf("close_valve", "stop_valve", "open_valve"), calls.map { it.service })

        // Assumed state -> button group stays visible even while open, with all buttons enabled.
        calls.clear()
        store.putLocal(
            EntityState(
                "valve.garden",
                "open",
                mapOf("supported_features" to (1 or 2 or 8), "assumed_state" to true),
            ),
        )
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, buttonRow.visibility)
        assertTrue(buttonRow.getChildAt(0).isEnabled)
        assertTrue(buttonRow.getChildAt(2).isEnabled)

        // Unavailable -> switch disabled, sends nothing.
        calls.clear()
        store.putLocal(EntityState("valve.garden", "unavailable", mapOf("supported_features" to (1 or 2))))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, switchBar.visibility)
        assertFalse(switchBar.isEnabled)
        switchBar.performClick()
        assertTrue(calls.isEmpty())
    }

    @Test
    fun valvePositionSliderHandlesNullTextClosedAndServiceCall() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to 60)))
        val t = tile(activity, store, session, """{"type":"tile","entity":"valve.main","features":[{"type":"valve-position"}]}""")
        val slider = featureView(t, "valve-position") as HaHorizontalSliderView
        assertEquals(View.VISIBLE, slider.visibility)
        assertEquals(0.60f, slider.value, 0.01f)
        assertTrue(calls.isEmpty())

        // Closed valve displays 0 even if current_position attribute is stale.
        store.putLocal(EntityState("valve.main", "closed", mapOf("supported_features" to 4, "current_position" to 60)))
        ShadowLooper.idleMainLooper()
        assertEquals(0f, slider.value, 0.01f)
        assertTrue(calls.isEmpty())

        // Null and non-numeric text positions display 0 and send nothing by themselves.
        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to null)))
        ShadowLooper.idleMainLooper()
        assertEquals(0f, slider.value, 0.01f)
        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to "40")))
        ShadowLooper.idleMainLooper()
        assertEquals(0.40f, slider.value, 0.01f)
        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to "oops")))
        ShadowLooper.idleMainLooper()
        assertEquals(0f, slider.value, 0.01f)
        assertTrue(calls.isEmpty())

        // Keyboard commit sends valve.set_valve_position.
        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to 40)))
        ShadowLooper.idleMainLooper()
        slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(1, calls.size)
        assertEquals("valve", calls[0].domain)
        assertEquals("set_valve_position", calls[0].service)
        assertEquals("valve.main", calls[0].data?.optString("entity_id"))
        assertEquals(41, calls[0].data?.optInt("position"))
    }

    @After
    fun tearDown() {
        HaLocale.reset()
    }

    private fun swipe(
        view: View,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        durationMs: Long,
        cancel: Boolean = false,
        onBeforeUp: (() -> Unit)? = null,
    ) {
        val t0 = 100L
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x0, y0, 0)
        view.dispatchTouchEvent(down)
        down.recycle()
        val steps = 4
        for (i in 1..steps) {
            val f = i.toFloat() / steps
            val t = t0 + (durationMs * f).toLong()
            val mv = MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, 0)
            view.dispatchTouchEvent(mv)
            mv.recycle()
        }
        onBeforeUp?.invoke()
        val up = MotionEvent.obtain(t0, t0 + durationMs, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x1, y1, 0)
        view.dispatchTouchEvent(up)
        up.recycle()
    }

    @Test
    fun valveSwitchSwipesFollowDirectionInLtrAndRtlAndRevertOnRefusal() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )

        fun mountValve(state: String, rtl: Boolean = false): View {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            store.putLocal(EntityState("valve.main", state, mapOf("supported_features" to (1 or 2))))
            val t = tile(activity, store, session, """{"type":"tile","entity":"valve.main","features":[{"type":"valve-open-close"}]}""")
            mount(activity, t, widthPx = 360)
            return (featureView(t, "valve-open-close") as FrameLayout).getChildAt(0)
        }

        // Closed: swipe left MUST send close_valve (not open_valve); swipe right sends open_valve.
        val swClosed = mountValve("closed")
        swipe(swClosed, 220f, 20f, 120f, 20f, durationMs = 40L)
        assertEquals(listOf("close_valve"), calls.map { it.service })
        calls.clear()
        swipe(mountValve("closed"), 120f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("open_valve"), calls.map { it.service })

        // Open: swipe right MUST send open_valve (not close_valve); swipe left sends close_valve.
        calls.clear()
        swipe(mountValve("open"), 120f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("open_valve"), calls.map { it.service })
        calls.clear()
        swipe(mountValve("open"), 220f, 20f, 120f, 20f, durationMs = 40L)
        assertEquals(listOf("close_valve"), calls.map { it.service })

        // Slow drag and vertical drag send nothing.
        calls.clear()
        val swDrag = mountValve("closed")
        swipe(swDrag, 120f, 20f, 220f, 20f, durationMs = 500L)
        swipe(swDrag, 160f, 5f, 160f, 65f, durationMs = 40L)
        assertTrue("slow and vertical drags must send nothing: $calls", calls.isEmpty())

        // RTL: swipe left opens, swipe right closes.
        calls.clear()
        swipe(mountValve("closed", rtl = true), 220f, 20f, 120f, 20f, durationMs = 40L)
        assertEquals(listOf("open_valve"), calls.map { it.service })
        calls.clear()
        swipe(mountValve("open", rtl = true), 120f, 20f, 220f, 20f, durationMs = 40L)
        assertEquals(listOf("close_valve"), calls.map { it.service })

        // Refused close_valve reverts switch back to open, and an older refusal is ignored.
        calls.clear()
        replies.clear()
        val swRefuse = mountValve("open")
        swRefuse.performClick() // 1st call: close_valve
        assertEquals(listOf("close_valve"), calls.map { it.service })
        assertEquals("valve switch must use callServiceThen for refusal revert", 1, replies.size)
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        // Reverted back to open, so the next tap sends close_valve again (not open_valve).
        calls.clear()
        swRefuse.performClick() // 2nd call: close_valve (optimistically closed)
        swRefuse.performClick() // 3rd call: open_valve (optimistically open)
        swRefuse.performClick() // 4th call: close_valve (optimistically closed while store is still open)
        assertEquals(listOf("close_valve", "open_valve", "close_valve"), calls.map { it.service })
        replies[0](false) // Stale refusal of 2nd call must NOT revert switch to store's "open".
        ShadowLooper.idleMainLooper()
        calls.clear()
        swRefuse.performClick() // Still closed from 4th call, so toggles to open_valve.
        assertEquals(listOf("open_valve"), calls.map { it.service })

        // Valve state changes mid-press (unavailable, unknown, or flipped to open) must drop the tap.
        for (midState in listOf("unavailable", "unknown", "open")) {
            calls.clear()
            val swMid = mountValve("closed")
            swipe(swMid, 160f, 20f, 162f, 20f, durationMs = 30L, onBeforeUp = {
                store.putLocal(EntityState("valve.main", midState, mapOf("supported_features" to (1 or 2))))
                ShadowLooper.idleMainLooper()
            })
            assertTrue("mid-press -> $midState must send nothing: $calls", calls.isEmpty())
        }
    }

    @Test
    fun favoritesMeasureNonZeroWhenNarrowResizeAcrossStepsAndNormalizeNull() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("cover.shade", "open", mapOf("supported_features" to 4, "current_position" to 25)))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)
        val t = tile(activity, store, session, """{"type":"tile","entity":"cover.shade","features":[{"type":"cover-position-favorite"}]}""")
        val root = FrameLayout(activity)
        root.addView(t, FrameLayout.LayoutParams(124, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(root)

        fun layoutAt(tileWidth: Int) {
            t.layoutParams.width = tileWidth
            root.measure(
                MeasureSpec.makeMeasureSpec(tileWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(800, MeasureSpec.AT_MOST),
            )
            root.layout(0, 0, tileWidth, root.measuredHeight)
            ShadowLooper.idleMainLooper()
        }

        // At 124 px tile width (100 px feature width), floor(100/30) = 3 options, all measured > 0.
        layoutAt(124)
        val select = all(t).filterIsInstance<HaControlSelect>().first()
        assertEquals(3, select.childCount)
        for (i in 0 until select.childCount) {
            val opt = select.getChildAt(i)
            assertTrue("option $i width must be > 0 at 100 CSS px (was ${opt.width})", opt.width > 0)
            assertTrue("option $i height must be > 0 at 100 CSS px (was ${opt.height})", opt.height > 0)
        }
        val pctLabel = all(select).filterIsInstance<TextView>().first()
        assertEquals("favorite labels stay on one line", 1, pctLabel.maxLines)
        assertNull("favorite labels clip without ellipsis", pctLabel.ellipsize)

        // Growing past 120 px shows all 4 options, all measured > 0.
        layoutAt(160)
        assertEquals(4, select.childCount)
        for (i in 0 until select.childCount) {
            assertTrue("option $i width > 0 after growing", select.getChildAt(i).width > 0)
        }

        // Shrinking below 90 px shows 2 options, all measured > 0.
        layoutAt(104)
        assertEquals(2, select.childCount)
        for (i in 0 until select.childCount) {
            assertTrue("option $i width > 0 after shrinking", select.getChildAt(i).width > 0)
        }

        // JS Number(null) === 0 inside favorite_positions.
        assertEquals(listOf(0.0, 50.0), normalizeFavoritePositions(listOf(null, 50)))
    }

    @Test fun aStalledCoverStreamOffersWorkingDefaultsThenTheSavedPositions() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("cover.shade", "open", mapOf("supported_features" to 4, "current_position" to 50)))
        }
        val calls = mutableListOf<ServiceCall>()
        lateinit var entries: (JSONObject) -> Unit
        val session = newSession(store, calls, "2027.1.0b0", subscribeWs = { msg, event, _ ->
            if (msg.optString("type") == "config/entity_registry/subscribe_entries") entries = event
            ({ })
        })
        val tile = tile(activity, store, session, """{"type":"tile","entity":"cover.shade","features":[{"type":"cover-position-favorite"}]}""")
        mount(activity, tile, widthPx = 360)
        val holder = featureView(tile, "cover-position-favorite")
        assertTrue(holder.height > 0)
        assertEquals(View.INVISIBLE, holder.visibility)
        assertTrue(all(holder).filterIsInstance<TextView>().isEmpty())
        ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS)
        assertEquals(View.VISIBLE, holder.visibility)
        assertEquals(listOf("0%", "25%", "75%", "100%"), all(holder).filterIsInstance<TextView>().map { it.text.toString() })
        all(holder).filterIsInstance<HaControlSelect>().single().getChildAt(3).performClick()
        val call = calls.single()
        assertEquals("cover", call.domain)
        assertEquals("set_cover_position", call.service)
        assertEquals("cover.shade", call.data!!.getString("entity_id"))
        assertEquals(100, call.data.getInt("position"))
        entries(JSONObject("""{"cover.shade":{"options":{"cover":{"favorite_positions":[60]}}}}"""))
        ShadowLooper.idleMainLooper()
        assertEquals(View.VISIBLE, holder.visibility)
        assertEquals(listOf("60%"), all(holder).filterIsInstance<TextView>().map { it.text.toString() })
        assertEquals(1, calls.size)
    }

    @Test
    fun favoritesRegistryEmptyPopulatedFailureAndReconnectUpdateVisibilityWithoutStateChange() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("cover.shade", "open", mapOf("supported_features" to 4, "current_position" to 50)))
        }
        val calls = mutableListOf<ServiceCall>()
        val pendingGets = mutableListOf<(Boolean, Any?, JSONObject?) -> Unit>()
        var emitEvent: ((JSONObject) -> Unit)? = null
        val connListeners = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callWs = { msg, done ->
                if (msg.optString("type") == "config/entity_registry/get") pendingGets += done
            },
            subscribeWs = { msg, onEvent, _ ->
                if (msg.optString("event_type") == "entity_registry_updated") emitEvent = onEvent
                ({})
            },
            watchConnection = { cb -> connListeners += cb; ({}) },
        )
        val t = tile(activity, store, session, """{"type":"tile","entity":"cover.shade","features":[{"type":"cover-position-favorite"}]}""")
        mount(activity, t, widthPx = 360)
        val holder = featureView(t, "cover-position-favorite")
        val rootCol = holder.parent as ViewGroup
        assertEquals(View.VISIBLE, holder.visibility)
        assertEquals(0, rootCol.paddingBottom)

        // Registry returns empty list -> row hides and tile bottom padding updates without any state change.
        pendingGets.removeAt(0)(
            true,
            JSONObject().put("options", JSONObject().put("cover", JSONObject().put("favorite_positions", JSONArray()))),
            null,
        )
        ShadowLooper.idleMainLooper()
        assertEquals("empty favorites must hide feature holder", View.GONE, holder.visibility)
        assertTrue("hiding only feature must restore empty-features bottom padding", rootCol.paddingBottom > 0)

        // Registry update adds favorites -> row reappears and padding clears without any state change.
        emitEvent?.invoke(JSONObject().put("data", JSONObject().put("action", "update").put("entity_id", "cover.shade")))
        ShadowLooper.idleMainLooper()
        pendingGets.removeAt(0)(
            true,
            JSONObject().put("options", JSONObject().put("cover", JSONObject().put("favorite_positions", JSONArray(listOf(25, 75))))),
            null,
        )
        ShadowLooper.idleMainLooper()
        assertEquals("non-empty favorites must show feature holder again", View.VISIBLE, holder.visibility)
        assertEquals(0, rootCol.paddingBottom)

        // Reconnect refetches; a failed read falls back to defaults.
        connListeners.forEach { it(true) }
        ShadowLooper.idleMainLooper()
        assertEquals(1, pendingGets.size)
        pendingGets.removeAt(0)(false, null, JSONObject().put("code", "not_found"))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("0%", "25%", "75%", "100%"), all(holder).filterIsInstance<TextView>().map { it.text.toString() })
    }

    @Test
    fun unknownValvePositionDragKeepsOpenCloseButtons() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("valve.main", "unknown", mapOf("supported_features" to (1 or 2 or 4 or 8))))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"valve.main","features":[{"type":"valve-open-close"},{"type":"valve-position"}]}""",
        )
        mount(activity, t, widthPx = 360)
        val openClose = featureView(t, "valve-open-close") as FrameLayout
        val slider = featureView(t, "valve-position") as HaHorizontalSliderView
        assertEquals(View.VISIBLE, openClose.getChildAt(1).visibility)

        // Dragging valve-position above 0 must NOT propose "opening" from unknown (which would replace buttons with switch).
        swipe(slider, slider.width * 0.5f, 20f, slider.width * 0.5f, 20f, durationMs = 30L)
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertEquals("set_valve_position", calls[0].service)
        assertEquals("unknown valve must stay in button mode after position drag", View.VISIBLE, openClose.getChildAt(1).visibility)
        assertEquals(View.GONE, openClose.getChildAt(0).visibility)
    }

    @Test
    fun coverTiltSliderHandlesTextArrowDragCancelMidDragStateRefusalAndRtl() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )

        // Text tilt position: arrow key and TalkBack scroll send nothing (HA gets NaN).
        store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 128, "current_tilt_position" to "tilt")))
        val t = tile(activity, store, session, """{"type":"tile","entity":"cover.blinds","features":[{"type":"cover-tilt-position"}]}""")
        mount(activity, t, widthPx = 360)
        val slider = featureView(t, "cover-tilt-position") as CoverTiltPositionSlider
        assertNull(slider.displayedPosition)
        slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertFalse(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertFalse(slider.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
        assertTrue("arrow key and TalkBack scroll on text tilt position must send nothing: $calls", calls.isEmpty())

        // Drag + cancel restores bound value and sends nothing.
        store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 128, "current_tilt_position" to 40)))
        ShadowLooper.idleMainLooper()
        swipe(slider, 200f, 20f, 50f, 20f, durationMs = 40L, cancel = true)
        assertTrue("cancelled drag sends nothing", calls.isEmpty())
        assertEquals(40, slider.displayedPosition)

        // State change mid-drag does not overwrite dragged position; drop commits dragged value, and refusal reverts.
        swipe(slider, 200f, 20f, 0f, 20f, durationMs = 40L, onBeforeUp = {
            store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 128, "current_tilt_position" to 20)))
            ShadowLooper.idleMainLooper()
        })
        assertEquals(1, calls.size)
        assertEquals(100, calls[0].data?.optInt("tilt_position")) // inverted in LTR: left edge = 100
        replies.removeAt(0)(false)
        ShadowLooper.idleMainLooper()
        assertEquals(20, slider.displayedPosition)

        // RTL: inverted XOR rtl = not visually inverted, so left edge is 0 and right edge is 100.
        calls.clear()
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val rtlTile = tile(activity, store, session, """{"type":"tile","entity":"cover.blinds","features":[{"type":"cover-tilt-position"}]}""")
        mount(activity, rtlTile, widthPx = 360)
        val rtlSlider = featureView(rtlTile, "cover-tilt-position") as CoverTiltPositionSlider
        swipe(rtlSlider, 150f, 20f, 0f, 20f, durationMs = 40L)
        assertEquals(1, calls.size)
        assertEquals(0, calls[0].data?.optInt("tilt_position"))
    }

    @Test
    fun slidesInsideCoverValveAndFavoriteButtonsSendNothing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // 1. cover-tilt buttons: 50 px horizontal slide inside Open Tilt button sends nothing.
        store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to (16 or 32 or 64), "current_tilt_position" to 50)))
        val tiltTile = tile(activity, store, session, """{"type":"tile","entity":"cover.blinds","features":[{"type":"cover-tilt"}]}""")
        mount(activity, tiltTile, widthPx = 360)
        val tiltBtn = (featureView(tiltTile, "cover-tilt") as ButtonGroup).getChildAt(0)
        swipe(tiltBtn, 10f, 20f, 60f, 20f, durationMs = 60L)
        ShadowLooper.idleMainLooper()
        assertTrue("50 px slide inside cover-tilt button must send nothing: $calls", calls.isEmpty())
        swipe(tiltBtn, 30f, 20f, 32f, 20f, durationMs = 30L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("open_cover_tilt"), calls.map { it.service })

        // 2. valve-open-close uncertain buttons: 50 px horizontal slide inside Open button sends nothing.
        calls.clear()
        store.putLocal(EntityState("valve.main", "unknown", mapOf("supported_features" to (1 or 2 or 8))))
        val valveTile = tile(activity, store, session, """{"type":"tile","entity":"valve.main","features":[{"type":"valve-open-close"}]}""")
        mount(activity, valveTile, widthPx = 360)
        val valveOpenBtn = ((featureView(valveTile, "valve-open-close") as FrameLayout).getChildAt(1) as ViewGroup).getChildAt(2)
        swipe(valveOpenBtn, 10f, 20f, 60f, 20f, durationMs = 60L)
        ShadowLooper.idleMainLooper()
        assertTrue("50 px slide inside valve-open-close button must send nothing: $calls", calls.isEmpty())
        swipe(valveOpenBtn, 30f, 20f, 32f, 20f, durationMs = 30L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("open_valve"), calls.map { it.service })

        // 3. cover-position-favorite "100%" button: 50 px horizontal slide sends nothing.
        calls.clear()
        store.putLocal(EntityState("cover.garage", "closed", mapOf("supported_features" to 4, "current_position" to 0)))
        val favTile = tile(activity, store, session, """{"type":"tile","entity":"cover.garage","features":[{"type":"cover-position-favorite"}]}""")
        mount(activity, favTile, widthPx = 360)
        val fav100 = all(favTile).filterIsInstance<HaControlSelect>().first().getChildAt(3)
        swipe(fav100, 10f, 20f, 60f, 20f, durationMs = 60L)
        ShadowLooper.idleMainLooper()
        assertTrue("50 px slide inside favorite 100% button must send nothing: $calls", calls.isEmpty())
        swipe(fav100, 30f, 20f, 32f, 20f, durationMs = 30L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("set_cover_position"), calls.map { it.service })

        // 4. cover-open-close buttons (on main too): 50 px horizontal slide inside Open button sends nothing.
        calls.clear()
        store.putLocal(EntityState("cover.door", "closed", mapOf("supported_features" to (1 or 2 or 8), "current_position" to 0)))
        val ocTile = tile(activity, store, session, """{"type":"tile","entity":"cover.door","features":[{"type":"cover-open-close"}]}""")
        mount(activity, ocTile, widthPx = 360)
        val openCoverBtn = (featureView(ocTile, "cover-open-close") as ViewGroup).getChildAt(0)
        swipe(openCoverBtn, 10f, 20f, 60f, 20f, durationMs = 60L)
        ShadowLooper.idleMainLooper()
        assertTrue("50 px slide inside cover-open-close button must send nothing: $calls", calls.isEmpty())
        swipe(openCoverBtn, 30f, 20f, 32f, 20f, durationMs = 30L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("open_cover"), calls.map { it.service })
    }

    @Test
    fun unknownValvePositionDragDoesNotProposePositionOrDisableOpenClose() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("valve.main", "unknown", mapOf("supported_features" to (1 or 2 or 4 or 8))))
        }
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)
        val t = tile(
            activity,
            store,
            session,
            """{"type":"tile","entity":"valve.main","features":[{"type":"valve-open-close"},{"type":"valve-position"}]}""",
        )
        mount(activity, t, widthPx = 360)
        val buttonRow = (featureView(t, "valve-open-close") as FrameLayout).getChildAt(1) as ViewGroup
        val closeBtn = buttonRow.getChildAt(0)
        val openBtn = buttonRow.getChildAt(2)
        val slider = featureView(t, "valve-position") as HaHorizontalSliderView

        // Dragging to 100 (left edge in inverted LTR) sends 100 without proposing current_position or disabling Open.
        swipe(slider, slider.width * 0.5f, 20f, 0f, 20f, durationMs = 40L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(100), calls.map { it.data?.optInt("position") })
        assertNull("unknown valve drag must not propose current_position", store["valve.main"]?.attributes?.get("current_position"))
        assertTrue("Open button must stay enabled on unknown valve after drag to 100", openBtn.isEnabled)
        assertTrue("Close button must stay enabled on unknown valve after drag to 100", closeBtn.isEnabled)

        // Dragging to 0 (right edge in inverted LTR) sends 0 without disabling Close.
        calls.clear()
        swipe(slider, slider.width * 0.5f, 20f, slider.width.toFloat(), 20f, durationMs = 40L)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(0), calls.map { it.data?.optInt("position") })
        assertNull(store["valve.main"]?.attributes?.get("current_position"))
        assertTrue("Close button must stay enabled on unknown valve after drag to 0", closeBtn.isEnabled)
    }

    @Test
    fun favoritesQuickCancelSendsSecondTapAgainstPendingTarget() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore().apply {
            putLocal(EntityState("cover.garage", "closed", mapOf("supported_features" to 4, "current_position" to 0)))
        }
        val calls = mutableListOf<ServiceCall>()
        val replies = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { d, s, data, _ -> calls += ServiceCall(d, s, data) },
            callServiceThen = { d, s, data, _, done ->
                calls += ServiceCall(d, s, data)
                replies += done
            },
        )
        val t = tile(activity, store, session, """{"type":"tile","entity":"cover.garage","features":[{"type":"cover-position-favorite"}]}""")
        mount(activity, t, widthPx = 360)
        val select = all(t).filterIsInstance<HaControlSelect>().first()
        val btn0 = select.getChildAt(0)
        val btn100 = select.getChildAt(3)

        // Closed cover (0%) with nothing pending: tapping 0% skips; tapping 100%, 100% again while pending,
        // and quickly 0% sends all three calls.
        btn0.performClick()
        assertTrue("tapping real position 0 with nothing pending must skip", calls.isEmpty())
        btn100.performClick()
        btn100.performClick() // second tap while pending must still send (as in HA)
        btn0.performClick()
        assertEquals(listOf(100, 100, 0), calls.map { it.data?.optInt("position") })

        // Accepted call with no state update (stuck/slow motor): tapping the same favorite again still resends.
        calls.clear()
        replies.forEach { it(true) }
        replies.clear()
        ShadowLooper.idleMainLooper()
        btn0.performClick()
        assertEquals(listOf(0), calls.map { it.data?.optInt("position") })
    }

    @Test
    fun losingSupportMidDragSendsNothingForTiltValveAndFavorites() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val calls = mutableListOf<ServiceCall>()
        val session = newSession(store, calls)

        // cover-tilt-position loses SET_TILT_POSITION mid-drag -> drop sends nothing.
        store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 128, "current_tilt_position" to 40)))
        val tiltTile = tile(activity, store, session, """{"type":"tile","entity":"cover.blinds","features":[{"type":"cover-tilt-position"}]}""")
        mount(activity, tiltTile, widthPx = 360)
        val tiltSlider = featureView(tiltTile, "cover-tilt-position") as CoverTiltPositionSlider
        swipe(tiltSlider, 200f, 20f, 20f, 20f, durationMs = 40L, onBeforeUp = {
            store.putLocal(EntityState("cover.blinds", "open", mapOf("supported_features" to 0, "current_tilt_position" to 40)))
            ShadowLooper.idleMainLooper()
        })
        assertTrue("losing SET_TILT_POSITION mid-drag must send nothing: $calls", calls.isEmpty())

        // valve-position loses SET_POSITION mid-drag -> drop sends nothing.
        store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 4, "current_position" to 40)))
        val valveTile = tile(activity, store, session, """{"type":"tile","entity":"valve.main","features":[{"type":"valve-position"}]}""")
        mount(activity, valveTile, widthPx = 360)
        val valveSlider = featureView(valveTile, "valve-position") as HaHorizontalSliderView
        swipe(valveSlider, 200f, 20f, 20f, 20f, durationMs = 40L, onBeforeUp = {
            store.putLocal(EntityState("valve.main", "open", mapOf("supported_features" to 0, "current_position" to 40)))
            ShadowLooper.idleMainLooper()
        })
        assertTrue("losing SET_POSITION mid-drag must send nothing: $calls", calls.isEmpty())
    }
}
