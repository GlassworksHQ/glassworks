/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewParent
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.subscribeCardModTemplate
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.cards.IslandSpill
import dev.glassworks.engine.vitro.cards.NestedOutline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.cards.retitle
import dev.glassworks.engine.vitro.cards.takeCorners
import dev.glassworks.engine.vitro.theme.CardModBorderSides
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.theme.cardEm
import dev.glassworks.platform.Platform

/**
 * Base rounded surface for every native Lovelace card, styled directly from [ResolvedTheme]
 * (including `ha-card-background`, border radius/width/color, and container `card-mod` properties).
 */
open class CardSurface(protected val ctx: VitroCardContext) : FrameLayout(ctx.context) {
    internal open val room: WaitingRoom? get() = null
    internal var loadingSlot: LoadingSlot? = null
    internal var loadingClosed = false
    internal var surfaceCorners: SurfaceCorners? = null
    internal val surfaceContext: VitroCardContext get() = ctx
    internal val cardScope: CardScope get() = ctx.scope

    /**
     * A store or template subscription: [subscribe] makes it again, [catchUp] redraws from what changed meanwhile.
     * One made before the card is attached (its setup) is [renewable]: a cached view that leaves the window and comes
     * back takes it up again. One made while attached (in `onAttachedToWindow`) is the card's own to make again.
     */
    private class Subscription(val subscribe: () -> (() -> Unit), val renewable: Boolean, val catchUp: (() -> Unit)?) {
        var handle: (() -> Unit)? = null

        /** A render is queued for it ([requestRender]). Guarded by [renderLock]. */
        var queued = false

        /** The state it last drew: what a new one may wait to replace ([StateDraws]). Written on the main thread, read on the store's. */
        @Volatile var drawn: EntityState? = null

        /** It changed while its view was hidden ([setViewHidden]): it renders when the view shows. Guarded by [renderLock]. */
        var stale = false
    }

    private val subscriptions = ArrayList<Subscription>()

    /**
     * The store's changes waiting for one render pass ([renderQueued]): a snapshot or a burst of changes renders each
     * changed [observe] once, in one main-thread task per card rather than one per change. Guarded by [renderLock],
     * since the store tells its listeners on the socket's thread.
     */
    private val renderLock = Any()
    private val renderQueue = ArrayList<Subscription>()
    private var renderPosted = false

    /** The render pass posted may wait for the page's other numbers ([StateDraws]). Guarded by [renderLock]. */
    private var renderWaits = false
    private val renderQueued = Runnable { renderQueued() }

    /**
     * True while the card sits in a cached view that isn't shown ([setViewHidden]): its [observe] renders wait, and the
     * view shows the current state again as it's shown. Written on the main thread, read on the socket's.
     */
    @Volatile private var viewHidden = false

    /** Renders run so far (tests): one per changed [observe] and pass, and one per catch-up. */
    internal var rendersRun = 0
        private set

    /** Detached since its subscriptions were last made: the next attach makes the renewable ones again. */
    private var subscriptionsDropped = false

    /** The shadow the card has without a card_mod `box-shadow`: the theme's, or none once it shares a surface. */
    private var baselineElevationDp = 0f

    /** True once the card shares a parent's surface (stack-in-card): no shadow of its own, even from card_mod. */
    private var shadowless = false

    // The padding cards and card_mod set (CSS padding), and the border drawn around it: like `ha-card`'s
    // `border: 1px solid`, the content sits inside the border, so a card's height is its content plus both borders.
    // Read before the constructor finishes (View may set padding), hence nullable.
    private var cssPadding: IntArray? = null

    /**
     * The border the content sits inside, device px, left, top, right, bottom ([setBorderInsets]); null for none. Read
     * before the constructor finishes too, hence nullable, with no initializer to reset what `init` sets.
     */
    private var borderInsets: IntArray? = null

    /** The border the card draws on each side, px, left, top, right, bottom; null for none. As [borderInsets]. */
    private var drawnBorders: IntArray? = null

    /** The same as GeckoView lays them out ([laidBorderPx]). */
    private var laidBorders: FloatArray? = null

    /** The border the card drew before card_mod first restyled the surface ([setBorderInsets] derives the inset). */
    private var baseBorderWidths = IntArray(4)

    /**
     * Whether the card's surface asks to clip its content to its rounded outline (a fill or a border). The view clips
     * only while some of its content reaches the corners: [applyOutlineClip] decides as the card records
     * ([ScrollPath.contentClip]).
     */
    // Declared before init, which sets it (applyTheme): an initializer after it would reset the field.
    internal var outlineClip: Boolean = false
        private set(v) {
            field = v
            applyOutlineClip()
        }

    /**
     * Decided when [outlineClip] or [contentSpills] is set ([OutlineClip.needsClip]: a surface painted past its rounded
     * fill, a card_mod gradient's, always clips) and again as the card records, when its content is laid out. Only a
     * real change is passed on: setClipToOutline damages the parent every time.
     */
    internal fun applyOutlineClip() {
        val clip = !clipsWithPath && wantsClip()
        if (clipToOutline != clip) clipToOutline = clip
    }

    private fun wantsClip() = outlineClip &&
        if (contentSpills) OutlineClip.surfaceNeedsClip(this) != null else !ScrollPath.contentClip || OutlineClip.needsClip(this) != null

    override fun dispatchDraw(canvas: Canvas) = insideShadow(canvas, ::wantsClip) { super.dispatchDraw(canvas) }

    /**
     * HA's `ha-card` has no `overflow: hidden` (`src/components/ha-card.ts`), so where a card's own styles don't add one,
     * content wider than the card spills past its edges and shows there: a large clock's digits in a narrow column, a
     * long weather condition in a `very-very-narrow` card. A card that ports such a layout sets this as it's built: its
     * surface then clips only for its own fill ([OutlineClip.surfaceNeedsClip]), never its content, and the view gives
     * it no hardware layer, whose bounds would cut what spills ([LayerPool.spillsPastCard]).
     */
    // Declared before init, as outlineClip is.
    var contentSpills: Boolean = false
        protected set(v) {
            if (field == v) return
            field = v
            // Nor are its children cut at the card's bounds, nor at its padding box (border inset).
            if (v) { clipChildren = false; clipToPadding = false }
            applyOutlineClip()
            if (isAttachedToWindow) IslandSpill.treeChanged()
        }

    /**
     * [contentSpills], once the card's content turns out wider than the card as it lays out: a history graph's title
     * whose longest word is wider than a narrow card ([CardHeaderRow]), the view [from] that found it. Takes the card off
     * its hardware layer and out of the view's layer budget ([VitroView.cardSpillChanged]), which otherwise reconsiders
     * a card only when its size changes, and its children off its padding box (the border's inset), which clipped the
     * word's last letter at the card's edge on the device run. [unspillContent] undoes it.
     */
    internal fun spillContent(from: View) {
        val list = spillers ?: ArrayList<View>(1).also { spillers = it }
        if (list.none { it === from }) list += from
        if (contentSpills) return
        spilledAtLayout = true
        clippedBeforeSpill = clipChildren
        paddingClippedBeforeSpill = clipToPadding
        contentSpills = true
        // Nor at its padding box: the border inset, which a ViewGroup clips to whatever clipChildren says.
        clipToPadding = false
        if (layerType == LAYER_TYPE_HARDWARE) setLayerType(LAYER_TYPE_NONE, null)
        layerHostSpillChanged()
    }

    /**
     * [from]'s content fits the card again (the title on a wider card): once nothing in it spills, a card that
     * [spillContent] made spill clips as it did before, and the view gives it a layer again where it would have one.
     * A card built to spill ([contentSpills] set as it's built) stays as it is.
     */
    internal fun unspillContent(from: View) {
        val list = spillers ?: return
        if (!list.removeAll { it === from } || list.isNotEmpty() || !spilledAtLayout) return
        spilledAtLayout = false
        contentSpills = false
        clipChildren = clippedBeforeSpill
        clipToPadding = paddingClippedBeforeSpill
        layerHostSpillChanged()
    }

    /** It moves or fades just now ([CardShadows]): what holds it has no layer then ([LayerPool.movesInside]). */
    internal var movesNow = false
        set(v) { if (field != v) { field = v; layerHostSpillChanged() } }

    /** The views whose content spills past the card as it lays out ([spillContent]); null until one does. */
    private var spillers: ArrayList<View>? = null

    /** [spillContent] turned [contentSpills] on, and what it found the card's clips to be. */
    private var spilledAtLayout = false
    private var clippedBeforeSpill = true
    private var paddingClippedBeforeSpill = true

    /** Tells the view this card is in that it spills or doesn't any more, for the layer of the card it's part of. */
    internal fun layerHostSpillChanged() {
        var p: ViewParent? = parent
        while (p != null) {
            if (p is VitroView) {
                p.cardSpillChanged(this)
                return
            }
            p = p.parent
        }
    }

    /**
     * The card's theme with what its card_mod's variables give its surface now ([CardShape]): [ctx]'s own, but while a template
     * sets others. What a card places against its border or its corners as it lays out reads them here.
     * Set, as the next, by [applyTheme] in init: declared before it.
     */
    private val initialTheme = if (ctx.theme.sheet == null && !ctx.theme.cardBorderUsesInk) ctx.theme else CardShape.styled(ctx.scope, emptyMap(), null)
    internal var cardTheme: ResolvedTheme = initialTheme
        private set

    /** The surface [applyTheme] made: a card that has another draws its own. */
    private var themeSurface: android.graphics.drawable.Drawable? = null

    init {
        applyTheme(initialTheme)
        // Every card's draw goes through [draw], where a throw is caught: a ViewGroup that draws nothing of its own
        // would have Android call [dispatchDraw] alone.
        setWillNotDraw(false)
    }

    // ---- containment: a card that throws shows HA's error card in its place and takes nothing else down

    /** The card's type (`tile`, `custom:bubble-card`), for the log when it fails. The view sets it once it's built. */
    var cardType: String? = null

    /**
     * What the card threw, once it has: from then on it is HA's error card ([showErrorTile]), and its own measure,
     * layout, draw and updates no longer run. Null while it works.
     */
    var failure: Throwable? = null
        private set

    /** The error card is in place of the card's own views (the swap waits for the next message after a [fail]). */
    private var errorTileShown = false

    /**
     * The card threw at [where]: it's logged once ([VitroFailures]) and the card becomes HA's error card. The swap
     * waits for the next main-thread message, outside the measure, layout or draw it failed in; until then the card
     * draws nothing. Only the first failure counts.
     */
    internal fun fail(where: String, error: Throwable) {
        if (failure != null) return
        failure = error
        // The swap first: in a real overflow little stack is left here, and the report may overflow again (#1829 review).
        ctx.main.post { if (!errorTileShown) showErrorTileContained() }
        VitroFailures.report(where, cardType, error)
    }

    /** [showErrorTile], its own failure logged, never the app's out of memory (#1829 review, as ContainedCard's). */
    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    private fun showErrorTileContained() = try { showErrorTile() } catch (e: Throwable) {
        VitroFailures.containOrThrow(e); VitroFailures.report("build", ErrorCardView.TYPE, e)
    }

    /**
     * Runs [block], the card's own code outside its build (a state update, a template's answer): a throw turns the
     * card into HA's error card instead of reaching the main looper. Nothing runs once the card has failed.
     */
    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    protected fun guarded(where: String, block: () -> Unit) {
        if (failure != null) return
        try {
            block()
        } catch (e: Throwable) {
            VitroFailures.containOrThrow(e)
            fail(where, e)
        }
    }

    /** [guarded], for a callback one of the card's views runs on its own ([runGuarded]): false once the card has failed. */
    internal fun guardedCallback(where: String, block: () -> Unit): Boolean {
        guarded(where, block)
        return failure == null
    }

    /**
     * Replaces the card's views with HA's error card (hui-error-card): its subscriptions end and its listeners go, so
     * nothing of the card's own runs again. The card keeps its slot, its surface and its radius.
     */
    internal fun showErrorTile() {
        errorTileShown = true
        loadingSlot?.release()
        for (s in subscriptions) s.handle?.let { runCatching { it() } }
        subscriptions.clear()
        // What the card runs on its own (a WebSocket stream, a refresh timer) ends too.
        runCatching { onCardFailed() }
        setOnClickListener(null)
        setOnLongClickListener(null)
        ActionGestures.clear(this)
        setOnTouchListener(null)
        isClickable = false
        isLongClickable = false
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        val held = (0 until childCount).map(::getChildAt)
        removeAllViews()
        // The cards it held go for good: one never attached is never detached, so its islands close and what it
        // listens to ends here.
        held.forEach {
            releaseIslandsIn(it)
            releaseBuildListeners(it)
        }
        // hui-error-card's ha-card: `border-width: 0`, the tint filling it edge to edge.
        (background as? GradientDrawable)?.let { (it.mutate() as GradientDrawable).setStroke(0, Color.TRANSPARENT) }
        setBorderInset(0)
        setPadding(0, 0, 0, 0)
        addView(filledErrorCard(ctx), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        requestLayout()
        invalidate()
    }

    // ---- hui-warning: a card whose entity doesn't exist

    /** HA's hui-warning while it's in the card's place ([showEntityNotFound]); null while the card draws itself. */
    private var notFoundWarning: View? = null

    /** The card's own views [showEntityNotFound] put away, with the visibility each had, given back when it's found. */
    private val hiddenByWarning = ArrayList<Pair<View, Int>>()

    /** HA's "Entity not found" warning while it's in the card's place, else null (tests). */
    internal val entityNotFoundView: View? get() = notFoundWarning

    /**
     * HA's cards render `<hui-warning>` instead of themselves while their entity doesn't exist (`if (!stateObj)` at
     * the top of each card's `render()`), and themselves again once it does: a card built while its entity was there
     * shows the warning when HA removes it, and the other way round. [missing] puts the warning in the card's place
     * (every view of the card's own put away, its actions off) or takes it out again (the views as they were). Each
     * render calls it first, and draws nothing more while it returns true. [said] is the warning's text when it isn't
     * about an entity (the area card's), and [make] makes a warning that has more than a text in it.
     */
    protected fun showEntityNotFound(missing: Boolean, said: String? = null, make: (() -> View)? = null): Boolean {
        if (missing == (notFoundWarning != null)) return missing
        if (missing) {
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                hiddenByWarning += c to c.visibility
                c.visibility = GONE
            }
            val w = make?.invoke() ?: if (said == null) entityNotFoundWarning(ctx) else entityNotFoundWarning(ctx, said)
            addView(w, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            notFoundWarning = w
        } else {
            removeView(notFoundWarning)
            notFoundWarning = null
            for ((v, vis) in hiddenByWarning) if (v.parent === this) v.visibility = vis
            hiddenByWarning.clear()
        }
        requestLayout()
        invalidate()
        return missing
    }

    /** [showEntityNotFound] for [entityId]'s state [s]: missing once HA has said it has no such entity. */
    protected fun showEntityNotFound(entityId: String, s: EntityState?): Boolean =
        showEntityNotFound(s == null && ctx.store.isMissing(entityId))

    /**
     * The card's actions are put away: HA's warning is in its place ([showEntityNotFound]), or the card's own reason
     * (a Mushroom card's `renderNotFound`). No tap, hold or double tap runs then, TalkBack's included.
     */
    internal open val actionsBlocked: Boolean get() = loadingSlot != null || notFoundWarning != null

    override fun performClick(): Boolean = if (actionsBlocked) false else super.performClick()

    override fun performLongClick(): Boolean = if (actionsBlocked) false else super.performLongClick()

    /** How many times it was measured and laid out (tests: a card placed later lays none of the others out again). */
    internal var measures = 0
        private set
    internal var layouts = 0
        private set

    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    final override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        measures++
        notFoundWarning?.takeIf { failure == null }?.let { w ->
            // HA's hui-warning in the card's place: the card's own measure doesn't run, the warning is all there is. It
            // covers the card's padding (its border, a card_mod padding): hui-error-card has none.
            (w.layoutParams as MarginLayoutParams).apply {
                if (leftMargin != -paddingLeft || topMargin != -paddingTop || rightMargin != -paddingRight || bottomMargin != -paddingBottom) {
                    setMargins(-paddingLeft, -paddingTop, -paddingRight, -paddingBottom)
                }
            }
            // A view the card showed since (another entity's update, an image that arrived) waits under it too.
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (c === w || c.visibility == GONE) continue
                hiddenByWarning.removeAll { it.first === c }
                hiddenByWarning += c to c.visibility
                c.visibility = GONE
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        if (failure == null) {
            try {
                measureCard(widthMeasureSpec, heightMeasureSpec)
                runPastCell(widthMeasureSpec)
                return
            } catch (e: Throwable) {
                VitroFailures.containOrThrow(e)
                fail("measure", e)
            }
        }
        if (errorTileShown) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } else {
            setMeasuredDimension(resolveSize(suggestedMinimumWidth, widthMeasureSpec), resolveSize(ctx.px(ERROR_CARD_MIN_DP), heightMeasureSpec))
        }
    }

    /**
     * A card wider than its cell (an `ha-card` with a `min-width`) starts where the cell does and runs out at the other
     * side: on a right-to-left page it ends at the cell's right edge and runs out at the left. Whatever holds the cards
     * places each at its cell's left edge, so the card moves itself.
     */
    private fun runPastCell(widthMeasureSpec: Int) {
        val past = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0 else (measuredWidth - MeasureSpec.getSize(widthMeasureSpec)).coerceAtLeast(0)
        val by = if (past > 0 && pageRtl(this)) past else 0
        if (by == cellShift) return
        translationX += cellShift - by
        cellShift = by
    }

    /** How far left of its place the card moved itself ([runPastCell]), px. */
    internal var cellShift = 0
        private set

    /**
     * The card failed and is HA's error card now: end what it runs outside [observe], [renewing] and [track] (its own
     * WebSocket subscriptions, its timers). Its attach and visibility hooks check [failure] so they don't start them
     * again.
     */
    protected open fun onCardFailed() {}

    /** The card's own measure ([onMeasure] runs it, and shows HA's error card if it throws). */
    protected open fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    final override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layouts++
        if (failure == null && notFoundWarning != null) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        if (failure == null) {
            try {
                layoutCard(changed, left, top, right, bottom)
                return
            } catch (e: Throwable) {
                VitroFailures.containOrThrow(e)
                fail("layout", e)
            }
        }
        if (errorTileShown) super.onLayout(changed, left, top, right, bottom)
    }

    /** The card's own layout ([onLayout] runs it, and shows HA's error card if it throws). */
    protected open fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
    }

    /**
     * What to run when the card records itself again, set by the islands it spills onto ([IslandSpill]): the drawing
     * of it their pages were given is old. Null for nearly every card. Main thread.
     */
    internal var replayWatchers: ArrayList<Runnable>? = null

    /**
     * Drawing this card for an island's page threw ([IslandSpill]): it isn't drawn there again, whichever island asks and
     * however often the tree is laid out. Main thread.
     */
    internal var replayFailed = false

    /** The card's whole draw, its children's included ([setWillNotDraw] false sends every draw here). */
    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    override fun draw(canvas: Canvas) {
        if (failure != null) {
            // The card's own onDraw may be what threw: once it's the error card, only its surface and the error
            // card's views draw, never the card's own code again.
            if (errorTileShown) drawErrorCard(canvas)
            return
        }
        if (notFoundWarning != null) {
            // The warning alone: the card's own onDraw (a gauge's arc, a chart) isn't drawn under it.
            drawErrorCard(canvas)
            return
        }
        val saved = canvas.saveCount
        try {
            loadingSlot?.let { it.draw(canvas); return }
            loadingClosed = true
            if (outlineClip && (ScrollPath.contentClip || surfaceCorners != null)) applyOutlineClip()
            surfaceCorners?.drawReplacedShadow(canvas, this)
            drawBehindSurface(canvas)
            super.draw(canvas)
            // Recorded again (anything in the card changed): the islands this card spills onto draw it for their pages again.
            replayWatchers?.let { w -> if (!IslandSpill.replaying) for (i in w.indices) w[i].run() }
        } catch (e: Throwable) {
            VitroFailures.containOrThrow(e)
            canvas.restoreToCount(saved)
            fail("draw", e)
        }
    }

    /**
     * A view inside the card changed (Android 8 and later, hardware drawing): the card records itself again when it's
     * the nearest card guard to the change ([isNearestGuard]), so the changed view's draw runs inside [draw]'s catch.
     * Without it Android rebuilds only that view's display list, straight from the card's, and a throw there would
     * reach the app. The card's other views keep their lists: it costs the card's own small list. A failed card
     * records itself again too, whether or not its error card is in yet: its [draw] then runs no view of the card's
     * own, so nothing of it is drawn outside a catch, and the guards above can keep leaving it to this one. A camera's
     * video frame is left alone ([redrawsWithoutCardCode]): it redraws only its TextureView, which runs no card code.
     */
    @TargetApi(Build.VERSION_CODES.O)
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (!redrawsWithoutCardCode(target) && isNearestGuard(this, target)) invalidate()
    }

    /**
     * As [onDescendantInvalidated], on Android 6 and 7, where hardware drawing finds the changed view this way. It
     * doesn't say which view changed, so every card guard above it records itself again, but for a camera's video
     * frame, which its [dev.glassworks.engine.vitro.camera.CameraFitFrame] marks ([VideoRedraw]).
     */
    @Deprecated("ViewGroup's, deprecated in API 26, where onDescendantInvalidated takes over")
    override fun invalidateChildInParent(location: IntArray, dirty: Rect): ViewParent? {
        if (!Platform.hasDescendantInvalidated && isHardwareAccelerated && !VideoRedraw.isVideoFrame(this)) invalidate()
        @Suppress("DEPRECATION")
        return super.invalidateChildInParent(location, dirty)
    }

    /**
     * The error card's draw: the card's surface (its background), then its views, without the card's [onDraw].
     *
     * The background's bounds are set as View.drawBackground sets them, outline included. The outline Android builds
     * when the card gets its size reads the background's bounds, which are still empty then, and only View.draw puts
     * them right and builds it again. A card that shows HA's warning from its first frame (an entity that's missing
     * when the view opens) never runs it: its outline stayed empty, and with clipToOutline on, hardware drawing skips
     * a view with an empty outline as one that draws nothing. The card was blank on every panel (#1114), while
     * Robolectric, which draws in software, showed the warning.
     */
    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    private fun drawErrorCard(canvas: Canvas) {
        val saved = canvas.saveCount
        try {
            drawCardBackground(canvas)
            dispatchDraw(canvas)
        } catch (e: Throwable) {
            VitroFailures.containOrThrow(e)
            canvas.restoreToCount(saved)
            VitroFailures.report("draw", ErrorCardView.TYPE, e)
        }
    }

    @Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (loadingSlot != null || failure != null && !errorTileShown) return true
        // hui-warning has no action: no tap, hold or ripple while it's in the card's place.
        if (notFoundWarning != null) return false
        return try {
            room?.consumes(ev) == true || super.dispatchTouchEvent(ev)
        } catch (e: Throwable) {
            VitroFailures.containOrThrow(e)
            fail("touch", e)
            true
        }
    }

    /**
     * Whether the content sits inside the border, as in most HA cards. The tile card and Mushroom's cards lay their
     * content out from the card's outer edge (their containers fill the whole card, border included), so they say
     * false. Read from the constructor: override it with a constant getter.
     */
    protected open val contentInsideBorder: Boolean get() = true

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        cssPadding = intArrayOf(left, top, right, bottom)
        // The border is whole device px ([borderPx], GeckoView's), each side's own (a card_mod `border-left`).
        val b = borderInsets ?: NO_BORDER
        super.setPadding(left + b[0], top + b[1], right + b[2], bottom + b[3])
    }

    protected open fun drawBehindSurface(canvas: Canvas) {}

    /** The actual solid fill including alpha, or null for layers, gradients and unreadable drawables. */
    internal fun surfaceFill(): Int? = when (val d = background) {
        null -> Color.TRANSPARENT
        is android.graphics.drawable.ColorDrawable -> withAlpha(d.color, Color.alpha(d.color) * d.alpha / 255f / 255f)
        is HaCardDrawable -> d.solidColor?.let { withAlpha(it, Color.alpha(it) * d.alpha / 255f / 255f) }
        is GradientDrawable -> if (!Platform.hasGradientDrawableGetters || d.colors != null) null
            else (d.color?.defaultColor ?: Color.TRANSPARENT).let { withAlpha(it, Color.alpha(it) * d.alpha / 255f / 255f) }
        else -> null
    }

    /** Fills the card with [color] from a cascade that knows its content, keeping its radius and border. */
    protected fun fillFromCascade(color: Int) {
        borderSurface?.let { if (it !== background) background = it } // a color takes the place of gradients, under the border
        (background as? GradientDrawable)?.let { (it.mutate() as GradientDrawable).setColor(color) }
    }

    /** True once the card's own style dropped its surface ([dropSurface]): a stack keeps it borderless too. */
    private var surfaceDropped = false

    /** No fill and no border (`background: none; border: none`): the content takes the border's place too. */
    protected fun dropSurface() {
        surfaceDropped = true
        setCorners(null)
        background = null
        outlineClip = false
        setBorderInset(0)
    }

    /**
     * The border the card draws now, px (0 without one), whether or not its content sits inside it. With sides that
     * differ (a card_mod `border-left`), the top's: [drawnBorderSides] has each.
     */
    protected var drawnBorderPx = 0
        private set

    /** The border the card draws now on each side, px, left, top, right, bottom (a copy). */
    val drawnBorderSides: IntArray get() = (drawnBorders ?: NO_BORDER).copyOf()

    /** How much wider [side]'s border (0 left, 2 right, 3 bottom) is than the top's, px, read in layout without a copy. */
    internal fun borderPastTopPx(side: Int): Int = laidBorders?.let { (it[side] - it[1]).let { d -> if (side == 0) kotlin.math.floor(d) else kotlin.math.ceil(d) }.toInt() } ?: 0

    /** The bottom side of [drawnBorderSides] and of the CSS padding inside it, px, read in layout without a copy. */
    internal val drawnBorderBottomPx: Int get() = (drawnBorders ?: NO_BORDER)[3]
    internal val cssPaddingBottomPx: Int get() = cssPadding?.get(3) ?: 0

    /**
     * [drawnBorderPx] and its bottom side as the card is laid out: half a px less where GeckoView paints more than it lays out.
     * Set in init, above, as [drawnBorderPx]: the initializer is the type's own default, which Kotlin leaves out, so it
     * doesn't reset them. Any other value here would.
     */
    protected var laidBorderPx = 0f
        private set
    internal var laidBorderBottomPx = 0f
        private set

    /** The border across the card, px: its left and right sides' together ([drawnBorderSides]). */
    protected val drawnBorderAcrossPx: Int get() = (drawnBorders ?: NO_BORDER).let { it[0] + it[2] }

    /**
     * The border the card's content sits inside, whole device px: where the content's box starts in the card. With
     * sides that differ, the top's: [contentInsets] has each.
     */
    val contentInsetPx: Int get() = (borderInsets ?: NO_BORDER)[1]

    /** The border the card's content sits inside on each side, whole device px, left, top, right, bottom (a copy). */
    val contentInsets: IntArray get() = (borderInsets ?: NO_BORDER).copyOf()

    /** One border width all round that the content sits inside (0 when the card draws no border), device px ([borderPx]). */
    private fun setBorderInset(width: Int) = setBorderInsets(intArrayOf(width, width, width, width))

    /** Each side's border width (left, top, right, bottom), device px, which the content sits inside. */
    private fun setBorderInsets(widths: IntArray, own: CardModBorderSides? = null) {
        drawnBorders = widths.copyOf(4)
        drawnBorderPx = widths[1]
        // GeckoView lays the border of an invalid width out at its exact 3 CSS px, 4.5 at 1.5x, and only paints it on whole
        // px: the near sides take the px it's rounded up to, and the far ones what's left of the two.
        val exact = if (cardTheme.cardBorderInitial && widths.all { it > 0 && it == cardTheme.drawnBorderPx(ctx.dp) }) cardTheme.drawnBorderDp * ctx.dp else null
        val sides = own?.let { listOf(it.left, it.top, it.right, it.bottom) }
        val laid = FloatArray(4) { exact ?: if (widths[it] > 0 && sides?.get(it)?.initialWidth == true) 3f * ctx.dp else widths[it].toFloat() }.also { laidBorders = it }
        laidBorderPx = laid[1]
        laidBorderBottomPx = laid[3]
        val px = if (!contentInsideBorder) IntArray(4) else intArrayOf(widths[0], widths[1], laid[2].toInt(), laid[3].toInt())
        if (px.contentEquals(borderInsets ?: NO_BORDER)) return
        borderInsets = px
        val p = cssPadding ?: intArrayOf(0, 0, 0, 0)
        setPadding(p[0], p[1], p[2], p[3])
    }

    fun applyTheme(theme: ResolvedTheme) {
        cardTheme = theme
        val strokePx = theme.drawnBorderPx(ctx.dp)
        val hasSurface = Color.alpha(theme.cardBackgroundColor) > 0 || strokePx > 0
        if (theme.cardBackgroundLayers != null) {
            applyAppearance(buildCardModSurface(CardModStyle(), theme, ctx.dp, cardModSurfaceOnly = false, stripRadius))
        } else if (hasSurface) {
            background = HaCardDrawable().apply {
                cornerRadius = if (stripRadius) 0f else theme.cardBorderRadiusDp * ctx.dp
                setColor(theme.cardBackgroundColor)
                if (strokePx > 0) setStroke(strokePx, theme.cardBorderColor)
            }
            outlineClip = !stripRadius
            setBorderInset(strokePx)
        } else {
            background = null
            outlineClip = false
            setBorderInset(0)
        }
        themeSurface = background
        theme.cardMod.opacity?.let { alpha = it }
        baselineElevationDp = if (shadowless) 0f else theme.cardElevationDp
        if (seamless) applySeamlessSurface(activeCardMod)
        if (borderless) dropBorder()
        updateShadow(theme, CardModStyle())
    }

    /** The card's shadow on the surface it has now ([castShadow]): its card_mod's, else the theme's, or none once a stack took it off. */
    private fun updateShadow(theme: ResolvedTheme, mod: CardModStyle) = castShadow(
        if (shadowless && !hasImportantProp(activeCardCss, "box-shadow") || surfaceDropped && background == null && mod.boxShadow == null) 0f else mod.elevationDp ?: if (theme === ctx.theme) baselineElevationDp else theme.cardElevationDp,
        // An island's page draws its own ([cardModSurfaceOnly]).
        if (cardModSurfaceOnly) null else mod.boxShadow ?: theme.cardShadowCss ?: ctx.styleVars()["ha-card-box-shadow"],
        if (stripRadius && !hasImportantProp(activeCardCss, "border-radius")) 0f else mod.borderRadiusDp ?: theme.cardBorderRadiusDp,
        mod.textColor ?: theme.primaryTextColor, ctx.dp, own = mod.boxShadow != null, insets = !shadowless || hasImportantProp(activeCardCss, "box-shadow"),
        corners = if (stripRadius && !hasImportantProp(activeCardCss, "border-radius")) null else mod.surfaceCorners(theme, ctx.dp),
        em = mod.surfaceFontSize(theme) ?: theme.cardEm,
    )

    /**
     * True once a seamless container (`stack-in-card`) has taken this card's surface off: later `card_mod`
     * renders still set padding and opacity but no longer bring the background back.
     */
    var seamless: Boolean = false
        private set

    /** Whether a seamless container stripped this card's border radius (`keep.border_radius == false`). */
    internal var stripRadius: Boolean = false
        private set

    /**
     * Shares a parent card's surface (stack-in-card): strips shadow unless [keepBoxShadow], strips fill unless
     * [keepBackground], and strips rounding unless [keepRadius] ([applySeamlessSurface]).
     */
    fun makeSeamless(keepBackground: Boolean = false, keepRadius: Boolean = false, keepBoxShadow: Boolean = false, keepMargin: Boolean = false) {
        sharedSinceStyled = true
        seamless = !keepBackground
        stripRadius = !keepRadius
        if (!keepBoxShadow) {
            shadowless = true
            baselineElevationDp = 0f
        }
        if (!keepBackground) {
            applySeamlessSurface(activeCardMod)
        } else if (!keepRadius && !hasImportantProp(activeCardCss, "border-radius")) {
            stripDrawableRadius(background)
            outlineClip = false
        }
        updateShadow(cardTheme, activeCardMod)
        onMadeSeamless(keepBackground, keepRadius, keepBoxShadow, keepMargin)
    }

    /**
     * A seamless container took this card's surface off ([makeSeamless]), with its `keep` options. A card that draws
     * its own `ha-card` (an island's page) styles it as the container does.
     */
    protected open fun onMadeSeamless(keepBackground: Boolean, keepRadius: Boolean, keepBoxShadow: Boolean, keepMargin: Boolean) {}

    /** True once vertical-stack-in-card took this card's shadow and border off ([makeBorderless]). */
    var borderless: Boolean = false
        private set

    /**
     * vertical-stack-in-card 1.1.4's inline style on the `ha-card` of a card it holds, `box-shadow: none; border:
     * none` (vertical-stack-in-card.js:234-235): inline, so no card_mod brings either back, while the card keeps its
     * own fill and corners (VerticalStackInCardView). An island's page styles its `ha-card` the same ([onMadeBorderless]).
     */
    fun makeBorderless() {
        sharedSinceStyled = true
        borderless = true
        shadowless = true
        baselineElevationDp = 0f
        dropBorder()
        updateShadow(cardTheme, activeCardMod)
        onMadeBorderless()
    }

    protected open fun onMadeBorderless() {}

    /** The border off the surface, but on the sides card_mod sets `!important` ([importantBorderSides]); fill and radius kept. */
    private fun dropBorder() {
        val kept = importantBorderSides(activeCardCss)
        if (kept.all { it }) return
        val sides = if (kept.any { it }) sideBorders(activeCardMod, cardTheme, ctx.dp) else null
        val widths = IntArray(4) { i -> if (kept[i]) sides?.first?.get(i) ?: 0 else 0 }
        keepBorderSides(background, widths, sides?.second)
        setBorderInsets(widths, activeCardMod.borderSides)
    }

    private fun applyAppearance(surface: SurfaceAppearance) {
        background = surface.background
        outlineClip = surface.outlineClip
        setBorderInsets(surface.borderWidths, surface.ownSides)
    }

    /**
     * Applies stack-in-card's transparent surface ([buildSeamlessSurface]), keeping radius when [stripRadius] is false. An error
     * card has no border to keep (hui-error-card's `border-width: 0`).
     */
    private fun applySeamlessSurface(mod: CardModStyle) {
        applyAppearance(buildSeamlessSurface(mod, cardTheme, ctx.dp, surfaceDropped || errorTileShown, keepRadius = !stripRadius, css = activeCardCss))
    }

    /** The card's own `card_mod` as last applied (re-rendered live for templated styles). Empty when none. */
    var activeCardMod: CardModStyle = CardModStyle()
        private set

    /** This card's `card_mod.style` with the card's own `ha-card { }` beside it, where the cascade has it (e.g. mod-card's `NO_STYLE`). */
    protected open fun withOwnCss(style: String?): String? = style

    /** Applies `card_mod.style` (string or `"."` entry) natively; Jinja templates subscribe via HA `render_template`. */
    fun applyCardMod(config: CardConfig, surfaceOnly: Boolean = false) {
        cardModSurfaceOnly = surfaceOnly
        fun apply(css: String?, answered: Boolean = false) {
            if (css == null && ctx.scope.ownColors) ctx.scope.colors?.claimSubscription()
            val before = ctx.scope.surfaceColor
            val live = ctx.scope.colors?.let { if (answered || ctx.scope.ownColors) it.surrounding() else it.current() }
            withOwnCss(ThemeResolver.cardStyle(config.raw, ctx.theme.vars, css, ctx.theme))?.let { applyStyleCss(it, live) }
            if (answered) ctx.scope.colors?.answer(this, activeCardMod.rawCardCustomProperties, before != ctx.scope.surfaceColor, activeCardMod.rawHostCustomProperties)
        }
        val rawStyle = ThemeResolver.cardModStyleString(config.raw.optJSONObject("card_mod"))
        if (rawStyle != null && ("{{" in rawStyle || "{%" in rawStyle)) {
            apply(null)
            renewing { ctx.subscribeCardModTemplate(rawStyle, config.source) { apply(it, answered = true) } }
        } else apply(rawStyle)
    }

    /** The island applies its own padding, opacity and translucent fills. */
    private var cardModSurfaceOnly = false

    /** The card's own `card_mod` CSS as last applied (templates rendered), for cards that read more of it. */
    var activeCardCss: String? = null
        private set

    /** The surface as it was before `card_mod` first restyled it, to go back to when a template drops the rule. */
    private var baseBackground: android.graphics.drawable.Drawable? = null
    private var baseClip = false
    private var basePadding: IntArray? = null
    private var baseChildPadding: IntArray? = null
    private var restyled = false

    /** Parses one rendered `card_mod` CSS string and restyles the surface from it. */
    internal fun applyStyleCss(css: String, live: CssVariables? = null) {
        // An enclosing template can change a variable while this card's CSS stays the same.
        val untouched = activeCardCss != null && !sharedSinceStyled && background === styledBackground
        if (live == null && untouched && css == activeCardCss) return
        val mod = ThemeResolver.parseCardMod(css, live ?: ctx.outerStyleVars(), ctx.theme)
        val previous = activeCardMod
        val oldReach = hiddenByPagers?.let { shadowReachPx }
        activeCardMod = mod
        ctx.scope.setSurfaceInk(mod)
        activeCardCss = css
        if (retitle(ctx, mod.customProperties, previous.customProperties)) onTitleFont()
        takeCorners(mod.customProperties, css)
        val theme = CardShape.styledForCard(ctx.scope, mod.declarations, live, cardTheme, initialTheme, mod.surfaceFontSize(initialTheme))
        val opacityChanged = theme.cardMod.opacity != cardTheme.cardMod.opacity
        if (untouched && !borderless && theme === cardTheme && mod.sameAs(previous)) return onCardModApplied(mod)
        // Not on a card that draws no surface, or one of its own: there HA's property, or the card's, wins.
        val shaped = theme !== initialTheme && !surfaceDropped && (if (restyled) baseBackground else background) === themeSurface ||
            cardModSurfaceOnly && theme.cardShape.isNotEmpty()
        if (theme !== cardTheme) requestLayout()
        NestedOutline.restyled(this)
        cardTheme = theme
        val restyle = shaped || mod.stylesSurface()
        if (restyle && !seamless && !restyled) {
            baseBackground = background
            baseClip = outlineClip
            // The drawn widths, not the inset: a card laid out from its outer edge has a border but no inset.
            baseBorderWidths = drawnBorderSides
            restyled = true
        } else if (!restyle && restyled) {
            // A template that no longer styles the surface: back to the card's own, border inset included (the
            // content sits inside the theme border again).
            background = baseBackground
            outlineClip = baseClip && !stripRadius
            if (stripRadius) stripDrawableRadius(background)
            setBorderInsets(baseBorderWidths)
            restyled = false
        }
        if (restyle && !seamless) {
            applyAppearance(buildCardModSurface(mod, theme, ctx.dp, cardModSurfaceOnly, stripRadius && !hasImportantProp(css, "border-radius")))
        }
        val pad = if (cardModSurfaceOnly) null else mod.paddingInsets ?: mod.paddingDp?.let { dev.glassworks.engine.vitro.theme.EdgeInsetsDp(it, it, it, it) }
        if (pad != null) {
            if (basePadding == null) {
                // The CSS padding, not the view's (which adds the border inset; setPadding would add it again).
                basePadding = cssPadding?.copyOf() ?: intArrayOf(0, 0, 0, 0)
                // The padding clearDefaultInnerPadding takes from a sole child, to give back with the outer one.
                baseChildPadding = (getChildAt(0) as? android.view.ViewGroup)?.takeIf { childCount == 1 }
                    ?.let { intArrayOf(it.paddingLeft, it.paddingTop, it.paddingRight, it.paddingBottom) }
            }
            setPadding(ctx.px(pad.left), ctx.px(pad.top), ctx.px(pad.right), ctx.px(pad.bottom))
            clearDefaultInnerPadding()
        } else {
            basePadding?.let { setPadding(it[0], it[1], it[2], it[3]) }
            baseChildPadding?.let { p ->
                (getChildAt(0) as? android.view.ViewGroup)?.takeIf { childCount == 1 }?.setPadding(p[0], p[1], p[2], p[3])
            }
            basePadding = null
            baseChildPadding = null
        }
        when {
            cardModSurfaceOnly -> {}
            mod.opacity != null -> alpha = mod.opacity.coerceIn(0f, 1f)
            // The template dropped its `opacity`: back to the theme's card opacity, or opaque.
            previous.opacity != null || opacityChanged -> alpha = theme.cardMod.opacity?.coerceIn(0f, 1f) ?: 1f
        }
        if (seamless) applySeamlessSurface(mod)
        if (borderless) dropBorder()
        // A templated style re-renders here: when it stops setting `box-shadow`, the theme's shadow comes back.
        updateShadow(theme, mod)
        if (oldReach != null && shadowReachPx > oldReach) hiddenByPagers?.forEach { it.invalidate() }
        sharedSinceStyled = false
        styledBackground = background
        onCardModApplied(mod)
        // A card with no surface of its own drops it here.
        if (background == null) styledBackground = null
    }

    /** The surface as [applyStyleCss] left it. */
    private var styledBackground: android.graphics.drawable.Drawable? = null

    /** A stack took part of the surface ([makeSeamless], [makeBorderless]) since then. */
    private var sharedSinceStyled = false

    /** Hook for a card that places things by its title's font, which a template changed. */
    protected open fun onTitleFont() {}

    /** Hook for cards that inherit typography or layout cues (such as `font-size`) from `card_mod`. */
    protected open fun onCardModApplied(mod: CardModStyle) {}

    /**
     * Clears the card's default internal padding when `card_mod` supplies an explicit `padding:` so `padding: 0`
     * truly removes padding and `padding: Npx` replaces rather than doubles it. Subclasses with deeper padded
     * containers (such as [dev.glassworks.engine.vitro.cards.StackInCardView]) override this.
     */
    protected open fun clearDefaultInnerPadding() {
        if (childCount == 1) (getChildAt(0) as? android.view.ViewGroup)?.setPadding(0, 0, 0, 0)
    }

    /** Wires HA's `hold_action` on this card ([ActionGestures]). */
    fun bindHoldAction(action: ActionConfig, entityId: String?) {
        bindHoldAction(ctx, action, entityId)
    }

    /** Wires HA's `double_tap_action` on this card ([ActionGestures]); null takes it away. */
    fun bindDoubleTapAction(action: ActionConfig?, entityId: String?) {
        bindDoubleTapAction(ctx, action, entityId)
    }

    protected fun observe(entityId: String, onState: (EntityState?) -> Unit) = observe(entityId, { false }, onState)

    /**
     * [observe], where [numbersWait] says that all [onState] does with a sensor's new number is show it: it may wait
     * ([StateDraws]). Asked for each change, on the store's thread.
     */
    protected fun observe(entityId: String, numbersWait: () -> Boolean, onState: (EntityState?) -> Unit) {
        // Subscribed before the first read, so a change between the two isn't missed; each render reads the store
        // then, not the value a dispatch carried, so dispatches posted out of order never leave an older one on screen.
        // A change queues the card's render pass ([requestRender]): every change before it runs renders once.
        lateinit var sub: Subscription
        fun draw() {
            val s = ctx.store[entityId]
            sub.drawn = s
            // Its first state is no change anyone saw: it shows at once ([HaMotion.settled]).
            if (loadingSlot != null) HaMotion.settled { onState(s) } else onState(s)
            loadingSlot?.updated(entityId)
        }
        sub = Subscription(
            subscribe = { ctx.store.subscribe(entityId) { s -> requestRender(sub, mayWait = StateDraws.mayWait(sub.drawn, s) && numbersWait()) } },
            renewable = !isAttachedToWindow,
            catchUp = { rendersRun++; guarded("update") { draw() } },
        )
        add(sub)
        guarded("update") { draw() }
    }

    /**
     * [observe] for a card that reads many of the store's entities (a summary counting every light): [onChange] runs
     * after any change to an entity [concerns], through the same queue, so a hidden or culled card waits and catches
     * up once as it shows, and a burst of changes renders once. The card draws its first state itself.
     */
    protected fun observeAny(concerns: (String) -> Boolean, onChange: () -> Unit) {
        lateinit var sub: Subscription
        sub = Subscription(
            subscribe = { ctx.store.subscribeAny { changed -> if (changed.any(concerns)) requestRender(sub) } },
            renewable = !isAttachedToWindow,
            catchUp = { rendersRun++; guarded("update") { onChange() } },
        )
        add(sub)
    }

    /**
     * [s]'s entity changed (any thread): its render is queued, and the card posts one pass for everything queued
     * before it runs. Hidden in a cached view, nothing is posted: the render waits for the view to show. [mayWait]: the
     * pass may be drawn with other cards' ([StateDraws]); one change that may not wait takes the whole pass along.
     */
    private fun requestRender(s: Subscription, mayWait: Boolean = false) {
        synchronized(renderLock) {
            if (viewHidden) {
                s.stale = true
                return
            }
            if (!s.queued) {
                s.queued = true
                renderQueue += s
            }
            if (renderPosted && (mayWait || !renderWaits)) return
            renderPosted = true
            renderWaits = mayWait
        }
        ctx.session.stateDraws.draw(renderQueued, mayWait)
    }

    private fun renderQueued() {
        val batch = synchronized(renderLock) {
            renderPosted = false
            val out = renderQueue.toList()
            renderQueue.clear()
            out.forEach { it.queued = false }
            // Hidden since they were queued: they render when the view shows.
            if (viewHidden) out.forEach { it.stale = true }
            if (viewHidden) emptyList() else out
        }
        // One that ended since (the card left the window) catches up when it comes back, not now.
        for (s in batch) if (s.handle != null) s.catchUp?.invoke()
    }

    /**
     * The cached view this card sits in was hidden (true) or shown again (false), by [VitroView]: HA renders only the
     * view on screen, so a hidden view's cards stop rendering live changes, and catch up with the current state as the
     * view shows, before it draws. The subscriptions stay, so nothing is asked of HA again. Main thread.
     */
    internal fun setViewHidden(hidden: Boolean) {
        hiddenByView = hidden
        if (hidden) waitedOutOfSight = false // also for a card that already waits, which applyHidden leaves alone
        applyHidden()
    }

    /** [setViewHidden]'s own state, apart from [culled] and [hiddenByPagers]. Main thread. */
    internal var hiddenByView = false; private set
    private var hiddenByPagers: MutableSet<View>? = null
    private var wasPaused = false

    internal fun setPagerHidden(pager: View, hidden: Boolean) {
        val set = hiddenByPagers
        val changed = if (hidden) (set ?: HashSet<View>(2).also { hiddenByPagers = it }).add(pager) else set?.remove(pager) == true
        if (changed) { if (set != null && set.isEmpty()) hiddenByPagers = null; applyHidden() }
    }

    /** True while outside the column's draw band ([ViewportCull]): live changes wait and catch up before drawing again. */
    internal var culled = false
        private set

    internal fun setCulled(culled: Boolean) { if (this.culled != culled) { this.culled = culled; applyHidden() } }

    /** True while timers, animations and caches wait: hidden view ([setViewHidden]), scrolled off ([culled]), or off-slide ([setPagerHidden]). */
    internal val paused: Boolean get() = hiddenByView || culled || hiddenByPagers != null

    /** True when the card waits only because it is scrolled or laid out off-screen, not because its view or screen hid ([Attention]). */
    protected var waitedOutOfSight = false
        private set

    /** Called when [paused] flips: cards stop timers/animations/caches while paused and catch up on resume before drawing. */
    protected open fun onPausedChanged(paused: Boolean) {}

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        room?.visibilityChanged()
    }

    private fun applyHidden() {
        // Off-slide cards still apply live content updates so SwipeCard keeps its tallest-slide height; only timers/caches pause.
        val hold = hiddenByView || culled
        if (viewHidden != hold) {
            val due = synchronized(renderLock) {
                viewHidden = hold
                if (hold) emptyList() else subscriptions.filter { it.stale }.onEach { it.stale = false }
            }
            if (due.isNotEmpty()) HaMotion.settled { for (s in due) if (s.handle != null) s.catchUp?.invoke() }
        }
        val now = paused
        if (wasPaused == now) return
        wasPaused = now
        if (!now) TimestampText.resume(this)
        if (now) waitedOutOfSight = !hiddenByView
        room?.visibilityChanged()
        onPausedChanged(now)
    }

    /**
     * A subscription [subscribe] makes (a template, a store-wide listener) and whose handle ends it. Made now, ended
     * on detach, and made again when the card comes back (set up before it was attached, like [observe]).
     */
    protected fun renewing(subscribe: () -> (() -> Unit)) {
        add(Subscription(subscribe, renewable = !isAttachedToWindow, catchUp = null))
    }

    /** A handle ended on detach and never made again (the card renews it itself, if at all). */
    protected fun track(unsub: () -> Unit) {
        subscriptions += Subscription({ unsub }, renewable = false, catchUp = null).also { it.handle = unsub }
    }

    private fun add(s: Subscription) {
        s.handle = s.subscribe()
        subscriptions += s
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        IslandSpill.treeChanged()
        room?.count()
        // A card that comes into a stack later, with a shadow from before it was in it: the stack's layer would cut that.
        if ((drawsShadow || elevation > 0f) && generateSequence(parent) { it.parent }.any { it is View && it.layerType == LAYER_TYPE_HARDWARE }) layerHostSpillChanged()
        if (!subscriptionsDropped) return
        subscriptionsDropped = false
        // A cached card back on screen: what it subscribed to in its setup follows again, from the current state.
        // Snapshot first: a catchUp callback may add or alter subscriptions while iterating.
        for (s in subscriptions.toList()) {
            s.handle = s.subscribe()
            s.catchUp?.invoke()
        }
    }

    /**
     * The card is dropped without a detach (it was never attached: [releaseBuildListeners]): what it subscribed to in
     * its setup ends, as a detach would end it. Set [renew] to false when a different card takes over this slot.
     */
    internal fun endSubscriptions(renew: Boolean = true) {
        subscriptions.forEach { s -> s.handle?.let { runCatching { it() } }; s.handle = null }
        subscriptions.removeAll { !renew || !it.renewable }
        subscriptionsDropped = true
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        IslandSpill.treeChanged()
        // While what holds it can still be told: taken out of a stack that keeps its size, nothing else gives that its layer back.
        movesNow = false
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        endSubscriptions()
        // The next attach catches every one of them up.
        synchronized(renderLock) { subscriptions.forEach { it.stale = false } }
    }

    companion object {
        /** No border on any side (left, top, right, bottom). Never written. */
        private val NO_BORDER = IntArray(4)

        /** hui-error-card's height: 16 px padding above and below a 24 px icon. */
        const val ERROR_CARD_MIN_DP = 56f

        /**
         * A CSS border [width] (CSS px) in device px at [density], as GeckoView, the engine HA runs in on a panel, lays
         * it out: floored to whole device px before layout, and never under 1 px while there is a border
         * (`NS_ROUND_BORDER_TO_PIXELS`, in app units: 60 per CSS px, `60 / density` per device px). A 1 px border at
         * 1.5 is 1 device px on both sides, so the content starts 1 px in and the card is 2 px taller than it. Chrome
         * keeps it at 1.5 instead and snaps the content's edges (2 px before it, 1 after).
         */
        fun borderPx(width: Float, density: Float): Int {
            val au = Math.round(width * 60f)
            if (au <= 0) return 0
            val perPx = Math.round(60f / density).coerceAtLeast(1)
            return (au / perPx).coerceAtLeast(1)
        }

        /** Computes a soft tinted pill/circle color (e.g. 20% alpha of active domain color). */
        fun withAlpha(color: Int, alphaFraction: Float): Int {
            val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }
    }
}
