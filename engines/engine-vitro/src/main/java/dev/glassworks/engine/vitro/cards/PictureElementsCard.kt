/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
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
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.displayLongerPx

/**
 * Native HA `picture-elements` card (`hui-picture-elements-card`): a floorplan image with live `state-icon`,
 * `state-label`, `state-badge`, `icon`, `service-button` ([PictureServiceButton]) and `image` ([PictureImageElement])
 * overlays placed by `left` / `top`, sized by optional `width` / `height`, and transformed by `transform` (defaulting
 * to HA's `translate(-50%, -50%)`), plus `conditional` elements' children. The background image is `image`, else the
 * `camera_image` entity's picture.
 */
class PictureElementsCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight, FollowsViewport {
    private val floorplan = FloorplanLayout(ctx.context)
    private val imageView: ImageView = PhotoView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val sized = SizedPicture(ctx, imageView) {
        PictureBox(imageView.width, if (fixedRatio == null) 0 else imageView.height, fills = true, most = resources.displayLongerPx)
    }

    /** The picture's shape in the cell's exact width, not its whole one (#3469); NaN with no exact width. */
    override val exactHeightPx: Float
        get() = ExactOrigin.exactWidthOf(this)?.let { (it - paddingLeft - paddingRight) * floorplan.ratio + paddingTop + paddingBottom } ?: Float.NaN

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        floorplan.reachDown(bottom - top - measuredHeight)
    }

    private val fixedRatio: Float? = parseAspectRatio(config.raw.opt("aspect_ratio") as? String)
    /** The picture on screen, and the one being loaded (cleared when that load fails, so a later update retries it). */
    private var shownUrl: String? = null
    private var loadingUrl: String? = null
    private var imageRequest = 0

    /** Conditional elements' children whose conditions read the clock or the user: checked each second, and as the card resumes. */
    private val timedChecks = ArrayList<() -> Unit>()

    /** Those whose conditions read the window's width (HA's media query listener): checked as it changes. */
    private val screenChecks = ArrayList<() -> Unit>()

    private fun checkScreen() {
        if (screenChecks.isNotEmpty()) runGuarded("resize") { screenChecks.forEach { it() } }
    }

    override fun viewportChanged() = checkScreen()

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        checkScreen()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        checkScreen() // A detached card may have missed the resize.
    }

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

    override fun onCardFailed() {
        for (i in 0 until floorplan.childCount) (floorplan.getChildAt(i) as? PictureImageElement)?.stopFeed()
    }

    init {
        floorplan.ratio = fixedRatio ?: DEFAULT_RATIO
        floorplan.addView(imageView, FloorplanLayout.Params(fill = true))
        addView(floorplan, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val image = MediaSourceResolver.extractImageUrl(config.raw.opt("image"))
        val camera = config.raw.text("camera_image")
        when {
            image != null -> {
                val mediaImageEntity = MediaSourceResolver.imageEntityId(image)
                if (mediaImageEntity != null) {
                    observe(mediaImageEntity) { s ->
                        val target = MediaSourceResolver.imageEntityUrl(mediaImageEntity, s)
                        if (target != null) {
                            load(target)
                        } else if (s == null && !ctx.store.isMissing(mediaImageEntity)) {
                            if (shownUrl == null && loadingUrl == null) load(image)
                        } else {
                            clearImage()
                        }
                    }
                } else {
                    load(image)
                }
            }
            camera != null -> observe(camera) { s -> s?.entityPicture?.let(::load) }
        }
        parseElements(config.raw.optJSONArray("elements")).forEach(::addElement)
    }

    private fun clearImage() {
        ++imageRequest
        loadingUrl = null
        shownUrl = null
        sized.clear()
        imageView.setImageDrawable(null)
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
        sized.load(url) { bmp ->
            // Again, sharper, for the same request ([SizedPicture]).
            if (request != imageRequest) return@load
            loadingUrl = null
            if (bmp == null) return@load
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
        val style = styleOf(el)
        val widthSize = parseElementSize(style?.text("width"))
        val heightSize = parseElementSize(style?.text("height"))
        val transform = parseElementTransform(style?.text("transform"))
        val explicitSize = widthSize != null || heightSize != null
        val built: View = when (el.type) {
            "state-icon" -> stateIcon(el, bindOwnActions = !explicitSize)
            "state-label" -> stateLabel(el, bindOwnActions = true)
            "state-badge" -> stateBadge(el, bindOwnActions = !explicitSize)
            "icon" -> plainIcon(el, bindOwnActions = !explicitSize)
            // createHuiElement turns `action-button` into `service-button`.
            "service-button", "action-button" -> serviceButton(el)
            "image" -> PictureImageElement(ctx, el.raw, ::observe) { v ->
                bindActions(v, el, "more-info", warnWhenMissing = false, passThroughWhenNone = true)
            }
            else -> return
        }
        val ownActions = el.type == "service-button" || el.type == "action-button" || el.type == "state-label"
        val view: View = if (explicitSize && el.type != "image") {
            ElementBox(ctx.context, built, spillTouch = ownActions, rtl = ElementTextStyle(ctx, style).rtl).also { box ->
                if (!ownActions) bindActions(box, el, "more-info")
            }
        } else {
            built
        }
        // Keep one TalkBack stop per element: for ownActions (state-label / service-button) inside ElementBox, describe
        // only the interactive inner view (PictureServiceButton already sets its HaButton's description). For a sized
        // state-badge, mirror onto the leaf view (marked non-important for a11y) so ParityRender.describedViews sees it.
        fun setDescription(desc: String?) {
            if (view is ElementBox && ownActions) {
                if (el.type == "state-label") built.contentDescription = desc
                return
            }
            view.contentDescription = desc
            if (view is ElementBox && built !is ViewGroup) {
                built.contentDescription = desc
                built.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        el.title?.let(::setDescription)
        // HA's tooltip (computeTooltip) when the element has no title: "Window light: Off", what TalkBack reads.
        val eid = el.entity ?: el.raw.text("camera_image") ?: el.raw.text("image_entity")
        if (el.title == null && eid != null && el.type != "state-label") {
            observe(eid) { s -> setDescription(s?.let { "${it.displayName}: ${it.formattedState()}" } ?: eid) }
        }
        elementAlpha(style)?.let { view.alpha = it }
        style?.text("background-color")?.let { dev.glassworks.engine.vitro.theme.CssColors.parse(it) }?.let(view::setBackgroundColor)
        // No title and no entity (an `icon` or static `image` element): HA's computeTooltip from its tap and hold actions.
        if (el.title == null && eid == null && el.type != "state-label") setDescription(PictureTooltip.of(el.raw))
        floorplan.addView(
            view,
            FloorplanLayout.Params(
                el.xFrac, el.yFrac,
                xPx = el.xPx * ctx.dp, yPx = el.yPx * ctx.dp,
                widthSize = widthSize, heightSize = heightSize, transform = transform,
                layer = elementLayer(style), takesTouch = style?.text("pointer-events")?.trim() != "none",
            ),
        )
        if (el.type in ROUTED_TYPES) {
            val target = if (ownActions) built else view
            floorplan.touch.route(view, RoutedElement(target, (built as? StateLabelView)?.label) { !warns(el) && hasAnyAction(el) })
        }
        if (conditions.isNotEmpty()) showWhile(view, conditions)
    }

    /** Shows [view] while [conditions] pass, checked again as their entities or the window's size change, and each second for the clock or the user. */
    private fun showWhile(view: View, conditions: List<VisibilityCondition>) {
        val update = { view.visibility = if (ctx.holds(conditions)) VISIBLE else GONE }
        val refs = LinkedHashSet<String>()
        conditions.forEach { it.referencedEntities(refs) }
        refs.forEach { id -> observe(id) { update() } }
        if (conditions.any { it.dependsOnScreen() }) screenChecks += update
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

    private fun styleOf(el: PictureElement): JSONObject? = el.raw.optJSONObject("style")

    /**
     * The element's `--mdc-icon-size` in device px ([fallbackCss] CSS px without one): `ha-icon`'s and the state
     * badge's icon size (#3335). Rounded, and a positive size is at least a px: GeckoView snaps the svg's box to device
     * px, so `.5px` paints a 1 px glyph at 1.5x, not none.
     */
    private fun iconPx(el: PictureElement, fallbackCss: Float): Int {
        val css = cssPx(styleOf(el)?.text("--mdc-icon-size")) ?: fallbackCss
        return if (css > 0f) maxOf(1, (css * ctx.dp).roundToInt()) else 0
    }

    /** The element's CSS `color`, which its text and `ha-icon` inherit (#3335); null without one. */
    private fun styleColor(el: PictureElement): Int? = styleOf(el)?.text("color")?.let { dev.glassworks.engine.vitro.theme.CssColors.parse(it) }

    /** Whether [eid] doesn't exist, as an element's `!stateObj` reads it: HA draws its hui-warning-element then. */
    private fun warnsMissing(eid: String, s: EntityState?): Boolean = s == null && ctx.store.isMissing(eid)

    /** Whether [el] is HA's hui-warning-element now: its entity doesn't exist, or a state label's `attribute`. An icon never is. */
    private fun warns(el: PictureElement): Boolean {
        val eid = el.entity?.takeIf { el.type != "icon" } ?: return false
        val s = ctx.store[eid] ?: return ctx.store.isMissing(eid)
        return el.type == "state-label" && StateLabelText.attributeMissing(el, s)
    }

    /** `hasAction` of any of the three: more-info unless configured, for a tap and a hold. */
    private fun hasAnyAction(el: PictureElement): Boolean {
        fun isNone(key: String) = el.raw.optJSONObject(key)?.opt("action") == "none" || (el.raw.has(key) && el.raw.isNull(key))
        return !isNone("tap_action") || !isNone("hold_action") || ActionConfig.doubleTap(el.raw) != null
    }

    private fun bindActions(
        view: View,
        el: PictureElement,
        defaultTap: String,
        warnWhenMissing: Boolean = true,
        passThroughWhenNone: Boolean = false,
    ) {
        val tap = if (el.raw.has("tap_action") && el.raw.isNull("tap_action")) {
            ActionConfig("none")
        } else {
            ActionConfig.parse(el.raw.actionOf("tap_action"), defaultTap)
        }
        val hold = if (el.raw.has("hold_action") && el.raw.isNull("hold_action")) {
            ActionConfig("none")
        } else {
            ActionConfig.parse(el.raw.actionOf("hold_action"), "more-info")
        }
        val dbl = ActionConfig.doubleTap(el.raw)
        // HA's handleAction uses camera_image / image_entity only for more-info; toggle reads `entity` alone.
        val moreInfoEntity = el.entity ?: el.raw.text("camera_image") ?: el.raw.text("image_entity")
        fun entityFor(action: ActionConfig?): String? = if (action?.action == "more-info") moreInfoEntity else el.entity
        // hui-warning-element, drawn while the entity doesn't exist, has no action handler: no tap, hold or double tap
        // acts then, and they act again once the entity is back. Image elements have no missing-entity warning.
        fun missing() = warnWhenMissing && warns(el)
        if (passThroughWhenNone && tap.action == "none" && dbl == null) {
            view.setOnClickListener(null)
            view.isClickable = false
        } else {
            view.isClickable = true
            view.setGuardedClickListener { if (!missing()) ctx.performAction(tap, entityFor(tap)) }
        }
        view.bindHoldAction(ctx, hold, entityFor(hold)) { !missing() }
        view.bindDoubleTapAction(ctx, dbl, entityFor(dbl)) { !missing() }
    }

    private fun tintFor(s: EntityState?): Int = s?.lightTintColor() ?: iconColorFor(ctx, s)

    private fun stateIcon(el: PictureElement, bindOwnActions: Boolean = true): View {
        val icon = MdiIconView(ctx.context)
        // hui-state-icon-element: a bare 40 px state-badge, its icon (24 px, or `--mdc-icon-size`) in the middle, nothing
        // behind it. A bigger icon reaches past the badge, centred on it.
        val side = iconPx(el, 24f)
        val halo = FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(icon, LayoutParams(side, side, Gravity.CENTER))
        }
        // `state_color: false`: state-badge's color is "none", so the icon keeps the badge's `--state-icon-color`. Either
        // way an unavailable one is `--state-unavailable-color`: state-badge stamps `data-state` on its icon, which
        // iconColorCSS colors whatever `state_color` says (state-badge.ts:96-106, 216-218).
        val stateColor = if (el.raw.opt("state_color") != false) RowStateColor.STATE else RowStateColor.NONE
        halo.layoutParams = LayoutParams(ctx.px(40f), ctx.px(40f))
        // hui-state-icon-element: more-info on a tap, whatever the domain (it never toggles by default).
        if (bindOwnActions) bindActions(halo, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s ->
                // hui-state-icon-element renders hui-warning-element while the entity doesn't exist: an
                // `mdi:alert-outline` (24 px, or the element's `--mdc-icon-size`) in `--warning-color`, where the state
                // badge was, with no action.
                val missing = warnsMissing(eid, s)
                val color = if (missing) haWarningColor(ctx) else HaStateColor.badge(ctx, s, stateColor) { tintFor(s) }
                icon.setIcon(if (missing) "mdi:alert-outline" else MdiIcons.resolveIconName(el.icon, s), color)
            }
        } else {
            icon.setIcon(el.icon ?: "mdi:home", ctx.theme.stateIconColor)
        }
        return halo
    }

    private fun stateLabel(el: PictureElement, bindOwnActions: Boolean = true): View {
        // hui-state-label-element, nothing behind its text but the element's own background. Its `style`'s text CSS is
        // the text's, as its div inherits it (#3335, #3993).
        val view = StateLabelView(ctx, ElementTextStyle(ctx, styleOf(el)), iconPx(el, 24f))
        if (bindOwnActions) bindActions(view, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s -> if (warns(el)) view.warn(haWarningColor(ctx), StateLabelText.warning(el, s)) else view.show(StateLabelText.of(el, s)) }
        } else {
            view.show(StateLabelText.of(el, null))
        }
        return view
    }

    private fun stateBadge(el: PictureElement, bindOwnActions: Boolean = true): View {
        // HA's label badge with its name under it ([PictureStateBadge], #3331). A tap on the label hanging under a
        // badge without a name misses it, as in HA: the element's box (its host's rect) doesn't reach the overflow.
        val badge = PictureStateBadge(ctx, el.raw)
        if (bindOwnActions) bindActions(badge, el, "more-info")
        val eid = el.entity ?: return badge
        observe(eid) { s -> badge.bind(s, warnsMissing(eid, s)) }
        return badge
    }

    private fun plainIcon(el: PictureElement, bindOwnActions: Boolean = true): View {
        val icon = MdiIconView(ctx.context)
        // `ha-icon`: `--mdc-icon-size` (24 px), in the element's `color` when it has one (#3335).
        val side = iconPx(el, 24f)
        val box = iconLine(icon, side)
        if (bindOwnActions) bindActions(box, el, "more-info")
        val color = styleColor(el)
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s -> icon.setIcon(MdiIcons.resolveIconName(el.icon, s), color ?: tintFor(s)) }
        } else {
            icon.setIcon(el.icon ?: "mdi:home", color ?: ctx.theme.primaryTextColor)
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

        /**
         * `"35%"` → `0.35`, and a percentage past the card (`-5%`, `150%`) as far past it, as HA places it; anything
         * that isn't a percentage → `0.5` (the center).
         */
        fun parsePercent(v: String?): Float {
            val t = v?.trim().orEmpty()
            if (!t.endsWith("%")) return 0.5f
            val n = t.dropLast(1).trim().toFloatOrNull()?.takeIf { it.isFinite() } ?: return 0.5f
            return n / 100f
        }

        /**
         * A length as admission's `cssPx` claims one (native-options.json): CSS whitespace, then digits and px. The space
         * is written `\u0020` on purpose: the i18n ratchet reads a string literal with a space in it as English copy.
         */
        private val CSS_PX = Regex("""^[\u0020\t\n\r\u000C]*(-?)([0-9]{1,6}(\.[0-9]+)?|\.[0-9]+)px[\u0020\t\n\r\u000C]*$""")

        /** `"120px"` → `120f` CSS px; anything admission doesn't claim (`1e2px`, `+24px`, `24 px`) → null (#3335). */
        fun cssPx(v: String?, signed: Boolean = false): Float? {
            val m = CSS_PX.matchEntire(v.orEmpty()) ?: return null
            // A size (`cssPx`) has no sign; a position (`elementPosition`'s px) may be negative.
            if (m.groupValues[1].isNotEmpty() && !signed) return null
            return (m.groupValues[1] + m.groupValues[2]).toFloatOrNull()?.takeIf { it.isFinite() }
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
                    xFrac = parsePercent(style?.text("left")),
                    yFrac = parsePercent(style?.text("top")),
                    raw = o,
                    xPx = cssPx(style?.text("left"), signed = true) ?: Float.NaN,
                    yPx = cssPx(style?.text("top"), signed = true) ?: Float.NaN,
                )
            }
            return out
        }

        /** `NEAREST_ROUTED_TYPES`: the elements whose taps the card gives to the nearest ([PictureElementsTouch]). */
        private val ROUTED_TYPES = setOf("state-icon", "state-badge", "icon", "state-label")

    }
}

/**
 * The floorplan box: as tall as [ratio] × its width, the image filling it, and every other child centered on its
 * fractional `(x, y)` point.
 */
internal class FloorplanLayout(context: Context) : FrameLayout(context) {
    var ratio: Float = 9f / 16f

    init {
        // HA's elements are `overflow: visible`: what an element draws past its own box (a state badge's label hanging
        // under its badge, an oversized state icon, or a service button's wrapped lines past its 40 px pill) shows,
        // and only the card's edge cuts it. Android clips each child to its own bounds when its parent clips children,
        // so this box doesn't; the card around it clips at this box's edge, the card's.
        clipChildren = false
        clipToPadding = false
    }

    /**
     * Placed at [xFrac] / [yFrac] of the box, or [xPx] / [yPx] device px from its left and top when set, sized by
     * optional [widthSize] / [heightSize] and transformed by [transform] (null = HA's default `translate(-50%, -50%)`).
     */
    class Params(
        val xFrac: Float = 0.5f,
        val yFrac: Float = 0.5f,
        val fill: Boolean = false,
        val xPx: Float = Float.NaN,
        val yPx: Float = Float.NaN,
        val widthSize: ElementSize? = null,
        val heightSize: ElementSize? = null,
        val transform: ElementTransform? = null,
        /** Its `z-index`: over the elements of a lower one, and over the ones before it of the same. */
        val layer: Int = 0,
        /** False with `pointer-events: none`: a touch goes to what's under it, though a routed label still gets its share. */
        val takesTouch: Boolean = true,
    ) : FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    override fun addView(child: View, params: android.view.ViewGroup.LayoutParams) {
        // Keep an element's own size (set when it was built) and add its position.
        val own = child.layoutParams
        val p = params as? Params ?: Params()
        if (own != null && !p.fill) {
            p.width = own.width
            p.height = own.height
        }
        // The picture is the first child, under them all.
        var at = childCount
        while (at > 1 && ((getChildAt(at - 1).layoutParams as? Params)?.layer ?: 0) > p.layer) at--
        super.addView(child, at, p)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else {
            (w * ratio).roundToInt()
        }
        val dp = context.resources.displayMetrics.density
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params
            if (p?.fill == true) {
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                continue
            }
            val ew = p?.widthSize?.resolvePx(w, dp)
            val eh = p?.heightSize?.resolvePx(h, dp)
            val hs = eh?.let { MeasureSpec.makeMeasureSpec(it, MeasureSpec.EXACTLY) } ?: free
            when {
                ew != null -> c.measure(MeasureSpec.makeMeasureSpec(ew, MeasureSpec.EXACTLY), hs)
                c is PictureImageElement -> {
                    val left = if (p == null) 0.5f * w else if (p.xPx.isNaN()) p.xFrac * w else p.xPx
                    val avail = maxOf(0, (w - left).roundToInt())
                    c.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), hs)
                }
                c is dev.glassworks.engine.vitro.ui.FlexMinWidth -> {
                    // An element is absolutely placed, so its used width is CSS's fit-content (CSS 2.1 §10.3.7): its
                    // max-content, unless that's more than the room right of its `left`, then that room, but never under its
                    // widest word. The room keeps its fraction, as CSS's does (95 % of 150 px leaves 7.5). A service button's
                    // title wraps in it (#3404 device run, w150), its pill that wide (`ha-button { width: 100% }`).
                    c.measure(free, hs)
                    val left = if (p == null) 0.5f * w else if (p.xPx.isNaN()) p.xFrac * w else p.xPx
                    val room = w - left
                    if (c.measuredWidth > room) {
                        val used = maxOf(room, c.minContentWidth().toFloat()).roundToInt()
                        c.measure(MeasureSpec.makeMeasureSpec(used, MeasureSpec.EXACTLY), hs)
                    }
                }
                eh != null -> c.measure(free, hs)
                else -> {
                    // An element is as big as its own content, past the card's edges if it must be: HA's are absolutely
                    // placed, so a `white-space: nowrap` state label keeps its whole line and is centred on its position.
                    measureChild(c, free, free)
                }
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val dp = context.resources.displayMetrics.density
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val p = c.layoutParams as? Params ?: Params()
            if (p.fill) {
                c.layout(0, 0, w, h)
                continue
            }
            val cx = if (p.xPx.isNaN()) percentOf(w, p.xFrac, dp) else p.xPx
            val cy = if (p.yPx.isNaN()) percentOf(h, p.yFrac, dp) else p.yPx
            val tr = p.transform
            if (tr == null) {
                val l = (cx - c.measuredWidth / 2f).roundToInt()
                val t = (cy - c.measuredHeight / 2f).roundToInt()
                c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight)
            } else {
                val r = tr.resolve(c.measuredWidth, c.measuredHeight, dp)
                val l = (cx + r.dx).roundToInt()
                val t = (cy + r.dy).roundToInt()
                c.layout(l, t, l + c.measuredWidth, t + c.measuredHeight)
                c.pivotX = c.measuredWidth / 2f
                c.pivotY = c.measuredHeight / 2f
                c.rotation = r.rotationDeg
                c.scaleX = r.scaleX
                c.scaleY = r.scaleY
            }
        }
    }

    /**
     * `left: 70%` of [px], cut down to an app unit as Gecko cuts it: 70% of 745 px is a hair under 521.5 (0.7 has no exact
     * float), so a 36 px icon there starts at 503, not 504.
     */
    private fun percentOf(px: Int, fraction: Float, dp: Float): Float {
        val per = GeckoTextCut.appUnitsPerDevPx(dp)
        return (kotlin.math.floor(px.toDouble() * per * fraction) / per).toFloat()
    }

    /** Whose touch it is, for the elements HA routes ([PictureElementsTouch]). */
    internal val touch = PictureElementsTouch(this, context.resources.displayMetrics.density)

    private var spillBox: ElementBox? = null
    private val touchInv = Matrix()
    private val touchPt = FloatArray(2)
    private val layerRect = RectF()

    private fun takesTouches(v: View): Boolean =
        v.isClickable || v.isLongClickable || (v is ViewGroup && (0 until v.childCount).any { takesTouches(v.getChildAt(it)) })

    /** Whether [touchPt] ([toLocal]) is inside [c]'s box. */
    private fun insideBox(c: View): Boolean = touchPt[0] >= 0f && touchPt[0] < c.width && touchPt[1] >= 0f && touchPt[1] < c.height

    /** Whether [touchPt] is on what a sized label draws past its box, which a press hits as well. */
    private fun insideContent(c: View): Boolean {
        val inner = (c as? ElementBox)?.takeIf { it.spillTouch }?.content ?: return false
        return touchPt[0] >= inner.left && touchPt[0] < inner.right && touchPt[1] >= inner.top && touchPt[1] < inner.bottom
    }

    private fun toLocal(child: View, x: Float, y: Float): Boolean {
        touchPt[0] = x - child.left
        touchPt[1] = y - child.top
        if (!child.matrix.isIdentity) {
            if (!child.matrix.invert(touchInv)) return false
            touchInv.mapPoints(touchPt)
        }
        return true
    }

    private fun sendToSpill(box: ElementBox, ev: MotionEvent): Boolean = sendTo(box, ev, box.content)

    /** [ev] for [inner], in the element [child] or that element itself, whatever lies over it. */
    private fun sendTo(child: View, ev: MotionEvent, inner: View? = null): Boolean {
        if (!toLocal(child, ev.x, ev.y)) return false
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(touchPt[0] - (inner?.left ?: 0), touchPt[1] - (inner?.top ?: 0))
        return try { (inner ?: child).dispatchTouchEvent(copy) } finally { copy.recycle() }
    }

    /** The element a press went to under one with `pointer-events: none`: Android would give it to the one on top. */
    private var under: View? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            spillBox = null
            under = null
            var through = false
            fun own(c: View) = if (through) sendTo(c, ev).also { if (it) under = c } else super.dispatchTouchEvent(ev)
            for (i in childCount - 1 downTo 1) {
                val c = getChildAt(i)
                if ((c.layoutParams as? Params)?.takesTouch == false) {
                    through = true
                    continue
                }
                // A routed element's box doesn't take the press: the nearest one's does, once none on top of it has.
                if (touch.isRouted(c)) {
                    if (c.visibility == VISIBLE && toLocal(c, ev.x, ev.y) && (insideBox(c) || insideContent(c))) return touch.press(ev)
                    continue
                }
                if (c.visibility != VISIBLE || !toLocal(c, ev.x, ev.y)) continue
                val inBox = insideBox(c)
                if (c is ElementBox && c.spillTouch) {
                    val inner = c.content
                    val inContent = touchPt[0] >= inner.left && touchPt[0] < inner.right &&
                        touchPt[1] >= inner.top && touchPt[1] < inner.bottom
                    if (!inBox && inContent) {
                        if (sendToSpill(c, ev)) {
                            spillBox = c
                            return true
                        }
                    } else if (inBox) {
                        // Beside its pill, a sized button's box holds the press and does nothing with it.
                        return inContent && own(c)
                    }
                } else if (inBox) {
                    // `_resolveGesture`: a press on an element that isn't routed is that element's, one with no action (an
                    // overlay picture) included: never the icon's under it or beside it.
                    return takesTouches(c) && own(c)
                }
            }
            return touch.press(ev)
        }
        if (touch.follow(ev)) return true
        under?.let { return sendTo(it, ev) }
        val active = spillBox ?: return super.dispatchTouchEvent(ev)
        val handled = sendToSpill(active, ev)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) spillBox = null
        return handled
    }

    private fun collectOverflow(v: View, ox: Float, oy: Float, out: RectF) {
        out.union(ox, oy, ox + v.width, oy + v.height)
        if (v is PictureStateBadge) out.union(ox, oy, ox + v.width, oy + v.visualBottomPx)
        (v as? ShadowedText)?.shadow?.let { s -> RectF(ox, oy, ox + v.width, oy + v.height).also { s.grow(it, resources.displayMetrics.density) }.let(out::union) }
        if (v is ViewGroup && !v.clipChildren) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c.visibility != GONE) collectOverflow(c, ox + c.left, oy + c.top, out)
            }
        }
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        // Android's View.draw(canvas, parent, t) creates a saveLayerAlpha clipped to child's own bounds when alpha < 1.
        // Only when an unclipped element actually overflows (oversized state-icon, nameless state-badge pill, wrapped
        // button, narrow label, non-clickable image) draw it in a tight layer covering the element plus its overflow.
        val a = child.alpha
        if (a >= 1f || (child is ViewGroup && child.clipChildren)) return super.drawChild(canvas, child, drawingTime)
        if (a <= 0f || child.visibility != VISIBLE) return false
        layerRect.set(0f, 0f, child.width.toFloat(), child.height.toFloat())
        collectOverflow(child, 0f, 0f, layerRect)
        val overflows = layerRect.left < 0f || layerRect.top < 0f || layerRect.right > child.width || layerRect.bottom > child.height
        if (!overflows) return super.drawChild(canvas, child, drawingTime)
        if (!child.matrix.isIdentity) child.matrix.mapRect(layerRect)
        layerRect.offset(child.left.toFloat(), child.top.toFloat())
        if (!layerRect.intersect(0f, 0f, width.toFloat(), height.toFloat())) return false
        val layer = canvas.saveLayerAlpha(layerRect, (a * 255f).roundToInt().coerceIn(0, 255))
        canvas.translate(child.left.toFloat(), child.top.toFloat())
        if (!child.matrix.isIdentity) canvas.concat(child.matrix)
        child.draw(canvas)
        canvas.restoreToCount(layer)
        return false
    }
}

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
