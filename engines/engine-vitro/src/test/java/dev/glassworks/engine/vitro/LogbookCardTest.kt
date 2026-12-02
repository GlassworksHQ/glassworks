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
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.LogbookDate
import dev.glassworks.engine.vitro.cards.LogbookInlineLine
import dev.glassworks.engine.vitro.cards.LogbookList
import dev.glassworks.engine.vitro.cards.LogbookRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * HA's logbook card as `ha-logbook-entry` draws its inline rows (frontend 20261125.1): the cause badge names the person
 * who made a change, and a narrow card wraps the value and lets the time run on over the chevron, as HA's flex row does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** 2026-11-12 10:08 in Chicago, as the parity harness's fixed instant. */
    private val now = 1_794_499_680_000L
    private val nowSec = now / 1000.0
    private val calls = ArrayList<JSONObject>()

    private fun card(rows: JSONArray, admin: Boolean = true): LogbookCardView {
        val store = EntityStore()
        store.putLocal(EntityState("light.accent", "on", mapOf("friendly_name" to "Accent")))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haUser = { JSONObject().put("is_admin", admin) },
            callWs = { msg, done ->
                calls += msg
                done(true, JSONArray().put(JSONObject().put("id", "user-alex").put("name", "Alex Doe").put("system_generated", false)), null)
            },
            subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("events", rows)); {} },
            now = { now },
        )
        return LogbookCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "logbook", "entities": ["light.accent"]}""")))
    }

    private fun row(state: String, agoSec: Double, vararg extra: Pair<String, Any?>) =
        JSONObject().put("entity_id", "light.accent").put("state", state).put("when", nowSec - agoSec).apply {
            extra.forEach { (k, v) -> put(k, v) }
        }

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

    @Test
    fun aChangeAPersonMadeShowsTheirInitialsWhereTheIntegrationsIconWas() {
        val c = card(JSONArray().put(row("on", 600.0, "context_user_id" to "user-alex", "context_event_type" to "call_service",
            "context_domain" to "light", "context_service" to "turn_on")))
        show(c, 324)
        // computeRowCause: the user before the context (a light service call); ha-user-badge's initials.
        assertTrue(calls.isNotEmpty() && calls.all { it.getString("type") == "config/auth/list" })
        assertTrue(texts(c).toString(), "AD" in texts(c))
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
        val kids = (0 until list.childCount).map { list.getChildAt(it) }
        var total = 0f
        var rowIndex = 0
        for (k in kids) {
            assertEquals("${k.javaClass.simpleName} top", Math.round(total), k.top)
            total += when (k) {
                is LogbookDate -> k.paddingTop + k.lineCount * 22.4f * dp
                is LogbookRow -> maxOf(40 * dp, 3 * 22.4f * dp + (if (rowIndex++ < 2) 1 else 0))
                else -> error("unexpected ${k.javaClass}")
            }
        }
        // The three rows end where Gecko's do: 101.8 + 101.8 + 100.8 px below the header's end, within half a px.
        val headers = kids.filterIsInstance<LogbookDate>()
        val firstHeader = headers[0].paddingTop + headers[0].lineCount * 33.6f
        assertEquals(firstHeader + 101.8f + 101.8f + 100.8f, headers[1].top.toFloat() - headers[0].top, 0.51f)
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
        val list = all(c).filterIsInstance<LogbookList>().single()
        val kids = (0 until list.childCount).map { list.getChildAt(it) }
        val heights = kids.map { it.measuredHeight }
        fun measureList(widthPx: Int) {
            list.forceLayout()
            list.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        }
        val width = list.width
        measureList(width)
        assertEquals("once", 1, list.lastPasses)
        assertEquals(heights, kids.map { it.measuredHeight })
        // Wider: a value on fewer lines, so the heights change and the rows are measured for them.
        measureList(width * 3)
        assertEquals(2, list.lastPasses)
        assertTrue(kids.map { it.measuredHeight }.sum() < heights.sum())
        val wide = kids.map { it.measuredHeight }
        measureList(width * 3)
        assertEquals(1, list.lastPasses)
        assertEquals(wide, kids.map { it.measuredHeight })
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
}
