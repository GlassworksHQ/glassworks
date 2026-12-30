/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.EnergyBadge
import dev.glassworks.engine.vitro.ui.EntityFilterBadge
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
import dev.glassworks.engine.vitro.ui.buildBadgeBar
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** HA's `entity-filter` badge (#4438), and an `entity-filter` card around a card of one entity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class EntityFilterBadgeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var release = "2026.12.0"
    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", release) },
        )
    }

    private val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    /** Past a badge's fade. */
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    private fun put(id: String, state: String) = store.putLocal(EntityState(id, state, emptyMap())).also { idle() }
    private fun badge(json: String): ViewGroup {
        val v = VitroView(activity, store, 0xFF000000.toInt()).buildBadge(JSONObject(json).let { CardConfig(it.getString("type"), it) }, ctx) as ViewGroup
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        return v
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }.map { it.text.toString() }

    /** 2027.1 waits for a reading, and `not` holds with one of its conditions false. */
    @Test fun badgesFollowTheReleasesConditions() {
        put("sensor.a", " ")
        put("light.b", "off")
        val blank = """{"type":"entity-filter","entities":["sensor.a"],"conditions":[{"condition":"numeric_state","below":1}]}"""
        val none = """{"type":"entity-filter","entities":["light.b"],"conditions":[{"condition":"not","conditions":[
            {"condition":"state","state":"off"},{"condition":"state","state":"on"}]}]}"""
        for (version in listOf("2026.10.0", "2026.11.0", "2026.12.0")) {
            release = version
            assertEquals(version, 1, badge(blank).childCount)
            assertEquals(version, 1, badge(none).childCount)
        }
        release = "2027.1.0"
        assertEquals(0, badge(none).childCount)
        val waiting = badge(blank)
        assertEquals(0, waiting.childCount)
        put("sensor.a", "0")
        assertEquals(1, waiting.childCount)
    }

    @Test fun itShowsTheOnesThatPassAndFollowsThem() {
        put("sensor.a", "one")
        put("sensor.b", "two")
        val v = badge("""{"type": "entity-filter", "entities": ["sensor.a", {"entity": "sensor.b", "state_filter": ["three"]}, "sensor.gone"], "state_filter": ["one", "uno"]}""")
        assertEquals(listOf("One"), texts(v))
        val first = v.getChildAt(0)
        put("sensor.a", "uno")
        assertEquals("the same ones pass: the badge stays", listOf("Uno"), texts(v))
        assertSame(first, v.getChildAt(0))
        put("sensor.b", "three")
        assertEquals("its own filter", listOf("Uno", "Three"), texts(v))
        assertNotSame(first, v.getChildAt(0))
        put("sensor.a", "x")
        put("sensor.b", "x")
        assertEquals(0, v.childCount)
        assertEquals("empty, it keeps its place in the row", View.VISIBLE, v.visibility)
    }

    @Test fun aRowCanMakeAnEnergyBadge() {
        put("sensor.a", "one")
        val v = badge("""{"type":"entity-filter","entities":[{"type":"power-total","entity":"sensor.a"}],"state_filter":["one"]}""")
        assertTrue(v.getChildAt(0) is EnergyBadge)
    }

    @Test fun aLateEntityCanPassAndRebuildsReleaseTheOldBadges() {
        val v = badge("""{"type":"entity-filter","entities":["sensor.a","sensor.b"],"state_filter":[{"operator":">","value":9}]}""")
        assertEquals(0, v.childCount)
        assertEquals(1, store.listenerCount("sensor.a"))
        put("sensor.a", "10")
        assertEquals(listOf("10"), texts(v))
        val old = v.getChildAt(0)
        val visible = store.listenerCount("sensor.a")
        assertTrue(visible > 1)
        put("sensor.b", "12")
        assertEquals(listOf("10", "12"), texts(v))
        assertNotSame(old, v.getChildAt(0))
        assertEquals(null, old.parent)
        assertEquals(visible, store.listenerCount("sensor.a"))
        put("sensor.a", "9")
        assertEquals(listOf("12"), texts(v))
        assertEquals(1, store.listenerCount("sensor.a"))
        activity.setContentView(View(activity))
        idle()
        assertEquals(0, store.listenerCount("sensor.a"))
        assertEquals(0, store.listenerCount("sensor.b"))
    }

    @Test fun conditionsWinOverAnyStateFilter() {
        put("sensor.a", "one")
        put("sensor.b", "two")
        val v = badge("""{"type": "entity-filter", "entities": ["sensor.a", {"entity": "sensor.b", "state_filter": ["two"]}], "conditions": [{"condition": "state", "state": "one"}]}""")
        assertEquals("the badge, unlike the card, asks the conditions first", listOf("One"), texts(v))
    }

    @Test fun itWrapsInARowThatWrapsAndNotInOneThatScrolls() {
        for (i in 0 until 9) put("sensor.s$i", "a state $i")
        val json = JSONObject("""{"type": "entity-filter", "entities": ${JSONArray((0 until 9).map { "sensor.s$it" })}, "state_filter": [{"operator": "!=", "value": ""}]}""")
        val bar = VitroView(activity, store, 0xFF000000.toInt()).buildBadgeBar(listOf(LovelaceParser.parseCard(json, strip = false)), ctx)
        val v = all(bar).filterIsInstance<EntityFilterBadge>().single()
        bar.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), any)
        assertTrue("the filter extends past the scroll window", v.measuredWidth > 300)
        bar.layout(0, 0, 300, bar.measuredHeight)
        assertEquals("one row", 1, (0 until v.childCount).map { v.getChildAt(it).top }.distinct().size)
        val line = v.measuredHeight
        v.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.AT_MOST), any)
        assertTrue("${v.measuredHeight} px", v.measuredHeight > 2 * line)
        assertTrue(v.measuredWidth <= 300)
    }

    @Test fun anEntitysOwnVisibilityHidesItsBadgeAndTheGapBesideIt() {
        put("sensor.a", "one")
        put("sensor.b", "two")
        put("sensor.c", "three")
        put("switch.show", "off")
        val rule = """"visibility": [{"condition": "state", "entity": "switch.show", "state": "on"}]"""
        val v = badge("""{"type": "entity-filter", "entities": ["sensor.a", {"entity": "sensor.b", $rule}, "sensor.c"], "state_filter": ["one", "two", "three"]}""")
        fun width(): Int { v.measure(any, any); return v.measuredWidth }
        val gap = 8
        fun badgeWidth(i: Int) = v.getChildAt(i).measuredWidth
        assertEquals(listOf(View.VISIBLE, View.GONE, View.VISIBLE), (0 until 3).map { v.getChildAt(it).visibility })
        assertEquals("no gap for the hidden one", width(), badgeWidth(0) + gap + badgeWidth(2))
        put("switch.show", "on")
        settle()
        assertEquals(View.VISIBLE, v.getChildAt(1).visibility)
        assertEquals(width(), badgeWidth(0) + gap + badgeWidth(1) + gap + badgeWidth(2))
        put("switch.show", "off")
        settle()
        assertEquals("hidden again", width(), badgeWidth(0) + gap + badgeWidth(2))
    }

    @Test fun whatItsRulesNameIsFollowedFromHomeAssistant() {
        val rule = """[{"condition": "state", "entity": "switch.rule", "state": "on"}]"""
        val badge = """{"type": "entity-filter", "entities": [{"entity": "sensor.a", "state_filter": ["one"], "visibility": ${rule.replace("rule", "shown")}}], "conditions": $rule}"""
        val view = LovelaceParser.parseView(0, JSONObject("""{"badges": [$badge], "cards": []}"""))
        val followed = CardRouter.referencedEntities(view)
        assertTrue("$followed", followed.containsAll(listOf("sensor.a", "switch.rule", "switch.shown")))
    }

    @Test fun aFilterWithItsOwnVisibilityWrapsTooAndComesBack() {
        for (i in 0 until 9) put("sensor.s$i", "a state $i")
        put("switch.show", "off")
        val json = JSONObject("""{"type": "entity-filter", "entities": ${JSONArray((0 until 9).map { "sensor.s$it" })}, "state_filter": [{"operator": "!=", "value": ""}],
            "visibility": [{"condition": "state", "entity": "switch.show", "state": "on"}]}""")
        val bar = VitroView(activity, store, 0xFF000000.toInt()).buildBadgeBar(listOf(LovelaceParser.parseCard(json, strip = false)), ctx, wrap = true) as ViewGroup
        activity.setContentView(FrameLayout(activity).apply { addView(bar, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        settle()
        fun height(): Int { bar.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), any); return bar.measuredHeight }
        assertEquals("hidden", 0, height())
        put("switch.show", "on")
        settle()
        val filter = all(bar).filterIsInstance<EntityFilterBadge>().single()
        assertTrue("${height()} px", height() > 2 * filter.getChildAt(0).measuredHeight)
        assertTrue(filter.measuredWidth <= 300)
    }

    @Test fun aScrollingRowStartsAtItsFirstBadgeOnTheRightInHebrew() {
        val previous = HaLocale.current
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        try {
            put("sensor.a", "42")
            val badges = List(9) { LovelaceParser.parseCard(JSONObject("""{"type":"entity","entity":"sensor.a"}""")) }
            val bar = VitroView(activity, store, 0xFF000000.toInt()).buildBadgeBar(badges, ctx) as ViewGroup
            bar.measure(MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY), any)
            bar.layout(0, 0, 150, bar.measuredHeight)
            val row = bar.getChildAt(0) as ViewGroup
            assertTrue(row.width > bar.width)
            assertEquals("opens at the right edge", row.width - bar.width, bar.scrollX)
            assertEquals("first badge at the right", row.width, row.getChildAt(0).right)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test fun aCardOfOneEntityIsDrawnWithoutTheEntities() {
        put("sensor.a", "one")
        fun inner(card: String) = EntityFilterConfig.settledCard(
            CardConfig("entity-filter", JSONObject("""{"type": "entity-filter", "entities": ["sensor.a"], "state_filter": ["one"], "card": $card}""")), january = false, store::get,
        ).raw
        for (type in listOf("picture-entity", "tile", "entity", "custom:button-card")) {
            val card = inner("""{"type":"$type","entity":"sensor.b"}""")
            assertEquals(type, false, card.has("entities"))
            assertEquals("sensor.b", card.getString("entity"))
        }
        assertEquals(1, inner("""{"type": "glance"}""").getJSONArray("entities").length())
    }
}
