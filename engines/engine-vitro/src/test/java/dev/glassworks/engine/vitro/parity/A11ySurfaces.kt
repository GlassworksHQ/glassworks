/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarEventDialog
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.HaCodeDialog
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.LogbookDetailDialog
import dev.glassworks.engine.vitro.cards.MoreInfoDetailsView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.device.CameraControlsHold
import dev.glassworks.engine.vitro.device.PopUpStep
import dev.glassworks.engine.vitro.device.VitroDump
import dev.glassworks.engine.vitro.panels.nativePanel
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HomeWelcomeBanner
import dev.glassworks.engine.vitro.ui.SubviewToolbar
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Walk the surface the device run actually opens, including dialogs with a window of their own. */
internal class A11ySurfaces(
    private val case: ParityCase,
    private val renderer: ParityRenderer,
    private val problems: MutableList<String>,
) {
    val counts = linkedMapOf<String, Int>()

    private fun walk(label: String, root: View, interactive: Boolean = true): List<View> {
        check(root.isShown && root.width > 0 && root.height > 0) { "$label isn't on screen" }
        val controls = mutableListOf<View>()
        problems += A11yWalk.problems(root) { controls.add(it) }.map { "${case.id}: $label $it" }
        counts[label] = controls.size
        if (interactive && controls.isEmpty()) problems += "${case.id}: $label has no controls"
        return controls
    }

    /** Drain image/font/graph jobs started by a sheet or overlay before walking or destroying the activity (#2199). */
    fun settle(view: VitroView, drainTimeoutMs: Long = ParityRenderer.IMAGE_TIMEOUT_MS) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        renderer.drainPending(view, drainTimeoutMs)
        view.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(view.height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.width, view.height)
    }

    fun visit(render: VitroRender) {
        val v = render.root as VitroView
        val device = case.device
        if (case.panel != null && device?.generated != true) {
            val panel = checkNotNull(v.nativePanel)
            if (case.panelAction == "add_target") {
                check(panel is dev.glassworks.engine.vitro.panels.RecorderPanelView)
                val picker = checkNotNull(panel.shownPicker)
                val controls = walk("picker", picker)
                if (controls.firstOrNull() !is EditText || picker.findFocus() !is EditText) {
                    problems += "${case.id}: search must take focus first"
                }
                if (panel.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS ||
                    panel.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                    problems += "${case.id}: the panel is still reachable behind the target picker"
                }
                picker.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
                settle(v)
                check(panel.shownPicker == null && panel.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS &&
                    panel.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) { "Panel inaccessible after closing the picker" }
            }
            walk("panel", panel)
            return
        }
        val spec = device?.spec
        if (case.moreInfo != null) {
            moreInfo(v, checkNotNull(spec))
            return
        }
        if (case.islands) check(render.islandTexts.isNotEmpty()) { "No island drawn" }
        // Static cards can have no controls. Still require a real card, even for a broken picture.
        if (device?.generated != true && spec?.has("popup") != true) {
            check(render.slotViews.any { it.isShown && it.width > 0 && it.height > 0 }) { "No card drawn" }
        }
        if (spec?.has("chrome") == true) {
            for ((index, card) in render.slotViews.withIndex()) walk("card ${index + 1}", card, interactive = false)
        } else walk(if (device?.generated == true) "panel" else "page", v, interactive = device?.generated == true)
        if (spec == null) return
        spec.optJSONObject("chrome")?.let { chrome(v, it) }
        if (spec.has("dialog")) dialog(v, spec.getString("dialog"))
        if (spec.has("popup")) {
            if (!case.islands) PopUpStep.open(v, spec.getString("popup"))
            settle(v)
            walk("popup", checkNotNull(PopUpStep.surface(v)) { "No pop-up" })
            v.popUps.reset()
        }
        spec.optJSONObject("toast")?.let { toast(v, it) }
    }

    private fun dialog(v: VitroView, kind: String) {
        val card = VitroDump.slots(v).first().first
        check(VitroDump.actionDialogRoot(kind) == null) { "An earlier $kind dialog is still open" }
        try {
            check(VitroDump.findActionDialogTarget(card, kind)?.performClick() == true) { "No $kind trigger" }
            settle(v)
            val root = checkNotNull(VitroDump.actionDialogRoot(kind)) { "No $kind window" }
            val controls = walk(kind, root)
            if (kind == "confirm" && controls != listOf(HaConfirmDialog.lastView?.dismissButton, HaConfirmDialog.lastView?.confirmButton)) {
                problems += "${case.id}: expected dismiss then confirm"
            }
            if (kind.startsWith("code-")) {
                val code = checkNotNull(HaCodeDialog.lastView)
                check(code.numeric == (kind == "code-number"))
                if (controls.take(2) != listOf(code.closeButton, code.codeInput)) problems += "${case.id}: expected Close then Code"
            }
            if (kind == "speakers") {
                val speakers = checkNotNull(GroupSpeakersDialog.lastView)
                if (controls.take(2) != listOf(speakers.closeButton, speakers.selectAll) ||
                    controls.takeLast(2) != listOf(speakers.cancel, speakers.apply)) {
                    problems += "${case.id}: expected Close and Select all before the speakers, Cancel and Apply after"
                }
            }
        } finally {
            when (kind) {
                "confirm" -> HaConfirmDialog.closeFor(v.context)
                "code-number", "code-text" -> HaCodeDialog.closeFor(v.context)
                "logbook-detail" -> LogbookDetailDialog.closeFor(v.context)
                "speakers" -> GroupSpeakersDialog.lastShown?.dismiss()
                "calendar-event" -> CalendarEventDialog.open?.close()
            }
        }
    }

    private fun moreInfo(v: VitroView, spec: JSONObject) {
        val sheet = checkNotNull(v.openSheet)
        val tab = spec.optString("more_info_tab")
        when (tab) {
            "history" -> {
                check(sheet.historyTabButton.isShown && sheet.historyTabButton.performClick())
                settle(v)
                check(sheet.isShowingHistory)
            }
            "details", "details-yaml" -> {
                val details = VitroDump.all(sheet).filterIsInstance<MoreInfoDetailsView>().single()
                if (tab == "details-yaml") {
                    val label = HaText.ui("ui.dialogs.more_info_control.toggle_yaml_mode")
                    check(VitroDump.all(sheet).single { it.isClickable && it.contentDescription == label }.performClick())
                    settle(v)
                }
                check(details.showingYaml == (tab == "details-yaml"))
            }
            "" -> Unit
            else -> error("Unknown More Info tab $tab")
        }
        val hold = if (spec.optBoolean("more_info_camera_zoom")) CameraControlsHold.hold(VitroDump.all(sheet), true) else null
        try {
            if (hold != null) settle(v)
            walk(tab.ifEmpty { "more-info" }, sheet)
        } finally {
            hold?.close()
        }
    }

    private fun chrome(v: VitroView, chrome: JSONObject) {
        val header = v.header.takeIf { it.isShown } ?: VitroDump.all(v).filterIsInstance<SubviewToolbar>().single { it.isShown }
        walk("header", header, interactive = header === v.header)
        if (chrome.optBoolean("welcome")) {
            val banner = VitroDump.all(v).filterIsInstance<HomeWelcomeBanner>().single { it.isShown }
            check(banner.button in walk("welcome", banner)) { "${case.id}: Learn more isn't reachable" }
        }
        when (chrome.optString("action")) {
            "overflow" -> {
                val label = HaText.ui("ui.panel.lovelace.editor.menu.open")
                check(VitroDump.all(header).single { it.isShown && it.contentDescription == label }.performClick())
                settle(v)
                walk("overflow", checkNotNull(v.header.menu.surfaceView))
                v.header.menu.close()
            }
            "drawer" -> {
                v.sidebar.toggle()
                settle(v)
                check(v.sidebar.open)
                walk("drawer", checkNotNull(v.sidebar.panelView))
                v.sidebar.close()
            }
            "" -> if (chrome.getString("sidebar") != "always_hidden") {
                check(v.sidebar.inset > 0 && v.sidebar.isReady)
                walk("sidebar", checkNotNull(v.sidebar.panelView))
            }
            else -> error("Unknown header action $chrome")
        }
    }

    private fun toast(v: VitroView, toast: JSONObject) {
        val message = toast.getString("message")
        val action = toast.optString("action").takeIf { it.isNotEmpty() }
        val dismiss = toast.optBoolean("dismissable")
        v.showToast(HaToast(message, action?.let { HaToast.Action(it) {} }, -1L, VitroDump.PARITY_TOAST_ID, dismiss))
        settle(v)
        val root = checkNotNull(VitroDump.activeReadyToast(v, VitroDump.PARITY_TOAST_ID))
        val controls = walk("toast", root, interactive = action != null || dismiss)
        val status = VitroDump.all(root).filterIsInstance<TextView>().single { it.accessibilityLiveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE }
        check(status.isShown && status.text.toString() == message) { "Missing toast announcement" }
        val expected = listOfNotNull(action, HaText.ui("ui.common.close").takeIf { dismiss })
        if (controls.map { it.contentDescription?.toString() } != expected) {
            problems += "${case.id}: after the status, expected only $expected"
        }
    }
}
