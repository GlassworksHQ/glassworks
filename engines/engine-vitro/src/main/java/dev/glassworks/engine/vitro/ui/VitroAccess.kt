/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.TargetApi
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.AdapterView
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.SeekBar
import dev.glassworks.platform.Platform
import java.util.Collections
import java.util.WeakHashMap

/**
 * What a control is, for TalkBack: the role HA's page gives the element (`role`, `aria-checked`, `aria-pressed`),
 * as the Android widget class TalkBack announces it by.
 */
internal enum class A11yRole(val className: String) {
    /** `role="button"`, HA's default for anything that acts on a press (cards, chips, icon buttons, keypads). */
    BUTTON("android.widget.Button"),

    /** `role="switch"` with `aria-checked`: `ha-switch`, `ha-control-switch`, `ha-entity-toggle`. */
    SWITCH("android.widget.Switch"),

    /** `role="checkbox"` with `aria-checked`: a to-do item's check box. */
    CHECKBOX("android.widget.CheckBox"),

    /** `role="radio"` with `aria-checked`: one choice of `ha-control-select` (the HVAC modes). */
    RADIO("android.widget.RadioButton"),

    /** A button that stays pressed (`aria-pressed`): the light's mode buttons, a calendar's view buttons. */
    TOGGLE_BUTTON("android.widget.ToggleButton"),

    /** An `img`, pressable or not: a picture header or footer. */
    IMAGE("android.widget.ImageView"),
}

/**
 * Accessibility for Vitro's controls, the way HA's page exposes them.
 *
 * Controls name themselves where they're built ([role], `contentDescription`). [applyDefaults] does what every control
 * needs on top: keyboard focus, so DPAD and Enter reach it on Android 6 and 7 too (which have no automatic focus for
 * clickable views), and HA's default `role="button"` for a control that doesn't declare another role. [install] runs
 * it on a view tree while TalkBack is on or a keyboard or D-pad is attached, and never otherwise.
 */
internal object VitroAccess {
    /**
     * Offers `ACTION_SET_PROGRESS` on a slider's node, so an accessibility service can set its value: API 24 and up
     * (Platform.hasSetProgressAction), nothing on the legacy build. Sliders outside [AdjustableAccess] call it here, so
     * the API 24 call stays in this file (tools/legacy/api23-baseline.txt).
     */
    fun offerSetProgress(info: AccessibilityNodeInfo) {
        if (Platform.hasSetProgressAction) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
    }

    /** Views whose role was set where they were built: [applyDefaults] leaves them alone. */
    private val declared: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    /** Classes that describe themselves (`onInitializeAccessibilityNodeInfo` of their own), by class. */
    private val selfDescribing = HashMap<Class<*>, Boolean>()

    /**
     * Gives [view] the role [role]; with [checked], a checkable state read when TalkBack asks (`aria-checked`, or for
     * [A11yRole.TOGGLE_BUTTON] `aria-pressed`). [label], when given, is its name; [name] is one read when TalkBack
     * asks, for a view with no description of its own (a name that follows a template, say). It also takes keyboard
     * focus. [stateDescription] names a state such as a partly selected checkbox on the accessibility node.
     */
    fun role(
        view: View,
        role: A11yRole,
        label: CharSequence? = null,
        name: (() -> CharSequence?)? = null,
        stateDescription: CharSequence? = null,
        actionLabel: ((hold: Boolean) -> String?)? = null,
        checked: (() -> Boolean)? = null,
    ) {
        if (label != null) view.contentDescription = label
        view.isFocusable = true
        declared += view
        view.accessibilityDelegate = RoleDelegate(role, checked, name, stateDescription, actionLabel)
    }

    /**
     * A container that's clickable only to keep taps from reaching what's under it (a sheet's panel, its scrim):
     * not a control for TalkBack or the keyboard.
     */
    fun notAControl(view: View) {
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        view.isFocusable = false
        declared += view
    }

    /**
     * Tells TalkBack a slider's value changed (an edit, or a new value from HA), as Android's own SeekBar does with
     * `TYPE_VIEW_SELECTED`, so it reads the new value. Nothing while no accessibility service is on.
     */
    fun valueChanged(view: View) {
        val am = view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am?.isEnabled == true && view.isAttachedToWindow) view.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED)
    }

    /** Whether controls need [applyDefaults] now: TalkBack (or another service) is on, or there are keys to press. */
    fun wanted(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (am?.isEnabled == true) return true
        val c = context.resources.configuration
        val keyboard = c.keyboard != Configuration.KEYBOARD_NOKEYS && c.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
        val dpad = c.navigation == Configuration.NAVIGATION_DPAD || c.navigation == Configuration.NAVIGATION_TRACKBALL
        return keyboard || dpad
    }

    /**
     * Excludes [root] (and its descendants) from Android 11+ Content Capture so dashboard views aren't walked on
     * layout or handed to Android's suggestions (#4869), and applies [applyDefaults] to [root] after each layout while
     * [wanted] (and once more when TalkBack turns on, so the next layout picks up views built since).
     */
    fun install(root: View) {
        Platform.noContentCapture(root)
        val onLayout = ViewTreeObserver.OnGlobalLayoutListener { if (wanted(root.context)) applyDefaults(root) }
        val am = root.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val onState = AccessibilityManager.AccessibilityStateChangeListener { on -> if (on) root.requestLayout() }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.viewTreeObserver.addOnGlobalLayoutListener(onLayout)
                am?.addAccessibilityStateChangeListener(onState)
            }

            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.removeOnGlobalLayoutListener(onLayout)
                am?.removeAccessibilityStateChangeListener(onState)
            }
        })
    }

    /** Every exposed control under [root] takes keyboard focus, and is a button unless it says what else it is. */
    fun applyDefaults(root: View) {
        if (root.visibility != View.VISIBLE) return
        if (root is AdapterView<*>) {
            // Android's lists are clickable from the start, and say the same of the box round each row. Without a tap of the
            // list's own only what's in the rows is something to press (#4060).
            if (root.onItemClickListener == null) root.isClickable = false
            if (declared.add(root)) root.accessibilityDelegate = LIST
        } else if (isControl(root)) {
            if (!explicitlyFocusable(root)) root.isFocusable = true
            if (root !in declared && !hasOwnRole(root)) {
                declared += root
                root.accessibilityDelegate = BUTTON
            }
        }
        val g = root as? ViewGroup ?: return
        for (i in 0 until g.childCount) applyDefaults(g.getChildAt(i))
    }

    /**
     * A name for a control that shows an icon and nothing else, where HA's page gives it none either (an icon has no
     * title there): the icon's own words, `mdi:home-floor-1` as "Home floor 1". Empty for no icon.
     */
    fun iconWords(icon: String?): String {
        val words = icon.orEmpty().substringAfter(':').replace('-', ' ').replace('_', ' ').trim()
        return words.replaceFirstChar { it.uppercaseChar() }
    }

    /** A view TalkBack and the keyboard treat as a control. Covering a scrim hides its children too,
     * but must never turn the scrim itself into a focusable button. */
    fun isControl(v: View): Boolean =
        (v.isClickable || v.isLongClickable) && v.isEnabled &&
            v.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO &&
            v.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

    /** Focusable for keys on every Android version: Android 8's automatic focus doesn't count before it. */
    fun explicitlyFocusable(v: View): Boolean =
        if (Platform.hasFocusableAuto) v.focusable == View.FOCUSABLE else v.isFocusable

    /** A widget with a role of its own, virtual nodes, or a class that describes itself (a dial, a slider). */
    private fun hasOwnRole(v: View): Boolean =
        v is CompoundButton || v is SeekBar || v is EditText || v.accessibilityNodeProvider != null ||
            selfDescribing.getOrPut(v.javaClass) { describesItself(v.javaClass) }

    private fun describesItself(cls: Class<*>): Boolean {
        var c: Class<*>? = cls
        while (c != null && !c.name.startsWith("android.")) {
            if (c.declaredMethods.any { it.name == "onInitializeAccessibilityNodeInfo" }) return true
            c = c.superclass
        }
        return false
    }

    /** Android 11's call in a class of its own, so Android 10 verifies this one at install (StartPathVerifyTest). */
    internal object Api30 {
        fun setStateDescription(info: AccessibilityNodeInfo, text: CharSequence) { info.stateDescription = text }
    }

    /** Android 8's call, behind `Platform.hasAccessibilityHintText`: below it a node gets no hint. */
    internal object Api26 {
        @TargetApi(Build.VERSION_CODES.O)
        fun setHintText(info: AccessibilityNodeInfo, text: CharSequence) { info.hintText = text }
    }

    private val BUTTON = RoleDelegate(A11yRole.BUTTON, null, null)

    /** A list is where its rows are, no stop of its own. TalkBack hears how many there are, which newer Androids leave open. */
    private val LIST = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.isClickable = false
            info.isFocusable = false
            info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_FOCUS)
            val rows = (host as? AdapterView<*>)?.adapter?.count ?: return
            info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(rows, 1, false)
        }
    }

    private class RoleDelegate(
        val role: A11yRole,
        val checked: (() -> Boolean)?,
        val name: (() -> CharSequence?)?,
        val stateDescription: CharSequence? = null,
        val actionLabel: ((hold: Boolean) -> String?)? = null,
    ) : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = role.className
            if (host.contentDescription.isNullOrBlank()) name?.invoke()?.takeIf { it.isNotBlank() }?.let { info.contentDescription = it }
            if (actionLabel != null && info.isEnabled) {
                if (info.isClickable) actionLabel(false)?.let {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, it))
                }
                if (info.isLongClickable) actionLabel(true)?.let {
                    info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, it))
                }
            }
            val on = checked?.invoke() ?: return
            info.isCheckable = true
            info.isChecked = on
            stateDescription?.let { text ->
                if (Platform.hasStateDescription) Api30.setStateDescription(info, text)
                else info.contentDescription = listOfNotNull(info.contentDescription, text).joinToString(", ")
            }
        }
    }
}

/**
 * A slider TalkBack and keys can move, as HA's `role="slider"` controls are: its value and range for TalkBack, whose
 * swipe up and down move it a tenth, or one step with [scrollsByStep] (and, from Android 7, `ACTION_SET_PROGRESS` sets it); with keys, the left and right
 * arrows move it one [step], the page keys a tenth, Home and End to the ends, committed on release (HA's `keyup`), as a
 * drag is on lift. Up and down are left for moving between controls, and an arrow at an end is too, as Android's
 * SeekBar does, so a D-pad never gets stuck on a slider.
 *
 * [preview] shows a value (and tells the slider's listeners), [commit] sends it. [valueText], when given, is what
 * TalkBack reads for the value (Android 11 and up; `2,700 K` rather than a percentage of the range).
 */
internal class AdjustableAccess(
    private val min: () -> Int,
    private val max: () -> Int,
    private val step: () -> Int,
    private val value: () -> Int,
    private val preview: (Int) -> Unit,
    private val commit: (Int) -> Unit,
    /** An edit dropped (a cancelled key, focus gone): show HA's value again. */
    private val restore: () -> Unit = {},
    private val valueText: ((Int) -> CharSequence)? = null,
    /** Whether the control is drawn right to left (a mirrored slider): the arrow keys swap, as HA's do in RTL. */
    private val mirrored: () -> Boolean = { false },
    /** A circular scrubber (hue): the step after the last value is the first one. */
    private val wrap: Boolean = false,
    /** Opt in only when Up and Down adjust a horizontal slider instead of moving focus. */
    private val verticalKeys: Boolean = false,
    /** TalkBack's scroll actions move one [step], as the arrow keys do, not a tenth of the range. */
    private val scrollsByStep: () -> Boolean = { false },
) {
    /** A tenth of the range: a control that counts fewer steps than it has gives its own ([dev.glassworks.engine.vitro.cards.SliderScale]). */
    var tenth: () -> Double = { (max().toLong() - min()) / 10.0 }

    private var pending = false

    /** The key whose release ends the edit (a Shift let go meanwhile doesn't). */
    private var pendingKey = 0

    /** A key edit is showing: a value bound from HA waits until its key comes up. */
    val editing: Boolean get() = pending

    /**
     * HA's `_tenPercentStep` (`ha-control-slider`, `ha-control-circular-slider`): a tenth of the range, never under a
     * step, not cut to a whole number. A 1–100 slider's tenth is 9.9, so 41 goes to 51, not 50. Snapped to the step from
     * the minimum: where a control's step is coarser than HA's (a color temperature's), a tenth still lands where HA's
     * does (4250 K back a tenth of 2000–6500 is 3800 K).
     */
    private fun byTenth(v: Int, sign: Int): Long {
        val s = step().coerceAtLeast(1)
        val raw = v + sign * maxOf(s.toDouble(), tenth())
        return min() + Math.round((raw - min()) / s) * s
    }

    /** In `Long`: one step past the end of a range as long as an `Int` holds would be its start. */
    private fun bounded(v: Long): Int {
        val (lo, hi) = min().toLong() to max().toLong()
        if (!wrap) return v.coerceIn(lo, hi).toInt()
        return (lo + (v - lo).mod(hi - lo + 1)).toInt()
    }

    fun onInitialize(info: AccessibilityNodeInfo) {
        // Inside the range TalkBack is given, even when HA narrowed it under a value that was shown.
        val v = value().coerceIn(min(), maxOf(min(), max()))
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, min().toFloat(), max().toFloat(), v.toFloat(),
        )
        if (wrap || v < max()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (wrap || v > min()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (Platform.hasSetProgressAction) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        if (Platform.hasStateDescription) valueText?.let { VitroAccess.Api30.setStateDescription(info, it(v)) }
    }

    /**
     * TalkBack's scroll actions (a tenth) and `ACTION_SET_PROGRESS` (a value), sent at once. Null for an action this
     * doesn't take.
     */
    fun perform(action: Int, arguments: Bundle? = null): Boolean? {
        val next = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> if (scrollsByStep()) value().toLong() + step() else byTenth(value(), 1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> if (scrollsByStep()) value().toLong() - step() else byTenth(value(), -1)
            android.R.id.accessibilityActionSetProgress -> {
                if (!Platform.hasSetProgressAction) return null
                val p = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN) ?: Float.NaN
                if (p.isNaN()) return false
                Math.round(p).toLong()
            }
            else -> return null
        }.let(::bounded)
        if (next == value()) return false
        // A key edit under way is replaced by this one, which is sent now.
        pending = false
        preview(next)
        commit(next)
        return true
    }

    /** A key: true when it moved the value (the view keeps the key), false to let Android move focus. */
    fun keyDown(keyCode: Int): Boolean {
        val v = value()
        // ha-control-slider's `_handleKeyDown`: ArrowRight lowers the value in RTL, ArrowLeft raises it ([mirrored]).
        val right = (if (mirrored()) -step() else step()).toLong()
        val next = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> if (verticalKeys) v.toLong() + step() else return false
            KeyEvent.KEYCODE_DPAD_DOWN -> if (verticalKeys) v.toLong() - step() else return false
            KeyEvent.KEYCODE_DPAD_RIGHT -> v + right
            KeyEvent.KEYCODE_DPAD_LEFT -> v - right
            KeyEvent.KEYCODE_PAGE_UP -> byTenth(v, 1)
            KeyEvent.KEYCODE_PAGE_DOWN -> byTenth(v, -1)
            KeyEvent.KEYCODE_MOVE_HOME -> min().toLong()
            KeyEvent.KEYCODE_MOVE_END -> max().toLong()
            else -> return false
        }.let(::bounded)
        // At an end: a new press moves focus on, but the held key of an edit under way stays with it (a repeat
        // that moves focus would drop the edit before its key comes up).
        if (next == v) return pending && keyCode == pendingKey
        preview(next)
        pending = true
        pendingKey = keyCode
        return true
    }

    /** The release of a key that moved the value: sends it (a cancelled one doesn't). */
    fun keyUp(event: KeyEvent): Boolean {
        if (!pending || event.keyCode != pendingKey) return false
        pending = false
        // Within the limits as they are now: HA may have narrowed them while the key was held.
        // A fine volume slider commits its live percentage. Its range index alone loses sub-index steps.
        if (event.isCanceled) restore() else commit(value().coerceIn(min(), max()))
        return true
    }

    /** Focus left mid-edit: the edit is dropped, nothing is sent. */
    fun cancel() {
        if (!pending) return
        pending = false
        restore()
    }
}

