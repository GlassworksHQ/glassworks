/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookDetailView
import dev.glassworks.engine.vitro.cards.LogbookDetailWords
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIcons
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class DialogDensityTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get().also { MdiIcons.init(it) } }
    private val dp get() = activity.resources.displayMetrics.density

    @After fun clear() = HaDisplay.reset()

    private fun place(view: View) {
        val w = (1080 * dp).roundToInt()
        val h = (1800 * dp).roundToInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
    }

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** Check the actual accents and descenders against the label and the boxes that clip it. */
    private fun fits(tv: TextView, panel: View) {
        val ink = Rect()
        val value = tv.text.toString()
        tv.paint.getTextBounds(value, 0, value.length, ink)
        ink.offset(0, tv.drawnBaseline)
        var part: View = tv
        while (part !== panel) {
            if (part === tv || (part as ViewGroup).clipChildren) {
                assertTrue("$dp $value ink $ink outside ${part.javaClass.simpleName} ${part.height}",
                    ink.top >= 0 && ink.bottom <= part.height)
            }
            ink.offset(0, part.top)
            part = part.parent as View
        }
    }

    @Test @Config(qualifiers = "w1080dp-h1800dp-160dpi") fun one() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-213dpi") fun fourThirds() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-240dpi") fun oneAndAHalf() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-320dpi") fun two() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-384dpi") fun twoPointFour() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-420dpi") fun twoAndFiveEighths() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-480dpi") fun three() = checkDialogs()

    private fun checkDialogs() {
        for (scale in listOf(1f, 1.6f)) {
            activityDetails(scale)
            speakers(scale)
        }
    }

    private fun activityDetails(scale: Float) {
        val ctx = testContext(activity, theme = testTheme().copy(fontScale = scale))
        val entry = LogbookEntry("light.ceiling", null, null, "on", 1_794_499_680.5)
        val view = LogbookDetailView(ctx, entry, { HaLogbook.Users.NONE }, {}, {}, {}, { null })
        try {
            val names = listOf("Hall motion", "Lights", "Étage")
            view.show(LogbookDetailWords.Facts("Ceiling", "Lounge", entry.entityId, "Off", "On", null), true,
                names.map { LogbookDetailWords.Step(it, "Hall", "Detected", entry.whenSec, entry.entityId) }, false, false)
            place(view)
            val labels = texts(view.panel)
            // The 24 px dialog inset, the frame, then 12 px padding, a gap and the icon on each side.
            fun bounds(label: TextView) = Rect(0, 0, label.width, label.height).also { view.panel.offsetDescendantRectToMyCoords(label, it) }
            val frame = CardSurface.borderPx(1f, dp)
            for (label in labels.filter { it.text.toString() in names }) {
                assertEquals("Name at $dp", frame + (80f * dp).roundToInt(), bounds(label).left)
            }
            for (label in labels.filter { it.text.toString() == "Detected" }) {
                assertEquals("State at $dp", frame + (72f * dp).roundToInt(), view.panel.width - bounds(label).right)
            }
            // ha-row-item, the two value rows, the heading and the two frames. Only borders are whole device pixels.
            val twoLines = 41.6f * scale
            val date = HaFormat.formatDateTimeWithSeconds((entry.whenSec * 1000).toLong())
            val dateLines = labels.single { it.text.toString() == date }.lineCount
            val firstList = 24f + twoLines + maxOf(40f, 16f + 22.4f * scale) +
                16f + (22.4f * dateLines + 19.2f) * scale
            val start = 68f + firstList + 16f + 22.4f * scale + 4f + 8f
            val borders = 5 * CardSurface.borderPx(1f, dp)
            for ((index, name) in names.withIndex()) {
                val label = labels.single { it.text.toString() == name }
                val baseline = GeckoSnap.topIn(label, view.panel) + label.drawnBaseline
                val line = GeckoSnap.lineAu(label.paint, dp)
                val above = GeckoSnap.baselineInLine(label.paint, line, dp).toFloat() / GeckoSnap.perPx(dp)
                val expected = ((start + index * (16f + twoLines)) * dp + above).roundToInt() + borders
                assertEquals("Activity $dp × $scale $name", expected.toDouble(), baseline.toDouble(), 1.0)
                fits(label, view.panel)
            }
        } finally {
            view.stop()
        }
    }

    private fun speakers(scale: Float) {
        val store = EntityStore()
        val ids = listOf("kitchen", "bath", "shed", "den").map { "media_player.$it" }
        val registry = JSONArray()
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"k","name":"Kitchen"},{"area_id":"b","name":"Bathroom"}]"""))
        HaDisplay.applyDevices(JSONArray("""[{"id":"player","name":"Étage"}]"""))
        for ((i, id) in ids.withIndex()) {
            registry.put(JSONObject().put("ei", id).put("pl", "sonos").put("en", "Étage $i").apply {
                if (i == 0) put("ai", "k")
                if (i in 1..2) put("ai", "b").put("di", "player").put("np", "device")
            })
            store.putLocal(EntityState(id, "idle", mapOf("supported_features" to MediaControlCardView.GROUPING)))
        }
        HaDisplay.applyRegistry(JSONObject().put("entities", registry))
        val ctx = testContext(activity, store, theme = testTheme().copy(fontScale = scale))
        val view = GroupSpeakersDialog.Speakers(ctx, ids.first(), {})
        try {
            place(view)
            val rows = view.rows.values.toList()
            assertEquals(4, rows.size)
            for ((index, row) in rows.withIndex()) {
                assertEquals(index < 3, row.place.visibility == View.VISIBLE)
                val switch = row.switch
                val y = GeckoSnap.topIn(switch, view.panel)
                val textTop = GeckoSnap.topIn(row.name, view.panel)
                val last = if (index < 3) row.place else row.name
                val textBottom = GeckoSnap.topIn(last, view.panel) + last.height
                assertEquals("Speaker $index at $dp × $scale", (textTop + textBottom) / 2.0, y + switch.height / 2.0, 1.0)
                fits(row.name, view.panel)
                if (index < 3) fits(row.place, view.panel)
            }
            if (dp == 2.4f && scale == 1f) {
                // API 29 GeckoView dialog-speakers-dark. Top and bottom of each switch track from the dialog top.
                assertEquals(listOf(238, 366, 495, 607), rows.map { GeckoSnap.topIn(it.switch, view.panel) })
                assertEquals(listOf(296, 424, 552, 665), rows.map { GeckoSnap.topIn(it.switch, view.panel) + it.switch.height })
            }
        } finally {
            view.release()
        }
    }
}
