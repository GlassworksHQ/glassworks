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
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
import dev.glassworks.engine.hideBars
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.ActionConfirmation
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import java.time.Duration

/**
 * An action's `confirmation` asks as HA's `handleAction` does (frontend 20261125.1, `showConfirmationDialog`): HA's
 * alert dialog with its title, text and Cancel / OK in the user's language, or the action's own words; nothing runs
 * until OK; the scrim, Back and Escape leave it open; and a user in `exemptions` isn't asked at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class HaConfirmDialogTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val ws = ArrayList<JSONObject>()
    private var wsAnswer: (JSONObject) -> Any? = { null }
    /** While true, WebSocket answers wait in [held] (a slow link) until the test releases them. */
    private var holdWs = false
    private val held = ArrayList<() -> Unit>()
    private var user = JSONObject().put("id", "user-wall").put("name", "Wall")

    @Before fun forget() {
        HaConfirmDialog.forget()
        store.putLocal(EntityState("switch.kettle", "off", mapOf("friendly_name" to "Kettle")))
    }

    /** An open dialog would keep the next test's from opening. */
    @After fun close() = HaConfirmDialog.forget()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += "$d.$s ${data?.optString("entity_id").orEmpty()}".trim() },
        callWs = { msg, done ->
            ws += msg
            val answer = { val a = wsAnswer(msg); done(a != null, a, null) }
            if (holdWs) held += answer else answer()
        },
        haUser = { user }, knownUserId = { user.optString("id").ifEmpty { null } },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun act(json: String, entity: String? = "switch.kettle") {
        ctx().performAction(ActionConfig.parse(JSONObject(json)), entity)
        idle()
    }

    private fun shown() = HaConfirmDialog.lastView!!

    private fun openAlert(): ConfirmView {
        act("""{"action":"toggle","confirmation":{"text":"Turn the hall lamp off?"}}""")
        idle(400)
        return shown().apply {
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            measure(exact(1440), exact(720))
            layout(0, 0, 1440, 720)
        }
    }

    @Test @Config(sdk = [29])
    fun alertKeepsTheFullscreenWindowCenteredWithoutAStatusBar() {
        activity.window.addFlags(FLAG_FULLSCREEN)
        openAlert()
        assertEquals(FLAG_FULLSCREEN, HaConfirmDialog.lastShown!!.window!!.attributes.flags and FLAG_FULLSCREEN)
    }

    @Test fun confirmationKeepsThePhoneHostsVisibleBars() = checkHostBars(panel = false, status = true, navigation = true)

    @Test fun confirmationKeepsThePanelHostsHiddenBars() = checkHostBars(panel = true, status = false, navigation = false)

    @Test fun confirmationHidesPanelBarsEvenWhenTransientNavBarIsVisible() = checkHostBars(panel = true, status = false, navigation = true)

    private fun checkHostBars(panel: Boolean, status: Boolean, navigation: Boolean) {
        if (panel) activity.window.hideBars()
        activity.hostBarVisibility(status, navigation)
        openAlert()
        val bars = HaConfirmDialog.lastShown!!.window!!.insetsController!!
        val requested = bars.javaClass.getMethod("getRequestedVisibleTypes").invoke(bars) as Int
        assertEquals(!panel, requested and WindowInsets.Type.statusBars() != 0)
        assertEquals(!panel, requested and WindowInsets.Type.navigationBars() != 0)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertBackdropDimsThePageToSixtyEightPercent() {
        val alert = openAlert()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        alert.draw(Canvas(bitmap))
        // brightness(68%) over white, rounded to the nearest channel value.
        assertEquals(0xffadadad.toInt(), bitmap.getPixel(0, 0))
        bitmap.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertShadowDarkensTheBackdropUnderTheDialog() {
        val alert = openAlert()
        val bitmap = Bitmap.createBitmap(alert.width, alert.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        alert.draw(Canvas(bitmap))
        val y = alert.panel.bottom + 8
        assertTrue(Color.red(bitmap.getPixel(alert.width / 2, y)) < Color.red(bitmap.getPixel(0, y)))
        bitmap.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertHeaderAddsVerticalPaddingOutsideTheContentMinimum() {
        val alert = openAlert()
        // ha-dialog-header.ts at 20261125.1. The 24 CSS px title starts at y=22 in GeckoView.
        assertEquals(102, alert.headerChromeView.height)
        assertEquals(33, alert.titleView.top)
        assertEquals(36, alert.titleView.height)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertParagraphUsesGeckosNormalLineHeight() {
        val alert = openAlert()
        // One 14 CSS px Roboto line at 1.5× occupies 28 device pixels, followed by 24 CSS px padding.
        assertEquals(28, alert.textView.height)
        assertEquals(102, alert.footerChromeView.height)
        assertEquals(268, alert.panel.height)
        assertEquals(870, alert.panel.width)
    }

    // API 30 renders both RippleBackground (hover) and RippleForeground (press) on a software Canvas; API 31+ press uses a GPU RuntimeShader.
    @Test @Config(sdk = [30]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertFocusLeavesThePillUntintedButStillShowsPressAndHover() {
        val alert = openAlert()
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val sheetBg = 0xff1c1c1c.toInt()
        fun pillBitmap(button: View): Bitmap {
            val bmp = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(sheetBg)
            button.draw(Canvas(bmp))
            return bmp
        }
        fun pillPixel(button: View): Int = pillBitmap(button).let { b ->
            b.getPixel(button.paddingLeft / 2, button.height / 2).also { b.recycle() }
        }
        fun diffCount(a: Bitmap, b: Bitmap): Int {
            var n = 0
            for (y in 0 until a.height) for (x in 0 until a.width) if (a.getPixel(x, y) != b.getPixel(x, y)) n++
            return n
        }
        // 1. Plain Cancel button: background fill draws quiet-hover / quiet-active; focus never tints.
        assertTrue(alert.dismissButton.requestFocusFromTouch())
        val cancel = alert.dismissButton
        assertTrue(cancel.isFocused)
        assertEquals("cancel focus leaves pill untinted", sheetBg, pillPixel(cancel))
        cancel.isHovered = true
        idle(200)
        assertEquals("cancel hover fill", theme.color("ha-color-fill-primary-quiet-hover"), pillPixel(cancel))
        cancel.isPressed = true
        idle(200)
        assertEquals("cancel press wins over hover", theme.color("ha-color-fill-primary-quiet-active"), pillPixel(cancel))
        cancel.isPressed = false
        idle(200)
        assertEquals("cancel release while hovered returns to hover", theme.color("ha-color-fill-primary-quiet-hover"), pillPixel(cancel))
        cancel.isHovered = false
        idle(200)
        assertEquals("cancel unhovered focused pill returns to resting", sheetBg, pillPixel(cancel))

        // 2. Accent OK button: focus leaves pill untinted; hover and press tint via foreground feedback.
        val ok = alert.confirmButton
        assertTrue(ok.requestFocusFromTouch())
        assertTrue(ok.isFocused)
        // Draw once then settle so API 34 patterned RippleDrawable starts and finishes any animation.
        fun settledPillBitmap(button: View): Bitmap {
            pillBitmap(button).recycle()
            idle(250)
            return pillBitmap(button)
        }
        val restOk = settledPillBitmap(ok)
        assertEquals("ok focus leaves pill untinted", theme.color("ha-color-fill-primary-loud-resting"), restOk.getPixel(ok.paddingLeft / 2, ok.height / 2))
        ok.isHovered = true
        val hoverOk = settledPillBitmap(ok)
        val hoverDiffs = diffCount(restOk, hoverOk)
        ok.isHovered = false
        val afterHoverOk = settledPillBitmap(ok)
        val afterHoverDiffs = diffCount(restOk, afterHoverOk)
        ok.isPressed = true
        val pressOk = settledPillBitmap(ok)
        val pressDiffs = diffCount(restOk, pressOk)
        ok.isPressed = false
        settledPillBitmap(ok).recycle()
        restOk.recycle(); hoverOk.recycle(); afterHoverOk.recycle(); pressOk.recycle()
        assertTrue("ok hover tints pill (hoverDiffs=$hoverDiffs)", hoverDiffs > 0)
        assertEquals("ok unhover returns to resting", 0, afterHoverDiffs)
        assertTrue("ok press tints pill (pressDiffs=$pressDiffs)", pressDiffs > 0)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alertAutofocusRingMovesFromOkToCancelWithoutRunningTheAction() {
        val alert = openAlert()
        val footer = alert.footerChromeView
        val bitmap = Bitmap.createBitmap(footer.width, footer.height, Bitmap.Config.ARGB_8888)
        fun checkRing(focused: View, other: View) {
            assertTrue(focused.isFocused)
            bitmap.eraseColor(0xff1c1c1c.toInt())
            footer.draw(Canvas(bitmap))
            // The 2 CSS px outline and its 2 CSS px gap are each three device pixels.
            // Sample the flat top of each pill, clear of the antialiased end caps.
            for (dy in 1..7) {
                val color = if (dy in 4..6) 0xff989898.toInt() else 0xff1c1c1c.toInt()
                assertEquals("focused offset $dy", color, bitmap.getPixel(focused.left + focused.width / 2, focused.top - dy))
                assertEquals("unfocused offset $dy", 0xff1c1c1c.toInt(), bitmap.getPixel(other.left + other.width / 2, other.top - dy))
            }
        }
        checkRing(alert.confirmButton, alert.dismissButton)
        // Leave touch mode as a keyboard would. Only the initial autofocus target accepts touch-mode focus.
        assertTrue(alert.dismissButton.requestFocusFromTouch())
        assertTrue("confirm dialog owns the quiet button's focus ring", alert.dismissButton.externalFocusRing)
        checkRing(alert.dismissButton, alert.confirmButton)
        assertTrue(calls.isEmpty())
        bitmap.recycle()
    }

    @Test
    fun asksWithHasOwnWordsAndRunsOnlyOnOk() {
        act("""{"action": "toggle", "confirmation": true}""")
        val v = shown()
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertEquals("Are you sure?", v.titleView.text.toString())
        assertEquals("Are you sure you want to run action 'Toggle'?", v.textView.text.toString())
        assertEquals("Cancel", v.dismissButton.contentDescription)
        assertEquals("OK", v.confirmButton.contentDescription)
        assertTrue("nothing runs before OK", calls.isEmpty())
        v.confirmButton.performClick()
        idle(400)
        assertEquals(listOf("switch.turn_on switch.kettle"), calls)
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
        // On now: the same toggle turns it off.
        act("""{"action": "toggle", "confirmation": true}""")
        shown().confirmButton.performClick()
        idle(400)
        assertEquals(listOf("switch.turn_on switch.kettle", "switch.turn_off switch.kettle"), calls)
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

    @Test
    fun aDoubleTapsSecondTapDoesNotAnswerOkButCancelAndAClickDo() {
        act("""{"action": "toggle", "confirmation": true}""")
        touch(shown().confirmButton)
        assertTrue("too soon to be an answer", HaConfirmDialog.lastShown!!.isShowing)
        // Held past the 250 ms, it still sends nothing. (That holds for `downTime` and `eventTime` alike: the press is swallowed, so its release is no click.)
        touch(shown().confirmButton, held = 300)
        assertTrue("held past the 250 ms", HaConfirmDialog.lastShown!!.isShowing)
        assertTrue(calls.isEmpty())
        touch(shown().confirmButton)
        assertEquals("a tap of its own answers", listOf("switch.turn_on switch.kettle"), calls)
        idle(400)
        // Cancel only closes: it answers at once.
        act("""{"action": "toggle", "confirmation": true}""")
        touch(shown().dismissButton)
        idle(400)
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
        assertEquals(1, calls.size)
        // So does OK for TalkBack and keys, whose click is no touch.
        act("""{"action": "toggle", "confirmation": true}""")
        shown().confirmButton.performClick()
        idle(400)
        assertEquals(2, calls.size)
    }

    @Test
    fun cancelRunsNothing() {
        act("""{"action": "toggle", "confirmation": true}""")
        shown().dismissButton.performClick()
        idle(400)
        assertTrue(calls.isEmpty())
        assertFalse(HaConfirmDialog.lastShown!!.isShowing)
    }

    @Test
    fun theActionsOwnWordsReplaceHas() {
        act("""{"action": "toggle", "confirmation": {"text": "Boil the kettle?", "title": "Kitchen", "dismiss_text": "Not now", "confirm_text": "Boil"}}""")
        val v = shown()
        assertEquals("Kitchen", v.titleView.text.toString())
        assertEquals("Boil the kettle?", v.textView.text.toString())
        assertEquals("Not now", v.dismissButton.contentDescription)
        assertEquals("Boil", v.confirmButton.contentDescription)
        assertTrue("no lookups for its own text", ws.isEmpty())
    }

    @Test
    fun backAndTheScrimLeaveItOpen() {
        act("""{"action": "toggle", "confirmation": true}""")
        val dialog = HaConfirmDialog.lastShown!!
        val v = shown()
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        dialog.onBackPressed()
        v.performClick() // the scrim
        idle(400)
        assertTrue(dialog.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun anExemptUserIsNotAsked() {
        repeat(2) { act("""{"action": "toggle", "confirmation": {"exemptions": [{"user": "someone-else"}, {"user": "user-wall"}]}}""") }
        assertNull("no dialog", HaConfirmDialog.lastView)
        assertEquals(listOf("switch.turn_on switch.kettle", "switch.turn_off switch.kettle"), calls)
    }

    @Test
    fun aUserNotInExemptionsIsAsked() {
        act("""{"action": "toggle", "confirmation": {"exemptions": [{"user": "someone-else"}]}}""")
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aUserVitroDoesntKnowYetIsAlwaysAsked() {
        user = JSONObject()
        // HA's page always knows its user, so an exemption that names nobody never matches there.
        for (exemptions in listOf("""[{}]""", """[{"user": null}]""", """[{"user": ""}]""", """[null]""", """[{"user": "user-wall"}]""")) {
            act("""{"action": "toggle", "confirmation": {"exemptions": $exemptions}}""")
            assertTrue(exemptions, calls.isEmpty())
            shown().dismissButton.performClick()
            idle(400)
            HaConfirmDialog.forget()
        }
    }

    @Test
    fun aSessionThatDoesntSayWhoIsKnownAsks() {
        val session = dev.glassworks.engine.vitro.ui.VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { null }, callService = { d, s, _, _ -> calls += "$d.$s" }, haUser = { user },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        session.performAction(ActionConfig.parse(JSONObject("""{"action": "toggle", "confirmation": {"exemptions": [{"user": "user-wall"}]}}""")), "switch.kettle")
        idle()
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun anotherPersonWhoSignsInIsAsked() {
        val protectedToggle = """{"action": "toggle", "confirmation": {"exemptions": [{"user": "user-wall"}]}}"""
        act(protectedToggle)
        assertNull("the exempt user isn't asked", HaConfirmDialog.lastView)
        calls.clear()
        user = JSONObject().put("id", "user-guest").put("name", "Guest")
        act(protectedToggle)
        assertTrue(HaConfirmDialog.lastShown!!.isShowing)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun aDoubleTapOnOkRunsTheActionOnce() {
        act("""{"action": "toggle", "confirmation": true}""")
        val ok = shown().confirmButton
        repeat(2) { ok.performClick() }
        idle(400)
        assertEquals(listOf("switch.turn_on switch.kettle"), calls)
    }

    @Test
    fun aPerformActionIsNamedByItsIntegrationAndService() {
        wsAnswer = { msg ->
            when {
                msg.optString("type") == "get_services" ->
                    JSONObject("""{"light": {"turn_on": {"name": "", "description": ""}}, "switch": {"toggle": {}}}""")
                msg.optString("category") == "title" ->
                    JSONObject().put("resources", JSONObject().put("component.light.title", "Light"))
                msg.optString("category") == "services" ->
                    JSONObject().put("resources", JSONObject().put("component.light.services.turn_on.name", "Turn on"))
                else -> null
            }
        }
        act("""{"action": "perform-action", "perform_action": "light.turn_on", "target": {"entity_id": "light.desk"}, "confirmation": true}""")
        assertEquals("Are you sure you want to run action 'Light: Turn on'?", shown().textView.text.toString())
        assertEquals(listOf("get_services", "frontend/get_translations", "frontend/get_translations"), ws.map { it.getString("type") })
        assertEquals(listOf("light"), ws.drop(1).map { it.getJSONArray("integration").getString(0) }.distinct())
    }

    private val lightServices: (JSONObject) -> Any? = { msg ->
        when {
            msg.optString("type") == "get_services" -> JSONObject("""{"light": {"turn_on": {"name": ""}}}""")
            msg.optString("category") == "title" -> JSONObject().put("resources", JSONObject().put("component.light.title", "Light"))
            msg.optString("category") == "services" ->
                JSONObject().put("resources", JSONObject().put("component.light.services.turn_on.name", "Turn on"))
            else -> null
        }
    }
    private val lightAction = """{"action": "perform-action", "perform_action": "light.turn_on", "confirmation": true}"""

    @Test
    fun aSecondTapWhileTheWordsAreLookedUpOpensNoSecondDialog() {
        // A slow link: the first tap's lookups are still out when the second tap comes.
        wsAnswer = lightServices
        holdWs = true
        val ctx = ctx()
        ctx.performAction(ActionConfig.parse(JSONObject(lightAction)), null)
        ctx.performAction(ActionConfig.parse(JSONObject(lightAction)), null)
        idle()
        assertEquals("one lookup", 1, ws.count { it.optString("type") == "get_services" })
        holdWs = false
        while (held.isNotEmpty()) held.removeAt(0)()
        idle()
        val first = HaConfirmDialog.lastShown!!
        assertTrue(first.isShowing)
        // And a tap that reaches a card while the dialog shows opens nothing either.
        ctx.performAction(ActionConfig.parse(JSONObject(lightAction)), null)
        idle()
        assertTrue(first === HaConfirmDialog.lastShown)
        shown().confirmButton.performClick()
        idle(400)
        assertEquals("the action ran once", listOf("light.turn_on"), calls)
        // Once it's closed, the next tap asks again.
        ctx.performAction(ActionConfig.parse(JSONObject(lightAction)), null)
        idle()
        assertTrue(HaConfirmDialog.lastShown !== first && HaConfirmDialog.lastShown!!.isShowing)
    }

    @Test
    fun aServiceNameReadOnceIsKeptAndAnswersOffline() {
        wsAnswer = lightServices
        act(lightAction, null)
        shown().dismissButton.performClick()
        idle(400)
        val asked = ws.size
        // Home Assistant can't be reached now: HA's frontend still names the action from what it holds.
        wsAnswer = { null }
        act(lightAction, null)
        assertEquals("Are you sure you want to run action 'Light: Turn on'?", shown().textView.text.toString())
        assertEquals("nothing asked again", asked, ws.size)
    }

    /** One perform-action confirmation, closed with Cancel; its text. */
    private fun askLight(): String {
        act(lightAction, null)
        val text = shown().textView.text.toString()
        shown().dismissButton.performClick()
        idle(400)
        return text
    }

    private fun servicesAsked() = ws.count { it.optString("type") == "get_services" }

    @Test
    fun signingOutForgetsTheNamesRead() {
        wsAnswer = lightServices
        assertEquals("Are you sure you want to run action 'Light: Turn on'?", askLight())
        // Signed out (Vitro's onAuthRequired): what that sign-in read goes, and is read again next time.
        HaConfirmDialog.ServiceNames.forget(FakeHaServer.BASE)
        wsAnswer = { null }
        assertEquals("Are you sure you want to run action 'Perform action'?", askLight())
        assertEquals("read again", 2, servicesAsked())
    }

    @Test
    fun anotherHomeAssistantVersionReadsTheNamesAgain() {
        HaConfirmDialog.ServiceNames.noteVersion(FakeHaServer.BASE, "2026.11.0")
        wsAnswer = lightServices
        askLight()
        // A reconnect to the same version keeps them.
        HaConfirmDialog.ServiceNames.noteVersion(FakeHaServer.BASE, "2026.11.0")
        askLight()
        assertEquals(1, servicesAsked())
        // Upgraded (or another Home Assistant at the same address): read again, with what it says now.
        HaConfirmDialog.ServiceNames.noteVersion(FakeHaServer.BASE, "2026.12.0")
        wsAnswer = { msg ->
            if (msg.optString("category") == "services") {
                JSONObject().put("resources", JSONObject().put("component.light.services.turn_on.name", "Switch on"))
            } else {
                lightServices(msg)
            }
        }
        assertEquals("Are you sure you want to run action 'Light: Switch on'?", askLight())
        assertEquals(2, servicesAsked())
    }

    @Test
    fun theDialogsWordsAreBuiltInForAFirstStart() {
        // HA's English for every key the dialog reads, so it never asks in blanks before HA's files are read.
        val english = JSONObject(javaClass.getResourceAsStream("/dev/glassworks/engine/vitro/locale/strings-en.json")!!.readBytes().toString(Charsets.UTF_8))
        for (key in HaConfirmDialog.STRING_KEYS) {
            assertTrue("$key is built in", !HaText.builtIn(key).isNullOrEmpty())
            assertEquals(key, english.optString(key), HaText.builtIn(key))
        }
        assertEquals("Are you sure you want to run action 'Toggle'?",
            HaText.format(HaText.builtIn("ui.panel.lovelace.cards.actions.action_confirmation")!!, mapOf("action" to "Toggle")))
    }

    @Test
    fun aPageThatGoesClosesItsConfirmation() {
        act("""{"action": "toggle", "confirmation": true}""")
        val dialog = HaConfirmDialog.lastShown!!
        val v = shown()
        HaConfirmDialog.closeFor(activity)
        idle()
        assertFalse(dialog.isShowing)
        v.confirmButton.performClick()
        idle(400)
        assertTrue("OK on a closed confirmation runs nothing", calls.isEmpty())
    }

    @Test
    fun aLookupThatAnswersAfterThePageWentShowsNothing() {
        wsAnswer = lightServices
        holdWs = true
        ctx().performAction(ActionConfig.parse(JSONObject(lightAction)), null)
        idle()
        HaConfirmDialog.closeFor(activity)
        holdWs = false
        while (held.isNotEmpty()) held.removeAt(0)()
        idle()
        assertNull(HaConfirmDialog.lastShown)
    }

    @Test
    fun aServiceHomeAssistantDoesntHaveIsNamedByTheAction() {
        wsAnswer = { msg -> if (msg.optString("type") == "get_services") JSONObject("""{"light": {"turn_on": {}}}""") else null }
        act("""{"action": "perform-action", "perform_action": "acme.launch", "confirmation": true}""")
        assertEquals("Are you sure you want to run action 'Perform action'?", shown().textView.text.toString())
    }

    @Test
    fun confirmationIsReadAsHaReadsIt() {
        fun parse(v: Any?) = ActionConfig.parse(JSONObject().put("action", "toggle").put("confirmation", v ?: JSONObject.NULL)).confirmation
        assertEquals(ActionConfirmation(), parse(true))
        assertNull(parse(false))
        assertNull(parse(null))
        // JS truthiness: a string asks with HA's own text (HA reads no `text` off it), 0 and "" don't ask.
        assertEquals(ActionConfirmation(), parse("Sure?"))
        assertNull(parse(""))
        assertNull(parse(0))
        assertEquals(ActionConfirmation(), parse(1))
        assertEquals(ActionConfirmation(), parse(JSONObject()))
        val full = parse(JSONObject("""{"text": "T", "title": "H", "dismiss_text": "D", "confirm_text": "C", "exemptions": [{"user": "a"}, "b"]}"""))
        assertEquals(ActionConfirmation("T", "H", "D", "C", listOf("a", null)), full)
        assertTrue(full!!.exempts("a"))
        assertFalse(full.exempts("b"))
    }
}
