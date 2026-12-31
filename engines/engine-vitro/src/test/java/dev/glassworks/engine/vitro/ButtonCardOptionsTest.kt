/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper.getMainLooper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.time.Duration
import kotlin.math.abs

/**
 * Options of button-card 7.1.1 the checker passes as drawn natively, against what `src/button-card.ts` and
 * `src/styles.ts` do with them. At mdpi a dp is a CSS px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardOptionsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun reasons(json: String) = LinkedHashSet<String>().also { ButtonCardCompat.check(JSONObject(json), it, LinkedHashSet()) }

    /** A card 200 px wide in a page 40 px larger on every side. The checker must pass it: it's drawn natively. */
    private fun button(options: String, native: Boolean = true, theme: Map<String, String> = emptyMap()): CustomButtonCardView {
        val json = """{"type": "custom:button-card", $options}"""
        if (native) assertEquals("drawn natively", emptySet<String>(), reasons(json))
        val v = CustomButtonCardView(testContext(activity, store, if (theme.isEmpty()) testTheme() else testTheme(catalog = ThemeCatalog(themes = mapOf("t" to ThemeCatalog.ThemeDefinition(base = theme))), name = "t")), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false; setPadding(40, 40, 40, 40) }
        page.addView(v, FrameLayout.LayoutParams(200, ViewGroup.LayoutParams.WRAP_CONTENT))
        activity.setContentView(page)
        idleMainLooper()
        page.measure(View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 280, 600)
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun text(root: View, t: String) = all(root).filterIsInstance<TextView>().single { it.visibility == View.VISIBLE && it.text.toString() == t }
    private fun box(root: View, v: View): Rect {
        var x = 0; var y = 0
        var cur: View? = v
        while (cur != null && cur !== root) { x += cur.left; y += cur.top; cur = cur.parent as? View }
        return Rect(x, y, x + v.width, y + v.height)
    }
    private fun icon(root: View) = all(root).filterIsInstance<MdiIconView>().first { it.visibility == View.VISIBLE }
    private fun near(what: String, expected: Int, actual: Int, tol: Int = 1) = assertTrue("$what: HA $expected, Vitro $actual", abs(expected - actual) <= tol)

    private fun corner(v: View): Int {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.background.setBounds(0, 0, v.width, v.height)
        v.background.draw(Canvas(bmp))
        return Color.alpha(bmp.getPixel(0, 0))
    }

    private fun field(vararg styles: String) =
        """"name": "N", "custom_fields": {"f": "F"}, "styles": {"grid": [{"grid-template-areas": "\"f\" \"n\""}, {"grid-template-columns": "1fr"}, {"grid-template-rows": "auto auto"}], "custom_fields": {"f": [${styles.joinToString { "{$it}" }}]}}"""

    // --- rows and columns without room for what's in them, measured in Firefox (GeckoView's engine) ---

    /** The tops and heights of `f` over `n`, in a grid with [room] px and [rows]; a line is 22 px. */
    private fun rows(room: Int, rows: String, f: String, n: String = ""): List<Rect> {
        val card = button(""""name": "N", "custom_fields": {"f": "F"}, "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "${room}px"}],
            "grid": [{"grid-template-areas": "\"f\" \"n\""}, {"grid-template-columns": "1fr"}, {"grid-template-rows": "$rows"}],
            "name": [$n], "custom_fields": {"f": [$f]}}""")
        return listOf(box(card, text(card, "F")), box(card, text(card, "N")))
    }

    private fun middles(what: String, f: Double, n: Double, at: List<Rect>) {
        assertEquals("$what: the field", f, at[0].exactCenterY().toDouble(), 1.0)
        assertEquals("$what: the name", n, at[1].exactCenterY().toDouble(), 1.0)
    }

    @Test fun autoRowsWithoutRoomShareIt() {
        val pad = """{"padding": "6px"}"""
        middles("two of 21 px", 10.5, 31.5, rows(42, "auto auto", pad))
        middles("the name's is full at 22 px, the field's takes the rest", 14.0, 39.0, rows(50, "auto auto", pad))
        middles("with room, each is as tall as its text", 17.0, 45.0, rows(56, "auto auto", pad))
        middles("only an auto row gives", 10.0, 31.0, rows(42, "auto min-content", pad))
        middles("neither gives", 17.0, 45.0, rows(42, "min-content min-content", pad))
        middles("what may show outside its box doesn't give", 17.0, 38.0, rows(42, "auto auto", """$pad, {"overflow": "visible"}"""))
        assertEquals("the field stays as tall as its text", 34, rows(42, "auto auto", pad)[0].height())
    }

    private val long = "A name that is far too long"
    private val middling = "Quite a long field"

    /** The left edges and widths of field [f] beside name [n], in [cols] of a grid of 200 px. [middling] is 126 px, [long] 196, "On" 22. */
    private fun cols(cols: String, f: String, n: String, field: String = "", grid: String = ""): List<Rect> {
        val card = button(""""name": "$n", "custom_fields": {"f": "$f"}, "styles": {"card": [{"padding": "0"}, {"border": "none"}],
            "grid": [{"grid-template-areas": "\"f n\""}, {"grid-template-columns": "$cols"}, {"grid-template-rows": "auto"}$grid], "name": [{"justify-self": "stretch"}], "custom_fields": {"f": [$field]}}""")
        return all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { box(card, it) }.sortedBy { it.left }
    }

    private fun widths(what: String, f: Int, n: Int, at: List<Rect>) {
        near("$what: the field", f, at[0].width())
        near("$what: the name", n, at[1].width())
        assertTrue("$what: the name ends in the card, ${at[1]}", at[1].right <= 200)
    }

    @Test fun autoColumnsWithoutRoomShareIt() {
        widths("two long texts", 100, 100, cols("auto auto", middling, long))
        widths("a short one is full", 22, 178, cols("auto auto", "On", long))
        widths("only an auto column gives", 74, 126, cols("auto min-content", long, middling))
        widths("beside a fixed one", 80, 120, cols("40% auto", middling, long))
        widths("beside a fixed one of 100 px", 100, 100, cols("100px auto", middling, long))
        widths("beside an fr one", 126, 74, cols("auto 1fr", middling, long))
        widths("a gap", 95, 95, cols("auto auto", middling, long, grid = """, {"column-gap": "10px"}"""))
        widths("with room, what's left goes to both", 100, 100, cols("auto auto", "On", "On"))
    }

    @Test fun aColumnKeepsAFieldsOwnWidthAndWhatShowsOutsideIt() {
        widths("its paddings give", 100, 100, cols("auto auto", middling, long, """{"padding": "0 20px"}"""))
        widths("a text that shows outside its box", 126, 74, cols("auto auto", middling, long, """{"overflow": "visible"}"""))
        widths("one that wraps, its longest word", 120, 80, cols("auto auto", middling, long, """{"overflow": "visible"}, {"white-space": "normal"}"""))
        widths("one in an fr column", 126, 74, cols("1fr 1fr", middling, long, """{"overflow": "visible"}"""))
        widths("a width", 150, 50, cols("auto auto", middling, long, """{"width": "150px"}"""))
        widths("a width and paddings", 170, 30, cols("auto auto", middling, long, """{"width": "150px"}, {"padding": "0 10px"}"""))
        widths("a min-width", 150, 50, cols("auto auto", middling, long, """{"min-width": "150px"}"""))
        widths("a max-width", 50, 150, cols("auto auto", middling, long, """{"max-width": "50px"}"""))
        widths("a max-width and paddings", 70, 130, cols("auto auto", middling, long, """{"max-width": "50px"}, {"padding": "0 10px"}"""))
        widths("a width over its max-width", 80, 120, cols("auto auto", middling, long, """{"width": "150px"}, {"max-width": "80px"}"""))
        widths("a min-width with room", 119, 81, cols("auto auto", "On", "On", """{"min-width": "60px"}"""))
    }

    @Test fun threeAutoColumnsShareAndTheShortOneIsFull() {
        val card = button(""""name": "$long", "label": "On", "show_label": true, "custom_fields": {"f": "$middling"}, "styles": {"card": [{"padding": "0"}, {"border": "none"}],
            "grid": [{"grid-template-areas": "\"f n l\""}, {"grid-template-columns": "auto auto auto"}, {"grid-template-rows": "auto"}]}""")
        near("the name after 88.8 px", 89, box(card, text(card, long)).left)
        near("the label after 177.6 px", 178, box(card, text(card, "On")).left)
    }

    @Test fun aCutTextStartsAtThePagesSide() {
        // The browser has the whole line there, from the side the page reads from and over the other, whatever its `text-align`
        // and whichever way its own letters read.
        fun side(v: TextView) = v.gravity and Gravity.HORIZONTAL_GRAVITY_MASK
        val hebrew = "שם ארוך מאוד שלא נכנס בכרטיס הזה בכלל"
        for ((language, start) in listOf("en" to Gravity.LEFT, "he" to Gravity.RIGHT)) {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            for (words in listOf("$long $long", hebrew)) for (align in listOf("center", "right")) {
                val what = "$words, $align in $language"
                val card = button(""""name": "$words", "custom_fields": {"f": "On"}, "styles": {"grid": [{"grid-template-areas": "\"f\" \"n\""}, {"grid-template-columns": "1fr"}, {"text-align": "$align"}],
                    "custom_fields": {"f": [{"width": "100%"}]}}""")
                val name = text(card, words)
                val whole = text(card, "On").gravity
                assertEquals("$what: cut", start, side(name))
                assertNotEquals("$what: whole", start or Gravity.CENTER_VERTICAL, whole)
                val page = card.parent as ViewGroup
                fun wide(w: Int) {
                    card.layoutParams = FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
                    page.measure(View.MeasureSpec.makeMeasureSpec(w + 80, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                    page.layout(0, 0, w + 80, 600)
                }
                wide(600)
                assertEquals("$what: whole once there's room", whole, name.gravity)
                wide(200)
                assertEquals("$what: cut again", start, side(name))
            }
        }
        HaLocale.set(FrontendLocale(), notify = false)
        val placed = button(field(""""position": "absolute"""", """"width": "10px"""").replace("\"F\"", "\"$long\""))
        assertEquals("a field placed by itself", Gravity.LEFT, side(text(placed, long)))
    }

    @Test fun aTextInTheMiddleOfHalfAPxIsOnTheNextOne() {
        // 22 px in 45 is 11.5 px down, and the browser draws the text on the px after that.
        for ((room, top) in listOf(44 to 11, 45 to 12, 46 to 12, 47 to 13)) {
            val card = button(""""name": "N", "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "${room}px"}]}""")
            assertEquals("$room px", top, box(card, text(card, "N")).top)
        }
    }

    // --- line-height, the same in Firefox: a line is exactly that tall, its text in the middle ---

    /** The name's height with [style], and how far the middle of its first line's text is under its top. */
    private fun line(style: String, name: String = "Name", card: String = "", theme: Map<String, String> = emptyMap()): Pair<Int, Float> {
        val v = button(""""name": "$name", "styles": {"card": [{"padding": "0"}, {"border": "none"}$card], "name": [$style]}""", theme = theme)
        val tv = text(v, name)
        val fm = tv.paint.fontMetrics
        return tv.height to tv.totalPaddingTop + tv.layout.getLineBaseline(0) + (fm.ascent + fm.descent) / 2f
    }

    @Test fun aLineIsAsTallAsItsLineHeight() {
        for ((css, height) in listOf("30px" to 30, "10px" to 10, "1" to 17, "1.5" to 25, "150%" to 25, "2em" to 34, "25.3px" to 25)) {
            val (h, middle) = line("""{"line-height": "$css"}""")
            near("$css: the name", height, h, 0)
            assertEquals("$css: its text is in the middle", height / 2f, middle, 1.1f)
        }
        val (padded, middle) = line("""{"line-height": "30px"}, {"padding": "5px 0"}""")
        near("30px and paddings of 5", 40, padded, 0)
        assertEquals(20f, middle, 1.1f)
        near("the card's own line-height", 40, line("", card = """, {"line-height": "40px"}""").first, 0)
        near("normal over the card's", 22, line("""{"line-height": "normal"}""", card = """, {"line-height": "40px"}""").first, 1)
    }

    @Test fun aLineOfNoHeightAndANegativeOne() {
        near("0", 0, line("""{"line-height": "0"}""").first, 0)
        near("0 and paddings of 5", 10, line("""{"line-height": "0px"}, {"padding": "5px 0"}""").first, 0)
        for (css in listOf("-1", "-5px", "-10%")) {
            near("$css is no line height", 22, line("""{"line-height": "$css"}""").first, 0)
            near("$css on the card is none either", 22, line("", card = """, {"line-height": "$css"}""").first, 0)
            near("$css under the card's", 40, line("""{"line-height": "$css"}""", card = """, {"line-height": "40px"}""").first, 0)
        }
    }

    @Test fun aTextInheritsTheCardsLineHeightAsALength() {
        val small = """{"font-size": "10px"}"""
        for ((css, height) in listOf("1.5em" to 30, "150%" to 30, "1.5" to 15)) {
            near("$css of 20 px on the card, 10 px text", height, line(small, card = """, {"font-size": "20px"}, {"line-height": "$css"}""").first, 0)
        }
        near("its own goes by its own size", 20, line("""$small, {"line-height": "2em"}""", card = """, {"font-size": "20px"}, {"line-height": "1.5em"}""").first, 0)
    }

    @Test fun aLineHeightFollowsTheThemesTextSizeUnlessItsALength() {
        val larger = mapOf("vitro-font-scale" to "1.5")
        // 16.8 px is 25.2.
        for ((css, height) in listOf("2" to 50, "2em" to 50, "200%" to 50, "30px" to 30)) {
            near(css, height, line("""{"line-height": "$css"}""", theme = larger).first, 0)
            near("$css on the card", height, line("", card = """, {"line-height": "$css"}""", theme = larger).first, 0)
        }
    }

    @Test fun everyWrappedLineIsAsTallAsItsLineHeight() {
        val twice = "$long $long"
        for ((css, height) in listOf("30px" to 60, "10px" to 20, "25.3px" to 51)) {
            val (h, middle) = line("""{"line-height": "$css"}, {"white-space": "normal"}""", twice)
            near("$css: two lines", height, h, 0)
            assertEquals("$css: the first line's text is in its middle", height / 4f, middle, 1.1f)
        }
    }

    @Test fun aRowOrColumnIsNeverSmallerThanAnImageCellsOwnSize() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        fun card(height: Int, cell: String, grid: String = "") = button(""""entity": "light.a", "name": "N", "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "${height}px"}],
            "grid": [$grid], "img_cell": [$cell]}""")
        val tall = card(42, """{"height": "60px"}""")
        near("the name under a 60 px cell in a 1fr row", 60, box(tall, text(tall, "N")).top, 2)
        // 180 px and two paddings of 40 px in a column of 200 px: it's 260 px wide, from the card's start.
        val wide = card(80, """{"width": "180px"}, {"padding": "0 40px"}""")
        near("the cell", 0, box(wide, icon(wide).parent as View).left)
        near("the icon in its middle", 130, box(wide, icon(wide)).centerX())
        near("the name in the middle of the same column", 130, box(wide, text(wide, "N")).centerX())
        // `width: 100%` holds no column open: the paddings go past it on both sides.
        val full = card(80, """{"padding": "0 100px"}""")
        near("a cell as wide as its column", -100, box(full, icon(full).parent as View).left)
        // The other fr column keeps what's left, none here.
        val two = card(80, """{"width": "250px"}""", """{"grid-template-areas": "\"i n\""}, {"grid-template-columns": "1fr 1fr"}, {"grid-template-rows": "1fr"}""")
        near("the second column starts after the cell", 250, box(two, text(two, "N")).left)
    }

    // --- text parts ---

    @Test fun aTextsRadiusInPercentIsRound() {
        val v = text(button(field(""""background-color": "red"""", """"border-radius": "50%"""", """"padding": "4px"""")), "F")
        assertEquals("the corner is outside the circle", 0, corner(v))
    }

    @Test fun aTextsRadiusByCornerIsRound() {
        val v = text(button(field(""""background-color": "red"""", """"border-radius": "12px 12px 0 0"""", """"padding": "4px"""")), "F")
        assertEquals("the top left corner is cut", 0, corner(v))
    }

    @Test fun aTextsPaddingInPercentIsOfItsColumn() {
        val v = text(button(field(""""padding": "0 10%"""", """"text-align": "left"""")), "F")
        // 10% of the 198 px between the card's borders.
        near("left", 20, v.paddingLeft)
    }

    @Test fun aFieldWithFitContentIsAsWideAsItsText() {
        val v = text(button(field(""""background-color": "red"""", """"width": "fit-content"""")), "F")
        assertTrue("${v.width} px", v.width < 60)
    }

    @Test fun theGridsTextAlignReachesTheFields() {
        val v = text(button(""""name": "N", "custom_fields": {"f": "F"}, "styles": {"grid": [{"grid-template-areas": "\"f\" \"n\""}, {"text-align": "left"}]}"""), "F")
        assertEquals(Gravity.START, v.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
    }

    @Test fun theCardsTextAlignStopsAtTheGrid() {
        // `#container { text-align: center }` stands between ha-card and the texts.
        val v = text(button(""""name": "N", "styles": {"card": [{"text-align": "right"}], "name": [{"width": "100%"}]}"""), "N")
        assertEquals(Gravity.CENTER_HORIZONTAL, v.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test fun aPaddingInPercentSettlesInOnePass() {
        for (padding in listOf("0 50%", "10%", "0 25% 0 8px")) {
            val card = button(""""name": "N", "custom_fields": {"f": "Field"}, "styles": {"grid": [{"grid-template-areas": "\"f n\""}, {"grid-template-columns": "auto auto"}, {"grid-template-rows": "auto"}],
                "custom_fields": {"f": [{"padding": "$padding"}]}}""")
            val f = text(card, "Field")
            var asked = 0
            val page = object : FrameLayout(activity) { override fun requestLayout() { asked++; super.requestLayout() } }
            (card.parent as ViewGroup).removeView(card)
            page.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // As a parent does that tries another width first.
            fun pass(other: Int) {
                for (w in listOf(other, 200)) page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
                page.layout(0, 0, 200, 600)
            }
            fun look() = listOf(f.left, f.width, f.height, f.paddingLeft, card.measuredHeight)
            pass(150)
            val first = look()
            asked = 0
            for (other in 151..156) {
                pass(other)
                assertEquals("$padding: the same after another pass", first, look())
            }
            assertEquals("$padding: measuring asks for no new pass", 0, asked)
        }
    }

    @Test fun oneJustifiedLineSitsAtTheStart() {
        val v = text(button(field(""""text-align": "justify"""")), "F")
        assertEquals(Gravity.START, v.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
    }

    @Test fun anInitialTextAlignIsTheStart() {
        val v = text(button(field(""""text-align": "initial"""")), "F")
        assertEquals(Gravity.START, v.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
    }

    @Test fun aFlexFieldsTextSitsAtTheStart() {
        val v = text(button(field(""""display": "flex"""")), "F")
        assertEquals(Gravity.START, v.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
    }

    @Test fun anAutoMarginPushesTheNameOver() {
        val card = button(""""name": "N", "styles": {"name": [{"margin-left": "auto"}]}""")
        // CSS Grid 8.4: an auto margin takes the free space before `justify-self: center` does.
        near("right", 199, box(card, text(card, "N")).right)
    }

    // --- where a field goes ---

    @Test fun anAbsoluteFieldIsPlacedInTheCardNotInsideItsPadding() {
        val card = button(field(""""position": "absolute"""", """"top": "0"""", """"left": "0""""))
        // ha-card is the nearest positioned box, so 0 is inside its 1 px border, over its `4%` padding.
        near("top", 1, box(card, text(card, "F")).top)
    }

    @Test fun anAbsoluteFieldHasItsWidth() {
        val card = button(field(""""position": "absolute"""", """"top": "0"""", """"left": "0"""", """"width": "50px"""", """"background-color": "red""""))
        near("width", 50, text(card, "F").width)
    }

    @Test fun aRelativeFieldIsMovedByItsInsets() {
        val plain = button(field(""""position": "relative""""))
        val moved = button(field(""""position": "relative"""", """"top": "-6px"""", """"left": "10px""""))
        near("top", box(plain, text(plain, "F")).top - 6, box(moved, text(moved, "F")).top, 0)
        near("left", box(plain, text(plain, "F")).left + 10, box(moved, text(moved, "F")).left, 0)
    }

    @Test fun aFieldsPaddingIsOutsideItsWidth() {
        // Only ha-card is `box-sizing: border-box` in src/styles.ts.
        near("width", 70, text(button(field(""""width": "50px"""", """"padding": "0 10px"""")), "F").width)
    }

    @Test fun anUnsetTextOverflowHasNoEllipsis() {
        // `text-overflow` isn't inherited, so every such word is `clip`, over `.ellipsis`.
        for (word in listOf("unset", "initial", "inherit", "revert", "clip")) {
            assertEquals(word, null, text(button(field(""""text-overflow": "$word"""")), "F").ellipsize)
        }
        assertEquals(TextUtils.TruncateAt.END, text(button(field(""""color": "red"""")), "F").ellipsize)
    }

    @Test fun aFieldKeepsItsOwnGridArea() {
        // `{...styles, 'grid-area': key}`: the field's name goes over a `grid-area` of its styles.
        val card = button(field(""""grid-area": "n""""))
        assertTrue(box(card, text(card, "F")).bottom <= box(card, text(card, "N")).top)
    }

    // --- the card, the icon and the picture ---

    @Test fun aCardWithVisibleOverflowShowsWhatIsOutsideIt() {
        val v = button(""""name": "N", "custom_fields": {"f": "F"}, "styles": {"card": [{"overflow": "visible"}, {"height": "100px"}],
            "custom_fields": {"f": [{"position": "absolute"}, {"top": "-20px"}, {"left": "20px"}, {"padding": "10px"}, {"background-color": "red"}]}}""")
        val page = v.parent as View
        val bmp = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        val f = box(page, text(v, "F"))
        assertTrue("it starts over the card", f.top < 40)
        assertEquals(Color.RED, bmp.getPixel(f.left + 3, 40 - 3))
    }

    @Test fun anIconKeepsToItsMaxWidth() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        val card = button(""""entity": "light.a", "show_name": false, "styles": {"icon": [{"width": "60px"}, {"max-width": "30px"}]}""")
        near("width", 30, icon(card).width)
    }

    @Test fun anIconKeepsToItsMaxHeight() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        val card = button(""""entity": "light.a", "show_name": false, "styles": {"icon": [{"height": "60px"}, {"max-height": "30px"}]}""")
        near("height", 30, icon(card).height)
    }

    @Test fun anImageCellsPaddingIsOutsideItsWidth() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        fun card(vararg cell: String) = button(""""entity": "light.a", "show_name": false, "size": "50%", "styles": {"img_cell": [${cell.joinToString { "{$it}" }}]}""")
        val sized = icon(card(""""width": "50px"""", """"padding": "0 10px""""))
        near("cell", 70, (sized.parent as View).width)
        near("icon", 25, sized.width)
        // `width: 100%` from the sheet too: the padding goes past the column on both sides, and the icon stays as large.
        val plain = card(""""opacity": "1"""")
        val padded = card(""""padding": "0 20px"""")
        assertEquals("icon", icon(plain).width, icon(padded).width)
        near("its place", box(plain, icon(plain)).left, box(padded, icon(padded)).left)
    }

    @Test fun anImageCellKeepsToItsMaxHeight() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        val card = button(""""entity": "light.a", "show_name": false, "styles": {"card": [{"height": "100px"}], "img_cell": [{"max-height": "30px"}]}""")
        near("height", 30, (icon(card).parent as View).height)
    }

    @Test fun anIconsWidthInPercentIsOfTheCell() {
        // Read off the real button-card in a browser: 50% of the 200 px cell's content, or of the cell with its 20 px paddings.
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        fun width(card: String) = icon(button(""""entity": "light.a", "show_name": false, "styles": {"card": [{"padding": "0"}, {"border": "none"}$card],
            "img_cell": [{"padding": "0 20px"}], "icon": [{"width": "50%"}, {"height": "40px"}]}""")).width
        near("a card as tall as its content", 100, width(""))
        near("a card with a height, where the icon is absolute", 120, width(""", {"height": "160px"}"""))
        val tall = button(""""entity": "light.a", "show_name": false, "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "160px"}],
            "img_cell": [{"padding": "20px 0"}], "icon": [{"height": "50%"}]}""")
        near("half of the cell's 160 px and its paddings", 100, icon(tall).height)
        near("in the middle of the card", 30, box(tall, icon(tall)).top)
    }

    @Test fun anImageCellsPaddingIsOutsideItsMaxHeight() {
        store.putLocal(EntityState("light.a", "on", emptyMap()))
        fun card(vararg cell: String) = button(""""entity": "light.a", "name": "N", "styles": {"img_cell": [${cell.joinToString { "{$it}" }}]}""")
        fun cell(card: View) = (icon(card).parent as View).height
        near("with padding", 40, cell(card(""""max-height": "30px"""", """"padding": "5px 0"""")))
        // `height` over `max-height`: the cell and its row are the smaller one.
        val both = card(""""height": "60px"""", """"max-height": "30px"""", """"padding": "5px 0"""")
        near("with a height", 40, cell(both))
        assertEquals("its row", card(""""height": "30px"""", """"padding": "5px 0"""").measuredHeight, both.measuredHeight)
    }

    @Test fun aBlankCardIgnoresItsAspectRatio() {
        // `_blankCardColoredHtml` returns before the `#aspect-ratio` box is made.
        assertTrue(button(""""color_type": "blank-card", "aspect_ratio": "1/1"""").measuredHeight < 10)
    }

    @Test fun aCardWithABlankEntityIsNotATapTarget() {
        val card = button(""""entity": null, "name": "N"""")
        assertEquals(false, all(card).filterIsInstance<CardSurface>().first().isClickable)
    }

    // --- the lock ---

    private fun lock(options: String) = button(""""name": "N", "lock": {"enabled": true, $options}""").getChildAt(1) as ViewGroup

    @Test fun aLocksDurationInQuotesIsRead() {
        // `duration * 1000`: JavaScript reads the number in the text.
        val overlay = lock(""""duration": "2"""")
        overlay.performClick()
        assertEquals("unlocked", false, overlay.isClickable)
        shadowOf(getMainLooper()).idleFor(Duration.ofMillis(1500))
        assertEquals("still unlocked", false, overlay.isClickable)
        shadowOf(getMainLooper()).idleFor(Duration.ofMillis(1000))
        assertEquals("locked again after 2 s", true, overlay.isClickable)
    }

    @Test fun aBlankLockIconDrawsNothing() {
        // `{lock_icon: DEFAULT, ...template.lock}`: a blank option goes over the default, and `ha-icon` draws nothing.
        assertEquals(View.INVISIBLE, lock(""""lock_icon": null""").getChildAt(0).visibility)
        assertEquals(View.VISIBLE, lock(""""unlock": "tap"""").getChildAt(0).visibility)
    }

    // --- options of a `state:` entry the checker doesn't look at ---

    @Test fun aSpinnerInAStateIsNamed() {
        // `_getSpinner` reads `configState?.spinner` before the card's own.
        assertNotEquals(emptySet<String>(), reasons("""{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "spinner": true}]}"""))
    }

    @Test fun aTooltipInAStateIsNoted() {
        val notes = LinkedHashSet<String>()
        ButtonCardCompat.check(JSONObject("""{"type": "custom:button-card", "entity": "light.a", "state": [{"value": "on", "tooltip": "On"}]}"""), LinkedHashSet(), notes)
        assertTrue("$notes", notes.any { "state[0].tooltip" in it })
    }

    @Test fun aTemplateOperatorWithoutJavascriptIsNamed() {
        // `_getTemplateOrValue` gives text as it is, and any text matches.
        assertNotEquals(emptySet<String>(), reasons("""{"type": "custom:button-card", "entity": "light.a", "state": [{"operator": "template", "value": "yes", "color": "red"}]}"""))
    }
}
