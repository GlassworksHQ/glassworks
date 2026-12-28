/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.Typed
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.span
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx

/**
 * Native More-Info dialog matching Home Assistant's `ha-more-info-dialog` (frontend 20261125.1): `ha-adaptive-dialog`'s
 * centred dialog when the window is wider than 870 and taller than 500 CSS px (580 px wide, 40 px from the top), else
 * its bottom sheet (the window's width, as tall as the window less 48 px), over a themed scrim, on the dialog
 * surface of the user's theme (the view's theme never reaches HA's dialogs). Its header names the entity on two lines,
 * area and device over the entity's own name (#885). Each domain gets HA's own controls (the big vertical brightness
 * and toggle pills, cover buttons, climate stepper, option lists, media transport); a sensor gets HA's state row and
 * history ([MoreInfoHistoryView]: statistics or the state history, and "Show more"), the History tab of the others
 * the same history. Raw attributes are never printed.
 */
class MoreInfoSheet(private val ctx: VitroCardContext, private val onDismiss: () -> Unit) : MoreInfoGuardFrame(ctx.context) {
    /** The theme the sheet draws in: the user's, not the view's (HA's dialog sits outside the view). Internal for tests. */
    internal val theme: ResolvedTheme = ctx.theme

    /** Window viewport size in CSS dp: actual window bounds first (matches CSS vw/vh in multi-window frames), else display metrics. */
    private var viewportDp = viewportDp(ctx.context, ctx.dp)

    // Seed before layout. GeckoView's vh then follows the page offer, including in split windows.
    private var controlHeightDp = ctx.context.resources.displayHeightPx / ctx.dp

    // ha-adaptive-dialog chooses once. More Info omits allow-mode-change, so a sheet stays a sheet.
    private val wide = viewportDp.first > SHEET_MAX_WIDTH_DP && viewportDp.second > SHEET_MAX_HEIGHT_DP

    // ha-dialog.ts: a standard dialog fills a small window, with no radius or top margin.
    private val smallWindow get() = viewportDp.first <= 450f || viewportDp.second <= 500f
    private val fillWindow get() = wide && smallWindow

    /** HA's `ha-dialog-header`: 8 px side padding when `(min-width: 450px) and (min-height: 500px)`, else 4 px. */
    private val wideHeader get() = viewportDp.first >= 450f && viewportDp.second >= 500f

    /**
     * Compact landscape wall panels (the S1 Plus at 1440×720 is 480 dp tall): the pills, wheel and dial shrink
     * and the gaps tighten so the header, the control and its dock fit without scrolling.
     */
    private val compact get() = viewportDp.second < COMPACT_HEIGHT_DP
    private val pillW get() = if (compact) 116f else 132f
    private val pillH get() = if (compact) 196f else 276f
    private val wheelDp get() = if (compact) 196f else 248f
    private val dialDp get() = if (compact) 204f else 260f
    private val controlGap get() = if (compact) 10f else 24f
    private val dockGap get() = if (compact) 10f else 20f
    private val dialGap get() = if (compact) 6f else 12f
    private val panel = DialogSurface(ctx.context, wide, ctx.dp) { child?.footer != null }
    private val header = MoreInfoSheetHeader(
        ctx = ctx,
        wideHeader = wideHeader,
        isShowingHistory = { showingHistory },
        onClose = {
            when {
                child != null -> closeChild()
                showingHistory -> closeHistory()
                parents.isNotEmpty() -> onParent?.invoke()
                else -> dismiss()
            }
        },
        onHistory = { if (!showingHistory) openHistory() },
    )
    internal val actions = MoreInfoActions(ctx, header, { inFrontend.takeIf { trace == null } }, ::dismiss) { entityId?.let { MoreInfoDetails.open(host, it) } }

    /** The sheet's surface: what a screenshot compares with HA's dialog (the parity harness, #885). */
    internal val surface: View get() = panel
    internal val headerChromeView: View get() = header.bar
    internal val footerChromeView: View? get() = footerSlot.takeIf { it.visibility == VISIBLE && it.height > 0 }
    internal val historyTabButton: View get() = header.historyButton
    internal val isShowingHistory: Boolean get() = showingHistory
    private val footerSlot = FrameLayout(ctx.context).apply { visibility = GONE }
    private val body = MoreInfoBody(ctx).apply { insets(24f, if (compact) 4f else 8f, if (compact) 12f else 24f) }

    /**
     * What Clarity's native harness times (VitroClarity): the open animation's start and end, the history graph's data,
     * the close animation's end. Null outside a Clarity run. Main thread.
     */
    internal interface Trace {
        /** The sheet's first frame: its enter animation ([durationMs]) starts. [wide]: the centred dialog. */
        fun entered(wide: Boolean, durationMs: Long)

        /** The enter animation finished. */
        fun shown()

        /** The history graph [chart] got its data. */
        fun graph(chart: View)

        /** The exit animation finished. */
        fun closed()
    }

    internal var trace: Trace? = null

    private var entityId: String? = null
    private var unsub: (() -> Unit)? = null
    private var stateGeneration = 0L
    /** Stops following the signed-in user ([VitroCardContext.watchToken]), which the breadcrumb's weight reads. */
    private var unwatchUser: (() -> Unit)? = null
    private val follows = MoreInfoFollows(ctx)
    private var updater: ((EntityState?) -> Unit)? = null
    private val releasers = ArrayList<() -> Unit>()
    private var showingHistory = false
    /** Mirrors [MoreInfoSheetHeader.breadcrumbWeight] for existing reflection tests ([MoreInfoUpdateTest]). */
    private var breadcrumbWeight = Inter.REGULAR

    /** The child view in the dialog's place ([showChild]), or null for the dialog itself. */
    private var child: MoreInfoChild? = null
    private var dismissed = false

    /** Closed, or closing: its exit may still be running (VitroView tidies one a detach cut short). */
    val isDismissed: Boolean get() = dismissed

    private val scrim = MoreInfoScrim(theme.vars, wide)
    private var scrimAnimator: ValueAnimator? = null
    private var enterListener: ViewTreeObserver.OnPreDrawListener? = null

    /**
     * Refreshes "X minutes ago" while the sheet is open. It waits while the sheet isn't shown (the screen off, HA's
     * frontend in front: [onVisibilityChanged]), and refreshes at once as it shows if it came due meanwhile.
     */
    private val clockTick: PausableTimer = PausableTimer(ctx.main) {
        val id = entityId
        if (id != null && !dismissed && guarded("update") { updater?.invoke(ctx.store[id]) }) clockTick.schedule(TIME_REFRESH_MS)
    }

    /** Whether the "X minutes ago" refresh is posted (tests: nothing is while the sheet isn't shown). */
    internal val clockTickPosted: Boolean get() = clockTick.isPosted

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        clockTick.setPaused(!isShown)
    }

    init {
        background = scrim
        isClickable = true
        setOnGuardedClick { dismiss() }
        // The scrim and the panel take taps only to close the sheet or keep it open: not controls for TalkBack or
        // keys, which close it with Close, Back or Escape as HA's dialog does.
        dev.glassworks.engine.vitro.ui.VitroAccess.notAControl(this)

        // The drawer moves on its own layer. Keep the shadow in the parent in sync, including a snap back.
        if (!wide) panel.animate().setUpdateListener { invalidate() }
        panel.orientation = LinearLayout.VERTICAL
        panel.isClickable = true // swallows taps so only the scrim dismisses
        dev.glassworks.engine.vitro.ui.VitroAccess.notAControl(panel)
        panel.style(theme, wide, (if (wide) DialogCorners.dialog(theme) else DialogCorners.sheet(theme)) * ctx.dp)
        panel.addView(header.bar, LinearLayout.LayoutParams(MATCH_PARENT, ctx.span(0f, MoreInfoSheetHeader.HEIGHT_DP)))

        val scroll = DialogBodyScroll(ctx, topThresholdDp = 24f).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        // A child view's sticky footer follows its content until it scrolls. The main dialog owns the full sheet.
        panel.addView(footerSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        addView(panel, panelParams())
    }

    private fun panelParams(): LayoutParams {
        if (panel.fullscreen) return LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP)
        if (!wide) return LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM)
        if (fillWindow) return LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.TOP)
        val width = minOf(ctx.px(DIALOG_WIDTH), (viewportDp.first * ctx.dp * 0.95f).toInt())
        return LayoutParams(width, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = ctx.span(0f, DIALOG_MARGIN / 2f)
        }
    }

    private var lastWidth = 0
    private var lastHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        // Ignore transient zero sizes. The first measure can offer the whole display in multi-window.
        if (!dismissed && width > 0 && height > 0 && (width != lastWidth || height != lastHeight)) {
            val w = width / ctx.dp
            val h = height / ctx.dp
            val first = lastWidth == 0
            // At open either the decor or the offer may still be full-display. Fit the panel
            // inside both. The 45vh controls use the actual page height independently.
            val panelWidth = if (first) minOf(w, viewportDp.first) else w
            val panelHeight = if (first) minOf(h, viewportDp.second) else h
            if (panelWidth != viewportDp.first || panelHeight != viewportDp.second || h != controlHeightDp) {
                controlHeightDp = h
                guarded("measure") { resizeViewport(panelWidth, panelHeight) }
            }
            lastWidth = width
            lastHeight = height
        }
        val top = if (!wide) SHEET_TOP else if (fillWindow) 0f else DIALOG_MARGIN / 2f
        val end = top + MoreInfoSheetHeader.HEIGHT_DP
        header.bar.layoutParams.height = ctx.span(top, end)
        body.startAt(if (panel.fullscreen) 0f else end)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun resizeViewport(w: Float, h: Float) {
        if (w != viewportDp.first || h != viewportDp.second) {
            val filled = fillWindow
            val wasCompact = compact
            viewportDp = w to h
            header.resize(wideHeader)
            if (!wide && lastWidth > 0) resetSheetMotion()
            if (filled != fillWindow) panel.style(theme, wide, if (fillWindow) 0f else DialogCorners.dialog(theme) * ctx.dp)
            if (wide) panel.layoutParams = panelParams()
            (body.getChildAt(0) as? CameraViewport)?.resize()
            logbookView?.setHeightCap(!smallWindow)
            if (compact != wasCompact && controlPadding) pad(MoreInfoPadding.CONTROL)
        }
        resizers.forEach { it() }
    }

    /** Its entity's state words, which its body and footer wait for (#1744), and the device parity run (#1723). */
    private val words = MoreInfoWords(ctx) { shown -> body.visibility = shown; if (footerSlot.childCount > 0) footerSlot.visibility = shown }
    internal val wordsPending: Boolean get() = words.pending

    /** Tests: runs once [show] has read the entity's state and built the body from it. */
    internal var afterBuildForTests: (() -> Unit)? = null

    /** [details]: on Home Assistant's details view of [entityId], from which Back leads to its dialog. */
    fun show(entityId: String, details: Boolean = false) {
        unsub?.invoke()
        this.entityId = entityId
        showingHistory = false
        leaveChild()
        showCloseHeader()
        actions.open(entityId)
        dismissed = false
        dismissReported = false
        // Followed before its state is read: a state that arrives or changes while the body is built is then told to
        // the sheet. Read first, it was never seen, and the sheet stayed on what it read, "Unknown" and no controls for
        // an entity its cards showed (#1701).
        // Unsubscribing cannot retract updates already posted by an earlier opening.
        val generation = ++stateGeneration
        unsub = ctx.store.subscribe(entityId) { s ->
            val seen = ctx.store.deliveredVersion(entityId)
            ctx.main.post {
                if (!dismissed && generation == stateGeneration) guarded("update") {
                    val (live, liveVersion) = ctx.store.stateWithVersion(entityId)
                    if (s !== live) binding?.onSuperseded(s, seen, liveVersion)
                    onState(entityId, live)
                }
            }
        }
        routed = ctx.store[entityId]?.let { !it.isUnavailable } == true
        words.open(entityId) // asked for now, in the tap's frame, not once the entity is followed
        showHistoryButton(entityId)
        if (details) MoreInfoDetails.open(host, entityId) else buildBody()
        afterBuildForTests?.invoke()
        // The user's record can arrive after the sheet opens (`auth/current_user` answers after the dashboard): the
        // breadcrumb's alignment and weight update then, rather than waiting for the entity's next state.
        unwatchUser?.invoke()
        unwatchUser = ctx.watchToken {
            ctx.main.post {
                if (!dismissed) guarded("update") {
                    actions.refresh()
                    breadcrumbWeight = header.breadcrumbWeight
                }
            }
        }
        follows.open(entityId, parents)
        clockTick.schedule(TIME_REFRESH_MS)

        playEnter()
        // A keyboard lands in the sheet, as in HA's dialog, and TalkBack announces it by the entity's name.
        header.closeButton.requestFocus()
    }

    /** `_shouldShowHistory`: a dialog of its own, and HA's history or its logbook (the tab shows either). */
    private fun showHistoryButton(id: String) {
        if (showingHistory || child != null) {
            header.setHistoryVisible(false)
            return
        }
        val tab = historyLoaded() || HaLogbook.shows(id, ctx.store[id], ctx.haConfig())
        header.setHistoryVisible(MoreInfoPresenters.forDomain(id.substringBefore('.')).hasHistoryTab && tab)
    }

    /**
     * Whether the dialog was chosen with the entity's state. VitroView decides between the sheet and HA's dialog
     * ([MoreInfoRoute.handOff]) when More Info opens; an entity outside the dashboard's has no state yet then.
     */
    private var routed = false
    private var controlShape: MoreInfoControlShape? = null
    private var builtStateless = false // built with no state: its first, unknown too, builds it again (for its Activity)

    /**
     * The first state and newly reported features can change the route even while the entity is unavailable.
     * Keep mounted controls during an outage, then rebuild if the available shape changed (#1711).
     */
    private fun onState(id: String, s: EntityState?) {
        actions.refresh()
        // A child view stays as it is (its own view of the entity); only the header's name follows.
        if (child != null) return run { updater?.invoke(s) }
        if (s != null && !showingHistory) {
            val shape = MoreInfoControlShape.of(id.substringBefore('.'), s)
            val rebuild = builtStateless || (!s.isUnavailable && (!routed || shape != controlShape))
            if ((rebuild || shape.features != controlShape?.features) && handOffControls(id, s)) return
            if (rebuild) {
                routed = !s.isUnavailable
                showHistoryButton(id)
                buildBody()
                return
            }
        }
        if (!routed && s != null) showHistoryButton(id)
        updater?.invoke(s)
    }

    /** Back leaves History or a child view; Escape leaves a child view, else closes the sheet, as HA's dialog does. */
    override fun dispatchGuardedKey(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK || event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !dismissed) {
                when {
                    exitCameraFullscreen() -> Unit
                    child != null -> closeChild()
                    showingHistory && event.keyCode == android.view.KeyEvent.KEYCODE_BACK -> closeHistory()
                    else -> dismiss()
                }
            }
            return true
        }
        return super.dispatchGuardedKey(event)
    }

    /**
     * HA 2026's `ha-dialog` / `ha-bottom-sheet` entrance. Narrow: the sheet slides up from its own height over
     * 300 ms while the scrim fades in. Wide: the card scales 0.94 → 1 and fades in over 200 ms.
     */
    private fun playEnter() {
        cancelMotion()
        panel.alpha = 1f
        panel.scaleX = 1f
        panel.scaleY = 1f
        panel.translationY = 0f
        scrim.progress = 0
        val duration = scrim.durationMs
        if (wide) {
            panel.alpha = 0f
            panel.scaleX = ENTER_SCALE
            panel.scaleY = ENTER_SCALE
        } else {
            panel.translationY = SHEET_FALLBACK_DP * ctx.dp
        }
        // Wait for the first layout so the sheet starts exactly one sheet-height below its resting place.
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                panel.viewTreeObserver.removeOnPreDrawListener(this)
                if (enterListener === this) enterListener = null
                if (dismissed) return true
                if (!wide && panel.height > 0) panel.translationY = panel.height.toFloat()
                // On a hardware layer while it runs: the panel's content is recorded once and each frame only moves
                // (or fades) the layer, rather than drawing the whole sheet again over the dashboard's live cameras.
                // The layer goes when the entrance ends.
                val anim = panel.animate().setDuration(duration).setInterpolator(scrim.enter).withLayer()
                if (wide) anim.alpha(1f).scaleX(1f).scaleY(1f) else anim.translationY(0f)
                trace?.let { t ->
                    // As the sheet runs it: Android's "Animator duration scale" (0 with "Remove animations").
                    t.entered(wide, (duration * AnimatorScale.reader(context)).toLong())
                    anim.withEndAction { t.shown() }
                }
                anim.start()
                fadeScrim(255)
                return true
            }
        }
        enterListener = listener
        panel.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun fadeScrim(to: Int, onEnd: (() -> Unit)? = null) {
        scrimAnimator?.cancel()
        scrimAnimator = ValueAnimator.ofInt(scrim.progress, to).apply {
            duration = scrim.durationMs
            interpolator = if (to == 0) scrim.exit else scrim.enter
            addUpdateListener { scrim.progress = it.animatedValue as Int }
            if (onEnd != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) onEnd() }
                })
            }
            start()
        }
    }

    /**
     * Slide down (narrow) or fade and shrink (wide) with the scrim. Off screen, close immediately.
     */
    fun dismiss() {
        if (dismissed) return
        dismissed = true
        release()
        if (!isAttachedToWindow) {
            cancelMotion()
            trace?.closed()
            reportDismissed()
            return
        }
        cancelMotion()
        val anim = panel.animate().setDuration(scrim.durationMs).setInterpolator(scrim.exit)
        if (wide) {
            anim.alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE)
        } else {
            anim.translationY(panel.height.toFloat().coerceAtLeast(EXIT_MIN_DP * ctx.dp)).alpha(0f)
        }
        anim.start()
        fadeScrim(0) {
            trace?.closed()
            // The host may already have removed us (and opened another sheet): only report while still attached.
            if (isAttachedToWindow) reportDismissed()
        }
    }

    /** The host was told the sheet closed ([onDismiss]): once per [show]. */
    private var dismissReported = false

    private fun reportDismissed() {
        if (dismissReported) return
        dismissReported = true
        onDismiss()
    }

    /** It threw ([MoreInfoGuardFrame]): closed at once, its exit cut short, the host told. */
    override fun closeAfterFailure() {
        dismissed = true
        cancelMotion()
        release()
        trace?.closed()
        reportDismissed()
    }

    private var activeTouch = false
    private var pendingFontRebuild = false
    private var rebuildingForFonts = false
    private var scrollRestore: MoreInfoScrollRestore? = null
    private val fontRebuildTask = Runnable { runFontRebuild() }

    /** Defers font-driven rebuilds until an active finger gesture finishes (#3493). */
    override fun dispatchGuardedTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouch = true
                scrollRestore?.cancel()
                scrollRestore = null
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> activeTouch = false
        }
        val handled = super.dispatchGuardedTouch(ev)
        if (!activeTouch && pendingFontRebuild) {
            pendingFontRebuild = false
            scheduleFontRebuild()
        }
        return handled
    }

    /** Swallows touches while the sheet is closing so nothing under the fading panel reacts; takes a sheet's drag. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        dismissed || (!panel.fullscreen && !wide && drag.trackSwipe(ev)) || super.onInterceptTouchEvent(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = when {
        dismissed -> true
        swipeDragging -> {
            drag.trackSwipe(event)
            invalidate()
            true
        }
        else -> super.onTouchEvent(event)
    }

    // ---- ha-bottom-sheet's drag to close (the bottom sheet only; HA's centred dialog has none) ----

    private val drag = SheetDrag(this, panel, ctx.dp, ::dismiss)
    internal val swipeDragging get() = drag.swipeDragging

    /** A drag or snap-back belongs to the old viewport. A late release must not dismiss the resized sheet. */
    private fun resetSheetMotion() {
        cancelMotion()
        drag.reset()
        panel.translationY = 0f
        panel.alpha = 1f
        panel.scaleX = 1f
        panel.scaleY = 1f
        scrim.progress = 255
    }

    private fun cancelMotion() {
        enterListener?.let { panel.viewTreeObserver.removeOnPreDrawListener(it) }
        enterListener = null
        panel.animate().cancel()
        scrimAnimator?.cancel()
        scrimAnimator = null
    }

    /** HA's shadow under the centred dialog (`--ha-box-shadow-l`), drawn behind it ([DialogShadow]). */
    private val dialogShadow by lazy { DialogShadow(theme.dark, ctx.dp, DialogCorners.dialog(theme) * ctx.dp, dialogSurface(theme, wide)) }

    private val drawerShadow = if (wide) null else DrawerShadow(theme.dark, ctx.dp)

    override fun dispatchDraw(canvas: Canvas) {
        drawerShadow?.draw(canvas, panel)
        if (wide && !fillWindow) dialogShadow.draw(canvas, panel)
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        cancelMotion()
        release()
        super.onDetachedFromWindow()
    }

    /** HA's tab / mode cross-fade: the incoming view fades 0 → 1 over 150 ms (standard ease) on screen. */
    private fun fadeIn(v: View) {
        v.animate().cancel()
        if (!v.isAttachedToWindow) {
            v.alpha = 1f
            return
        }
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(CROSS_FADE_MS).setInterpolator(HaMotion.standard()).start()
    }

    private fun release() {
        ctx.main.removeCallbacks(fontRebuildTask)
        pendingFontRebuild = false
        scrollRestore?.cancel()
        scrollRestore = null
        actions.close()
        HaSelectMenuBox.closeOptionsUnder(this)
        leaveCamera = null
        clockTick.cancel()
        words.release()
        unsub?.invoke()
        unsub = null
        unwatchUser?.invoke()
        unwatchUser = null
        follows.close()
        releaseBody()
    }

    private val resizers = mutableListOf<() -> Unit>()
    private var controlPadding = false

    private fun releaseBody() {
        resizers.clear()
        controlPadding = false
        releasers.forEach { runCatching { it() } }
        releasers.clear()
    }

    /** The body's padding for [padding] (the History tab has its own). */
    private fun pad(padding: MoreInfoPadding) {
        controlPadding = padding == MoreInfoPadding.CONTROL
        when (padding) {
            MoreInfoPadding.CAMERA -> body.insets(0f, 0f, 0f)
            MoreInfoPadding.UPDATE -> body.insets(0f, 24f, 0f)
            MoreInfoPadding.CONTENT -> body.insets(24f, 24f, 24f)
            MoreInfoPadding.SENSOR -> body.insets(0f, 24f, 24f)
            MoreInfoPadding.CONTROL -> body.insets(24f, if (compact) 4f else 8f, if (compact) 12f else 24f)
        }
    }

    /**
     * Re-reads web fonts for the header and active view when a late font arrives while open (#3493).
     * Batches bursts (e.g. Google Fonts subsets) on [ctx.main] and defers while a finger is down.
     */
    internal fun rebuildForFonts() {
        if (dismissed || entityId == null || panel.fullscreen) return
        if (activeTouch) {
            pendingFontRebuild = true
            return
        }
        scheduleFontRebuild()
    }

    private fun scheduleFontRebuild() {
        if (dismissed || entityId == null || panel.fullscreen) return
        ctx.main.removeCallbacks(fontRebuildTask)
        ctx.main.postDelayed(fontRebuildTask, FONT_REBUILD_BATCH_MS)
    }

    private fun runFontRebuild() {
        val id = entityId ?: return
        if (dismissed || panel.fullscreen) return
        if (activeTouch) {
            pendingFontRebuild = true
            return
        }
        guarded("build") {
            header.refreshFonts()
            // Live camera streams/Talk and open History/Activity views refresh text in place without re-fetching or restarting streams.
            if (child == null && (showingHistory || historyView != null || logbookView != null || id.startsWith("camera."))) {
                refreshMoreInfoFontsInPlace(ctx, body)
                return@guarded
            }
            val sv = body.parent as? ScrollView
            val y = sv?.scrollY ?: 0
            scrollRestore?.cancel()
            scrollRestore = null
            rebuildingForFonts = true
            try {
                val currentChild = child
                if (currentChild != null) {
                    currentChild.rebuild?.invoke() ?: refreshMoreInfoFontsInPlace(ctx, body)
                } else {
                    val inputs = collectMoreInfoEditTexts(body)
                    val saved = if (inputs.isNotEmpty()) Typed.of(inputs, unsent = inputs.any { it.length() > 0 }) else null
                    buildBody()
                    if (saved != null) {
                        val rebuilt = collectMoreInfoEditTexts(body)
                        if (rebuilt.size == inputs.size) saved.putIn(rebuilt) { et, text -> et.setText(text) }
                    }
                }
            } finally {
                rebuildingForFonts = false
            }
            if (y > 0 && sv != null) {
                scrollRestore = MoreInfoScrollRestore(sv, body, y).also { it.start() }
            }
        }
    }

    private fun buildBody() {
        val id = entityId ?: return
        releaseBody()
        body.removeAllViews()
        fillHeight(false)
        val s = ctx.store[id].also { builtStateless = it == null }
        setTitle(id, s)
        header.resetHistoryIcon()
        val presenter = MoreInfoPresenters.forDomain(id.substringBefore('.'))
        footerSlot.removeAllViews()
        footerSlot.visibility = GONE
        // The History tab (8 px over, 24 under) and HA's default dialog (`.content`'s 24 px over and under) have their
        // own sides; HA's `.content` (24 px all round) goes around the controls drawn as HA's newer dialogs are; an
        // update's sides are its own (its state row and summary), and its sticky footer takes the bottom's place; every
        // other domain keeps its control layout's.
        if (presenter.padding != MoreInfoPadding.CAMERA || showingHistory) setDialogWidth(DIALOG_WIDTH)
        if (showingHistory) body.insets(0f, 8f, 24f)
        else pad(presenter.padding)
        val bound: MoreInfoBinding = if (showingHistory) {
            MoreInfoBinding(buildSensor(id, stateRow = false))
        } else {
            controlShape = MoreInfoControlShape.of(id.substringBefore('.'), s)
            withWarnings(ctx, body, id, withMembersSection(ctx, body, id, follows, presenter.mount(host, id, s)) { members = it })
        }
        binding = bound
        releasers += {
            bound.release()
            if (binding === bound) binding = null
        }
        updater = { st ->
            words.beforeBind()
            setTitle(id, st)
            bound.bind(st)
            words.afterBind()
        }
        updater?.invoke(s)
    }

    /** The dialog showing ([buildBody]), for [reconnected]. */
    private var binding: MoreInfoBinding? = null

    /** The members section under the dialog's control ([withMembersSection]), while the info view shows. */
    private var members: MoreInfoMembersView? = null

    private var leaveCamera: (() -> Unit)? = null

    internal fun exitCameraFullscreen(): Boolean {
        val leave = leaveCamera ?: return false
        leave()
        return true
    }

    private var exactWidthPx = 0f
    private fun setDialogWidth(widthDp: Float) {
        if (!wide || fillWindow) return
        exactWidthPx = minOf(widthDp * ctx.dp, viewportDp.first * ctx.dp * 0.95f)
        val width = minOf(centeredWidthPx(ctx.px(viewportDp.first), widthDp * ctx.dp), (viewportDp.first * ctx.dp * 0.95f).toInt())
        val lp = panel.layoutParams
        if (lp.width != width) {
            lp.width = width
            panel.layoutParams = lp
        }
    }

    /** What the sheet gives a [MoreInfoPresenter]. */
    private inner class SheetHost : MoreInfoHost {
        override fun cameraFullscreen(exit: (() -> Unit)?) {
            val full = exit != null
            leaveCamera = exit
            panel.fullscreen = full
            panel.clipToOutline = !full
            header.bar.visibility = if (full) GONE else VISIBLE
            panel.layoutParams = panelParams()
        }

        override fun cameraBounds(aspect: Float, microphone: Boolean): Int {
            if (panel.fullscreen) return ctx.px(viewportDp.second) - (if (microphone) ctx.px(CameraTalkRow.HEIGHT_DP) else 0)
            // ha-more-info-dialog.ts: --video-max-height reserves the dialog margin, header and Talk row.
            val height = (viewportDp.second - DIALOG_MARGIN - MoreInfoSheetHeader.HEIGHT_DP -
                (if (microphone) CameraTalkRow.HEIGHT_DP else 0f)).coerceAtLeast(0f)
            setDialogWidth((height * aspect).coerceIn(DIALOG_WIDTH, 1920f))
            return ctx.px(height)
        }
        override val dialogWidthPx get() = if (!wide || fillWindow || panel.fullscreen) 0f else exactWidthPx
        override val dialogEndFraction get() = dialogWidthPx.let { if (it == 0f) 0f else ExactOrigin.fraction((viewportDp.first * ctx.dp + if (pageRtl()) -it else it) / 2.0) }
        override val bottomSheet get() = !wide

        val sheet: MoreInfoSheet get() = this@MoreInfoSheet
        override val ctx: VitroCardContext get() = this@MoreInfoSheet.ctx
        override val follows get() = this@MoreInfoSheet.follows
        override val controlHeightPx get() = Math.round((controlHeightDp * 0.45f).coerceIn(200f, 320f) * ctx.dp)
        override val contentWidthPx: Int get() {
            val width = if (wide && !fillWindow) panel.layoutParams.width else ctx.px(viewportDp.first)
            return (width - body.paddingLeft - body.paddingRight).coerceAtLeast(0)
        }
        override fun onResize(resize: () -> Unit) { resizers += resize }
        override val compact: Boolean get() = this@MoreInfoSheet.compact
        override val pillW: Float get() = this@MoreInfoSheet.pillW
        override val pillH: Float get() = this@MoreInfoSheet.pillH
        override val wheelDp: Float get() = this@MoreInfoSheet.wheelDp
        override val dialDp: Float get() = this@MoreInfoSheet.dialDp
        override val controlGap: Float get() = this@MoreInfoSheet.controlGap
        override val dockGap: Float get() = this@MoreInfoSheet.dockGap
        override val dialGap: Float get() = this@MoreInfoSheet.dialGap
        override val body: LinearLayout get() = this@MoreInfoSheet.body
        override val isDismissed: Boolean get() = dismissed
        override val trace: Trace? get() = this@MoreInfoSheet.trace

        override fun addCentered(v: View, topDp: Float, widthDp: Float?, heightDp: Float?) =
            this@MoreInfoSheet.addCentered(v, topDp, widthDp, heightDp)

        override fun addPill(v: View) = this@MoreInfoSheet.addPill(v)

        override fun fillHeight() = this@MoreInfoSheet.fillHeight()

        override fun setFooter(footer: View) {
            footerSlot.addView(footer, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            footerSlot.visibility = VISIBLE
        }

        override fun dismiss() = this@MoreInfoSheet.dismiss()

        override val canOpenFrontend: Boolean get() = this@MoreInfoSheet.inFrontend != null && trace == null

        override fun inFrontend(entityId: String, view: String, reason: String) {
            this@MoreInfoSheet.inFrontend?.invoke(entityId, view, reason)
        }

        override fun fadeIn(v: View) = this@MoreInfoSheet.fadeIn(v)

        override fun rebind() {
            val id = entityId ?: return
            updater?.invoke(this@MoreInfoSheet.ctx.store[id])
        }

        override fun optimisticToggle(id: String, domain: String, turnOn: Boolean) =
            this@MoreInfoSheet.optimisticToggle(id, domain, turnOn)

        override fun relativeTime(s: EntityState?): String = this@MoreInfoSheet.relativeTime(s)

        override fun historyLoaded(): Boolean = this@MoreInfoSheet.historyLoaded()

        override fun pad(padding: MoreInfoPadding) = this@MoreInfoSheet.pad(padding)

        override fun lightMainControl(mode: LightMode) {
            members?.mainControl = MoreInfoMembers.controlOf(mode)
        }

        override fun showChild(child: MoreInfoChild) = this@MoreInfoSheet.showChild(child)

        override fun closeChild() = this@MoreInfoSheet.closeChild()
    }

    /** [MoreInfoChild] in the dialog's place: HA's back arrow, the child's title and header action, no History. */
    private fun showChild(c: MoreInfoChild) {
        val id = entityId ?: return
        releaseBody()
        body.removeAllViews()
        fillHeight(false)
        child = c
        releasers += c.release
        body.insets(0f, 0f, 0f)
        body.addView(c.content, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        footerSlot.removeAllViews()
        footerSlot.visibility = GONE
        c.footer?.let { host.setFooter(it) }
        header.setAction(c.headerAction)
        showBackHeader()
        updater = { st -> words.beforeBind(); setTitle(id, st); c.bind(st); words.afterBind() }
        setTitle(id, ctx.store[id])
        if (!rebuildingForFonts) fadeIn(body)
    }

    /** Header bar for a sub-view (History tab or child view): HA's `ha-icon-button-prev` back chevron, no History (#2338). */
    private fun showBackHeader() = header.showBack(pageRtl(this))

    /** Header bar for the main dialog view: Close (`×`). */
    private fun showCloseHeader() = header.showClose(toParent = parents.isNotEmpty())

    /** `_parentEntityIds`: the dialogs this one was opened from, a group's before its member's; set before [show]. */
    var parents: List<String> = emptyList()
        set(value) { field = value; showCloseHeader() }

    /** The header's arrow, with [parents]: back to the last of them. Back and a swipe close the dialog, as in HA. */
    var onParent: (() -> Unit)? = null

    /** Switch to the History/Activity tab: HA's back arrow, History button hidden (#2338). */
    private fun openHistory() {
        if (showingHistory) return
        showingHistory = true
        showBackHeader()
        buildBody()
        fadeIn(body)
    }

    private fun handOffControls(id: String, state: EntityState?): Boolean {
        val handOff = inFrontend ?: return false
        if (trace != null) return false
        val talk = id.startsWith("camera.") && ctx.session.canTalk
        val reason = MoreInfoRoute.handOff(id, state, ctx.store, talk, ctx.haConfig) ?: return false
        handOff(id, "info", "More Info: $reason")
        return true
    }

    /** Back from the History/Activity tab to the main Controls view (#2338). */
    private fun closeHistory() {
        val id = entityId ?: return
        if (!showingHistory) return
        // A cover may have gained tilt while History was open. Route before buildBody records that shape.
        val state = ctx.store[id]
        if (state != null && handOffControls(id, state)) return
        showingHistory = false
        showCloseHeader()
        showHistoryButton(id)
        buildBody()
        fadeIn(body)
    }

    /** Back from a child view to the dialog, built again. */
    private fun closeChild() {
        val id = entityId ?: return
        // A dialog that opened on its details may be one Vitro doesn't draw.
        if (child == null || handOffControls(id, ctx.store[id]) || !leaveChild()) return
        showHistoryButton(id)
        buildBody()
        fadeIn(body)
    }

    /** The header as the dialog's own again; false when no child view was showing. */
    private fun leaveChild(): Boolean {
        if (child == null) return false
        child = null
        header.setAction(null)
        showCloseHeader()
        return true
    }

    private val host = SheetHost()

    /**
     * The domain views this sheet still builds itself, each as a [MoreInfoPresenter] over its build method, registered
     * in [MoreInfoPresenters]. Temporary: each moves to a file of its own, as [MoreInfoVacuumPresenter] is.
     */
    internal object Presenters {
        /** A presenter over one of the sheet's build methods; it mounts only on the sheet's own host. */
        private open class Adapter(
            final override val domains: Set<String>,
            final override val padding: MoreInfoPadding = MoreInfoPadding.CONTROL,
            final override val hasHistoryTab: Boolean = true,
            /** What of HA's dialog this view leaves out ([MoreInfoGaps]), after what every dialog of the sheet's does. */
            private val gap: (EntityState?) -> String? = { null },
            private val build: MoreInfoSheet.(id: String, domain: String, initial: EntityState?) -> (EntityState?) -> Unit,
        ) : MoreInfoPresenter {
            override fun handOff(entityId: String, state: EntityState?): String? = MoreInfoRoute.entityGap(state) ?: gap(state)

            final override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
                val sheet = (host as? SheetHost)?.sheet ?: error("${domains.first()}'s view is still MoreInfoSheet's own")
                return MoreInfoBinding(sheet.build(entityId, entityId.substringBefore('.'), initial))
            }
        }

        /**
         * more-info-humidifier (the target humidity dial) is HA's, which the route always hands off; the toggle is what
         * the sheet draws where nothing routes (no HA page to hand off to, or Clarity's run), without a History button.
         * An automation's dialog is [MoreInfoAutomationPresenter]'s.
         */
        val HA_DIALOG_TOGGLE: MoreInfoPresenter = object : Adapter(setOf("humidifier"), hasHistoryTab = false,
            build = { id, domain, _ -> buildToggle(id, domain) }) {
            override fun handOff(entityId: String, state: EntityState?): String? =
                MoreInfoRoute.haDialog(entityId.substringBefore('.'), state)
        }


        /**
         * The cover dialog before HA 2026.12 (2026.12's is [MoreInfoCoverView]): not registered, [MoreInfoCoverPresenter]
         * mounts it for an older release.
         */
        val COVER: MoreInfoPresenter = Adapter(setOf("cover")) { id, _, s -> buildCover(id, s) }


        /** Drawn from HA's own parts (the state header, the modes select) inside its 24 px `.content`. */
        val ALARM: MoreInfoPresenter = Adapter(setOf("alarm_control_panel"), MoreInfoPadding.CONTENT) { id, _, s -> buildAlarm(id, s) }

        /**
         * HA's default dialog with the domain's state row: a select's menu, a button's Press ([MoreInfoStateCard]). Its
         * own presenter, as these are dialogs the sheet draws.
         */
        val STATE_ROW: MoreInfoPresenter = Adapter(setOf("select", "input_select", "button", "input_button"),
            MoreInfoPadding.SENSOR, hasHistoryTab = false) { id, _, _ -> buildSensor(id, stateRow = true) }

        /** HA's default dialog for a domain without a presenter ([MoreInfoPresenters.fallback]); not registered. */
        val DEFAULT: MoreInfoPresenter = object : Adapter(emptySet(), MoreInfoPadding.SENSOR, hasHistoryTab = false,
            build = { id, _, _ -> buildSensor(id, stateRow = true) }) {
            override fun handOff(entityId: String, state: EntityState?): String? =
                MoreInfoRoute.handOff(entityId, state)
        }
    }

    private fun setTitle(id: String, s: EntityState?) {
        // TalkBack names the sheet by the whole name, as HA's dialog is labelled by its title.
        val full = header.setTitle(id, s, child?.title)
        breadcrumbWeight = header.breadcrumbWeight
        // The title last set is kept here: View's getter is API 28, and the setter runs only where it exists.
        if (full != paneTitle) {
            paneTitle = full
            panel.setPaneTitle(full)
        }
    }

    // ---- Domain views ----

    private fun buildToggle(id: String, domain: String): (EntityState?) -> Unit {
        val stateLabel = bigState()
        val timeLabel = timeLabel()
        addCentered(stateLabel)
        addCentered(timeLabel, topDp = 4f)
        controlsGap()
        val pill = VerticalTogglePillView(ctx.context, theme.activeColor(domain), theme.dark).apply {
            onToggle = { on -> optimisticToggle(id, domain, on) }
        }
        addPill(pill)
        host.onResize {
            pill.layoutParams = (pill.layoutParams as LinearLayout.LayoutParams).apply {
                width = ctx.px(pillW)
                height = ctx.px(pillH)
                topMargin = ctx.px(controlGap)
            }
        }
        controlsGap()
        return { s ->
            val on = s?.state == "on"
            stateLabel.text = when {
                s == null -> HaText.ui("state.default.unknown")
                else -> s.plainState()
            }
            pill.setOn(on)
            timeLabel.text = relativeTime(s)
        }
    }

    private fun buildCover(id: String, initial: EntityState?): (EntityState?) -> Unit {
        val stateLabel = bigState()
        val timeLabel = timeLabel()
        addCentered(stateLabel)
        addCentered(timeLabel, topDp = 4f)
        controlsGap()
        // HA's capabilities decide what the sheet offers: SET_POSITION the slider and presets, OPEN / CLOSE / STOP
        // their buttons. Without `supported_features` (older fixtures), the reported position and all three buttons.
        val features = (initial?.attributes?.get("supported_features") as? Number)?.toInt()
        val hasPosition = if (features != null) features and COVER_SET_POSITION != 0
        else initial?.attributes?.get("current_position") != null
        val actions = COVER_ACTIONS.filter { (_, service) -> features == null || features and (COVER_ACTION_BITS[service] ?: 0) != 0 }

        fun setPosition(value: Double) {
            val cur = ctx.store[id] ?: return
            if (dismissed || cur.state == "unavailable") return
            val pos = MoreInfoCoverView.jsNumber(value)
            val next = cur.copy(state = if (value > 0) "open" else "closed", attributes = cur.attributes + ("current_position" to pos))
            ctx.callOptimistic(next, "cover", "set_cover_position", JSONObject().put("entity_id", id).put("position", pos))
        }

        val buttons = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        actions.forEachIndexed { i, (icon, service) ->
            val b = roundedButton(icon) { ctx.callService("cover", service, JSONObject().put("entity_id", id), null) }
            b.contentDescription = service.substringBefore('_').replaceFirstChar { it.titlecase(Locale.ROOT) }
            // Compact: three buttons and two gaps fit the slider's height (3 x 56 + 2 x 12 <= 196).
            val buttonH = if (!hasPosition) 64f else if (compact) 56f else 80f
            buttons.addView(b, LinearLayout.LayoutParams(ctx.px(if (hasPosition) 132f else 96f), ctx.px(buttonH)).apply {
                if (i > 0) topMargin = ctx.px(12f)
            })
        }

        // `ha-state-control-cover-buttons` before 2026.12: each button `disabled` while the cover can't do that (#3651).
        fun bindButtons(s: EntityState?) = actions.forEachIndexed { i, (icon, service) ->
            val enabled = s != null && when (service) {
                "open_cover" -> CoverState.canOpen(s, modern = false)
                "close_cover" -> CoverState.canClose(s)
                else -> CoverLogic.canStop(s)
            }
            val button = buttons.getChildAt(i) as FrameLayout
            button.isEnabled = enabled
            (button.getChildAt(0) as MdiIconView).setIcon(icon, if (enabled) theme.primaryTextColor else theme.disabledTextColor)
        }

        if (!hasPosition) {
            // No position: HA shows the open / stop / close buttons alone, side by side.
            buttons.orientation = LinearLayout.HORIZONTAL
            for (i in 0 until buttons.childCount) {
                (buttons.getChildAt(i).layoutParams as LinearLayout.LayoutParams).apply {
                    topMargin = 0
                    if (i > 0) marginStart = ctx.px(12f)
                }
            }
            addCentered(buttons, topDp = 24f)
            controlsGap()
            return { s ->
                bindButtons(s)
                stateLabel.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
                timeLabel.text = relativeTime(s)
            }
        }

        val center = FrameLayout(ctx.context)
        val slider = VerticalCoverSliderView(ctx.context).apply {
            bubble = SliderBubble(ctx, this)
            // Named for TalkBack, as HA names the slider (the attribute it sets).
            contentDescription = HaText.ui("ui.card.cover.position")
            onChange = { pct -> stateLabel.text = VerticalCoverSliderView.stateText(pct) }
            onRelease = { pct -> setPosition(pct.toDouble()) }
        }
        center.addView(slider, LayoutParams(ctx.px(pillW), ctx.px(pillH), Gravity.CENTER))
        center.addView(buttons, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        body.addView(center, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(pillH)).apply { topMargin = ctx.px(controlGap) })

        // The mode switcher: the position slider, or the big buttons.
        val switcher = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = ctx.px(6f)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = 999f * ctx.dp
                setColor(if (theme.dark) DOCK_DARK else DOCK_LIGHT)
            }
        }
        val sliderIcon = MdiIconView(ctx.context)
        val buttonsIcon = MdiIconView(ctx.context)
        val sliderBtn = FrameLayout(ctx.context).apply {
            addView(sliderIcon, LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
            isClickable = true
            ripple(this)
            contentDescription = HaText.ui("ui.card.cover.position")
        }
        val buttonsBtn = FrameLayout(ctx.context).apply {
            addView(buttonsIcon, LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
            isClickable = true
            ripple(this)
            contentDescription = "Buttons"
        }
        var sliderShown: Boolean? = null
        fun showSlider(on: Boolean) {
            val changed = sliderShown != null && sliderShown != on
            sliderShown = on
            slider.visibility = if (on) VISIBLE else GONE
            buttons.visibility = if (on) GONE else VISIBLE
            if (changed) fadeIn(if (on) slider else buttons)
            listOf(Triple(sliderBtn, sliderIcon, on), Triple(buttonsBtn, buttonsIcon, !on)).forEach { (btn, icon, sel) ->
                btn.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (sel) selectedFill() else Color.TRANSPARENT)
                }
                icon.setIcon(if (btn === sliderBtn) "mdi:tune-vertical" else "mdi:swap-vertical",
                    if (sel) selectedIcon() else theme.primaryTextColor)
            }
        }
        sliderBtn.setOnGuardedClick { showSlider(true) }
        buttonsBtn.setOnGuardedClick { showSlider(false) }
        switcher.addView(sliderBtn, LinearLayout.LayoutParams(ctx.px(44f), ctx.px(44f)))
        switcher.addView(buttonsBtn, LinearLayout.LayoutParams(ctx.px(44f), ctx.px(44f)).apply { marginStart = ctx.px(4f) })
        showSlider(true)
        addCentered(switcher, topDp = dockGap)
        host.onResize {
            slider.layoutParams = LayoutParams(ctx.px(pillW), ctx.px(pillH), Gravity.CENTER)
            center.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(pillH)).apply { topMargin = ctx.px(controlGap) }
            switcher.layoutParams = (switcher.layoutParams as LinearLayout.LayoutParams).apply { topMargin = ctx.px(dockGap) }
            for (i in 0 until buttons.childCount) {
                val button = buttons.getChildAt(i)
                button.layoutParams = button.layoutParams.apply { height = ctx.px(if (compact) 56f else 80f) }
            }
        }
        // Nothing to switch to: a cover that only sets a position.
        if (actions.isEmpty()) switcher.visibility = GONE

        // HA 2026.11's ha-more-info-cover-favorite-positions needs a registry entry. Only lift reaches this view.
        val presets = CoverFavoritesView(ctx).apply {
            visibility = GONE
            onApply = ::setPosition
            onHold = {
                if (ctx.haUser().optBoolean("is_admin", false)) inFrontend?.invoke(id, "info", EDITS_FAVORITES)
                else null
            }
        }
        body.addView(presets, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(20f) })
        controlsGap()

        fun bindFavorites(s: EntityState?, values: List<Double>) {
            presets.bind(values, CoverLogic.currentValue(s, CoverMode.POSITION), s == null || s.state == "unavailable", CoverMode.POSITION)
            presets.visibility = if (values.isEmpty()) GONE else VISIBLE
        }
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, result, _ ->
            ctx.main.post {
                if (ok && result is JSONObject && !dismissed && presets.parent === body) {
                    bindFavorites(ctx.store[id], MoreInfoCoverView.favoritesOf(result, CoverMode.POSITION))
                }
            }
        }

        return { s ->
            bindButtons(s)
            slider.isEnabled = s?.state != "unavailable"
            bindFavorites(s, presets.values)
            val pos = CoverLogic.number(s, "current_position")
            if (!slider.adjusting) {
                stateLabel.text = when {
                    s == null -> HaText.ui("state.default.unknown")
                    s.isUnavailable -> s.formattedState()
                    pos != null && s.state in setOf("open", "closed") -> VerticalCoverSliderView.stateText(pos)
                    else -> s.formattedState()
                }
            }
            slider.setPercent(pos?.let(CoverLogic::jsRound) ?: 0)
            timeLabel.text = relativeTime(s)
        }
    }

    private fun selectedFill(): Int = if (theme.dark) Color.WHITE else SELECTED_DARK
    private fun selectedIcon(): Int = if (theme.dark) SELECTED_DARK else Color.WHITE

    /**
     * HA's `more-info-alarm_control_panel`: the state header, then `ha-state-control-alarm_control_panel-modes`, the
     * alarm's modes in a vertical `ha-control-select` ([AlarmModesSelect]) with the current one filled in the state's
     * color. While the alarm is triggered, arming or pending, a pulsing 144 px status icon takes its place, with a
     * Disarm `ha-control-button` under it. A mode that needs a code ([AlarmModes.needsCode]) and has no default code
     * in the entity registry asks for it in HA's code dialog ([HaCodeDialog]); cancelled, the select goes back.
     */
    private fun buildAlarm(id: String, initial: EntityState?): (EntityState?) -> Unit {
        // Inside HA's `.content` (24 px all round, [MoreInfoPadding.CONTENT]): `ha-more-info-state-header` heads it.
        val header = MoreInfoStateHeader(ctx)
        body.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.controls` (flex: 1): the select or the status, centred in what the header and the Disarm row leave.
        MoreInfoFlex.addGap(body)

        val select = AlarmModesSelect(ctx) { mode, revert -> setAlarmMode(id, mode, revert) }
        val n = AlarmModes.supported(initial).size
        // `height: 45vh` between `max(200px, n * 80px)` and `max(320px, n * 80px)`, 130 px thick.
        fun selectHeight() = (viewportDp.second * 0.45f).coerceIn(maxOf(200f, n * 80f), maxOf(320f, n * 80f))
        addCentered(select, widthDp = 130f, heightDp = selectHeight())
        host.onResize { select.layoutParams = select.layoutParams.apply { height = ctx.px(selectHeight()) } }
        // `.controls:not(:last-child)`: the Disarm container always follows it (empty unless triggered, arming or
        // pending), so the controls keep their 24 px under them.
        (select.layoutParams as LinearLayout.LayoutParams).bottomMargin = ctx.px(24f)

        // `.status .icon`: 144 px, the state's color at 20 % behind an 80 px icon, pulsing once a second.
        val statusIcon = MdiIconView(ctx.context)
        val status = FrameLayout(ctx.context).apply {
            addView(statusIcon, LayoutParams(ctx.px(80f), ctx.px(80f), Gravity.CENTER))
            visibility = GONE
        }
        addCentered(status, widthDp = 144f, heightDp = 144f)
        (status.layoutParams as LinearLayout.LayoutParams).bottomMargin = ctx.px(24f)
        MoreInfoFlex.addGap(body)
        fillHeight()
        val pulse = ValueAnimator.ofFloat(1f, 0f, 1f).apply {
            duration = 1000L
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { status.alpha = it.animatedValue as Float }
        }
        releasers += { pulse.cancel() }
        // `ha-control-button.disarm`: 60 px tall, 130 to 200 px wide, `--ha-border-radius-3xl`.
        // Its fill, a positioned `::before`, paints over the bare text too (#4408).
        val disarm = text(14f, ButtonCardColors.mixColors(theme.primaryTextColor, disabledColor(), 20f), Inter.MEDIUM).apply {
            this.text = HaText.ui("ui.card.alarm_control_panel.disarm")
            gravity = Gravity.CENTER
            minWidth = ctx.px(130f)
            maxWidth = ctx.px(200f)
            setPadding(ctx.px(8f), 0, ctx.px(8f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 24f * ctx.dp
                setColor(CardSurface.withAlpha(disabledColor(), 0.2f))
            }
            isClickable = true
            ripple(this, 24f * ctx.dp)
            dev.glassworks.engine.vitro.ui.VitroAccess.role(this, dev.glassworks.engine.vitro.ui.A11yRole.BUTTON)
            setOnGuardedClick { setAlarmMode(id, "disarmed") {} }
            visibility = GONE
        }
        addCentered(disarm, heightDp = 60f)

        return { s ->
            val st = s?.state.orEmpty()
            header.bind(s, MoreInfoStateHeader.stateOf(s, ctx.now()))
            // `stateColorCss(stateObj)`: the theme's color for the alarm's state, else `--control-select-color`'s default.
            val color = s?.let { HaStateColor.of(ctx, it) } ?: theme.primaryColor
            val changing = st in AlarmModes.CHANGING
            select.visibility = if (changing) GONE else VISIBLE
            status.visibility = if (changing) VISIBLE else GONE
            disarm.visibility = if (changing) VISIBLE else GONE
            if (changing) {
                status.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(CardSurface.withAlpha(color, 0.2f))
                }
                statusIcon.setIcon(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: alarmIcon(st), color)
                if (!pulse.isStarted) pulse.start()
            } else {
                pulse.cancel()
                status.alpha = 1f
                select.bind(s, color, disabledColor())
            }
        }
    }

    /** `--disabled-color`: the control buttons' and the select's background, at 20 %. */
    private fun disabledColor(): Int =
        theme.color("disabled-color")

    /**
     * HA's `setProtectedAlarmControlPanelMode`: [mode]'s service, after the code when it needs one and the entity
     * registry holds no default code. [revert] runs when the dialog is cancelled (HA's select goes back to the mode it
     * showed).
     */
    private fun setAlarmMode(id: String, mode: String, revert: () -> Unit) {
        val s = ctx.store[id] ?: return revert()
        val service = AlarmModes.service(mode) ?: return revert()
        fun send(code: String?) {
            val data = JSONObject().put("entity_id", id)
            if (code != null) data.put("code", code)
            ctx.callService("alarm_control_panel", service, data, null)
        }
        if (!AlarmModes.needsCode(s, mode)) return send(null)
        val over = OpenWindows.spot(ctx.context)
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, result, _ ->
            val defaultCode = (result as? JSONObject)?.takeIf { ok }?.optJSONObject("options")?.optJSONObject("alarm_control_panel")
                ?.opt("default_code")?.takeIf { it != JSONObject.NULL && it.toString().isNotEmpty() }
            ctx.main.post {
                if (dismissed) return@post revert()
                if (defaultCode != null) return@post send(null)
                val title = if (mode == "disarmed") HaText.ui("ui.card.alarm_control_panel.disarm") else HaText.ui("ui.card.alarm_control_panel.arm")
                HaCodeDialog.ask(ctx, s.attributes["code_format"]?.toString(), title, title, onCancel = revert, over = over) { send(it) }
            }
        }
    }

    /**
     * HA's More Info for a sensor (and any domain without controls of its own): `state-card-content`'s row (the state
     * badge, the entity's name over how long ago it changed, the state on the right), then `ha-more-info-history`
     * ([MoreInfoHistoryView]). Without [stateRow], the History tab of a domain with controls.
     */
    private fun buildSensor(id: String, stateRow: Boolean): (EntityState?) -> Unit {
        val side = ctx.span(0f, 24f)
        var update: (EntityState?) -> Unit = {}
        // computeShowLogBookComponent: the Activity section after the history (`ha-more-info-logbook`).
        val logbook = HaLogbook.shows(id, ctx.store[id], ctx.haConfig())
        if (stateRow) {
            // state-info: a 40 px badge with its 24 px icon and the name over the time.
            val badge = MoreInfoBadge(ctx, id)
            fun label(color: Int) = cssText(ctx, 14f, color).apply {
                if (this is GeckoCutText) pageParagraph = true
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this)) Gravity.RIGHT else Gravity.START
            }
            val name = label(theme.primaryTextColor)
            val time = label(theme.secondaryTextColor)
            val times = StateTimesTip(ctx, time)
            val number = id.substringBefore('.') in NUMBER_DOMAINS
            var control: EntityRowControls.Control? = null
            var stateCard: MoreInfoStateCard? = null
            val row = ctx.cssRow(MATCH_PARENT, bottom = if (historyLoaded() || logbook) 16f else 0f).apply {
                marginStart = side
                marginEnd = side
            }
            if (number) {
                // state-card-number / state-card-input_number: state-info, then the slider and its state (or the box)
                // in the `.flex` that takes the rest of the row.
                val labels = StateInfoLabels(ctx, name, time, inputNumber = id.startsWith("input_number."))
                val card = StateCardRow(ctx.context, badge, labels, ctx.dp)
                val c = EntityRowControls.stateCardNumber(ctx, id, { HaDisplay.nameParts(id, ctx.store[id]?.friendlyName ?: id).let { it.entity ?: it.device ?: id } },
                    rowWidthCss = { card.rowWidthPx / ctx.dp }, flexWidthCss = { card.flexWidthPx / ctx.dp })
                control = c
                card.setControl(c.view)
                body.addView(card, row)
            } else {
                // Every other domain's row ([MoreInfoStateCard]): the state on the right, or a select's menu, a button's
                // Press, an alert's toggle, an event's time and type.
                val card = MoreInfoStateCard(ctx, id)
                stateCard = card
                body.addView(card, row)
            }
            update = update@{ s ->
                stateCard?.let { it.bind(s); return@update }
                control?.update?.invoke(s)
                badge.bind(s)
                // formatEntityName(stateObj, { type: "entity" }): the entity's own name, else its device's.
                val parts = HaDisplay.nameParts(id, s?.friendlyName ?: id)
                name.text = parts.entity ?: parts.device ?: s?.friendlyName ?: id
                // No age without a last change (0: HA never sent one), as ha-relative-time shows nothing then. state-info's
                // is `capitalize`d (state-info.ts): "Yesterday", where a tile's reads "yesterday".
                time.text = s?.takeIf { it.lastChanged > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it.lastChanged * 1000).toLong(), ctx.now())) }.orEmpty()
                times.bind(s)
            }
        }
        // computeShowHistoryComponent: no history section when HA runs without its `history` integration.
        val withHistory = historyLoaded()
        if (withHistory) {
            val history = MoreInfoHistoryView(ctx, id, onShowMore = { href ->
                // HA's link: the dialog closes as the page moves to /history (HA's frontend, with the way back of #863).
                dismiss()
                ctx.navigate(href)
            }, onGraph = { trace?.graph(it) })
            historyView = history
            releasers += {
                history.stop()
                if (historyView === history) historyView = null
            }
            body.addView(history, ctx.cssRow(MATCH_PARENT, bottom = if (stateRow) 16f else 0f))
        }
        if (!logbook) return update
        // An entry's detail opens over the sheet, which goes only for a page of HA's (a run's trace).
        val details = LogbookDetails(ctx, leaving = ::dismiss)
        val activity = MoreInfoLogbookView(ctx, id, !smallWindow,
            onEntry = details::show,
            onShowMore = { href ->
                // HA's link, as the history's: the dialog closes as the page moves to /logbook.
                dismiss()
                ctx.navigate(href)
            },
        )
        logbookView = activity
        releasers += {
            details.close()
            activity.stop()
            if (logbookView === activity) logbookView = null
        }
        // The History tab separates its two sections. The default view has more-info-content below Activity.
        body.addView(activity, ctx.cssRow(MATCH_PARENT, top = if (!stateRow && withHistory) 16f else 0f, bottom = if (stateRow) 16f else 0f))
        return { st ->
            update(st)
            activity.tick()
        }
    }

    /** The Activity section showing, if any. */
    private var logbookView: MoreInfoLogbookView? = null

    /**
     * Opens HA's own More Info dialog for an entity on one of its views (`more-info-view`: `info`, `history`), in
     * HA's frontend, for what only it has: editing a light's favorite colors, say. Null (no page, a test): nothing opens.
     */
    var inFrontend: ((entityId: String, view: String, reason: String) -> Unit)? = null

    // ---- Shared pieces ----

    /** The pane title TalkBack names the sheet by, as last set. */
    private var paneTitle: String? = null

    /** The history section showing, for [reconnected]. */
    private var historyView: MoreInfoHistoryView? = null

    /** The connection to HA came back: a state history's subscription starts again (MoreInfoHistoryView). */
    fun reconnected() {
        historyView?.reconnected()
        binding?.onReconnected()
    }

    /**
     * HA's `isComponentLoaded(hass.config, "history")`, from HA's config's `components`. A config that doesn't list
     * them (a test's) counts as one with history.
     */
    private fun historyLoaded(): Boolean {
        val components = ctx.haConfig().optJSONArray("components") ?: return true
        return (0 until components.length()).any { components.optString(it) == "history" }
    }

    /** "5 minutes ago" at the card context's clock. */
    private fun relativeTime(s: EntityState?): String = relativeTime(s?.lastChanged ?: 0.0, ctx.now())

    private fun optimisticToggle(id: String, domain: String, turnOn: Boolean) {
        val cur = ctx.store[id]
        val next = if (cur != null && cur.state in setOf("on", "off")) cur.copy(state = if (turnOn) "on" else "off") else null
        ctx.callOptimistic(next, domain, if (turnOn) "turn_on" else "turn_off", JSONObject().put("entity_id", id))
    }

    private fun text(sp: Float, color: Int, weight: Int = Inter.REGULAR, cut: Boolean = false): TextView =
        (if (cut) dev.glassworks.engine.vitro.ui.GeckoCutText(ctx.context) else TextView(ctx.context)).apply {
        textSize = sp
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(ctx.context, weight, sp)
        includeFontPadding = false
    }

    private fun bigState(): TextView = text(36f, theme.primaryTextColor, Inter.REGULAR).apply { gravity = Gravity.CENTER }

    private fun timeLabel(): TextView =
        text(14f, CardSurface.withAlpha(theme.primaryTextColor, 0.75f), Inter.MEDIUM).apply { gravity = Gravity.CENTER }

    private fun addCentered(v: View, topDp: Float = 0f, widthDp: Float? = null, heightDp: Float? = null) {
        val lp = LinearLayout.LayoutParams(
            widthDp?.let { ctx.px(it) } ?: WRAP_CONTENT,
            heightDp?.let { ctx.px(it) } ?: WRAP_CONTENT,
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = ctx.px(topDp)
        }
        body.addView(v, lp)
    }

    private fun addPill(v: View) = addCentered(v, topDp = controlGap, widthDp = pillW, heightDp = pillH)

    /** [MoreInfoHost.fillHeight]: [buildBody] turns it off for the next dialog. */
    private fun fillHeight(on: Boolean = true) {
        (body.parent as? ScrollView)?.isFillViewport = on
    }

    /**
     * A [MoreInfoFlex] gap over or under a control view of the sheet's own, HA's `.controls`. None on a compact panel:
     * HA's 45vh controls fill its sheet, and these smaller ones would centre where HA's sit under the header.
     */
    private fun controlsGap() {
        val gap = MoreInfoFlex.gap(ctx.context)
        body.addView(gap, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        fun resize() {
            gap.visibility = if (compact) GONE else VISIBLE
            fillHeight(!compact)
        }
        resize()
        host.onResize(::resize)
    }

    /** HA's ripple on a sheet control, clipped to [radiusPx] (a pill or circle by default). */
    private fun ripple(v: View, radiusPx: Float = 999f) = applyHaRipple(v, radiusPx, theme.dark)

    private fun roundedButton(name: String, onClick: () -> Unit): FrameLayout = FrameLayout(ctx.context).apply {
        val icon = MdiIconView(ctx.context).apply { setIcon(name, theme.primaryTextColor) }
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        background = GradientDrawable().apply {
            cornerRadius = 16f * ctx.dp
            setColor(BUTTON_SURFACE)
        }
        isClickable = true
        ripple(this, 16f * ctx.dp)
        setOnGuardedClick { onClick() }
    }

    private companion object {


        /** `ha-adaptive-dialog`'s bottom sheet: a window at most this wide or this tall (CSS px). */
        const val SHEET_MAX_WIDTH_DP = 870
        const val SHEET_MAX_HEIGHT_DP = 500

        /** The dialog's width (`--ha-dialog-width-md`) and the height it leaves the window (`--ha-space-20`). */
        const val DIALOG_WIDTH = 580f

        const val DIALOG_MARGIN = 80f

        /** The bottom sheet's top gap: `100vh - max(var(--safe-area-inset-top), 48px)`. */
        const val SHEET_TOP = 48f

        /** The domains whose state row is a slider or a box (`state-card-number`, `state-card-input_number`). */
        val NUMBER_DOMAINS = setOf("number", "input_number")

        /** Below this viewport height (dp) the sheet uses its compact landscape sizes. */
        const val COMPACT_HEIGHT_DP = 580
        const val BUTTON_SURFACE = 0x14888888
        const val CROSS_FADE_MS = 150L
        /** Coalesces rapid font arrivals (e.g. Google Fonts subsets) into a single More Info refresh. */
        const val FONT_REBUILD_BATCH_MS = 50L
        const val ENTER_SCALE = 0.94f

        /** The bottom sheet's start offset before its real height is known, and its least exit travel. */
        const val SHEET_FALLBACK_DP = 220f
        const val EXIT_MIN_DP = 180f
        const val TIME_REFRESH_MS = 30_000L

        const val DOCK_LIGHT = 0xFFF2F2F2.toInt()
        const val DOCK_DARK = 0xFF2A2A2A.toInt()

        /** HA 2026's favorite colors: warm whites, then colors. */
        val COVER_ACTIONS = listOf("mdi:arrow-up" to "open_cover", "mdi:stop" to "stop_cover", "mdi:arrow-down" to "close_cover")

        /** HA's `CoverEntityFeature` bits for the buttons, and for setting a position. */
        val COVER_ACTION_BITS = mapOf("open_cover" to 1, "close_cover" to 2, "stop_cover" to 8)
        const val COVER_SET_POSITION = 4

        fun alarmIcon(state: String): String =
            MdiIcons.resolveIconName(null, EntityState("alarm_control_panel.", state, emptyMap()))



        /** Android 11's call in a class of its own, so Android 10 verifies MoreInfoSheet at install (StartPathVerifyTest). */
        private object Api30 {
            fun windowBounds(context: android.content.Context): android.graphics.Rect? =
                (context.getSystemService(android.content.Context.WINDOW_SERVICE) as? android.view.WindowManager)?.currentWindowMetrics?.bounds
        }

        /**
         * Actual window viewport in CSS dp (preferring the host Activity's laid-out decorView, then API 30+
         * WindowMetrics, then displayMetrics), matching CSS `vw`/`vh` in fullscreen and multi-window frames alike.
         */
        fun viewportDp(context: android.content.Context, dp: Float): Pair<Float, Float> {
            var c: android.content.Context? = context
            while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
            val decor = (c as? android.app.Activity)?.window?.decorView
            if (decor != null && decor.width > 0 && decor.height > 0) {
                return (decor.width / dp) to (decor.height / dp)
            }
            if (dev.glassworks.platform.Platform.hasWindowMetrics) {
                val b = Api30.windowBounds(context)
                if (b != null && b.width() > 0 && b.height() > 0) {
                    return (b.width() / dp) to (b.height() / dp)
                }
            }
            val r = context.resources
            return (r.displayWidthPx / dp) to (r.displayHeightPx / dp)
        }

        /** `<ha-relative-time capitalize>` of the last change ("Now", "5 minutes ago"); empty without a timestamp. */
        fun relativeTime(lastChangedSec: Double, nowMs: Long): String {
            if (lastChangedSec <= 0.0) return ""
            return HaFormat.capitalize(HaFormat.relativeTime((lastChangedSec * 1000).toLong(), nowMs))
        }
    }
}
