/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleSliderFrame
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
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

/** A Bubble card's sub-buttons (#3544): what each says and does, when it shows, and that it follows its entity. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class BubbleSubButtonTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()
    private var user = JSONObject()
    private val userWatchers = ArrayList<() -> Unit>()
    /** How often the clock was read: once a render. */
    private var renders = 0
    private var now = 1_764_000_000_000L
    private val store = EntityStore().apply {
        put(this, "light.lamp", "off", "Lamp")
        put(this, "switch.fan", "on", "Fan")
        put(this, "sensor.power", "132", "Power", "unit_of_measurement" to "W", "device_class" to "power")
    }

    private fun put(s: EntityStore, id: String, state: String, name: String, vararg attrs: Pair<String, Any?>) =
        s.putLocal(EntityState(id, state, mapOf("friendly_name" to name, *attrs), lastChanged = (now - 180_000) / 1000.0))

    private fun ctx(dark: Boolean = true) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, now = { renders++; now },
        haUser = { user }, watchToken = { f -> userWatchers += f; { userWatchers -= f } },
        callService = { domain, service, data, target -> did += "$domain.$service ${data?.optString("entity_id").orEmpty().ifEmpty { target?.optString("entity_id").orEmpty() }}" },
        navigate = { did += "to $it" }, openMoreInfo = { did += "info $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun json(sub: String, type: String = "button", more: String = "") =
        """{"type": "custom:bubble-card", "card_type": "$type", ${if (type == "button") """"entity": "light.lamp", """ else ""}"name": "Hall", $more "sub_button": $sub}"""

    private fun show(sub: String, type: String = "button", more: String = "", dark: Boolean = true): BubbleCardView {
        val v = BubbleCardView(ctx(dark), LovelaceParser.parseCard(JSONObject(json(sub, type, more))))
        activity.setContentView(v)
        lay(v)
        return v
    }

    /** [v] at [width] px in a wider page: what it draws at each px, and beside it. */
    private fun drawn(v: BubbleCardView, width: Int): Bitmap {
        val page = FrameLayout(activity).apply { clipChildren = false; setBackgroundColor(Color.BLACK) }
        activity.setContentView(page)
        page.addView(v, FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 20 })
        ShadowLooper.idleMainLooper()
        page.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 500, 200)
        return Bitmap.createBitmap(500, 200, Bitmap.Config.ARGB_8888).also { page.draw(Canvas(it)) }
    }
    /** How many px [of] draws in columns [x]. */
    private fun Bitmap.ink(x: IntRange, y: IntRange = 0..199): Int = x.sumOf { i -> y.count { j -> getPixel(i, j) != Color.BLACK } }

    /**
     * A card too narrow for its sub-buttons (x-census-bubble-separator-large-sub-buttons at 150 px): its own icon stays, the
     * name gives up its room, and they run out of the end. A separator is `overflow: visible`: they show there, and take
     * a tap. A button clips them.
     */
    @Test fun aNarrowCardKeepsItsIconAndASeparatorShowsWhatRunsOut() {
        val sub = """[{"entity": "sensor.power", "show_state": true, "show_background": false}, {"entity": "switch.fan", "tap_action": {"action": "more-info"}}, {"icon": "mdi:eye", "entity": "switch.fan"}]"""
        for (type in listOf("separator", "button")) for (large in listOf("", """"card_layout": "large", """)) {
            val v = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json(sub, type, """"icon": "mdi:sofa", $large"""))))
            val what = "$type $large"
            val picture = drawn(v, 150)
            assertTrue("$what: its icon", picture.ink(if (type == "button") 14..38 else 8..31) > 60)
            assertTrue("$what: one runs out: ${v.subs().map { it.left to it.right }}", v.subs()[2].left >= 150)
            assertEquals("$what: beside the card", type == "separator", picture.ink(151..499) > 0)
            if (type == "separator") {
                did.clear()
                val fan = v.subs()[1]
                val at = IntArray(2).also(fan::getLocationInWindow)
                val page = v.parent as View
                val from = IntArray(2).also(page::getLocationInWindow)
                for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, a, at[0] - from[0] + 18f, at[1] - from[1] + 18f, 0).let { page.dispatchTouchEvent(it); it.recycle() }
                ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
                assertEquals("$what: a tap there", listOf("info switch.fan"), did)
            }
        }
        // With room again, it clips as any card does.
        val v = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json(sub, "separator"))))
        drawn(v, 150)
        assertTrue(v.contentSpills)
        v.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertFalse(v.contentSpills)
    }

    private fun lay(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun BubbleCardView.subs(): List<BubbleSubButtonView> = subLayer!!.views.values.toList()
    private fun BubbleSubButtonView.says() = ParityViews.all(this).filterIsInstance<BubbleTextLine>().single().wholeText.toString().replace('\u00a0', ' ')
    private fun BubbleSubButtonView.icon() = ParityViews.all(this).filterIsInstance<MdiIconView>().single()

    private fun says(sub: String) = show("[$sub]").subs().single().says()

    @Test fun itSaysWhatItsOptionsAskFor() {
        assertEquals("", says("""{"entity": "switch.fan"}"""))
        assertEquals("Fan", says("""{"entity": "switch.fan", "show_name": true}"""))
        assertEquals("Its card's entity", "Lamp · Off", says("""{"show_name": true, "show_state": true}"""))
        assertEquals("its own name, a capital first", "Vent · On", says("""{"entity": "switch.fan", "name": "vent", "show_name": true, "show_state": true}"""))
        assertEquals("the times before the attribute", "132 W · 3 minutes ago · Power", says("""{"entity": "sensor.power", "show_state": true, "show_attribute": true, "attribute": "friendly_name", "show_last_changed": true}"""))
        assertEquals("Fan · On · 3 minutes ago", says("""{"entity": "switch.fan", "state_content": ["name", "state", "last-changed"], "show_state": false}"""))
        assertEquals("nothing there: the state", "On", says("""{"entity": "switch.fan", "state_content": "speed"}"""))
        assertEquals("", says("""{"entity": "switch.none", "show_state": true}"""))
    }

    @Test fun itFollowsItsEntityAndItsConditions() {
        val v = show("""[{"entity": "sensor.power", "show_state": true}, {"icon": "mdi:eye", "visibility": [{"condition": "state", "entity": "switch.fan", "state": "off"}]}, {"entity": "switch.fan", "show_icon": false}]""")
        val (power, eye, empty) = v.subs()
        assertEquals("132 W", power.says())
        assertEquals("its condition isn't met", View.GONE, eye.visibility)
        assertEquals("nothing to show", View.GONE, empty.visibility)
        val left = power.left
        put(store, "sensor.power", "1320", "Power", "unit_of_measurement" to "W", "device_class" to "power")
        put(store, "switch.fan", "off", "Fan")
        lay(v)
        assertEquals("1,320 W", power.says())
        assertEquals(View.VISIBLE, eye.visibility)
        assertTrue("the first moved over for it", power.left < left)
        assertEquals("8 px from the end", 400 - 8, eye.right)
    }

    @Test fun itFollowsTheWindowsWidthAndTheSignedInUser() {
        fun shown(v: BubbleCardView) = v.subs().map { it.visibility == View.VISIBLE }
        val width = activity.resources.configuration.screenWidthDp
        val v = show("""[{"icon": "mdi:fan", "visibility": [{"condition": "screen", "media_query": "(min-width: ${width + 100}px)"}]},
            {"icon": "mdi:lamp", "visibility": [{"condition": "user", "users": ["robin"]}]}]""")
        assertEquals(listOf(false, false), shown(v))
        user = JSONObject().put("id", "robin")
        userWatchers.toList().forEach { it() }
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(false, true), shown(v))
        org.robolectric.RuntimeEnvironment.setQualifiers("+w${width + 200}dp")
        v.dispatchConfigurationChanged(activity.resources.configuration)
        assertEquals(listOf(true, true), shown(v))
        activity.setContentView(View(activity))
        ShadowLooper.idleMainLooper()
        assertEquals("nothing listens once it's gone", 0, userWatchers.size)
    }

    /** A dashboard's states change all the time: only what a change touches renders, and only what it moves is laid out. */
    @Test fun aChangeRendersOnlyWhatItTouches() {
        val one = """{"entity": "sensor.power", "show_state": true}"""
        renders = 0
        show("[$one]")
        val alone = renders
        renders = 0
        val v = show("""[$one, {"entity": "switch.fan"}, {"entity": "light.lamp", "show_state": true}, {"icon": "mdi:lamp", "visibility": [{"condition": "state", "entity": "switch.fan", "state": "on"}]}]""")
        // The last one checks a condition as well, which reads the clock again.
        assertEquals("each once as they're built", alone + 4, renders)

        var layouts = 0
        v.viewTreeObserver.addOnGlobalLayoutListener { layouts++ }
        renders = 0
        put(store, "sensor.power", "132", "Power", "unit_of_measurement" to "W", "device_class" to "power", "other" to 1)
        ShadowLooper.idleMainLooper()
        assertEquals("the one that shows it", 1, renders)
        assertEquals("nothing moved", 0, layouts)
        put(store, "sensor.power", "7", "Power", "unit_of_measurement" to "W", "device_class" to "power")
        ShadowLooper.idleMainLooper()
        assertEquals("a shorter text", 1, layouts)
        put(store, "switch.fan", "off", "Fan")
        ShadowLooper.idleMainLooper()
        assertEquals("one went away", 2, layouts)
    }

    /** One's color steps away from its card's when they're nearly the same: it follows the card's too. */
    @Test fun aSubButtonFollowsItsCardsColor() {
        val v = show("""[{"entity": "switch.fan"}]""")
        val before = v.subs().single().background
        fun color() = (v.subs().single().background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        val off = color()
        put(store, "light.lamp", "on", "Lamp")
        ShadowLooper.idleMainLooper()
        val on = color()
        assertEquals(show("""[{"entity": "switch.fan"}]""").subs().single().let { (it.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor }, on)
        assertTrue(before != null && off != 0)
    }

    @Test fun itHidesWithAnUnavailableCardOnlyWhenAskedTo() {
        put(store, "light.lamp", "unavailable", "Lamp")
        val (one, two) = show("""[{"entity": "switch.fan", "hide_when_parent_unavailable": true}, {"entity": "switch.fan"}]""").subs()
        assertEquals(listOf(View.GONE, View.VISIBLE), listOf(one.visibility, two.visibility))
    }

    @Test fun standaloneHasOnlyBottomTargetsEvenWhenItsCardHasAnEntity() {
        val main = """{"entity":"switch.fan","tap_action":{"action":"toggle"}}"""
        val bottom = """{"entity":"scene.movie"}"""
        val v = show("""{"main":[$main],"bottom":[$bottom]}""", "sub-buttons", """"entity":"light.lamp","rows":2,""")
        fun tap(card: View, x: Int, y: Int) {
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                MotionEvent.obtain(0, 0, a, x.toFloat(), y.toFloat(), 0).let { card.dispatchTouchEvent(it); it.recycle() }
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }
        assertEquals(listOf(1), v.subLayer!!.views.keys.map { it.index })
        assertTrue(v.iconTarget == null && v.buttonTarget == null)
        tap(v, 370, 24)
        tap(v, 4, 90)
        assertTrue(did.isEmpty())
        tap(v, 200, 94)
        assertEquals(listOf("info scene.movie"), did)
        val host = show("""{"main":[$main]}""")
        tap(host, host.subs().single().left + 10, 25)
        assertEquals("switch.turn_off switch.fan", did.last())
        for (empty in listOf("[$main]", """{"main":[$main]}""", """{"bottom":[]}""")) {
            val blank = show(empty, "sub-buttons")
            assertTrue(blank.subLayer == null && blank.buttonTarget == null)
            assertEquals(50, blank.height)
        }
        val grouped = show("""{"bottom":[{"group":[]}]}""", "sub-buttons")
        assertTrue(grouped.subLayer == null && grouped.buttonTarget == null)
        assertEquals(56, grouped.height)
    }

    @Test fun standaloneUsesTheSettledHeightWhenBubbleDropsNormalLayoutInSections() {
        val config = json("""{"bottom":[{"entity":"switch.fan"}]}""", "sub-buttons", """"card_layout":"normal",""")
        val v = BubbleCardView(ctx().apply { viewType = "sections" }, LovelaceParser.parseCard(JSONObject(config)))
        activity.setContentView(v)
        lay(v)
        assertEquals(56, v.height)
        put(store, "switch.fan", "off", "Fan")
        lay(v)
        assertEquals(56, v.height)
        assertEquals(12, v.subs().single().top)
    }

    @Test fun standaloneReflowsItsBottomButtonsOnTheFirstUpdate() {
        val v = show("""{"bottom":[{"entity":"sensor.power","show_state":true},
            {"icon":"mdi:eye","visibility":[{"condition":"state","entity":"switch.fan","state":"off"}]}]}""", "sub-buttons")
        val (power, eye) = v.subs()
        assertEquals(384, power.width)
        assertEquals(View.GONE, eye.visibility)
        put(store, "switch.fan", "off", "Fan")
        lay(v)
        assertEquals(188, power.width)
        assertEquals(204, eye.left)
        assertEquals(View.VISIBLE, eye.visibility)
    }

    @Test fun standaloneFooterNeedsTheWholeViewAndTapToOpenSlidersStillUseTheIsland() {
        fun card(extra: String, sub: String = """{"entity":"switch.fan"}""") =
            """{"type":"custom:bubble-card","card_type":"sub-buttons",$extra"sub_button":{"bottom":[$sub]}}"""
        fun parse(raw: String) = LovelaceParser.parseCard(JSONObject(raw))
        val regular = parse(card(""""footer_mode":false,"""))
        assertTrue(regular.unsupportedOptions.toString(), regular.unsupportedOptions.isEmpty())
        assertTrue(WebFallback.cardReason(regular) == null)
        val footer = card(""""footer_mode":true,""")
        for (c in listOf(footer, """{"type":"vertical-stack","cards":[$footer]}""",
            """{"type":"custom:auto-entities","card":$footer,"filter":{}}""")) {
            assertTrue(c, WebFallback.cardReason(parse(c))?.contains("footer") == true)
        }
        val slider = parse(card("", """{"entity":"light.lamp","sub_button_type":"slider"}"""))
        assertTrue(slider.unsupportedOptions.toString(), slider.unsupportedOptions.isEmpty())
        assertTrue(WebFallback.cardReason(slider) == null)
    }

    @Test fun aBottomSliderHasASmallerMinimumThanOneInMain() {
        put(store, "number.gain", "5", "Gain")
        val sub = """{"entity":"number.gain","sub_button_type":"slider","always_visible":true,"fill_width":false}"""
        val (main, bottom) = show("""{"main":[$sub],"bottom":[$sub]}""").subs()
        assertEquals(96f, main.naturalWidth(), 0f)
        assertEquals(36f, bottom.naturalWidth(), 0f)
    }

    @Test fun onlyCardsThatSetUnavailableOnTheCardItselfBlockAnAvailableSlider() {
        put(store, "light.lamp", "unavailable", "Lamp")
        val sub = """{"entity":"switch.fan","sub_button_type":"slider","always_visible":true}"""
        fun enabled(type: String, more: String = ""): Boolean {
            val options = if (type == "button") more else """"entity":"light.lamp",""" + more
            val slot = if (type == "sub-buttons") "bottom" else "main"
            val v = show("""{"$slot":[$sub]}""", type, options)
            return ParityViews.all(v).filterIsInstance<BubbleSliderFrame>().single().isEnabled
        }
        assertFalse(enabled("button"))
        assertFalse(enabled("media-player"))
        assertTrue(enabled("button", """"button_type":"name","""))
        assertTrue(enabled("sub-buttons"))
        assertTrue(enabled("pop-up"))
    }

    @Test fun inlineSliderTracksItsEntityEvenWhenItsValueIsOutsideTheConfiguredRange() {
        val sub = """{"entity":"number.gain","sub_button_type":"slider","always_visible":true,
            "show_button_info":true,"show_name":true,"max_value":40,"slider_value_position":"hidden"}"""
        val v = show("""{"bottom":[{"group":[$sub]}]}""", "sub-buttons")
        val view = v.subs().single()
        val frame = ParityViews.all(view).filterIsInstance<BubbleSliderFrame>().single()
        assertTrue(frame.number.shown)
        assertEquals("Unavailable", frame.number.text)
        assertFalse(frame.isEnabled)
        put(store, "number.gain", "53", "Gain")
        lay(v)
        assertEquals("Gain", view.says())
        assertTrue(frame.isEnabled)
        assertEquals("53", frame.number.text)
        assertEquals(100.0, frame.percentage, 0.001)
        put(store, "number.gain", "20", "Gain")
        lay(v)
        assertEquals("20", frame.number.text)
        assertEquals(50.0, frame.percentage, 0.001)
        assertTrue(did.toString(), did.isEmpty())
    }

    @Test @Config(qualifiers = "mdpi") fun standaloneAtMdpi() = standaloneBounds()
    @Test @Config(qualifiers = "tvdpi") fun standaloneAtTvdpi() = standaloneBounds()
    @Test @Config(qualifiers = "hdpi") fun standaloneAtHdpi() = standaloneBounds()
    @Test @Config(qualifiers = "xhdpi") fun standaloneAtXhdpi() = standaloneBounds()
    @Test @Config(qualifiers = "420dpi") fun standaloneAt420dpi() = standaloneBounds()

    private fun standaloneBounds() {
        val dp = activity.resources.displayMetrics.density
        fun near(css: Int, px: Int) = assertTrue("$css at $dp, got $px", kotlin.math.abs(css * dp - px) <= 1f)
        // A column stretches auto widths, but the inline slider wrapper has an explicit CSS width.
        fun slider(w: Int) = """{"entity":"light.lamp","sub_button_type":"slider","always_visible":true,"fill_width":false,"width":$w}"""
        for (align in listOf("space-between", "space-around", "end")) {
            val column = show("""{"main":[{"buttons_layout":"column","justify_content":"$align",
                "group":[${slider(40)},${slider(80)}]}]}""")
            val (narrow, wide) = column.subs()
            near(40, narrow.width)
            near(80, wide.width)
            near(if (align == "end") 40 else 0, narrow.left - wide.left)
            near(40, ParityViews.all(narrow).filterIsInstance<BubbleSliderFrame>().single().width)
        }
        val one = """{"icon":"mdi:home"}"""
        val two = """{"icon":"mdi:lamp"}"""
        for (width in listOf(150, 324, 498, 672)) {
            val v = show("""{"main":[$one],"bottom":[$one,$two]}""", "sub-buttons")
            fun layout(card: View) {
                card.measure(View.MeasureSpec.makeMeasureSpec(Math.round(width * dp), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            layout(v)
            near(56, v.height)
            val (left, right) = v.subs()
            near(8, left.left)
            near(12, left.top)
            near(36, left.height)
            near(width / 2 + 4, right.left)
            near(width - 8, right.right)
            val slider = """{"entity":"light.lamp","sub_button_type":"slider","always_visible":true}"""
            val pair = show("""{"bottom":[{"group":[$slider,$slider]}]}""", "sub-buttons")
            layout(pair)
            val (first, second) = pair.subs()
            near(8, first.left)
            near(36, first.height)
            near(width / 2 - 4, first.right)
            near(width / 2 + 4, second.left)
            near(width - 8, second.right)
            for (sub in pair.subs()) {
                val frame = ParityViews.all(sub).filterIsInstance<BubbleSliderFrame>().single()
                assertEquals(sub.width, frame.width)
                assertEquals(sub.height, frame.height)
            }
            val rows = show("""{"bottom_layout":"rows","bottom":[{"group":[$one]},{"group":[$two]}]}""",
                "sub-buttons", """"rows":2,"hide_main_background":true,""")
            layout(rows)
            near(120, rows.height)
            near(32, rows.subs().first().top)
            near(76, rows.subs().last().top)
            // CSS snaps each edge, including the parent width, independently.
            for (button in rows.subs()) {
                near(8, button.left)
                near(8, rows.width - button.right)
            }
        }
    }

    @Test fun aTapDoesItsOwnActionAndOneBesideItTheCards() {
        val v = show("""[{"entity": "switch.fan"}, {"entity": "switch.fan", "tap_action": {"action": "toggle"}}, {"icon": "mdi:cog", "tap_action": {"action": "navigate", "navigation_path": "/setup"}},
            {"icon": "mdi:minus", "tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "double_tap_action": {"action": "none"}}]""")
        fun tap(x: Int, y: Int) {
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 0, a, x.toFloat(), y.toFloat(), 0).let { v.dispatchTouchEvent(it); it.recycle() }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }
        for (s in v.subs()) tap((s.left + s.right) / 2, 25)
        assertEquals("more info by default; the last does nothing, nor does the card for it", listOf("info switch.fan", "switch.turn_off switch.fan", "to /setup"), did)
        did.clear()
        tap(v.subs().first().left - 4, 25)
        assertEquals("the card's button", 1, did.size)
        assertTrue(did.single(), "light.lamp" in did.single())
    }

    @Test fun alongTheBottomOneWithoutAnActionLetsTheCardHaveTheTap() {
        val none = """"tap_action": {"action": "none"}, "hold_action": {"action": "none"}, "double_tap_action": {"action": "none"}"""
        val v = show("""{"bottom": [{"icon": "mdi:minus", $none}]}""", more = """"card_layout": "large", "rows": 2, """)
        assertFalse(v.subs().single().isClickable)
        assertTrue("at the end of the card it keeps it", show("""[{"icon": "mdi:minus", $none}]""").subs().single().isClickable)
    }

    @Test fun aWrappedTextsLinesAreTheirOwnHeight() {
        val long = """[{"name": "A long name for a small button that wraps", "show_name": true, "show_icon": false}]"""
        val line = show(long, more = """"scrolling_effect": false, """).subs().single().let { b -> (0 until b.childCount).map(b::getChildAt).filterIsInstance<BubbleTextLine>().single() }
        assertEquals("no room over or under them", 0, line.spill + line.paddingTop + line.paddingBottom)
    }

    @Test fun talkBackHearsWhatItIs() {
        val (named, silent) = show("""[{"icon": "mdi:cog", "name": "Setup"}, {"entity": "switch.fan"}]""").subs()
        fun label(v: View) = v.createAccessibilityNodeInfo().let { it.contentDescription ?: it.text }?.toString()
        assertEquals("Setup", label(named))
        assertEquals("Fan", label(silent))
        // On a separator there's no entity to name it after: what a tap does, as the card's own buttons say.
        val icon = show("""[{"icon": "mdi:sofa", "tap_action": {"action": "navigate", "navigation_path": "/den"}}]""", type = "separator").subs().single()
        assertEquals("Navigate", label(icon))
    }

    @Test fun theViewSubscribesWhatTheyShowAndCheck() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [${json("""{"main": [{"group": [{"entity": "switch.fan"}]}], "bottom": [{"visibility": [{"condition": "numeric_state", "entity": "sensor.power", "above": 3}]}]}""")}]}"""))
        assertTrue(CardRouter.referencedEntities(view).containsAll(listOf("light.lamp", "switch.fan", "sensor.power")))
    }

    /** The colors Bubble gives the device case's sub-buttons in Firefox, in both themes. */
    @Test fun itsColorsAreBubbles() {
        val case = JSONObject(java.io.File(dev.glassworks.testing.RepoFiles.root, "engines/engine-vitro/src/test/parity/corpus/bubble-card-sub-buttons-dark.json").readText())
        val states = case.getJSONObject("fixture").getJSONObject("states")
        for (id in states.keys()) {
            val state = states.getJSONObject(id)
            val attributes = state.getJSONObject("attributes").let { a -> a.keys().asSequence().associateWith<String, Any?>(a::get) }
            store.putLocal(EntityState(id, state.getString("state"), mapOf("friendly_name" to id) + attributes, lastChanged = (now - 180_000) / 1000.0))
        }
        val cards = case.getJSONObject("view_config").getJSONArray("cards")
        val bubble = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/bubble-sub-buttons.json")!!.readText()).getJSONObject("colors")
        fun hex(c: Int?) = c?.let { "#%08x".format(it) }
        for (dark in listOf(true, false)) for (i in 0 until cards.length()) {
            val v = BubbleCardView(ctx(dark), LovelaceParser.parseCard(cards.getJSONObject(i)))
            lay(v)
            val got = v.subs().filter { it.visibility == View.VISIBLE }.map { s ->
                val fill = (s.background as? android.graphics.drawable.GradientDrawable)?.color?.defaultColor
                listOf(hex(fill), hex(ParityViews.all(s).filterIsInstance<BubbleTextLine>().single().currentTextColor))
            }
            val want = bubble.getJSONArray(if (dark) "dark" else "light").getJSONArray(i)
            assertEquals("card $i, dark $dark", (0 until want.length()).map { k -> want.getJSONArray(k).let { w -> listOf(w.optString(0).takeUnless { w.isNull(0) }, w.getString(1)) } }, got)
        }
    }

    @Test fun anIconAloneIsLargerAndEachPartStandsWhereItDoesOnTheCard() {
        val (alone, beside, named) = show("""[{"icon": "mdi:cog"}, {"icon": "mdi:cog", "name": "Setup", "show_name": true}, {"entity": "switch.fan", "show_name": true, "show_icon": false}]""").subs()
        fun BubbleSubButtonView.at() = icon().let { listOf(it.left, it.top, it.width, it.height) }
        assertEquals(listOf(8, 8, 20, 20), alone.at())
        assertEquals(36, alone.width)
        assertEquals(listOf(8, 10, 16, 16), beside.at())
        assertEquals(View.GONE, named.icon().visibility)
    }

    /** `large-2-rows` and `large-sub-buttons-grid`: the card's own parts as in `large`, its sub-buttons in cells, short ones with their content at the start. */
    @Test fun theirLayoutPutsThemInAGrid() {
        val sub = """[{"icon": "mdi:cog"}, {"icon": "mdi:cog", "name": "Setup", "show_name": true, "width": 90}, {"icon": "mdi:eye"}]"""
        fun parts(v: BubbleCardView) = ParityViews.all(v).filter { it !is ViewGroup && it.parent !is BubbleSubButtonView && it.isShown && it.width > 0 }
            .map { IntArray(2).also(it::getLocationInWindow).toList() + it.height }.toList()
        for (rows in listOf(1, 2)) {
            val more = """"icon": "mdi:sofa", "rows": $rows, "card_layout": """
            val large = parts(show("[]", more = """$more"large", """))
            val (short, wide, last) = show(sub, more = """$more"large-2-rows", """).also { assertEquals("$rows rows", large, parts(it)) }.subs()
            assertEquals(listOf(20, 20, 20), listOf(short, wide, last).map { it.height })
            assertEquals("under each other", if (rows == 1) listOf(6, 30) else listOf(24, 48), listOf(short.top, wide.top))
            assertEquals(if (rows == 1) short.left + 90 + 4 to short.top else short.left to 72, last.left to last.top)
            assertEquals("its icon at its start", 8 to 2, wide.icon().left to wide.icon().top)
            val (first, second, third) = show(sub, more = """$more"large-sub-buttons-grid", """).subs()
            assertEquals(36, first.height)
            if (rows == 1) assertEquals(listOf(first.top, first.top), listOf(second.top, third.top))
            else assertEquals(listOf(16 to first.left, 68 to first.left, 16 to first.left + 90 + 8), listOf(first, second, third).map { it.top to it.left })
        }
    }

    /** [json]'s card in a page that counts how often it's asked for a layout, a timer in it running for [seconds] more. */
    private fun counting(seconds: Int, json: String): Pair<BubbleCardView, () -> Int> {
        var asked = 0
        val page = object : FrameLayout(activity) { override fun requestLayout() { asked++; super.requestLayout() } }
        store.putLocal(EntityState("timer.oven", "active", mapOf("friendly_name" to "Oven", "remaining" to "2:00:00", "finishes_at" to java.time.Instant.ofEpochMilli(now + seconds * 1000L).toString())))
        val v = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
        activity.setContentView(page)
        page.addView(v, FrameLayout.LayoutParams(400, FrameLayout.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        asked = 0
        return v to { asked.also { asked = 0 } }
    }
    private fun second() { now += 1000; ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS) }

    /** Several timers on a page would otherwise lay it out every second. */
    @Test fun aTimersNextSecondOnlyDrawsUntilItsWidthChanges() {
        val state = """"type": "custom:bubble-card", "card_type": "button", "button_type": "state", "entity": "timer.oven""""
        for ((what, json) in listOf(
            "the state line" to "{$state}", "one that wraps" to """{$state, "scrolling_effect": false}""",
            "a sub-button" to """{$state, "sub_button": [{"show_state": true}]}""", "one that wraps in it" to """{$state, "scrolling_effect": false, "sub_button": [{"show_state": true}]}""",
        )) {
            val (v, asked) = counting(3602, json)
            fun says() = ParityViews.all(v).filterIsInstance<BubbleTextLine>().last { it.isShown }.wholeText.toString()
            second()
            assertEquals("$what: 1:00:01", "1:00:01" to 0, says() to asked())
            second()
            assertEquals("$what: 1:00:00", "1:00:00" to 0, says() to asked())
            second()
            assertEquals(what, "59:59", says())
            assertEquals("$what: a sub-button is as wide as its text", "sub_button" in json, asked() > 0)
            second()
            assertEquals("$what: 59:58", "59:58" to 0, says() to asked())
        }
    }

    /** Bubble writes the new text into the line that scrolls (`text-scrolling.js`, `writeText`), and its animation goes on. */
    @Test fun aLongLineScrollsOnAsItsTimerRuns() {
        val (v, _) = counting(3723, json("""[{"entity": "timer.oven", "name": "Dishwasher downstairs", "show_name": true, "show_state": true, "width": 80}]"""))
        val line = ParityViews.all(v.subs().single()).filterIsInstance<BubbleTextLine>().single()
        val on = Canvas(Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888))
        fun at(): Float { line.draw(on); return line.drawnX(0)!! }
        assertEquals("from its start", 0f, at(), 1f)
        repeat(5) { second(); at() }
        assertTrue(line.wholeText.toString(), line.wholeText.endsWith("1:01:58"))
        assertEquals("16 px a second", -80f, at(), 3f)
        // A text that fits ends it: the next long one starts over.
        line.setLine("Oven"); line.draw(on)
        second()
        line.setLine("Dishwasher downstairs again")
        assertEquals(0f, at(), 1f)
    }

    /** `.rows-2 .bubble-sub-button-container { margin-inline-start: 14px }`, 6 px more than elsewhere, on one too narrow too. */
    @Test fun aNarrowSeparatorsShortRowsKeepOffItsLine() {
        val v = BubbleCardView(ctx(), LovelaceParser.parseCard(JSONObject(json("""[{"icon": "mdi:eye", "width": 90}]""", "separator", """"icon": "mdi:sofa", "card_layout": "large-2-rows", "rows": 1,"""))))
        drawn(v, 150)
        // The icon's 54 px, the name's 30, the line's margin and the buttons' own 14 and 6.
        assertEquals(54 + 30 + 14 + 6, v.subs().single().left)
    }

    @Test fun aLongLineScrollsInAButtonWithAWidth() {
        val sub = show("""[{"entity": "switch.fan", "name": "A very long name for a fan", "show_name": true, "width": 80}]""").subs().single()
        assertEquals(80, sub.width)
        val line = ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single()
        assertEquals("80 less its padding, icon and gap", 80 - 16 - 20, line.width)
        assertTrue(line.naturalWidth() > line.width)
    }
}
