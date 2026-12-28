/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.camera.CameraKnowledge
import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraTalkPage
import dev.glassworks.engine.vitro.cards.CameraTalkRow
import dev.glassworks.engine.vitro.cards.MORE_INFO_FONT_REBUILD_BATCH_MS
import dev.glassworks.engine.vitro.cards.MoreInfoDetails
import dev.glassworks.engine.vitro.cards.MoreInfoDetailsView
import dev.glassworks.engine.vitro.cards.MoreInfoHistoryView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TimerDurationField
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import java.time.Duration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #3493: an open [MoreInfoSheet] refreshes for late web fonts without losing typed/picked state or Details scroll,
 * without rebuilding under a finger, without restarting a live camera stream or Talk, without re-fetching an open
 * History tab, and coalescing rapid bursts into a single refresh.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoFontRefreshTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val oldFamily = VitroFonts.family

    @After
    fun tearDown() {
        VitroFonts.family = oldFamily
        HaDisplay.reset()
        CameraTalkPage.resetForTests()
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun changeFamily(sheet: MoreInfoSheet) {
        val before = all(sheet).filterIsInstance<TextView>()
            .filter { it.text.isNotEmpty() || it is EditText }
            .associateWith { it.typeface }
        VitroFonts.family = "serif"
        sheet.rebuildForFonts()
        flushBatch()
        val mounted = all(sheet).toSet()
        val retained = before.filterKeys { it in mounted }
        assertTrue("expected retained labels", retained.isNotEmpty())
        val stale = retained.filter { (label, face) -> label.typeface === face }
        assertTrue("still using fallback: " + stale.keys.map { it.javaClass.simpleName to it.text }, stale.isEmpty())
    }

    @Test fun retainedControlsPickUpTheNewFamily() {
        val cases = listOf(
            Triple("number", "3", mapOf("mode" to "box", "unit_of_measurement" to "m")),
            Triple("input_number", "2", mapOf("mode" to "slider", "min" to 0, "max" to 5)),
            Triple("light", "on", mapOf("brightness" to 128)),
            Triple("cover", "open", mapOf("supported_features" to 7, "current_position" to 50)),
            Triple("lock", "locked", emptyMap()),
            Triple("update", "on", mapOf("installed_version" to "1", "latest_version" to "2")),
        )
        for ((domain, state, fields) in cases) {
            VitroFonts.family = "sans-serif"
            val id = "$domain.test"
            val store = EntityStore().apply { putLocal(EntityState(id, state, fields)) }
            val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
            activity.setContentView(sheet)
            sheet.show(id)
            changeFamily(sheet)
        }
    }

    private fun flushBatch() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MORE_INFO_FONT_REBUILD_BATCH_MS + 10L))
    }

    private fun layoutSheet(sheet: MoreInfoSheet, w: Int = 600, h: Int = 500) {
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        sheet.layout(0, 0, w, h)
    }

    /** (a1) Typed text in More Info body fields (e.g. timer duration inputs) survives a font rebuild. */
    @Test
    fun clearingAllDurationFieldsIsAnEditToo() {
        val store = EntityStore().apply { putLocal(EntityState("timer.oven", "idle", mapOf("duration" to "0:10:00"))) }
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("timer.oven")
        fun inputs() = all(sheet).filterIsInstance<EditText>()
        inputs().last().requestFocus()
        inputs().forEach { it.text.clear() }
        sheet.rebuildForFonts()
        flushBatch()
        assertEquals(listOf("", "", ""), inputs().map { it.text.toString() })
        assertTrue(inputs().last().isFocused)
    }

    @Test
    fun typedInputInBodySurvivesFontRebuild() {
        VitroFonts.family = "sans-serif"
        val store = EntityStore().apply {
            putLocal(EntityState("timer.oven", "idle", mapOf("friendly_name" to "Oven", "duration" to "0:10:00")))
        }
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("timer.oven")
        val fieldBefore = all(sheet).filterIsInstance<TimerDurationField>().single()
        val inputsBefore = all(fieldBefore).filterIsInstance<EditText>()
        inputsBefore[1].setText("45")
        inputsBefore[1].requestFocus()

        changeFamily(sheet)

        val fieldAfter = all(sheet).filterIsInstance<TimerDurationField>().single()
        assertSame("duration editor retained", fieldBefore, fieldAfter)
        val inputsAfter = all(fieldAfter).filterIsInstance<EditText>()
        assertEquals("typed minutes kept", "45", inputsAfter[1].text.toString())
    }

    /** (a2) Media source picker filter text and visible matches survive a font rebuild. */
    @Test
    fun mediaPickerFilterTextSurvivesFontRebuild() {
        VitroFonts.family = "sans-serif"
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "media_player.tv",
                    "playing",
                    mapOf(
                        "friendly_name" to "Living TV",
                        "supported_features" to 2048, // SELECT_SOURCE
                        "source" to "HDMI 1",
                        "source_list" to listOf("HDMI 1", "HDMI 2", "Netflix", "Spotify", "AirPlay"),
                    ),
                ),
            )
        }
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("media_player.tv")
        val sourceBtn = all(sheet).first { it.contentDescription?.toString() == HaText.ui("ui.card.media_player.source") }
        sourceBtn.performClick()

        val filterBefore = all(sheet).filterIsInstance<EditText>().single()
        layoutSheet(sheet)
        val defaultSize = TypingField(activity).textSize
        assertEquals(defaultSize, filterBefore.textSize, 0f)
        filterBefore.setText("HDMI")
        filterBefore.setSelection(1, 3)
        assertEquals(2, all(sheet).filterIsInstance<TextView>().count { it.tag is String && it.visibility == View.VISIBLE })

        changeFamily(sheet)

        val filterAfter = all(sheet).filterIsInstance<EditText>().single()
        layoutSheet(sheet)
        assertEquals(defaultSize, filterAfter.textSize, 0f)
        assertSame("picker retained", filterBefore, filterAfter)
        assertEquals(1, filterAfter.selectionStart)
        assertEquals(3, filterAfter.selectionEnd)
        assertEquals("filter query kept", "HDMI", filterAfter.text.toString())
        assertEquals("filtered rows still visible", 2, all(sheet).filterIsInstance<TextView>().count { it.tag is String && it.visibility == View.VISIBLE })
    }

    /** (a3) Vacuum clean-areas picks survive a font rebuild without re-fetching the entity registry. */
    @Test
    fun vacuumCleanAreasPicksSurviveFontRebuildWithoutRefetch() {
        HaDisplay.applyAreas(
            JSONArray(
                """[{"area_id":"kitchen","name":"Kitchen","floor_id":"ground"},
                   {"area_id":"hall","name":"Hall","floor_id":"ground"}]""",
            ),
        )
        HaDisplay.applyFloors(JSONArray("""[{"floor_id":"ground","name":"Ground","level":0}]"""))
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "vacuum.bot",
                    "docked",
                    mapOf("friendly_name" to "Bot", "supported_features" to (16384 or 8192 or 4096)), // CLEAN_AREA | START | STATE
                ),
            )
        }
        var registryCalls = 0
        val session = testSession(
            store = store,
            callWs = { msg, done ->
                if (msg.optString("type") == "config/entity_registry/get") {
                    registryCalls++
                    val mapping = JSONObject()
                        .put("kitchen", JSONArray().put("seg-kitchen"))
                        .put("hall", JSONArray().put("seg-hall"))
                    done(
                        true,
                        JSONObject().put("entity_id", "vacuum.bot")
                            .put("options", JSONObject().put("vacuum", JSONObject().put("area_mapping", mapping))),
                        null,
                    )
                } else {
                    done(false, null, null)
                }
            },
        )
        val sheet = MoreInfoSheet(testContext(activity, store = store, session = session)) {}
        activity.setContentView(sheet)
        sheet.show("vacuum.bot")
        all(sheet).last { it.isClickable && all(it).filterIsInstance<TextView>().any { tv -> tv.text.toString() == "By area" } }.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val viewBefore = all(sheet).filterIsInstance<VacuumCleanAreasView>().single()
        assertEquals(1, registryCalls)
        // Pick Hall first, then Kitchen.
        all(viewBefore).single { it.contentDescription?.toString() == "Hall" }.performClick()
        all(viewBefore).single { it.contentDescription?.toString() == "Kitchen" }.performClick()
        assertEquals(listOf("hall", "kitchen"), viewBefore.pickedAreas())

        sheet.rebuildForFonts()
        flushBatch()

        val viewAfter = all(sheet).filterIsInstance<VacuumCleanAreasView>().single()
        assertNotSame("areas view rebuilt", viewBefore, viewAfter)
        assertEquals("picked order kept", listOf("hall", "kitchen"), viewAfter.pickedAreas())
        assertEquals("no redundant entity_registry fetch", 1, registryCalls)
    }

    /** (a4) Details child view preserves YAML mode and ScrollView scroll position across a font rebuild. */
    @Test
    fun detailsYamlModeAndScrollSurviveFontRebuild() {
        val attrs = LinkedHashMap<String, Any>().apply {
            put("friendly_name", "Detailed Light")
            for (i in 1..40) put("attr_$i", "value_$i")
        }
        val store = EntityStore().apply { putLocal(EntityState("light.det", "on", attrs)) }
        val prevWorker = MoreInfoDetails.worker
        MoreInfoDetails.worker = java.util.concurrent.Executor { it.run() }
        try {
            val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
            activity.setContentView(sheet)
            sheet.show("light.det", details = true)
            val detailsBefore = all(sheet).filterIsInstance<MoreInfoDetailsView>().single()
            detailsBefore.toggleYaml()
            assertTrue(detailsBefore.showingYaml)
            layoutSheet(sheet, w = 600, h = 400)
            val scroll = all(sheet).filterIsInstance<ScrollView>().single()
            scroll.scrollTo(0, 120)
            assertEquals(120, scroll.scrollY)

            sheet.rebuildForFonts()
            flushBatch()
            layoutSheet(sheet, w = 600, h = 400)
            shadowOf(Looper.getMainLooper()).idle()

            val detailsAfter = all(sheet).filterIsInstance<MoreInfoDetailsView>().single()
            assertNotSame("details view rebuilt", detailsBefore, detailsAfter)
            assertTrue("stayed in YAML mode", detailsAfter.showingYaml)
            assertEquals("scroll position restored", 120, scroll.scrollY)
        } finally {
            MoreInfoDetails.worker = prevWorker
        }
    }

    @Test fun backFromPendingYamlDoesNotScrollTheNextBody() {
        val attrs = (1..60).associate { "attr_$it" to "long text ".repeat(40) }
        val store = EntityStore().apply { putLocal(EntityState("light.det", "on", attrs + ("brightness" to 180))) }
        val saved = MoreInfoDetails.worker
        try {
            MoreInfoDetails.worker = java.util.concurrent.Executor { it.run() }
            val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
            activity.setContentView(sheet)
            sheet.show("light.det", details = true)
            all(sheet).filterIsInstance<MoreInfoDetailsView>().single().toggleYaml()
            shadowOf(Looper.getMainLooper()).idle()
            layoutSheet(sheet, h = 320)
            val scroll = all(sheet).filterIsInstance<ScrollView>().single()
            scroll.scrollTo(0, 120)
            assertEquals(120, scroll.scrollY)
            val held = mutableListOf<Runnable>()
            MoreInfoDetails.worker = java.util.concurrent.Executor { held += it }
            sheet.rebuildForFonts()
            flushBatch()
            layoutSheet(sheet, h = 320)
            assertTrue(held.isNotEmpty())
            scroll.scrollTo(0, 0)
            sheet.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK))
            layoutSheet(sheet, h = 240)
            held.forEach { it.run() }
            shadowOf(Looper.getMainLooper()).idle()
            layoutSheet(sheet, h = 240)
            assertTrue(all(sheet).none { it is MoreInfoDetailsView })
            assertEquals("new body starts at the top", 0, scroll.scrollY)
        } finally {
            MoreInfoDetails.worker = saved
        }
    }

    /** (b) A font arrival while a finger is down defers the rebuild until ACTION_UP, then runs once. */
    @Test
    fun rebuildWaitsWhileFingerIsDownAndRunsOnRelease() {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("light.desk")
        layoutSheet(sheet)
        shadowOf(Looper.getMainLooper()).idle()
        val stateBefore = all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" }
        val initialFace = stateBefore.typeface
        VitroFonts.family = "serif"
        // Touch inside the dialog panel (not the dismiss scrim).
        val px = sheet.surface.left + sheet.surface.width / 2f
        val py = sheet.surface.top + sheet.surface.height / 2f

        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, px, py, 0)
        sheet.dispatchTouchEvent(down)
        down.recycle()

        sheet.rebuildForFonts()
        flushBatch()
        assertEquals("no rebuild while finger is held", 0, sheet.fontRebuilds)
        assertSame("view unchanged while finger is held", stateBefore, all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" })

        val up = MotionEvent.obtain(now, now + 20, MotionEvent.ACTION_UP, px, py, 0)
        sheet.dispatchTouchEvent(up)
        up.recycle()
        flushBatch()

        assertTrue("sheet stayed open", !sheet.isDismissed)
        assertEquals("rebuilt exactly once after release", 1, sheet.fontRebuilds)
        val stateAfter = all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" }
        assertSame("keep the active light control", stateBefore, stateAfter)
        assertNotSame("changed font after release", initialFace, stateAfter.typeface)
    }

    /** (c) Camera More Info refreshes fonts in place without stopping the stream or dismissing Talk. */
    @Test
    fun cameraMoreInfoDoesNotRestartStreamOrDropTalk() {
        VitroFonts.family = "sans-serif"
        val id = "camera.front"
        val store = EntityStore().apply {
            putLocal(EntityState(id, "streaming", mapOf("friendly_name" to "Front Door", "supported_features" to 2)))
        }
        CameraKnowledge.of(store).ask(id, { reply ->
            reply(true, JSONObject().put("frontend_stream_types", JSONArray().put("web_rtc")).put("two_way_audio", true))
        }) { _, _ -> }
        var closed = 0
        var started = 0
        var created = 0
        val stream = object : CameraStream {
            override val view = View(activity)
            override var listener: CameraStream.Listener? = null
            override fun start() { started++ }
            override fun setActive(active: Boolean) = Unit
            override fun close() { closed++ }
        }
        val factory = object : CameraStreamFactory {
            override val supportsTalk = true
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream {
                created++
                return stream
            }
            override fun createForTalk(entityId: String): CameraStream {
                created++
                return stream
            }
        }
        val ctx = VitroCardContext(
            haConfig = { JSONObject() },
            callWs = { _, done -> done(false, null, null) },
            cameraPlayers = CameraPlayers(mapOf(CameraStreamKind.WEB_RTC to factory)),
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        ctx.session.cameraTalk = CameraTalkPage(RecordingHost())
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        shadowOf(Looper.getMainLooper()).idle()
        val talkRowBefore = all(sheet).filterIsInstance<CameraTalkRow>().single()
        talkRowBefore.probeMicrophone(CameraMicrophone.State.ON, 0.5f)
        val createdBefore = created
        val startsBefore = started

        changeFamily(sheet)

        layoutSheet(sheet, w = 960, h = 480)
        all(sheet).single { it.isShown && it.contentDescription == "Full screen" }.performClick()
        sheet.rebuildForFonts()
        sheet.rebuildForFonts()
        flushBatch()
        assertEquals("no refresh while fullscreen", 1, sheet.fontRebuilds)
        assertTrue(sheet.exitCameraFullscreen())
        flushBatch()
        assertEquals("refresh once after leaving fullscreen", 2, sheet.fontRebuilds)

        val talkRowAfter = all(sheet).filterIsInstance<CameraTalkRow>().single()
        assertSame("camera Talk row kept in place", talkRowBefore, talkRowAfter)
        assertEquals("camera stream not closed", 0, closed)
        assertEquals("camera stream not recreated", createdBefore, created)
        assertEquals("camera stream not restarted", startsBefore, started)
    }

    /** (d) Open History tab refreshes fonts in place without re-fetching or replacing MoreInfoHistoryView. */
    @Test
    fun openHistoryTabDoesNotRefetchOrReplaceHistoryView() {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.temp", "21.5", mapOf("friendly_name" to "Temp", "state_class" to "measurement")))
        }
        var recorderCalls = 0
        val session = testSession(
            store = store,
            callWs = { msg, done ->
                if (msg.optString("type").startsWith("recorder/")) recorderCalls++
                done(false, null, null)
            },
        )
        val sheet = MoreInfoSheet(testContext(activity, store = store, session = session)) {}
        activity.setContentView(sheet)
        sheet.show("sensor.temp")
        shadowOf(Looper.getMainLooper()).idle()
        val historyBefore = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()
        val callsBefore = recorderCalls

        sheet.rebuildForFonts()
        flushBatch()

        val historyAfter = all(sheet).filterIsInstance<MoreInfoHistoryView>().single()
        assertSame("history view kept in place", historyBefore, historyAfter)
        assertEquals("no extra recorder/history fetches", callsBefore, recorderCalls)
    }

    /** (e) Several font arrivals within the batch window coalesce into a single rebuild. */
    @Test
    fun burstOfFontArrivalsCoalescesIntoOneRebuild() {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        val sheet = MoreInfoSheet(testContext(activity, store = store)) {}
        activity.setContentView(sheet)
        sheet.show("light.desk")
        shadowOf(Looper.getMainLooper()).idle()
        val before = all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" }

        val initialFace = before.typeface
        VitroFonts.family = "serif"
        // Four rapid subset arrivals 10 ms apart must not rebuild until 50 ms after the last one.
        repeat(4) { i ->
            sheet.rebuildForFonts()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10L))
            assertEquals("no intermediate rebuild during burst (iter=$i)", 0, sheet.fontRebuilds)
            assertSame("view unchanged during burst (iter=$i)", before, all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" })
        }
        flushBatch()
        assertEquals("rebuilt exactly once after burst settled", 1, sheet.fontRebuilds)
        val after = all(sheet).filterIsInstance<TextView>().first { it.text.toString() == "On" }
        assertSame("keep the active light control", before, after)
        assertNotSame("changed font once the burst settled", initialFace, after.typeface)
    }
}
