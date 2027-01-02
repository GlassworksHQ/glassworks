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
import android.widget.ListView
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
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.CalendarPanelView
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.panels.LogbookPanelView
import dev.glassworks.engine.vitro.panels.RecorderEdit
import dev.glassworks.engine.vitro.panels.RecorderFilters
import dev.glassworks.engine.vitro.panels.RecorderPreferences
import dev.glassworks.engine.vitro.panels.SourcesPaneView
import dev.glassworks.engine.vitro.panels.TodoPanelView
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.panels.showCalendarPanel
import dev.glassworks.engine.vitro.panels.showRecorderPanel
import dev.glassworks.engine.vitro.panels.showTodoPanel
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import java.io.File
import java.time.Instant
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/**
 * Changing the Home Assistant profile language while a Vitro-drawn page is open rebuilds the page in the new
 * language and direction (LTR <-> RTL) while keeping selection, filters, unsent text, scroll, and open More Info (#5483).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h600dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenPageLocaleRebuildTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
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

    private fun loadWords(lang: String): Map<String, String> {
        val path = "/dev/glassworks/engine/vitro/locale/strings-$lang.json"
        val json = JSONObject(requireNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes().toString(Charsets.UTF_8))
        val map = HashMap<String, String>(json.length() * 2)
        for (k in json.keys()) map[k] = json.optString(k)
        return map
    }

    private fun installLanguage(lang: String) {
        HaText.install(lang, loadWords(lang))
        HaLocale.set(FrontendLocale(language = lang, firstWeekday = "monday", timeFormat = "24"), notify = false)
    }

    /**
     * Exercises the real two-step HA profile language sequence:
     * 1. `HaLocale` updates and notifies listeners while `HaText` still holds the old language's strings.
     * 2. `HaFrontend` installs the new language's strings into `HaText` and notifies listeners again.
     * Asserts that an open native panel is NOT rebuilt prematurely on step 1 and is rebuilt once on step 2.
     */
    private fun switchLanguageViaRealPath(vv: VitroView, lang: String, expectPanelRebuild: Boolean = true) {
        val beforePanel = vv.nativePanel
        val rebuildsBefore = vv.localeRebuilds
        HaLocale.set(FrontendLocale(language = lang, firstWeekday = "monday", timeFormat = "24"), notify = false)
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
        if (beforePanel != null) {
            assertSame("native panel waits for new language words instead of rebuilding twice", beforePanel, vv.nativePanel)
        }
        HaText.install(lang, loadWords(lang))
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
        if (beforePanel != null && expectPanelRebuild) {
            assertNotSame("native panel rebuilt once new words arrived", beforePanel, vv.nativePanel)
            if (vv.dashboard == null) assertEquals("single locale rebuild for language switch", rebuildsBefore + 1, vv.localeRebuilds)
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun layout(v: View, widthDp: Int = 960, heightDp: Int = 600) {
        val dp = activity.resources.displayMetrics.density
        val w = (widthDp * dp).toInt()
        val h = (heightDp * dp).toInt()
        repeat(2) {
            idle()
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            idle()
        }
    }

    private fun drawOnce(v: View) {
        Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
            v.draw(Canvas(it))
            it.recycle()
        }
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
        // Open /todo?entity_id=todo.chores, then pick a DIFFERENT list (Garden) so restored.selected != route.entity.
        assertTrue(vv.showTodoPanel("/todo?entity_id=todo.chores", {}, {}))
        layout(vv)
        val before = vv.nativePanel as TodoPanelView
        all(before).last { it.isClickable && texts(it) == listOf("Garden") }.performClick()
        layout(vv)
        assertTrue("Garden selected before language change", all(before).last { it.isClickable && texts(it) == listOf("Garden") }.isSelected)

        val beforeInput = all(before).filterIsInstance<EditText>().single()
        beforeInput.requestFocus()
        beforeInput.setText("Buy oat milk")
        beforeInput.setSelection(4)
        val beforePane = (before.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("English lists pane starts on the left", xOnRoot(before, beforePane) < before.width / 2)

        // 1. Switch English -> Hebrew via the real two-step HaLocale-then-HaText path: rebuilt ONCE, keeps Garden, draft, focus, cursor, RTL.
        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        if (capture) capture(vv, "todo-panel-en-to-he")

        val after = vv.nativePanel as TodoPanelView
        val afterTexts = texts(after)
        assertTrue("Hebrew panel title shown: $afterTexts", HaText.ui("panel.todo") in afterTexts)
        assertTrue("Hebrew completed header shown: $afterTexts", HaText.ui("ui.panel.lovelace.cards.todo-list.checked_items") in afterTexts)
        val afterGardenRow = all(after).last { it.isClickable && texts(it) == listOf("Garden") }
        assertTrue("selected list (different from URL) kept", afterGardenRow.isSelected)
        val addButton = all(after).filterIsInstance<HaButton>().single { it.contentDescription == HaText.ui("ui.panel.lovelace.cards.todo-list.add_item") }
        assertTrue(addButton.isShown)

        val afterPane = (after.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("Hebrew lists pane moved to the right half", xOnRoot(after, afterPane) > after.width / 2)
        val afterCard = all(after).filterIsInstance<TodoListCardView>().single()
        val afterInput = all(afterCard).filterIsInstance<EditText>().single()
        assertEquals("unsent draft kept", "Buy oat milk", afterInput.text.toString())
        assertTrue("focused input stays focused when on screen", afterInput.isFocused)
        assertEquals("cursor preserved", 4, afterInput.selectionStart)
        assertEquals("Hebrew input right-aligned", Gravity.RIGHT, afterInput.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)

        // 2. Small scroll with field STILL visible on screen: keeps focus, cursor, draft, and scroll.
        val heScroll = all(after).filterIsInstance<ScrollView>().last()
        val smallScroll = 8
        heScroll.scrollTo(0, smallScroll)
        assertEquals(smallScroll, heScroll.scrollY)
        switchLanguageViaRealPath(vv, "de")
        layout(vv)
        val deAfter = vv.nativePanel as TodoPanelView
        val deInput = all(deAfter).filterIsInstance<EditText>().single()
        assertEquals("draft kept on small scroll", "Buy oat milk", deInput.text.toString())
        assertTrue("focus kept when field is still on screen", deInput.isFocused)
        assertEquals("cursor kept when field is still on screen", 4, deInput.selectionStart)
        assertEquals("small scroll kept", smallScroll, all(deAfter).filterIsInstance<ScrollView>().last().scrollY)

        // 3. Scroll halfway down (past the add field) with non-empty draft: keeps draft and scroll, drops focus.
        val deScroll = all(deAfter).filterIsInstance<ScrollView>().last()
        val scrollTarget = ((deScroll.getChildAt(0).height - deScroll.height) / 2).coerceAtLeast(1)
        assertTrue("todo list overflows vertically to test scroll ($scrollTarget)", deScroll.getChildAt(0).height > deScroll.height + 20)
        deScroll.scrollTo(0, scrollTarget)
        assertEquals(scrollTarget, deScroll.scrollY)
        switchLanguageViaRealPath(vv, "en")
        layout(vv)
        drawOnce(vv)
        val enAfter = vv.nativePanel as TodoPanelView
        val enScroll = all(enAfter).filterIsInstance<ScrollView>().last()
        assertEquals("scroll kept across rebuild even after draw", scrollTarget, enScroll.scrollY)
        val enInput = all(enAfter).filterIsInstance<EditText>().single()
        assertEquals("unsent draft kept when scrolled past", "Buy oat milk", enInput.text.toString())
        assertFalse("focus dropped when scrolled past non-empty field", enInput.isFocused)
        val enPane = (enAfter.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("English lists pane returned to left half", xOnRoot(enAfter, enPane) < enAfter.width / 2)

        // 4. Scroll past an EMPTY focused add field: focus is also dropped so scroll is never yanked back.
        enInput.setText("")
        enInput.requestFocus()
        enScroll.scrollTo(0, scrollTarget)
        assertTrue("empty input focused before rebuild", enInput.isFocused)
        assertEquals(scrollTarget, enScroll.scrollY)
        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        drawOnce(vv)
        val heEmptyAfter = vv.nativePanel as TodoPanelView
        val heEmptyScroll = all(heEmptyAfter).filterIsInstance<ScrollView>().last()
        val heEmptyInput = all(heEmptyAfter).filterIsInstance<EditText>().single()
        assertFalse("focus dropped when scrolled past empty field", heEmptyInput.isFocused)
        assertEquals("scroll kept after empty focused field dropped focus", scrollTarget, heEmptyScroll.scrollY)
    }

    @Test
    fun todoColdAddItemRebuiltBeforeEntitiesAnswerStillOpensCreateDialog() {
        val store = EntityStore()
        HaDisplay.applyRegistry(JSONObject().put(
            "entities",
            JSONArray().put(JSONObject().put("ei", "todo.garden").put("en", "Garden")),
        ))
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                if (msg.optString("type") == "get_states") done(true, JSONArray().put(JSONObject().put("entity_id", "todo.garden")), null)
                else done(true, null, null)
            },
            subscribeWs = { msg, event, _ ->
                if (msg.optString("type") == "todo/item/subscribe") event(JSONObject().put("items", JSONArray()))
                ({})
            },
        ))
        activity.setContentView(vv)
        // Cold open /todo?add_item=true BEFORE todo.garden is answered in the store (!initialized).
        assertTrue(vv.showTodoPanel("/todo?add_item=true", {}, {}))
        layout(vv)

        // Language changes before entities arrive: rebuilt panel must keep restored == null so add_item still fires.
        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        store.putLocal(EntityState("todo.garden", "0", mapOf("friendly_name" to "Garden", "supported_features" to 127)))
        store.markSnapshot(setOf("todo.garden"))
        layout(vv)

        val after = vv.nativePanel as TodoPanelView
        val card = all(after).filterIsInstance<TodoListCardView>().single()
        assertNotNull("cold /todo?add_item=true still opens create dialog after pre-init locale rebuild", card.editDialog)
    }

    @Test
    fun calendarPanelRebuildsFromEnglishToHebrewKeepingDateViewExclusionsAndListScroll() {
        val store = EntityStore()
        val stateIds = JSONArray()
        store.putLocal(EntityState("calendar.work", "off", mapOf("friendly_name" to "Office", "supported_features" to 0)))
        stateIds.put(JSONObject().put("entity_id", "calendar.work"))
        for (i in 1..22) {
            val id = "calendar.room_$i"
            store.putLocal(EntityState(id, "off", mapOf("friendly_name" to "Room $i", "supported_features" to 7)))
            stateIds.put(JSONObject().put("entity_id", id))
        }
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                when (msg.optString("type")) {
                    "get_states" -> done(true, stateIds, null)
                    else -> done(true, JSONArray(), null)
                }
            },
        ))
        activity.setContentView(vv)
        assertTrue(vv.showCalendarPanel("/calendar") {})
        layout(vv, 1024, 700)

        val before = vv.nativePanel as CalendarPanelView
        val officeRow = all(before).first { it.isClickable && it.contentDescription == "Office" }
        officeRow.performClick()
        idle()
        // Switch calendar card to Day view and step forward one day (Nov 12 -> Nov 13).
        val beforeCard = all(before).filterIsInstance<CalendarCardView>().single()
        val dayLabel = HaText.ui("ui.components.calendar.views.dayGridDay")
        val dayButton = all(beforeCard).first { it.isClickable && (it.contentDescription == dayLabel || (it as? TextView)?.text?.toString() == dayLabel) }
        dayButton.performClick()
        val nextButton = all(beforeCard).first { it.isClickable && it.contentDescription == HaText.ui("ui.common.next") }
        nextButton.performClick()
        layout(vv, 1024, 700)
        assertTrue("stepped English Day view shows Nov 13: ${texts(beforeCard)}", texts(beforeCard).any { "13" in it && "2026" in it })

        // Scroll the calendar list pane down so we verify listScroll restoration too.
        val beforeListScroll = all(before).filterIsInstance<ScrollView>().first()
        val listScrollTarget = ((beforeListScroll.getChildAt(0).height - beforeListScroll.height) / 2).coerceAtLeast(1)
        assertTrue("calendar list overflows to test scroll ($listScrollTarget)", beforeListScroll.getChildAt(0).height > beforeListScroll.height + 20)
        beforeListScroll.scrollTo(0, listScrollTarget)
        assertEquals(listScrollTarget, beforeListScroll.scrollY)

        switchLanguageViaRealPath(vv, "he")
        layout(vv, 1024, 700)
        capture(vv, "calendar-panel-en-to-he")

        val after = vv.nativePanel as CalendarPanelView
        val afterTexts = texts(after)
        assertTrue("Hebrew calendar title shown: $afterTexts", HaText.ui("ui.components.calendar.my_calendars") in afterTexts)
        val afterPane = (after.getChildAt(1) as ViewGroup).getChildAt(0)
        assertTrue("Hebrew calendars pane on right", xOnRoot(after, afterPane) > after.width / 2)
        val afterOffice = all(after).first { it.isClickable && it.contentDescription == "Office" }
        assertTrue("unchecked calendar stays excluded", !afterOffice.isSelected)
        val afterCard = all(after).filterIsInstance<CalendarCardView>().single()
        assertNotSame(beforeCard, afterCard)
        val afterCardTexts = texts(afterCard)
        assertTrue("stepped date (Nov 13) kept in Hebrew Day view: $afterCardTexts", afterCardTexts.any { "13" in it && "2026" in it })
        assertFalse("original date (Nov 12) not shown in Day view header: $afterCardTexts", afterCardTexts.any { "12" in it && "2026" in it })
        val afterListScroll = all(after).filterIsInstance<ScrollView>().first()
        assertEquals("calendar list scroll position kept", listScrollTarget, afterListScroll.scrollY)

        // Two quick language changes without laying out in between: pending anchor, view, exclusions, and list scroll hand on.
        switchLanguageViaRealPath(vv, "de")
        switchLanguageViaRealPath(vv, "en")
        layout(vv, 1024, 700)
        val quickAfter = vv.nativePanel as CalendarPanelView
        val quickCardTexts = texts(all(quickAfter).filterIsInstance<CalendarCardView>().single())
        assertTrue("stepped date kept across two quick language changes: $quickCardTexts", quickCardTexts.any { "13" in it && "2026" in it })
        assertFalse("Office stays excluded across two quick language changes", all(quickAfter).first { it.isClickable && it.contentDescription == "Office" }.isSelected)
        assertEquals("list scroll kept across two quick language changes", listScrollTarget, all(quickAfter).filterIsInstance<ScrollView>().first().scrollY)
    }

    @Test
    fun historyPanelRebuildsFromEnglishToHebrewKeepingRangeFilterSearchScrollAndMoreInfo() {
        val store = EntityStore()
        val sensors = listOf(
            Triple("sensor.office_temperature", "Office Temperature", "°C"),
            Triple("sensor.office_humidity", "Office Humidity", "%"),
            Triple("sensor.office_power", "Office Power", "W"),
            Triple("sensor.office_illuminance", "Office Illuminance", "lx"),
        )
        val statesJson = JSONArray()
        for ((id, name, unit) in sensors) {
            store.putLocal(EntityState(id, "21.3", mapOf("friendly_name" to name, "unit_of_measurement" to unit)))
            statesJson.put(JSONObject().put("entity_id", id).put("state", "21.3").put("attributes", JSONObject().put("friendly_name", name).put("unit_of_measurement", unit)))
        }
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Light")))
        store.markSnapshot(emptySet())

        var holdStream = false
        var pendingStream: ((JSONObject, Boolean) -> Unit)? = null
        fun historyPayload(endMs: Long): JSONObject {
            val map = JSONObject()
            for ((id, _, _) in sensors) {
                map.put(id, JSONArray((4 downTo 0).map { i -> JSONObject().put("s", (20 + i).toString()).put("lu", (endMs - i * 600_000L) / 1000.0) }))
            }
            return JSONObject().put("states", map)
        }

        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            callWs = { msg, done ->
                when (msg.optString("type")) {
                    "get_states" -> done(true, statesJson, null)
                    "frontend/get_translations" -> done(true, JSONObject().put("resources", JSONObject()), null)
                    "recorder/statistics_during_period" -> done(true, JSONObject(), null)
                    else -> done(false, null, null)
                }
            },
            subscribeWsFresh = { msg, onEvent, _ ->
                val endMs = runCatching { Instant.parse(msg().optString("end_time")).toEpochMilli() }.getOrDefault(nowMs)
                if (holdStream) pendingStream = onEvent else onEvent(historyPayload(endMs), true)
                ({})
            },
        ))
        activity.setContentView(vv)
        val range = "start_date=2026-11-12T10%3A00%3A00.000Z&end_date=2026-11-12T14%3A00%3A00.000Z"
        val url = "/history?entity_id=${sensors.joinToString("%2C") { it.first }}&$range"
        val initialQuery = HistoryQuery.of(url, nowMs)
        assertTrue(vv.showRecorderPanel(
            url = url, nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
            worker = java.util.concurrent.Executor { it.run() },
        ))
        layout(vv, 1024, 600)

        val before = vv.nativePanel as HistoryPanelView
        // Step range backward so beforeQuery differs from HistoryQuery.of(url, nowMs).
        all(before).first { it.isClickable && it.contentDescription == HaText.ui("ui.common.previous") }.performClick()
        layout(vv, 1024, 600)
        val beforeQuery = before.shown
        assertNotEquals("stepped start differs from initial URL", initialQuery.startMs, beforeQuery.startMs)
        assertNotEquals("stepped end differs from initial URL", initialQuery.endMs, beforeQuery.endMs)

        // Scroll history charts down.
        val beforeScroll = requireNotNull(before.insetScroller) as ScrollView
        val scrollTarget = ((beforeScroll.getChildAt(0).height - beforeScroll.height) / 2).coerceAtLeast(1)
        assertTrue("history charts overflow to test scroll ($scrollTarget)", beforeScroll.getChildAt(0).height > beforeScroll.height + 20)
        beforeScroll.scrollTo(0, scrollTarget)
        assertEquals(scrollTarget, beforeScroll.scrollY)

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

        // Hold history/stream on the rebuilt panel and let > 5s pass BEFORE data arrives (scroll timer must wait for content).
        holdStream = true
        switchLanguageViaRealPath(vv, "he")
        layout(vv, 1024, 600)
        assertNotNull("rebuilt History subscribed to history/stream", pendingStream)
        shadowOf(Looper.getMainLooper()).idleFor(VitroView.RESTORE_SCROLL_MS + 1_000L, TimeUnit.MILLISECONDS)

        // Now deliver history data after the 5s window has passed: scroll must still restore cleanly.
        pendingStream!!.invoke(historyPayload(beforeQuery.endMs), true)
        layout(vv, 1024, 600)
        capture(vv, "history-panel-en-to-he")

        val after = vv.nativePanel as HistoryPanelView
        assertEquals("stepped start date preserved", beforeQuery.startMs, after.shown.startMs)
        assertEquals("stepped end date preserved", beforeQuery.endMs, after.shown.endMs)
        assertEquals("targets preserved", beforeQuery.entityIds, after.shown.entityIds)
        assertTrue("Hebrew History title shown", HaText.ui("panel.history") in texts(after))
        val pane = all(after).filterIsInstance<SourcesPaneView>().single()
        assertTrue("Hebrew Sources pane moved to right half", xOnRoot(after, pane) > after.width / 2)
        val afterSearch = all(after).filterIsInstance<EditText>().single()
        assertEquals("filter search text preserved", "temp", afterSearch.text.toString())
        val afterScroll = requireNotNull(after.insetScroller) as ScrollView
        assertEquals("history scroll restored even after >5s stream delay", scrollTarget, afterScroll.scrollY)
        assertNotNull("open More Info reopened cleanly over rebuilt panel", vv.openSheet)
        assertTrue("reopened More Info not dismissed", vv.openSheet?.isDismissed == false)
    }

    @Test
    fun historyInFlightSaveDefersLocaleRebuildUntilSaveAnswers() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.office_temperature", "21.3", mapOf("friendly_name" to "Office Temperature", "unit_of_measurement" to "°C")))
        store.markSnapshot(emptySet())
        var pendingSave: Pair<RecorderEdit, (RecorderPreferences?) -> Unit>? = null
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
        val url = "/history?entity_id=sensor.office_temperature"
        assertTrue(vv.showRecorderPanel(
            url = url, nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
            worker = java.util.concurrent.Executor { it.run() },
            saveSources = { edit, done -> pendingSave = edit to done },
        ))
        layout(vv, 1024, 600)

        val before = vv.nativePanel as HistoryPanelView
        // Click Clear in the Sources pane to start an in-flight save.
        val clearLabel = HaText.ui("ui.components.subpage-data-table.clear_filter")
        val clearButton = all(before).first { it.isClickable && it.contentDescription == clearLabel }
        clearButton.performClick()
        idle()
        val (edit, reply) = requireNotNull(pendingSave) { "saveSources started" }

        // Language changes while save is in flight: panel must NOT be torn down mid-save.
        switchLanguageViaRealPath(vv, "he", expectPanelRebuild = false)
        layout(vv, 1024, 600)
        assertSame("in-flight save defers locale rebuild", before, vv.nativePanel)

        // Now save answers with the saved cleared targets + filter: panel rebuilds in Hebrew with the saved edit!
        val savedPrefs = RecorderPreferences.parse(JSONObject()
            .put("historyPickedValue", "{}")
            .put("historySourceFilters", """{"types":["sensor/temperature"]}"""))
        reply(savedPrefs)
        layout(vv, 1024, 600)
        val after = vv.nativePanel as HistoryPanelView
        assertNotSame("deferred locale rebuild runs once save answers", before, after)
        assertTrue("rebuilt panel is in Hebrew", HaText.ui("panel.history") in texts(after))
        assertEquals("saved cleared targets kept", emptyList<String>(), after.shown.entityIds)
        assertEquals("saved filters kept", listOf("sensor/temperature"), after.shown.filters.types)
    }

    @Test
    fun recorderSaveAnsweringBeforeNewWordsStillRebuildsWhenWordsArriveDuringReload() {
        for (isLogbook in listOf(false, true)) {
            installLanguage("en")
            val store = EntityStore()
            val entityId = if (isLogbook) "light.kitchen" else "sensor.office_temperature"
            store.putLocal(EntityState(entityId, if (isLogbook) "on" else "21.3", mapOf("friendly_name" to "Test Entity")))
            store.markSnapshot(emptySet())
            var pendingSave: Pair<RecorderEdit, (RecorderPreferences?) -> Unit>? = null
            val workerQueue = ArrayDeque<Runnable>()
            fun drainWorker() {
                while (workerQueue.isNotEmpty()) {
                    workerQueue.removeFirst().run()
                    idle()
                }
            }
            val vv = VitroView(activity, store, 0xFF111111.toInt())
            vv.useTestSession(testSession(
                store = store,
                haConfig = { JSONObject().put("version", "2026.12.2") },
                now = { nowMs },
                callWs = { msg, done ->
                    when (msg.optString("type")) {
                        "get_states" -> done(true, JSONArray().put(JSONObject().put("entity_id", entityId).put("state", "on").put("attributes", JSONObject().put("friendly_name", "Test Entity"))), null)
                        "frontend/get_translations" -> done(true, JSONObject().put("resources", JSONObject()), null)
                        "recorder/statistics_during_period" -> done(true, JSONObject(), null)
                        else -> done(true, JSONArray(), null)
                    }
                },
                subscribeWsFresh = { _, onEvent, _ ->
                    onEvent(if (isLogbook) JSONObject().put("events", JSONArray()) else JSONObject().put("states", JSONObject()), true)
                    ({})
                },
            ))
            activity.setContentView(vv)
            val url = if (isLogbook) "/logbook?entity_id=$entityId" else "/history?entity_id=$entityId"
            assertTrue(vv.showRecorderPanel(
                url = url, nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
                worker = java.util.concurrent.Executor { workerQueue.addLast(it) },
                saveSources = { edit, done -> pendingSave = edit to done },
            ))
            drainWorker()
            layout(vv, 1024, 600)

            val before = vv.nativePanel!!
            val clearLabel = HaText.ui("ui.components.subpage-data-table.clear_filter")
            val clearButton = all(before).first { it.isClickable && it.contentDescription == clearLabel }
            clearButton.performClick()
            idle()
            val (_, reply) = requireNotNull(pendingSave) { "saveSources started (logbook=$isLogbook)" }

            // 1. Language changes to Hebrew BEFORE Hebrew words arrive (HaText is still English).
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            idle()
            assertSame("stays on panel before save answers (logbook=$isLogbook)", before, vv.nativePanel)

            // 2. Save answers BEFORE Hebrew words arrive: save() calls reload(refreshSources = true) with saving still true.
            val savedPrefs = RecorderPreferences.parse(if (isLogbook) {
                JSONObject().put("logbookPickedValue", "{}").put("logbookSourceFilters", """{"types":["light"],"causes":["other"]}""")
            } else {
                JSONObject().put("historyPickedValue", "{}").put("historySourceFilters", """{"types":["sensor/temperature"]}""")
            })
            reply(savedPrefs)
            idle()
            assertTrue("reload queued on worker while saving is still true (logbook=$isLogbook)", workerQueue.isNotEmpty())
            assertSame("still on old panel while reload runs (logbook=$isLogbook)", before, vv.nativePanel)

            // 3. Hebrew words arrive while reload() still holds saving = true: rebuild is deferred again.
            HaText.install("he", loadWords("he"))
            vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            idle()
            assertSame("deferred while reload still holds saving=true (logbook=$isLogbook)", before, vv.nativePanel)

            // 4. reload() finishes and clears saving: the deferred rebuild runs in Hebrew with saved edits.
            drainWorker()
            layout(vv, 1024, 600)
            val after = vv.nativePanel!!
            assertNotSame("rebuilt after reload cleared saving (logbook=$isLogbook)", before, after)
            val expectedHeading = HaText.ui(if (isLogbook) "panel.logbook" else "panel.history")
            assertTrue("rebuilt panel is in Hebrew (logbook=$isLogbook): ${texts(after)}", expectedHeading in texts(after))
            if (isLogbook) {
                val lp = after as LogbookPanelView
                assertEquals("logbook saved cleared targets kept", emptyList<String>(), lp.shown.entityIds)
                assertEquals("logbook saved causes kept", listOf("other"), lp.shown.filters.causes)
            } else {
                val hp = after as HistoryPanelView
                assertEquals("history saved cleared targets kept", emptyList<String>(), hp.shown.entityIds)
                assertEquals("history saved filters kept", listOf("sensor/temperature"), hp.shown.filters.types)
            }

            // Also verify runDeferredRebuild keeps its flag across a language mismatch until matching words arrive.
            val state = dev.glassworks.engine.vitro.panels.RecorderLocaleState(0)
            state.defer()
            HaLocale.set(FrontendLocale(language = "de"), notify = false)
            var beforeCalled = false
            assertFalse("mismatch does not run or clear flag", state.runDeferredRebuild(vv) { beforeCalled = true })
            assertFalse("before callback not run on mismatch", beforeCalled)
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            assertTrue("flag kept across mismatch and runs once languages match", state.runDeferredRebuild(vv) { beforeCalled = true })
            assertTrue("before callback ran once languages matched", beforeCalled)
            drainWorker()
        }
    }

    @Test
    fun logbookPanelRebuildsFromEnglishToHebrewKeepingRangeScrollAndCauses() {
        val store = EntityStore()
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Light")))
        store.markSnapshot(emptySet())
        val events = JSONArray().apply {
            val baseSec = nowMs / 1000.0
            for (i in 0 until 50) {
                put(JSONObject()
                    .put("entity_id", "light.kitchen")
                    .put("state", if (i % 2 == 0) "on" else "off")
                    .put("when", baseSec - (50 - i) * 60.0)
                    .put("context_user_id", "alice"))
            }
        }
        var holdStream = false
        var pendingStream: ((JSONObject, Boolean) -> Unit)? = null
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
                if (holdStream) pendingStream = onEvent else onEvent(JSONObject().put("events", events), true)
                ({})
            },
        ))
        activity.setContentView(vv)
        val initialQuery = HistoryQuery.of("/logbook?entity_id=light.kitchen&back=1", nowMs)
            .copy(filters = RecorderFilters(causes = listOf("other")))
        assertTrue(vv.showRecorderPanel(
            url = "/logbook?entity_id=light.kitchen&back=1",
            nowMs = nowMs, onFrontend = {}, onNavigate = {}, onBack = {}, wide = true,
            query = initialQuery, worker = java.util.concurrent.Executor { it.run() },
        ))
        layout(vv, 1024, 600)
        val before = vv.nativePanel as LogbookPanelView

        // Step date range so startMs/endMs differ from initial URL AND query.back becomes false while showBack stays true.
        all(before).first { it.isClickable && it.contentDescription == HaText.ui("ui.common.previous") }.performClick()
        layout(vv, 1024, 600)
        val beforeQuery = before.shown
        assertNotEquals("stepped logbook start differs from URL", initialQuery.startMs, beforeQuery.startMs)
        assertFalse("step() cleared query.back so showBack preservation is genuinely tested", beforeQuery.back)

        // Scroll timeline list to row 15.
        val beforeList = all(before).filterIsInstance<ListView>().single()
        beforeList.setSelection(15)
        beforeList.measure(
            View.MeasureSpec.makeMeasureSpec(beforeList.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(beforeList.height, View.MeasureSpec.EXACTLY),
        )
        beforeList.layout(beforeList.left, beforeList.top, beforeList.right, beforeList.bottom)
        val scrolledPos = beforeList.firstVisiblePosition
        assertTrue("logbook list scrolled past row 0 ($scrolledPos)", scrolledPos > 0)

        // Two quick language changes while stream is held on the first rebuild: pending position hands on!
        holdStream = true
        switchLanguageViaRealPath(vv, "de")
        layout(vv, 1024, 600)
        holdStream = false
        switchLanguageViaRealPath(vv, "he")
        layout(vv, 1024, 600)

        val after = vv.nativePanel as LogbookPanelView
        assertTrue("Hebrew Activity title shown", HaText.ui("panel.logbook") in texts(after))
        assertEquals("stepped start date preserved", beforeQuery.startMs, after.shown.startMs)
        assertEquals("stepped end date preserved", beforeQuery.endMs, after.shown.endMs)
        assertEquals("targets preserved", listOf("light.kitchen"), after.shown.entityIds)
        assertEquals("causes filter preserved", listOf("other"), after.shown.filters.causes)
        assertTrue("back arrow preserved across rebuild even after step()", after.shown.back)
        val pane = all(after).filterIsInstance<SourcesPaneView>().single()
        assertTrue("Hebrew Sources pane moved to right half", xOnRoot(after, pane) > after.width / 2)
        val afterList = all(after).filterIsInstance<ListView>().single()
        afterList.measure(
            View.MeasureSpec.makeMeasureSpec(afterList.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(afterList.height, View.MeasureSpec.EXACTLY),
        )
        afterList.layout(afterList.left, afterList.top, afterList.right, afterList.bottom)
        assertEquals("logbook scroll position preserved across rebuilds", scrolledPos, afterList.firstVisiblePosition)
    }

    @Test
    fun energyAndHomeDashboardsKeepTabScrollDraftAndRebuildHeaderRtl() {
        val store = EntityStore()
        store.putLocal(EntityState("input_text.note", "saved", mapOf("friendly_name" to "Note")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.hideHeader = false
        vv.useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.2") }))
        val longGasCards = JSONArray().apply {
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"Gas header $i\nLine 2\nLine 3"}"""))
            put(JSONObject("""{"type":"entities","entities":["input_text.note"]}"""))
            for (i in 1..15) put(JSONObject("""{"type":"markdown","content":"Gas footer $i\nLine 2\nLine 3"}"""))
        }
        val energy = LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray()
            .put(JSONObject("""{"path":"electricity","title":"Electricity","cards":[{"type":"markdown","content":"Electricity"}]}"""))
            .put(JSONObject().put("path", "gas").put("title", "Gas").put("cards", longGasCards)),
        )).copy(strategyPanel = "energy")
        vv.setDashboard(energy, "gas")
        activity.setContentView(vv)
        layout(vv)
        assertEquals(1, vv.currentViewIndex)
        val beforeInput = all(vv).filterIsInstance<EditText>().single()
        beforeInput.requestFocus()
        beforeInput.setText("unsent meter note")
        val beforeScroll = all(vv).filterIsInstance<ScrollView>().first()
        val scrollTarget = ((beforeScroll.getChildAt(0).height - beforeScroll.height) / 2).coerceAtLeast(1)
        assertTrue("gas tab overflows to test scroll", beforeScroll.getChildAt(0).height > beforeScroll.height + 20)
        beforeScroll.scrollTo(0, scrollTarget)
        assertEquals(scrollTarget, beforeScroll.scrollY)

        val beforeGasTab = all(vv).filterIsInstance<TextView>().first { it.text.toString() == "Gas" }
        assertTrue("English Gas tab starts in left half", xOnRoot(vv, beforeGasTab) < vv.width / 2)

        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        assertEquals("stays on gas tab", 1, vv.currentViewIndex)
        val afterGasTab = all(vv).filterIsInstance<TextView>().first { it.text.toString() == "Gas" }
        assertTrue("Hebrew Gas tab moved to right half", xOnRoot(vv, afterGasTab) > vv.width / 2)
        val afterScroll = all(vv).filterIsInstance<ScrollView>().first()
        assertEquals("gas tab scroll preserved", scrollTarget, afterScroll.scrollY)
        val afterInput = all(vv).filterIsInstance<EditText>().single()
        assertEquals("unsent text preserved", "unsent meter note", afterInput.text.toString())
        assertEquals("Hebrew input right-aligned", Gravity.RIGHT, afterInput.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)

        // Home dashboard subview: subview Back arrow flips from arrow-left (LTR) to arrow-right (RTL),
        // and Energy panel header Back arrow (?historyBack=1) flips from arrow-left to arrow-right too.
        installLanguage("en")
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
        val homeSubview = LovelaceParser.parseDashboard(JSONObject("""
            {"views":[
              {"path":"overview","title":"Home","cards":[{"type":"markdown","content":"Overview"}]},
              {"path":"area-kitchen","title":"Kitchen","subview":true,"cards":[{"type":"markdown","content":"Kitchen"}]}
            ]}
        """)).copy(strategyPanel = "home")
        vv.setDashboard(homeSubview, "area-kitchen")
        layout(vv)
        val enBack = all(vv).filterIsInstance<MdiIconView>().first { it.icon == "mdi:arrow-left" }
        assertTrue("English Home subview Back arrow starts on left", xOnRoot(vv, enBack) < vv.width / 2)

        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        val heBack = all(vv).filterIsInstance<MdiIconView>().first { it.icon == "mdi:arrow-right" }
        assertTrue("Hebrew Home subview Back arrow flips to arrow-right on right side", xOnRoot(vv, heBack) > vv.width / 2)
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
        vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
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
        store.putLocal(EntityState("input_text.note", "saved", mapOf("friendly_name" to "Note")))
        store.markSnapshot(emptySet())
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.hideHeader = false
        vv.useTestSession(testSession(
            store = store,
            haConfig = { JSONObject().put("version", "2026.12.2") },
            now = { nowMs },
            subscribeWs = { msg, event, _ ->
                if (msg.optString("type") == "todo/item/subscribe") event(JSONObject().put("items", JSONArray()))
                ({})
            },
        ))
        val dash = LovelaceParser.parseDashboard(JSONObject("""
            {"views":[{"path":"home","title":"Home","cards":[{"type":"entities","entities":["input_text.note"]}]}]}
        """))
        vv.setDashboard(dash, "home")
        activity.setContentView(vv)
        layout(vv)
        val beforeDashView = requireNotNull(vv.viewCache[0])
        assertTrue(vv.showTodoPanel("/todo?entity_id=todo.chores", {}, {}))
        layout(vv)
        val beforePanel = vv.nativePanel as TodoPanelView

        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        val afterPanel = vv.nativePanel as TodoPanelView
        assertNotSame("open native panel rebuilt even when dashboard is loaded underneath", beforePanel, afterPanel)
        assertTrue("Hebrew panel title shown", HaText.ui("panel.todo") in texts(afterPanel))
        val afterDashView = requireNotNull(vv.viewCache[0])
        assertNotSame("dashboard underneath was also rebuilt on locale change", beforeDashView, afterDashView)
        val dashInput = all(afterDashView).filterIsInstance<EditText>().single()
        assertEquals("dashboard underneath rebuilt in Hebrew RTL", Gravity.RIGHT, dashInput.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun sidebarRefreshesOnLanguageChangeEvenWhenNoPageIsRebuilt() {
        val store = EntityStore()
        store.markSnapshot(emptySet())
        val panels = requireNotNull(HaPanels.parse(JSONObject().put("success", true).put("result", JSONObject()
            .put("todo", JSONObject().put("component_name", "todo").put("url_path", "todo").put("title", "todo").put("icon", "mdi:clipboard-list"))
            .put("history", JSONObject().put("component_name", "history").put("url_path", "history").put("title", "history").put("icon", "mdi:chart-box")))))
        val vv = VitroView(activity, store, 0xFF111111.toInt())
        vv.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
        vv.sidebar.panels = { panels.sidebar }
        activity.setContentView(vv)
        layout(vv)
        assertTrue("English sidebar shows History (got: ${texts(vv.sidebar)})", HaText.ui("panel.history") in texts(vv.sidebar))

        switchLanguageViaRealPath(vv, "he")
        layout(vv)
        assertTrue("Hebrew sidebar refreshed even with dashboard == null and no native panel (got: ${texts(vv.sidebar)})", HaText.ui("panel.history") in texts(vv.sidebar))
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
            vv.setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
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
