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
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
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
import dev.glassworks.engine.vitro.data.HaLocale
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
        repeat(2) {
            view.requestLayout()
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, w, h)
        }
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

    @Test @Config(qualifiers = "w1080dp-h1800dp-280dpi") fun oneAndThreeQuarters() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-360dpi") fun twoAndAQuarter() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-520dpi") fun threeAndAQuarter() = checkDialogs()
    @Test @Config(qualifiers = "w1080dp-h1800dp-560dpi") fun threeAndAHalf() = checkDialogs()

    private fun checkDialogs() {
        for (scale in listOf(1f, 1.6f, 2f)) {
            activityDetails(scale)
            speakers(scale)
        }
        // A 62.4 px title line grows the header beyond its 48 px content minimum.
        activityDetails(1f, titlePx = 52)
    }

    private fun activityDetails(scale: Float, titlePx: Int? = null) {
        val base = testTheme().copy(fontScale = scale)
        val theme = if (titlePx == null) base else base.copy(vars = base.vars + ("ha-font-size-xl" to "${titlePx}px"))
        val ctx = testContext(activity, theme = theme)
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
            val header = if (titlePx == null) 68f else 20f + titlePx * 1.2f
            val start = header + firstList + 16f + 22.4f * scale + 4f + 8f
            val borders = 5 * frame
            val panelHeight = (start - 8f + 3 * (16f + twoLines) + 24f) * dp + 6 * frame
            val panelTop = (view.height - panelHeight) / 2
            assertEquals("Activity panel top $dp × $scale", Math.round(panelTop), view.panel.top)
            assertEquals("Activity panel height $dp × $scale", Math.round(panelTop + panelHeight) - Math.round(panelTop), view.panel.height)
            val rowHeight = (16f + twoLines) * dp
            for ((index, name) in names.withIndex()) {
                val label = labels.single { it.text.toString() == name }
                val baseline = GeckoSnap.topIn(label, view) + label.drawnBaseline
                val line = GeckoSnap.lineAu(label.paint, dp)
                val top = panelTop + start * dp + index * rowHeight + borders
                val expected = GeckoSnap.snap(GeckoSnap.au(top, dp) + GeckoSnap.baselineInLine(label.paint, line, dp), dp)
                assertEquals("Activity $dp × $scale $name", expected.toDouble(), baseline.toDouble(), 0.5)
                val row = label.parent.parent as ViewGroup
                val icon = row.getChildAt(0)
                val rowTop = top - 8f * dp
                assertEquals("row $dp × $scale $name", rowTop.toDouble(), GeckoSnap.topIn(row, view).toDouble(), 0.5)
                assertEquals("node $dp × $scale $name", (rowTop + rowHeight / 2 - 16f * dp).toDouble(),
                    GeckoSnap.topIn(icon, view).toDouble(), 0.5)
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
            assertEquals("Steady-state speakers measure must not force a second pass at $dp × $scale", 0, view.forcedPanelRemeasures)
            assertEquals("Speakers layout must not trigger exactHeight re-measure at $dp × $scale", 0, view.list.exactHeightRemeasures)
            val rows = view.rows.values.toList()
            assertEquals(4, rows.size)
            // The speaker list starts 92 CSS pixels below the top, plus one header divider.
            // Compute each row's CSS height independently from font metrics (never from fractionalHeight()).
            val divider = CardSurface.borderPx(1f, dp)
            fun expectedLine(tv: TextView, hasArrow: Boolean): Float {
                val fm = tv.paint.fontMetrics
                val (own, ownAbove) = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, tv.textSize)
                if (!hasArrow) return own
                val up = kotlin.math.ceil(1069f * tv.textSize / 1000f - 1f / 64f)
                val down = kotlin.math.ceil(293f * tv.textSize / 1000f - 1f / 64f)
                return maxOf(ownAbove, up) + maxOf(own - ownAbove, down)
            }
            val heights = rows.mapIndexed { index, row ->
                val nameH = expectedLine(row.name, hasArrow = false) * row.name.lineCount
                val placeH = if (index < 3) expectedLine(row.place, hasArrow = index in 1..2) else 0f
                maxOf(nameH + placeH, 24f * dp) + 16f * dp
            }
            val exactPanel = 168f * dp + divider + heights.sum()
            val panelTop = (view.height - exactPanel) / 2f
            assertEquals("Speaker panel top $dp × $scale", Math.round(panelTop), view.panel.top)
            assertEquals("Speaker panel height $dp × $scale", Math.round(panelTop + exactPanel) - Math.round(panelTop), view.panel.height)
            var y = panelTop + 84f * dp + divider
            for ((index, row) in rows.withIndex()) {
                assertEquals(index < 3, row.place.visibility == View.VISIBLE)
                val switch = row.switch
                val center = y + heights[index] / 2
                val actual = GeckoSnap.topIn(switch, view)
                val tag = "Speaker $index at $dp × $scale"
                assertEquals("$tag top", (center - 12f * dp).toDouble(), actual.toDouble(), 0.5)
                assertEquals("$tag bottom", (center + 12f * dp).toDouble(), (actual + switch.height).toDouble(), 0.5)
                val box = row.name.parent as View
                if (index < 3) assertTrue("$tag place bottom ${row.place.bottom} in ${box.height}", row.place.bottom <= box.height)
                y += heights[index]
                fits(row.name, view.panel)
                if (index < 3) fits(row.place, view.panel)
            }
            if (dp == 1.5f && scale == 1f) {
                // GeckoView 1.5x dialog-speakers-dark: 4 rows, exact panel height 557 px.
                assertEquals(557, view.panel.height)
            }
            if (dp == 2.4f && scale == 1f) {
                // API 29 GeckoView 2.4x dialog-speakers-dark: exact panel height 886 px and switch tracks from dialog top.
                assertEquals(886, view.panel.height)
                assertEquals(listOf(238, 366, 495, 607), rows.map { GeckoSnap.topIn(it.switch, view.panel) })
                assertEquals(listOf(296, 424, 552, 665), rows.map { GeckoSnap.topIn(it.switch, view.panel) + it.switch.height })
            }
        } finally {
            view.release()
        }
    }

    @Test @Config(qualifiers = "w1080dp-h1800dp-384dpi")
    fun wrappedNamesAndAMarkedPlaceFitAfterAddingASpeakerInRtl() {
        val before = HaLocale.current
        val store = EntityStore()
        val id = "media_player.hall"
        val other = "media_player.desk"
        val features = mapOf("supported_features" to MediaControlCardView.GROUPING)
        val name = "Living room speaker by the bookcase next to the large window in the dining room"
        fun register(ids: List<String>) {
            val registry = JSONArray()
            for (key in ids) {
                registry.put(JSONObject().put("ei", key).put("pl", "sonos").put("en", name).put("ai", "hall"))
                store.putLocal(EntityState(key, "idle", features))
            }
            HaDisplay.applyRegistry(JSONObject().put("entities", registry))
            store.renotifyAll()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
        HaLocale.set(before.copy(language = "he"), notify = false)
        try {
            HaDisplay.applyAreas(JSONArray("""[{"area_id":"hall","name":"ห้องนั่งเล่น"}]"""))
            register(listOf(id))
            val view = GroupSpeakersDialog.Speakers(testContext(activity, store, theme = testTheme().copy(fontScale = 2f)), id, {})
            try {
                place(view)
                assertEquals(1, view.rows.size)
                register(listOf(id, other))
                place(view)
                assertEquals(2, view.rows.size)
                for (row in view.rows.values) {
                    assertTrue(row.name.lineCount > 1)
                    assertTrue(row.switch.left < (row.name.parent as View).left)
                    assertEquals("ห้องนั่งเล่น", row.place.text.toString())
                    fits(row.place, view.panel)
                    assertTrue(row.place.bottom <= (row.place.parent as View).height)
                }
            } finally {
                view.release()
            }
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-240dpi")
    fun narrowActivitySheetMatchesGeckoPanelHeightAndTop() {
        val ctx = testContext(activity, theme = testTheme())
        val entry = LogbookEntry("light.ceiling", null, null, "on", 1_794_499_680.5)
        val view = LogbookDetailView(ctx, entry, { HaLogbook.Users.NONE }, {}, {}, {}, { null })
        try {
            val names = listOf("Hall motion", "Lights on when someone comes", "Ceiling")
            view.show(LogbookDetailWords.Facts("Ceiling", "Lounge", entry.entityId, "Off", "On", null), true,
                names.map { LogbookDetailWords.Step(it, "Hall", "Detected", entry.whenSec, entry.entityId) }, false, false)
            val w = (720 * dp).roundToInt()
            val h = (1280 * dp).roundToInt()
            repeat(2) {
                view.requestLayout()
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
            }
            // GeckoView 1.5x narrow/dialog-logbook-chain-light: exact height 711.60 px pinned at 1920 -> top 1208, height 712.
            assertEquals(1208, view.panel.top)
            assertEquals(712, view.panel.height)
        } finally {
            view.stop()
        }
    }

    @Test @Config(qualifiers = "w1080dp-h1800dp-213dpi")
    fun speakerPanelSnapsBothEdgesAt213Dpi() {
        val store = EntityStore()
        val id = "media_player.den"
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(
            JSONObject().put("ei", id).put("pl", "sonos").put("en", "Den"),
        )))
        store.putLocal(EntityState(id, "idle", mapOf("supported_features" to MediaControlCardView.GROUPING)))
        val view = GroupSpeakersDialog.Speakers(testContext(activity, store, theme = testTheme()), id, {})
        try {
            val w = (1080 * dp).roundToInt()
            val h = 2396
            repeat(2) {
                view.requestLayout()
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
            }
            // 213 dpi (1.33125x): exact height 208 * 1.33125 + 1 = 277.90 px in 2396 -> top 1059, bottom 1337, height 278.
            assertEquals(1059, view.panel.top)
            assertEquals(278, view.panel.height)
        } finally {
            view.release()
        }
    }

    @Test @Config(qualifiers = "w1080dp-h1800dp-240dpi")
    fun speakerNameWithFallbackGlyphMatchesHaLineHeight() {
        val store = EntityStore()
        val id = "media_player.bath"
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"k","name":"Kitchen"}]"""))
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(
            JSONObject().put("ei", id).put("pl", "sonos").put("en", "Bathroom ▸ Move").put("ai", "k"),
        )))
        store.putLocal(EntityState(id, "idle", mapOf("supported_features" to MediaControlCardView.GROUPING)))
        val view = GroupSpeakersDialog.Speakers(testContext(activity, store, theme = testTheme()), id, {})
        try {
            place(view)
            val row = view.rows.getValue(id)
            assertEquals("Bathroom ▸ Move", row.name.text.toString())
            assertEquals("Kitchen", row.place.text.toString())
            // At 1.5x, ▸ comes from a taller fallback font (30 px in HA, vs 28 px for Inter alone).
            assertEquals(30, row.name.height)
            assertEquals(28, row.place.height)
            fits(row.name, view.panel)
            fits(row.place, view.panel)
        } finally {
            view.release()
        }
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-240dpi")
    fun narrowActivitySheetKeepsWrappedHeightAfterResizingWideAndBack() {
        val ctx = testContext(activity, theme = testTheme())
        val entry = LogbookEntry("light.ceiling", null, null, "on", 1_794_499_680.5)
        val view = LogbookDetailView(ctx, entry, { HaLogbook.Users.NONE }, {}, {}, {}, { null })
        try {
            val longSecondary = "Action used: light.turn_on from the hallway motion sensor near the front door after sunset"
            view.show(LogbookDetailWords.Facts("Ceiling", "Lounge", entry.entityId, "Off", "On", null), true,
                listOf(LogbookDetailWords.Step("Hall motion", longSecondary, "Detected", entry.whenSec, entry.entityId)), false, false)
            val narrowW = (360 * dp).roundToInt()
            val wideW = (720 * dp).roundToInt()
            val h = (1280 * dp).roundToInt()
            fun measureAndLayout(w: Int) {
                view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, w, h)
            }
            measureAndLayout(narrowW)
            val narrowHeight = view.panel.height
            val narrowTop = view.panel.top
            measureAndLayout(wideW)
            val wideHeight = view.panel.height
            assertTrue("long step should wrap at 360 dp ($narrowHeight) and flatten at 720 dp ($wideHeight)", narrowHeight > wideHeight)
            // Back to 360 dp without requestLayout(): must not reuse 720 dp's exactHeight from the measure cache.
            measureAndLayout(narrowW)
            assertEquals(narrowHeight, view.panel.height)
            assertEquals(narrowTop, view.panel.top)
        } finally {
            view.stop()
        }
    }
}
