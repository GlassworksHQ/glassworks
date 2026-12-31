/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.BubblePopUp
import dev.glassworks.engine.vitro.model.BubbleSubButtons
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.sizedFor
import kotlin.math.roundToInt

/**
 * An open Bubble Card pop-up (3.4.3's default mode, cards/pop-up): a sheet docked to the bottom over a scrim, with its
 * header button ([BubbleCardView], the pop-up's own config), a close button, and [content] in a scroller
 * ([BubblePopUpShape] places them all). Built when it opens and let go when it closes, as Bubble does since 3.2.0.
 *
 * [onClose] asks the host to close it (the close button, a tap outside, a swipe down): closing is a change of address, so
 * the host answers with [dismiss], which slides it away and then calls [onClosed].
 */
@SuppressLint("ViewConstructor")
internal class BubblePopUpSheet(
    private val ctx: VitroCardContext, private val popUp: BubblePopUp, content: View,
    private val onClose: () -> Unit, private val onClosed: () -> Unit,
    /** What a sidebar beside it takes of the window, px. */
    private val aside: () -> Int = { 0 },
    private val look: BubbleLook = BubbleLook.of(ctx, popUp.card),
    /** True when the pop-up's config can produce a camera surface or web card while sliding. */
    private val canHostCameraOrWeb: Boolean = false,
    /** Active view's layer budget; the slide layer is only enabled when it fits inside this budget. */
    private val slideLayerBudget: LayerPool.CardLayerBudget? = null,
    /** User touched or pressed a key inside the sheet (`resetCloseTimeout`, `cards/pop-up/helpers.js:1364`). */
    private val onInteraction: () -> Unit = {},
    /** Sheet reattached to the window (e.g. panel wake): resume timers without re-running `open_action`. */
    private val onAttached: () -> Unit = {},
    /** Sheet left the window: cancel timers so nothing keeps the view alive. */
    private val onDetached: () -> Unit = {},
) : MoreInfoGuardFrame(ctx.context) {
    private val raw = popUp.card.raw
    private val scriptColors = BubblePopUpColors(ctx.bubblePageTheme, raw)
    private val cardVars = if (ctx.cardVars.isEmpty()) ctx.theme.vars else CssVariables(ctx.theme.vars, ctx.cardVars)
    private val vars = if (look.vars.isEmpty()) cardVars else CssVariables(cardVars, look.vars)
    private val bgVars = if (look.popUpBgVars.isEmpty()) vars else CssVariables(cardVars, look.popUpBgVars)
    private val backdropVars = if (look.backdropVars.isEmpty()) cardVars else CssVariables(cardVars, look.backdropVars)
    private fun dpx(v: Float): Int = (v * ctx.dp).roundToInt()

    internal val header: BubbleCardView? = if (hasHeader()) BubbleCardView(ctx.sizedFor(popUp.card.type), popUp.card, look) else null
    internal val closeIcon = MdiIconView(ctx.context).apply {
        setIcon("mdi:close", look.paint(BubbleStyles.CLOSE_ICON, "color", unset = ctx.theme.primaryTextColor) ?: ctx.theme.primaryTextColor)
        alpha = look.number(BubbleStyles.CLOSE_ICON, "opacity") ?: 1f
    }
    internal val closeButton = closeButton()
    internal val scroller: ScrollView = FadingScroller(ctx.context).apply {
        look.background(BubbleStyles.POP_UP_CONTAINER)?.let { containerBackground = it }
        look.number(BubbleStyles.POP_UP_CONTAINER, "opacity")?.let { alpha = it }
        addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    private val fadingScroller get() = scroller as FadingScroller
    internal val containerBackgroundColor: Int? get() = fadingScroller.containerBackground

    /** The bar Bubble draws at the top of a pop-up without a header (`.no-header > .bubble-header-container::before`). */
    internal val handle: View? = if (raw.optBoolean("show_header", true)) null else View(ctx.context).apply {
        background = GradientDrawable().apply { cornerRadius = 2f * ctx.dp; setColor(ctx.theme.dividerColor) }
        VitroAccess.notAControl(this)
    }

    private val shellBg = look.background(BubbleStyles.POP_UP)
    private val shellBorder = look.border(BubbleStyles.POP_UP, null)
    private val shellBorderPx = shellBorder?.widthPx(ctx.dp) ?: 0
    private val shellOwnRadius = look.number(BubbleStyles.POP_UP, "border-radius")?.times(ctx.dp)
    private val bgOwnRadius = look.number(BubbleStyles.POP_UP_BACKGROUND, "border-radius")?.times(ctx.dp)
    private val bgOpacity = look.number(BubbleStyles.POP_UP_BACKGROUND, "opacity") ?: 1f
    private val separateBackground = shellBg != null || shellBorder != null || bgOwnRadius != null || look.hasBackgroundRadius || bgOpacity != 1f
    private val popUpBgColor = popUpBackgroundColor()
    private val popUpBorder = look.border(BubbleStyles.POP_UP_BACKGROUND, BubbleFrame.of(ctx, "pop-up").border)
    private val popUpRadius = (px(bgVars, "bubble-pop-up-border-radius") ?: px(bgVars, "bubble-border-radius") ?: 42f) * ctx.dp
    private val opaqueScrollerFade = if (
        !separateBackground && popUpBorder == null &&
        Color.alpha(popUpBgColor) == 255 &&
        (look.number(BubbleStyles.POP_UP, "opacity") ?: 1f) == 1f &&
        (look.number(BubbleStyles.POP_UP_CONTAINER, "opacity") ?: 1f) == 1f
    ) popUpBgColor else 0

    private fun popUpBackgroundDrawable(): android.graphics.drawable.Drawable {
        val corners = BubbleCorners(bgOwnRadius ?: popUpRadius, topOnly = bgOwnRadius == null)
        return corners.background(popUpBgColor, popUpBorder, ctx.dp)
    }

    /** `.bubble-pop-up-background`: inset 0 behind the header and scroller (`styles.css:555`), or [shell] itself when both share one layer. */
    private val bgLayer: View? = if (!separateBackground) null else object : View(ctx.context) {
        override fun hasOverlappingRendering(): Boolean = popUpBorder != null
    }.apply {
        background = popUpBackgroundDrawable()
        alpha = bgOpacity
        VitroAccess.notAControl(this)
    }

    /** The sheet itself: what slides, and what a screenshot compares with HA's pop-up. */
    internal val shell = object : FrameLayout(ctx.context) {
        /** The header's shadow shows past the header, under what the sheet draws after it. */
        override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
            if (child === header) header?.castShadow?.let { cast ->
                val saved = canvas.save()
                canvas.translate(child.left.toFloat(), child.top.toFloat())
                cast(canvas)
                canvas.restoreToCount(saved)
            }
            return super.drawChild(canvas, child, drawingTime)
        }
    }.apply {
        if (separateBackground) {
            val r = (px(vars, "bubble-pop-up-border-radius") ?: px(vars, "bubble-border-radius") ?: 42f) * ctx.dp
            val corners = BubbleCorners(shellOwnRadius ?: r, topOnly = shellOwnRadius == null)
            background = corners.background(shellBg ?: 0, shellBorder, ctx.dp)
            if (shellBorderPx > 0) setPadding(shellBorderPx, shellBorderPx, shellBorderPx, shellBorderPx)
            // `.bubble-pop-up` has no `overflow: hidden` in CSS, so its radius never clips `.bubble-pop-up-background` or content.
            clipToOutline = false
            bgLayer?.let { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        } else {
            background = popUpBackgroundDrawable()
            clipToOutline = true
        }
        alpha = look.number(BubbleStyles.POP_UP, "opacity") ?: 1f
        isClickable = true // a tap on it isn't one outside
        VitroAccess.notAControl(this)
        addView(scroller)
        header?.let(::addView)
        addView(closeButton)
        handle?.let(::addView)
    }

    internal val popUpBackground: View get() = bgLayer ?: shell
    private val scrimAlpha = look.number(BubbleStyles.BACKDROP, "opacity") ?: 1f
    internal val scrim = object : View(ctx.context) {
        override fun hasOverlappingRendering(): Boolean = false
    }.apply {
        // `backdrop.js`: the theme's card background at 60% of its lightness, 80% opaque.
        val bg = look.background(BubbleStyles.BACKDROP)
            ?: paint(backdropVars, "bubble-backdrop-background-color")
            ?: scriptColors.backdrop
        background = ColorDrawable(bg)
        alpha = scrimAlpha
        visibility = if (raw.optBoolean("hide_backdrop")) GONE else VISIBLE
        VitroAccess.notAControl(this)
    }

    /** How far its content is scrolled, px: a pop-up built again (a new theme, an edited card) stays where it was. */
    var scrollOffset: Int
        get() = scroller.scrollY
        set(y) { if (y > 0) scroller.post { scroller.scrollTo(0, y) } }

    /** True from [dismiss] on: it takes every touch and does nothing with it. */
    internal var dismissed = false
        private set
    private var detaching = false
    internal val alive: Boolean get() = !dismissed && !detaching && isAttachedToWindow
    private val drag = SheetDrag(this, shell, ctx.dp) { onClose() }

    init {
        addView(scrim, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(shell)
        shell.setPaneTitle(raw.text("name")?.let(dev.glassworks.engine.vitro.compat.ButtonCardCompat::decodeName) ?: raw.text("entity")?.let { ctx.store[it]?.friendlyName ?: it } ?: popUp.hash.removePrefix("#"))
    }

    /** `_hasHeaderContent` (create.js:19-26): without an entity, a name, an icon or a sub-button the header holds the close button alone. */
    private fun hasHeader() = raw.optBoolean("show_header", true) &&
        (listOf("entity", "name", "icon").any { raw.text(it) != null } || BubbleSubButtons.of(raw) != null || BubbleSubButtons.hasBottomEntries(raw))

    // ---- colors (tools/style.js `convertToRGBA`, and the shell's custom properties)

    private fun value(map: Map<String, String>, name: String): String? = map[name]?.trim()?.takeIf { it.isNotEmpty() }
    private fun color(map: Map<String, String>, name: String): Int? = ThemeResolver.parseColor(value(map, name))
    private fun color(name: String): Int? = color(vars, name)

    /** A `background-color` of [name]: none where the theme has something there that's no color (#3676). */
    private fun paint(map: Map<String, String>, name: String): Int? =
        color(map, name) ?: value(map, name)?.let { if (BubbleColors.UNREAD.containsMatchIn(it)) null else BubbleColors.NONE }
    private fun px(map: Map<String, String>, name: String): Float? = value(map, name)?.removeSuffix("px")?.trim()?.toFloatOrNull()

    /** `.bubble-pop-up-background` fill (`styles.css:555`): direct override, `--bubble-pop-up-main-background-color`, overridden `--bubble-pop-up-background-color`, else inline `surface()`. */
    private fun popUpBackgroundColor(): Int {
        look.background(BubbleStyles.POP_UP_BACKGROUND)?.let { return it }
        color(bgVars, "bubble-pop-up-main-background-color")?.let { return it }
        if ("bubble-pop-up-background-color" in look.popUpBgVars) {
            color(bgVars, "bubble-pop-up-background-color")?.let { return it }
            return color(bgVars, "bubble-secondary-background-color") ?: color(bgVars, "background-color") ?: ctx.theme.secondaryBackgroundColor
        }
        return scriptColors.surface
    }

    private fun closeButton(): View = FrameLayout(ctx.context).apply {
        val givenRadius = look.radius(BubbleStyles.CLOSE_BUTTON)
        val defaultRadius = (px(vars, "bubble-pop-up-border-radius") ?: px(vars, "bubble-border-radius") ?: 42f) * ctx.dp
        val corners = BubbleCorners(givenRadius?.times(ctx.dp) ?: defaultRadius, oval = givenRadius == BubbleLook.ROUND)
        val bg = look.background(BubbleStyles.CLOSE_BUTTON)
            ?: color("bubble-pop-up-main-background-color") ?: color("bubble-secondary-background-color") ?: color("background-color")
            ?: ctx.theme.secondaryBackgroundColor
        val border = look.border(BubbleStyles.CLOSE_BUTTON, BubbleFrame.ofCloseButton(ctx.theme, ctx.cardVars).border)
        background = corners.background(bg, border, ctx.dp)
        alpha = look.number(BubbleStyles.CLOSE_BUTTON, "opacity") ?: 1f
        clipToOutline = true
        addView(closeIcon, LayoutParams(dpx(24f), dpx(24f), Gravity.CENTER))
        contentDescription = HaText.ui("ui.common.close")
        setGuardedClickListener { if (!dismissed) onClose() }
    }

    // ---- layout

    private var shape: BubblePopUpShape? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        if (w > 0 && h > 0) guarded("measure") { place(w / ctx.dp, h / ctx.dp) }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun place(w: Float, h: Float) {
        header?.measure(MeasureSpec.makeMeasureSpec(dpx(w), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val button = if (bubbleIsLarge(ctx, raw, pinned = BubbleSubButtons.hasTruthyBottom(raw))) bubbleRowHeight(ctx) ?: 56f else 50f
        val contentGap = look.popUpGap(old = false) ?: BubblePopUpShape.CONTENT_GAP
        val s = BubblePopUpShape(
            raw, popUp.old, w, h,
            headerHeight = header?.let { it.measuredHeight / ctx.dp } ?: button, button = button, aside = aside() / ctx.dp,
            contentGap = contentGap,
            containerGap = look.popUpGap(old = true) ?: contentGap,
        )
        shape = s
        val inset = shellBorderPx / ctx.dp
        val innerW = (s.popUpWidth - 2 * inset).coerceAtLeast(0f)
        fun put(v: View, x: Float, y: Float, width: Float, height: Float) {
            val left = dpx(x); val top = dpx(y)
            val lp = (v.layoutParams as? LayoutParams) ?: LayoutParams(0, 0)
            if (lp.leftMargin == left && lp.topMargin == top && lp.width == dpx(x + width) - left && lp.height == dpx(y + height) - top) return
            lp.gravity = Gravity.TOP or Gravity.LEFT
            lp.leftMargin = left; lp.topMargin = top; lp.width = dpx(x + width) - left; lp.height = dpx(y + height) - top
            v.layoutParams = lp
        }
        put(shell, s.left, s.top, s.popUpWidth, s.popUpHeight)
        // In the shell's own coordinates (FrameLayout adds shell's border padding to margins).
        header?.let { put(it, s.headerLeft - s.left, s.headerTop - s.top, (s.headerWidth - 2 * inset).coerceAtLeast(0f), it.measuredHeight / ctx.dp) }
        closeButton.visibility = if (s.showsClose) VISIBLE else GONE
        put(closeButton, (s.closeLeft - s.left - if (s.closeLeft > s.headerLeft) 2 * inset else 0f).coerceAtLeast(0f), s.headerTop - s.top, button, button)
        handle?.let { put(it, (innerW - 40f) / 2f, 6f, 40f, 4f) }
        put(scroller, 0f, s.containerTop - s.top, innerW, (s.containerHeight - 2 * inset).coerceAtLeast(0f))
        fadingScroller.fades = s::fades
        scroller.getChildAt(0).setPadding(dpx(BubblePopUpShape.PADDING), dpx(s.paddingTop), dpx(BubblePopUpShape.PADDING), dpx(s.paddingBottom))
    }

    // ---- opening and closing: `transform 0.3s ease` on the shell, `opacity 0.3s` on the scrim

    /** What waits for the sheet to stand. */
    private var whenOpen: (() -> Unit)? = null
    private var pendingSlideLayer = false
    private var slideLayerClaimed = false
    private var slideLayerW = 0
    private var slideLayerH = 0

    /** True while the sheet is sliding in from below the window. */
    internal val opening: Boolean get() = whenOpen != null

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (pendingSlideLayer) {
            pendingSlideLayer = false
            acquireSlideLayer()
        } else if (slideLayerClaimed && (shell.width != slideLayerW || shell.height != slideLayerH)) {
            acquireSlideLayer()
        }
    }

    private fun requestSlideLayer() {
        if (canHostCameraOrWeb || slideLayerBudget == null) return
        if (shell.width > 0 && shell.height > 0) {
            pendingSlideLayer = false
            acquireSlideLayer()
        } else {
            pendingSlideLayer = true
        }
    }

    private fun acquireSlideLayer() {
        val budget = slideLayerBudget ?: return
        val w = shell.width
        val h = shell.height
        if (w <= 0 || h <= 0 || LayerPool.layerBytes(w, h) > MAX_SLIDE_BYTES || canHostCameraOrWeb || hasLayerUnsafeChild(shell)) {
            releaseSlideLayer()
            return
        }
        if (shell !in budget.roots) budget.roots += shell
        if (!budget.claim(shell, w, h)) {
            releaseSlideLayer()
            return
        }
        slideLayerClaimed = true
        slideLayerW = w
        slideLayerH = h
        if (shell.layerType != LAYER_TYPE_HARDWARE) shell.setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    internal fun releaseSlideLayer() {
        pendingSlideLayer = false
        if (slideLayerClaimed) {
            slideLayerClaimed = false
            slideLayerW = 0
            slideLayerH = 0
            if (shell.layerType == LAYER_TYPE_HARDWARE) shell.setLayerType(LAYER_TYPE_NONE, null)
        }
        slideLayerBudget?.let { budget ->
            budget.release(shell)
            budget.roots.remove(shell)
        }
    }

    private fun opened() {
        shell.animate().setListener(null)
        releaseSlideLayer()
        val then = whenOpen ?: return
        whenOpen = null
        then()
    }

    /** Slides in from below the window, from its first frame on, then calls [then]: also when the slide is cut short, but not once it's [dismiss]ed. */
    fun open(then: () -> Unit) {
        whenOpen = then
        shell.translationY = resources.displayHeightPx.toFloat()
        scrim.alpha = 0f
        requestSlideLayer()
        // A listener, not an end action: a finger or a detach that stops the slide ends it too.
        shell.animate().setListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(animation: Animator) = opened() })
            .translationY(0f).setDuration(SLIDE_MS).setInterpolator(EASE).start()
        scrim.animate().alpha(scrimAlpha).setDuration(SLIDE_MS).setInterpolator(EASE).start()
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        whenOpen = null
        cancelPendingCloseOnClick()
        cancelMotion()
        if (!isAttachedToWindow || !isShown) return finish()
        requestSlideLayer()
        scrim.animate().alpha(0f).setDuration(SLIDE_MS).setInterpolator(EASE).start()
        shell.animate().translationY(shell.height.toFloat()).setDuration(SLIDE_MS).setInterpolator(EASE).withEndAction { finish() }.start()
    }

    private var finished = false
    private fun finish() {
        if (finished) return
        finished = true
        releaseSlideLayer()
        onClosed()
    }

    private fun cancelMotion() {
        shell.animate().cancel()
        scrim.animate().cancel()
        releaseSlideLayer()
    }

    override fun closeAfterFailure() {
        dismissed = true
        whenOpen = null
        cancelPendingCloseOnClick()
        cancelMotion()
        finish()
    }

    override fun onAttachedToWindow() {
        detaching = false
        super.onAttachedToWindow()
        onAttached()
    }

    /** A detach cuts the slide short, and a cancelled one never calls back: it ends here, open or closed. */
    override fun onDetachedFromWindow() {
        detaching = true
        cancelPendingCloseOnClick()
        cancelMotion()
        opened() // a slide that hadn't started yet says nothing
        onDetached()
        super.onDetachedFromWindow()
        // Posted: the window may be in the middle of taking its views away.
        if (dismissed) ctx.main.post(::finish) else { shell.translationY = 0f; scrim.alpha = scrimAlpha }
    }

    // ---- touches and close_on_click (cards/pop-up/helpers.js:2370-2455)

    private var tapInShell = false
    private var tapDisqualified = false
    private var tapX = 0f
    private var tapY = 0f
    private var tapScrollY = 0
    private var tapDownTime = 0L
    private var pendingCloseOnClick: Runnable? = null

    private fun cancelPendingCloseOnClick() {
        pendingCloseOnClick?.let(ctx.main::removeCallbacks)
        pendingCloseOnClick = null
    }

    override fun dispatchGuardedKey(event: android.view.KeyEvent): Boolean {
        if (!dismissed) onInteraction()
        return super.dispatchGuardedKey(event)
    }

    override fun dispatchGuardedTouch(ev: MotionEvent): Boolean {
        val inside = onShell(ev)
        if (!dismissed && inside && (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_UP)) {
            onInteraction()
        }
        val closeOnClick = raw.optBoolean("close_on_click", false)
        var wasSliderDragging = false
        if (closeOnClick && !dismissed) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPendingCloseOnClick()
                    tapInShell = inside
                    tapX = ev.x
                    tapY = ev.y
                    tapScrollY = scroller.scrollY
                    tapDownTime = ev.eventTime
                    tapDisqualified = !inside || hitsSlideControl(shell, ev.x - shell.left, ev.y - shell.top - shell.translationY)
                }
                MotionEvent.ACTION_POINTER_DOWN -> tapDisqualified = true
                MotionEvent.ACTION_MOVE -> if (tapInShell && !tapDisqualified) {
                    if (kotlin.math.hypot(ev.x - tapX, ev.y - tapY) > CLOSE_ON_CLICK_SLOP_CSS * ctx.dp ||
                        scroller.scrollY != tapScrollY || drag.swipeDragging || hasDraggingSlider(shell)
                    ) tapDisqualified = true
                }
                MotionEvent.ACTION_CANCEL -> { tapInShell = false; tapDisqualified = true }
                MotionEvent.ACTION_UP -> wasSliderDragging = hasDraggingSlider(shell)
            }
        }
        val handled = super.dispatchGuardedTouch(ev)
        if (closeOnClick && ev.actionMasked == MotionEvent.ACTION_UP) {
            val ok = !dismissed && tapInShell && !tapDisqualified && !wasSliderDragging && !drag.swipeDragging &&
                scroller.scrollY == tapScrollY && inside &&
                kotlin.math.hypot(ev.x - tapX, ev.y - tapY) <= CLOSE_ON_CLICK_SLOP_CSS * ctx.dp
            tapInShell = false
            if (ok) maybeCloseOnClick(ev)
        }
        return handled
    }

    private fun maybeCloseOnClick(ev: MotionEvent) {
        val sx = tapX - shell.left
        val sy = tapY - shell.top - shell.translationY
        val gesture = gestureAt(shell, sx, sy, ev.eventTime)
        if (gesture != null) {
            when (gesture.lastOutcome) {
                ActionGestures.Outcome.HOLD, ActionGestures.Outcome.DOUBLE_TAP -> return
                ActionGestures.Outcome.WAITING_DOUBLE_TAP -> {
                    val close = Runnable {
                        pendingCloseOnClick = null
                        if (alive) onClose()
                    }
                    pendingCloseOnClick = close
                    ctx.main.postDelayed(close, gesture.doubleTapDelayMs + 1L)
                    return
                }
                ActionGestures.Outcome.NONE -> Unit
            }
        }
        if (ev.eventTime - tapDownTime >= ActionGestures.HOLD_MS) return
        onClose()
    }

    private fun hitsSlideControl(root: View, x: Float, y: Float): Boolean {
        if (root.visibility != VISIBLE) return false
        if (root is DragControl && root.fingerAt(x, y) == DragControl.Finger.SLIDES) return true
        if (root is android.view.ViewGroup) {
            val cx = x + root.scrollX; val cy = y + root.scrollY
            for (i in root.childCount - 1 downTo 0) {
                val c = root.getChildAt(i)
                if (c.visibility == VISIBLE && cx >= c.left && cx < c.right && cy >= c.top && cy < c.bottom) {
                    if (hitsSlideControl(c, cx - c.left, cy - c.top)) return true
                }
            }
        }
        return false
    }

    private fun hasDraggingSlider(root: View): Boolean {
        if (root is BubbleSliderFrame && root.dragging) return true
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) if (hasDraggingSlider(root.getChildAt(i))) return true
        }
        return false
    }

    private fun gestureAt(root: View, x: Float, y: Float, time: Long): ActionGestures? {
        if (root.visibility != VISIBLE) return null
        if (root is android.view.ViewGroup) {
            val cx = x + root.scrollX; val cy = y + root.scrollY
            for (i in root.childCount - 1 downTo 0) {
                val c = root.getChildAt(i)
                if (c.visibility == VISIBLE && cx >= c.left && cx < c.right && cy >= c.top && cy < c.bottom) {
                    gestureAt(c, cx - c.left, cy - c.top, time)?.let { return it }
                }
            }
        }
        return ActionGestures.find(root)?.takeIf { it.lastOutcomeTime == time && it.lastOutcome != ActionGestures.Outcome.NONE }
    }

    /** `slide_to_close`: anywhere on the sheet, on its header alone (`header`), or not at all. */
    private fun slides(ev: MotionEvent): Boolean = when (raw.opt("slide_to_close")?.toString()) {
        "false" -> false
        "header" -> ev.actionMasked != MotionEvent.ACTION_DOWN || ev.y < shell.top + scroller.top + (shape?.paddingTop ?: 0f) * ctx.dp
        else -> true
    }
    private var follows = false

    /** Where the press began, until it's clear which way it goes. */
    private var from: android.graphics.PointF? = null
    private val slop = android.view.ViewConfiguration.get(ctx.context).scaledTouchSlop

    /** `handleTouchMove`: a touch that starts sideways or up is never the sheet's, wherever it goes then. */
    private fun aim(ev: MotionEvent) {
        val start = from ?: return
        val across = ev.x - start.x
        val down = ev.y - start.y
        if (kotlin.math.hypot(across, down) <= slop) return
        from = null
        if (kotlin.math.abs(across) > kotlin.math.abs(down) || down < 0f) follows = false
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (dismissed) return true
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            drag.reset() // the last touch's, which `slide_to_close` may keep from seeing this press
            follows = slides(ev)
            from = android.graphics.PointF(ev.x, ev.y)
        } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) aim(ev)
        return (follows && drag.trackSwipe(ev)) || super.onInterceptTouchEvent(ev)
    }

    /** `clickOutside`: a tap that began outside, which a finger that drags isn't (a browser sends no click then). */
    private var pressedOutside = false
    private var pressX = 0f
    private var pressY = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dismissed) return true
        if (drag.swipeDragging) return drag.trackSwipe(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressedOutside = true; pressX = event.x; pressY = event.y }
            MotionEvent.ACTION_MOVE -> if (kotlin.math.hypot(event.x - pressX, event.y - pressY) > slop) pressedOutside = false
            MotionEvent.ACTION_CANCEL -> pressedOutside = false
            MotionEvent.ACTION_UP -> if (pressedOutside && !onShell(event) && raw.optBoolean("close_by_clicking_outside", true)) onClose()
        }
        return true
    }

    private fun onShell(ev: MotionEvent) =
        ev.x >= shell.left && ev.x < shell.right && ev.y >= shell.top + shell.translationY && ev.y < shell.bottom + shell.translationY

    /** Bubble masks the scroller's ends at every scroll position, including the first and last. */
    private inner class FadingScroller(context: Context) : ScrollView(context) {
        var fades: (scrolls: Boolean) -> Pair<Float, Float> = { 0f to 0f }
        private val bgPaint = Paint()
        private var topFade = 0
        private var bottomFade = 0
        var containerBackground: Int? = null
            set(value) {
                field = value
                if (value != null) setWillNotDraw(false)
            }

        init {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            overScrollMode = OVER_SCROLL_NEVER
        }

        /** Drawn inside `onDraw` rather than as `background`, so fading edges fade it with the content (`mask-image`). */
        override fun onDraw(canvas: Canvas) {
            containerBackground?.let { c ->
                bgPaint.color = c
                canvas.drawRect(scrollX.toFloat(), scrollY.toFloat(), (scrollX + width).toFloat(), (scrollY + height).toFloat(), bgPaint)
            }
            super.onDraw(canvas)
        }

        // View.draw uses SRC_OVER gradients instead of saveLayers for a solid color. A rounded
        // corner behind the scroller (e.g. no header) needs the real background to show through.
        override fun getSolidColor(): Int = if (top >= popUpRadius) opaqueScrollerFade else 0

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val (start, end) = fades(getChildAt(0).height > height)
            topFade = dpx(start)
            bottomFade = dpx(end)
            // View.draw reads the cached length directly, not getVerticalFadingEdgeLength().
            setFadingEdgeLength(maxOf(topFade, bottomFade))
        }

        override fun getTopFadingEdgeStrength() = if (topFade == 0) 0f else topFade.toFloat() / verticalFadingEdgeLength
        override fun getBottomFadingEdgeStrength() = if (bottomFade == 0) 0f else bottomFade.toFloat() / verticalFadingEdgeLength
    }

    internal companion object {
        private const val MAX_SLIDE_BYTES = 6L * 1024 * 1024
        private const val CLOSE_ON_CLICK_SLOP_CSS = 10f
        const val SLIDE_MS = 300L
        private val EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
    }
}
