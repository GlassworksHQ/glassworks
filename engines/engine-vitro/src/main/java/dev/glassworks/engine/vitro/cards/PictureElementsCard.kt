/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** One overlay of a `picture-elements` card, positioned by its `style.left` / `style.top` percentages. */
data class PictureElement(
    val type: String,
    val entity: String?,
    val icon: String?,
    val title: String?,
    val prefix: String,
    val suffix: String,
    val xFrac: Float,
    val yFrac: Float,
    val raw: JSONObject,
)

/**
 * Native HA `picture-elements` card (`hui-picture-elements-card`): a floorplan image with live `state-icon`,
 * `state-label`, `state-badge`, `icon` and `service-button` ([PictureServiceButton]) overlays centered on their
 * `left` / `top` percentages, and `conditional` elements' children. The image is `image`, else the `camera_image`
 * entity's picture. `image` elements are not drawn.
 */
class PictureElementsCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val floorplan = FloorplanLayout(ctx.context)
    private val imageView = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val fixedRatio: Float? = parseAspectRatio(config.raw.optString("aspect_ratio", ""))
    /** The picture on screen, and the one being loaded (cleared when that load fails, so a later update retries it). */
    private var shownUrl: String? = null
    private var loadingUrl: String? = null
    private var imageRequest = 0

    /** Conditional elements' children whose conditions read the clock or the user: checked each second, and as the card resumes. */
    private val timedChecks = ArrayList<() -> Unit>()

    private val timedTick = object : Runnable {
        override fun run() {
            if (paused || !isAttachedToWindow) return
            timedChecks.forEach { it() }
            ctx.main.postDelayed(this, 1_000L)
        }
    }

    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        if (timedChecks.isEmpty()) return
        ctx.main.removeCallbacks(timedTick)
        if (!paused && isAttachedToWindow) {
            timedChecks.forEach { it() }
            ctx.main.postDelayed(timedTick, 1_000L)
        }
    }

    init {
        floorplan.ratio = fixedRatio ?: DEFAULT_RATIO
        floorplan.addView(imageView, FloorplanLayout.Params(fill = true))
        addView(floorplan, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val image = config.raw.text("image")
        val camera = config.raw.text("camera_image")
        when {
            image != null -> load(image)
            camera != null -> observe(camera) { s -> s?.entityPicture?.let(::load) }
        }
        parseElements(config.raw.optJSONArray("elements")).forEach(::addElement)
    }

    private fun load(url: String) {
        if (url == loadingUrl) return
        // Every request after this one (or a return to the picture on screen) takes ownership from it: only the newest
        // call may clear [loadingUrl] or show its picture.
        val request = ++imageRequest
        if (url == shownUrl) {
            loadingUrl = null
            return
        }
        loadingUrl = url
        ctx.loadImage(url, this) { bmp ->
            if (request != imageRequest) return@loadImage
            loadingUrl = null
            if (bmp == null) return@loadImage
            shownUrl = url
            imageView.setImageBitmap(bmp)
            if (fixedRatio == null && bmp.width > 0) {
                // No aspect_ratio: follow the picture's own shape, so FIT_XY is exact and nothing is cropped.
                imageView.scaleType = ImageView.ScaleType.FIT_XY
                floorplan.ratio = bmp.height.toFloat() / bmp.width
                floorplan.requestLayout()
            }
        }
    }

    /** Adds [el], shown only while [conditions] (those of every `conditional` element around it) all pass. */
    private fun addElement(el: PictureElement, conditions: List<VisibilityCondition> = emptyList()) {
        if (el.type == "conditional") {
            // hui-conditional-element is a container that keeps its place (createStyledHuiElement gives it no
            // `.element` class): its children are placed on the card by their own styles, in its place in the order,
            // and taken off the card while its conditions fail.
            val all = conditions + VisibilityCondition.parseList(el.raw.optJSONArray("conditions"))
            parseElements(el.raw.optJSONArray("elements")).forEach { addElement(it, all) }
            return
        }
        val view: View = when (el.type) {
            "state-icon" -> stateIcon(el)
            "state-label" -> stateLabel(el)
            "state-badge" -> stateBadge(el)
            "icon" -> plainIcon(el)
            // createHuiElement turns `action-button` into `service-button`.
            "service-button", "action-button" -> serviceButton(el)
            else -> return
        }
        el.title?.let { view.contentDescription = it }
        // HA's tooltip (computeTooltip) when the element has no title: "Window light: Off", what TalkBack reads.
        val eid = el.entity
        if (el.title == null && eid != null && view !is TextView) {
            observe(eid) { s -> view.contentDescription = s?.let { "${it.displayName}: ${it.formattedState()}" } ?: eid }
        }
        // No title and no entity (an `icon` element): HA's computeTooltip from its tap and hold actions.
        if (el.title == null && eid == null && view !is TextView) view.contentDescription = PictureTooltip.of(el.raw)
        floorplan.addView(view, FloorplanLayout.Params(el.xFrac, el.yFrac))
        if (conditions.isNotEmpty()) showWhile(view, conditions)
    }

    /** Shows [view] while [conditions] pass, checked again as their entities change, and each second for the clock or the user. */
    private fun showWhile(view: View, conditions: List<VisibilityCondition>) {
        val update = {
            val widthDp = (resources.displayMetrics.widthPixels / ctx.dp).toInt()
            val userId = ctx.haUser().optString("id", "").ifEmpty { null }
            val shown = conditions.all { VisibilityCondition.evaluateAt(it, ctx.now(), ctx.store::get, widthDp, userId, ctx.scope.viewColumns) }
            view.visibility = if (shown) VISIBLE else GONE
        }
        val refs = LinkedHashSet<String>()
        conditions.forEach { it.referencedEntities(refs) }
        refs.forEach { id -> observe(id) { update() } }
        if (conditions.any { it.dependsOnTime() || it.dependsOnUser() }) {
            if (timedChecks.isEmpty()) {
                renewing {
                    ctx.main.post(timedTick)
                    ({ ctx.main.removeCallbacks(timedTick) })
                }
            }
            timedChecks += update
        }
        update()
    }

    /** Whether [eid] doesn't exist, as an element's `!stateObj` reads it: HA draws its hui-warning-element then. */
    private fun warnsMissing(eid: String, s: EntityState?): Boolean = s == null && ctx.store.isMissing(eid)

    private fun bindActions(view: View, el: PictureElement, defaultTap: String) {
        val tap = ActionConfig.parse(el.raw.optJSONObject("tap_action"), defaultTap)
        val hold = ActionConfig.parse(el.raw.optJSONObject("hold_action"), "more-info")
        view.isClickable = true
        // hui-warning-element, drawn while the entity doesn't exist, has no action handler: no tap, hold or double tap
        // acts then, and they act again once the entity is back.
        fun missing() = el.entity?.let { ctx.store[it] == null && ctx.store.isMissing(it) } == true
        view.setGuardedClickListener { if (!missing()) ctx.performAction(tap, el.entity) }
        view.bindHoldAction(ctx, hold, el.entity) { !missing() }
        view.bindDoubleTapAction(ctx, ActionConfig.doubleTap(el.raw), el.entity) { !missing() }
    }

    private fun overlayColor(alpha: Float) = CardSurface.withAlpha(ctx.theme.cardBackgroundColor, alpha)

    private fun tintFor(s: EntityState?): Int = s?.lightTintColor() ?: iconColorFor(ctx, s)

    private fun stateIcon(el: PictureElement): View {
        val icon = MdiIconView(ctx.context)
        // hui-state-icon-element: a bare 40 px state-badge, its 24 px icon in the middle, nothing behind it.
        val halo = FrameLayout(ctx.context).apply {
            addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        }
        halo.layoutParams = LayoutParams(ctx.px(40f), ctx.px(40f))
        // hui-state-icon-element: more-info on a tap, whatever the domain (it never toggles by default).
        bindActions(halo, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s ->
                // hui-state-icon-element renders hui-warning-element while the entity doesn't exist: the 24 px
                // `mdi:alert-outline` in `--warning-color`, where the state badge was, with no action.
                val missing = warnsMissing(eid, s)
                icon.setIcon(if (missing) "mdi:alert-outline" else MdiIcons.resolveIconName(el.icon, s), if (missing) haWarningColor(ctx) else tintFor(s))
            }
        } else {
            icon.setIcon(el.icon ?: "mdi:home", ctx.theme.stateIconColor)
        }
        return halo
    }

    private fun stateLabel(el: PictureElement): View {
        // hui-state-label-element: `div { padding: 8px; white-space: nowrap }` in the card's 14 px / 400 on a 22.4 px
        // line, nothing behind it.
        val label = extLabel(ctx, 14f, ctx.theme.primaryTextColor).apply {
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f))
            minHeight = (38.4f * ctx.dp).roundToInt()
        }
        bindActions(label, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s -> label.text = labelText(el, s) }
        } else {
            label.text = labelText(el, null)
        }
        return label
    }

    private fun stateBadge(el: PictureElement): View {
        // ha-label-badge's `.value`: `overflow: hidden; text-overflow: ellipsis` in a `white-space: nowrap` badge
        // (ha-label-badge.ts:67, 76-80).
        val value = extLabel(ctx, 11f, ctx.theme.primaryTextColor, Inter.MEDIUM, cut = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val icon = MdiIconView(ctx.context)
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(overlayColor(0.85f))
        }
        val badge = FrameLayout(ctx.context).apply {
            background = ring
            addView(value, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(icon, LayoutParams(ctx.px(20f), ctx.px(20f), Gravity.CENTER))
        }
        badge.layoutParams = LayoutParams(ctx.px(40f), ctx.px(40f))
        bindActions(badge, el, "more-info")
        val eid = el.entity ?: return badge
        observe(eid) { s ->
            // hui-state-badge-element: hui-warning-element (the icon alone, no badge, no action) while the entity
            // doesn't exist.
            if (warnsMissing(eid, s)) {
                badge.background = null
                value.visibility = GONE
                icon.visibility = VISIBLE
                icon.layoutParams = (icon.layoutParams as LayoutParams).apply { width = ctx.px(24f); height = ctx.px(24f) }
                icon.setIcon("mdi:alert-outline", haWarningColor(ctx))
                return@observe
            }
            badge.background = ring
            icon.layoutParams = (icon.layoutParams as LayoutParams).apply { width = ctx.px(20f); height = ctx.px(20f) }
            val color = if (s?.isActive == true) ctx.theme.activeColor(s.domain) else ctx.theme.dividerColor
            ring.setStroke(ctx.px(2f).coerceAtLeast(1), s?.lightTintColor() ?: color)
            val shown = s?.takeIf { !it.isUnavailable && (it.unit != null || it.state.toDoubleOrNull() != null) }
            value.visibility = if (shown != null) VISIBLE else GONE
            icon.visibility = if (shown != null) GONE else VISIBLE
            if (shown != null) {
                value.text = "${shown.state}${shown.unit.orEmpty()}"
            } else {
                icon.setIcon(MdiIcons.resolveIconName(el.icon, s), tintFor(s))
            }
        }
        return badge
    }

    private fun plainIcon(el: PictureElement): View {
        val icon = MdiIconView(ctx.context)
        val box = iconLine(icon, ctx.px(24f))
        bindActions(box, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s -> icon.setIcon(MdiIcons.resolveIconName(el.icon, s), tintFor(s)) }
        } else {
            icon.setIcon(el.icon ?: "mdi:home", ctx.theme.primaryTextColor)
        }
        return box
    }

    /**
     * hui-icon-element's box around its [icon] of [side] px. Placed absolutely, the host is a block holding one line:
     * its `ha-icon` is `display: inline-flex`, as big as its glyph, and sits on the baseline (a box with no text has its
     * bottom for a baseline). That line is the card's 14 px strut on HA's 1.6 line, so the host reaches the strut's
     * descent and half-leading under the icon, and the strut's top above it when the icon is shorter. translate(-50%,
     * -50%) centres that box, not the icon: a 40 px icon sits about 3.3 CSS px above its `top`. The box is also what a
     * tap hits, as HA's hit test takes the host's rect.
     */
    private fun iconLine(icon: View, side: Int): View {
        val probe = extLabel(ctx, 14f, 0)
        val fm = probe.paint.fontMetrics
        val size = probe.textSize
        val line = size * 1.6f
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, size, line, probe.typeface)
        val top = maxOf(side.toFloat(), above)
        return FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(icon, LayoutParams(side, side).apply { topMargin = (top - side).roundToInt() })
            layoutParams = LayoutParams(side, (top + line - above).roundToInt())
        }
    }

    private fun serviceButton(el: PictureElement): View = PictureServiceButton(ctx, el.raw)

    companion object {
        /** HA's 16:9 until the image tells us its own shape. */
        private const val DEFAULT_RATIO = 9f / 16f

        /** `"35%"` → `0.35`; anything that isn't a 0–100 percentage → `0.5` (the center). */
        fun parsePercent(v: String?): Float {
            val t = v?.trim().orEmpty()
            if (!t.endsWith("%")) return 0.5f
            val n = t.dropLast(1).trim().toFloatOrNull() ?: return 0.5f
            return if (n in 0f..100f) n / 100f else 0.5f
        }

        /** HA's `aspect_ratio` (`16:9`, `16x9`, `1.78` or `56%`) as height ÷ width, or null when unset or invalid. */
        fun parseAspectRatio(v: String?): Float? {
            val t = v?.trim().orEmpty()
            if (t.isEmpty()) return null
            if (t.endsWith("%")) return t.dropLast(1).trim().toFloatOrNull()?.takeIf { it > 0f }?.div(100f)
            val parts = t.split(':', 'x', 'X')
            if (parts.size == 2) {
                val w = parts[0].trim().toFloatOrNull() ?: return null
                val h = parts[1].trim().toFloatOrNull() ?: return null
                return if (w > 0f && h > 0f) h / w else null
            }
            return t.toFloatOrNull()?.takeIf { it > 0f }?.let { 1f / it }
        }

        /** The drawable `elements[]` of a card, in order, each with its fractional position. */
        fun parseElements(arr: JSONArray?): List<PictureElement> {
            if (arr == null) return emptyList()
            val out = ArrayList<PictureElement>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val style = o.optJSONObject("style")
                out += PictureElement(
                    type = o.optString("type", ""),
                    entity = o.text("entity"),
                    icon = o.optString("icon", "").ifEmpty { null },
                    title = o.optString("title", "").ifEmpty { null },
                    prefix = o.optString("prefix", ""),
                    suffix = o.optString("suffix", ""),
                    xFrac = parsePercent(style?.optString("left", "")),
                    yFrac = parsePercent(style?.optString("top", "")),
                    raw = o,
                )
            }
            return out
        }

        /** A `state-label`'s text: `prefix`, the state (or `attribute`), `suffix`; `…` while the state is unknown. */
        fun labelText(el: PictureElement, s: EntityState?): String {
            val attr = el.raw.optString("attribute", "")
            val value = when {
                s == null -> "…"
                attr.isNotEmpty() -> s.attributes[attr]?.toString() ?: "…"
                else -> s.formattedState()
            }
            return "${el.prefix}$value${el.suffix}"
        }
    }
}

/**
 * The floorplan box: as tall as [ratio] × its width, the image filling it, and every other child centered on its
 * fractional `(x, y)` point.
 */
internal class FloorplanLayout(context: Context) : FrameLayout(context) {
    var ratio: Float = 9f / 16f

    init {
        // HA's elements are `overflow: visible`: what an element draws past its own box (a service button's wrapped lines
        // past its 40 px pill) shows, and only the card's edge cuts it. Android clips each child to its own bounds when
        // its parent clips children, so this box doesn't; the card around it clips at this box's edge, the card's.
        clipChildren = false
        clipToPadding = false
    }

    class Params(val xFrac: Float = 0.5f, val yFrac: Float = 0.5f, val fill: Boolean = false) :
        FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    override fun addView(child: View, params: android.view.ViewGroup.LayoutParams) {
        // Keep an element's own size (set when it was built) and add its position.
        val own = child.layoutParams
        val p = params as? Params ?: Params()
        if (own != null && !p.fill) {
            p.width = own.width
            p.height = own.height
        }
        super.addView(child, p)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            (w * ratio).roundToInt()
        }
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params
            if (p?.fill == true) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            } else if (c is dev.glassworks.engine.vitro.ui.FlexMinWidth) {
                // An element is absolutely placed, so its used width is CSS's fit-content (CSS 2.1 §10.3.7): its
                // max-content, unless that's more than the room right of its `left`, then that room, but never under its
                // widest word. The room keeps its fraction, as CSS's does (95 % of 150 px leaves 7.5). A service button's
                // title wraps in it (#3404 device run, w150), its pill that wide (`ha-button { width: 100% }`).
                val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                c.measure(free, free)
                val room = w - (p?.xFrac ?: 0.5f) * w
                if (c.measuredWidth > room) {
                    val used = maxOf(room, c.minContentWidth().toFloat()).roundToInt()
                    c.measure(MeasureSpec.makeMeasureSpec(used, MeasureSpec.EXACTLY), free)
                }
            } else {
                measureChild(c, MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params ?: Params()
            if (p.fill) {
                c.layout(0, 0, w, h)
                continue
            }
            val cx = (p.xFrac * w).roundToInt()
            val cy = (p.yFrac * h).roundToInt()
            val l = cx - c.measuredWidth / 2
            val t = cy - c.measuredHeight / 2
            c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// humidifier
// ---------------------------------------------------------------------------------------------

internal object PictureElementsCardSpec : CardSpec(
    type = "picture-elements",
    build = { PictureElementsCardView(ctx, card) },
    masonry = MasonrySize.Static { 4 },
    fullHeight = true,
    configError = {
        when {
            !hasImage(raw, ::truthy) -> "Image required"
            raw.opt("elements") !is JSONArray -> "Elements required"
            else -> null
        }
    },
)
