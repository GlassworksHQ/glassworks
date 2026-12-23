/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.panels.RecorderFilterView
import dev.glassworks.engine.vitro.panels.RecorderIntegrations
import dev.glassworks.engine.vitro.panels.RecorderTypes
import dev.glassworks.engine.vitro.ui.MdiIconView
import java.util.Locale
import java.util.concurrent.Executor
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Expanded filters in History's Sources pane follow the page even with Latin labels (#3027). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecorderFilterRtlTest {
    private val previous = HaLocale.current
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private var chosen = emptyList<String>()

    @After fun restore() = HaLocale.set(previous, notify = false)

    private fun filter(state: RecorderFilterView.State, language: String = "he"): RecorderFilterView {
        HaLocale.set(FrontendLocale(language = language), notify = false)
        return RecorderFilterView(testContext(activity), emptyList(), state, null, false, Executor { it.run() },
            { error("Unexpected fallback") }, { chosen = it }).apply {
            activity.setContentView(this)
            measure(View.MeasureSpec.makeMeasureSpec(510, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            layout(0, 0, 510, 640)
        }
    }

    private fun integrations(language: String = "he") = filter(RecorderFilterView.State(
        RecorderFilterView.Kind.INTEGRATIONS, emptySet(), search = "lig",
        options = RecorderIntegrations(JSONArray("""[{"domain":"light","name":"2. Light"}]"""), null, Locale.US),
    ), language)

    @Test fun searchLeadsWithTheMagnifierAndClearsFromTheLeft() {
        val view = integrations()
        val field = view.getChildAt(0) as ViewGroup
        val glass = field.getChildAt(0) as MdiIconView
        val input = field.getChildAt(1) as EditText
        val clear = field.getChildAt(2) as MdiIconView
        assertEquals("mdi:magnify", glass.icon)
        assertTrue(glass.left > input.right)
        assertTrue(clear.right <= input.left)
        clear.performClick()
        assertEquals("", view.state.search)
        assertEquals(View.GONE, clear.visibility)
    }

    @Test fun latinQueryStartsAtTheRightWithoutDirectionMarks() {
        val field = integrations().getChildAt(0) as ViewGroup
        val input = field.getChildAt(1) as EditText
        input.onPreDraw()
        assertEquals("lig", input.text.toString())
        assertEquals(input.width.toFloat(), input.layout.getLineRight(0) - input.scrollX, 1f)
    }

    @Test fun numberedIntegrationReadsFromTheRightAndStillSelectsItsDomain() {
        val row = integrations().findViewWithTag<ViewGroup>("light")
        val label = row.getChildAt(1) as TextView
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, label.layout.getParagraphDirection(0))
        assertEquals(label.layout.width.toFloat(), label.layout.getLineRight(0), 1f)
        assertTrue(row.getChildAt(0).left > label.right)
        assertEquals(24, row.getChildAt(2).left)
        row.performClick()
        assertEquals(listOf("light"), chosen)
    }

    @Test fun typeLoadsTheSameComponentTranslationsAsTheHebrewPage() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val requests = mutableListOf<JSONObject>()
        val ctx = testContext(activity, session = testSession(callWs = { msg, _ -> requests.add(msg) }))
        activity.setContentView(RecorderFilterView(ctx, emptyList(),
            RecorderFilterView.State(RecorderFilterView.Kind.TYPE, emptySet()), null, false, Executor { it.run() }, {}, {}))
        val components = requests.single { it.optString("category") == "entity_component" }
        assertEquals("he", components.getString("language"))
        assertEquals(false, components.opt("config_flow"))
        assertTrue(!requests.single { it.optString("category") == "title" }.has("config_flow"))
    }

    @Test fun typeChevronAndCheckboxTrailTheLabelAndChildrenIndentFromTheRight() {
        val types = RecorderTypes(mapOf("sensor" to setOf("temperature", "humidity")),
            components = JSONObject().put("component.sensor.entity_component.temperature.name", "2. Temperature"))
        val view = filter(RecorderFilterView.State(RecorderFilterView.Kind.TYPE, setOf("sensor"), options = types))
        val parent = view.findViewWithTag<ViewGroup>("sensor")
        val child = view.findViewWithTag<ViewGroup>("sensor/temperature")
        assertEquals(24, parent.width - parent.getChildAt(0).right)
        assertEquals(72, child.width - child.getChildAt(0).right)
        assertEquals(24, child.getChildAt(2).left)
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, (child.getChildAt(1) as TextView).layout.getParagraphDirection(0))
        val arrow = parent.getChildAt(2)
        assertTrue(arrow.right <= parent.getChildAt(1).left)
        assertTrue(arrow.left > parent.getChildAt(3).right)
        arrow.performClick()
        assertTrue(view.state.expanded.isEmpty())
    }

    @Test fun activityCausesShareTheOptionLayoutWithoutASearchField() {
        val view = filter(RecorderFilterView.State(RecorderFilterView.Kind.CAUSES, emptySet()))
        assertEquals(1, view.childCount)
        val row = view.findViewWithTag<ViewGroup>("automation")
        assertEquals(24, row.width - row.getChildAt(0).right)
        assertEquals(24, row.getChildAt(2).left)
        row.performClick()
        assertEquals(listOf("automation"), chosen)
    }

    @Test fun englishKeepsBothLeadingIconsOnTheLeft() {
        val view = integrations("en")
        val field = view.getChildAt(0) as ViewGroup
        val row = view.findViewWithTag<ViewGroup>("light")
        assertTrue(field.getChildAt(0).right < field.getChildAt(1).left)
        assertEquals(24, row.getChildAt(0).left)
        assertEquals(24, row.width - row.getChildAt(2).right)
    }
}
