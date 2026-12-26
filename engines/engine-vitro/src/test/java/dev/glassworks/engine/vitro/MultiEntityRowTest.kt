/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.text.Layout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityTogglePair
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.MultiEntityRowView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** `custom:multiple-entity-row` drawn: what each value's tap, hold and double tap run, what a new state changes, and where the values stand. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class MultiEntityRowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val sent = ArrayList<String>()
    private var now = 1_764_000_000_000L
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to id.substringAfter('.')) + attrs, lastChanged = now / 1000.0))
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, now = { now },
        callService = { domain, service, data, _ -> sent += "$domain.$service ${data?.opt("entity_id") ?: ""}".trim() },
        navigate = { sent += "go $it" }, openMoreInfo = { sent += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private inner class Shown(row: String, width: Int = 500, rtl: Boolean = false) {
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [{"type": "custom:multiple-entity-row", $row}]}""")))
        init {
            val page = FrameLayout(activity)
            if (rtl) {
                activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
                page.layoutDirection = View.LAYOUT_DIRECTION_RTL
            }
            activity.setContentView(page)
            page.addView(card, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT))
            ShadowLooper.idleMainLooper()
        }
        val view get() = ParityViews.all(card).filterIsInstance<MultiEntityRowView>().single()
        val cells get() = (0 until view.childCount).map { view.getChildAt(it) as ViewGroup }.filter { it.visibility == View.VISIBLE }

        /** Every value with its header, top down; a header's empty line is a "_". */
        val says get() = cells.map { c -> ParityViews.all(c).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.sortedBy { it.top }.joinToString("|") { t -> if (t.text.toString() == "\u00a0") "_" else t.text.toString().replace('\u00a0', ' ') } }
        val texts get() = ParityViews.all(card).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString().replace('\u00a0', ' ') }

        /** A finger on the row at [x] px of its values. */
        fun tap(x: Float, held: Long = 20) {
            val at = SystemClock.uptimeMillis()
            fun send(action: Int, t: Long) = MotionEvent.obtain(at, t, action, x, view.height / 2f, 0).let { view.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, at)
            ShadowLooper.idleMainLooper(held, TimeUnit.MILLISECONDS)
            send(MotionEvent.ACTION_UP, at + held)
        }
        fun settle() = ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
    }

    private fun garden() {
        put("sensor.main", "5", "unit_of_measurement" to "W")
        put("sensor.rain", "12", "unit_of_measurement" to "mm")
        put("light.pond", "on")
    }

    @Test fun everyValueTakesItsOwnTapHoldAndDoubleTap() {
        garden()
        val r = Shown(""""entity": "sensor.main", "tap_action": {"action": "navigate", "navigation_path": "/row"}, "entities": ["sensor.rain",
            {"entity": "light.pond", "tap_action": {"action": "toggle"}, "hold_action": {"action": "more-info"}, "double_tap_action": {"action": "navigate", "navigation_path": "/twice"}}]""")
        assertEquals(listOf("rain|12 mm", "pond|on"), r.says.take(2).map { it.lowercase() })
        val (rain, pond, main) = r.cells
        r.tap(rain.left + 3f); r.settle()
        assertEquals("a value's own tap is More Info of it", listOf("info sensor.rain"), sent)
        sent.clear()
        r.tap(rain.right - 2f); r.settle()
        assertEquals("the gap after it is its own", listOf("info sensor.rain"), sent)
        assertEquals(rain.right, pond.left)
        sent.clear()
        r.tap(pond.left + 3f); r.settle()
        assertEquals("one tap, one call: $sent", 1, sent.size)
        assertTrue("$sent", sent.single().endsWith("light.pond"))
        sent.clear()
        r.tap(pond.left + 3f, held = 700); r.settle()
        assertEquals(listOf("info light.pond"), sent)
        sent.clear()
        r.tap(pond.left + 3f); r.tap(pond.left + 3f); r.settle()
        assertEquals(listOf("go /twice"), sent)
        sent.clear()
        r.tap(main.left + 3f); r.settle()
        assertEquals("the row's state does what the row does", listOf("go /row"), sent)
    }

    @Test fun aSwitchSwitchesItsOwnEntity() {
        garden()
        val r = Shown(""""entity": "sensor.main", "show_state": false, "entities": [{"entity": "light.pond", "toggle": true}]""")
        val switch = ParityViews.all(r.view).filterIsInstance<HaSwitchView>().single()
        assertTrue(switch.isOn)
        put("light.pond", "off")
        r.settle()
        assertEquals("it follows its entity", false, switch.isOn)
        r.tap(r.view.width / 2f); r.settle()
        assertEquals("$sent", 1, sent.size)
        assertTrue("$sent", sent.single().endsWith("light.pond"))
        // Home Assistant can't tell its state: an off and an on button. And with the entity gone, only the mark.
        put("light.pond", "unknown")
        r.settle()
        assertEquals(false, switch.isShown)
        store.applyCompressedEvent(JSONObject().put("r", JSONArray(listOf("light.pond"))))
        r.settle()
        assertEquals(1, ParityViews.all(r.view).count { it.isShown && (it is MdiIconView || it is HaSwitchView || it is EntityTogglePair) })
    }

    @Test fun anotherEntitysNewStateShows() {
        garden()
        put("sensor.gone", "unavailable")
        val r = Shown(""""entity": "sensor.main", "secondary_info": {"entity": "sensor.rain", "name": "Rain"}, "entities": [{"entity": "sensor.rain", "name": false}, {"entity": "sensor.gone", "name": "Late", "hide_unavailable": true}, {"entity": "sensor.never", "name": "Lost"}]""")
        assertEquals("what's away is left out, what isn't there is marked", listOf("_|12 mm", "Lost", "_|5 W"), r.says)
        assertEquals("a mark in the place of what isn't there", 1, ParityViews.all(r.cells[1]).count { it is MdiIconView && it.isShown && it.width == css(24) && it.height == css(24) })
        put("sensor.rain", "13", "unit_of_measurement" to "mm")
        put("sensor.gone", "7")
        r.settle()
        assertEquals(listOf("_|13 mm", "Late|7", "Lost", "_|5 W"), r.says)
        assertTrue("${r.texts}", "Rain 13 mm" in r.texts)
    }

    @Test fun anIconStandsInAValuesPlaceAndAPictureInTheIcons() {
        garden()
        put("person.gardener", "home", "entity_picture" to "/api/image/serve/gardener/512x512")
        val r = Shown(""""entity": "sensor.main", "show_state": false, "entities": [{"entity": "light.pond", "icon": true, "name": false}, {"entity": "light.pond", "icon": "mdi:fish", "toggle": true, "name": "Fish"}, {"entity": "person.gardener", "icon": true}]""")
        val icons = r.cells.map { c -> ParityViews.all(c).filterIsInstance<MdiIconView>().single { it.isShown } }
        assertEquals("an icon goes before a switch", "mdi:fish", icons[1].icon)
        assertTrue("${icons.map { it.width to it.height }}", icons.all { it.width == css(24) && it.height == css(24) })
        assertEquals("the picture's 40 px", css(40), r.cells[2].let { c -> (0 until c.childCount).map(c::getChildAt).maxOf { if (it is TextView) 0 else it.width } })
        assertTrue("under its header", icons[1].top > ParityViews.all(r.cells[1]).filterIsInstance<TextView>().single().top)
    }

    /** As on a panel: no app declares `supportsRtl`, so Android would read "12 mm" from the left. */
    @Test fun aRightToLeftPagesTextReadsFromTheRight() {
        val before = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            garden()
            val r = Shown(""""entity": "sensor.main", "entities": ["sensor.rain"]""")
            val value = ParityViews.all(r.cells[0]).filterIsInstance<TextView>().first { "12" in it.text }
            assertEquals(Layout.DIR_RIGHT_TO_LEFT, value.layout.getParagraphDirection(0))
            assertTrue("the first value is the one next to the name", r.cells[0].left > r.cells[1].left)
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    private fun css(px: Int) = Math.round(px * activity.resources.displayMetrics.density)

    @Test fun aTimeGoesOnByItself() {
        garden()
        val r = Shown(""""entity": "sensor.main", "show_state": false, "secondary_info": {"attribute": "last-changed", "name": false}, "entities": [{"attribute": "last-changed", "name": "Changed"}]""")
        val first = r.says
        now += 5 * 60_000
        ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES)
        assertEquals("Changed|5 minutes ago", r.says.single())
        assertTrue("$first", first != r.says)
        assertTrue("${r.texts}", r.texts.count { it == "5 minutes ago" } == 2)
        // Off the screen it stops, and it's right again as it comes back.
        val page = r.card.parent as ViewGroup
        page.removeView(r.card)
        now += 5 * 60_000
        ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES)
        assertEquals("Changed|5 minutes ago", r.says.single())
        page.addView(r.card)
        r.settle()
        assertEquals("Changed|10 minutes ago", r.says.single())
    }

    @Test fun rightToLeftTheValuesStandTheOtherWayRound() {
        garden()
        val row = """"entity": "sensor.main", "entities": ["sensor.rain", "light.pond"]"""
        val ltr = Shown(row)
        val rtl = Shown(row, rtl = true)
        val across = ltr.view.width
        assertEquals(across, rtl.view.width)
        ltr.cells.zip(rtl.cells).forEach { (a, b) -> assertTrue("${a.left}..${a.right} and ${b.left}..${b.right} of $across", kotlin.math.abs(a.left - (across - b.right)) <= 1) }
        assertTrue(rtl.cells[0].left > rtl.cells[2].left)
    }

    /** Six rows with a power sensor each: a new value lays out its own row, and nothing around it. */
    @Test fun aNewValueLaysOutItsRowAlone() {
        garden()
        fun power(i: Int, watts: String) = put("sensor.power$i", watts, "unit_of_measurement" to "W")
        for (i in 1..6) power(i, "1200")
        var asked = 0
        var measured = 0
        val page = object : FrameLayout(activity) {
            override fun requestLayout() { asked++; super.requestLayout() }
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) { measured++; super.onMeasure(widthMeasureSpec, heightMeasureSpec) }
        }
        val rows = (1..6).joinToString { """{"type": "custom:multiple-entity-row", "entity": "sensor.main", "entities": [{"entity": "sensor.power$it", "name": "Power"}, {"attribute": "last-changed", "name": "Changed"}]}""" }
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [$rows]}""")))
        activity.setContentView(page)
        page.addView(card, FrameLayout.LayoutParams(500, FrameLayout.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        val views = ParityViews.all(card).filterIsInstance<MultiEntityRowView>().toList()
        fun shown(i: Int) = ParityViews.all(views[i]).filterIsInstance<TextView>().first { "W" in it.text }
        asked = 0
        measured = 0
        for (step in 1..10) {
            for (i in 1..6) power(i, "${1200 + step}")
            ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        }
        assertEquals("1,210 W", shown(5).text.toString().replace('\u00a0', ' '))
        assertEquals("60 values of the same width", 0 to 0, asked to measured)
        power(3, "8")
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("8 W", shown(2).text.toString().replace('\u00a0', ' '))
        assertEquals("a narrower one, at the row's end all the same", 0 to 0, asked to measured)
        assertEquals(views[1].right, views[2].right)
        // And the times that go on by themselves.
        now += 5 * 60_000
        ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES)
        assertTrue(ParityViews.all(card).filterIsInstance<TextView>().count { it.text.toString() == "5 minutes ago" } == 6)
        assertEquals("the clock", 0 to 0, asked to measured)
    }

    /** With no color option the card asks for the state's color (`resolveColor`), for its own icon and the values'. */
    @Test fun iconsTakeTheStatesColorUnlessTheConfigSaysNo() {
        put("switch.pump", "on")
        fun tints(more: String) = Shown(""""entity": "switch.pump", "entities": [{"entity": "switch.pump", "icon": true}]$more""").let { r ->
            ParityViews.all(r.card).filterIsInstance<MdiIconView>().filter { it.isShown }.map { it.tintColor }.toList()
        }
        val plain = tints(", \"state_color\": false")
        assertEquals(2, plain.size)
        for (more in listOf("", ", \"state_color\": true", ", \"state_color\": null")) assertTrue(more, tints(more).zip(plain).all { (a, b) -> a != b })
    }

    @Test fun emptyValuesAndMoreGapsThanRoom() {
        garden()
        val r = Shown(""""entity": "sensor.main", "name": "Main", "show_state": false, "entities": [${List(9) { """{"attribute": "missing", "unit": false, "name": false}""" }.joinToString()}]""", width = 150)
        assertEquals(9, r.cells.size)
        assertTrue(r.view.isLaidOut)
        assertEquals("the card is there, and no error in its place", "Main", r.texts.first { it.isNotBlank() })
    }

    /** A value that changes while an entity filter hides the row is right as it's shown again. */
    @Test fun aRowShownAgainHasTodaysValues() {
        garden()
        put("input_boolean.show", "on")
        val config = """{"type": "entity-filter", "entities": [{"type": "custom:multiple-entity-row", "entity": "sensor.main", "entities": [{"entity": "sensor.rain", "name": false}]}],
            "conditions": [{"condition": "state", "entity": "input_boolean.show", "state": "on"}]}"""
        val card = dev.glassworks.engine.vitro.cards.EntityFilterCardView(ctx(), LovelaceParser.parseCard(JSONObject(config))) { EntitiesCardView(ctx(), it) }
        val page = FrameLayout(activity)
        activity.setContentView(page)
        page.addView(card, FrameLayout.LayoutParams(500, FrameLayout.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        fun rain() = ParityViews.all(card).filterIsInstance<MultiEntityRowView>().filter { it.isShown }.flatMap { ParityViews.all(it) }.filterIsInstance<TextView>()
            .map { it.text.toString().replace('\u00a0', ' ') }.firstOrNull { "mm" in it }
        assertEquals("12 mm", rain())
        put("input_boolean.show", "off")
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(null, rain())
        put("sensor.rain", "99", "unit_of_measurement" to "mm")
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        put("input_boolean.show", "on")
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("99 mm", rain())
    }

    /** The card refuses an entry that is neither an id nor a map, and Home Assistant shows its error in the row's place. */
    @Test fun anEmptyEntryIsTheCardsError() {
        garden()
        val config = JSONObject("""{"type": "entities", "entities": [{"type": "custom:multiple-entity-row", "entity": "sensor.main", "entities": ["sensor.rain", null]}]}""")
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(config))
        assertEquals(0, ParityViews.all(card).filterIsInstance<MultiEntityRowView>().count())
    }

    /** Whatever the row's width: a name cut to nothing keeps its padding, and the values start right after it. */
    @Test fun valuesTooWideForTheRowStartWhereTheNameEnds() {
        garden()
        val row = """"entity": "sensor.main", "entities": [{"entity": "light.pond", "toggle": true}, "sensor.rain"]"""
        val lefts = (150..220).map { w -> Shown(row, width = w) }.filter { r -> r.cells.last().right > r.view.right - r.view.left - 1 || r.view.left + r.cells.last().right > (r.view.parent as View).width }
            .map { r -> r.cells.first().left }
        assertTrue("${lefts.size} widths", lefts.size > 20)
        assertEquals(setOf(0), lefts.toSet())
    }

    @Test fun aRenamedFormatAndATextSize() {
        garden()
        val r = Shown(""""entity": "sensor.main", "time_format": "precision2", "secondary_info": "last-changed", "entities": [{"entity": "sensor.rain", "name": false, "styles": {"font-size": "20px"}}]""")
        assertEquals("5.00 W", r.says.last().substringAfter('|'))
        assertTrue("the second line isn't in that format: ${r.texts}", r.texts.none { "nvalid" in it })
        val (rain, main) = r.cells.map { c -> ParityViews.all(c).filterIsInstance<TextView>().first { it.text.length > 1 } }
        assertEquals(20f / 14f, rain.textSize / main.textSize, 0.01f)
    }
}
