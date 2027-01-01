/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileTimeSet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class TileTimeSetTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val deviceZone = HaLocale.deviceTimeZone
    private val previous = HaLocale.current
    private val server = HaLocale.serverTimeZone
    private val calls = mutableListOf<Call>()
    private class Call(val name: String, val data: JSONObject, val reply: (Boolean) -> Unit)
    private lateinit var tile: TileCardView
    private lateinit var entity: String
    private val row get() = checkNotNull(tile.findViewWithTag<TileTimeSet>("tile-feature:time-set"))
    private val hour get() = row.getChildAt(0) as LinearLayout
    private val minute get() = row.getChildAt(2) as LinearLayout
    private val period get() = row.getChildAt(3) as LinearLayout
    private val LinearLayout.label get() = (getChildAt(0) as TextView).text.toString()

    @Before fun setup() {
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24"), notify = false)
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("UTC") }
    }

    @After fun restore() {
        activity.setContentView(View(activity))
        HaLocale.deviceTimeZone = deviceZone
        HaLocale.reset()
        if (server != null) HaLocale.applyConfig(JSONObject().put("time_zone", server))
        HaLocale.set(previous, notify = false)
    }

    private fun report(value: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(entity, value, attrs))
        idleMainLooper()
    }

    private fun mount(
        state: String = "08:04:27",
        domain: String = "time",
        format: String? = null,
        version: String = "2027.1.0b0",
        attrs: Map<String, Any?> = emptyMap(),
        inline: Boolean = false,
    ) {
        entity = "$domain.alarm"
        report(state, attrs)
        val session = testSession(store, haConfig = { JSONObject().put("version", version) },
            callServiceThen = { d, s, data, target, done ->
                assertNull(target)
                calls += Call("$d.$s", checkNotNull(data), done)
            })
        val config = JSONObject("""{"type":"tile","entity":"$entity","features":[{"type":"time-set"}]}""")
        if (format != null) config.getJSONArray("features").getJSONObject(0).put("time_format", format)
        if (inline) config.put("features_position", "inline")
        tile = TileCardView(testContext(activity, session = session), LovelaceParser.parseCard(config))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(FrameLayout(activity).apply {
            addView(tile, FrameLayout.LayoutParams((320 * dp).toInt(), FrameLayout.LayoutParams.WRAP_CONTENT))
        })
        idleMainLooper()
        val root = activity.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec((480 * dp).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((480 * dp).toInt(), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    }

    private fun choose(menu: View, index: Int, count: Int) {
        assertTrue(menu.isEnabled)
        menu.setDropdownTouchMode(true)
        assertTrue(menu.performClick())
        idleMainLooper()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(count, rows.size)
        assertTrue(rows[index].performClick())
        idleMainLooper()
    }

    private fun sent(name: String, value: String, date: String? = null) {
        val call = calls.last()
        assertEquals(name, call.name)
        assertEquals(entity, call.data.getString("entity_id"))
        assertEquals(value, call.data.getString(if (name == "datetime.set_value") "datetime" else "time"))
        if (date != null) assertEquals(date, call.data.getString("date"))
        assertEquals(if (date != null) 3 else 2, call.data.length())
    }

    @Test fun supportedEntitiesAndVersionsOnly() {
        for (month in 10..12) {
            mount(version = "2026.$month.0")
            assertNull(tile.findViewWithTag<View>("tile-feature:time-set"))
        }
        for (domain in listOf("date", "sensor", "timer", "input_datetime")) {
            mount(domain = domain, attrs = mapOf("has_date" to true))
            assertEquals(View.GONE, row.visibility)
        }
        report("08:04", mapOf("has_time" to true))
        assertEquals(View.VISIBLE, row.visibility)
        choose(minute, 59, 60)
        sent("input_datetime.set_datetime", "08:59:00")
        mount("2027-01-31 9:04:37", "input_datetime", attrs = mapOf("has_time" to true, "has_date" to true))
        choose(hour, 11, 24)
        sent("input_datetime.set_datetime", "11:04:37", "2027-01-31")
    }

    @Test fun labelsAreNamedButtonsAndMissingStatesDisableEveryMenu() {
        mount(format = "12")
        assertEquals("android.widget.Button", hour.createAccessibilityNodeInfo().className)
        assertEquals("Hour, 8", hour.contentDescription)
        assertEquals("Minute, 04", minute.contentDescription)
        assertEquals("AM or PM, AM", period.contentDescription)
        hour.performClick()
        idleMainLooper()
        val popup = activity.shownDropdown()
        for (value in listOf("unknown", "unavailable")) {
            report(value)
            assertFalse(popup.isShowing)
            assertEquals("Hour", hour.label)
            assertEquals("Minute", minute.label)
            assertEquals("AM or PM", period.label)
            for (menu in listOf(hour, minute, period)) {
                assertFalse(menu.isEnabled)
                menu.performClick()
                assertFalse(shadowOf(activity.application).latestPopupWindow?.isShowing == true)
            }
        }
        assertTrue(calls.isEmpty())
        report("bad")
        assertTrue(minute.isEnabled)
        choose(minute, 5, 60)
        sent("time.set_value", "00:05:00")
        report("25:70:03")
        assertEquals("", minute.label)
        choose(minute, 0, 60)
        sent("time.set_value", "25:00:03")
    }

    @Test fun firstHourInTwelveHourModeIsTwelveAndNoOpDoesNotWrite() {
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12"), notify = false)
        mount("00:09:07")
        assertEquals("12", hour.label)
        assertEquals("AM", period.label)
        choose(hour, 0, 12)
        choose(minute, 9, 60)
        assertTrue(calls.isEmpty())
        choose(period, 1, 2)
        sent("time.set_value", "12:09:07")
        choose(hour, 1, 12)
        sent("time.set_value", "13:09:07")
        choose(period, 0, 2)
        sent("time.set_value", "01:09:07")
        assertEquals(3, calls.size)
        mount("1:02:03.400", format = "24")
        assertEquals("01", hour.label)
        assertEquals(View.GONE, period.visibility)
        choose(hour, 23, 24)
        sent("time.set_value", "23:02:03")
    }

    @Test fun repeatedTimeConfirmsTheOldestWriteAndAFailedReplyOnlyRemovesItsOwnSelection() {
        mount()
        choose(hour, 9, 24)
        choose(hour, 10, 24)
        choose(hour, 9, 24)
        report("09:04:27")
        calls.first().reply(false)
        idleMainLooper()
        report("10:04:27")
        assertEquals("09", hour.label)
        report("10:04:28")
        assertEquals("09", hour.label)
        calls.last().reply(false)
        idleMainLooper()
        assertEquals("10", hour.label)
        choose(minute, 7, 60)
        sent("time.set_value", "10:07:28")
        calls.last().reply(true)
        idleMainLooper()
        assertEquals("07", minute.label)
        report("22:08:00")
        assertEquals("22", hour.label)
        assertEquals("08", minute.label)
        assertEquals(4, calls.size)
    }

    @Test fun localProfileIgnoresTheServerZoneAndUsesPaddedMidnightAndNoon() {
        HaLocale.applyConfig(JSONObject().put("time_zone", "Asia/Tokyo"))
        mount("2027-01-02T02:05:08+02:00", "datetime")
        assertEquals("00", hour.label)
        choose(hour, 12, 24)
        assertEquals("12", hour.label)
        sent("datetime.set_value", "2027-01-02T12:05:08.000Z")
        report("2027-01-02T12:05:08Z")
        choose(hour, 0, 24)
        sent("datetime.set_value", "2027-01-02T00:05:08.000Z")
    }

    @Test fun datetimeUsesTheProfileDayAcrossMidnightAndDaylightSaving() {
        HaLocale.applyConfig(JSONObject().put("time_zone", "America/New_York"))
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "24", timeZone = "server"), notify = false)
        mount("2027-01-02T02:30:12.345Z", "datetime")
        assertEquals("21", hour.label)
        choose(hour, 0, 24)
        sent("datetime.set_value", "2027-01-01T05:30:12.345Z")
        report("2027-03-14T06:30:44.678Z")
        choose(hour, 2, 24)
        sent("datetime.set_value", "2027-03-14T07:30:44.678Z")
        report("2027-11-07T07:30:44Z")
        choose(hour, 1, 24)
        sent("datetime.set_value", "2027-11-07T05:30:44.000Z")
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/Los_Angeles") }
        mount("2027-11-07T07:30:44Z", "datetime")
        choose(hour, 1, 24)
        sent("datetime.set_value", "2027-11-07T06:30:44.000Z")
        report("bad")
        choose(hour, 0, 24)
        assertEquals("Hour", hour.label)
        assertEquals(4, calls.size)
    }

    @Test fun narrowTimeMenusStayOnOneLineAndKeepTheFullSpokenPeriod() {
        mount(format = "12")
        row.measure(View.MeasureSpec.makeMeasureSpec(126, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(42, View.MeasureSpec.EXACTLY))
        row.layout(0, 0, 126, 42)
        for (menu in listOf(hour, minute, period)) {
            val value = menu.getChildAt(0) as TextView
            assertEquals(1, value.maxLines)
            assertEquals(1, value.layout.lineCount)
        }
        assertEquals("AM or PM, AM", period.contentDescription)
    }

    @Test fun inlineAndStackedKeepEqualWidthsAndHourFirstInBothDirections() {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) for (language in listOf("he", "en")) {
                metrics.density = dp
                HaLocale.set(FrontendLocale(language = language), notify = false)
                for (inline in listOf(true, false)) for (format in listOf("12", "24")) {
                    mount(format = format, inline = inline)
                    assertEquals((if (inline) 36 else 42) * dp, row.height.toFloat(), 1.1f)
                    assertTrue(hour.width > 0 && hour.right < minute.left)
                    assertEquals(hour.width.toFloat(), minute.width.toFloat(), 1.1f)
                    // 4 px of padding, then the empty icon box's 10 px gap (ha-control-select-menu, frontend 20261229.0.dev0).
                    for (menu in listOf(hour, minute) + listOfNotNull(period.takeIf { format == "12" })) {
                        val text = menu.getChildAt(0)
                        assertEquals("$dp", 14 * dp, text.left.toFloat(), 0.51f)
                        assertEquals("$dp", 4 * dp, (menu.width - text.right).toFloat(), 0.51f)
                    }
                    if (format == "12") {
                        assertTrue(minute.right < period.left && period.right <= row.width)
                        assertEquals(hour.width.toFloat(), period.width.toFloat(), 1.1f)
                    } else assertEquals(View.GONE, period.visibility)
                }
            }
        } finally { metrics.density = original }
    }
}
