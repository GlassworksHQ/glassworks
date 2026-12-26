/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where the parts of an entities row and a to-do row stand sideways at every density (#4528): each within half a px of
 * its place in HA's CSS. Every length cut to whole px, a name stood 2.8 px too far left at 1.33x.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RowEdgesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp get() = activity.resources.displayMetrics.density
    private val context by lazy { testContext(activity, theme = testTheme(true), session = testSession(store = store, haConfig = { JSONObject().put("version", "2026.12.0") })) }

    private fun put(id: String, state: String, attrs: Map<String, Any?>) = store.putLocal(EntityState(id, state, attrs))

    private fun lay(v: View, css: Int = 324): View = v.apply {
        activity.setContentView(this)
        repeat(2) {
            measure(MeasureSpec.makeMeasureSpec(Math.round(css * dp), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(it, MeasureSpec.UNSPECIFIED))
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun View.leftIn(card: View): Int = generateSequence(this) { it.parent as? View }.takeWhile { it !== card }.sumOf { it.left } - card.paddingLeft

    /** The left and right edge of the text [label] in [card], px from inside its border. */
    private fun edges(card: View, label: String): Pair<Int, Int> {
        fun CharSequence.plain() = toString().replace('\u00A0', ' ').trim()
        for (v in all(card)) {
            if (v is TextView && v.text.plain() == label) return v.leftIn(card).let { it to it + v.width }
            if (v is EntityRowView) v.drawnTexts().firstOrNull { it.text.plain() == label }?.let { return (v.leftIn(card) + it.left).let { x -> x to x + it.layout.width } }
        }
        error("no $label")
    }

    private fun near(what: String, css: Double, px: Int) = assertEquals("$what at ${dp}x", css * dp, px.toDouble(), 0.51)

    private fun entities(): View {
        put("sensor.power", "49", mapOf("unit_of_measurement" to "W", "friendly_name" to "Fridge Power"))
        put("light.accent", "off", mapOf("friendly_name" to "Accent"))
        put("input_button.go", "2026-11-12T08:00:00+00:00", mapOf("friendly_name" to "Router Restart"))
        put("input_select.mode", "Evening", mapOf("friendly_name" to "House mode", "options" to listOf("Evening", "Day")))
        put("cover.blind", "open", mapOf("friendly_name" to "Blind", "supported_features" to 11))
        put("weather.home", "sunny", mapOf("friendly_name" to "Forecast", "temperature" to 21, "temperature_unit" to "°C"))
        return lay(EntitiesCardView(context, LovelaceParser.parseCard(JSONObject("""{"type": "entities", "title": "Rows", "icon": "mdi:home", "entities": [
            "sensor.power", "light.accent", "input_button.go", "cover.blind", "weather.home",
            {"entity": "sensor.power", "name": "Two lines", "secondary_info": "entity-id"},
            {"type": "button", "entity": "light.accent", "name": "A button"}, {"type": "text", "name": "A text", "text": "Garden", "icon": "mdi:wifi"},
            {"type": "weblink", "name": "Help", "url": "/config"}]}"""))))
    }

    /** 16 px of padding, the 40 px badge and 16 px more: every kind of row starts its name at 72, a header with an icon at 66. */
    private fun entitiesRows() {
        val card = entities()
        for (name in listOf("Fridge Power", "Accent", "Router Restart", "Blind", "Forecast", "Two lines", "sensor.power", "A button", "A text", "Help"))
            near("$name's left", 72.0, edges(card, name).first)
        near("the title's left", 66.0, edges(card, "Rows").first)
        for (icon in all(card).filterIsInstance<MdiIconView>().filter { it.visibility == View.VISIBLE && it.width in Math.round(23 * dp)..Math.round(25 * dp) && it.leftIn(card) < 40 * dp }) {
            near("an icon's left", 24.0, icon.leftIn(card))
            near("an icon's right", 48.0, icon.leftIn(card) + icon.width)
        }
        val inside = card.width - card.paddingLeft - card.paddingRight
        near("a state ends 16 px from the end", 16.0, inside - edges(card, "49 W").second)
    }

    private fun todo(version: String): TodoListCardView {
        store.putLocal(EntityState("todo.chores", "2", mapOf("supported_features" to 4)))
        val ctx = testContext(activity, theme = testTheme(true), session = testSession(store = store, haConfig = { JSONObject().put("version", version) }))
        return TodoListCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "todo-list", "entity": "todo.chores", "hide_create": true}"""))).apply {
            setItemsForTest(listOf(TodoItem("1", "Descale", false, due = "2030-01-15"), TodoItem("2", "Water", false, due = null)))
            lay(this)
        }
    }

    /** 20 px of padding, the 20 px box and 24 px more (8 before 2026.12); the time after a 14 px clock and 4 px. */
    private fun todoRows() {
        for ((version, start) in listOf("2026.12.0" to 64.0, "2026.11.0" to 48.0)) {
            val card = todo(version)
            for (name in listOf("Descale", "Water")) near("$version: $name's left", start, edges(card, name).first)
            val due = all(card).filterIsInstance<ViewGroup>().first { it.javaClass.simpleName == "DueRow" }
            near("$version: the clock's left", start, due.getChildAt(0).leftIn(card))
            near("$version: the time's left", start + 18, due.getChildAt(1).leftIn(card))
        }
    }

    private fun everything() {
        entitiesRows()
        todoRows()
    }

    @Test @Config(qualifiers = "w1080dp-h1080dp-mdpi") fun at1() = everything()

    @Test @Config(qualifiers = "w1080dp-h1080dp-tvdpi") fun at133() = everything()

    @Test @Config(qualifiers = "w1080dp-h1080dp-hdpi") fun at15() = everything()

    @Test @Config(qualifiers = "w1080dp-h1080dp-420dpi") fun at2625() = everything()

    /** A right-to-left page has the same edges from the right. */
    @Test @Config(qualifiers = "w1080dp-h1080dp-tvdpi") fun fromTheRight() {
        val saved = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            val card = entities()
            val inside = card.width - card.paddingLeft - card.paddingRight
            for (name in listOf("Router Restart", "Two lines", "A button", "A text")) near("$name's right", 72.0, inside - edges(card, name).second)
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }
}
