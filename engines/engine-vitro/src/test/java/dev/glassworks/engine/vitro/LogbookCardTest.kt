/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDate
import dev.glassworks.engine.vitro.cards.LogbookInlineLine
import dev.glassworks.engine.vitro.cards.LogbookItem
import dev.glassworks.engine.vitro.cards.LogbookList
import dev.glassworks.engine.vitro.cards.LogbookRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/**
 * HA's logbook card as `ha-logbook-entry` draws its inline rows (frontend 20261125.1): the cause badge names the person
 * who made a change, and a narrow card wraps the value and lets the time run on over the chevron, as HA's flex row does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookCardTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** 2026-11-12 10:08 in Chicago, as the parity harness's fixed instant. */
    private val now = 1_794_499_680_000L
    private val nowSec = now / 1000.0
    private val calls = ArrayList<JSONObject>()

    private fun card(
        rows: JSONArray, admin: Boolean = true, title: String? = null, store: EntityStore = EntityStore(),
        fontScale: Float = 1f, stream: ((JSONObject) -> Unit) -> Unit = {},
    ): LogbookCardView {
        store.putLocal(EntityState("light.accent", "on", mapOf("friendly_name" to "Accent")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(fontScale = fontScale), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", admin) },
            callWs = { msg, done ->
                calls += msg
                done(true, JSONArray().put(JSONObject().put("id", "user-alex").put("name", "Alex Doe").put("system_generated", false)), null)
            },
            subscribeWs = { _, onEvent, _ -> stream(onEvent); onEvent(JSONObject().put("events", oldestFirst(rows))); {} },
            now = { now },
        )
        val titled = title?.let { """, "title": "$it"""" } ?: ""
        return LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["light.accent"]$titled}""")))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun inlineRowScalesWith24HourTime() = checkInlineRow("24", 4.5f)

    @Test
    @Config(qualifiers = "hdpi")
    fun inlineRowScalesWith12HourTime() = checkInlineRow("12", 6f)

    private fun checkInlineRow(format: String, em: Float) {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(timeFormat = format), notify = false)
            val c = card(JSONArray().put(row("on", 60.0)), fontScale = 1.25f)
            showAt(c, 324)
            val line = all(c).filterIsInstance<LogbookInlineLine>().single()
            val labels = all(line).filterIsInstance<TextView>()
            val time = LogbookCardView.timeText(now - 60_000)
            val chip = labels.single { it.text.toString() == time }
            val value = labels.single { it !== chip && it.text.isNotEmpty() }
            assertEquals("inline value", 14f * 1.5f * 1.25f, value.textSize, 0.001f)
            assertEquals("time", 12f * 1.5f * 1.25f, chip.textSize, 0.001f)
            assertEquals("minimum time width", Math.round(em * chip.textSize), chip.minWidth)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun emptyMessageTracksTheThemeScale() = checkEmptySize(1.25f)

    @Test
    @Config(qualifiers = "hdpi")
    fun emptyMessageIgnoresAndroidFontScale() {
        val previous = RuntimeEnvironment.getFontScale()
        try {
            RuntimeEnvironment.setFontScale(1.3f)
            checkEmptySize(1f)
        } finally {
            RuntimeEnvironment.setFontScale(previous)
        }
    }

    private fun checkEmptySize(scale: Float) {
        val c = card(JSONArray(), fontScale = scale)
        showAt(c, 324)
        val message = all(c).filterIsInstance<TextView>().single { it.isShown && it.text.isNotEmpty() }
        assertEquals(14f * 1.5f * scale, message.textSize, 0.001f)
    }

    /** As Home Assistant's logbook stream sends its rows. */
    private fun oldestFirst(rows: JSONArray) = JSONArray((0 until rows.length()).map(rows::getJSONObject).sortedBy { it.getDouble("when") })

    /** The day headers and rows in the list, from its top, whichever item each is in. */
    private fun parts(list: LogbookList): List<View> =
        (0 until list.childCount).map { list.getChildAt(it) as LogbookItem }.flatMap { item -> (0 until item.childCount).map(item::getChildAt) }

    private fun topOf(part: View) = (part.parent as View).top + part.top

    private fun row(state: String, agoSec: Double, vararg extra: Pair<String, Any?>) =
        JSONObject().put("entity_id", "light.accent").put("state", state).put("when", nowSec - agoSec).apply {
            extra.forEach { (k, v) -> put(k, v) }
        }

    /** A change a person made: its row has the cause's 20 px badge before the time. */
    private fun byAlex(state: String, agoSec: Double) = row(state, agoSec, "context_user_id" to "user-alex", "context_event_type" to "call_service",
        "context_domain" to "light", "context_service" to "turn_on")

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun show(c: View, widthCss: Int) {
        activity.setContentView(c)
        val dp = activity.resources.displayMetrics.density
        repeat(2) {
            c.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /**
     * [show] with the card's size given to the activity too: its own pass would lay the card out at the screen's width
     * (480 px) and leave its text views holding that wide layout under a cached narrow measure.
     */
    private fun showAt(c: View, widthCss: Int) {
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(c, ViewGroup.LayoutParams((widthCss * dp).toInt(), (400 * dp).toInt()))
        repeat(8) {
            c.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w1400dp-h900dp-hdpi")
    fun aDragInItsListScrollsTheListNotTheDashboard() {
        val c = card(JSONArray().apply { for (i in 1..30) put(row(if (i % 2 == 0) "on" else "off", 60.0 * i)) })
        val outer = android.widget.ScrollView(activity).apply {
            addView(android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(c, android.widget.LinearLayout.LayoutParams(486, 564))
                addView(View(activity), android.widget.LinearLayout.LayoutParams(486, 3000))
            })
        }
        activity.setContentView(outer)
        fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
        idle()
        val list = all(c).filterIsInstance<LogbookList>().single()
        assertTrue("there's something to scroll", list.childCount < list.count)
        fun drag(by: Float) {
            val t = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, y: Float, dt: Long) = android.view.MotionEvent.obtain(t, t + dt, action, 200f, y, 0).let { outer.dispatchTouchEvent(it); it.recycle() }
            send(android.view.MotionEvent.ACTION_DOWN, 500f, 0)
            for (i in 1..20) send(android.view.MotionEvent.ACTION_MOVE, 500f - by * i / 20, 10L * i)
            send(android.view.MotionEvent.ACTION_UP, 500f - by, 400)
            idle()
        }
        drag(150f)
        assertTrue("the list scrolled: ${list.firstVisiblePosition}", list.firstVisiblePosition > 0 || list.getChildAt(0).top < -50)
        assertEquals("the dashboard stayed", 0, outer.scrollY)
        // At its end the dashboard takes over.
        list.setSelection(list.count - 1)
        idle()
        drag(300f)
        assertTrue("then the dashboard: ${outer.scrollY}", outer.scrollY > 50)
    }

    @Test
    fun aChangeAPersonMadeShowsTheirInitialsWhereTheIntegrationsIconWas() {
        val c = card(JSONArray().put(row("on", 600.0, "context_user_id" to "user-alex", "context_event_type" to "call_service",
            "context_domain" to "light", "context_service" to "turn_on")))
        show(c, 324)
        // computeRowCause: the user before the context (a light service call); ha-user-badge's initials.
        assertTrue(calls.isNotEmpty() && calls.all { it.getString("type") == "config/auth/list" })
        assertTrue(texts(c).toString(), "AD" in texts(c))
    }

    @Test fun latePersonRefreshForAdminPrefersThePersonThenFallsBackToTheAccount() {
        checkLatePerson(admin = true)
    }

    @Test fun latePersonRefreshForNonAdminUsesOnlyPersons() {
        checkLatePerson(admin = false)
    }

    private fun checkLatePerson(admin: Boolean) {
        val store = EntityStore()
        val c = card(JSONArray().put(byAlex("on", 600.0)), admin = admin, store = store)
        show(c, 324)
        assertEquals(admin, "AD" in texts(c))
        assertEquals(admin, calls.isNotEmpty())
        assertTrue(calls.all { it.getString("type") == "config/auth/list" })
        val requestsAtOpen = calls.size
        fun person(name: String, userId: String) {
            store.putLocal(EntityState("person.alex", "home", mapOf("friendly_name" to name, "user_id" to userId)))
            shadowOf(Looper.getMainLooper()).idle()
        }

        // The state is already cached by another card when the registry first lists this person.
        person("Sam Lane", "user-alex")
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"person.alex"}],"entity_categories":{}}"""))
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(c).toString(), "SL" in texts(c) && "AD" !in texts(c))
        person("Robin Lane", "user-alex")
        assertTrue(texts(c).toString(), "RL" in texts(c) && "SL" !in texts(c))
        person("Robin Lane", "another-user")
        assertFalse("RL" in texts(c))
        assertEquals(admin, "AD" in texts(c))
        assertEquals("refresh reuses the account list", requestsAtOpen, calls.size)
    }

    @Test
    fun aNonAdminWithoutPersonsSeesTheContextsIcon() {
        val c = card(JSONArray().put(row("on", 600.0, "context_user_id" to "user-alex", "context_event_type" to "call_service",
            "context_domain" to "light", "context_service" to "turn_on")), admin = false)
        show(c, 324)
        assertTrue(calls.isEmpty())
        assertFalse(texts(c).toString(), "AD" in texts(c))
    }

    @Test
    fun aNarrowCardWrapsTheValueAndTheTimeRunsOnOverTheChevron() {
        val c = card(JSONArray().put(row("off", 600.0)))
        show(c, 150)
        val line = all(c).filterIsInstance<LogbookInlineLine>().single()
        val value = all(line).filterIsInstance<TextView>().first()
        val time = all(line).filterIsInstance<TextView>().last()
        val dp = activity.resources.displayMetrics.density
        // 150 px less 32 of padding, the 28 px node and 8 px: an 82 px body. Its content (50 px, the chevron's 32 off)
        // holds the time chip (72 px) and the 8 px gap before it, so the value keeps nothing and sets a letter a line.
        assertEquals("Off", value.text.toString())
        assertEquals(3, value.lineCount)
        assertTrue("${line.height} px tall", line.height >= (3 * 22.4f * dp).toInt() - 1)
        // The time chip starts 8 px after the value's empty box and runs on over the chevron (the content ends 32 px
        // before the line does).
        assertEquals((8 * dp).toInt(), time.left)
        assertTrue("the time ends at ${time.right}, past the content's ${line.width - (32 * dp).toInt()} px", time.right > line.width - (32 * dp).toInt())
        // Nothing between the chip and the card's scroller clips to its padding: the row's 16 px end padding would cut
        // "9:03:00 A" 24 px short of the card's edge, where HA's runs on to it (t-logbook-added-to-removed at 150).
        var up = line.parent as View
        while (up !== c) {
            if (up is ViewGroup && up !== c) assertTrue("${up.javaClass.simpleName} clips to its ${up.paddingRight} px end padding", !up.clipToPadding || up.paddingRight == 0)
            up = up.parent as View
        }
        // The value's box holds its one-letter lines, so they draw.
        assertTrue("the value is ${value.width} px wide", value.width >= value.layout.getLineWidth(0).toInt())
    }

    @Test @Config(qualifiers = "hdpi")
    fun aNarrowRowsTimeAndChevronDrawPastTheRowsPaddingUpToTheCardsEdge() {
        // HA's `.container` (the card's scroller) is what clips the trailing block, at the card's border; the row's own 16 px
        // of padding doesn't. At 150 px the time chip runs on over the chevron, whose place is the row's last 16 + 24 px.
        // A change by a person: the cause's 20 px badge and its 8 px gap move the time chip 28 px along.
        val c = card(JSONArray().put(row("off", 600.0, "context_user_id" to "user-alex", "context_event_type" to "call_service",
            "context_domain" to "light", "context_service" to "turn_on")))
        show(c, 150)
        val dp = activity.resources.displayMetrics.density
        val line = all(c).filterIsInstance<LogbookInlineLine>().single()
        val row = line.parent.parent as ViewGroup
        assertFalse("the row clips its children at its padding", row.clipToPadding)
        val bmp = android.graphics.Bitmap.createBitmap(c.width, c.height, android.graphics.Bitmap.Config.ARGB_8888)
        c.draw(android.graphics.Canvas(bmp))
        val loc = IntArray(2).also { line.getLocationInWindow(it) }
        val cardLoc = IntArray(2).also { c.getLocationInWindow(it) }
        val bg = bmp.getPixel(c.width / 2, loc[1] - cardLoc[1] + 2)
        // The chevron sits in the last 24 px of the line, past the 16 px padding of the row's end, 1 px inside the border.
        var ink = 0
        for (x in (c.width - (16 * dp).toInt())..(c.width - (2 * dp).toInt()))
            for (y in (loc[1] - cardLoc[1])..(loc[1] - cardLoc[1] + line.height)) if (bmp.getPixel(x, y) != bg) ink++
        assertTrue("nothing drawn in the row's last 16 px ($ink px): the chevron and the time are clipped there", ink > 20)
    }

    @Test @Config(qualifiers = "hdpi")
    fun linesStackUnroundedSoThreeRowsLeaveTheNextDaysHeaderWhereGeckoPutsIt() {
        // 150 px at 1.5x (the device run's narrowest card): each value wraps a letter a line ("Off"), three lines of 22.4 CSS
        // px (33.6 device px) a row. GeckoView stacks line boxes unrounded and snaps each edge, so a three-line value is
        // 33.6 x 3 = 100.8 px (101 as laid out, not 3 x 34 = 102), and its row's track holds `.body`'s 1 px border too.
        val rows = JSONArray()
            .put(row("off", 600.0)).put(row("off", 3600.0)).put(row("off", 7200.0))
            .put(row("off", 72_000.0))
        val c = card(rows)
        show(c, 150)
        val dp = activity.resources.displayMetrics.density
        assertEquals(1.5f, dp, 0f)
        val list = all(c).filterIsInstance<LogbookList>().single()
        val lines = all(c).filterIsInstance<LogbookInlineLine>()
        val values = lines.map { l -> all(l).filterIsInstance<TextView>().first() }
        assertEquals(listOf(3, 3, 3, 3), values.map { it.lineCount })
        assertEquals("a value of three 22.4 px lines", listOf(101, 101, 101, 101), values.map { it.height })
        // Each child's top is the running total of the unrounded heights, rounded: a day header's 16 px of padding and its
        // lines, a row's three lines and its border (a day's last row has none), at least 40 px.
        val kids = parts(list)
        var total = 0f
        var rowIndex = 0
        for (k in kids) {
            assertEquals("${k.javaClass.simpleName} top", Math.round(total), topOf(k))
            total += when (k) {
                is LogbookDate -> k.paddingTop + k.lineCount * 22.4f * dp
                is LogbookRow -> maxOf(40 * dp, 3 * 22.4f * dp + (if (rowIndex++ < 2) 1 else 0))
                else -> error("unexpected ${k.javaClass}")
            }
        }
        // The three rows end where Gecko's do: 101.8 + 101.8 + 100.8 px below the header's end, within half a px.
        val headers = kids.filterIsInstance<LogbookDate>()
        val firstHeader = headers[0].paddingTop + headers[0].lineCount * 33.6f
        assertEquals(firstHeader + 101.8f + 101.8f + 100.8f, topOf(headers[1]).toFloat() - topOf(headers[0]), 0.51f)
    }

    /**
     * A row's unrounded height is its lines' at its width: a second measure at the same width keeps the heights the
     * first one gave and measures the rows once; a new width measures them again, for its new heights, and once more
     * at that width measures them once. A day header's height stays its padding and lines once it's given one.
     */
    @Test @Config(qualifiers = "hdpi")
    fun aSecondMeasureAtTheSameWidthMeasuresTheRowsOnce() {
        val rows = JSONArray().put(row("off", 600.0)).put(row("off", 3600.0)).put(row("off", 72_000.0))
        val c = card(rows)
        show(c, 150)
        val item = all(c).filterIsInstance<LogbookItem>().first()
        val kids = (0 until item.childCount).map { item.getChildAt(it) }
        val heights = kids.map { it.measuredHeight }
        fun measureItem(widthPx: Int) {
            item.forceLayout()
            item.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        }
        val width = item.width
        measureItem(width)
        assertEquals("once", 1, item.lastPasses)
        assertEquals(heights, kids.map { it.measuredHeight })
        // Wider: a value on fewer lines, so the heights change.
        measureItem(width * 3)
        assertTrue("twice at most", item.lastPasses <= 2)
        assertTrue(kids.map { it.measuredHeight }.sum() < heights.sum())
        val wide = kids.map { it.measuredHeight }
        measureItem(width * 3)
        assertEquals(1, item.lastPasses)
        assertEquals(wide, kids.map { it.measuredHeight })
    }

    /**
     * The list draws a row by emptying an item with removeAllViews, which never calls removeView: what the item's column kept
     * for the views it set a height for must go with them, or each redraw's pile up.
     */
    @Test @Config(qualifiers = "hdpi")
    fun renderingAgainAndAgainKeepsNothingForRowsThatAreGone() {
        var push: ((JSONObject) -> Unit)? = null
        val c = card(JSONArray().put(row("off", 1900.0)), stream = { push = it })
        show(c, 150)
        val dp = activity.resources.displayMetrics.density
        // Laid out again in place: show() would attach the card again, and a new stream starts from the first row.
        fun pass(widthCss: Int) = repeat(2) {
            c.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        }
        for (i in 1..20) {
            push!!(JSONObject().put("events", JSONArray().put(row(if (i % 2 == 0) "on" else "off", 1900.0 - 60 * i))))
            shadowOf(Looper.getMainLooper()).idle()
            pass(if (i % 2 == 0) 150 else 324)
            for (item in all(c).filterIsInstance<LogbookItem>())
                assertTrue("render $i: the column keeps ${item.tracked} entries for ${item.childCount} children", item.tracked <= item.childCount)
        }
        assertEquals(21, all(c).filterIsInstance<LogbookList>().single().count)
    }

    /**
     * The device run's w150 logbook (46863748797, `s-logbook-base` and nine more, shape SSIM 0.26): two days, rows of three,
     * two, three and two letter-lines. Gecko puts each row's cause badge (a 30 px box centered in `.body`'s content box) and
     * time chip (a 22 px line, its baseline snapped down) at the unrounded row top plus half the free space, then snaps
     * them; centering in the row's rounded top and height put the badges of the first three rows a px high and the fourth
     * row's time a px low (it drew its first line's top row in HA, none in Vitro, under the card's clip). Every number
     * is the list's px under its own top, derived from the web page's pixels: the first header is 91.2 px (24 of
     * padding and two lines of 33.6), the rows 101.8, 68.2 and 100.8 px, the second header 124.8.
     */
    @Test @Config(qualifiers = "hdpi")
    fun aRowsBadgeAndTimeSitWhereGeckoSnapsThemNotWhereTheRoundedRowCentersThem() {
        val rows = JSONArray()
            .put(byAlex("off", 600.0)).put(byAlex("on", 3600.0)).put(byAlex("off", 7200.0))
            .put(byAlex("on", 72_000.0))
        val c = card(rows, title = null)
        show(c, 150)
        val list = all(c).filterIsInstance<LogbookList>().single()
        val lines = all(c).filterIsInstance<LogbookInlineLine>()
        assertEquals(listOf(3, 2, 3, 2), lines.map { l -> all(l).filterIsInstance<TextView>().first().lineCount })
        val headers = parts(list).filterIsInstance<LogbookDate>()
        assertEquals(listOf(2, 3), headers.map { it.lineCount })
        val rowViews = parts(list).filterIsInstance<LogbookRow>()
        val badges = lines.map { l -> l.getChildAt(1) }
        val times = lines.map { l -> all(l).filterIsInstance<TextView>().last() }
        fun inList(v: View, line: View, row: View) = topOf(row) + line.top + v.top
        val badgeTops = lines.indices.map { i -> inList(badges[i], lines[i], rowViews[i]) }
        // Row by row: 91.2 + 35.4 = 126.6, 193.0 + 18.6 = 211.6, 261.2 + 35.4 = 296.6 and 486.8 + 18.6 = 505.4, to the nearest px.
        assertEquals(listOf(127, 212, 297, 505), badgeTops)
        // The time's baseline, rounded down from top + (content - line) / 2 + above, `line` and `above` being Gecko's normal
        // line for the chip's font (22 and 17.5 px for the device's 12 px Inter at 1.5x: 148, 233, 318 and 526 there).
        val baselines = lines.indices.map { i -> inList(times[i], lines[i], rowViews[i]) + times[i].baseline }
        val fm = times[0].paint.fontMetrics
        val (line, above) = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, times[0].textSize).let { it[0] to it[1] }
        val tops = listOf(91.2f, 193.0f, 261.2f, 486.8f)
        val contents = listOf(100.8f, 67.2f, 100.8f, 67.2f)
        assertEquals(tops.indices.map { kotlin.math.floor(tops[it] + (contents[it] - line) / 2f + above).toInt() }, baselines)
    }

    @Test @Config(qualifiers = "hdpi")
    fun theHeaderLinkCentersItsLineAndAlignsItsGlyphToTheText() {
        val previous = HaLocale.current
        try {
            fun linkTop(language: String, title: String, width: Int): Int {
                HaLocale.set(previous.copy(language = language), notify = false)
                val c = card(JSONArray(), title = title)
                showAt(c, width)
                val header = all(c).filterIsInstance<dev.glassworks.engine.vitro.cards.CardHeaderRow>().single()
                val link = header.getChildAt(1)
                return link.top - header.paddingTop
            }
            // rtl-he-logbook and s-logbook-title-living-room: the 36 px icon starts 7 px into a
            // 43.2 px line. With two lines, the link's own line starts 21.6 px further down.
            assertEquals(7, linkTop("he", "יומן", 150))
            assertEquals(7, linkTop("en", "Living Room", 324))
            assertEquals(28, linkTop("en", "Living Room", 150))
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test @Config(qualifiers = "hdpi")
    fun aTwoLineTitlesUnroundedLinesPushTheListsRowsDownTheTenthsTheyLeftOut() {
        // `s-logbook-title-living-room` at 150: the title's two lines are 43.2 px each in Gecko and 43 here, so the list
        // starts 0.4 px lower than the px it sits on, and every row rounds from there: all of them lay a px high without it.
        val rows = JSONArray().put(byAlex("off", 600.0)).put(byAlex("on", 3600.0)).put(byAlex("off", 7200.0)).put(byAlex("on", 72_000.0))
        val c = card(rows, title = "Living Room")
        showAt(c, 150)
        val list = all(c).filterIsInstance<LogbookList>().single()
        assertEquals(0.4f, list.originOffset(), 0.01f)
        val kids = parts(list)
        // The first header is 91.2 px from 0.4: 91.6 rounds to 92, where it was 91.
        assertEquals(92, topOf(kids[1]))
        val lines = all(c).filterIsInstance<LogbookInlineLine>()
        val rowViews = kids.filterIsInstance<LogbookRow>()
        // 91.6 + 35.4 = 127.0 and 193.4 + 18.6 = 212.0, the badges of the first two rows.
        assertEquals(listOf(127, 212), (0..1).map { topOf(rowViews[it]) + lines[it].top + lines[it].getChildAt(1).top })
        // An untitled card has no offset.
        val plain = card(rows)
        showAt(plain, 150)
        assertEquals(0f, all(plain).filterIsInstance<LogbookList>().single().originOffset(), 0f)
    }

    @Test @Config(qualifiers = "hdpi")
    fun aWidthTheListWasMeasuredAtBeforeMeasuresItsRowsAgainNotFromTheMeasureCache() {
        // View.measure answers a spec it has seen from its cache without measuring the row's value again, so the list
        // read the line counts of the width before: back at 150 after 324, the rows were laid out by 324's lines.
        val rows = JSONArray().put(row("off", 600.0)).put(row("off", 3600.0)).put(row("off", 72_000.0))
        val c = card(rows)
        show(c, 150)
        val dp = activity.resources.displayMetrics.density
        val list = all(c).filterIsInstance<LogbookList>().single()
        // The list draws its rows again at another width.
        fun lineCounts() = all(c).filterIsInstance<LogbookInlineLine>().map { l -> all(l).filterIsInstance<TextView>().first().lineCount }
        fun tops() = parts(list).map(::topOf)
        fun pass(widthCss: Int) {
            c.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((400 * dp).toInt(), View.MeasureSpec.EXACTLY))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        }
        val narrow = tops()
        assertEquals(listOf(3, 3, 3), lineCounts())
        pass(324)
        assertEquals(listOf(1, 1, 1), lineCounts())
        val wide = tops()
        assertTrue("the rows are shorter at 324 ($wide against $narrow)", wide.last() < narrow.last())
        pass(150)
        assertEquals(listOf(3, 3, 3), lineCounts())
        assertEquals("150 again lays the rows out as 150 did", narrow, tops())
    }

    @Test @Config(qualifiers = "hdpi")
    fun aCssLineBoxSpanWithCumulativeRoundingStacksThreeLinesOf33Point6PxAs101() {
        val paint = android.text.TextPaint().apply { textSize = 21f }
        val text = android.text.SpannableString("a\nb\nc")
        text.setSpan(dev.glassworks.engine.vitro.cards.CssLineBoxSpan(emptyList(), dev.glassworks.engine.vitro.cards.CssLineBoxSpan.Run(0, 0, 26f, 7.6f), cumulative = true),
            0, text.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        fun tops(): List<Int> {
            val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, 400).build()
            return (0..3).map { if (it < 3) l.getLineTop(it) else l.getLineBottom(2) }
        }
        // 33.6, 67.2 and 100.8 round to 34, 67 and 101: lines of 34, 33 and 34 px; laid out again, the same.
        assertEquals(listOf(0, 34, 67, 101), tops())
        assertEquals(listOf(0, 34, 67, 101), tops())
    }

    @Test
    fun aWideCardKeepsTheValueOnOneLineInA40PxRow() {
        val c = card(JSONArray().put(row("off", 600.0)))
        show(c, 498)
        val line = all(c).filterIsInstance<LogbookInlineLine>().single()
        val value = all(line).filterIsInstance<TextView>().first()
        assertEquals(1, value.lineCount)
        assertEquals((40 * activity.resources.displayMetrics.density).toInt(), line.height)
    }

    @Test
    fun aRowDrawnBeforeHaAnswersForItsEntityIsDrawnAgainAsHaDrawsItThenKept() {
        // device_tracker.phone: HA's words for "not_home" are "Away"; without a state object HA writes the raw state.
        val store = EntityStore()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", false) },
            subscribeWs = { _, onEvent, _ ->
                onEvent(JSONObject().put("events", JSONArray().put(JSONObject().put("entity_id", "device_tracker.phone")
                    .put("state", "not_home").put("when", nowSec - 600.0))))
                val unsubscribe: () -> Unit = {}
                unsubscribe
            },
            now = { now },
        )
        val c = LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["device_tracker.phone"]}""")))
        fun dots() = all(c).filterIsInstance<dev.glassworks.engine.vitro.cards.LogbookNode>().map { it.color }
        // Drawn before HA's first subscribe_entities event: nobody knows yet whether HA has the entity.
        show(c, 498)
        // HA answers: it has no such entity. The row is drawn again as HA draws it with no state object: no dot, and
        // the state as core wrote it (its first letter capitalized by `.primary-text:first-letter`).
        store.markSnapshot(setOf("device_tracker.phone"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(android.graphics.Color.TRANSPARENT), dots())
        assertTrue(texts(c).toString(), "Not_home" in texts(c))
        // The entity appears later: HA's renderer doesn't draw its rows again for a state, so they stay as they were.
        store.putLocal(EntityState("device_tracker.phone", "home", mapOf("friendly_name" to "Phone")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(android.graphics.Color.TRANSPARENT), dots())
        assertTrue(texts(c).toString(), "Not_home" in texts(c))
    }

    // ---- A card of several entities: HA's list rows (`_renderList`, `_getAutoNameDetail`) ----

    /**
     * A card of [entities] (each `id` to its friendly name), their registry entries ([registry], `list_for_display`'s
     * compressed form), devices and areas, with [rows] for them.
     */
    private fun listCard(
        entities: List<Pair<String, String>>, registry: String, devices: String, areas: String, rows: JSONArray,
        store: EntityStore = EntityStore(), title: String? = null, version: String = "2026.12.4",
    ): LogbookCardView {
        HaDisplay.applyAreas(JSONArray(areas))
        HaDisplay.applyDevices(JSONArray(devices))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(registry)).put("entity_categories", JSONObject()))
        entities.forEach { (id, name) -> store.putLocal(EntityState(id, "off", mapOf("friendly_name" to name))) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", false) },
            callWs = { _, done -> done(true, JSONArray(), null) },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", oldestFirst(rows))); {} },
            now = { now }, haConfig = { JSONObject().put("version", version) },
        )
        val ids = JSONArray().apply { entities.forEach { put(it.first) } }
        val config = JSONObject().put("type", "logbook").put("title", title).put("target", JSONObject().put("entity_id", ids))
        return LogbookCardView(ctx, LovelaceParser.parseCard(config))
    }

    private fun change(id: String, state: String, agoSec: Double) = JSONObject().put("entity_id", id).put("state", state).put("when", nowSec - agoSec)

    @After fun forgetRegistries() {
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()).put("entity_categories", JSONObject()))
        HaDisplay.applyDevices(JSONArray())
        HaDisplay.applyAreas(JSONArray())
    }

    @Test @Config(qualifiers = "hdpi")
    fun aLoggedRowKeepsItsNameFromJanuary() {
        for ((version, name) in listOf("2026.12.4" to "Front door", "2027.1.0" to "Delivery")) {
            val rows = JSONArray().put(change("lock.back", "unlocked", 600.0))
                .put(JSONObject().put("entity_id", "lock.front").put("name", "Delivery").put("message", "is waiting").put("domain", "script_log").put("when", nowSec - 1200.0))
            val c = listCard(listOf("lock.front" to "Front door", "lock.back" to "Back door"),
                """[{"ei": "lock.front", "en": "Front door"}, {"ei": "lock.back", "en": "Back door"}]""", "[]", "[]", rows, version = version)
            show(c, 400)
            val t = texts(c)
            assertTrue("$version $t", name in t && "Back door" in t && "is waiting" in t)
            assertEquals("$version $t", version.startsWith("2026"), "Front door" in t)
        }
    }

    @Test @Config(qualifiers = "hdpi")
    fun entitiesInDifferentAreasShowEachRowsArea() {
        // `_getAutoNameDetail`: no shared device or area, so `area`: each row's second line names its area.
        val c = listCard(listOf("lock.front" to "Front door", "binary_sensor.bed_window" to "Bedroom window"),
            """[{"ei": "lock.front", "en": "Front door", "ai": "hall"}, {"ei": "binary_sensor.bed_window", "en": "Bedroom window", "ai": "bedroom"}]""",
            "[]", """[{"area_id": "hall", "name": "Hall"}, {"area_id": "bedroom", "name": "Bedroom"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("binary_sensor.bed_window", "on", 1200.0)))
        show(c, 400)
        val t = texts(c)
        assertTrue(t.toString(), "Front door" in t && "Bedroom window" in t)
        assertTrue("each row's area: $t", "Hall" in t && "Bedroom" in t)
    }

    @Test @Config(qualifiers = "hdpi")
    fun lateRegistryDataRefreshesExistingRowsOnlyWhileTheCardIsActive() {
        val store = EntityStore()
        val c = listCard(
            listOf("lock.front" to "Front door Lock", "lock.back" to "Back door Lock"), "[]", "[]", "[]",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("lock.back", "locked", 1200.0)),
            store,
        )
        showAt(c, 400)
        assertTrue("Front door Lock" in texts(c))
        val active = store.listenerCount(EntityStore.DISPLAY_KEY)
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"hall","name":"Hall"}]"""))
        HaDisplay.applyDevices(JSONArray("""[{"id":"d1","name":"Front door","area_id":"hall"},{"id":"d2","name":"Back door","area_id":"hall"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"lock.front","en":"Lock","di":"d1","np":"device"},
            {"ei":"lock.back","en":"Lock","di":"d2","np":"device"}],"entity_categories":{}}"""))
        // No new logbook event and no advance to the minute refresh.
        store.renotifyAll()
        shadowOf(Looper.getMainLooper()).idle()
        val names = texts(c)
        assertEquals(names.toString(), 2, names.count { it == "Lock" })
        assertTrue(names.toString(), "Front door" in names && "Back door" in names && "Hall" !in names)

        val row = all(c).filterIsInstance<LogbookRow>().first()
        store.renotifyAll()
        c.visibility = View.GONE
        org.robolectric.shadows.ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.ui.CardGate.KEEP_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(0, store.listenerCount(EntityStore.DISPLAY_KEY))
        assertTrue("a queued callback cannot redraw a hidden card", row in all(c))
        c.visibility = View.VISIBLE
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(active, store.listenerCount(EntityStore.DISPLAY_KEY))
        activity.setContentView(View(activity))
        assertEquals(0, store.listenerCount(EntityStore.DISPLAY_KEY))
    }

    @Test @Config(qualifiers = "hdpi")
    fun entitiesSharingAnAreaShowTheirDeviceAndNotTheArea() {
        // All in one area: `device`, the parent device ▸ device of an entity with a name of its own.
        val c = listCard(listOf("lock.front" to "Front door Lock", "lock.back" to "Back door Lock"),
            """[{"ei": "lock.front", "en": "Lock", "di": "d1", "np": "device"}, {"ei": "lock.back", "en": "Lock", "di": "d2", "np": "device"}]""",
            """[{"id": "d1", "name": "Front door", "area_id": "hall"}, {"id": "d2", "name": "Back door", "area_id": "hall"}]""",
            """[{"area_id": "hall", "name": "Hall"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("lock.back", "locked", 1200.0)))
        show(c, 400)
        val t = texts(c)
        assertTrue("the devices: $t", "Front door" in t && "Back door" in t)
        assertFalse("not the area they share: $t", "Hall" in t)
    }

    @Test @Config(qualifiers = "hdpi")
    fun listContextStopsWhereTheRegistryNameChainEnds() {
        val c = listCard(listOf("lock.a" to "Porch", "lock.b" to "Lobby", "lock.c" to "Garage"),
            """[{"ei":"lock.a","en":"Porch","di":"a","ai":"hall"},
                {"ei":"lock.b","en":"Lobby","di":"b","np":"device"},
                {"ei":"lock.c","en":"Garage","di":"c","np":"device"}]""",
            """[{"id":"a","name":"Outside","area_id":"hall"},
                {"id":"b","name":"Entry","area_id":"hall","parent_device_id":"p"},
                {"id":"c","name":"Side","area_id":"hall","parent_device_id":"p","next_name_part":"parent_device"},
                {"id":"p","name":"Hub"}]""",
            """[{"area_id":"hall","name":"Hall"}]""",
            JSONArray().put(change("lock.a", "locked", 60.0)).put(change("lock.b", "locked", 120.0))
                .put(change("lock.c", "locked", 180.0)))
        show(c, 400)
        val t = texts(c)
        assertFalse(t.toString(), "Outside" in t)
        assertTrue(t.toString(), "Entry" in t && "Hub ▸ Side" in t)
    }

    @Test @Config(qualifiers = "hdpi")
    fun listContextUsesTheHaLanguageWithoutReorderingTheParts() {
        val previous = HaLocale.current
        try {
            for (language in listOf("en", "he", "ar", "fa", "ur", "fr")) {
                HaLocale.set(previous.copy(language = language), notify = false)
                val c = listCard(listOf("lock.side" to "Door", "lock.gate" to "Gate"),
                    """[{"ei":"lock.side","en":"Door","di":"side","np":"device"},{"ei":"lock.gate","en":"Gate","ai":"yard"}]""",
                    """[{"id":"side","name":"Side","area_id":"hall","parent_device_id":"hub","next_name_part":"parent_device"},
                        {"id":"hub","name":"Hub"}]""",
                    """[{"area_id":"hall","name":"Hall"},{"area_id":"yard","name":"Yard"}]""",
                    JSONArray().put(change("lock.side", "locked", 60.0)).put(change("lock.gate", "unlocked", 120.0)))
                showAt(c, 400)
                val labels = texts(c)
                val expected = if (language == "en" || language == "fr") "Hall ▸ Hub ▸ Side" else "Hall ◂ Hub ◂ Side"
                assertTrue("$language: $labels", expected in labels)
                assertTrue("$language: $labels", "Yard" in labels)
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test @Config(qualifiers = "hdpi")
    fun entitiesSharingADeviceShowNoContext() {
        val c = listCard(listOf("lock.front" to "Door Lock", "binary_sensor.front" to "Door Contact"),
            """[{"ei": "lock.front", "en": "Lock", "di": "d1", "ai": "hall"}, {"ei": "binary_sensor.front", "en": "Contact", "di": "d1", "ai": "hall"}]""",
            """[{"id": "d1", "name": "Door", "area_id": "hall"}]""", """[{"area_id": "hall", "name": "Hall"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("binary_sensor.front", "on", 1200.0)))
        show(c, 400)
        val t = texts(c)
        assertTrue(t.toString(), "Lock" in t && "Contact" in t)
        assertFalse("no device or area: $t", "Door" in t || "Hall" in t)
        // .entry has a 60 CSS px minimum track even when only the time occupies the second line.
        val rows = all(c).filterIsInstance<LogbookRow>()
        val track = (60 * activity.resources.displayMetrics.density).toInt()
        assertEquals(listOf(track, track), rows.map { it.height })
        assertEquals(track, topOf(rows.last()) - topOf(rows.first()))
    }

    @Test @Config(qualifiers = "hdpi")
    fun narrowListRowDividesThePrimaryLineAtTheNearestPixel() {
        val subject = all(narrowListRow()).filterIsInstance<TextView>().single { it.text.toString() == "Front door" }
        // At w150, 73 device pixels remain for the line. The wrapped value gets 60% (43.8 px),
        // leaving 17.2 px after the 12 px gap. At 18 px the next letter of "Lock" shows through.
        assertEquals(17, subject.width)
        val edge = (subject as? dev.glassworks.engine.vitro.ui.ExactTextClip)?.clipRightPx
        assertEquals("keep the fractional edge for a clipped glyph", 17.2f, edge ?: subject.width.toFloat(), 0.01f)
    }

    @Test @Config(qualifiers = "hdpi")
    fun anEntityWithNoNameInItsRegistryEntryIsNamedByItsId() {
        // `entityDisplay`'s primary: the entity's own name, else its device's, else its id; never the friendly name.
        val c = listCard(listOf("lock.front" to "Front door", "lock.back" to "Back door"),
            """[{"ei": "lock.front", "ai": "hall"}, {"ei": "lock.back", "en": "Back door", "ai": "porch"}]""",
            "[]", """[{"area_id": "hall", "name": "Hall"}, {"area_id": "porch", "name": "Porch"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("lock.back", "locked", 1200.0)))
        show(c, 400)
        val t = texts(c)
        assertTrue(t.toString(), "lock.front" in t && "Front door" !in t)
    }

    @Test @Config(qualifiers = "hdpi")
    fun aDevicesMainEntityIsNamedByItsDeviceWhichItsContextDoesntRepeat() {
        // An entity with no name of its own is its device's main one: its subject is the device, so its context is the
        // area alone, not "Hall ▸ Front door" (`deviceQualifier`).
        val c = listCard(listOf("lock.front" to "Front door", "binary_sensor.bed_window" to "Bedroom window"),
            """[{"ei": "lock.front", "di": "d1"}, {"ei": "binary_sensor.bed_window", "en": "Bedroom window", "ai": "bedroom"}]""",
            """[{"id": "d1", "name": "Front door", "area_id": "hall"}]""",
            """[{"area_id": "hall", "name": "Hall"}, {"area_id": "bedroom", "name": "Bedroom"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("binary_sensor.bed_window", "on", 1200.0)))
        show(c, 400)
        val t = texts(c)
        assertTrue(t.toString(), "Front door" in t && "Hall" in t)
        assertFalse(t.toString(), "Hall ▸ Front door" in t)
    }

    @Test @Config(qualifiers = "hdpi")
    fun anEnglishListCarriesTheFractionThroughItsDividers() {
        val c = listCard(listOf("lock.front" to "Front door", "binary_sensor.bed_window" to "Bedroom window"),
            """[{"ei":"lock.front","en":"Front door","ai":"hall"},{"ei":"binary_sensor.bed_window","en":"Bedroom window","ai":"bedroom"}]""",
            "[]", """[{"area_id":"hall","name":"Hall"},{"area_id":"bedroom","name":"Bedroom"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("binary_sensor.bed_window", "on", 2400.0))
                .put(change("lock.front", "locked", 7200.0)))
        showAt(c, 324)
        val list = all(c).filterIsInstance<LogbookList>().single()
        val rows = all(list).filterIsInstance<LogbookRow>()
        // logbook-list-areas: the date takes 57.6 px, then each single-line row adds 92.4 px plus a 1 px divider.
        assertEquals(listOf(58, 151, 244), rows.map(::topOf))
        assertEquals(listOf(86, 179, 273), rows.map { GeckoSnap.topIn(all(it).filterIsInstance<MdiIconView>().single(), list) })
    }

    @Test @Config(qualifiers = "hdpi")
    fun aWrappedListValueSnapsEachBaselineFromTheRowTop() {
        val c = listCard(listOf("lock.front" to "Front door", "lock.back" to "Back door"),
            """[{"ei":"lock.front","en":"Lock","di":"d1","np":"device"},{"ei":"lock.back","en":"Lock","di":"d2","np":"device"}]""",
            """[{"id":"d1","name":"Front door","area_id":"hall"},{"id":"d2","name":"Back door","area_id":"hall"}]""",
            """[{"area_id":"hall","name":"Hall"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("lock.back", "locked", 3600.0)))
        showAt(c, 150)
        val list = all(c).filterIsInstance<LogbookList>().single()
        val value = all(list).filterIsInstance<TextView>().single { it.text.toString() == "Locked" }
        // w150 logbook-list-devices. GeckoView puts the two baselines 33 px apart, even though
        // both lines use 33.6 px line boxes. The first baseline already rounded up.
        val layout = value.layout
        assertEquals(2, layout.lineCount)
        assertEquals(33, layout.getLineBaseline(1) - layout.getLineBaseline(0))
    }

    @Test @Config(qualifiers = "hdpi")
    fun aMirroredListStacksItsChevronsAndTimesFromTheExactRowTops() {
        val previous = HaLocale.current
        try {
            HaLocale.set(previous.copy(language = "he", timeFormat = "24"), notify = false)
            HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
                .put("component.lock.entity_component._.state.unlocked", "פתוח")
                .put("component.lock.entity_component._.state.locked", "נעול")), true, listOf("lock"))
            val c = listCard(listOf("lock.front" to "גן", "lock.back" to "גג"),
                """[{"ei":"lock.front","en":"גן","ai":"hall"},{"ei":"lock.back","en":"גג","ai":"yard"}]""",
                "[]", """[{"area_id":"hall","name":"Hall"},{"area_id":"yard","name":"Yard"}]""",
                JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("lock.back", "unlocked", 2400.0))
                    .put(change("lock.front", "locked", 7200.0)), title = "יומן")
            showAt(c, 150)
            val list = all(c).filterIsInstance<LogbookList>().single()
            val rows = all(list).filterIsInstance<LogbookRow>()
            val links = rows.map { all(it).filterIsInstance<MdiIconView>().single() }
            val times = rows.map { all(it).filterIsInstance<TextView>().single { v -> ':' in v.text } }
            // rtl-he-logbook: after the title's 0.2 px and two date lines, the rows start at
            // 91.4, 218.4, 345.4 px. The first two values wrap. Each adds 126 px and a 1 px border.
            // The last row is 92.4 px tall, so its 36 px chevron starts at 345.4 + 28.2 = 373.6.
            assertEquals(listOf(136, 263, 374), links.map { GeckoSnap.topIn(it, list) })
            assertEquals(listOf(197, 324, 417), times.map { GeckoSnap.topIn(it, list) + it.baseline })
        } finally {
            HaDisplay.reset()
            HaLocale.set(previous, notify = false)
        }
    }

    private fun narrowListRow(): LogbookRow {
        val c = listCard(listOf("lock.front" to "Front door", "binary_sensor.bed_window" to "Bedroom window"),
            """[{"ei":"lock.front","en":"Front door","ai":"hall"},{"ei":"binary_sensor.bed_window","ai":"bedroom"}]""",
            "[]", """[{"area_id":"hall","name":"Hall"},{"area_id":"bedroom","name":"Bedroom"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)))
        showAt(c, 150)
        return all(c).filterIsInstance<LogbookRow>().single()
    }

    @Test @Config(qualifiers = "hdpi")
    fun narrowListRowClipsTheSubjectWhenEvenOneLetterAndTheEllipsisCannotFit() {
        // GeckoView at w150 shows the beginning of Front door, clipped at the gap before Unlocked.
        val subject = all(narrowListRow()).filterIsInstance<TextView>().single { it.text.toString() == "Front door" }
        assertTrue(subject.width > 0 && subject.width < subject.paint.measureText("F…"))
        assertEquals(0, subject.layout.getEllipsisCount(0))
        assertTrue(subject.layout.text.startsWith("F"))
    }

    @Test @Config(qualifiers = "hdpi")
    fun narrowListRowKeepsTheFullTimeWhenTheContextShrinksToZero() {
        val labels = all(narrowListRow()).filterIsInstance<TextView>()
        val area = labels.single { it.text.toString() == "Hall" }
        val time = labels.single { ':' in it.text }
        assertEquals(0, area.width)
        assertTrue("time chip ${time.width}px, minimum ${time.minWidth}px", time.width >= time.minWidth)
        assertEquals(0, time.layout.getEllipsisCount(0))
        val visible = android.graphics.Rect()
        assertTrue(time.getGlobalVisibleRect(visible))
        assertEquals("the row must let the time reach the card edge", time.width, visible.width())
    }

    @Test @Config(qualifiers = "hdpi")
    fun aListRowsContextAndTimeAreOnALineUnderItsSubjectAndValue() {
        val c = listCard(listOf("lock.front" to "Front door", "binary_sensor.bed_window" to "Bedroom window"),
            """[{"ei": "lock.front", "en": "Front door", "ai": "hall"}, {"ei": "binary_sensor.bed_window", "en": "Bedroom window", "ai": "bedroom"}]""",
            "[]", """[{"area_id": "hall", "name": "Hall"}, {"area_id": "bedroom", "name": "Bedroom"}]""",
            JSONArray().put(change("lock.front", "unlocked", 600.0)).put(change("binary_sensor.bed_window", "on", 1200.0)))
        show(c, 400)
        fun view(text: String) = all(c).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
        fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
        val subject = view("Front door")
        val area = view("Hall")
        assertTrue("the context under the subject", top(area) >= top(subject) + subject.height)
    }
}
