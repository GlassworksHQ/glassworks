/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarEventDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** An event's details, where they do more than say what the event is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarEventDetailsTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun open(event: String, on: Activity = activity): CalendarEventDialog {
        val at = VitroClock.now() / 1000.0
        val store = EntityStore()
        store.putLocal(EntityState("calendar.a", "on", mapOf("friendly_name" to "Family"), lastChanged = at - 3_600, lastUpdated = at - 300))
        val ctx = testContext(on, store = store)
        val dialog = CalendarEventDialog(ctx, CalendarCardView.parseEvents(JSONArray("[$event]"), "calendar.a").single(), 0xff00aa00.toInt())
        dialog.show()
        settle()
        val v = checkNotNull(dialog.shown)
        v.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 720, 1200)
        return dialog
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun tip() = shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing }

    /** `state-info`'s tooltip (`ha-tooltip for="relative-time" trigger="hover focus click"`), on every release. */
    @Test fun aTapOnTheTimeSaysWhenTheCalendarChangedAndWasUpdated() {
        val dialog = open("""{"summary":"Museum trip","start":"2026-11-12","end":"2026-11-13"}""")
        val time = all(dialog.shown!!).filterIsInstance<TextView>().single { it.text.toString() == "1 hour ago" }
        assertTrue("a keyboard and TalkBack reach it", time.isFocusable)
        assertEquals("android.widget.Button", time.createAccessibilityNodeInfo().className)
        time.performClick()
        settle()
        assertEquals(listOf("Last changed:", "1 hour ago", "Last updated:", "5 minutes ago"), texts(tip()!!.contentView))
        time.performClick()
        assertNull("a second tap closes it", tip())
        settle()
        time.performClick()
        assertTrue(tip() != null)
        dialog.close()
        settle()
        assertNull("it goes with the dialog", tip())
    }

    /** The `<br>` before a description: a 14 px line like the others, 28 device px at 1.5x (device run 2026-12-30). */
    @Test fun theLineBeforeTheDescriptionIsAsTallAsTheOthers() {
        for (density in FirstReadPage.DENSITIES) {
            RuntimeEnvironment.setQualifiers("w480dp-h800dp-${Math.round(density * 160)}dpi")
            val own = Robolectric.buildActivity(Activity::class.java).setup().get()
            val dialog = open("""{"summary":"Museum trip","start":"2026-11-12","end":"2026-11-13","location":"North entrance","description":"Bring a packed lunch"}""", own)
            val lines = all(dialog.shown!!.panel).filterIsInstance<TextView>()
            fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
            val (date, place, about) = listOf("November 12, 2026", "North entrance", "Bring a packed lunch").map { s -> lines.single { it.text.toString() == s } }
            assertEquals("at $density", 2f * (top(place) - top(date)), (top(about) - top(place)).toFloat(), 1f)
            dialog.close()
            settle()
        }
    }

    /** Home Assistant's icon gives up its room here by accident (docs/vitro-differences.md). */
    @Test fun aDateOnTwoLinesLeavesTheIconItsRoom() {
        val dialog = open("""{"summary":"Night train","start":"2026-11-12T21:30:00","end":"2026-11-14T07:15:00","location":"North entrance of the old station building, platform four, at the very end"}""")
        fun left(v: View) = IntArray(2).also(v::getLocationInWindow)[0]
        val panel = dialog.shown!!.panel
        val lines = all(panel).filterIsInstance<TextView>()
        val place = lines.single { it.text.startsWith("North entrance") }
        assertTrue(place.lineCount > 1)
        assertEquals("24 px, the icon's 40 and 8 more", 72f * 1.5f, (left(place) - left(panel)).toFloat(), 1f)
        assertEquals("in line with the calendar's name", left(lines.single { it.text.toString() == "Family" }), left(place))
        assertEquals(24f * 1.5f, all(panel).filterIsInstance<MdiIconView>()[1].width.toFloat(), 1f)
    }
}
