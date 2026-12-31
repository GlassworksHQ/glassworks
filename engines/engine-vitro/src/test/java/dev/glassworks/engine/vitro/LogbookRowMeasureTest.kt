/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.BoringLayout
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClippedNameText
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookItem
import dev.glassworks.engine.vitro.cards.LogbookRow
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.ui.NativeCut
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextView
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/**
 * How often a logbook row's texts are measured and laid out as it scrolls in (#3779): a list row's four texts took 76
 * measures and 31 layouts in nested layouts, 121 and 48 with a cause, about 19 ms of an S1's main thread a row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h720dp-hdpi", shadows = [LogbookRowMeasureTest.Counting::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogbookRowMeasureTest {
    /** Android's TextView, its measures and layouts counted. */
    @Implements(TextView::class)
    class Counting : ShadowTextView() {
        @RealObject private lateinit var real: TextView

        @Implementation
        protected fun onMeasure(w: Int, h: Int) {
            measures++
            Shadow.directlyOn<Any, TextView>(real, TextView::class.java, "onMeasure", from(INT, w), from(INT, h))
        }

        @Implementation
        protected fun makeNewLayout(want: Int, hint: Int, boring: BoringLayout.Metrics?, hintBoring: BoringLayout.Metrics?, ellipsis: Int, scroll: Boolean) {
            layouts++
            Shadow.directlyOn<Any, TextView>(real, TextView::class.java, "makeNewLayout", from(INT, want), from(INT, hint),
                from(BoringLayout.Metrics::class.java, boring), from(BoringLayout.Metrics::class.java, hintBoring), from(INT, ellipsis),
                from(Boolean::class.javaPrimitiveType, scroll))
        }
    }

    private companion object {
        val INT: Class<Int>? = Int::class.javaPrimitiveType
        var measures = 0
        var layouts = 0
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Before fun home() {
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "a", "name": "Living room"}]"""))
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.a", "en": "Ceiling light", "ai": "a"}]}"""))
    }

    @After fun forget() = HaDisplay.reset()

    /** Measures and layouts for each of [texts] rows' texts, the item laid out at [fraction] under its px. */
    private fun counts(layout: LogbookRows.Layout, cause: Boolean, showCause: Boolean, fraction: Float): Pair<Int, Int> {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Ceiling light"))) }
        val ctx = testContext(activity, store, session = testSession(store = store))
        val rows = LogbookRows(ctx, { HaLogbook.Users.NONE }, layout, showCause, LogbookDetails(ctx))
        val e = LogbookEntry("light.a", null, null, "on", 1_794_499_680.0,
            contextEventType = if (cause) "automation_triggered" else null, contextName = if (cause) "Good night" else null)
        val item = LogbookItem(activity)
        item.fraction = fraction
        item.addView(rows.row(e, false, false, HaLogbook.NameDetail.AREA), LinearLayout.LayoutParams(-1, -2))
        measures = 0
        layouts = 0
        item.measure(View.MeasureSpec.makeMeasureSpec(718, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        item.layout(0, 0, item.measuredWidth, item.measuredHeight)
        assertTrue("the setup: the row is there", item.height >= 60)
        return measures to layouts
    }

    @Test fun aListRowMeasuresEachTextOnce() {
        for (showCause in listOf(false, true)) for (cause in listOf(false, true)) for (fraction in listOf(0f, 0.3f, -0.4f)) {
            val texts = if (cause && showCause) 5 else 4
            val (measured, laidOut) = counts(LogbookRows.Layout.LIST, cause, showCause, fraction)
            val what = "cause $cause, on its own line $showCause, at $fraction"
            // Whatever px the row's exact height rounds to there.
            assertEquals("measures: $what", texts, measured)
            assertTrue("layouts: $laidOut, $what", laidOut <= texts + 1)
        }
    }

    /** A letter that fits the name's exact box, and not its whole px, stays: the first measure is the only one. */
    @Test @Config(qualifiers = "w960dp-h720dp-mdpi")
    fun aLongNameIsCutAtItsExactBox() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
        val name = "Living room ceiling light above the big table"
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "light.a").put("en", name).put("ai", "a"))))
        var close = 0
        for (scale in listOf(1f, 1.25f, 1.6f)) {
            val ctx = testContext(activity, store, theme = testTheme().copy(fontScale = scale), session = testSession(store = store))
            for (width in 300..500) {
                val row = LogbookRows(ctx, { HaLogbook.Users.NONE }, LogbookRows.Layout.LIST, details = LogbookDetails(ctx))
                    .row(LogbookEntry("light.a", null, null, "a longer state that wraps over lines", 1_794_499_680.0), false, false, HaLogbook.NameDetail.AREA)
                val item = LogbookItem(activity).apply { addView(row, LinearLayout.LayoutParams(-1, -2)) }
                item.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val subject = (0 until (row as LogbookRow).childCount).map(row::getChildAt).filterIsInstance<ClippedNameText>().single()
                val box = subject.exactBox!!
                val want = NativeCut.keep(name, subject.paint, box)
                if (want < 1 || want == NativeCut.keep(name, subject.paint, subject.measuredWidth.toFloat())) continue
                close++
                val shown = subject.layout.text.toString().substringBefore('\u2026')
                assertEquals("x$scale at $width: a box of $box", name.take(want), shown)
            }
        }
        assertTrue("the setup: some boxes have a letter in their last fraction ($close)", close > 0)
    }

    @Test fun aValueWrapsAtSixtyPercentOfThePrimaryLine() {
        val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h720dp-${dpi}dpi")
            val ctx = testContext(RuntimeEnvironment.getApplication(), store, session = testSession(store = store))
            val row = LogbookRows(ctx, { HaLogbook.Users.NONE }, LogbookRows.Layout.LIST, details = LogbookDetails(ctx))
                .row(LogbookEntry("light.a", null, null, "נלחץ", 1_794_499_680.0), false, false, HaLogbook.NameDetail.AREA) as LogbookRow
            val value = (0 until row.childCount).map(row::getChildAt).filterIsInstance<TextView>().single { it.text.toString() == "נלחץ" }
            val fixed = row.paddingLeft + row.paddingRight + ctx.px(28f) + ctx.px(24f) + 2 * ctx.px(8f)
            fun lines(content: Int): List<String> {
                row.measure(View.MeasureSpec.makeMeasureSpec(fixed + content, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val layout = value.layout
                return (0 until layout.lineCount).map { value.text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
            }
            // The 150 CSS px card at 1× has 48 px of content and the value is 28.85 px wide.
            val width = ctx.px(48f)
            assertEquals("$dpi dpi", listOf("נלח", "ץ"), lines(width - if (dpi == 160) 0 else 2))
            assertEquals("$dpi dpi", listOf("נלחץ"), lines(width + 2))
        }
    }

    @Test fun theOtherRowsStayAsCheapAsTheyAre() {
        for (cause in listOf(false, true)) {
            val inline = counts(LogbookRows.Layout.INLINE, cause, false, 0f)
            assertTrue("inline: $inline", inline.first <= 10 && inline.second <= 3)
            val timeline = counts(LogbookRows.Layout.TIMELINE, cause, true, 0f)
            assertTrue("timeline: $timeline", timeline.first <= 20 && timeline.second <= 9)
        }
    }
}
