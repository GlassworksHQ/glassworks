/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.BubbleSubButtonView
import dev.glassworks.engine.vitro.cards.BubbleTextLine
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A Bubble sub-button that opens a menu (#3544): what it draws, opens, marks and sends, and what closes it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h800dp-port-mdpi")
class BubbleMenuTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val did = ArrayList<String>()
    /** The media source each command asked for, as it was sent. */
    private val sources = ArrayList<Any?>()
    private val before = HaLocale.current
    private val modes = listOf("quiet_night", "day", "away")
    private val store = EntityStore()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)
    private val ctx by lazy {
        testContext(activity, store, theme = theme, session = testSession(
            store, haConfig = { JSONObject().put("version", "2026.12.0") },
            callService = { domain, service, data, _ -> data?.opt("source")?.let(sources::add); did += "$domain.$service " + data?.plain()?.toSortedMap() }, openMoreInfo = { did += "info $it" },
        ))
    }

    @Before fun setup() {
        MdiIcons.init(activity)
        HaLocale.set(before.copy(language = "en"), notify = false)
        put("light.lamp", "off")
        put("input_select.mode", "day", "options" to modes)
        put("climate.hall", "cool", "hvac_modes" to listOf("off", "heat", "cool"))
    }

    @After fun restore() = HaLocale.set(before, notify = false)

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Name", *attrs)))

    private fun show(sub: String, more: String = ""): BubbleCardView {
        val v = BubbleCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "entity": "light.lamp", "name": "Hall", $more "sub_button": $sub}""")))
        activity.setContentView(v)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        return v
    }

    private fun BubbleCardView.sub(): BubbleSubButtonView = subLayer!!.views.values.first()
    private fun BubbleSubButtonView.icons() = ParityViews.all(this).filterIsInstance<MdiIconView>().filter { it.visibility == View.VISIBLE }.toList()
    private val plain = """[{"entity": "input_select.mode", "show_state": true}]"""

    /** The menu on screen, or null. */
    private fun menu(): PopupWindow? = shadowOf(activity.application).latestPopupWindow?.takeIf { it.isShowing }
    private fun PopupWindow.labels() = dropdownRows().map { r -> ParityViews.all(r).filterIsInstance<TextView>().single().text.toString() }
    private fun PopupWindow.marked() = dropdownRows().withIndex().filter { it.value.isSelected }.map { it.index }
    private fun LinearLayout.fill() = (background as? GradientDrawable)?.color?.defaultColor

    private fun tap(v: View) {
        assertTrue(v.performClick())
        ShadowLooper.idleMainLooper()
    }

    private fun open(sub: String = plain): BubbleCardView = show(sub).also { tap(it.sub()); assertTrue(menu() != null) }

    @Test fun aStackedMenuOwnsAPressEvenOverALiveSlider() {
        for (drift in listOf(false, true)) {
            val sub = show("""[{"entity":"input_select.mode","content_layout":"icon-top","show_name":true}]""",
                """"button_type":"slider", "slider_live_update":true,""").sub()
            val xy = IntArray(2).also(sub::getLocationInWindow)
            val root = activity.window.decorView
            val start = android.os.SystemClock.uptimeMillis()
            fun touch(action: Int, dx: Float) {
                val y = xy[1] + if (drift) 3 * ctx.dp else sub.height - 3 * ctx.dp
                MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action, xy[0] + sub.width / 2f + dx, y, 0)
                    .let { root.dispatchTouchEvent(it); it.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 0f)
            if (drift) touch(MotionEvent.ACTION_MOVE, 3 * ctx.dp) else ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
            touch(MotionEvent.ACTION_UP, if (drift) 3 * ctx.dp else 0f)
            ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            assertTrue(did.toString(), did.isEmpty())
            assertTrue(menu() != null)
            menu()!!.dismiss()
        }
    }

    @Test fun stackedPickSendsOnlyTheChosenOption() {
        open("""[{"entity":"input_select.mode","content_layout":"icon-top","show_name":true}]""")
        assertTrue(did.isEmpty())
        menu()!!.dropdownRows()[2].performClick()
        assertEquals(listOf("input_select.select_option {entity_id=input_select.mode, option=away}"), did)
    }

    @Test @Config(qualifiers = "mdpi") fun stackedAtMdpi() = stackedBounds()
    @Test @Config(qualifiers = "tvdpi") fun stackedAtTvdpi() = stackedBounds()
    @Test @Config(qualifiers = "hdpi") fun stackedAtHdpi() = stackedBounds()
    @Test @Config(qualifiers = "xhdpi") fun stackedAtXhdpi() = stackedBounds()
    @Test @Config(qualifiers = "420dpi") fun stackedAt420dpi() = stackedBounds()

    private fun stackedBounds() {
        fun check(css: Float, px: Float) = assertEquals(css * ctx.dp, px, 1f)
        fun stacked(where: String, extra: String = "") =
            show("""[{"entity":"input_select.mode","content_layout":"icon-$where"$extra}]""").sub()

        val plain = stacked("top")
        check(40f, plain.width.toFloat())
        check(36f, plain.height.toFloat())
        val (mark, arrow) = plain.icons()
        check(0f, mark.top.toFloat())
        check(28f, (arrow.top + arrow.bottom) / 2f)
        check(20f, (arrow.left + arrow.right) / 2f)

        // Bubble Card 3.4.3 on GeckoView shrinks a 19.2 px name and a 36 px dropdown into the 20 px left by the icon.
        for (where in listOf("top", "bottom")) {
            val sub = stacked(where, ""","show_name":true""")
            val (icon, chevron) = sub.icons()
            check(if (where == "top") 0f else 20f, icon.top.toFloat())
            check(if (where == "top") 29.48f else 6.52f, (chevron.top + chevron.bottom) / 2f)
            val text = ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single()
            val clip = text.parent as View
            check(if (where == "top") 16f else 13.04f, clip.top.toFloat())
            check(6.96f, clip.height.toFloat())
        }
        val hidden = stacked("bottom", ""","show_arrow":false""")
        // With no label the icon is 20 px tall, so the hidden dropdown gets the other 16 px.
        check(16f, hidden.icons().single().top.toFloat())

        val tall = stacked("top", ""","show_name":true,"custom_height":90""")
        val (top, down) = tall.icons()
        check(9.4f, top.top.toFloat())
        check(62.6f, (down.top + down.bottom) / 2f)
        check(19.2f, (ParityViews.all(tall).filterIsInstance<BubbleTextLine>().single().parent as View).height.toFloat())
    }

    @Test fun aTapOpensItAndAPickSendsOneCommand() {
        open("""[{"entity": "input_select.mode", "tap_action": {"action": "more-info"}}]""")
        assertEquals("its own tap action never runs", emptyList<String>(), did)
        val menu = menu()!!
        assertEquals(listOf("Quiet night", "Day", "Away"), menu.labels())
        assertEquals(listOf(1), menu.marked())
        val row = menu.dropdownRows()[2]
        row.performClick()
        row.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("input_select.select_option {entity_id=input_select.mode, option=away}"), did)
        assertNull("it closed", menu())
    }

    @Test fun theOptionItHasAlreadySendsNothing() {
        open()
        menu()!!.dropdownRows()[1].performClick()
        assertEquals(emptyList<String>(), did)
        assertNull(menu())
    }

    @Test fun theMarkFollowsTheEntityAndAPickThenIsJudgedByWhatItIsNow() {
        val sub = open().sub()
        val menu = menu()!!
        val accent = BubbleColors(ctx).accentColor()
        assertEquals(listOf(null, accent, null), menu.dropdownRows().map { it.fill() })
        val rows = menu.dropdownRows()
        put("input_select.mode", "away", "options" to modes)
        ShadowLooper.idleMainLooper()
        assertEquals("the same menu", menu, menu())
        assertEquals("the same rows, under a finger", rows, menu.dropdownRows())
        assertEquals(listOf(2), menu.marked())
        assertEquals(listOf(null, null, accent), rows.map { it.fill() })
        assertEquals("Away", ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single().wholeText.toString())
        rows[2].performClick()
        assertEquals("the state came to what was picked", emptyList<String>(), did)
    }

    @Test fun anotherListOrNoEntityClosesItAndSendsNothing() {
        for ((what, change) in listOf<Pair<String, () -> Unit>>(
            "another server or sign-in, whose engine empties the store" to { store.clear() },
            "another list" to { put("input_select.mode", "day", "options" to modes.reversed()) },
            "unavailable" to { put("input_select.mode", "unavailable", "options" to modes) },
        )) {
            setup()
            open()
            val row = menu()!!.dropdownRows()[0]
            change()
            ShadowLooper.idleMainLooper()
            assertNull(what, menu())
            row.performClick()
            assertEquals(what, emptyList<String>(), did)
        }
        val v = show(plain)
        tap(v.sub())
        assertNull("unavailable, it doesn't open", menu())
    }

    @Test fun aTapOutsideAndBackOnlyCloseIt() {
        open()
        (menu()!!.contentView as HaDropdown).performClick()
        assertNull(menu())
        open()
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)
        menu()!!.contentView.dispatchKeyEvent(up)
        assertNull(menu())
        assertEquals(emptyList<String>(), did)
    }

    @Test fun itClosesWithItsCardAndWithItsSubButton() {
        val v = open()
        (v.parent as ViewGroup).removeView(v)
        ShadowLooper.idleMainLooper()
        assertNull("another view", menu())
        put("light.lamp", "on")
        open("""[{"entity": "input_select.mode", "visibility": [{"condition": "state", "entity": "light.lamp", "state": "on"}]}]""")
        put("light.lamp", "off")
        ShadowLooper.idleMainLooper()
        assertNull("hidden by its conditions", menu())
    }

    /** Bubble waits 220 ms for a second tap, but only with a double tap action. */
    @Test fun aHoldOrADoubleTapDoesItsOwnInsteadOfOpening() {
        val v = show("""[{"entity": "input_select.mode", "double_tap_action": {"action": "more-info"}, "hold_action": {"action": "more-info"}}]""")
        val sub = v.sub()
        fun touch(action: Int) = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, 18f, 18f, 0).let { sub.dispatchTouchEvent(it); it.recycle() }
        repeat(2) { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP); ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }
        ShadowLooper.idleMainLooper(1000, TimeUnit.MILLISECONDS)
        assertEquals(listOf("info input_select.mode"), did)
        assertNull(menu())
        touch(MotionEvent.ACTION_DOWN); ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS); touch(MotionEvent.ACTION_UP)
        ShadowLooper.idleMainLooper(1000, TimeUnit.MILLISECONDS)
        assertEquals("a hold", 2, did.size)
        assertNull(menu())
        touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertNull("it waits for a second tap", menu())
        ShadowLooper.idleMainLooper(200, TimeUnit.MILLISECONDS)
        assertTrue(menu() != null)
    }

    /** Bubble opens it from the browser's click, which a finger that rolls a little still makes; its own 5 px are the double tap's. */
    @Test fun aTapThatMovesALittleStillOpensIt() {
        fun touch(sub: BubbleSubButtonView, action: Int, x: Float) = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, 18f, 0).let { sub.dispatchTouchEvent(it); it.recycle() }
        val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
        for (more in listOf(""""double_tap_action": {"action": "more-info"}""", """"hold_action": {"action": "more-info"}""")) {
            for ((moved, opens) in listOf(0f to true, 7f to true, slop + 1f to false)) {
                val sub = show("""[{"entity": "input_select.mode", $more}]""").sub()
                touch(sub, MotionEvent.ACTION_DOWN, 18f); touch(sub, MotionEvent.ACTION_MOVE, 18f + moved); touch(sub, MotionEvent.ACTION_UP, 18f + moved)
                ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
                assertEquals("$more after $moved px", opens, menu() != null)
                menu()?.dismiss()
                assertEquals(emptyList<String>(), did)
            }
        }
        // Two that move are no double tap, as before: the menu opens once.
        val sub = show("""[{"entity": "input_select.mode", "double_tap_action": {"action": "more-info"}}]""").sub()
        repeat(2) { touch(sub, MotionEvent.ACTION_DOWN, 18f); touch(sub, MotionEvent.ACTION_MOVE, 25f); touch(sub, MotionEvent.ACTION_UP, 25f); ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS) }
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertEquals(emptyList<String>(), did)
        assertTrue(menu() != null)
    }

    /** Bubble lists what the list holds, and sends it as it is. */
    @Test fun anOptionThatIsntTextIsListedAndSentAsItIs() {
        put("media_player.den", "playing", "source_list" to listOf("TV", 1, 2.5, true), "source" to 1)
        open("""[{"entity": "media_player.den", "select_attribute": "source_list"}]""")
        assertEquals(listOf("TV", "1", "2.5", "True"), menu()!!.labels())
        assertEquals(listOf(1), menu()!!.marked())
        menu()!!.dropdownRows()[1].performClick()
        assertEquals("the one it has", emptyList<String>(), did)
        for ((row, sent) in listOf(2 to "2.5", 3 to "true")) {
            open("""[{"entity": "media_player.den", "select_attribute": "source_list"}]""")
            menu()!!.dropdownRows()[row].performClick()
            assertEquals("media_player.select_source {entity_id=media_player.den, source=$sent}", did.last())
        }
        assertEquals("not as text", listOf<Any?>(2.5, true), sources)
    }

    @Test fun theArrowStandsAtTheEndAndTurnsWhileItIsOpen() {
        fun width(sub: String) = show(sub).sub().width
        val icon = """"entity": "input_select.mode""""
        assertEquals("20 px of icon, 24 of arrow, 16 of padding", 60, width("[{$icon}]"))
        assertEquals("the least there is", 36, width("[{$icon, \"show_arrow\": false}]"))
        assertEquals("nothing but an arrow", 36, width("[{$icon, \"show_icon\": false}]"))
        assertEquals("a menu shows with nothing to say", View.VISIBLE, show("[{$icon, \"show_icon\": false, \"show_arrow\": false}]").sub().visibility)
        for (right in listOf(false, true)) {
            val v = show("[{$icon${if (right) ", \"content_layout\": \"icon-right\"" else ""}}]")
            val (mark, arrow) = v.sub().icons()
            assertEquals("icon-right: $right", if (right) listOf(32, 8) else listOf(8, 28), listOf(mark.left, arrow.left))
            tap(v.sub())
            ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
            assertEquals(180f, arrow.rotation)
            menu()!!.dismiss()
            ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
            assertEquals(0f, arrow.rotation)
        }
    }

    /** Its box is as wide as the sum of its parts, which a rounding error mustn't make too narrow for them. */
    @Test fun theArrowFollowsItsTextWhateverItSays() {
        val said = listOf("Cotton", "Wool", "Eco", "Quick wash", "Heat", "Spin", "Rinse", "Delicates", "Synthetics", "Mixed", "Night", "Off", "Jeans", "Shirts", "Sportswear", "Hygiene 60")
        for (dp in listOf(1f, 1.5f, 2.75f)) {
            activity.resources.displayMetrics.density = dp
            for (text in said) for (icon in listOf(true, false)) {
                put("input_select.mode", text, "options" to said)
                val sub = show("""[{"entity": "input_select.mode", "show_state": true, "show_icon": $icon}]""").sub()
                val line = ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single()
                assertEquals("$text, icon $icon at $dp", line.right.toFloat(), sub.icons().last().left.toFloat(), 1.01f)
            }
        }
    }

    /** Measured on Home Assistant's page: at 84 px "Quiet_night" keeps 41.59 px and the arrow's box 6.41. */
    @Test fun aNarrowButtonsTextAndArrowShrinkAlike() {
        put("input_select.mode", "quiet_night", "options" to modes)
        val sub = show("""[{"entity": "input_select.mode", "show_state": true, "width": 84}]""").sub()
        val line = ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single()
        val arrow = sub.icons().last()
        assertEquals("the text's column", 41.6f, line.width.toFloat(), 2f)
        assertEquals("the arrow over the middle of what's left", 28f + 41.6f + 3.2f, (arrow.left + arrow.right) / 2f, 2f)
    }

    /** GeckoView snaps each edge of a text's box to a device px. Rounded up instead, the fade ended a px late and let half a letter more show. */
    @Test fun aTextThatScrollsEndsOnTheDevicePxItsBoxDoes() {
        put("input_select.mode", "quiet_night", "options" to modes)
        val dp = 1.5f
        activity.resources.displayMetrics.density = dp
        activity.resources.displayMetrics.scaledDensity = dp
        var scrolling = 0
        for (width in 70..100) {
            val v = show("""[{"entity": "input_select.mode", "show_state": true, "width": $width}]""")
            val sub = v.sub()
            val line = ParityViews.all(sub).filterIsInstance<BubbleTextLine>().single()
            // Beside a shrunk arrow it can have the room it needs, and stands still.
            if (line.naturalWidth() < line.width + 1f) continue
            scrolling++
            val room = width - 16 - 20
            val arrow = 24f * room / (line.overflowWidth() / dp + 24f)
            val end = v.width / dp - 8 - 8 - arrow
            assertEquals("$width px wide, ending at ${end * dp}", kotlin.math.floor(end * dp + 0.5f).toInt(), IntArray(2).also(line::getLocationInWindow)[0] - IntArray(2).also(v::getLocationInWindow)[0] + line.width)
        }
        assertTrue("$scrolling widths scroll", scrolling >= 10)
    }

    /**
     * bubble-card-menus' 84 px button, against what HA's page measured on the device (1.5x): its text's box ends 34 device px
     * from the card's end, on "Quiet_n". A separator's own spaces take no room (it's an inline block), or the "i" shows too.
     */
    @Test fun aNarrowButtonsTextEndsWhereHomeAssistantsDoes() {
        put("input_select.mode", "quiet_night", "options" to modes)
        activity.resources.displayMetrics.density = 1.5f
        activity.resources.displayMetrics.scaledDensity = 1.5f // its text's own
        val v = show("""[{"entity": "input_select.mode", "show_state": true, "width": 84}]""")
        val line = ParityViews.all(v.sub()).filterIsInstance<BubbleTextLine>().single()
        fun x(view: View) = IntArray(2).also(view::getLocationInWindow)[0]
        assertEquals("it holds, CSS px", 153.8f, line.overflowWidth() / 1.5f, 0.3f)
        assertEquals("starts", 96, x(v) + v.width - x(line))
        assertEquals("ends", 34, x(v) + v.width - x(line) - line.width)
        // #4025: held at 0 leaves midScrollPieces null; held at 3500 ms shifts by 3.5 s * 16 px/s = 56 CSS px (84 dev px)
        // and exposes copy 1, separator "|", copy 2, and separator "|" with the 8 + "|" + 6 CSS px gap.
        line.holdStill()
        assertEquals(null, line.midScrollPieces())
        line.holdStillAt(3_500L)
        val pieces = line.midScrollPieces()!!
        assertEquals(listOf("Quiet_night", "|", "Quiet_night", "|"), pieces.map { it.text })
        val gap = pieces[2].originX - (pieces[0].originX + line.paint.measureText("Quiet_night"))
        assertEquals("8 + | + 6 CSS px gap", (14f * 1.5f + line.paint.measureText("|")), gap, 1.5f)
        // Its box changed as the text began to scroll, so Bubble timed it again, with the separator.
        assertEquals("shifted left by 56 CSS px at 16 px/s", -56f * 1.5f - 0.5f, pieces[0].originX, 1.0f)
    }

    /** Without an arrow the text's box keeps its width, and the first loop is timed by the text alone, as a card's name is. */
    @Test fun aNarrowButtonWithoutAnArrowScrollsAtTheFirstLoopsSpeed() {
        put("sensor.mode", "Quiet_night")
        activity.resources.displayMetrics.density = 1.5f
        activity.resources.displayMetrics.scaledDensity = 1.5f
        val v = show("""[{"entity": "sensor.mode", "show_state": true, "show_icon": false, "width": 60}]""")
        val line = ParityViews.all(v.sub()).filterIsInstance<BubbleTextLine>().single()
        line.holdStillAt(1_000L)
        val half = line.overflowWidth() / 2 + 0.5f
        val loop = line.naturalWidth() / 1.5f / 16f
        assertEquals(-half / loop - 0.5f, line.midScrollPieces()!![0].originX, 0.5f)
        assertTrue("faster than 16 CSS px a second", line.midScrollPieces()!![0].originX < -16f * 1.5f * 1.2f)
    }

    /** `.is-select.background-on`, and an entity's picture beside an arrow (tools/icon.js). */
    @Test fun itsBackgroundIsTheOffColorAndItsBorderIsThereWhileItIsOpen() {
        val colors = BubbleColors(ctx)
        val off = colors.subButton(null, JSONObject(), JSONObject(), ownEntity = false, cardColor = null).background
        fun background(v: View) = (v.background as GradientDrawable).color!!.defaultColor
        val climate = """[{"entity": "climate.hall", "select_attribute": "hvac_modes"}]"""
        put("climate.hall", "heat", "hvac_modes" to listOf("off", "heat"))
        assertEquals(off, background(show(climate).sub()))
        assertEquals("a plain one is lit", colors.accentColor(), background(show("""[{"entity": "climate.hall"}]""").sub()))
        val sub = show(climate).sub()
        fun edge() = android.graphics.Bitmap.createBitmap(sub.width, sub.height, android.graphics.Bitmap.Config.ARGB_8888).let { sub.draw(android.graphics.Canvas(it)); it.getPixel(sub.width / 2, 0) to it.getPixel(sub.width / 2, 2) }
        assertEquals(off to off, edge())
        tap(sub)
        assertEquals("2 px of accent", colors.accentColor() to off, edge())
        menu()!!.dismiss()
        assertEquals(off to off, edge())
    }

    @Test fun nearTheBottomItOpensUpward() {
        val v = show(plain)
        val page = android.widget.FrameLayout(activity)
        (v.parent as ViewGroup).removeView(v)
        page.addView(v, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 700 })
        activity.setContentView(page)
        showWindow(activity.window.decorView)
        ShadowLooper.idleMainLooper()
        tap(v.sub())
        val at = IntArray(2).also(v.sub()::getLocationOnScreen)
        val surface = (menu()!!.contentView as HaDropdown).surface
        val on = IntArray(2).also(surface::getLocationOnScreen)
        assertEquals("right over it", at[1], on[1] + surface.height)
    }

    /** As Home Assistant's page lists them: an option is its name alone, without the temperature or brightness a state has beside it. */
    @Test fun anOptionIsOnlyItsName() {
        put("climate.hall", "heat", "hvac_modes" to listOf("off", "heat", "cool"), "temperature" to 21, "current_temperature" to 20.5)
        put("light.strip", "on", "brightness" to 180, "effect_list" to listOf("None", "Slow_glow", "rainbow"), "effect" to "Slow_glow")
        put("vacuum.robot", "docked", "fan_speed_list" to listOf("quiet", "turbo"), "fan_speed" to "turbo")
        put("fan.bedroom", "on", "percentage" to 50, "preset_modes" to listOf("auto", "sleep"), "preset_mode" to "sleep")
        put("media_player.den", "playing", "source_list" to listOf("TV", "Radio_1"), "source" to "TV")
        for ((id, list, names) in listOf(
            Triple("climate.hall", "hvac_modes", listOf("Off", "Heat", "Cool")),
            Triple("light.strip", "effect_list", listOf("None", "Slow glow", "Rainbow")),
            Triple("vacuum.robot", "fan_speed_list", listOf("quiet", "turbo")),
            Triple("fan.bedroom", "preset_modes", listOf("auto", "sleep")),
            Triple("media_player.den", "source_list", listOf("TV", "Radio 1")),
        )) {
            open("""[{"entity": "$id", "select_attribute": "$list"}]""")
            assertEquals(id, names, menu()!!.labels())
            menu()!!.dismiss()
        }
    }

    @Test fun aThermostatsMenuHasBubblesIconsAndTheOneItHasIsTheSubButtons() {
        fun mark(more: String = "") = show("""[{"entity": "climate.hall", "select_attribute": "hvac_modes"$more}]""").sub().icons().first()
        assertEquals("mdi:snowflake", mark().icon)
        assertEquals("one of its own", "mdi:cog", mark(""", "icon": "mdi:cog"""").icon)
        open("""[{"entity": "climate.hall", "select_attribute": "hvac_modes"}]""")
        assertEquals(listOf("mdi:power", "mdi:fire", "mdi:snowflake"), menu()!!.dropdownRows().map { r -> ParityViews.all(r).filterIsInstance<MdiIconView>().single().icon })
        menu()!!.dropdownRows()[1].performClick()
        assertEquals(listOf("climate.set_hvac_mode {entity_id=climate.hall, hvac_mode=heat}"), did)
    }

    /** components/dropdown/styles.css. */
    @Test fun itLooksLikeBubbles() {
        val v = open()
        val surface = (menu()!!.contentView as HaDropdown).surface
        assertEquals("the least width, though the button is narrower", 200, surface.width)
        assertEquals("three rows of 48 px, 8 px over and under them", 3 * 48 + 16, surface.height)
        val rows = menu()!!.dropdownRows()
        assertEquals(listOf(8, 192), rows[0].let { listOf(it.left, it.right) })
        assertEquals(32f, (surface.background as GradientDrawable).cornerRadius)
        assertEquals(24f, (rows[1].background as GradientDrawable).cornerRadius)
        val at = IntArray(2).also(v.sub()::getLocationOnScreen)
        val on = IntArray(2).also(surface::getLocationOnScreen)
        assertEquals("right under it", at[1] + v.sub().height, on[1])
        val texts = rows.map { r -> ParityViews.all(r).filterIsInstance<TextView>().single() }
        assertEquals("all in the theme's text color", setOf(theme.primaryTextColor), texts.map { it.currentTextColor }.toSet())
        assertFalse(rows[0].isSelected)
    }
}
