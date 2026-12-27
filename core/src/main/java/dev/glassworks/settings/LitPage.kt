/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.ui.Glass
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.Uplight
import dev.glassworks.ui.UplightMath
import dev.glassworks.ui.UplightMath.Layer
import dev.glassworks.ui.UplightStore
import kotlin.math.roundToInt

/**
 * A settings page over its lamp (Uplight, #4449): [content], and behind it the one light, whose slit stands on a hairline at the
 * foot of [stage], a view inside [content]. The page scrolls as a whole, the light with it. The light's shape is the Manage
 * page's (`lamp.css`): as large as [Light] says at full height, uniformly smaller and fainter below it.
 */
internal class LitPage(context: Context, val content: View, lights: UplightStore? = null) : FrameLayout(context) {
    /** In dp: the slit's [width], the glow's [wide] and [high] at full height, and how far it reaches [under] the slit. */
    data class Light(val width: Float, val wide: Float, val high: Float, val under: Float)

    private val dp = resources.displayMetrics.density
    private val light = Uplight(context).apply { store = lights }
    private val line = View(context).apply { setBackgroundColor(Glass.BD) }

    /** A [stage] that says itself where its lamp stands, once it's measured. */
    interface Stand {
        /** How far the stage goes on under its lamp's foot, in px. */
        val below: Int
        /** The lamp's place, as a share of the stage's width from the left. */
        val centre: Float
        /** The lamp's own light, in place of [size]. */
        val light: Light?
    }

    /** Where the lamp stands: at this view's foot, [centre] of its width from the left, or where the view says ([Stand]). */
    var stage: View? = null
        set(v) { if (field !== v) { field = v; requestLayout() } }
    var centre = 0.5f
        set(v) { if (field != v) { field = v; requestLayout() } }

    var size = Light(width = 210f, wide = 1000f, high = 330f, under = 42f)
        set(v) { if (field != v) { field = v; requestLayout() } }

    var colors = LampLight.GLASSWORKS
        set(v) { if (field != v) { field = v; requestLayout() } }

    init {
        addView(light)
        addView(line)
        addView(content, LayoutParams(-1, -2))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** How high the lamp stands, 0 to 1. It moves there when it was on screen already. */
    var level = 1f
        set(v) {
            if (field == v) return
            field = v
            light.level(v, if (isShown && !held) MOVE_MS else 0)
        }

    /** Whether the lamp is on: out, only its slit shows. */
    var lit = true
        set(v) {
            if (field == v) return
            field = v
            light.turn(0, v, animate = isShown && !held)
        }

    /** Whether [level] and [lit] change at once now: a finger holds the light, or another page takes this one's place. */
    private var held = false

    /** What [change] does to the light shows at once, and so does what it was still on its way to. */
    fun atOnce(change: LitPage.() -> Unit) {
        held = true
        try { change() } finally { held = false }
        if (laid) { light.level(level); light.turn(0, lit, animate = false) }
    }

    /** The light has been laid out once: from then on it keeps being on or out itself. */
    private var laid = false

    /** The menu closed: the light's picture isn't kept. */
    fun release() = light.release()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The content says how high the page is; the light and its line are laid out inside it.
        measureChildWithMargins(content, widthMeasureSpec, 0, heightMeasureSpec, 0)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), maxOf(content.measuredHeight, suggestedMinimumHeight))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        content.layout(0, 0, content.measuredWidth, content.measuredHeight)
        val s = stage?.takeIf { it.height > 0 }
        light.visibility = if (s == null) View.GONE else View.VISIBLE
        line.visibility = light.visibility
        if (s == null) return
        val at = android.graphics.Rect(0, 0, s.width, s.height).also { offsetDescendantRectToMyCoords(s, it) }
        val stand = s as? Stand
        val size = stand?.light ?: size
        val x = at.left + at.width() * (stand?.centre ?: centre)
        val y = at.bottom - (stand?.below ?: 0) - FOOT_DP * dp
        val foot = (y + size.under * dp).roundToInt().coerceAtMost(height)
        light.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(foot, MeasureSpec.EXACTLY))
        light.layout(0, 0, width, foot)
        val hair = dp.roundToInt().coerceAtLeast(1)
        line.layout(0, y.roundToInt(), width, y.roundToInt() + hair)
        light.lamp(wash(size, colors, dp), x, y, size.width * dp)
        if (!laid) { laid = true; light.level(level); light.turn(0, lit, animate = false) }
    }

    companion object {
        /** The slit's middle above the stage's foot, as on Manage. */
        const val FOOT_DP = 16f
        private const val MOVE_MS = 500L

        /** The settings light: a pale core, the first color leaning left and the second right, over one another. */
        internal fun wash(size: Light, colors: LampLight, dp: Float): UplightMath.Wash {
            val w = size.wide * dp
            val box = (size.high + size.under) * dp
            return UplightMath.Wash(w, size.high * dp, size.under * dp, listOf(
                Layer(.04f * w, 0f, .50f * w, .98f * box, .38f, colors.b),
                Layer(-.03f * w, 0f, .40f * w, .62f * box, .72f, colors.a),
                Layer(0f, 0f, .18f * w, .24f * box, .66f, CORE),
            ), colors, UplightMath.Level(.36f, .3f))
        }

        private const val CORE = 0xfff5faff.toInt()
    }
}

/** The settings' own ink: section names a step lighter than elsewhere (4.5 to 1), and a dark knob on a lit switch, as on Manage. */
internal val SETTINGS_COLORS = Glass.Colors.NIGHT.let {
    Glass.Colors(it.bg, it.s1, it.s2, it.bd, it.tx, it.mu, 0xff7a7a84.toInt(), it.primary, it.a, it.b, knob = it.bg)
}

/** These colors, with what's on lit in [light]: the picked theme's, as the lamp is. */
internal fun Glass.Colors.lit(light: LampLight) = Glass.Colors(bg, s1, s2, bd, tx, mu, fa, primary, light.a, light.b, knob)

/** A bar's button: a finger's 64 dp to tap, [BAR_INSET_DP] less at its top and foot to see. */
internal const val BAR_INSET_DP = 9f

/** A button that is white while it's the page's main one, and glass while something else is (#4449: one white button a page). */
internal fun Glass.quiet(button: android.widget.TextView, quiet: Boolean, inset: Float = 0f) {
    val look = quiet to inset
    if (button.getTag(QUIET) == look) return
    button.setTag(QUIET, look)
    val ink = colors
    button.setTextColor(if (quiet) ink.tx else ink.bg)
    val pill = GradientDrawable().apply {
        cornerRadius = 999f
        setColor(if (quiet) ink.s2 else ink.primary)
        if (quiet) setStroke(px(1f).coerceAtLeast(1), ink.bd)
    }
    // An inset is a background's padding too: the button keeps its own.
    val pad = intArrayOf(button.paddingLeft, button.paddingTop, button.paddingRight, button.paddingBottom)
    button.background = if (inset > 0f) InsetDrawable(pill, 0, px(inset), 0, px(inset)) else pill
    button.setPadding(pad[0], pad[1], pad[2], pad[3])
}

/** Any id outside the app's resources: a view's own tag needs one. */
private const val QUIET = 0x7f_ff_00_01
