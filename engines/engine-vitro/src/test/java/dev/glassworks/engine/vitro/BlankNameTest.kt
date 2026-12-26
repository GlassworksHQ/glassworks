/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardHeaderRow
import dev.glassworks.engine.vitro.cards.NoWrapLine
import dev.glassworks.engine.vitro.cards.collapses
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A name or a title of spaces alone, as people write one to have none: Home Assistant's cards have their header for it,
 * with its padding, as `" "` is truthy, but no line in it, as CSS collapses the spaces. A no-break space keeps its line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlankNameTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val nbsp = "\u00a0"

    private fun render(card: String): VitroView {
        val store = EntityStore()
        fun put(id: String, state: String, more: Map<String, Any?> = emptyMap()) = store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Named") + more))
        put("light.a", "on", mapOf("brightness" to 128))
        put("sensor.a", "65", mapOf("unit_of_measurement" to "%"))
        put("plant.a", "ok", mapOf("moisture" to 40, "unit_of_measurement_dict" to mapOf("moisture" to "%")))
        put("alarm_control_panel.a", "armed_away", mapOf("supported_features" to 3))
        put("todo.a", "0", mapOf("supported_features" to 15))
        put("calendar.a", "off")
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0; useTestSession(haUser = { JSONObject().put("is_admin", true) }) }
        // A second card, so that where the first one ends shows, a fraction of a px too.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [{"type": "vertical-stack", "cards": [$card, {"type": "tile", "entity": "sensor.a", "name": "after"}]}]}]}""")), null)
        activity.setContentView(vv)
        repeat(2) {
            ShadowLooper.idleMainLooper()
            vv.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 960, 800)
        }
        return vv
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun at(v: View) = IntArray(2).also(v::getLocationInWindow)

    private fun text(vv: View, words: String) = all(vv).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == words }

    /** Where the card under [card] starts. */
    private fun end(card: String) = at(text(render(card), "after"))[1]

    private fun json(value: String) = JSONObject.quote(value)

    private fun assertLine(line: IntRange, blanks: List<String>, card: (String) -> String) {
        val kept = end(card(nbsp))
        for (blank in blanks) assertTrue("${card(blank)}: ${kept - end(card(blank))}", kept - end(card(blank)) in line)
    }

    @Test
    fun aNameOfSpacesHasNoLine() {
        for ((type, entity, line) in listOf(Triple("gauge", "sensor.a", 28..28), Triple("light", "light.a", 26..27), Triple("plant-status", "plant.a", 38..39))) {
            assertLine(line, listOf("", " ", "  ", "\t", "\n")) { """{"type": "$type", "entity": "$entity", "name": ${json(it)}}""" }
        }
    }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    /** On a right-to-left page the title's view shows it behind a direction mark ([dev.glassworks.engine.vitro.cards.hasNoLine]). */
    @Test
    fun aTitleOfSpacesHasNoLineOnARightToLeftPageEither() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        aTitleOfSpacesHasItsHeaderWithoutTheLine()
    }

    @Test
    fun aTitleOfSpacesHasItsHeaderWithoutTheLine() {
        val tile = """{"type": "tile", "entity": "light.a"}"""
        for (more in listOf(
            """"type": "entities", "entities": ["light.a"]""", """"type": "glance", "entities": ["light.a"]""", """"type": "todo-list", "entity": "todo.a"""",
            """"type": "markdown", "content": "x"""", """"type": "vertical-stack", "cards": [$tile]""", """"type": "horizontal-stack", "cards": [$tile]""",
            """"type": "grid", "cards": [$tile]""", """"type": "custom:stack-in-card", "cards": [$tile]""", """"type": "custom:vertical-stack-in-card", "cards": [$tile]""",
        )) {
            assertLine(28..29, listOf(" ", " \n")) { """{$more, "title": ${json(it)}}""" }
            // The header's padding is still there: 44 px of it, 40 in a stack; an entities card's 36 takes the place of 16.
            val padding = when { "stack\"" in more || "\"grid\"" in more -> 40; "entities\", " in more -> 20; "glance" in more -> 28; else -> 44 }
            if ("markdown" !in more) assertEquals(more, padding, end("""{$more, "title": " "}""") - end("""{$more}"""))
        }
    }

    @Test
    fun aTilesStateIsInTheMiddleAlone() {
        fun state(name: String) = at(text(render("""{"type": "tile", "entity": "light.a", "name": ${json(name)}, "state_content": "state"}"""), "On"))[1]
        assertEquals(state(""), state(" "))
        assertTrue(state(nbsp) > state(" "))
    }

    @Test
    fun anAlarmPanelsStateIsAtTheHeadersStart() {
        fun chip(name: String) = at(text(render("""{"type": "alarm-panel", "entity": "alarm_control_panel.a", "name": ${json(name)}}"""), "Armed away"))[0]
        assertEquals(chip(""), chip(" "))
        assertTrue(chip(nbsp) > chip(" "))
    }

    /** The spaces are no item of the flex row, so the link has it alone: at its start, and as high as the title's line is. */
    @Test
    fun aGraphsLinkIsAtTheHeadersStart() {
        fun row(title: String) = all(render("""{"type": "history-graph", "entities": ["sensor.a"], "title": ${json(title)}}""")).filterIsInstance<CardHeaderRow>().single()
        val (blank, kept) = row(" ") to row(nbsp)
        assertEquals(kept.height, blank.height)
        assertEquals(blank.paddingLeft, blank.getChildAt(1).left)
        assertEquals(kept.width - kept.paddingRight, kept.getChildAt(1).right)
    }

    @Test
    fun aCalendarsTitleOfSpacesIsItsPadding() {
        fun height(title: String) = all(render("""{"type": "calendar", "entities": ["calendar.a"], "title": ${json(title)}}""")).filterIsInstance<NoWrapLine>().single().height
        assertEquals(16, height(" "))
        assertEquals(45, height(nbsp))
    }

    @Test
    fun aClocksTitleOfSpacesIsAnEmptyOne() {
        fun digits(title: String) = all(render("""{"type": "clock", "title": ${json(title)}}""")).filterIsInstance<TextView>().filter { it.isShown && it.text.matches(Regex("\\d\\d?")) }.map { at(it)[1] }
        assertEquals(digits(""), digits(" "))
        assertTrue(digits(nbsp).first() > digits(" ").first())
    }

    @Test
    fun onlySpacesTabsAndLineFeedsCollapse() {
        for (blank in listOf("", " ", " \t\n ")) assertTrue(blank.collapses())
        for (kept in listOf("a", " a ", nbsp, "\u2003", "\u200b")) assertFalse(kept.collapses())
    }
}
