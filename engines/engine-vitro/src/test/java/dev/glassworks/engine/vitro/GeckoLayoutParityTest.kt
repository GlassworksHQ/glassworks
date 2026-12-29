/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.HeadingRow
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Where the device parity run (#1199: GeckoView and Vitro on one API 29 emulator) found the heading, markdown,
 * shortcut and clock cards laid out apart from HA's, each test follows the HA frontend source (20261125.1) or the
 * GeckoView code the fix ports. At 1.5x, the run's density.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // real text widths and font metrics
class GeckoLayoutParityTest {
    @org.junit.After fun resetClock() = VitroClock.reset()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @Before
    fun setUp() {
        store.putLocal(EntityState("sensor.living_room_temperature", "21.4", mapOf("friendly_name" to "Temperature", "unit_of_measurement" to "°C")))
        store.putLocal(EntityState("light.desk_lamp", "off", mapOf("friendly_name" to "Desk Lamp")))
    }

    private fun ctx(
        haConfig: JSONObject = JSONObject(),
        subscribe: (String, (String) -> Unit) -> () -> Unit = { _, _ -> {} },
    ) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = subscribe,
        haConfig = { haConfig },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun View.measureAt(wCss: Float, hCss: Float? = null): View = apply {
        measure(
            MeasureSpec.makeMeasureSpec((wCss * dp).toInt(), MeasureSpec.EXACTLY),
            if (hCss == null) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec((hCss * dp).toInt(), MeasureSpec.EXACTLY),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /** [v]'s top inside [root], in device px. */
    private fun topIn(v: View, root: View): Int {
        var y = 0
        var c: View = v
        while (c !== root) {
            y += c.top
            c = c.parent as View
        }
        return y
    }

    private fun leftIn(v: View, root: View): Int {
        var x = 0
        var c: View = v
        while (c !== root) {
            x += c.left
            c = c.parent as View
        }
        return x
    }

    // --- shortcut: ha-tile-container's `.vertical.fixed-info-height` ---

    @Test
    fun aVerticalShortcutSnapsItsIconFromTheExactTrack() {
        val c = ctx().apply { cardLayout = "grid" }
        // GeckoView b680 at hdpi. The 36 px glyph starts at 94.5 in the narrow cell,
        // but at 355.35 in the nominal 498 CSS px cell whose track is only 497.8.
        for (flag in listOf("\"true\"", "true")) {
            val shortcut = ShortcutCardView(c, card("""{"type":"shortcut","vertical":$flag,"label":"Kitchen",
                "description":"Lights and blinds","icon":"mdi:silverware-fork-knife"}"""))
            val icon = all(shortcut).filterIsInstance<MdiIconView>().single()
            for ((width, track, x) in listOf(Triple(150f, 150f, 95), Triple(324f, 324f, 225),
                Triple(498f, 497.8f, 355), Triple(672f, 672f, 486))) {
                shortcut.layoutParams = HaGridLayout.LayoutParams(span = 12).apply { exactWidthCss = track }
                shortcut.measureAt(width, 120f)
                assertEquals("vertical=$flag at $width", x, leftIn(icon, shortcut))
            }
        }
    }

    @Test
    fun aVerticalShortcutInAGridCellCentersHasFixedInfoBlock() {
        // In a section's grid, hui-shortcut-card passes fixedInfoHeight: a 2 px gap under the 36 px icon and a 48 px
        // info block (its primary line at least 32 px). In a two-row cell (120 px) that block is 36 + 2 + 48 = 86 px,
        // centered: the icon's top 17 px down, where a 10 px gap and a 22.4 px line would put it 25.8 px down.
        val c = ctx().apply { cardLayout = "grid" }
        val s = ShortcutCardView(c, card("""{"type": "shortcut", "vertical": true}"""))
        s.measureAt(324f, 120f)
        val icon = all(s).filterIsInstance<MdiIconView>().first().parent as View
        assertEquals(17f * dp, topIn(icon, s).toFloat(), 1f)
        // The label's 32 px line is centered in the 48 px block with the empty second line's 2 px gap under it: 7 px down, not 8.
        val labelled = ShortcutCardView(c, card("""{"type": "shortcut", "vertical": true, "label": "Kitchen"}"""))
        labelled.measureAt(324f, 120f)
        val labelIcon = all(labelled).filterIsInstance<MdiIconView>().first().parent as View
        val label = all(labelled).filterIsInstance<TextView>().first { it.text.toString() == "Kitchen" }
        assertEquals(17f * dp, topIn(labelIcon, labelled).toFloat(), 1f)
        assertEquals(36f * dp + 2f * dp + 7f * dp, (topIn(label, labelled) - topIn(labelIcon, labelled)).toFloat(), 0.6f)
        assertEquals(32f * dp, label.height.toFloat(), 1f)
    }

    // --- heading: hui-heading-card's `.container` ---

    private fun chevronGap(title: String, width: Float, leading: Boolean = false): Pair<Int, Int> {
        val json = JSONObject().put("type", "heading").put("heading_style", "subtitle")
            .put("heading", title).put("tap_action", JSONObject().put("action", "more-info"))
        if (leading) json.put("icon", "mdi:home")
        val h = HeadingCardView(ctx(), LovelaceParser.parseCard(json)).measureAt(width)
        val label = all(h).filterIsInstance<TextView>().single()
        val chevron = all(h).filterIsInstance<MdiIconView>().last()
        return (leftIn(chevron, h) - leftIn(label, h)) to label.width
    }

    @Test
    fun headingChevronSnapsAfterTheFractionalTitleAndGap() {
        // GeckoView at 1.5x: 38.375, 72.275, 68.2 and 37.65 device px, then a 12 px gap.
        for ((title, x) in listOf("Loft" to 50, "Kitchen" to 84, "Garage" to 80, "Hall" to 50)) {
            assertEquals(title, x, chevronGap(title, 324f).first)
        }
        assertEquals(50, chevronGap("Loft", 324f, leading = true).first)
    }

    @Test
    fun headingChevronKeepsTheGapAfterAShrunkenTitle() {
        val (x, box) = chevronGap("Kitchen and dining room", 100f)
        assertEquals(box + 12, x)
    }

    @Test
    fun headingsAndSectionTitlesWithBracesStayLiteral() {
        val sent = mutableListOf<String>()
        for (title in listOf("{{ 6 * 7 }}", "{{ states('sensor.x') }}", "{% if light %}On{% endif %}")) {
            val heading = card("""{"type":"heading","heading":"$title","heading_style":"subtitle","tap_action":{"action":"more-info"}}""")
            val view = LovelaceParser.parseView(0, JSONObject("""{"type":"sections","sections":[
                {"type":"grid","title":"$title","cards":[]}]}"""))
            for (config in listOf(heading, view.sections.single().cards.first())) {
                val h = HeadingCardView(ctx(subscribe = { template, _ -> sent += template; {} }), config).measureAt(498f)
                assertEquals(title, all(h).filterIsInstance<TextView>().single().text.toString())
            }
        }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test
    fun aLiteralBraceTitlePositionsItsChevronAfterTheWholeRun() {
        val short = chevronGap("{{ x }}", 324f)
        val long = chevronGap("{{ kitchen_lights }}", 324f)
        assertTrue(long.second > short.second)
        for ((x, box) in listOf(short, long)) {
            // Gecko snaps the advance, while TextView rounds the label width up.
            assertTrue("chevron at $x after $box", x - box in 11..12)
        }
    }

    @Test
    fun aSubtitleKeyDoesNotCreateASecondLineOrATemplate() {
        val sent = mutableListOf<String>()
        for (extra in listOf("Details", "{{ details }}")) {
            // Exercise the renderer even when a caller bypasses the parser's unknown-key filter.
            val raw = JSONObject().put("type", "heading").put("heading", "Kitchen").put("subtitle", extra)
            val h = HeadingCardView(ctx(subscribe = { template, _ -> sent += template; {} }), CardConfig("heading", raw))
            h.measureAt(324f)
            assertEquals(listOf("Kitchen"), all(h).filterIsInstance<TextView>().map { it.text.toString() })
            assertEquals(25.6f * dp, h.exactHeightPx, 0.01f)
        }
        assertTrue(sent.toString(), sent.isEmpty())
    }

    @Test
    fun hidingTheLastButtonBadgeResizesTheExistingSubtitleLine() {
        val h = HeadingCardView(ctx(), card("""{"type":"heading","heading":"{{ room }}","heading_style":"subtitle",
            "badges":[{"type":"button","icon":"mdi:power","visibility":[
              {"condition":"state","entity":"light.desk_lamp","state":"off"}]}]}"""))
        activity.setContentView(h)
        h.measureAt(324f)
        val label = all(h).filterIsInstance<TextView>().first { it.text.toString() == "{{ room }}" }
        assertEquals(39, label.height)
        store.putLocal(EntityState("light.desk_lamp", "on", emptyMap()))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        h.measureAt(324f)
        assertEquals(25, label.height)
        assertEquals(11, h.paddingTop)
        assertEquals("{{ room }}", label.text.toString())
    }

    @Test
    fun headingChevronSnapsTowardTheTitleInRtl() {
        val info = activity.applicationInfo
        val flags = info.flags
        try {
            info.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val h = HeadingCardView(ctx(), card(
                """{"type":"heading","heading":"Loft","heading_style":"subtitle","tap_action":{"action":"more-info"}}"""))
            h.layoutDirection = View.LAYOUT_DIRECTION_RTL
            h.measureAt(324f)
            val label = all(h).filterIsInstance<TextView>().single()
            val arrow = all(h).filterIsInstance<MdiIconView>().single()
            assertEquals(View.LAYOUT_DIRECTION_RTL, arrow.layoutDirection)
            assertEquals(50, label.right - arrow.right)
        } finally {
            info.flags = flags
        }
    }

    private fun heading(): HeadingCardView = HeadingCardView(ctx(), card(
        """{"type": "heading", "heading": "Living room", "icon": "mdi:sofa", "badges": [
             {"type": "entity", "entity": "sensor.living_room_temperature"}, {"type": "entity", "entity": "light.desk_lamp"}]}""",
    ))

    @Test
    fun aNarrowHeadingKeepsItsTitleAndCutsItsBadges() {
        // `.content` is `flex: 1 0 150px; max-width: max-content` beside badges: it never shrinks below its own width
        // (under 150 px), so at 150 px the title stays whole and `.badges` (`overflow: auto`) gets what's left.
        val h = heading().measureAt(150f) as HeadingCardView
        val row = all(h).filterIsInstance<HeadingRow>().single()
        val title = all(h).filterIsInstance<TextView>().first { it.text.toString() == "Living room" }
        assertEquals("the title isn't cut", 0, title.layout.getEllipsisCount(0))
        assertTrue("the title has its width: ${title.width}", title.width >= title.paint.measureText("Living room").toInt())
        val badges = row.getChildAt(1) as ViewGroup
        val badgesRow = badges.getChildAt(0)
        assertTrue("the badges are cut: ${badges.width} < ${badgesRow.width}", badges.width < badgesRow.width)
        assertEquals("they start 8 px after the title", leftIn(row.content, row) + row.content.width + (8 * dp).toInt(), badges.left)
        assertTrue("and end at the row's end", badges.right <= row.width)
    }

    @Test
    fun aWideHeadingPutsItsBadgesAtTheEnd() {
        val h = heading().measureAt(672f) as HeadingCardView
        val row = all(h).filterIsInstance<HeadingRow>().single()
        val badges = row.getChildAt(1) as ViewGroup
        assertEquals("space-between: the badges end at the row's end", row.width, badges.right)
        assertEquals("all of them shown", badges.getChildAt(0).width, badges.width)
        val title = all(h).filterIsInstance<TextView>().first { it.text.toString() == "Living room" }
        assertEquals(0, title.layout.getEllipsisCount(0))
        // The title takes its own width, not the row's: `max-width: max-content`.
        assertTrue("${row.content.width}", row.content.width < row.width / 2)
    }

    @Test
    fun aHeadingWithoutBadgesShrinksItsTitle() {
        // Alone, `.content` is `flex: 0 1 max-content`: the title is cut with an ellipsis when the row is narrower.
        val h = HeadingCardView(ctx(), card("""{"type": "heading", "heading": "A long living room heading that won't fit", "icon": "mdi:sofa"}"""))
        h.measureAt(150f)
        val title = all(h).filterIsInstance<TextView>().first()
        // Android's own ellipsis, or Gecko's cut with its "…" a run of its own where the last kept letter would kern against it.
        val cut = title.layout.getEllipsisCount(0) > 0 || title.layout.text.toString().replace("﻿", "").endsWith("…")
        assertTrue("cut: ${title.layout.getEllipsisCount(0)} ${title.layout.text}", cut)
        assertTrue(all(h).filterIsInstance<HeadingRow>().single().content.width <= h.width)
    }

    // --- clock: ha-marquee-text ---

    @Test
    fun aDateTooLongForItsBoxStartsAtItsStartAndScrolls() {
        // The marquee draws a frame at a time: frames 16 ms apart, as on a 60 Hz screen, so the looper can go idle.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            dateMarquee()
        } finally {
            org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        }
    }

    private fun dateMarquee() {
        val monday = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 23, 10, 8)
        }.time
        val clock = ClockCardView(ctx(JSONObject().put("time_zone", "UTC")), card(
            """{"type": "clock", "clock_size": "large", "time_format": "12",
                "date_format": ["weekday-long", "month-long", "day-numeric", "year-numeric"]}""",
        ))
        val holder = FrameLayout(activity).apply { addView(clock, FrameLayout.LayoutParams((150 * dp).toInt(), (120 * dp).toInt())) }
        activity.setContentView(holder)
        VitroClock.freeze(monday.time)
        clock.renderAt(monday)
        // Frames are paused: 50 ms of them lay the card out, and the marquee has barely moved.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        val date = all(clock).filterIsInstance<TextView>().first { it.text.toString() == clock.renderedDate }
        val box = date.parent as View
        assertTrue("the date is wider than its box: ${date.width} > ${box.width}", date.width > box.width)
        // An inline box too long for its line is start-aligned: the marquee starts at the date's start.
        assertEquals(0, date.left)
        assertTrue("at the start: ${date.translationX}", date.translationX <= 0f && date.translationX > -1f * dp)
        // Then it moves left at 10 px a second.
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue("scrolled: ${date.translationX}", date.translationX < 0f)
        assertTrue("about 10 px a second: ${date.translationX}", date.translationX >= -12f * dp)
    }

    // --- markdown: GeckoView's `line-height: normal` ---

    @Test
    fun normalLineHeightIsGeckosForAndroidsRoboto() {
        // Android 10's Roboto: hhea 1900/-500 (FreeType rounds them out), typo 2146/-555/0 (a 1.32 em line). At 1.5x,
        // HA's h1 (28 px, 42 device px) is a 55 px line with its 39 + 11 px glyph box 2.5 px down; the h2 (20 px) 40;
        // the h3 of a 14 px body (16.38 px) 32. Blink made them 50, 36 and 29.
        fun line(sizePx: Float) = CssLineBoxSpan.normalLine(sizePx * 1900f / 2048f, sizePx * 500f / 2048f, sizePx)
        assertEquals(55f, line(42f)[0])
        assertEquals(39f + 2.5f, line(42f)[1])
        assertEquals(40f, line(30f)[0])
        assertEquals(30f, line(30f)[1])
        assertEquals(32f, line(24.575f)[0])
        assertEquals(24.5f, line(24.575f)[1])
        // Inter (USE_TYPO_METRICS, typo = hhea 1984/-494): its rounded ascent and descent, or its 1.21 em line.
        val inter = CssLineBoxSpan.normalLine(60f * 1984f / 2048f, 60f * 494f / 2048f, 60f)
        assertEquals(73f, inter[0])
        assertEquals(58.5f, inter[1])
        // A face Vitro has no table for: its own ascent and descent, rounded out.
        assertEquals(31f, CssLineBoxSpan.normalLine(20.2f, 9.1f, 24f)[0])
    }

    @Test
    fun aMarkdownH1IsAsTallAsGeckosNormalLine() {
        val md = dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx(), card("""{"type": "markdown", "content": "# Living room\nplain"}"""))
        md.measureAt(324f)
        val h1 = all(md).filterIsInstance<TextView>().first { it.text.toString() == "Living room" }
        val fm = h1.paint.fontMetrics
        val expected = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, h1.paint.textSize)[0]
        assertEquals(expected, h1.height.toFloat(), 0.5f)
        // Android's Roboto at 42 px: GeckoView's 55 px line, not Blink's 50.
        if (abs(-fm.ascent / h1.paint.textSize - 1900f / 2048f) < 0.003f) assertEquals(55, h1.height)
    }
}
