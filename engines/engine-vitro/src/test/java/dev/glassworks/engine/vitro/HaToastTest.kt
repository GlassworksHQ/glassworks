/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HaToastHost
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * HA's toast (`notification-manager`, `ha-toast`, frontend 20261028.5) in Vitro: how long it stays, an id that
 * replaces one, its action and close buttons, TalkBack, and the flows Vitro draws natively that show one in HA (an
 * update that fails after its dialog closed, a tap with nothing to act on, the connection lost).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaToastTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun host(): HaToastHost {
        val host = HaToastHost(activity) { ThemeResolver.resolve(ThemeCatalog(), true) }
        activity.setContentView(FrameLayout(activity).apply { addView(host, FrameLayout.LayoutParams(-1, -1)) })
        return host
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun after(ms: Long) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    @Test
    fun aToastStaysFourSecondsByDefaultAndItsOwnDurationIfLonger() {
        val host = host()
        host.show(HaToast("Saved"))
        host.show(HaToast("Update failed", durationMs = 10_000))
        idle()
        assertEquals(listOf("Saved", "Update failed"), host.messages)
        after(4_200)
        assertEquals(listOf("Update failed"), host.messages)
        after(6_000)
        assertTrue(host.messages.isEmpty())
    }

    @Test
    fun aShortDurationIsFourSecondsAndANegativeOneStays() {
        val host = host()
        host.show(HaToast("Quick", durationMs = 1_000))
        host.show(HaToast("Lost", durationMs = -1, id = "connection-lost"))
        idle()
        after(2_000)
        assertEquals(listOf("Quick", "Lost"), host.messages)
        after(3_000)
        assertEquals(listOf("Lost"), host.messages)
        after(60_000)
        assertEquals(listOf("Lost"), host.messages)
        // Duration 0 closes the toast with that id.
        host.show(HaToast("", durationMs = 0, id = "connection-lost"))
        after(500)
        assertTrue(host.messages.isEmpty())
    }

    @Test
    fun anIdReplacesItsToastInsteadOfAddingOne() {
        val host = host()
        host.show(HaToast("Checking for updates…", id = "check-updates"))
        host.show(HaToast("2 updates refreshed", id = "check-updates"))
        idle()
        assertEquals(listOf("2 updates refreshed"), host.messages)
    }

    /** The page gets narrower with a toast on it: the toast is as wide as the page now, at once. */
    @Test
    @Config(qualifiers = "w1000dp-h800dp-mdpi")
    fun aToastFitsAPageThatGetsNarrower() {
        val host = host()
        fun page(width: Int) {
            host.viewport.resized(width, 800)
            host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, width, 800)
        }
        host.show(HaToast("Saved"))
        page(600)
        assertEquals("min(350px, 100vw - 16px)", 350, host.activeToastView!!.width)
        host.requestLayout()
        page(400)
        assertEquals("the window's width on a narrow one", 400, host.activeToastView!!.width)
    }

    @Test
    fun theActionRunsAndClosesTheToastAndCloseCallsDismiss() {
        val host = host()
        var ran = 0
        var dismissed = 0
        host.show(HaToast("Area created", action = HaToast.Action("Open") { ran++ }))
        host.show(HaToast("Undo failed", dismissable = true, onDismiss = { dismissed++ }))
        idle()
        all(host).filterIsInstance<TextView>().single { it.text.toString() == "Open" }.performClick()
        after(500)
        assertEquals(1, ran)
        assertEquals(listOf("Undo failed"), host.messages)
        all(host).single { it.contentDescription == "Close" }.performClick()
        after(500)
        assertEquals(1, dismissed)
        assertTrue(host.messages.isEmpty())
    }

    @Test
    fun talkBackHearsTheToastPolitely() {
        val am = activity.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager
        Shadows.shadowOf(am).setEnabled(true)
        val host = host()
        host.show(HaToast("The update could not be started: offline"))
        idle()
        val message = all(host).filterIsInstance<TextView>().single { it.text.toString() == "The update could not be started: offline" }
        // role="status", aria-live="polite".
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, message.accessibilityLiveRegion)
        // And it's announced as it appears.
        val announced = Shadows.shadowOf(am).sentAccessibilityEvents.filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        assertEquals(listOf("The update could not be started: offline"), announced.map { it.text.joinToString("") })
    }

    @Test
    fun aToastIsHasDarkBarWithWhiteText() {
        val host = host()
        host.show(HaToast("Saved"))
        idle()
        val message = all(host).filterIsInstance<TextView>().single { it.text.toString() == "Saved" }
        assertEquals(Color.WHITE, message.currentTextColor)
        val bar = message.parent as View
        assertEquals(0xFF202020.toInt(), (bar.background as android.graphics.drawable.GradientDrawable).color?.defaultColor)
        assertTrue(bar.minimumHeight >= Math.round(48 * activity.resources.displayMetrics.density))
    }

    @Test
    @Config(qualifiers = "w1080dp-h720dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun dismissButtonMatchesHaNegativeInlineMargin() {
        val host = host()
        val measureAndLayout = {
            host.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, 1080, 720)
        }
        // 1. Wrapped dismissable toast (no action): HA's ::slotted(ha-icon-button) { margin-inline: -4px } gives
        // the close button 12 px inset from the toast's right edge and leaves 570 px for the message inside a 650 px bar.
        host.show(
            HaToast(
                "Failed to perform the action climate.set_temperature. Entity climate.living_room is currently unavailable and did not respond before the timeout.",
                durationMs = -1L,
                dismissable = true,
            ),
        )
        measureAndLayout()
        val wrappedBar = host.activeToastView as ViewGroup
        assertEquals(650, wrappedBar.width)
        val wrappedMsg = all(wrappedBar).filterIsInstance<TextView>().first()
        val wrappedClose = all(wrappedBar).single { it.contentDescription == "Close" }
        val closeLoc = IntArray(2).also { wrappedClose.getLocationInWindow(it) }
        val barLoc = IntArray(2).also { wrappedBar.getLocationInWindow(it) }
        assertEquals("dismissable message width must match HA (570 dp)", 570, wrappedMsg.width)
        assertEquals("close button right inset must match HA (12 dp)", 12, (barLoc[0] + wrappedBar.width) - (closeLoc[0] + wrappedClose.width))

        // 2. Action + dismissable toast: 4 px between action button and close button, 12 px right inset.
        host.clear()
        host.show(
            HaToast(
                "Dashboard changes saved",
                action = HaToast.Action("Undo") {},
                durationMs = -1L,
                dismissable = true,
            ),
        )
        measureAndLayout()
        val actionBar = host.activeToastView as ViewGroup
        val actionBtn = all(actionBar).filterIsInstance<TextView>().single { it.text.toString() == "Undo" }
        val actionClose = all(actionBar).single { it.contentDescription == "Close" }
        val aBarLoc = IntArray(2).also { actionBar.getLocationInWindow(it) }
        val aBtnLoc = IntArray(2).also { actionBtn.getLocationInWindow(it) }
        val aCloseLoc = IntArray(2).also { actionClose.getLocationInWindow(it) }
        assertEquals("close button right inset with action must match HA (12 dp)", 12, (aBarLoc[0] + actionBar.width) - (aCloseLoc[0] + actionClose.width))
        assertEquals("gap between action button and close button must match HA (4 dp)", 4, aCloseLoc[0] - (aBtnLoc[0] + actionBtn.width))
    }

    // ---- Where Vitro shows one ----

    private fun context(store: EntityStore, toasts: MutableList<HaToast>, ws: MutableList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callWs = { msg, done -> ws += msg to done }, showToast = { toasts += it },
    )

    @Test
    fun anUpdateThatFailsAfterItsDialogClosedSaysSoInAToast() {
        val store = EntityStore().apply {
            putLocal(EntityState(UPDATE, "on", mapOf("supported_features" to 1, "friendly_name" to "Firmware",
                "installed_version" to "1.0", "latest_version" to "1.1", "in_progress" to false)))
        }
        val toasts = ArrayList<HaToast>()
        val ws = ArrayList<Pair<JSONObject, (Boolean, Any?, JSONObject?) -> Unit>>()
        val sheet = MoreInfoSheet(context(store, toasts, ws)) {}
        activity.setContentView(sheet)
        sheet.show(UPDATE)
        idle()
        all(sheet).filterIsInstance<HaButton>().single { it.contentDescription == "Update" && it.visibility == View.VISIBLE }.performClick()
        sheet.dismiss()
        ws.single { it.first.optString("type") == "call_service" }.second(false, null, JSONObject().put("code", "home_assistant_error").put("message", "Device offline"))
        idle()
        val toast = toasts.single()
        assertEquals("The update could not be started: Device offline", toast.message)
        assertEquals(10_000L, toast.durationMs)
    }

    @Test
    fun aTapWithNothingToActOnSaysSoInAToast() {
        val toasts = ArrayList<HaToast>()
        val ctx = context(EntityStore(), toasts, ArrayList())
        ctx.performAction(ActionConfig(action = "more-info"), null)
        ctx.performAction(ActionConfig(action = "toggle"), null)
        ctx.performAction(ActionConfig(action = "navigate"), null)
        ctx.performAction(ActionConfig(action = "url"), null)
        ctx.performAction(ActionConfig(action = "perform-action"), null)
        assertEquals(listOf(
            "No entity provided for more info dialog", "No entity provided to toggle", "No navigation path specified",
            "No URL to open specified", "No action to run specified",
        ), toasts.map { it.message })
    }

    @Test
    fun theConnectionLostToastWaitsASecondAndGoesWhenItsBack() {
        val view = VitroView(activity, EntityStore(), Color.BLACK)
        activity.setContentView(view)
        view.setConnectionBanner("Connection lost. Reconnecting…")
        after(500)
        assertTrue("a quick reconnect shows nothing", view.toastMessages.isEmpty())
        view.setConnectionBanner(null)
        after(2_000)
        assertTrue(view.toastMessages.isEmpty())
        view.setConnectionBanner("Connection lost. Reconnecting…")
        after(1_100)
        assertEquals(listOf("Connection lost. Reconnecting…"), view.toastMessages)
        after(60_000)
        assertEquals("it stays while the connection is down", 1, view.toastMessages.size)
        view.setConnectionBanner(null)
        after(500)
        assertTrue(view.toastMessages.isEmpty())
    }

    @Test
    fun aToastOnScreenStaysAboveAMoreInfoSheetOpenedAfterIt() {
        val store = EntityStore().apply { putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))) }
        val view = VitroView(activity, store, Color.BLACK)
        view.useTestSession(context(store, ArrayList(), ArrayList()).session)
        activity.setContentView(view)
        view.showToast(HaToast("Update failed", durationMs = -1L))
        idle()
        val host = (0 until view.childCount).map(view::getChildAt).single { it is HaToastHost }
        view.openMoreInfo("light.desk")
        idle()
        val sheet = (0 until view.childCount).map(view::getChildAt).single { it is MoreInfoSheet }
        assertTrue("the sheet is under the toasts", view.indexOfChild(sheet) < view.indexOfChild(host))
        assertEquals(view.childCount - 1, view.indexOfChild(host))
        assertEquals(listOf("Update failed"), view.toastMessages)
    }

    @Test
    fun parityToastIdentitySurvivesLaterConnectionBannerToast() {
        val view = VitroView(activity, EntityStore(), Color.BLACK)
        activity.setContentView(view)
        val layout = {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 1080, 720)
        }
        val expectedMsg = "Saved dashboard configuration"
        view.showToast(HaToast(expectedMsg, durationMs = -1L, id = dev.glassworks.engine.vitro.device.VitroDump.PARITY_TOAST_ID))
        after(300)
        layout()
        val parityView = dev.glassworks.engine.vitro.device.VitroDump.activeReadyToast(view, dev.glassworks.engine.vitro.device.VitroDump.PARITY_TOAST_ID)
        assertTrue("configured parity toast is ready", parityView != null)
        // Single-toast default (toastId = null) stays unchanged.
        assertEquals(parityView, dev.glassworks.engine.vitro.device.VitroDump.activeReadyToast(view))

        // A later unrelated connection-lost toast appended via setConnectionBanner must NOT replace our parity capture.
        view.setConnectionBanner("Connection lost. Reconnecting…")
        after(1_500)
        layout()
        assertEquals(listOf(expectedMsg, "Connection lost. Reconnecting…"), view.toastMessages)
        val newestView = dev.glassworks.engine.vitro.device.VitroDump.activeReadyToast(view)
        assertTrue("connection-lost toast became the newest active toast", newestView != null && newestView !== parityView)
        assertEquals(
            "activeReadyToast with parity id still selects the configured toast",
            parityView,
            dev.glassworks.engine.vitro.device.VitroDump.activeReadyToast(view, dev.glassworks.engine.vitro.device.VitroDump.PARITY_TOAST_ID),
        )
        val dump = dev.glassworks.engine.vitro.device.VitroDump.dump(
            view,
            1f,
            toast = true,
            toastId = dev.glassworks.engine.vitro.device.VitroDump.PARITY_TOAST_ID,
        )
        val texts = dump.getJSONArray("texts")
        val captured = (0 until texts.length()).map { texts.getJSONObject(it).getString("text") }
        assertTrue("dump captured configured toast message, got $captured", expectedMsg in captured)
        assertTrue("dump must not capture connection-lost toast, got $captured", "Connection lost. Reconnecting…" !in captured)
    }

    private companion object {
        const val UPDATE = "update.hallway_display_firmware"
    }
}
