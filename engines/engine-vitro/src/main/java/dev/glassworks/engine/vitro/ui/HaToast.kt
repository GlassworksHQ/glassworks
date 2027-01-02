/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.DialogShadow
import dev.glassworks.engine.vitro.cards.PageSize
import dev.glassworks.engine.vitro.cards.pageCssPx
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.ServiceCallFailure
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.ui.Inter
import org.json.JSONObject

/**
 * A toast as HA's `showToast` asks for one (`ShowToastParams`): [message], an optional [action] button (its label and
 * what it does), how long it stays ([durationMs]: HA's default and least is 4 s; 0 closes the toast with the same [id],
 * or the newest one without an id), an [id] that replaces a toast already showing instead of adding one, and a close
 * button when [dismissable]. [onDismiss] runs when the close button closes it.
 */
class HaToast(
    val message: String,
    val action: Action? = null,
    val durationMs: Long? = null,
    val id: String? = null,
    val dismissable: Boolean = false,
    val announce: String? = null,
    val onDismiss: (() -> Unit)? = null,
) {
    class Action(val text: String, val run: () -> Unit)

    companion object {
        internal fun serviceFailure(message: String) = HaToast(message, durationMs = ServiceCallFailure.TOAST_MS)

        internal fun serviceUnavailable(domain: String, service: String) =
            serviceFailure(ServiceCallFailure.message(domain, service, null, null))

        // App copy follows the HA profile language. HA's own catalogs supply the menu label.
        private val notices by lazy {
            val path = "/dev/glassworks/engine/vitro/strings/not-supported.json"
            HaToast::class.java.getResourceAsStream(path)?.bufferedReader()?.use { JSONObject(it.readText()) }
                ?: JSONObject()
        }

        internal fun unsupported(language: String = HaLocale.current.language) = HaToast(
            notices.text(language)
                ?: notices.text(language.substringBefore('-'))
                ?: notices.text("en")
                ?: "Not supported on Glassworks"
        )
    }
}

/**
 * HA's `notification-manager` and `ha-toast` (frontend 20261028.5): toasts stacked at the bottom of the window, 16 px
 * up and centered, 8 px apart, the newest last. Each is a dark bar (`--ha-color-neutral-10`, white text, 4 px corners,
 * `--wa-shadow-l`) at least 48 px tall with 12 px by 16 px of padding, between 350 and 650 px wide (the window's width
 * and square on a window at most 450 wide or 500 tall), with its plain action button and close button after the
 * message. It fades and rises 8 px in over 150 ms, stays [HaToast.durationMs], and goes the same way. TalkBack reads it
 * as HA's `role="status"` live region is read: politely, as it appears.
 *
 * The host is a full-window layer that takes no touches but its toasts'. Main thread only.
 */
class HaToastHost(context: Context, private val theme: () -> ResolvedTheme) : FrameLayout(context) {
    private val dp get() = resources.displayMetrics.density

    /** Its own width in the measure pass its toasts are measured in: [getWidth] is still the last layout's then. */
    private var hostPx = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        hostPx = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** The page's, once it's in one. */
    internal var viewport = HostViewport(resources)
    private val main = Handler(Looper.getMainLooper())
    private val stack = object : LinearLayout(context) {
        // Under each toast, and as see-through as it is: Android's own shadow is lighter than the page's.
        override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
            (child as? ToastView)?.let { it.shadow.draw(canvas, it) }
            return super.drawChild(canvas, child, drawingTime)
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        clipToPadding = false
    }
    private var anonymous = 0

    /** One toast on screen: its key (`identified-<id>` or `anonymous-<n>`), view, params and timer. */
    private inner class Shown(val key: String, var params: HaToast, val view: ToastView) {
        var closing = false
        val timeout = Runnable { hide(this, dismissed = false) }
    }

    private val shown = ArrayList<Shown>()

    init {
        clipChildren = false
        // A layer over the dashboard and any sheet: it has no touch of its own (the toasts take theirs).
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(stack, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = px(16f)
        })
    }

    /** The toasts showing, oldest first: their messages (tests, Clarity). */
    val messages: List<String> get() = shown.filter { !it.closing }.map { it.params.message }

    /** The newest non-closing toast view on screen, for device parity dumps (#2213). */
    internal val activeToastView: View? get() = activeToastView(null)

    /** The non-closing toast view matching [id], or the newest non-closing toast when [id] is null (#2213). */
    internal fun activeToastView(id: String?): View? =
        if (id != null) shown.lastOrNull { !it.closing && it.params.id == id }?.view
        else shown.lastOrNull { !it.closing }?.view

    /** `showDialog`: shows [toast], replaces the one with its [HaToast.id], or (duration 0) closes one. */
    fun show(toast: HaToast) {
        if (toast.durationMs == 0L) {
            val target = if (toast.id != null) shown.firstOrNull { it.key == "identified-${toast.id}" }
            else shown.lastOrNull { it.params.id == null }
            target?.let { hide(it, dismissed = false) }
            return
        }
        val key = toast.id?.let { "identified-$it" } ?: "anonymous-${++anonymous}"
        val existing = shown.firstOrNull { it.key == key && !it.closing }
        // Re-entered above whatever opened since (a sheet), as HA's stack re-enters the top layer.
        bringToFront()
        if (existing != null) {
            existing.params = toast
            existing.view.bind(toast)
            arm(existing)
            existing.view.announce(toast)
            return
        }
        val view = ToastView(context, toast)
        val entry = Shown(key, toast, view)
        shown += entry
        view.onAction = { run ->
            hide(entry, dismissed = false)
            run()
        }
        view.onClose = { hide(entry, dismissed = true) }
        stack.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (stack.childCount > 0) topMargin = px(8f)
        })
        view.alpha = 0f
        view.translationY = 8f * dp
        // Its shadow follows it in and out.
        view.animate().setUpdateListener { stack.invalidate() }
        view.animate().alpha(1f).translationY(0f).setDuration(ANIMATION_MS).setInterpolator(EASE).withEndAction {
            if (!entry.closing) arm(entry)
        }.start()
        view.announce(toast)
    }

    /** Closes every toast now (the view goes away). */
    fun clear() {
        shown.forEach { main.removeCallbacks(it.timeout); it.view.animate().cancel() }
        shown.clear()
        stack.removeAllViews()
    }

    private fun hide(entry: Shown, dismissed: Boolean) {
        if (entry.closing) return
        entry.closing = true
        main.removeCallbacks(entry.timeout)
        if (dismissed) entry.params.onDismiss?.invoke()
        entry.view.animate().cancel()
        entry.view.animate().alpha(0f).translationY(8f * dp).setDuration(ANIMATION_MS).setInterpolator(EASE).withEndAction {
            shown.remove(entry)
            stack.removeView(entry.view)
            // The next toast up is the first now: no gap over it.
            (stack.getChildAt(0)?.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                if (lp.topMargin != 0) { lp.topMargin = 0; stack.getChildAt(0).layoutParams = lp }
            }
        }.start()
    }

    /** HA's normalized duration: unset or up to 4 s is 4 s; a negative one stays until it's closed. */
    private fun duration(t: HaToast): Long? {
        val d = t.durationMs ?: return MIN_DURATION_MS
        return when {
            d < 0 -> null
            d <= MIN_DURATION_MS -> MIN_DURATION_MS
            else -> d
        }
    }

    private fun arm(entry: Shown) {
        main.removeCallbacks(entry.timeout)
        duration(entry.params)?.let { main.postDelayed(entry.timeout, it) }
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    private fun px(css: Float): Int = Math.round(css * dp)

    /** One `ha-toast`. */
    private inner class ToastView(context: Context, toast: HaToast) : MirrorLinearLayout(context) {
        var onAction: ((() -> Unit) -> Unit)? = null
        var onClose: (() -> Unit)? = null
        private val messageView = TextView(context)
        /** `--wa-shadow-l`, which is `--ha-box-shadow-l`, as under a dialog. */
        var shadow = DialogShadow(theme().dark, dp, 0f)
            private set
        private val actions = MirrorLinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (rtlByHand(this)) clipToPadding = false // The close button reaches into the smaller, mirrored end inset.
            minimumHeight = px(48f)
            setPadding(px(16f), px(12f), px(16f), px(12f))
            isClickable = true // its own taps stay on it
            VitroAccess.notAControl(this)
            val t = theme()
            messageView.apply {
                followPageParagraph()
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, t.pageCssPx(PageSize.M))
                setTextColor(onNeutralLoud(t))
                cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, 14f)
                includeFontPadding = false
                ellipsize = null
                // role="status", aria-live="polite": TalkBack reads it when it changes.
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            }
            addView(messageView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(actions, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8f) })
            bind(toast)
        }

        fun bind(toast: HaToast) {
            val t = theme()
            val narrow = narrowWindow()
            // HA's `::slotted(ha-icon-button) { margin-inline: -4px }` pulls the dismiss button 4 px toward both its
            // trailing toast edge (16 -> 12 px) and whatever precedes it (8 -> 4 px), giving the message 8 px more room
            // while keeping the close button's full 48x48 dp touch target inside its parent (#2334).
            setPaddingRelative(px(16f), px(12f), px(if (toast.dismissable) 12f else 16f), px(12f))
            (actions.layoutParams as LayoutParams).marginStart = px(if (toast.action == null && toast.dismissable) 4f else 8f)
            // Kept here: a GradientDrawable only tells its corner radius from Android 7 on.
            val radius = if (narrow) 0f else 4f * dp
            background = GradientDrawable().apply {
                setColor(t.color("ha-color-neutral-10"))
                cornerRadius = radius
                shadow = DialogShadow(t.dark, dp, radius)
            }
            messageView.text = lines(toast.message)
            actions.removeAllViews()
            toast.action?.let { a ->
                // ha-button appearance="plain" size="s": 32 px tall, 12 px sides, 14 px medium in the brand's color.
                val button = TextView(context).apply {
                    text = a.text
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, t.pageCssPx(PageSize.M))
                    setTextColor(t.color("ha-color-on-primary-normal"))
                    cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 14f)
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(px(12f), 0, px(12f), 0)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onAction?.invoke(a.run) }
                }
                dev.glassworks.engine.vitro.cards.applyHaRipple(button, 999f, true)
                VitroAccess.role(button, A11yRole.BUTTON, a.text)
                actions.addView(button, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(32f)))
            }
            if (toast.dismissable) {
                val close = FrameLayout(context).apply {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onClose?.invoke() }
                    addView(MdiIconView(context).apply { setIcon("mdi:close", onNeutralLoud(t)) },
                        FrameLayout.LayoutParams(px(24f), px(24f), Gravity.CENTER))
                }
                dev.glassworks.engine.vitro.cards.applyHaRipple(close, 999f, true)
                VitroAccess.role(close, A11yRole.BUTTON, HaText.ui("ui.common.close"))
                actions.addView(close, LayoutParams(px(48f), px(48f)).apply { if (actions.childCount > 0) marginStart = px(4f) })
            }
            actions.visibility = if (actions.childCount > 0) VISIBLE else GONE
        }

        /** [message] on the page's `line-height: normal`: Roboto's lines are 4/3 em apart there. */
        private fun lines(message: String): CharSequence {
            val total = messageView.textSize * 4f / 3f
            val fm = messageView.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, total)
            return android.text.SpannableString(message).apply {
                setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above)), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            }
        }

        /** HA's live region speaks the message (or its `announceMessage`) when the toast shows. */
        fun announce(toast: HaToast) {
            announceForAccessibility(toast.announce ?: toast.message)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // `width: max-content` between `min(350px, 100vw - 16px)` and `min(650px, 100vw)`; the window's width on a
            // narrow one.
            val windowPx = hostPx.takeIf { it > 0 } ?: viewport.widthPx
            val maxW = if (narrowWindow()) windowPx else minOf(px(650f), windowPx)
            val minW = if (narrowWindow()) windowPx else minOf(px(350f), windowPx - px(16f))
            super.onMeasure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), heightMeasureSpec)
            if (measuredWidth < minW) {
                super.onMeasure(MeasureSpec.makeMeasureSpec(minW, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }
    }

    /** `(max-width: 450px), (max-height: 500px)`. */
    private fun narrowWindow(): Boolean = viewport.phoneSized

    private fun onNeutralLoud(t: ResolvedTheme): Int = t.color("ha-color-on-neutral-loud")

    companion object {
        const val MIN_DURATION_MS = 4_000L
        const val ANIMATION_MS = 150L
        private val EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
        private const val NEUTRAL_10 = 0xFF202020.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
        private const val PRIMARY_40 = 0xFF009AC7.toInt()
        private const val PRIMARY_60 = 0xFF37C8FD.toInt()
    }
}
