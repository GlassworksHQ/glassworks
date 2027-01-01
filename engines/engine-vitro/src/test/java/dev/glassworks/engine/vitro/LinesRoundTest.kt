/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.TextUtils
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CutNameText
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileLabelColumn
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A tile's lines are measured in one round a pass, and come out as after the two rounds its row asks for (#4784). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinesRoundTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val texts = listOf("Kitchen", "Upstairs Guest Room Lamp", "P. Jones, Fr\u00fchst\u00fcck AV", "\u05de\u05d8\u05d1\u05d7 lamp \u05d2\u05d3\u05d5\u05dc", "21.5 \u00b0C", "WWW", "Pause all pumps", "")

    private class EagerColumn(activity: Activity) : TileLabelColumn(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = measureLines(widthMeasureSpec, heightMeasureSpec)
    }

    /** A tile's two lines; [eager] ones measure as often as they're asked to. */
    private class Lines(activity: Activity, title: String, state: String, rtl: Boolean, eager: Boolean = false) {
        val dp = activity.resources.displayMetrics.density
        val lines = listOf(title to 14f, state to 12f).map { (t, size) ->
            CutNameText(activity).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * dp)
                text = t
            }
        }
        val column = (if (eager) EagerColumn(activity) else TileLabelColumn(activity)).apply {
            orientation = LinearLayout.VERTICAL
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            for (line in lines) addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (20 * dp).toInt()))
        }
        private val high = MeasureSpec.makeMeasureSpec((56 * dp).toInt(), MeasureSpec.AT_MOST)

        /** What a row measures its lines at: to share out the room, then at what they get. */
        fun loose() = column.measure(MeasureSpec.makeMeasureSpec((300 * dp).toInt(), MeasureSpec.UNSPECIFIED), high)
        fun fit(w: Int) = column.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), high)
        fun ask() = (lines + column).forEach { it.forceLayout() }
        fun measures() = lines.map { it.measures }

        fun looks(): Pair<List<Any?>, Bitmap> {
            column.layout(0, 0, column.measuredWidth, column.measuredHeight)
            val said = lines.filter { it.parent != null && it.visibility != View.GONE }.map { listOf(it.width, it.height, it.layout?.width, it.layout?.text?.toString(), it.layout?.getEllipsisStart(0), it.ellipsize) }
            val shot = Bitmap.createBitmap(column.width.coerceAtLeast(1), column.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            column.draw(Canvas(shot))
            return said to shot
        }
    }

    private fun sameAsBothRounds() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        for (rtl in listOf(false, true)) for (title in texts) {
            val state = texts[(texts.indexOf(title) + 1) % texts.size]
            val one = Lines(activity, title, state, rtl)
            val both = Lines(activity, title, state, rtl, eager = true)
            // Widths up and down, also a text's own to the px: each starts from what the one before it left.
            val own = one.run { loose(); lines.map { it.measuredWidth } }
            for (w in (listOf(160, 41, 90, 12, 120, 75, 60, 76, 0, 200).map { (it * one.dp).toInt() } + own.flatMap { listOf(it - 1, it, it + 1) }).filter { it >= 0 }) {
                one.ask()
                val from = one.measures()
                one.loose(); one.fit(w)
                val round = one.measures()
                one.loose(); one.fit(w)
                assertTrue("the first round ran", round.zip(from).all { (now, before) -> now > before })
                assertEquals("the second one didn't", round, one.measures())
                both.ask()
                both.loose(); both.fit(w)
                both.loose(); both.fit(w)
                val (said, shot) = one.looks()
                val (wanted, picture) = both.looks()
                assertEquals(if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, one.lines[0].layoutDirection)
                assertEquals("$title at $w px, rtl $rtl", wanted, said)
                assertTrue("$title at $w px, rtl $rtl: the same picture", shot.sameAs(picture))
            }
        }
    }

    @Test fun atOne() = sameAsBothRounds()
    @Test @Config(qualifiers = "w1280dp-h800dp-tvdpi") fun atOneAndAThird() = sameAsBothRounds()
    @Test @Config(qualifiers = "w1280dp-h800dp-hdpi") fun atOneAndAHalf() = sameAsBothRounds()
    @Test @Config(qualifiers = "w1280dp-h800dp-xhdpi") fun atTwo() = sameAsBothRounds()
    @Test @Config(qualifiers = "w1280dp-h800dp-420dpi") fun atTwoAndFiveEighths() = sameAsBothRounds()

    /**
     * Whatever changes, and at any step, the lines end as in a column that leaves nothing out. A: all is asked to measure, as by a
     * toggle, L and F: a row's two measures, Y: the layout. A change after a pass's last measure shows with the pass it asks for.
     */
    @Test
    fun aChangeAtAnyStepShows() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val hebrew = "\u05de\u05d8\u05d1\u05d7 \u05d2\u05d3\u05d5\u05dc \u05de\u05d0\u05d5\u05d3 \u05dc\u05de\u05e2\u05dc\u05d4"
        val changes = mapOf<String, (Lines) -> Unit>(
            "another text" to { it.lines[0].text = "Hall with a long name" },
            "another right-to-left text" to { it.lines[0].text = "\u05e1\u05dc\u05d5\u05df \u05e7\u05d8\u05df \u05de\u05d0\u05d7\u05d5\u05e8 \u05dc\u05d1\u05d9\u05ea" },
            "a short text" to { it.lines[0].text = "AV" },
            "a longer second line" to { it.lines[1].text = "Unavailable since noon" },
            "another size" to { it.lines[0].setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 17f) },
            "another typeface" to { it.lines[0].typeface = android.graphics.Typeface.MONOSPACE },
            "another letter spacing" to { it.lines[0].letterSpacing = 0.2f },
            "capitals" to { it.lines[0].isAllCaps = true },
            "another box" to { it.lines[0].exactBox = 71.5f },
            "a box placed by a layout" to { it.lines[0].placeExactBox(61.5f) },
            "a hidden line" to { it.lines[1].visibility = View.GONE },
            "a hidden line that shows again" to { it.lines[1].visibility = View.GONE; it.lines[1].visibility = View.VISIBLE },
            "a line less" to { it.column.removeView(it.lines[1]) },
            "a column with a padding" to { it.column.setPadding(9, 0, 4, 0) },
        )
        val wrong = sortedSetOf<String>()
        for (rtl in listOf(false, true)) for (title in listOf("Upstairs Guest Room", "Pause all pumps", hebrew)) for ((what, change) in changes)
            for (steps in listOf("ALFLFLFY", "ALFLFYALFLFY", "ALFLFYLFLFY", "ALFLYALFLFY")) for (at in 1 until steps.length) {
                fun run(eager: Boolean) = Lines(activity, title, "Off", rtl, eager).run {
                    steps.mapIndexed { i, step ->
                        if (i == at) change(this)
                        when (step) { 'A' -> return@mapIndexed ask().let { null to null }; 'L' -> loose(); 'F' -> fit(80); else -> return@mapIndexed if (i == at) looks().let { null to null } else looks() }
                        listOf(column.measuredWidth, column.measuredHeight) to null
                    }
                }
                val same = run(eager = false).zip(run(eager = true)).all { (a, b) -> a.first == b.first && (a.second == null || a.second!!.sameAs(b.second)) }
                if (!same) wrong += "$what at $at of $steps, $title, rtl $rtl"
            }
        assertTrue("${wrong.size} differ:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** A row whose lines ask for just the room there is isn't measured at it: what's left out is made up for as it's laid out. */
    @Test
    fun aLayoutRightAfterTheLooseMeasureHasIt() {
        val (one, eager) = listOf(false, true).map { Lines(activity, "Upstairs Guest Room", "Off", rtl = false, eager = it) }
        for (lines in listOf(one, eager)) lines.run { ask(); loose(); fit(50); loose() }
        val (said, shot) = one.looks()
        val (wanted, picture) = eager.looks()
        assertEquals(wanted, said)
        assertTrue(shot.sameAs(picture))
    }

    /** The left-out measure runs at another width, and counts from then on. */
    @Test
    fun anotherWidthIsMeasured() {
        for (w in listOf(50, 260)) {
            val (one, eager) = listOf(false, true).map { Lines(activity, "Upstairs Guest Room", "Off", rtl = false, eager = it) }
            for (lines in listOf(one, eager)) lines.run { ask(); loose(); fit(80); loose(); fit(w); loose(); fit(w) }
            val (said, shot) = one.looks()
            val (wanted, picture) = eager.looks()
            assertEquals("$w px", wanted, said)
            assertTrue("$w px: the same picture", shot.sameAs(picture))
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** Headings make the sections' tops fractions of a px, which measures the grids a second time for them. */
    @Test
    fun aToggleMeasuresEachTileOnceAndItsLinesInOneRound() {
        val store = EntityStore()
        val sections = JSONArray()
        repeat(12) { s ->
            val cards = JSONArray().put(JSONObject().put("type", "heading").put("heading", "Room $s"))
            repeat(6) { j ->
                store.putLocal(EntityState("light.r_${s}_$j", "on", mapOf("friendly_name" to "Lamp number $j")))
                cards.put(JSONObject().put("type", "tile").put("entity", "light.r_${s}_$j").put("grid_options", JSONObject().put("columns", 6)))
            }
            sections.put(JSONObject().put("type", "grid").put("cards", cards))
        }
        val view = JSONObject().put("title", "Home").put("type", "sections").put("max_columns", 4).put("sections", sections)
        val owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
            useTestSession(testSession(store = store, pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") }))
            applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", false))
        }
        activity.setContentView(owner, ViewGroup.LayoutParams(1280, 800))
        fun pass() {
            owner.measure(MeasureSpec.makeMeasureSpec(1280, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY))
            owner.layout(0, 0, 1280, 800)
        }
        fun settle() = repeat(3) { pass(); ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS) }
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        settle()
        val tiles = all(owner).filterIsInstance<TileCardView>()
        assertEquals(72, tiles.size)
        val lines = tiles.map { tile -> all(tile).filterIsInstance<CutNameText>().also { assertEquals(2, it.size) } }
        for (way in listOf("closing", "opening")) {
            val before = tiles.map { it.measures }
            val linesBefore = lines.map { l -> l.map { it.measures } }
            owner.sidebar.toggle()
            settle()
            assertEquals("$way: most measures of a tile", 1, tiles.zip(before).maxOf { (tile, n) -> tile.measures - n })
            // With no width, then at its own, as that is all it asked for, and at the row's.
            assertEquals("$way: most measures of a line", 3, lines.zip(linesBefore).maxOf { (l, n) -> l.zip(n).maxOf { (line, m) -> line.measures - m } })
        }
    }
}
