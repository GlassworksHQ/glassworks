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
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.MediaPosition
import dev.glassworks.engine.vitro.cards.MoreInfoSheetHeader
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** More Info's state row and header, and a time in Activity, at every density and at `--ha-font-size-scale` 1 and 1.25 (#4804). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoFontDensityTest {
    private fun each(check: (VitroCardContext, Float, String) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) for (scale in listOf(1f, 1.25f)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                check(testContext(controller.get(), theme = testTheme().copy(vars = mapOf("ha-font-size-scale" to "$scale"))), scale, "$dpi dpi, scale $scale")
            }
        }
    }

    private fun place(v: View, width: Int, height: Int = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) {
        v.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), height)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    /** Two lines of 1.2 and 1.6 times the text: 39.2 px, at least 40, and 49 at 1.25. */
    @Test fun theStateRowIsAsTallAsItsTwoLines() = each { ctx, scale, at ->
        val card = MoreInfoStateCard(ctx, "binary_sensor.hall")
        card.bind(EntityState("binary_sensor.hall", "on", mapOf("friendly_name" to "Hall"), 1234.0))
        place(card, ctx.px(500f))
        val row = card.getChildAt(0) as ViewGroup
        val labels = row.getChildAt(1) as ViewGroup
        for (text in listOf(labels.getChildAt(0), labels.getChildAt(1), row.getChildAt(2))) assertEquals(at, 14f * scale * ctx.dp, (text as TextView).textSize, 0.05f)
        assertEquals(at, maxOf(40f, 39.2f * scale) * ctx.dp, card.exactHeightPx, 0.05f)
        assertTrue("$at: both lines are in the row", labels.getChildAt(1).bottom <= row.height + 1)
    }

    @Test fun theHeaderGrowsItsTextsAndNotItself() = each { ctx, scale, at ->
        val header = MoreInfoSheetHeader(ctx, true, { false }, {}, {})
        header.setTitle("binary_sensor.hall", null, "Details")
        place(header.bar, ctx.px(580f), MeasureSpec.makeMeasureSpec(ctx.px(68f), MeasureSpec.EXACTLY))
        val titles = header.bar.getChildAt(1) as ViewGroup
        val (crumb, main) = titles.getChildAt(0) as TextView to titles.getChildAt(1) as TextView
        assertEquals(at, 14f * scale * ctx.dp, crumb.textSize, 0.05f)
        assertEquals(at, 20f * scale * ctx.dp, main.textSize, 0.05f)
        assertEquals("$at: one over the other", main.top, crumb.bottom)
        assertTrue("$at: both in the bar", crumb.top >= 0 && main.bottom <= header.bar.height)
    }

    /** Its slider's times keep their size and their line as the clock moves on. */
    @Test fun aPlayersTimesGrow() = each { ctx, scale, at ->
        val position = MediaPosition(ctx) {}
        fun bind(seconds: Int) {
            position.bind(EntityState("media_player.den", "paused", mapOf("supported_features" to 2, "media_position" to seconds, "media_duration" to 245)), 245.0)
            place(position, ctx.px(400f))
        }
        val times = position.getChildAt(1) as ViewGroup
        for (seconds in listOf(61, 62)) {
            bind(seconds)
            for (i in 0..1) {
                val time = times.getChildAt(i) as TextView
                assertEquals(at, 10.5f * scale * ctx.dp, time.textSize, 0.05f)
                assertEquals("$at: its line, ${time.text}", 10.5f * scale * ctx.dp, time.layout.height.toFloat(), 1f)
            }
        }
        position.stop()
    }

    /** A time that's cut starts where its column does, a whole one ends where it does, on both kinds of page. */
    @Test fun onlyACutTimeStartsAtItsColumnsStart() {
        val before = HaLocale.current
        val entry = LogbookEntry(entityId = "light.hall", name = "Hall Light", message = null, state = "on", whenSec = 1_760_000_000.0, contextUserId = null)
        try {
            val seen = mutableSetOf<Boolean>()
            for (language in listOf("en", "he")) {
                HaLocale.set(before.copy(language = language), notify = false)
                for (dpi in listOf(160, 213, 240, 320, 420)) for (vars in listOf("ha-font-size-scale" to "1", "ha-font-size-scale" to "1.25", "ha-font-size-s" to "22px")) {
                    RuntimeEnvironment.setQualifiers("+${dpi}dpi")
                    Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                        val ctx = testContext(controller.get(), theme = testTheme().copy(vars = mapOf(vars)))
                        val at = "$language, $dpi dpi, $vars"
                        val rows = LogbookRows(ctx, { HaLogbook.Users(names = emptyMap(), persons = emptyMap(), system = emptySet()) }, LogbookRows.Layout.TIMELINE, details = LogbookDetails(ctx))
                        val row = rows.row(entry, true, true, HaLogbook.NameDetail.NONE) as ViewGroup
                        place(row, ctx.px(740f))
                        val time = (0 until row.childCount).map(row::getChildAt).filterIsInstance<TextView>().first()
                        assertEquals(at, 72f * ctx.dp, time.width.toFloat(), 1f) // its edges are on whole px
                        val cut = time.layout.getEllipsisCount(0) > 0
                        seen += cut
                        val atLeft = time.layout.getLineLeft(0) < 1f
                        val atRight = time.layout.getLineRight(0) > time.layout.width - 1f
                        val start = if (language == "he") atRight else atLeft
                        val end = if (language == "he") atLeft else atRight
                        assertTrue("$at: cut=$cut left=${time.layout.getLineLeft(0)} right=${time.layout.getLineRight(0)} of ${time.layout.width}", if (cut) start else end)
                    }
                }
            }
            assertEquals("both kinds were checked", setOf(true, false), seen)
        } finally {
            HaLocale.set(before, notify = false)
        }
    }
}
