/* SPDX-License-Identifier: MIT
 *
 * Ported from button-card: custom-cards/button-card, tag v7.1.1. Copyright (c) 2018, Alexandre Garcia.
 * The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: rewritten in Kotlin for Vitro's native views; the card drawn with Android views, its colors and actions without JavaScript. */

package dev.glassworks.engine.vitro.cards

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.compat.ButtonCardCompat
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.CardModUnset
import dev.glassworks.engine.vitro.theme.CssShadow
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.bindHoldGesture
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport

// custom:button-card (custom-cards/button-card v7.1.1, MIT) drawn natively: its `_cardHtml`, `_gridHtml` and
// `_getIconHtml`, its stylesheet (src/styles.ts: the grid of each `layout`) and its color rules, ported. Configs with
// JavaScript templates never get here ([dev.glassworks.engine.vitro.compat.ButtonCardCompat] sends them to an island).

/**
 * A native `custom:button-card`. The view is the card's host; the card itself ([surface], `ha-card`) keeps its own
 * height inside it, as button-card's does: a stack that stretches the host doesn't stretch the card.
 */
class CustomButtonCardView(private val ctx: VitroCardContext, private val config: CardConfig) : FrameLayout(ctx.context), ExactHeight, FollowsViewport {
    /** Its own height before rounding ([ButtonGridLayout.exactCardHeight]), stretched or not; NaN when it can't be told, and in a slot that decides it. */
    override val exactHeightPx: Float get() = if (measuredHeight == slotPx) Float.NaN else ownExactPx
    private var ownExactPx = Float.NaN
    private var slotPx = -1

    private val raw: JSONObject = config.raw
    private val entityId: String? = (raw.opt("entity") as? String)?.ifEmpty { null }?.let(ButtonCardJs::literal)
    private val layout: String = raw.optString("layout", "vertical").ifEmpty { "vertical" }
    private val colorType: String = raw.optString("color_type", "icon").ifEmpty { "icon" }
    private val blank = colorType == "blank-card"
    private val sectionMode = raw.optBoolean("section_mode", false)
    // A blank card is drawn without the box that keeps the ratio.
    private val aspectRatio: Float? = if (blank) null else ButtonCardCompat.aspectRatio(raw.opt("aspect_ratio"))
    private val states: JSONArray? = raw.optJSONArray("state")

    private val surface = Surface().also { it.cardType = config.type }
    private val grid = ButtonGridLayout(this)
    private val imgCell = ImgCell(ctx.context)
    private val icon = MdiIconView(ctx.context)
    private val picture = ButtonCardPicture.Entity(ctx)
    private val nameView = text()
    private val stateView = text()
    private val labelView = text()
    private val fields = LinkedHashMap<String, TextView>()
    private var lockOverlay: LockOverlay? = null

    /** The card's own CSS height in px, from `styles.card` (`height: 24px`); null when it sizes to its content. */
    private var cardHeight: ButtonCardCss.Length? = null
    private var cardMinHeight: ButtonCardCss.Length? = null
    private var cardPadding: List<ButtonCardCss.Length> = DEFAULT_PADDING
    private var translate: Pair<ButtonCardCss.Length, ButtonCardCss.Length>? = null
    private var cardAnimator: ValueAnimator? = null
    private var iconAnimator: ValueAnimator? = null
    private var lastRender: EntityState? = null
    private var drawnVars: Map<String, String> = emptyMap() // the card's own, as last drawn: what a press reads
    private val animKeys = HashMap<ValueAnimator, String?>()
    private val blinks = ButtonCardBlinks()
    private var rendered = false

    /**
     * `ha-relative-time`'s minute refresh: a render guarded as a state update's ([CardSurface.guardedCallback]), ending at an error
     * card; it waits while the card does ([CardSurface.paused]: culled, hidden, the screen off) and catches up as it resumes.
     */
    private val lastChangedTick: PausableTimer = PausableTimer(ctx.main) {
        if (surface.failure == null && (!rendered || surface.guardedCallback("tick") { render(entityId?.let { ctx.store[it] }) })) lastChangedTick.schedule(60_000L)
    }

    private val css = PageLengths { ctx.viewport }

    override fun viewportChanged() {
        if (css.askPage && surface.failure == null && rendered) surface.guardedCallback("resize") { render(entityId?.let { ctx.store[it] }); grid.requestLayout() }
    }

    /** Whether the minute tick of `show_last_changed` is posted (tests: nothing is while the card waits). */
    internal val lastChangedTickPosted: Boolean get() = lastChangedTick.isPosted

    init {
        clipChildren = false
        // `#container` doesn't clip: a part centered in a row smaller than it (a name in a card whose `height` leaves
        // no content box) overflows the grid, and only ha-card's `overflow: hidden` cuts it.
        grid.clipChildren = false
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (!blank) {
            surface.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            imgCell.addView(icon)
            imgCell.addView(picture)
            grid.addView(imgCell, ButtonGridLayout.Params("i"))
            grid.addView(nameView, ButtonGridLayout.Params("n"))
            grid.addView(stateView, ButtonGridLayout.Params("s"))
            grid.addView(labelView, ButtonGridLayout.Params("l"))
            for (key in fieldKeys()) {
                val tv = text()
                fields[key] = tv
                grid.addView(tv, ButtonGridLayout.Params(key, isField = true))
            }
            if (lockEnabled()) {
                lockOverlay = LockOverlay().also { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
            }
            wireActions()
        } else {
            surface.isClickable = false
        }
        val eid = entityId
        if (eid != null) surface.follow(eid) { s -> render(s) } else render(null)
        // card_mod on ha-card, under the card's own inline styles.
        surface.applyCardMod(config)
        ctx.onColors(surface) { render(lastRender) }
    }

    /** CSS px to device px, rounded (the browser lays out in fractions; truncating loses a pixel per box). */
    private fun px(css: Float): Int = (css * ctx.dp).roundToInt()

    private fun text(): TextView = TextView(ctx.context).apply {
        includeFontPadding = false
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun fieldKeys(): Set<String> {
        val out = LinkedHashSet<String>()
        raw.optJSONObject("custom_fields")?.keys()?.forEach { out += it }
        states?.let { for (i in 0 until it.length()) it.optJSONObject(i)?.optJSONObject("custom_fields")?.keys()?.forEach { k -> out += k } }
        return out
    }

    private fun lockEnabled(): Boolean = raw.optJSONObject("lock")?.let { truthy(ButtonCardJs.value(it.opt("enabled"))) } == true

    // -------------------------------------------------------------------------------------------------------------
    // Rendering (`_cardHtml`)
    // -------------------------------------------------------------------------------------------------------------

    /** button-card's `hidden:` (a plain value; JavaScript ones go to an island). */
    private fun hidden(): Boolean = truthy(ButtonCardJs.value(raw.opt("hidden")))

    private fun render(s: EntityState?) {
        lastRender = s
        rendered = true
        visibility = if (hidden()) GONE else VISIBLE
        val configState = ButtonCardStates.match(states, s)
        val vars = vars(s)
        val cardDecls = ButtonCardCss.part(raw, configState, "card")
        // Custom properties set on the card reach everything in it, the card's own background included.
        val cardVars = vars.toMutableMap()
        for (d in cardDecls.values) if (d.name.startsWith("--")) cardVars[d.name.removePrefix("--")] = ThemeResolver.resolveValue(d.value, vars, 0)

        val color = mainColor(s, configState, cardVars)
        val colorInt = resolveColor(color, cardVars) ?: ctx.primaryInk
        var fontColor: Int? = null
        val cardCss = StringBuilder()
        // The theme's ha-card variables a card overrides (`--ha-card-background: transparent`).
        for ((v, prop) in CARD_VAR_PROPS) {
            val value = cardVars[v] ?: continue
            if (cardVars[v] != vars[v] && cardDecls.keys.none { it == prop }) cardCss.append("$prop: $value;")
        }
        if (blank) {
            cardCss.append("background: none; box-shadow: none; border-style: none; border-width: 0;")
        } else if (colorType == "card" || colorType == "label-card") {
            fontColor = contrastFont(colorInt)
            cardCss.append("background-color: ${cssColor(colorInt)};")
        }
        cardVars["button-card-color"] = if (fontColor != null) cssColor(fontColor) else color
        if (fontColor == null) cardVars.getOrPut(PRESS_COLOR) { color } // `inherit`, so none, in a card filled with it
        drawnVars = cardVars
        val surfaceProps = setOf("background", "background-color", "background-image", "border", "border-width", "border-style",
            "border-color", "border-radius", "box-shadow", "opacity")
        // button-card sets these on `ha-card` itself (`styleMap`): one whose variable the page doesn't have is `unset` there too (#4293).
        val asWritten = cardDecls.values.joinToString(";") { it.value }
        val page = if (!CssVarCalls.contains(asWritten)) cardVars else buttonCardPageVars(ctx, cardVars)
        for (d in cardDecls.values) {
            val n = d.name.lowercase(Locale.ROOT)
            if (n !in surfaceProps) continue
            val v = CardModUnset.computed(n, d.value, page, knowsAll = true)?.trim() ?: continue
            if (n in ButtonCardPicture.UNDER && ButtonCardPicture.url(v) != null) { cardCss.append(ButtonCardPicture.UNDER[n]); continue }
            // `border-style: none` takes the theme's border off; `solid` keeps it.
            if (n == "border-style") { if (v == "none" || v == "hidden" || v == "unset") cardCss.append("border-width: 0;"); continue }
            // Its ems are of the card's own font size, which the surface doesn't have.
            val shown = if (n != "box-shadow") v else CssShadow.withoutEms(v, cardDecls["font-size"]?.let { fontSize(it.value, BASE_FONT_PX, cardVars) } ?: BASE_FONT_PX)
            cardCss.append("$n: $shown${if (d.important) " !important" else ""};")
        }
        surface.picture.wanted = ButtonCardPicture.of(cardDecls.values) { ThemeResolver.resolveValue(it.value, cardVars, 0) }
        surface.setOwnCss(if (cardCss.isEmpty()) "" else "ha-card { $cardCss }")

        // Card box: height, padding, transform, animation, display.
        cardHeight = cardDecls["height"]?.let { css.length(ThemeResolver.resolveValue(it.value, cardVars, 0), auto = true) }?.takeIf { !it.isAuto }
        cardMinHeight = cardDecls["min-height"]?.let { css.length(ThemeResolver.resolveValue(it.value, cardVars, 0)) }
        cardPadding = cardDecls["padding"]?.let { CardModUnset.computed("padding", it.value, page, knowsAll = true)?.let { v -> css.box(v) } } ?: if (blank) ZERO_BOX else DEFAULT_PADDING
        cardPadding = sides(cardPadding, cardDecls, "padding", page, complete = true)
        surface.spills = cardDecls["overflow"]?.value?.trim()?.lowercase(Locale.ROOT) == "visible"
        translate = cardDecls["transform"]?.let { css.translate(ThemeResolver.resolveValue(it.value, cardVars, 0)) }
        surface.visibility = if (cardDecls["display"]?.value?.trim() == "none") GONE else VISIBLE
        cardAnimator = animate(surface, cardDecls["animation"]?.value, cardAnimator)
        if (blank) {
            requestLayout()
            return
        }

        // Typography the card's texts inherit.
        val cardStyle = TextStyle(
            color = cardDecls["color"]?.let { resolveColor(it.value, cardVars) } ?: fontColor ?: ctx.cardInk,
            sizePx = cardDecls["font-size"]?.let { fontSize(it.value, BASE_FONT_PX, cardVars) } ?: BASE_FONT_PX,
            weight = cardDecls["font-weight"]?.let { weight(it.value, 400) } ?: 400,
            italic = cardDecls["font-style"]?.value?.trim() == "italic" || cardDecls["font-style"]?.value?.trim() == "oblique",
            family = cardDecls["font-family"]?.value,
            transform = cardDecls["text-transform"]?.value?.trim(),
            letterSpacing = cardDecls["letter-spacing"]?.value,
            lineHeight = cardDecls["line-height"]?.value,
            align = ButtonCardCss.part(raw, configState, "grid")["text-align"]?.value,
        )

        // What the card shows.
        val name = buildName(s, configState)
        val stateDisplay = if (shows("show_state")) {
            ButtonCardText.label(configured(configState, "state_display"))
        } else null
        val stateString = stateDisplay ?: stateString(s)
        val concat = layout == "icon_name_state" || layout == "name_state"
        val nameShown = if (concat) concat(name, stateString) else name
        val stateShown = if (concat) null else stateString
        val lastChanged = shows("show_last_changed") && s != null
        val label = if (lastChanged) relative(s) else buildLabel(configState)
        val showIcon = shows("show_icon", true)
        val iconName = buildIcon(configState)
        val picUrl = buildPicture(s, configState)
        val hasImg = (showIcon && (iconName != null || s != null)) || picUrl != null

        // The grid: button-card's stylesheet for this layout, then `styles.grid` over it.
        val classes = LinkedHashSet<String>().apply {
            add(layout)
            if (!hasImg) add("no-icon")
            if (nameShown.isNullOrEmpty()) add("no-name")
            if (stateShown.isNullOrEmpty()) add("no-state")
            if (label.isNullOrEmpty()) add("no-label")
            if (sectionMode) add("section")
        }
        val sheet = ButtonCardSheet.resolve(classes)
        val gridDecls = ButtonCardCss.part(raw, configState, "grid")
        val areas = gridDecls["grid-template-areas"]?.let { CssGridSpec.areas(it.value) } ?: sheet.areas
        val cols = gridDecls["grid-template-columns"]?.let { css.tracks(it.value) } ?: sheet.columns
        val rows = gridDecls["grid-template-rows"]?.let { css.tracks(it.value) } ?: sheet.rows
        val gap = gridDecls["gap"] ?: gridDecls["grid-gap"]
        val gapParts = gap?.let { css.box(it.value) }
        grid.spec(
            areas, cols, rows,
            rowGap = (gridDecls["row-gap"] ?: gridDecls["grid-row-gap"])?.let { css.length(it.value) } ?: gapParts?.get(0),
            colGap = (gridDecls["column-gap"] ?: gridDecls["grid-column-gap"])?.let { css.length(it.value) } ?: gapParts?.get(1),
            alignItems = gridDecls["align-items"]?.value?.trim() ?: "center",
            justifyItems = gridDecls["justify-items"]?.value?.trim(),
            alignContentCenter = sectionMode,
        )

        // The icon cell.
        val cellDecls = ButtonCardCss.part(raw, configState, "img_cell")
        val iconDecls = ButtonCardCss.part(raw, configState, "icon")
        imgCell.visibility = if (hasImg && cellDecls["display"]?.value?.trim() != "none") VISIBLE else GONE
        styleItem(imgCell, sheet.items["img-cell"].orEmpty(), cellDecls, cardStyle, cardVars, isText = false)
        imgCell.applyBox(cellDecls, cardVars)
        val inheritedIcon = cellDecls["color"]?.let { resolveColor(it.value, cardVars) } ?: cardStyle.color
        val iconColor = iconDecls["color"]?.let { resolveColor(it.value, cardVars, inheritedIcon) }
            ?: if (fontColor != null) inheritedIcon else colorInt
        val size = raw.optString("size", "40%").ifEmpty { "40%" }
        imgCell.iconWidth = iconDecls["width"]?.let { css.length(it.value, auto = true) } ?: css.length(size, auto = true)
        imgCell.iconHeight = iconDecls["height"]?.let { css.length(it.value, auto = true) }?.takeIf { !it.isAuto }
        imgCell.iconMaxWidth = iconDecls["max-width"]?.let { css.length(it.value) }
        imgCell.iconMaxHeight = iconDecls["max-height"]?.let { css.length(it.value) }
        imgCell.fixedCard = cardHeight != null || aspectRatio != null
        val iconOpacity = iconDecls["opacity"]?.let { opacity(it.value) } ?: 1f
        blinks.beside(icon) { icon.alpha = iconOpacity }
        var animation = iconDecls["animation"]?.value
        if (picUrl != null) {
            icon.visibility = GONE
            picture.visibility = VISIBLE
            imgCell.showingPicture = true
            // `img#icon`: the icon's styles, then `styles.entity_picture` over them.
            val picDecls = ButtonCardCss.part(raw, configState, "entity_picture")
            picDecls["width"]?.let { css.length(it.value, auto = true) }?.let { imgCell.iconWidth = it }
            blinks.beside(picture) { picture.alpha = picDecls["opacity"]?.let { opacity(it.value) } ?: iconOpacity }
            imgCell.picturePadding = sides(picDecls["padding"]?.let { css.box(it.value) } ?: ZERO_BOX, picDecls, "padding", cardVars)
            val radius = picDecls["border-radius"]?.value?.trim()
            picture.outlineProvider = if (radius == null) android.view.ViewOutlineProvider.BACKGROUND else object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    val r = if (radius.endsWith("%")) min(view.width, view.height) * (radius.removeSuffix("%").toFloatOrNull() ?: 0f) / 100f
                        else (css.length(radius)?.px(0f) ?: 0f) * ctx.dp
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            picture.clipToOutline = radius != null
            animation = picDecls["animation"]?.value ?: animation
            picture.want(picUrl)
        } else {
            picture.want(null)
            imgCell.showingPicture = false
            picture.visibility = GONE
            icon.visibility = if (showIcon && iconDecls["display"]?.value?.trim() != "none") VISIBLE else GONE
            icon.setIcon(MdiIcons.resolveIconName(iconName, s), iconColor)
        }
        // `[rotating]` is a rule of the sheet: an `animation` among the icon's or the picture's own styles goes over it.
        val rotate = truthy(ButtonCardJs.value(configState?.opt("rotate") ?: raw.opt("rotate")))
        val moving: View = if (picUrl != null) picture else icon
        if (iconAnimator?.let { (it as? ObjectAnimator)?.target !== moving } == true) iconAnimator = animate(if (moving === icon) picture else icon, null, iconAnimator)
        iconAnimator = animate(moving, animation ?: if (rotate) "rotating 2s linear infinite" else null, iconAnimator)

        // The texts.
        setText(nameView, nameShown, sheet.items["name"].orEmpty(), ButtonCardCss.part(raw, configState, "name"), cardStyle, cardVars)
        setText(stateView, stateShown, sheet.items["state"].orEmpty(), ButtonCardCss.part(raw, configState, "state"), cardStyle, cardVars)
        setText(labelView, label, sheet.items["label"].orEmpty(), ButtonCardCss.part(raw, configState, "label"), cardStyle, cardVars)
        val values = LinkedHashMap<String, Any?>()
        raw.optJSONObject("custom_fields")?.let { f -> for (k in f.keys()) values[k] = f.opt(k) }
        configState?.optJSONObject("custom_fields")?.let { f -> for (k in f.keys()) values[k] = f.opt(k) }
        for ((key, tv) in fields) {
            val v = values[key]
            val shown = if (v == null || v == JSONObject.NULL) null else ButtonCardCompat.decodeText(ButtonCardJs.literal(jsString(v)))
            val decls = ButtonCardCss.part(raw, configState, "custom_fields", key)
            // A custom field is always shown when set, even empty; it has no justify-self of its own (it stretches).
            setText(tv, shown, emptyMap(), decls, cardStyle, cardVars, showEmpty = true)
            // Its name is its area, over a `grid-area` of its own (`{ ...styles, 'grid-area': key }`).
            (tv.layoutParams as ButtonGridLayout.Params).area = key
        }
        // button-card's `ha-card` has no name of its own: TalkBack reads the texts it shows. One that shows none (an icon
        // alone, `show_name: false`, texts a style hides) is read by its name, as HA's own button card's `aria-label`
        // names it, else its entity's, else the words of its icon. A name is blank as decoded: `&nbsp;` is no name.
        val showsText = (listOf(nameView, stateView, labelView) + fields.values).any { it.visibility == VISIBLE && !it.text.isNullOrBlank() }
        surface.contentDescription = if (showsText) null else
            sequenceOf(configState?.opt("name"), raw.opt("name"))
                .mapNotNull { n -> n?.takeIf(::truthy)?.let { ButtonCardText.name(it, s, ctx.haConfig()) } }
                .firstOrNull { it.isNotBlank() }
                ?: ButtonCardText.name(null, s, ctx.haConfig()) ?: VitroAccess.iconWords(iconName).ifEmpty { null }
        lockOverlay?.style(ButtonCardCss.part(raw, configState, "lock"), fontColor, cardVars)
        requestLayout()
        invalidate()
    }

    /** One text part: hidden when empty, else styled from the sheet's rules and its own declarations. */
    private fun setText(
        tv: TextView,
        value: String?,
        sheetDecls: Map<String, String>,
        decls: Map<String, ButtonCardCss.Decl>,
        card: TextStyle,
        vars: Map<String, String>,
        showEmpty: Boolean = false,
    ) {
        if (value == null || (value.isEmpty() && !showEmpty) || decls["display"]?.value?.trim() == "none") {
            tv.visibility = GONE
            return
        }
        tv.visibility = VISIBLE
        styleItem(tv, sheetDecls, decls, card, vars, isText = true)
        val st = card.with(decls, vars)
        tv.setTextColor(st.color)
        val sp = st.sizePx
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, ctx.scaledSp(sp))
        tv.cssTypeface = VitroFonts.typeface(ctx.context, st.weight, ctx.scaledSp(sp), st.italic, st.family)
        tv.setCssLetterSpacing(st.letterSpacing?.let { ls ->
            if (ls.trim() == "normal") 0f else css.length(ls)?.let { it.px(sp, sp) / sp } ?: 0f
        } ?: 0f)
        st.lineHeight?.trim()?.takeIf { it != "normal" }?.let { lh ->
            val px = lh.toFloatOrNull()?.let { it * sp } ?: css.length(lh)?.px(sp, sp) ?: return@let
            tv.setLineSpacing(0f, 1f)
            tv.setLineHeightCompat(px(px).coerceAtLeast(1))
        }
        val whiteSpace = decls["white-space"]?.value?.trim() ?: "nowrap"
        val wraps = whiteSpace !in setOf("nowrap", "pre")
        tv.maxLines = if (wraps) Int.MAX_VALUE else 1
        tv.setHorizontallyScrolling(!wraps)
        val clip = decls["text-overflow"]?.value?.trim() == "clip" || decls["overflow"]?.value?.trim() == "visible"
        tv.ellipsize = if (wraps || clip) null else TextUtils.TruncateAt.END
        // Its own, else the grid's, else `#container`'s. A flex box puts the text at its start, whatever the alignment.
        val align = (decls["text-align"]?.value?.trim()?.takeIf { it !in INHERITED } ?: card.align?.trim()?.takeIf { it !in INHERITED } ?: "center").lowercase(Locale.ROOT)
        val flex = !wraps && decls["display"]?.value?.trim() in setOf("flex", "inline-flex")
        tv.gravity = when (if (flex) "start" else align) {
            "left", "start", "justify", "initial" -> Gravity.START
            "right", "end" -> Gravity.END
            else -> Gravity.CENTER_HORIZONTAL
        } or Gravity.CENTER_VERTICAL
        // Blanks alone collapse, unless `white-space` keeps them.
        val blanks = when (whiteSpace) { "pre", "pre-wrap", "break-spaces" -> ""; "pre-line" -> " \t\r\u000C"; else -> " \t\n\r\u000C" }
        val empty = value.all { it in blanks }
        tv.text = if (empty) "" else transform(value, st.transform)
        tv.alpha = decls["opacity"]?.let { opacity(it.value) } ?: 1f
        decls["background-color"]?.let { resolveColor(it.value, vars) }?.let { bg ->
            val corners = decls["border-radius"]?.let { d ->
                val v = ThemeResolver.resolveValue(d.value, vars, 0)
                // A length only button-card's own reader knows (vw) is one radius.
                CssCorners.parse(v, sp) ?: css.length(v)?.px(0f, sp)?.let(CssCorners::of)
            } ?: CssCorners.SQUARE
            tv.background = CornerShape(ctx.dp) { corners }.apply { setColor(bg) }
        } ?: run { tv.background = null }
        val pad = sides(decls["padding"]?.let { css.box(it.value) } ?: ZERO_BOX, decls, "padding", vars)
        val normal = st.lineHeight == null || st.lineHeight.trim() == "normal"
        val (extraTop, extraBottom) = if (normal && !empty) normalLines(tv) else 0 to 0
        tv.setPadding(px(pad[3].px(0f, sp)), px(pad[0].px(0f, sp)) + extraTop, px(pad[1].px(0f, sp)), px(pad[2].px(0f, sp)) + extraBottom)
        // Its lines are whole device px, its paddings may not be; a line height of its own isn't worked out, nor a % padding ([ButtonGridLayout] adds it).
        val exactPad = (pad[0].px(Float.NaN, sp) + pad[2].px(Float.NaN, sp)) * ctx.dp - px(pad[0].px(0f, sp)) - px(pad[2].px(0f, sp))
        (tv.layoutParams as? ButtonGridLayout.Params)?.let {
            it.percentPadding = pad.takeIf { p -> p.any { l -> l.unit == "%" } }
            it.linePadding = extraTop to extraBottom
        }
        (tv.layoutParams as? ButtonGridLayout.Params)?.textRemainder = if (normal || empty) exactPad else Float.NaN
    }

    /** Grid placement of one item: the sheet's `align-self` and `justify-self`, its own styles over them. */
    private fun styleItem(
        v: View,
        sheetDecls: Map<String, String>,
        decls: Map<String, ButtonCardCss.Decl>,
        card: TextStyle,
        vars: Map<String, String>,
        isText: Boolean,
    ) {
        val lp = v.layoutParams as ButtonGridLayout.Params
        lp.alignSelf = decls["align-self"]?.value?.trim() ?: sheetDecls["align-self"]
        lp.justifySelf = decls["justify-self"]?.value?.trim() ?: sheetDecls["justify-self"]
        lp.maxWidth = decls["max-width"]?.let { css.length(it.value) } ?: sheetDecls["max-width"]?.let { css.length(it) }
        lp.maxHeight = decls["max-height"]?.let { css.length(it.value) }
        lp.fitContent = decls["width"]?.value?.trim()?.lowercase(Locale.ROOT) == "fit-content"
        lp.minWidth = decls["min-width"]?.let { css.length(it.value) }
        lp.cssWidth = decls["width"]?.let { css.length(it.value, auto = true) }?.takeIf { !it.isAuto }
            ?: sheetDecls["width"]?.let { css.length(it) }
        lp.cssHeight = decls["height"]?.let { css.length(it.value, auto = true) }?.takeIf { !it.isAuto }
            ?: sheetDecls["height"]?.let { css.length(it) }
        val fontPx = card.with(decls, vars).sizePx
        lp.fontPx = fontPx
        lp.marginTop = sheetDecls["margin-top"]?.let { css.length(it) }
        val margins = decls["margin"]?.let { css.box(it.value, auto = true) } ?: ZERO_BOX
        lp.margins = sides(margins, decls, "margin", vars, auto = true).let { m ->
            if (decls["margin"] == null && decls["margin-top"] == null && lp.marginTop != null) listOf(lp.marginTop!!, m[1], m[2], m[3]) else m
        }
        val position = decls["position"]?.value?.trim()?.lowercase(Locale.ROOT)
        lp.positionAbsolute = position == "absolute"
        lp.positionRelative = position == "relative"
        lp.insets = listOf("top", "right", "bottom", "left").map { side -> decls[side]?.let { css.length(it.value) } }
        lp.isText = isText
    }

    private fun sides(base: List<ButtonCardCss.Length>, decls: Map<String, ButtonCardCss.Decl>, prop: String, vars: Map<String, String>, auto: Boolean = false, complete: Boolean = false): List<ButtonCardCss.Length> {
        fun value(d: ButtonCardCss.Decl) = if (complete) CardModUnset.computed(d.name, d.value, vars, knowsAll = true).orEmpty() else ThemeResolver.resolveValue(d.value, vars, 0)
        // In declaration order, as the browser applies them: a later shorthand resets every side, a later longhand
        // only its own.
        var out = base.toMutableList()
        val sideNames = listOf("top", "right", "bottom", "left").map { "$prop-$it" }
        for (d in decls.values) {
            if (d.name == prop) {
                css.box(value(d), auto)?.let { out = it.toMutableList() }
                continue
            }
            val i = sideNames.indexOf(d.name)
            if (i >= 0) css.length(value(d), auto)?.let { out[i] = it }
        }
        return out
    }

    // -------------------------------------------------------------------------------------------------------------
    // What the card says (`_buildName`, `_buildStateString`, `_buildLabel`, `_buildIcon`)
    // -------------------------------------------------------------------------------------------------------------

    private fun buildName(s: EntityState?, configState: JSONObject?): String? {
        if (raw.opt("show_name") == false) return null
        return ButtonCardText.name(configured(configState, "name"), s, ctx.haConfig())
    }

    private fun buildLabel(configState: JSONObject?): String? {
        return if (shows("show_label")) ButtonCardText.label(configured(configState, "label")) else null
    }

    /** `configState?.[key] || this._config.[key]`. */
    private fun configured(configState: JSONObject?, key: String): Any? = configState?.opt(key)?.takeIf(::truthy) ?: raw.opt(key)

    private fun shows(key: String, default: Boolean = false) = ButtonCardText.shows(raw, key, default)

    private fun buildIcon(configState: JSONObject?): String? {
        if (!shows("show_icon", true)) return null
        val i = (configState?.opt("icon") as? String)?.takeIf { it.isNotEmpty() } ?: (raw.opt("icon") as? String)?.takeIf { it.isNotEmpty() }
        return i?.let(ButtonCardJs::literal)
    }

    private fun buildPicture(s: EntityState?, configState: JSONObject?): String? {
        if (!shows("show_entity_picture")) return null
        val p = (configState?.opt("entity_picture") as? String)?.takeIf { it.isNotEmpty() }
            ?: (raw.opt("entity_picture") as? String)?.takeIf { it.isNotEmpty() }
            ?: s?.entityPicture
        return p?.let(ButtonCardJs::literal)
    }

    /** `computeStateDisplay` as button-card has it: numbers with its `units`, `show_units` and `numeric_precision`. */
    private fun stateString(s: EntityState?): String? {
        if (!shows("show_state") || s == null || s.state.isEmpty()) return null
        return ButtonCardText.state(s, raw)
    }

    private fun relative(s: EntityState): String? {
        if (s.lastChanged <= 0.0) return null
        return HaRelativeTime.format((s.lastChanged * 1000).toLong(), ctx.now())
    }

    private fun concat(name: String?, state: String?): String? = when {
        name.isNullOrEmpty() && state.isNullOrEmpty() -> null
        !state.isNullOrEmpty() -> if (!name.isNullOrEmpty()) "$name: $state" else state
        else -> name
    }

    // -------------------------------------------------------------------------------------------------------------
    // Colors (`_cardHtml`, `_buildCssColorAttribute`, `_getColorForLightEntity`)
    // -------------------------------------------------------------------------------------------------------------

    /** The color `_cardHtml` computes: the state's, the config's (when active), or the entity's state color. */
    private fun mainColor(s: EntityState?, configState: JSONObject?, vars: Map<String, String>): String {
        val stateColor = (configState?.opt("color") as? String)?.takeIf { it.isNotEmpty() }
        val cfgColor = (raw.opt("color") as? String)?.takeIf { it.isNotEmpty() }
        return when {
            stateColor != null && stateColor !in AUTO -> stateColor
            cfgColor != null && cfgColor !in AUTO -> when {
                s == null -> cfgColor
                ButtonCardColors.active(s) -> cfgColor
                else -> ButtonCardColors.stateColorCss(s, s.state, colorType) ?: DEFAULT_COLOR
            }
            else -> {
                var value = stateColor ?: cfgColor ?: ""
                if (value in AUTO && (s == null || s.domain != "light")) value = ""
                when {
                    value in AUTO -> lightColor(s!!, value != "auto-no-temperature", vars)
                    value.isNotEmpty() -> value
                    s != null -> ButtonCardColors.stateColorCss(s, s.state, colorType) ?: DEFAULT_COLOR
                    else -> DEFAULT_COLOR
                }
            }
        }
    }

    private fun lightColor(s: EntityState, useTemperature: Boolean, vars: Map<String, String>): String {
        var color: String = DEFAULT_COLOR
        if (ButtonCardColors.active(s)) {
            val rgb = s.attributes["rgb_color"] as? List<*>
            val ct = (s.attributes["color_temp"] as? Number)?.toFloat()
            val minM = (s.attributes["min_mireds"] as? Number)?.toFloat()
            val maxM = (s.attributes["max_mireds"] as? Number)?.toFloat()
            color = when {
                rgb != null && rgb.size >= 3 -> "rgb(${rgb.take(3).joinToString(",") { jsString((it as? Number)?.toDouble() ?: 0.0) }})"
                useTemperature && ct != null && ct != 0f && minM != null && minM != 0f && maxM != null && maxM != 0f &&
                    ct.isFinite() && minM.isFinite() && maxM.isFinite() && maxM > minM ->
                    ButtonCardColors.temperatureColor(ct, minM, maxM)
                else -> ButtonCardColors.stateColorCss(s, s.state, colorType) ?: DEFAULT_COLOR
            }
            val brightness = (s.attributes["brightness"] as? Number)?.toFloat()
            if (brightness != null && brightness != 0f) {
                resolveColor(color, vars)?.let { c -> color = cssColor(ButtonCardColors.mixBlack(c, 100f - (brightness + 245f) / 5f)) }
            }
        } else {
            color = ButtonCardColors.stateColorCss(s, s.state, colorType) ?: DEFAULT_COLOR
        }
        return color
    }

    /** The variables a color may name: HA's global ones, the theme's, and the card's own (`:host`). */
    private fun vars(s: EntityState?): Map<String, String> {
        val out = LinkedHashMap<String, String>(ButtonCardColors.HA_GLOBALS)
        out.putAll(ctx.theme.vars)
        applyButtonCardVars(ctx, out)
        // button-card's `:host { --state-inactive-color: var(--state-icon-color) }`.
        out["state-inactive-color"] = out["state-icon-color"] ?: "#44739e"
        if (s != null && s.domain == "light") {
            out["button-card-light-color"] = lightColor(s, true, out)
            out["button-card-light-color-no-temperature"] = lightColor(s, false, out)
        }
        return out
    }

    private fun resolveColor(raw: String, vars: Map<String, String>, inherited: Int? = null): Int? {
        val v = ThemeResolver.resolveValue(raw, vars, 0).trim().lowercase(Locale.ROOT)
        if (v == "inherit" || v == "currentcolor") return inherited
        return ButtonCardCss.color(v, vars)
    }

    /** `getFontColorBasedOnBackgroundColor`: a light or a dark text, whichever contrasts more (TinyColor's luminance). */
    private fun contrastFont(bg: Int): Int {
        val l = ButtonCardColors.luminance(bg)
        val light = Color.rgb(225, 225, 225)
        val dark = Color.rgb(28, 28, 28)
        if (l == 0.0) return light
        val ll = ButtonCardColors.luminance(light)
        val dl = ButtonCardColors.luminance(dark)
        val white = (max(l, ll) + 0.05) / min(l, ll + 0.05)
        val black = (max(l, dl) + 0.05) / min(l, dl + 0.05)
        return if (white > black) light else dark
    }

    // -------------------------------------------------------------------------------------------------------------
    // Actions
    // -------------------------------------------------------------------------------------------------------------

    private fun wireActions() {
        val tap = actionFor("tap_action", defaultTap())
        val hold = actionFor("hold_action", null)
        val double = actionFor("double_tap_action", null)
        val clickable = tap != null || hold != null || double != null
        val ripple = raw.opt("show_ripple").let { if (it is Boolean) it else clickable }
        if (ripple) applyCardRipple(surface, ctx.theme.cardBorderRadiusDp * ctx.dp, ctx.theme.dark) { buttonCardPress(drawnVars, ctx.secondaryInk, { c, v -> resolveColor(c, v) }) }
        if (!clickable) return
        // The tap runs through the view's click, so an accessibility or keyboard activation (`performClick`) runs it
        // too. The hold and the double tap are timed by the action handler every native card shares (HA's timing: a
        // 500 ms hold that runs on release, a 250 ms double tap).
        surface.isClickable = true
        surface.setOnClickListener { surface.guardedCallback("click") {
            // The lock covers the card for touches; an accessibility click honors it too (guarded, as a click's are).
            if (lockOverlay?.isLocked == true) return@guardedCallback
            tap?.let(::run)
        } }
        surface.bindHoldGesture(hold?.let { h -> { run(h) } })
        ActionGestures.bindDoubleTap(surface, double?.let { d -> { run(d) } })
    }

    /**
     * Every gesture's action goes through here: none while the card is locked, whatever reached the card (a hold or a
     * double tap on a part a `transform` moved out from under the lock, an accessibility click). The action itself
     * goes through the same service call HA's frontend makes, so HA's own permissions still apply.
     */
    private fun run(a: Pair<ActionConfig, String?>) {
        if (lockOverlay?.isLocked == true) return
        ctx.performAction(a.first, a.second)
    }

    /** `_finishSetup`'s default `tap_action`: toggle, press, more-info, or nothing. */
    private fun defaultTap(): JSONObject = when {
        entityId == null -> JSONObject().put("action", "none")
        entityId.substringBefore('.') in TOGGLE_DOMAINS -> JSONObject().put("action", "toggle")
        entityId.substringBefore('.') == "input_button" -> JSONObject().put("action", "call-service")
            .put("service", "input_button.press").put("target", JSONObject().put("entity_id", entityId))
        else -> JSONObject().put("action", "more-info")
    }

    /** One of the card's actions as Vitro runs it, with the entity it acts on, or null when it does nothing. */
    private fun actionFor(key: String, default: JSONObject?): Pair<ActionConfig, String?>? {
        // `_finishSetup` spreads the card over its default: a key that's there, blank or not an action, runs nothing.
        val a = (if (raw.has(key)) raw.optJSONObject(key) else default) ?: return null
        val type = a.opt("action") as? String ?: ""
        if (type.isEmpty() || type == "none") return null
        // A PIN- or password-protected action only runs in an island, where button-card asks for it. A card that stays
        // native without its script (no Lovelace resource for it) never runs it unprotected.
        if (truthy(a.opt("protect")) || truthy(raw.opt("protect"))) return null
        val copy = JSONObject(a.toString())
        // button-card's `entity_id: entity` in the data is the card's entity.
        copy.optJSONObject("data")?.let { if (it.optString("entity_id") == "entity") it.put("entity_id", entityId) }
        copy.optJSONObject("service_data")?.let { if (it.optString("entity_id") == "entity") it.put("entity_id", entityId) }
        // `!confirmation && config.confirmation`: the card's, unless the action has one that asks.
        if (!truthy(copy.opt("confirmation")) && raw.has("confirmation")) copy.put("confirmation", raw.opt("confirmation"))
        // A toggle or more-info may name its own `entity`.
        val target = copy.optString("entity", "").ifEmpty { null }?.takeIf { type == "toggle" || type == "more-info" }
        return ActionConfig.parse(copy) to (target ?: entityId)
    }

    // -------------------------------------------------------------------------------------------------------------
    // Layout
    // -------------------------------------------------------------------------------------------------------------

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec).takeIf { MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED }
            ?: px(200f)
        val exactW = ExactOrigin.exactWidthOf(this, w)
        val wCss = (exactW ?: w.toFloat()) / ctx.dp
        val hostH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else null
        // The card's height: its aspect ratio, its own `height`, or (section mode, `height: 100%`) the slot's.
        val definite: Int? = when {
            aspectRatio != null -> (w / aspectRatio).roundToInt()
            cardHeight?.unit == "%" -> hostH?.let { (it * cardHeight!!.value / 100f).roundToInt() }
            cardHeight != null -> px(cardHeight!!.px(0f, BASE_FONT_PX))
            sectionMode -> hostH
            else -> null
        }
        // GeckoView resolves the padding in app units, a percentage of the width floored to one (4% of 672 px is 26.867,
        // not 26.88), and snaps the card's edges to device px once: the content starts at the top padding rounded, and
        // the bottom padding takes what rounding both adds (40.3 + 40.3 device px is 40 above and 41 below, not 40 + 40).
        val pad = cardPadding.map { geckoPaddingPx(it, wCss, ctx.dp) }
        val (top, bottom) = snapSides(pad[0], pad[2])
        val (left, right) = grid.horizontalPadding(pad[3], pad[1])
        surface.cssPadding(listOf(top, right, bottom, left))
        // ha-card is `box-sizing: border-box`: a height under its padding and border leaves a content box of 0, and the
        // card is that padding and border tall (a 24 px header with button-card's `4% 0` padding is 42 px at 500).
        val minH = max(cardMinHeight?.let { px(it.px(0f)) } ?: 0, surface.paddingTop + surface.paddingBottom)
        surface.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            if (definite != null) MeasureSpec.makeMeasureSpec(max(definite, minH), MeasureSpec.EXACTLY) else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        if (surface.measuredHeight < minH) {
            surface.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(minH, MeasureSpec.EXACTLY))
        }
        val cardH = if (surface.visibility == GONE) 0 else surface.measuredHeight
        lockOverlay?.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(cardH, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, hostH ?: cardH)
        // Whatever height a stretch gives it: View's measure cache answers the next measure at its own.
        slotPx = hostH?.takeIf { aspectRatio == null && (cardHeight?.let { it.unit == "%" } ?: sectionMode) } ?: -1
        val fixed = cardHeight?.takeIf { it.unit != "%" }?.let { it.px(0f, BASE_FONT_PX) * ctx.dp }
        ownExactPx = if (surface.failure != null || surface.visibility == GONE) Float.NaN else
            grid.exactCardHeight(wCss, exactW != null && ExactOrigin.knowsWidth(this), cardPadding, surface.contentInsets, aspectRatio, fixed, cardMinHeight?.let { it.px(0f) * ctx.dp })
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        surface.layout(0, 0, surface.measuredWidth, surface.measuredHeight)
        lockOverlay?.layout(0, 0, surface.measuredWidth, surface.measuredHeight)
        val t = translate
        val tx = t?.first?.let { px(it.px(surface.measuredWidth / ctx.dp)) } ?: 0
        val ty = t?.second?.let { px(it.px(surface.measuredHeight / ctx.dp)) } ?: 0
        surface.translationX = tx.toFloat()
        surface.translationY = ty.toFloat()
        // The lock stays where HA draws it, over the card's own box (button-card's `#overlay` is the card's sibling,
        // not moved by its transform); `run` checks the lock for any touch that reaches the moved card.
    }

    /** button-card's own keyframes on [v]: `blink` (opacity 1, 0, 1) or `rotating` (a full turn), as often as [value] says. */
    private fun animate(v: View, value: String?, running: ValueAnimator?): ValueAnimator? {
        val spec = value?.let { ButtonCardCss.animation(it.trim().lowercase(Locale.ROOT)) }
        val key = spec?.toString()
        if (running != null && animKeys[running] == key) return running
        running?.cancel()
        running?.let { animKeys.remove(it) }
        v.rotation = 0f
        if (spec == null || spec.ms <= 0L || spec.times?.let { it <= 0 } == true) return null
        val anim = when (spec.name) {
            "rotating" -> ObjectAnimator.ofFloat(v, View.ROTATION, 0f, 360f)
            else -> ObjectAnimator.ofFloat(v, View.ALPHA, v.alpha, 0f, v.alpha)
        }.apply {
            duration = spec.ms
            repeatCount = spec.times?.let { it - 1 } ?: ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }
        animKeys[anim] = key
        if (spec.name != "rotating") blinks.add(v, anim)
        // Only while it still owns its slot: a later render may have replaced it before this runs.
        post { if (isAttachedToWindow && (anim === cardAnimator || anim === iconAnimator)) runAnimation(anim) }
        return anim
    }

    private fun animEnded(anim: ValueAnimator) = anim.repeatCount != ValueAnimator.INFINITE && !anim.isStarted && anim.animatedFraction >= 1f

    /**
     * Starts or resumes [anim] while the card runs: not while it waits ([CardSurface.paused]: culled, its view hidden,
     * the screen off), where an endless `rotating` would draw at 60 fps for no one, nor once it has failed.
     */
    private fun runAnimation(anim: ValueAnimator) {
        if (!surface.isShown || surface.paused || surface.failure != null) return
        // One that has run its times is over, until the card leaves the page.
        if (animEnded(anim)) return
        if (!anim.isStarted) anim.start() else if (anim.isPaused) anim.resume()
    }

    /** The card waits ([CardSurface.paused]) or runs again: its animations pause and resume with it. */
    private fun pauseAnimations(paused: Boolean) {
        for (a in listOfNotNull(cardAnimator, iconAnimator)) if (paused) a.pause() else if (isAttachedToWindow) runAnimation(a)
    }

    /** The card failed and is HA's error card: its animations and its minute tick end. */
    private fun stopOwnTimers() {
        cardAnimator?.cancel()
        iconAnimator?.cancel()
        lastChangedTick.cancel()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopOwnTimers()
        // Back on the page, the browser runs them from the start.
        for (a in listOfNotNull(cardAnimator, iconAnimator)) a.currentPlayTime = 0
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        cardAnimator?.let(::runAnimation)
        iconAnimator?.let(::runAnimation)
        if (shows("show_last_changed") && surface.failure == null) {
            lastChangedTick.setPaused(surface.paused)
            lastChangedTick.schedule(60_000L)
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // The card (`ha-card.button-card-main`)
    // -------------------------------------------------------------------------------------------------------------

    private inner class Surface : CardSurface(ctx) {
        private var ownCss = ""

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (isAttachedToWindow) pauseAnimations(!isShown)
        }

        override fun onPausedChanged(paused: Boolean) {
            pauseAnimations(paused)
            lastChangedTick.setPaused(paused)
        }

        override fun onCardFailed() {
            stopOwnTimers()
            lockOverlay?.stop()
        }
        private var cardModCss = ""
        private var applying = false
        private var pad = IntArray(4)

        /** `styles.card: overflow: visible`: what's outside the card shows. */
        var spills = false
            set(value) {
                if (field != value) invalidate()
                field = value
            }

        fun follow(entityId: String, onState: (EntityState?) -> Unit) = observe(entityId, onState)

        private fun combinedCss(): String = listOf(cardModCss, ownCss).filter { it.isNotBlank() }.joinToString("\n")

        private fun liveVars(): CssVariables? = ctx.scope.colors?.let { if (ctx.scope.ownColors) it.surrounding() else it.current() }

        override fun withOwnCss(style: String?): String? {
            val prev = cardModCss
            cardModCss = style.orEmpty()
            return if (style == null && prev.isEmpty()) null else combinedCss()
        }

        fun setOwnCss(css: String) {
            if (css == ownCss && rendered && applying) return
            ownCss = css
            applyBoth()
        }

        val picture = ButtonCardPicture.Behind(this, ctx) { applyBoth() }

        override fun onMadeBorderless() = picture.borderless()

        private fun applyBoth() {
            applying = true
            picture.takeOff()
            try {
                blinks.beside(this) { applyStyleCss(combinedCss(), liveVars()) }
            } finally {
                applying = false
            }
            picture.putOn()
            // Padding is the card's own (percentages of its width), set on every measure.
            super.setPadding(pad[0], pad[1], pad[2], pad[3])
        }

        override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
            if (applying) return
            applyBoth()
        }

        /** The card's CSS padding (top, right, bottom, left), px. */
        fun cssPadding(p: List<Int>) {
            val next = intArrayOf(p[3], p[0], p[1], p[2])
            if (next.contentEquals(pad)) return
            pad = next
            setPadding(pad[0], pad[1], pad[2], pad[3])
        }

        // The grid fills the card's content box; with a definite height it centers in it (ha-card is a flex column).
        override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val inner = (w - paddingLeft - paddingRight).coerceAtLeast(0)
            val exact = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
            if (childCount == 0 || getChildAt(0).visibility == GONE) {
                setMeasuredDimension(w, if (exact) MeasureSpec.getSize(heightMeasureSpec) else paddingTop + paddingBottom)
                return
            }
            val child = getChildAt(0)
            if (exact) {
                val h = MeasureSpec.getSize(heightMeasureSpec)
                child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec((h - paddingTop - paddingBottom).coerceAtLeast(0), MeasureSpec.EXACTLY))
                setMeasuredDimension(w, h)
            } else {
                child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                setMeasuredDimension(w, child.measuredHeight + paddingTop + paddingBottom)
            }
        }

        override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val child = getChildAt(0) ?: return
            child.layout(paddingLeft, paddingTop, paddingLeft + child.measuredWidth, paddingTop + child.measuredHeight)
        }

        override fun clearDefaultInnerPadding() = Unit

        init {
            // ha-card's `overflow: hidden` cuts at its padding box, inside the border: what overflows the grid shows in
            // the card's padding (a name centered on a content box of 0), where a ViewGroup's clipToPadding would cut it.
            // Nor does the card clip each child to its own bounds: a grid 0 px tall would be skipped whole (quickReject in
            // software, its RenderNode's clip on the device). [dispatchDraw] cuts at the padding box instead.
            clipToPadding = false
            clipChildren = false
        }

        override fun dispatchDraw(canvas: android.graphics.Canvas) {
            if (spills) return super.dispatchDraw(canvas)
            // Each side's border (left, top, right, bottom).
            val b = contentInsets
            val save = canvas.save()
            canvas.clipRect(b[0], b[1], width - b[2], height - b[3])
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // The icon cell (`#img-cell`)
    // -------------------------------------------------------------------------------------------------------------

    /**
     * `#img-cell`: a flex box that centers the icon (or the entity picture). The icon is [iconWidth] wide (button-card's
     * `size`, a share of the cell) and as tall as the cell; its glyph is the smaller side. While the row sizes to its
     * content, the cell's content is a square icon (or the picture at its aspect).
     */
    private inner class ImgCell(context: Context) : FrameLayout(context), ButtonGridLayout.NaturalHeight {
        var iconWidth: ButtonCardCss.Length? = null
        var iconHeight: ButtonCardCss.Length? = null
        var iconMaxWidth: ButtonCardCss.Length? = null
        var iconMaxHeight: ButtonCardCss.Length? = null
        var fixedCard = false
        var showingPicture = false
        /** `img#icon` uses content-box. Its padding surrounds the picture and percentages use the cell's inner width. */
        var picturePadding: List<ButtonCardCss.Length> = ZERO_BOX
        private var justify = "center"
        private var alignItems = "center"
        private var padCss = ZERO_BOX

        fun applyBox(decls: Map<String, ButtonCardCss.Decl>, vars: Map<String, String>) {
            justify = decls["justify-content"]?.value?.trim() ?: "center"
            alignItems = decls["align-items"]?.value?.trim() ?: "center"
            val bg = decls["background-color"]?.let { resolveColor(it.value, vars) }
            val radius = decls["border-radius"]?.value
            background = if (bg != null) GradientDrawable().apply {
                setColor(bg)
                // `50%` of a square cell is a circle; Android draws the largest radius as a pill.
                cornerRadius = radius?.let { r -> if (r.trim().endsWith("%")) 10_000f else css.length(r)?.px(0f)?.let { it * ctx.dp } } ?: 0f
            } else null
            clipToOutline = background != null
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            alpha = decls["opacity"]?.let { opacity(it.value) } ?: 1f
            padCss = sides(decls["padding"]?.let { css.box(it.value) } ?: ZERO_BOX, decls, "padding", vars)
        }

        private fun innerWidth(cellW: Int) = (cellW - padPx(1, cellW) - padPx(3, cellW)).coerceAtLeast(0)

        private fun iconBoxWidth(inner: Int): Int {
            val most = iconMaxWidth?.let { px(it.px(inner / ctx.dp, BASE_FONT_PX)) } ?: Int.MAX_VALUE
            val l = iconWidth?.takeIf { !it.isAuto } ?: return min(inner, most)
            return min(px(l.px(inner / ctx.dp, BASE_FONT_PX)), most)
        }

        /** The icon's or the picture's `max-height`, a % of it only where the cell's height [inner] is known. */
        private fun mostHeight(inner: Int?): Int =
            iconMaxHeight?.let { if (it.unit == "%" && inner == null) null else px(it.px((inner ?: 0) / ctx.dp, BASE_FONT_PX)) } ?: Int.MAX_VALUE

        private fun padPx(i: Int, cellW: Int) = px(padCss[i].px(cellW / ctx.dp))

        private fun picturePad(i: Int, inner: Float) = geckoPaddingPx(picturePadding[i], inner / ctx.dp, ctx.dp)

        /** The cell's content height at [cellW]: the square icon, a fixed icon height, or the picture at its aspect. */
        override fun naturalHeight(width: Int): Int {
            val cellW = width
            val inner = innerWidth(cellW)
            val iw = iconBoxWidth(inner)
            val h = when {
                showingPicture -> (iw * picture.aspect + picturePad(0, inner.toFloat()) + picturePad(2, inner.toFloat())).roundToInt()
                iconHeight != null -> px(iconHeight!!.px(0f, BASE_FONT_PX))
                // A card of fixed height puts the icon out of the flow (`position: absolute`): it sizes nothing.
                fixedCard -> 0
                else -> iw
            }.coerceAtMost(mostHeight(null))
            return h + padPx(0, cellW) + padPx(2, cellW)
        }

        override fun exactNaturalHeight(widthCss: Float): Float {
            val (t, r, b, l) = padCss.map { geckoPaddingPx(it, widthCss, ctx.dp) }
            val inner = (widthCss * ctx.dp - l - r).coerceAtLeast(0f)
            if (iconMaxWidth != null || iconMaxHeight != null || iconWidth?.unit == "em" || iconHeight?.unit == "em") return Float.NaN
            val iw = iconWidth?.takeIf { !it.isAuto }?.let { geckoPaddingPx(it, inner / ctx.dp, ctx.dp) } ?: inner
            val h = when {
                showingPicture -> if (iw.isNaN()) iw else {
                    val image = geckoPaddingPx(ButtonCardCss.Length(iw / ctx.dp * picture.aspect, "px"), 0f, ctx.dp)
                    image + picturePad(0, inner) + picturePad(2, inner)
                }
                iconHeight != null -> geckoPaddingPx(iconHeight!!, 0f, ctx.dp).takeIf { iconHeight!!.unit != "%" } ?: Float.NaN
                fixedCard -> 0f
                else -> iw
            }
            return h + t + b
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val innerH = (h - padPx(0, w) - padPx(2, w)).coerceAtLeast(0)
            val inner = innerWidth(w)
            val iw = iconBoxWidth(inner)
            if (showingPicture) {
                val innerPx = inner.toFloat()
                val (left, right) = snapSides(picturePad(3, innerPx), picturePad(1, innerPx))
                val (top, bottom) = snapSides(picturePad(0, innerPx), picturePad(2, innerPx))
                picture.setPadding(left, top, right, bottom)
            }
            val outerWidth = if (showingPicture) iw + picture.paddingLeft + picture.paddingRight else iw
            val ih = when {
                showingPicture -> {
                    val height = (iw * picture.aspect).roundToInt() + picture.paddingTop + picture.paddingBottom
                    if (fixedCard) height else min(height, innerH)
                }
                iconHeight != null -> px(iconHeight!!.px(innerH / ctx.dp, BASE_FONT_PX))
                else -> innerH
            }.coerceAtMost(mostHeight(innerH))
            for (i in 0 until childCount) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(outerWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ih.coerceAtLeast(0), MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(w, h)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val w = right - left
            val h = bottom - top
            val pl = padPx(3, w); val pr = padPx(1, w); val pt = padPx(0, w); val pb = padPx(2, w)
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c.visibility == GONE) continue
                val x = when (justify) {
                    "flex-start", "start", "left" -> pl
                    "flex-end", "end", "right" -> w - pr - c.measuredWidth
                    // GeckoView halves the free room in app units and snaps the icon to the nearest device px, a half
                    // going right: a 50 px icon (75 device px) in a 324 px card at 1.5x, 484 px inside its borders
                    // (1 px each, floored), is 204.5 px in and drawn at 205, where halving whole px put it at 204, a px
                    // left of HA's at 324 and 672 (#1436). Across only: GeckoView puts the cell's top a fraction of a
                    // px down (the card's `4%` padding), so the same rounding down the card isn't known to hold.
                    else -> pl + GeckoSnap.snap(GeckoSnap.au((w - pl - pr - c.measuredWidth).toFloat(), ctx.dp) / 2, ctx.dp)
                }
                val y = when (alignItems) {
                    "flex-start", "start" -> pt
                    "flex-end", "end" -> h - pb - c.measuredHeight
                    else -> pt + (h - pt - pb - c.measuredHeight) / 2
                }
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            }
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // The lock (`#overlay`, `#lock`)
    // -------------------------------------------------------------------------------------------------------------

    private inner class LockOverlay : FrameLayout(ctx.context), DragControl {
        private val lock = raw.optJSONObject("lock") ?: JSONObject()
        private val lockIcon = lock.optString("lock_icon", "mdi:lock-outline").ifEmpty { "mdi:lock-outline" }
        private val unlockIcon = lock.optString("unlock_icon", "mdi:lock-open-outline").ifEmpty { "mdi:lock-open-outline" }
        private val duration = (lock.opt("duration") as? Number)?.toLong() ?: 5L
        private val unlock = lock.optString("unlock", "tap").ifEmpty { "tap" }
        private val keepIcon = lock.optBoolean("keep_unlock_icon", false)
        private val iconView = MdiIconView(ctx.context)
        private var locked = true
        val isLocked: Boolean get() = locked
        private val relock = guardedRunnable("tick") { setLocked(true) }

        /** The card failed: no relock waits. */
        fun stop() = removeCallbacks(relock)

        init {
            addView(iconView, LayoutParams(px(24f), px(24f), Gravity.TOP or Gravity.END))
            alpha = 0.5f
            iconView.setIcon(lockIcon, ctx.primaryInk)
            val detector = GestureDetector(ctx.context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onSingleTapUp(e: MotionEvent): Boolean { if (unlock == "tap") tryUnlock(); return true }
                override fun onDoubleTap(e: MotionEvent): Boolean { if (unlock == "double_tap") tryUnlock(); return true }
                override fun onLongPress(e: MotionEvent) { if (unlock == "hold") tryUnlock() }
            })
            @Suppress("ClickableViewAccessibility")
            setOnTouchListener { _, ev -> if (locked) detector.onTouchEvent(ev) || true else false }
            // Without touch (a keyboard, TalkBack), activating the locked card unlocks it: the overlay is a button
            // that says it's locked and offers "Unlock". Touch keeps the configured gesture.
            setOnClickListener { if (locked) guardedRunnable("click") { tryUnlock() }.run() }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                    if (locked) {
                        info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, UNLOCK_LABEL))
                    }
                }
            }
            accessibilityState()
        }

        /** Locked: a focusable, clickable "Locked" button over the card. Unlocked: out of the way of the card. */
        private fun accessibilityState() {
            contentDescription = if (locked) LOCKED_LABEL else null
            isClickable = locked
            isFocusable = locked
            importantForAccessibility = if (locked) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun style(decls: Map<String, ButtonCardCss.Decl>, fontColor: Int?, vars: Map<String, String>) {
            val color = decls["color"]?.let { resolveColor(it.value, vars) } ?: fontColor ?: ctx.primaryInk
            iconView.tintColor = color
            alpha = decls["opacity"]?.let { opacity(it.value) } ?: 0.5f
            val pad = sides(decls["padding"]?.let { css.box(it.value) } ?: LOCK_PADDING, decls, "padding", vars)
            setPadding(px(pad[3].px(0f)), px(pad[0].px(0f)), px(pad[1].px(0f)), px(pad[2].px(0f)))
            // A flex row: its start is the page's.
            val rtl = pageRtl(this)
            val h = when (decls["justify-content"]?.value?.trim()) {
                "left" -> Gravity.LEFT
                "right" -> Gravity.RIGHT
                "flex-start", "start" -> if (rtl) Gravity.RIGHT else Gravity.LEFT
                "center" -> Gravity.CENTER_HORIZONTAL
                else -> if (rtl) Gravity.LEFT else Gravity.RIGHT
            }
            val v = when (decls["align-items"]?.value?.trim()) {
                "flex-end", "end" -> Gravity.BOTTOM
                "center" -> Gravity.CENTER_VERTICAL
                else -> Gravity.TOP
            }
            (iconView.layoutParams as LayoutParams).gravity = h or v
        }

        override fun fingerAt(x: Float, y: Float) = DragControl.Finger.SLIDES.takeIf { locked } // not for a tap over the screensaver

        private fun tryUnlock() {
            if (ctx.scope.lookOnly) return ctx.scope.taps?.wake() ?: Unit
            val exemptions = lock.optJSONArray("exemptions")
            if (exemptions != null) {
                val user = ctx.haUser()
                val id = user.optString("id"); val name = user.optString("name")
                if (id.isEmpty() || name.isEmpty()) return
                val ok = (0 until exemptions.length()).any { i ->
                    val e = exemptions.optJSONObject(i) ?: return@any false
                    e.optString("user") == id || e.optString("username") == name
                }
                if (!ok) {
                    ObjectAnimator.ofFloat(iconView, View.ALPHA, 1f, 0f, 1f).apply { duration = 1000; repeatCount = 2 }.start()
                    return
                }
            }
            setLocked(false)
            removeCallbacks(relock)
            postDelayed(relock, duration * 1000L)
        }

        private fun setLocked(on: Boolean) {
            val changed = locked != on
            locked = on
            accessibilityState()
            if (changed) announceForAccessibility(if (on) LOCKED_LABEL else UNLOCKED_LABEL)
            iconView.setIcon(if (on) lockIcon else unlockIcon, iconView.tintColor)
            iconView.animate().cancel()
            if (on) iconView.alpha = 1f
            else if (!keepIcon) iconView.animate().alpha(0f).setStartDelay(0).setDuration(1000).start()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            removeCallbacks(relock)
            setLocked(true)
        }
    }

    /** The typography a text part has: the card's, then its own declarations. */
    private data class TextStyle(
        val color: Int,
        val sizePx: Float,
        val weight: Int,
        val italic: Boolean,
        val family: String?,
        val transform: String?,
        val letterSpacing: String?,
        val lineHeight: String?,
        /** `styles.grid: text-align`, which the texts inherit. */
        val align: String? = null,
    )

    private fun TextStyle.with(decls: Map<String, ButtonCardCss.Decl>, vars: Map<String, String>): TextStyle = copy(
        color = decls["color"]?.let { resolveColor(it.value, vars, color) } ?: color,
        sizePx = decls["font-size"]?.let { fontSize(it.value, sizePx, vars) } ?: sizePx,
        weight = decls["font-weight"]?.let { weight(it.value, weight) } ?: weight,
        italic = decls["font-style"]?.value?.trim()?.let { it == "italic" || it == "oblique" } ?: italic,
        family = decls["font-family"]?.value ?: family,
        transform = decls["text-transform"]?.value?.trim() ?: transform,
        letterSpacing = decls["letter-spacing"]?.value ?: letterSpacing,
        lineHeight = decls["line-height"]?.value ?: lineHeight,
    )

    private fun fontSize(v: String, parentPx: Float, vars: Map<String, String>): Float? {
        val s = ThemeResolver.resolveValue(v, vars, 0).trim().lowercase(Locale.ROOT)
        FONT_KEYWORDS[s]?.let { return it }
        if (s == "smaller") return parentPx / 1.2f
        if (s == "larger") return parentPx * 1.2f
        return css.length(s)?.px(parentPx, parentPx)
    }

    private fun weight(v: String, parent: Int): Int? = when (val s = v.trim().lowercase(Locale.ROOT)) {
        "normal" -> 400
        "bold" -> 700
        "bolder" -> if (parent < 400) 400 else if (parent < 600) 700 else 900
        "lighter" -> if (parent < 600) 100 else if (parent < 800) 400 else 700
        else -> s.toIntOrNull()
    }

    private fun opacity(v: String): Float? {
        val s = v.trim()
        return (if (s.endsWith("%")) s.removeSuffix("%").toFloatOrNull()?.div(100f) else s.toFloatOrNull())?.coerceIn(0f, 1f)
    }

    private fun transform(text: String, t: String?): String = when (t) {
        "uppercase" -> text.uppercase(Locale.getDefault())
        "lowercase" -> text.lowercase(Locale.getDefault())
        "capitalize" -> text.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.getDefault()) } }
        else -> text
    }

    private fun TextView.setLineHeightCompat(px: Int) {
        val fm = paint.fontMetricsInt
        val natural = fm.descent - fm.ascent
        if (px != natural) setLineSpacing((px - natural).toFloat(), 1f)
    }

    companion object {
        /** `ha-card.button-card-main { font-size: 1.2rem }`. */
        const val BASE_FONT_PX = 1.2f * ButtonCardCss.ROOT_FONT_PX
        /** Keywords that leave an inherited property at its parent's value. */
        private val INHERITED = setOf("inherit", "unset", "revert")
        private val DEFAULT_PADDING = listOf(
            ButtonCardCss.Length(4f, "%"), ButtonCardCss.Length(0f, "px"), ButtonCardCss.Length(4f, "%"), ButtonCardCss.Length(0f, "px"),
        )
        private val ZERO_BOX = List(4) { ButtonCardCss.Length(0f, "px") }
        private const val LOCKED_LABEL = "Locked"
        private const val UNLOCKED_LABEL = "Unlocked"
        private const val UNLOCK_LABEL = "Unlock"

        private val LOCK_PADDING = listOf(
            ButtonCardCss.Length(8f, "px"), ButtonCardCss.Length(7f, "px"), ButtonCardCss.Length(8f, "px"), ButtonCardCss.Length(7f, "px"),
        )
        private val AUTO = setOf("auto", "auto-no-temperature")
        private const val DEFAULT_COLOR = "var(--primary-text-color)"
        private val TOGGLE_DOMAINS = setOf("fan", "input_boolean", "light", "switch", "group", "automation", "humidifier")
        private val FONT_KEYWORDS = mapOf(
            "xx-small" to 9f, "x-small" to 10f, "small" to 13f, "medium" to 16f, "large" to 18f, "x-large" to 24f, "xx-large" to 32f,
        )

        /** The theme's `ha-card` variables a card can set on itself, and the property each one feeds. */
        private val CARD_VAR_PROPS = listOf(
            "ha-card-background" to "background-color",
            "ha-card-border-radius" to "border-radius",
            "ha-card-border-color" to "border-color",
            "ha-card-border-width" to "border-width",
            "ha-card-box-shadow" to "box-shadow",
        )

        private fun truthy(v: Any?): Boolean = ButtonCardText.truthy(v)

        /** A color as CSS writes it, for the card surface's parser. */
        fun cssColor(c: Int): String = "rgba(${Color.red(c)}, ${Color.green(c)}, ${Color.blue(c)}, ${"%.4f".format(Locale.ROOT, Color.alpha(c) / 255f)})"
    }
}

/** button-card's state colors: `stateActive`, `stateColorCss` and the light color helpers (TinyColor's math). */
internal object ButtonCardColors {
    private val STATE_COLORED = setOf(
        "alarm_control_panel", "alert", "automation", "binary_sensor", "calendar", "camera", "climate", "cover",
        "device_tracker", "fan", "group", "humidifier", "input_boolean", "light", "lock", "media_player", "person",
        "plant", "remote", "schedule", "script", "siren", "sun", "switch", "timer", "update", "vacuum",
    )

    /** button-card's `stateActive` (HA's, as button-card ships it). */
    fun active(s: EntityState, state: String = s.state): Boolean {
        val domain = s.domain
        if (domain in setOf("button", "event", "input_button", "scene")) return state != "unavailable"
        if (state == "unavailable" || state == "unknown") return false
        if (state == "off" && domain != "alert") return false
        return when (domain) {
            "alarm_control_panel" -> state != "disarmed"
            "alert" -> state != "idle"
            "cover" -> state != "closed"
            "device_tracker", "person" -> state != "not_home"
            "lock" -> state != "locked"
            "media_player" -> state != "standby"
            "vacuum" -> state !in setOf("idle", "docked", "paused")
            "plant" -> state == "problem"
            "group" -> state in setOf("on", "home", "open", "locked", "problem")
            "timer" -> state == "active"
            "camera" -> state == "streaming"
            else -> true
        }
    }

    /** `stateColorCss`: a `var()` chain for the state's color, or null for a domain HA doesn't color. */
    fun stateColorCss(s: EntityState, state: String, colorType: String?): String? {
        if (state == "unavailable") return "var(--state-unavailable-color)"
        val props = properties(s, state, colorType) ?: return null
        return props.reversed().fold(null as String?) { acc, v -> "var($v${if (acc != null) ", $acc" else ""})" }
    }

    private val OVERRIDE = listOf("--ha-card-background", "--card-background-color")

    private fun properties(s: EntityState, state: String, colorType: String?): List<String>? {
        val dc = s.deviceClass
        if (s.domain == "sensor" && dc == "battery") {
            val v = state.toDoubleOrNull()
            if (v != null) return listOf(when { v >= 70 -> "--state-sensor-battery-high-color"; v >= 30 -> "--state-sensor-battery-medium-color"; else -> "--state-sensor-battery-low-color" })
        }
        if (s.domain == "group") {
            val ids = (s.attributes["entity_id"] as? List<*>)?.map { it.toString().substringBefore('.') }?.toSet()
            val g = ids?.singleOrNull()
            if (g != null && g in STATE_COLORED) return domainProps(g, s, state, colorType)
        }
        if (s.domain in STATE_COLORED) return domainProps(s.domain, s, state, colorType)
        if (colorType == "card" || colorType == "label-card") return OVERRIDE
        return null
    }

    private fun domainProps(domain: String, s: EntityState, state: String, colorType: String?): List<String> {
        val activeKey = if (active(s, state)) "active" else "inactive"
        if ((colorType == "card" || colorType == "label-card") && activeKey == "inactive") return OVERRIDE
        val key = slugify(state)
        val out = ArrayList<String>()
        s.deviceClass?.let { out += "--state-$domain-$it-$key-color" }
        out += "--state-$domain-$key-color"
        out += "--state-$domain-$activeKey-color"
        out += "--state-$activeKey-color"
        return out
    }

    /** button-card's `slugify(value, '_')` for the state words HA uses. */
    fun slugify(v: String): String = v.lowercase(Locale.ROOT).replace(Regex("""\s+"""), "_").replace("&", "_and_")
        .replace(Regex("""[^\w-]+"""), "").replace('-', '_').replace(Regex("""(_)\1+"""), "_").trim('_')

    /** `getLightColorBasedOnTemperature`: blue-ish to white to orange-ish across the light's mireds. */
    fun temperatureColor(current: Float, min: Float, max: Float): String {
        val mix = (current - min) / (max - min) * 100f
        val low = Color.rgb(166, 209, 255)
        val white = Color.WHITE
        val high = Color.rgb(255, 160, 0)
        val c = if (mix < 50) mixColors(low, white, mix * 2) else mixColors(white, high, (mix - 50) * 2)
        return "rgb(${Color.red(c)}, ${Color.green(c)}, ${Color.blue(c)})"
    }

    /** TinyColor's `mix(color2, amount)`: [amount] percent of the way from [a] to [b]. */
    fun mixColors(a: Int, b: Int, amount: Float): Int {
        val p = amount / 100f
        fun ch(x: Int, y: Int) = ((y - x) * p + x).roundToInt().coerceIn(0, 255)
        val alpha = ((Color.alpha(b) - Color.alpha(a)) * p + Color.alpha(a)).roundToInt().coerceIn(0, 255)
        return Color.argb(alpha, ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    /** `applyBrightnessToColor`'s `mix('black', amount)`. */
    fun mixBlack(c: Int, amount: Float): Int = mixColors(c, Color.BLACK, amount)

    /** TinyColor's `getLuminance` (WCAG relative luminance, alpha ignored). */
    fun luminance(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }

    /** HA's frontend globals the state colors name (2026.11's `color.globals`), under any theme. */
    val HA_GLOBALS: Map<String, String> = linkedMapOf(
        "red-color" to "#f44336", "pink-color" to "#e91e63", "purple-color" to "#926bc7", "deep-purple-color" to "#6e41ab",
        "indigo-color" to "#3f51b5", "blue-color" to "#2196f3", "light-blue-color" to "#03a9f4", "cyan-color" to "#00bcd4",
        "teal-color" to "#009688", "green-color" to "#4caf50", "light-green-color" to "#8bc34a", "lime-color" to "#cddc39",
        "yellow-color" to "#ffeb3b", "amber-color" to "#ffc107", "orange-color" to "#ff9800", "deep-orange-color" to "#ff6f22",
        "brown-color" to "#795548", "light-grey-color" to "#bdbdbd", "grey-color" to "#9e9e9e", "dark-grey-color" to "#606060",
        "blue-grey-color" to "#607d8b", "black-color" to "#000000", "white-color" to "#ffffff",
        "state-active-color" to "var(--amber-color)", "state-inactive-color" to "var(--grey-color)",
        "state-icon-color" to "#44739e",
        "state-unavailable-color" to "var(--state-icon-unavailable-color, var(--disabled-text-color))",
        "state-alarm_control_panel-armed_away-color" to "var(--green-color)",
        "state-alarm_control_panel-armed_custom_bypass-color" to "var(--green-color)",
        "state-alarm_control_panel-armed_home-color" to "var(--green-color)",
        "state-alarm_control_panel-armed_night-color" to "var(--green-color)",
        "state-alarm_control_panel-armed_vacation-color" to "var(--green-color)",
        "state-alarm_control_panel-arming-color" to "var(--orange-color)",
        "state-alarm_control_panel-disarming-color" to "var(--orange-color)",
        "state-alarm_control_panel-pending-color" to "var(--orange-color)",
        "state-alarm_control_panel-triggered-color" to "var(--red-color)",
        "state-alert-off-color" to "var(--orange-color)", "state-alert-on-color" to "var(--red-color)",
        "state-binary_sensor-active-color" to "var(--amber-color)",
        "state-binary_sensor-battery-on-color" to "var(--red-color)",
        "state-binary_sensor-carbon_monoxide-on-color" to "var(--red-color)",
        "state-binary_sensor-gas-on-color" to "var(--red-color)",
        "state-binary_sensor-glass_break-on-color" to "var(--red-color)",
        "state-binary_sensor-heat-on-color" to "var(--red-color)",
        "state-binary_sensor-lock-on-color" to "var(--red-color)",
        "state-binary_sensor-moisture-on-color" to "var(--red-color)",
        "state-binary_sensor-problem-on-color" to "var(--red-color)",
        "state-binary_sensor-safety-on-color" to "var(--red-color)",
        "state-binary_sensor-smoke-on-color" to "var(--red-color)",
        "state-binary_sensor-sound-on-color" to "var(--red-color)",
        "state-binary_sensor-tamper-on-color" to "var(--red-color)",
        "state-climate-auto-color" to "var(--green-color)", "state-climate-cool-color" to "var(--blue-color)",
        "state-climate-dry-color" to "var(--orange-color)", "state-climate-fan_only-color" to "var(--cyan-color)",
        "state-climate-heat-color" to "var(--deep-orange-color)", "state-climate-heat-cool-color" to "var(--amber-color)",
        "state-cover-active-color" to "var(--purple-color)",
        "state-device_tracker-active-color" to "var(--blue-color)", "state-device_tracker-home-color" to "var(--green-color)",
        "state-fan-active-color" to "var(--cyan-color)", "state-humidifier-on-color" to "var(--blue-color)",
        "state-lawn_mower-active-color" to "var(--teal-color)", "state-lawn_mower-error-color" to "var(--red-color)",
        "state-light-active-color" to "var(--amber-color)",
        "state-lock-jammed-color" to "var(--red-color)", "state-lock-locked-color" to "var(--green-color)",
        "state-lock-locking-color" to "var(--orange-color)", "state-lock-open-color" to "var(--red-color)",
        "state-lock-opening-color" to "var(--orange-color)", "state-lock-unlocked-color" to "var(--red-color)",
        "state-lock-unlocking-color" to "var(--orange-color)",
        "state-media_player-active-color" to "var(--light-blue-color)",
        "state-person-active-color" to "var(--blue-color)", "state-person-home-color" to "var(--green-color)",
        "state-plant-active-color" to "var(--red-color)",
        "state-sensor-battery-high-color" to "var(--green-color)", "state-sensor-battery-low-color" to "var(--red-color)",
        "state-sensor-battery-medium-color" to "var(--orange-color)",
        "state-siren-active-color" to "var(--red-color)",
        "state-sun-above_horizon-color" to "var(--amber-color)", "state-sun-below_horizon-color" to "var(--indigo-color)",
        "state-switch-active-color" to "var(--amber-color)", "state-update-active-color" to "var(--orange-color)",
        "state-vacuum-active-color" to "var(--teal-color)", "state-vacuum-error-color" to "var(--red-color)",
        "state-valve-active-color" to "var(--blue-color)",
    )
}

internal object CustomButtonCardSpec : CardSpec(
    type = "custom:button-card",
    build = { CustomButtonCardView(ctx, card) },
    // button-card's getCardSize: its `card_size`, 3 by default.
    masonry = MasonrySize.Static { (raw.opt("card_size") as? Number)?.toInt()?.takeIf { it > 0 } ?: 3 },
    // button-card answers only with `section_mode`: 6 columns, 2 rows; otherwise the full width.
    gridDefaults = { if (raw.optBoolean("section_mode", false)) HaGridSize(6, 2) else HaGridSize(12, null) },
    optionCheck = { ButtonCardCompat.check(raw, reasons, notes) },
)
