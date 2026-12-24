/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BarCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * bar-card 3.2.0's flex rows at a narrow card (the device run's w150): the name shrinks (`overflow: hidden`) and is cut
 * with "…", the value (`white-space: nowrap`) never shrinks and runs past its bar, the icon box shrinks to its icon,
 * and a missing entity's warning is as wide as its longest word, past the card. Text keeps Roboto's "ffi" apart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measures: what's wide enough depends on them.
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class BarCardLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun build(cardJson: String, widthCss: Int, vararg states: EntityState): BarCardView {
        val store = EntityStore()
        states.forEach { store.putLocal(it) }
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card", JSONObject(cardJson)))
        val dp = activity.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun sensor(id: String, state: String, unit: String? = "%") =
        EntityState(id, state, buildMap { put("friendly_name", id); unit?.let { put("unit_of_measurement", it) } })

    private fun View.leftIn(root: View): Int {
        var x = left
        var p = parent
        while (p is View && p !== root) { x += p.left; p = p.parent }
        return x
    }

    private fun TextView.textWidth() = kotlin.math.ceil(paint.measureText(text.toString()).toDouble()).toInt()

    @Test
    fun aNarrowBarShrinksTheNameAndLetsTheValueRunPastIt() {
        val view = build(
            """{"type": "custom:bar-card", "positions": {"icon": "inside", "indicator": "inside"}, "columns": 2, "height": "24px",
               "entities": [{"entity": "sensor.a", "name": "Humidity"}, {"entity": "sensor.b", "name": "Door"}]}""",
            150, sensor("sensor.a", "88"), sensor("sensor.b", "41"),
        )
        val row = view.rows.first()
        val value = row.valueView!!
        // nowrap: the whole "88 %", never cut.
        assertEquals("88 %", value.text.toString())
        assertTrue("value ${value.width} < text ${value.textWidth()}", value.width >= value.textWidth())
        assertEquals(1, value.lineCount)
        // The value ends past the bar: what doesn't fit overflows instead of squeezing the value.
        val barRight = row.fill.leftIn(view) + row.fill.width
        assertTrue("value ends ${value.leftIn(view) + value.width} within bar $barRight", value.leftIn(view) + value.width > barRight)
        // The name shrank under its text (`overflow: hidden`), is one line, and cut with "…", never broken into pieces.
        val name = row.nameView!!
        assertTrue("name ${name.width} px", name.width < kotlin.math.ceil(name.paint.measureText("Humidity").toDouble()).toInt())
        assertTrue(name.lineCount <= 1)
        assertTrue(name.text.toString(), name.text.endsWith("…") || name.text.toString() == "Humidity")
    }

    @Test
    fun aNarrowCardsWarningIsAsWideAsItsLongestWord() {
        val view = build("""{"type": "custom:bar-card", "entities": ["sensor.missing_attic_battery"]}""", 150)
        val warning = view.rows.single().warning
        assertEquals(View.VISIBLE, warning.visibility)
        val word = kotlin.math.ceil(warning.paint.measureText("sensor.missing_attic_battery").toDouble()).toInt()
        assertTrue("warning ${warning.width} < word $word", warning.width >= word + warning.paddingLeft + warning.paddingRight)
        // Its words stay whole: its lines, joined by a space, are its words (a word broken across lines would differ).
        val lines = (0 until warning.lineCount).map { warning.text.subSequence(warning.layout.getLineStart(it), warning.layout.getLineEnd(it)).toString().trim() }
        assertEquals(warning.text.toString().trim().split(Regex("\\s+")).joinToString(" "), lines.filter { it.isNotEmpty() }.joinToString(" "))
    }

    @Test
    fun textKeepsRobotosLigaturesApartAsGeckoViewDoes() {
        val view = build("""{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Office"}]}""", 498, sensor("sensor.a", "21.37", "°C"))
        val name = view.rows.single().nameView!!
        assertTrue(name.fontFeatureSettings.orEmpty(), NO_OPTIONAL_LIGATURES in name.fontFeatureSettings.orEmpty())
    }

    @Test
    fun aNarrowNamesWordsWrapWholeAndEachLineIsCut() {
        // The census shape at w150 (x-census-bar-card-split-inside-severity): a three-word name in a bar too narrow for
        // any of its words. GeckoView wraps at the spaces and cuts each line: "Li…", "R…", "T…", never a word broken in
        // two ("Li" over "vi").
        val view = build(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "align": "center-split", "title": " ",
               "title_position": "inside", "height": "24px", "padding": "0px",
               "severity": [{"value": 30, "color": "var(--label-badge-red)"}]}""",
            150, EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "device_class" to "battery", "friendly_name" to "Living Room Temperature")),
        )
        val name = view.rows.single().nameView!!
        val words = listOf("Living", "Room", "Temperature")
        val lines = (0 until name.lineCount).map { name.text.subSequence(name.layout.getLineStart(it), name.layout.getLineEnd(it)).toString().trim() }
        assertEquals(lines.toString(), 3, lines.size)
        // Each line its word: whole (fitting, or clipped where not a letter and the "…" fit), or a start of it and "…".
        for ((line, word) in lines.zip(words)) {
            assertTrue("$line cuts $word", line == word || (line.endsWith("…") && word.startsWith(line.removeSuffix("…"))))
        }
    }

    /** [v]'s box in [root]'s coordinates, cut by every ancestor that clips its children (`clipChildren`), as drawn. */
    private fun shownRect(v: View, root: View): android.graphics.RectF {
        val r = android.graphics.RectF(0f, 0f, v.width.toFloat(), v.height.toFloat())
        var c: View = v
        while (c !== root) {
            r.offset(c.left + c.translationX - c.scrollX, c.top + c.translationY - c.scrollY)
            val p = c.parent as? android.view.ViewGroup ?: break
            if (p.clipChildren && !r.intersect(0f, 0f, p.width.toFloat(), p.height.toFloat())) r.setEmpty()
            c = p
        }
        return r
    }

    @Test
    fun aNarrowNamesWrappedLinesRunOutOfItsBarUnclipped() {
        // The device run's w150 (x-census-bar-card-split-inside-severity): HA shows all three of "Li…", "R…", "T…",
        // centered on a 24 px bar and running out of it above and below; nothing between the name and the card clips.
        val view = build(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "align": "center-split", "title": " ",
               "title_position": "inside", "height": "24px", "padding": "0px",
               "severity": [{"value": 30, "color": "var(--label-badge-red)"}]}""",
            150, EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "device_class" to "battery", "friendly_name" to "Living Room Temperature")),
        )
        val name = view.rows.single().nameView!!
        assertEquals(3, name.lineCount)
        val textTop = name.totalPaddingTop + name.layout.getLineTop(0)
        val textBottom = name.totalPaddingTop + name.layout.getLineBottom(name.lineCount - 1)
        assertTrue("the name's box ${name.height} px for lines $textTop-$textBottom", name.height >= textBottom - textTop)
        val shown = shownRect(name, view)
        assertTrue("shown ${shown.height()} px of the name's ${name.height}", shown.height() >= name.height - 0.5f)
    }

    @Test
    fun aWrappedNameTallerThanTheCardsPaddingRunsPastTheCard() {
        // No title, a 24 px bar beside an outside icon, a name wrapped to three lines in a narrow card: the lines run
        // past the card's top and bottom, which `ha-card` (no `overflow`) shows. The card spills (no clip, no layer).
        val view = build(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "height": "24px", "positions": {"icon": "outside"}}""",
            150, EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature Sensor")),
        )
        val name = view.rows.single().nameView!!
        assertTrue("${name.lineCount} lines", name.lineCount >= 3)
        var top = 0f
        var c: View = name
        while (c !== view) { top += c.top + c.translationY; c = c.parent as View }
        assertTrue("the name starts at $top", top < 0f || top + name.height > view.height)
        assertTrue(view.contentSpills)
        // A name that overflows its bar but stays inside the card doesn't make it spill (the census case keeps its layer).
        val inside = build(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "align": "center-split", "title": " ",
               "title_position": "inside", "height": "24px", "padding": "0px"}""",
            150, EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature")),
        )
        org.junit.Assert.assertFalse(inside.contentSpills)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun aNameInABarBesideAnOutsideIconKeepsItsFirstLetter() {
        // The device run's w150 bar-card-positions: in the second column, Porch's bar (its icon outside, no value)
        // leaves its name 4.4 px (Gecko lays the 54.33 px card out at fractions of a px; Vitro's whole px give it 54).
        // "Porch" is cut bare there, and HA shows its "P", the letter's middle a twentieth of a px inside the box: the
        // dump reads Vitro's at Gecko's advances from Gecko's start (ExactTextClip), as the web probe reads HA's.
        val view = build(
            """{"type": "custom:bar-card", "title": "Batteries", "columns": 2, "height": "24px", "color": "#4caf50", "align": "split",
               "title_position": "left", "padding": "4px", "show_icon": true, "rounding": "50px", "entity_config": true,
               "positions": {"icon": "inside", "indicator": "inside"}, "entities": [
               {"entity": "sensor.kitchen", "name": "Kitchen", "positions": {"value": "outside"}, "height": 40},
               {"entity": "sensor.porch", "name": "Porch", "direction": "right-reverse", "positions": {"value": "off", "icon": "outside"}}]}""",
            150, sensor("sensor.kitchen", "17"), sensor("sensor.porch", "63"),
        )
        val name = view.rows[1].nameView!!
        assertEquals("Porch", name.text.toString())
        // What the dump reads (VitroDump.run): each char's advance against the clip, in the card's px.
        val exact = name as dev.glassworks.engine.vitro.ui.ExactTextClip
        val viewLeft = name.leftIn(view).toFloat()
        val clipRight = name.leftIn(view) + name.width - name.compoundPaddingRight
        val right = dev.glassworks.engine.vitro.device.ShownChars.rightEdge(clipRight, exact.clipRightPx?.let { viewLeft + it })
        val layout = name.layout
        val shown = (0 until name.text.length).filter { o ->
            val (l, r) = dev.glassworks.engine.vitro.device.ShownChars.span(layout, 0, o, viewLeft + name.totalPaddingLeft, viewLeft, exact)
            dev.glassworks.engine.vitro.device.ShownChars.shows(l, r, name.leftIn(view) + name.compoundPaddingLeft, right)
        }.joinToString("") { name.text[it].toString() }
        assertEquals("box ${exact.clipRightPx} from ${exact.drawnX(0)}", "P", shown)
        // The geometry that reading uses, which the host's fonts can't put on the device's knife edge: Gecko splits
        // the row's 163 px (175 less the 12 px gap) 81.5 / 81.5, where Vitro's whole px give 82 / 81, so Porch's card
        // starts half a px before Vitro's; its bar runs to the row's end (200), and the name's box to 4 css px before.
        val porch = view.rows[1].card
        assertEquals(-0.5f, (porch.parent as dev.glassworks.engine.vitro.cards.BarCardFlex).exactShiftOf(porch), 0.01f)
        assertEquals(194f, viewLeft + exact.clipRightPx!!, 0.01f)
        val exactWidth = (name as dev.glassworks.engine.vitro.cards.BarNameView).exactWidth!!
        assertEquals(194f - exactWidth, viewLeft + exact.drawnX(0)!!, 0.01f)
        assertTrue("an exact box, not Vitro's whole px: $exactWidth", kotlin.math.abs(exactWidth - kotlin.math.round(exactWidth)) > 0.01f)
        // The boxes drawn keep Vitro's whole px: Porch's bar ends inside its 81 px card.
        for (r in view.rows) {
            val bar = r.fill.parent as View
            assertTrue("a bar ends at ${bar.right} in a ${r.card.width} px card", bar.right <= r.card.width)
        }
        fun over(v: View): List<String> = ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).map { g.getChildAt(it) }.filter { it.visibility == View.VISIBLE }.flatMap { c ->
            (if (c.left + c.translationX < -0.5f || c.right + c.translationX > g.width + 0.5f) listOf("${c.javaClass.simpleName} ${c.left}+${c.translationX}..${c.right} in ${g.javaClass.simpleName} ${g.width} " + ((c as? TextView)?.text ?: "")) else emptyList()) + over(c) } } ?: emptyList())
        // Nothing in Porch's card runs past its box, so nothing of it spills. (Kitchen's does, as HA's does: its 20.67 px
        // bar holds a 24 px icon that can't shrink further, and the name's 8 px of margins.)
        assertEquals(emptyList<String>(), over(porch))
    }

    @Test
    fun aNarrowNameIsCutWhereGeckoViewCutsIt() {
        // The device run's w150 bar-card, -severity and -values: "Bl…", "M…" and "H…" where HA cuts them, and a name
        // with no room for a letter and the "…" ("Pump" by "running") clipped at its box, unmarked, never dropped.
        val view = build(
            """{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Black"}, {"entity": "sensor.b", "name": "Pump"}, {"entity": "sensor.c", "name": "Humidity"}]}""",
            180, sensor("sensor.a", "74"), sensor("sensor.b", "running", null), sensor("sensor.c", "30"),
        )
        val density = activity.resources.displayMetrics.density
        for (row in view.rows) {
            val name = row.nameView!!
            val full = (row.bar.optString("name"))
            val box = (name.width - name.paddingLeft - name.paddingRight).toFloat()
            val expected = when (val keep = dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(full, name.paint, box, density)) {
                dev.glassworks.engine.vitro.ui.GeckoTextCut.WHOLE, dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP -> full
                else -> full.substring(0, keep).trimEnd() + "…"
            }
            assertEquals("$full in ${box}px", expected, name.text.toString())
            assertEquals(1, name.lineCount)
        }
        // "Humidity" doesn't fit the room "30 %" leaves it, and is cut, not shown whole.
        assertTrue(view.rows[2].nameView!!.text.toString(), view.rows[2].nameView!!.text.endsWith("…"))
    }

    @Test
    fun aNamesCutSurvivesAnotherMeasureOfItsLine() {
        // The device run's w150 bar-card after b094b6c: "Black" was dumped whole and shown clipped ("Bla") where HA shows
        // "Bl…". The row's next pass measured the name for its max-content width (with no width), which put the whole
        // name back, and the bar's own measure, unchanged, didn't run again to cut it.
        val view = build("""{"type": "custom:bar-card", "entities": [{"entity": "sensor.a", "name": "Humidity"}]}""", 180, sensor("sensor.a", "30"))
        val name = view.rows.single().nameView!!
        val cut = name.text.toString()
        assertTrue(cut, cut.endsWith("…"))
        val dp = activity.resources.displayMetrics.density
        // The line's max-content query, then a layout at the same width with no new measure of the name (as when a
        // parent measures inside its own layout and the name's request to lay out again is deferred): the cut holds.
        val (l, t, r, b) = listOf(name.left, name.top, name.right, name.bottom)
        name.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        name.layout(l, t, r, b)
        assertEquals(cut, name.text.toString())
    }

    @Test
    fun aNarrowRowOfOutsideIconsSharesItsWidthAsGeckoViewDoes() {
        // Two columns of bars with their icons outside, at the device run's w150. Each `bar-card-card` is
        // `flex-basis: 100%`, so the two shrink alike; a card's min-content contribution counts its icon box at its
        // specified `width: 40px` (CSS Flexbox §9.9.3: the larger of its min-content and preferred size, and Gecko's
        // intrinsic size of a specified width), not at the 24 px icon it may shrink to inside the card's own line.
        // The device run's w150 bar-card-positions (a 2-column row with an outside icon) matches HA with this.
        val view = build(
            """{"type": "custom:bar-card", "columns": 2, "entities": [{"entity": "sensor.a", "name": "A"}, {"entity": "sensor.b", "name": "B"}]}""",
            150, sensor("sensor.a", "5"), sensor("sensor.b", "6"),
        )
        val (a, b) = view.rows
        val dp = activity.resources.displayMetrics.density
        // The two cards share the row alike, 8 px apart, and the row doesn't overflow the card's content box.
        assertEquals(a.card.width.toFloat(), b.card.width.toFloat(), 1f)
        assertTrue("${a.card.width + b.card.width} px past ${(150 - 2 - 32 - 8) * dp}", a.card.width + b.card.width <= ((150 - 2 - 32 - 8) * dp).toInt() + 1)
    }

    @Test
    fun anIconInsideABarTooNarrowForItShrinksToItsIcon() {
        // An icon inside the bar is an item of the bar's own line: `width: 40px` whose automatic minimum is its 24 px
        // icon. Two columns at 110 px leave each bar ~31 px, too narrow for 40, so the box shrinks, to no less than 24.
        val view = build(
            """{"type": "custom:bar-card", "columns": 2, "positions": {"icon": "inside", "indicator": "off", "value": "off"},
               "entities": [{"entity": "sensor.a", "name": "A"}, {"entity": "sensor.b", "name": "B"}]}""",
            110, sensor("sensor.a", "5"), sensor("sensor.b", "6"),
        )
        val dp = activity.resources.displayMetrics.density
        val icon = view.rows.first().iconView!!.parent as View
        assertTrue("icon box ${icon.width} px", icon.width < (40 * dp).toInt())
        assertTrue("icon box ${icon.width} px", icon.width >= (24 * dp).toInt() - 1)
    }

    @Test
    fun aHeldBarRunsItsHoldActionElseMoreInfoNeverItsTap() {
        // bar-card's action handler fires `hold` whenever a press is held, and handleAction runs `hold_action`, else
        // more-info: a held switch bar with `tap_action: toggle` opens More Info, it doesn't toggle.
        val store = EntityStore()
        store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val calls = ArrayList<String>()
        val opened = ArrayList<String>()
        val session = testSession(store = store, callService = { d, s, _, _ -> calls += "$d.$s" }, openMoreInfo = { opened += it })
        val view = BarCardView(testContext(activity, store, session = session), CardConfig("custom:bar-card",
            JSONObject("""{"type": "custom:bar-card", "entity": "switch.fan", "tap_action": {"action": "toggle"}}""")))
        view.rows.single().card.performLongClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), calls)
        assertEquals(listOf("switch.fan"), opened)
    }

    @Test
    fun aHeldBarWithHoldActionNoneDoesNothingNotItsTap() {
        // bar-card's action handler fires `hold` for a held press whatever the config says (hasHold only gates its
        // ripple), and handleAction runs `hold_action: none` as nothing: the tap's toggle never runs.
        val store = EntityStore()
        store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val calls = ArrayList<String>()
        val opened = ArrayList<String>()
        val session = testSession(store = store, callService = { d, s, _, _ -> calls += "$d.$s" }, openMoreInfo = { opened += it })
        val view = BarCardView(testContext(activity, store, session = session), CardConfig("custom:bar-card",
            JSONObject("""{"type": "custom:bar-card", "entity": "switch.fan", "tap_action": {"action": "toggle"}, "hold_action": {"action": "none"}}""")))
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(view, android.widget.FrameLayout.LayoutParams(300, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val card = view.rows.single().card
        val down = android.os.SystemClock.uptimeMillis()
        card.dispatchTouchEvent(android.view.MotionEvent.obtain(down, down, android.view.MotionEvent.ACTION_DOWN, 20f, 10f, 0))
        org.robolectric.shadows.ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.ui.ActionGestures.HOLD_MS + 200, java.util.concurrent.TimeUnit.MILLISECONDS)
        val up = android.os.SystemClock.uptimeMillis()
        card.dispatchTouchEvent(android.view.MotionEvent.obtain(down, up, android.view.MotionEvent.ACTION_UP, 20f, 10f, 0))
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(emptyList<String>(), calls)
        assertEquals(emptyList<String>(), opened)
        // A plain tap still toggles.
        val t = android.os.SystemClock.uptimeMillis()
        card.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 20f, 10f, 0))
        org.robolectric.shadows.ShadowLooper.idleMainLooper(40, java.util.concurrent.TimeUnit.MILLISECONDS)
        card.dispatchTouchEvent(android.view.MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, 20f, 10f, 0))
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("switch.turn_off"), calls)
    }

    @Test
    fun twoBarsForOneEntityShowOneReadingOfIt() {
        // A state that lands while the bars are drawn (the socket's thread) mustn't give two bars of one entity two
        // readings: each entity is read once per render, every bar drawn from that.
        val store = EntityStore()
        store.putLocal(sensor("sensor.a", "10"))
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card",
            JSONObject("""{"type": "custom:bar-card", "entities": ["sensor.a", {"entity": "sensor.a", "name": "Again"}]}""")))
        var reads = 0
        // Every read sees a newer state, as reads straddling updates would.
        view.readState = { id -> reads++; sensor(id, "${reads * 10 + 10}") }
        store.putLocal(sensor("sensor.a", "40"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val values = view.rows.map { it.valueView!!.text.toString() }
        assertEquals(values.toString(), 1, values.distinct().size)
        assertEquals(1, reads)
    }

    @Test
    fun aBarHiddenBySeverityStopsSpillingTheCard() {
        // A wrapped name taller than the card spills it; once a severity range hides that bar, its lines no longer lay
        // out, so they let the spill go (the card clips and gets its layer back) until a visible layout spills again.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature Sensor")))
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card", JSONObject(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "height": "24px", "positions": {"icon": "outside"},
               "severity": [{"from": 50, "to": 100, "hide": true}]}""")))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(view, android.widget.FrameLayout.LayoutParams((150 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("spills while shown", view.contentSpills)
        store.putLocal(EntityState("sensor.battery_low", "80", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature Sensor")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(View.GONE, view.rows.single().card.visibility)
        // The next layout pass has run (the hidden bar's own lines got none).
        org.junit.Assert.assertFalse("spills once hidden", view.contentSpills)
        // Shown again (12 → 80 → 20): its lines lay out again and spill again (their measure specs haven't changed, so
        // only a layout they ask for reaches them).
        store.putLocal(EntityState("sensor.battery_low", "20", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature Sensor")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("spills when shown again", view.contentSpills)
    }

    @Test
    fun aCardShownAgainAfterItsParentWasHiddenSpillsAgain() {
        // A bar-card under a conditional (or `visibility:`) is hidden and shown by an ancestor: content that ran past
        // the card (a wrapped name taller than it) runs past it again once shown.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.battery_low", "12", mapOf("unit_of_measurement" to "%", "friendly_name" to "Living Room Temperature Sensor")))
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card", JSONObject(
            """{"type": "custom:bar-card", "entity": "sensor.battery_low", "height": "24px", "positions": {"icon": "outside"}}""")))
        val dp = activity.resources.displayMetrics.density
        val holder = android.widget.FrameLayout(activity).apply { addView(view, android.widget.FrameLayout.LayoutParams((150 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(holder) })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("spills while shown", view.contentSpills)
        holder.visibility = View.GONE
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        org.junit.Assert.assertFalse("spills while hidden", view.contentSpills)
        holder.visibility = View.VISIBLE
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("spills when shown again", view.contentSpills)
    }

    @Test
    fun currentColorPaintsTheBarInTheCardsTextColor() {
        // `--bar-color: currentColor`: the background and the fill take the text color the bar inherits.
        val view = build("""{"type": "custom:bar-card", "entity": "sensor.a", "color": "currentColor"}""", 300, sensor("sensor.a", "40"))
        assertEquals(testTheme().primaryTextColor, view.rows.single().fill.fillColor)
    }

    @Test
    fun eightNarrowColumnsFillTheirRowWithoutOverflowing() {
        // Bars of 12.5 px each: whole px by rounding each far edge, so the row is as wide as its box, not 4 px past it.
        val entities = (1..8).joinToString(",") { """{"entity": "sensor.s$it", "positions": {"icon": "off", "indicator": "off", "name": "off", "value": "off"}}""" }
        val view = build("""{"type": "custom:bar-card", "columns": 8, "entities": [$entities]}""", 190, *(1..8).map { sensor("sensor.s$it", "5") }.toTypedArray())
        val row = view.rows.first().card.parent as View
        val right = view.rows.maxOf { it.card.right }
        assertTrue("cards end at $right in a ${row.width} px row", right <= row.width)
        // Each bar inside its card: the exact (fractional) widths move only the reading, never a drawn box past its
        // card's whole px (an 81 px card's bar grown to 82, which also made the card spill).
        for (r in view.rows) {
            val bar = r.fill.parent as View
            assertTrue("a bar ends at ${bar.right} in a ${r.card.width} px card", bar.right <= r.card.width)
        }
        org.junit.Assert.assertFalse(view.contentSpills)
    }

    @Test
    fun underRtlTheRowStartsOnTheRight() {
        // `flex-direction: row` starts at inline-start: under RTL the first bar is the right one.
        val store = EntityStore()
        store.putLocal(sensor("sensor.a", "5")); store.putLocal(sensor("sensor.b", "6"))
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card",
            JSONObject("""{"type": "custom:bar-card", "columns": 2, "entities": ["sensor.a", "sensor.b"]}""")))
        // Attached under an RTL parent, as on a panel in an RTL language: the rows inherit the direction. A view resolves
        // right to left only in an app that says it supports it (the test app doesn't by itself; EntityRowViewTest).
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val host = android.widget.FrameLayout(activity).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            activity.setContentView(host)
            host.addView(view)
            val dp = activity.resources.displayMetrics.density
            view.measure(View.MeasureSpec.makeMeasureSpec((300 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val (a, b) = view.rows
            // The first bar on the right, the second to its left, 8 px apart (its `margin-right` now between them).
            assertTrue("first ${a.card.left}, second ${b.card.left}", a.card.left > b.card.left)
            assertTrue("second ends ${b.card.right}, first starts ${a.card.left}", b.card.right <= a.card.left)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    fun anOutsideIndicatorFirstInItsLineShowsPastItWithoutSpillingTheCard() {
        // With the icon off, the outside indicator leads its bar (`left: -6px`): it runs past the line's left edge,
        // but sits inside the card's 16 px padding, so it shows unclipped without dropping the card's layer.
        val view = build("""{"type": "custom:bar-card", "entity": "sensor.a", "positions": {"icon": "off"}}""", 300, sensor("sensor.a", "5"))
        val line = view.rows.single().card
        val box = line.getChildAt(0)
        assertTrue("the indicator's box at ${box.left} + ${box.translationX}", box.left + box.translationX < 0f)
        val shown = shownRect(box, view)
        assertTrue("shown ${shown.width()} px of indicator ${box.width}", shown.width() >= box.width - 0.5f)
        org.junit.Assert.assertFalse("stays inside the card's padding", view.contentSpills)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun sidewaysOverflowInsideTheCardKeepsTheCardLayer() {
        // #1676: Kitchen's contentbar items run past its 20.67 px bar, but stay well inside the 150 px card: the card
        // must keep its clip and hardware layer (contentSpills == false).
        val inside = build(
            """{"type": "custom:bar-card", "title": "Batteries", "columns": 2, "height": "24px", "color": "#4caf50", "align": "split",
               "title_position": "left", "padding": "4px", "show_icon": true, "rounding": "50px", "entity_config": true,
               "positions": {"icon": "inside", "indicator": "inside"}, "entities": [
               {"entity": "sensor.kitchen", "name": "Kitchen", "positions": {"value": "outside"}, "height": 40},
               {"entity": "sensor.porch", "name": "Porch", "direction": "right-reverse", "positions": {"value": "off", "icon": "outside"}}]}""",
            150, sensor("sensor.kitchen", "17"), sensor("sensor.porch", "63"),
        )
        val kitchenBar = inside.rows[0].fill.parent as android.view.ViewGroup
        val kitchenContent = kitchenBar.getChildAt(1) as android.view.ViewGroup
        val kitchenRightInLine = (0 until kitchenContent.childCount).maxOf { kitchenContent.getChildAt(it).let { c -> c.right + c.translationX } }
        assertTrue("Kitchen's items ($kitchenRightInLine) run past its bar (${kitchenContent.width})", kitchenRightInLine > kitchenContent.width + 0.5f)
        org.junit.Assert.assertFalse("content staying inside the card must not spill", inside.contentSpills)
        // Control: a warning wider than the card runs past the card's own right edge and still spills.
        val pastCard = build("""{"type": "custom:bar-card", "entities": ["sensor.missing_attic_battery"]}""", 150)
        assertTrue("content running past the card edge still spills", pastCard.contentSpills)
    }

    @Test
    fun spillReevaluatesWhenCardShrinksWithoutRelayingOutUnchangedLine() {
        // #1688 Codacy: when a second row hides and shrinks the card, the first row's own bounds don't change (so
        // Android may skip its onLayout), yet its wrapped name now runs past the card's bottom edge and must spill.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.a", "12", mapOf("unit_of_measurement" to "%", "friendly_name" to "Alpha Beta Gamma Delta Epsilon")))
        store.putLocal(EntityState("sensor.b", "80", mapOf("unit_of_measurement" to "%", "friendly_name" to "Other")))
        val view = BarCardView(testContext(activity, store), CardConfig("custom:bar-card", JSONObject(
            """{"type": "custom:bar-card", "title": "Bars", "entities": [
               {"entity": "sensor.a", "height": "24px", "positions": {"icon": "off", "value": "off"}},
               {"entity": "sensor.b", "height": "40px", "positions": {"icon": "off", "name": "off", "value": "off"}, "severity": [{"from": 0, "to": 50, "hide": true}]}]}"""
        )))
        val dp = activity.resources.displayMetrics.density
        activity.setContentView(android.widget.FrameLayout(activity).apply {
            addView(view, android.widget.FrameLayout.LayoutParams((100 * dp).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val name = view.rows[0].nameView!!
        assertTrue("${name.lineCount} lines", name.lineCount >= 4)
        // While row 1 is visible below, row 0's overflowing name stays inside the card's bottom edge.
        var initTop = 0f
        var p: View = name
        while (p !== view) { initTop += p.top + p.translationY; p = p.parent as View }
        org.junit.Assert.assertFalse("row 0 ($initTop..${initTop + name.height}) stays inside card (0..${view.height}) while row 1 is visible", view.contentSpills)
        // Hide row 1 via severity -> card shrinks while row 0's own bounds stay identical.
        store.putLocal(EntityState("sensor.b", "10", mapOf("unit_of_measurement" to "%", "friendly_name" to "Other")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        var top = 0f
        var c: View = name
        while (c !== view) { top += c.top + c.translationY; c = c.parent as View }
        assertTrue("name bottom ${top + name.height} must exceed shrunken card height ${view.height}", top + name.height > view.height + 0.5f)
        assertTrue("unchanged line must spill once card shrinks past its bottom edge", view.contentSpills)
        // Restore row 1 -> card grows back and spill clears.
        store.putLocal(EntityState("sensor.b", "80", mapOf("unit_of_measurement" to "%", "friendly_name" to "Other")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        org.junit.Assert.assertFalse("spill must clear once card grows back past the line", view.contentSpills)
    }

    @Test
    fun aDoubleTapActionIsIgnoredAndEachTapRunsTapAction() {
        // #1683: bar-card 3.2.0 passes hasDoubleClick while its actionHandler reads options.hasDoubleTap, so
        // double_tap_action never runs and every tap immediately runs tap_action.
        val store = EntityStore()
        store.putLocal(EntityState("switch.fan", "on", mapOf("friendly_name" to "Fan")))
        val calls = ArrayList<String>()
        val opened = ArrayList<String>()
        val session = testSession(store = store, callService = { d, s, _, _ -> calls += "$d.$s" }, openMoreInfo = { opened += it })
        val view = BarCardView(testContext(activity, store, session = session), CardConfig("custom:bar-card",
            JSONObject("""{"type": "custom:bar-card", "entity": "switch.fan", "tap_action": {"action": "toggle"}, "double_tap_action": {"action": "more-info"}}""")))
        activity.setContentView(android.widget.FrameLayout(activity).apply { addView(view, android.widget.FrameLayout.LayoutParams(300, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)) })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val card = view.rows.single().card
        repeat(2) {
            val t = android.os.SystemClock.uptimeMillis()
            card.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 20f, 10f, 0))
            org.robolectric.shadows.ShadowLooper.idleMainLooper(30, java.util.concurrent.TimeUnit.MILLISECONDS)
            card.dispatchTouchEvent(android.view.MotionEvent.obtain(t, android.os.SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, 20f, 10f, 0))
            org.robolectric.shadows.ShadowLooper.idleMainLooper(40, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("switch.turn_off", "switch.turn_on"), calls)
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun aHugeHeightIsClampedNotAThrow() {
        // `height: 1e40` passes the compat rule as a number; its float is Infinity, which roundToInt and MeasureSpec
        // can't take. It's clamped to a finite height and the card lays out.
        val view = build("""{"type": "custom:bar-card", "entity": "sensor.a", "height": 1e40}""", 300, sensor("sensor.a", "5"))
        assertTrue(view.rows.single().fill.height > 0)
        assertEquals(dev.glassworks.engine.vitro.cards.BarCardView.MAX_HEIGHT_CSS, dev.glassworks.engine.vitro.cards.BarCardView.barHeightCss(1e40), 0f)
        assertEquals(dev.glassworks.engine.vitro.cards.BarCardView.MAX_HEIGHT_CSS, dev.glassworks.engine.vitro.cards.BarCardView.barHeightCss("1" + "0".repeat(40) + "px"), 0f)
    }

    @Test
    fun anOutsideValueSitsFlushAgainstItsBar() {
        // `.value-direction-right { margin-left: auto }` replaces the value's 4 px left margin; the bar grows into all
        // the room, so the auto margin is 0 and "17 %" starts where the bar ends (HA's s1/bar-card-positions).
        val view = build("""{"type": "custom:bar-card", "entity": "sensor.a", "positions": {"value": "outside"}}""", 300, sensor("sensor.a", "17"))
        val row = view.rows.single()
        val barRight = (row.fill.parent as View).right
        assertEquals(barRight, row.valueView!!.left)
    }

    @Test
    fun anIndicatorIsA16PxBoxSoA24PxBarsLineStays24() {
        // `bar-card-indicator { height: 16px; align-self: center }`: its line hangs out of the box, but the box is
        // what the line counts. With the icon off, a 24 px bar's line is 24 px, at any font scale.
        val view = build("""{"type": "custom:bar-card", "entity": "sensor.a", "height": 24, "positions": {"icon": "off", "name": "off", "value": "off"}}""", 300, sensor("sensor.a", "5"))
        val dp = activity.resources.displayMetrics.density
        assertEquals((24 * dp).toInt(), view.rows.single().card.height)
    }
}
