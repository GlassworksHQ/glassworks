/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
import android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmModesSelect
import dev.glassworks.engine.hideBars
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.KeypadGrid
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.testing.PasswordDots
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/**
 * HA's code dialog (`dialog-enter-code`, frontend 20261125.1) drawn natively ([HaCodeDialog]), and the alarm's More
 * Info that opens it (`more-info-alarm_control_panel`): the keypad for a number code, the field and footer for a text
 * one, HA's grid order, TalkBack names, and the modes select that asks for a code before it arms.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp")
class HaCodeDialogTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private var epoch = 0L
    private var connected = true
    private val connections = mutableListOf<Long>()
    private val messages = mutableListOf<String>()
    private val watchers = mutableSetOf<(Boolean) -> Unit>()
    private var serviceAnswer: ((Boolean) -> Unit)? = null
    private val ws = ArrayList<JSONObject>()
    private var wsAnswer: (JSONObject) -> Any? = { null }

    @Before @After fun forget() {
        HaCodeDialog.lastShown = null
        HaCodeDialog.lastView = null
    }

    private fun ctx(dark: Boolean = true) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Triple(d, s, data) },
        callServiceThen = { d, s, data, _, done ->
            calls += Triple(d, s, data)
            connections += epoch
            serviceAnswer = done
        },
        haConnected = { connected },
        haConnectionEpoch = { epoch },
        watchConnection = { watch -> watchers.add(watch); { watchers.remove(watch) } },
        showToast = { messages += it.message },
        callWs = { msg, done -> ws += msg; done(true, wsAnswer(msg), null) },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(v: View, root: View): Boolean {
        var c: View? = v
        while (c != null && c !== root) {
            if (c.visibility != View.VISIBLE) return false
            c = c.parent as? View
        }
        return true
    }
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { shown(it, v) && it.text.isNotEmpty() }.map { it.text.toString() }

    private fun ask(format: String?, title: String = "Disarm"): Pair<MutableList<String>, IntArray> {
        val codes = ArrayList<String>()
        val cancels = IntArray(1)
        HaCodeDialog.ask(ctx(), format, title, title, onCancel = { cancels[0]++ }) { codes += it }
        idle()
        return codes to cancels
    }

    @Test fun aNumberCodeGetsHasKeypadInItsGridOrder() {
        val (codes, cancels) = ask("number")
        val view = HaCodeDialog.lastView!!
        assertTrue(HaCodeDialog.lastShown!!.isShowing)
        assertTrue(view.numeric)
        // The title, the field's label, the digits: no footer buttons for a number code.
        val shownTexts = texts(view)
        assertTrue(shownTexts.toString(), "Disarm" in shownTexts && "Code" in shownTexts)
        assertNull(view.cancelButton)
        // 1-9, then Clear, 0, Submit (HA's CSS grid pins Clear to row 4), three to a row.
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "clear", "0", "submit"), view.keys.keys.toList())
        assertEquals(3, view.columns)
        val k = view.keys
        val dp = activity.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((960 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((480 * dp).toInt(), View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        assertEquals("56 px keys", 56f, k.getValue("5").width / dp, 0.5f)
        assertEquals("24 px apart", 80f, (k.getValue("2").left - k.getValue("1").left) / dp, 0.5f)
        assertEquals("Clear starts the last row", k.getValue("1").left, k.getValue("clear").left)
        assertEquals(k.getValue("clear").top, k.getValue("submit").top)
        // TalkBack names every key: the digit, Clear, and Submit by the action.
        assertEquals("7", k.getValue("7").contentDescription)
        assertEquals("Clear", k.getValue("clear").contentDescription)
        assertEquals("Disarm", k.getValue("submit").contentDescription)
        assertEquals("Close", view.closeButton.contentDescription)
        // A wall panel's window (480 px tall) is HA's bottom sheet, and the field isn't focused (no keyboard).
        assertFalse(view.wide)
        assertFalse(view.autofocus)
        assertFalse(view.codeInput.isFocused)

        // Clear is disabled until something is typed; the keys append, Clear empties.
        assertFalse(k.getValue("clear").isEnabled)
        k.getValue("1").performClick(); k.getValue("9").performClick()
        assertEquals("19", view.code)
        assertTrue(k.getValue("clear").isEnabled)
        k.getValue("clear").performClick()
        assertEquals("", view.code)
        assertFalse(k.getValue("clear").isEnabled)
        "2468".forEach { k.getValue(it.toString()).performClick() }
        assertEquals("masked", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, view.codeInput.inputType)
        k.getValue("submit").performClick()
        idle()
        assertEquals(listOf("2468"), codes)
        assertEquals(0, cancels[0])
        assertFalse(HaCodeDialog.lastShown!!.isShowing)
    }

    /**
     * The code lives only until the dialog is answered: HaCodeDialog outlives every page, and its content (which a test
     * or a leak may still hold) keeps the field. Submitted, cancelled or closed with its page, the field is empty.
     */
    @Test fun aRevealedCodeIsMaskedBeforeTheClearNotification() = checkClear(false)

    @Test fun keypadClearMasksTheCodeAndRestoresTheEye() = checkClear(true)

    @Test fun codesAreNeitherSavedNorOfferedToAutofillOrKeyboardLearning() {
        for (format in listOf("number", "text")) {
            val input = codeDialog(format).codeInput
            assertFalse(input.isSaveEnabled)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, input.importantForAutofill)
            assertTrue(input.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        }
    }

    private fun checkClear(keypad: Boolean) {
        val view = codeDialog("number")
        all(view).single { it.contentDescription == "Show password" }.performClick()
        val input = view.codeInput
        input.text.append("2468")
        val mask = android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        assertEquals(0, input.inputType and mask)
        var masked = false
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (count > 0 && after == 0) masked = input.inputType and mask != 0
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        if (keypad) view.keys.getValue("clear").performClick() else view.forgetCode()
        assertTrue(masked)
        if (keypad) assertTrue(all(view).any { it.contentDescription == "Show password" })
        assertEquals("", view.code)
    }

    @Test fun undoCannotRestoreAForgottenCode() {
        for (format in listOf("number", "text")) {
            ask(format)
            val view = HaCodeDialog.lastView!!
            view.codeInput.text.append("2468")
            assertEquals("2468", view.code)
            view.forgetCode()
            view.codeInput.onTextContextMenuItem(android.R.id.undo)
            assertEquals(format, "", view.code)
            HaCodeDialog.lastShown!!.dismiss()
        }
    }

    @Test fun theTypedCodeIsForgottenOnceSubmitted() {
        val (codes, _) = ask("number")
        val view = HaCodeDialog.lastView!!
        "2468".forEach { view.keys.getValue(it.toString()).performClick() }
        view.keys.getValue("submit").performClick()
        idle()
        assertEquals("the code still reaches the action", listOf("2468"), codes)
        assertEquals("the field forgot it", "", view.code)
    }

    @Test fun theTypedCodeIsForgottenOnceCancelled() {
        val (codes, cancels) = ask("text")
        val view = HaCodeDialog.lastView!!
        view.codeInput.setText("hunter2")
        view.cancelButton!!.performClick()
        idle()
        assertEquals(1, cancels[0])
        assertTrue(codes.isEmpty())
        assertEquals("", view.code)
    }

    /** The page going away (VitroEngine.close) closes its code dialog, runs neither callback and forgets the code. */
    @Test fun closingForThePageDismissesItAndForgetsTheCode() {
        val (codes, cancels) = ask("number")
        val dialog = HaCodeDialog.lastShown!!
        val view = HaCodeDialog.lastView!!
        "1357".forEach { view.keys.getValue(it.toString()).performClick() }
        // Another activity's close leaves it be.
        HaCodeDialog.closeFor(Robolectric.buildActivity(Activity::class.java).setup().get())
        idle()
        assertTrue(dialog.isShowing)
        assertEquals("1357", view.code)

        HaCodeDialog.closeFor(activity)
        idle()
        assertFalse(dialog.isShowing)
        assertEquals("", view.code)
        assertTrue("no code sent", codes.isEmpty())
        assertEquals("no cancel either: the page is gone", 0, cancels[0])
    }

    @Test fun theShowToggleUnmasksANumberCode() {
        ask("number")
        val view = HaCodeDialog.lastView!!
        val toggle = all(view).single { it.contentDescription == "Show password" }
        toggle.performClick()
        assertEquals(InputType.TYPE_CLASS_NUMBER, view.codeInput.inputType)
        assertEquals("Hide password", toggle.contentDescription)
    }

    @Test fun aCodeStandsAsDotsUntilItIsShown() {
        ask("text")
        PasswordDots.check("a text code", HaCodeDialog.lastView!!.codeInput)
        HaCodeDialog.lastView!!.cancelButton!!.performClick()
        idle()
        ask("number")
        val view = HaCodeDialog.lastView!!
        PasswordDots.check("a number code", view.codeInput)
        val toggle = all(view).single { it.contentDescription == "Show password" }
        toggle.performClick()
        view.codeInput.setText("1234")
        assertEquals("shown when asked", "1234", PasswordDots.drawn(view.codeInput))
        toggle.performClick()
        PasswordDots.check("hidden again", view.codeInput)
    }

    @Test fun closingItCancelsOnceAndSendsNothing() {
        val (codes, cancels) = ask("number")
        val view = HaCodeDialog.lastView!!
        view.keys.getValue("4").performClick()
        view.closeButton.performClick()
        idle()
        assertEquals(1, cancels[0])
        assertTrue(codes.isEmpty())
        // The scrim too, in another dialog.
        val (codes2, cancels2) = ask("number")
        HaCodeDialog.lastView!!.performClick()
        idle()
        assertEquals(1, cancels2[0])
        assertTrue(codes2.isEmpty())
    }

    @Test fun aTextCodeGetsTheFieldAndHasFooter() {
        val (codes, cancels) = ask("text", title = "Unlock")
        val view = HaCodeDialog.lastView!!
        assertFalse(view.numeric)
        assertTrue("no keypad", view.keys.isEmpty())
        assertEquals(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, view.codeInput.inputType)
        assertEquals("Cancel", view.cancelButton!!.contentDescription)
        assertEquals("Unlock", view.submitButton!!.contentDescription)
        view.codeInput.setText("open sesame")
        view.submitButton!!.performClick()
        idle()
        assertEquals(listOf("open sesame"), codes)
        assertEquals(0, cancels[0])
        val (_, cancels2) = ask("text")
        HaCodeDialog.lastView!!.cancelButton!!.performClick()
        idle()
        assertEquals(1, cancels2[0])
    }

    @Test fun aShortWindowLaysTheKeypadOutInSixColumns() {
        // `@media (max-height: 450px)`: Clear ends the first row.
        assertEquals(listOf("1", "2", "3", "4", "5", "clear", "6", "7", "8", "9", "0", "submit"), KeypadGrid.order(6))
    }

    @Config(qualifiers = "w1280dp-h800dp")
    @Test fun aLargeWindowGetsTheCentredDialogWithTheFieldFocused() {
        ask("number")
        val view = HaCodeDialog.lastView!!
        assertTrue(view.wide)
        assertTrue(view.autofocus)
    }

    @Config(qualifiers = "w1080dp-h720dp")
    @Test fun parityKeepsTheFocusedCodeFieldStillAcrossCaptures() {
        val input = codeDialog("text").codeInput
        assertTrue(input.requestFocus())
        assertTrue(input.isCursorVisible)
        // The dialog has its own window, separate from the page the capture starts at.
        assertFalse(input.rootView === activity.window.decorView)
        fun capture(selection: Int) {
            VitroDump.holdStill(activity.window.decorView, "code-text")
            assertFalse(input.isCursorVisible)
            assertTrue(input.isFocused)
            assertEquals(selection, input.selectionStart)
        }
        capture(0)
        input.setText("abc")
        input.setSelection(1)
        input.isCursorVisible = true
        capture(1)
    }

    private fun codeDialog(format: String): EnterCodeView {
        ask(format)
        val view = HaCodeDialog.lastView!!
        val screen = activity.resources.displayMetrics
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        view.measure(exact(screen.widthPixels), exact(screen.heightPixels))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun EnterCodeView.codeLabel() = all(this).filterIsInstance<TextView>().single { it.text.toString() == "Code" }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun keypadCentersAnOddSizedDigitAtTheNearestPixel() {
        val key = codeDialog("number").keys.getValue("2") as ViewGroup
        val digit = key.getChildAt(0)
        // Gecko's 1.5× capture has a 21 × 43 device-pixel digit in an 84 × 84 key.
        digit.layoutParams = digit.layoutParams.apply { width = 21; height = 43 }
        val exact = View.MeasureSpec.makeMeasureSpec(84, View.MeasureSpec.EXACTLY)
        key.measure(exact, exact)
        key.layout(0, 0, 84, 84)
        assertEquals(32, digit.left)
        assertEquals(21, digit.top)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun passwordToggleHasTheInputEndPaddingAndIconButtonColor() {
        val v = codeDialog("number")
        val toggle = all(v).single { it.contentDescription == "Show password" }
        val eye = all(toggle).filterIsInstance<MdiIconView>().single()
        assertEquals(72, toggle.width)
        assertEquals(24, v.codeInput.width - toggle.right)
        assertTrue(v.codeInput.paddingEnd >= toggle.width + 24)
        assertEquals(0xffcccccc.toInt(), eye.tintColor)
        toggle.performClick()
        assertEquals(0xffcccccc.toInt(), eye.tintColor)
    }

    @Test fun bareKeypadDigitsUseTheButtonFillOverTheTextInBothThemes() {
        for (dark in listOf(false, true)) {
            HaCodeDialog.ask(ctx(dark), "number", "Arm", "Arm", onCancel = {}) {}
            val v = HaCodeDialog.lastView!!
            val ink = if (dark) 194 else 54
            for (number in 0..9) {
                val digit = all(v.keys.getValue(number.toString())).filterIsInstance<TextView>().single()
                assertEquals(Color.rgb(ink, ink, ink), digit.currentTextColor)
                assertEquals(1f, digit.alpha, 0f)
            }
            HaCodeDialog.lastShown!!.dismiss()
        }
    }

    @Test fun compactCodeLabelUsesTheSecondaryTextColorUntilFocus() {
        for (dark in listOf(false, true)) {
            HaCodeDialog.ask(ctx(dark), "text", "Unlock", "Unlock", onCancel = {}) {}
            val v = HaCodeDialog.lastView!!
            val ink = if (dark) 155 else 94
            assertEquals(Color.rgb(ink, ink, ink), v.codeLabel().currentTextColor)
            v.codeInput.requestFocus()
            assertEquals(ctx(dark).theme.primaryColor, v.codeLabel().currentTextColor)
            HaCodeDialog.lastShown!!.dismiss()
        }
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun codeHeaderCentersTheCloseButtonAndTitleInThePaddedMinimum() {
        val v = codeDialog("number")
        assertEquals(102, v.headerChromeView.height)
        assertEquals(15, v.closeButton.top)
        val title = all(v.headerChromeView).filterIsInstance<TextView>().single()
        assertEquals(33, title.top)
        assertEquals(36, title.height)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun numericInputLeavesItsBottomPaddingBeforeTheKeypad() {
        val v = codeDialog("number")
        val field = v.codeInput.parent as View
        val keypad = v.keys.getValue("1").parent as View
        assertEquals(84, field.height)
        assertEquals(30, keypad.top - field.bottom)
        assertEquals(732, v.panel.height)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi")
    fun centeredTextCodeFocusRaisesTheLabelAndLeavesSpaceBeforeTheFooter() {
        val v = codeDialog("text")
        assertTrue(v.codeInput.isFocused)
        val label = v.codeLabel()
        assertEquals(15f, label.textSize, 0f)
        assertEquals(18, label.top)
        assertEquals(336, v.panel.height)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun textSheetAt720HonorsTheSlottedAutofocusRequest() {
        val v = codeDialog("text")
        assertFalse(v.wide)
        // dialog-enter-code sets autofocus above 450 x 500, even in a sheet (#2554).
        assertTrue(v.codeInput.isFocused)
        val mode = HaCodeDialog.lastShown!!.window!!.attributes.softInputMode
        assertEquals(SOFT_INPUT_STATE_VISIBLE, mode and SOFT_INPUT_MASK_STATE)
        assertEquals(15f, v.codeLabel().textSize, 0f)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    fun numberSheetAt720FocusesTheFieldButUsesItsOwnKeypad() {
        val v = codeDialog("number")
        assertFalse(v.wide)
        assertTrue(v.codeInput.isFocused)
        val mode = HaCodeDialog.lastShown!!.window!!.attributes.softInputMode
        assertEquals(SOFT_INPUT_STATE_ALWAYS_HIDDEN, mode and SOFT_INPUT_MASK_STATE)
        assertEquals(15f, v.codeLabel().textSize, 0f)
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun numberSheetRaisesTheLabelForAKeypadValueWithoutFocusing() {
        val v = codeDialog("number")
        assertFalse(v.codeInput.isFocused)
        assertEquals(21f, v.codeLabel().textSize, 0f)
        assertEquals(30, v.codeLabel().top)
        v.keys.getValue("1").performClick()
        assertFalse(v.codeInput.isFocused)
        assertEquals(15f, v.codeLabel().textSize, 0f)
        v.keys.getValue("clear").performClick()
        assertEquals(21f, v.codeLabel().textSize, 0f)
    }

    @Test @Config(sdk = [29], qualifiers = "w720dp-h1280dp-port-hdpi")
    fun fullscreenTextSheetKeepsTheFieldAndActionsAboveTheKeyboard() = checkKeyboard(454)

    @Test @Config(sdk = [29], qualifiers = "w1080dp-h720dp-land-hdpi")
    fun fullscreenTextDialogKeepsTheFieldAndActionsAboveTheKeyboard() = checkKeyboard(432)

    @Test @Config(sdk = [30], qualifiers = "w720dp-h1280dp-port-hdpi")
    fun fullscreenTextSheetUsesImeInsetsOnAndroid11() = checkKeyboard(454, useInsets = true)

    @Test @Config(sdk = [35], qualifiers = "w720dp-h1280dp-port-hdpi")
    fun edgeToEdgeTextSheetAvoidsTheKeyboardEvenWithVisibleBars() {
        activity.applicationInfo.targetSdkVersion = 35
        checkKeyboard(454, useInsets = true, barsVisible = true)
    }

    @Test @Config(sdk = [34], qualifiers = "w720dp-h1280dp-port-hdpi")
    fun visibleNavigationBarLetsTheResizedWindowAccountForTheKeyboardOnce() = checkResizedWindow(target = 35)

    @Test @Config(sdk = [35], qualifiers = "w720dp-h1280dp-port-hdpi")
    fun olderTargetsStillUseTheResizedWindowOnAndroid15() = checkResizedWindow(target = 34)

    /** The Aqara S1 Plus: 960 x 480 CSS px, and its keyboard, 399 px high. The field lay under the button bar, all but its label (#4189). */
    @Test @Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi")
    fun aLowScreenKeepsTheWholeFieldAboveTheKeyboard() = checkKeyboard(399)

    @Test @Config(sdk = [30], qualifiers = "w960dp-h480dp-land-hdpi")
    fun aLowScreenKeepsTheWholeFieldOnAndroid11() = checkKeyboard(399, useInsets = true)

    /** With even less room the title goes, not the field. */
    @Test @Config(sdk = [29], qualifiers = "w960dp-h480dp-land-hdpi")
    fun aTallKeyboardTakesTheTitle() = checkKeyboard(480, title = false)

    private fun checkResizedWindow(target: Int) {
        activity.applicationInfo.targetSdkVersion = target
        activity.hostBarVisibility(status = false, navigation = true)
        val v = codeDialog("text")
        val available = v.height - 454
        // The decor fits system windows and adjustResize has already excluded the keyboard.
        v.dispatchApplyWindowInsets(imeInsets(454))
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        v.measure(exact(v.width), exact(available))
        v.layout(0, 0, v.measuredWidth, available)
        assertEquals(available, v.panel.top + v.footerChromeView!!.bottom)
        assertEquals(0, v.paddingBottom)
    }

    private fun imeInsets(bottom: Int) = android.view.WindowInsets.Builder()
        .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, bottom))
        .build()

    private fun checkKeyboard(keyboardHeight: Int, useInsets: Boolean = false, barsVisible: Boolean = false, title: Boolean = true) {
        if (useInsets) {
            if (!barsVisible) activity.window.hideBars()
            activity.hostBarVisibility(status = barsVisible, navigation = barsVisible)
        } else {
            activity.window.addFlags(FLAG_FULLSCREEN)
        }
        val v = codeDialog("text")
        val screen = shadowOf(v.display)
        val h = v.height
        val w = v.width
        val original = v.panel.bottom
        fun layout(height: Int) {
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            v.measure(exact(w), exact(height))
            v.layout(0, 0, w, height)
        }
        fun checkAbove(imeTop: Int) {
            for (control in listOf(v.codeInput, v.cancelButton!!, v.submitButton!!, v.footerChromeView!!)) {
                val bounds = android.graphics.Rect()
                control.getDrawingRect(bounds)
                v.offsetDescendantRectToMyCoords(control, bounds)
                assertTrue("$bounds must fit above the keyboard at $imeTop", bounds.top >= 0 && bounds.bottom <= imeTop)
            }
        }

        fun keyboard(bottom: Int) {
            if (useInsets) {
                v.dispatchApplyWindowInsets(imeInsets(bottom))
            } else {
                // Fullscreen ignores adjustResize. ShadowView takes the visible frame from the display.
                screen.setHeight(h - bottom)
                v.viewTreeObserver.dispatchOnGlobalLayout()
            }
            layout(h)
        }

        val imeTop = h - keyboardHeight
        try {
            keyboard(keyboardHeight)
            if (barsVisible) assertEquals(imeTop, v.panel.top + v.footerChromeView!!.bottom)
            checkAbove(imeTop)
            // Whole in the scroller it's in: what a scroller cuts off keeps its bounds.
            val seen = android.graphics.Rect()
            val field = v.codeInput.parent as View
            assertTrue(field.getLocalVisibleRect(seen))
            assertEquals("the whole field", android.graphics.Rect(0, 0, field.width, field.height), seen)
            assertEquals(if (title) View.VISIBLE else View.GONE, v.headerChromeView.visibility)
            // TalkBack has the window's title either way, and goes from the field to Cancel to the action.
            assertEquals("Disarm", HaCodeDialog.lastShown!!.window!!.attributes.title.toString())
            fun place(x: View) = android.graphics.Rect().also { x.getDrawingRect(it); v.offsetDescendantRectToMyCoords(x, it) }
            assertTrue(place(v.codeInput).bottom <= place(v.cancelButton!!).top)
            assertTrue(place(v.cancelButton!!).right <= place(v.submitButton!!).left)
            if (v.autofocus) assertTrue(v.codeInput.isFocused)
        } finally {
            keyboard(0)
        }
        assertEquals("restore after IME dismissal", original, v.panel.bottom)
    }

    @Test @Config(sdk = [29])
    fun codeDialogKeepsTheImmersivePanelWindow() {
        activity.window.addFlags(FLAG_FULLSCREEN)
        codeDialog("number")
        assertEquals(FLAG_FULLSCREEN, HaCodeDialog.lastShown!!.window!!.attributes.flags and FLAG_FULLSCREEN)
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun codeBackdropDimsWhiteLikeHomeAssistant() {
        val v = codeDialog("text")
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        v.draw(Canvas(bitmap))
        assertEquals(0xffadadad.toInt(), bitmap.getPixel(0, 0))
        bitmap.recycle()
    }

    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun centeredCodeDialogCastsAShadow() {
        val v = codeDialog("text")
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        v.draw(Canvas(bitmap))
        val y = v.panel.bottom + 8
        assertTrue(Color.red(bitmap.getPixel(v.width / 2, y)) < Color.red(bitmap.getPixel(0, y)))
        bitmap.recycle()
    }

    // ---- The alarm's More Info ----

    private fun alarm(state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState("alarm_control_panel.house", state, mapOf("supported_features" to 3, *attrs)))

    private fun sheet(): MoreInfoSheet {
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show("alarm_control_panel.house")
        idle()
        return sheet
    }

    private fun protectedDisarm(): MoreInfoSheet {
        alarm("armed_away", "code_format" to "number", "code_arm_required" to false)
        val sheet = sheet()
        all(sheet).filterIsInstance<AlarmModesSelect>().single().options.getValue("disarmed").performClick()
        return sheet
    }

    @Test fun lateDisarmLookupCannotOvertakeArming() {
        wsAnswer = { JSONObject("""{"options":{"alarm_control_panel":{"default_code":"configured"}}}""") }
        val select = all(protectedDisarm()).filterIsInstance<AlarmModesSelect>().single()
        select.options.getValue("armed_home").performClick()
        idle()
        val (domain, service, data) = calls.single()
        assertEquals("alarm_control_panel" to "alarm_arm_home", domain to service)
        assertEquals("alarm_control_panel.house", data!!.getString("entity_id"))
        assertFalse(data.has("code"))
        assertNull(HaCodeDialog.lastShown)
    }

    @Test fun keepingTheCurrentModeCancelsAPendingDisarm() {
        val select = all(protectedDisarm()).filterIsInstance<AlarmModesSelect>().single()
        select.options.getValue("armed_away").performClick()
        idle()
        assertTrue(calls.isEmpty())
        assertNull(HaCodeDialog.lastShown)
    }

    @Test fun aDisarmLookupBelongsToOneOpeningAndAnAvailableAlarm() {
        val first = protectedDisarm()
        first.show("alarm_control_panel.house")
        idle()
        assertNull(HaCodeDialog.lastShown)
        assertTrue(messages.isEmpty())
        protectedDisarm()
        alarm("unavailable")
        idle()
        assertNull(HaCodeDialog.lastShown)
        assertTrue(messages.single().contains("alarm_control_panel/alarm_disarm"))
        protectedDisarm().dismiss()
        idle()
        assertNull(HaCodeDialog.lastShown)
        assertEquals(1, messages.size)
        assertTrue(calls.isEmpty())
    }

    private fun connect(up: Boolean) {
        connected = up
        if (up) epoch++
        watchers.toList().forEach { it(up) }
        idle()
    }

    private fun enterDisarmCode(from: String = "armed_away"): Pair<MoreInfoSheet, EnterCodeView> {
        alarm(from, "code_format" to "number")
        val sheet = sheet()
        if (from in listOf("pending", "arming", "triggered")) {
            all(sheet).single { it is TextView && it.text == "Disarm" && shown(it, sheet) }.performClick()
        } else {
            all(sheet).filterIsInstance<AlarmModesSelect>().single().options.getValue("disarmed").performClick()
        }
        idle()
        val dialog = HaCodeDialog.lastView!!
        dialog.keys.getValue("2").performClick()
        return sheet to dialog
    }

    private fun submitDisarm(dialog: EnterCodeView) {
        assertTrue(HaCodeDialog.lastShown!!.isShowing)
        val typed = dialog.code
        assertTrue(typed.isNotEmpty())
        dialog.keys.getValue("submit").performClick()
        idle()
        assertTrue(dialog.code.isEmpty())
        assertEquals(1, calls.size)
        val (domain, service, data) = calls.single()
        assertEquals("alarm_control_panel" to "alarm_disarm", domain to service)
        assertEquals("alarm_control_panel.house", data!!.getString("entity_id"))
        assertTrue(typed == data.optString("code"))
    }

    @Test fun anUnknownAlarmAcceptsDisarmButUnavailableDoesNot() {
        val (sheet, dialog) = enterDisarmCode("unknown")
        submitDisarm(dialog)
        alarm("unavailable")
        idle()
        assertFalse(all(sheet).filterIsInstance<AlarmModesSelect>().single().options.getValue("disarmed").isEnabled)
        assertEquals(1, calls.size)
    }

    @Test fun anUnknownAlarmRetiresThePromptWhenDisarmedAndExplainsAnInterruption() {
        for (state in listOf("disarmed", "unavailable")) {
            val (sheet, dialog) = enterDisarmCode("unknown")
            alarm(state)
            idle()
            assertFalse(HaCodeDialog.lastShown!!.isShowing)
            assertTrue(dialog.code.isEmpty() && calls.isEmpty())
            assertEquals(if (state == "unavailable") 1 else 0, messages.size)
            sheet.dismiss()
        }
    }

    @Test fun aRemovedAlarmCannotReceiveAnEntryBeforeItsViewUpdates() {
        val (_, dialog) = enterDisarmCode("unknown")
        store.applyCompressedEvent(JSONObject("""{"r":["alarm_control_panel.house"]}"""))
        dialog.keys.getValue("submit").performClick()
        idle()
        assertTrue(calls.isEmpty() && dialog.code.isEmpty())
        assertTrue(messages.single().contains("alarm_control_panel/alarm_disarm"))
    }

    @Test fun disarmWhilePendingStillWorksAfterTheAlarmTriggers() {
        val (_, dialog) = enterDisarmCode("pending")
        alarm("triggered", "code_format" to "number")
        idle()
        submitDisarm(dialog)
    }

    @Test fun disarmWhileArmingStillWorksAfterArmingFinishes() {
        val (_, dialog) = enterDisarmCode("arming")
        alarm("armed_away", "code_format" to "number")
        idle()
        submitDisarm(dialog)
    }

    @Test fun aChangeToTheCodeRequirementDoesNotDiscardAnEnteredCode() {
        val (_, dialog) = enterDisarmCode()
        alarm("armed_home")
        idle()
        submitDisarm(dialog)
    }

    @Test fun submitUsesTheCurrentConnectionWithoutReplayingTheCode() {
        val (sheet, dialog) = enterDisarmCode()
        connect(false)
        connect(true)
        sheet.reconnected()
        submitDisarm(dialog)
        assertEquals(listOf(epoch), connections)
        assertEquals(1, ws.size)
    }

    @Test fun submittingOfflineReportsFailureAndForgetsTheCode() {
        val (sheet, dialog) = enterDisarmCode()
        connect(false)
        assertTrue(HaCodeDialog.lastShown!!.isShowing)
        dialog.keys.getValue("submit").performClick()
        idle()
        assertTrue(dialog.code.isEmpty())
        assertFalse(HaCodeDialog.lastShown!!.isShowing)
        assertEquals(dev.glassworks.engine.vitro.data.ServiceCallFailure.message("alarm_control_panel", "alarm_disarm", null, null), messages.single())
        connect(true)
        sheet.reconnected()
        idle()
        assertTrue(calls.isEmpty())
        assertEquals(1, ws.size)
    }

    @Test fun onlyTheRegistryReadIsRepeatedOnceAfterAReconnect() {
        wsAnswer = { if (ws.size == 1) JSONObject("""{"options":{"alarm_control_panel":{"default_code":"configured"}}}""") else null }
        val sheet = protectedDisarm()
        epoch++
        idle()
        sheet.reconnected()
        idle()
        assertEquals(2, ws.size)
        assertTrue(calls.isEmpty())
        assertTrue(HaCodeDialog.lastShown!!.isShowing)
        HaCodeDialog.lastView!!.closeButton.performClick()
    }

    @Test fun losingTwoLookupsDoesNotStartAThirdOne() {
        val sheet = protectedDisarm()
        connect(false)
        assertNull(HaCodeDialog.lastShown)
        connect(true)
        sheet.reconnected()
        epoch++
        idle()
        sheet.reconnected()
        idle()
        assertEquals(2, ws.size)
        assertEquals(1, messages.size)
        assertTrue(calls.isEmpty())
        assertNull(HaCodeDialog.lastShown)
    }

    @Test fun aSecondDisarmDoesNotWaitForTheFirstServiceReply() {
        alarm("armed_home")
        val select = all(sheet()).filterIsInstance<AlarmModesSelect>().single()
        repeat(2) { select.options.getValue("disarmed").performClick() }
        assertEquals(listOf("alarm_disarm", "alarm_disarm"), calls.map { it.second })
    }

    @Test fun anInvalidChoiceClosesThePromptAndErasesTheCodeAtOnce() {
        fun check(cancel: (MoreInfoSheet) -> Unit) {
            val (sheet, dialog) = enterDisarmCode()
            val window = HaCodeDialog.lastShown!!
            cancel(sheet)
            idle()
            assertFalse(window.isShowing)
            assertTrue(dialog.code.isEmpty())
            assertTrue(calls.isEmpty())
        }
        check { it.dismiss() }
        check { it.show("alarm_control_panel.house") }
        check { alarm("unavailable") }
        check { alarm("disarmed") }
        check { store.applyCompressedEvent(JSONObject("""{"r":["alarm_control_panel.house"]}""")) }
    }

    @Test fun anUnsupportedArmModeClosesThePromptButAnOrdinaryStateChangeDoesNot() {
        alarm("disarmed", "code_format" to "number", "code_arm_required" to true)
        val select = all(sheet()).filterIsInstance<AlarmModesSelect>().single()
        select.options.getValue("armed_home").performClick()
        idle()
        val window = HaCodeDialog.lastShown!!
        alarm("armed_away", "code_format" to "number", "code_arm_required" to true)
        idle()
        assertTrue(window.isShowing)
        alarm("armed_away", "supported_features" to 2)
        idle()
        assertFalse(window.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test fun aRevealedCodeIsStillPrivateToTalkBack() {
        protectedDisarm()
        idle()
        val dialog = HaCodeDialog.lastView!!
        all(dialog).single { it.contentDescription == "Show password" }.performClick()
        dialog.keys.getValue("2").performClick()
        val node = dialog.codeInput.createAccessibilityNodeInfo()
        assertTrue(node.isPassword)
        assertTrue(node.text.isNullOrEmpty())
        val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        dialog.codeInput.dispatchPopulateAccessibilityEvent(event)
        assertTrue(event.text.isEmpty())
        dialog.closeButton.performClick()
    }

    @Test fun refusingACodedArmDoesNotResendOrReuseTheCode() {
        alarm("disarmed", "code_format" to "number", "code_arm_required" to true)
        val select = all(sheet()).filterIsInstance<AlarmModesSelect>().single()
        val away = select.options.getValue("armed_away")
        away.performClick()
        idle()
        val dialog = HaCodeDialog.lastView!!
        dialog.keys.getValue("2").performClick()
        dialog.keys.getValue("submit").performClick()
        serviceAnswer?.invoke(false)
        idle()
        assertTrue(dialog.code.isEmpty())
        assertEquals(1, calls.size)
        assertNull(away.background)
        away.performClick()
        idle()
        assertEquals(2, ws.size)
        assertTrue(HaCodeDialog.lastView!!.code.isEmpty())
        assertEquals(1, calls.size)
        HaCodeDialog.lastView!!.closeButton.performClick()
    }

    @Test fun onlyReportedAlarmModesAreSelectedEvenAfterAServiceReply() {
        alarm("disarmed")
        val select = all(sheet()).filterIsInstance<AlarmModesSelect>().single()
        val away = select.options.getValue("armed_away")
        val disarmed = select.options.getValue("disarmed")
        away.performClick()
        assertNull(away.background)
        assertFalse(away.createAccessibilityNodeInfo().isChecked)
        assertTrue(disarmed.createAccessibilityNodeInfo().isChecked)
        away.performClick()
        assertEquals(1, calls.size)
        serviceAnswer!!(false)
        idle()
        assertNull(away.background)
        assertNotNull(disarmed.background)
        away.performClick()
        assertEquals(listOf("alarm_arm_away", "alarm_arm_away"), calls.map { it.second })
        serviceAnswer!!(true)
        idle()
        assertNull(away.background)
        alarm("armed_away")
        idle()
        assertNotNull(away.background)
        assertTrue(away.createAccessibilityNodeInfo().isChecked)
    }

    @Test fun moreInfoOffersTheModesAndAsksForTheCodeBeforeArming() {
        alarm("disarmed", "code_format" to "number", "code_arm_required" to true)
        val s = sheet()
        val select = all(s).filterIsInstance<AlarmModesSelect>().single()
        assertEquals(listOf("armed_home", "armed_away", "disarmed"), select.options.keys.toList())
        assertEquals(listOf("Home", "Away", "Disarmed"), select.options.values.map { it.contentDescription.toString() })
        assertTrue("no keypad in the sheet itself", all(s).none { it is EnterCodeView })

        select.options.getValue("armed_away").performClick()
        idle()
        assertEquals("config/entity_registry/get", ws.single().getString("type"))
        assertTrue("nothing sent before the code", calls.isEmpty())
        val dialog = HaCodeDialog.lastView!!
        assertTrue(dialog.numeric)
        assertTrue("titled Arm", "Arm" in texts(dialog))
        "1234".forEach { dialog.keys.getValue(it.toString()).performClick() }
        dialog.keys.getValue("submit").performClick()
        idle()
        val (domain, service, data) = calls.single()
        assertEquals("alarm_control_panel" to "alarm_arm_away", domain to service)
        assertEquals("1234", data!!.getString("code"))
    }

    @Test fun cancellingTheCodeTakesTheSelectBack() {
        alarm("disarmed", "code_format" to "number", "code_arm_required" to true)
        val s = sheet()
        val select = all(s).filterIsInstance<AlarmModesSelect>().single()
        select.options.getValue("armed_home").performClick()
        idle()
        HaCodeDialog.lastView!!.closeButton.performClick()
        idle()
        assertTrue(calls.isEmpty())
        // The radio that's checked is Disarmed again (the selected option has a background).
        assertNotNull(select.options.getValue("disarmed").background)
        assertNull(select.options.getValue("armed_home").background)
    }

    /**
     * #3098: an option's label is 4 px under its icon, on GeckoView's `normal` line, and the option's content is centered
     * as Gecko draws it, a half px going down: each label had sat 3 to 4 device px higher than HA's.
     */
    @Test @Config(qualifiers = "w1080dp-h720dp-land-hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theModesLabelsSitUnderTheirIconsOnGeckosNormalLine() {
        alarm("disarmed")
        val s = sheet()
        s.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        s.layout(0, 0, 1620, 1080)
        val option = all(s).filterIsInstance<AlarmModesSelect>().single().options.getValue("armed_home")
        @Suppress("UNCHECKED_CAST")
        val (icon, label) = option.tag as Pair<View, View>
        val content = icon.parent as View
        assertTrue("the label has its line", label.height > 0)
        assertEquals("4 CSS px under the icon", icon.bottom + 6, label.top)
        assertEquals("centered, a half going down", (option.height - content.height + 1) / 2, content.top)
    }

    private fun modeLabel(language: String, text: String, check: (AlarmModesSelect, List<TextView>) -> Unit) {
        val previous = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = language), notify = false)
            HaText.install(language, mapOf("ui.card.alarm_control_panel.modes.armed_home" to text))
            val select = AlarmModesSelect(ctx()) { }
            select.bind(EntityState("alarm_control_panel.house", "disarmed", mapOf("supported_features" to 1)), Color.BLUE, Color.GRAY)
            select.measure(View.MeasureSpec.makeMeasureSpec(195, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
            select.layout(0, 0, 195, 300)
            check(select, all(select.options.getValue("armed_home")).filterIsInstance<TextView>())
        } finally {
            HaText.reset()
            HaLocale.set(previous, notify = false)
        }
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun overflowingModeStartsAtTheColumnEdgeAndDrawsThroughBothPaddings() {
        for (language in listOf("ru", "he")) modeLabel(language, "ПользовательскийWWW") { select, lines ->
            val label = lines.single()
            assertEquals(1, label.lineCount)
            val bounds = android.graphics.Rect(0, 0, label.width, label.height)
            select.offsetDescendantRectToMyCoords(label, bounds)
            val rtl = language == "he"
            if (rtl) assertEquals("right edge", 186, bounds.right) else assertEquals("left edge", 9, bounds.left)
            label.setTextColor(Color.MAGENTA)
            val bitmap = Bitmap.createBitmap(395, 300, Bitmap.Config.ARGB_8888)
            select.draw(Canvas(bitmap).apply { translate(100f, 0f) })
            val ink = (0 until bitmap.width).filter { x ->
                (bounds.top until bounds.bottom).any { y -> bitmap.getPixel(x, y) == Color.MAGENTA }
            }
            assertTrue("ink beyond the select", if (rtl) ink.first() < 100 else ink.last() >= 295)
        }
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun chineseModeWrapsWithinTheColumn() {
        modeLabel("zh", "外出布防模式夜间布防模式") { _, labels ->
            assertTrue("wraps", labels.sumOf { it.lineCount } > 1)
            assertTrue("keeps the column width", labels.all { it.width <= 177 })
        }
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anOverflowingModeWordDoesNotWidenFollowingLines() {
        modeLabel("en", "WWWWWWWWWWWWWWWW WWWWW WWWWW") { _, labels ->
            assertEquals("the two short words need separate lines", 3, labels.sumOf { it.lineCount })
        }
    }

    @Test fun armingWithoutCodeArmRequiredOrWithADefaultCodeSkipsTheDialog() {
        alarm("disarmed", "code_format" to "number")
        val s = sheet()
        all(s).filterIsInstance<AlarmModesSelect>().single().options.getValue("armed_home").performClick()
        idle()
        assertNull(HaCodeDialog.lastShown)
        assertEquals("alarm_arm_home", calls.single().second)
        assertFalse(calls.single().third!!.has("code"))
        // Disarming needs the code format alone, and a default code in the registry skips it.
        alarm("armed_home", "code_format" to "number"); idle()
        wsAnswer = { JSONObject().put("options", JSONObject().put("alarm_control_panel", JSONObject().put("default_code", "0000"))) }
        all(s).filterIsInstance<AlarmModesSelect>().single().options.getValue("disarmed").performClick()
        idle()
        assertNull(HaCodeDialog.lastShown)
        assertEquals("alarm_disarm", calls.last().second)
    }

    @Test fun aTriggeredAlarmShowsItsStatusAndDisarm() {
        alarm("triggered", "code_format" to "text")
        val s = sheet()
        assertEquals(View.GONE, all(s).filterIsInstance<AlarmModesSelect>().single().visibility)
        val disarm = all(s).single { it.contentDescription == null && it is TextView && it.text == "Disarm" && shown(it, s) }
        disarm.performClick()
        idle()
        // A text code: HA's field and footer, submitted with Disarm.
        val dialog = HaCodeDialog.lastView!!
        assertFalse(dialog.numeric)
        dialog.codeInput.setText("abc\n") // a pasted one often ends in a line break (#3965)
        dialog.submitButton!!.performClick()
        idle()
        assertEquals("alarm_disarm", calls.single().second)
        assertEquals("abc", calls.single().third!!.getString("code"))
    }

    /** One touch on [v] that begins now, and lasts [held] ms. */
    private fun touch(v: View, held: Long = 0) {
        val t = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            if (action == android.view.MotionEvent.ACTION_UP) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(held))
            val e = android.view.MotionEvent.obtain(t, t + if (action == android.view.MotionEvent.ACTION_UP) held else 0, action, v.width / 2f, v.height / 2f, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aDoubleTapsSecondTapDoesNotSubmitACode() {
        for (format in listOf("number", "text")) {
            val sent = ArrayList<String>()
            HaCodeDialog.ask(ctx(), format, "Unlock") { sent += it }
            idle()
            val view = HaCodeDialog.lastView!!
            val submit = if (view.numeric) view.keys.getValue("submit") else view.submitButton!!
            view.codeInput.setText("1234")
            touch(submit)
            assertEquals(format, emptyList<String>(), sent)
            // Held past the 250 ms, it still sends nothing. (That holds for `downTime` and `eventTime` alike: the press is swallowed, so its release is no click.)
            touch(submit, held = 300)
            assertEquals("$format, held", emptyList<String>(), sent)
            touch(submit)
            assertEquals(format, listOf("1234"), sent)
        }
    }

    private fun tapWindow(dialog: android.app.Dialog, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val e = android.view.MotionEvent.obtain(t, t, action, x, y, 0)
            dialog.window!!.callback.dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
    }

    private fun pointInWindow(decor: View, target: View, dx: Float = target.width / 2f, dy: Float = target.height / 2f): Pair<Float, Float> {
        val a = IntArray(2).also(target::getLocationInWindow)
        val b = IntArray(2).also(decor::getLocationInWindow)
        return (a[0] - b[0] + dx) to (a[1] - b[1] + dy)
    }

    private fun verifyEyeToggleKeepsTypingAndOutsideEndsIt(expectedDensity: Float) {
        val dp = activity.resources.displayMetrics.density
        assertEquals(expectedDensity, dp, 0.001f)
        ask("number")
        val dialog = HaCodeDialog.lastShown!!
        val view = HaCodeDialog.lastView!!
        val decor = dialog.window!!.decorView
        val w = (960 * dp).toInt()
        val h = (600 * dp).toInt()
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
        idle()

        val imm = activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        assertTrue(view.codeInput.requestFocus())
        imm.showSoftInput(view.codeInput, 0)
        view.codeInput.setText("1234")
        idle()
        assertTrue(view.codeInput.isFocused)
        assertTrue(shadowOf(imm).isSoftInputVisible)

        val eye = all(view).single { it.isClickable && it.contentDescription == "Show password" }
        val (ex, ey) = pointInWindow(decor, eye)
        tapWindow(dialog, ex, ey)
        assertEquals("eye reveals code", InputType.TYPE_CLASS_NUMBER, view.codeInput.inputType)
        assertTrue("eye keeps focus", view.codeInput.isFocused)
        assertTrue("eye keeps keyboard", shadowOf(imm).isSoftInputVisible)
        assertEquals("1234", view.codeInput.text.toString())

        tapWindow(dialog, ex, ey)
        assertEquals("eye hides code again", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, view.codeInput.inputType)
        assertTrue("second eye tap keeps focus", view.codeInput.isFocused)
        assertTrue("second eye tap keeps keyboard", shadowOf(imm).isSoftInputVisible)
        assertEquals("1234", view.codeInput.text.toString())

        val box = view.codeInput.parent as View
        val (px, py) = pointInWindow(decor, box, dx = 4f * dp, dy = 4f * dp)
        tapWindow(dialog, px, py)
        assertTrue("box padding keeps focus", view.codeInput.isFocused)
        assertTrue("box padding keeps keyboard", shadowOf(imm).isSoftInputVisible)
        assertEquals("1234", view.codeInput.text.toString())

        // Tap truly outside the field box (on the dialog header next to the close button): ends typing.
        val header = view.headerChromeView
        val (ox, oy) = pointInWindow(decor, header, dx = header.width * 0.25f, dy = header.height / 2f)
        tapWindow(dialog, ox, oy)
        assertFalse("outside tap clears focus", view.codeInput.isFocused)
        assertFalse("outside tap hides keyboard", shadowOf(imm).isSoftInputVisible)
        assertEquals("1234", view.codeInput.text.toString())
        dialog.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h600dp-mdpi")
    fun eyeToggleKeepsFocusAndKeyboardAt1x() = verifyEyeToggleKeepsTypingAndOutsideEndsIt(1f)

    @Test @Config(qualifiers = "w960dp-h600dp-hdpi")
    fun eyeToggleKeepsFocusAndKeyboardAt15x() = verifyEyeToggleKeepsTypingAndOutsideEndsIt(1.5f)

    @Test @Config(qualifiers = "w960dp-h600dp-420dpi")
    fun eyeToggleKeepsFocusAndKeyboardAt2625x() = verifyEyeToggleKeepsTypingAndOutsideEndsIt(2.625f)
}
