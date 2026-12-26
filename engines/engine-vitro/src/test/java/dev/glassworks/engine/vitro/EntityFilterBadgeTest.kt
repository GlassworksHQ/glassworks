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
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildBadge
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

/** HA's `entity-filter` badge (#4438), and an `entity-filter` card around a card of one entity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class EntityFilterBadgeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun put(id: String, state: String) = store.putLocal(EntityState(id, state, emptyMap())).also { idle() }
    private fun badge(json: String): ViewGroup {
        val v = VitroView(activity, store, 0xFF000000.toInt()).buildBadge(JSONObject(json).let { CardConfig(it.getString("type"), it) }, ctx) as ViewGroup
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        idle()
        return v
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }.map { it.text.toString() }

    @Test fun itShowsTheOnesThatPassAndFollowsThem() {
        put("sensor.a", "one")
        put("sensor.b", "two")
        val v = badge("""{"type": "entity-filter", "entities": ["sensor.a", {"entity": "sensor.b", "state_filter": ["three"]}, "sensor.gone"], "state_filter": ["one", "uno"]}""")
        assertEquals(listOf("one"), texts(v))
        val first = v.getChildAt(0)
        put("sensor.a", "uno")
        assertEquals("the same ones pass: the badge stays", listOf("uno"), texts(v))
        assertSame(first, v.getChildAt(0))
        put("sensor.b", "three")
        assertEquals("its own filter", listOf("uno", "three"), texts(v))
        assertNotSame(first, v.getChildAt(0))
        put("sensor.a", "x")
        put("sensor.b", "x")
        assertEquals(0, v.childCount)
        assertEquals("empty, it keeps its place in the row", View.VISIBLE, v.visibility)
    }

    @Test fun conditionsWinOverAnyStateFilter() {
        put("sensor.a", "one")
        put("sensor.b", "two")
        val v = badge("""{"type": "entity-filter", "entities": ["sensor.a", {"entity": "sensor.b", "state_filter": ["two"]}], "conditions": [{"condition": "state", "state": "one"}]}""")
        assertEquals("the badge, unlike the card, asks the conditions first", listOf("one"), texts(v))
    }

    @Test fun itWrapsInARowThatWrapsAndNotInOneThatScrolls() {
        for (i in 0 until 9) put("sensor.s$i", "a state $i")
        val v = badge("""{"type": "entity-filter", "entities": ${JSONArray((0 until 9).map { "sensor.s$it" })}, "state_filter": [{"operator": "!=", "value": ""}]}""")
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        v.measure(any, any)
        val line = v.measuredHeight
        v.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.AT_MOST), any)
        assertTrue("${v.measuredHeight} px", v.measuredHeight > 2 * line)
        assertTrue(v.measuredWidth <= 300)
    }

    @Test fun aCardOfOneEntityIsDrawnWithoutTheEntities() {
        put("sensor.a", "one")
        fun inner(card: String) = EntityFilterConfig.settledCard(
            CardConfig("entity-filter", JSONObject("""{"type": "entity-filter", "entities": ["sensor.a"], "state_filter": ["one"], "card": $card}""")), store::get,
        ).raw
        assertEquals(false, inner("""{"type": "picture-entity", "entity": "sensor.b"}""").has("entities"))
        assertEquals(1, inner("""{"type": "glance"}""").getJSONArray("entities").length())
    }
}
