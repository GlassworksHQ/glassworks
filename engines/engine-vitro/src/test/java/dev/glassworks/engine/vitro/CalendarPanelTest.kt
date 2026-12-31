/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarWeeksView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaPanels
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.CalendarPanelView
import dev.glassworks.engine.vitro.panels.calendarChoices
import dev.glassworks.engine.vitro.panels.calendarExclusions
import dev.glassworks.engine.vitro.panels.calendarRoute
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.i18n.Language
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.time.Instant
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1024dp-h800dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarPanelTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val previous = HaLocale.current
    private val zone = TimeZone.getDefault()
    private lateinit var panel: CalendarPanelView
    private val web = mutableListOf<String>()
    private var version = "2026.12.0"
    private var remembered: String? = null
    private var now = Instant.parse("2026-11-12T14:30:00Z").toEpochMilli()
    private var admin = false
    private var dark = false
    private var starts = 0
    private var stateReads = 0
    private var answerStates = true
    private var states = listOf("calendar.guest")
    private var lateStates: (() -> Unit)? = null
    private var refuseStates: String? = null
    private val connections = mutableListOf<(Boolean) -> Unit>()
    private fun connection(up: Boolean) = connections.toList().forEach { it(up) }
    private var config: ((JSONObject) -> Unit)? = null
    private var color = "#27864d"
    private var registryUpdate: ((JSONObject) -> Unit)? = null
    private val followed = mutableListOf<String>()
    private var events = JSONArray("""[
        {"summary":"Museum trip","start":"2026-11-12T14:30:00Z","end":"2026-11-12T15:30:00Z","location":"Lobby"},
        {"summary":"School break","start":"2026-11-13","end":"2026-11-16"}
    ]""")
    private class Stream(val request: JSONObject, val event: (JSONObject) -> Unit, val error: (JSONObject?) -> Unit)
    private val active = mutableMapOf<String, Stream>()
    private val family get() = active.getValue("calendar.family")
    private fun calendar(id: String, name: String, state: String = "off", features: Int = 0) =
        store.putLocal(EntityState("calendar.$id", state, mapOf("friendly_name" to name, "supported_features" to features)))

    @Before fun setup() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        HaLocale.deviceZoneChanged(null)
        HaLocale.set(FrontendLocale(firstWeekday = "monday", timeFormat = "24"), notify = false)
        HaDisplay.reset()
        calendar("work", "Office")
        calendar("family", "Family", features = 7)
        store.markSnapshot(emptySet())
    }

    @After fun cleanup() {
        if (::panel.isInitialized) (panel.parent as? ViewGroup)?.removeView(panel)
        HaDisplay.reset()
        HaLocale.set(previous, notify = false)
        Language.reset()
        TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun context() = VitroCardContext(
        context = activity, store = store, haBase = FakeHaServer.BASE,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(), accessToken = { null },
        haConfig = { JSONObject().put("version", version) },
        haUser = { JSONObject().put("id", "sample").put("is_admin", admin) },
        pageStorage = { JSONObject().put("deSelectedCalendars", remembered) },
        navigate = { error("must bypass native routing") }, openMoreInfo = {}, fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} }, callService = { _, _, _, _ -> error("Unexpected write") }, now = { now },
        watchEntity = { id ->
            followed += id
            if (id == "calendar.guest") calendar("guest", "Guest")
            if (id == "calendar.yaml") calendar("yaml", "Bins")
        },
        watchConnection = { connections += it; { connections -= it } },
        watchConfig = { config = it; { config = null } },
        callWs = { msg, done ->
            when (msg.getString("type")) {
                "get_states" -> {
                    stateReads++
                    val answer = { done(true, JSONArray((states + "sensor.outside").map { JSONObject().put("entity_id", it) }), null) }
                    val failure = refuseStates
                    if (failure != null) done(false, null, JSONObject().put("code", failure)) else if (answerStates) answer() else lateStates = answer
                }
                "config/entity_registry/get_entries" ->
                    done(true, JSONObject("""{"calendar.family":{"options":{"calendar":{"color":"$color"}}}}"""), null)
                else -> error("Unexpected request")
            }
        },
        subscribeWs = { msg, event, error ->
            if (msg.optString("event_type") == "entity_registry_updated") {
                registryUpdate = event
                ({ if (registryUpdate === event) registryUpdate = null; Unit })
            } else {
                assertEquals("calendar/event/subscribe", msg.getString("type"))
                val id = msg.getString("entity_id")
                starts++
                val stream = Stream(msg, event, error)
                check(active.put(id, stream) == null)
                event(JSONObject().put("events", if (id == "calendar.family") events else JSONArray()))
                ({ if (active[id] === stream) active.remove(id); Unit })
            }
        },
    )

    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun texts(root: View = panel) = all(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun click(label: String) {
        assertTrue(label, all(panel).first { it.isShown && it.isClickable && (it.contentDescription == label || (it as? TextView)?.text == label) }.performClick())
        idle()
    }
    private fun show(width: Int = 960, height: Int = 680) {
        val ctx = context()
        panel = CalendarPanelView(ctx) { web += it }
        activity.setContentView(FrameLayout(activity).apply {
            addView(panel, FrameLayout.LayoutParams(ctx.px(width.toFloat()), ctx.px(height.toFloat())))
        })
        idle()
    }

    @Test fun routingRequiresTheRightComponentAndAccount() {
        fun panels(kind: String, admin: Boolean) = HaPanels.parse(JSONObject().put("success", true)
            .put("result", JSONObject().put("calendar", JSONObject().put("component_name", kind).put("require_admin", admin))))!!
        assertFalse(panels("calendar", true).allowsPanel("calendar", false))
        assertTrue(panels("calendar", true).allowsPanel("calendar", true))
        assertTrue(panels("calendar", false).allowsPanel("calendar", false))
        assertFalse(panels("custom", false).allowsPanel("calendar", true))
        assertTrue(panels("custom", false).frontendPanel("/calendar"))
        assertFalse(panels("calendar", false).frontendPanel("/calendar"))
        assertTrue(calendarRoute("/calendar/"))
        for (path in listOf("/calendar/x", "/calendar?date=tomorrow", "/calendar#edit", "/todo")) assertFalse(path, calendarRoute(path))
    }

    @Test fun choicesFollowHaOrderVisibilityAndTheRelease() {
        calendar("a", "Zoom", "unknown")
        calendar("b", "Missing", "unavailable")
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"calendar.family","en":"Home"},{"ei":"calendar.work","hb":true}]}"""))
        for (month in 10..12) {
            version = "2026.$month.0"
            assertEquals(listOf("Zoom", if (month == 10) "Family" else "Home"), context().calendarChoices().map { it.name })
            show()
            assertEquals(setOf("calendar.a", "calendar.family"), active.keys)
            assertTrue("Zoom" in texts())
            assertFalse("Create calendar" in texts())
        }
    }

    @Test fun changingACheckboxOnlyChangesOneStreamAndIgnoresItsLateAnswer() {
        val before = store.anyListenerCount()
        remembered = """["calendar.work","light.kitchen"]"""
        assertEquals(setOf("calendar.work"), calendarExclusions(remembered))
        assertTrue(calendarExclusions("invalid").isEmpty())
        show()
        assertEquals(setOf("calendar.family"), active.keys)
        val old = family
        click("Office")
        assertTrue(old === family)
        click("Family")
        assertEquals(setOf("calendar.work"), active.keys)
        old.event(JSONObject().put("events", events))
        idle()
        assertFalse("Museum trip" in texts())
        click("Family")
        assertTrue("Museum trip" in texts())
        (panel.parent as ViewGroup).removeView(panel)
        assertTrue(active.isEmpty())
        assertEquals(before, store.anyListenerCount())
    }

    @Test fun changingAStateIconDoesNotDismissDetailsOrRestartTheFeed() {
        show()
        click("List (7 days)")
        val before = family
        val icon = context().calendarChoices().first().icon
        val row = all(panel).single { it.isClickable && it.contentDescription == "Family" }
        val glyph = all(row).filterIsInstance<MdiIconView>().single { it.icon == icon }
        all(panel).first { it.isClickable && it.contentDescription?.contains("Museum trip") == true }.performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog()
        calendar("family", "Family", "on", features = 7)
        idle()
        assertTrue(icon != context().calendarChoices().first().icon)
        assertEquals(context().calendarChoices().first().icon, glyph.icon)
        color = "#3412ef"
        registryUpdate!!(JSONObject().put("entity_id", "calendar.family"))
        idle()
        assertTrue(row.isAttachedToWindow)
        assertEquals(android.graphics.Color.parseColor(color), glyph.tintColor)
        assertTrue("native details stayed open", dialog.isShowing)
        assertTrue(before === family)
    }

    @Test fun crossingTheLayoutBreakpointKeepsTheDialogAndOriginalRange() {
        show(360)
        val before = family
        val card = all(panel).filterIsInstance<CalendarCardView>().single()
        all(panel).first { it.isClickable && it.contentDescription?.contains("Museum trip") == true }.performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog()
        now += Duration.ofDays(1).toMillis()
        panel.layoutParams = panel.layoutParams.apply { width = context().px(960f) }
        idle()
        assertTrue("native details stayed open", dialog.isShowing)
        assertTrue(before === family)
        assertTrue(card.desktop)
        assertEquals("2026-11-12T00:00:00.000Z", family.request.getString("start"))
    }

    @Test fun togglingAPaneCheckboxKeepsTheFocusedRowAndAnnouncesItsState() {
        show()
        val row = all(panel).single { it.isClickable && it.contentDescription == "Office" }
        row.isFocusableInTouchMode = true
        assertTrue(row.requestFocus())
        assertTrue(row.createAccessibilityNodeInfo().isChecked)
        click("Office")
        assertTrue(row.isAttachedToWindow && row.hasFocus())
        assertFalse(row.createAccessibilityNodeInfo().isChecked)
        click("Office")
        assertTrue(row.createAccessibilityNodeInfo().isChecked)
    }

    @Test fun scopedDashboardDiscoversAnUnregisteredCalendarAndFollowsOnlyCalendarIds() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        show()
        assertEquals(1, stateReads)
        assertEquals(listOf("calendar.guest"), followed)
        assertEquals(setOf("calendar.guest"), active.keys)
        assertTrue("Guest" in texts())
        assertFalse(panel.isLoading)
    }

    @Test fun unansweredDiscoveryHandsOffOnceAndOnlyWhileMounted() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        answerStates = false
        show()
        show()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(listOf("/calendar"), web)
        assertEquals(2, stateReads)
    }

    @Test fun monthWeekDayListAndTodayUseDistinctRanges() {
        admin = true
        show()
        fun startsAt(day: String) = assertEquals("${day}T00:00:00.000Z", family.request.getString("start"))
        startsAt("2026-10-26")
        assertTrue("Create calendar" in texts())
        click("Week")
        startsAt("2026-11-09")
        assertTrue(texts().toString(), "School break" in texts())
        assertTrue(texts().toString(), "14:30" in texts())
        click("Day")
        startsAt("2026-11-12")
        click("Next")
        startsAt("2026-11-13")
        click("Today")
        startsAt("2026-11-12")
        click("List (7 days)")
        assertEquals(3, texts().count { it == "School break" })
        click("Month")
        startsAt("2026-10-26")
        click("Add event")
        assertEquals(listOf("/calendar"), web)
    }

    @Test fun aFailedCalendarDropsOnlyItsOwnEventsAndRefreshKeepsTheRange() {
        admin = true // hui-error-card shows the title only to administrators.
        show()
        click("Week")
        val request = family.request
        val count = starts
        active.getValue("calendar.work").event(JSONObject().put("events", JSONArray("""[{"summary":"Lunch","start":"2026-11-12","end":"2026-11-13"}]""")))
        family.event(JSONObject().put("events", JSONObject.NULL))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65))
        assertEquals(count, starts)
        assertTrue(texts().toString(), "Could not retrieve events for calendars Family" in texts())
        assertFalse("Museum trip" in texts())
        assertTrue("Lunch" in texts())
        click("Refresh")
        assertEquals(request.getString("start"), family.request.getString("start"))
        assertFalse(texts().any { "Could not retrieve" in it })
        assertTrue("Museum trip" in texts())
    }

    @Test fun aDisconnectKeepsEventsWithoutAnErrorOrRefetchLoop() {
        show()
        val count = starts
        family.error(JSONObject().put("code", "disconnected"))
        family.error(JSONObject().put("code", "send_failed"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(65))
        assertEquals(count, starts)
        assertTrue("Museum trip" in texts())
        assertFalse(all(panel).any { it is dev.glassworks.engine.vitro.ui.ErrorCardRow })
    }

    @Test fun aNonAdminSeesTheWarningWithoutItsTitle() {
        show()
        family.error(JSONObject())
        idle()
        assertTrue(all(panel).any { it is dev.glassworks.engine.vitro.ui.ErrorCardRow && it.isShown })
        assertFalse(texts().any { "Could not retrieve" in it })
        assertFalse("Museum trip" in texts())
    }

    @Test fun narrowListOpensNativeDetailsAndOnlyHandsOffWhenAsked() {
        show(360)
        assertTrue("Office" !in texts())
        assertEquals(3, texts().count { it == "School break" })
        all(panel).first { it.isClickable && it.contentDescription?.contains("Museum trip") == true }.performClick()
        idle()
        val dialog = ShadowDialog.getLatestDialog().window!!.decorView
        assertTrue("Lobby" in texts(dialog))
        assertTrue(web.isEmpty())
        all(dialog).first { it.contentDescription == "Open in Home Assistant" }.performClick()
        assertEquals(listOf("/calendar"), web)
    }

    @Test fun narrowPickerStaysOpenForMultipleChoicesAndOffersSetupOnlyToAdmins() {
        for (allowed in listOf(false, true)) {
            admin = allowed
            show(360)
            click("My calendars")
            val popup = shadowOf(activity.application).latestPopupWindow
            assertTrue(popup.isShowing)
            val menu = popup.contentView
            assertEquals(allowed, "Create calendar" in texts(menu))
            val row = all(menu).single { it.contentDescription == "Family" && it.isClickable }
            assertTrue(row.isSelected)
            row.performClick()
            idle()
            assertTrue(popup.isShowing)
            assertFalse(row.isSelected)
            assertEquals(setOf("calendar.work"), active.keys)
            row.performClick()
            idle()
            assertTrue(row.isSelected)
            assertEquals(setOf("calendar.work", "calendar.family"), active.keys)
            popup.dismiss()
            idle()
        }
    }

    @Test fun removingTheLastCalendarLeavesTheChosenWeekAndNoCreateEventAction() {
        show()
        click("Week")
        click("Next")
        val week = family.request.getString("start")
        calendar("family", "Family", "unavailable")
        calendar("work", "Office", "unavailable")
        idle()
        assertTrue(active.isEmpty())
        assertFalse("Add event" in texts())
        assertEquals("no events, and the dates are in the header", 0, all(panel).filterIsInstance<CalendarWeeksView>().single().childCount)
        calendar("family", "Family")
        idle()
        assertEquals(week, family.request.getString("start"))
        assertFalse("Add event" in texts())
    }

    @Test fun weekStartsAtLocalMidnightOnBothSidesOfTheClockChange() {
        val zone = TimeZone.getTimeZone("America/Chicago")
        val range = CalendarCardView.range("dayGridWeek", now - Duration.ofDays(11).toMillis(), zone, 1)
        assertEquals(Instant.parse("2026-10-26T05:00:00Z").toEpochMilli(), range.first)
        assertEquals(Duration.ofHours(169).toMillis(), range.second - range.first)
    }

    @Test fun aMicroWeekCellShowsTheTitleAndLeavesTheTimeInTheAccessibleName() {
        show(360)
        click("Week")
        val event = all(panel).single { it.isClickable && it.contentDescription == "14:30, Museum trip" }
        assertEquals(listOf("Museum trip"), texts(event))
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        val action = all(panel).first { it.contentDescription == "Add event" }
        fun top(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[1]
        assertEquals(context().px(48f), action.height)
        assertEquals(top(panel) + panel.height, top(grid) + grid.height)
        assertEquals(context().px(16f), top(panel) + panel.height - top(action) - action.height)
    }

    @Test fun hiddenEventsCostNoViewsEvenWhenTheMonthIsCrowded() {
        fun count(n: Int): Int {
            events = JSONArray()
            repeat(n) { i ->
                events.put(JSONObject().put("summary", "Event $i").put("start", "2026-11-12").put("end", "2026-11-15"))
            }
            show()
            val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
            assertTrue(texts(grid).any { it.startsWith("+") })
            return all(grid).size
        }
        val small = count(25)
        assertTrue("one cell per date, controls and visible events only ($small)", small < 65)
        assertEquals(small, count(1200))
    }

    @Test fun hebrewMirrorsTheCalendarPaneAndWeekdaysAtEveryDensity() {
        HaLocale.set(FrontendLocale(language = "he", firstWeekday = "sunday"), notify = false)
        val metrics = activity.resources.displayMetrics
        val old = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                show()
                click("Week")
                assertEquals("2026-11-08T00:00:00.000Z", family.request.getString("start"))
                val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
                val dates = all(grid.parent as View).filterIsInstance<TextView>().filter { it.text.toString() in setOf("יום א׳ ה-8", "שבת ה-14") }
                assertEquals(2, dates.size)
                assertTrue("first weekday at right at $dp", dates.first().left > dates.last().left)
                val pane = all(panel).first { it.contentDescription == "Family" }
                fun x(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[0]
                assertTrue("picker at right at $dp", x(pane) > x(grid))
                val add = all(panel).first { it.contentDescription == "Add event" }
                assertEquals("floating action at left at $dp", context().px(16f), x(add) - x(panel))
                assertEquals(context().px(48f), add.height)
            }
        } finally { metrics.density = old }
    }

    @Test fun picturesOfThePanelAndItsOtherViews() {
        MdiIcons.init(activity)
        assertTrue(MdiIcons.catalogSize() > 0)
        admin = true
        for (night in listOf(false, true)) for (width in listOf(360, 960)) {
            dark = night
            show(width)
            fun picture(mode: String) {
                assertFalse(panel.isLoading)
                val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                panel.draw(Canvas(bitmap))
                System.getProperty("vitro.mockupDir")?.let { dir ->
                    val file = java.io.File(dir, "calendar-$width-dark-$night-$mode.png")
                    file.parentFile?.mkdirs()
                    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                bitmap.recycle()
            }
            picture("initial")
            click("Week")
            picture("week")
            click("Day")
            picture("day")
            click(if (width == 360) "Month" else "List (7 days)")
            picture("other")
        }
    }

    /** Read off HA's own page (frontend 20261125.7) at 1.5 px per CSS px: the bar's rule, the row's insets, no side lines. */
    @Test fun theFrameAroundTheGridIsHomeAssistants() {
        admin = true
        for (rtl in listOf(false, true)) {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en", firstWeekday = "monday", timeFormat = "24"), notify = false)
            show(960, 680)
            val bitmap = android.graphics.Bitmap.createBitmap(panel.width, panel.height, android.graphics.Bitmap.Config.ARGB_8888)
            panel.draw(android.graphics.Canvas(bitmap))
            val white = bitmap.getPixel(panel.width / 2, 20)
            assertTrue("the rule is the bar's last row", bitmap.getPixel(panel.width / 2, 83) != white && bitmap.getPixel(panel.width / 2, 82) == white)
            // A row between two day numbers and no event: the grid's outer edge has no line of its own.
            val edge = if (rtl) 0 else panel.width - 1
            val y = 400
            assertEquals("rtl $rtl: the grid's side", bitmap.getPixel(edge + if (rtl) 4 else -4, y), bitmap.getPixel(edge, y))
            val boxes = all(panel).filterIsInstance<dev.glassworks.engine.vitro.ui.HaCheckbox>().filter { it.isShown }
            assertEquals(2, boxes.size)
            val r = android.graphics.Rect(0, 0, boxes[0].width, boxes[0].height).also { panel.offsetDescendantRectToMyCoords(boxes[0], it) }
            assertEquals(30, r.width())
            // 250 px of pane less its 1 px line and the row's 16.
            assertEquals("rtl $rtl", 350f, (if (rtl) panel.width - r.left else r.right).toFloat(), 1f)
            bitmap.recycle()
        }
    }

    /** `#calendar` and FullCalendar's view are the card's color, the bars over them the page's (ha-full-calendar.ts:787). */
    @Test fun theListAndTheGridAreTheCardsColorDownToTheEdge() {
        val many = events
        for (isDark in listOf(false, true)) for (none in listOf(false, true)) for ((w, h) in listOf(480 to 1280, 720 to 1280, 960 to 480, 1080 to 720)) {
            dark = isDark
            events = if (none) JSONArray() else many
            show(w, h)
            val theme = ThemeResolver.resolve(ThemeCatalog(), isDark)
            val bitmap = android.graphics.Bitmap.createBitmap(panel.width, panel.height, android.graphics.Bitmap.Config.ARGB_8888)
            panel.draw(android.graphics.Canvas(bitmap))
            val what = "$w by $h, dark $isDark, empty $none"
            // Between the title's row and the view, then low in the view, at both of its sides.
            val pane = if (w > 750) 376 else 0
            assertEquals("the title's row, $what", theme.backgroundColor, bitmap.getPixel(pane + 4, 90))
            // Clear of every grid line and number at these sizes.
            val y = bitmap.height * 11 / 20
            val ink = theme.primaryTextColor
            val shade = Math.round(android.graphics.Color.alpha(ink) * 0.08f) / 255f
            fun mix(a: Int, b: Int) = Math.round(a * shade + b * (1 - shade))
            val card = theme.cardBackgroundColor
            val expected = if (!none || w > 870) card else android.graphics.Color.rgb(
                mix(android.graphics.Color.red(ink), android.graphics.Color.red(card)), mix(android.graphics.Color.green(ink), android.graphics.Color.green(card)),
                mix(android.graphics.Color.blue(ink), android.graphics.Color.blue(card)))
            for (x in listOf(pane + 4, bitmap.width - 4)) {
                val got = bitmap.getPixel(x, y)
                assertTrue("the view at $x, $what: ${Integer.toHexString(got)}, not ${Integer.toHexString(expected)}",
                    listOf(0, 8, 16).all { kotlin.math.abs((got shr it and 255) - (expected shr it and 255)) <= 1 })
            }
            bitmap.recycle()
        }
        events = many
    }

    /** FullCalendar 7's week has its dates in the header and no numbers (`computeFallbackHeaderFormat`, `showDayNumbers`). */
    @Test fun theWeeksDatesAreInItsHeader() {
        for ((language, days) in listOf(
            "en" to listOf("Mon 9", "Thu 12", "Sun 15"), "de" to listOf("Mo. 9", "Do. 12", "So. 15"), "fr" to listOf("lun. 9", "jeu. 12", "dim. 15"),
            "ja" to listOf("9日(月)", "12日(木)", "15日(日)"),
        )) {
            HaLocale.set(FrontendLocale(language = language, firstWeekday = "monday", timeFormat = "24"), notify = false)
            assertEquals(language, days, listOf(9, 12, 15).map { CalendarCardView.dayHeader(Instant.parse("2026-11-%02dT12:00:00Z".format(it)).toEpochMilli(), TimeZone.getTimeZone("UTC"), short = true) })
        }
        HaLocale.set(FrontendLocale(firstWeekday = "monday", timeFormat = "24"), notify = false)
        show()
        click("Week")
        assertTrue(texts().toString(), texts().containsAll(listOf("Mon 9", "Thu 12", "Sun 15")))
        assertFalse(texts().toString(), "12" in texts())
    }

    /** Where HA's page puts a week's events at 1.5 px per CSS px (frontend 20261125.7): the first two of a day, and a bar. */
    @Test fun aWeeksEventsSitWhereHomeAssistantsDo() {
        events = JSONArray("""[
            {"summary":"Planning","start":"2026-11-12T09:00:00Z","end":"2026-11-12T09:30:00Z"},
            {"summary":"Museum trip","start":"2026-11-12T14:30:00Z","end":"2026-11-12T15:30:00Z"},
            {"summary":"School break","start":"2026-11-13","end":"2026-11-16"}
        ]""")
        for ((size, rows) in listOf((480 to 1280) to listOf(273 to 305, 307 to 340, 273 to 305), (1080 to 720) to listOf(223 to 258, 259 to 294, 223 to 257))) {
            show(size.first, size.second)
            click("Week")
            val shown = listOf("09:00, Planning", "14:30, Museum trip", "School break").map { name ->
                val v = all(panel).first { it.isShown && it.contentDescription == name }
                android.graphics.Rect(0, 0, v.width, v.height).also { panel.offsetDescendantRectToMyCoords(v, it) }
            }
            for ((k, r) in shown.withIndex()) {
                assertEquals("$size: event $k starts at", rows[k].first, r.top)
                assertEquals("$size: event $k ends at", rows[k].second.toFloat(), r.bottom.toFloat(), 1f)
            }
        }
    }

    @Test fun beforeNovemberTheHeadersAreFullCalendar6s() {
        val thursday = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
        val utc = TimeZone.getTimeZone("UTC")
        for ((language, day, week) in listOf(Triple("en", "Thursday", "Thu 11/12"), Triple("de", "Donnerstag", "Do. 12.11."), Triple("fr", "jeudi", "jeu. 12/11"))) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            assertEquals(language, day, CalendarCardView.dayHeader(thursday, utc, older = true))
            assertEquals(language, week, CalendarCardView.dayHeader(thursday, utc, short = true, older = true))
        }
        HaLocale.set(FrontendLocale(firstWeekday = "monday", timeFormat = "24"), notify = false)
        for ((release, day, week) in listOf(Triple("2026.10.4", "Thursday", "Thu 11/12"), Triple("2026.11.3", "Thursday 12", "Thu 12"))) {
            version = release
            show()
            click("Week")
            assertTrue("$release: ${texts()}", week in texts())
            click("Day")
            assertTrue("$release: ${texts()}", day in texts())
        }
    }

    @Test fun aCalendarDeletedSinceAnEarlierDashboardIsNotAChoice() {
        store.clear()
        calendar("old", "Old club")
        // The registry can still name it: Home Assistant lists states (data/calendar.ts, getCalendars).
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"calendar.old"}]}"""))
        store.markSnapshot(setOf("light.kitchen"))
        show()
        assertEquals(setOf("calendar.guest"), active.keys)
        assertFalse("Old club" in texts())
        // Back in Home Assistant while the page is open.
        calendar("old", "Old club")
        idle()
        assertTrue("Old club" in texts())
    }

    /** One without a registry entry, from YAML: only the states name it. */
    @Test fun aCalendarThatComesAsHomeAssistantStartsIsAskedForAgain() {
        for (again in listOf<() -> Unit>({ connection(true) }, { config!!(JSONObject().put("state", "RUNNING")) })) {
            store.clear()
            store.markSnapshot(setOf("light.kitchen"))
            states = listOf("calendar.guest")
            version = "2026.12.0"
            show()
            config!!(JSONObject().put("state", "STARTING"))
            assertFalse("Bins" in texts())
            states = listOf("calendar.guest", "calendar.yaml")
            again()
            idle()
            assertTrue(texts().toString(), "Bins" in texts())
            // A later question that goes wrong changes nothing.
            answerStates = false
            connection(false)
            connection(true)
            idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
            assertTrue("Bins" in texts())
            assertTrue(web.isEmpty())
            answerStates = true
        }
    }

    /**
     * Home Assistant restarts under the open page: until it runs, its states come back an integration at a time. The
     * calendars stay in the list meanwhile, and one that's really gone goes once it runs.
     */
    @Test fun calendarsStayInTheListWhileHomeAssistantRestarts() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        states = listOf("calendar.guest", "calendar.yaml")
        show()
        fun shown() = listOf("Guest", "Bins").filter { it in texts() }
        assertEquals(listOf("Guest", "Bins"), shown())
        val streams = starts

        connection(false)
        states = emptyList()
        connection(true)
        config!!(JSONObject().put("state", "NOT_RUNNING"))
        store.applyCompressedEvent(JSONObject().put("a", JSONObject()), snapshotScope = setOf("calendar.guest", "calendar.yaml"))
        calendar("guest", "Guest", "unavailable")
        idle()
        assertEquals("while it starts", listOf("Guest", "Bins"), shown())
        assertEquals("their events aren't asked for again", streams, starts)

        states = listOf("calendar.guest")
        calendar("guest", "Guest")
        config!!(JSONObject().put("state", "RUNNING"))
        idle()
        assertEquals("once it runs", listOf("Guest"), shown())
        assertTrue(web.isEmpty())
    }

    /** The usual: a connection lost and back asks once, for Home Assistant's config is in before its states. */
    @Test fun aConnectionBackToARunningHomeAssistantAsksOnce() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        show()
        val asked = stateReads
        answerStates = false
        connection(false)
        connection(true)
        config!!(JSONObject().put("state", "RUNNING"))
        idle()
        states = emptyList()
        lateStates!!()
        idle()
        assertEquals(asked + 1, stateReads)
        assertFalse("Guest" in texts())
    }

    /** Its entry names it. Asked again then, not on a timer. */
    @Test fun aCalendarRegisteredLaterComesWithoutOpeningThePageAgain() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        show()
        val asked = stateReads
        store.renotifyAll()
        idle()
        assertEquals("nothing new in the registry", asked, stateReads)
        states = listOf("calendar.guest", "calendar.yaml")
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"calendar.guest"}]}"""))
        store.renotifyAll()
        idle()
        assertEquals(asked + 1, stateReads)
        assertTrue(texts().toString(), "Bins" in texts())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertEquals("no polling", asked + 1, stateReads)
    }

    @Test fun aQuestionLostWithTheConnectionWaitsForItAndARefusedOneDoesNot() {
        store.clear()
        store.markSnapshot(setOf("light.kitchen"))
        refuseStates = "disconnected"
        show()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4))
        assertTrue("it waits", web.isEmpty())
        refuseStates = null
        connection(true)
        idle()
        assertTrue("Guest" in texts())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertTrue(web.isEmpty())

        for ((why, wait) in listOf("disconnected" to 5L, "unknown_error" to 0L)) {
            web.clear()
            store.clear()
            store.markSnapshot(setOf("light.kitchen"))
            refuseStates = why
            show()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(wait))
            assertEquals(why, listOf("/calendar"), web)
        }
    }

    @Test fun aCalendarThatComesWhileTheStatesAreOnTheirWayStays() {
        store.clear()
        calendar("old", "Old club")
        store.markSnapshot(setOf("light.kitchen"))
        answerStates = false
        show()
        // Another subscription brings it between the question and an answer that was written before.
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"calendar.late"},{"ei":"calendar.old"}]}"""))
        calendar("late", "Late shift")
        lateStates!!()
        idle()
        assertTrue(texts().toString(), "Late shift" in texts())
        assertFalse("Old club" in texts())
    }

    @Test fun anAnswerDuringADragWaitsForTheFinger() {
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        val place = Rect().also { grid.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(grid, it) }
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, y: Float, after: Long) {
            val e = android.view.MotionEvent.obtain(at, at + after, action, place.exactCenterX(), y, 0)
            panel.dispatchTouchEvent(e)
            e.recycle()
        }
        val y = place.exactCenterY()
        send(android.view.MotionEvent.ACTION_DOWN, y, 0)
        for (i in 1..10) send(android.view.MotionEvent.ACTION_MOVE, y + i * 4, i * 100L)
        events.put(JSONObject().put("summary", "New").put("start", "2026-11-10").put("end", "2026-11-11"))
        family.event(JSONObject().put("events", events))
        idle()
        assertTrue("the month under the finger", grid.isAttachedToWindow)
        val before = numbers(grid).first().top
        send(android.view.MotionEvent.ACTION_MOVE, y + 48, 1100)
        assertEquals("the drag goes on", 8, numbers(grid).first().top - before)
        send(android.view.MotionEvent.ACTION_MOVE, y + 48, 2500)
        send(android.view.MotionEvent.ACTION_UP, y + 48, 2600)
        idle()
        assertFalse("then it's drawn", grid.isAttachedToWindow)
        assertTrue(all(panel).any { it.isClickable && it.contentDescription?.contains("New") == true || (it as? TextView)?.text?.startsWith("+") == true })
    }

    private fun key(grid: View, code: Int) = grid.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))

    /** Where the focused day's week is in the grid: its top and bottom, from the ring the grid draws. */
    private fun focused(grid: View) = Rect().also(grid::getFocusedRect)

    @Test fun tabBringsAHalfVisibleWeekInWhole() {
        events = JSONArray()
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        repeat(9) { grid.accessibilityNodeProvider!!.performAction(-1, android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null) }
        grid.isFocusableInTouchMode = true
        assertTrue(grid.requestFocus())
        var week = 0
        repeat(41) {
            assertTrue(key(grid, android.view.KeyEvent.KEYCODE_TAB))
            val r = focused(grid)
            week = maxOf(week, r.height())
            assertTrue("day ${it + 1}: $r in ${grid.height}", r.top >= 0 && r.bottom <= grid.height && r.height() >= context().px(29f))
        }
        assertFalse(grid.canScrollVertically(1))
    }

    @Test fun theKeyboardKeepsItsPlaceWhenAWheelScrollsItAway() {
        events = JSONArray()
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        fun scroll(action: Int) = repeat(9) { grid.accessibilityNodeProvider!!.performAction(-1, action, null) }
        scroll(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        grid.isFocusableInTouchMode = true
        assertTrue(grid.requestFocus())
        repeat(2) { key(grid, android.view.KeyEvent.KEYCODE_DPAD_RIGHT) }
        // On October 28, the first week's third day. A wheel or TalkBack takes it out of sight.
        scroll(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        assertFalse(grid.canScrollVertically(1))
        key(grid, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        assertFalse("back in sight", grid.canScrollVertically(-1))
        for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) grid.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_ENTER))
        idle()
        assertEquals("2026-10-29T00:00:00.000Z", family.request.getString("start"))
    }

    /** The lines between the weeks are the grid's own drawing, the numbers views in it: both move before the frame is drawn. */
    @Test fun aFlingMovesTheWeekLinesWithTheirNumbers() {
        events = JSONArray()
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        val moved = grid.getChildAt(0).top
        val at = android.os.SystemClock.uptimeMillis()
        val y = Rect().also { grid.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(grid, it) }.top + 5f
        for (i in 0..5) {
            val e = android.view.MotionEvent.obtain(at, at + i * 2L, if (i == 0) 0 else 2, 100f, y + i * 8, 0)
            panel.dispatchTouchEvent(e); e.recycle()
        }
        android.view.MotionEvent.obtain(at, at + 11, 1, 100f, y + 40, 0).let { panel.dispatchTouchEvent(it); it.recycle() }
        val drawn = grid.getChildAt(0).top
        val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        val before = grid.getChildAt(0).top
        panel.draw(Canvas(bitmap))
        assertEquals("drawing moves nothing", before, grid.getChildAt(0).top)
        bitmap.recycle()
        val tops = (1..25).map { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80)); grid.getChildAt(0).top }
        assertTrue("$moved, $drawn", grid.getChildAt(0).top > drawn)
        assertFalse("a hard fling reaches the first week: from $moved, let go at $drawn, then $before, $tops, shown ${grid.isAttachedToWindow}", grid.canScrollVertically(-1))
    }

    /** FullCalendar's prev and next go from the start of the week shown (buildPrev, buildNext), in 6.1.21 and in 7. */
    @Test fun anotherWeekOpensOnItsFirstDay() {
        for (release in listOf("2026.10.4", "2026.12.0")) {
            version = release
            show()
            fun startsAt(day: String) = assertEquals(release, "${day}T00:00:00.000Z", family.request.getString("start"))
            click("Week")
            click("Next")
            click("Day")
            startsAt("2026-11-16")
            click("Week")
            click("Previous")
            click("Previous")
            click("Day")
            startsAt("2026-11-02")
            click("Today")
            click("Week")
            click("Day")
            startsAt("2026-11-12")
        }
    }

    @Test fun aTimeWithoutAnOffsetIsTheCalendarsOwn() {
        val chicago = TimeZone.getTimeZone("America/Chicago")
        fun parsed(start: String, end: String) = CalendarCardView.parseEvents(
            JSONArray().put(JSONObject().put("summary", "Late").put("start", start).put("end", JSONObject().put("dateTime", end))), "calendar.family", chicago,
        ).single().let { listOf(it.startMs, it.endMs).map { ms -> Instant.ofEpochMilli(ms).toString() } }
        assertEquals(listOf("2026-11-13T05:30:00Z", "2026-11-13T05:45:30.250Z"), parsed("2026-11-12T23:30:00", "2026-11-12T23:45:30.25"))
        assertEquals(listOf("2026-07-02T04:30:00Z", "2026-07-02T04:45:00Z"), parsed("2026-07-01 23:30", "2026-07-01T23:45"))
        assertEquals("with an offset, as before", listOf("2026-11-12T23:30:00Z", "2026-11-12T23:45:00Z"), parsed("2026-11-12T23:30:00Z", "2026-11-12T17:45:00-06:00"))
    }

    @Test fun anEventWithoutAnEndIsLeftOut() {
        events = JSONArray("""[{"summary":"Endless","start":"2026-11-12T10:00:00Z","end":""},{"summary":"Open","start":"2026-11-12"},
            {"summary":"Fine","start":"2026-11-12","end":"2026-11-13"}]""")
        show()
        click("Day")
        assertTrue("Fine" in texts())
        assertFalse(texts().toString(), "Endless" in texts() || "Open" in texts())
    }

    @Test fun anEventWithoutATitleSortsFirstAndHasAWordInTheUsersLanguage() {
        events = JSONArray("""[{"summary":"Alpha","start":"2026-11-12","end":"2026-11-13"},{"summary":" ","start":"2026-11-12","end":"2026-11-13"}]""")
        for ((language, word) in listOf("en" to "Untitled event", "de" to "Termin ohne Titel")) {
            HaLocale.set(FrontendLocale(language = language, firstWeekday = "monday", timeFormat = "24"), notify = false)
            Language.setProfile(language)
            show(360)
            assertEquals(language, listOf(word, "Alpha"), texts().filter { it == word || it == "Alpha" })
            all(panel).first { it.isClickable && it.contentDescription?.contains(word) == true }.performClick()
            idle()
            assertTrue(language, word in texts(ShadowDialog.getLatestDialog().window!!.decorView))
        }
    }

    private fun crowd() {
        events = JSONArray()
        // Every day of the month's six weeks, and the days around them.
        val first = java.time.LocalDate.parse("2026-10-20")
        for (day in 0L..55L) repeat(6) { i ->
            events.put(JSONObject().put("summary", "Event $i").put("start", "${first.plusDays(day)}").put("end", "${first.plusDays(day + 1)}"))
        }
    }

    private fun drag(root: View, x: Float, from: Float, to: Float) {
        val at = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, y: Float, after: Long) {
            val e = android.view.MotionEvent.obtain(at, at + after, action, x, y, 0)
            root.dispatchTouchEvent(e)
            e.recycle()
        }
        send(android.view.MotionEvent.ACTION_DOWN, from, 0)
        for (i in 1..20) send(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * i / 20, i * 100L)
        // Held still before the finger lifts: no fling.
        send(android.view.MotionEvent.ACTION_MOVE, to, 2500)
        send(android.view.MotionEvent.ACTION_UP, to, 2600)
        idle()
    }

    private fun numbers(grid: View) = all(grid).filterIsInstance<TextView>().filter { it.text.isNotEmpty() && it.text.all(Char::isDigit) }

    @Test fun aLowMonthScrollsToItsLastWeekAndBack() {
        crowd()
        for ((w, h) in listOf(480 to 480, 320 to 320, 640 to 320, 960 to 300)) {
            show(w, h)
            click("Month")
            val month = family.request.getString("start")
            val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
            fun whole(v: View) = v.top >= 0 && v.bottom <= grid.height
            val place = Rect().also { grid.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(grid, it) }
            val far = 600f * activity.resources.displayMetrics.density
            // From the middle of the grid, where the events are: none of them opens.
            drag(panel, place.exactCenterX(), place.exactCenterY(), place.exactCenterY() - far)
            assertTrue("the last week at $w by $h", whole(numbers(grid).last()))
            val more = all(grid).filterIsInstance<TextView>().last { it.isClickable && it.text.startsWith("+") }
            assertTrue("its +N at $w by $h: ${more.bottom} of ${grid.height}", whole(more) && more.top > numbers(grid).last().top)
            System.getProperty("vitro.mockupDir")?.let { dir ->
                val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
                panel.draw(Canvas(bitmap))
                java.io.File(dir).mkdirs()
                java.io.File(dir, "calendar-low-$w-$h.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            assertEquals("still the month", month, family.request.getString("start"))
            assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
            // New events leave it where it is.
            val top = numbers(grid).last().top
            family.event(JSONObject().put("events", events))
            idle()
            val again = all(panel).filterIsInstance<CalendarWeeksView>().single()
            assertEquals("kept at $w by $h", top, numbers(again).last().top)
            drag(panel, place.exactCenterX(), place.exactCenterY(), place.exactCenterY() + far)
            assertTrue("the first week at $w by $h", again.getChildAt(0).top >= 0)
        }
    }

    @Test fun aTapAfterScrollingOpensTheDayUnderTheFinger() {
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        val place = Rect().also { grid.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(grid, it) }
        assertTrue("it scrolls", grid.canScrollVertically(1))
        drag(panel, place.left + 40f, place.exactCenterY(), place.exactCenterY() - 900f)
        assertFalse(grid.canScrollVertically(1))
        val monday = numbers(grid).last { it.text == "30" }
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val e = android.view.MotionEvent.obtain(100, 120, action, place.left + monday.left + 1f, place.top + monday.bottom - 2f, 0)
            panel.dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
        assertEquals("2026-11-30T00:00:00.000Z", family.request.getString("start"))
    }

    /** As the entities card's rows: past the month's end the page moves on in the same drag. */
    @Test fun aLowCalendarCardScrollsItsMonthAndThenThePage() {
        val ctx = context()
        val card = CalendarCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"calendar","entities":["calendar.family"]}""")))
        val page = ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(card, LinearLayout.LayoutParams(ctx.px(324f), ctx.px(240f)))
                addView(View(activity), LinearLayout.LayoutParams(10, 5000))
            })
        }
        activity.setContentView(page)
        idle()
        val grid = all(card).filterIsInstance<CalendarWeeksView>().single()
        assertTrue(grid.canScrollVertically(1))
        val y = ctx.px(215f).toFloat()
        // It starts at today's week, near its end: back to its first one.
        drag(page, ctx.px(160f).toFloat(), y, y + ctx.px(210f))
        assertFalse(grid.canScrollVertically(-1))
        drag(page, ctx.px(160f).toFloat(), y, y - ctx.px(30f))
        assertTrue(grid.canScrollVertically(-1))
        assertEquals("the month first", 0, page.scrollY)
        drag(page, ctx.px(160f).toFloat(), y, y - ctx.px(210f))
        assertFalse(grid.canScrollVertically(1))
        assertTrue("then the page", page.scrollY > 0)
    }

    @Test fun talkBackAndKeysReachTheWeeksOutOfSight() {
        events = JSONArray()
        show(320, 320)
        click("Month")
        val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
        val forward = android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        assertTrue(grid.accessibilityNodeProvider!!.performAction(-1, forward, null))
        repeat(9) { grid.accessibilityNodeProvider!!.performAction(-1, forward, null) }
        assertFalse(grid.canScrollVertically(1))
        repeat(9) { grid.accessibilityNodeProvider!!.performAction(-1, android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null) }
        assertFalse(grid.canScrollVertically(-1))
        grid.isFocusableInTouchMode = true
        assertTrue(grid.requestFocus())
        repeat(30) { grid.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN)) }
        assertFalse("the last week", grid.canScrollVertically(1))
    }

    @Test fun moreInAWeekOpensAtItsDay() {
        crowd()
        for (language in listOf("en", "he")) {
            HaLocale.set(FrontendLocale(language = language, firstWeekday = "monday", timeFormat = "24"), notify = false)
            show(960, 260)
            all(panel).filter { it.isClickable && it.contentDescription != null && it.parent is dev.glassworks.engine.vitro.cards.CalendarToggleGroup }[1].performClick()
            idle()
            val grid = all(panel).filterIsInstance<CalendarWeeksView>().single()
            val links = all(grid).filterIsInstance<TextView>().filter { it.isClickable && it.text.contains("+") }
            assertEquals(language, 7, links.size)
            val link = links[3]
            link.performClick()
            idle()
            val popup = shadowOf(activity.application).latestPopupWindow
            val place = (popup.contentView as ViewGroup).getChildAt(0).layoutParams as FrameLayout.LayoutParams
            val at = IntArray(2).also(link::getLocationInWindow)
            val (side, day) = if (language == "he") place.leftMargin + place.width to at[0] + link.width else place.leftMargin to at[0]
            assertTrue("$language: $side by $day", kotlin.math.abs(side - day) <= context().px(6f))
            // Its top is the view's, over the weekday names (alignParentTop, alignGridTop).
            val top = IntArray(2).also((grid.parent as View)::getLocationInWindow)[1]
            assertTrue("$language: ${place.topMargin} by $top", kotlin.math.abs(place.topMargin - top) <= context().px(2f))
            popup.dismiss()
            idle()
        }
    }
}
