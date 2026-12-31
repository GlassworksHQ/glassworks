/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.ConditionsError
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PhotoView
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaCardDrawable
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.MediaSourceResolver
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroImageCache
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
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
    private val floorplan = FloorplanLayout(ctx.context) { ExactOrigin.exactWidthOf(this)?.let { it - paddingLeft - paddingRight } }
    private val headerView: View? = config.title?.takeIf { it.isNotEmpty() }?.let { haCardHeader(ctx, it) }
    private val headerColumn: ExactStackColumn? = if (headerView != null) object : ExactStackColumn(ctx.context) {
        private var toFloorplan = false

        private fun forwardToFloorplan(ev: MotionEvent): Boolean {
            val copy = MotionEvent.obtain(ev)
            copy.offsetLocation(-floorplan.left.toFloat(), -floorplan.top.toFloat())
            return try { floorplan.dispatchTouchEvent(copy) } finally { copy.recycle() }
        }

        // An element at `top: 0%` (shifted up by `translate(-50%, -50%)`) hangs over the card's title. In HA it paints
        // above `h1.card-header` and receives clicks there; forward presses over the header to [floorplan], which only
        // accepts them when they land directly on a hanging element (leaving the rest of the header untouched).
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val action = ev.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                toFloorplan = false
                if (ev.y < floorplan.top && forwardToFloorplan(ev)) {
                    toFloorplan = true
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
            if (toFloorplan) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) toFloorplan = false
                return forwardToFloorplan(ev)
            }
            return super.dispatchTouchEvent(ev)
        }
    } else null

    /**
     * Clips the card's content to the *inner* edge of `ha-card`'s border (`R - border`, corners included, #4570).
     * Sized to the card's own padding box (`MATCH_PARENT` × `MATCH_PARENT`), so both short fixed-row cards (where
     * [floorplan] overflows vertically) and tall cards (where [floorplan] ends above the bottom edge) clip at the
     * card's real inner corners.
     */
    private val innerClipFrame: FrameLayout = object : FrameLayout(ctx.context) {
        private val roundClip = RoundClip(this)

        override fun dispatchDraw(canvas: Canvas) {
            val card = this@PictureElementsCardView
            val surface = card.background as? HaCardDrawable
            val sides = drawnBorderSides
            val radius = surface?.evenRadius
            if (surface == null || sides.none { it > 0 } || radius == 0f) {
                roundClip.off()
                return super.dispatchDraw(canvas)
            }
            val b = drawnBorderPx
            val saved = canvas.save()
            val flush = left == b && top == b && card.width - right == b && card.height - bottom == b
            if (radius != null && flush && sides.all { it == b }) {
                roundClip.clip(canvas, (radius - b).coerceAtLeast(0f))
            } else {
                roundClip.clipInside(canvas, surface)
            }
            try { super.dispatchDraw(canvas) } finally { canvas.restoreToCount(saved) }
        }
    }

    private val imageView: ImageView = PhotoView(ctx.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        // FloorplanLayout and ExactStackColumn set clipChildren=false so elements can spill past their boxes;
        // cropToPadding clips a CENTER_CROP floorplan image to its own bounds so it never paints over the card title.
        cropToPadding = true
    }
    private val sized = SizedPicture(ctx, imageView) {
        val across = ExactOrigin.exactWidthOf(imageView, imageView.width) ?: imageView.width.toFloat()
        PictureBox(imageView.width, if (fixedRatio == null) 0 else imageView.height, fills = true, most = resources.displayLongerPx, across = across, filterPng = true,
            jpegHeight = imageView.height.takeIf { fixedRatio == null })
    }

    /** The picture's shape in the cell's exact width, plus ha-card's header exact height when `title` is set (#3469, #3994). */
    override val exactHeightPx: Float
        get() {
            val hdr = headerView
            if (hdr != null) {
                val hdrExact = ExactHeight.of(hdr, hdr.measuredHeight)
                val flExact = ExactHeight.of(floorplan, floorplan.measuredHeight)
                return if (hdrExact.isNaN() || flExact.isNaN()) Float.NaN else (hdrExact + flExact + paddingTop + paddingBottom).toFloat()
            }
            return ExactOrigin.exactWidthOf(this)?.let { (it - paddingLeft - paddingRight) * floorplan.ratio + paddingTop + paddingBottom } ?: Float.NaN
        }

    override val mainHeightPx: Int
        get() {
            val col = headerColumn ?: return -1
            return ExactHeight.mainOf(col, col.measuredHeight).let { if (it == col.measuredHeight) -1 else it + measuredHeight - col.measuredHeight }
        }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        val extra = bottom - top - measuredHeight
        innerClipFrame.reachDown(extra)
        headerColumn?.reachDown(extra)
        floorplan.reachDown(extra)
    }

    private val fixedRatio: Float? = parseAspectRatio(config.raw.opt("aspect_ratio") as? String)
    /** The picture on screen, and the one being loaded (cleared when that load fails, so a later update retries it). */
    private var shownUrl: String? = null
    private var loadingUrl: String? = null
    private var imageRequest = 0
    private val broken = BrokenPicture(ctx, floorplan, { FloorplanLayout.Params(fill = true, takesTouch = false) }) { imageView }

    /** Conditional elements' children whose conditions read the clock or the user: checked each second, and as the card resumes. */
    private val timedChecks = ArrayList<() -> Unit>()
    private val stateBadges = ArrayList<PictureStateBadge>()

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
        for (badge in stateBadges) badge.waits = paused
        for (i in 0 until floorplan.childCount) (floorplan.getChildAt(i) as? PictureImageElement)?.pausePlayback(paused)
        if (timedChecks.isEmpty()) return
        ctx.main.removeCallbacks(timedTick)
        if (!paused && isAttachedToWindow) {
            timedChecks.forEach { it() }
            ctx.main.postDelayed(timedTick, 1_000L)
        }
    }

    override fun onCardFailed() {
        for (i in 0 until floorplan.childCount) (floorplan.getChildAt(i) as? PictureImageElement)?.stopMedia()
    }

    init {
        floorplan.ratio = fixedRatio ?: DEFAULT_RATIO
        floorplan.addView(imageView, FloorplanLayout.Params(fill = true))
        val col = headerColumn
        val hdr = headerView
        if (col != null && hdr != null) {
            col.addView(hdr, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            col.addView(floorplan, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            innerClipFrame.addView(col, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        } else {
            innerClipFrame.addView(floorplan, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        addView(innerClipFrame, LayoutParams(MATCH_PARENT, MATCH_PARENT))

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
        broken.asked(null)
        imageView.setImageDrawable(null)
    }

    private fun load(url: String) {
        if (url == loadingUrl) return
        // Every request after this one (or a return to the picture on screen) takes ownership from it: only the newest
        // call may clear [loadingUrl] or show its picture.
        val request = ++imageRequest
        broken.asked(url)
        if (url == shownUrl) {
            loadingUrl = null
            return
        }
        loadingUrl = url
        sized.load(url, refused = { if (request == imageRequest) { clearImage(); broken.show(url) } }) { bmp ->
            // Again, sharper, for the same request ([SizedPicture]).
            if (request != imageRequest) return@load
            loadingUrl = null
            if (bmp == null) return@load
            broken.hide()
            shownUrl = url
            imageView.setImageBitmap(bmp)
            if (fixedRatio == null && bmp.width > 0) {
                // No aspect_ratio: follow the picture's own shape, so FIT_XY is exact and nothing is cropped.
                imageView.scaleType = ImageView.ScaleType.FIT_XY
                // The SVG was drawn at whole pixels. Its own shape still sets the height at a fractional column width.
                floorplan.ratio = 1f / VitroImageCache.ratioOf(bmp)
                floorplan.requestLayout()
            }
        }
    }

    /** Adds [el], shown only while [conditions] (those of every `conditional` element around it) all pass. */
    private fun addElement(el: PictureElement, conditions: List<VisibilityCondition> = emptyList()) {
        if (el.type == "conditional") {
            val err = ConditionsError.of(el.raw)
            if (err != null) {
                // hui-conditional-element throws "Invalid configuration" -> createHuiElement returns hui-error-card,
                // which createStyledHuiElement gives `.element` (position: absolute; translate(-50%, -50%)).
                val errorView = HaErrorCardView(ctx, err)
                floorplan.addView(errorView, FloorplanLayout.Params(errorCard = true))
                if (conditions.isNotEmpty()) showWhile(errorView, conditions)
                return
            }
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
        val stretched = (el.offsets.left != null && el.offsets.right != null && widthSize == null) ||
            (el.offsets.top != null && el.offsets.bottom != null && heightSize == null)
        val explicitSize = widthSize != null || heightSize != null || stretched
        val labelText = if (el.type == "state-label") ElementTextStyle(elementCtx(el), style) else null
        val boxStyle = labelText?.let { ElementBoxStyle.parse(style, it.color, it.size, ctx.dp) }
        val ownCard = el.type == ButtonCardTemplates.TYPE
        val built: View = when (el.type) {
            "state-icon" -> stateIcon(el, bindOwnActions = !explicitSize)
            "state-label" -> stateLabel(el, labelText!!, bindOwnActions = true)
            "state-badge" -> stateBadge(el, bindOwnActions = !explicitSize)
            "icon" -> plainIcon(el, bindOwnActions = !explicitSize)
            // createHuiElement turns `action-button` into `service-button`.
            "service-button", "action-button" -> serviceButton(el)
            ButtonCardTemplates.TYPE -> buttonCard(el)
            "image" -> PictureImageElement(ctx, el.raw, ::observe) { v ->
                bindActions(v, el, "more-info", warnWhenMissing = false, passThroughWhenNone = true)
            }
            else -> return
        }
        val ownActions = el.type == "service-button" || el.type == "action-button" || el.type == "state-label"
        val view: View = if ((explicitSize || boxStyle?.needsBox == true) && el.type != "image" && !ownCard) {
            ElementBox(
                ctx.context, built,
                spillTouch = ownActions && boxStyle?.clipsOverflow != true,
                rtl = (labelText ?: ElementTextStyle(ctx, style)).rtl,
                boxStyle = boxStyle,
            ).also { box ->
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
        if (!ownCard) el.title?.let(::setDescription)
        // HA's tooltip (computeTooltip) when the element has no title: "Window light: Off", what TalkBack reads.
        val eid = el.entity ?: el.raw.text("camera_image") ?: el.raw.text("image_entity")
        // An `icon`'s is read as Home Assistant has it, with the entity's name: its state shows nowhere there.
        fun tooltip(name: String = "") = if (el.raw.has("title") && el.raw.isNull("title")) "" else PictureTooltip.of(el.raw, name)
        if (ownCard) {
            // The card says what it is by itself.
        } else if (el.title == null && eid != null && el.type == "icon") {
            observe(eid) { s -> setDescription(tooltip(s?.displayName ?: eid)) }
        } else if (el.title == null && eid != null && el.type != "state-label") {
            observe(eid) { s -> setDescription(s?.let { "${it.displayName}: ${it.formattedState()}" } ?: eid) }
        }
        if (boxStyle?.needsSurface != true) {
            ElementBoxStyle.resolveBackgroundColor(style, labelText?.color ?: styleColor(el) ?: ctx.cardInk)?.let(view::setBackgroundColor)
        }
        // No title and no entity (an `icon` or static `image` element): HA's computeTooltip from its tap and hold actions.
        if (!ownCard && el.title == null && eid == null && el.type != "state-label") setDescription(tooltip())
        floorplan.addView(
            view,
            FloorplanLayout.Params(
                offsets = el.offsets, opacity = elementAlpha(style),
                widthSize = widthSize, heightSize = heightSize, transform = transform,
                layer = elementLayer(style), takesTouch = style?.text("pointer-events")?.trim() != "none",
            ),
        )
        if (el.type in ROUTED_TYPES) {
            val target = if (ownActions) built else view
            floorplan.touch.route(view, RoutedElement(target, (built as? StateLabelView)?.label) { !warns(el) && hasAnyAction(el) })
        }
        if (boxStyle?.displayNone == true) {
            view.visibility = GONE
        } else if (conditions.isNotEmpty()) {
            showWhile(view, conditions)
        }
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
        if (el.type == "state-icon" && el.entity != null && (tap.action != "none" || hold.action != "none")) {
            VitroAccess.role(view, A11yRole.BUTTON, actionLabel = { longClick ->
                ctx.store[el.entity]?.let { PictureTooltip.actionLabel(el.raw, it.displayName, longClick) }
            })
        }
    }

    private fun stateIcon(el: PictureElement, bindOwnActions: Boolean = true): View {
        val ink = elementCtx(el)
        val icon = MdiIconView(ctx.context)
        // hui-state-icon-element: a bare 40 px state-badge, its icon (24 px, or `--mdc-icon-size`) in the middle, nothing
        // behind it — or the entity's picture covering the 40 px box when no `icon` override is set (state-badge.ts, #4517).
        val side = iconPx(el, 24f)
        var picture: RowBadgePicture? = null
        val badgePx = ctx.px(40f)
        val halo = object : FrameLayout(ctx.context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                picture?.draw(canvas, 0, 0, badgePx)
            }
        }.apply {
            clipChildren = false
            addView(icon, LayoutParams(side, side, Gravity.CENTER))
        }
        // `state_color: false`: state-badge's color is "none", so the icon keeps the badge's `--state-icon-color`. Either
        // way an unavailable one is `--state-unavailable-color`: state-badge stamps `data-state` on its icon, which
        // iconColorCSS colors whatever `state_color` says (state-badge.ts:96-106, 216-218).
        val stateColor = if (el.raw.opt("state_color") != false) RowStateColor.STATE else RowStateColor.NONE
        halo.layoutParams = LayoutParams(badgePx, badgePx)
        // hui-state-icon-element: more-info on a tap, whatever the domain (it never toggles by default).
        if (bindOwnActions) bindActions(halo, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            fun tint(s: EntityState?) = if (warnsMissing(eid, s)) haWarningColor(ctx)
                else HaStateColor.badge(ink, s, stateColor) { rowBadgeTint(ink, s) }
            ink.onColors(icon) { icon.tintColor = tint(ctx.store[eid]) }
            val picCfg = EntityRowConfig(entity = eid, icon = el.icon)
            val corners = StateBadgeImage.badgeCorners(ctx, eid)
            observe(eid) { s ->
                // hui-state-icon-element renders hui-warning-element while the entity doesn't exist: an
                // `mdi:alert-outline` (24 px, or the element's `--mdc-icon-size`) in `--warning-color`, where the state
                // badge was, with no action.
                val missing = warnsMissing(eid, s)
                val color = tint(s)
                icon.setIcon(if (missing) "mdi:alert-outline" else MdiIcons.resolveIconName(el.icon, s), color)
                val picUrl = if (missing) null else EntityRowSupport.rowPictureUrl(picCfg, s)
                if (picUrl != null || picture != null) {
                    halo.setWillNotDraw(false)
                    (picture ?: RowBadgePicture(halo) {
                        val hides = picture?.hidesIcon == true
                        icon.visibility = if (hides) INVISIBLE else VISIBLE
                        // When state-badge hides its icon (`icon = false`), it is an empty `inline-flex` box whose
                        // baseline is its bottom edge, so hui-state-icon-element's 14 px / 1.6 strut adds ~6.7 CSS px
                        // under the 40 px picture and `translate(-50%, -50%)` shifts the picture up by ~3.3 CSS px.
                        val targetH = if (hides) iconLineHeightPx(badgePx) else badgePx
                        val lp = halo.layoutParams
                        if (lp != null && lp.height != targetH) {
                            lp.height = targetH
                            halo.requestLayout()
                        }
                    }.also { picture = it }).bind(ctx, picUrl, corners)
                }
            }
        } else {
            icon.setIcon(el.icon ?: "mdi:home", ink.iconInk)
            ink.onColors(icon) { icon.tintColor = ink.iconInk }
        }
        return halo
    }

    private fun stateLabel(el: PictureElement, textStyle: ElementTextStyle, bindOwnActions: Boolean = true): View {
        // hui-state-label-element, nothing behind its text but the element's own background. Its `style`'s text CSS is
        // the text's, as its div inherits it (#3335, #3993).
        val view = StateLabelView(ctx, textStyle, iconPx(el, 24f))
        val ink = elementCtx(el)
        ink.onColors(view) { view.label.setTextColor(HaStateColor.rawCssColor(ink, styleOf(el)?.text("color")) ?: ink.cardInk) }
        if (bindOwnActions) bindActions(view, el, "more-info")
        val eid = el.entity
        if (eid != null) {
            observe(eid) { s -> if (warns(el)) view.warn(haWarningColor(ctx), StateLabelText.warning(el, s)) else view.show(StateLabelText.of(el, s)) }
        } else {
            view.show(StateLabelText.of(el, null))
        }
        return view
    }

    private fun elementCtx(el: PictureElement): VitroCardContext {
        val style = styleOf(el) ?: return ctx
        val font = ElementTextStyle.resolveFamily(style.text("font-family"))?.let(ctx::withFontFamily) ?: ctx
        val names = style.keys()
        var vars: MutableMap<String, String>? = null
        for (key in names) if (key.startsWith("--")) {
            val value = style.text(key) ?: continue
            if (value.equals("inherit", true) || value.equals("unset", true)) continue
            if (vars == null) vars = mutableMapOf()
            vars[key.drop(2)] = value
        }
        val local = vars ?: return font
        val scope = font.scope.withLocalVars(local)
        font.scope.colors?.let { scope.colors = LiveColors(it, local, font.theme) }
        return VitroCardContext(font.session, scope)
    }

    private fun stateBadge(el: PictureElement, bindOwnActions: Boolean = true): View {
        // HA's label badge with its name under it ([PictureStateBadge], #3331). A tap on the label hanging under a
        // badge without a name misses it, as in HA: the element's box (its host's rect) doesn't reach the overflow.
        val badge = PictureStateBadge(elementCtx(el), el.raw).also { it.waits = paused }
        stateBadges += badge
        if (bindOwnActions) bindActions(badge, el, "more-info")
        val eid = el.entity ?: return badge
        observe(eid) { s -> badge.bind(s, warnsMissing(eid, s)) }
        return badge
    }

    private fun plainIcon(el: PictureElement, bindOwnActions: Boolean = true): View {
        val icon = MdiIconView(ctx.context)
        // `ha-icon`: `--mdc-icon-size` (24 px), in the element's `color` when it has one (#3335), else the text's: hui-icon-element
        // reads its `entity` only for actions and the tooltip, never for a color (#4515) or the icon.
        val side = iconPx(el, 24f)
        val box = iconLine(icon, side)
        if (bindOwnActions) bindActions(box, el, "more-info")
        val ink = elementCtx(el)
        fun color() = HaStateColor.rawCssColor(ink, styleOf(el)?.text("color")) ?: ink.cardInk
        ink.onColors(icon) { icon.tintColor = color() }
        icon.setIcon(el.icon.orEmpty(), color())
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
    private fun iconLineMetrics(side: Int): Pair<Float, Int> {
        val probe = extLabel(ctx, ctx.pageCssPx(PageSize.M), 0)
        val fm = probe.paint.fontMetrics
        val size = probe.textSize
        val line = size * 1.6f
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, size, line, probe.typeface)
        val top = maxOf(side.toFloat(), above)
        return top to (top + line - above).roundToInt()
    }

    private fun iconLineHeightPx(side: Int): Int = iconLineMetrics(side).second

    private fun iconLine(icon: View, side: Int): View {
        val (top, totalH) = iconLineMetrics(side)
        return FrameLayout(ctx.context).apply {
            clipChildren = false
            addView(icon, LayoutParams(side, side).apply { topMargin = (top - side).roundToInt() })
            layoutParams = LayoutParams(side, totalH)
        }
    }

    /**
     * A custom element is its card itself (`_customCreate`), here a button-card as wide as its `style` says, in a box of its own: the
     * conditions round the element hide the box, the card's `hidden` the card.
     */
    private fun buttonCard(el: PictureElement): View = FrameLayout(ctx.context).apply {
        clipChildren = false
        clipToPadding = false
        addView(CustomButtonCardView(ctx, LovelaceParser.parseCard(el.raw)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun serviceButton(el: PictureElement): View = PictureServiceButton(elementCtx(el), el.raw)

    companion object {
        /** HA's 16:9 until the image tells us its own shape. */
        private const val DEFAULT_RATIO = 9f / 16f

        fun parsePercent(v: String?): Float = PictureElementParse.parsePercent(v)

        fun cssPx(v: String?, signed: Boolean = false): Float? = PictureElementParse.cssPx(v, signed)

        fun parseAspectRatio(v: String?): Float? = PictureAspect.heightOverWidth(v)

        fun parseElements(arr: JSONArray?): List<PictureElement> = PictureElementParse.parseElements(arr)

        /** `NEAREST_ROUTED_TYPES`: the elements whose taps the card gives to the nearest ([PictureElementsTouch]). */
        private val ROUTED_TYPES = setOf("state-icon", "state-badge", "icon", "state-label")

    }
}
