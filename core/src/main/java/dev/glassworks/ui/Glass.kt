/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.TouchDelegate
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.brand.Tokens

/**
 * The panel's own screens on the Glassworks brand (glassworks.dev/brand, #63): always night, sky to
 * violet for "on" and "lit", green, amber and rose for status only, one white primary button per
 * screen. The connecting, setup and settings screens build from these pieces. Those over the dashboard give
 * the [colors] of the theme's glass instead ([OverlayLook.colors]). Main thread.
 */
class Glass(val context: Context, val colors: Colors = Colors.NIGHT) {
    val dp = context.resources.displayMetrics.density
    fun px(v: Float) = (v * dp).toInt()

    fun text(sp: Float, color: Int = colors.tx, weight: Int = Inter.REGULAR) = TextView(context).apply {
        textSize = sp
        setTextColor(color)
        typeface = Inter.typeface(context, weight, sp)
        includeFontPadding = false
    }

    /** A name that keeps its words whole where its line is narrow ([WholeWords]). */
    fun name(sp: Float, color: Int = colors.tx, weight: Int = Inter.REGULAR): WholeWords = WholeWords(context).apply {
        textSize = sp
        setTextColor(color)
        typeface = Inter.typeface(context, weight, sp)
        includeFontPadding = false
    }

    /** The big light heading of a screen or step. */
    fun heading(sp: Float) = text(sp, colors.tx, Inter.LIGHT).apply { letterSpacing = -0.02f }

    /** "STEP 1 OF 4": small, spaced capitals. */
    fun label(s: String = "") = text(11f, colors.fa, Inter.MEDIUM).apply { letterSpacing = 0.2f; isAllCaps = true; text = s }

    /** An address or host name, in the system's monospace face. */
    fun mono(sp: Float, color: Int = colors.mu) = TextView(context).apply {
        textSize = sp
        setTextColor(color)
        typeface = Typeface.MONOSPACE
        includeFontPadding = false
    }

    fun surface(radiusDp: Float, color: Int = colors.s1, stroke: Int = colors.bd) = GradientDrawable().apply {
        cornerRadius = radiusDp * dp
        setColor(color)
        if (stroke != Color.TRANSPARENT) setStroke(px(1f).coerceAtLeast(1), stroke)
    }

    /** The screen's one white button. */
    fun primary(label: String) = action(label, colors.primary)

    /** A filled action with dark ink, including the coloured accept and decline buttons. */
    internal fun action(label: String, fill: Int) = pill(label, fill, colors.bg, Color.TRANSPARENT)

    /** A dark pill with a hairline: every other button. */
    fun ghost(label: String) = pill(label, colors.s2, colors.tx, colors.bd)

    /** A card's own close button, named [name]: a thin cross at the end of its first line. */
    fun cross(color: Int, name: CharSequence?, close: () -> Unit) = text(22f, color, Inter.LIGHT).apply {
        text = "×"
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        minimumWidth = px(44f)
        minimumHeight = px(44f)
        contentDescription = name
        focusRing()
        setOnClickListener { close() }
    }

    /** A button that is only its words (Not now, Skip). */
    fun plain(label: String) = text(16f, colors.mu, Inter.MEDIUM).apply {
        text = label
        gravity = Gravity.CENTER
        setPadding(px(12f), px(14f), px(12f), px(14f))
        isClickable = true
        focusRing()
    }

    private fun pill(label: String, fill: Int, color: Int, stroke: Int) = text(BUTTON_SP, color, Inter.MEDIUM).apply {
        text = label
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(fill)
            if (stroke != Color.TRANSPARENT) setStroke(px(1f).coerceAtLeast(1), stroke)
        }
        setPadding(px(26f), px(15f), px(26f), px(15f))
        isClickable = true
        focusRing()
    }

    /** A dot in a status colour. */
    fun dot(color: Int) = View(context).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) } }

    /**
     * A sky-to-violet pill switch. [name]: what it turns on, as a screen reader says it; on or off it says itself.
     * [onChange] runs when it is tapped.
     */
    fun toggle(on: Boolean, name: CharSequence, onChange: (Boolean) -> Unit = {}) = Toggle(context, on, colors, onChange).apply { contentDescription = name }

    /** One choice in a row of chips: lit (sky to violet) when it is the one chosen. */
    fun chip(label: String) = Chip(context, label)

    class Toggle(context: Context, on: Boolean, private val colors: Colors = Colors.NIGHT, private val onChange: (Boolean) -> Unit) : View(context) {
        private val dp = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private var onShader: LinearGradient? = null
        private var onShaderW = -1f
        var checked = on
            set(v) {
                if (field == v) return
                field = v
                invalidate()
                // A screen reader on it hears the new state, also when it was changed from elsewhere.
                sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            }

        init {
            isClickable = true
            isFocusable = true
            setOnClickListener { checked = !checked; onChange(checked) }
        }

        override fun getAccessibilityClassName(): CharSequence = android.widget.Switch::class.java.name

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            @Suppress("DEPRECATION") info.isChecked = checked
        }

        override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
            super.onInitializeAccessibilityEvent(event)
            event.isChecked = checked
        }

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            invalidate()
        }

        /** What passes on the touches just beside this switch ([reach]), while it is on screen. */
        private var host: ViewGroup? = null
        private var beside: TouchDelegate? = null
        private val laidOut = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> aim() }

        /**
         * A finger near the switch means the switch: [host], which it is in, passes on the touches in the [TOUCH_DP] square around
         * it (as far as [host] goes) that nothing in there takes. It looks as before. A host has one such switch at a time, and
         * the switch lets go of it when it leaves the screen: a page's head outlives the switches it shows.
         */
        fun reach(host: ViewGroup) {
            letGo()
            this.host = host
            if (isAttachedToWindow) take()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            take()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            letGo()
        }

        private fun take() {
            val h = host ?: return
            h.removeOnLayoutChangeListener(laidOut)
            h.addOnLayoutChangeListener(laidOut)
        }

        private fun letGo() {
            val h = host ?: return
            h.removeOnLayoutChangeListener(laidOut)
            // Another switch may have taken its place already.
            if (h.touchDelegate === beside) h.touchDelegate = null
            beside = null
        }

        private fun aim() {
            val h = host ?: return
            // A layout under way still calls a listener that was removed during it.
            if (!isAttachedToWindow) return
            val r = Rect(0, 0, width, height)
            h.offsetDescendantRectToMyCoords(this, r)
            val least = (TOUCH_DP * dp).toInt()
            r.inset(-((least - r.width()).coerceAtLeast(0) / 2 + EXTRA_DP * dp).toInt(), -((least - r.height()).coerceAtLeast(0) / 2 + EXTRA_DP * dp).toInt())
            beside = TouchDelegate(r, this)
            h.touchDelegate = beside
        }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((Tokens.Toggle.W * dp).toInt(), (Tokens.Toggle.H * dp).toInt())

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            r.set(0f, 0f, w, h)
            if (checked) {
                if (onShader == null || onShaderW != w) {
                    onShader = LinearGradient(0f, 0f, w, 0f, colors.a, colors.b, Shader.TileMode.CLAMP)
                    onShaderW = w
                }
                paint.shader = onShader
                paint.style = Paint.Style.FILL
                c.drawRoundRect(r, h / 2, h / 2, paint)
                paint.shader = null
            } else {
                paint.style = Paint.Style.FILL; paint.color = colors.s2
                c.drawRoundRect(r, h / 2, h / 2, paint)
                paint.style = Paint.Style.STROKE; paint.color = colors.bd; paint.strokeWidth = dp
                r.inset(dp / 2, dp / 2)
                c.drawRoundRect(r, h / 2, h / 2, paint)
            }
            paint.style = Paint.Style.FILL
            paint.color = if (checked) colors.knob else colors.mu
            val knob = h / 2 - Tokens.Toggle.KNOB_INSET * dp
            c.drawCircle(if (checked) w - h / 2 else h / 2, h / 2, knob, paint)
            // With a keyboard or a remote: a ring inside its edge, so it shows on a lit and on an unlit one.
            if (isFocused) {
                paint.style = Paint.Style.STROKE; paint.color = colors.tx; paint.strokeWidth = RING_DP * dp
                r.set(0f, 0f, w, h)
                r.inset(RING_DP * dp / 2, RING_DP * dp / 2)
                c.drawRoundRect(r, r.height() / 2, r.height() / 2, paint)
            }
        }

        private companion object {
            /** What a finger needs, and a little more, so just beside it still counts. */
            const val TOUCH_DP = 48f
            const val EXTRA_DP = 2f
            const val RING_DP = 2f
        }
    }

    class Chip(context: Context, label: String) : TextView(context) {
        private val dp = resources.displayMetrics.density
        var chosen = false
            set(v) { field = v; restyle() }

        init {
            text = label
            textSize = 15.5f
            typeface = Inter.typeface(context, Inter.MEDIUM, 15.5f)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setSingleLine()
            setPadding((17 * dp).toInt(), (10 * dp).toInt(), (17 * dp).toInt(), (10 * dp).toInt())
            isClickable = true
            restyle()
        }

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            alpha = if (enabled) 1f else 0.4f
        }

        private fun restyle() {
            setTextColor(if (chosen) BG else MU)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, if (chosen) intArrayOf(SKY, VIOLET) else intArrayOf(S1, S1)).apply {
                cornerRadius = 999f
                if (!chosen) setStroke((dp).toInt().coerceAtLeast(1), BD)
            }
        }
    }

    /**
     * What the pieces are drawn in: the ground [bg] (the ink on a filled button), cards [s1], buttons [s2] and hairlines
     * [bd], the text's three inks, the filled button, and the two lights for "on" and "lit".
     */
    class Colors(
        val bg: Int, val s1: Int, val s2: Int, val bd: Int,
        val tx: Int, val mu: Int, val fa: Int,
        val primary: Int, val a: Int, val b: Int,
        /** The switch's knob while it's on. */
        val knob: Int = Color.WHITE,
    ) {
        companion object {
            /** The panel's own screens: always night. */
            val NIGHT = Colors(bg = BG, s1 = S1, s2 = S2, bd = BD, tx = TX, mu = MU, fa = FA, primary = PRIMARY, a = SKY, b = VIOLET)
        }
    }

    companion object {
        internal const val BUTTON_SP = 16f

        // The brand's screen ink and glass, from the one source the Manage page reads too ([Tokens], #243).
        val BG = Tokens.Screen.bg.argb
        /** Glass on night: cards ([Tokens.Screen.glass]), tiles and buttons (raised), hairlines (edge). */
        val S1 = Tokens.Screen.glass.argb
        val S2 = Tokens.Screen.raised.argb
        val BD = Tokens.Screen.edge.argb
        val TX = Tokens.Screen.fg.argb
        val MU = Tokens.Screen.muted.argb
        val FA = Tokens.Screen.faint.argb
        val PRIMARY = Tokens.Screen.fg.argb
        val SKY = Tokens.SKY.argb
        val INDIGO = Tokens.INDIGO.argb
        val VIOLET = Tokens.VIOLET.argb
        val GREEN = Tokens.GREEN.argb
        val AMBER = Tokens.AMBER.argb
        val ROSE = Tokens.ROSE.argb
    }
}
