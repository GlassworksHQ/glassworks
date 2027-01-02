/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.content.Context
import android.graphics.Insets
import android.os.SystemClock
import android.text.Spanned
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BrightnessDialView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaInputField
import dev.glassworks.engine.vitro.cards.MdLinkSpan
import dev.glassworks.engine.vitro.cards.asksForInput
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaFieldFocus
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.FreshFrames
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** A tap next to the field somebody types in leaves it, as in a browser: its text goes out once, and the keyboard goes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34], application = Application::class)
class TapElsewhereTest {
    @get:Rule val frames = FreshFrames()

    private lateinit var activity: Activity

    @Before fun controlFrames() {
        // Robolectric needs the first traversal to attach the window before it can give it focus.
        activity = Robolectric.buildActivity(Activity::class.java).setup().windowFocusChanged(true).get()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun advance(ms: Long = 16) {
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
        var left = ms
        while (left > 0) {
            val step = minOf(left, 16L)
            idleMainFor(step, deadline)
            left -= step
        }
    }

    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private lateinit var frame: TouchedFrame
    private val keyboard get() = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun state(id: String, state: String, vararg attributes: Pair<String, Any?>) = store.putLocal(EntityState(id, state, attributes.toMap()))

    private fun row(vararg entities: String) = """{"type":"entities","entities":[${entities.joinToString { "\"$it\"" }}]}"""

    private fun page(cards: String): VitroView {
        state("todo.shopping", "0", "supported_features" to 127)
        state("input_text.note", "old", "min" to 0, "max" to 100, "mode" to "text")
        state("input_text.other", "else", "min" to 0, "max" to 100, "mode" to "text")
        state("input_text.pin", "1234", "min" to 0, "max" to 100, "mode" to "password")
        state("input_number.level", "5", "min" to 0, "max" to 10, "step" to 1, "mode" to "box")
        state("number.boiler", "5", "min" to 0, "max" to 10, "step" to 1, "mode" to "box")
        state("input_datetime.alarm", "06:30:00", "has_time" to true, "has_date" to false, "hour" to 6, "minute" to 30)
        state("alarm_control_panel.home", "disarmed", "code_format" to "text", "supported_features" to 3)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.hideHeader = false
        vv.useTestSession(callService = { d, s, data, _ -> calls += "$d.$s $data" }, fetchHistory = { _, _, done -> done(emptyMap()) })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(
            """{"views":[{"title":"Home","path":"home","cards":[$cards]},{"title":"Other","path":"other","cards":[{"type":"markdown","content":"Other"}]}]}""")), "home")
        frame = TouchedFrame(activity)
        frame.addView(vv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        activity.setContentView(frame)
        settle()
        return vv
    }

    private fun settle() {
        repeat(3) {
            advance()
            frame.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, 1440, 900)
        }
        advance()
    }

    private fun all(from: View): List<View> = listOf(from) + ((from as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun VitroView.shown(): List<View> = all(viewCache[currentViewIndex]!!)
    private val VitroView.fields get() = shown().filterIsInstance<EditText>()

    private fun send(to: View, action: Int, x: Float, y: Float, down: Long) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        to.dispatchTouchEvent(e)
        e.recycle()
    }

    /** The middle of [v], in the frame. */
    private fun middle(v: View): Pair<Float, Float> {
        val a = IntArray(2).also(v::getLocationInWindow)
        val b = IntArray(2).also(frame::getLocationInWindow)
        return a[0] - b[0] + v.width / 2f to a[1] - b[1] + v.height / 2f
    }

    private fun tap(v: View) = middle(v).let { (x, y) -> tap(x, y) }

    private fun tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        send(frame, MotionEvent.ACTION_DOWN, x, y, down)
        send(frame, MotionEvent.ACTION_UP, x, y, down)
        advance()
    }

    private fun drag(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        send(frame, MotionEvent.ACTION_DOWN, x, y, down)
        for (i in 1..6) send(frame, MotionEvent.ACTION_MOVE, x, y - 20f * i, down)
        send(frame, MotionEvent.ACTION_UP, x, y - 120f, down)
        advance()
    }

    /** Somebody types [text] with the keyboard open. */
    private fun EditText.types(text: String) {
        assertTrue(requestFocus())
        keyboard.showSoftInput(this, 0)
        setText(text)
        advance()
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    /** An empty place of the page, far from every card's controls. */
    private fun tapNothing() = tap(1430f, 890f)

    private fun assertLeft(field: EditText) {
        assertFalse("the focus went", field.isFocused)
        assertFalse("nothing else types", frame.findFocus()?.onCheckIsTextEditor() == true)
        assertFalse("the keyboard went", shadowOf(keyboard).isSoftInputVisible)
    }

    @Test
    fun anotherTabSendsTheTextFirstAndOnce() {
        val vv = page(row("input_text.note"))
        val field = vv.fields.single()
        field.types("new")
        tap(all(vv.header).single { it.contentDescription == "Other" && it.isClickable })
        settle()
        assertEquals("the other view is open", 1, vv.currentViewIndex)
        assertEquals(1, calls.size)
        assertTrue(calls.single(), calls.single().startsWith("input_text.set_value") && "\"new\"" in calls.single())
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test
    fun eachKindOfRowSendsOnceAsAnEmptyPlaceIsTapped() {
        for ((entity, typed, said) in listOf(
            Triple("input_text.note", "new", "\"new\""), Triple("input_number.level", "7", "7"),
            Triple("number.boiler", "7", "7"), Triple("input_datetime.alarm", "07", "07:30:00"),
        )) {
            calls.clear()
            val vv = page(row(entity))
            val field = vv.fields.first()
            field.types(typed)
            tapNothing()
            assertEquals("$entity: $calls", 1, calls.size)
            assertTrue("$entity: $calls", said in calls.single())
            assertLeft(field)
            tapNothing()
            vv.navigateToView("other"); settle()
            assertEquals("$entity, left again: $calls", 1, calls.size)
        }
    }

    @Test
    fun aTapOnTheOtherPartOfATimeSendsItOnceWithTheFocusThere() {
        val vv = page(row("input_datetime.alarm"))
        vv.fields[0].types("07")
        vv.fields[1].let { tap(it); it.requestFocus() }
        advance()
        assertEquals("$calls", 1, calls.size)
        assertTrue("the keyboard stays for the next field", shadowOf(keyboard).isSoftInputVisible)
    }

    @Test
    fun anUnchangedValueAndANumberThatIsNoneSendNothing() {
        for ((entity, typed) in listOf("input_text.note" to "old", "input_number.level" to "5", "input_number.level" to "", "input_number.level" to "-", "input_datetime.alarm" to "99")) {
            calls.clear()
            val vv = page(row(entity))
            val field = vv.fields.first()
            field.types(typed)
            tapNothing()
            assertEquals("$entity '$typed'", emptyList<String>(), calls)
            assertLeft(field)
        }
    }

    /** hui-input-text-entity-row.ts sends any text that isn't the state, an empty one too, but no "unknown". */
    @Test
    fun anEmptyTextIsSentAndUnknownGoesBack() {
        val vv = page(row("input_text.note"))
        vv.fields.single().types("")
        tapNothing()
        assertEquals("$calls", 1, calls.size)
        calls.clear()
        val again = page(row("input_text.note"))
        again.fields.single().types("unknown")
        tapNothing()
        assertEquals(emptyList<String>(), calls)
        assertEquals("old", again.fields.single().text.toString())
    }

    @Test
    fun theKeyboardsDoneAndATapAfterItSendOnce() {
        val vv = page(row("input_text.note"))
        vv.fields.single().types("new")
        vv.fields.single().onEditorAction(EditorInfo.IME_ACTION_DONE)
        advance()
        tapNothing()
        assertEquals("$calls", 1, calls.size)
    }

    @Test
    fun aScrollASecondFingerAndTheFieldItselfAreNoTapElsewhere() {
        val vv = page(row("input_text.note"))
        val field = vv.fields.single()
        field.types("new")
        val (x, y) = middle(field)
        drag(x, y)
        drag(1430f, 890f)
        tap(field)
        val down = SystemClock.uptimeMillis()
        send(frame, MotionEvent.ACTION_DOWN, 1430f, 890f, down)
        send(frame, MotionEvent.ACTION_CANCEL, 1430f, 890f, down)
        advance()
        assertTrue(field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aPasswordGoesOutOnDoneAlone() {
        val vv = page(row("input_text.pin"))
        val field = vv.fields.single()
        field.types("5678")
        tapNothing()
        assertLeft(field)
        assertEquals(emptyList<String>(), calls)
        state("input_text.pin", "9999", "min" to 0, "max" to 100, "mode" to "password")
        advance()
        assertEquals("it waits in its field", "5678", field.text.toString())
        field.requestFocus()
        field.onEditorAction(EditorInfo.IME_ACTION_DONE)
        advance()
        assertEquals("$calls", 1, calls.size)
        assertTrue("$calls", "5678" in calls.single())
    }

    @Test
    fun anAlarmsCodeStaysInItsField() {
        val vv = page("""{"type":"alarm-panel","entity":"alarm_control_panel.home"}""")
        val field = vv.fields.single()
        field.types("abc1")
        tapNothing()
        assertLeft(field)
        assertEquals("abc1", field.text.toString())
        assertEquals(emptyList<String>(), calls)
    }

    /** hui-todo-list-card.ts adds on Enter and on its +, which gives the field the focus back. */
    @Test
    fun aToDoItemIsAddedByItsButtonAndNotByLeaving() {
        val vv = page("""{"type":"todo-list","entity":"todo.shopping"}""")
        val field = vv.fields.single()
        field.types("Milk")
        tapNothing()
        assertLeft(field)
        assertEquals("Milk", field.text.toString())
        assertEquals(emptyList<String>(), calls)
        field.types("Milk")
        tap(vv.shown().first { it.isClickable && it.parent === field.parent && it !== field })
        assertTrue("for the next item", field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    @Test
    fun aDialogsFieldIsLeftToo() {
        val vv = page(row("input_text.note"))
        val ctx = vv.cardContext(vv.headerTheme(), 0)!!
        val sent = ArrayList<String>()
        val field = HaInputField(ctx, rejectUnknown = false).apply { bind("", "Name", "Name", disabled = false); onChange = { sent += it } }
        val root = FrameLayout(activity).apply { addView(field, FrameLayout.LayoutParams(300, 100)) }
        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(root)
        val window = dialog.window!!
        window.asksForInput(activity)
        dialog.show()
        advance()
        field.editor.types("Milk")
        val down = SystemClock.uptimeMillis()
        val (x, y) = root.width - 5f to root.height - 5f
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            window.callback.dispatchTouchEvent(e)
            e.recycle()
        }
        advance()
        assertEquals(listOf("Milk"), sent)
        assertFalse(field.editor.isFocused)
        dialog.dismiss()
    }

    // ---- under the open keyboard, scrolled on ----

    private val filler = (1..40).joinToString { """{"type":"markdown","content":"Line $it"}""" }

    private fun stack(vararg cards: String) = """{"type":"vertical-stack","cards":[${cards.joinToString()}]}"""

    /** Types in the first field and scrolls it away. Returns where the page is then. */
    private fun VitroView.typesAndScrollsAway(text: String): Int {
        fields.first().types(text)
        currentScroll()!!.scrollTo(0, 100_000)
        advance()
        return currentScroll()!!.scrollY.also { assertTrue("the page scrolls", it > 300) }
    }

    /** A tap is where the finger is, whether the field that's left asks for a layout (a text) or not (a number). */
    @Test @Config(sdk = [23, 26, 34])
    fun leavingAFieldThatIsScrolledAwayMovesNothing() {
        for ((entity, typed) in listOf("input_text.note" to "new", "input_number.level" to "7", "input_datetime.alarm" to "07")) {
            calls.clear()
            val vv = page(stack(row(entity), filler))
            val before = vv.typesAndScrollsAway(typed)
            val last = vv.shown().last { it.height in 1..200 && it.width > 100 }
            val touched = ArrayList<Pair<Int, Float>>()
            last.isClickable = true
            last.setOnTouchListener { _, e -> touched += e.actionMasked to e.y; false }
            tap(last)
            assertEquals("$entity: the page stays", before, vv.currentScroll()!!.scrollY)
            vv.currentScroll()!!.requestLayout()
            advance()
            assertEquals("$entity: after the next layout too", before, vv.currentScroll()!!.scrollY)
            assertEquals("$entity: $touched", listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), touched.map { it.first })
            assertEquals("$entity: both where the finger was", touched[0].second, touched[1].second, 0f)
            assertEquals("$entity: $calls", 1, calls.size)
            assertFalse("the keyboard went", shadowOf(keyboard).isSoftInputVisible)
        }
    }

    @Test @Config(sdk = [23, 26, 34])
    fun aSliderTappedThenTakesTheSameValue() {
        for ((card, slider) in listOf(
            """{"type":"tile","entity":"light.lamp","features":[{"type":"light-brightness"}]}""" to "HaHorizontalSliderView",
            """{"type":"custom:bubble-card","card_type":"button","button_type":"slider","entity":"light.lamp","slider_fill_orientation":"bottom","tap_to_slide":true}""" to "BubbleSliderFrame",
        )) {
            fun sent(typing: Boolean): List<String> {
                state("light.lamp", "on", "brightness" to 77, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")
                val vv = page(stack(row("input_number.level"), filler, card))
                if (typing) vv.typesAndScrollsAway("7") else vv.currentScroll()!!.scrollTo(0, 100_000)
                advance()
                val v = vv.shown().first { it.javaClass.simpleName == slider }
                calls.clear()
                val (x, y) = middle(v)
                tap(x + v.width * 0.25f, y - v.height * 0.25f)
                advance(3_000)
                return calls.filter { "light" in it }
            }
            val plain = sent(typing = false)
            assertEquals("$slider takes a tap: $plain", 1, plain.size)
            assertEquals(slider, plain, sent(typing = true))
        }
    }

    // ---- other ways to leave ----

    /** A web card takes the focus as the finger comes down (GeckoView.onTouchEvent). */
    private fun webCard() = object : View(activity) {
        init { isFocusable = true; isFocusableInTouchMode = true }
        override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN) requestFocus(); return true }
    }.also {
        frame.addView(it, FrameLayout.LayoutParams(200, 200, Gravity.BOTTOM or Gravity.END))
        it.z = 5f
        settle()
    }

    @Test
    fun aTapOnAWebCardClosesTheKeyboardToo() {
        val vv = page(row("input_text.note"))
        val web = webCard()
        vv.fields.single().types("new")
        tap(web)
        assertTrue(web.isFocused)
        assertEquals("$calls", 1, calls.size)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
    }

    private fun View.talkBackClicks() {
        assertTrue(performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        settle()
    }

    private fun VitroView.tab(name: String) = all(header).single { it.contentDescription == name && it.isClickable }

    /** TalkBack's double tap clicks without a touch. */
    @Test
    fun talkBacksClickSendsTheTextFirstAndOnce() {
        state("light.lamp", "on")
        for ((name, click) in listOf<Pair<String, (VitroView) -> View>>(
            "another tab" to { it.tab("Other") },
            "a card" to { vv -> vv.shown().first { it is CardSurface && it.isClickable } },
        )) {
            calls.clear()
            val vv = page(row("input_text.note") + """,{"type":"button","entity":"light.lamp","tap_action":{"action":"navigate","navigation_path":"/wall/other"}}""")
            val field = vv.fields.single()
            field.types("new")
            click(vv).talkBackClicks()
            assertEquals("$name: $calls", 1, calls.count { "\"new\"" in it })
            assertFalse(name, field.isFocused)
            assertFalse(name, shadowOf(keyboard).isSoftInputVisible)
        }
    }

    /** The text was sent, once, before [act] opens another view. */
    private fun sendsFirst(what: String, card: String, act: (VitroView) -> Unit) {
        state("light.lamp", "on", "brightness" to 77, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")
        calls.clear()
        val vv = page(row("input_text.note") + ",$card")
        val field = vv.fields.single()
        field.types("new")
        act(vv)
        assertFalse("$what leaves the field", field.isFocused)
        vv.navigateToView("other")
        settle()
        assertEquals("$what: $calls", 1, calls.count { "\"new\"" in it })
    }

    /** TalkBack's long press runs a card's `hold_action` without a touch or a click. The light card's dial has its own. */
    @Test
    fun talkBacksLongPressSendsTheTextFirst() {
        val hold = """"entity":"light.lamp","hold_action":{"action":"navigate","navigation_path":"/wall/other"}"""
        sendsFirst("a button card", """{"type":"button",$hold}""") { vv ->
            assertTrue(vv.shown().first { it is CardSurface && it.isLongClickable }.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        }
        sendsFirst("a light card", """{"type":"light",$hold}""") { vv ->
            assertTrue(vv.shown().filterIsInstance<BrightnessDialView>().single().performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        }
    }

    /** TalkBack opens a link in a text through its span, as TextView's own accessibility action does. */
    @Test
    fun talkBackOnAMarkdownLinkSendsTheTextFirst() =
        sendsFirst("a link", """{"type":"markdown","content":"[Go](/wall/other)"}""") { vv ->
            val (text, link) = vv.shown().filterIsInstance<TextView>().firstNotNullOf { t ->
                (t.text as? Spanned)?.getSpans(0, t.text.length, MdLinkSpan::class.java)?.firstOrNull()?.let { t to it }
            }
            link.onClick(text)
        }

    @Test
    fun talkBacksClickInTheFieldsOwnBoxStaysInIt() {
        val vv = page("""{"type":"todo-list","entity":"todo.shopping"}""")
        val field = vv.fields.single()
        field.types("Milk")
        vv.shown().first { it.isClickable && it.parent === field.parent && it !== field }.talkBackClicks()
        assertTrue("for the next item", field.isFocused)
        assertTrue(shadowOf(keyboard).isSoftInputVisible)
    }

    /** A real keyboard: Tab goes on to a tab, Enter opens it. */
    @Test
    fun enterOnAnotherTabSendsTheTextOnce() {
        val vv = page(row("input_text.note"))
        vv.fields.single().types("new")
        val tab = vv.tab("Other")
        assertTrue(tab.requestFocusFromTouch())
        advance()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) tab.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))
        settle()
        assertEquals(1, vv.currentViewIndex)
        assertEquals("$calls", 1, calls.size)
    }

    /** Nobody left the field: the panel went to another view by itself. What's half typed isn't sent, as on Home Assistant's page. */
    @Test @Config(sdk = [34], qualifiers = "w1440dp-h900dp")
    fun aViewThatChangesByItselfSendsNothingAndTakesTheKeyboardAlong() {
        val vv = page("""{"type":"entities","entities":[${(1..14).joinToString { "\"input_text.note\"" }}]}""")
        vv.fields.last().types("new")
        keyboardCovers(450)
        assertTrue("the page moved up", frame.scrollY > 0)
        vv.navigateToView("other")
        settle()
        assertEquals("the new view starts at its top", 0, frame.scrollY)
        assertFalse(shadowOf(keyboard).isSoftInputVisible)
        assertEquals(emptyList<String>(), calls)
    }

    private fun keyboardCovers(px: Int) {
        val at = IntArray(2).also(frame::getLocationInWindow)
        val under = frame.rootView.height - at[1] - frame.height
        frame.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px + under)).build())
        advance()
    }

    /** Passwords and codes go out on Done or their own button alone, whichever way their field is left. */
    @Test
    fun noWayOfLeavingSendsAPasswordOrACode() {
        val cards = listOf(row("input_text.pin"), """{"type":"alarm-panel","entity":"alarm_control_panel.home"}""")
        val ways = listOf<Pair<String, (VitroView) -> Unit>>(
            "a tap" to { tapNothing() },
            "a web card" to { tap(webCard()) },
            "TalkBack on a tab" to { it.tab("Other").talkBackClicks() },
            "a keyboard" to { vv -> vv.tab("Other").let { it.requestFocusFromTouch(); advance(); it.performClick() } },
            "Back" to { HaFieldFocus.leaveIn(frame) },
            "the panel itself" to { it.navigateToView("other") },
            "a turn" to { frame.measure(exactly(900), exactly(1440)); frame.layout(0, 0, 900, 1440) },
        )
        for (card in cards) for ((name, leave) in ways) {
            calls.clear()
            val vv = page(card)
            vv.fields.first().types("5678")
            leave(vv)
            settle()
            advance(5_000)
            assertEquals("$name, $card", emptyList<String>(), calls)
        }
    }

    private fun exactly(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)

    @Test
    fun noWayOfLeavingSendsADialogsCode() {
        val vv = page(row("input_text.note"))
        for (numeric in listOf(true, false)) {
            val sent = ArrayList<String>()
            val code = EnterCodeView(vv.cardContext(vv.headerTheme(), 0)!!, numeric, "Unlock", "Unlock", onSubmit = { sent += it }, onCancel = {})
            frame.addView(code)
            settle()
            code.codeInput.types("1234")
            HaFieldFocus.leaveIn(frame)
            code.codeInput.requestFocus()
            vv.tab("Other").talkBackClicks()
            code.codeInput.requestFocus()
            code.visibility = View.GONE
            frame.removeView(code)
            settle()
            assertEquals("numeric=$numeric", emptyList<String>(), sent)
        }
        assertEquals(emptyList<String>(), calls)
    }
}
