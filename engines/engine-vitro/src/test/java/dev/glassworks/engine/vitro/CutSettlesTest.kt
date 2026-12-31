/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * A name that's cut keeps its cut while its parents ask again for the sizes they had. Thrown away and made again, the same cut asked for
 * a layout each time, and a page whose cards measure their rows as they're laid out (CssColumn) never stopped laying out (#4784).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CutSettlesTest {
    private val activity: Activity by lazy {
        Robolectric.buildActivity(Activity::class.java).setup().get().apply { applicationInfo.flags = applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL }
    }

    /** Counts the page's layouts, and ends one that doesn't. */
    private class Root(activity: Activity) : FrameLayout(activity) {
        var layouts = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            check(++layouts <= 60) { "the page never stops laying out" }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** Tiles, and the other cards whose rows stand in a column of exact CSS sizes. */
    private fun cards(): List<JSONObject> {
        val long = "upstairs guest room reading lamp"
        fun card(type: String, entity: String, more: String = "{}") = JSONObject(more).put("type", type).put("entity", entity)
        val brightness = """{"features":[{"type":"light-brightness"}]"""
        val mushroom = listOf(
            "light" to "light.a", "climate" to "climate.a", "cover" to "cover.a", "fan" to "fan.a", "humidifier" to "humidifier.a", "lock" to "lock.a", "number" to "number.a",
            "person" to "person.a", "select" to "select.a", "vacuum" to "vacuum.a", "media-player" to "media_player.a", "entity" to "light.a",
        )
        return listOf(
            card("tile", "light.a"), card("tile", "light.b"), card("tile", "light.a", "$brightness}"), card("tile", "light.a", """{"vertical":true}"""), card("tile", "light.a", """{"hide_state":true}"""),
            card("tile", "light.b", """$brightness,"features_position":"inline"}"""),
        ) + mushroom.flatMap { (kind, id) ->
            listOf("{}", """{"layout":"horizontal"}""", """{"layout":"vertical"}""").map { more ->
                card("custom:mushroom-$kind-card", id, more).apply {
                    when (kind) {
                        "climate" -> put("show_temperature_control", true).put("hvac_modes", JSONArray("[\"heat\",\"off\"]"))
                        "cover" -> put("show_buttons_control", true)
                        "fan" -> put("show_percentage_control", true)
                        "vacuum" -> put("commands", JSONArray("[\"start_pause\",\"return_home\"]"))
                    }
                }
            }
        } + listOf(
            JSONObject().put("type", "custom:mushroom-template-card").put("primary", "Hall $long").put("secondary", "On since noon in the $long").put("icon", "mdi:lamp"),
            JSONObject().put("type", "custom:mushroom-title-card").put("title", "Hall $long").put("subtitle", "All of the $long"),
            JSONObject("""{"type":"area","area":"den","features":[{"type":"area-controls","controls":["light","fan"]}],"features_position":"inline"}"""),
            card("alarm-panel", "alarm_control_panel.a").put("name", "Alarm of the $long"),
        )
    }

    private fun store() = EntityStore().apply {
        val long = "upstairs guest room reading lamp"
        fun put(id: String, state: String, attributes: String = "{}") {
            val o = JSONObject(attributes)
            putLocal(EntityState(id, state, mapOf("friendly_name" to "Bedroom $long") + o.keys().asSequence().associateWith { o.get(it) }))
        }
        put("light.a", "on", """{"brightness":120,"supported_color_modes":["brightness"]}""")
        put("light.b", "on", """{"friendly_name":"\u05de\u05d8\u05d1\u05d7 lamp \u05d2\u05d3\u05d5\u05dc \u05de\u05d0\u05d5\u05d3 lamp"}""")
        put("climate.a", "heat", """{"temperature":21.5,"current_temperature":20.3,"hvac_modes":["heat","off"],"supported_features":1,"min_temp":7,"max_temp":35}""")
        put("cover.a", "open", """{"current_position":40,"supported_features":15}""")
        put("fan.a", "on", """{"percentage":33,"supported_features":1}""")
        put("humidifier.a", "on", """{"humidity":45}""")
        put("lock.a", "locked")
        put("number.a", "40", """{"min":0,"max":100,"step":1}""")
        put("person.a", "home")
        put("select.a", "Heat pump and floor", """{"options":["Heat pump and floor","Off"]}""")
        put("vacuum.a", "cleaning", """{"supported_features":16383}""")
        put("media_player.a", "playing", """{"volume_level":0.3,"supported_features":152461}""")
        put("alarm_control_panel.a", "disarmed", """{"supported_features":3,"code_format":"number"}""")
    }

    private fun settles(rtl: Boolean) {
        val dp = activity.resources.displayMetrics.density
        val cards = cards()
        val sections = JSONArray()
        // At three widths, each cut elsewhere.
        for (columns in listOf(6, 5, 4)) for (some in cards.chunked(12)) {
            sections.put(JSONObject().put("type", "grid").put("cards", JSONArray().apply {
                put(JSONObject().put("type", "heading").put("heading", "Room"))
                for (c in some) put(JSONObject(c.toString()).put("grid_options", JSONObject().put("columns", columns)))
            }))
        }
        val view = JSONObject().put("title", "Home").put("type", "sections").put("max_columns", 4).put("sections", sections)
        val store = store()
        val owner = VitroView(activity, store, 0xFF111111.toInt()).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            useTestSession(testSession(store = store, haConfig = { JSONObject().put("version", "2027.1.0") }, pageStorage = { JSONObject().put("dockedSidebar", "\"docked\"") }))
            applyKiosk(JSONObject().put("hideHeader", true).put("hideSidebar", false))
        }
        val root = Root(activity).apply { addView(owner) }
        activity.setContentView(root, ViewGroup.LayoutParams((1280 * dp).toInt(), (800 * dp).toInt()))
        fun idle() = ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS)
        fun looks(): Pair<List<Any?>, Bitmap> {
            val page = all(owner).filterIsInstance<SectionsViewLayout>().single()
            val shot = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            page.draw(Canvas(shot))
            return all(page).map { v -> listOf(v.javaClass.simpleName, v.left, v.top, v.right, v.bottom, (v as? TextView)?.layout?.text?.toString()) } to shot
        }
        idle()
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        repeat(3) { root.layouts = 0; idle() }
        val names = all(owner).filterIsInstance<GeckoCutText>().filter { it.isShown && it.text.length > 20 }
        assertTrue("enough names: ${names.size}", names.size > 100)
        assertEquals(if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR, names.first().layoutDirection)
        val seen = HashMap<String, Pair<List<Any?>, Bitmap>>()
        for (way in listOf("closed", "opened", "closed", "opened")) {
            root.layouts = 0
            owner.sidebar.toggle()
            idle()
            assertTrue("$way, rtl $rtl: ${root.layouts} layouts", root.layouts in 1..MOST_LAYOUTS)
            assertTrue("$way: names are cut", names.any { "…" in it.layout.text })
            val (said, shot) = looks()
            root.layouts = 0
            repeat(2) { idle() }
            assertTrue("$way, rtl $rtl: ${root.layouts} more layouts with nothing to lay out", root.layouts <= MOST_LAYOUTS)
            for ((then, picture) in listOfNotNull(looks(), seen.put(way, said to shot))) {
                assertEquals("$way, rtl $rtl", said, then)
                assertTrue("$way, rtl $rtl: the same picture", shot.sameAs(picture))
            }
        }
    }

    @Test fun atOne() = settles(rtl = false)
    @Test fun atOneRightToLeft() = settles(rtl = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-tvdpi") fun atOneAndAThird() = settles(rtl = false)
    @Test @Config(qualifiers = "w1280dp-h800dp-tvdpi") fun atOneAndAThirdRightToLeft() = settles(rtl = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-hdpi") fun atOneAndAHalf() = settles(rtl = false)
    @Test @Config(qualifiers = "w1280dp-h800dp-hdpi") fun atOneAndAHalfRightToLeft() = settles(rtl = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-xhdpi") fun atTwo() = settles(rtl = false)
    @Test @Config(qualifiers = "w1280dp-h800dp-xhdpi") fun atTwoRightToLeft() = settles(rtl = true)
    @Test @Config(qualifiers = "w1280dp-h800dp-420dpi") fun atTwoAndFiveEighths() = settles(rtl = false)
    @Test @Config(qualifiers = "w1280dp-h800dp-420dpi") fun atTwoAndFiveEighthsRightToLeft() = settles(rtl = true)

    /** Remembers nothing between two measures. */
    private class Forgetful(activity: Activity) : GeckoCutText(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            forget()
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun GeckoCutText.named(name: String, rtl: Boolean) = apply {
        if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        pageParagraph = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f)
        text = name
    }

    private val names = listOf("Upstairs guest room", "Pause all pumps", "\u05de\u05d8\u05d1\u05d7 lamp \u05d2\u05d3\u05d5\u05dc \u05de\u05d0\u05d5\u05d3", "\u05de\u05d8\u05d1\u05d7 \u05d2\u05d3\u05d5\u05dc \u05de\u05d0\u05d5\u05d3 \u05dc\u05de\u05e2\u05dc\u05d4", "Kitchen")

    /** Asked for the sizes it had, a name that's cut asks for no layout itself. */
    @Test
    fun aCutThatStaysAsksForNoLayout() {
        for (rtl in listOf(false, true)) for (name in names.dropLast(1)) {
            val row = FrameLayout(activity)
            val text = GeckoCutText(activity).named(name, rtl).apply { cutAlways() }
            row.addView(text)
            fun round(h: Int) = listOf(0, spec('=', 200), spec('=', 60)).forEach { text.measure(it, spec('<', h)) }
            // Whatever widths it was cut at before.
            for (w in 20..58) text.measure(spec('=', w), 0)
            round(40)
            text.layout(0, 0, 60, text.measuredHeight)
            row.layout(0, 0, 60, 40)
            assertTrue("$name is cut", "…" in text.layout.text)
            for (h in listOf(41, 39, 40)) round(h)
            assertFalse("$name, rtl $rtl", text.isLayoutRequested)
            assertFalse("$name, rtl $rtl: its row", row.isLayoutRequested)
        }
    }

    /** Has it show Gecko's cut and not Android's, whatever its letters: a "P…" that would kern. */
    private fun GeckoCutText.cutAlways() { exactEllipsis = true }

    private fun spec(kind: Char, size: Int) = MeasureSpec.makeMeasureSpec(size, when (kind) { '=' -> MeasureSpec.EXACTLY; '<' -> MeasureSpec.AT_MOST; else -> MeasureSpec.UNSPECIFIED })

    /**
     * A row can measure its names once more after it's laid out ([dev.glassworks.engine.vitro.cards.endAt]), at a narrower box on the way
     * and at a height they weren't asked for yet: they show what they're laid out at, not the box on the way.
     */
    @Test
    fun aMeasureAfterTheLayoutLeavesWhatItShows() {
        val wrong = sortedSetOf<String>()
        for (rtl in listOf(false, true)) for (name in names + "\u05d7\u05d9\u05de\u05d5\u05dd \u2e31 19.5 \u00b0C") for (always in listOf(false, true)) for (narrow in listOf(20, 36)) for (box in listOf(60, 90, 152)) for (h in listOf(30, 31, 12)) {
            fun run(t: GeckoCutText): List<Any?> {
                t.named(name, rtl)
                if (always) t.cutAlways()
                t.gravity = Gravity.CENTER_VERTICAL
                val said = ArrayList<Any?>()
                fun round(high: Int) = listOf(0 to 0, spec('=', narrow) to spec('<', high), spec('=', box) to spec('<', high)).forEach { (w, high) ->
                    t.measure(w, high)
                    said.add(listOf(t.measuredWidth, t.measuredHeight, t.baseline))
                }
                repeat(2) { round(30) }
                t.layout(0, 0, t.measuredWidth, t.measuredHeight)
                said += drawn(t)
                repeat(2) { round(h); said += drawn(t) }
                return said
            }
            val a = run(GeckoCutText(activity)); val b = run(Forgetful(activity))
            if (a != b) wrong += "$name, rtl $rtl, $always, $narrow then $box, $h high: $a, wanted $b"
        }
        assertTrue("${wrong.size} differ:\n" + wrong.take(8).joinToString("\n"), wrong.isEmpty())
    }

    /** Its picture, as a number. */
    private fun drawn(t: View): Int {
        val shot = Bitmap.createBitmap(t.width.coerceAtLeast(1), t.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { t.draw(Canvas(it)) }
        return ByteBuffer.allocate(shot.byteCount).also(shot::copyPixelsToBuffer).array().contentHashCode()
    }

    /** Asked for any widths in any order, and changed at any step, it says and shows what a text that remembers nothing does. */
    @Test
    fun itAnswersAsATextThatRemembersNothing() {
        val changes = listOf<Pair<String, (GeckoCutText) -> Unit>>(
            "nothing" to {}, "another text" to { it.text = "Hall with a long name" }, "a short text" to { it.text = "AV" },
            "another right-to-left text" to { it.text = "\u05e1\u05dc\u05d5\u05df \u05e7\u05d8\u05df \u05de\u05d0\u05d7\u05d5\u05e8 \u05dc\u05d1\u05d9\u05ea" },
            "another size" to { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f) }, "another typeface" to { it.typeface = Typeface.MONOSPACE },
            "another letter spacing" to { it.letterSpacing = 0.2f }, "a wider scale" to { it.textScaleX = 1.2f }, "capitals" to { it.isAllCaps = true },
            "another box" to { it.exactBox = 71.5f }, "a box placed by a layout" to { it.placeExactBox(61.5f) }, "a padding" to { it.setPadding(9, 0, 4, 0) },
            "a width it may have" to { it.maxWidth = 55 }, "a clip" to { it.clip = true }, "a cut let go" to { it.clearCut() },
        )
        val random = java.util.Random(4784)
        val wrong = sortedSetOf<String>()
        var cuts = 0
        for (rtl in listOf(false, true)) for (name in names) for (always in listOf(false, true)) for ((what, change) in changes) repeat(12) { n ->
            val own = GeckoCutText(activity).named(name, rtl).run { measure(0, 0); measuredWidth }
            val widths = listOf(0, 0, 0, 0, spec('=', 60), spec('=', 60), spec('=', 75), spec('<', 75), spec('=', 300), spec('<', 300), spec('=', own), spec('<', own - 1), spec('=', 0))
            val heights = listOf(0, 0, spec('=', 20), spec('=', 27), spec('<', 40), spec('<', 41), spec('<', 9))
            // -1: a layout.
            val steps = List(16) { if (random.nextInt(5) == 0) -1 to 0 else widths[random.nextInt(widths.size)] to heights[random.nextInt(heights.size)] }
            val at = random.nextInt(steps.size)
            fun run(t: GeckoCutText): List<Any?> {
                t.named(name, rtl)
                if (always) t.cutAlways()
                var changed = false
                val said = steps.mapIndexed { i, (w, h) ->
                    if (i == at) { change(t); changed = true }
                    // A change shows with the pass it asks for.
                    if (w < 0 && changed) return@mapIndexed null
                    if (w >= 0) { changed = false;  t.measure(w, h); return@mapIndexed listOf(t.measuredWidth, t.measuredHeight, t.baseline) }
                    t.layout(0, 0, t.measuredWidth, t.measuredHeight)
                    listOf(t.layout?.text?.toString(), t.layout?.getEllipsisStart(0), t.baseline, drawn(t)).also { if (always && "…" in it[0].toString()) cuts++ }
                }
                t.measure(0, 0); t.measure(spec('=', 60), 0)
                t.layout(0, 0, t.measuredWidth, t.measuredHeight)
                return said + drawn(t)
            }
            val a = run(GeckoCutText(activity)); val b = run(Forgetful(activity))
            if (a != b) wrong += "$what at $at, $name, rtl $rtl, $n: step ${a.zip(b).indexOfFirst { (x, y) -> x != y }} of ${steps.joinToString { (w, h) -> if (w < 0) "layout" else MeasureSpec.toString(w).drop(13) + "/" + MeasureSpec.toString(h).drop(13) }}: ${a.zip(b).first { (x, y) -> x != y }}"
        }
        assertTrue("names were cut: $cuts", cuts > 500)
        assertTrue("${wrong.size} differ:\n" + wrong.take(12).joinToString("\n"), wrong.isEmpty())
    }

    private companion object {
        const val MOST_LAYOUTS = 8
    }
}
