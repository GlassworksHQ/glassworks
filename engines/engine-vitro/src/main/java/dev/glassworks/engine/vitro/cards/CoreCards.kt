/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.format.DateFormat
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Space
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.LocalRelayout
import dev.glassworks.engine.vitro.ui.entityNotFoundWarning
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.showTimestampOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.HaWeatherSvg
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface

/** Inter's semibold weight (the variable font takes any weight; core's [Inter] names only up to medium). */
private const val INTER_SEMIBOLD = 600

/**
 * HA 2026's motion tokens (Material Web): the standard ease for state changes, the decelerate ease for things
 * entering and the accelerate ease for things leaving.
 */
internal object HaMotion {
    fun standard() = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    fun decelerate() = PathInterpolator(0f, 0f, 0.2f, 1f)
    fun accelerate() = PathInterpolator(0.4f, 0f, 1f, 1f)

    /** Straight per-channel ARGB blend from [from] (t = 0) to [to] (t = 1). */
    fun lerpColor(from: Int, to: Int, t: Float): Int {
        if (t <= 0f) return from
        if (t >= 1f) return to
        fun ch(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return ((a + (b - a) * t).roundToInt() and 0xFF) shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    /**
     * Runs [onFrame] with 0 → 1 over [durationMs] and returns the animator, or calls `onFrame(1f)` straight away
     * (and returns null) when [view] isn't on screen, so binds before attach never animate.
     */
    fun run(view: View, durationMs: Long, onFrame: (Float) -> Unit): ValueAnimator? {
        if (!view.isAttachedToWindow) {
            onFrame(1f)
            return null
        }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = standard()
            addUpdateListener { onFrame(it.animatedValue as Float) }
            start()
        }
    }
}

/**
 * HA's `mwc-ripple` / `ha-ripple`: a Material ripple clipped to [cornerRadiusPx] (999 for pills and circles), set
 * as the view's foreground so it draws over whatever background the view already has. Cards never scale on press.
 */
internal fun applyHaRipple(view: View, cornerRadiusPx: Float, isDark: Boolean) {
    view.foreground = HaRipple(cornerRadiusPx, isDark)
}

/**
 * A column of one-line CSS boxes, each [line]'s `line-height` in device px, laid out as GeckoView lays out block
 * lines: each at its fractional top snapped to the nearest px, and the column as tall as their sum rounded, where each
 * TextView alone rounds its own box up (22.4 + 14.4 px at 1.5x: 55 px, not 34 + 22). A line that isn't one box of its
 * line height (wrapped, or resized by card-mod) lays the column out as a [LinearLayout] does.
 */
internal class CssLinesColumn(context: Context) : LinearLayout(context) {
    private val lineHeights = HashMap<View, Float>()

    /** The gravity last set: [LinearLayout.getGravity] is API 24, and the legacy build runs on API 23. */
    private var cssGravity = Gravity.START or Gravity.TOP

    override fun setGravity(gravity: Int) {
        super.setGravity(gravity)
        cssGravity = gravity
    }

    /** [v]'s CSS line box, [px] device px tall. */
    fun line(v: View, px: Float) {
        lineHeights[v] = px
    }

    /** The visible children and their line heights, or null when one isn't a single line box of it. */
    private fun lines(): List<Pair<View, Float>>? {
        if (orientation != VERTICAL) return null
        val out = ArrayList<Pair<View, Float>>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lh = lineHeights[c] ?: return null
            val lp = c.layoutParams as MarginLayoutParams
            if (lp.topMargin != 0 || lp.bottomMargin != 0 || kotlin.math.abs(c.measuredHeight - lh) >= 1f) return null
            out += c to lh
        }
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val ls = lines() ?: return
        setMeasuredDimension(measuredWidth, paddingTop + paddingBottom + Math.round(ls.sumOf { it.second.toDouble() }).toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val ls = lines() ?: return super.onLayout(changed, l, t, r, b)
        val inner = r - l - paddingLeft - paddingRight
        val centered = cssGravity and Gravity.HORIZONTAL_GRAVITY_MASK == Gravity.CENTER_HORIZONTAL
        var top = 0f
        for ((c, lh) in ls) {
            val y = paddingTop + Math.round(top)
            val x = paddingLeft + if (centered) ((inner - c.measuredWidth) / 2).coerceAtLeast(0) else 0
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            top += lh
        }
    }
}

/**
 * `ha-control-select-menu`'s trigger (the select feature, Mushroom's select card, and More Info's
 * [HaControlSelectMenu] and select row): a row whose fill is `.select-anchor:before`,
 * `--control-select-menu-background-color` (the disabled color) at 20%. That's a positioned pseudo-element, and the
 * value isn't positioned, so HA paints the fill over it, not under: the value reads dimmer than its
 * `--primary-text-color` (225 to 194 on HA's dark theme). The icon and the arrow are `ha-svg-icon`s (an `ha-icon`
 * holds one), whose `:host` is `position: relative` (`src/components/ha-svg-icon.ts`): positioned too and later in tree
 * order, they paint over the fill at full color (device parity run: HA's arrow at 225, Vitro's at 194 under the fill).
 * [fill] draws the same way here: over the children, then the icons ([MdiIconView]) over it; the ripple (the
 * foreground) still draws over all of them.
 */
internal open class HaSelectMenuBox(context: Context, private val fill: Drawable) : LinearLayout(context) {
    /** True while [dispatchDraw] draws the children under the fill, which leaves the icons for after it. */
    private var underFill = false

    override fun dispatchDraw(canvas: Canvas) {
        underFill = true
        try {
            super.dispatchDraw(canvas)
        } finally {
            underFill = false
        }
        fill.setBounds(0, 0, width, height)
        fill.draw(canvas)
        val time = drawingTime
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is MdiIconView && (child.visibility == VISIBLE || child.animation != null)) drawChild(canvas, child, time)
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean =
        if (underFill && child is MdiIconView) false else super.drawChild(canvas, child, drawingTime)

    companion object {
        /** The value's `letter-spacing`: `.select-anchor`'s 0.25px, which `.value` inherits, on its 14 px. */
        const val VALUE_LETTER_SPACING_EM = 0.25f / 14f
    }
}

/**
 * [applyHaRipple]'s foreground: the same [RippleDrawable], made the first time the view is touched, focused or hovered
 * (its hotspot set, or a state the ripple shows), so a dashboard's hundreds of tiles and rows don't each build one
 * they may never show. At rest neither draws anything; once made, it's the ripple itself that draws and animates.
 */
internal class HaRipple(internal val cornerRadiusPx: Float, private val isDark: Boolean) : android.graphics.drawable.DrawableWrapper(null) {
    /** The ripple, made now if it isn't yet ([DrawableWrapper.setDrawable] hands it this drawable's bounds and state). */
    internal fun ripple(): android.graphics.drawable.Drawable = drawable ?: RippleDrawable(
        ColorStateList.valueOf(if (isDark) 0x22FFFFFF else 0x1A000000),
        null,
        GradientDrawable().apply {
            cornerRadius = cornerRadiusPx
            setColor(Color.WHITE)
        },
    ).also { drawable = it }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        if (drawable == null) {
            if (state.none { it == android.R.attr.state_pressed || it == android.R.attr.state_focused || it == android.R.attr.state_hovered }) return false
            ripple()
            return true
        }
        return super.onStateChange(state)
    }

    // A touch sets the hotspot before the pressed state: the ripple starts from where the finger is.
    override fun setHotspot(x: Float, y: Float) {
        ripple().setHotspot(x, y)
    }

    override fun setHotspotBounds(left: Int, top: Int, right: Int, bottom: Int) {
        ripple().setHotspotBounds(left, top, right, bottom)
    }

    override fun getOpacity(): Int = drawable?.opacity ?: android.graphics.PixelFormat.TRANSPARENT
}

/** HA's `hold_action` for a card: the configured one, else `more-info` when there's an entity to show. */
private fun holdActionFor(raw: JSONObject, entityId: String?): ActionConfig =
    ActionConfig.parse(raw.optJSONObject("hold_action"), if (entityId != null) "more-info" else "none")

/**
 * Sets [text] only when it differs from what [this] shows: [TextView.setText] lays the text out again, and asks for a
 * layout up to the root, even when the words are the same.
 */
internal fun TextView.setTextIfChanged(text: CharSequence) {
    if (!TextUtils.equals(this.text, text)) this.text = text
}

private fun textView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int = Inter.REGULAR): TextView =
    TextView(ctx.context).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }

/**
 * A box that centres its children as a browser snaps a centred box: at half a px, down and right (`(63 - 24) / 2` is
 * 19.5, which GeckoView draws at 20), where Android's gravity floors it to 19.
 */
internal class CssCenterBox(context: android.content.Context) : FrameLayout(context) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left - paddingLeft - paddingRight
        val h = bottom - top - paddingTop - paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val x = paddingLeft + Math.floorDiv(w - c.measuredWidth + 1, 2)
            val y = paddingTop + Math.floorDiv(h - c.measuredHeight + 1, 2)
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }
}

/** [textView] as a [CutNameText]: a one-line text GeckoView cuts at its box when no letter fits before its ellipsis. */
private fun cutTextView(ctx: VitroCardContext, sp: Float, color: Int, weight: Int): TextView =
    CutNameText(ctx.context).apply {
        val scaled = ctx.scaledSp(sp)
        textSize = scaled
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, scaled)
        includeFontPadding = false
    }

/** True when [s] holds Jinja2 that has to go through HA's `render_template`. */
internal fun isTemplate(s: String?): Boolean = s != null && ("{{" in s || "{%" in s)

private val ENTITY_VARIABLE = Regex("""\bentity\b""")

/**
 * Mushroom templates see the card's `entity` as a variable. HA's `render_template` has no card context, so a
 * `{% set entity = … %}` prefix supplies it when the template uses it.
 */
internal fun withEntityVariable(template: String, entityId: String?): String =
    if (entityId != null && ENTITY_VARIABLE.containsMatchIn(template)) "{% set entity = '$entityId' %}$template" else template

private val USER_VARIABLE = Regex("""\buser\b""")
private val AREA_VARIABLE = Regex("""\barea\b""")
private val CONFIG_VARIABLE = Regex("""\bconfig\b""")

/** [s] as a double-quoted Jinja (Python) string literal. */
private fun jinjaString(s: String): String = buildString {
    append('"')
    for (c in s) when (c) {
        '\\' -> append("\\\\")
        '"' -> append("\\\"")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else -> append(c)
    }
    append('"')
}

/**
 * Mushroom 5.3.0's template card renders each template with the variables `config` (its config, migrated), `user`
 * (the signed-in user's name), `entity` and `area` (`template-card.ts` _tryConnectKey). HA's `render_template` gets
 * them as `{% set %}` lines before the template, only for the names it uses, so a template that uses none is sent as
 * it is. An `area` the card doesn't set isn't defined (Mushroom's strict render fails on it and shows the template's
 * own text; a plain render leaves it empty).
 */
internal fun withTemplateCardVariables(template: String, entityId: String?, area: String?, userName: String?, config: JSONObject?): String {
    val head = StringBuilder()
    if (userName != null && USER_VARIABLE.containsMatchIn(template)) head.append("{% set user = ").append(jinjaString(userName)).append(" %}")
    if (area != null && AREA_VARIABLE.containsMatchIn(template)) head.append("{% set area = ").append(jinjaString(area)).append(" %}")
    if (config != null && CONFIG_VARIABLE.containsMatchIn(template)) {
        head.append("{% set config = ").append(jinjaString(config.toString())).append(" | from_json %}")
    }
    return head.toString() + withEntityVariable(template, entityId)
}

/**
 * The template card's `this._config` as its templates see it: `migrateTemplateCardConfig` (`icon_color` becomes
 * `color` unless that's set, `layout` becomes `vertical` unless that's set, `fill_container` goes), then setConfig's
 * defaults for a card with an entity (`tap_action` more-info, `icon_tap_action` toggle or none).
 */
internal fun templateCardConfigVariable(raw: JSONObject): JSONObject {
    val c = JSONObject(raw.toString())
    if (c.optString("icon_color").isNotEmpty()) {
        val old = c.opt("icon_color")
        c.remove("icon_color")
        if (!c.has("color") || c.isNull("color")) c.put("color", old)
    }
    if (c.optString("layout").isNotEmpty()) {
        val old = c.optString("layout")
        c.remove("layout")
        if (!c.has("vertical") || c.isNull("vertical")) c.put("vertical", old == "vertical")
    }
    c.remove("fill_container")
    val entity = if (c.isNull("entity")) "" else c.optString("entity")
    if (entity.isNotEmpty()) {
        if (c.opt("tap_action").let { it == null || it == JSONObject.NULL || it == false || it == "" }) c.put("tap_action", JSONObject().put("action", "more-info"))
        if (c.opt("icon_tap_action").let { it == null || it == JSONObject.NULL || it == false || it == "" }) {
            c.put("icon_tap_action", JSONObject().put("action", TileCardView.mushroomIconDefault(entity)))
        }
    }
    return c
}

/** Standard Mushroom `--mush-icon-border-radius` in px when set to a non-circular length (e.g. `12px`); null = oval. */
internal fun mushIconRadiusPx(ctx: VitroCardContext): Float? {
    val raw = ctx.theme.vars["mush-icon-border-radius"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    if (raw.endsWith("%")) return null
    val dp = ThemeResolver.parseDimensionDp(raw, -1f)
    return if (dp >= 0f) dp * ctx.dp else null
}

/**
 * Mushroom's `--rgb-disabled` (an off entity's icon, its disc at 20%, a slider's track): `--mush-rgb-disabled` as the
 * card inherits it (its own or an enclosing card's card_mod, else the theme), else Mushroom's own default, 111, 111,
 * 111 dark and 189, 189, 189 light. HA's `--state-inactive-color` (#9e9e9e) isn't Mushroom's. Call it while the card
 * is built: the card scope ([VitroCardContext.cardVars]) is the build's only.
 */
internal fun mushroomDisabledColor(ctx: VitroCardContext): Int {
    for (v in listOf(ctx.cardVars["mush-rgb-disabled"], ctx.theme.vars["mush-rgb-disabled"])) {
        // Three whole numbers or nothing: one bad channel drops the whole value, as an invalid custom property does.
        val parts = v?.split(',')?.map { it.trim().toIntOrNull() }
        if (parts != null && parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
    }
    return if (ctx.theme.dark) Color.rgb(111, 111, 111) else Color.rgb(189, 189, 189)
}

/**
 * Mushroom's `--rgb-warning` (`var(--mush-rgb-warning, var(--rgb-orange))`, `--rgb-orange` being `--mush-rgb-orange` or
 * 255, 152, 0): the disc of the unavailable badge ([MUSHROOM_UNAVAILABLE_BADGE]). Read while the card is built.
 */
internal fun mushroomWarningColor(ctx: VitroCardContext): Int =
    mushroomRgb(ctx, listOf("mush-rgb-warning", "mush-rgb-orange"), Color.rgb(255, 152, 0))

/** Mushroom's `--rgb-danger` (`--mush-rgb-danger`, else `--rgb-red`: `--mush-rgb-red` or 244, 67, 54). */
internal fun mushroomDangerColor(ctx: VitroCardContext): Int =
    mushroomRgb(ctx, listOf("mush-rgb-danger", "mush-rgb-red"), Color.rgb(244, 67, 54))

/** The first of Mushroom's `--mush-rgb-*` [names] the card scope or the theme sets to three whole numbers, else [default]. */
private fun mushroomRgb(ctx: VitroCardContext, names: List<String>, default: Int): Int {
    for (name in names) {
        for (raw in listOf(ctx.cardVars[name], ctx.theme.vars[name])) {
            // `var(--x)` chains resolve as the theme's do.
            val v = raw?.let { if ("var(" in it) ThemeResolver.resolveValue(it, ctx.theme.vars, 0) else it }
            val parts = v?.split(',')?.map { it.trim().toIntOrNull() }
            if (parts != null && parts.size == 3 && parts.all { it != null && it in 0..255 }) return Color.rgb(parts[0]!!, parts[1]!!, parts[2]!!)
        }
    }
    return default
}

/** Mushroom's `renderBadge` (`utils/base-card.ts`): an unavailable entity gets `mdi:help` on `--rgb-warning`. */
internal const val MUSHROOM_UNAVAILABLE_BADGE = "mdi:help"

/** Mushroom's color names (`--rgb-<name>`), plus `primary` / `accent` from the theme and any CSS color. */
internal object MushroomColors {
    private val NAMED = mapOf(
        "red" to 0xFFF44336, "pink" to 0xFFE91E63, "purple" to 0xFF926BC7, "deep-purple" to 0xFF6E41AB,
        "indigo" to 0xFF3F51B5, "blue" to 0xFF2196F3, "light-blue" to 0xFF03A9F4, "cyan" to 0xFF00BCD4,
        "teal" to 0xFF009688, "green" to 0xFF4CAF50, "light-green" to 0xFF8BC34A, "lime" to 0xFFCDDC39,
        "yellow" to 0xFFFFEB3B, "amber" to 0xFFFFC107, "orange" to 0xFFFF9800, "deep-orange" to 0xFFFF6F22,
        "brown" to 0xFF795548, "grey" to 0xFF9E9E9E, "gray" to 0xFF9E9E9E, "blue-grey" to 0xFF607D8B,
        "black" to 0xFF000000, "white" to 0xFFFFFFFF, "disabled" to 0xFFBDBDBD,
    ).mapValues { it.value.toInt() }

    /** The color [raw] names, or null for blank / unknown values (the caller's default applies). */
    fun parse(raw: String?, theme: dev.glassworks.engine.vitro.theme.ResolvedTheme): Int? {
        val s = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "none" } ?: return null
        return when (s) {
            "primary" -> theme.primaryColor
            "accent" -> theme.accentColor
            else -> NAMED[s] ?: MarkdownInline.parseCssColor(s)
        }
    }
}

/**
 * Native HA `tile` card + Tier 2 HACS fast-path for `custom:mushroom-entity-card`,
 * `custom:mushroom-light-card`, `custom:mushroom-fan-card`, `custom:mushroom-cover-card`,
 * `custom:mushroom-person-card`, and `custom:mushroom-template-card`.
 */
class TileCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), CssMinContent {
    // HA's tile and Mushroom's cards lay their content out from the card's outer edge.
    override val contentInsideBorder: Boolean get() = false
    /** Live state binders for the inline features added by [addExtraFeatures]. */
    private val featureBinders = ArrayList<(EntityState?) -> Unit>()
    /** Mushroom's off color, from the card scope in force while the card is built. */
    private val mushroomDisabled = mushroomDisabledColor(ctx)
    /** Mushroom's warning color, for its unavailable badge (read while built: the card scope is the build's). */
    private val mushroomWarning = if (config.type.startsWith("custom:mushroom-")) mushroomWarningColor(ctx) else 0
    /** Mushroom's danger color, for its entity-not-found badge. */
    private val mushroomDanger = if (config.type.startsWith("custom:mushroom-")) mushroomDangerColor(ctx) else 0
    private val iconBadge = MdiIconView(ctx.context)
    private val iconWrap = LinearLayout(ctx.context)

    /**
     * [v] is the tile's icon (HA's `ha-tile-icon`), whose action HA keeps while the entity is unavailable: it isn't one
     * of the card's controls (`ha-control-*`), which HA disables then. Tests (the parity harness's disabled-control taps).
     */
    internal fun isIconView(v: View): Boolean = v === iconWrap
    // ha-tile-info's spans (`text-overflow: ellipsis; overflow: hidden; white-space: nowrap`, ha-tile-info.ts:130-138, the
    // same in a vertical tile; Mushroom's state-info the same, src/shared/state-info.ts:43-61): cut where GeckoView cuts
    // them, and at their box, not ellipsized, where not even the first letter fits before the ellipsis ([CutNameText]).
    private val verticalInfo = config.raw.optBoolean("vertical", false) || config.raw.optString("layout") == "vertical"
    private val titleView = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM)
    private val stateView = cutTextView(ctx, 12f, ctx.theme.primaryTextColor, Inter.REGULAR)

    /** The 20% oval behind the badge icon, kept so its tint can cross-fade instead of being replaced. */
    private val badgeOval = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private var badgeColor: Int? = null
    private var badgeAnimator: ValueAnimator? = null

    /** The last real `brightness` (1..255) this tile saw, so an optimistic `on` restores it instead of 100%. */
    private var lastBrightness: Int? = null

    /** The Mushroom template card's views, when this tile renders `custom:mushroom-template-card`. */
    internal var mushroom: MushroomTemplateViews? = null
        private set

    /** HA's `ha-tile-badge`: a 16 px disc with a 12 px white icon, over the icon's top-right ([renderTileBadge]). */
    // Made the first time a state shows them ([badge]), as most tiles never do.
    private val tileBadgeFill = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFF9800.toInt()) }
    private var tileBadgeIcon: MdiIconView? = null
    private var unavailableBadge: FrameLayout? = null

    /** `show_entity_picture`: the entity's picture in the icon's place (a 36 px rounded square), once it has loaded. */
    private var pictureView: ImageView? = null
    private var pictureUrl: String? = null

    /** The box the icon, the picture and the badge share; null for a Mushroom template card, which has neither. */
    private var iconFrame: FrameLayout? = null

    /** The badge, made (hidden, over the icon's top-right) the first time it shows. */
    private fun badge(): FrameLayout = unavailableBadge ?: FrameLayout(ctx.context).apply {
        visibility = GONE
        background = tileBadgeFill
        val icon = MdiIconView(ctx.context).apply { setIcon("mdi:exclamation-thick", Color.WHITE) }
        tileBadgeIcon = icon
        addView(icon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
        // Last in the box, over the icon and the picture.
        iconFrame?.addView(this, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
            topMargin = -ctx.px(3f); rightMargin = -ctx.px(3f)
        })
        unavailableBadge = this
    }

    /** The picture, made (hidden, over the icon and under the badge) the first time one loads. */
    private fun picture(): ImageView = pictureView ?: ImageView(ctx.context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        visibility = GONE
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Right after the icon's box: under a badge made before it.
        iconFrame?.addView(this, 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        pictureView = this
    }

    /** The zones this tile follows for its badge ([followZones]); declared before the first draw, in the constructor. */
    private val followedZones = HashSet<String>()

    /**
     * The tile's state line when it changes on its own (a relative time, a timer counting down), for [TimestampText] to
     * draw again each second while on screen; null when it doesn't (or the state is hidden).
     */
    private val tileStateTicking: (EntityState, Long) -> String? = { s, now ->
        if (config.raw.optBoolean("hide_state", false)) null
        else HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), now, ctx.haConfig()).takeIf { it.tickMs != null }?.text
    }

    /** HA draws the tile icon's tinted shape only when the icon has an action. */
    private var iconInteractive = true

    /** The icon's action is HA's toggle (its default for the domains that have one). */
    private var iconToggles = false

    /** HA's `hui-warning` while the tile's entity doesn't exist ([showEntityNotFound]), else null. */
    internal val missingWarning: View? get() = entityNotFoundView

    /** The tile's primary sits in HA's 32 px fixed-info-height box ([buildTile]). */
    private var fixedInfoTitle = false

    /** HA's tile's `ha-tile-container` (its info row and features), placed against the card's edge in [measureCard]. */
    private var tileContainer: View? = null

    /** A Mushroom card's content column, where mushroom-card's host is ([exactInfoBoxes]); null for a tile. */
    private var mushroomColumn: View? = null

    /** The features slot beside the info (`features_position: inline`), sized to HA's half-card width. */
    private var inlineFeatures: View? = null

    private var minContentPx = -1

    /**
     * The tile's CSS min-content width, what a layout-card grid's `1fr` column never goes below ([CssMinContent]). The
     * lines of ha-tile-info are `white-space: nowrap` (the ellipsis cuts them, they never wrap), so the narrowest the
     * tile lays out without overflowing is its natural width: the icon and the longer of its two lines, with the
     * padding. A horizontal tile's info column takes its width from a weight, which an unspecified measure gives 0, so
     * the lines' own widths are added to what is left. A card that isn't a tile (Mushroom's, whose lines wrap by their
     * own rules) tells nothing (0). Measured once per layout pass.
     */
    override fun minContentWidthPx(): Int {
        if (!isTile || mushroom != null || missingWarning != null) return 0
        if (minContentPx < 0) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            measure(unspecified, unspecified)
            var w = measuredWidth
            val info = titleView.parent as? View
            if (info != null) {
                val lines = listOf(titleView, stateView).filter { it.visibility != GONE }.maxOfOrNull {
                    it.measure(unspecified, unspecified)
                    it.measuredWidth
                } ?: 0
                w += (lines - info.measuredWidth).coerceAtLeast(0)
            }
            minContentPx = w
        }
        return minContentPx
    }

    override fun requestLayout() {
        minContentPx = -1
        super.requestLayout()
    }

    /**
     * A Mushroom template card's content centered as the web centers it: its margin box (the box less `.container`'s
     * -1 px margins, [measureCard]) in the card's padding box. [FrameLayout] centers the box and then shifts it by the
     * top margin less the bottom margin, which at 1.5x (0 and -1) is a whole px down where the web's margin box sits
     * exactly. A vertical card in a grid row, whose padding card-mod sets, drew its icon and info a px low (device
     * parity run: `mushroom-template-vertical-grid`, w498 ink 15.4 %), and its centered neighbor didn't.
     */
    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        spillIcon()
        val row = mushroom?.row ?: return
        val lp = row.layoutParams as? FrameLayout.LayoutParams ?: return
        if (row.visibility == GONE || lp.gravity and Gravity.VERTICAL_GRAVITY_MASK != Gravity.CENTER_VERTICAL) return
        val free = (bottom - top) - paddingTop - paddingBottom - row.measuredHeight - lp.topMargin - lp.bottomMargin
        val want = paddingTop + kotlin.math.floor(free / 2f + 0.5f).toInt() + lp.topMargin
        if (want != row.top) row.offsetTopAndBottom(want - row.top)
    }

    /** Whether the icon (with its badge) runs past the card's edges, and the card lets it show there ([spillIcon]). */
    internal var iconSpills = false
        private set

    /**
     * HA's tile clips nothing at its card's edges: `ha-card` has no `overflow: hidden`, and ha-tile-container's only
     * clip is its `.background` (the ripple's). The 36 px icon doesn't shrink (`flex: none`), so in a cell narrower than
     * the padding and the icon (a grid card's 44 px column at 150 px) the icon's disc and its `ha-tile-badge` (16 px,
     * `top: -3px; right: -3px` round the icon) show past the card's right edge, over the gap to the next card. Vitro's
     * card clipped them at its edge: the badge's right third went (device parity run, `w150/t-grid-available-to-unavailable`,
     * SSIM 0.40). While the icon reaches past an edge the card lets its content spill ([CardSurface.contentSpills]);
     * a tile whose icon fits keeps its clip, as every tile wider than about 50 px does.
     */
    private fun spillIcon() {
        if (!isTile || mushroom != null) return
        val frame = iconFrame ?: return
        val spills = reachesPastEdge(frame) || unavailableBadge?.let { reachesPastEdge(it) } == true
        if (spills == iconSpills) return
        iconSpills = spills
        if (spills) clipToPaddingBeforeIconSpill = clipToPadding
        contentSpills = spills
        if (!spills) {
            clipChildren = true
            // As unspillContent puts it back: the setter above took the padding box's clip off with the spill.
            clipToPadding = clipToPaddingBeforeIconSpill
        }
        // The tile's column (its features' and the info row's) clips nothing then either: the row is its child.
        (tileContainer as? ViewGroup)?.clipChildren = !spills
        // The view's layer budget: a card that spills has no hardware layer, one that doesn't any more may have one.
        layerHostSpillChanged()
    }

    /** What [spillIcon] measures each layout, kept: the card's layout runs for every card on every pass. */
    private val spillRect = Rect()
    private var clipToPaddingBeforeIconSpill = true

    /** Whether the visible [v] (the icon, its badge) reaches past the card's edges. */
    private fun reachesPastEdge(v: View): Boolean {
        if (v.visibility != VISIBLE || v.width == 0 || !isDescendant(v)) return false
        val r = spillRect
        r.set(0, 0, v.width, v.height)
        offsetDescendantRectToMyCoords(v, r)
        return r.left < 0 || r.top < 0 || r.right > width || r.bottom > height
    }

    private fun isDescendant(v: View): Boolean {
        var p = v.parent
        while (p is View) {
            if (p === this) return true
            p = p.parent
        }
        return false
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        mushroom?.row?.let { row ->
            // Mushroom 5's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` (template-card.ts): the
            // variable, not the border GeckoView draws (floored to whole device px, 1.5 -> 1 at density 1.5). The
            // content runs half a px past each edge of the card (with `border: none`, 1.5 px), and GeckoView snaps its
            // edges to the nearest px, half up, as ha-tile-container's below: a card whose height is its content's is
            // that much shorter than its content (device parity run: 83 px for a 56 px row, 81 px with `border:
            // none` in the S1's alarm row, where whole px gave 84 and 82).
            val over = drawnBorderPx - ctx.theme.cardBorderWidthDp * ctx.dp
            val near = kotlin.math.floor(over + 0.5f).toInt()
            val far = -kotlin.math.floor(-over + 0.5f).toInt()
            val lp = row.layoutParams as MarginLayoutParams
            if (lp.topMargin != near || lp.leftMargin != near || lp.bottomMargin != far || lp.rightMargin != far) {
                lp.setMargins(near, near, far, far)
            }
        }
        tileContainer?.let { container ->
            // ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the
            // variable, while GeckoView draws the border floored to whole device px (1.5 -> 1 at density 1.5). The
            // container then runs half a px past each edge of the card, and GeckoView snaps its boxes' edges to the
            // nearest px (half up): from 0 to one px past the far edge. A tile with features is a px taller inside
            // than the card, so its info and features sit a px lower than they would from the card's edge, and the
            // info and the features are a px wider (device parity run: tile-cover, tile-number at every width).
            val over = drawnBorderPx - ctx.theme.cardBorderWidthDp * ctx.dp
            val near = kotlin.math.floor(over + 0.5f).toInt()
            val far = -kotlin.math.floor(-over + 0.5f).toInt()
            val lp = container.layoutParams as MarginLayoutParams
            if (lp.topMargin != near || lp.leftMargin != near || lp.bottomMargin != far || lp.rightMargin != far) {
                lp.setMargins(near, near, far, far)
            }
        }
        inlineFeatures?.let { slot ->
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                // hui-card-features beside the content: calc(50% - var(--column-gap) / 2 - 12px), 12 px end padding.
                val w = (MeasureSpec.getSize(widthMeasureSpec) / 2 - ctx.px(16f)).coerceAtLeast(0)
                if (slot.layoutParams.width != w) slot.layoutParams.width = w
            }
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
        // A box that changed asks for a layout of the lines: they measure again with it.
        if (exactInfoBoxes(widthMeasureSpec)) super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * A Mushroom card's info lines cut at the box GeckoView gives them, to a fraction of a px ([GeckoCutText.exactBox]),
     * as GlanceGrid gives its lines theirs. The box is what's left of the card's container (mushroom-card's host, or the
     * template card's `.container`: `margin: calc(-1 * var(--ha-card-border-width, 1px))`, Mushroom 5.3.0
     * src/shared/card.ts:36 and src/cards/template-card/template-card.ts:649) once the padding, icon and gap are
     * taken: the card's exact width, less its padding and the border GeckoView draws, plus the variable on each side. A grid card's
     * cell is a fraction of a px ([GridCardLayout.exactWidth]: 106.5 px where Vitro's cell is 106 or 107), and the
     * template card's container keeps the card's whole px, so the box is the layout's plus what they leave out:
     * "Living …" in a 77.5 px box where Vitro's is 77, "Bedroo…" in 83.5 where it's 82 (device parity run,
     * `w150/mushroom-template-empty-parts` and `-vertical-grid`). Lines that span the info's whole box only: the
     * horizontal layout's, and the template card's (a vertical tile's lines are as wide as their text). True when a
     * box changed.
     */
    private fun exactInfoBoxes(widthMeasureSpec: Int): Boolean {
        if (!config.type.startsWith("custom:mushroom-") || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) return false
        val m = mushroom
        // The template card's `.container`, else the column a Mushroom card's content fills (its host's place).
        val container = m?.row ?: mushroomColumn ?: return false
        val texts = if (m != null) listOf(m.primary, m.secondary) else if (verticalInfo) return false else listOf(titleView, stateView)
        if (container.measuredWidth <= 0) return false
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val card = GridCardLayout.exactWidth(this)?.takeIf { kotlin.math.abs(it - w) < 1f } ?: w.toFloat()
        // Inside the card's padding (a card-mod `padding` on ha-card: the container sits in it, `padding: 8px 14px`
        // on `mushroom-template-picture`).
        val delta = card - paddingLeft - paddingRight - 2 * drawnBorderPx + 2 * ctx.theme.cardBorderWidthDp * ctx.dp - container.measuredWidth
        var changed = false
        for (t in texts) {
            if (t !is GeckoCutText) continue
            val box = if (kotlin.math.abs(delta) < 0.001f) null else t.measuredWidth - t.compoundPaddingLeft - t.compoundPaddingRight + delta
            if (t.exactBox != box) {
                t.exactBox = box
                changed = true
            }
        }
        return changed
    }

    // Declared before `init`: the first render runs while the card is built and sets them.
    /** The state this tile last drew, for [timerJustFinished]. */
    private var lastTileState: EntityState? = null

    /** The icon pulses ([updatePulse]), started while on screen. */
    private var pulsing = false
    private var pulseAnimator: ValueAnimator? = null
    private var timerBlink: ValueAnimator? = null

    /** How many timer blinks this tile started, for tests. */
    internal var blinksStarted = 0
        private set

    /** The pulse is animating now (drawn and pulsing), for tests. */
    internal val isPulseRunning: Boolean get() = pulseAnimator != null

    /**
     * The card's and its icon's actions as built ([buildTile]), turned off while a Mushroom card's entity is missing.
     * Declared before `init`, whose first render sets them.
     */
    private var mushroomActionsOn = true
    private var builtActions: (() -> Unit)? = null

    init {
        if (config.type == MUSHROOM_TEMPLATE) buildMushroomTemplate() else buildTile()
    }

    // Mushroom 5 lays its own padding inside the card: card-mod padding on ha-card adds to it.
    override fun clearDefaultInnerPadding() {
        if (mushroom == null) super.clearDefaultInnerPadding()
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val sp = mod.fontSizeSp ?: return
        val scaled = ctx.scaledSp(sp)
        val sub = ctx.scaledSp((sp * 0.75f).coerceAtLeast(12f))
        // Mushroom 5's tile info sets its own font sizes; a font-size on ha-card doesn't reach it.
        if (mushroom == null) {
            titleView.textSize = scaled
            titleView.cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
            stateView.textSize = sub
            stateView.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, sub)
            // The line boxes grow with the text (line-height 1.6 and 1.2).
            titleView.layoutParams?.let {
                // A fixed info height keeps its 32 px primary box (`min-height`) unless the line outgrows it.
                val line = (scaled * 1.6f * ctx.dp).roundToInt()
                it.height = if (fixedInfoTitle) maxOf(line, ctx.px(32f)) else line
                titleView.layoutParams = it
            }
            stateView.layoutParams?.let { it.height = (sub * 1.2f * ctx.dp).roundToInt(); stateView.layoutParams = it }
        }
    }

    private fun buildTile() {
        val pad = ctx.px(10f)
        val vertical = verticalInfo
        // HA's own vertical tile (ha-tile-container `.vertical`), not a Mushroom card drawn with the tile's parts.
        val tileVertical = vertical && isTile
        // hui-tile-card's `fixedInfoHeight` (`layout === "grid" && grid_options.rows !== "auto"`, HA 2026.8+): a vertical
        // tile in a sections grid reserves its info block (`.vertical.fixed-info-height`): a 2 px gap, a 48 px info
        // block (`--ha-space-12`) and a 32 px primary line box (`--ha-space-8`), so sibling tiles line up.
        val fixedInfo = tileVertical && ctx.cardLayout == "grid" && haAtLeast(2026, 8) &&
            config.raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val row = LinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // hui-tile-card's `.content`: `min-height: 56px; padding: 0 10px`, children centred, so the 36.8 px info
            // column fits in 56 px (a 10 px top and bottom padding would make the tile 56.8). `.vertical`:
            // `padding: 10px var(--ha-space-2)`.
            when {
                tileVertical -> setPadding(ctx.px(8f), pad, ctx.px(8f), pad)
                vertical -> setPadding(pad, pad, pad, pad)
                else -> setPadding(pad, 0, pad, 0)
            }
            minimumHeight = ctx.px(56f)
        }

        val badgeSize = ctx.px(36f)
        val iconPad = ctx.px(8f)
        iconWrap.apply {
            gravity = Gravity.CENTER
            setPadding(iconPad, iconPad, iconPad, iconPad)
            addView(iconBadge, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        // ha-tile-badge: a 16 px orange disc with a 12 px exclamation over the shape's top-right while unavailable.
        // The picture and the badge join it when first shown ([picture], [badge]).
        val iconFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(iconWrap, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        this.iconFrame = iconFrame
        row.clipChildren = false
        row.clipToPadding = false
        row.addView(iconFrame, LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
            // The content's `gap`: 10 px, or 2 px with a fixed info height.
            when {
                tileVertical -> bottomMargin = ctx.px(if (fixedInfo) 2f else 10f)
                vertical -> bottomMargin = ctx.px(8f)
                else -> marginEnd = ctx.px(10f)
            }
        })

        val labels = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            titleView.maxLines = 1
            titleView.ellipsize = TextUtils.TruncateAt.END
            stateView.maxLines = 1
            stateView.ellipsize = TextUtils.TruncateAt.END
            // ha-tile-info: 14 px / 500 on a 22.4 px line over 12 px on a 14.4 px line, both centered in their box.
            titleView.gravity = Gravity.CENTER_VERTICAL or (if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START)
            stateView.gravity = titleView.gravity
            titleView.setCssLetterSpacing(0.1f / 14f)
            stateView.setCssLetterSpacing(0.4f / 12f)
            // ha-tile-info's fixed-height cell: the primary centred in its 32 px box, 2 px over the secondary, the
            // block at least 48 px tall and centred (`justify-content: center`), so a hidden state keeps the height.
            if (fixedInfo) {
                gravity = Gravity.CENTER
                minimumHeight = ctx.px(48f)
            }
            addView(titleView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                if (fixedInfo) ctx.px(32f) else (22.4f * ctx.dp).roundToInt()))
            // With hide_state, hui-tile-card still renders an empty `<span slot="secondary">` (lit's `nothing` is
            // truthy): in a fixed info height it keeps its 2 px gap at 0 px, so the 32 px primary sits 7 px down the
            // 48 px block, not 8.
            val emptySecondary = fixedInfo && config.raw.optBoolean("hide_state", false)
            addView(stateView, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else MATCH_PARENT,
                if (emptySecondary) 0 else (14.4f * ctx.dp).roundToInt()).apply {
                if (fixedInfo) topMargin = ctx.px(2f)
            })
        }
        fixedInfoTitle = fixedInfo
        row.addView(labels, LinearLayout.LayoutParams(if (vertical) WRAP_CONTENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))

        val entityId = config.entity
        val features = buildFeatures(row, entityId, pad, vertical) {
            row.setPadding(pad, pad, 0, pad)
            (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = pad
        }
        val rootCol = features.rootCol
        addView(rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // Mushroom's cards drawn here keep their own container: mushroom-card's host runs past the card's border as
        // ha-tile-container does, but laid out so, a stack of them ends a px shorter than HA's (host harness,
        // `s1/d-mushroom-dense`). Their info lines take the box it gives instead ([exactInfoBoxes]).
        if (isTile) tileContainer = rootCol else mushroomColumn = rootCol

        // HA's `hui-tile-card`: the body opens more-info; the icon toggles what can be toggled.
        val tapAction = ActionConfig.parse(config.raw.optJSONObject("tap_action"), "more-info")
        // HA's tile icon acts (and draws its tinted shape) only when it has an action: its icon_tap_action, or a
        // toggle / press for the domains that have one. Otherwise a tap on it is a tap on the card.
        val iconDefault = if (entityId?.substringBefore('.') in ICON_TOGGLE_DOMAINS || entityId?.substringBefore('.') in PRESS_DOMAINS) "toggle" else "none"
        val iconTapAction = ActionConfig.parse(config.raw.optJSONObject("icon_tap_action"), iconDefault)
        // The tile icon's own hold and double tap (getTileIconActionConfig); a Mushroom card drawn here has neither.
        val iconHoldAction = if (isTile) ActionConfig.parse(config.raw.optJSONObject("icon_hold_action"), "none") else ActionConfig("none")
        val iconDoubleTap = if (isTile) ActionConfig.doubleTap(config.raw, "icon_double_tap_action") else null
        // hasTileIconAction: any of the icon's three.
        iconInteractive = iconTapAction.action != "none" || iconHoldAction.action != "none" || iconDoubleTap != null
        iconToggles = iconTapAction.action == "toggle"
        // getTileActionDefaults gives the tile no hold action (a Mushroom card drawn here keeps Vitro's more-info). With
        // none, HA's action handler takes a long press as a tap, as a click without a long-click listener does here.
        val holdAction = if (isTile) ActionConfig.parse(config.raw.optJSONObject("hold_action"), "none") else holdActionFor(config.raw, entityId)
        val doubleTap = ActionConfig.doubleTap(config.raw)
        // hasTileCardAction: with no tap, hold or double tap, ha-tile-container has no button role and its ripple is off.
        val cardInteractive = !isTile || tapAction.action != "none" || holdAction.action != "none" || doubleTap != null
        val actions = TileActions(tapAction, holdAction, doubleTap, iconTapAction, iconHoldAction, iconDoubleTap)

        builtActions = { bindTileActions(cardInteractive, actions, entityId) }
        bindTileActions(cardInteractive, actions, entityId)
        if (entityId != null) {
            observe(entityId) { s ->
                val missing = s == null && ctx.store.isMissing(entityId)
                if (isTile) {
                    // hui-tile-card renders hui-warning instead of itself while its entity doesn't exist.
                    if (showEntityNotFound(missing)) return@observe
                } else {
                    // renderNotFound's `mushroom-state-item disabled` has no action handler: no tap, hold or icon action
                    // while the entity is missing, and they're back once it appears.
                    setMushroomActions(!missing)
                    if (missing) {
                        // A Mushroom card draws its own `renderNotFound`, not HA's warning.
                        renderMushroomNotFound(entityId)
                        return@observe
                    }
                }
                renderTileBadge(s)
                renderState(s)
                if (isTile) {
                    updatePulse(s)
                    // hui-tile-card's willUpdate: a timer that just finished blinks its icon.
                    // HA blinks at the finish even off screen; a culled or hidden tile catches up later, so a finish
                    // older than a second is past and doesn't blink then.
                    if (s != null && s.domain == "timer" && timerJustFinished(lastTileState, s) &&
                        ctx.now() - (s.lastChanged * 1000).toLong() <= TIMER_BLINK_FRESH_MS) blinkTimerFinished()
                    lastTileState = s
                }
                bindFeatures(features, s)
            }
        } else {
            titleView.text = config.name(null)?.ifEmpty { null } ?: config.title ?: "Tile"
            // No entity: the icon's action still needs a name, the tile's own or what it does.
            if (iconInteractive) iconWrap.contentDescription = config.name(null)?.ifEmpty { null } ?: config.title
                ?: ActionConfig.parse(config.raw.optJSONObject("icon_tap_action"), "none").action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
            stateView.visibility = GONE
            updateBadge(null, active = false)
        }
    }

    /** The tile's actions and its icon's, as [buildTile] read them. */
    private class TileActions(
        val tap: ActionConfig,
        val hold: ActionConfig,
        val doubleTap: ActionConfig?,
        val iconTap: ActionConfig,
        val iconHold: ActionConfig,
        val iconDoubleTap: ActionConfig?,
    )

    /** The card's tap and hold, and its icon's actions, as [buildTile] decided them. */
    private fun bindTileActions(cardInteractive: Boolean, actions: TileActions, entityId: String?) {
        val tapAction = actions.tap
        val holdAction = actions.hold
        isClickable = cardInteractive
        if (cardInteractive) {
            setOnClickListener { ctx.performAction(tapAction, entityId) }
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        }
        bindHoldAction(holdAction, entityId)
        bindDoubleTapAction(if (cardInteractive) actions.doubleTap else null, entityId)
        if (iconInteractive) {
            iconWrap.isClickable = true
            applyHaRipple(iconWrap, 999f, ctx.theme.dark)
            // ha-tile-icon[interactive]:active { transform: scale(1.2) }, over its 180 ms ease-in-out transition: the
            // icon and its badge grow while pressed.
            if (isTile) {
                // Beside the icon's hold and double tap (ActionGestures holds the view's one touch listener).
                ActionGestures.observe(iconWrap, "press") { _, ev ->
                    val frame = iconFrame
                    when (ev.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> frame?.animate()?.scaleX(1.2f)?.scaleY(1.2f)?.setDuration(180)?.setInterpolator(EASE_IN_OUT)?.start()
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                            frame?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(180)?.setInterpolator(EASE_IN_OUT)?.start()
                    }
                    false
                }
            }
            // hui-tile-card's _handleIconAction: an icon with only a hold or a double tap leaves its tap to the card's
            // tap_action, run at once (the icon's own handler already waited for its double tap).
            val iconTap = if (isTile && actions.iconTap.action == "none") tapAction else actions.iconTap
            iconWrap.setOnClickListener { ctx.performAction(iconTap, entityId) }
            if (isTile) {
                // The icon's own hold and double tap; without a hold its long press is its tap.
                iconWrap.bindHoldAction(ctx, actions.iconHold, entityId)
                iconWrap.bindDoubleTapAction(ctx, actions.iconDoubleTap, entityId)
            } else {
                // A Mushroom card drawn here keeps the card's hold and double tap on the icon (its mushroom-state-item).
                iconWrap.bindHoldAction(ctx, holdAction, entityId)
                iconWrap.bindDoubleTapAction(ctx, actions.doubleTap, entityId)
            }
        }
    }

    /**
     * The views `hui-card-features` draws under [row] (or the first one beside it, `features_position: inline`) for the
     * card's `features` of [entityId]'s entity: the tile's, and Mushroom 5's template card's, which uses HA's own
     * features with its `color` as their `--feature-color`. [onInline] lays [row] out for a feature beside it.
     * Returns the column of [row] and the features, which [bindFeatures] keeps current.
     */
    private fun buildFeatures(row: LinearLayout, entityId: String?, pad: Int, vertical: Boolean, onInline: () -> Unit): TileFeatureViews {
        val featuresArr = config.raw.optJSONArray("features")
        val featureTypes = if (featuresArr != null) {
            (0 until featuresArr.length()).mapNotNull { featuresArr.optJSONObject(it)?.optString("type", "")?.takeIf(String::isNotEmpty) }
        } else {
            emptyList()
        }
        // HA's tile: the info row takes the height the features leave (centered in it), the features sit at the bottom.
        val rootCol = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        }
        var brightnessSlider: HaHorizontalSliderView? = null
        var selectBox: TextView? = null
        var selectArrow: MdiIconView? = null
        if ("light-brightness" in featureTypes && entityId != null) {
            // HA's brightness feature is a 1..100 slider of brightness_pct.
            brightnessSlider = HaHorizontalSliderView(
                ctx = ctx,
                accentColor = ctx.theme.activeColor("light"),
                haGeometry = true,
                onCommit = { frac ->
                    val pct = (1f + frac * 99f).roundToInt().coerceIn(1, 100)
                    ctx.callService("light", "turn_on", JSONObject().put("entity_id", entityId).put("brightness_pct", pct), null)
                },
            )
            brightnessSlider.tag = FEATURE_TAG + "light-brightness"
            rootCol.addView(brightnessSlider, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
                leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
            })
        }
        if ("select-options" in featureTypes && entityId != null) {
            // HA 2026's select feature: a filled dropdown box showing the current option; tap for the list.
            // ha-control-select-menu: the value (p.value) is 14 px, 20 px in, centered; a 20 px arrow 10 px from the end.
            // `.content p`: `overflow: hidden; white-space: nowrap; text-overflow: ellipsis` (ha-control-select-menu.ts:216-223).
            val current = cutTextView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(HaSelectMenuBox.VALUE_LETTER_SPACING_EM)
            }
            val box = HaSelectMenuBox(ctx.context, featureFill(ctx)).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.px(20f), 0, ctx.px(10f), 0)
                applyHaRipple(this, 10f * ctx.dp, ctx.theme.dark)
                isClickable = true
                addView(current, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(MdiIconView(ctx.context).apply { setIcon("mdi:menu-down", ctx.theme.primaryTextColor) }.also { selectArrow = it },
                    LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)).apply { marginStart = ctx.px(10f) })
                setOnClickListener { v -> if (ctx.store[entityId]?.state != "unavailable") showSelectMenu(v, entityId) }
                // HA's visually hidden "Option" label, for TalkBack.
                contentDescription = "Option"
            }
            selectBox = current
            box.tag = FEATURE_TAG + "select-options"
            rootCol.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
                leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
            })
        }
        if ("cover-open-close" in featureTypes && entityId != null) {
            // hui-cover-open-close-card-feature: an ha-control-button-group of the open, stop and close buttons the
            // cover supports, 12 px apart, each disabled while it can't act (canOpen, canStop, canClose).
            val coverRow = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(ctx.px(12f), 0, ctx.px(12f), ctx.px(12f))
            }
            class CoverButton(val bit: Int, val service: String, val view: LinearLayout, val icon: MdiIconView)
            val buttons = listOf(
                Triple(COVER_OPEN, "open_cover", "ui.card.cover.open_cover"),
                Triple(COVER_STOP, "stop_cover", "ui.card.cover.stop_cover"),
                Triple(COVER_CLOSE, "close_cover", "ui.card.cover.close_cover"),
            ).map { (bit, service, label) ->
                val icon = MdiIconView(ctx.context).apply { alpha = 0.95f }
                val btn = LinearLayout(ctx.context).apply {
                    gravity = Gravity.CENTER
                    background = featureFill(ctx)
                    applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                    contentDescription = HaText.ui(label)
                    addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                    // A disabled ha-control-button sends nothing.
                    setOnClickListener { v -> if (v.isEnabled) ctx.callService("cover", service, JSONObject().put("entity_id", entityId), null) }
                }
                coverRow.addView(btn, LinearLayout.LayoutParams(0, ctx.px(42f), 1f))
                CoverButton(bit, service, btn, icon)
            }
            coverRow.tag = FEATURE_TAG + "cover-open-close"
            rootCol.addView(coverRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            featureBinders += { s ->
                val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
                val supported = s != null && s.domain == "cover" && (features and (COVER_OPEN or COVER_CLOSE)) != 0
                coverRow.visibility = if (supported) VISIBLE else GONE
                var first = true
                for (b in buttons) {
                    val shown = supported && (features and b.bit) != 0
                    b.view.visibility = if (shown) VISIBLE else GONE
                    if (!shown || s == null) continue
                    // Set through setLayoutParams: a start margin changed in place isn't resolved into the left margin
                    // LinearLayout reads, so a stop button that appears on an update would sit flush with open.
                    b.view.layoutParams = (b.view.layoutParams as LinearLayout.LayoutParams).apply { marginStart = if (first) 0 else ctx.px(12f) }
                    first = false
                    val enabled = when (b.bit) {
                        COVER_OPEN -> CoverState.canOpen(s, HaRelease.is202612(ctx.haConfig()))
                        COVER_CLOSE -> CoverState.canClose(s)
                        else -> s.state != "unavailable"
                    }
                    b.view.isEnabled = enabled
                    b.view.isClickable = enabled
                    val iconName = when (b.bit) {
                        COVER_OPEN -> CoverState.openIcon(s, HaRelease.is202612(ctx.haConfig()))
                        COVER_CLOSE -> CoverState.closeIcon(s, HaRelease.is202612(ctx.haConfig()))
                        else -> "mdi:stop"
                    }
                    // ha-control-button:disabled: the icon in --disabled-text-color on the same fill.
                    b.icon.setIcon(iconName, if (enabled) ctx.theme.primaryTextColor else ctx.theme.disabledTextColor)
                }
                coverRow.requestLayout()
            }
        }
        if (entityId != null) {
            addExtraFeatures(rootCol, featuresArr, featureTypes, entityId, pad)
        }
        // `features_position: inline`: HA shows the first feature beside the info, 36 px tall and centered, and the
        // others below it in up to two columns (frontend 20261125.1's computeCardFeatureLayout).
        if (!vertical && config.raw.optString("features_position") == "inline" && rootCol.childCount > 1) {
            val built = (1 until rootCol.childCount).map { rootCol.getChildAt(it) }
            val first = featureTypes.firstNotNullOfOrNull { t -> built.firstOrNull { it.tag == FEATURE_TAG + t } } ?: built.first()
            // The rest in config order.
            val order = { v: View -> featureTypes.indexOfFirst { v.tag == FEATURE_TAG + it }.let { if (it < 0) Int.MAX_VALUE else it } }
            val rest = built.filter { it !== first }.sortedBy(order)
            while (rootCol.childCount > 1) rootCol.removeViewAt(1)
            if (rest.size == 1) {
                rootCol.addView(rest[0])
            } else {
                for (pair in rest.chunked(2)) {
                    val line = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (v in pair) {
                        val lp = v.layoutParams as? LinearLayout.LayoutParams
                        line.addView(v, LinearLayout.LayoutParams(0, lp?.height ?: WRAP_CONTENT, 1f).apply {
                            if (lp != null) { topMargin = lp.topMargin; bottomMargin = lp.bottomMargin }
                        })
                    }
                    // A lone last one keeps its column's width.
                    if (pair.size == 1) line.addView(Space(ctx.context), LinearLayout.LayoutParams(0, 0, 1f))
                    rootCol.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            }
            if (first.paddingBottom == ctx.px(12f)) first.setPadding(0, 0, 0, 0)
            val slot = FrameLayout(ctx.context).apply {
                setPadding(0, 0, ctx.px(12f), 0)
                addView(first, LayoutParams(MATCH_PARENT, ctx.px(36f), Gravity.CENTER_VERTICAL))
            }
            onInline()
            row.addView(slot, LinearLayout.LayoutParams(0, ctx.px(36f)))
            inlineFeatures = slot
        }
        return TileFeatureViews(rootCol, brightnessSlider, selectBox, selectArrow)
    }

    /** Keeps [features] ([buildFeatures]) current with [s], the entity's state. */
    private fun bindFeatures(features: TileFeatureViews, s: EntityState?) {
        features.brightnessSlider?.let { sb ->
            // HA draws the feature only for a light that can dim (supportsLightBrightnessCardFeature); without
            // it the info row takes the whole card, centred.
            sb.visibility = if (s != null && lightSupportsBrightness(s)) VISIBLE else GONE
            // HA's feature color: the tile's (`--feature-color: var(--tile-color)`).
            sb.setAccentColor(if (tintsFeatures) featureColor(s) else s?.lightTintColor() ?: ctx.theme.activeColor("light"))
            sb.inactiveColor = if (s?.state == "unavailable") ctx.theme.disabledTextColor else ctx.theme.stateInactiveColor
            val on = s?.isActive == true
            sb.showHandle = on
            val bri = (s?.attributes?.get("brightness") as? Number)?.toInt()?.takeIf { it in 1..255 }
            when {
                !on -> sb.setValue(0f, active = false)
                bri != null -> {
                    lastBrightness = bri
                    sb.setValue(brightnessFraction(bri), active = true)
                }
                // An optimistic `on` before HA reports `brightness`: restore the last level, or hold
                // still until the real value lands, never flash to 100%.
                else -> sb.setValue(lastBrightness?.let { brightnessFraction(it) } ?: sb.value, active = true)
            }
        }
        // ha-control-select-menu, `disabled` while unavailable: no option matches the state, so it shows none,
        // its arrow in `--disabled-color`, and it opens nothing.
        val selectOff = s?.state == "unavailable"
        features.selectBox?.setTextIfChanged(if (selectOff) "" else s?.let { HaDisplay.stateLabel(it) ?: it.state } ?: "…")
        features.selectArrow?.setIcon("mdi:menu-down", if (selectOff) {
            ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
        } else ctx.theme.primaryTextColor)
        (features.selectBox?.parent as? View)?.let { it.isEnabled = !selectOff; it.isClickable = !selectOff }
        featureBinders.forEach { it(s) }
        // A feature the entity doesn't support draws nothing; with none shown, HA's features box stays, empty,
        // with its 12 px bottom padding, and the info centres above it.
        if (inlineFeatures == null && features.rootCol.childCount > 1) {
            val anyShown = (1 until features.rootCol.childCount).any { features.rootCol.getChildAt(it).visibility == VISIBLE }
            // The top inset is the template card's (`feature-only`, [buildMushroomTemplate]): kept as it is.
            features.rootCol.setPadding(0, features.rootCol.paddingTop, 0, if (anyShown) 0 else ctx.px(12f))
        }
    }

    /**
     * HA 2026's other inline tile features: `climate-hvac-modes`, `target-temperature`, `fan-speed`,
     * `cover-position`, `light-color-temp`, `media-player-volume-slider`, `toggle`, `media-player-playback`,
     * `light-color-favorites`, `numeric-input` and `vacuum-commands`, in the order the card lists them.
     */
    private fun addExtraFeatures(
        rootCol: LinearLayout,
        featuresArr: JSONArray?,
        featureTypes: List<String>,
        entityId: String,
        pad: Int,
    ) {
        // hui-card-features: 42 px features, 12 px in from the sides and the bottom.
        fun lp() = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(42f)).apply {
            leftMargin = ctx.px(12f); rightMargin = ctx.px(12f); bottomMargin = ctx.px(12f)
        }
        fun data() = JSONObject().put("entity_id", entityId)
        fun featureConfig(type: String): JSONObject? = featuresArr?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("type") == type }
        }
        fun num(s: EntityState?, key: String): Double? = (s?.attributes?.get(key) as? Number)?.toDouble()

        fun segmentBar() = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.px(3f), ctx.px(3f), ctx.px(3f), ctx.px(3f))
            background = GradientDrawable().apply {
                cornerRadius = 10f * ctx.dp
                setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
            }
        }
        /** One icon segment of a bar: `paint(selected, color)` fills it like HA's selected segment. */
        class Segment(val button: LinearLayout, val icon: MdiIconView) {
            fun paint(selected: Boolean, color: Int, textColor: Int) {
                icon.tintColor = if (selected) Color.WHITE else textColor
                button.background = if (selected) GradientDrawable().apply {
                    cornerRadius = 8f * button.resources.displayMetrics.density
                    setColor(color)
                } else null
            }
        }
        fun segment(bar: LinearLayout, iconName: String, label: String, onTap: () -> Unit): Segment {
            val icon = MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) }
            val btn = LinearLayout(ctx.context).apply {
                gravity = Gravity.CENTER
                isClickable = true
                applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                contentDescription = label
                addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                setOnClickListener { onTap() }
            }
            bar.addView(btn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            return Segment(btn, icon)
        }
        val domain = entityId.substringBefore('.')

        for (type in featureTypes.distinct()) {
            val before = rootCol.childCount
            when (type) {
                "climate-hvac-modes" -> {
                    val configured = featureConfig(type)?.optJSONArray("hvac_modes")
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter(String::isNotEmpty) }
                    val bar = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(ctx.px(3f), ctx.px(3f), ctx.px(3f), ctx.px(3f))
                        background = GradientDrawable().apply {
                            cornerRadius = 10f * ctx.dp
                            setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
                        }
                    }
                    var shownModes: List<String> = emptyList()
                    val buttons = ArrayList<Pair<String, Pair<LinearLayout, MdiIconView>>>()
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val modes = configured?.takeIf { it.isNotEmpty() }
                            ?: (s?.attributes?.get("hvac_modes") as? List<*>)?.mapNotNull { it?.toString() }?.takeIf { it.isNotEmpty() }
                            ?: DEFAULT_HVAC_MODES
                        if (modes != shownModes) {
                            shownModes = modes
                            bar.removeAllViews()
                            buttons.clear()
                            modes.forEach { mode ->
                                val icon = MdiIconView(ctx.context)
                                val btn = LinearLayout(ctx.context).apply {
                                    gravity = Gravity.CENTER
                                    isClickable = true
                                    applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                                    contentDescription = mode.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                                    // ha-control-select: a radio per mode, checked on the current one.
                                    VitroAccess.role(this, A11yRole.RADIO) { ctx.store[entityId]?.state == mode }
                                    addView(icon, LinearLayout.LayoutParams(ctx.px(20f), ctx.px(20f)))
                                    setOnClickListener {
                                        ctx.callService("climate", "set_hvac_mode", data().put("hvac_mode", mode), null)
                                    }
                                }
                                bar.addView(btn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                                buttons += mode to (btn to icon)
                            }
                        }
                        buttons.forEach { (mode, views) ->
                            val (btn, icon) = views
                            val selected = s?.state == mode
                            icon.setIcon(ThermostatCardView.modeIcon(mode), if (selected) Color.WHITE else ctx.theme.primaryTextColor)
                            btn.background = if (selected) GradientDrawable().apply {
                                cornerRadius = 8f * ctx.dp
                                setColor(hvacModeColor(mode))
                            } else null
                        }
                    }
                }
                "target-temperature" -> {
                    // hui-target-temperature-card-feature: ha-control-number-buttons for the target, or two side by
                    // side (12 px apart) for a heat/cool range, each kept on its side of the other. Each is the value
                    // centered across its whole width with 35 px − and + over its ends; at 100 px or less the unit
                    // goes (`@container (max-width: 100px)`), so narrow tiles keep both numbers.
                    val unit = ThermostatCardView.temperatureUnit(ctx)
                    fun step(handle: ClimateHandle?, sign: Int) {
                        val st = ctx.store[entityId] ?: return
                        val t = ClimateTargets.of(st.attributes)
                        val stepSize = ClimateTargets.stepOf(st.attributes, unit)
                        val min = num(st, "min_temp") ?: 7.0
                        val max = num(st, "max_temp") ?: 35.0
                        // Written through the shared optimistic path: every view of the entity shows the new value at
                        // once, the next press steps from it, and a refusal puts HA's value back everywhere.
                        if (handle == null) {
                            val cur = t.value ?: return
                            // Rounded to the step's decimals, then kept within the device's limits.
                            val next = ClimateTargets.roundToStep(Math.round((cur + sign * stepSize) / stepSize) * stepSize, stepSize).coerceIn(min, max)
                            if (next == cur) return
                            ctx.callOptimistic(ClimateTargets.withValue(st, next), "climate", "set_temperature", data().put("temperature", next))
                        } else {
                            if (!t.isRange) return
                            val (lo, hi) = ClimateTargets.stepped(handle, sign * stepSize, t.low ?: return, t.high ?: return, min, max)
                            if (lo == t.low && hi == t.high) return
                            ctx.callOptimistic(ClimateTargets.withRange(st, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
                        }
                    }
                    /** One ha-control-number-buttons: its value view, and whether it's narrow enough to drop the unit. */
                    class NumberButtons(val root: FrameLayout, val value: TextView) {
                        var narrow = false
                    }
                    var show: () -> Unit = {}
                    fun numberButtons(handle: ClimateHandle?): NumberButtons {
                        val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            gravity = Gravity.CENTER
                            fontFeatureSettings = "tnum"
                            maxLines = 1
                        }
                        fun stepButton(iconName: String, sign: Int) = FrameLayout(ctx.context).apply {
                            isClickable = true
                            isFocusable = true
                            applyHaRipple(this, 10f * ctx.dp, ctx.theme.dark)
                            contentDescription = ThermostatCardView.stepperLabel(sign, handle)
                            addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                                FrameLayout.LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER))
                            setOnClickListener { step(handle, sign) }
                        }
                        var group: NumberButtons? = null
                        val root = object : FrameLayout(ctx.context) {
                            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                                super.onSizeChanged(w, h, oldw, oldh)
                                val narrow = w <= ctx.px(100f)
                                group?.let { g -> if (g.narrow != narrow) { g.narrow = narrow; post { show() } } }
                            }
                        }.apply {
                            background = GradientDrawable().apply {
                                cornerRadius = 10f * ctx.dp
                                setColor(if (ctx.theme.dark) SEGMENT_DARK else SEGMENT_LIGHT)
                            }
                            addView(value, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                            addView(stepButton("mdi:minus", -1), FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
                            addView(stepButton("mdi:plus", 1), FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
                        }
                        return NumberButtons(root, value).also { group = it }
                    }
                    val single = numberButtons(null)
                    val low = numberButtons(ClimateHandle.LOW)
                    val high = numberButtons(ClimateHandle.HIGH)
                    val rangeRow = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(low.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(high.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = ctx.px(12f) })
                    }
                    val holder = FrameLayout(ctx.context).apply {
                        addView(single.root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        addView(rangeRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    rootCol.addView(holder, lp())
                    show = {
                        val st = ctx.store[entityId]
                        val t = st?.let { ClimateTargets.of(it.attributes) }
                        val digits = ClimateTargets.decimalsOf(st?.let { ClimateTargets.stepOf(it.attributes, unit) } ?: 0.5)
                        val range = t?.isRange == true
                        single.root.visibility = if (range) GONE else VISIBLE
                        rangeRow.visibility = if (range) VISIBLE else GONE
                        // HA's number: the step's decimals, then the unit unless the buttons are narrow.
                        fun fill(g: NumberButtons, v: Double?, name: String) {
                            val number = v?.let { HaDisplay.formatFixed(it, digits) }
                            g.value.setTextIfChanged(number?.let { if (g.narrow) it else "$it $unit" } ?: "–")
                            // HA's spin button, named after the target, with its unit always.
                            g.value.contentDescription = "$name, " + (number?.let { "$it $unit" } ?: "–")
                        }
                        fill(single, t?.value, ClimateTargets.VALUE_NAME)
                        fill(low, t?.low, ClimateTargets.LOW_NAME)
                        fill(high, t?.high, ClimateTargets.HIGH_NAME)
                    }
                    featureBinders += { _ -> show() }
                }
                "fan-speed" -> {
                    // hui-fan-speed-card-feature: a slider of `percentage` on the fan's `percentage_step`, or, for a fan
                    // with 6 speeds or fewer (off included), an ha-control-select of them. Only for a fan that can
                    // set its speed.
                    fun step(st: EntityState?) = num(st, "percentage_step")?.takeIf { it > 0 } ?: 1.0
                    fun setPercentage(pct: Double) {
                        val v: Any = if (pct % 1.0 == 0.0) pct.toLong() else pct
                        ctx.callService("fan", "set_percentage", data().put("percentage", v), null)
                    }
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("fan"), haGeometry = true) { frac ->
                        // ha-control-slider's steppedValue: snapped to the step, then kept in 0..100. A fan that went
                        // unavailable during the drag gets nothing, as HA's disabled slider sends nothing.
                        val cur = ctx.store[entityId]
                        if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
                        val st = step(cur)
                        setPercentage((Math.round(frac * 100.0 / st) * st).coerceIn(0.0, 100.0))
                    }
                    val select = HaControlSelect(ctx)
                    val holder = FrameLayout(ctx.context).apply {
                        addView(slider, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    }
                    rootCol.addView(holder, lp())
                    var lastPct: Double? = null
                    var shownSpeeds: List<String>? = null
                    var bound: EntityState? = null
                    val bind: (EntityState?) -> Unit = { s ->
                        bound = s
                        val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
                        val supported = s != null && s.domain == "fan" && (features and FAN_SET_SPEED) != 0
                        holder.visibility = if (supported) VISIBLE else GONE
                        if (s != null && supported) {
                            val color = if (tintsFeatures) featureColor(s) else ctx.theme.activeColor("fan")
                            val active = HaStateActive.of(s)
                            // HA 2026.12: the slider instead when the buttons don't fit the feature's width at 24 px each
                            // (WCAG's target size); before the first measure, the buttons.
                            val speeds = FanSpeeds.speeds(step(s))?.takeIf { sp ->
                                holder.width == 0 || !HaRelease.is202612(ctx.haConfig()) ||
                                    holder.width / ctx.dp >= sp.size * FanSpeeds.BUTTON_MIN_WIDTH
                            }
                            slider.visibility = if (speeds == null) VISIBLE else GONE
                            select.visibility = if (speeds == null) GONE else VISIBLE
                            // HA disables both while the fan is unavailable (off, it still sets a speed).
                            slider.isEnabled = s.state != "unavailable"
                            if (speeds != null) {
                                if (speeds != shownSpeeds) {
                                    shownSpeeds = speeds
                                    select.setOptions(speeds.map { sp ->
                                        HaControlSelect.Option(sp, FanSpeeds.icon(sp, speeds), if (FanSpeeds.numbered(sp)) HaFormat.formatNumber(sp) else null,
                                            FanSpeeds.label(s, sp)) { v ->
                                            // One state for the whole tap: the option means a speed of the steps it was
                                            // built for. A step changed since (the buttons not redrawn yet) sends nothing.
                                            val cur = ctx.store[entityId] ?: return@Option
                                            val st = step(cur)
                                            if (cur.state == "unavailable" || FanSpeeds.speeds(st) != speeds) return@Option
                                            setPercentage(FanSpeeds.toPercentage(v, speeds, st).toDouble())
                                        }
                                    })
                                }
                                val pct = if (active) num(s, "percentage") ?: 0.0 else 0.0
                                select.bind(FanSpeeds.fromPercentage(pct, speeds, step(s)), color, s.state == "unavailable")
                            } else {
                                slider.setAccentColor(color)
                                val pct = num(s, "percentage")?.takeIf { it > 0.0 }
                                when {
                                    !active -> slider.setValue(0f, active = false)
                                    pct != null -> {
                                        lastPct = pct
                                        slider.setValue(pct.toFloat() / 100f, active = true)
                                    }
                                    // Optimistic `on` before HA reports `percentage`: no flash to 100%.
                                    else -> slider.setValue(lastPct?.let { it.toFloat() / 100f } ?: slider.value, active = true)
                                }
                            }
                        }
                    }
                    featureBinders += bind
                    // A new width can change whether the buttons fit: bind the same state again, after this layout.
                    holder.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
                        if (r - l != or - ol) ctx.main.post { bind(bound) }
                    }
                }
                "cover-position" -> {
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("cover")) { frac ->
                        val pos = (frac * 100f).roundToInt().coerceIn(0, 100)
                        ctx.callService("cover", "set_cover_position", data().put("position", pos), null)
                    }
                    rootCol.addView(slider, lp())
                    featureBinders += { s ->
                        val pos = num(s, "current_position") ?: if (s?.state == "open") 100.0 else 0.0
                        slider.setValue(pos.toFloat() / 100f, active = pos > 0)
                    }
                }
                "light-color-temp" -> {
                    val bar = HaColorTempBarView(ctx) { kelvin ->
                        ctx.callService("light", "turn_on", data().put("color_temp_kelvin", kelvin), null)
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val minK = num(s, "min_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                        val maxK = num(s, "max_color_temp_kelvin")?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                        bar.bind(minK, maxK, num(s, "color_temp_kelvin")?.toInt(), s?.state == "on")
                    }
                }
                "media-player-volume-slider" -> {
                    // HA's feature: the slider in the player's state color, then a 36 px mute button 12 px after it.
                    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player"), haGeometry = true) { frac ->
                        val vol = (frac * 100f).roundToInt() / 100.0
                        ctx.callService("media_player", "volume_set", data().put("volume_level", vol), null)
                    }
                    val muteIcon = MdiIconView(ctx.context)
                    val mute = FrameLayout(ctx.context).apply {
                        background = featureFill(ctx)
                        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                        isClickable = true
                        contentDescription = HaText.ui("ui.card.media_player.volume_mute")
                        addView(muteIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                        setOnClickListener {
                            val muted = ctx.store[entityId]?.attributes?.get("is_volume_muted") == true
                            ctx.callService("media_player", "volume_mute", data().put("is_volume_muted", !muted), null)
                        }
                    }
                    val bar = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(slider, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        addView(mute, LinearLayout.LayoutParams(ctx.px(36f), MATCH_PARENT).apply { marginStart = ctx.px(12f) })
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val vol = num(s, "volume_level")
                        val live = s != null && s.state != "off" && !s.isUnavailable && vol != null
                        slider.setValue(vol?.toFloat() ?: 0f, active = live)
                        val muted = s?.attributes?.get("is_volume_muted") == true
                        muteIcon.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", ctx.theme.primaryTextColor)
                    }
                }
                "toggle" -> {
                    // HA's `ha-control-switch` as two halves; the half matching the state fills with its color.
                    val (offLabel, onLabel) = when (domain) {
                        "lock" -> HaText.ui("ui.card.lock.lock") to HaText.ui("ui.card.lock.unlock")
                        "cover", "valve" -> "Close" to "Open"
                        else -> "Off" to "On"
                    }
                    fun service(on: Boolean): Pair<String, String> = when (domain) {
                        "lock" -> "lock" to if (on) "unlock" else "lock"
                        "cover" -> "cover" to if (on) "open_cover" else "close_cover"
                        "valve" -> "valve" to if (on) "open_valve" else "close_valve"
                        in TOGGLE_FEATURE_DOMAINS -> domain to if (on) "turn_on" else "turn_off"
                        else -> "homeassistant" to if (on) "turn_on" else "turn_off"
                    }
                    // ha-control-switch: the state color at 20% under a half-width knob in that color, holding the
                    // white 20 px icon of the state it shows (the domain's icon, not the entity's own).
                    val knob = FrameLayout(ctx.context).apply {
                        background = GradientDrawable().apply { cornerRadius = 12f * ctx.dp }
                    }
                    val bar = object : FrameLayout(ctx.context) {
                        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                            knob.layoutParams.width = MeasureSpec.getSize(widthMeasureSpec) / 2
                            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                        }
                    }
                    val track = GradientDrawable().apply { cornerRadius = 12f * ctx.dp }
                    bar.background = track
                    val knobIcon = MdiIconView(ctx.context)
                    knob.addView(knobIcon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
                    bar.addView(knob, LayoutParams(0, MATCH_PARENT))
                    val hits = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
                    bar.addView(hits, LayoutParams(MATCH_PARENT, MATCH_PARENT))
                    val halves = listOf(false to offLabel, true to onLabel).map { (on, label) ->
                        val half = LinearLayout(ctx.context).apply {
                            isClickable = true
                            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                            contentDescription = label
                        }
                        // ha-control-switch's two states as TalkBack choices, the one it shows checked.
                        VitroAccess.role(half, A11yRole.RADIO) { half.isSelected }
                        hits.addView(half, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                        on to half
                    }
                    fun paint(on: Boolean) {
                        val st = ctx.store[entityId]
                        val color = when {
                            domain == "lock" -> if (on) UNLOCKED_RED else LOCKED_GREEN
                            tintsFeatures -> featureColor(st)
                            on -> st?.lightTintColor() ?: ctx.theme.activeColor(domain)
                            else -> ctx.theme.stateInactiveColor
                        }
                        track.setColor(withAlpha(color, 0.2f))
                        (knob.background as GradientDrawable).setColor(color)
                        (knob.layoutParams as LayoutParams).gravity = if (on) Gravity.END else Gravity.START
                        knob.requestLayout()
                        knobIcon.setIcon(toggleFeatureIcon(domain, on, st), Color.WHITE)
                        // ha-control-switch `disabled` while unavailable: the whole switch at half opacity, no taps.
                        val disabled = st?.state == "unavailable"
                        bar.alpha = if (disabled) 0.5f else 1f
                        halves.forEach { (isOn, half) ->
                            half.isSelected = isOn == on
                            half.isEnabled = !disabled
                            half.isClickable = !disabled
                        }
                    }
                    halves.forEach { (on, half) ->
                        half.setOnClickListener {
                            // A tap that reaches a switch gone unavailable since: HA's disabled switch sends nothing.
                            if (ctx.store[entityId]?.state == "unavailable") return@setOnClickListener
                            paint(on)
                            val (d, svc) = service(on)
                            ctx.callService(d, svc, data(), null)
                        }
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s -> paint(s?.isActive == true) }
                }
                "media-player-playback" -> {
                    val bar = segmentBar()
                    segment(bar, "mdi:skip-previous", "Previous") {
                        ctx.callService("media_player", "media_previous_track", data(), null)
                    }
                    val playPause = segment(bar, "mdi:play", "Play") {
                        ctx.callService("media_player", "media_play_pause", data(), null)
                    }
                    segment(bar, "mdi:skip-next", "Next") {
                        ctx.callService("media_player", "media_next_track", data(), null)
                    }
                    segment(bar, "mdi:stop", "Stop") {
                        ctx.callService("media_player", "media_stop", data(), null)
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val playing = s?.state == "playing"
                        playPause.icon.setIcon(if (playing) "mdi:pause" else "mdi:play")
                        playPause.button.contentDescription = if (playing) "Pause" else "Play"
                        playPause.paint(playing, ctx.theme.primaryColor, ctx.theme.primaryTextColor)
                    }
                }
                "light-color-favorites" -> {
                    val cfg = featureConfig(type)
                    val configured = (cfg?.optJSONArray("favorites") ?: cfg?.optJSONArray("favorite_colors")
                        ?: cfg?.optJSONArray("color_favorites"))
                        ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
                        ?.takeIf { it.isNotEmpty() }
                    val row = LinearLayout(ctx.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    var shown: List<JSONObject>? = null
                    rootCol.addView(row, lp())
                    featureBinders += { s ->
                        val favs = configured ?: defaultFavorites(s)
                        if (favs.map { it.toString() } != shown?.map { it.toString() }) {
                            shown = favs
                            row.removeAllViews()
                            favs.take(MAX_FAVORITES).forEachIndexed { i, fav ->
                                val swatch = View(ctx.context).apply {
                                    background = GradientDrawable().apply {
                                        shape = GradientDrawable.OVAL
                                        setColor(favoriteColor(fav))
                                        setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.dividerColor)
                                    }
                                    isClickable = true
                                    applyHaRipple(this, 999f, ctx.theme.dark)
                                    contentDescription = "Favorite color ${i + 1}"
                                    setOnClickListener {
                                        val d = data()
                                        for (key in FAVORITE_KEYS) if (fav.has(key)) d.put(key, fav.get(key))
                                        ctx.callService("light", "turn_on", d, null)
                                    }
                                }
                                val cell = FrameLayout(ctx.context).apply {
                                    addView(swatch, FrameLayout.LayoutParams(ctx.px(32f), ctx.px(32f), Gravity.CENTER))
                                }
                                row.addView(cell, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                            }
                        }
                        row.alpha = if (s?.state == "on") 1f else 0.6f
                    }
                }
                "numeric-input" -> {
                    val isCounter = domain == "counter"
                    fun lowOf(st: EntityState?) = num(st, if (isCounter) "minimum" else "min") ?: if (isCounter) null else 0.0
                    fun highOf(st: EntityState?) = num(st, if (isCounter) "maximum" else "max") ?: if (isCounter) null else 100.0
                    fun stepOf(st: EntityState?) = num(st, "step")?.takeIf { it > 0 } ?: 1.0
                    fun clamp(v: Double, st: EntityState?): Double {
                        var out = v
                        lowOf(st)?.let { out = out.coerceAtLeast(it) }
                        highOf(st)?.let { out = out.coerceAtMost(it) }
                        return out
                    }
                    // HA's ha-control-number-buttons: formatNumber with the registry's precision, no decimals for a
                    // whole step and value, else up to two with trailing zeros dropped ("1 x", "0.9").
                    fun format(v: Double, st: EntityState?): String {
                        val dp = HaDisplay.displayPrecision(entityId)
                        val n = when {
                            dp != null -> HaDisplay.formatState(v.toBigDecimal().toPlainString(), dp, null)
                            stepOf(st) % 1.0 == 0.0 && v % 1.0 == 0.0 -> HaDisplay.formatValue(v, 0)
                            else -> HaDisplay.formatValue(v)
                        }
                        // `${blankBeforeUnit(unit, locale)}${unit}`: none before "°", and before "%" only where the
                        // language puts one ("40%", "40 %" in German).
                        return st?.unit?.let { "$n${HaFormat.blankBeforeUnit(it)}$it" } ?: n
                    }
                    fun setValue(v: Double) {
                        ctx.callService(domain, "set_value", data().put("value", if (v % 1.0 == 0.0) v.toLong() else v), null)
                    }
                    if (featureConfig(type)?.optString("style") == "slider" && !isCounter) {
                        val slider = HaHorizontalSliderView(ctx, ctx.theme.primaryColor) { frac ->
                            val st = ctx.store[entityId]
                            val lo = lowOf(st) ?: 0.0
                            val hi = highOf(st) ?: 100.0
                            val step = stepOf(st)
                            setValue(clamp(lo + Math.round(frac * (hi - lo) / step) * step, st))
                        }
                        rootCol.addView(slider, lp())
                        featureBinders += { s ->
                            val v = s?.state?.toDoubleOrNull()
                            val lo = lowOf(s) ?: 0.0
                            val hi = highOf(s) ?: 100.0
                            slider.setValue(if (v != null && hi > lo) ((v - lo) / (hi - lo)).toFloat() else 0f, active = v != null)
                        }
                    } else {
                        val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            gravity = Gravity.CENTER
                            fontFeatureSettings = "tnum"
                        }
                        var pending: Double? = null
                        fun step(sign: Int) {
                            val st = ctx.store[entityId]
                            // ha-control-number-buttons is `disabled` while the entity is unavailable: nothing is sent.
                            if (st?.state == "unavailable") return
                            if (isCounter) {
                                ctx.callService("counter", if (sign > 0) "increment" else "decrement", data(), null)
                                val cur = pending ?: st?.state?.toDoubleOrNull() ?: return
                                pending = clamp(cur + sign * stepOf(st), st)
                                value.setTextIfChanged(format(pending!!, st))
                                return
                            }
                            val cur = pending ?: st?.state?.toDoubleOrNull() ?: return
                            val step = stepOf(st)
                            // The same grid as the slider: steps counted from the minimum (min 0.5, step 1: 1.5 -> 2.5).
                            val lo = lowOf(st) ?: 0.0
                            val next = clamp(lo + Math.round((cur + sign * step - lo) / step) * step, st)
                            pending = next
                            value.setTextIfChanged(format(next, st))
                            setValue(next)
                        }
                        val stepIcons = ArrayList<Pair<MdiIconView, String>>()
                        // The glyph centred in the button as GeckoView snaps it, half a px down and right rounded up
                        // (19.5 -> 20 in the 63 px button at density 1.5; Android's gravity floors it).
                        fun stepButton(iconName: String, sign: Int, label: String) = CssCenterBox(ctx.context).apply {
                            isClickable = true
                            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
                            contentDescription = label
                            addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) }.also { stepIcons += it to iconName },
                                LayoutParams(ctx.px(16f), ctx.px(16f)))
                            setOnClickListener { step(sign) }
                        }
                        // ha-control-number-buttons: 35 px buttons with 16 px glyphs on the feature fill.
                        val stepper = LinearLayout(ctx.context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            background = featureFill(ctx)
                            addView(stepButton("mdi:minus", -1, "Decrease"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
                            addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                            addView(stepButton("mdi:plus", 1, "Increase"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
                        }
                        rootCol.addView(stepper, lp())
                        val disabledColor = ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                            ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
                        featureBinders += { s ->
                            pending = null
                            // ha-control-number-buttons: the value as HA formats it, nothing without one (an unavailable
                            // number), then the unit. Disabled while unavailable: `--disabled-color` for the text and the
                            // glyphs, the buttons at 40% and no taps.
                            val v = s?.state?.toDoubleOrNull()
                            value.setTextIfChanged(when {
                                v != null -> format(v, s)
                                s?.state == "unavailable" -> s.unit.orEmpty()
                                else -> "–"
                            })
                            val disabled = s?.state == "unavailable"
                            val fg = if (disabled) disabledColor else ctx.theme.primaryTextColor
                            value.setTextColor(fg)
                            for ((icon, name) in stepIcons) {
                                icon.setIcon(name, fg)
                                (icon.parent as? View)?.apply {
                                    alpha = if (disabled) 0.4f else 1f
                                    isEnabled = !disabled
                                    isClickable = !disabled
                                }
                            }
                        }
                    }
                }
                "vacuum-commands" -> {
                    val commands = featureConfig(type)?.optJSONArray("commands")
                        ?.let { arr -> (0 until arr.length()).map { arr.optString(it) }.filter { it in VACUUM_COMMANDS } }
                        ?.takeIf { it.isNotEmpty() }
                        ?: VACUUM_COMMANDS.keys.toList()
                    val bar = segmentBar()
                    var startPause: Segment? = null
                    commands.forEach { cmd ->
                        val (iconName, label) = VACUUM_COMMANDS.getValue(cmd)
                        val seg = segment(bar, iconOr(iconName, VACUUM_FALLBACK_ICONS[cmd] ?: "mdi:robot-vacuum"), label) {
                            val svc = when (cmd) {
                                "start_pause" -> if (ctx.store[entityId]?.state == "cleaning") "pause" else "start"
                                "return_home" -> "return_to_base"
                                else -> cmd
                            }
                            ctx.callService("vacuum", svc, data(), null)
                        }
                        if (cmd == "start_pause") startPause = seg
                    }
                    rootCol.addView(bar, lp())
                    featureBinders += { s ->
                        val cleaning = s?.state == "cleaning"
                        startPause?.let { seg ->
                            seg.icon.setIcon(if (cleaning) "mdi:pause" else "mdi:play")
                            seg.button.contentDescription = if (cleaning) "Pause" else "Start"
                            seg.paint(cleaning, ctx.theme.activeColor("vacuum"), ctx.theme.primaryTextColor)
                        }
                    }
                }
            }
            // Tag what this feature added, so `features_position: inline` can pick the first configured one.
            for (c in before until rootCol.childCount) rootCol.getChildAt(c).tag = FEATURE_TAG + type
        }
    }

    /** HA's default favorites when the light has none: color temperatures for white-only lights, else six hues. */
    private fun defaultFavorites(s: EntityState?): List<JSONObject> {
        val modes = (s?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }.orEmpty()
        val colorModes = setOf("hs", "rgb", "rgbw", "rgbww", "xy")
        val hasColor = modes.isEmpty() || modes.any { it in colorModes }
        if (!hasColor && "color_temp" in modes) {
            val lo = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
            val hi = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
            return (0 until 6).map { i -> JSONObject().put("color_temp_kelvin", lo + (hi - lo) * i / 5) }
        }
        return DEFAULT_RGB_FAVORITES.map { (r, g, b) -> JSONObject().put("rgb_color", JSONArray(listOf(r, g, b))) }
    }

    private fun favoriteColor(fav: JSONObject): Int {
        fun ints(key: String) = fav.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optDouble(it) } }
        ints("rgb_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("rgbw_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("rgbww_color")?.takeIf { it.size >= 3 }?.let { return dev.glassworks.engine.vitro.data.LightColor.pack(it[0].toInt(), it[1].toInt(), it[2].toInt()) }
        ints("hs_color")?.takeIf { it.size >= 2 }?.let {
            return dev.glassworks.engine.vitro.data.LightColor.hsvToArgb(it[0].toFloat(), (it[1] / 100.0).toFloat(), 1f)
        }
        if (fav.has("color_temp_kelvin")) return dev.glassworks.engine.vitro.data.LightColor.kelvinToArgb(fav.optInt("color_temp_kelvin"))
        return ctx.theme.stateInactiveColor
    }

    /** [preferred] when [MdiIcons] knows it, else [fallback] (an unknown name would draw the home glyph). */
    private fun iconOr(preferred: String, fallback: String): String {
        val key = preferred.removePrefix("mdi:")
        return if (key != "home" && MdiIcons.pathDataFor(preferred) == MdiIcons.pathDataFor("home")) fallback else preferred
    }

    private fun hvacModeColor(mode: String): Int = when (mode) {
        "heat" -> HVAC_HEAT
        "cool" -> HVAC_COOL
        "off" -> HVAC_OFF
        "dry" -> HVAC_DRY
        "fan_only" -> ctx.theme.activeColor("fan")
        else -> ctx.theme.primaryColor
    }

    private fun formatTemp(t: Double, unit: String): String =
        "${HaDisplay.formatFixed(t, if (t % 1.0 == 0.0) 0 else 1)} $unit"

    /**
     * `custom:mushroom-template-card`: a 40 dp shape avatar (icon tinted by `icon_color`, or a round `picture`)
     * with an optional 16 dp `badge_icon` on its bottom-right, then `primary` / `secondary`. Every field can be a
     * live Jinja2 template; `layout: vertical` stacks the avatar over centered text, and `multiline_secondary`
     * lets the secondary line wrap.
     */
    /**
     * Mushroom 5's template card, which draws HA's tile parts: an `ha-tile-icon` (a 36 px shape with 6 px around
     * it, the 24 px icon or a round picture inside; the tinted shape only shows when the icon has its own
     * action) and `ha-tile-info` (14 px / 500 primary over a 12 px secondary, both in the primary text color).
     * `layout: vertical` stacks them centered. card-mod padding on `ha-card` adds to this layout's own.
     */
    private fun buildMushroomTemplate() {
        val raw = config.raw
        // migrateTemplateCardConfig: `layout` sets `vertical` only when `vertical` isn't set.
        val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
        val multiline = raw.optBoolean("multiline_secondary", false)
        // Mushroom 5's `fixed-info-height` (HA 2026.8+, a card straight in a sections grid whose rows aren't "auto"):
        // a vertical card's primary sits on a 16 px line in a 32 px box, with 2 px gaps. Anywhere else (in a stack,
        // a grid card) the vertical info keeps ha-tile-info's own lines, 10 px under the icon.
        val fixedInfo = vertical && ctx.cardLayout == "grid" && haAtLeast(2026, 8) &&
            raw.optJSONObject("grid_options")?.opt("rows") != "auto"
        val shapeBox = ctx.px(48f)
        val shapeSize = ctx.px(36f)
        val primaryText = ctx.theme.primaryTextColor
        // Mushroom 5's default icon action: toggle for an entity of a toggling domain, else none.
        val iconAction = ActionConfig.parse(raw.optJSONObject("icon_tap_action"), mushroomIconDefault(config.entity))
        // `icon_hold_action` (no default): the icon is interactive with either (`_hasIconAction`).
        val iconHold = ActionConfig.parse(raw.optJSONObject("icon_hold_action"), "none")
        val iconDoubleTap = ActionConfig.doubleTap(raw, "icon_double_tap_action")
        val interactiveIcon = iconAction.action != "none" || iconHold.action != "none" || iconDoubleTap != null
        // With nothing to show (no icon, picture or text: the row is GONE) the `ha-card` is still there, as tall as its
        // top and bottom border, and holds its grid slot.
        minimumHeight = 2 * borderPx(ctx.theme.cardBorderWidthDp, ctx.dp)

        val avatarBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = mushIconRadiusPx(ctx) ?: (shapeSize / 2f)
            setColor(Color.TRANSPARENT)
        }
        val icon = MdiIconView(ctx.context)
        // The shape crops the picture to a circle (`border-radius: 9999px; overflow: hidden`): drawn so, whatever
        // renders it (an outline clip is the GPU's only).
        val picture = ImageView(ctx.context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = GONE
        }
        val avatar = FrameLayout(ctx.context).apply {
            background = avatarBg
            addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            addView(picture, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val badgeIcon = MdiIconView(ctx.context)
        val badgeOvalBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ctx.theme.primaryColor)
        }
        // `badge_text`: ha-tile-badge's `<span>` instead of the icon, 0.8rem bold on a 16 px line, in the badge's
        // white (`--tile-badge-icon-color`).
        val badgeText = TextView(ctx.context).apply {
            val size = ctx.scaledSp(12.8f)
            textSize = size
            setTextColor(Color.WHITE)
            cssTypeface = VitroFonts.typeface(ctx.context, 700, size)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            visibility = GONE
        }
        val badge = FrameLayout(ctx.context).apply {
            background = badgeOvalBg
            visibility = GONE
            clipChildren = false
            addView(badgeIcon, LayoutParams(ctx.px(12f), ctx.px(12f), Gravity.CENTER))
            addView(badgeText, LayoutParams(WRAP_CONTENT, ctx.px(16f), Gravity.CENTER))
        }
        val avatarFrame = FrameLayout(ctx.context).apply {
            clipChildren = false
            clipToPadding = false
            addView(avatar, LayoutParams(shapeSize, shapeSize, Gravity.CENTER))
            // ha-tile-badge: top right of the shape, hanging over its edge.
            addView(badge, LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.TOP or Gravity.END).apply {
                topMargin = ctx.px(3f)
                rightMargin = ctx.px(3f)
            })
        }
        val dp = ctx.dp
        fun infoStyle(size: Float, weight: Int, lh: Float, ls: Float) = MdStyle().apply {
            fontSize = size; fontWeight = weight; lineHeight = lh; letterSpacing = ls; color = primaryText
        }
        // `fixed-info-height`: the primary sits on a 16 px line, centered in a 32 px box.
        val primary = MarkdownRenderer.cssLine(ctx.context, dp, "", infoStyle(14f, 500, if (fixedInfo) 16f else 22.4f, 0.1f)).apply {
            ellipsize = TextUtils.TruncateAt.END
        }
        val secondary = MarkdownRenderer.cssLine(ctx.context, dp, "", infoStyle(12f, 400, 14.4f, 0.4f)).apply {
            maxLines = if (multiline) Int.MAX_VALUE else 1
            ellipsize = if (multiline) null else TextUtils.TruncateAt.END
        }
        if (vertical) {
            primary.gravity = Gravity.CENTER_HORIZONTAL
            secondary.gravity = Gravity.CENTER_HORIZONTAL
            primary.textAlignment = TEXT_ALIGNMENT_CENTER
            secondary.textAlignment = TEXT_ALIGNMENT_CENTER
        }
        // A vertical card's height is its content's: GeckoView stacks the 22.4 and 14.4 px lines at their fractional
        // tops (55.2 device px at 1.5x), where each TextView's own box rounds up (56) ([CssLinesColumn]).
        val labels = (if (vertical && !fixedInfo && !multiline) CssLinesColumn(ctx.context).apply {
            line(primary, 22.4f * dp)
            line(secondary, 14.4f * dp)
        } else LinearLayout(ctx.context)).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.START
            if (fixedInfo) {
                addView(FrameLayout(ctx.context).apply {
                    addView(primary, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
                }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(32f)).apply { bottomMargin = ctx.px(2f) })
            } else {
                addView(primary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            addView(secondary, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val gap = ctx.px(4f)
        val row = LinearLayout(ctx.context).apply {
            orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (vertical) Gravity.CENTER_HORIZONTAL or Gravity.TOP else Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            // HA's tile content: vertical is a centered column with 10 / 8 px padding and 2 px gaps.
            if (vertical) setPadding(ctx.px(8f), ctx.px(10f), ctx.px(8f), ctx.px(10f)) else setPadding(gap, 0, ctx.px(10f), 0)
            minimumHeight = ctx.px(56f)
            addView(avatarFrame, LinearLayout.LayoutParams(shapeBox, shapeBox).apply {
                when {
                    fixedInfo -> bottomMargin = ctx.px(2f)
                    // ha-tile-icon's 6 px padding is taken back by a -6 px margin: the column lays out the 36 px
                    // shape, then the content's 10 px gap.
                    vertical -> { topMargin = -ctx.px(6f); bottomMargin = ctx.px(10f - 6f) }
                    else -> marginEnd = gap
                }
            })
            addView(labels, LinearLayout.LayoutParams(if (vertical) MATCH_PARENT else 0, WRAP_CONTENT, if (vertical) 0f else 1f))
            // HA's vertical tile draws its info 6 px into the icon's 48 px box (measured in HA's DOM: the info
            // starts 44 px under the icon box's top while the column is centered as if it didn't).
            if (fixedInfo) labels.translationY = -6f * ctx.dp
        }
        // `features`: HA's own card features under the content (or the first beside it, `features_position: inline`,
        // never on a vertical card), for the card's `entity`, in its color ([buildFeatures], [featureColor]).
        val hasFeatures = (raw.optJSONArray("features")?.length() ?: 0) > 0
        var inlineFeature = false
        val features = if (!hasFeatures) null else buildFeatures(row, config.entity, ctx.px(10f), vertical) {
            // `.container.horizontal .features-inline`: the content gives up its end padding to the feature beside it.
            inlineFeature = true
            row.setPaddingRelative(row.paddingStart, 0, 0, 0)
            (labels.layoutParams as LinearLayout.LayoutParams).marginEnd = ctx.px(10f)
        }
        // Mushroom 5's horizontal content (`.content`, min-height 56 px) starts at the card's padding: card-mod padding
        // moves it, it doesn't shrink it (HA's DOM: `padding: 8px` puts it 8 px lower and lets it run 8 px past the
        // bottom). A 56 px card with that padding has 40 px inside, so the height is set, not left to the content.
        val fixedHeight = !vertical && !multiline && features == null
        // The container runs into the card's bottom padding: drawn there, as HA's overflow shows it.
        if (fixedHeight) clipToPadding = false
        if (features != null) {
            // `.row { flex: 1 }` over the features: the content takes the height they leave, centered in it.
            addView(features.rootCol, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            addView(row, LayoutParams(MATCH_PARENT, if (fixedHeight) ctx.px(56f) else WRAP_CONTENT, if (fixedHeight) Gravity.TOP else Gravity.CENTER_VERTICAL))
        }
        mushroom = MushroomTemplateViews(row, avatar, icon, picture, badge, badgeIcon, primary, secondary)
        if (interactiveIcon) {
            avatar.isClickable = true
            avatar.setOnClickListener { if (iconAction.action != "none") ctx.performAction(iconAction, config.entity) }
            avatar.bindHoldAction(ctx, iconHold, config.entity)
            avatar.bindDoubleTapAction(ctx, iconDoubleTap, config.entity)
            // Named for TalkBack like the tile's icon: "Toggle AC" for Mushroom's default toggle, else the card's name.
            VitroAccess.role(avatar, A11yRole.BUTTON, name = {
                val n = primary.text?.toString()?.takeIf { it.isNotBlank() }
                    ?: config.entity?.let { ctx.store[it]?.displayName ?: it }
                when {
                    iconAction.action == "toggle" && n != null -> "Toggle $n"
                    n != null -> n
                    // No name to give it: what it does ("Navigate", "Perform action").
                    else -> iconAction.action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
                }
            })
        }

        val entityId = config.entity
        // Mushroom 5's setConfig: `tap_action` more-info with an entity, and no hold action (a long press is the tap).
        val tapAction = ActionConfig.parse(raw.optJSONObject("tap_action"), if (entityId != null) "more-info" else "none")
        /** What a tap does, as a name ("Navigate"), for a card with no text and no entity. */
        val tapActionLabel = tapAction.action.replace('-', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }
        val holdAction = ActionConfig.parse(raw.optJSONObject("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(raw)
        // `_hasCardAction`: without one the background has no button role and its ripple is off.
        val cardAction = tapAction.action != "none" || holdAction.action != "none" || doubleTap != null
        isClickable = cardAction
        if (cardAction) {
            setOnClickListener { ctx.performAction(tapAction, entityId) }
            applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        }
        bindHoldAction(holdAction, entityId)
        bindDoubleTapAction(doubleTap, entityId)

        var iconName = ""
        var iconColor: Int? = null
        var pictureUrl = ""
        /**
         * The card's `picture` as rendered. HA keeps `ha-tile-icon` (and its badge and icon action) for any truthy
         * picture, even one that fails to load, so the icon box follows this, not [pictureUrl], which a failed load
         * clears so the next delivery asks again.
         */
        var pictureValue = ""
        /** The picture of [pictureUrl] has loaded: until then (or when it fails) the icon shows. */
        var pictureLoaded = false
        var badgeIconName = ""
        var badgeTextValue = ""
        var badgeColorValue: Int? = null
        /**
         * template-card.ts's render: the row only with an icon, a picture or text (`icon || picture || primary ||
         * secondary`), and, on a vertical card in a fixed info height, the info's 6 px pull into the icon's box only
         * when there is one. Unnamed text (no primary or secondary) leaves a clickable card nothing to read: it's
         * named after its entity, or what a tap does, for TalkBack.
         */
        fun refreshContent() {
            val noIcon = iconName.isBlank() && pictureValue.isBlank()
            val noText = primary.text.isNullOrBlank() && secondary.text.isNullOrBlank()
            // With an inline feature the row stays: it holds the feature beside the (empty) content.
            mushroom?.row?.visibility = if (noIcon && noText && !inlineFeature) GONE else VISIBLE
            // `.container.feature-only`: no content, the features at the bottom with `--ha-space-3` all around.
            if (features != null && !inlineFeature) {
                features.rootCol.gravity = if (noIcon && noText) Gravity.BOTTOM else Gravity.NO_GRAVITY
                features.rootCol.setPadding(0, if (noIcon && noText) ctx.px(12f) else 0, 0, features.rootCol.paddingBottom)
            }
            if (fixedInfo) labels.translationY = if (noIcon) 0f else -6f * ctx.dp
            contentDescription = if (!noText || !isClickable) null
                else config.entity?.let { ctx.store[it]?.displayName ?: it } ?: tapActionLabel
        }
        fun refreshAvatar() {
            // template-card.ts renders `ha-tile-icon` only for `icon || picture`: with neither, no shape at all.
            val noIcon = iconName.isBlank() && pictureValue.isBlank()
            avatarFrame.visibility = if (noIcon) GONE else VISIBLE
            refreshContent()
            // The content's own `padding: 0 10px`: the icon box's 6 px (taken back by its -6 px margin) sits in it, so
            // without the icon the text starts at 10 px.
            mushroom?.row?.let { r -> if (!vertical) r.setPaddingRelative(if (noIcon) ctx.px(10f) else gap, 0, if (inlineFeature) 0 else ctx.px(10f), 0) }
            val showPicture = pictureUrl.isNotBlank() && pictureLoaded
            picture.visibility = if (showPicture) VISIBLE else GONE
            icon.visibility = if (showPicture) GONE else VISIBLE
            // getWeatherSvgIcon: an icon `weather-<condition>` draws Mushroom's weather picture, 36 px, with no shape
            // (`ha-tile-icon.weather`: `--tile-icon-opacity: 0`, square corners).
            val weather = iconName.trim().takeIf { it.startsWith("weather-") }?.removePrefix("weather-")
                ?.takeIf { it in MUSHROOM_WEATHER_SVGS }
                ?.let { HaWeatherSvg.forCondition(it, night = true, vars = ctx.theme.vars, mushroom = true) }
            (icon.layoutParams as? LayoutParams)?.let { lp ->
                val size = ctx.px(if (weather != null) 36f else 24f)
                if (lp.width != size) { lp.width = size; lp.height = size; icon.layoutParams = lp }
            }
            avatar.background = if (showPicture) null else avatarBg
            val tint = iconColor ?: ctx.theme.stateInactiveColor
            // HA's tile icon only draws its tinted shape when the icon is interactive.
            avatarBg.setColor(if (interactiveIcon && weather == null) withAlpha(tint, 0.2f) else Color.TRANSPARENT)
            if (iconName.isNotBlank() && weather == null) icon.setIcon(iconName.trim(), tint)
            // No icon of its own (a picture still loading): nothing in the shape, not the last glyph. A name with no
            // `prefix:` (`weather-foo` outside Mushroom's pictures) is one ha-icon draws nothing for either.
            if ((iconName.isBlank() || (weather == null && ':' !in iconName)) && !showPicture) icon.visibility = INVISIBLE
            // After setIcon, which drops a picture.
            icon.picture = weather
            mushroom?.iconColor = tint
            // `--tile-color`, which the features take as their `--feature-color`: the color, else the inactive color.
            if (templateTileColor != iconColor) {
                templateTileColor = iconColor
                features?.let { f -> bindFeatures(f, config.entity?.let { ctx.store[it] }) }
            }
        }
        fun refreshBadge() {
            // `badgeIcon || badgeText`: the text, when there is one, in the icon's place.
            badge.visibility = if (badgeIconName.isBlank() && badgeTextValue.isEmpty()) GONE else VISIBLE
            badgeText.text = badgeTextValue
            badgeText.visibility = if (badgeTextValue.isEmpty()) GONE else VISIBLE
            badgeIcon.visibility = if (badgeTextValue.isEmpty()) VISIBLE else GONE
            // `--tile-badge-background-color: var(--badge-color, var(--secondary-text-color))`.
            val bg = badgeColorValue ?: ctx.theme.secondaryTextColor
            badgeOvalBg.setColor(bg)
            badgeIcon.setIcon(badgeIconName.trim().ifBlank { "mdi:home" }, Color.WHITE)
            mushroom?.badgeColor = bg
        }

        fun bindTpl(key: String, fallback: String, apply: (String) -> Unit) {
            // Mushroom's `this._config[key] ?? ""`: a missing key or a JSON null is "" (org.json would say "null").
            val tpl = if (raw.isNull(key)) fallback else raw.optString(key, fallback)
            if (isTemplate(tpl)) {
                // Mushroom's variables: `user`, `area` and `config` too, when the template uses them.
                val area = if (raw.isNull("area")) null else raw.opt("area")?.toString()
                val user = ctx.haUser().optString("name", "")
                val sent = withTemplateCardVariables(tpl, entityId, area, user, templateCardConfigVariable(raw))
                renewing { ctx.subscribeTemplate(sent) { rendered -> ctx.main.post { apply(rendered.trim()) } } }
            } else {
                apply(tpl)
            }
        }
        fun TextView.setLine(v: String) {
            val old = text as? android.text.Spanned
            val span = old?.getSpans(0, old.length, CssLineBoxSpan::class.java)?.firstOrNull()
            val sb = android.text.SpannableStringBuilder(v)
            if (span != null) sb.setSpan(span, 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            text = sb
            visibility = if (v.isEmpty()) GONE else VISIBLE
        }
        // template-card.ts reads `primary` alone: a `name` is not its text.
        bindTpl("primary", "") { v -> primary.setLine(v); refreshContent() }
        bindTpl("secondary", "") { v -> secondary.setLine(v); refreshContent() }
        bindTpl("icon", config.icon ?: "") { v -> iconName = v; refreshAvatar() }
        // migrateTemplateCardConfig: `icon_color` is the old name of `color`, which wins when both are set.
        bindTpl(if (raw.has("color") || !raw.has("icon_color")) "color" else "icon_color", "") { v ->
            // template-card.ts's computeCssColor: a theme color name is the theme's `--<name>-color`, anything else a CSS color.
            iconColor = templateCssColor(v); refreshAvatar()
        }
        bindTpl("picture", "") { v ->
            val valueChanged = v != pictureValue
            pictureValue = v
            if (v == pictureUrl) {
                // Same URL, but after a failed load `pictureUrl` is blank while the value wasn't: a value that now
                // goes blank still drops the icon box, as Mushroom does as soon as `picture` is empty.
                if (valueChanged) refreshAvatar()
                return@bindTpl
            }
            // A new picture: the old one goes at once, and the icon shows until this one loads (or if it fails).
            pictureUrl = v
            pictureLoaded = false
            picture.setImageDrawable(null)
            refreshAvatar()
            if (v.isNotBlank()) ctx.loadImage(v, this) { bmp ->
                if (pictureUrl != v) return@loadImage
                if (bmp != null) {
                    picture.setImageDrawable(CircleCropDrawable(bmp))
                    pictureLoaded = true
                    refreshAvatar()
                } else {
                    // Failed: the icon stays, and the next delivery of the same picture asks again.
                    pictureUrl = ""
                }
            }
        }
        bindTpl("badge_icon", "") { v -> badgeIconName = v; refreshBadge() }
        bindTpl("badge_text", "") { v -> badgeTextValue = v; refreshBadge() }
        bindTpl("badge_color", "") { v -> badgeColorValue = templateCssColor(v); refreshBadge() }
        refreshAvatar()
        refreshBadge()
        // The entity stays warm for tap actions, and the features follow it.
        entityId?.let { eid -> observe(eid) { s -> features?.let { bindFeatures(it, s) } } }
        if (entityId == null) features?.let { bindFeatures(it, null) }
    }

    /**
     * Mushroom's `computeCssColor` (`ha/common/color/compute-color.ts`), as the template card reads `color` and
     * `badge_color`: a theme color name (`red`, `primary`, `disabled`, ...) is the theme's `--<name>-color`, so a theme
     * that redefines it wins; anything else is a CSS color. Blank or unreadable: null (the card's default).
     */
    private fun templateCssColor(v: String): Int? =
        v.trim().takeIf { it.isNotEmpty() && it != "none" }?.let { HaStateColor.cssColor(ctx, it) ?: MushroomColors.parse(it, ctx.theme) }

    /** True when the HA this card shows is [year].[month] or later (or doesn't say: the current one). */
    private fun haAtLeast(year: Int, month: Int): Boolean = HaRelease.atLeast(ctx.haConfig(), year, month)

    private fun renderState(s: EntityState?) {
        // HA's tile names an entity on a device "<device> <entity>" (the device alone for its main entity).
        titleView.setTextIfChanged(config.name(s) ?: config.entity?.let(HaDisplay::deviceEntityName) ?: s?.friendlyName ?: config.entity.orEmpty())
        // `name: ""` (or `[]`): ha-tile-info's empty primary (Mushroom's state-info `.primary`) is an element with no
        // text and no height, so the state sits alone in the middle; a fixed info height still reserves the primary's
        // 32 px.
        if (config.type != MUSHROOM_TEMPLATE) titleView.visibility = if (titleView.text.isNotEmpty()) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        val hideState = config.raw.optBoolean("hide_state", false)
        // A fixed info height keeps the empty secondary in the layout (0 px tall, its 2 px gap): see [buildTile].
        stateView.visibility = if (!hideState) VISIBLE else if (fixedInfoTitle) INVISIBLE else GONE
        when {
            // HA's <state-display>: the `state_content` parts (or the domain's own), joined by " · ". A relative time
            // ("In 3 hours") or a running timer is drawn again each second, while on screen.
            isTile && s != null -> ctx.showRelativeOr(
                stateView, s,
                HaStateDisplay.of(s, HaStateDisplay.contentOf(config.raw.opt("state_content")), ctx.now(), ctx.haConfig()).text,
                tileStateTicking,
            )
            // Mushroom's cards write HA's formatEntityState ("On") with their own percentages, and a timestamp
            // sensor's, a scene's or a button's state relative.
            config.type.startsWith("custom:mushroom-") ->
                ctx.showRelativeOr(stateView, s, s?.let { mushroomStateLine(config.type, it) } ?: "…", TimestampText.MUSHROOM)
            else -> stateView.setTextIfChanged(s?.formattedState() ?: "…")
        }
        if (isTile) renderPicture(s)
        updateBadge(s, active = s?.isActive == true)
        // The icon's own action, named for TalkBack as hui-tile-card's _computeIconLabel names it: "Toggle Desk lamp",
        // "Press Doorbell" or "Activate Movie night" for a toggle, else the name.
        if (iconInteractive) iconWrap.contentDescription = if (iconToggles) iconToggleLabel(titleView.text) else titleView.text
    }

    internal val isPulsing: Boolean get() = pulsing

    /**
     * hui-tile-card's `ha-tile-icon[data-domain="alarm_control_panel"][data-state="pending" | "arming" | "triggered"]`
     * and `[data-domain="lock"][data-state="jammed"]`: `animation: pulse 1s infinite`, the icon and its badge fading
     * out and back in each second. HA keeps it under reduced motion too (only the timer's blink has a reduced-motion rule).
     */
    private fun updatePulse(s: EntityState?) {
        val want = s != null && ((s.domain == "alarm_control_panel" && s.state in PULSE_ALARM_STATES) ||
            (s.domain == "lock" && s.state == "jammed"))
        if (want == pulsing) return
        pulsing = want
        syncPulse()
    }

    /** The pulse runs only while it's drawn: attached, shown (not a hidden cached view) and not culled. */
    private fun syncPulse() {
        if (pulsing && isAttachedToWindow && isShown && !culled) startPulse() else stopPulse()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (pulsing || pulseAnimator != null) syncPulse()
    }

    override fun onCulledChanged(culled: Boolean) {
        super.onCulledChanged(culled)
        if (pulsing || pulseAnimator != null) syncPulse()
    }

    private fun startPulse() {
        if (!pulsing || pulseAnimator != null || !isAttachedToWindow) return
        val frame = iconFrame ?: return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            interpolator = android.view.animation.LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { frame.alpha = pulseAlpha(it.animatedValue as Float) }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        iconFrame?.alpha = 1f
    }

    /**
     * `ha-tile-icon.timer-finished { animation: timer-finished-pulse 0.5s ease-in-out 2 }` with `50% { --tile-icon-color:
     * var(--error-color) }`. `--tile-icon-color` isn't a registered property, so it doesn't blend: it flips halfway
     * through each half of the keyframes, which ease-in-out leaves at 125 ms and 375 ms of each 500 ms run. The icon and
     * its shape are in the error color for those 250 ms, twice. Reduced motion (`--ha-animation-duration-none`) and an
     * animator scale of 0 skip it.
     */
    private fun blinkTimerFinished() {
        if (!isAttachedToWindow) return
        blinksStarted++
        timerBlink?.cancel()
        val error = ThemeResolver.parseColor(ctx.theme.vars["error-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
            ?: 0xFFDB4437.toInt()
        var showingError = false
        timerBlink = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val on = it.animatedFraction < 1f && timerBlinkShowsError((it.animatedValue as Float) * 1000f)
                if (on == showingError) return@addUpdateListener
                showingError = on
                paintTileIcon(if (on) error else null)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (showingError) paintTileIcon(null)
                    showingError = false
                    if (timerBlink === animation) timerBlink = null
                }
            })
            start()
        }
    }

    /** The tile icon and its shape in [color] for the timer's blink, or back in `--tile-color` (null). */
    internal fun paintTileIcon(color: Int?) {
        blinkColor = color
        val c = color ?: badgeColor ?: config.entity?.let { tileColor(ctx.store[it]) } ?: return
        iconBadge.tintColor = c
        if (iconWrap.background === badgeOval) badgeOval.setColor(withAlpha(c, 0.2f))
    }

    /** The timer's blink color while it shows ([paintTileIcon]): the icon's own tint and its fade wait until it's over. */
    private var blinkColor: Int? = null

    /** The icon's tint and its shape's, unless the timer's blink holds them ([blinkColor]). */
    private fun tintIcon(color: Int, shape: Boolean) {
        if (blinkColor != null) return
        iconBadge.tintColor = color
        if (shape) badgeOval.setColor(withAlpha(color, 0.2f))
    }

    /** hui-tile-card's `_computeIconLabel` for an icon whose action is `toggle`. */
    private fun iconToggleLabel(name: CharSequence): String {
        // Formatted once per name: a render that keeps the name keeps the label.
        val n = name.toString()
        iconLabelCache?.let { (forName, label) -> if (forName == n && iconLabelStrings == HaText.version) return label }
        return iconToggleLabelOf(n).also { iconLabelCache = n to it; iconLabelStrings = HaText.version }
    }

    private var iconLabelCache: Pair<String, String>? = null
    private var iconLabelStrings = -1L

    private fun iconToggleLabelOf(name: String): String {
        if (!isTile) return "Toggle $name"
        val key = when (config.entity?.substringBefore('.')) {
            "button", "input_button" -> "ui.card.tile.icon_press"
            "scene" -> "ui.card.tile.icon_activate"
            else -> "ui.card.tile.icon_toggle"
        }
        return HaText.ui(key, "name" to name).ifEmpty { "Toggle $name" }
    }

    /**
     * Mushroom's `renderNotFound` (`utils/base-card.ts`): its usual card with a disabled `mdi:help` shape, an
     * `mdi:exclamation-thick` badge on `--rgb-danger`, the entity id as the primary line and "Entity not found" (Mushroom's
     * English; its other languages aren't bundled) as the secondary.
     */
    private fun setMushroomActions(on: Boolean) {
        if (on == mushroomActionsOn) return
        mushroomActionsOn = on
        if (on) {
            builtActions?.invoke()
        } else {
            isClickable = false
            isLongClickable = false
            foreground = null
            iconWrap.isClickable = false
            iconWrap.isLongClickable = false
            iconWrap.foreground = null
        }
    }

    private fun renderMushroomNotFound(entityId: String) {
        titleView.setTextIfChanged(entityId)
        titleView.visibility = VISIBLE
        stateView.visibility = VISIBLE
        stateView.setTextIfChanged("Entity not found")
        val inset = ctx.px(6f)
        iconWrap.setPadding(inset, inset, inset, inset)
        iconBadge.setIcon("mdi:help", iconBadge.tintColor)
        tintBadge(mushroomDisabled)
        val badge = badge()
        badge.visibility = VISIBLE
        tileBadgeFill.setColor(mushroomDanger)
        tileBadgeIcon?.let { it.visibility = VISIBLE; it.setIcon("mdi:exclamation-thick", Color.WHITE) }
    }

    /** This view draws HA's `tile` card (not a Mushroom card drawn with the tile's parts). */
    private val isTile: Boolean get() = config.type == "tile"

    /** The features take the card's color (`--feature-color: var(--tile-color)`): the tile's and the template card's. */
    private val tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

    /** The Mushroom template card's `--tile-color`: its `color` as rendered, else `--state-inactive-color` ([buildMushroomTemplate]). */
    private var templateTileColor: Int? = null

    /** `--feature-color`: the tile's [tileColor], or the template card's own color. */
    private fun featureColor(s: EntityState?): Int =
        if (config.type == MUSHROOM_TEMPLATE) templateTileColor ?: ctx.theme.stateInactiveColor else tileColor(s)

    /**
     * HA's `--tile-color` (`hui-tile-card`'s `_computeStateColor`, then its CSS defaults): the card's `color` while the
     * entity is active (`--state-inactive-color` otherwise); none for a person or device tracker (their badge has it);
     * a light's own color, lifted for contrast; else the state color, and `--state-icon-color` or
     * `--state-inactive-color` for a domain without one.
     */
    internal fun tileColor(s: EntityState?): Int {
        if (s == null) return ctx.theme.stateInactiveColor
        val active = HaStateActive.of(s)
        val fallback = if (active) ctx.theme.stateIconColor else ctx.theme.stateInactiveColor
        config.raw.optString("color", "").takeIf { it.isNotEmpty() }?.let { c ->
            return if (active) HaStateColor.cssColor(ctx, c) ?: fallback else fallback
        }
        if (s.domain == "person" || s.domain == "device_tracker") return fallback
        if (s.domain == "light") {
            val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
            if (rgb != null && rgb.size >= 3) return contrastLightColor(rgb[0], rgb[1], rgb[2])
        }
        return HaStateColor.of(ctx, s) ?: fallback
    }

    /**
     * HA's `renderTileBadge`: an orange `!` while unavailable; a person's or device tracker's zone (its icon, `mdi:home`
     * or `mdi:home-export-outline`) on its state color; a climate's or humidifier's current action on the color of
     * the mode it runs in. Nothing for an unknown state or any other domain.
     */
    private fun renderTileBadge(s: EntityState?) {
        fun show(icon: String?, color: Int?) {
            val badge = badge()
            badge.visibility = VISIBLE
            tileBadgeFill.setColor(color ?: ctx.theme.primaryColor)
            val glyph = tileBadgeIcon!!
            if (icon != null) { glyph.visibility = VISIBLE; glyph.setIcon(icon, Color.WHITE) }
            else glyph.visibility = INVISIBLE
        }
        unavailableBadge?.contentDescription = null
        when {
            s == null || s.state == "unknown" -> unavailableBadge?.visibility = GONE
            // A Mushroom card drawn with the tile's parts takes Mushroom's own badge (`renderBadge`): `?` on --rgb-warning.
            s.state == "unavailable" && !isTile -> show(MUSHROOM_UNAVAILABLE_BADGE, mushroomWarning)
            s.state == "unavailable" -> show("mdi:exclamation-thick", HaStateColor.property(ctx, "orange-color") ?: 0xFFFF9800.toInt())
            !isTile -> unavailableBadge?.visibility = GONE
            s.domain == "person" || s.domain == "device_tracker" -> {
                followZones(s)
                val zone = if (s.state == "home" || s.state == "not_home") null else zoneOf(s)
                val icon = (zone?.attributes?.get("icon") as? String)?.takeIf { it.isNotEmpty() }
                    ?: if (s.state == "not_home") "mdi:home-export-outline" else "mdi:home"
                show(icon, HaStateColor.of(ctx, s))
            }
            s.domain == "climate" || s.domain == "humidifier" -> {
                val attribute = if (s.domain == "climate") "hvac_action" else "action"
                val action = s.attributes[attribute] as? String
                if (action.isNullOrEmpty() || action == "off") { unavailableBadge?.visibility = GONE; return }
                val mode = (if (s.domain == "climate") CLIMATE_ACTION_MODE else HUMIDIFIER_ACTION_MODE)[action]
                // No mode for the action: HA's `stateColorCss(stateObj, undefined)` is the entity's own state color.
                show(HaDisplay.attributeIcon(s, attribute, action, HaRelease.is202612(ctx.haConfig())), HaStateColor.of(ctx, s, mode ?: s.state))
                // role="img", named by the action ("Heating").
                badge().contentDescription = HaDisplay.attributeLabel(s, attribute, action, HaRelease.is202612(ctx.haConfig())) ?: action
            }
            else -> unavailableBadge?.visibility = GONE
        }
    }

    /**
     * A person's or device tracker's badge reads its zone's state (`getZone`): the tile follows the zones it may be
     * in, its `in_zones` and the registry's zones, each asked of HA on its own ([VitroCardContext.watchEntity]), never
     * every entity. A zone's change draws the badge again.
     */
    private fun followZones(s: EntityState) {
        val ids = ((s.attributes["in_zones"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()) +
            HaDisplay.registry.keys.filter { it.startsWith("zone.") }
        for (id in ids) {
            if (!followedZones.add(id)) continue
            ctx.watchEntity(id)
            observe(id) { _ -> config.entity?.let { e -> ctx.store[e] }?.let { renderTileBadge(it) } }
        }
    }

    /** HA's person badge `getZone`: the zone whose tracker state (its name; "home" for zone.home) is the person's. */
    private fun zoneOf(s: EntityState): EntityState? {
        val ids = ((s.attributes["in_zones"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()) +
            ctx.store.all().keys.filter { it.startsWith("zone.") }.sorted()
        return ids.asSequence().mapNotNull { ctx.store[it] }.firstOrNull { z ->
            s.state == (if (z.entityId == "zone.home") "home" else z.friendlyName)
        }
    }

    /**
     * `show_entity_picture`: HA's `getTileImageUrl` (`entity_picture_local`, else `entity_picture`; a camera's at 80 px)
     * in a 36 px box with HA's picture corners (`--ha-border-radius-lg`; square for an update, 4 px for a media
     * player), with no tinted shape. The icon stays until the picture has loaded, or when there is none.
     */
    private fun renderPicture(s: EntityState?) {
        val raw = if (config.raw.optBoolean("show_entity_picture", false) && s != null) {
            ((s.attributes["entity_picture_local"] as? String)?.takeIf { it.isNotEmpty() } ?: s.entityPicture)
        } else null
        val url = raw?.let { if (s?.domain == "camera") cameraUrl(it, 80) else it }
        if (url == pictureUrl) return
        pictureUrl = url
        pictureView?.setImageDrawable(null)
        showPicture(false)
        if (url == null) return
        ctx.loadImage(url, this) { bmp ->
            if (pictureUrl != url) return@loadImage
            // A failed load (HA's image server down) isn't remembered: the next draw with this picture asks again.
            if (bmp == null) { pictureUrl = null; return@loadImage }
            val radius = when (s?.domain) {
                "update" -> 0f
                "media_player" -> 4f
                else -> 12f
            } * ctx.dp
            picture().setImageDrawable(RoundedCoverDrawable(bmp, radius))
            showPicture(true)
        }
    }

    /**
     * The picture over the icon: the glyph and its tinted shape go (HA's `.container.background` only without an
     * image), but the icon's box stays to take its own actions; the picture takes no touches of its own.
     */
    private fun showPicture(on: Boolean) {
        pictureShown = on
        if (on) picture().visibility = VISIBLE else pictureView?.visibility = GONE
        iconBadge.visibility = if (on) INVISIBLE else VISIBLE
        if (on) {
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
        }
    }

    private var pictureShown = false

    /** Not on screen yet since it was built: the first attach finds the state `init` just drew. */
    private var attachedBefore = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPulse()
        val first = !attachedBefore
        attachedBefore = true
        // The first time, only a line that counts on its own ("5 minutes ago") is drawn again, at the time it shows.
        if (first && !TimestampText.isTicking(stateView)) return
        // Back on screen: the state line catches up and ticks again.
        if (mushroom == null) config.entity?.let { id -> ctx.store[id]?.let { guarded("tick") { renderState(it) } } }
    }

    /**
     * HA's `hui-tile-card`: toggleable and stateful domains get a 36 dp badge tinted at 20% (amber when active,
     * grey when inactive); plain `sensor`, `weather`, `text` and `select` tiles draw a bare 24 dp icon in the
     * steel-blue `--state-icon-color`, with no circle.
     */
    private fun updateBadge(s: EntityState?, active: Boolean) {
        val domain = s?.domain ?: config.entity?.substringBefore('.').orEmpty()
        val iconName = MdiIcons.resolveIconName(config.icon, s)
        if (isTile && s != null) {
            // ha-tile-icon: a 24 px glyph in the 36 px shape, in `--tile-color`; the shape (`.container.background`)
            // only when the icon acts and shows no picture. An unavailable entity keeps it, in the unavailable color:
            // ha-tile-icon's `interactive` follows the config alone (hasTileIconAction), not the state.
            val inset = ctx.px(6f)
            iconWrap.setPadding(inset, inset, inset, inset)
            val color = tileColor(s)
            iconBadge.setIcon(iconName, iconBadge.tintColor)
            if (!iconInteractive || pictureShown) {
                badgeAnimator?.cancel()
                badgeAnimator = null
                badgeColor = null
                iconWrap.background = null
                tintIcon(color, shape = false)
                return
            }
            tintBadge(color)
            return
        }
        if (config.type.startsWith("custom:mushroom-") && config.type != MUSHROOM_TEMPLATE) {
            // Mushroom's shape always shows, in its own colors (not HA's tile colors).
            val inset = ctx.px(6f)
            iconWrap.setPadding(inset, inset, inset, inset)
            iconBadge.setIcon(iconName, iconBadge.tintColor)
            tintBadge(mushroomIconColor(config.type, config.raw, s, ctx.theme) ?: mushroomDisabled)
            return
        }
        if (domain in BARE_ICON_DOMAINS) {
            val bare = ctx.px(6f)
            iconWrap.setPadding(bare, bare, bare, bare)
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
            iconBadge.setIcon(iconName, ctx.theme.stateIconColor)
            return
        }
        // ha-tile-icon: a 24 px glyph in the 36 px shape.
        val inset = ctx.px(6f)
        iconWrap.setPadding(inset, inset, inset, inset)
        val color = when {
            domain == "lock" && s?.state == "locked" -> LOCKED_GREEN
            domain == "lock" && (s?.state == "unlocked" || s?.state == "open") -> UNLOCKED_RED
            // HA colors a tile only for its state-colored domains; the rest keep --state-icon-color.
            // --state-unavailable-color: the theme's disabled text color.
            s?.state == "unavailable" -> ctx.theme.disabledTextColor
            domain !in STATE_COLORED_DOMAINS -> ctx.theme.stateIconColor
            active -> s?.lightTintColor() ?: ctx.theme.activeColor(domain)
            config.type.startsWith("custom:mushroom-") -> mushroomDisabled
            else -> ctx.theme.stateInactiveColor
        }
        iconBadge.setIcon(iconName, iconBadge.tintColor)
        // No tinted shape while the icon has no action, or the entity is unavailable (HA disables the icon).
        if (!iconInteractive || s?.state == "unavailable") {
            badgeAnimator?.cancel()
            badgeAnimator = null
            badgeColor = null
            iconWrap.background = null
            iconBadge.tintColor = color
            return
        }
        tintBadge(color)
    }

    /**
     * Tints the badge icon and its 20% oval, cross-fading over 180 ms on screen (`hui-tile-card`'s
     * `transition: color 180ms, background-color 180ms`) and snapping before the card is attached.
     */
    private fun tintBadge(color: Int) {
        iconWrap.background = badgeOval
        val from = badgeColor
        if (from == color && badgeAnimator == null) return
        badgeAnimator?.cancel()
        badgeAnimator = null
        badgeColor = color
        if (from == null || !isAttachedToWindow) {
            tintIcon(color, shape = true)
            return
        }
        val start = iconBadge.tintColor
        badgeAnimator = HaMotion.run(this, BADGE_FADE_MS) { t ->
            tintIcon(HaMotion.lerpColor(start, color, t), shape = true)
        }?.apply {
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (badgeAnimator === animation) badgeAnimator = null
                }
            })
        }
    }

    override fun onDetachedFromWindow() {
        // Off screen the pulse stops (the icon shown whole) and starts again on attach; a blink just ends.
        pulseAnimator?.cancel()
        pulseAnimator = null
        iconFrame?.alpha = 1f
        timerBlink?.cancel()
        badgeAnimator?.cancel()
        badgeAnimator = null
        badgeColor?.let { c ->
            iconBadge.tintColor = c
            badgeOval.setColor(withAlpha(c, 0.2f))
        }
        super.onDetachedFromWindow()
    }

    /** HA's select dropdown: a popup with every option; picking one calls `select.select_option`. */
    private fun showSelectMenu(anchor: View, entityId: String) {
        val opts = (ctx.store[entityId]?.attributes?.get("options") as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
        if (opts.isEmpty()) return
        val menu = PopupMenu(ctx.context, anchor)
        opts.forEachIndexed { i, opt -> menu.menu.add(0, i, i, opt) }
        menu.setOnMenuItemClickListener { item ->
            val opt = opts.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
            // `input_select.select_option` for an input_select, `select.select_option` for a select, as HA's feature does.
            ctx.callService(entityId.substringBefore('.'), "select_option", JSONObject().put("entity_id", entityId).put("option", opt), null)
            true
        }
        menu.show()
    }

    /** The views of a Mushroom template tile, for live updates and tests. */
    internal class MushroomTemplateViews(
        val row: LinearLayout,
        val avatar: FrameLayout,
        val icon: MdiIconView,
        val picture: ImageView,
        val badge: FrameLayout,
        val badgeIcon: MdiIconView,
        val primary: TextView,
        val secondary: TextView,
    ) {
        var iconColor: Int = 0
        var badgeColor: Int = 0
    }

    /** What [buildFeatures] made: the card's column, and the features [bindFeatures] keeps current itself. */
    private class TileFeatureViews(
        val rootCol: LinearLayout,
        val brightnessSlider: HaHorizontalSliderView?,
        val selectBox: TextView?,
        val selectArrow: MdiIconView?,
    )

    companion object {
        const val MUSHROOM_TEMPLATE = "custom:mushroom-template-card"

        /** Mushroom's `weatherSVGs` (`utils/icons/weather-icon.ts`): the conditions an icon `weather-<name>` draws. */
        private val MUSHROOM_WEATHER_SVGS = setOf(
            "clear-night", "cloudy", "fog", "lightning", "lightning-rainy", "partlycloudy", "pouring", "rainy", "hail",
            "snowy", "snowy-rainy", "sunny", "windy", "windy-variant",
        )

        /** The domains whose entity's icon Mushroom's template card toggles by default (its `_e` and buttons). */
        private val MUSHROOM_TOGGLE_DOMAINS = setOf(
            "fan", "input_boolean", "light", "switch", "group", "automation", "humidifier", "valve", "button", "input_button", "scene",
        )

        /** Mushroom 5's template card: `icon_tap_action` defaults to `toggle` for [MUSHROOM_TOGGLE_DOMAINS], else none. */
        internal fun mushroomIconDefault(entity: String?): String =
            if (entity != null && entity.substringBefore('.') in MUSHROOM_TOGGLE_DOMAINS) "toggle" else "none"
        private val BARE_ICON_DOMAINS = setOf("sensor", "weather", "text", "select")
        /** HA's `STATE_COLORED_DOMAIN`: the domains whose tiles take a state color. */
        private val STATE_COLORED_DOMAINS = setOf(
            "alarm_control_panel", "alert", "automation", "binary_sensor", "calendar", "camera", "climate", "cover",
            "device_tracker", "fan", "group", "humidifier", "input_boolean", "lawn_mower", "light", "lock",
            "media_player", "person", "plant", "remote", "schedule", "script", "siren", "sun", "switch", "timer",
            "timer_list", "update", "vacuum", "valve", "water_heater", "weather",
        )
        /**
         * The toggle feature's knob icon: hui-toggle-card-feature's `DOMAIN_ICONS` (a siren, a light and a fan have their
         * own), `mdi:power` / `mdi:power-off` for the rest of its domains. A lock, cover or valve (not HA's feature's
         * domains) keeps the domain's icon.
         */
        internal fun toggleFeatureIcon(domain: String, on: Boolean, st: EntityState?): String = when (domain) {
            "siren" -> if (on) "mdi:volume-high" else "mdi:volume-off"
            "light" -> if (on) "mdi:lightbulb-on" else "mdi:lightbulb-off"
            "fan" -> if (on) "mdi:fan" else "mdi:fan-off"
            "lock", "cover", "valve" -> HaDisplay.domainIcon(EntityState(st?.entityId ?: "$domain.x", if (on) "on" else "off",
                st?.attributes?.filterKeys { it == "device_class" } ?: emptyMap())) ?: toggleIcon(domain, on)
            else -> if (on) "mdi:power" else "mdi:power-off"
        }

        /** The knob's icon for a domain without HA's icon data (a lock's padlock): [toggleFeatureIcon]'s fallback. */
        fun toggleIcon(domain: String, on: Boolean): String = when (domain) {
            "siren" -> if (on) "mdi:volume-high" else "mdi:volume-off"
            "light" -> if (on) "mdi:lightbulb-on" else "mdi:lightbulb-off"
            "fan" -> if (on) "mdi:fan" else "mdi:fan-off"
            "lock" -> if (on) "mdi:lock-open-variant" else "mdi:lock"
            else -> if (on) "mdi:power" else "mdi:power-off"
        }

        /** CSS's `ease-in-out`. */
        private val EASE_IN_OUT = PathInterpolator(0.42f, 0f, 0.58f, 1f)

        /** How recent a timer's finish must be for its tile to blink when it draws it ([blinkTimerFinished]). */
        private const val TIMER_BLINK_FRESH_MS = 1500L

        /** CSS's `ease`, each half of `pulse` runs on. */
        private val CSS_EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)

        /** `@keyframes pulse { 0% { opacity: 1 } 50% { opacity: 0 } 100% { opacity: 1 } }` at [t] (0..1 of the second). */
        internal fun pulseAlpha(t: Float): Float =
            if (t < 0.5f) 1f - CSS_EASE.getInterpolation(t * 2f) else CSS_EASE.getInterpolation((t - 0.5f) * 2f)

        /**
         * `timer-finished-pulse` (0.5 s ease-in-out, twice) [ms] after it starts: the unregistered `--tile-icon-color`
         * flips halfway through each half, which ease-in-out leaves at 125 and 375 ms of each run.
         */
        internal fun timerBlinkShowsError(ms: Float): Boolean = ms >= 0f && ms < 1000f && (ms % 500f).let { it >= 125f && it < 375f }

        /** The alarm states whose tile icon pulses (hui-tile-card's styles). */
        private val PULSE_ALARM_STATES = setOf("pending", "arming", "triggered")

        /** HA's `timerJustFinished` (`data/timer.ts`). */
        internal fun timerJustFinished(old: EntityState?, s: EntityState): Boolean =
            old != null && old.state != "idle" && s.state == "idle" && s.attributes["last_transition"] == "finished"

        /** HA's `CLIMATE_HVAC_ACTION_TO_MODE`. */
        private val CLIMATE_ACTION_MODE = mapOf(
            "cooling" to "cool", "defrosting" to "heat", "drying" to "dry", "fan" to "fan_only", "heating" to "heat",
            "idle" to "off", "off" to "off", "preheating" to "heat",
        )

        /** HA's `HUMIDIFIER_ACTION_MODE`. */
        private val HUMIDIFIER_ACTION_MODE = mapOf("drying" to "on", "humidifying" to "on", "idle" to "off", "off" to "off")

        /**
         * `hui-tile-card`'s light color: the light's `rgb_color` with a pale one lifted for contrast (HSV saturation
         * under 0.1 drawn at value 225, under 0.4 raised to 0.4), as `rgb2hex(hsv2rgb(...))` rounds it.
         */
        internal fun contrastLightColor(r: Double, g: Double, b: Double): Int {
            val v = maxOf(r, g, b)
            val c = v - minOf(r, g, b)
            val h0 = if (c == 0.0) 0.0 else when (v) { r -> (g - b) / c; g -> 2 + (b - r) / c; else -> 4 + (r - g) / c }
            val h = 60 * (if (h0 < 0) h0 + 6 else h0)
            var sat = if (v == 0.0) 0.0 else c / v
            var value = v
            if (sat < 0.4) { if (sat < 0.1) value = 225.0 else sat = 0.4 }
            fun f(n: Int): Double {
                val k = (n + h / 60) % 6
                return value - value * sat * maxOf(minOf(k, 4 - k, 1.0), 0.0)
            }
            fun ch(x: Double) = Math.round(x.coerceIn(0.0, 255.0)).toInt()
            return dev.glassworks.engine.vitro.data.LightColor.pack(ch(f(5)), ch(f(3)), ch(f(1)))
        }

        /** HA's `cameraUrlWithWidthHeight`: the size appended to the proxy URL's query (it always has a token). */
        private fun cameraUrl(url: String, width: Int): String = "$url&width=$width&height=$width"

        /** `CoverEntityFeature` and `FanEntityFeature` bits the features read. */
        private const val COVER_OPEN = 1
        private const val COVER_CLOSE = 2
        private const val COVER_STOP = 8
        private const val FAN_SET_SPEED = 1

        /** View tag prefix naming the feature type a feature view was built for. */
        private const val FEATURE_TAG = "tile-feature:"

        /** HA's `DOMAINS_TOGGLE`: the domains whose tile icon toggles by default (not covers or locks). */
        private val ICON_TOGGLE_DOMAINS = ActionConfig.DOMAINS_TOGGLE

        /** Domains whose tile icon presses by default (`toggle` on them presses / activates). */
        private val PRESS_DOMAINS = setOf("button", "input_button", "scene")
        const val LOCKED_GREEN = 0xFF4CAF50.toInt()
        const val UNLOCKED_RED = 0xFFF44336.toInt()
        /** HA's default `--warning-color`. */
        const val WARNING_ORANGE = 0xFFFFA600.toInt()
        private const val SEGMENT_LIGHT = 0xFFF0F0F0.toInt()
        private const val SEGMENT_DARK = 0xFF2A2A2A.toInt()
        private const val HVAC_HEAT = 0xFFFF6F22.toInt()
        private const val HVAC_COOL = 0xFF2196F3.toInt()
        private const val HVAC_OFF = 0xFF757575.toInt()
        private const val HVAC_DRY = 0xFFEFBD07.toInt()
        private val DEFAULT_HVAC_MODES = listOf("off", "heat", "cool")
        private val TOGGLE_FEATURE_DOMAINS = setOf(
            "light", "switch", "fan", "input_boolean", "automation", "siren", "humidifier", "climate",
            "media_player", "remote", "water_heater", "script",
        )
        private const val MAX_FAVORITES = 8
        private val FAVORITE_KEYS = listOf("rgb_color", "rgbw_color", "rgbww_color", "hs_color", "xy_color", "color_temp_kelvin")

        /** HA's six default favorite hues, as `rgb_color`. */
        private val DEFAULT_RGB_FAVORITES = listOf(
            Triple(127, 172, 255), Triple(215, 150, 255), Triple(255, 158, 243),
            Triple(255, 110, 84), Triple(255, 202, 84), Triple(184, 255, 84),
        )

        /** HA's vacuum commands, in its order: icon and label. */
        private val VACUUM_COMMANDS = linkedMapOf(
            "start_pause" to ("mdi:play" to "Start"),
            "stop" to ("mdi:stop" to "Stop"),
            "clean_spot" to ("mdi:target-variant" to "Clean spot"),
            "locate" to ("mdi:map-marker" to "Locate"),
            "return_home" to ("mdi:home-map-marker" to "Return home"),
        )
        private val VACUUM_FALLBACK_ICONS = mapOf("clean_spot" to "mdi:robot-vacuum", "locate" to "mdi:bell", "return_home" to "mdi:home")
        private const val BADGE_FADE_MS = 180L

        /** The 10 dp rounded fill under HA 2026's tile features (dropdowns, cover buttons). */
        /** HA's feature controls' fill: `--disabled-color` (#464646 dark, #bdbdbd light) at 20%, 12 px corners. */
        fun featureFill(ctx: VitroCardContext) = GradientDrawable().apply {
            cornerRadius = 12f * ctx.dp
            val base = ThemeResolver.parseColor(ctx.theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })
                ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()
            setColor(withAlpha(base, 0.2f))
        }
    }
}

/**
 * A canvas slider TalkBack and keys reach (API 23 and up). What it tells them and how keys move it is
 * [dev.glassworks.engine.vitro.ui.AdjustableAccess], as for More Info's sliders.
 */
internal object SliderAccess {
    fun install(view: View) {
        view.isFocusable = true
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
}

/**
 * Rounded horizontal slider matching HA 2026's inline `hui-light-brightness-card-feature`:
 * a 42 dp rounded track tinted at 20%, solid filled progress from the left, and a crisp white vertical
 * drag bar inset from the right edge of the fill.
 */
internal class HaHorizontalSliderView(
    private val ctx: VitroCardContext,
    private var accentColor: Int,
    /**
     * HA's `ha-control-slider` geometry, as the tile features draw it: a 12 px track, the value bar a full-width
     * 8 px-rounded rectangle slid so its end sits at `v·W`, or with [showHandle] at `v·S + 2m + 4` (`m` = thickness / 8,
     * `S` = width - 2m - 4), and a 4 px white handle `m` inside that end at half the height. Off, Mushroom's and older
     * sliders keep the plain fill.
     */
    private val haGeometry: Boolean = false,
    private val onCommit: (Float) -> Unit,
) : View(ctx.context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val clipPath = Path()
    private val bounds = RectF()
    private val handleRect = RectF()
    private var fraction = 0f
    private var active = false

    /**
     * Mushroom's `mushroom-slider`: a 12 px radius, the fill from the left with no indicator (Mushroom shows one only
     * with `showIndicator`, its color-temperature control).
     */
    var mushroom: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * A Mushroom gradient track (the color-temperature and color controls): drawn across the whole slider, with a
     * white indicator at the value instead of a fill. Null: the plain fill.
     */
    var trackGradient: IntArray? = null
        set(v) { field = v; gradientShader = null; invalidate() }
    private var gradientShader: android.graphics.Shader? = null
    private var gradientWidth = 0f

    /**
     * Mushroom's tilt slider (`mushroom-cover-tilt-position-control`): no fill, the track striped from the right in
     * its 20% color (24 stripes, each wider than the last), and `.slider-track-indicator` at the value. Disabled (an
     * unavailable cover), Mushroom's `.inactive` drops the stripes.
     */
    var tiltStripes: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** The indicator's white pill, with its shadow layer where one draws ([drawMushroomIndicator]). */
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** `show-handle`: the bar keeps room for the handle at 0 (HA's brightness feature while the light is on). */
    var showHandle: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The track's color while off: `--state-inactive-color`, or the unavailable color. */
    var inactiveColor: Int = ctx.theme.stateInactiveColor
        set(v) { if (field != v) { field = v; invalidate() } }
    private var dragging = false

    /** Where the fill is heading: the last value set or dragged to, even while it is still animating there. */
    private var targetFraction = 0f
    private var targetColor = accentColor
    private var fractionAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null

    /** The level (0..1) the slider shows, or is animating to. */
    val value: Float get() = targetFraction

    /** Re-tints the fill, e.g. when a light's RGB color or color temperature changes; cross-fades over 180 ms. */
    fun setAccentColor(color: Int) {
        if (color == targetColor) return
        targetColor = color
        colorAnimator?.cancel()
        val from = accentColor
        colorAnimator = HaMotion.run(this, COLOR_MS) { t ->
            accentColor = HaMotion.lerpColor(from, color, t)
            invalidate()
        }
    }

    /** The latest value bound from Home Assistant, kept during a drag so a cancelled one goes back to it. */
    private var boundFraction = 0f
    private var boundActive = false

    /** Moves the fill to [value]: animated over 160 ms on screen, snapped before attach. Held back mid-drag. */
    fun setValue(value: Float, active: Boolean) {
        boundFraction = value.coerceIn(0f, 1f)
        boundActive = active
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        val clamped = value.coerceIn(0f, 1f)
        if (clamped == targetFraction && active == this.active) return
        this.active = active
        if (clamped == targetFraction) {
            invalidate()
            return
        }
        targetFraction = clamped
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        fractionAnimator?.cancel()
        val from = fraction
        fractionAnimator = HaMotion.run(this, VALUE_MS) { t ->
            fraction = HaMotion.lerp(from, clamped, t)
            invalidate()
        }
    }

    private fun dragTo(x: Float, w: Float) {
        fractionAnimator?.cancel()
        fractionAnimator = null
        fraction = (x / w).coerceIn(0f, 1f)
        targetFraction = fraction
        active = fraction > 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        fractionAnimator?.cancel()
        fractionAnimator = null
        colorAnimator?.cancel()
        colorAnimator = null
        fraction = targetFraction
        accentColor = targetColor
        super.onDetachedFromWindow()
    }

    init {
        SliderAccess.install(this)
    }

    /**
     * TalkBack and keys: a 0–100 % slider, as HA's `ha-control-slider` is. A key edit is sent when its key comes up, as
     * a drag is when it's let go (HA's `keyup`); TalkBack's steps are sent at once.
     */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { 0 }, max = { 100 }, step = { 1 },
        value = { Math.round(targetFraction * 100f) },
        preview = { v ->
            fractionAnimator?.cancel()
            fractionAnimator = null
            fraction = v / 100f
            targetFraction = fraction
            active = v > 0
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v -> onCommit(v / 100f) },
        // A cancelled key or focus gone mid-edit: back to HA's value, nothing sent.
        restore = { setValue(boundFraction, boundActive) },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        access.perform(action, arguments) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    /**
     * Disabled mid-drag (the entity went unavailable): the drag ends as a cancel does, sending nothing, so the value
     * Home Assistant reports later is shown again. Android keeps a custom view's drag state when it's disabled.
     */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled && dragging) {
            dragging = false
            parent?.requestDisallowInterceptTouchEvent(false)
            setValue(boundFraction, boundActive)
            invalidate()
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Disabled (an unavailable entity): no drag and nothing sent.
        if (!isEnabled) return false
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                dragTo(event.x, w)
                return true
            }
            // Only a live drag moves or sends: one cancelled meanwhile (the entity went unavailable, then came back
            // while the finger stayed down) ignores the rest of its touch stream until a fresh press.
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                dragTo(event.x, w)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                dragTo(event.x, w)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onCommit(fraction)
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // Nothing was sent: drop the preview and show the value Home Assistant reported.
                setValue(boundFraction, boundActive)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = (if (haGeometry || mushroom) 12f else 10f) * ctx.dp
        bounds.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bounds, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        // ha-control-slider: the track is the slider's color at 20%; off, that's the state's inactive color.
        trackPaint.color = CardSurface.withAlpha(if (active) accentColor else inactiveColor, 0.20f)
        canvas.drawRect(bounds, trackPaint)
        if (haGeometry) {
            if (active) {
                val m = h / 8f
                val hs = 4f * ctx.dp
                val v = fraction.coerceIn(0f, 1f)
                val end = if (showHandle) v * (w - 2f * m - hs) + 2f * m + hs else v * w
                fillPaint.color = accentColor
                val br = 8f * ctx.dp
                canvas.drawRoundRect(end - w, 0f, end, h, br, br, fillPaint)
                handleRect.set(end - m - hs, h / 4f, end - m, h * 3f / 4f)
                canvas.drawRoundRect(handleRect, hs, hs, handlePaint)
            }
            canvas.restore()
            return
        }
        val fillW = (w * fraction).coerceIn(0f, w)
        val gradient = trackGradient
        if (mushroom && tiltStripes) {
            val color = if (active) accentColor else inactiveColor
            if (isEnabled) drawTiltStripes(canvas, w, h, color)
            drawMushroomIndicator(canvas, w, h, color)
        } else if (mushroom && gradient != null) {
            if (gradientShader == null || gradientWidth != w) {
                gradientShader = android.graphics.LinearGradient(0f, 0f, w, 0f, gradient, null, android.graphics.Shader.TileMode.CLAMP)
                gradientWidth = w
            }
            fillPaint.shader = gradientShader
            canvas.drawRect(bounds, fillPaint)
            fillPaint.shader = null
            if (active) {
                // .slider-track-indicator: a 4 px white bar at the value, half the height.
                val iw = 4f * ctx.dp
                val x = (w * fraction).coerceIn(iw, w - iw)
                handleRect.set(x - iw / 2f, h / 4f, x + iw / 2f, h * 3f / 4f)
                canvas.drawRoundRect(handleRect, iw / 2f, iw / 2f, handlePaint)
            }
        } else if (mushroom) {
            // .slider-track-active: the color itself (the inactive one while off) over the 20% track.
            fillPaint.color = if (active) accentColor else inactiveColor
            if (fillW > 0f) canvas.drawRect(0f, 0f, fillW, h, fillPaint)
        } else if (fillW > 0f) {
            fillPaint.color = accentColor
            canvas.drawRect(0f, 0f, fillW, h, fillPaint)
            val barW = 3.5f * ctx.dp
            val barH = (h * 0.48f).coerceAtLeast(10f * ctx.dp)
            val barRight = (fillW - 8f * ctx.dp).coerceAtLeast(barW + 2f * ctx.dp)
            handleRect.set(barRight - barW, (h - barH) / 2f, barRight, (h + barH) / 2f)
            canvas.drawRoundRect(handleRect, barW / 2f, barW / 2f, handlePaint)
        }
        canvas.restore()
    }

    /**
     * The tilt control's `--gradient`: `-webkit-linear-gradient(right, …)` (it starts at the right edge) with Mushroom's
     * 24 hard stripes of `--slider-bg-color`, the i-th from `i/24` to `i/24 + i/24² · 0.8 + 0.2/24` of the width.
     */
    private fun drawTiltStripes(canvas: Canvas, w: Float, h: Float, color: Int) {
        stripePaint.color = CardSurface.withAlpha(color, 0.20f)
        for (i in 0 until TILT_STRIPES) {
            val from = i.toFloat() / TILT_STRIPES
            val to = from + i / (TILT_STRIPES.toFloat() * TILT_STRIPES) * (1f - TILT_STRIPE_MIN) + TILT_STRIPE_MIN / TILT_STRIPES
            canvas.drawRect(w * (1f - to), 0f, w * (1f - from), h, stripePaint)
        }
    }

    /**
     * mushroom-slider's `.slider-track-indicator`: a 10 px white pill the height of the slider at `value · (W - 10 px)`,
     * 3 px corners and a `0 1px 3px rgba(0,0,0,.12)` shadow, with a 2 x 20 px bar of the main color centered in it.
     */
    private fun drawMushroomIndicator(canvas: Canvas, w: Float, h: Float, color: Int) {
        val iw = 10f * ctx.dp
        val left = fraction.coerceIn(0f, 1f) * (w - iw).coerceAtLeast(0f)
        handleRect.set(left, 0f, left + iw, h)
        val r = 3f * ctx.dp
        // The box shadow: a blurred shadow layer (a 3 px CSS blur) where the canvas draws one (a hardware canvas from
        // API 28, any software one), else a 1 px band under the pill.
        if (dev.glassworks.platform.Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated) {
            pillPaint.setShadowLayer(1.73f * ctx.dp, 0f, 1f * ctx.dp, SHADOW)
        } else {
            pillPaint.clearShadowLayer()
            stripePaint.color = SHADOW
            canvas.drawRoundRect(handleRect.left, handleRect.top + ctx.dp, handleRect.right, handleRect.bottom + ctx.dp, r, r, stripePaint)
        }
        canvas.drawRoundRect(handleRect, r, r, pillPaint)
        val bw = 2f * ctx.dp
        val bh = (20f * ctx.dp).coerceAtMost(h)
        val cx = handleRect.centerX()
        fillPaint.color = color
        canvas.drawRoundRect(cx - bw / 2f, (h - bh) / 2f, cx + bw / 2f, (h + bh) / 2f, bw / 2f, bw / 2f, fillPaint)
    }

    private companion object {
        const val VALUE_MS = 160L
        const val COLOR_MS = 180L
        const val TILT_STRIPES = 24
        const val TILT_STRIPE_MIN = 0.2f
        /** `rgba(0, 0, 0, 0.12)`. */
        const val SHADOW = 0x1F000000
    }
}

/**
 * HA 2026's inline `light-color-temp` tile feature: a 10 dp rounded warm-to-cool Kelvin gradient
 * (#FF9329 → #FFFDF7 → #A6C8FF) with a white vertical handle; releasing calls back with the picked Kelvin.
 */
internal class HaColorTempBarView(
    private val ctx: VitroCardContext,
    private val onCommit: (Int) -> Unit,
) : View(ctx.context) {
    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val handleShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x33000000
    }
    private val bounds = RectF()
    private val handleRect = RectF()
    private var shaderWidth = -1f
    private var minK = DEFAULT_MIN_K
    private var maxK = DEFAULT_MAX_K
    private var fraction = 0.5f
    private var hasValue = false
    private var dragging = false

    /** What HA last reported (kept during a drag, which ignores it): a cancelled drag goes back to it. */
    private var reported: (() -> Unit)? = null

    fun bind(minKelvin: Int, maxKelvin: Int, kelvin: Int?, on: Boolean) {
        val apply = {
            val before = if (hasValue) kelvinAt(fraction) else null
            minK = minKelvin
            maxK = maxKelvin.coerceAtLeast(minKelvin + 1)
            hasValue = on && kelvin != null
            if (kelvin != null) fraction = ((kelvin - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            alpha = if (on) 1f else 0.5f
            invalidate()
            // A new value from HA: TalkBack reads it, as it would a SeekBar's.
            if (hasValue && kelvinAt(fraction) != before) dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        }
        reported = apply
        // A drag or a key edit keeps what it shows until it ends, but takes HA's new limits: a key edit keeps its
        // Kelvin (within them), a drag its place on the bar. The release sends a value inside the limits HA has now.
        if (dragging || access.editing) {
            val k = kelvinAt(fraction)
            minK = minKelvin
            maxK = maxKelvin.coerceAtLeast(minKelvin + 1)
            if (access.editing) fraction = ((k - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            invalidate()
        } else {
            apply()
        }
    }

    private fun kelvinAt(frac: Float): Int = (minK + frac * (maxK - minK)).roundToInt().coerceIn(minK, maxK)

    init {
        SliderAccess.install(this)
    }

    /**
     * TalkBack and keys: the color temperature in Kelvin, an arrow a hundredth of the range (as More Info's). A key
     * edit is sent when its key comes up, as a drag is when it's let go; TalkBack's steps are sent at once.
     */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { minK }, max = { maxK }, step = { maxOf(1, (maxK - minK) / 100) },
        value = { kelvinAt(fraction) },
        preview = { k ->
            hasValue = true
            fraction = ((k - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { k -> onCommit(k) },
        // A cancelled key or focus gone mid-edit: back to what HA reported, nothing sent.
        restore = { reported?.invoke() ?: invalidate() },
        valueText = { k -> "$k K" },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        access.perform(action, arguments) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                hasValue = true
                fraction = (event.x / w).coerceIn(0f, 1f)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                fraction = (event.x / w).coerceIn(0f, 1f)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onCommit(kelvinAt(fraction))
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // Nothing was sent: back to the value (and handle) HA reported, as HaHorizontalSliderView does.
                reported?.invoke() ?: invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (w != shaderWidth) {
            shaderWidth = w
            gradientPaint.shader = android.graphics.LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(WARM, MID, COOL), floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        val r = 10f * ctx.dp
        bounds.set(0f, 0f, w, h)
        canvas.drawRoundRect(bounds, r, r, gradientPaint)
        if (!hasValue) return
        val barW = 4f * ctx.dp
        val barH = (h * 0.56f).coerceAtLeast(12f * ctx.dp)
        // At most half the width: on a tile narrower than two insets the range would run backwards (and throw).
        val inset = minOf(8f * ctx.dp, w / 2f)
        val cx = (inset + fraction * (w - 2f * inset)).coerceIn(inset, w - inset)
        handleRect.set(cx - barW / 2f - 1f * ctx.dp, (h - barH) / 2f - 1f * ctx.dp, cx + barW / 2f + 1f * ctx.dp, (h + barH) / 2f + 1f * ctx.dp)
        canvas.drawRoundRect(handleRect, barW, barW, handleShadow)
        handleRect.set(cx - barW / 2f, (h - barH) / 2f, cx + barW / 2f, (h + barH) / 2f)
        canvas.drawRoundRect(handleRect, barW / 2f, barW / 2f, handlePaint)
    }

    companion object {
        const val DEFAULT_MIN_K = 2000
        const val DEFAULT_MAX_K = 6500
        private const val WARM = 0xFFFF9329.toInt()
        private const val MID = 0xFFFFFDF7.toInt()
        private const val COOL = 0xFFA6C8FF.toInt()
    }
}

/**
 * `ha-switch` as `ha-entity-toggle` sizes it (frontend 20261028.5, the webawesome switch): a 38 x 20 track with a
 * 1 px border and a 14 px thumb, `(38 - 20) / 2` px either side of center. Its colors are `ha-switch.ts`'s, each
 * `--ha-switch-*` variable first, then the `--ha-color-*` token it falls back to (a theme can set either), then HA's own
 * value for the mode:
 *
 * | Part | Off | On |
 * |---|---|---|
 * | Track | `fill-disabled-quiet-resting` (neutral 95 light, 10 dark) | `fill-primary-normal-resting` (primary 90, 10) |
 * | Border | `border-neutral-normal` (neutral 60, 50) | `border-primary-loud` (primary 40) |
 * | Thumb | `on-neutral-normal` (neutral 40, 60) | `on-primary-normal` (primary 40, 60) |
 *
 * The thumb casts `--ha-box-shadow-s`. Before, the switch drew `--primary-color` for the thumb and border and an 18 %
 * wash of it for the track, which on the device run's toggle rows was a darker thumb on a lighter track than HA's.
 */
internal class HaSwitchView(private val ctx: VitroCardContext) : View(ctx.context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    /**
     * The track's 1 css px border, which Gecko floors to whole device px (1 at 1.5): a crisp 1 px ring, not the 1.5 px
     * one that blends into the next row (device run, d-masonry-home: web 158 and 187 solid, Vitro 158 and half of 159).
     * Painted as a filled ring: a stroke of 1 px is a hairline to Skia, which leaves a tenth of it in the next row.
     */
    private val borderPx = kotlin.math.floor(ctx.dp).coerceAtLeast(1f)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = android.graphics.Path()
    private val innerRect = RectF()
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private var on = false

    /** 0 = off, 1 = on; animated between them as `ha-switch` slides its thumb. */
    private var progress = 0f
    private var animator: ValueAnimator? = null

    val isOn: Boolean get() = on

    init {
        // A switch is always a control: focusable from the start, so one built disabled (an unavailable entity) still
        // takes keyboard focus once it's enabled, when no layout pass runs VitroAccess's defaults again.
        isFocusable = true
    }

    /** ha-switch disabled (an unavailable entity): the control at `--ha-switch-disabled-opacity`, 0.3. */
    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else DISABLED_OPACITY
    }

    /** `ha-switch`: a switch for TalkBack, checked while on. */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = on
    }

    /** Slides to [value] over 180 ms on screen; snaps on the first bind before the row is attached. */
    fun setOn(value: Boolean) {
        if (value == on) return
        on = value
        animator?.cancel()
        val from = progress
        val to = if (value) 1f else 0f
        animator = HaMotion.run(this, SLIDE_MS) { t ->
            progress = HaMotion.lerp(from, to, t)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        progress = if (on) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // ha-switch: a 38 x 20 track with a 1 px border and a 14 px thumb 3 px in (measured).
        setMeasuredDimension(ctx.px(38f), ctx.px(20f))
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val dark = ctx.theme.dark
        val p = progress
        val c = colors()
        fill.color = HaMotion.lerpColor(c.offTrack, c.onTrack, p)
        stroke.color = HaMotion.lerpColor(c.offBorder, c.onBorder, p)
        thumb.color = HaMotion.lerpColor(c.offThumb, c.onThumb, p)
        // `background-clip: border-box`: the fill runs under the border, which is the ring between the two rounded rects.
        rect.set(0f, 0f, w, h)
        val radius = h / 2f
        canvas.drawRoundRect(rect, radius, radius, fill)
        innerRect.set(borderPx, borderPx, w - borderPx, h - borderPx)
        ring.rewind()
        ring.fillType = android.graphics.Path.FillType.EVEN_ODD
        ring.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW)
        ring.addRoundRect(innerRect, radius - borderPx, radius - borderPx, android.graphics.Path.Direction.CW)
        canvas.drawPath(ring, stroke)
        val thumbR = ctx.dp * 7f
        // The thumb's box, which Gecko snaps to whole device px as it settles (half up: 4.5 to 5, 31.5 to 32 at 1.5), so
        // its edge is crisp where a centered circle blends half a pixel into the next row and column. Mid-slide it
        // moves by fractions, as the transform it animates does.
        val room = (h - 2f * thumbR) / 2f
        val left = HaMotion.lerp(room, w - room - 2f * thumbR, p)
        val top = room
        val snapped = p <= 0f || p >= 1f
        val cx = (if (snapped) floor(left + 0.5f) else left) + thumbR
        val cy = (if (snapped) floor(top + 0.5f) else top) + thumbR
        // `--ha-box-shadow-s`: `0 1px 2px` and `0 1px 3px` of black (0.4 and 0.5 dark, 0.08 and 0.12 light) under the
        // thumb, each a disc blurred by a Gaussian of half its blur length: at distance d from the disc's center the
        // shadow's alpha is `alpha x Phi((R - d) / sigma)` (the normal distribution's CDF). That is a radial gradient
        // with a stop every half sigma, which draws on every canvas (a blur mask filter isn't drawn by Android 8's
        // hardware canvas). Checked against the device run's strip (2026-12-02): below the thumb the track's green
        // channel 46 reads 22, 28 and 35 in the three rows under it, and the model gives 21, 28 and 35.
        // The stops depend on the layer and the theme only, so a slide's frames (each a new place for the thumb) make
        // only the gradient again, at its new center.
        if (stopsDark != dark) {
            stopsDark = dark
            val layers = if (dark) SHADOW_DARK else SHADOW_LIGHT
            for (i in layers.indices) {
                val (colors, positions) = shadowStops(thumbR, layers[i].first / 2f * ctx.dp, layers[i].second)
                stopColors[i] = colors
                stopPositions[i] = positions
                shadowKeys[i] = Float.NaN
            }
            stopsMade++
        }
        val layers = if (dark) SHADOW_DARK else SHADOW_LIGHT
        for (i in layers.indices) {
            val sigma = layers[i].first / 2f * ctx.dp
            val outer = thumbR + SHADOW_SIGMAS * sigma
            val key = cx * 31f + cy * 7f + (if (dark) 0.5f else 0f)
            if (shadowKeys[i] != key) {
                shadowKeys[i] = key
                shadows[i].shader = android.graphics.RadialGradient(
                    cx, cy + ctx.dp, outer, stopColors[i]!!, stopPositions[i], android.graphics.Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy + ctx.dp, outer, shadows[i])
        }
        canvas.drawCircle(cx, cy, thumbR, thumb)
    }

    private val shadows = Array(2) { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    private val shadowKeys = FloatArray(2) { Float.NaN }

    /** Each shadow layer's gradient stops ([shadowStops]) for the theme [stopsDark] says, made once per theme. */
    private val stopColors = arrayOfNulls<IntArray>(2)
    private val stopPositions = arrayOfNulls<FloatArray>(2)
    private var stopsDark: Boolean? = null

    /** How many times the shadow's stops were made (tests: once per theme, not per frame). */
    internal var stopsMade = 0
        private set

    private class Colors(
        val offTrack: Int, val offBorder: Int, val offThumb: Int,
        val onTrack: Int, val onBorder: Int, val onThumb: Int,
    )

    private var colorsFor: dev.glassworks.engine.vitro.theme.ResolvedTheme? = null
    private var colorsCache: Colors? = null

    /** The six colors for the card's theme, read once per theme. */
    private fun colors(): Colors {
        val theme = ctx.theme
        colorsCache?.takeIf { colorsFor === theme }?.let { return it }
        val dark = theme.dark
        fun pick(switchVar: String, token: String, light: Int, darkColor: Int): Int =
            varColor(switchVar) ?: varColor(token) ?: if (dark) darkColor else light
        return Colors(
            offTrack = pick("ha-switch-background-color", "ha-color-fill-disabled-quiet-resting", NEUTRAL_95, NEUTRAL_10),
            offBorder = pick("ha-switch-border-color", "ha-color-border-neutral-normal", NEUTRAL_60, NEUTRAL_50),
            offThumb = pick("ha-switch-thumb-background-color", "ha-color-on-neutral-normal", NEUTRAL_40, NEUTRAL_60),
            onTrack = pick("ha-switch-checked-background-color", "ha-color-fill-primary-normal-resting", PRIMARY_90, PRIMARY_10),
            onBorder = pick("ha-switch-checked-border-color", "ha-color-border-primary-loud", PRIMARY_40, PRIMARY_40),
            onThumb = pick("ha-switch-checked-thumb-background-color", "ha-color-on-primary-normal", PRIMARY_40, PRIMARY_60),
        ).also { colorsCache = it; colorsFor = theme }
    }

    private fun varColor(name: String): Int? {
        val vars = ctx.theme.vars
        val raw = vars[name] ?: return null
        return ThemeResolver.parseColor(ThemeResolver.resolveValue(raw, vars, 0))
    }

    private companion object {
        // HA's core color tokens (`color/core.globals.ts`).
        const val NEUTRAL_10 = 0xFF202020.toInt()
        const val NEUTRAL_40 = 0xFF5E5E5E.toInt()
        const val NEUTRAL_50 = 0xFF7A7A7A.toInt()
        const val NEUTRAL_60 = 0xFF989898.toInt()
        const val NEUTRAL_95 = 0xFFF3F3F3.toInt()
        const val PRIMARY_10 = 0xFF002E3E.toInt()
        const val PRIMARY_40 = 0xFF009AC7.toInt()
        const val PRIMARY_60 = 0xFF37C8FD.toInt()
        const val PRIMARY_90 = 0xFFDFF3FC.toInt()
        val SHADOW_DARK = listOf(2f to 0.4f, 3f to 0.5f)
        val SHADOW_LIGHT = listOf(2f to 0.08f, 3f to 0.12f)
        const val SLIDE_MS = 180L
        const val DISABLED_OPACITY = 0.3f

        /** A blurred shadow is drawn out to this many standard deviations past the thumb's edge (the tail beyond is 0.1%). */
        const val SHADOW_SIGMAS = 3f

        /**
         * The radial gradient of a disc of radius [radius] blurred by a Gaussian of [sigma] (both px) at [alpha]: a stop
         * every half sigma from 3 sigma inside the edge to 3 sigma outside it, each `alpha x Phi((radius - d) / sigma)`.
         * The colors are black with that alpha, the positions shares of the gradient's outer radius
         * (`radius + SHADOW_SIGMAS x sigma`). Where the inside would reach the center, the first stop is the center.
         */
        internal fun shadowStops(radius: Float, sigma: Float, alpha: Float): Pair<IntArray, FloatArray> {
            val outer = radius + SHADOW_SIGMAS * sigma
            val colors = ArrayList<Int>()
            val positions = ArrayList<Float>()
            var t = -SHADOW_SIGMAS
            while (t <= SHADOW_SIGMAS + 1e-4f) {
                val d = radius + t * sigma
                if (d >= 0f) {
                    val share = (d / outer).coerceIn(0f, 1f)
                    // The first stop sits at the center when the blur reaches it, with the alpha it has there.
                    if (positions.isEmpty() && share > 0f) { colors += alphaBlack(alpha * normalCdf(-t)); positions += 0f }
                    colors += alphaBlack(alpha * normalCdf(-t))
                    positions += share
                }
                t += 0.5f
            }
            // The last stop is exactly the outer edge, fully clear.
            colors[colors.size - 1] = android.graphics.Color.TRANSPARENT
            positions[positions.size - 1] = 1f
            return colors.toIntArray() to positions.toFloatArray()
        }

        private fun alphaBlack(a: Float): Int = android.graphics.Color.argb((a * 255f).roundToInt().coerceIn(0, 255), 0, 0, 0)

        /** The standard normal distribution's CDF (Abramowitz and Stegun 7.1.26, error under 1.5e-7). */
        internal fun normalCdf(z: Float): Float {
            val x = abs(z) / 1.4142135f
            val t = 1f / (1f + 0.3275911f * x)
            val poly = ((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f
            val erf = 1f - poly * t * kotlin.math.exp(-x * x)
            return if (z >= 0f) 0.5f * (1f + erf) else 0.5f * (1f - erf)
        }
    }
}

/**
 * Native HA `entities` card with live rows and interactive switches, matching `hui-entities-card`: no dividers
 * between rows, but `divider` and `section` special rows, `secondary_info` under the name and inline
 * open / stop / close buttons on cover rows.
 */
class EntitiesCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    init {
        // A section in system traces (Perfetto): what one entities card costs to build, rows and first renders included.
        android.os.Trace.beginSection("Vitro entities card: ${config.raw.optJSONArray("entities")?.length() ?: 0} rows")
        try {
            build(config)
        } finally {
            android.os.Trace.endSection()
        }
    }

    private fun build(config: CardConfig) {
        // hui-entities-card: a 20 / 16 / 24 header (24 px title) whose content is pulled up 8 px, then 40 px rows
        // 8 px apart in a `0 16px 16px` box (16 px all round without a header). `#states` stacks them at their
        // unrounded heights ([FractionalColumn]): the header's 64.8 px, a divider's 1 px, a two-line row's 44.8 and an
        // icon row's 40.17 put everything under them a fraction of a device px lower, which Gecko snaps where it falls.
        val col = FractionalColumn(ctx.context).apply {
            setPadding(0, 0, 0, ctx.px(16f))
        }
        val title = config.title
        val rows = config.entities()
        // The title's header sits in the same column as the rows, but outside HA's `#states`: no row gap counts it.
        var headerView: View? = null
        // HA's header toggle (hui-entities-card's `computeShowHeaderToggle`, frontend 20261125.1): with a `title` key
        // (an empty one too) and no `show_header_toggle`, on once two of the rows that name an entity (`"entity" in
        // conf`, a button row's included) are of a toggle domain (DOMAINS_TOGGLE); otherwise `show_header_toggle`. An
        // entity filter builds its card from the rows that pass, so only those count, and the switch comes and goes as
        // they change. `hui-entities-toggle` then switches the rows' toggle-domain entities that exist, and is on while
        // any of them is "on"; with none it draws nothing, in a header that stays.
        val toggleRows = ArrayList<Pair<String, () -> Boolean>>()
        val explicitToggle = if (config.raw.has("show_header_toggle") && !config.raw.isNull("show_header_toggle")) {
            config.raw.optBoolean("show_header_toggle", false)
        } else {
            null
        }
        val titleKey = config.raw.has("title")
        val toggleConfigured = explicitToggle ?: titleKey
        val masterSwitch: HaSwitchView? =
            if (toggleConfigured && rows.any { it.countsForHeaderToggle() }) HaSwitchView(ctx) else null
        fun shownToggleIds(): List<String> = toggleRows.filter { it.second() }.map { it.first }
        fun headerToggleIds(): List<String> = shownToggleIds().filter { ctx.store[it] != null }.distinct()
        fun headerToggleOn(): Boolean = explicitToggle ?: (titleKey && shownToggleIds().size >= 2)
        // The `.card-header` shows with a title, or with the header toggle on: an empty `.name` then, as tall as the
        // toggle (parity case s-entities-title-empty, #1044).
        if (title != null || toggleConfigured) {
            val header = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(16f))
                // Rounded, not truncated: at 2x a truncated 64.8 px puts every row half a pixel high (entities-select).
                // Without a title the `.name` div is empty, with no line box: the header is as tall as its toggle.
                if (title != null) {
                    minimumHeight = ((20f + 28.8f + 16f) * ctx.dp).roundToInt()
                    // GeckoView centers the title and the toggle in the whole 28.8 px line box (43.2 device px at 1.5)
                    // and snaps them after: a 30 px toggle lands at 6.6 -> 7 px in. Centered in 43 px, LinearLayout
                    // floors 6.5 to 6, a pixel high. The line box's ceiling (44) centers them where Gecko does; the
                    // bottom padding gives the pixel back, so the header keeps its height.
                    val line = ceil(28.8f * ctx.dp).toInt()
                    setPadding(paddingLeft, paddingTop, paddingRight, (minimumHeight - paddingTop - line).coerceAtLeast(0))
                }
            }
            // `.card-header .name`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis`
            // (hui-entities-card.ts:288-294, frontend 20261125.1), in ha-card's `::slotted(.card-header)` type with its
            // `letter-spacing: -0.012em` (ha-card.ts:39-51; `font: inherit` keeps the spacing). Cut where GeckoView
            // cuts it ([GeckoCutText]): "Living…" at 150 px, where the title without its spacing, 2.5 px wider, kept "Livin…".
            header.addView(cutTextView(ctx, 24f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                text = title.orEmpty()
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setCssLetterSpacing(-0.012f)
            }, LinearLayout.LayoutParams(0, if (title != null) WRAP_CONTENT else 0, 1f))
            if (masterSwitch != null) {
                masterSwitch.isClickable = true
                masterSwitch.contentDescription = "Toggle entities"
                masterSwitch.setOnClickListener {
                    val ids = headerToggleIds()
                    if (ids.isEmpty()) return@setOnClickListener
                    val turnOn = !masterSwitch.isOn
                    masterSwitch.setOn(turnOn)
                    ctx.callService(
                        "homeassistant",
                        if (turnOn) "turn_on" else "turn_off",
                        JSONObject().put("entity_id", JSONArray(ids)),
                        null,
                    )
                }
                // `.card-header` is a space-between flex row of the `.name` and `hui-entities-toggle` (a flex box of the
                // 38 px `ha-switch`), with no gap or margin between them (hui-entities-card.ts and
                // hui-entities-toggle.ts styles, 20261125.1): a long title is cut right at the toggle.
                header.addView(masterSwitch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            col.addView(header)
            // With a title the header is 20 px, the title's 28.8 px line and 16 px: 97.2 device px at 1.5, which put
            // every row a fifth of a px lower than the whole 97 (the device run's `entities` at every width).
            if (title != null) col.exactHeight(header) { (20f + 28.8f + 16f) * ctx.dp }
            headerView = header
        } else {
            col.setPadding(0, ctx.px(16f), 0, ctx.px(16f))
        }
        // While the rows are built, each one's first render would refresh the header switch and the filter again for
        // every row before it: they run once, when the card is complete.
        var building = true
        fun refreshMaster() {
            if (building) return
            if (title == null) headerView?.let { header ->
                val on = headerToggleOn()
                header.visibility = if (on) VISIBLE else GONE
                col.setPadding(0, if (on) 0 else ctx.px(16f), 0, ctx.px(16f))
            }
            val sw = masterSwitch ?: return
            val ids = headerToggleIds()
            val shown = headerToggleOn() && ids.isNotEmpty()
            sw.visibility = if (shown) VISIBLE else GONE
            sw.setOn(ids.any { ctx.store[it]?.state == "on" })
        }

        // `entity-filter` support: when `state_filter` is present, rows whose state isn't listed are hidden.
        val filterArr = config.raw.optJSONArray("state_filter")
        val stateFilter: Set<String>? = filterArr?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                when (val item = arr.opt(i)) {
                    is JSONObject -> item.optString("value", "").ifEmpty { null }
                    null -> null
                    else -> item.toString()
                }
            }.toSet()
        }
        val rowViews = ArrayList<View>()
        // One paint for every row this card draws as one view ([EntityRowView]).
        val rowPaint by lazy(LazyThreadSafetyMode.NONE) { EntityRowView.paint(ctx) }
        // The rows (entity or special) that take the 8 px gap after another row.
        val gapRows = HashSet<View>()
        // The divider lines among them, which take the gap after anything that shows, a section heading included.
        val dividerRows = HashSet<View>()
        val rowVisible = ArrayList<Boolean>()
        // HA's `#states` is a flex column with an 8 px gap: between two rows that show, none around a hidden one.
        fun fixGaps() {
            var prevRow = false
            var prevAny = false
            for (i in 0 until col.childCount) {
                val child = col.getChildAt(i)
                if (child.visibility == GONE || child === headerView) continue
                val after = prevAny
                prevAny = true
                if (child in gapRows) {
                    val lp = child.layoutParams as LinearLayout.LayoutParams
                    val want = if (prevRow || (after && child in dividerRows)) ctx.px(8f) else 0
                    if (lp.topMargin != want) { lp.topMargin = want; child.layoutParams = lp }
                    prevRow = true
                } else {
                    prevRow = false
                }
            }
        }
        fun refreshFilter() {
            if (building) return
            rowViews.forEachIndexed { i, row -> row.visibility = if (rowVisible[i]) VISIBLE else GONE }
            fixGaps()
            refreshMaster()
        }

        /**
         * hui-generic-entity-row renders `<hui-warning>` instead of the row while its entity doesn't exist: HA's warning
         * card (56 px, the row's width inside the card's 16 px sides) in the row's place, and the row again once the
         * entity is back. The warning sits in the column right after the row, built the first time it's needed; while
         * the row is still being built (not in the column yet) it's placed once it is. An entity-filter row isn't
         * shown at all without its entity (its filter hides it), so it never warns. True while the warning shows.
         */
        val rowWarnings = HashMap<View, View>()
        fun rowNotFound(row: View, entityId: String): Boolean {
            val missing = stateFilter == null && ctx.store[entityId] == null && ctx.store.isMissing(entityId)
            var warning = rowWarnings[row]
            if (warning == null) {
                if (!missing) return false
                val parent = row.parent as? ViewGroup
                if (parent == null) {
                    ctx.main.post { if (rowNotFound(row, entityId)) row.visibility = GONE }
                    return true
                }
                warning = entityNotFoundWarning(ctx)
                parent.addView(warning, parent.indexOfChild(row) + 1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    leftMargin = ctx.px(16f); rightMargin = ctx.px(16f)
                })
                rowWarnings[row] = warning
                gapRows += warning
            }
            warning.visibility = if (missing) VISIBLE else GONE
            row.visibility = if (missing) GONE else VISIBLE
            fixGaps()
            return missing
        }

        /**
         * A row with a toggle or its state at the end and nothing else ([EntityRowView]): one view, the toggle its only
         * child. It reads, taps and updates as [entityRow]'s row of views does.
         */
        fun flatEntityRow(rowCfg: EntityRowConfig, isSwitchable: Boolean): View {
            val idx = rowViews.size
            val switchView = if (isSwitchable) HaSwitchView(ctx) else null
            val row = EntityRowView(ctx, rowPaint, switchView).apply {
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            rowViews += row
            rowVisible += (stateFilter == null)
            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setOnClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("more-info"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            switchView?.apply {
                isClickable = true
                setOnClickListener { ctx.performAction(ActionConfig("toggle"), rowCfg.entity) }
            }
            // The state, set here and by hui-timestamp-display's ticker, which sets it each second for a timestamp. A
            // ticker's set lays the row out itself; a render's sets (name and state) lay it out once, at its end.
            val getState = { row.stateText }
            var rendering = false
            val setState = { t: CharSequence -> if (row.setState(t) && !rendering) row.commit() }
            observe(rowCfg.entity) { s ->
                if (stateFilter != null) {
                    rowVisible[idx] = s != null && s.state in stateFilter
                    refreshFilter()
                }
                if (rowNotFound(row, rowCfg.entity)) return@observe
                val active = s?.isActive == true
                row.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), rowBadgeTint(ctx, s))
                val setsBefore = row.textSets
                rendering = true
                try {
                    row.spokenName = s?.displayName ?: rowCfg.entity
                    row.setName(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                    if (switchView != null) {
                        // ha-entity-toggle's label: "Toggle Desk lamp".
                        switchView.contentDescription = "Toggle ${row.accessibleName}"
                        switchView.setOn(active)
                        // ha-entity-toggle: `.disabled=${stateObj.state === UNAVAILABLE}`.
                        switchView.isEnabled = s?.state != "unavailable"
                    } else {
                        // hui-sensor-entity-row and hui-simple-entity-row draw a timestamp with hui-timestamp-display.
                        row.stateUnit = s?.unit
                        TimestampText.showRowState(row, getState, setState, s, s?.formattedState() ?: "…", ctx.now, { ctx.store[it] }, ctx.main)
                    }
                } finally {
                    rendering = false
                }
                if (row.textSets != setsBefore) row.commit()
            }
            gapRows += row
            return row
        }

        fun entityRow(rowCfg: EntityRowConfig): View {
            val isSwitchable = rowCfg.entity.substringBefore('.') in SWITCH_DOMAINS
            if (EntityRowView.enabled && !rowCfg.entity.startsWith("cover.") && rowCfg.secondaryInfo in NO_SECONDARY_INFO &&
                !EntityRowControls.hasControl(rowCfg.entity)
            ) {
                return flatEntityRow(rowCfg, isSwitchable)
            }
            val idx = rowViews.size
            val row = EntityRowLayout(ctx.context, ctx.px(8f)).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.px(40f)
                setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
                isClickable = true
                applyHaRipple(this, 4f * ctx.dp, ctx.theme.dark)
            }
            rowViews += row
            rowVisible += (stateFilter == null)
            val iconView = MdiIconView(ctx.context)
            val nameView = textView(ctx, 14f, ctx.theme.primaryTextColor).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val isCover = rowCfg.entity.startsWith("cover.")
            // A slider, a dropdown or HA's plain buttons (EntityRowControls), for the domains HA draws with one.
            // The label TalkBack and the controls use: the drawn name, or the entity's when `name: ""` hides it.
            var spokenName = rowCfg.entity
            val control = EntityRowControls.build(ctx, rowCfg, { nameView.text.toString().ifEmpty { spokenName } }, { row.contentWidth })
            // The row's end: its control, a toggle, cover buttons or the state text. Only the one it shows is made.
            val switchView = if (control == null && isSwitchable) HaSwitchView(ctx) else null
            val valueView = if (control == null && !isSwitchable && !isCover) {
                textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.REGULAR).apply {
                    maxLines = 1
                    gravity = Gravity.END
                }
            } else {
                null
            }
            // HA's `.secondary` line: 14 px, as HA's page draws it (the locale-* cases measure it).
            val secondaryView = if (control?.hideName != true && rowCfg.secondaryInfo !in NO_SECONDARY_INFO) {
                textView(ctx, 14f, ctx.theme.secondaryTextColor).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            } else {
                null
            }
            // A secondary line that is a relative time: the same instance each render, so its ticker carries on.
            val secondaryRelative: ((EntityState, Long) -> String?)? =
                if (rowCfg.secondaryInfo in EntityRowControls.RELATIVE_SECONDARY_INFO) {
                    { st, now -> EntityRowControls.secondaryText(st, rowCfg.secondaryInfo, now) }
                } else {
                    null
                }
            control?.rowHeightDp?.let { row.minimumHeight = ctx.px(it) }
            row.clipsEnd = control?.clipsRowEnd == true

            // state-badge: a 24 px icon in a 40 px box, then the name 16 px after it (a dropdown takes the name's
            // place right after the box: HA's `hide-name`).
            row.addView(iconView, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                marginStart = ctx.px(8f); marginEnd = ctx.px(if (control?.hideName == true) 8f else 24f)
            })
            if (control?.hideName == true) {
                row.addView(control.view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } else if (secondaryView != null) {
                // HA's name and `.secondary` lines as its page lays them out (the locale-* and entities-secondary-info
                // cases measure them), placed at fractional positions so no density rounds a row off.
                // The labels take `.info`'s 8 px end padding into their box: a squeezed name is drawn across it.
                val labels = TwoLineLabels(ctx, nameView, secondaryView, ctx.px(8f))
                row.addView(labels, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                row.labels = labels
            } else {
                row.addView(nameView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = ctx.px(8f) })
                row.name = nameView
            }
            when {
                control != null -> if (!control.hideName) {
                    row.addView(control.view, (control.view.layoutParams as? LinearLayout.LayoutParams)
                        ?: LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                }
                isSwitchable -> row.addView(switchView!!, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                // ha-cover-controls: 48 px icon buttons (24 px icons) with a space between them (inline buttons), the
                // group 8 px into the row's end padding, so a cover row is 48 px tall where a plain one is 40.
                isCover -> COVER_BUTTONS.forEachIndexed { i, (iconName, service) ->
                    val btn = android.widget.FrameLayout(ctx.context).apply {
                        isClickable = true
                        contentDescription = service.substringBefore('_').replaceFirstChar { it.titlecase(Locale.ROOT) }
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Color.TRANSPARENT)
                        }
                        applyHaRipple(this, 999f, ctx.theme.dark)
                        addView(MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                            android.widget.FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                        setOnClickListener {
                            ctx.callService("cover", service, JSONObject().put("entity_id", rowCfg.entity), null)
                        }
                    }
                    row.addView(btn, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)).apply {
                        if (i > 0) marginStart = nameView.paint.measureText(" ").roundToInt()
                        if (i == COVER_BUTTONS.lastIndex) marginEnd = -ctx.px(8f)
                    })
                }
                else -> {
                    row.addView(valueView!!, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    row.value = valueView
                }
            }

            // HA's entity rows: the row opens more-info; only the switch itself toggles.
            val tap = rowCfg.tapAction ?: ActionConfig("more-info")
            row.setOnClickListener { ctx.performAction(tap, rowCfg.entity) }
            row.bindHoldAction(ctx, rowCfg.holdAction ?: ActionConfig("more-info"), rowCfg.entity)
            row.bindDoubleTapAction(ctx, rowCfg.doubleTapAction, rowCfg.entity)
            switchView?.apply {
                isClickable = true
                setOnClickListener { ctx.performAction(ActionConfig("toggle"), rowCfg.entity) }
            }

            fun renderRow(s: EntityState?) {
                val active = s?.isActive == true
                val tint = if (control != null) controlRowTint(ctx, s) else rowBadgeTint(ctx, s)
                iconView.setIcon(MdiIcons.resolveIconName(rowCfg.icon, s), tint)
                // Only a text that changed is set: setText lays the row out again even for the same words.
                nameView.setTextIfChanged(rowCfg.nameFor(s) ?: s?.displayName ?: rowCfg.entity)
                spokenName = nameView.text.toString().ifEmpty { s?.displayName ?: rowCfg.entity }
                // ha-entity-toggle's label: "Toggle Desk lamp".
                switchView?.contentDescription = "Toggle $spokenName"
                // A dropdown row shows its name in the field (HA's `hide-name`): the row, which opens More Info,
                // is named by it for TalkBack.
                if (control?.hideName == true) row.contentDescription = spokenName
                // A relative time (last-changed, …) keeps counting each second while shown, as HA's
                // `hui-timestamp-display` does; TimestampText sets only a text that changed.
                if (secondaryView != null) {
                    if (secondaryRelative != null) ctx.showRelativeOr(secondaryView, s, "", secondaryRelative)
                    else secondaryView.setTextIfChanged(EntityRowControls.secondaryText(s, rowCfg.secondaryInfo, ctx.now()).orEmpty())
                }
                when {
                    control != null -> control.update(s)
                    // The header switch follows its entities through its own subscriptions (below), not the rows'.
                    switchView != null -> {
                        switchView.setOn(active)
                        // ha-entity-toggle: `.disabled=${stateObj.state === UNAVAILABLE}`.
                        switchView.isEnabled = s?.state != "unavailable"
                    }
                    isCover -> Unit
                    // hui-sensor-entity-row and hui-simple-entity-row draw a timestamp with hui-timestamp-display.
                    valueView != null -> ctx.showTimestampOr(valueView, s, s?.formattedState() ?: "…")
                }
            }

            observe(rowCfg.entity) { s ->
                if (stateFilter != null) {
                    rowVisible[idx] = s != null && s.state in stateFilter
                    refreshFilter()
                }
                if (rowNotFound(row, rowCfg.entity)) return@observe
                // What follows changes only the row's content: the row's own visibility (the filter's) is set above.
                row.updateContent { renderRow(s) }
            }
            gapRows += row
            return row
        }

        /** A special row ([SpecialRows]), or a conditional row around one (or around an entity row). */
        fun specialRow(rowCfg: EntityRowConfig): View? {
            if (rowCfg.rowType != "conditional") return SpecialRows.build(ctx, rowCfg) { id, cb -> observe(id, cb) }
            val inner = rowCfg.inner ?: return null
            val built = when {
                inner.isEntity -> entityRow(inner)
                inner.rowType == "conditional" -> specialRow(inner)
                // A divider or a section heading, as the row loop draws them.
                inner.rowType == "divider" || inner.rowType == "section" -> LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(dividerLine(ctx), LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                        marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                        if (inner.rowType == "section") topMargin = ctx.px(8f)
                    })
                    if (inner.rowType == "section") inner.name?.let { label ->
                        addView(textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                            text = label
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(ctx.px(16f), ctx.px(14f), ctx.px(16f), ctx.px(6f))
                        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    }
                }
                else -> SpecialRows.build(ctx, inner) { id, cb -> observe(id, cb) }
            } ?: return null
            gapRows -= built
            // hui-conditional-row: HA's visibility conditions, checked again as their entities change. A hidden inner
            // conditional leaves its outer one's holder shown at zero height, taking the gap, as HA's wrapper div does
            // (the card hides `row.parentElement`, the outer row): parity case entities-nested-conditional.
            // In the card's column it is as tall as its row, unrounded when that is ([FractionalColumn]).
            val holder = object : FrameLayout(ctx.context), FractionalHeight {
                override fun fractionalHeight(): Float {
                    val inner = built as? FractionalHeight
                    return if (inner != null && built.visibility != GONE) inner.fractionalHeight() else measuredHeight.toFloat()
                }

                override fun placeAt(exactTop: Float, top: Int) {
                    if (built.visibility != GONE) (built as? FractionalHeight)?.placeAt(exactTop, top + built.top)
                }
            }.apply { addView(built, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
            val widthDp = (ctx.context.resources.displayMetrics.widthPixels / ctx.dp).toInt()
            val update = {
                val userId = ctx.haUser().optString("id", "").ifEmpty { null }
                val shown = rowCfg.conditions.all { VisibilityCondition.evaluateAt(it, ctx.now(), ctx.store::get, widthDp, userId) }
                val want = if (shown) VISIBLE else GONE
                if (holder.visibility != want) {
                    holder.visibility = want
                    fixGaps()
                }
            }
            val refs = LinkedHashSet<String>()
            rowCfg.conditions.forEach { it.referencedEntities(refs) }
            refs.forEach { id -> observe(id) { update() } }
            if (rowCfg.conditions.any { it.dependsOnTime() || it.dependsOnUser() }) {
                renewing {
                    val tick = object : Runnable {
                        override fun run() { update(); ctx.main.postDelayed(this, 1_000L) }
                    }
                    ctx.main.post(tick)
                    ({ ctx.main.removeCallbacks(tick) })
                }
            }
            update()
            return holder
        }

        var prevWasDivider = false
        var prevWasRow = false
        for (rowCfg in rows) {
            if (rowCfg.rowType == "divider") {
                // hui-divider-row is a 1 px line and nothing else: what keeps it from its neighbours is the card's
                // 8 px row gap, so it takes the gap as a row does, and none at the card's top or bottom (parity case
                // s-row-divider-base, #1056).
                // Its 1 px is 1.5 device px at 1.5: Gecko draws it over the 2 px its edges snap to, and the rows under
                // it start half a px lower (the device run's `entities`, a px high at every width as a whole 1 px line).
                val line = dividerLine(ctx)
                col.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                    marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                    if (col.childCount > (if (headerView != null) 1 else 0)) topMargin = ctx.px(8f)
                })
                col.exactHeight(line) { ctx.dp }
                gapRows += line
                dividerRows += line
                prevWasDivider = true
                prevWasRow = true
                continue
            }
            if (rowCfg.rowType == "section") {
                if (!prevWasDivider) {
                    val line = dividerLine(ctx)
                    col.addView(line, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(1f).coerceAtLeast(1)).apply {
                        marginStart = ctx.px(16f); marginEnd = ctx.px(16f)
                        topMargin = ctx.px(8f)
                    })
                    col.exactHeight(line) { ctx.dp }
                }
                // After a divider, its line stands in for the section's own, the card's 8 px gap between them.
                val gapAfterDivider = prevWasDivider
                rowCfg.name?.let { label ->
                    col.addView(textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
                        text = label
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(ctx.px(16f), ctx.px(14f), ctx.px(16f), ctx.px(6f))
                    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAfterDivider) topMargin = ctx.px(8f) })
                }
                prevWasDivider = false
                prevWasRow = false
                continue
            }
            if (!rowCfg.isEntity) {
                val built = specialRow(rowCfg) ?: continue
                // A conditional section brings its own margins, as the plain one does; a divider takes the row gap.
                val structural = rowCfg.inner?.rowType == "section"
                prevWasDivider = false
                val gapAbove = prevWasRow && !structural
                prevWasRow = !structural
                if (!structural) gapRows += built
                // A conditional divider is a divider: it takes the gap after a section heading too, as a plain one does.
                if (rowCfg.inner?.rowType == "divider") dividerRows += built
                col.addView(built, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAbove) topMargin = ctx.px(8f) })
                continue
            }
            prevWasDivider = false
            val gapAbove = prevWasRow
            prevWasRow = true
            col.addView(entityRow(rowCfg), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (gapAbove) topMargin = ctx.px(8f) })
            if (rowCfg.countsForHeaderToggle()) {
                val idx = rowViews.lastIndex
                toggleRows += rowCfg.entity to { rowVisible[idx] }
            }
        }
        // A button row names its entity too, and is never filtered out.
        rows.filter { it.rowType == "button" && it.countsForHeaderToggle() }.forEach { toggleRows += it.entity to { true } }
        // Every toggle entity keeps the header switch current, a button row's included (its own row doesn't).
        if (masterSwitch != null) toggleRows.map { it.first }.distinct().forEach { id -> observe(id) { refreshMaster() } }
        building = false
        refreshFilter()
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private companion object {
        val SWITCH_DOMAINS = setOf("light", "switch", "input_boolean", "fan", "automation", "humidifier", "siren")

        /** A row's `secondary_info` that shows no secondary line. */
        val NO_SECONDARY_INFO = setOf(null, "", "none")

        /**
         * state-badge's icon color on a row with a control: `--state-unavailable-color` when unavailable, else HA's
         * `stateColorCss` for the state-colored domains among them (a lock's locked, unlocked and jammed colors, a
         * running script's active color), where an inactive state (`--state-inactive-color: initial` in the badge)
         * keeps `--state-icon-color`.
         */
        fun controlRowTint(ctx: VitroCardContext, s: EntityState?): Int {
            if (s == null) return ctx.theme.stateIconColor
            if (s.state == "unavailable") return HaStateColor.of(ctx, s) ?: ctx.theme.stateIconColor
            if (s.domain != "lock" && s.domain != "script") return ctx.theme.stateIconColor
            val key = s.state.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")
            val activeKey = if (s.isActive) "active" else "inactive"
            val props = buildList {
                s.deviceClass?.let { add("state-${s.domain}-$it-$key-color") }
                add("state-${s.domain}-$key-color")
                add("state-${s.domain}-$activeKey-color")
                if (s.isActive) add("state-active-color")
            }
            for (p in props) HaStateColor.property(ctx, p)?.let { return it }
            return ctx.theme.stateIconColor
        }
        /**
         * state-badge's icon color on an entity row: hui-entities-card gives its rows `color: "state"` (its default,
         * the only one the compat rule claims), so the badge takes `stateColorCss` (`--state-unavailable-color` when
         * unavailable, an inactive state keeping `--state-icon-color`), then `rgb_color`, then the climate's
         * `hvac_action`, under the brightness filter (`stateColorBrightness`): a dimmed light's icon is darker.
         */
        fun rowBadgeTint(ctx: VitroCardContext, s: EntityState?): Int =
            stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true))

        /** The header toggle counts and switches HA's DOMAINS_TOGGLE ([ActionConfig.DOMAINS_TOGGLE]). */
        fun EntityRowConfig.countsForHeaderToggle(): Boolean =
            (isEntity || rowType == "button") && entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE
        val COVER_BUTTONS = listOf("mdi:arrow-up" to "open_cover", "mdi:stop" to "stop_cover", "mdi:arrow-down" to "close_cover")

        fun dividerLine(ctx: VitroCardContext): View = View(ctx.context).apply { setBackgroundColor(ctx.theme.dividerColor) }
    }
}

/**
 * `hui-generic-entity-row`'s `.info` with a `.secondary` line, as HA's page lays it out: a 44.78 px box with the name's
 * 16 px line 3 px down and the secondary's 6.39 px under it (line boxes that grow with the theme's text size). Each
 * line is centered where HA's is, at fractional positions. The box includes `.info`'s [endPad] (its 8 px end padding):
 * the lines are laid out inside it, but a line too narrow for its first letter and the ellipsis is drawn without one,
 * cut, as GeckoView draws it ([EntityRowView.squeezes]): the name across the padding (`.info` clips there), the
 * secondary line at its own box (`.info > *` clips it).
 */
private class TwoLineLabels(
    private val ctx: VitroCardContext,
    private val first: TextView,
    private val second: TextView,
    private val endPad: Int,
) : ViewGroup(ctx.context) {
    init {
        addView(first)
        addView(second)
    }

    private val line: Float get() = 16f * ctx.theme.fontScale

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val content = (w - endPad).coerceAtLeast(0)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        for ((v, shown) in listOf(first to w, second to content)) {
            val squeezed = EntityRowView.squeezes(v.text, v.paint, content, rtl, resources.displayMetrics.density)
            // Only a change is set: each asks for a layout again.
            val ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
            if (v.ellipsize != ellipsize) v.ellipsize = ellipsize
            v.setHorizontallyScrolling(squeezed)
            v.measure(MeasureSpec.makeMeasureSpec(if (squeezed) shown else content, MeasureSpec.EXACTLY), unspecified)
        }
        setMeasuredDimension(w, ((3f + line + 6.39f + line + 3.39f) * ctx.dp).roundToInt())
    }

    /**
     * The box's height as GeckoView stacks it, unrounded, in px: the two lines and 12.8 px, 44.8 at the default text
     * size (67.2 device px at 1.5: the device run's `entities-secondary-info` has its rows' names exactly 79.2 px apart,
     * the row and the 8 px gap, where a whole 67 put the seventh row's name 1.4 px high). Chromium makes it 44.78.
     */
    val exactHeight: Float get() = (line + line + 12.8f) * ctx.dp

    /**
     * Puts the two lines on the baselines GeckoView draws them at, from the row's unrounded top [exactAu] (app units
     * from this box's top) in a row [boxAu] tall: `.info` is two lines of half its height each (22.4 px at the default
     * text size), centered in the row, and each baseline is snapped to the nearest device px ([GeckoSnap]). In
     * `entities-secondary-info` the rows are 79.2 px apart, so their tops' fractions run .0 .2 .4 .6 .8: the web's
     * secondary lines sit 57.4 px under each top and its names 23.8, and three secondaries ("Off" twice,
     * "switch.coffee_maker") and a name ("Desk lamp") snapped to the other px than this box's centering in whole px.
     */
    fun snap(exactAu: Int, boxAu: Int) {
        val dp = ctx.dp
        val info = GeckoSnap.au(exactHeight, dp)
        val lineAu = info / 2
        val lineTop = exactAu + (boxAu - info) / 2
        if (first.layout != null) first.baselineAt(GeckoSnap.snap(lineTop + GeckoSnap.baselineInLine(first.paint, lineAu, dp), dp))
        if (second.layout != null) second.baselineAt(GeckoSnap.snap(lineTop + lineAu + GeckoSnap.baselineInLine(second.paint, lineAu, dp), dp))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, centerCss: Float) {
            val top = (centerCss * ctx.dp - v.measuredHeight / 2f).roundToInt()
            // From the start edge: the end padding is on the left of a right-to-left row.
            val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) (r - l) - v.measuredWidth else 0
            v.layout(left, top, left + v.measuredWidth, top + v.measuredHeight)
        }
        place(first, 3f + line / 2f)
        place(second, 3f + line + 6.39f + line / 2f)
    }
}

/**
 * An entities-card row as hui-generic-entity-row lays it out. Its `.info` (`flex: 1 1 30%`) shrinks down to its
 * padding when the controls need the room, and the controls run on past the row: nothing is clipped to the row's
 * padding. A name too narrow for its first letter and the ellipsis is drawn whole across its box and the 8 px
 * [endPadPx] after it, clipped, with no ellipsis, as GeckoView draws it ([EntityRowView.squeezes]).
 */
private class EntityRowLayout(context: android.content.Context, private val endPadPx: Int) : LinearLayout(context), FractionalHeight {
    var name: TextView? = null

    /** The state at the row's end, for a row that shows it as text. */
    var value: TextView? = null

    /**
     * How far the row's unrounded top lies below the whole px it was laid out at, app units, in a card's column
     * ([placeAt]); null elsewhere. Kept for a row that lays itself out again alone ([updateContent]).
     */
    private var exactAu: Int? = null

    /**
     * The row is a flex row whose `.info`, state and buttons are centered on their 1.6 lines: GeckoView snaps each
     * baseline to the device px nearest its place from the row's unrounded top, as [EntityRowView] puts its own
     * ([GeckoSnap.centeredBaseline]); two lines with a secondary one are stacked from it ([TwoLineLabels.snap]).
     */
    override fun placeAt(exactTop: Float, top: Int) {
        val dp = resources.displayMetrics.density
        exactAu = GeckoSnap.au(exactTop, dp) - top * GeckoSnap.perPx(dp)
        snapTexts()
    }

    private fun snapTexts() {
        val e = exactAu ?: return
        val dp = resources.displayMetrics.density
        val box = GeckoSnap.au(fractionalHeight(), dp)
        fun centered(t: TextView) = GeckoSnap.centeredBaseline(e, box, GeckoSnap.lineAu(t.paint, dp), t.paint, dp)
        for (t in listOfNotNull(name, value)) if (t.visibility == VISIBLE && t.layout != null) t.baselineAt(centered(t))
        // The state badge's icon and the toggle at the px nearest their unrounded tops, as [EntityRowView] puts its own.
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if ((c is MdiIconView || c is HaSwitchView) && c.visibility != GONE && c.height > 0) {
                c.offsetTopAndBottom(GeckoSnap.centeredTop(e, box, c.height, dp) - c.top)
            }
        }
        labels?.let { if (it.visibility == VISIBLE) it.snap(e - it.top * GeckoSnap.perPx(dp), box) }
        fun walk(v: View) {
            if (v is RowButtonLabel) {
                if (v.visibility == VISIBLE && v.layout != null) v.baselineAt(centered(v) - GeckoSnap.topIn(v.parent as View, this))
                return
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        for (i in 0 until childCount) walk(getChildAt(i))
    }

    /** The name and its secondary line, when the row has one: the row is then as tall as they are, unrounded. */
    var labels: TwoLineLabels? = null

    /**
     * The row's height in the card's column ([FractionalColumn]): its two lines' unrounded box when they make it (a row
     * no control makes taller), else its own whole px.
     */
    override fun fractionalHeight(): Float {
        val exact = labels?.exactHeight ?: return measuredHeight.toFloat()
        return if (kotlin.math.abs(exact - measuredHeight) < 1f) exact else measuredHeight.toFloat()
    }

    /**
     * Whether what's inside is clipped at the row's end edge (inside its padding), as HA clips a block host with
     * `overflow: clip visible`: only sideways, so a thumb or a box may still reach past the row above and below.
     */
    var clipsEnd = false
        set(v) {
            field = v
            // Only that edge: a number's field runs out of its box's start over the name, and a slider's thumb past
            // the row above and below, inside the column.
            clipChildren = !v
        }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (!clipsEnd) return super.dispatchDraw(canvas)
        canvas.save()
        canvas.clipRect(-1e5f, -1e5f, (width - paddingRight).toFloat(), 1e5f)
        super.dispatchDraw(canvas)
        canvas.restore()
    }

    /** The row's width inside its padding, as last measured: what HA's flex row shares between a name and a slider. */
    var contentWidth: Int = 0
        private set

    /** Null while LinearLayout's constructor runs (it asks for a layout before this class is set up). */
    private var local: LocalRelayout? = null

    init {
        local = LocalRelayout(this)
        clipToPadding = false
    }

    /**
     * Runs [update], a state change to what's inside the row (its icon, texts, control): a value whose width changes
     * lays out this row again, not the dashboard, as long as the row keeps its height ([LocalRelayout]).
     */
    fun updateContent(update: () -> Unit) {
        val l = local
        if (l == null) update() else l.run(update)
    }

    override fun requestLayout() {
        if (local?.take() != true) super.requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        local?.onMeasure(widthMeasureSpec, heightMeasureSpec)
        contentWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        squeezeName()
        // Laid out alone or by the column: the texts go back on Gecko's baselines from the last exact top.
        snapTexts()
    }

    private fun squeezeName() {
        val n = name ?: return
        val boxWidth = n.width
        val squeezed = EntityRowView.squeezes(n.text, n.paint, boxWidth, layoutDirection == LAYOUT_DIRECTION_RTL, resources.displayMetrics.density)
        // Each change asks for one more layout; the next pass finds it already set.
        n.ellipsize = if (squeezed) null else TextUtils.TruncateAt.END
        n.setHorizontallyScrolling(squeezed)
        if (squeezed) {
            val shown = boxWidth + endPadPx
            n.measure(MeasureSpec.makeMeasureSpec(shown, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(n.height, MeasureSpec.EXACTLY))
            n.layout(n.left, n.top, n.left + shown, n.bottom)
        }
    }
}

/** Native HA `glance` card, in `hui-glance-card`'s order: name on top, icon in the middle, state at the bottom. */
class GlanceCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    /**
     * hui-glance-card (frontend 20261028.5): ha-card's `.card-header` (20 / 16 / 24 px padding, a 24 px title on
     * 28.8 px lines that wraps, as a block does), then items in a `0 16px 4px` box (16 px on top without a header),
     * each `0 4px` wide with 12 px under it: the name on a 22.4 px line, the 40 px state badge 8 px above and below,
     * the state (as HA formats it, no tile extras) on 22.4 px. [GlanceGrid] puts each edge where the browser does.
     */
    init {
        val root = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
        val title = config.title
        val header = title?.let {
            cssText(ctx, 24f, ctx.theme.primaryTextColor).apply {
                text = it
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
                lineBox(ctx, this, 24f, 1.2f)
            }
        }
        if (header != null) root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val showName = config.raw.optBoolean("show_name", true)
        val showState = config.raw.optBoolean("show_state", true)
        val showIcon = config.raw.optBoolean("show_icon", true)
        // Where the grid starts in the browser, device px under the card's content top: under the header's exact
        // height (its lines are 28.8 px, scaled by the theme's font scale as [lineBox] scales them), or under the 16 px
        // `.no-header` padding.
        val grid = GlanceGrid(ctx, showName, showIcon, showState) {
            if (header != null) (20f + 24f + 28.8f * ctx.theme.fontScale * header.lineCount.coerceAtLeast(1)) * ctx.dp else 16f * ctx.dp
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), if (title == null) ctx.px(16f) else 0, ctx.px(16f), ctx.px(4f))
        }
        root.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val entities = config.entities().filter { it.isEntity }
        val cols = config.raw.optInt("columns", minOf(entities.size.coerceAtLeast(1), 5)).coerceIn(1, 6)
        val line = (22.4f * ctx.dp).roundToInt()

        entities.chunked(cols).forEach { chunk ->
            val row = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = cols.toFloat()
            }
            for (e in chunk) {
                val cell = LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
                    isClickable = true
                    applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                }
                val icon = MdiIconView(ctx.context)
                val name = GlanceLine(ctx)
                val state = GlanceLine(ctx)
                if (showName) cell.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, line))
                if (showIcon) cell.addView(icon, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                    topMargin = ctx.px(16f); bottomMargin = ctx.px(16f)
                })
                if (showState) cell.addView(state, LinearLayout.LayoutParams(MATCH_PARENT, line))
                cell.setOnClickListener {
                    // `.entity.warning` has no action handler while the entity doesn't exist.
                    if (ctx.store[e.entity] == null && ctx.store.isMissing(e.entity)) return@setOnClickListener
                    ctx.performAction(e.tapAction ?: ActionConfig("more-info"), e.entity)
                }
                cell.bindHoldAction(ctx, e.holdAction ?: ActionConfig("more-info"), e.entity)
                cell.bindDoubleTapAction(ctx, e.doubleTapAction, e.entity)
                val cellLp = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { bottomMargin = ctx.px(12f) }
                val glanceCell = GlanceGrid.Cell(cellLp, name.takeIf { showName }, icon.takeIf { showIcon }, state.takeIf { showState })
                grid.cells += glanceCell
                val cellRipple = cell.background
                var warned = false
                // The cell's tap and hold as built, put aside while it warns and given back as they were.
                var actionsAside: Pair<Boolean, Boolean>? = null
                /**
                 * hui-glance-card's `.entity.warning` while the entity doesn't exist: no action, 8 px all round, 2 px
                 * in from its column (`margin: 0 2px`, none below), `--warning-color` at 12% behind it (4 px corners),
                 * centered in its row (`.entities { align-items: center }`); "Entity not found" for the name,
                 * hui-warning-element's 24 px icon (measured on HA's render: its 8 px padding adds no height there) and
                 * the entity id for the state. Back to the entity once it exists.
                 */
                fun warn(missing: Boolean) {
                    if (missing == warned) return
                    warned = missing
                    glanceCell.warned = missing
                    if (missing) {
                        actionsAside = cell.isClickable to cell.isLongClickable
                        cell.isClickable = false
                        cell.isLongClickable = false
                    } else {
                        actionsAside?.let { (tap, hold) -> cell.isClickable = tap; cell.isLongClickable = hold }
                        actionsAside = null
                    }
                    cell.background = if (missing) GradientDrawable().apply {
                        cornerRadius = 4f * ctx.dp
                        setColor(withAlpha(haWarningColor(ctx), 0.12f))
                    } else cellRipple
                    if (missing) cell.setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f)) else cell.setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
                    cellLp.leftMargin = if (missing) ctx.px(2f) else 0
                    cellLp.rightMargin = cellLp.leftMargin
                    cellLp.bottomMargin = if (missing) 0 else ctx.px(12f)
                    if (!missing) cellLp.topMargin = 0 // GlanceGrid.place() set it while the item warned
                    cellLp.gravity = if (missing) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
                    cell.layoutParams = cellLp
                    (icon.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        lp.topMargin = ctx.px(if (missing) 0f else 16f)
                        lp.bottomMargin = lp.topMargin
                        icon.layoutParams = lp
                    }
                }
                observe(e.entity) { s ->
                    warn(s == null && ctx.store.isMissing(e.entity))
                    if (warned) {
                        icon.setIcon("mdi:alert-outline", haWarningColor(ctx))
                        name.setTextIfChanged(HaText.ui("ui.card.common.entity_not_found"))
                        ctx.showTimestampOr(state, null, e.entity)
                        return@observe
                    }
                    // HA's <state-badge> with the glance card's `color: "state"`.
                    icon.setIcon(MdiIcons.resolveIconName(e.icon, s), stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true)))
                    val label = e.nameFor(s) ?: s?.displayName ?: e.entity
                    // A fixed-height line: new text never lays the card out, but setting the same one builds its layout again.
                    name.setTextIfChanged(label)
                    // hui-glance-card: a timestamp state through hui-timestamp-display ("In 3 hours").
                    ctx.showTimestampOr(state, s, s?.plainState() ?: "…")
                }
                row.addView(cell, cellLp)
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
}

/**
 * hui-glance-card's grid of `.entity` items, laid out as the browser lays it: every edge (a 22.4 px line's end, the
 * badge's, a row's) at its exact position from the card's top, rounded once, so the lines are 34 and 33 device px at
 * 1.5x, not 34 each, and nothing drifts down a row at a time. [start] is where the grid's first row starts in the
 * browser, device px under the card's content top (it changes with the header's line count).
 */
internal class GlanceGrid(
    private val ctx: VitroCardContext,
    private val showName: Boolean,
    private val showIcon: Boolean,
    private val showState: Boolean,
    private val start: () -> Float,
) : LinearLayout(ctx.context) {
    /** One item: its layout params in its row, and the views it shows. A [warned] item lays itself out. */
    class Cell(val lp: LinearLayout.LayoutParams, val name: View?, val icon: View?, val state: View?) {
        var warned = false
        /** The item's share of its row (`calc(100% / columns)`), which [lp] gives up while a warning in the row sets exact widths. */
        val weight = lp.weight
    }

    val cells = ArrayList<Cell>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) columns(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        place()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        snapIcons()
    }

    /**
     * Each icon's left edge where GeckoView snaps it: the `.entity` boxes are `calc(100% / columns)` of the exact row
     * (fractions of a px), the icon is centered in its box, and GeckoView rounds the icon's left to the nearest device
     * px; a LinearLayout's whole-px columns put it up to a px away (device parity case w672/m-glance-cover: four of
     * the five icons a px left of HA's).
     */
    private fun snapIcons() {
        val card = generateSequence<android.view.ViewParent>(parent) { it.parent }.filterIsInstance<CardSurface>().firstOrNull() ?: return
        val dp = ctx.dp
        // Each side's border: a card_mod `border-left` is wider than the right's.
        val insets = card.contentInsets
        val border = insets[0].toFloat()
        val cardW = (card.layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.takeIf { !it.isNaN() }?.let { it * dp } ?: card.width.toFloat()
        val rowExact = cardW - insets[0] - insets[2] - 2f * 16f * dp
        val icon24 = 24f * dp
        for (c in cells) {
            val icon = c.icon ?: continue
            if (c.warned) { icon.translationX = 0f; continue }
            val cell = icon.parent as? ViewGroup ?: continue
            val row = cell.parent as? LinearLayout ?: continue
            if (row.weightSum <= 0f || c.lp.weight <= 0f) continue
            var before = 0f
            for (i in 0 until row.indexOfChild(cell)) before += (row.getChildAt(i).layoutParams as? LinearLayout.LayoutParams)?.weight ?: 1f
            val colW = rowExact / row.weightSum
            val exact = border + 16f * dp + (before + c.lp.weight / 2f) * colW - icon24 / 2f
            val box = android.graphics.Rect(0, 0, icon.width, icon.height)
            card.offsetDescendantRectToMyCoords(icon, box)
            // offsetDescendantRectToMyCoords includes the translation already set.
            val laidOut = box.left - icon.translationX
            icon.translationX = Math.round(exact) - laidOut
        }
    }

    /**
     * Each line's box as the browser has it, to a fraction of a px: `.entity` is `calc(100% / columns)` of a [rowWidth]
     * px row, less its padding (and a warning's margins), where a LinearLayout gives each column whole px (88 and 87
     * of 175). GeckoView cuts a name at that box ([GeckoCutText.exactBox]): "Route…" in its 75.5 px, not "Router…".
     */
    private fun columns(rowWidth: Int) {
        val rows = LinkedHashMap<LinearLayout, MutableList<Cell>>()
        for (c in cells) {
            val line = c.name ?: c.icon ?: c.state ?: continue
            val cell = line.parent as? View ?: continue
            val row = cell.parent as? LinearLayout ?: continue
            if (row.weightSum <= 0f || c.weight <= 0f) continue
            rows.getOrPut(row) { ArrayList() } += c
        }
        for ((row, rowCells) in rows) {
            // A LinearLayout shares what's left after the items' margins, equally by weight. A warning's margin (`margin:
            // 0 2px`) isn't taken off its own column in CSS (`width: calc(100% / columns - 4px)`), so beside a warning
            // every item gets exact widths from the column edges, and the others keep their whole column: the item
            // beside it isn't 3 px narrower at 1.5x (t-glance-added-to-removed).
            val exact = rowCells.any { it.warned }
            var edge = 0f
            for (c in rowCells) {
                val line = c.name ?: c.icon ?: c.state ?: continue
                val cell = line.parent as View
                val from = rowWidth * edge / row.weightSum
                edge += c.weight
                val to = rowWidth * edge / row.weightSum
                val box = to - from - c.lp.leftMargin - c.lp.rightMargin - cell.paddingLeft - cell.paddingRight
                (c.name as? GeckoCutText)?.exactBox = box
                (c.state as? GeckoCutText)?.exactBox = box
                if (exact) {
                    c.lp.width = (Math.round(to) - Math.round(from) - c.lp.leftMargin - c.lp.rightMargin).coerceAtLeast(0)
                    c.lp.weight = 0f
                } else if (c.lp.weight == 0f) {
                    c.lp.width = 0
                    c.lp.weight = c.weight
                }
            }
        }
    }

    private fun place() {
        val dp = ctx.dp
        val line = 22.4f * dp
        var y = start()
        for (r in 0 until childCount) {
            val row = getChildAt(r) as? ViewGroup ?: continue
            val rowCells = cells.filter { c -> (c.name ?: c.icon ?: c.state)?.parent?.parent === row }
            // The item's edges, top to bottom: the name's line, the badge's 8 px margin and 8 px inside it, the 24 px
            // icon, the same under it, the state's line and the item's 12 px margin.
            val nameEnd = y + if (showName) line else 0f
            val iconTop = nameEnd + if (showIcon) 16f * dp else 0f
            val iconEnd = iconTop + if (showIcon) 24f * dp else 0f
            val badgeEnd = iconEnd + if (showIcon) 16f * dp else 0f
            val stateEnd = badgeEnd + if (showState) line else 0f
            val end = stateEnd + 12f * dp
            fun px(f: Float) = Math.round(f)
            // A warning item: 8 px round its name, its 24 px icon and its entity id ([c]'s lines are those the card shows).
            val warnedHeight = 2 * 8f * dp + (if (showName) line else 0f) + (if (showIcon) 24f * dp else 0f) + (if (showState) line else 0f)
            // The row is as tall as its tallest item, a warning's margin-box being its own height.
            val rowHeight = if (rowCells.any { !it.warned }) end - y else warnedHeight
            for (c in rowCells) {
                if (c.warned) {
                    // A warning lays itself out (8 px all round, centered in its row): the same lines however it came
                    // to warn, so an entity that goes missing draws what a card built without it draws. Its edges are
                    // exact like an item's: 127.2 px tall at 1.5x (127, not the 128 three rounded lines add up to),
                    // its top where the row's height leaves it, rounded once.
                    val pad = 8f * dp
                    val top = y + (rowHeight - warnedHeight) / 2f
                    val cellTop = top + pad
                    val warnNameEnd = cellTop + if (showName) line else 0f
                    val warnIconEnd = warnNameEnd + if (showIcon) 24f * dp else 0f
                    val warnStateEnd = warnIconEnd + if (showState) line else 0f
                    c.lp.gravity = Gravity.TOP // a LinearLayout applies the top margin to TOP only
                    c.lp.topMargin = px(top) - px(y)
                    c.lp.bottomMargin = 0
                    (c.name?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnNameEnd) - px(cellTop)
                    (c.icon?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnIconEnd) - px(warnNameEnd)
                    (c.state?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnStateEnd) - px(warnIconEnd)
                    continue
                }
                (c.name?.layoutParams as? LinearLayout.LayoutParams)?.height = px(nameEnd) - px(y)
                (c.icon?.layoutParams as? LinearLayout.LayoutParams)?.let {
                    it.topMargin = px(iconTop) - px(nameEnd)
                    it.height = px(iconEnd) - px(iconTop)
                    it.bottomMargin = px(badgeEnd) - px(iconEnd)
                }
                (c.state?.layoutParams as? LinearLayout.LayoutParams)?.height = px(stateEnd) - px(badgeEnd)
                c.lp.bottomMargin = px(end) - px(stateEnd)
            }
            // A row of warnings only: each 8 px all round its name, its 24 px icon and its entity id, no margin.
            y = y + rowHeight
        }
    }
}

/**
 * One of hui-glance-card's `.entity div` lines: 14 px, centered on one line, `overflow: hidden; text-overflow:
 * ellipsis`. A line that doesn't fit is start-aligned, as CSS aligns a line that overflows (CSS Text 3, `text-align`),
 * and its "…" comes after that: the cut text starts at the div's left edge, not centered in it
 * (t-glance-added-to-removed: the warning's entity id). Where not even its first character fits before the "…"
 * ([EntityRowView.squeezes]), GeckoView drops the marker: the line is clipped at the div's box, so its first letters
 * show cut ("Liv" and "21" in a 150 px card's five columns).
 */
internal class GlanceLine(ctx: VitroCardContext) : GeckoCutText(ctx.context) {
    private var squeezed = false
    private var overflows = false

    init {
        val scaled = ctx.scaledSp(14f)
        textSize = scaled
        setTextColor(ctx.theme.primaryTextColor)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, scaled)
        includeFontPadding = false
        // GeckoView sets these lines without Roboto's "ff" and "ffi" ligatures though the card gives them no letter
        // spacing: HA's "Office Blind" is 72.13 CSS px (its letters apart: 72.08; the ligature: 70.92), so a 50 px
        // column shows "Office…" where Vitro's narrower "Office " fit its space, and a 15 px one "Of" where Vitro's
        // "Off" fit (w324 and w150 m-glance-cover, #1310).
        fontFeatureSettings = NO_OPTIONAL_LIGATURES
        maxLines = 1
        squeeze(false)
    }

    private fun squeeze(on: Boolean) {
        squeezed = on
        ellipsize = if (on) null else TextUtils.TruncateAt.END
        setHorizontallyScrolling(on)
        align()
    }

    private fun align() {
        gravity = if (squeezed || overflows) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
    }

    private fun check(width: Int) {
        // The box GlanceGrid gives it to a fraction of a px, else its own.
        val box = exactBox ?: (width - compoundPaddingLeft - compoundPaddingRight).toFloat()
        val keep = if (text.isEmpty() || box <= 0f) GeckoTextCut.WHOLE else GeckoTextCut.keep(text, paint, box, resources.displayMetrics.density)
        val on = text.isNotEmpty() && (box <= 0f || layoutDirection != LAYOUT_DIRECTION_RTL && keep == GeckoTextCut.CLIP)
        val over = text.isNotEmpty() && box > 0f && keep != GeckoTextCut.WHOLE
        if (over != overflows) {
            overflows = over
            if (on == squeezed) align()
        }
        if (on != squeezed) squeeze(on)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) check(MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // A fixed-size line isn't measured again for new text.
        if (width > 0) check(width)
    }
}

/**
 * Native HA `button` card (`hui-button-card`, frontend 20261125.1), at its CSS: `ha-card` a flex column, centered,
 * `padding: 4% 0` (of the card's width); `ha-state-icon` 40% of the content width, its height the line it sits on
 * (or `icon_height`), at most 80% of the content height; the name 8 px under it (`--ha-font-size-l` on
 * `--ha-line-height-condensed`), then, with `show_state`, the state (`0.9rem`, `--secondary-text-color`). The icon
 * takes `--state-color` (`_computeColor`: `color`, or the state's color; `state_color: false` is `color: none`).
 *
 * GeckoView lays that column out in fractions of a device px and rounds only where it draws. [Column] does the same,
 * so a 120 px card 324 px wide gets HA's 111.3 px icon at 14 px, not the 112 px a whole-px padding gives.
 */
class ButtonCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    private val icon = MdiIconView(ctx.context)

    // The name and the state are spans in HA's column: a long one wraps onto more lines ("Kitchen / Pendant"),
    // each a 1.2 line box, and the card grows with them where its height isn't fixed (masonry). They wrap as CSS's
    // `white-space: normal` does, greedily and only where a line may break: a word wider than the card stays whole
    // ([Column.spanWidth]).
    private val label = textView(ctx, NAME_PX, ctx.theme.primaryTextColor, Inter.REGULAR).apply { gravity = Gravity.CENTER_HORIZONTAL; cssWrap() }
    private val state = textView(ctx, STATE_PX, ctx.theme.secondaryTextColor, Inter.REGULAR).apply { gravity = Gravity.CENTER_HORIZONTAL; cssWrap() }

    /** Each span's line box, device px: how far it reaches above the baseline, and its height. */
    private val labelLine = FloatArray(2)
    private val stateLine = FloatArray(2)

    private val showName = config.raw.optBoolean("show_name", true)
    private val showState = config.raw.optBoolean("show_state", false)
    private val showIcon = config.raw.optBoolean("show_icon", true)

    /**
     * `setConfig`'s `color: config.color ?? (config.state_color === false ? "none" : undefined)`: `none` takes
     * `--state-color` off (the icon stays `--state-icon-color`), and an empty one is no color at all.
     */
    private val colorOption: String? = config.raw.opt("color").let { c ->
        when {
            c != null && c != JSONObject.NULL -> c.toString()
            config.raw.opt("state_color") == false -> "none"
            else -> null
        }
    }

    /** `icon_height` in device px: the `height` styleMap gives `ha-state-icon`. A value CSS rejects sets none. */
    private val iconHeight: Float? = ICON_HEIGHT.matchEntire(config.raw.optString("icon_height", ""))
        ?.groupValues?.get(1)?.toFloatOrNull()?.let { it * ctx.dp }

    /**
     * `ha-state-icon` draws nothing: no `icon` and no entity (`render` returns `nothing`). It stays in the column, 0 px
     * tall (or `icon_height` tall), so the name keeps its 8 px margin under it.
     */
    private var iconEmpty = false

    /** A card-mod `padding` on `ha-card`, which replaces the card's own `4% 0`. */
    private var modPadding = false

    private val col = Column()

    init {
        if (showIcon) col.addView(icon)
        if (showName) col.addView(label)
        if (showState) col.addView(state)
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))

        val eid = config.entity
        // hui-button-card: `tap_action` defaults to toggle for HA's DOMAINS_TOGGLE, else more-info (a lock, a cover,
        // a script or a siren opens More Info and never runs on a tap nobody configured).
        val tap = ActionConfig.parse(config.raw.optJSONObject("tap_action"), ActionConfig.defaultTap(eid))
        isClickable = true
        setOnClickListener { ctx.performAction(tap, eid) }
        bindHoldAction(holdActionFor(config.raw, eid), eid)
        bindDoubleTapAction(ActionConfig.doubleTap(config.raw), eid)
        // `ha-ripple` draws only on a press, a hover or a keyboard focus, never at rest.
        applyHaRipple(this, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark)
        if (eid != null) {
            observe(eid) { s ->
                // hui-button-card: `entity && !stateObj` renders hui-warning instead of the button.
                if (showEntityNotFound(eid, s)) return@observe
                icon.setIcon(MdiIcons.resolveIconName(config.icon, s), iconColor(s))
                val name = config.name(s) ?: s?.displayName ?: eid
                label.line(name, NAME_PX, NAME_LINE, labelLine)
                // `show_state && stateObj`: no state, no span.
                state.line(s?.plainState().orEmpty(), STATE_PX, STATE_LINE, stateLine)
                // An empty name (`name: ""`) draws nothing, but the button keeps the entity's name for TalkBack.
                contentDescription = if (name.isEmpty()) s?.displayName ?: eid else null
            }
        } else {
            // No entity: `ha-state-icon` shows the card's `icon`, and without one nothing at all.
            val iconName = config.icon?.takeIf { it.isNotBlank() }
            if (iconName != null) icon.setIcon(iconName, iconColor(null)) else iconEmpty = true
            label.line(config.name(null).orEmpty(), NAME_PX, NAME_LINE, labelLine)
        }
    }

    /**
     * The icon's color: `color: var(--state-color)`, which `_computeColor` sets unless `color` is `none`, else the
     * card's `--state-icon-color`. A `color` applies while the entity is active (or when there's none); otherwise the
     * state's own color, `rgb_color` before `hvac_action`. `iconColorCSS`'s `[data-state="unavailable"]` rule
     * outranks all of them, and `stateColorBrightness`'s filter dims the result by the light's brightness.
     */
    private fun iconColor(s: EntityState?): Int {
        val c = colorOption
        val base = when {
            s?.state == "unavailable" -> HaStateColor.of(ctx, s) ?: ctx.theme.stateIconColor
            c == "none" -> ctx.theme.stateIconColor
            !c.isNullOrEmpty() ->
                if (s == null || HaStateActive.of(s)) {
                    // A `--state-color` that isn't a color leaves `color` to inherit: the card's text color.
                    HaStateColor.cssColor(ctx, c) ?: ctx.theme.primaryTextColor
                } else {
                    ctx.theme.stateIconColor
                }
            else -> HaStateColor.icon(ctx, s, hvacOverRgb = false)
        }
        return if (s != null) stateColorBrightness(s, base) else base
    }

    /**
     * [text] on CSS line boxes of [lineHeight] times [sizeCss], each reaching as far above its baseline as GeckoView
     * puts it ([CssLineBoxSpan.geckoAbove]); [into] gets that and the line's height, unrounded.
     */
    private fun TextView.line(text: String, sizeCss: Float, lineHeight: Float, into: FloatArray) {
        val total = lineHeight * sizeCss * ctx.dp * ctx.theme.fontScale
        val fm = paint.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, textSize, total)
        into[0] = above
        into[1] = total
        if (this.text is android.text.Spanned && TextUtils.equals(this.text, text)) return
        val sb = android.text.SpannableString(text)
        sb.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, total - above)), 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        setText(sb)
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val has = mod.paddingInsets != null || mod.paddingDp != null
        if (has != modPadding) {
            modPadding = has
            col.requestLayout()
        }
    }

    // The column has no view padding of its own to clear: card-mod's padding is the surface's ([onCardModApplied]).
    override fun clearDefaultInnerPadding() = Unit

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        // `padding: 4% 0` is a share of the card's own width (its containing block's), kept unrounded.
        col.pad = if (modPadding) 0f else 0.04f * w
        col.contentHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom).coerceAtLeast(0)
        } else {
            -1
        }
        super.measureCard(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * `ha-card`'s flex column inside its border: the icon, the name and the state, centered as a block in the card's
     * height (spilling evenly above and below when taller, clipped at the padding edge as `overflow: hidden` does),
     * every position kept in fractions and rounded once.
     */
    private inner class Column : ViewGroup(ctx.context) {
        /** The CSS padding above and below, device px. */
        var pad = 0f

        /** The height inside the border when the card's height is fixed (a sections grid), else -1 (masonry). */
        var contentHeight = -1

        /** Where the name's and the state's line boxes start, and the glyph's top and size, device px. */
        private var labelTop = 0f
        private var stateTop = 0f
        private var glyphTop = 0f
        private var glyphSize = 0f

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val fixed = contentHeight >= 0
            // A content box can't be less than nothing: padding past the height leaves it 0.
            val content = if (fixed) (contentHeight - 2 * pad).coerceAtLeast(0f) else 0f
            var total = 0f
            if (showIcon) {
                val iconWidth = 0.4f * width
                // `max-height: 80%` of a fixed content box; masonry's height isn't fixed, so it doesn't apply there.
                val max = if (fixed) 0.8f * content else Float.MAX_VALUE
                val ih = iconHeight
                // The svg box is `--mdc-icon-size: 100%` of `ha-state-icon`. With `icon_height`, that height is set and
                // the svg fills it; without, the svg is as tall as it is wide and the line it sits on is the height.
                val box: Float
                val svg: Float
                when {
                    ih != null -> { box = minOf(ih, max); svg = box }
                    iconEmpty -> { box = 0f; svg = 0f }
                    else -> { box = minOf(iconLine(iconWidth)[1], max); svg = minOf(iconWidth, box) }
                }
                // The glyph is the svg's 24 px view box, fit in the svg box and centered in it.
                glyphSize = if (iconEmpty) 0f else minOf(iconWidth, svg)
                glyphTop = iconLine(svg)[0] + (svg - glyphSize) / 2f
                total += box
            }
            val exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            // An empty span (`name: ""`) is a flex item with no line box: 0 px tall.
            fun TextView.measureSpan() = measure(
                MeasureSpec.makeMeasureSpec(spanWidth(this, width), MeasureSpec.EXACTLY),
                if (text.isEmpty()) MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            if (showName) {
                label.measureSpan()
                // `ha-state-icon + span { margin-top: 8px }`: the name, an empty one too, under a shown icon.
                if (showIcon) total += 8f * ctx.dp
                labelTop = total
                total += spanHeight(label, labelLine)
            }
            if (showState) {
                state.measureSpan()
                stateTop = total
                total += spanHeight(state, stateLine)
            }
            val start = if (fixed) pad + (content - total) / 2f else pad
            glyphTop += start
            labelTop += start
            stateTop += start
            if (showIcon) icon.measure(exactWidth, MeasureSpec.makeMeasureSpec(glyphSize.roundToInt(), MeasureSpec.EXACTLY))
            setMeasuredDimension(width, if (fixed) contentHeight else (2 * pad + total).roundToInt())
        }

        /**
         * `ha-svg-icon`, an inline-flex box [size] tall with `vertical-align: middle`, on a line of the card's font
         * (16 px on 1.2): its middle sits half the font's x-height over the baseline, and the strut reaches
         * [CssLineBoxSpan.geckoAbove] above the baseline and the rest of the line below it. Returns how far under the
         * line's top the box starts (0 for an icon taller than the strut, about 5 px for a 12 px one) and the line's
         * height.
         */
        private fun iconLine(size: Float): FloatArray {
            val p = label.paint
            val fm = p.fontMetrics
            val line = NAME_LINE * NAME_PX * ctx.dp * ctx.theme.fontScale
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, label.textSize, line)
            val x = android.graphics.Rect().also { p.getTextBounds("x", 0, 1, it) }
            val boxTop = -x.height() / 2f - size / 2f
            val top = minOf(-above, boxTop)
            val bottom = maxOf(line - above, boxTop + size)
            return floatArrayOf(boxTop - top, bottom - top)
        }

        /**
         * A span's width, one of `ha-card`'s flex items (`flex-direction: column; align-items: center`,
         * `hui-button-card.ts` lines 284-302): a centered item is as wide as its text on one line, at most the
         * column's [width], but never narrower than its longest word (min-content). So a word wider than the card
         * ("Accent" in a 44 px button) stays on one line and spills evenly past both sides, where `overflow: hidden`
         * cuts it, instead of breaking inside the word as Android would.
         */
        private fun spanWidth(tv: TextView, width: Int): Int =
            maxOf(width, kotlin.math.ceil(PlantReadingsRow.minContent(tv)).toInt() + tv.paddingLeft + tv.paddingRight)

        /** A span's height: its lines' CSS line boxes, unrounded. An empty span has none. */
        private fun spanHeight(tv: TextView, line: FloatArray): Float =
            if (tv.text.isEmpty()) 0f else line[1] * (tv.layout?.lineCount ?: 1)

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val width = r - l
            if (showIcon) {
                val top = glyphTop.roundToInt()
                icon.layout(0, top, width, top + icon.measuredHeight)
                icon.translationX = glyphShift(width, icon.measuredHeight)
            }
            if (showName) place(label, labelTop, labelLine, width)
            if (showState) place(state, stateTop, stateLine, width)
        }

        /**
         * How far the glyph moves sideways from where [MdiIconView] centers it in the column ([width] wide, its box
         * [size] px tall). GeckoView lays `ha-state-icon` (40% of the card's content, centered) out in app units and
         * snaps its box to the nearest device px at both edges; the svg inside it is as wide as that box and fits its 24
         * unit view box in it, centered, at the height's whole px: so the glyph's left is the box's snapped left plus half
         * of what the snapped width leaves over (w498 of the door-open case, a half px right of Vitro's exact center).
         */
        private fun glyphShift(width: Int, size: Int): Float {
            if (iconEmpty) return 0f
            val card = this@ButtonCardView
            // Each side's border: a card_mod `border-left` is wider than the right's.
            val insets = card.contentInsets
            val cardW = (card.layoutParams as? dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams)?.exactWidthCss
                ?.takeIf { !it.isNaN() }?.let { it * ctx.dp } ?: card.width.toFloat()
            val inner = cardW - insets[0] - insets[2]
            val box = 0.4f * inner
            val left = insets[0] + (inner - box) / 2f
            val snappedLeft = Math.round(left)
            val snappedWidth = Math.round(left + box) - snappedLeft
            val side = minOf(width, size)
            val target = snappedLeft + (snappedWidth - side) / 2f
            return target - (this.left + (width - side) / 2f)
        }

        /**
         * GeckoView draws a line's baseline on the device px nearest its top plus its ascent; the view's first baseline
         * is its top plus that ascent rounded ([CssLineBoxSpan.chooseHeight]), so the view starts that much above.
         */
        private fun place(tv: TextView, lineTop: Float, line: FloatArray, width: Int) {
            val top = (lineTop + line[0]).roundToInt() - line[0].roundToInt()
            // Centered (`align-items: center`): a span wider than the column spills evenly past both sides.
            var left = ((width - tv.measuredWidth) / 2f).roundToInt()
            left += snapShift(tv, left, width)
            tv.layout(left, top, left + tv.measuredWidth, top + tv.measuredHeight)
        }

        /**
         * How many device px a one-line span moves so its text starts where GeckoView draws it. The span is centered in
         * the column in app units (1/60 CSS px, the division truncated), and the card in a sections grid is a fraction
         * of a px short of the view's whole px ([HaGridLayout.LayoutParams.exactWidthCss]: 497.8 CSS px at 1.5x is
         * 746.7, the view 747). GeckoView draws the run from that exact position rounded to the nearest device px, a
         * half going down (in the device run's 116 button names every start at .5 drew a px left and every one from
         * .55 drew right). [android.text.Layout] centers a line on whole px of its own
         * (`(width - (lineMax & ~1)) >> 1`), which lands a px right of that
         * in most cards (25 of 29 names at 324 and 672 px). 0 outside a grid cell (a masonry column's own fraction isn't
         * carried) and for a span of several lines (each one centers on its own width).
         */
        private fun snapShift(tv: TextView, viewLeft: Int, width: Int): Int {
            val layout = tv.layout ?: return 0
            if (layout.lineCount != 1 || tv.gravity and Gravity.HORIZONTAL_GRAVITY_MASK != Gravity.CENTER_HORIZONTAL) return 0
            val card = this@ButtonCardView
            val exactCss = (card.layoutParams as? dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams)?.exactWidthCss
                ?.takeIf { !it.isNaN() } ?: return 0
            val lineMax = layout.getLineMax(0)
            // The column's exact width: the card's fraction goes to the column (its padding is whole px).
            val px = ctx.dp / 60.0
            val columnAu = Math.round((width + (exactCss * ctx.dp - card.width)) / px)
            val textAu = Math.round(lineMax / px)
            val target = Math.ceil(this.left + ((columnAu - textAu) / 2) * px - 0.5 - 1e-6).toInt()
            val drawn = this.left + viewLeft + tv.compoundPaddingLeft + ((layout.width - (lineMax.toInt() and 1.inv())) shr 1)
            return target - drawn
        }
    }

    private companion object {
        /** `--ha-font-size-l` on `--ha-line-height-condensed`: the card's font, and the name's. */
        const val NAME_PX = 16f
        const val NAME_LINE = 1.2f

        /** `.state { font-size: 0.9rem }` (HA's 14 px root), on the card's line height. */
        const val STATE_PX = 12.6f
        const val STATE_LINE = 1.2f

        /** A CSS `px` length, the one unit the native card reads (the compat rule sends any other to HA's frontend). */
        val ICON_HEIGHT = Regex("""^\s*(\d+(?:\.\d+)?)[pP][xX]\s*$""")
    }
}

/** A text that wraps as CSS's `white-space: normal` does: greedy breaks where a line may break, no hyphens. */
private fun TextView.cssWrap() {
    breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
    hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
}

/**
 * HA's `stateColorBrightness` on the button card's icon: `filter: brightness((brightness + 245) / 5 %)` for an entity
 * with a `brightness` attribute (not a plant), which scales the icon's color channels.
 */
internal fun stateColorBrightness(s: EntityState?, color: Int): Int {
    val b = (s?.attributes?.get("brightness") as? Number)?.toDouble()?.takeIf { it != 0.0 } ?: return color
    if (s.domain == "plant") return color
    val f = ((b + 245) / 500).toFloat()
    fun ch(c: Int) = (c * f).roundToInt().coerceIn(0, 255)
    return Color.argb(Color.alpha(color), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
}

/**
 * hui-heading-card's `.container` (frontend 20261125.1): a flex row, `justify-content: space-between`, 8 px gaps,
 * items centered. [content] is `.content` (the icon, the title, the chevron); the badges sit in `.badges`, which
 * scrolls sideways (`overflow: auto`, its scrollbar hidden) and so clips them.
 *
 * Alone, `.content` is `flex: 0 1 max-content`: as wide as it needs, shrinking (the title cut with an ellipsis) when
 * the row is narrower. Beside badges it is `flex: 1 0 150px; max-width: max-content`: it starts at 150 px, or at its
 * own width when that is less, grows to its own width and never shrinks, while `.badges` (`flex: 0 1 auto;
 * min-width: 0`) gives way. So a narrow heading keeps its title and cuts its badges at the end, and with room to
 * spare the badges sit at the row's end.
 */
internal class HeadingRow(ctx: VitroCardContext) : ViewGroup(ctx.context) {
    /** `.content`, its items centered in the row's own line box ([centerIn]). */
    val content: LinearLayout = object : LinearLayout(ctx.context) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                val y = centerIn(c.measuredHeight) - top
                c.layout(c.left, y, c.right, y + c.measuredHeight)
            }
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val badgesRow = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /** `.badges`: its row laid out whole from the start, cut at its own bounds. */
    private val badges = object : ViewGroup(ctx.context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            badgesRow.measure(unspecified, unspecified)
            val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) badgesRow.measuredWidth
            else MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, badgesRow.measuredHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            badgesRow.layout(0, 0, badgesRow.measuredWidth, badgesRow.measuredHeight)
        }

        /**
         * `.scroll-fade-end` (`scrollFadeStyles`, hui-heading-card.ts:144-145): while the row holds more than the box
         * shows (`scrollWidth - clientWidth - scrollLeft > 1`), `mask-image: linear-gradient(to right, transparent 0%,
         * black 0px, black calc(100% - 16px), transparent 100%)` fades the last 16 CSS px to nothing, so a badge the
         * card's edge cuts melts away ("On" of "On · 5%" at 150 px) instead of ending in a hard edge.
         */
        override fun dispatchDraw(canvas: Canvas) {
            val w = width
            if (w <= 0 || badgesRow.measuredWidth - w <= ctx.dp) return super.dispatchDraw(canvas)
            val fade = minOf(w, ctx.px(16f)).toFloat()
            val layer = canvas.saveLayer(0f, 0f, w.toFloat(), height.toFloat(), null)
            super.dispatchDraw(canvas)
            // The gradient follows the width: made once per width, not every draw.
            if (fadeShader == null || fadeShaderWidth != w) {
                fadeShader = LinearGradient(w - fade, 0f, w.toFloat(), 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
                fadeShaderWidth = w
            }
            fadePaint.shader = fadeShader
            canvas.drawRect(w - fade, 0f, w.toFloat(), height.toFloat(), fadePaint)
            canvas.restoreToCount(layer)
        }

        /** The mask: only the faded stretch is drawn, keeping the layer's pixels in proportion to the gradient's alpha. */
        private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        private var fadeShader: LinearGradient? = null
        private var fadeShaderWidth = -1
    }.apply {
        clipChildren = true
        addView(badgesRow)
    }
    private val gap = ctx.px(8f)
    private val basis = ctx.px(150f)
    private var badgesLeft = 0

    /**
     * The row's CSS height in device px, unrounded (25.6 CSS px is 38.4 at 1.5x). GeckoView centers the items in it
     * and draws them at the fraction, so an 18 px icon lands 5.7 px down (6 px), not the 5 a 38 px row gives.
     */
    var lineBox = 0f

    /** Where an item [size] px tall starts so it's centered in the row (`align-items: center`), from the row's top. */
    private fun centerIn(size: Int): Int {
        val h = height
        val box = if (lineBox > 0f && kotlin.math.abs(h - lineBox) < 1f) lineBox else h.toFloat()
        return ((box - size) / 2f).roundToInt()
    }

    val hasBadges: Boolean get() = badgesRow.childCount > 0

    init {
        clipChildren = false
        addView(content)
    }

    /** One badge, [gap] after the one before it (`.badges-row { gap: 8px }`). */
    fun addBadge(v: View) {
        if (!hasBadges) addView(badges)
        val lp = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
        if (hasBadges) lp.marginStart = gap
        badgesRow.addView(v, lp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val bounded = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        val inner = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        content.measure(unspecified, unspecified)
        val maxContent = content.measuredWidth
        val contentW: Int
        if (!hasBadges) {
            contentW = if (bounded) minOf(maxContent, inner.coerceAtLeast(0)) else maxContent
        } else {
            badges.measure(unspecified, unspecified)
            val wanted = badges.measuredWidth
            val hypothetical = minOf(basis, maxContent)
            val free = if (bounded) inner - hypothetical - gap - wanted else 0
            contentW = if (free >= 0) minOf(maxContent, hypothetical + free) else hypothetical
            val badgesW = if (free >= 0) wanted else (inner - contentW - gap).coerceAtLeast(0)
            badges.measure(MeasureSpec.makeMeasureSpec(badgesW, MeasureSpec.EXACTLY), unspecified)
            // space-between: what's left over goes between the two, the badges at the end.
            badgesLeft = paddingLeft + if (free > 0) inner - badgesW else contentW + gap
        }
        content.measure(MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY), unspecified)
        val h = maxOf(content.measuredHeight, if (hasBadges) badges.measuredHeight else 0) + paddingTop + paddingBottom
        val w = if (bounded) MeasureSpec.getSize(widthMeasureSpec)
        else contentW + (if (hasBadges) gap + badges.measuredWidth else 0) + paddingLeft + paddingRight
        setMeasuredDimension(w, maxOf(h, suggestedMinimumHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(v: View, x: Int) {
            val y = centerIn(v.measuredHeight)
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        place(content, paddingLeft)
        if (hasBadges) place(badges, badgesLeft)
    }
}

/** Native HA `heading` card (`custom:mushroom-title-card` is [MushroomTitleCardView]). */
class HeadingCardView(private val ctx: VitroCardContext, config: CardConfig) : LinearLayout(ctx.context) {
    private val unsubs = ArrayList<() -> Unit>()

    /** Every subscription as a way to make it again: a view that is detached and attached again listens again. */
    private val binders = ArrayList<() -> (() -> Unit)>()

    /** Each badge drawn again from the store, which also starts its ticker (a timer, a relative time) once attached. */
    private val refreshers = ArrayList<() -> Unit>()

    private fun bind(binder: () -> (() -> Unit)) {
        binders += binder
        unsubs += binder()
    }

    init {
        orientation = VERTICAL
        // hui-heading-card's `ha-card { min-height: 24px }`: with no heading, icon or badges it still takes its row.
        minimumHeight = ctx.px(24f)
        val heading = config.raw.optString("heading", config.raw.optString("title", "")).ifEmpty { config.name(null).orEmpty() }
        val subtitle = config.raw.optString("subtitle", "")
        val isSubtitle = config.raw.optString("heading_style", "title") == "subtitle"
        // hui-heading-card: `0 4px` around a row with 8 px gaps and an 18 px icon; the title is 16 px / 400 on a
        // 25.6 px line, the subtitle 14 px / 500 on a 16.8 px one, 20 px badges beside them. The card is at least 24 px
        // tall with the row at its bottom (`min-height: 24px; justify-content: flex-end`), so a short row sits lower.
        val hasBadges = (config.raw.optJSONArray("badges")?.length() ?: 0) > 0
        val rowHeight = maxOf(if (isSubtitle) 16.8f else 25.6f, if (config.icon.isNullOrBlank()) 0f else 18f, if (hasBadges) 20f else 0f)
        setPadding(ctx.px(4f), ((24f - rowHeight).coerceAtLeast(0f) * ctx.dp).roundToInt(), ctx.px(4f), 0)
        val textColor = if (isSubtitle) ctx.theme.secondaryTextColor else ctx.theme.primaryTextColor

        // HA's `hui-heading-card`: [icon] heading ........ [entity badges]
        val row = HeadingRow(ctx).apply {
            minimumHeight = (rowHeight * ctx.dp).roundToInt()
            lineBox = rowHeight * ctx.dp
        }
        val content = row.content
        config.icon?.takeIf { it.isNotBlank() }?.let { iconName ->
            content.addView(MdiIconView(ctx.context).apply { setIcon(iconName, textColor) },
                LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginEnd = ctx.px(8f) })
        }
        // `.content .heading`: `white-space: nowrap; overflow: hidden; text-overflow: ellipsis` (hui-heading-card.ts:238-249).
        val hView = cutTextView(ctx, if (isSubtitle) 14f else 16f, textColor, if (isSubtitle) Inter.MEDIUM else Inter.REGULAR).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setCssLetterSpacing(0.1f / (if (isSubtitle) 14f else 16f))
        }
        // `.content`'s line-height (`--ha-line-height-normal`, 1.6, or the subtitle's condensed 1.2), with the title's
        // baseline where GeckoView puts it in that line box. The line is centered in the row (a subtitle's 16.8 px line
        // in a 20 px row of badges), so the title's box is the row's, and only the baseline is rounded, once: 2.4 + 19.6
        // px is 22, where rounding each would give 23.
        val titleLine = hView.textSize * (if (isSubtitle) 1.2f else 1.6f)
        val titleBox = maxOf(rowHeight * ctx.dp, titleLine)
        fun setTitle(t: String) {
            val fm = hView.paint.fontMetrics
            val above = (titleBox - titleLine) / 2f + CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, hView.textSize, titleLine)
            val sb = android.text.SpannableStringBuilder(t)
            sb.setSpan(CssLineBoxSpan(emptyList(), CssLineBoxSpan.Run(0, 0, above, titleBox - above)), 0, sb.length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            hView.text = sb
        }
        if ("{{" in heading) {
            bind { ctx.subscribeTemplate(heading) { rendered -> ctx.main.post { setTitle(rendered) } } }
        } else {
            setTitle(heading)
        }
        // `.content .heading { flex-shrink: 1; min-width: 0 }`: the title is what gives way, with an ellipsis.
        content.addView(hView, LayoutParams(0, WRAP_CONTENT, 1f))
        // HA's heading tap_action: `.content` (the icon, the heading and an ha-icon-next chevron after it) is one
        // button, as wide as what it holds; the badges stay at the end.
        val headingAction = ActionConfig.parse(config.raw.optJSONObject("tap_action"), "none")
        if (headingAction.action != "none") {
            content.addView(MdiIconView(ctx.context).apply { setIcon("mdi:chevron-right", textColor) },
                LayoutParams(ctx.px(18f), ctx.px(18f)).apply { marginStart = ctx.px(8f) })
            content.isClickable = true
            content.isFocusable = true
            content.contentDescription = heading
            VitroAccess.role(content, A11yRole.BUTTON)
            content.setOnClickListener { ctx.performAction(headingAction, null) }
        }
        val badgeConfigs = config.raw.optJSONArray("badges")
        for (i in 0 until (badgeConfigs?.length() ?: 0)) {
            // A bare entity id is an entity badge of that entity, with the defaults.
            val badge = badgeConfigs?.optJSONObject(i)
                ?: badgeConfigs?.opt(i)?.let { it as? String }?.let { JSONObject().put("type", "entity").put("entity", it) }
            badge?.takeIf { it.optString("entity", "").contains('.') }?.let { row.addBadge(buildBadge(it)) }
        }
        if (heading.isNotEmpty() || content.childCount > 1 || row.hasBadges) addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        if (subtitle.isNotEmpty()) {
            val subView = textView(ctx, 13f, ctx.theme.secondaryTextColor)
            if ("{{" in subtitle) {
                bind { ctx.subscribeTemplate(subtitle) { rendered -> ctx.main.post { subView.text = rendered } } }
            } else {
                subView.text = subtitle
            }
            addView(subView, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
        }
    }

    /**
     * One right-side heading badge, HA's `hui-entity-heading-badge` (frontend 20261125.1): the entity's 16 px icon
     * (`show_icon`), 3 px, then its `<state-display dash-unavailable>` (`show_state`, `state_content`), 14 px / 400 in
     * the secondary text color with 0.1 px letter spacing on a 20 px row, badges 8 px apart. The icon takes `color`
     * (`state`: the state color, a light's own; a theme or CSS color while active; none by default). It acts only on
     * its own `tap_action` and `hold_action` (none by default). An entity HA doesn't have is a red alert icon and "-".
     */
    private fun buildBadge(cfg: JSONObject): View {
        val eid = cfg.optString("entity")
        val explicitIcon = cfg.optString("icon", "").ifEmpty { null }
        val showIcon = cfg.optBoolean("show_icon", true)
        val showState = cfg.optBoolean("show_state", true)
        val colorSpec = cfg.optString("color", "").ifEmpty { null }
        val content = HaStateDisplay.contentOf(cfg.opt("state_content"))
        val configuredName = cfg.optString("name", "").ifEmpty { null }
        val tap = ActionConfig.parse(cfg.optJSONObject("tap_action"), "none")
        val hold = ActionConfig.parse(cfg.optJSONObject("hold_action"), "none")
        val doubleTap = ActionConfig.doubleTap(cfg)
        val icon = MdiIconView(ctx.context)
        val state = textView(ctx, 14f, ctx.theme.secondaryTextColor).apply { maxLines = 1; setCssLetterSpacing(0.1f / 14f) }
        val item = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.px(20f)
            addView(icon, LayoutParams(ctx.px(16f), ctx.px(16f)))
            addView(state, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        // ha-heading-badge's type: a button only with an action.
        if (tap.action != "none" || hold.action != "none" || doubleTap != null) {
            item.isClickable = true
            if (tap.action != "none") item.setOnClickListener { ctx.performAction(tap, eid) }
            if (hold.action != "none") item.bindHoldAction(ctx, hold, eid)
            item.bindDoubleTapAction(ctx, doubleTap, eid)
        }
        fun iconColor(s: EntityState): Int? = when {
            colorSpec == null || colorSpec == "none" -> null
            colorSpec == "state" -> {
                val rgb = (s.attributes["rgb_color"] as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                if (s.domain == "light" && rgb != null && rgb.size >= 3) TileCardView.contrastLightColor(rgb[0], rgb[1], rgb[2])
                else HaStateColor.of(ctx, s, inactiveDefault = false)
            }
            HaStateActive.of(s) -> HaStateColor.cssColor(ctx, colorSpec)
            else -> null
        }
        // The state-display text when it changes on its own (a relative time, a running timer), for TimestampText to
        // draw again each second while on screen; null when it doesn't, or the state is hidden.
        val ticking: (EntityState, Long) -> String? = { s, now ->
            if (!showState) null
            else HaStateDisplay.of(s, content, now, ctx.haConfig(), dashUnavailable = true, name = configuredName ?: s.displayName)
                .takeIf { it.tickMs != null }?.text
        }
        fun render(s: EntityState?) {
            if (s == null && ctx.store.isMissing(eid)) {
                icon.visibility = VISIBLE
                state.visibility = VISIBLE
                state.layoutParams = (state.layoutParams as LayoutParams).apply { marginStart = ctx.px(3f) }
                icon.setIcon("mdi:alert-circle", HaStateColor.property(ctx, "red-color") ?: 0xFFF44336.toInt())
                ctx.showRelativeOr(state, null, "-", ticking)
                return
            }
            icon.visibility = if (showIcon) VISIBLE else GONE
            state.visibility = if (showState) VISIBLE else GONE
            // flex `gap: 3px` between the two, only when both show. Set through setLayoutParams, which resolves a start
            // margin into the left one: changed in place, an update (the entity found again) would keep the old gap.
            state.layoutParams = (state.layoutParams as LayoutParams).apply { marginStart = if (showIcon && showState) ctx.px(3f) else 0 }
            icon.setIcon(MdiIcons.resolveIconName(explicitIcon, s), s?.let(::iconColor) ?: ctx.theme.secondaryTextColor)
            if (s == null) { ctx.showRelativeOr(state, null, "…", ticking); return }
            val name = configuredName ?: s.displayName
            item.contentDescription = name
            ctx.showRelativeOr(state, s, HaStateDisplay.of(s, content, ctx.now(), ctx.haConfig(), dashUnavailable = true, name = name).text, ticking)
        }
        bind {
            render(ctx.store[eid])
            ctx.store.subscribe(eid) { ctx.main.post { render(ctx.store[eid]) } }
        }
        refreshers += { render(ctx.store[eid]) }
        return item
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Bound in the constructor, before attachment: the badges are drawn again, with the current state.
        if (unsubs.isEmpty()) binders.forEach { unsubs += it() } else refreshers.forEach { it() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubs.forEach { runCatching { it() } }
        unsubs.clear()
    }

    companion object {
        /** A heading's `badges`: `{type: entity, entity, icon}` objects or bare entity ids, as `(entity, icon)`. */
        fun parseBadges(arr: JSONArray?): List<Pair<String, String?>> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i)
                val eid = o?.optString("entity", "") ?: arr.optString(i, "")
                if (eid.isEmpty() || '.' !in eid) null
                else eid to o?.optString("icon", "")?.ifEmpty { null }
            }
        }
    }
}

/**
 * Native HA `markdown` card with live Jinja2 template support via `render_template`. The content goes through the
 * same pipeline as HA's `ha-markdown` ([MarkdownRenderer]): `marked`, HA's sanitizer (inline `style` and `class`
 * are dropped), then the browser defaults, HA's markdown styles and the card's card-mod sheets. The card's `"."`
 * sheet styles `ha-card` and `ha-markdown` (and its custom properties, such as `--card-text-align`, flow into the
 * Markdown); the `"ha-markdown$"` sheet styles the rendered elements. Templates in the content and in either sheet
 * re-render the card when they change. `text_only: true` drops the card surface and pads `2px 4px`, like HA.
 */
class MarkdownCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    /** The `ha-markdown-element` box the rendered content fills, rebuilt on each update. */
    val body = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; unclip() }

    /** The `ha-markdown` host: its padding comes from HA's card styles and the card's sheet. */
    private val host = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL; unclip() }
    private val renderer = MarkdownRenderer(ctx)
    private val textOnly = config.raw.optBoolean("text_only", false)
    private val hasHeader = !textOnly && config.title != null
    private var content: String? = null
    private var cardCss: String? = null
    private var cardSheet = MdSheet.EMPTY
    private var markdownCss: String? = null
    private var markdownSheet = MdSheet.EMPTY

    init {
        dropSurfaceIfTextOnly()
        // Content taller than the card's slot overflows visibly, as `ha-markdown` does in the browser (its padding
        // box is no clip): a 56 px text-only card with a big heading keeps its descenders.
        val col = object : LinearLayout(ctx.context) {
            // Laid out at its natural height even when the card's slot is shorter: a squeezed last line would
            // lose its descenders, where the browser lets the content overflow.
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else heightMeasureSpec
                super.onMeasure(widthMeasureSpec, h)
            }
        }.apply { orientation = LinearLayout.VERTICAL; unclip() }
        if (textOnly) unclip()
        if (hasHeader) {
            col.addView(TextView(ctx.context).apply {
                text = config.title
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 24f * ctx.dp)
                setTextColor(ctx.theme.primaryTextColor)
                cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, 24f)
                includeFontPadding = false
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(20f), ctx.px(16f), ctx.px(24f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        host.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(host, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val cardMod = config.raw.optJSONObject("card_mod")
        ThemeResolver.cardModStyleString(cardMod)?.takeIf { !isTemplate(it) }?.let { css ->
            cardCss = css
            cardSheet = MdSheet.parse(css)
        }
        ThemeResolver.cardModSheet(cardMod, "ha-markdown$")?.let { css ->
            if (isTemplate(css)) {
                renewing { ctx.subscribeTemplate(css) { rendered -> ctx.main.post { setMarkdownCss(rendered) } } }
            } else {
                markdownCss = css
                markdownSheet = MdSheet.parse(css)
            }
        }
        val rawContent = config.raw.optString("content", "")
        if (isTemplate(rawContent)) {
            // HA re-sends a template on reconnects and resubscribes: only a changed text is laid out again.
            renewing { ctx.subscribeTemplate(rawContent) { rendered -> ctx.main.post { if (rendered != content) { content = rendered; rerender() } } } }
        } else {
            content = rawContent
            rerender()
        }
    }

    private fun isTemplate(s: String) = "{{" in s || "{%" in s

    private fun android.view.ViewGroup.unclip() {
        clipChildren = false
        clipToPadding = false
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        syncSideClip()
    }

    /**
     * HA's markdown card is `ha-card { overflow-y: auto }` (hui-markdown-card.ts), which makes `overflow-x` auto too:
     * content wider than the card (a table whose `white-space: nowrap` cells don't fit) is cut at the card's sides, its
     * padding included. Only while something spills sideways does the card clip, and only across: its content keeps
     * overflowing past its top and bottom as before. A clip bound, unlike drawing code, is also what Android's
     * visible-rect walk (the device run's text reading) clips to.
     */
    private fun syncSideClip() {
        val want = if (spillsSideways(this, 0)) Rect(0, -SIDE_CLIP_REACH, width, height + SIDE_CLIP_REACH) else null
        if (want != clipBounds) clipBounds = want
    }

    private fun spillsSideways(group: android.view.ViewGroup, x: Int): Boolean {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c.visibility == GONE) continue
            val l = x + c.left
            if (l < 0 || l + c.width > width) return true
            if (c is android.view.ViewGroup && spillsSideways(c, l)) return true
        }
        return false
    }

    private fun dropSurfaceIfTextOnly() {
        // HA's `.text-only { background: none; border: none; box-shadow: none }` outranks card-mod's `ha-card`.
        if (textOnly) {
            dropSurface()
            elevation = 0f
        }
    }

    private fun setMarkdownCss(css: String) {
        if (css == markdownCss) return
        markdownCss = css
        markdownSheet = MdSheet.parse(css)
        rerender()
    }

    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        dropSurfaceIfTextOnly()
        val css = activeCardCss
        if (css != cardCss) {
            cardCss = css
            cardSheet = MdSheet.parse(css)
            rerender()
        } else {
            // card-mod just rebuilt the surface: the cascade's fill goes back on it.
            cascadeFill?.let { fillFromCascade(it) }
        }
    }

    /** The card's fill from the cascade (a `:has()` rule), when it has one; see [rerender]. */
    private var cascadeFill: Int? = null

    private fun rerender() {
        val md = content ?: return
        // The card's host > ha-card > ha-markdown, styled by HA's card styles and the card's "." sheet (whose `:host`
        // is that host: its custom properties, `--card-text-align` say, flow into the card).
        val classes = listOfNotNull("text-only".takeIf { textOnly }, "with-header".takeIf { hasHeader }).joinToString(" ")
        val cardHost = MdNode("hui-markdown-card", mapOf(CssSelector.HOST_ATTR to ""))
        val haCard = cardHost.add(MdNode("ha-card", if (classes.isEmpty()) emptyMap() else mapOf("class" to classes)))
        val haMarkdown = haCard.add(MdNode("ha-markdown"))
        MdCascade.apply(cardHost, renderer.defaultRootStyle(), listOf(CARD_HOST to 1, cardSheet to 2, CARD_STYLES to 3), ctx.theme.vars)
        // A card rule the surface's own reading can't place (`ha-card:has(ha-markdown) { background }`, which needs
        // the card's content): the cascade's background for ha-card fills the card.
        cascadeFill = if (!textOnly && cardCss?.contains(":has(") == true) haCard.style?.background else null
        cascadeFill?.let { fillFromCascade(it) }
        val ms = haMarkdown.style!!
        host.setPadding(
            (ms.padding[3] * ctx.dp).roundToInt(), (ms.padding[0] * ctx.dp).roundToInt(),
            (ms.padding[1] * ctx.dp).roundToInt(), (ms.padding[2] * ctx.dp).roundToInt(),
        )
        renderer.render(md, body, ms, markdownSheet)
        relayoutFromRoot()
    }

    /**
     * New content must reach a layout pass even when an ancestor still holds a layout request from an earlier pass
     * (requestLayout stops at such an ancestor, and the card would keep its old, maybe empty, size until something
     * else relaid that branch out: seen live on the tablet's horizontal stack-in-card). Marks the path up to the
     * root for layout, then asks the root for a pass.
     */
    private fun relayoutFromRoot() {
        if (!isAttachedToWindow) return
        var v: View? = this
        var top: View = this
        while (v != null) {
            v.forceLayout()
            top = v
            v = v.parent as? View
        }
        top.requestLayout()
        requestLayout()
    }

    private companion object {
        /** How far past its top and bottom the side clip reaches ([syncSideClip]): overflow there stays visible. */
        const val SIDE_CLIP_REACH = 100_000

        /** `ha-card`'s own `:host` styles: below anything card-mod says about `ha-card`. */
        val CARD_HOST = MdSheet.parse("ha-card { color: var(--primary-text-color); display: block }")

        /** `hui-markdown-card`'s styles: adopted, so they win ties against card-mod. */
        val CARD_STYLES = MdSheet.parse(
            """
            ha-markdown { display: block; padding: 16px; text-align: var(--card-text-align, inherit) }
            .with-header ha-markdown { padding: 0 16px 16px }
            .text-only ha-markdown { padding: 2px 4px }
            """.trimIndent(),
        )
    }
}

/**
 * Native HA `picture`, `picture-entity`, and `picture-glance` card.
 * With `camera_view: live` it plays the camera as HA's `ha-camera-stream` does while it's on screen (WebRTC, HLS or
 * MJPEG, [LiveCameraFeed]) over a still, falling back to a snapshot every [LiveCameraFeed.POLL_MS] when no stream
 * plays (no badge: HA draws none). A `camera.*` source without it (`auto`, HA's default) shows a snapshot refreshed
 * every [LiveCameraFeed.SNAPSHOT_MS], as HA's `hui-image` does.
 * A `picture-glance` with `entities` gets HA's row of tappable entity icons on the right of its caption bar.
 */
class PictureCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx) {
    private val img = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    /**
     * The bar's name or title, `white-space: nowrap; text-overflow: ellipsis`, cut where GeckoView cuts it: a narrow
     * picture-glance's title shows its first letters clipped where no letter fits before the "…"
     * (x-census-picture-glance-camera-ids-titled at 150 px: "F", not a lone "…").
     */
    private val caption = GeckoCutText(ctx.context).apply {
        val scaled = ctx.scaledSp(13f)
        textSize = scaled
        setTextColor(Color.WHITE)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, scaled)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    /** The footer's state, at the end when the name shows too. */
    private val stateCaption = textView(ctx, 16f, Color.WHITE, Inter.REGULAR).apply {
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }
    /** Where the picture comes from: `camera_image` when set (the entity keeps the caption and actions), else the entity. */
    private val pictureSource: String? = config.raw.optString("camera_image", "").ifEmpty { null } ?: config.entity
    private val liveEntityId: String? = pictureSource
        ?.takeIf { config.raw.optString("camera_view") == "live" || it.startsWith("camera.") }
    private val isLive = liveEntityId != null
    private var latestPicture: String? = null
    /** The live players' views, over [img] and under the caption bar. */
    private val streamHost = FrameLayout(ctx.context)
    private val feed: LiveCameraFeed? = liveEntityId?.let { id ->
        LiveCameraFeed(
            ctx, id, { latestPicture },
            stream = config.raw.optString("camera_view") == "live",
            host = streamHost,
            fitMode = config.raw.optString("fit_mode").ifEmpty { null },
            onVideoSize = { w, h -> takeAspect(w, h) },
            cardType = config.type,
            still = img,
        ) { bmp -> showBitmap(bmp) }
    }

    /** Its camera's feed, or null. Tests. */
    internal val feedForTests: LiveCameraFeed? get() = feed

    /** Width / height, from `aspect_ratio` (`16:9`, `4:3`, `50%` = height as % of width, or a decimal). */
    private val aspect: Float = parseAspectRatio(config.raw.opt("aspect_ratio")?.toString())
    /** `state_filter`: a CSS filter per state. */
    private val stateFilters: JSONObject? = config.raw.optJSONObject("state_filter")
    /**
     * Without `aspect_ratio`, hui-image is the image at full width and its own shape once it has loaded: picture,
     * picture-entity and picture-glance alike.
     */
    private val naturalAspect = !config.raw.has("aspect_ratio")
    private var imageAspect: Float? = null

    /**
     * hui-image's filter: the card's `state_filter` for the state, else `grayscale(100%)` while the entity is missing
     * or closed / locked / not_home / off.
     */
    private fun applyStateFilter(s: EntityState?) {
        val state = s?.state ?: "unavailable"
        val configured = stateFilters?.optString(state)?.takeIf { it.isNotBlank() }
        val css = configured ?: if (s == null || state in STATES_OFF) "grayscale(100%)" else null
        val filter = CssFilter.matrix(css)?.let { android.graphics.ColorMatrixColorFilter(it) }
        img.colorFilter = filter
        // hui-image filters its whole container, the live video included: its players draw in the window (a
        // TextureView, or MJPEG's image), so the stream host's layer carries the filter to them.
        if (isLive) {
            if (filter != null) {
                streamHost.setLayerType(LAYER_TYPE_HARDWARE, android.graphics.Paint().apply { colorFilter = filter })
            } else if (streamHost.layerType != LAYER_TYPE_NONE) {
                streamHost.setLayerType(LAYER_TYPE_NONE, null)
            }
        }
    }

    private fun showBitmap(bmp: android.graphics.Bitmap) {
        img.setImageBitmap(bmp)
        takeAspect(bmp.width, bmp.height)
    }

    /** Without `aspect_ratio` the card takes the picture's shape: the still's, then the live video's. */
    private fun takeAspect(width: Int, height: Int) {
        if (!naturalAspect || width <= 0 || height <= 0) return
        val a = width.toFloat() / height
        if (imageAspect == null || kotlin.math.abs(imageAspect!! - a) > 0.01f) {
            imageAspect = a
            requestLayout()
        }
    }

    init {
        addView(img, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (isLive) addView(streamHost, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val showName = config.raw.optBoolean("show_name", true)
        val showState = config.raw.optBoolean("show_state", true)
        val glanceEntities = if (config.type == "picture-glance") config.entities().filter { it.isEntity } else emptyList()
        if (config.type == "picture-entity" && (showName || showState)) {
            // hui-picture-entity-card's footer: 16 px white text on rgba(0,0,0,.3), 16 px padding; name and state
            // spread apart, or one of them centered (`.single`).
            caption.textSize = ctx.scaledSp(16f)
            caption.cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, ctx.scaledSp(16f))
            caption.gravity = Gravity.CENTER_VERTICAL or if (showName && showState) Gravity.START else Gravity.CENTER_HORIZONTAL
            val bar = if (showName && showState) {
                // `.footer.both`: the footer's ellipsis is on a flex container, which never draws one; its name and
                // state keep their whole width and, past the footer, are clipped at its padding box (PictureFooterBoth).
                caption.ellipsize = null
                PictureFooterBoth(ctx.context).apply {
                    addView(caption, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                    addView(stateCaption, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
                }
            } else {
                FrameLayout(ctx.context).apply { addView(caption, LayoutParams(MATCH_PARENT, ctx.px(48f))) }
            }
            bar.setBackgroundColor(0x4D000000)
            bar.setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            addView(bar, LayoutParams(MATCH_PARENT, ctx.px(48f), Gravity.BOTTOM))
        } else if (config.type != "picture" && (showName || showState || glanceEntities.isNotEmpty())) {
            // hui-picture-glance-card's .box: rgba(0,0,0,.3), 4 px 8 px padding, 48 px tall; the title 16 px / 500 on
            // a 32 px line 8 px in; then the entities' 40 px icon buttons in two rows, the ones that open More Info and
            // the ones that toggle, spread out as the box's `justify-content: space-between` does.
            caption.textSize = ctx.scaledSp(16f)
            caption.cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, ctx.scaledSp(16f))
            val forceDialog = config.raw.optBoolean("force_dialog", false)
            val (toggles, dialogs) = glanceEntities.partition { !forceDialog && it.entity.substringBefore('.') in ActionConfig.DOMAINS_TOGGLE }
            val bar = GlanceBar(ctx.context).apply {
                setBackgroundColor(0x4D000000)
                setPadding(ctx.px(16f), ctx.px(4f), ctx.px(8f), ctx.px(4f))
                minimumHeight = ctx.px(48f)
                addView(caption, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(dialogs, dialog = true), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                addView(buildGlanceIcons(toggles, dialog = false), ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            addView(bar, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }

        val staticImage = config.raw.optString("image", "").ifEmpty { null }
        if (staticImage != null) {
            ctx.loadImage(staticImage, this) { bmp -> if (bmp != null) showBitmap(bmp) }
        }
        // HA's picture-glance labels its bar with `title` alone (its `entity` only sets the image, the state filter and
        // the actions); the other picture cards use `name`.
        val glance = config.type == "picture-glance"
        fun label(s: EntityState?): String? = if (glance) config.title else config.name(s)
        label(null)?.let { caption.text = it }
        val eid = config.entity ?: config.raw.optString("camera_image", "").ifEmpty { null }
        // Bumped by every picture change: only the newest request lands, even when the URL came back to an older one.
        var pictureGeneration = 0
        /** Shows [pic] (the source's `entity_picture`): only the newest request may land, and none clears the image. */
        fun showPicture(pic: String?) {
            val generation = ++pictureGeneration
            latestPicture = pic
            // Live cards are refreshed by the feed; others load once per state change.
            if (isLive) return
            if (pic == null) {
                img.setImageDrawable(null)
                return
            }
            ctx.loadImage(pic, this) { bmp -> if (bmp != null && generation == pictureGeneration) showBitmap(bmp) }
        }
        if (staticImage == null && pictureSource != null && pictureSource != eid) {
            observe(pictureSource) { s -> showPicture(s?.entityPicture) }
        }
        if (eid != null) {
            isClickable = true
            setOnClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action")), eid) }
            bindHoldAction(holdActionFor(config.raw, eid), eid)
            bindDoubleTapAction(ActionConfig.doubleTap(config.raw), eid)
            // hui-picture-entity-card labels nothing itself: what a screen reader reads is its footer, and without one
            // (`show_name` and `show_state` both off) hui-image's picture, whose `alt` is the card's
            // `entity` id. The warning that replaces the picture names itself.
            val bareEntityPicture = config.type == "picture-entity" && !showName && !showState
            observe(eid) { s ->
                // hui-picture-entity-card: hui-warning instead of the picture while the entity doesn't exist.
                val notFound = config.type == "picture-entity" && showEntityNotFound(eid, s)
                if (bareEntityPicture) contentDescription = if (notFound) null else config.entity
                if (notFound) return@observe
                applyStateFilter(s)
                // hui-picture-entity-card: HA's formatEntityState, without the tile's extras ("On", not "65%").
                if (glance) {
                    // The title set above, whatever the entity's name and state. Without one the card is still named
                    // for TalkBack, after the entity it opens.
                    contentDescription = if (config.title == null) s?.displayName ?: eid else null
                } else if (config.type == "picture-entity" && showName && showState) {
                    caption.text = label(s) ?: s?.displayName ?: eid
                    stateCaption.text = s?.plainState().orEmpty()
                } else {
                    val parts = buildList {
                        if (showName) add(label(s) ?: s?.displayName ?: eid)
                        if (showState && s != null && glanceEntities.isEmpty()) add(s.plainState())
                    }
                    caption.text = parts.joinToString(" · ")
                }
                if (staticImage == null && pictureSource == eid) showPicture(s?.entityPicture)
            }
        }
    }

    /**
     * One of HA picture-glance's two icon rows: 24 dp icons in 40 dp touch targets, each with its own actions. A
     * [dialog] row's icons open More Info by default, the other row's toggle.
     */
    private fun buildGlanceIcons(entries: List<EntityRowConfig>, dialog: Boolean): LinearLayout = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        entries.forEach { entry ->
            val icon = MdiIconView(ctx.context)
            // hui-warning-element, which `_renderEntity` draws for an entity HA doesn't have, has no action handler:
            // nothing taps, holds or double taps while it shows, and the entity's actions act again once it is back.
            fun missing() = ctx.store[entry.entity] == null && ctx.store.isMissing(entry.entity)
            val target = FrameLayout(ctx.context).apply {
                isClickable = true
                isFocusable = true
                applyHaRipple(this, 999f, true)
                addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                setOnClickListener { if (!missing()) ctx.performAction(glanceTapAction(entry, dialog), entry.entity) }
                bindHoldAction(ctx, entry.holdAction ?: ActionConfig("more-info"), entry.entity) { !missing() }
                bindDoubleTapAction(ctx, entry.doubleTapAction, entry.entity) { !missing() }
            }
            addView(target, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
            observe(entry.entity) { s ->
                if (s == null && ctx.store.isMissing(entry.entity)) {
                    // `mdi:alert-outline` in `--warning-color`: the element is the icon's 24 px box with 8 px either
                    // side (`padding: 0 8px`), laid out at the row's top, not centered in a 40 px button like the
                    // wrapper beside it (parity case t-picture-glance-added-to-removed).
                    icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }
                    target.isClickable = false
                    target.isFocusable = false
                    target.contentDescription = HaText.ui("ui.card.common.entity_not_found")
                    icon.setIcon("mdi:alert-outline", haWarningColor(ctx))
                    return@observe
                }
                icon.layoutParams = (icon.layoutParams as LayoutParams).apply { gravity = Gravity.CENTER }
                target.isClickable = true
                target.isFocusable = true
                val name = s?.friendlyName ?: entry.entity
                target.contentDescription = entry.nameFor(s)?.ifEmpty { null } ?: name
                // hui-picture-glance-card: `--ha-picture-icon-button-color` (#a9a9a9), white (`state-on`) where HA's
                // `stateActive` holds: a sensor's value too, not only `on` (x-census-picture-glance-camera-ids-titled).
                val tint = if (s != null && HaStateActive.of(s)) GLANCE_ACTIVE else GLANCE_INACTIVE
                icon.setIcon(MdiIcons.resolveIconName(entry.icon, s), tint)
            }
        }
    }

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (mode == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.measureCard(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // hui-image takes the card's width inside its border: the picture's height comes from that, then the border.
        val inner = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val height = (Math.round(inner / (imageAspect ?: aspect)) + paddingTop + paddingBottom).coerceAtLeast(1)
        super.measureCard(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android calls onWindowVisibilityChanged on attach only when the window isn't GONE: read it here, so a card
        // attached to a hidden window starts nothing, and one attached to a visible window starts now.
        windowVisible = windowVisibility == VISIBLE
        followShown()
        if (feed != null) {
            viewTreeObserver.addOnScrollChangedListener(onScrolled)
            viewTreeObserver.addOnGlobalLayoutListener(onLaidOut)
            followOnScreen()
        }
    }

    override fun onDetachedFromWindow() {
        if (feed != null) {
            viewTreeObserver.removeOnScrollChangedListener(onScrolled)
            viewTreeObserver.removeOnGlobalLayoutListener(onLaidOut)
        }
        // The card went: its players close (it starts afresh if it comes back).
        feed?.stop()
        super.onDetachedFromWindow()
    }

    private val visibleRect = android.graphics.Rect()
    private val onScrolled = android.view.ViewTreeObserver.OnScrollChangedListener { followOnScreen() }
    private val onLaidOut = android.view.ViewTreeObserver.OnGlobalLayoutListener { followOnScreen() }

    /**
     * Whether any of the card is inside the window (a scrolled view clips the rest): a camera scrolled out of sight
     * stops drawing, and its slot goes to one on screen ([LiveCameraFeed.setOnScreen]). A hidden card counts as on
     * screen here: [followShown] pauses it.
     */
    private fun followOnScreen() {
        val f = feed ?: return
        if (!isAttachedToWindow) return
        val on = !isShown || width == 0 || height == 0 || getGlobalVisibleRect(visibleRect)
        guarded("camera") { f.setOnScreen(on) }
    }

    /**
     * A cached view that is hidden (another view shown, HA's own page in front) stays attached: its players pause
     * until it shows again, and a card that was never on screen opens none.
     */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isAttachedToWindow) followShown()
    }

    /** Whether the window shows: false while it's gone (the panel's screen off, the app in the background). */
    private var windowVisible = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == VISIBLE
        if (isAttachedToWindow) followShown()
    }

    /** Plays (starting if it hasn't) while the card and its window show, and pauses otherwise. */
    private fun followShown() {
        val f = feed ?: return
        guarded("camera") {
            if (isShown && windowVisible) {
                f.start()
                f.setActive(true)
            } else {
                f.setActive(false)
            }
        }
    }

    /**
     * Starts a live camera as its view builds, before the view is attached ([VitroView] calls it for a card its build
     * shows), when the connection knows the camera's capabilities: its players open and connect while the rest of the
     * view builds, rather than once it's on screen. Attached, it plays or pauses as usual ([followShown]); one the
     * build never attached (a card replaced or dropped) closes what it opened on the next turn of the main loop.
     */
    internal fun startEarly() {
        val f = feed ?: return
        if (isAttachedToWindow || !f.capabilitiesKnown) return
        guarded("camera") { f.start() }
        ctx.main.post { if (!isAttachedToWindow) guarded("camera") { f.stop() } }
    }

    override fun onCardFailed() {
        feed?.stop()
    }

    internal companion object {
        private const val GLANCE_INACTIVE = 0xFFA9A9A9.toInt()
        private const val GLANCE_ACTIVE = Color.WHITE

        /**
         * picture-glance's per-icon `tap_action`: the configured one, else what its row does, `more-info` in the
         * [dialog] row (every domain outside HA's DOMAINS_TOGGLE, or all of them with `force_dialog`), `toggle` in the other.
         */
        fun glanceTapAction(entry: EntityRowConfig, dialog: Boolean): ActionConfig =
            entry.tapAction ?: ActionConfig(if (dialog) "more-info" else "toggle")

        const val DEFAULT_ASPECT = 16f / 9f
        /** hui-image's STATES_OFF: the states its default grey filter applies to. */
        private val STATES_OFF = setOf("closed", "locked", "not_home", "off")

        fun parseAspectRatio(raw: String?): Float {
            val s = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (s.isEmpty()) return DEFAULT_ASPECT
            val ratio = when {
                s.endsWith("%") -> s.dropLast(1).trim().toFloatOrNull()?.let { if (it > 0f) 100f / it else null }
                ':' in s || 'x' in s -> {
                    val parts = s.split(':', 'x')
                    val w = parts.getOrNull(0)?.trim()?.toFloatOrNull()
                    val h = parts.getOrNull(1)?.trim()?.toFloatOrNull()
                    if (w != null && h != null && h > 0f) w / h else null
                }
                else -> s.toFloatOrNull()
            }
            return ratio?.takeIf { it.isFinite() && it > 0f } ?: DEFAULT_ASPECT
        }
    }
}

/**
 * Native Tier 2 fast-path for `custom:mushroom-chips-card`: entity, template, weather, light, action, menu, back
 * and spacer chips. Template chips render `content`, `icon` and `icon_color` live through `render_template`;
 * `conditional` chips (`conditions` + `chip`) show and hide with the entities they reference. Like Mushroom, a
 * chip's own `visibility` and `card_mod` are ignored. The card is Mushroom's bare `ha-card` around a wrapping flex
 * row (`gap: --chip-spacing`, `alignment` start / end / center / justify); each chip follows [ChipStyle]. Mushroom
 * makes `alignment` a class (`align-<value>`) that only end, center and justify style, so any other value is start.
 */
class MushroomChipsCardView(private val ctx: VitroCardContext, config: CardConfig) : ViewGroup(ctx.context) {
    private val subscriptions = ArrayList<() -> Unit>()

    /** Every subscription as a way to make it again: a view that is detached and attached again listens again. */
    private val binders = ArrayList<() -> (() -> Unit)>()

    /** Conditional chips whose rules read the clock or the user: re-checked on a timer while attached. */
    private val timedRefreshes = ArrayList<() -> Unit>()

    /** The chips' conditions with `time` rules: the next check also comes just after their next bound. */
    private val timedConditions = ArrayList<VisibilityCondition>()
    private val timedTick = object : Runnable {
        override fun run() {
            timedRefreshes.forEach { it() }
            postDelayed(this, nextTimedCheck())
        }
    }

    private fun nextTimedCheck(): Long =
        minOf(TIMED_CHECK_MS, VisibilityCondition.msUntilNextTimeBound(timedConditions) ?: TIMED_CHECK_MS)

    private fun bind(binder: () -> (() -> Unit)) {
        binders += binder
        subscriptions += binder()
    }

    private val style = ChipStyle.resolve(ctx, ownVars(ctx, config))
    private val alignment = config.raw.optString("alignment")
    /** A chip length in device px, rounded. */
    private fun chipPx(v: Float): Int = Math.round(v * ctx.dp)

    /**
     * `gap: --chip-spacing` in fractional device px. GeckoView lays the row out at fractional px and snaps each chip's
     * edges to device pixels, so chips sit at their exact offsets ([onLayout]); rounding each piece made every chip
     * a pixel or two wider than HA's, adding up along a row until it wrapped earlier.
     */
    private val spacingF = style.spacing * ctx.dp
    private val spacers = HashSet<View>()

    /**
     * Chips hidden because their entity doesn't exist ([buildChip]), and conditional chips whose conditions fail.
     * Declared before `init`, whose chips render first.
     */
    private val missingChips = HashSet<View>()
    private val conditionHiddenChips = HashSet<View>()

    init {
        // card_mod's padding on the chips card's `ha-card` (Mushroom's own is none).
        ThemeResolver.parseCardMod(config.raw.optJSONObject("card_mod"), ctx.theme.vars).paddingInsets?.let { p ->
            setPadding(ctx.px(p.left), ctx.px(p.top), ctx.px(p.right), ctx.px(p.bottom))
        }
        val chips = config.raw.optJSONArray("chips")
        if (chips != null) {
            for (i in 0 until chips.length()) chips.optJSONObject(i)?.let(::addChip)
        }
    }

    /**
     * The card's own custom properties, with `var()` resolved against the theme, the enclosing cards' variables
     * and the card's other declarations (a second pass, so `--a: var(--b)` on the same card works).
     */
    private fun ownVars(ctx: VitroCardContext, config: CardConfig): Map<String, String> {
        val mod = config.raw.optJSONObject("card_mod")
        // The same scopes as `theme + card vars` and `+ its own`, reusing a map when there's nothing to add, so a
        // parse already made (by the card's surface, or the first pass) is reused.
        val outer = if (ctx.cardVars.isEmpty()) ctx.theme.vars else ctx.theme.vars + ctx.cardVars
        val first = ThemeResolver.parseCardMod(mod, outer).customProperties
        return if (first.isEmpty()) first else ThemeResolver.parseCardMod(mod, outer + first).customProperties
    }

    /**
     * Shows [chip] unless its entity is missing or its conditions fail. A conditional chip that fails is hidden
     * (`display: none`) and leaves the row. A chip whose entity doesn't exist renders `nothing` but its element stays
     * a flex item, as wide and tall as nothing, so the row's `gap` still falls on both sides of it: the next chip
     * starts 8 px in (t-mushroom-chips-added-to-removed, in GeckoView and Chromium alike). It's laid out at 0 x 0.
     */
    private fun syncChipVisibility(chip: View) {
        val v = when (chip) {
            in conditionHiddenChips -> GONE
            in missingChips -> INVISIBLE
            else -> VISIBLE
        }
        if (chip.visibility != v) {
            chip.visibility = v
            requestLayout()
        }
    }

    private fun addChip(c: JSONObject) {
        val conditional = c.optString("type") == "conditional"
        val inner = if (conditional) c.optJSONObject("chip") ?: return else c
        val conditions = if (conditional) VisibilityCondition.parseList(c.optJSONArray("conditions")) else emptyList()
        val view = if (inner.optString("type") == "spacer") {
            View(ctx.context).also { spacers += it; addView(it, LayoutParams(0, 1)) }
        } else {
            buildChip(inner).also { addView(it, LayoutParams(WRAP_CONTENT, WRAP_CONTENT)) }
        }
        if (conditions.isEmpty()) return
        val widthDp = ctx.context.resources.configuration.screenWidthDp.takeIf { it > 0 } ?: 1024
        fun refresh() {
            val uid = ctx.haUser().optString("id", "").ifEmpty { null }
            val nowMs = ctx.now()
            val show = conditions.all { VisibilityCondition.evaluateAt(it, nowMs, { id -> ctx.store[id] }, widthDp, uid) }
            if (show) conditionHiddenChips -= view else conditionHiddenChips += view
            syncChipVisibility(view)
        }
        refresh()
        val ids = LinkedHashSet<String>()
        conditions.forEach { it.referencedEntities(ids) }
        ids.forEach { id ->
            bind {
                refresh()
                ctx.store.subscribe(id) { ctx.main.post { refresh() } }
            }
        }
        if (conditions.any { it.dependsOnTime() || it.dependsOnUser() }) timedRefreshes += ::refresh
        conditions.filterTo(timedConditions) { it.dependsOnTime() }
    }

    /** A child's flex main size in fractional device px: a chip's exact width ([ChipView.exactWidth]), a spacer's 0. */
    private fun widthOf(v: View): Float = when {
        v in spacers || v in missingChips -> 0f
        v is ChipView -> v.exactWidth
        else -> v.measuredWidth.toFloat()
    }

    /** The visible children split into flex lines, as `flex-wrap: wrap` breaks them for [innerWidth]. */
    private fun lines(innerWidth: Float): List<List<View>> {
        val out = ArrayList<List<View>>()
        var line = ArrayList<View>()
        var used = 0f
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            val w = widthOf(v)
            val need = if (line.isEmpty()) w else used + spacingF + w
            if (line.isNotEmpty() && need > innerWidth + FIT_SLACK) {
                out += line; line = ArrayList(); used = w
            } else {
                used = need
            }
            line += v
        }
        if (line.isNotEmpty()) out += line
        return out
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val unbounded = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
        val innerPx = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val inner = if (unbounded) Float.MAX_VALUE else innerPx.toFloat()
        val childSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v.visibility == GONE) continue
            if (v in spacers) {
                v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1, MeasureSpec.EXACTLY))
                continue
            }
            if (v in missingChips) {
                v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY))
                continue
            }
            if (v !is ChipView) {
                v.measure(childSpec, childSpec)
                continue
            }
            // flex-shrink: 1: a chip wider than the whole row shrinks to it and its label wraps (Mushroom's chip has no
            // `white-space: nowrap`), as HA draws a long weather chip in a narrow column. The row sets the width it
            // lays the chip out at, so a measurement Android serves from its cache can't leave a stale one behind.
            val natural = v.naturalWidth()
            val over = !unbounded && natural > inner + FIT_SLACK
            v.wraps = over
            v.exactWidth = if (over) innerPx.toFloat() else natural
            v.measure(if (over) MeasureSpec.makeMeasureSpec(innerPx, MeasureSpec.AT_MOST) else childSpec, childSpec)
        }
        val ls = lines(inner)
        var h = 0f
        var maxW = 0f
        ls.forEachIndexed { i, line ->
            if (i > 0) h += spacingF
            h += line.maxOf { if (it in spacers) 0 else it.measuredHeight }
            maxW = maxOf(maxW, line.fold(0f) { sum, v -> sum + widthOf(v) } + spacingF * (line.size - 1))
        }
        val w = if (unbounded) Math.round(maxW) + paddingLeft + paddingRight else width
        setMeasuredDimension(w, resolveSize(Math.round(h) + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val inner = (r - l - paddingLeft - paddingRight).coerceAtLeast(0).toFloat()
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = paddingTop.toFloat()
        for (line in lines(inner)) {
            val lineH = line.maxOf { if (it in spacers) 0 else it.measuredHeight }
            val content = line.fold(0f) { sum, v -> sum + widthOf(v) } + spacingF * (line.size - 1)
            val free = (inner - content).coerceAtLeast(0f)
            val nSpacers = line.count { it in spacers }
            // Spacer chips grow (flex-grow: 1) and take the free space; otherwise `justify-content` places the line.
            var x = when {
                nSpacers > 0 -> 0f
                alignment == "end" -> free
                alignment == "center" -> free / 2f
                else -> 0f
            }
            val between = if (nSpacers == 0 && alignment == "justify" && line.size > 1) free / (line.size - 1) else 0f
            val top = Math.round(y)
            for (v in line) {
                val w = if (v in spacers) free / nSpacers else widthOf(v)
                // Both edges snapped to the device pixel they fall on, as GeckoView snaps a box laid out at fractions.
                val start = if (rtl) paddingLeft + inner - x - w else paddingLeft + x
                // align-items: flex-start: chips sit at the top of the line.
                v.layout(Math.round(start), top, Math.round(start + w), top + when (v) { in spacers -> 1; in missingChips -> 0; else -> v.measuredHeight })
                x += w + spacingF + between
            }
            y += lineH + spacingF
        }
    }

    /** An icon-only chip's name: its entity's, else its type's ("Back", "Menu"). */
    private fun chipName(c: JSONObject, type: String): String =
        c.optString("entity", "").ifEmpty { null }?.let { ctx.store[it]?.displayName ?: it }
            ?: c.optString("name", "").ifEmpty { null }
            ?: type.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /**
     * One chip: Mushroom's `ha-card` in `mushroom-chip`, laid out as GeckoView, the web engine panels run, lays it out
     * (the device run measures it). `box-sizing: content-box` puts the border outside `--chip-height`, and GeckoView
     * snaps a border's width down to whole device pixels before layout: at 1.5x a 1 px border is 1 device px on each
     * side, so the chip is 54 + 2 = 56 px (37.33 CSS px). Its width is the sum of its parts at fractional px (borders,
     * `--chip-padding`, the icon, the 0.15em gap and the label's advance), and [MushroomChipsCardView.onLayout] snaps
     * its edges. Chromium keeps the 1 px in layout (38 CSS px, 57 device px), which is what Vitro drew before.
     *
     * The background fills the whole border box under the border (CSS's `background-clip: border-box`), and the
     * border is drawn over it: a stroke inset by half its width over a fill inset the same way left the border's
     * pixels half over the page, a darker ring than HA's.
     */
    private inner class ChipView(val border: Int, radiusPx: Float) : LinearLayout(ctx.context) {
        val icon = MdiIconView(ctx.context)
        val label = TextView(ctx.context)

        /** The chip's width in fractional device px, as the row lays it out (after any shrink). Set by the row. */
        var exactWidth = 0f

        /**
         * The chip's content width in fractional device px: borders, `--chip-padding`, the icon, the 0.15em gap and the
         * label's advance, at least `min-width`. Worked out from the chip's state alone, never from a measurement.
         */
        fun naturalWidth(): Float {
            val dp = ctx.dp
            val hasIcon = icon.visibility != GONE
            val hasLabel = label.visibility != GONE
            val gap = if (hasIcon && hasLabel) style.height * 0.15f * dp else 0f
            val text = if (hasLabel) android.text.Layout.getDesiredWidth(label.text, label.paint) else 0f
            return maxOf(
                2 * border + 2 * style.paddingX * dp + (if (hasIcon) style.iconSize * dp else 0f) + gap + text,
                minimumWidth.toFloat(),
            )
        }

        /**
         * True while the row shrinks this chip ([MushroomChipsCardView.onMeasure]), so its label may wrap: `line-height:
         * 1` puts its lines a font size apart. A label on one line keeps its own box, which HA centers the same way.
         * Set by the row, not in [onMeasure], which measures a shrinking chip twice a pass.
         */
        var wraps = false
            set(value) {
                if (field == value) return
                field = value
                val fm = label.paint.fontMetricsInt
                label.setLineSpacing(if (value) label.textSize - (fm.descent - fm.ascent) else 0f, 1f)
            }

        private val outerHeight = chipPx(style.height) + 2 * border
        private val stroke: GradientDrawable? = if (border > 0) {
            GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(Color.TRANSPARENT)
                setStroke(border, style.borderColor)
            }
        } else {
            null
        }

        init {
            orientation = HORIZONTAL
            // The chip's flex row starts its content at the left (`.content` is no wider than what it holds), which
            // also puts a chip narrower than its min-width's content at the start, as HA does.
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = radiusPx
                setColor(style.background)
            }
            setWillNotDraw(stroke == null)
            // min-width: var(--chip-height), content-box.
            minimumHeight = outerHeight
            minimumWidth = outerHeight
            setPadding(chipPx(style.paddingX) + border, border, chipPx(style.paddingX) + border, border)
            // The label's advance can pass the rounded padding by a pixel: the chip's own width is the exact one.
            clipToPadding = false
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val rowH = height - paddingTop - paddingBottom
            // align-items: center puts the 27 px icon 13.5 px down the 54 px row, and GeckoView draws it from the
            // pixel that rounds to (14); LinearLayout's centering floors it (13), a pixel high.
            if (icon.visibility != GONE) {
                val top = paddingTop + Math.round((rowH - icon.measuredHeight) / 2f)
                icon.offsetTopAndBottom(top - icon.top)
            }
            if (label.visibility != GONE && label.layout != null) {
                val baseline = labelBaseline(rowH, label.lineCount)
                label.offsetTopAndBottom(baseline - (label.top + label.baseline))
            }
        }

        /**
         * Where GeckoView draws the label's first baseline, from the chip's top. Mushroom's label is a span with
         * `line-height: 1` (chip.ts 100–105) in `.content`'s `align-items: center` row (79–87), so its lines are one
         * font size tall each and centered in the row at fractional px; each line's baseline is its half-leading plus
         * the font's ascent down, and GeckoView draws text from the baseline rounded to a device pixel. At 1.5x the
         * 16.2 px Roboto line's baseline is 1 + 27 + (15.03 - 3.96) / 2 = 33.54 px down, so 34. Android centers the
         * TextView's whole-pixel font box (ascent 15, descent 4) and floors it: 33, the label a pixel high.
         */
        private fun labelBaseline(rowH: Int, lines: Int): Int {
            val fm = label.paint.fontMetrics
            val ascent = -fm.ascent
            val lineH = label.textSize
            val firstLineTop = paddingTop + (rowH - lines.coerceAtLeast(1) * lineH) / 2f
            return Math.round(firstLineTop + (lineH - (ascent + fm.descent)) / 2f + ascent)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            stroke?.setBounds(0, 0, width, height)
            stroke?.draw(canvas)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val natural = naturalWidth()
            val size = MeasureSpec.getSize(widthMeasureSpec)
            val shrink = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && natural > size
            val width = if (shrink) size.toFloat() else natural
            val inner = if (shrink) MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            super.onMeasure(inner, MeasureSpec.makeMeasureSpec(outerHeight, MeasureSpec.EXACTLY))
            // height: var(--chip-height): a label of more lines than fit overflows it, as HA's does.
            setMeasuredDimension(Math.round(width), outerHeight)
        }
    }

    private fun buildChip(c: JSONObject): LinearLayout {
        val type = c.optString("type", "entity")
        val st = style
        // GeckoView snaps a border width down to whole device pixels, never under one ([ChipView]).
        val border = if (st.borderWidth > 0f) (st.borderWidth * ctx.dp).toInt().coerceAtLeast(1) else 0
        val radiusPx = ctx.dp * st.radius
        val chip = ChipView(border, radiusPx).apply {
            isClickable = true
            applyHaRipple(this, radiusPx, ctx.theme.dark)
        }
        val icon = chip.icon
        val label = chip.label.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, st.fontSize * ctx.dp * ctx.theme.fontScale)
            setTextColor(st.textColor)
            cssTypeface = MdFonts.typeface(ctx.context, st.fontWeight, false, null, st.fontSize)
            includeFontPadding = false
        }
        val iconSize = chipPx(st.iconSize)
        // ::slotted(*:not(:last-child)) { margin-right: 0.15em }: the gap after the icon when a label follows.
        val iconLp = LinearLayout.LayoutParams(iconSize, iconSize)
        chip.addView(icon, iconLp)
        chip.addView(label, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        fun syncGap() {
            // An icon kept INVISIBLE (the weather chip's empty picture) keeps its box, and the gap after it, as the
            // empty <svg> does in the chip's flex row.
            iconLp.marginEnd = if (label.visibility == VISIBLE && icon.visibility != GONE) chipPx(st.height * 0.15f) else 0
            icon.layoutParams = iconLp
        }
        fun setLabel(raw: String) {
            // white-space: normal: HA's span folds runs of spaces, tabs and newlines into one space (a template's
            // "Temperature\nHumidity" reads on one line), and only a chip the row shrinks wraps. No-break spaces stay.
            val text = raw.replace(CSS_WHITESPACE, " ").trim(' ')
            label.text = text
            label.visibility = if (text.isEmpty()) GONE else VISIBLE
            // A chip with an icon alone is named for TalkBack after its entity, or what it does.
            chip.contentDescription = if (text.isEmpty()) chipName(c, type) else null
            syncGap()
        }

        val eid = c.optString("entity", "").ifEmpty { null }
        val defaultTap = when {
            type == "back" || type == "menu" || type == "action" -> "none"
            eid != null -> "more-info"
            else -> "none"
        }
        val tap = ActionConfig.parse(c.optJSONObject("tap_action"), defaultTap)
        chip.setOnClickListener { ctx.performAction(tap, eid) }
        chip.bindHoldAction(ctx, ActionConfig.parse(c.optJSONObject("hold_action"), "none"), eid)
        chip.bindDoubleTapAction(ctx, ActionConfig.doubleTap(c), eid)
        val staticColor = MushroomColors.parse(c.optString("icon_color", "").takeUnless(::isTemplate), ctx.theme)

        when (type) {
            "template" -> {
                var iconName = "mdi:home"
                var iconColor: Int? = null
                fun paintIcon() = icon.setIcon(iconName.ifBlank { "mdi:home" }, iconColor ?: st.textColor)
                bindChipField(c, "content", eid) { setLabel(it) }
                bindChipField(c, "icon", eid) { iconName = it; icon.visibility = if (it.isBlank()) GONE else VISIBLE; syncGap(); paintIcon() }
                bindChipField(c, "icon_color", eid) { iconColor = MushroomColors.parse(it, ctx.theme); paintIcon() }
                if (c.optString("icon").isBlank()) icon.visibility = GONE
                syncGap()
                paintIcon()
            }
            "back", "menu", "action" -> {
                val fallback = when (type) {
                    "back" -> "mdi:arrow-left"
                    "menu" -> "mdi:menu"
                    else -> "mdi:flash"
                }
                icon.setIcon(c.optString("icon", "").ifEmpty { fallback }, staticColor ?: st.textColor)
                setLabel("")
            }
            else -> if (eid != null) {
                val render: (EntityState?) -> Unit = render@{ s ->
                    // Mushroom's entity, light, alarm and weather chips render `nothing` while their entity doesn't
                    // exist: an empty flex item until it does ([syncChipVisibility]).
                    if (s == null && ctx.store.isMissing(eid)) missingChips += chip else missingChips -= chip
                    syncChipVisibility(chip)
                    if (chip in missingChips) return@render
                    if (type == "weather") {
                        // Mushroom's weather chip: its copy of HA's weather picture (night variant), then the
                        // conditions and the temperature, each only when asked for, joined by " ⸱ ".
                        icon.setIcon(MdiIcons.weatherIcon(s?.state.orEmpty()), staticColor ?: ctx.theme.stateIconColor)
                        val picture = s?.let { HaWeatherSvg.forCondition(it.state, night = true, vars = ctx.theme.vars, mushroom = true) }
                        icon.picture = picture
                        // weather-chip.ts draws `getWeatherStateSVG(state)` alone: for a state with no picture
                        // (unavailable, unknown) that's an empty <svg>, which keeps its box but draws nothing.
                        icon.visibility = if (picture == null && s != null) INVISIBLE else VISIBLE
                        setLabel(weatherChipLabel(c, s))
                    } else {
                        // Mushroom's entity chip: `ha-state-icon.active { color: var(--color) }`, where `--color` is
                        // only its `icon_color`; otherwise the icon takes the chip's text color (--primary-text-color),
                        // whatever the state (a person at home, a light that is on: parity case mushroom-chips-person).
                        val tint = staticColor?.takeIf { s != null && mushroomActive(s) } ?: ctx.theme.primaryTextColor
                        icon.setIcon(MdiIcons.resolveIconName(c.optString("icon", "").ifEmpty { null }, s), tint)
                        setLabel(
                            when (c.optString("content_info", "state")) {
                                "name" -> c.optString("name", "").ifEmpty { s?.friendlyName ?: eid }
                                "last-changed" -> s?.relativeLastChanged(ctx.now() / 1000.0).orEmpty()
                                "last-updated" -> s?.let { it.copy(lastChanged = it.lastUpdated.takeIf { u -> u > 0.0 } ?: it.lastChanged) }
                                    ?.relativeLastChanged(ctx.now() / 1000.0).orEmpty()
                                "none" -> ""
                                // Mushroom's entity chip: HA's formatEntityState, without the tile's extras.
                                else -> s?.plainState() ?: "…"
                            },
                        )
                        // Its `state` info draws a timestamp sensor's, a scene's or a button's state relative.
                        if (c.optString("content_info", "state") !in setOf("name", "last-changed", "last-updated", "none")) {
                            ctx.showRelativeOr(label, s, label.text.toString(), TimestampText.MUSHROOM)
                        }
                    }
                }
                bind {
                    render(ctx.store[eid])
                    ctx.store.subscribe(eid) { s -> ctx.main.post { render(s) } }
                }
            } else if (type in ENTITY_CHIPS) {
                // The same chips with no `entity` at all: `render()` returns `nothing` before it reads one (entity-chip.ts
                // 68, weather-chip.ts 57, light-chip.ts and alarm-control-panel-chip.ts 69), so the element is an empty
                // flex item, as for an entity that doesn't exist (s-chip-entity-entity-unset, s-chip-weather-entity-unset).
                missingChips += chip
                syncChipVisibility(chip)
            } else {
                icon.setIcon(c.optString("icon", "mdi:home"), staticColor ?: ctx.theme.primaryColor)
                setLabel(c.optString("content", "").takeUnless(::isTemplate).orEmpty())
            }
        }
        return chip
    }

    /** Applies a chip field now when static, or every time HA re-renders it when it is a template. */
    private fun bindChipField(c: JSONObject, key: String, entityId: String?, apply: (String) -> Unit) {
        val raw = c.optString(key, "")
        if (isTemplate(raw)) {
            apply("")
            bind {
                ctx.subscribeTemplate(withEntityVariable(raw, entityId)) { rendered ->
                    ctx.main.post { apply(rendered.trim()) }
                }
            }
        } else {
            apply(raw)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (subscriptions.isEmpty()) binders.forEach { subscriptions += it() }
        if (timedRefreshes.isNotEmpty()) {
            timedRefreshes.forEach { it() }
            removeCallbacks(timedTick)
            postDelayed(timedTick, nextTimedCheck())
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(timedTick)
        subscriptions.forEach { runCatching { it() } }
        subscriptions.clear()
    }

    private companion object {
        /** How often a time- or user-gated chip re-checks; the user arrives after the first render. */
        const val TIMED_CHECK_MS = 15_000L

        /** How far past the row a run of chips may reach and still fit: GeckoView's layout unit, 1/60 CSS px. */
        const val FIT_SLACK = 0.02f

        /** CSS's white space, which `white-space: normal` collapses: space, tab, line feed, carriage return, form feed. */
        val CSS_WHITESPACE = Regex("[ \t\n\r\u000C]+")

        /** Mushroom's chips that render `nothing` without an `entity` (the default `type` is `entity`). */
        val ENTITY_CHIPS = setOf("entity", "weather", "light", "alarm-control-panel")
    }
}

/**
 * Where HA's brightness slider sits for a `brightness` (0..255): `max(round(b * 100 / 255), 1)` percent on a 1..100
 * slider, so 5 % is (5 - 1) / 99 of the way.
 */
internal fun brightnessFraction(brightness: Int): Float =
    (maxOf((brightness * 100f / 255f).roundToInt(), 1) - 1) / 99f

/** HA's `lightSupportsBrightness`: a supported color mode other than `onoff` (and `unknown`). */
internal fun lightSupportsBrightness(s: EntityState): Boolean =
    (s.attributes["supported_color_modes"] as? List<*>)?.any { it in BRIGHTNESS_MODES } == true

private val BRIGHTNESS_MODES = setOf("brightness", "color_temp", "hs", "xy", "rgb", "rgbw", "rgbww", "white")

/**
 * Mushroom's weather chip label: HA's state display when `show_conditions`, then the temperature attribute as HA's
 * `formatEntityAttributeValue` writes it when `show_temperature` (both off by default), joined by " ⸱ ".
 */
internal fun weatherChipLabel(c: JSONObject, s: EntityState?): String {
    if (s == null) return ""
    val parts = ArrayList<String>(2)
    if (c.optBoolean("show_conditions", false)) parts += s.plainState()
    if (c.optBoolean("show_temperature", false)) {
        val raw = s.attributes["temperature"]
        val v = (raw as? Number)?.toDouble() ?: raw?.toString()?.toDoubleOrNull()
        val unit = s.attributes["temperature_unit"]?.toString().orEmpty()
        when {
            v != null -> parts += HaDisplay.formatValue(v, 3) + when (unit) { "" -> ""; "%", "°" -> unit; else -> " $unit" }
            raw != null -> parts += raw.toString()
            // formatEntityAttributeValue of a missing attribute: HA's "Unknown".
            else -> parts += HaText.ui("state.default.unknown").ifEmpty { "Unknown" }
        }
    }
    return parts.joinToString(" \u2E31 ")
}

/** The 3 dp playback progress line along the bottom of the media card, filled in the theme's primary color. */
internal class MediaProgressView(private val ctx: VitroCardContext) : View(ctx.context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var fraction = 0f
    private var onArt = false

    fun setFraction(value: Float, overArtwork: Boolean) {
        if (value == fraction && overArtwork == onArt) return
        fraction = value
        onArt = overArtwork
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        track.color = CardSurface.withAlpha(if (onArt) Color.WHITE else ctx.theme.primaryTextColor, 0.18f)
        fill.color = ctx.theme.primaryColor
        canvas.drawRect(0f, 0f, w, h, track)
        canvas.drawRect(0f, 0f, w * fraction, h, fill)
    }
}

/**
 * Mushroom's chip variables for one chips card, in CSS px: `--chip-height` (36), `--chip-padding` (`0 0.25em`),
 * `--chip-icon-size` (0.5em), `--chip-font-size` (0.3em), `--chip-font-weight` (bold), `--chip-spacing` (8),
 * `--chip-border-radius` (19), `--chip-background`, `--chip-border-width` / `-color` (the card's) and the text and
 * icon color (`--primary-text-color`). Each is read from the card's own and inherited `card_mod` variables, then
 * the theme, then the theme's `--mush-chip-*`, then Mushroom's default; `em` is the chip height, as Mushroom sets
 * `font-size: var(--chip-height)` on the chip.
 */
internal class ChipStyle(
    val height: Float,
    val paddingX: Float,
    val iconSize: Float,
    val fontSize: Float,
    val fontWeight: Int,
    val spacing: Float,
    val radius: Float,
    val background: Int,
    val borderWidth: Float,
    val borderColor: Int,
    val textColor: Int,
) {
    companion object {
        private val CHIP_LENGTH = Regex("""^(-?[\d.]+)(px|em|rem)?$""")
        private val CHIP_SPACES = Regex("""\s+""")

        fun resolve(ctx: VitroCardContext, own: Map<String, String>): ChipStyle {
            val theme = ctx.theme
            val vars = theme.vars + ctx.cardVars + own
            fun raw(name: String): String? = (vars["chip-$name"] ?: vars["mush-chip-$name"])
                ?.let { ThemeResolver.resolveValue(it, vars, 0) }?.trim()?.takeIf { it.isNotEmpty() }
            fun len(v: String?, em: Float): Float? {
                val m = CHIP_LENGTH.find(v?.trim().orEmpty()) ?: return null
                val n = m.groupValues[1].toFloatOrNull() ?: return null
                return when (m.groupValues[2]) { "em" -> n * em; "rem" -> n * 16f; else -> n }
            }
            fun color(v: String?): Int? {
                val s = v?.trim()?.lowercase(Locale.ROOT) ?: return null
                return if (s == "none" || s == "transparent") 0 else ThemeResolver.parseColor(s)
            }
            fun varColor(vararg names: String): Int? =
                names.firstNotNullOfOrNull { n -> vars[n]?.let { color(ThemeResolver.resolveValue(it, vars, 0)) } }
            val h = len(raw("height"), 16f) ?: 36f
            val pad = raw("padding")?.split(CHIP_SPACES)?.let { p -> len(p.getOrNull(1) ?: p[0], h) } ?: (0.25f * h)
            val weight = when (val w = raw("font-weight")?.lowercase(Locale.ROOT)) {
                null, "bold" -> 700
                "normal" -> 400
                else -> w.toIntOrNull()?.coerceIn(100, 900) ?: 700
            }
            val text = varColor("primary-text-color") ?: theme.primaryTextColor
            return ChipStyle(
                height = h,
                paddingX = pad,
                iconSize = len(raw("icon-size"), h) ?: (0.5f * h),
                fontSize = len(raw("font-size"), h) ?: (0.3f * h),
                fontWeight = weight,
                spacing = len(raw("spacing"), h) ?: 8f,
                radius = len(raw("border-radius"), h) ?: 19f,
                background = color(raw("background")) ?: varColor("ha-card-background", "card-background-color") ?: theme.cardBackgroundColor,
                borderWidth = len(raw("border-width"), h) ?: vars["ha-card-border-width"]?.let { len(ThemeResolver.resolveValue(it, vars, 0), h) } ?: theme.cardBorderWidthDp,
                borderColor = color(raw("border-color")) ?: varColor("ha-card-border-color", "divider-color") ?: theme.cardBorderColor,
                textColor = text,
            )
        }
    }
}

/** A bitmap center-cropped into the circle that fills its bounds, as CSS `object-fit: cover` in a round box. */
internal class CircleCropDrawable(private val bitmap: android.graphics.Bitmap) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
    }
    private val matrix = android.graphics.Matrix()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.left + (w - bitmap.width * scale) / 2f, bounds.top + (h - bitmap.height * scale) / 2f)
        paint.shader.setLocalMatrix(matrix)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), minOf(b.width(), b.height()) / 2f, paint)
    }

    override fun getIntrinsicWidth() = bitmap.width
    override fun getIntrinsicHeight() = bitmap.height
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * hui-picture-entity-card's footer with both the name and the state (`.footer.both`, hui-picture-entity-card.ts:142-146
 * and 251-274, frontend 20261125.1): `display: flex; justify-content: space-between`, `nowrap; overflow: hidden`, 16 px
 * padding, `position: absolute; left: 0; right: 0`. Its `text-overflow: ellipsis` is on the flex container, whose items
 * are blocks of their own, so no "…" is ever drawn (TextOverflow.cpp:809-814 and 839-850, FIREFOX_159_0_RELEASE). Each
 * item keeps its whole text (`min-width: auto` is its nowrap line), so the name sits at the start and the state at the
 * end while both fit; past that, the free space is negative, `space-between` packs them from the start, and the state
 * follows the name straight on. The footer clips them at its padding box (Gecko's scroll port, inside the border:
 * [dev.glassworks.engine.vitro.ui.GeckoTextCut.clipEdge]), that is the card's edge and not its 16 px padding: hence
 * `clipToPadding = false`.
 */
internal class PictureFooterBoth(context: android.content.Context) : ViewGroup(context) {
    init {
        clipToPadding = false
    }

    private fun items(): List<View> = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val inner = MeasureSpec.makeMeasureSpec((height - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY)
        // Each item at its whole one-line width: a flex item's `min-width: auto` keeps it from shrinking below that.
        for (v in items()) v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), inner)
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val kids = items()
        val room = (r - l) - paddingLeft - paddingRight
        val free = room - kids.sumOf { it.measuredWidth }
        // `space-between`: the free space between the items; none (packed from the start) once it's negative.
        val gap = if (free > 0 && kids.size > 1) free.toFloat() / (kids.size - 1) else 0f
        var x = paddingLeft.toFloat()
        for (v in kids) {
            val left = kotlin.math.round(x).toInt()
            v.layout(left, paddingTop, left + v.measuredWidth, paddingTop + v.measuredHeight)
            x += v.measuredWidth + gap
        }
    }
}

/**
 * hui-picture-glance-card's `.box`: a flex row with `justify-content: space-between` holding the title (when it has
 * one) and the two icon rows. The icon rows take their width first and the title what is left (it ellipsizes); the
 * free space goes evenly between the items, each centered vertically. An empty title takes no slot, as HA renders no
 * title element then; an empty icon row keeps its (zero-width) slot, as HA's empty `.row` does.
 */
internal class GlanceBar(context: android.content.Context) : ViewGroup(context) {
    private fun present(v: View): Boolean = v.visibility != GONE && !(v is TextView && v.text.isNullOrEmpty())

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var used = 0
        var tallest = 0
        val texts = ArrayList<View>()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            if (c is TextView) { texts += c; continue }
            c.measure(unbounded, unbounded)
            used += c.measuredWidth
            tallest = maxOf(tallest, c.measuredHeight)
        }
        for (c in texts) {
            c.measure(MeasureSpec.makeMeasureSpec((avail - used).coerceAtLeast(0), MeasureSpec.AT_MOST), unbounded)
            if (present(c)) tallest = maxOf(tallest, c.measuredHeight)
        }
        val height = maxOf(tallest + paddingTop + paddingBottom, minimumHeight)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val items = (0 until childCount).map(::getChildAt).filter(::present).ifEmpty { return }
        val avail = (r - l - paddingLeft - paddingRight).coerceAtLeast(0)
        val free = (avail - items.sumOf { it.measuredWidth }).coerceAtLeast(0)
        val gaps = items.size - 1
        val inner = b - t - paddingTop - paddingBottom
        var x = paddingLeft.toFloat()
        items.forEachIndexed { i, c ->
            val top = paddingTop + (inner - c.measuredHeight) / 2
            val left = Math.round(x)
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
            x += c.measuredWidth + if (gaps > 0 && i < gaps) free.toFloat() / gaps else 0f
        }
    }
}

/** A picture covering its bounds (`object-fit: cover`, centered), cut to a rounded rectangle of [radius] px. */
internal class RoundedCoverDrawable(private val bitmap: android.graphics.Bitmap, private val radius: Float) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
    }
    private val matrix = android.graphics.Matrix()
    private val rect = RectF()

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val scale = maxOf(w / bitmap.width, h / bitmap.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(bounds.left + (w - bitmap.width * scale) / 2f, bounds.top + (h - bitmap.height * scale) / 2f)
        paint.shader.setLocalMatrix(matrix)
        rect.set(bounds)
    }

    override fun draw(canvas: Canvas) {
        if (radius <= 0f) canvas.drawRect(rect, paint) else canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun getIntrinsicWidth() = bitmap.width
    override fun getIntrinsicHeight() = bitmap.height
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
