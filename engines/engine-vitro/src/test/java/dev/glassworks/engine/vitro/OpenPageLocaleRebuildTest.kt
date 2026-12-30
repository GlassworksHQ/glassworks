/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.CalendarPanelView
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.RecorderFilters
import dev.glassworks.engine.vitro.panels.SourcesPaneView
import dev.glassworks.engine.vitro.panels.TodoPanelView
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showCalendarPanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.panels.showTodoPanel
import dev.glassworks.engine.vitro.ui.VitroView
import java.io.File
import java.time.Instant
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Changing the Home Assistant profile language while a Vitro-drawn page is open rebuilds the page in the new
 * language and direction (LTR <-> RTL) while keeping selection, filters, unsent text, scroll, and open More Info (#5483).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenPageLocaleRebuildTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val originalLocale = HaLocale.current
    private val originalZone = TimeZone.getDefault()
    private val nowMs = Instant.parse("2026-11-12T14:30:00Z").toEpochMilli()

    @Before
    fun setup() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        HaLocale.deviceZoneChanged(null)
        HaDisplay.reset()
        installLanguage("en")
    }

    @After
    fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
        HaLocale.set(originalLocale, notify = false)
        TimeZone.setDefault(originalZone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun installLanguage(lang: String) {
        val path = "/dev/glassworks/engine/vitro/locale/strings-$lang.json"
        val json = JSONObject(requireNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes().toString(Charsets.UTF_8))
        val map = HashMap<String, String>(json.length() * 2)
        for (k in json.keys()) map[k] = json.optString(k)
        HaText.install(lang, map)
        HaLocale.set(FrontendLocale(language = lang, firstWeekday = "monday", timeFormat = "24"), notify = false)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layout(v: View, widthDp: Int = 960, heightDp: Int = 600) {
        val dp = activity.resources.displayMetrics.density
        val w = (widthDp * dp).toInt()
        val h = (heightDp * dp).toInt()
        idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        idle()
    }

    private fun capture(v: View, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val file = File(dir, "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun all(v: View): List<View> = buildList {
        fun walk(n: View) {
            add(n)
            if (n is ViewGroup) for (i in 0 until n.childCount) walk(n.getChildAt(i))
        }
        walk(v)
    }

    private fun texts(v: View): List<String> =
        all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun xOnRoot(root: View, child: View): Int {
        val r = IntArray(2).also { root.getLocationInWindow(it) }
        val c = IntArray(2).also { child.getLocationInWindow(it) }
        return c[0] - r[0]
    }

    @Test
    fun todoPanelRebuildsFromEnglishToHebrewKeepingSelectionDraftFocusAndScroll() = checkTodoRebuild(capture = true)

    @Test @Config(qualifiers = "w960dp-h600dp-land-tvdpi")
    fun todoPanelRebuildAtTvDensity() = checkTodoRebuild(capture = false)

    @Test @Config(qualifiers = "w960dp-h600dp-land-hdpi")
    fun todoPanelRebuildAtHdpiDensity() = checkTodoRebuild(capture = false)

    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun todoPanelRebuildAtXhdpiDensity() = checkTodoRebuild(capture = false)

    @Test @Config(qualifiers = "w960dp-h600dp-land-420dpi")
    fun todoPanelRebuildAt420dpiDensity() = checkTodoRebuild(capture = false)

    private fun checkTodoRebuild(capture: Boolean) {
        val store = EntityStore()
        store.putLocal(EntityState("todo.chores", "1", mapOf("friendly_name" to "Chores", "supported_features" to 127)))
        store.putLocal(EntityState("todo.garden", "2", mapOf("friendly_name" to "Garden", "supported_features" to 127)))
        store.markSnapshot(emptySet())
        val items = JSONArray().apply {
            for (i in 1..40) {
                put(JSONObject().put("uid", "i$i").put("summary", "Item $i").put("status", "needs_action").put("due", "2026-11-15"))
            }
            put(JSONObject().put("uid", "done1").put("summary", "Done task").put("status", "completed"))
        }
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            subscribeWs = { msg, event, _ ->
                if (msg.optString("type") == "todo/item/subscribe") {
                    event(JSONObject().put("items", items))
                }
                ({})
            },
        ))
        activity.setContentView(vv)
        // Cold open with dashboard == null, directly to /todo?entity_id=todo.garden
        assertTrue(vv.showTodoPanel("/todo?entity_id=todo.garden", {}, {}))
        layout(vv)

        val before = vv.nativePanel as TodoPanelView
        val beforeInput = all(before).filterIsInstance<EditText>().single()
        beforeInput.requestFocus()
        beforeInput.setText("Buy oat milk")
        beforeInput.setSelection(4)
        val beforePane = (before.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("English lists pane starts on the left", xOnRoot(before, beforePane) < before.width / 2)

        // 1. Switch profile language to Hebrew (RTL) while typing at top: keeps draft, cursor, focus, and flips RTL.
        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv)
        if (capture) capture(vv, "todo-panel-en-to-he")

        val after = vv.nativePanel as TodoPanelView
        assertNotSame("TodoPanelView rebuilt on locale change", before, after)
        assertTrue("localeRebuilds incremented even with dashboard == null", vv.localeRebuilds >= 1)
        val afterTexts = texts(after)
        assertTrue("Hebrew panel title shown: $afterTexts", HaText.ui("panel.todo") in afterTexts)
        assertTrue("Hebrew completed header shown: $afterTexts", HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items") in afterTexts)
        val addButton = all(after).filterIsInstance<HaButton>().single { it.contentDescription == HaText.ui("ui.panel.lovelace.cards.todo-list.add_item") }
        assertTrue(addButton.isShown)

        val afterPane = (after.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("Hebrew lists pane moved to the right half", xOnRoot(after, afterPane) > after.width / 2)
        val afterCard = all(after).filterIsInstance<TodoListCardView>().single()
        val afterInput = all(afterCard).filterIsInstance<EditText>().single()
        assertEquals("unsent draft kept", "Buy oat milk", afterInput.text.toString())
        assertEquals("cursor preserved", 4, afterInput.selectionStart)
        assertEquals("Hebrew input right-aligned", Gravity.RIGHT, afterInput.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)

        // 2. Scroll halfway down and switch back to English: scroll and draft stay intact even after draw().
        val heScroll = all(after).filterIsInstance<ScrollView>().last()
        val scrollTarget = ((heScroll.getChildAt(0).height - heScroll.height) / 2).coerceAtLeast(1)
        assertTrue("todo list overflows vertically to test scroll ($scrollTarget)", heScroll.getChildAt(0).height > heScroll.height + 20)
        heScroll.scrollTo(0, scrollTarget)
        assertEquals(scrollTarget, heScroll.scrollY)
        installLanguage("en")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv)
        // Draw once so any ScrollView OverScroller animation would run and expose focus-yank regressions.
        Bitmap.createBitmap(vv.width.coerceAtLeast(1), vv.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
            vv.draw(Canvas(it)); it.recycle()
        }
        val enAfter = vv.nativePanel as TodoPanelView
        assertNotSame("TodoPanelView rebuilt back to English", after, enAfter)
        val enScroll = all(enAfter).filterIsInstance<ScrollView>().last()
        assertEquals("scroll kept across rebuild even after draw", scrollTarget, enScroll.scrollY)
        val enInput = all(enAfter).filterIsInstance<EditText>().single()
        assertEquals("unsent draft kept across second rebuild", "Buy oat milk", enInput.text.toString())
        val enPane = (enAfter.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("English lists pane returned to left half", xOnRoot(enAfter, enPane) < enAfter.width / 2)
    }

    @Test
    fun calendarPanelRebuildsFromEnglishToHebrewKeepingDateViewAndExclusions() {
        val store = EntityStore()
        store.putLocal(EntityState("calendar.work", "off", mapOf("friendly_name" to "Office", "supported_features" to 0)))
        store.putLocal(EntityState("calendar.family", "off", mapOf("friendly_name" to "Family", "supported_features" to 7)))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                when (msg.optString("type")) {
                    "get_states" -> done(true, JSONArray().put(JSONObject().put("entity_id", "calendar.work")).put(JSONObject().put("entity_id", "calendar.family")), null)
                    else -> done(true, JSONArray(), null)
                }
            },
        ))
        activity.setContentView(vv)
        assertTrue(vv.showCalendarPanel("/calendar") {})
        layout(vv, 1024, 700)

        val before = vv.nativePanel as CalendarPanelView
        // Uncheck "Office" in the sidebar list and switch calendar card to DAY view on a different date.
        val officeRow = all(before).first { it.isClickable && it.contentDescription == "Office" }
        officeRow.performClick()
        idle()
        val beforeCard = all(before).filterIsInstance<CalendarCardView>().single()
        val dayLabel = HaText.ui("ui.components.calendar.views.dayGridDay")
        val dayButton = all(beforeCard).first { it.isClickable && (it.contentDescription == dayLabel || (it as? TextView)?.text?.toString() == dayLabel) }
        dayButton.performClick()
        val nextButton = all(beforeCard).first { it.isClickable && it.contentDescription == HaText.ui("ui.common.next") }
        nextButton.performClick()
        layout(vv, 1024, 700)

        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv, 1024, 700)
        capture(vv, "calendar-panel-en-to-he")

        val after = vv.nativePanel as CalendarPanelView
        assertNotSame("CalendarPanelView rebuilt on locale change", before, after)
        val afterTexts = texts(after)
        assertTrue("Hebrew calendar title shown: $afterTexts", HaText.ui("ui.components.calendar.my_calendars") in afterTexts)
        val afterPane = (after.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("Hebrew calendars pane on right", xOnRoot(after, afterPane) > after.width / 2)
        val afterOffice = all(after).first { it.isClickable && it.contentDescription == "Office" }
        assertTrue("unchecked calendar stays excluded", !afterOffice.isSelected)
        val afterCard = all(after).filterIsInstance<CalendarCardView>().single()
        assertNotSame(beforeCard, afterCard)
        val heDayLabel = HaText.ui("ui.components.calendar.views.dayGridDay")
        assertTrue("Hebrew calendar buttons rendered", all(afterCard).any { it.contentDescription == heDayLabel || (it as? TextView)?.text?.toString() == heDayLabel })
    }

    @Test
    fun historyPanelRebuildsFromEnglishToHebrewKeepingRangeFilterSearchScrollAndMoreInfo() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.office_temperature", "21.3", mapOf("friendly_name" to "Office Temperature", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Light")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                when (msg.optString("type")) {
                    "get_states" -> done(true, JSONArray().put(JSONObject().put("entity_id", "sensor.office_temperature").put("state", "21.3").put("attributes", JSONObject().put("friendly_name", "Office Temperature"))), null)
                    "frontend/get_translations" -> done(true, JSONObject().put("resources", JSONObject()), null)
                    "recorder/statistics_during_period" -> done(true, JSONObject(), null)
                    else -> done(false, null, null)
                }
            },
            subscribeWsFresh = { _, onEvent, _ ->
                onEvent(JSONObject().put("states", JSONObject()), true)
                ({})
            },
        ))
        activity.setContentView(vv)
        val range = "start_date=2026-11-12T10%3A00%3A00.000Z&end_date=2026-11-12T14%3A00%3A00.000Z"
        assertTrue(vv.showRecorderPanel(
            url = "/history?entity_id=sensor.office_temperature&$range",
            nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
            worker = java.util.concurrent.Executor { it.run() },
        ))
        layout(vv, 1024, 600)

        val before = vv.nativePanel as HistoryPanelView
        val beforeQuery = before.shown
        // Expand Type filter inside SourcesPaneView and type a search term.
        val typeHeader = all(before).filterIsInstance<TextView>().first { it.text.toString() == HaText.ui("ui.components.filter-entity-types.caption") }
        (typeHeader.parent as View).performClick()
        layout(vv, 1024, 600)
        val filterSearch = all(before).filterIsInstance<EditText>().single()
        filterSearch.requestFocus()
        filterSearch.setText("temp")
        // Open More Info over the panel.
        vv.openMoreInfo("light.kitchen")
        layout(vv, 1024, 600)
        assertNotNull("More Info open before locale change", vv.openSheet)

        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv, 1024, 600)
        capture(vv, "history-panel-en-to-he")

        val after = vv.nativePanel as HistoryPanelView
        assertNotSame("HistoryPanelView rebuilt on locale change", before, after)
        assertEquals("date range and targets preserved", beforeQuery.startMs, after.shown.startMs)
        assertEquals("end date preserved", beforeQuery.endMs, after.shown.endMs)
        assertEquals("targets preserved", beforeQuery.entityIds, after.shown.entityIds)
        assertTrue("Hebrew History title shown", HaText.ui("panel.history") in texts(after))
        val pane = all(after).filterIsInstance<SourcesPaneView>().single()
        assertTrue("Hebrew Sources pane moved to right half", xOnRoot(after, pane) > after.width / 2)
        val afterSearch = all(after).filterIsInstance<EditText>().single()
        assertEquals("filter search text preserved", "temp", afterSearch.text.toString())
        assertNotNull("open More Info reopened cleanly over rebuilt panel", vv.openSheet)
        assertTrue("reopened More Info not dismissed", vv.openSheet?.isDismissed == false)
    }

    @Test
    fun logbookPanelRebuildsFromEnglishToHebrewKeepingRangeAndCauses() {
        val store = EntityStore()
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Light")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                when (msg.optString("type")) {
                    "frontend/get_translations" -> done(true, JSONObject().put("resources", JSONObject()), null)
                    else -> done(true, JSONArray(), null)
                }
            },
            subscribeWsFresh = { _, onEvent, _ ->
                onEvent(JSONObject().put("events", JSONArray()), true)
                ({})
            },
        ))
        activity.setContentView(vv)
        val query = HistoryQuery.of("/logbook?entity_id=light.kitchen&back=1", nowMs)
            .copy(filters = RecorderFilters(causes = listOf("user:alice")))
        assertTrue(vv.showRecorderPanel(
            url = "/logbook?entity_id=light.kitchen&back=1",
            nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
            query = query, worker = java.util.concurrent.Executor { it.run() },
        ))
        layout(vv, 1024, 600)
        val before = vv.nativePanel as LogbookPanelView

        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv, 1024, 600)

        val after = vv.nativePanel as LogbookPanelView
        assertNotSame("LogbookPanelView rebuilt on locale change", before, after)
        assertTrue("Hebrew Activity title shown", HaText.ui("panel.logbook") in texts(after))
        assertEquals("targets preserved", listOf("light.kitchen"), after.shown.entityIds)
        assertEquals("causes filter preserved", listOf("user:alice"), after.shown.filters.causes)
        assertTrue("back arrow preserved across rebuild", after.shown.back)
        val pane = all(after).filterIsInstance<SourcesPaneView>().single()
        assertTrue("Hebrew Sources pane moved to right half", xOnRoot(after, pane) > after.width / 2)
    }

    @Test
    fun energyAndHomeDashboardsKeepTabScrollDraftAndRebuildHeaderRtl() {
        val store = EntityStore()
        store.putLocal(EntityState("input_text.note", "saved", mapOf("friendly_name" to "Note")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.hideHeader = false
        vv.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.2") }))
        val energy = LovelaceParser.parseDashboard(JSONObject("""
            {"views":[
              {"path":"electricity","title":"Electricity","cards":[{"type":"markdown","content":"Electricity"}]},
              {"path":"gas","title":"Gas","cards":[{"type":"entities","entities":["input_text.note"]}]}
            ]}
        """))
        vv.setDashboard(energy, "gas")
        activity.setContentView(vv)
        layout(vv)
        assertEquals(1, vv.currentViewIndex)
        val beforeInput = all(vv).filterIsInstance<EditText>().single()
        beforeInput.requestFocus()
        beforeInput.setText("unsent meter note")

        // Change language to Hebrew without changing HaText.version (tests RTL header rebuild on locale change too).
        val beforeGasTab = all(vv).filterIsInstance<TextView>().first { it.text.toString() == "Gas" }
        val beforeGasX = xOnRoot(vv, beforeGasTab)
        assertTrue("English Gas tab starts in left half", beforeGasX < vv.width / 2)

        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv)
        assertEquals("stays on gas tab", 1, vv.currentViewIndex)
        val afterGasTab = all(vv).filterIsInstance<TextView>().first { it.text.toString() == "Gas" }
        assertTrue("Hebrew Gas tab moved to right half", xOnRoot(vv, afterGasTab) > vv.width / 2)
        val afterInput = all(vv).filterIsInstance<EditText>().single()
        assertEquals("unsent text preserved", "unsent meter note", afterInput.text.toString())
        assertEquals("Hebrew input right-aligned", Gravity.RIGHT, afterInput.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun summaryPanelTranslationKeepsScrollAndDraftWhileViewCacheKeysStayIsolated() {
        val store = EntityStore()
        store.putLocal(EntityState("input_text.note", "saved", mapOf("friendly_name" to "Note")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.2") }))
        val longCards = JSONArray().apply {
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"Before $i\nLine 2\nLine 3"}"""))
            put(JSONObject("""{"type":"entities","entities":["input_text.note"]}"""))
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"After $i\nLine 2\nLine 3"}"""))
        }
        val securityEn = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("title", "Security").put("cards", longCards),
        ))).copy(strategyPanel = "security")
        val securityHe = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("title", "אבטחה").put("cards", longCards),
        ))).copy(strategyPanel = "security")
        val lightEn = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("title", "Lights").put("cards", longCards),
        ))).copy(strategyPanel = "light")
        val userTitledSecurity = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
            JSONObject().put("title", "Security").put("cards", longCards),
        )))
        val twoPathless = LovelaceParser.parseDashboard(JSONObject("""
            {"views":[
              {"title":"First","cards":[{"type":"markdown","content":"One"}]},
              {"title":"Second","cards":[{"type":"markdown","content":"Two"}]}
            ]}
        """))

        // 1. Regenerating Security from "Security" -> "אבטחה" keeps scroll and unsent draft via stable strategyPanel key.
        vv.setDashboard(securityEn, null)
        activity.setContentView(vv)
        layout(vv)
        val securityKeyEn = vv.viewCache.viewKey(securityEn.views.single())
        val beforeInput = all(vv).filterIsInstance<EditText>().single()
        beforeInput.requestFocus()
        beforeInput.setText("check back door")
        val beforeScroll = all(vv).filterIsInstance<ScrollView>().first()
        val scrollTarget = ((beforeScroll.getChildAt(0).height - beforeScroll.height) / 2).coerceAtLeast(1)
        assertTrue("security view overflows to test scroll", beforeScroll.getChildAt(0).height > beforeScroll.height + 20)
        beforeScroll.scrollTo(0, scrollTarget)
        assertEquals(scrollTarget, beforeScroll.scrollY)

        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        vv.keptViews.rememberAll()
        vv.setDashboard(securityHe, null)
        layout(vv)
        val securityKeyHe = vv.viewCache.viewKey(securityHe.views.single())
        assertEquals("translated summary panel keeps stable ViewCache key", securityKeyEn, securityKeyHe)
        val afterInput = all(vv).filterIsInstance<EditText>().single()
        assertEquals("unsent text preserved across translated summary title", "check back door", afterInput.text.toString())
        val afterScroll = all(vv).filterIsInstance<ScrollView>().first()
        assertEquals("scroll preserved across translated summary title", scrollTarget, afterScroll.scrollY)

        // 2. Switching from one summary page (security) to another (light) never shares a ViewCache key or leaks state.
        vv.setDashboard(lightEn, null)
        layout(vv)
        val lightKey = vv.viewCache.viewKey(lightEn.views.single())
        assertNotEquals("different summary pages never share a key", securityKeyEn, lightKey)
        assertEquals("light summary starts at top", 0, all(vv).filterIsInstance<ScrollView>().first().scrollY)

        // 3. Ordinary user dashboard titled "Security" (pre-update saved state, strategyPanel = null) never shares key with Security summary panel.
        vv.setDashboard(userTitledSecurity, null)
        layout(vv)
        val userSecurityKey = vv.viewCache.viewKey(userTitledSecurity.views.single())
        assertNotEquals("ordinary pathless view does not collide with generated summary panel key", securityKeyEn, userSecurityKey)

        // 4. Two pathless views in one dashboard never share a ViewCache key.
        vv.setDashboard(twoPathless, null)
        layout(vv)
        assertNotEquals(
            "two pathless views in one dashboard have distinct keys",
            vv.viewCache.viewKey(twoPathless.views[0]),
            vv.viewCache.viewKey(twoPathless.views[1]),
        )
    }

    @Test
    fun nativePanelOverLoadedDashboardRebuildsBothOnLocaleChange() {
        val store = EntityStore()
        store.putLocal(EntityState("todo.chores", "1", mapOf("friendly_name" to "Chores", "supported_features" to 127)))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            subscribeWs = { msg, event, _ ->
                if (msg.optString("type") == "todo/item/subscribe") event(JSONObject().put("items", JSONArray()))
                ({})
            },
        ))
        val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","title":"Home","cards":[{"type":"markdown","content":"Hi"}]}]}"""))
        vv.setDashboard(dash, "home")
        activity.setContentView(vv)
        layout(vv)
        assertTrue(vv.showTodoPanel("/todo?entity_id=todo.chores", {}, {}))
        layout(vv)
        val beforePanel = vv.nativePanel as TodoPanelView

        installLanguage("he")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
        layout(vv)
        val afterPanel = vv.nativePanel as TodoPanelView
        assertNotSame("open native panel rebuilt even when dashboard is loaded underneath", beforePanel, afterPanel)
        assertTrue("Hebrew panel title shown", HaText.ui("panel.todo") in texts(afterPanel))
    }

    @Test
    fun warmStartKeptSecurityPanelKeepsScrollAndDraftAcrossIdenticalAnswerAndLanguageChange() {
        val store = EntityStore()
        store.putLocal(EntityState("input_text.note", "saved", mapOf("friendly_name" to "Note")))
        store.markSnapshot(emptySet())
        val longCards = JSONArray().apply {
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"Before $i\nLine 2\nLine 3"}"""))
            put(JSONObject("""{"type":"entities","entities":["input_text.note"]}"""))
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"After $i\nLine 2\nLine 3"}"""))
        }
        val securityJson = JSONObject().put("views", JSONArray().put(
            JSONObject().put("title", "Security").put("cards", longCards),
        )).toString()
        val cacheDir = File(activity.cacheDir, "warm-security-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val cache = WarmDashboardCache(cacheDir, io = { it.run() })
            val key = requireNotNull(WarmDashboardCache.Key.of("http://192.0.2.10:8123", "signin-test"))
            cache.putDashboard(key, "security", securityJson)
            var kept: DashboardConfig? = null
            cache.load(key, "security") { kept = it.config }
            val loaded = requireNotNull(kept)
            assertEquals("kept Security panel restores strategyPanel from path", "security", loaded.strategyPanel)

            // Same JSON from HA: VitroEngine.showConfig returns early because config.source == shown.source.
            val haSame = LovelaceParser.parseDashboard(JSONObject(securityJson), securityJson).copy(strategyPanel = "security")
            assertEquals("identical HA answer matches kept source", loaded.source, haSame.source)

            val vv = VitroView(activity, store, 0xFF111111.toInt())
            vv.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.2") }))
            vv.setDashboard(loaded, null)
            activity.setContentView(vv)
            layout(vv)
            assertEquals("viewCache carries strategyPanel from kept start", "security", vv.viewCache.strategyPanel)

            val beforeInput = all(vv).filterIsInstance<EditText>().single()
            beforeInput.requestFocus()
            beforeInput.setText("lock shed")
            val beforeScroll = all(vv).filterIsInstance<ScrollView>().first()
            val scrollTarget = ((beforeScroll.getChildAt(0).height - beforeScroll.height) / 2).coerceAtLeast(1)
            assertTrue("kept security panel overflows to test scroll", beforeScroll.getChildAt(0).height > beforeScroll.height + 20)
            beforeScroll.scrollTo(0, scrollTarget)
            assertEquals(scrollTarget, beforeScroll.scrollY)

            // Language changes to Hebrew: Security regenerates with title "אבטחה" while keeping scroll and unsent text.
            val securityHe = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(
                JSONObject().put("title", "אבטחה").put("cards", longCards),
            ))).copy(strategyPanel = "security")
            installLanguage("he")
            vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.version)
            vv.keptViews.rememberAll()
            vv.setDashboard(securityHe, null)
            layout(vv)

            val afterInput = all(vv).filterIsInstance<EditText>().single()
            assertEquals("unsent text preserved from warm-started Security panel", "lock shed", afterInput.text.toString())
            val afterScroll = all(vv).filterIsInstance<ScrollView>().first()
            assertEquals("scroll preserved from warm-started Security panel", scrollTarget, afterScroll.scrollY)
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
