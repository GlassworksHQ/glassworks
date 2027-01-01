/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardPicture
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tests button-card `#img-cell` flex-shrink and default `max-height: 100%` (#5605), plus `height` / `min-height` /
 * `max-height` on text parts and `position` / insets on `name`, `state`, and `label` (#5592), verified against
 * Firefox/Gecko measurements across all five panel densities.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardFlexAndLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun reasons(json: String) = LinkedHashSet<String>().also { ButtonCardCompat.check(JSONObject(json), it, LinkedHashSet()) }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun icon(root: View) = all(root).filterIsInstance<MdiIconView>().single()
    private fun picture(root: View) = all(root).filterIsInstance<ButtonCardPicture.Entity>().single()
    private fun text(root: View, label: String) = all(root).filterIsInstance<TextView>().single { it.text.toString() == label }

    private fun buildCard(
        hostActivity: Activity,
        options: String,
        cardWidthPx: Int = 200,
        bitmap: Bitmap? = null,
    ): CustomButtonCardView {
        val json = """{"type": "custom:button-card", $options}"""
        assertEquals("drawn natively", emptySet<String>(), reasons(json))
        val v = CustomButtonCardView(testContext(hostActivity, store), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(hostActivity).apply { clipChildren = false; clipToPadding = false }
        page.addView(v, FrameLayout.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        hostActivity.setContentView(page)
        idleMainLooper()
        if (bitmap != null) picture(v).setImageBitmap(bitmap)
        page.measure(View.MeasureSpec.makeMeasureSpec(cardWidthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        page.layout(0, 0, cardWidthPx, page.measuredHeight)
        return v
    }

    private fun posIn(child: View, ancestor: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var v: View? = child
        while (v != null && v !== ancestor) {
            x += v.left
            y += v.top
            v = v.parent as? View
        }
        return x to y
    }

    private fun atPanelDensities(check: (Activity, Float) -> Unit) {
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk")))
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val host = controller.get()
                check(host, host.resources.displayMetrics.density)
            }
        }
    }

    /** button-card 7.1.1 in two 432px HA sections on frontend 20261125.7. All offsets are from the card's top. */
    private fun checkTop(host: Activity, dp: Float, height: Int, expected: Int, options: String, part: String = "Desk") {
        val width = (432 * dp).roundToInt()
        val card = buildCard(host, """"entity":"light.desk","icon":"mdi:lightbulb",$options""", width)
        val h = (height * dp).roundToInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, width, h)
        val y = posIn(text(card, part), card).second
        assertEquals("density $dp, height $height, $options", expected.toDouble(), y / dp.toDouble(), 1.5)
    }

    @Test
    fun sectionModeCentersTheRowsTogetherAndStillLetsFractionalTracksGrow() = atPanelDensities { host, dp ->
        fun check(height: Int, expected: Int, extra: String = "", part: String = "Desk") =
            checkTop(host, dp, height, expected, """"section_mode":true$extra""", part)
        check(312, 235)
        check(248, 203)
        check(120, 80)
        check(56, 21)
        for ((layout, top) in listOf("icon_name" to 190, "icon_state" to 190, "name_state" to 246, "icon_name_state" to 272)) {
            check(312, top, ""","layout":"$layout","show_state":true,"show_label":true,"label":"Room"""", "Room")
        }
        check(312, 272, ""","styles":{"grid":[{"grid-template-rows":"1fr auto auto auto"}]}""")
    }

    @Test
    fun fractionalRowsKeepBothEndsOfTheGridAligned() = atPanelDensities { host, dp ->
        for (align in listOf("start", "center", "end")) {
            val options = """"name":"Desk","section_mode":true,"show_icon":false,"custom_fields":{"f":"Field"},
                "styles":{"card":[{"height":"244px","border":"none","padding":"0"}],
                "grid":[{"grid-template-areas":"'n' '.' '.' '.' '.' '.' '.' 'f'","grid-template-columns":"1fr",
                    "grid-template-rows":"repeat(8, 1fr)","align-content":"$align"}],
                "name":[{"align-self":"start"}],"custom_fields":{"f":[{"align-self":"end"}]}}"""
            val card = buildCard(host, options, (320 * dp).roundToInt())
            val field = text(card, "Field")
            assertEquals("$align first row at $dp", 0, posIn(text(card, "Desk"), card).second)
            assertEquals("$align last row at $dp", card.height, posIn(field, card).second + field.height)
        }
    }

    @Test
    fun fixedRowsKeepTheirFractionsUntilTheGridEdgesAreSnapped() = atPanelDensities { host, dp ->
        for (row in listOf("30.5px", "12.5%")) {
            val height = if (row.endsWith("%")) """{"height":"244px"},""" else ""
            val options = """"name":"Desk","show_icon":false,"custom_fields":{"f":"Field"},
                "styles":{"card":[$height{"border":"none"},{"padding":"0"}],
                "grid":[{"grid-template-areas":"'n' '.' '.' '.' '.' '.' '.' 'f'","grid-template-columns":"1fr",
                    "grid-template-rows":"repeat(8, $row)","align-content":"start"}],
                "name":[{"align-self":"start"},{"letter-spacing":"1px"}],"custom_fields":{"f":[{"align-self":"end"}]}}"""
            val card = buildCard(host, options, (320 * dp).roundToInt())
            val field = text(card, "Field")
            assertEquals("$row exact height at $dp", 244 * dp, card.exactHeightPx, 0.01f)
            assertEquals("$row measured height at $dp", (244 * dp).roundToInt(), card.height)
            assertEquals("$row last row at $dp", card.height, posIn(field, card).second + field.height)
        }
    }

    @Test
    fun fractionalGapsStayBetweenTheRowsAtEveryDensity() = atPanelDensities { host, dp ->
        fun check(track: String, gap: String, fixedHeight: Int? = null) {
            val fields = ('a'..'h').joinToString { """"$it":"$it"""" }
            val sizes = if (track == "auto") ('a'..'h').joinToString { """"$it":[{"height":"26px"}]""" } else ""
            val height = fixedHeight?.let { """{"height":"${it}px"},""" }.orEmpty()
            val options = """"show_icon":false,"show_name":false,"custom_fields":{$fields},
                "styles":{"card":[$height{"border":"none"},{"padding":"0"}],
                "grid":[{"grid-template-areas":"'a' 'b' 'c' 'd' 'e' 'f' 'g' 'h'"},{"grid-template-columns":"1fr"},
                    {"grid-template-rows":"repeat(8, $track)"},{"row-gap":"$gap"},{"align-items":"stretch"}],
                "custom_fields":{$sizes}}"""
            val card = buildCard(host, options, (320 * dp).roundToInt())
            val total = fixedHeight ?: 243
            assertEquals("$track exact at $dp", total * dp, card.exactHeightPx, 0.01f)
            assertEquals("$track measured at $dp", (total * dp).roundToInt(), card.height)
            val last = text(card, "h")
            assertEquals("$track bottom at $dp", card.height, posIn(last, card).second + last.height)
            val fourth = text(card, "d")
            assertEquals("$track fourth at $dp", 3.0 * (total + 5) * dp / 8, posIn(fourth, card).second.toDouble(), 1.0)
        }
        check("26px", "5px")
        check("26px", "5px", 243)
        check("auto", "5px")
        check("1fr", "2%", 250)
    }

    @Test
    fun percentageGapsUseTheIntrinsicGridHeightWithoutIncreasingIt() = atPanelDensities { host, dp ->
        // Chromium lays the last row past the 208 px grid. Percentage gaps don't count toward its intrinsic height.
        val options = """"name":"Desk","show_icon":false,"custom_fields":{"f":"Field"},
            "styles":{"card":[{"border":"none"},{"padding":"0"}],
            "grid":[{"grid-template-areas":"'n' '.' '.' '.' '.' '.' '.' 'f'"},{"grid-template-columns":"1fr"},
                {"grid-template-rows":"repeat(8, 26px)"},{"row-gap":"2%"},{"align-items":"stretch"}]}}"""
        val card = buildCard(host, options, (320 * dp).roundToInt())
        val last = text(card, "Field")
        assertEquals("exact at $dp", 208 * dp, card.exactHeightPx, 0.01f)
        assertEquals("measured at $dp", (208 * dp).roundToInt(), card.height)
        assertEquals("last edge at $dp", 237.09375 * dp, posIn(last, card).second + last.height.toDouble(), 1.0)
    }

    @Test
    fun rtlColumnsSnapTheirGapsFromTheRight() = atPanelDensities { host, dp ->
        val previous = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            for (gap in listOf("5px", "2%")) {
                val track = if (gap == "5px") "26px" else "1fr"
                val width = ((if (gap == "5px") 243 else 250) * dp).roundToInt()
                val options = """"show_icon":false,"show_name":false,"custom_fields":{"a":"A","b":"B","c":"C"},
                    "styles":{"card":[{"border":"none"},{"padding":"0"}],
                    "grid":[{"grid-template-areas":"'a b b b b b b c'"},{"grid-template-columns":"repeat(8, $track)"},
                        {"grid-template-rows":"30px"},{"column-gap":"$gap"},{"justify-items":"stretch"}]}}"""
                val card = buildCard(host, options, width)
                val first = text(card, "A")
                assertEquals("$gap right at $dp", width, posIn(first, card).first + first.width)
                assertEquals("$gap left at $dp", 0, posIn(text(card, "C"), card).first)
                val middle = text(card, "B")
                val inset = if (gap == "5px") 31.0 * dp else width * 1.02 / 8
                assertEquals("$gap span start at $dp", inset, posIn(middle, card).first.toDouble(), 1.0)
                assertEquals("$gap span end at $dp", width - inset, posIn(middle, card).first + middle.width.toDouble(), 1.0)
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun gridAlignmentAppliesAfterAutomaticAndFractionalRowsAreSized() = atPanelDensities { host, dp ->
        fun check(section: Boolean, align: String, tall: Int, short: Int, rows: String? = null) {
            val grid = JSONObject().put("align-content", align).put("grid-template-rows", rows)
            for ((height, top) in listOf(312 to tall, 56 to short)) {
                val card = if (section) "" else """"card":[{"height":"${height}px"}],"""
                checkTop(host, dp, height, top, """"section_mode":$section,"styles":{$card"grid":[$grid]}""")
            }
        }
        check(true, "center", 235, 21)
        check(true, "start", 198, 26)
        check(true, "end", 272, 16)
        check(true, "stretch", 272, 26)
        check(true, "normal", 272, 26)
        check(true, "flex-start", 198, 26)
        check(true, "flex-end", 272, 16)
        for (align in listOf("start", "end", "center", "stretch")) {
            check(true, align, 272, 21, "1fr auto auto auto")
        }
        check(false, "center", 272, 17)
        check(false, "start", 272, 18)
        check(false, "end", 272, 16)
        check(false, "stretch", 272, 18)
        check(false, "center", 145, 17, "auto auto auto auto")
        check(false, "start", 18, 17, "auto auto auto auto")
        check(false, "end", 272, 17, "auto auto auto auto")
        check(false, "stretch", 113, 17, "auto auto auto auto")
        checkTop(host, dp, 312, 198, """"section_mode":true,"styles":{"grid":[{"align-content":"end"}]},
            "state":[{"value":"off","styles":{"grid":[{"align-content":"START !important"}]}}]""")
    }

    /** Firefox 159, button-card 7.1.1. A half share takes 90 of the 180 px left after sizing the field. */
    private fun checkRows(host: Activity, dp: Float, grid: String, name: Int, field: Int, state: String = "") {
        val options = """"name":"Desk","entity":"light.desk","section_mode":true,"show_icon":false,"custom_fields":{"f":"Field"},
            "styles":{"card":[{"height":"200px","border":"none","padding":"0"}],
            "grid":[{"grid-template-areas":"'n' 'f'","grid-template-rows":"0.5fr auto","grid-template-columns":"1fr"},$grid],
            "name":[{"height":"20px"}],"custom_fields":{"f":[{"height":"20px"}]}}$state"""
        val card = buildCard(host, options, (200 * dp).roundToInt())
        for ((label, top) in listOf("Desk" to name, "Field" to field)) {
            val y = posIn(text(card, label), card).second / dp.toDouble()
            assertEquals("$label at $dp, $grid $state", top.toDouble(), y, 1.0)
        }
    }

    @Test
    fun aStateCanClearAnAlignmentAndCssNamesIgnoreCase() = atPanelDensities { host, dp ->
        for (value in listOf("null", "\"\"")) {
            checkRows(host, dp, """{"align-content":"end"}""", 80, 135,
                ""","state":[{"value":"off","styles":{"grid":[{"align-content":$value}]}}]""")
        }
        checkRows(host, dp, """{"Align-Content":"end"}""", 125, 180)
        checkRows(host, dp, """{"align-content":"end"},{"Align-Content":"start"},{"align-content":"center"}""", 35, 90)
        // Lit updates each spelling in order. The settled result can differ from the first style attribute.
        checkRows(host, dp, """{"align-content":"end !IMPORTANT"},{"Align-Content":"start"}""", 35, 90)
        checkRows(host, dp, """{"alignContent":"end"}""", 125, 180)
        checkRows(host, dp, """{"align-content":"end"},{"Align-Content":""}""", 80, 135)
        checkRows(host, dp, """{"align-content":"end"},{"Align-Content":"start)"}""", 125, 180)
    }

    @Test
    fun aFieldListIsReplacedByStateTextButAnOrdinaryNameListStays() = atPanelDensities { host, dp ->
        val options = """"name":"Desk","entity":"light.desk","show_icon":false,"custom_fields":{"f":"Field"},
            "styles":{"name":[{"height":"35px","Height":"50px","backgroundColor":"red"}],
            "custom_fields":{"f":[{"height":"50px"}]}},
            "state":[{"value":"on","styles":{"name":"","custom_fields":{"f":""}}}]"""
        val width = (200 * dp).roundToInt()
        val card = buildCard(host, options, width)
        val field = text(card, "Field")
        val name = text(card, "Desk")
        for (state in listOf("off", "on", "off")) {
            store.putLocal(EntityState("light.desk", state, emptyMap()))
            idleMainLooper()
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
            card.layout(0, 0, width, card.measuredHeight)
            assertEquals((35 * dp).roundToInt(), name.height)
            assertTrue(name.background != null)
            if (state == "on") {
                assertTrue(field.height < name.height)
            } else {
                // Chromium places the field from 35 to 85 CSS px. At 213 dpi those edges are 66 device px apart.
                assertEquals(name.bottom, field.top)
                assertEquals((85 * dp).roundToInt(), field.bottom - name.top)
            }
        }
    }

    @Test
    fun stretchGivesAutoRowsWhatFractionalTracksLeave() = atPanelDensities { host, dp ->
        checkRows(host, dp, """{"align-content":"stretch"}""", 35, 135)
        checkRows(host, dp, """{"align-content":"normal"}""", 35, 135)
        checkRows(host, dp, """{"align-content":"start"}""", 35, 90)
    }

    @Test
    fun minContentLeavesTheNeighbourWhatTheLongestWordDoesNotNeed() = atPanelDensities { host, dp ->
        val width = (200 * dp).roundToInt()
        fun fieldWidth(content: String, wrap: String): Int {
            val options = """"name":"Desk","show_icon":false,"custom_fields":{"f":"$content"},
                "styles":{"card":[{"border":"none","padding":"0"}],
                "grid":[{"grid-template-areas":"'f n'","grid-template-columns":"min-content auto","grid-template-rows":"auto"}],
                "name":[{"justify-self":"stretch"}],"custom_fields":{"f":[{"font-size":"10px","white-space":"$wrap","padding":"0 3px"}]}}"""
            val card = buildCard(host, options, width)
            val field = text(card, content)
            assertEquals(width - field.width, text(card, "Desk").width)
            return field.width
        }
        val line = "Long word that wraps"
        val word = fieldWidth("wraps", "nowrap")
        assertTrue(fieldWidth(line, "nowrap") > word * 2)
        for (wrap in listOf("normal", "pre-wrap")) {
            assertEquals("density $dp, $wrap", word.toDouble(), fieldWidth(line, wrap).toDouble(), 1.0)
        }
    }

    @Test
    fun oppositeDirectionNamesKeepTheVisualStartAndTheFullAccessibleText() = atPanelDensities { host, dp ->
        val previous = HaLocale.current
        try {
            for ((language, value) in listOf("en" to "התחלה אמצע ארוך מאוד סוף", "he" to "An enormous button label")) {
                HaLocale.set(FrontendLocale(language = language), notify = false)
                val options = """"name":"$value","show_icon":false,"styles":{"name":[{"max-width":"94px"}]}"""
                val card = buildCard(host, options, (200 * dp).roundToInt())
                val name = text(card, value)
                val shown = name.layout.text.toString()
                assertTrue("$language at $dp shows $shown", shown.contains(value.takeLast(3)) && '…' in shown)
                assertFalse(shown.contains(value.take(3)))
                assertEquals(value, name.text.toString())
            }
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun aStateCanSwitchACutNameToWrapOrClipAndBack() {
        val value = "התחלה אמצע ארוך מאוד סוף"
        val options = """"name":"$value","entity":"light.desk","show_icon":false,"styles":{"name":[{"max-width":"94px"}]},
            "state":[{"value":"on","styles":{"name":[{"white-space":"normal"}]}},
            {"value":"unavailable","styles":{"name":[{"text-overflow":"clip"}]}}]"""
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        val card = buildCard(activity, options)
        val name = text(card, value)
        for (state in listOf("off", "on", "off", "unavailable", "off")) {
            store.putLocal(EntityState("light.desk", state, emptyMap()))
            idleMainLooper()
            card.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
            card.layout(0, 0, 200, card.measuredHeight)
            val shown = name.layout.text.toString()
            assertEquals("$state shows $shown", state == "off", '…' in shown)
            assertEquals("$state shows $shown", state == "on", name.layout.lineCount > 1)
            if (state == "off") assertEquals(Gravity.LEFT, name.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
            else assertTrue(shown.contains(value))
        }
    }

    private fun solidBitmap(w: Int, h: Int, color: Int, natW: Int = w, natH: Int = h): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
            VitroImageCache.recordNaturalSize(this, natW, natH)
        }

    // --- #5605: #img-cell row-axis flex-shrink and default max-height: 100% ---

    @Test
    fun inFlowIconShrinksToImgCellInnerWidthAlongRowAxisAndClampsDefaultMaxHeight() {
        // Gecko A1: position: relative, cell 72x72, icon width 140px -> shrinks to 72x72.
        val a1 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "140px"}]}""",
        )
        assertEquals(72 to 72, icon(a1).let { it.width to it.height })

        // Gecko A2: icon width 140px, height 140px -> width shrinks to 72, default max-height: 100% clamps height to 72.
        val a2 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "140px"}, {"height": "140px"}]}""",
        )
        assertEquals(72 to 72, icon(a2).let { it.width to it.height })

        // Gecko A3: max-height: none uncaps height while flex-shrink still shrinks width along the row axis -> 72x140.
        val a3 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "140px"}, {"height": "140px"}, {"max-height": "none"}]}""",
        )
        assertEquals(72 to 140, icon(a3).let { it.width to it.height })

        // Gecko A5: cell width 72px + padding 0 16px (outer 104x72, inner 72x72) -> icon 72x72 at x=16.
        val a5 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}, {"padding": "0 16px"}],
                "icon": [{"width": "140px"}]}""",
        )
        val ic5 = icon(a5)
        assertEquals(72 to 72, ic5.width to ic5.height)
        assertEquals(16, ic5.left)

        // Gecko A6: percent > 100% (width: 150%) also shrinks to inner width 72.
        val a6 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "150%"}]}""",
        )
        assertEquals(72 to 72, icon(a6).let { it.width to it.height })

        // Gecko A7: no cell width in a 200px card, icon width 240px -> shrinks to 200x200 (naturalHeight shrinks too).
        val a7 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "icon": [{"width": "240px"}]}""",
        )
        assertEquals(200 to 200, icon(a7).let { it.width to it.height })
        assertEquals(200, a7.height)

        // Gecko A13: overflow: visible does not stop row-axis flex-shrink.
        val a13 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}, {"overflow": "visible"}],
                "icon": [{"width": "140px"}]}""",
        )
        assertEquals(72 to 72, icon(a13).let { it.width to it.height })
    }

    @Test
    fun fixedHeightCardUsesAbsolutePositionNoFlexShrinkStillAppliesDefaultMaxHeight() {
        // Gecko A10: fixed card height -> icon is position: absolute -> width stays 140, default max-height: 100% clamps height to 72.
        val a10 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "116px"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "140px"}, {"height": "140px"}]}""",
        )
        assertEquals(140 to 72, icon(a10).let { it.width to it.height })

        // Gecko A11: max-height: none uncaps height -> 140x140.
        val a11 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "116px"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "icon": [{"width": "140px"}, {"height": "140px"}, {"max-height": "none"}]}""",
        )
        assertEquals(140 to 140, icon(a11).let { it.width to it.height })

        // Gecko P6: fixed card with cell vertical padding 10px 0 (padding-box height 92px) -> abs max-height: 100% is 92px.
        val p6 = buildCard(
            activity,
            """"icon": "mdi:stop", "show_name": false,
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}, {"padding": "10px 0"}],
                "icon": [{"width": "140px"}, {"height": "140px"}]}""",
        )
        assertEquals(140 to 92, icon(p6).let { it.width to it.height })
        assertEquals(0, icon(p6).top)
    }

    /**
     * A picture's own height stretches it (#5592). The sizes are Home Assistant's page's with button-card 7.1.1 in GeckoView, 12-31: a
     * picture of 480 x 270, CSS px, its paddings in it, and the cell's height, in a cell of 200 px.
     */
    @Test
    fun aPicturesHeightIsWhatGeckoViewMakesOfIt() = atPanelDensities { host, dp ->
        val shape = 270f / 480f
        fun check(what: String, wide: Float, high: Float, cell: Float, picture: String, more: String = "", card: String = "", within: Float = 200f, file: Bitmap = solidBitmap(480, 270, Color.RED)) {
            val v = buildCard(host, """"entity": "light.desk", "show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}$card], $more "entity_picture": [$picture]}""", (within * dp).roundToInt(), bitmap = file)
            val pic = picture(v)
            val box = pic.parent as View
            fun near(name: String, css: Float, px: Int) = assertTrue("$what at $dp: $name ${css * dp}, Vitro $px", abs(css * dp - px) <= 1.5f)
            near("wide", wide, pic.width)
            near("high", high, pic.height)
            near("the cell", cell, box.height)
            // In the middle of the cell, over its edges too.
            near("top", (cell - high) / 2, pic.top)
        }
        fun lines(part: String, vararg l: String) = """"$part": [${l.joinToString { "{$it}" }}],"""
        check("px", 60f, 60f, 60f, """{"width": "60px"}, {"height": "60px"}""")
        check("lower than its shape", 80f, 20f, 20f, """{"width": "80px"}, {"height": "20px"}""")
        check("em", 50f, 33.6f, 33.6f, """{"width": "50px"}, {"height": "2em"}""")
        check("the icon's", 60f, 70f, 70f, """{"width": "60px"}""", lines("icon", """"height": "70px""""))
        check("auto over the icon's", 60f, 60 * shape, 60 * shape, """{"width": "60px"}, {"height": "auto"}""", lines("icon", """"height": "20px""""))
        check("a missing variable over the icon's", 50f, 50 * shape, 50 * shape, """{"width": "50px"}, {"height": "var(--no)"}""", lines("icon", """"height": "66px""""))
        val own = 80 * shape + 8
        check("% of a cell the picture makes", 88f, own / 2 + 8, own, """{"width": "80px"}, {"height": "50%"}, {"padding": "4px"}""")
        check("% of a cell with a height", 88f, 53f, 90f, """{"width": "80px"}, {"height": "50%"}, {"padding": "4px"}""", lines("img_cell", """"height": "90px""""))
        check("all of it", 60f, 90f, 90f, """{"width": "60px"}, {"height": "100%"}""", lines("img_cell", """"height": "90px""""))
        check("higher than the cell", 60f, 120f, 60f, """{"width": "60px"}, {"height": "120px"}""", lines("img_cell", """"height": "60px""""))
        check("its shape's width", 40 / shape, 40f, 40f, """{"width": "auto"}, {"height": "40px"}""")
        check("no width, so the card's 40%", 80f, 40f, 40f, """{"height": "40px"}""")
        check("its shape's width under a max-height", 25 / shape, 25f, 25f, """{"width": "auto"}""", lines("icon", """"max-height": "25px""""))
        check("auto width follows the capped height", 25 / shape, 25f, 25f, """{"width": "auto"}, {"height": "80px"}""", lines("icon", """"max-height": "25px""""))
        check("the file's own size", 64f, 64f, 64f, """{"width": "auto"}""", file = solidBitmap(64, 64, Color.RED))
        check("auto, % of a cell with a height", 45 / shape, 45f, 90f, """{"width": "auto"}, {"height": "50%"}""", lines("img_cell", """"height": "90px""""))
        check("the icon's max-height", 80f, 25f, 25f, """{"width": "80px"}""", lines("icon", """"max-height": "25px""""))
        check("a cell too narrow", 200f, 50f, 50f, """{"width": "300px"}, {"height": "50px"}""")
        // It shrinks to the cell, though not below the width its height gives it.
        check("% of its own cell, too narrow", 75f, own / 2 + 8, own, """{"width": "80px"}, {"height": "50%"}, {"padding": "4px"}""", within = 75f)
        check("its max-height, in a narrow cell", 60f, 25f, 25f, """{"width": "80px"}""", lines("icon", """"max-height": "25px""""), within = 60f)
        check("as narrow as its height lets it", 40 / shape, 40f, 40f, """{"width": "300px"}, {"height": "40px"}""", within = 50f)
        check("a card of fixed height", 60f, 40f, 120f, """{"width": "60px"}, {"height": "40px"}""", card = """, {"height": "120px"}""")
        check("% in one", 60f, 60f, 120f, """{"width": "60px"}, {"height": "50%"}""", card = """, {"height": "120px"}""")
    }

    /** Lengths Vitro sizes are drawn natively. A calculation goes to the web view, as it does for a width. */
    @Test
    fun aPicturesHeightInACalculationStaysInTheWebView() {
        fun of(line: String) = reasons("""{"type": "custom:button-card", "show_entity_picture": true, "styles": {"entity_picture": [$line]}}""")
        for (height in listOf("50px", "2em", "50%", "auto")) assertEquals(height, emptySet<String>(), of("""{"height": "$height"}"""))
        assertTrue(of("""{"width": "calc(100% - 4px)"}""").isNotEmpty())
        assertTrue(of("""{"height": "calc(100% - 4px)"}""").isNotEmpty())
    }

    /** It fills its box, round corners or not: both ways of drawing it stretch it. */
    @Test
    fun aPictureWithAHeightIsStretched() {
        val halves = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED); for (x in 0 until 40) for (y in 10 until 20) setPixel(x, y, Color.BLUE) }
        for (corners in listOf("0", "50%")) {
            val v = buildCard(activity, """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}], "entity_picture": [{"width": "60px"}, {"height": "80px"}, {"border-radius": "$corners"}]}""", bitmap = halves)
            val pic = picture(v)
            val bmp = Bitmap.createBitmap(pic.width, pic.height, Bitmap.Config.ARGB_8888).also { pic.draw(Canvas(it)) }
            assertEquals("$corners: near its top", Color.RED, bmp.getPixel(bmp.width / 2, 3))
            assertEquals("$corners: over the middle", Color.RED, bmp.getPixel(bmp.width / 2, bmp.height / 2 - 4))
            assertEquals("$corners: under it", Color.BLUE, bmp.getPixel(bmp.width / 2, bmp.height / 2 + 4))
            assertEquals("$corners: near its foot", Color.BLUE, bmp.getPixel(bmp.width / 2, bmp.height - 4))
        }
    }

    @Test
    fun entityPictureFlexShrinkFollowsAutomaticMinimumSizeAndPercentRules() {
        // Gecko P1: natural 40x40, width 140px, cell 72x72 -> min-width: auto = 40 <= 72 -> shrinks to 72x72.
        val p1 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "140px"}]}""",
            bitmap = solidBitmap(40, 40, Color.RED),
        )
        assertEquals(72 to 72, picture(p1).let { it.width to it.height })

        // Gecko P2: natural 40x40, width 140px, padding 10px -> shrinks outer to 72x72 (content 52x52 + 20px pad).
        val p2 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "140px"}, {"padding": "10px"}]}""",
            bitmap = solidBitmap(40, 40, Color.RED),
        )
        assertEquals(72 to 72, picture(p2).let { it.width to it.height })

        // Gecko A8: natural 100x100, width 140px, cell 72x72 -> min-width: auto = 100 -> stops at 100x100.
        val a8 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "140px"}]}""",
            bitmap = solidBitmap(100, 100, Color.RED),
        )
        assertEquals(100 to 100, picture(a8).let { it.width to it.height })

        // Gecko P3: natural 200x100, width 140px -> min-width: auto = min(200, 140) = 140 -> stays 140x70.
        val p3 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "140px"}]}""",
            bitmap = solidBitmap(200, 100, Color.RED),
        )
        assertEquals(140 to 70, picture(p3).let { it.width to it.height })

        // Gecko P4 & P5: percentage width 150% has min-width: auto = 0 -> shrinks to 72x36 (and 72x46 with 10px pad).
        val p4 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "150%"}]}""",
            bitmap = solidBitmap(200, 100, Color.RED),
        )
        assertEquals(72 to 36, picture(p4).let { it.width to it.height })

        val p5 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "150%"}, {"padding": "10px"}]}""",
            bitmap = solidBitmap(200, 100, Color.RED),
        )
        assertEquals(72 to 46, picture(p5).let { it.width to it.height })

        // Gecko A9: fixed card height -> position: absolute -> no flex-shrink -> 140x140.
        val a9 = buildCard(
            activity,
            """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "116px"}],
                "img_cell": [{"width": "72px"}, {"height": "72px"}],
                "entity_picture": [{"width": "140px"}]}""",
            bitmap = solidBitmap(40, 40, Color.RED),
        )
        assertEquals(140 to 140, picture(a9).let { it.width to it.height })
    }

    // --- #5592: height / min-height / max-height on text parts, and position / insets on name, state, label ---

    @Test
    fun heightOnTextPartsMatchesGeckoUnitsPaddingMinMaxAndTopAlignment() {
        // Gecko B1: height: 60px -> box 60px tall, text gravity TOP (not vertically centered).
        val b1 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "TopText",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "60px"}]}""",
        )
        val n1 = text(b1, "TopText")
        assertEquals(60, n1.height)
        assertEquals(Gravity.TOP, n1.gravity and Gravity.VERTICAL_GRAVITY_MASK)

        // Gecko B3: height: 50% in a definite 80px grid row -> 40px tall, centered vertically in the row.
        val b3 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "HalfRow",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "grid": [{"grid-template-rows": "40px 80px"}],
                "name": [{"height": "50%"}]}""",
        )
        val n3 = text(b3, "HalfRow")
        assertEquals(40, n3.height)
        assertEquals(60, posIn(n3, b3).second)

        // Gecko B4: height: 2em at card's 1.2rem (16.8px) -> 34px (33.6 rounded).
        val b4 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "TwoEm",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "2em"}]}""",
        )
        assertEquals((2f * 16.8f).roundToInt(), text(b4, "TwoEm").height)

        // Gecko B5 & B17: content-box height + vertical padding -> 40 + 8*2 = 56 on name, 50 + 6*2 = 62 on custom field.
        val b5 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "PadName", "custom_fields": {"f": "PadField"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "grid": [{"grid-template-areas": "\"i\" \"n\" \"f\""}, {"grid-template-rows": "40px min-content min-content"}],
                "name": [{"height": "40px"}, {"padding": "8px 0"}],
                "custom_fields": {"f": [{"height": "50px"}, {"padding": "6px 0"}]}}""",
        )
        assertEquals(56, text(b5, "PadName").height)
        assertEquals(62, text(b5, "PadField").height)

        // Gecko C12 & C13: min-height wins over height; max-height caps height.
        val c12 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "MinWin", "show_label": true, "label": "MaxCap",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "40px"}, {"min-height": "60px"}],
                "label": [{"height": "60px"}, {"max-height": "30px"}]}""",
        )
        assertEquals(60, text(c12, "MinWin").height)
        assertEquals(30, text(c12, "MaxCap").height)

        // Gecko B18: height: auto leaves natural height and normal centering.
        val b18 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "AutoH",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "auto"}]}""",
        )
        val n18 = text(b18, "AutoH")
        assertTrue("auto height stays compact", n18.height in 14..28)
        assertEquals(Gravity.CENTER_VERTICAL, n18.gravity and Gravity.VERTICAL_GRAVITY_MASK)
    }

    @Test
    fun positionStaticRelativeAndAbsoluteOnNameStateAndLabelMatchGecko() {
        // Asymmetric card padding (20 10 0 30): card 200x120, grid [30..190, 20..120] (160x100).
        // Gecko B6: static ignores insets.
        val b6 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "Same",
                "styles": {"card": [{"padding": "10px"}, {"border": "none"}, {"height": "100px"}],
                "name": [{"position": "static"}, {"top": "20px"}, {"left": "30px"}]}""",
        )
        val staticPos = posIn(text(b6, "Same"), b6)

        // Gecko B7: relative shifts by (20, 10) from its normal grid placement.
        val b7 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "Same",
                "styles": {"card": [{"padding": "10px"}, {"border": "none"}, {"height": "100px"}],
                "name": [{"position": "relative"}, {"top": "10px"}, {"left": "20px"}]}""",
        )
        val relPos = posIn(text(b7, "Same"), b7)
        assertEquals(staticPos.first + 20, relPos.first)
        assertEquals(staticPos.second + 10, relPos.second)

        // Gecko C1, C2, C3: abs with no insets / top only / left only aligns missing axis inside #container [30..190, 20..120].
        val c1 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "AbsNone",
                "styles": {"card": [{"padding": "20px 10px 0 30px"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}]}""",
        )
        val n1 = text(c1, "AbsNone")
        val p1 = posIn(n1, c1)
        assertEquals(30 + ((160 - n1.width) / 2f).roundToInt(), p1.first)
        assertEquals(20 + (100 - n1.height) / 2, p1.second)

        val c2 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "AbsTop",
                "styles": {"card": [{"padding": "20px 10px 0 30px"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "4px"}]}""",
        )
        val n2 = text(c2, "AbsTop")
        assertEquals(30 + ((160 - n2.width) / 2f).roundToInt(), posIn(n2, c2).first)
        assertEquals(4, posIn(n2, c2).second)

        val c3 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "AbsLeft",
                "styles": {"card": [{"padding": "20px 10px 0 30px"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"left": "8px"}]}""",
        )
        val n3 = text(c3, "AbsLeft")
        assertEquals(8, posIn(n3, c3).first)
        assertEquals(20 + (100 - n3.height) / 2, posIn(n3, c3).second)

        // Gecko B12 & C7: left 10 + right 20 centers by default (justify-self: center), stretches with justify-self: stretch.
        val b12 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "CenterLR", "show_label": true, "label": "StretchLR",
                "styles": {"card": [{"padding": "20px 10px 0 30px"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}, {"top": "5px"}],
                "label": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}, {"top": "5px"}, {"justify-self": "stretch"}]}""",
        )
        val nc = text(b12, "CenterLR")
        assertEquals(10 + ((170 - nc.width) / 2f).roundToInt(), posIn(nc, b12).first)
        val ls = text(b12, "StretchLR")
        assertEquals(10, posIn(ls, b12).first)
        assertEquals(170, ls.width)

        // Gecko B13 & B19: abs height: 50% (of 120 = 60) and abs height: 40px + padding 6px 0 (= 52).
        val b13 = buildCard(
            activity,
            """"icon": "mdi:home", "name": "AbsHalf", "show_label": true, "label": "AbsPad",
                "styles": {"card": [{"padding": "10px"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "8px"}, {"height": "50%"}],
                "label": [{"position": "absolute"}, {"right": "8px"}, {"bottom": "6px"}, {"height": "40px"}, {"padding": "6px 0"}]}""",
        )
        val nh = text(b13, "AbsHalf")
        assertEquals(60, nh.height)
        assertEquals(8 to 4, posIn(nh, b13))
        val np = text(b13, "AbsPad")
        assertEquals(52, np.height)
        assertEquals(200 - 8 - np.width, posIn(np, b13).first)
        assertEquals(120 - 6 - 52, posIn(np, b13).second)
    }

    @Test
    fun absoluteOneInsetShrinkToFitBothInsetsMarginsAndStretchMatchFirefox162() {
        val long = "Very long wrapping text that exceeds one hundred fifty pixels easily"

        // Point 1 (Firefox 162 n1/n2/f3): wrapping text with left: 50px or right: 50px uses room = cardW - 50 = 150px.
        val wrapL = buildCard(
            activity,
            """"icon": "mdi:home", "name": "$long", "custom_fields": {"f": "$long"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "8px"}, {"left": "50px"}, {"white-space": "normal"}],
                "custom_fields": {"f": [{"position": "absolute"}, {"top": "8px"}, {"right": "50px"}, {"white-space": "normal"}]}}""",
        )
        // Two views share `long`; inspect name and field directly.
        val texts = all(wrapL).filterIsInstance<TextView>().filter { it.text.toString() == long }
        assertEquals(2, texts.size)
        assertEquals("left: 50px wrapping name width <= 150", 150, texts[0].width)
        assertEquals("left: 50px x", 50, posIn(texts[0], wrapL).first)
        assertEquals("right: 50px wrapping field width <= 150", 150, texts[1].width)
        assertEquals("right: 50px x", 0, posIn(texts[1], wrapL).first)

        // Point 1 (Firefox 162 P1_name_left50_long & P1_field_left50_long): nowrap has min-content == full line
        // (capped only by max-width: 100% on #name = 200; uncapped on custom_field).
        val nowrapL = buildCard(
            activity,
            """"icon": "mdi:home", "name": "$long", "custom_fields": {"f": "Another $long"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "8px"}, {"left": "50px"}],
                "custom_fields": {"f": [{"position": "absolute"}, {"top": "40px"}, {"left": "50px"}]}}""",
        )
        val nNowrap = text(nowrapL, long)
        val fNowrap = text(nowrapL, "Another $long")
        assertEquals("nowrap name capped by max-width: 100% = 200", 200, nNowrap.width)
        assertEquals(50, posIn(nNowrap, nowrapL).first)
        assertTrue("nowrap field without max-width keeps full line width > 200", fNowrap.width > 200)
        assertEquals(50, posIn(fNowrap, nowrapL).first)

        // Point 2 (Firefox 162 P2_name_tb_short vs P2_field_tb_short): both top+bottom centers #name (align-self: center)
        // and stretches custom_field (align-self: auto -> stretch, ignoring #container's align-items: center).
        val bothTB = buildCard(
            activity,
            """"icon": "mdi:home", "name": "NameTB", "custom_fields": {"f": "FieldTB"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}, {"left": "8px"}],
                "custom_fields": {"f": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}, {"right": "8px"}]}}""",
        )
        val nTB = text(bothTB, "NameTB")
        val fTB = text(bothTB, "FieldTB")
        assertTrue("name keeps content height < 40", nTB.height < 40)
        assertEquals("name centered in [10..100] with odd-up rounding", 10 + Math.floorDiv(90 - nTB.height + 1, 2), posIn(nTB, bothTB).second)
        assertEquals("field stretches to 120 - 10 - 20 = 90", 90, fTB.height)
        assertEquals(10, posIn(fTB, bothTB).second)
        assertEquals(Gravity.TOP, fTB.gravity and Gravity.VERTICAL_GRAVITY_MASK)

        // Point 3 (Firefox 162 P3_* & n6/f7): margins on absolute items offset x/y, reduce inset room, and center with auto.
        val absM = buildCard(
            activity,
            """"icon": "mdi:home", "name": "MarginTL", "show_label": true, "label": "MarginRB",
                "custom_fields": {"f1": "FixM", "f2": "AutoM"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "8px"}, {"margin": "10px 0 0 12px"}],
                "label": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "8px"}, {"margin": "0 12px 10px 0"}],
                "custom_fields": {
                    "f1": [{"position": "absolute"}, {"top": "4px"}, {"left": "10px"}, {"right": "20px"}, {"margin": "0 15px 0 5px"}],
                    "f2": [{"position": "absolute"}, {"top": "40px"}, {"left": "10px"}, {"right": "20px"}, {"width": "60px"}, {"margin": "0 auto"}]
                }}""",
        )
        assertEquals(20 to 14, posIn(text(absM, "MarginTL"), absM))
        val lRB = text(absM, "MarginRB")
        assertEquals(200 - 8 - 12 - lRB.width, posIn(lRB, absM).first)
        assertEquals(120 - 4 - 10 - lRB.height, posIn(lRB, absM).second)
        val f1 = text(absM, "FixM")
        assertEquals("left 10 + marginLeft 5", 15, posIn(f1, absM).first)
        assertEquals("200 - 10 - 20 - 5 - 15 = 150", 150, f1.width)
        val f2 = text(absM, "AutoM")
        assertEquals("60px centered in 170px at left 10 -> 65", 65, posIn(f2, absM).first)
        assertEquals(60, f2.width)

        // Point 4 (Firefox 162 P4): align-self: stretch (without height) puts text at Gravity.TOP.
        val stretch = buildCard(
            activity,
            """"icon": "mdi:home", "name": "Stretched",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                "grid": [{"grid-template-rows": "40px 80px"}],
                "name": [{"align-self": "stretch"}]}""",
        )
        val ns = text(stretch, "Stretched")
        assertEquals(80, ns.height)
        assertEquals(Gravity.TOP, ns.gravity and Gravity.VERTICAL_GRAVITY_MASK)

        // Point 5: a tall box keeps the name at the top and cuts the end of the visible text.
        val cutTall = buildCard(
            activity,
            """"icon": "mdi:home", "name": "$long",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "56px"}]}""",
        )
        val nCut = text(cutTall, long)
        assertEquals(56, nCut.height)
        assertEquals(Gravity.TOP, nCut.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        val shown = nCut.layout.text.toString().trimEnd('\uFEFF')
        assertTrue(shown, shown.startsWith("Very") && shown.endsWith("…"))
        assertEquals(long, nCut.text.toString())
    }

    @Test
    fun flexShrinkHeightAndPositionScaleAcrossAllFiveDensities() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val a = controller.get()
                val dp = a.resources.displayMetrics.density
                val wPx = (200 * dp).roundToInt()

                // #5605: in-flow icon shrinks to cell 72dp; pic 100dp natural stops at 100dp; abs icon keeps 140dp width & 72dp max-height.
                val flexCard = buildCard(
                    a,
                    """"icon": "mdi:stop", "show_name": false,
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                        "img_cell": [{"width": "72px"}, {"height": "72px"}],
                        "icon": [{"width": "140px"}, {"height": "140px"}]}""",
                    cardWidthPx = wPx,
                )
                val d72 = (72 * dp).roundToInt()
                val d140 = (140 * dp).roundToInt()
                assertEquals("${dpi}dpi in-flow icon shrinks to 72dp square", d72 to d72, icon(flexCard).let { it.width to it.height })

                val absCard = buildCard(
                    a,
                    """"icon": "mdi:stop", "show_name": false,
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "116px"}],
                        "img_cell": [{"width": "72px"}, {"height": "72px"}],
                        "icon": [{"width": "140px"}, {"height": "140px"}]}""",
                    cardWidthPx = wPx,
                )
                assertEquals("${dpi}dpi abs icon keeps 140dp width, clamps height to 72dp", d140 to d72, icon(absCard).let { it.width to it.height })

                val picCard = buildCard(
                    a,
                    """"show_name": false, "show_entity_picture": true, "entity_picture": "/local/a.png",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                        "img_cell": [{"width": "72px"}, {"height": "72px"}],
                        "entity_picture": [{"width": "140px"}]}""",
                    cardWidthPx = wPx,
                    bitmap = solidBitmap((100 * dp).roundToInt(), (100 * dp).roundToInt(), Color.RED, natW = 100, natH = 100),
                )
                val d100 = (100 * dp).roundToInt()
                assertEquals("${dpi}dpi pic stops at natural 100dp", d100 to d100, picture(picCard).let { it.width to it.height })

                // #5592: height + padding + absolute insets scale with dp.
                val posCard = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "Badge", "show_label": true, "label": "Tall",
                        "styles": {"card": [{"padding": "10px"}, {"border": "none"}, {"height": "120px"}],
                        "name": [{"position": "absolute"}, {"top": "6px"}, {"left": "12px"}, {"height": "30px"}, {"padding": "4px 0"}],
                        "label": [{"height": "40px"}, {"padding": "5px 0"}]}""",
                    cardWidthPx = wPx,
                )
                val badge = text(posCard, "Badge")
                assertEquals("${dpi}dpi abs top+left", (12 * dp).roundToInt() to (6 * dp).roundToInt(), posIn(badge, posCard))
                assertEquals("${dpi}dpi abs height+pad", (30 * dp).roundToInt() + 2 * (4 * dp).roundToInt(), badge.height)
                assertEquals("${dpi}dpi flow height+pad", (40 * dp).roundToInt() + 2 * (5 * dp).roundToInt(), text(posCard, "Tall").height)

                // Padded nowrap name/state/label: max-width: 100% is content-box (areaW + side paddings), overflowing into card padding.
                val padL = (12 * dp).roundToInt()
                val padR = (24 * dp).roundToInt() - padL
                val areaW = wPx - padL - padR
                val textPadX = (8 * dp).roundToInt()
                val paddedCard = buildCard(
                    a,
                    """"icon": "mdi:home",
                        "name": "Very long padded name that must fill content-box max-width",
                        "show_state": true, "state_display": "Very long padded state that must fill content-box max-width",
                        "show_label": true, "label": "Very long padded label that must fill content-box max-width",
                        "styles": {"card": [{"padding": "12px"}, {"border": "none"}],
                        "name": [{"height": "56px"}, {"padding": "6px 8px"}],
                        "state": [{"padding": "6px 8px"}],
                        "label": [{"padding": "6px 8px"}]}""",
                    cardWidthPx = wPx,
                )
                for ((tag, str) in listOf(
                    "name" to "Very long padded name that must fill content-box max-width",
                    "state" to "Very long padded state that must fill content-box max-width",
                    "label" to "Very long padded label that must fill content-box max-width",
                )) {
                    val tv = text(paddedCard, str)
                    assertEquals("${dpi}dpi padded $tag width = areaW + side paddings", areaW + 2 * textPadX, tv.width)
                    assertEquals("${dpi}dpi padded $tag centered symmetrically into card padding", padL - textPadX, posIn(tv, paddedCard).first)
                }

                // Wrapping or stretched padded text stays within areaW (no overflow into card padding).
                val wrapStretch = buildCard(
                    a,
                    """"icon": "mdi:home",
                        "name": "Very long wrapping padded name inside area width",
                        "show_label": true, "label": "Very long stretched padded label inside area width",
                        "styles": {"card": [{"padding": "12px"}, {"border": "none"}],
                        "name": [{"padding": "6px 8px"}, {"white-space": "normal"}],
                        "label": [{"padding": "6px 8px"}, {"justify-self": "stretch"}]}""",
                    cardWidthPx = wPx,
                )
                val wrapN = text(wrapStretch, "Very long wrapping padded name inside area width")
                val stretchL = text(wrapStretch, "Very long stretched padded label inside area width")
                assertEquals("${dpi}dpi wrapping padded name stays at areaW", areaW, wrapN.width)
                assertEquals("${dpi}dpi wrapping padded name x", padL, posIn(wrapN, wrapStretch).first)
                assertEquals("${dpi}dpi stretched padded label stays at areaW", areaW, stretchL.width)
                assertEquals("${dpi}dpi stretched padded label x", padL, posIn(stretchL, wrapStretch).first)
            }
        }
    }

    @Test
    fun secondReviewEdgeCasesAcrossAllFiveDensities() {
        // Checker parity for #5605 / #5592 (matches site/src/lib/vitroButtonCard.ts).
        fun compatReasons(raw: String): Set<String> = LinkedHashSet<String>().also { r ->
            ButtonCardCompat.check(JSONObject(raw), r, LinkedHashSet())
        }
        assertTrue(compatReasons("""{"type": "custom:button-card", "styles": {"icon": [{"flex-shrink": "0"}]}}""").isNotEmpty())
        assertTrue(compatReasons("""{"type": "custom:button-card", "styles": {"name": [{"height": "fit-content"}, {"top": "-8px"}]}}""").isEmpty())
        for (bad in listOf(
            """{"width": "-20px"}""", """{"height": "-10px"}""", """{"min-height": "-5px"}""", """{"max-height": "-5px"}""",
            """{"max-width": "auto"}""", """{"max-height": "auto"}""", """{"min-height": "fit-content"}""", """{"top": "fit-content"}""",
        )) {
            assertTrue("rejected to island: $bad", compatReasons("""{"type": "custom:button-card", "styles": {"name": [$bad]}}""").isNotEmpty())
        }

        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val a = controller.get()
                val dp = a.resources.displayMetrics.density
                val wPx = (200 * dp).roundToInt()
                fun px(css: Float) = (css * dp).roundToInt()

                // 1. Wrapping name with max-height starts at TOP and clips below (Firefox 162 p1: firstLineY=0, h=30).
                val c1 = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "Line one word word word word word word word word word",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                        "name": [{"white-space": "normal"}, {"max-height": "30px"}]}""",
                    cardWidthPx = wPx,
                )
                val p1 = text(c1, "Line one word word word word word word word word word")
                assertEquals("${dpi}dpi max-height", px(30f), p1.height)
                assertEquals("${dpi}dpi max-height gravity TOP", Gravity.TOP, p1.gravity and Gravity.VERTICAL_GRAVITY_MASK)

                // 2. Non-% min-height lifts an fr row's minimum (Firefox 162 p2a: y=0, h=100; p2_pct: y=-15, h=90).
                val c2 = buildCard(
                    a,
                    """"show_icon": false, "name": "TallMinH",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "60px"}],
                        "name": [{"min-height": "100px"}]}""",
                    cardWidthPx = wPx,
                )
                val p2 = text(c2, "TallMinH")
                assertEquals("${dpi}dpi min-height row grows to 100", px(100f), p2.height)
                assertEquals("${dpi}dpi min-height y=0 (not -20)", 0, posIn(p2, c2).second)
                val c2Pct = buildCard(
                    a,
                    """"show_icon": false, "name": "PctMinH",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "60px"}],
                        "name": [{"min-height": "150%"}]}""",
                    cardWidthPx = wPx,
                )
                val p2Pct = text(c2Pct, "PctMinH")
                assertEquals("${dpi}dpi % min-height height", (px(60f) * 1.5f).roundToInt(), p2Pct.height)
                assertTrue("${dpi}dpi % min-height stays centered at -15", kotlin.math.abs(posIn(p2Pct, c2Pct).second - (px(60f) - p2Pct.height) / 2) <= 1)

                // 3. Abs wrapping text widened by min-width re-measures its height at the wider width (Firefox 162 p3: 200x46 -> 300x23).
                val wrapStr = "This wraps at two hundred px"
                val c3 = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "$wrapStr", "show_label": true, "label": "$wrapStr",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                        "name": [{"position": "absolute"}, {"top": "0"}, {"left": "0"}, {"white-space": "normal"}],
                        "label": [{"position": "absolute"}, {"top": "60px"}, {"left": "0"}, {"white-space": "normal"}, {"min-width": "300px"}]}""",
                    cardWidthPx = wPx,
                )
                val pair3 = all(c3).filterIsInstance<TextView>().filter { it.text.toString() == wrapStr }
                assertEquals(2, pair3.size)
                assertEquals("${dpi}dpi min-width 300", px(300f), pair3[1].width)
                assertTrue("${dpi}dpi widened text has fewer lines/shorter height (${pair3[1].height} < ${pair3[0].height})", pair3[1].height < pair3[0].height)

                // 4. Both insets overflow clamps inside containing block, start edge wins when wider than card (Firefox 162 p4_*).
                val longStr = "Very very very very very long nowrap text exceeding card"
                val c4 = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "$longStr", "show_label": true, "label": "TallTB",
                        "custom_fields": {"a180": "180", "a160": "160", "end180": "end"},
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                        "name": [{"position": "absolute"}, {"top": "0"}, {"left": "30px"}, {"right": "10px"}],
                        "label": [{"position": "absolute"}, {"left": "0"}, {"top": "40px"}, {"bottom": "10px"}, {"height": "100px"}],
                        "custom_fields": {
                            "a180": [{"position": "absolute"}, {"top": "25px"}, {"left": "40px"}, {"right": "10px"}, {"width": "180px"}, {"justify-self": "center"}],
                            "a160": [{"position": "absolute"}, {"top": "50px"}, {"left": "40px"}, {"right": "10px"}, {"width": "160px"}, {"justify-self": "center"}],
                            "end180": [{"position": "absolute"}, {"top": "75px"}, {"left": "10px"}, {"right": "40px"}, {"width": "180px"}, {"justify-self": "end"}]
                        }}""",
                    cardWidthPx = wPx,
                )
                assertEquals("${dpi}dpi l30 r10 w=cardW -> x=0", 0, posIn(text(c4, longStr), c4).first)
                assertTrue("${dpi}dpi l40 r10 w=180 -> x=20", kotlin.math.abs(posIn(text(c4, "180"), c4).first - px(20f)) <= 1)
                assertTrue("${dpi}dpi l40 r10 w=160 -> x=35", kotlin.math.abs(posIn(text(c4, "160"), c4).first - px(35f)) <= 1)
                assertEquals("${dpi}dpi l10 r40 end w=180 -> x=0", 0, posIn(text(c4, "end"), c4).first)
                assertTrue("${dpi}dpi t40 b10 h=100 -> y=20", kotlin.math.abs(posIn(text(c4, "TallTB"), c4).second - px(20f)) <= 1)

                // 5 & 6. width: fit-content and height: fit-content keep content size instead of stretching (Firefox 162 p5/p6).
                val c56 = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "FitHFlow", "show_label": true, "label": "StrHFlow",
                        "custom_fields": {"fw": "FitW", "fh": "FitHAbs"},
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'n' 'l'"}, {"grid-template-rows": "60px 60px"}],
                        "name": [{"align-self": "stretch"}, {"height": "fit-content"}],
                        "label": [{"align-self": "stretch"}],
                        "custom_fields": {
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "10px"}, {"right": "20px"}, {"width": "fit-content"}],
                            "fh": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}, {"left": "0"}, {"height": "fit-content"}]
                        }}""",
                    cardWidthPx = wPx,
                )
                val fitFlow = text(c56, "FitHFlow")
                val strFlow = text(c56, "StrHFlow")
                assertTrue("${dpi}dpi flow height: fit-content < 60", fitFlow.height < px(40f))
                assertEquals("${dpi}dpi flow height: fit-content y=0", 0, posIn(fitFlow, c56).second)
                // At 420 dpi the two 60 px rows share 315 device px. The second runs from 158 to 315.
                val stretchTop = posIn(strFlow, c56).second
                assertEquals("${dpi}dpi flow stretch top", px(60f), stretchTop)
                assertEquals("${dpi}dpi flow stretch bottom", px(120f), stretchTop + strFlow.height)
                val fitW = text(c56, "FitW")
                assertTrue("${dpi}dpi abs width: fit-content < 120", fitW.width < px(120f))
                assertEquals("${dpi}dpi abs width: fit-content x=10", px(10f), posIn(fitW, c56).first)
                val fitHAbs = text(c56, "FitHAbs")
                assertTrue("${dpi}dpi abs height: fit-content < 40", fitHAbs.height < px(40f))
                assertEquals("${dpi}dpi abs height: fit-content y=10", px(10f), posIn(fitHAbs, c56).second)

                // 7 & 8. Invalid after var() (IACVT, Firefox 162): max-width unsets to `none` (> cardW), not sheet 100%; negative sizing props unset to auto/none.
                val c78 = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "$longStr", "show_state": true, "state_display": "State $longStr", "show_label": true, "label": "NegAll",
                        "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"height": "120px"}],
                        "name": [{"max-width": "var(--mw, auto)"}],
                        "state": [{"max-width": "var(--xw, -10px)"}],
                        "label": [{"width": "var(--w, -20px)"}, {"height": "var(--h, -10px)"}, {"min-width": "var(--nw, -10px)"}, {"max-width": "var(--xw, -10px)"}, {"min-height": "var(--nh, -5px)"}, {"max-height": "var(--xh, -5px)"}]}""",
                    cardWidthPx = wPx,
                )
                assertTrue("${dpi}dpi max-width: var(--mw, auto) IACVT -> none (> wPx)", text(c78, longStr).width > wPx)
                assertTrue("${dpi}dpi max-width: var(--xw, -10px) IACVT -> none (> wPx)", text(c78, "State $longStr").width > wPx)
                val neg = text(c78, "NegAll")
                assertTrue("${dpi}dpi negative dimensions ignored (w=${neg.width}, h=${neg.height})", neg.width > px(20f) && neg.height > px(10f))
            }
        }
    }

    @Test
    fun absoluteStaticPositionMatchesFirefox162AcrossAllFiveDensities() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val a = controller.get()
                val dp = a.resources.displayMetrics.density
                val wPx = (200 * dp).roundToInt()
                val hPx = (140 * dp).roundToInt()
                fun px(css: Float) = (css * dp).roundToInt()
                fun near(msg: String, want: Int, got: Int) = assertTrue("$msg: want $want ±1, got $got", kotlin.math.abs(want - got) <= 1)
                // Asymmetric card padding: top=20, right=10, bottom=12, left=30 -> #container inside card is (30, 20, 160x108).
                val padCard = """{"padding": "20px 10px 12px 30px"}, {"border": "none"}, {"height": "140px"}"""
                val cL = px(30f); val cT = px(20f)
                val cW = wPx - cL - (px(40f) - cL)
                val cH = hPx - cT - (px(32f) - cT)

                // A: all four insets missing on field, name, state, label (default align-items: center, justify-items: normal).
                val allMissing = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "NN", "show_state": true, "state_display": "SS", "show_label": true, "label": "LL",
                        "custom_fields": {"f": "FF"},
                        "styles": {"card": [$padCard],
                        "name": [{"position": "absolute"}], "state": [{"position": "absolute"}], "label": [{"position": "absolute"}],
                        "custom_fields": {"f": [{"position": "absolute"}]}}""",
                    cardWidthPx = wPx,
                )
                val aF = text(allMissing, "FF")
                near("${dpi}dpi all-missing field x=contX", cL, posIn(aF, allMissing).first)
                near("${dpi}dpi all-missing field y=center", cT + Math.floorDiv(cH - aF.height + 1, 2), posIn(aF, allMissing).second)
                for (s in listOf("NN", "SS", "LL")) {
                    val tv = text(allMissing, s)
                    near("${dpi}dpi all-missing $s x=center", cL + ((cW - tv.width) / 2f).roundToInt(), posIn(tv, allMissing).first)
                    near("${dpi}dpi all-missing $s y=center", cT + Math.floorDiv(cH - tv.height + 1, 2), posIn(tv, allMissing).second)
                }

                // B: only left / only right / both left+right (no top/bottom) -> vertical stays at static center.
                val horizOnly = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "NL", "show_state": true, "state_display": "SR", "show_label": true, "label": "LLR",
                        "custom_fields": {"fl": "FL", "fr": "FR", "flr": "FLR"},
                        "styles": {"card": [$padCard],
                        "name": [{"position": "absolute"}, {"left": "8px"}],
                        "state": [{"position": "absolute"}, {"right": "12px"}],
                        "label": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}],
                        "custom_fields": {
                            "fl": [{"position": "absolute"}, {"left": "8px"}],
                            "fr": [{"position": "absolute"}, {"right": "12px"}],
                            "flr": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}]
                        }}""",
                    cardWidthPx = wPx,
                )
                for ((s, wantX) in listOf(
                    "FL" to px(8f),
                    "NL" to px(8f),
                    "FR" to wPx - px(12f) - text(horizOnly, "FR").width,
                    "SR" to wPx - px(12f) - text(horizOnly, "SR").width,
                    "FLR" to px(10f),
                    "LLR" to px(10f) + ((wPx - px(10f) - px(20f) - text(horizOnly, "LLR").width) / 2f).roundToInt(),
                )) {
                    val tv = text(horizOnly, s)
                    near("${dpi}dpi horiz-only $s x", wantX, posIn(tv, horizOnly).first)
                    near("${dpi}dpi horiz-only $s y=center", cT + Math.floorDiv(cH - tv.height + 1, 2), posIn(tv, horizOnly).second)
                }
                near("${dpi}dpi horiz-only FLR stretched width", wPx - px(10f) - px(20f), text(horizOnly, "FLR").width)

                // C: only top / only bottom / both top+bottom (no left/right) -> horizontal stays at static position.
                val vertOnly = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "NT", "show_state": true, "state_display": "SB", "show_label": true, "label": "LTB",
                        "custom_fields": {"ft": "FT", "fb": "FB", "ftb": "FTB"},
                        "styles": {"card": [$padCard],
                        "name": [{"position": "absolute"}, {"top": "6px"}],
                        "state": [{"position": "absolute"}, {"bottom": "8px"}],
                        "label": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}],
                        "custom_fields": {
                            "ft": [{"position": "absolute"}, {"top": "6px"}],
                            "fb": [{"position": "absolute"}, {"bottom": "8px"}],
                            "ftb": [{"position": "absolute"}, {"top": "10px"}, {"bottom": "20px"}]
                        }}""",
                    cardWidthPx = wPx,
                )
                for ((s, wantY, isField) in listOf(
                    Triple("FT", px(6f), true),
                    Triple("FB", hPx - px(8f) - text(vertOnly, "FB").height, true),
                    Triple("FTB", px(10f), true),
                    Triple("NT", px(6f), false),
                    Triple("SB", hPx - px(8f) - text(vertOnly, "SB").height, false),
                    Triple("LTB", px(10f) + Math.floorDiv(hPx - px(10f) - px(20f) - text(vertOnly, "LTB").height + 1, 2), false),
                )) {
                    val tv = text(vertOnly, s)
                    val wantX = if (isField) cL else cL + ((cW - tv.width) / 2f).roundToInt()
                    near("${dpi}dpi vert-only $s x", wantX, posIn(tv, vertOnly).first)
                    near("${dpi}dpi vert-only $s y", wantY, posIn(tv, vertOnly).second)
                }
                near("${dpi}dpi vert-only FTB stretched height", hPx - px(10f) - px(20f), text(vertOnly, "FTB").height)

                // D/E/F: align-items / justify-items + align-self / justify-self variants (no insets); stretch stays content-sized.
                val alignVariants = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "NDef",
                        "custom_fields": {"def": "Def", "end": "End", "ctr": "Ctr", "str": "Str"},
                        "styles": {"card": [$padCard],
                        "grid": [{"align-items": "start"}, {"justify-items": "start"}],
                        "name": [{"position": "absolute"}],
                        "custom_fields": {
                            "def": [{"position": "absolute"}],
                            "end": [{"position": "absolute"}, {"align-self": "end"}, {"justify-self": "end"}],
                            "ctr": [{"position": "absolute"}, {"align-self": "center"}, {"justify-self": "center"}],
                            "str": [{"position": "absolute"}, {"align-self": "stretch"}, {"justify-self": "stretch"}]
                        }}""",
                    cardWidthPx = wPx,
                )
                val vDef = text(alignVariants, "Def")
                near("${dpi}dpi align start x,y", cL, posIn(vDef, alignVariants).first)
                near("${dpi}dpi align start y", cT, posIn(vDef, alignVariants).second)
                val vEnd = text(alignVariants, "End")
                near("${dpi}dpi align end x", cL + cW - vEnd.width, posIn(vEnd, alignVariants).first)
                near("${dpi}dpi align end y", cT + cH - vEnd.height, posIn(vEnd, alignVariants).second)
                val vCtr = text(alignVariants, "Ctr")
                near("${dpi}dpi align center x", cL + ((cW - vCtr.width) / 2f).roundToInt(), posIn(vCtr, alignVariants).first)
                near("${dpi}dpi align center y", cT + Math.floorDiv(cH - vCtr.height + 1, 2), posIn(vCtr, alignVariants).second)
                val vStr = text(alignVariants, "Str")
                assertTrue("${dpi}dpi static stretch keeps content size", vStr.width < px(60f) && vStr.height < px(40f))
                near("${dpi}dpi static stretch x=start", cL, posIn(vStr, alignVariants).first)
                near("${dpi}dpi static stretch y=start", cT, posIn(vStr, alignVariants).second)
                val vN = text(alignVariants, "NDef")
                near("${dpi}dpi name keeps own center over grid start x", cL + ((cW - vN.width) / 2f).roundToInt(), posIn(vN, alignVariants).first)
                near("${dpi}dpi name keeps own center over grid start y", cT + Math.floorDiv(cH - vN.height + 1, 2), posIn(vN, alignVariants).second)

                // Grid align-items/justify-items: end inherited by field with auto self-alignment.
                val gridEnd = buildCard(
                    a,
                    """"icon": "mdi:home", "show_name": false, "custom_fields": {"f": "GE"},
                        "styles": {"card": [$padCard],
                        "grid": [{"align-items": "end"}, {"justify-items": "end"}],
                        "custom_fields": {"f": [{"position": "absolute"}]}}""",
                    cardWidthPx = wPx,
                )
                val vGE = text(gridEnd, "GE")
                near("${dpi}dpi grid end x", cL + cW - vGE.width, posIn(vGE, gridEnd).first)
                near("${dpi}dpi grid end y", cT + cH - vGE.height, posIn(vGE, gridEnd).second)

                // G & H: 2-column grid uses #container (not grid cell), and static wrapping text uses cardW - cardLeft (170px).
                val twoColAndWrap = buildCard(
                    a,
                    """"icon": "mdi:home", "name": "G2N", "show_label": true, "label": "G2L",
                        "custom_fields": {"w": "Very long wrapping static field text exceeding width"},
                        "styles": {"card": [$padCard],
                        "grid": [{"grid-template-areas": "'i n' 's l'"}, {"grid-template-columns": "40% 1fr"}, {"grid-template-rows": "1fr 1fr"}],
                        "name": [{"position": "absolute"}],
                        "label": [{"position": "absolute"}],
                        "custom_fields": {"w": [{"position": "absolute"}, {"white-space": "normal"}]}}""",
                    cardWidthPx = wPx,
                )
                for (s in listOf("G2N", "G2L")) {
                    val tv = text(twoColAndWrap, s)
                    near("${dpi}dpi 2col $s centered in #container x", cL + ((cW - tv.width) / 2f).roundToInt(), posIn(tv, twoColAndWrap).first)
                    near("${dpi}dpi 2col $s centered in #container y", cT + Math.floorDiv(cH - tv.height + 1, 2), posIn(tv, twoColAndWrap).second)
                }
                val vWrap = text(twoColAndWrap, "Very long wrapping static field text exceeding width")
                near("${dpi}dpi static wrapping field w = cardW - cardLeft", wPx - cL, vWrap.width)
                near("${dpi}dpi static wrapping field x = cardLeft", cL, posIn(vWrap, twoColAndWrap).first)
            }
        }
    }

    @Test
    fun cutTextInTallBoxKeepsTopGravityAndPageStart() {
        val longName = "Very long cut text that definitely overflows a two hundred pixel card"
        val card = buildCard(
            activity,
            """"show_icon": false, "name": "$longName",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"height": "56px"}]}""",
            cardWidthPx = 200,
        )
        val n = text(card, longName)
        assertEquals(56, n.height)
        assertEquals("cut text with height keeps TOP vertical gravity", Gravity.TOP, n.gravity and Gravity.VERTICAL_GRAVITY_MASK)
        assertEquals("cut text in LTR aligns LEFT", Gravity.LEFT, n.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun autoColumnsWithPercentPaddingKeepSameWidthsOnSecondMeasure() {
        val card = buildCard(
            activity,
            """"show_icon": false, "show_name": false,
                "custom_fields": {"a": "First", "b": "Second"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "grid": [{"grid-template-areas": "\"a b\""}, {"grid-template-columns": "auto auto"}],
                "custom_fields": {"a": [{"width": "150px"}, {"padding": "0 10%"}], "b": [{"width": "60px"}]}}""",
            cardWidthPx = 200,
        )
        val a = text(card, "First")
        val b = text(card, "Second")
        val firstPass = listOf(a.left, a.width, b.left, b.width)
        card.requestLayout()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val secondPass = listOf(a.left, a.width, b.left, b.width)
        assertEquals("second measure keeps identical auto columns despite % side padding", firstPass, secondPass)
    }

    @Test
    fun exactHeightReturnsNaNWhenLineHeightIsUnderOnePx() {
        val subPx = buildCard(
            activity,
            """"show_icon": false, "name": "Tiny",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"line-height": "0.4px"}]}""",
            cardWidthPx = 200,
        )
        assertTrue("sub-1px line-height reports unknown (NaN) exact height", subPx.exactHeightPx.isNaN())

        val wholePx = buildCard(
            activity,
            """"show_icon": false, "name": "Normal",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"line-height": "20px"}]}""",
            cardWidthPx = 200,
        )
        assertEquals(20f, wholePx.exactHeightPx, 0.01f)
    }

    @Test
    fun lineHeightInitialResetsToNormalInsteadOfInheritingCard() {
        val ref = buildCard(
            activity,
            """"show_icon": false, "name": "Ref",
                "styles": {"card": [{"padding": "0"}, {"border": "none"}],
                "name": [{"line-height": "normal"}]}""",
            cardWidthPx = 200,
        )
        val card = buildCard(
            activity,
            """"show_icon": false, "name": "Init", "show_label": true, "label": "Unset",
                "custom_fields": {"inh": "Inherit"},
                "styles": {"card": [{"padding": "0"}, {"border": "none"}, {"line-height": "40px"}],
                "grid": [{"grid-template-areas": "\"n\" \"inh\" \"l\""}],
                "name": [{"line-height": "initial"}],
                "custom_fields": {"inh": [{"line-height": "inherit"}]},
                "label": [{"line-height": "unset"}]}""",
            cardWidthPx = 200,
        )
        val initName = text(card, "Init")
        val inheritField = text(card, "Inherit")
        val unsetLabel = text(card, "Unset")
        assertEquals("line-height: initial uses normal, not card's 40px", text(ref, "Ref").height, initName.height)
        assertTrue("initial height is noticeably smaller than 40px", initName.height < 35)
        assertEquals("line-height: inherit keeps card's 40px", 40, inheritField.height)
        assertEquals("line-height: unset keeps card's 40px", 40, unsetLabel.height)
    }

    @Test
    fun renderPreviewPicturesWhenRequested() {
        val dir = System.getProperty("vitro.mockupDir")?.let(::File) ?: return
        dir.mkdirs()
        RuntimeEnvironment.setQualifiers("w960dp-h800dp-160dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val a = controller.get()
            MdiIcons.init(a)
            MdiIcons.catalogSize()
            val dp = a.resources.displayMetrics.density
            val cardW = (200 * dp).roundToInt()
            val gap = (10 * dp).roundToInt()
            fun sampleBmp(natW: Int, natH: Int): Bitmap {
                val sW = (natW * dp).roundToInt()
                val sH = (natH * dp).roundToInt()
                return Bitmap.createBitmap(sW, sH, Bitmap.Config.ARGB_8888).apply {
                    val c = Canvas(this)
                    c.drawColor(Color.rgb(36, 99, 166))
                    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    p.color = Color.rgb(245, 180, 65)
                    c.drawCircle(sW * 0.5f, sH * 0.5f, minOf(sW, sH) * 0.28f, p)
                    VitroImageCache.recordNaturalSize(this, natW, natH)
                }
            }
            val flexCases = listOf(
                """"name": "In-flow shrink", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}],
                    "img_cell": [{"width": "72px"}, {"height": "72px"}, {"background-color": "#244669"}],
                    "icon": [{"width": "140px"}, {"height": "140px"}, {"color": "#58c0de"}]}""" to null,
                """"name": "Abs max-h 100%", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "132px"}],
                    "img_cell": [{"width": "72px"}, {"height": "72px"}, {"background-color": "#244669"}],
                    "icon": [{"width": "140px"}, {"height": "140px"}, {"color": "#58c0de"}]}""" to null,
                """"name": "Abs max-h none", "icon": "mdi:stop",
                    "styles": {"card": [{"padding": "12px"}, {"height": "132px"}],
                    "img_cell": [{"width": "48px"}, {"height": "48px"}, {"background-color": "#244669"}, {"overflow": "visible"}],
                    "icon": [{"width": "96px"}, {"height": "96px"}, {"max-height": "none"}, {"color": "#58c0de"}]}""" to null,
                """"name": "Pic 150% shrink", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}],
                    "img_cell": [{"width": "72px"}, {"height": "72px"}, {"background-color": "#426842"}],
                    "entity_picture": [{"width": "150%"}]}""" to (200 to 100),
                """"name": "Pic padded 150%", "show_entity_picture": true, "entity_picture": "/local/a.png",
                    "styles": {"card": [{"padding": "12px"}],
                    "img_cell": [{"width": "72px"}, {"height": "72px"}, {"background-color": "#426842"}],
                    "entity_picture": [{"width": "150%"}, {"padding": "10px"}]}""" to (200 to 100),
            )
            val layoutCases = listOf(
                """"name": "Very long cut text in tall 56px box", "icon": "mdi:home",
                    "styles": {"card": [{"padding": "12px"}],
                    "name": [{"height": "56px"}, {"background-color": "#244669"}, {"padding": "6px 8px"}]}""" to null,
                """"name": "Very long wrapping text at left 50px", "icon": "mdi:home",
                    "styles": {"card": [{"padding": "12px"}, {"height": "132px"}],
                    "name": [{"position": "absolute"}, {"top": "8px"}, {"left": "50px"}, {"white-space": "normal"}, {"background-color": "#244669"}]}""" to null,
                """"name": "Centered LR", "icon": "mdi:home", "custom_fields": {"f": "Stretched LR"},
                    "styles": {"card": [{"padding": "12px"}, {"height": "132px"}],
                    "name": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}, {"top": "8px"}, {"background-color": "#244669"}],
                    "custom_fields": {"f": [{"position": "absolute"}, {"left": "10px"}, {"right": "20px"}, {"bottom": "8px"}, {"background-color": "#426842"}]}}""" to null,
                """"name": "Margin TL", "icon": "mdi:home", "show_label": true, "label": "Bottom-right",
                    "styles": {"card": [{"padding": "12px"}, {"height": "132px"}],
                    "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "8px"}, {"margin": "8px 0 0 12px"}, {"background-color": "#244669"}, {"padding": "2px 6px"}],
                    "label": [{"position": "absolute"}, {"bottom": "8px"}, {"right": "10px"}, {"background-color": "#426842"}, {"padding": "2px 6px"}]}""" to null,
                """"name": "Stretched row", "icon": "mdi:home",
                    "styles": {"card": [{"padding": "0"}, {"height": "132px"}],
                    "grid": [{"grid-template-rows": "52px 80px"}],
                    "name": [{"align-self": "stretch"}, {"background-color": "#244669"}]}""" to null,
            )
            fun renderColumn(items: List<Pair<String, Pair<Int, Int>?>>, name: String) {
                val theme = testTheme(dark = true)
                val col = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(gap, gap, gap, gap)
                    setBackgroundColor(Color.rgb(20, 22, 26))
                }
                for ((opts, picNat) in items) {
                    val json = """{"type": "custom:button-card", $opts}"""
                    val card = CustomButtonCardView(testContext(a, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    if (picNat != null) picture(card).setImageBitmap(sampleBmp(picNat.first, picNat.second))
                    col.addView(card, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                }
                a.setContentView(col)
                idleMainLooper()
                val totalW = cardW + 2 * gap
                col.measure(View.MeasureSpec.makeMeasureSpec(totalW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.AT_MOST))
                col.layout(0, 0, totalW, col.measuredHeight)
                val out = Bitmap.createBitmap(col.width.coerceAtLeast(1), col.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                col.draw(Canvas(out))
                File(dir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            renderColumn(flexCases, "vitro-flex-5605")
            renderColumn(layoutCases, "vitro-layout-5592")
        }
    }
}
