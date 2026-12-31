/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomCoverCardView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MushroomNumberCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/** Mushroom 5.3.0's colors from a theme (`utils/theme.ts`), its text while a slider moves, and its template card's text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class MushroomLooksTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun put(id: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "It") + attributes))
        idleMainLooper()
    }

    private fun <V : View> card(json: String, vars: String = "{}", build: (VitroCardContext, CardConfig) -> V): V {
        val theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("""{"themes": {"t": $vars}}""")), true, "t")
        val view = build(testContext(activity, store, theme), LovelaceParser.parseCard(JSONObject(json)))
        idleMainLooper()
        lay(view)
        return view
    }

    private fun lay(view: View) {
        view.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())
    private fun View.texts() = all().filterIsInstance<TextView>().map { it.text.toString() }
    private fun View.iconColor() = all().filterIsInstance<MdiIconView>().first().tintColor
    private fun View.slider() = all().filterIsInstance<HaHorizontalSliderView>().first()
    private fun HaHorizontalSliderView.color() = javaClass.getDeclaredField("targetColor").apply { isAccessible = true }.getInt(this)

    @Test fun theStatesColorsAreTheThemes() {
        val red = Color.rgb(200, 10, 20)
        put("cover.a", "open", "supported_features" to 15, "current_position" to 40)
        put("fan.a", "on", "supported_features" to 1, "percentage" to 40)
        put("vacuum.a", "cleaning", "supported_features" to 8)
        put("number.a", "4", "min" to 0, "max" to 10, "step" to 1)
        put("select.a", "Eco", "options" to listOf("Eco", "Away"))
        put("switch.a", "on")
        fun check(type: String, id: String, names: List<String>, options: String = "", build: (VitroCardContext, CardConfig) -> View) {
            for (name in names) {
                val view = card("""{"type": "custom:mushroom-$type-card", "entity": "$id"$options}""", """{"mush-rgb-$name": "200, 10, 20"}""", build)
                assertEquals("$type, $name", red, view.iconColor())
                if (view.all().any { it is HaHorizontalSliderView }) assertEquals("$type's slider, $name", red, view.slider().color())
            }
        }
        check("cover", "cover.a", listOf("state-cover-open", "blue"), """, "show_position_control": true""", ::MushroomCoverCardView)
        check("cover", "cover.a", listOf("state-cover-open", "blue")) { c, k -> TileCardView(c, k) }
        check("fan", "fan.a", listOf("state-fan", "green"), """, "show_percentage_control": true""", ::MushroomFanCardView)
        check("fan", "fan.a", listOf("state-fan", "green")) { c, k -> TileCardView(c, k) }
        check("vacuum", "vacuum.a", listOf("state-vacuum", "teal"), build = ::MushroomVacuumCardView)
        check("number", "number.a", listOf("state-number", "blue"), build = ::MushroomNumberCardView)
        check("select", "select.a", listOf("state-entity", "blue"), build = ::MushroomSelectCardView)
        check("entity", "switch.a", listOf("state-entity", "blue")) { c, k -> TileCardView(c, k) }
        assertEquals("Mushroom's own", Color.rgb(0, 150, 136), card("""{"type": "custom:mushroom-vacuum-card", "entity": "vacuum.a"}""", build = ::MushroomVacuumCardView).iconColor())
    }

    /** `getStateColor`: a closed cover's slider and icon are in its closed color (`renderIcon` disables it only while unavailable). */
    @Test fun aClosedCoverHasItsOwnColor() {
        put("cover.a", "closed", "supported_features" to 15, "current_position" to 0)
        val view = card("""{"type": "custom:mushroom-cover-card", "entity": "cover.a", "show_position_control": true}""",
            """{"mush-rgb-state-cover-closed": "1, 2, 3", "mush-rgb-disabled": "9, 9, 9"}""", ::MushroomCoverCardView)
        assertEquals(Color.rgb(1, 2, 3), view.slider().inactiveColor)
        assertEquals(Color.rgb(1, 2, 3), view.iconColor())
        put("cover.a", "unavailable", "supported_features" to 15)
        assertEquals(Color.rgb(9, 9, 9), view.slider().inactiveColor)
        assertEquals(Color.rgb(9, 9, 9), view.iconColor())
    }

    /** `current-change`: the state text is the value under the finger, and the entity's again when nothing is sent. */
    @Test fun theTextFollowsTheFinger() {
        put("light.a", "on", "supported_color_modes" to listOf("brightness"), "brightness" to 51)
        put("fan.a", "on", "supported_features" to 1, "percentage" to 20, "percentage_step" to 20.0)
        put("cover.a", "open", "supported_features" to 4, "current_position" to 20)
        put("number.a", "2", "min" to 0, "max" to 10, "step" to 2)
        put("media_player.a", "playing", "supported_features" to 4, "volume_level" to 0.2)
        fun check(type: String, id: String, options: String, before: String, during: String, build: (VitroCardContext, CardConfig) -> View) {
            val view = card("""{"type": "custom:mushroom-$type-card", "entity": "$id"$options}""", build = build)
            assertTrue("$type: ${view.texts()}", before in view.texts())
            val slider = view.slider()
            fun touch(action: Int, x: Float) = MotionEvent.obtain(0, 20, action, x, 5f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
            touch(MotionEvent.ACTION_DOWN, 0f)
            touch(MotionEvent.ACTION_MOVE, slider.width * 0.6f)
            assertTrue("$type, sliding: ${view.texts()}", during in view.texts())
            touch(MotionEvent.ACTION_CANCEL, slider.width * 0.6f)
            assertTrue("$type, let go: ${view.texts()}", before in view.texts())
        }
        check("light", "light.a", """, "show_brightness_control": true""", "20%", "60%", ::MushroomLightCardView)
        check("fan", "fan.a", """, "show_percentage_control": true""", "20%", "60%", ::MushroomFanCardView)
        check("cover", "cover.a", """, "show_position_control": true""", "Open ⸱ 20%", "Open ⸱ 60%", ::MushroomCoverCardView)
        check("number", "number.a", "", "2", "6", ::MushroomNumberCardView)
        check("media-player", "media_player.a", """, "volume_controls": ["volume_set"], "show_volume_level": true""", "Playing ⸱ 20%", "Playing ⸱ 60%", ::MushroomMediaPlayerCardView)
    }

    private fun template(options: String) = card("""{"type": "custom:mushroom-template-card", "icon": "mdi:sofa"$options}""") { c, k -> TileCardView(c, k) }

    /** `migrateTemplateCardConfig`: `color == null`. */
    @Test fun aBlankColorLeavesTheIconColor() {
        fun color(options: String) = template(options).mushroom!!.iconColor
        val red = color(""", "color": "red"""")
        assertEquals(red, color(""", "icon_color": "red""""))
        assertEquals("blank", red, color(""", "color": null, "icon_color": "red""""))
        assertEquals("the color first", red, color(""", "color": "red", "icon_color": "blue""""))
        assertEquals("an empty one is a color", color(""), color(""", "color": "", "icon_color": "red""""))
    }

    /** `.content:has(.multiline)`: 10 px above and below. */
    @Test fun aCardOfManyLinesHasRoomAroundThem() {
        fun height(secondary: String) = template(""", "primary": "Bins", "secondary": "$secondary", "multiline_secondary": true""").height
        val one = height("a")
        // 10 + 22.4 + 14.4 + 10, over the 56 px at least.
        assertEquals("one line", 56.8f, one.toFloat(), 1f)
        // 10 + 22.4 + 4 x 14.4 + 10.
        assertEquals(100f, height("a\\nb\\nc\\nd").toFloat(), 2f)
    }

    /** GeckoView at 1.5x (case mushroom-template-multiline): lines 21.6 px apart, their baselines on whole px, and words that stay whole. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    @Test fun manyLinesSitWhereGeckoViewHasThem() {
        val options = """, "primary": "Bins", "secondary": "Paper on Monday\nGlass on Tuesday\nGarden on Friday", "multiline_secondary": true"""
        fun at(width: Int): Pair<TileCardView, TextView> {
            val card = template(options)
            repeat(2) {
                card.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                idleMainLooper()
            }
            return card to card.mushroom!!.secondary
        }
        fun top(card: View, v: View): Int { var y = 0; var c: View? = v; while (c != null && c !== card) { y += c.top; c = c.parent as? View }; return y }
        fun baselines(card: View, v: TextView) = (0 until v.lineCount).map { top(card, v) + v.layout.getLineBaseline(it) }
        val (wide, three) = at(498)
        assertEquals(listOf(65, 87, 108), baselines(wide, three))
        assertEquals("Bins", listOf(38), baselines(wide, wide.mushroom!!.primary))
        assertEquals(127f, wide.height.toFloat(), 1f)
        val (middle, six) = at(237)
        assertEquals("Paper on\nMonday\nGlass on\nTuesday\nGarden on\nFriday", six.text.toString())
        assertEquals(listOf(65, 87, 108, 130, 151, 173), baselines(middle, six))
        assertEquals(192f, middle.height.toFloat(), 1f)
        val (narrow, nine) = at(107)
        assertEquals("a line a word", 9, nine.lineCount)
        assertEquals("P o M G o T G o F", nine.text.toString().split("\n").joinToString(" ") { it.take(1) })
        assertEquals("257 px", 257f, narrow.height.toFloat(), 1f)
        assertEquals("the whole for TalkBack", "Paper on Monday\nGlass on Tuesday\nGarden on Friday", nine.contentDescription.toString())
    }

    /** The slider is stopped as the cover's new state is drawn: the text is that state's. */
    @Test fun aCoverThatGoesAwayWhileYouDragSaysSo() {
        put("cover.a", "open", "supported_features" to 4, "current_position" to 20)
        val view = card("""{"type": "custom:mushroom-cover-card", "entity": "cover.a", "show_position_control": true}""", build = ::MushroomCoverCardView)
        val slider = view.slider()
        for ((action, x) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to slider.width * 0.6f)) {
            MotionEvent.obtain(0, 20, action, x, 5f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
        }
        assertTrue("${view.texts()}", "Open ⸱ 60%" in view.texts())
        put("cover.a", "unavailable", "supported_features" to 4)
        assertTrue("${view.texts()}", view.texts().any { "navailable" in it } && view.texts().none { it.startsWith("Open") })
    }

    @Test fun theBadgesTextIsHomeAssistantsRem() {
        val badge = template(""", "primary": "Mail", "badge_text": "3"""").all().filterIsInstance<TextView>().single { it.text.toString() == "3" }
        assertEquals("0.8 of 14 px", 11.2f, badge.textSize, 0.05f)
    }

    /** `white-space: nowrap`, and `pre-wrap` for a secondary of many lines. */
    @Test fun aLineBreakIsASpaceOnOneLine() {
        val texts = template(""", "primary": "Bins\n  tonight", "secondary": "Paper\nand glass"""").texts()
        assertTrue("$texts", "Bins tonight" in texts && "Paper and glass" in texts)
        val many = template(""", "primary": "Bins\ntonight", "secondary": "Paper\nand glass", "multiline_secondary": true""").texts()
        assertTrue("$many", "Bins tonight" in many && "Paper\nand glass" in many)
    }
}
