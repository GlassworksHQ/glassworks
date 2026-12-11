/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaRelease
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PausableTimer
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * Native More-Info dialog matching Home Assistant's `ha-more-info-dialog` (frontend 20261028): `ha-adaptive-dialog`'s
 * centred dialog when the window is wider than 870 and taller than 500 CSS px (580 px wide, 40 px from the top), else
 * its bottom sheet (the window's width, as tall as the window less 48 px), over a 25 % black scrim, on the dialog
 * surface of the user's theme (the view's theme never reaches HA's dialogs). Its header names the entity on two lines,
 * area and device over the entity's own name (#885). Each domain gets HA's own controls (the big vertical brightness
 * and toggle pills, cover buttons, climate stepper, option lists, media transport); a sensor gets HA's state row and
 * history ([MoreInfoHistoryView]: statistics or the state history, and "Show more"), the History tab of the others
 * the same history. Raw attributes are never printed.
 */
class MoreInfoSheet(private val ctx: VitroCardContext, private val onDismiss: () -> Unit) : MoreInfoGuardFrame(ctx.context) {
    /** The theme the sheet draws in: the user's, not the view's (HA's dialog sits outside the view). Internal for tests. */
    internal val theme: ResolvedTheme = ctx.theme

    /** HA's dialog mode: not `(max-width: 870px), (max-height: 500px)`, else its bottom sheet. */
    private val wide = ctx.context.resources.configuration.let { it.screenWidthDp > SHEET_MAX_WIDTH_DP && it.screenHeightDp > SHEET_MAX_HEIGHT_DP }

    /**
     * Compact landscape wall panels (the S1 Plus at 1440×720 is 480 dp tall): the pills, wheel and dial shrink
     * and the gaps tighten so the header, the control and its dock fit without scrolling.
     */
    private val compact = ctx.context.resources.displayMetrics.heightPixels / ctx.dp < COMPACT_HEIGHT_DP
    private val pillW = if (compact) 116f else 132f
    private val pillH = if (compact) 196f else 276f
    private val wheelDp = if (compact) 196f else 248f
    private val dialDp = if (compact) 204f else 260f
    private val controlGap = if (compact) 10f else 24f
    private val dockGap = if (compact) 10f else 20f
    private val dialGap = if (compact) 6f else 12f
    private val panel = DialogSurface(ctx.context, wide, ctx.dp)

    /** The header's two lines: `.breadcrumb` (area ▸ device) over `.main` (the entity's own name). */
    private val breadcrumbView = cssText(ctx, 14f, theme.secondaryTextColor).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    /** The breadcrumb's weight now ([setTitle]): 400 as [cssText] makes it. */
    private var breadcrumbWeight = Inter.REGULAR

    private val titleView = cssText(ctx, 20f, theme.primaryTextColor, Inter.MEDIUM).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }
    private val historyIcon = MdiIconView(ctx.context)
    private val historyButton = iconButton(historyIcon, "mdi:chart-box-outline").apply {
        // HA's header button between the controls and the history: pressed while the history shows.
        dev.glassworks.engine.vitro.ui.VitroAccess.role(this, dev.glassworks.engine.vitro.ui.A11yRole.TOGGLE_BUTTON, "History") { showingHistory }
    }

    /** The sheet's surface: what a screenshot compares with HA's dialog (the parity harness, #885). */
    internal val surface: View get() = panel

    /** The header's Close: where keyboard focus starts when the sheet opens. */
    private var closeButton: View? = null
    private val footerSlot = FrameLayout(ctx.context).apply { visibility = GONE }
    private val body = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.px(24f), ctx.px(if (compact) 4f else 8f), ctx.px(24f), ctx.px(if (compact) 12f else 24f))
    }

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
    /** Stops following the signed-in user ([VitroCardContext.watchToken]), which the breadcrumb's weight reads. */
    private var unwatchUser: (() -> Unit)? = null
    private var updater: ((EntityState?) -> Unit)? = null
    private val releasers = ArrayList<() -> Unit>()
    private var showingHistory = false
    private var dismissed = false

    /** Closed, or closing: its exit may still be running (VitroView tidies one a detach cut short). */
    val isDismissed: Boolean get() = dismissed

    /** The dimmed backdrop (`--mdc-dialog-scrim-color`, 25 % black); its alpha fades with the sheet. */
    private val scrim = ColorDrawable(ThemeResolver.parseColor(theme.vars["mdc-dialog-scrim-color"]) ?: SCRIM)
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

        // The dialog's corners (`--ha-border-radius-3xl`) or the sheet's top ones (`--ha-border-radius-2xl`).
        val radius = (if (wide) DIALOG_RADIUS else SHEET_RADIUS) * ctx.dp
        panel.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true // swallows taps so only the scrim dismisses
            dev.glassworks.engine.vitro.ui.VitroAccess.notAControl(this)
            background = GradientDrawable().apply {
                setColor(dialogSurface(theme))
                // The dialog's four corners as one radius, not an array: GradientDrawable's outline is then a round rect,
                // which the panel clips its children to (an array gives a path, which no Android before 13 clips to), so
                // a sticky footer's square fill doesn't cover the bottom corners (device parity run `more-info-update-*`).
                if (wide) cornerRadius = radius
                else cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            clipToOutline = true
            // ha-bottom-sheet's handle: 40 × 4 px in the divider color, centred on the sheet's top 16 px, over the header.
            if (!wide) handle = GradientDrawable().apply {
                cornerRadius = 8f * ctx.dp
                setColor(theme.dividerColor)
            }
        }

        // ha-dialog-header: 68 px, 8 px sides (4 in the sheet), 48 px icon buttons, the title between them.
        val header = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val side = ctx.px(if (wide) 8f else 4f)
            setPadding(side, 0, side, 0)
        }
        val closeIcon = MdiIconView(ctx.context)
        val closeButton = iconButton(closeIcon, "mdi:close").apply {
            contentDescription = HaText.ui("ui.common.close")
            setOnGuardedClick { dismiss() }
        }
        this.closeButton = closeButton
        header.addView(closeButton, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        // .title: the breadcrumb's 16 px line 18 px down, the name's 24 px line under it (22 px down without one).
        val titles = FrameLayout(ctx.context)
        titles.addView(breadcrumbView, LayoutParams(MATCH_PARENT, ctx.px(16f)).apply { topMargin = ctx.px(18f) })
        titles.addView(titleView, LayoutParams(MATCH_PARENT, ctx.px(24f)).apply { topMargin = ctx.px(34f) })
        header.addView(titles, LinearLayout.LayoutParams(0, ctx.px(HEADER_HEIGHT), 1f).apply {
            marginStart = ctx.px(4f)
            marginEnd = ctx.px(4f)
        })
        historyButton.setOnGuardedClick {
            showingHistory = !showingHistory
            buildBody()
            fadeIn(body)
        }
        header.addView(historyButton, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        panel.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(HEADER_HEIGHT)))

        val scroll = ScrollView(ctx.context).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        panel.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        // A dialog's sticky footer (an update's actions): under the content, at the panel's bottom while it scrolls.
        panel.addView(footerSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        if (wide) {
            // `min(var(--ha-dialog-width-md, 580px), 95vw)`, its top 40 px down (half the 80 px its height leaves).
            val screenW = ctx.context.resources.displayMetrics.widthPixels
            val w = minOf(ctx.px(DIALOG_WIDTH), (screenW * 0.95f).toInt())
            addView(panel, LayoutParams(w, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = ctx.px(DIALOG_MARGIN / 2f) })
        } else {
            addView(panel, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        }
    }

    /** Its entity's state words, which its body and footer wait for (#1744), and the device parity run (#1723). */
    private val words = MoreInfoWords(ctx) { shown -> body.visibility = shown; if (footerSlot.childCount > 0) footerSlot.visibility = shown }
    internal val wordsPending: Boolean get() = words.pending

    /** Tests: runs once [show] has read the entity's state and built the body from it. */
    internal var afterBuildForTests: (() -> Unit)? = null

    fun show(entityId: String) {
        unsub?.invoke()
        this.entityId = entityId
        showingHistory = false
        dismissed = false
        dismissReported = false
        // Followed before its state is read: a state that arrives or changes while the body is built is then told to
        // the sheet. Read first, it was never seen, and the sheet stayed on what it read, "Unknown" and no controls for
        // an entity its cards showed (#1701).
        unsub = ctx.store.subscribe(entityId) { s -> ctx.main.post { if (!dismissed) guarded("update") { onState(entityId, s) } } }
        routed = ctx.store[entityId]?.let { !it.isUnavailable } == true
        words.open(entityId) // asked for now, in the tap's frame, not once the entity is followed
        showHistoryButton(entityId)
        buildBody()
        afterBuildForTests?.invoke()
        // The user's record can arrive after the sheet opens (`auth/current_user` answers after the dashboard): the
        // breadcrumb's weight is set again then, rather than waiting for the entity's next state.
        unwatchUser?.invoke()
        unwatchUser = ctx.watchToken { ctx.main.post { if (!dismissed) guarded("update") { applyBreadcrumbWeight() } } }
        // HA's frontend holds every state and every domain's state words; Vitro follows the dashboard's entities. One
        // outside them (a markdown's tap, a logbook entry, a view of a big dashboard) is followed from now on, which
        // also loads its domain's words and icons: an update's "Update available", not "On"; a tracker's "Away", not
        // "Not home" (device parity run, `more-info-update-*`, `more-info-activity-device-tracker`).
        ctx.watchEntity(entityId)
        clockTick.schedule(TIME_REFRESH_MS)

        playEnter()
        // A keyboard lands in the sheet, as in HA's dialog, and TalkBack announces it by the entity's name.
        closeButton?.requestFocus()
    }

    /** `_shouldShowHistory`: a dialog of its own, and HA's history or its logbook (the tab shows either). */
    private fun showHistoryButton(id: String) {
        val tab = historyLoaded() || HaLogbook.shows(id, ctx.store[id], ctx.haConfig())
        historyButton.visibility = if (MoreInfoPresenters.forDomain(id.substringBefore('.')).hasHistoryTab && tab) VISIBLE else GONE
    }

    /**
     * Whether the dialog was chosen with the entity's state. VitroView decides between the sheet and HA's dialog
     * ([MoreInfoRoute.handOff]) when More Info opens; an entity outside the dashboard's has no state yet then.
     */
    private var routed = false
    private var controlShape: MoreInfoControlShape? = null
    private var builtStateless = false // built with no state: its first, unknown too, builds it again (for its Activity)

    /**
     * A state for the entity showing: the first available state of a sheet opened without one (or unavailable) decides
     * the route again, and any available update whose [MoreInfoControlShape] changed (unavailable -> available, or
     * changed features or colour modes) rebuilds the dialog and History button so newly available controls appear
     * without reopening the sheet (#1711). Clarity's harness ([trace]) times the sheet whatever the route.
     */
    private fun onState(id: String, s: EntityState?) {
        val available = s != null && !s.isUnavailable
        // Going available -> unavailable deliberately keeps mounted controls and only re-binds (HA keeps supported_* on unavailable entities).
        if (available && !showingHistory && (!routed || MoreInfoControlShape.of(id.substringBefore('.'), s) != controlShape)) {
            routed = true
            val handOff = inFrontend
            if (trace == null && handOff != null) {
                MoreInfoRoute.handOff(id, s)?.let { reason ->
                    handOff(id, "info", "More Info: $reason")
                    return
                }
            }
            showHistoryButton(id)
            buildBody()
            return
        }
        if (builtStateless && s != null && !showingHistory) return run { showHistoryButton(id); buildBody() }
        if (!routed && s != null) showHistoryButton(id)
        updater?.invoke(s)
    }

    /** Back and Escape close the sheet, as Escape closes HA's dialog. */
    override fun dispatchGuardedKey(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK || event.keyCode == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !dismissed) dismiss()
            return true
        }
        return super.dispatchGuardedKey(event)
    }

    /**
     * HA 2026's `ha-dialog` / `ha-bottom-sheet` entrance. Narrow: the sheet slides up from its own height over
     * 240 ms (decelerate) while the scrim fades in. Wide: the card scales 0.94 → 1 and fades in over 200 ms.
     */
    private fun playEnter() {
        cancelMotion()
        panel.alpha = 1f
        panel.scaleX = 1f
        panel.scaleY = 1f
        panel.translationY = 0f
        scrim.alpha = 0
        val duration = if (wide) ENTER_WIDE_MS else ENTER_SHEET_MS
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
                val anim = panel.animate().setDuration(duration).setInterpolator(HaMotion.decelerate()).withLayer()
                if (wide) anim.alpha(1f).scaleX(1f).scaleY(1f) else anim.translationY(0f)
                trace?.let { t ->
                    // As the sheet runs it: Android's "Animator duration scale" (0 with "Remove animations").
                    val scale = runCatching {
                        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                    }.getOrDefault(1f)
                    t.entered(wide, (duration * scale).toLong())
                    anim.withEndAction { t.shown() }
                }
                anim.start()
                fadeScrim(255, duration, HaMotion.decelerate())
                return true
            }
        }
        enterListener = listener
        panel.viewTreeObserver.addOnPreDrawListener(listener)
    }

    private fun fadeScrim(to: Int, duration: Long, interpolator: android.animation.TimeInterpolator, onEnd: (() -> Unit)? = null) {
        scrimAnimator?.cancel()
        scrimAnimator = ValueAnimator.ofInt(scrim.alpha, to).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener { scrim.alpha = it.animatedValue as Int }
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
     * Closes the sheet. On screen it slides down (narrow) or fades and shrinks to 0.94 (wide) over 180 ms with the
     * accelerate ease while the scrim fades out, then calls `onDismiss`; off screen it tears down at once.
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
        val anim = panel.animate().setDuration(EXIT_MS).setInterpolator(HaMotion.accelerate())
        if (wide) {
            anim.alpha(0f).scaleX(ENTER_SCALE).scaleY(ENTER_SCALE)
        } else {
            anim.translationY(panel.height.toFloat().coerceAtLeast(EXIT_MIN_DP * ctx.dp)).alpha(0f)
        }
        anim.start()
        fadeScrim(0, EXIT_MS, HaMotion.accelerate()) {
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

    /** Swallows touches while the sheet is closing so nothing under the fading panel reacts; takes a sheet's drag. */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        dismissed || (!wide && trackSwipe(ev)) || super.onInterceptTouchEvent(ev)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = when {
        dismissed -> true
        swipeDragging -> {
            trackSwipe(event)
            true
        }
        else -> super.onTouchEvent(event)
    }

    // ---- ha-bottom-sheet's drag to close (the bottom sheet only; HA's centred dialog has none) ----

    private val swipe = SheetSwipeRecognizer(ctx.dp)
    private val touchSlop = android.view.ViewConfiguration.get(ctx.context).scaledTouchSlop

    /** A touch on the sheet that may drag it: it started on the sheet, outside anything [isSheetSwipeLocked] keeps. */
    private var swipeTracking = false

    /** The sheet follows the finger: the touch is the sheet's, its content had a cancel. */
    internal var swipeDragging = false
        private set

    /**
     * `ha-bottom-sheet`'s `_handleTouchStart` to `_handleTouchEnd`, as the sheet sees each of a touch's events (its
     * content's first, until it takes them). A touch that starts on the sheet, outside anything that drags or scrolls
     * on its own, moves the sheet down with the finger, never above where it rests; on release a swipe down closes it
     * and one up puts it back, and a slower release closes it once it's down more than half its height, else it goes
     * back over 300 ms (`ease-out`). A second finger puts it back too. The finger has to pass Android's touch slop
     * before the sheet takes the touch from what's under it, so a tap stays a tap. True once the sheet has the touch.
     */
    private fun trackSwipe(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeDragging = false
                val x = ev.x - panel.left - panel.translationX
                val y = ev.y - panel.top - panel.translationY
                val onSheet = x >= 0f && y >= 0f && x < panel.width && y < panel.height
                swipeTracking = onSheet && !isSheetSwipeLocked(panel, x, y)
                if (swipeTracking) swipe.start(ev.rawY, ev.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // `_cancelResizing`: a pinch never moves the sheet.
                if (swipeTracking) {
                    swipeTracking = false
                    if (swipeDragging) snapBack()
                }
            }
            MotionEvent.ACTION_MOVE -> if (swipeTracking) {
                val delta = swipe.move(ev.rawY, ev.eventTime)
                if (!swipeDragging && -delta > touchSlop) {
                    swipeDragging = true
                    // The finger has the sheet now: an entrance or a snap back still running stops where it is.
                    panel.animate().cancel()
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (swipeDragging && delta < 0f) panel.translationY = -delta
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // HA ends on touchcancel as on touchend.
                if (swipeTracking && swipeDragging) {
                    swipeTracking = false
                    val result = swipe.end(ev.eventTime)
                    val closes = if (result.isSwipe) {
                        result.isDownward
                    } else {
                        panel.height > 0 && result.delta < 0f && -result.delta > panel.height * SheetSwipeRecognizer.CLOSE_SHARE
                    }
                    if (closes) dismiss() else snapBack()
                    return true
                }
                swipeTracking = false
            }
        }
        return swipeDragging
    }

    /** `_animateSnapBack`: back to where the sheet rests, over 300 ms with CSS's `ease-out`. */
    private fun snapBack() {
        panel.animate().cancel()
        panel.animate().translationY(0f).setDuration(SheetSwipeRecognizer.SNAP_BACK_MS)
            .setInterpolator(android.view.animation.PathInterpolator(0f, 0f, 0.58f, 1f)).start()
    }

    private fun cancelMotion() {
        enterListener?.let { panel.viewTreeObserver.removeOnPreDrawListener(it) }
        enterListener = null
        panel.animate().cancel()
        scrimAnimator?.cancel()
        scrimAnimator = null
    }

    /** HA's shadow under the centred dialog (`--ha-box-shadow-l`), drawn behind it ([DialogShadow]). */
    private val dialogShadow = if (wide) DialogShadow(theme.dark, ctx.dp, DIALOG_RADIUS * ctx.dp, dialogSurface(theme)) else null

    override fun dispatchDraw(canvas: Canvas) {
        dialogShadow?.draw(canvas, panel)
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
        clockTick.cancel()
        words.release()
        unsub?.invoke()
        unsub = null
        unwatchUser?.invoke()
        unwatchUser = null
        releaseBody()
    }

    private fun releaseBody() {
        releasers.forEach { runCatching { it() } }
        releasers.clear()
    }

    /** The body's padding for [padding] (the History tab has its own). */
    private fun pad(padding: MoreInfoPadding) = when (padding) {
        MoreInfoPadding.UPDATE -> body.setPadding(0, ctx.px(24f), 0, 0)
        MoreInfoPadding.CONTENT -> body.setPadding(ctx.px(24f), ctx.px(24f), ctx.px(24f), ctx.px(24f))
        MoreInfoPadding.SENSOR -> body.setPadding(0, ctx.px(24f), 0, ctx.px(24f))
        MoreInfoPadding.CONTROL -> body.setPadding(ctx.px(24f), ctx.px(if (compact) 4f else 8f), ctx.px(24f), ctx.px(if (compact) 12f else 24f))
    }

    private fun buildBody() {
        val id = entityId ?: return
        releaseBody()
        body.removeAllViews()
        fillHeight(false)
        val s = ctx.store[id].also { builtStateless = it == null }
        setTitle(id, s)
        historyIcon.setIcon("mdi:chart-box-outline", if (showingHistory) theme.primaryColor else theme.primaryTextColor)
        val presenter = MoreInfoPresenters.forDomain(id.substringBefore('.'))
        footerSlot.removeAllViews()
        footerSlot.visibility = GONE
        // The History tab (8 px over, 24 under) and HA's default dialog (`.content`'s 24 px over and under) have their
        // own sides; HA's `.content` (24 px all round) goes around the controls drawn as HA's newer dialogs are; an
        // update's sides are its own (its state row and summary), and its sticky footer takes the bottom's place; every
        // other domain keeps its control layout's.
        if (showingHistory) body.setPadding(0, ctx.px(8f), 0, ctx.px(24f))
        else pad(presenter.padding)
        members = null
        val bound: MoreInfoBinding = if (showingHistory) {
            MoreInfoBinding(buildSensor(id, stateRow = false))
        } else {
            controlShape = MoreInfoControlShape.of(id.substringBefore('.'), s)
            withMembers(id, presenter.mount(host, id, s))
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

    /** The members section under the dialog's control ([withMembers]), while the info view shows. */
    private var members: MoreInfoMembersView? = null

    /**
     * [mounted] with more-info-content's members section after it (#1894): a group's or a scene's members as tiles
     * ([MoreInfoMembers]), inside HA's `.content` (24 px sides, whatever the dialog's own padding), shown while it has
     * members.
     */
    private fun withMembers(id: String, mounted: MoreInfoBinding): MoreInfoBinding {
        val section = MoreInfoMembersView(ctx, id)
        // A member's tile Vitro can't draw with its control (#1899): HA's own dialog, never a tile without it.
        section.onUndrawn = { reason -> inFrontend?.invoke(id, "info", "More Info: $reason") }
        members = section
        body.addView(section, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = ctx.px(16f)
            val side = (ctx.px(24f) - body.paddingLeft).coerceAtLeast(0)
            marginStart = side
            marginEnd = side
        })
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) {
                mounted.bind(state)
                section.bind(state)
            }

            override fun onReconnected() = mounted.onReconnected()

            override fun release() {
                mounted.release()
                section.release()
                if (members === section) members = null
            }
        }
    }

    /** What the sheet gives a [MoreInfoPresenter]. */
    private inner class SheetHost : MoreInfoHost {
        val sheet: MoreInfoSheet get() = this@MoreInfoSheet
        override val ctx: VitroCardContext get() = this@MoreInfoSheet.ctx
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
            private val build: MoreInfoSheet.(id: String, domain: String, initial: EntityState?) -> (EntityState?) -> Unit,
        ) : MoreInfoPresenter {
            final override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
                val sheet = (host as? SheetHost)?.sheet ?: error("${domains.first()}'s view is still MoreInfoSheet's own")
                return MoreInfoBinding(sheet.build(entityId, entityId.substringBefore('.'), initial))
            }
        }

        val LIGHT: MoreInfoPresenter = Adapter(setOf("light")) { id, _, s -> buildLight(id, s) }

        val TOGGLE: MoreInfoPresenter = Adapter(setOf("switch", "input_boolean")) { id, domain, _ -> buildToggle(id, domain) }

        /** more-info-siren: the toggle; the tones, volume and duration open a view of their own ("More controls"). */
        val SIREN: MoreInfoPresenter = object : Adapter(setOf("siren"), build = { id, domain, _ -> buildToggle(id, domain) }) {
            override fun handOff(entityId: String, state: EntityState?): String? =
                MoreInfoRoute.entityGap(state)
                    ?: if (state.supports(SIREN_TONES or SIREN_VOLUME or SIREN_DURATION)) "siren's advanced controls" else null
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

        /** more-info-fan's speed; its preset menu, direction and oscillation are HA's ([MoreInfoGaps.fan]). */
        val FAN: MoreInfoPresenter = object : Adapter(setOf("fan"), build = { id, _, s -> buildFan(id, s) }) {
            override fun handOff(entityId: String, state: EntityState?): String? = MoreInfoRoute.entityGap(state) ?: MoreInfoGaps.fan(state)
        }

        /** A camera's dialog has no history (HA's `_shouldShowHistory`). */
        val CAMERA: MoreInfoPresenter = Adapter(setOf("camera"), hasHistoryTab = false) { id, _, _ -> buildCamera(id) }

        val CLIMATE: MoreInfoPresenter = Adapter(setOf("climate")) { id, _, _ -> buildClimate(id) }

        /**
         * The cover dialog before HA 2026.12 (2026.12's is [MoreInfoCoverView]): not registered, [MoreInfoCoverPresenter]
         * mounts it for an older release.
         */
        val COVER: MoreInfoPresenter = Adapter(setOf("cover")) { id, _, s -> buildCover(id, s) }

        /** more-info-lock's lock and unlock; a lock that opens has HA's Open button ([MoreInfoGaps.lock]). */
        val LOCK: MoreInfoPresenter = object : Adapter(setOf("lock"), build = { id, _, _ -> buildLock(id) }) {
            override fun handOff(entityId: String, state: EntityState?): String? = MoreInfoRoute.entityGap(state) ?: MoreInfoGaps.lock(state)
        }

        val MEDIA_PLAYER: MoreInfoPresenter = Adapter(setOf("media_player")) { id, _, _ -> buildMedia(id) }

        /** Drawn from HA's own parts (the state header, the modes select) inside its 24 px `.content`. */
        val ALARM: MoreInfoPresenter = Adapter(setOf("alarm_control_panel"), MoreInfoPadding.CONTENT) { id, _, s -> buildAlarm(id, s) }

        val ACTION: MoreInfoPresenter = Adapter(setOf("script")) { id, _, _ -> buildScript(id) }

        /**
         * A scene's dialog (#1894): HA lists `scene` among the domains with a dialog of their own but has no
         * more-info-scene, so `ha-more-info-info` draws its `state-card-scene` row (Activate) in `.content` and no
         * history, then more-info-content's members ([withMembers]).
         */
        val SCENE: MoreInfoPresenter = Adapter(setOf("scene"), MoreInfoPadding.CONTENT) { id, _, _ -> buildSceneRow(id) }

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

        /** HA's `SirenEntityFeature` bits behind its advanced controls. */
        private const val SIREN_TONES = 4
        private const val SIREN_VOLUME = 8
        private const val SIREN_DURATION = 16
    }

    /**
     * The header's title as HA's dialog names an entity (`computeEntityNameParts`): its area, device and own name, the
     * last one present on the `.main` line and the rest over it, joined by " ▸ ". Without a registry entry, the
     * friendly name alone.
     */
    private fun setTitle(id: String, s: EntityState?) {
        val parts = HaDisplay.nameParts(id, s?.friendlyName ?: id)
        val crumbs = listOfNotNull(parts.area, parts.device, parts.entity)
        val main = crumbs.lastOrNull() ?: id
        val crumb = crumbs.dropLast(1).joinToString(" ▸ ")
        if (titleView.text?.toString() != main) titleView.text = main
        if (breadcrumbView.text?.toString() != crumb) breadcrumbView.text = crumb
        breadcrumbView.visibility = if (crumb.isEmpty()) GONE else VISIBLE
        applyBreadcrumbWeight()
        (titleView.layoutParams as? LayoutParams)?.let { lp ->
            val top = ctx.px(if (crumb.isEmpty()) 22f else 34f)
            if (lp.topMargin != top) {
                lp.topMargin = top
                titleView.layoutParams = lp
            }
        }
        // TalkBack names the sheet by the whole name, as HA's dialog is labelled by its title.
        val full = crumbs.joinToString(" ")
        // The title last set is kept here: View's getter is API 28, and the setter runs only where it exists.
        if (full != paneTitle) {
            paneTitle = full
            if (dev.glassworks.platform.Platform.hasAccessibilityPaneTitle) panel.accessibilityPaneTitle = full
        }
    }

    /** The breadcrumb's weight for the signed-in user as known now ([moreInfoBreadcrumbWeight]). */
    private fun applyBreadcrumbWeight() {
        val crumbWeight = moreInfoBreadcrumbWeight(runCatching { ctx.haUser() }.getOrNull())
        if (crumbWeight != breadcrumbWeight) {
            breadcrumbWeight = crumbWeight
            breadcrumbView.cssTypeface = VitroFonts.typeface(ctx.context, crumbWeight, 14f)
        }
    }

    // ---- Domain views ----

    private fun buildLight(id: String, initial: EntityState?): (EntityState?) -> Unit {
        val stateLabel = bigState()
        val timeLabel = timeLabel()
        addCentered(stateLabel)
        addCentered(timeLabel, topDp = 4f)
        controlsGap()
        val caps = LightCaps.of(initial)
        val fallback = theme.activeColor("light")
        if (!caps.brightness) {
            val toggle = VerticalTogglePillView(ctx.context, fallback, theme.dark).apply {
                onToggle = { on -> optimisticToggle(id, "light", on) }
            }
            addPill(toggle)
            val power = circleButton("mdi:power", HaText.ui("ui.card.common.toggle"), 52f, 24f) { optimisticToggle(id, "light", ctx.store[id]?.state != "on") }
            addCentered(power, topDp = dockGap, widthDp = 52f, heightDp = 52f)
            controlsGap()
            return { s ->
                stateLabel.text = lightStateText(s)
                toggle.setOn(s?.state == "on")
                timeLabel.text = relativeTime(s)
            }
        }

        // The last real brightness (1..100 %) seen, so an optimistic `on` restores it instead of flashing 100%.
        var lastPct: Int? = initial?.takeIf { it.state == "on" }?.let { brightnessOf(it) }

        // The three center controls share one frame; the dock below switches between them.
        val center = FrameLayout(ctx.context)
        val slider = VerticalSliderPillView(ctx.context, initial?.lightTintColor() ?: fallback).apply {
            // Named for TalkBack, as HA names the slider (the attribute it sets).
            contentDescription = HaText.ui("ui.card.light.brightness")
            onChange = { pct -> stateLabel.text = if (pct <= 0) "Off" else "$pct%" }
            onRelease = { pct ->
                val data = JSONObject().put("entity_id", id)
                val bri = (pct * 255 / 100).coerceIn(1, 255)
                val next = ctx.store[id]?.let { cur ->
                    if (pct <= 0) cur.copy(state = "off") else cur.copy(state = "on", attributes = cur.attributes + ("brightness" to bri))
                }
                if (pct <= 0) ctx.callOptimistic(next, "light", "turn_off", data)
                else ctx.callOptimistic(next, "light", "turn_on", data.put("brightness", bri))
            }
        }
        center.addView(slider, LayoutParams(ctx.px(pillW), ctx.px(pillH), Gravity.CENTER))
        val wheel = if (caps.color) {
            RgbColorWheelView(ctx.context).apply {
                onRelease = { c -> setLightColor(id, c, null) }
                center.addView(this, LayoutParams(ctx.px(wheelDp), ctx.px(wheelDp), Gravity.CENTER))
            }
        } else {
            null
        }
        val minK = (initial?.attributes?.get("min_color_temp_kelvin") as? Number)?.toInt() ?: ColorTempSliderView.DEFAULT_MIN_K
        val maxK = (initial?.attributes?.get("max_color_temp_kelvin") as? Number)?.toInt() ?: ColorTempSliderView.DEFAULT_MAX_K
        val temp = if (caps.colorTemp) {
            ColorTempSliderView(ctx.context, minK, maxK).apply {
                // Named for TalkBack, as HA names the slider (the attribute it sets).
                contentDescription = HaText.ui("ui.card.light.color_temperature")
                onChange = { k -> stateLabel.text = "$k K" }
                onRelease = { k -> setLightColor(id, LightColor.kelvinToArgb(k), k) }
                center.addView(this, LayoutParams(ctx.px(pillW), ctx.px(pillH), Gravity.CENTER))
            }
        } else {
            null
        }
        body.addView(center, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(pillH)).apply { topMargin = ctx.px(controlGap) })

        // HA 2026's dock: power, a divider, then one button per control.
        var mode = LightMode.BRIGHTNESS
        val dock = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = ctx.px(6f)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = 999f * ctx.dp
                setColor(if (theme.dark) DOCK_DARK else DOCK_LIGHT)
            }
        }
        val dockSize = LinearLayout.LayoutParams(ctx.px(44f), ctx.px(44f))
        val powerIcon = MdiIconView(ctx.context)
        dock.addView(FrameLayout(ctx.context).apply {
            powerIcon.setIcon("mdi:power", theme.primaryTextColor)
            addView(powerIcon, LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
            isClickable = true
            ripple(this)
            contentDescription = HaText.ui("ui.card.common.toggle")
            setOnGuardedClick {
                val cur = ctx.store[id]
                val next = if (cur != null && cur.state in setOf("on", "off")) cur.copy(state = if (cur.state == "on") "off" else "on") else null
                ctx.callOptimistic(next, "light", "toggle", JSONObject().put("entity_id", id))
            }
        }, LinearLayout.LayoutParams(dockSize))
        val modeButtons = ArrayList<Pair<LightMode, LightModeButton>>()
        if (caps.color || caps.colorTemp) {
            dock.addView(View(ctx.context).apply { setBackgroundColor(theme.dividerColor) },
                LinearLayout.LayoutParams(ctx.px(1f).coerceAtLeast(1), ctx.px(24f)).apply {
                    marginStart = ctx.px(6f); marginEnd = ctx.px(6f)
                })
            val kinds = buildList {
                add(LightMode.BRIGHTNESS)
                if (caps.color) add(LightMode.COLOR)
                if (caps.colorTemp) add(LightMode.TEMP)
            }
            kinds.forEachIndexed { i, k ->
                val b = LightModeButton(ctx.context, k, theme)
                ripple(b)
                modeButtons += k to b
                dock.addView(b, LinearLayout.LayoutParams(dockSize).apply { if (i > 0) marginStart = ctx.px(4f) })
            }
        }
        fun showMode(m: LightMode) {
            val changed = m != mode
            mode = m
            slider.visibility = if (m == LightMode.BRIGHTNESS) VISIBLE else GONE
            wheel?.visibility = if (m == LightMode.COLOR) VISIBLE else GONE
            temp?.visibility = if (m == LightMode.TEMP) VISIBLE else GONE
            modeButtons.forEach { (k, b) -> b.chosen = k == m }
            // `light-main-control-changed`: the members' tiles take the matching feature (more-info-content).
            members?.mainControl = when (m) {
                LightMode.BRIGHTNESS -> MoreInfoMembers.BRIGHTNESS
                LightMode.COLOR -> MoreInfoMembers.COLOR
                LightMode.TEMP -> MoreInfoMembers.COLOR_TEMP
            }
            if (changed) {
                when (m) {
                    LightMode.BRIGHTNESS -> slider
                    LightMode.COLOR -> wheel
                    LightMode.TEMP -> temp
                }?.let(::fadeIn)
            }
        }
        modeButtons.forEach { (k, b) -> b.setOnGuardedClick { showMode(k); updater?.invoke(ctx.store[id]) } }
        showMode(LightMode.BRIGHTNESS)
        addCentered(dock, topDp = dockGap)

        // Favorite colors: warm whites always, the colored row when the light takes RGB.
        if (caps.color || caps.colorTemp) {
            val grid = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            val rows = if (caps.color) listOf(FAVORITES_WARM, FAVORITES_COLOR) else listOf(FAVORITES_WARM)
            rows.forEachIndexed { r, favorites ->
                val row = LinearLayout(ctx.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                }
                favorites.forEachIndexed { i, fav ->
                    val dot = View(ctx.context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(fav.color)
                            setStroke(ctx.px(1f).coerceAtLeast(1), theme.dividerColor)
                        }
                        isClickable = true
                        ripple(this)
                        contentDescription = fav.name
                        setOnGuardedClick {
                            if (caps.color) setLightColor(id, fav.color, null)
                            else setLightColor(id, LightColor.kelvinToArgb(fav.kelvin ?: 2700), fav.kelvin ?: 2700)
                        }
                    }
                    row.addView(dot, LinearLayout.LayoutParams(ctx.px(42f), ctx.px(42f)).apply {
                        if (i > 0) marginStart = ctx.px(16f)
                    })
                }
                grid.addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (r > 0) topMargin = ctx.px(14f)
                })
            }
            addCentered(grid, topDp = 24f)
        }
        controlsGap()

        return { s ->
            val tint = s?.lightTintColor() ?: fallback
            slider.setActiveColor(tint)
            val on = s?.state == "on"
            val pct = if (on) brightnessOf(s) else null
            val kelvin = (s?.attributes?.get("color_temp_kelvin") as? Number)?.toInt()
            val busy = slider.adjusting || wheel?.dragging == true || temp?.adjusting == true
            if (!busy) {
                stateLabel.text = if (mode == LightMode.TEMP && on && kelvin != null) "$kelvin K" else lightStateText(s)
            }
            slider.active = on
            when {
                !on -> slider.setPercent(0)
                pct != null -> {
                    lastPct = pct
                    slider.setPercent(pct)
                }
                // Optimistic `on` before HA reports `brightness`: restore the last level, or hold still until the
                // real value lands; never flash to 100%.
                else -> lastPct?.let { slider.setPercent(it) }
            }
            (s?.attributes?.get("rgb_color") as? List<*>)?.let { rgb ->
                val c = rgb.take(3).map { (it as? Number)?.toInt() ?: 0 }
                if (c.size == 3) wheel?.setColor(LightColor.pack(c[0], c[1], c[2]))
            }
            kelvin?.let { temp?.setKelvin(it) }
            timeLabel.text = relativeTime(s)
        }
    }

    /** Sets a light's color (and color temperature, when [kelvin] is given) optimistically, then calls HA. */
    private fun setLightColor(id: String, color: Int, kelvin: Int?) {
        val rgb = listOf(LightColor.red(color), LightColor.green(color), LightColor.blue(color))
        var next: EntityState? = null
        ctx.store[id]?.let { cur ->
            val attrs = cur.attributes.toMutableMap()
            attrs["rgb_color"] = rgb
            if (kelvin != null) {
                attrs["color_temp_kelvin"] = kelvin
                attrs["color_mode"] = "color_temp"
            } else {
                attrs.remove("color_temp_kelvin")
                attrs.remove("color_temp")
                attrs["color_mode"] = "rgb"
            }
            next = cur.copy(state = "on", attributes = attrs)
        }
        val data = JSONObject().put("entity_id", id)
        if (kelvin != null) data.put("color_temp_kelvin", kelvin)
        else data.put("rgb_color", JSONArray().put(rgb[0]).put(rgb[1]).put(rgb[2]))
        ctx.callOptimistic(next, "light", "turn_on", data)
    }

    /** A light's real brightness as 1..100 %, or null while HA hasn't reported one (off, or an optimistic `on`). */
    private fun brightnessOf(s: EntityState?): Int? {
        val raw = (s?.attributes?.get("brightness") as? Number)?.toDouble() ?: return null
        if (raw <= 0.0) return null
        return s.brightnessPct?.coerceIn(1, 100)
    }

    private fun lightStateText(s: EntityState?): String {
        val on = s?.state == "on"
        val pct = if (on) brightnessOf(s) else null
        return when {
            s == null -> HaText.ui("state.default.unknown")
            s.isUnavailable -> s.formattedState()
            on && pct != null -> HaFormat.formatNumber(pct) + HaFormat.blankBeforePercent(HaLocale.current) + "%"
            else -> s.plainState()
        }
    }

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

    private fun buildFan(id: String, initial: EntityState?): (EntityState?) -> Unit {
        if (!MoreInfoControlShape.fanSupportsSpeed(initial)) return buildToggle(id, "fan")
        val stateLabel = bigState()
        val timeLabel = timeLabel()
        addCentered(stateLabel)
        addCentered(timeLabel, topDp = 4f)
        controlsGap()
        val slider = VerticalSliderPillView(ctx.context, theme.activeColor("fan")).apply {
            // Named for TalkBack, as HA names the slider (the attribute it sets).
            contentDescription = "Speed"
            onChange = { pct -> stateLabel.text = if (pct <= 0) "Off" else "$pct%" }
            onRelease = { pct ->
                ctx.callService("fan", "set_percentage", JSONObject().put("entity_id", id).put("percentage", pct), null)
            }
        }
        addPill(slider)
        val power = circleButton("mdi:power", HaText.ui("ui.card.common.toggle"), 52f, 24f) { optimisticToggle(id, "fan", ctx.store[id]?.state != "on") }
        addCentered(power, topDp = dockGap, widthDp = 52f, heightDp = 52f)
        controlsGap()
        var lastPct: Int? = initial?.takeIf { it.state == "on" }?.let { (it.attributes["percentage"] as? Number)?.toInt() }?.takeIf { it > 0 }
        return { s ->
            val on = s?.state == "on"
            val pct = (s?.attributes?.get("percentage") as? Number)?.toInt()?.takeIf { it > 0 }
            if (!slider.adjusting) {
                stateLabel.text = when {
                    s == null -> HaText.ui("state.default.unknown")
                    s.isUnavailable -> s.formattedState()
                    on && pct != null -> "$pct%"
                    on -> "On"
                    else -> "Off"
                }
            }
            slider.active = on
            when {
                !on -> slider.setPercent(0)
                pct != null -> {
                    lastPct = pct
                    slider.setPercent(pct)
                }
                // Optimistic `on` before HA reports `percentage`: no flash to 100%.
                else -> lastPct?.let { slider.setPercent(it) }
            }
            timeLabel.text = relativeTime(s)
        }
    }

    private fun buildLock(id: String): (EntityState?) -> Unit {
        val stateLabel = bigState()
        val timeLabel = timeLabel()
        addCentered(stateLabel)
        addCentered(timeLabel, topDp = 4f)
        controlsGap()
        // One lock write at a time: a second tap while one is pending would make the rollbacks restore each other's
        // optimistic states. Kept per entity outside these controls ([PENDING_LOCK_WRITES]): switching to History and
        // back rebuilds them, and must not release the guard while the write is out.
        val pill = VerticalTogglePillView(ctx.context, theme.activeColor("lock"), theme.dark).apply {
            onToggle = toggle@{ locked ->
                val reset = { setOn(ctx.store[id]?.state.let { it == "locked" || it == "locking" }) }
                if (PENDING_LOCK_WRITES.containsKey(id)) {
                    reset()
                    return@toggle
                }
                val send = { code: String? ->
                    // This write's own token: a late answer settles it alone, never a newer write for the lock.
                    val write = Any()
                    PENDING_LOCK_WRITES[id] = write
                    val before = ctx.store[id]
                    val optimistic = before?.copy(state = if (locked) "locked" else "unlocked")
                    optimistic?.let { ctx.store.putLocal(it) }
                    val data = JSONObject().put("entity_id", id)
                    if (!code.isNullOrEmpty()) data.put("code", code)
                    val msg = JSONObject().put("type", "call_service").put("domain", "lock")
                        .put("service", if (locked) "lock" else "unlock").put("service_data", data)
                    // Settled once: by HA's answer or, without one, after LOCK_WRITE_TIMEOUT_MS.
                    fun settle(rollBack: Boolean) {
                        if (PENDING_LOCK_WRITES[id] !== write) return
                        PENDING_LOCK_WRITES.remove(id)
                        // Put back the state from before the optimistic flip, unless a newer state from HA has
                        // replaced the flip meanwhile (that one is the truth).
                        if (rollBack && before != null && ctx.store[id] === optimistic) ctx.store.putLocal(before)
                    }
                    ctx.callWs(msg) { ok, _, error ->
                        // A lost connection says nothing about the lock (HA may have run it): the flip stays until
                        // the reconnect's snapshot brings the real state. Only a refusal rolls back.
                        val code = error?.optString("code")
                        val unknown = code == HaDashboardClient.DISCONNECTED
                        ctx.main.post { settle(rollBack = !ok && !unknown) }
                    }
                    // No answer while connected: HA would have reported a change by now, so the lock is as it was.
                    ctx.main.postDelayed({ settle(rollBack = true) }, LOCK_WRITE_TIMEOUT_MS)
                    Unit
                }
                // A lock with a `code_format` asks for its code first, as HA's more-info does. Cancelled, the pill
                // (which already moved) goes back to the lock's state.
                if (ctx.store[id]?.attributes?.get("code_format") != null) {
                    val label = if (locked) HaText.ui("ui.card.lock.lock") else HaText.ui("ui.card.lock.unlock")
                    HaCodeDialog.ask(ctx, "text", label, label, onCancel = reset) { send(it) }
                } else {
                    send(null)
                }
            }
        }
        addPill(pill)
        controlsGap()
        return { s ->
            stateLabel.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
            pill.setOn(s?.state == "locked" || s?.state == "locking")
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

        fun setPosition(pos: Int) {
            val next = ctx.store[id]?.let { cur ->
                cur.copy(state = if (pos > 0) "open" else "closed", attributes = cur.attributes + ("current_position" to pos))
            }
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
                stateLabel.text = s?.formattedState() ?: HaText.ui("state.default.unknown")
                timeLabel.text = relativeTime(s)
            }
        }

        val center = FrameLayout(ctx.context)
        val slider = VerticalCoverSliderView(ctx.context).apply {
            // Named for TalkBack, as HA names the slider (the attribute it sets).
            contentDescription = HaText.ui("ui.card.cover.position")
            onChange = { pct -> stateLabel.text = VerticalCoverSliderView.stateText(pct) }
            onRelease = { pct -> setPosition(pct) }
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
        // Nothing to switch to: a cover that only sets a position.
        if (actions.isEmpty()) switcher.visibility = GONE

        val presets = LinearLayout(ctx.context).apply { orientation = LinearLayout.HORIZONTAL }
        COVER_PRESETS.forEachIndexed { i, p ->
            presets.addView(pillLabel("$p%", false) { setPosition(p) },
                LinearLayout.LayoutParams(0, ctx.px(44f), 1f).apply { if (i > 0) marginStart = ctx.px(8f) })
        }
        body.addView(presets, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(20f) })
        controlsGap()

        return { s ->
            val pos = (s?.attributes?.get("current_position") as? Number)?.toInt()
            if (!slider.adjusting) {
                stateLabel.text = when {
                    s == null -> HaText.ui("state.default.unknown")
                    s.isUnavailable -> s.formattedState()
                    pos != null && s.state in setOf("open", "closed") -> VerticalCoverSliderView.stateText(pos)
                    else -> s.formattedState()
                }
            }
            slider.setPercent(pos ?: 0)
            timeLabel.text = relativeTime(s)
        }
    }

    private fun selectedFill(): Int = if (theme.dark) Color.WHITE else SELECTED_DARK
    private fun selectedIcon(): Int = if (theme.dark) SELECTED_DARK else Color.WHITE

    private fun buildClimate(id: String): (EntityState?) -> Unit {
        val unit = ThermostatCardView.temperatureUnit(ctx)
        val caption = text(13f, theme.secondaryTextColor).apply {
            gravity = Gravity.CENTER
            this.text = "Current temperature"
        }
        val current = text(22f, theme.primaryTextColor, Inter.MEDIUM).apply { gravity = Gravity.CENTER }
        addCentered(caption, topDp = 4f)
        addCentered(current, topDp = 4f)
        controlsGap()

        val dial = ThermostatDialView(ctx, unit, showCurrentInDial = false).apply {
            onCommit = commit@{ t ->
                val s = ctx.store[id]
                // Only while the store still holds a single target: not after HA moved to a range (its state, not the
                // dial's last bind), and not for an entity the store no longer has.
                if (s == null || ClimateTargets.of(s.attributes).value == null) return@commit
                ctx.callOptimistic(ClimateTargets.withValue(s, t), "climate", "set_temperature", JSONObject().put("entity_id", id).put("temperature", t))
            }
            onRangeCommit = { handle, low, high ->
                // Finished against the entity as the store holds it now: HA's newer other end wins.
                val s = ctx.store[id]
                ClimateTargets.rangeToSend(handle, low, high, s)?.let { (lo, hi) ->
                    ctx.callOptimistic(ClimateTargets.withRange(s, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(id, lo, hi))
                }
            }
        }
        val dialFrame = FrameLayout(ctx.context)
        dialFrame.addView(dial, LayoutParams(MATCH_PARENT, ctx.px(dialDp)))
        val steppers = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun stepBtn(icon: String, sign: Int) = FrameLayout(ctx.context).apply {
            addView(MdiIconView(ctx.context).apply { setIcon(icon, theme.primaryTextColor) },
                LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
            contentDescription = ThermostatCardView.stepperLabel(sign, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(ctx.px(1f).coerceAtLeast(1), CardSurface.withAlpha(theme.secondaryTextColor, 0.5f))
            }
            isClickable = true
            ripple(this)
            setOnGuardedClick { dial.nudge(sign) }
        }
        val minus = stepBtn("mdi:minus", -1)
        val plus = stepBtn("mdi:plus", 1)
        // A range: the − and + move the selected end, named after it and outlined in its color while it runs.
        fun styleSteppers() {
            val handle = dial.selected.takeIf { dial.isRange }
            val outline = handle?.let { dial.handleColor(it) }?.takeIf { it != theme.secondaryTextColor }
                ?: CardSurface.withAlpha(theme.secondaryTextColor, 0.5f)
            for ((view, sign) in listOf(minus to -1, plus to 1)) {
                view.contentDescription = ThermostatCardView.stepperLabel(sign, handle)
                (view.background as? GradientDrawable)?.setStroke(ctx.px(1f).coerceAtLeast(1), outline)
            }
        }
        dial.onSelect = { styleSteppers() }
        steppers.addView(minus, LinearLayout.LayoutParams(ctx.px(44f), ctx.px(44f)).apply { marginEnd = ctx.px(20f) })
        steppers.addView(plus, LinearLayout.LayoutParams(ctx.px(44f), ctx.px(44f)))
        dialFrame.addView(steppers, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        body.addView(dialFrame, LinearLayout.LayoutParams(MATCH_PARENT, ctx.px(dialDp)).apply { topMargin = ctx.px(dialGap) })
        controlsGap()

        val controls = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val modeBtn = infoPill("Mode")
        val presetBtn = infoPill("Preset")
        controls.addView(modeBtn.root, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(56f)))
        controls.addView(presetBtn.root, LinearLayout.LayoutParams(WRAP_CONTENT, ctx.px(56f)).apply { marginStart = ctx.px(12f) })
        addCentered(controls, topDp = dockGap)

        modeBtn.root.setOnGuardedClick { v ->
            val modes = listAttr(ctx.store[id], "hvac_modes")
            showMenu(v, modes.map { humanize(it) }) { i ->
                val m = modes[i]
                ctx.callOptimistic(ctx.store[id]?.copy(state = m), "climate", "set_hvac_mode", JSONObject().put("entity_id", id).put("hvac_mode", m))
            }
        }
        presetBtn.root.setOnGuardedClick { v ->
            val presets = listAttr(ctx.store[id], "preset_modes")
            showMenu(v, presets.map { humanize(it) }) { i ->
                val p = presets[i]
                val next = ctx.store[id]?.let { it.copy(attributes = it.attributes + ("preset_mode" to p)) }
                ctx.callOptimistic(next, "climate", "set_preset_mode", JSONObject().put("entity_id", id).put("preset_mode", p))
            }
        }

        return { s ->
            val attrs = s?.attributes.orEmpty()
            val mode = s?.state ?: "off"
            val targets = ClimateTargets.of(attrs)
            dial.bind(
                min = (attrs["min_temp"] as? Number)?.toDouble() ?: 7.0,
                max = (attrs["max_temp"] as? Number)?.toDouble() ?: 35.0,
                step = ClimateTargets.stepOf(attrs, unit),
                current = (attrs["current_temperature"] as? Number)?.toDouble(),
                target = targets.value,
                mode = mode,
                action = attrs["hvac_action"] as? String,
                stateLabel = s?.let { dev.glassworks.engine.vitro.data.HaDisplay.stateLabel(it) }.orEmpty(),
                low = targets.low,
                high = targets.high,
                // As the dashboard's dial: one mode (heat, cool) fills from the start, several (auto) draw the segment
                // from the current temperature to the target.
                hvacModes = (attrs["hvac_modes"] as? List<*>)?.mapNotNull { it?.toString() }.orEmpty(),
            )
            styleSteppers()
            current.text = (attrs["current_temperature"] as? Number)?.toDouble()
                ?.let { HaFormat.formatNumberWithUnit(it, unit) } ?: "–"
            modeBtn.icon.setIcon(ThermostatCardView.modeIcon(mode), theme.primaryTextColor)
            modeBtn.value.text = if (s == null) "Unknown" else humanize(mode).replace("Heat cool", "Heat/Cool")
            val presets = listAttr(s, "preset_modes")
            presetBtn.root.visibility = if (presets.isEmpty()) GONE else VISIBLE
            presetBtn.icon.setIcon("mdi:tune", theme.primaryTextColor)
            presetBtn.value.text = (attrs["preset_mode"] as? String)?.let { humanize(it) } ?: HaText.ui("ui.common.none")
        }
    }

    private class InfoPill(val root: LinearLayout, val icon: MdiIconView, val value: TextView)

    /** HA 2026's rounded control button: an icon, then a small caption over the current value. */
    private fun infoPill(caption: String): InfoPill {
        val icon = MdiIconView(ctx.context)
        // ha-control-select-menu's `.content p`: `overflow: hidden; white-space: nowrap; text-overflow: ellipsis`
        // (ha-control-select-menu.ts:216-223).
        val value = text(14f, theme.primaryTextColor, Inter.MEDIUM, cut = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val root = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.px(16f), 0, ctx.px(20f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 16f * ctx.dp
                setColor(if (theme.dark) DOCK_DARK else DOCK_LIGHT)
            }
            isClickable = true
            ripple(this, 16f * ctx.dp)
            contentDescription = caption
            addView(icon, LinearLayout.LayoutParams(ctx.px(22f), ctx.px(22f)).apply { marginEnd = ctx.px(12f) })
            addView(LinearLayout(ctx.context).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(11f, theme.secondaryTextColor).apply { this.text = caption })
                addView(value, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(2f) })
            })
        }
        return InfoPill(root, icon, value)
    }

    private fun showMenu(anchor: View, labels: List<String>, onPick: (Int) -> Unit) {
        if (labels.isEmpty()) return
        val menu = PopupMenu(ctx.context, anchor)
        labels.forEachIndexed { i, l -> menu.menu.add(0, i, i, l) }
        menu.setOnMenuItemClickListener { item ->
            anchor.sheetGuarded("action") { onPick(item.itemId) }
            true
        }
        menu.show()
    }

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
        val screenH = ctx.context.resources.configuration.screenHeightDp.toFloat()
        val selectH = (screenH * 0.45f).coerceIn(maxOf(200f, n * 80f), maxOf(320f, n * 80f))
        addCentered(select, widthDp = 130f, heightDp = selectH)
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
        val disarm = text(14f, theme.primaryTextColor, Inter.MEDIUM).apply {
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
            val color = alarmColor(st)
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
        ThemeResolver.parseColor(theme.vars["disabled-color"]?.let { ThemeResolver.resolveValue(it, theme.vars, 0) })
            ?: if (theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()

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
        ctx.callWs(JSONObject().put("type", "config/entity_registry/get").put("entity_id", id)) { ok, result, _ ->
            val defaultCode = (result as? JSONObject)?.takeIf { ok }?.optJSONObject("options")?.optJSONObject("alarm_control_panel")
                ?.opt("default_code")?.takeIf { it != JSONObject.NULL && it.toString().isNotEmpty() }
            ctx.main.post {
                if (dismissed) return@post revert()
                if (defaultCode != null) return@post send(null)
                val title = if (mode == "disarmed") HaText.ui("ui.card.alarm_control_panel.disarm") else HaText.ui("ui.card.alarm_control_panel.arm")
                HaCodeDialog.ask(ctx, s.attributes["code_format"]?.toString(), title, title, onCancel = revert) { send(it) }
            }
        }
    }

    private fun buildMedia(id: String): (EntityState?) -> Unit {
        val title = text(20f, theme.primaryTextColor, Inter.MEDIUM).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        }
        val artist = text(15f, theme.secondaryTextColor).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        val state = text(13f, theme.secondaryTextColor, Inter.MEDIUM).apply { gravity = Gravity.CENTER }
        body.addView(title, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(12f) })
        body.addView(artist, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(4f) })
        body.addView(state, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(4f) })

        fun media(service: String) = ctx.callService("media_player", service, JSONObject().put("entity_id", id), null)
        val transport = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val playIcon = MdiIconView(ctx.context)
        val play = circleButton(playIcon, "mdi:play", HaText.ui("ui.card.media_player.media_play"), 64f, 30f) { media("media_play_pause") }
        transport.addView(circleButton("mdi:skip-previous", HaText.ui("ui.card.media_player.media_previous_track"), 52f, 24f) { media("media_previous_track") },
            LinearLayout.LayoutParams(ctx.px(52f), ctx.px(52f)))
        transport.addView(play, LinearLayout.LayoutParams(ctx.px(64f), ctx.px(64f)).apply {
            marginStart = ctx.px(20f); marginEnd = ctx.px(20f)
        })
        transport.addView(circleButton("mdi:skip-next", HaText.ui("ui.card.media_player.media_next_track"), 52f, 24f) { media("media_next_track") },
            LinearLayout.LayoutParams(ctx.px(52f), ctx.px(52f)))
        addCentered(transport, topDp = 20f)

        val volumeRow = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        var tracking = false
        // The volume HA reported last, or the one sent since: what a dropped key edit shows again.
        var bound = -1
        fun setVolume(percent: Int) {
            bound = percent
            ctx.callService("media_player", "volume_set", JSONObject().put("entity_id", id).put("volume_level", percent / 100.0), null)
        }
        // HA's slider sends a key edit when its key comes up (`keyup`), as a drag on release: a held arrow is one call.
        var keyEdit = 0
        var keyFrom = 0
        val volume = object : SeekBar(ctx.context) {
            override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
                if (keyEdit == 0) keyFrom = progress
                val wasEdit = keyEdit
                keyEdit = keyCode
                val moved = super.onKeyDown(keyCode, event)
                // A key the bar didn't take (focus moves on): no edit, unless it's the held one's repeat.
                if (!moved && wasEdit != keyCode) keyEdit = wasEdit
                return moved
            }

            override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
                if (keyEdit == 0 || keyCode != keyEdit) return super.onKeyUp(keyCode, event)
                keyEdit = 0
                if (event.isCanceled) progress = if (bound >= 0) bound else keyFrom else if (progress != keyFrom) setVolume(progress)
                return true
            }

            override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
                super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
                // Focus left mid-edit: nothing is sent, HA's volume shows again.
                if (!gainFocus && keyEdit != 0) {
                    keyEdit = 0
                    progress = if (bound >= 0) bound else keyFrom
                }
            }
        }.apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    // TalkBack's steps go to HA at once (outside any touch or key). A held key sends when it comes up, a drag on release.
                    if (fromUser && !tracking && keyEdit == 0) volumeRow.sheetGuarded("action") { setVolume(progress) }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { tracking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    tracking = false
                    setVolume(sb?.progress ?: return)
                }
            })
        }
        volumeRow.addView(MdiIconView(ctx.context).apply { setIcon("mdi:volume-high", theme.secondaryTextColor) },
            LinearLayout.LayoutParams(ctx.px(22f), ctx.px(22f)).apply { marginEnd = ctx.px(8f) })
        volumeRow.addView(volume, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        body.addView(volumeRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(24f) })

        // HA 2026.12's `.controls-row`, 24 px under the volume: Stop, when play or pause is the main control
        // (`secondaryStop`), a 48 px round icon button on `--ha-color-fill-neutral-quiet-resting` (neutral-05 dark,
        // neutral-95 light) with its icon in `--ha-color-on-neutral-quiet`. The row's other controls (browse, join,
        // source, sound mode) aren't drawn by the sheet, in either release.
        val stopIcon = MdiIconView(ctx.context)
        val stop = circleButton(stopIcon, "mdi:stop", HaText.ui("ui.card.media_player.media_stop"), 48f, 24f) { media("media_stop") }
        stopIcon.setIcon("mdi:stop", ThemeResolver.parseColor(theme.vars["ha-color-on-neutral-quiet"])
            ?: if (theme.dark) 0xFFB1B1B1.toInt() else 0xFF7A7A7A.toInt())
        (stop.background as GradientDrawable).setColor(ThemeResolver.parseColor(theme.vars["ha-color-fill-neutral-quiet-resting"])
            ?: if (theme.dark) 0xFF141414.toInt() else 0xFFF3F3F3.toInt())
        val controlsRow = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(stop, LinearLayout.LayoutParams(ctx.px(48f), ctx.px(48f)))
        }
        body.addView(controlsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(24f) })

        return { s ->
            val playing = s?.state == "playing"
            title.text = (s?.attributes?.get("media_title") as? String)?.takeIf { it.isNotBlank() } ?: s?.friendlyName ?: id
            val a = (s?.attributes?.get("media_artist") as? String)?.takeIf { it.isNotBlank() }
            artist.text = a.orEmpty()
            artist.visibility = if (a == null) GONE else VISIBLE
            state.text = listOf(s?.formattedState().orEmpty(), relativeTime(s)).filter { it.isNotEmpty() }.joinToString(" · ")
            playIcon.setIcon(if (playing) "mdi:pause" else "mdi:play", theme.primaryTextColor)
            play.contentDescription = HaText.ui(if (playing) "ui.card.media_player.media_pause" else "ui.card.media_player.media_play")
            val level = (s?.attributes?.get("volume_level") as? Number)?.toDouble()?.takeIf { it.isFinite() }
            volumeRow.visibility = if (level == null) GONE else VISIBLE
            if (level != null) bound = (level * 100).roundToInt()
            if (level != null && !tracking && keyEdit == 0) volume.progress = bound
            controlsRow.visibility = if (s != null && HaRelease.is202612(ctx.haConfig()) && MediaControlCardView.secondaryStop(s)) VISIBLE else GONE
        }
    }

    /** `state-card-content` for a scene ([MoreInfoStateCard]), 16 px over what follows it. */
    private fun buildSceneRow(id: String): (EntityState?) -> Unit {
        val card = MoreInfoStateCard(ctx, id)
        body.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(16f) })
        return { s -> card.bind(s) }
    }

    private fun buildScript(id: String): (EntityState?) -> Unit {
        val timeLabel = timeLabel()
        val button = text(16f, Color.WHITE, Inter.MEDIUM).apply {
            this.text = HaText.ui("ui.card.script.run")
            gravity = Gravity.CENTER
            setPadding(ctx.px(36f), 0, ctx.px(36f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(theme.primaryColor)
            }
            isClickable = true
            ripple(this)
            // A script with fields never runs from here without them: HA's own dialog, with their form, takes More
            // Info for such a script (VitroView.openMoreInfo), and this sheet doesn't start it.
            setOnGuardedClick { EntityRowControls.runScript(ctx, id, onFields = {}) }
        }
        addCentered(button, topDp = 24f, heightDp = 52f)
        addCentered(timeLabel, topDp = 12f)
        return { s -> timeLabel.text = relativeTime(s) }
    }

    private fun buildCamera(id: String): (EntityState?) -> Unit {
        val image = AspectImageView(ctx.context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = 16f * ctx.dp
                setColor(CardSurface.withAlpha(theme.primaryTextColor, 0.06f))
            }
            clipToOutline = true
        }
        // The live players' views, over the still, in its rounded shape. The feed starts once the sheet is in a window
        // that shows, pauses while the window is hidden (the screen off, the app in the background) and goes on when it
        // shows again, as on the picture cards.
        var feedRef: LiveCameraFeed? = null
        // Posted, so the first state bind lands first; until then the feed waits.
        var bound = false
        var open = true
        var started = false
        var windowVisible = false
        fun follow() {
            val f = feedRef ?: return
            if (!open || !bound) return
            runCatching {
                if (windowVisible) {
                    if (!started) {
                        started = true
                        f.start()
                    } else {
                        f.setActive(true)
                    }
                } else if (started) {
                    f.setActive(false)
                }
            }
        }
        val streamHost = object : FrameLayout(ctx.context) {
            override fun onAttachedToWindow() {
                super.onAttachedToWindow()
                // Android calls back on attach only when the window isn't GONE: read it here.
                windowVisible = windowVisibility == VISIBLE
                follow()
            }

            override fun onWindowVisibilityChanged(visibility: Int) {
                super.onWindowVisibilityChanged(visibility)
                windowVisible = visibility == VISIBLE
                follow()
            }
        }.apply {
            background = GradientDrawable().apply {
                cornerRadius = 16f * ctx.dp
                setColor(Color.TRANSPARENT)
            }
            clipToOutline = true
        }
        val frame = FrameLayout(ctx.context).apply {
            addView(image, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(streamHost, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(liveBadge(), LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = ctx.px(10f); marginEnd = ctx.px(10f)
            })
        }
        body.addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(8f) })
        val status = text(14f, theme.secondaryTextColor, Inter.MEDIUM)
        body.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(12f) })

        var picture: String? = ctx.store[id]?.entityPicture
        // HA's ha-camera-stream (WebRTC, HLS, then MJPEG), snapshots every 1.5 s if none plays.
        // It comes first for a video slot: with every slot held by the cards behind, it takes one of theirs.
        val feed = LiveCameraFeed(ctx, id, { picture }, host = streamHost, cardType = "more-info", foreground = true, still = image) { bmp ->
            image.setImageBitmap(bmp)
        }
        feedRef = feed
        releasers += {
            open = false
            feed.stop()
        }
        ctx.main.post {
            bound = true
            follow()
        }
        return { s ->
            picture = s?.entityPicture
            val label = when (s?.state) {
                null -> HaText.ui("state.default.unknown")
                "idle" -> "Idle"
                "streaming" -> "Streaming"
                "recording" -> "Recording"
                else -> s.formattedState()
            }
            status.text = listOf(label, relativeTime(s)).filter { it.isNotEmpty() }.joinToString(" · ")
        }
    }

    /** The green `LIVE` pill over the camera picture. */
    private fun liveBadge(): LinearLayout = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.px(8f), ctx.px(4f), ctx.px(10f), ctx.px(4f))
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(0xE62E7D32.toInt())
        }
        addView(View(ctx.context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }, LinearLayout.LayoutParams(ctx.px(6f), ctx.px(6f)).apply { marginEnd = ctx.px(6f) })
        addView(text(11f, Color.WHITE, Inter.MEDIUM).apply {
            this.text = "LIVE"
            setCssLetterSpacing(0.08f)
        })
    }

    /**
     * HA's More Info for a sensor (and any domain without controls of its own): `state-card-content`'s row (the state
     * badge, the entity's name over how long ago it changed, the state on the right), then `ha-more-info-history`
     * ([MoreInfoHistoryView]). Without [stateRow], the History tab of a domain with controls.
     */
    private fun buildSensor(id: String, stateRow: Boolean): (EntityState?) -> Unit {
        val side = ctx.px(24f)
        var update: (EntityState?) -> Unit = {}
        // computeShowLogBookComponent: the Activity section after the history (`ha-more-info-logbook`).
        val logbook = HaLogbook.shows(id, ctx.store[id], ctx.haConfig())
        if (stateRow) {
            // state-info: a 40 px badge with its 24 px icon, the name (16.8 px line) over the time (22.4 px line).
            val row = LinearLayout(ctx.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badge = FrameLayout(ctx.context)
            val icon = MdiIconView(ctx.context)
            badge.addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            row.addView(badge, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)))
            val labels = LinearLayout(ctx.context).apply { orientation = LinearLayout.VERTICAL }
            val name = cssText(ctx, 14f, theme.primaryTextColor).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            val time = cssText(ctx, 14f, theme.secondaryTextColor).apply {
                maxLines = 1
                // `.time-ago { text-overflow: ellipsis }`, as the name.
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
            }
            labels.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, Math.round(16.8f * ctx.dp)))
            labels.addView(time, LinearLayout.LayoutParams(MATCH_PARENT, Math.round(22.4f * ctx.dp)))
            val number = id.substringBefore('.') in NUMBER_DOMAINS
            val value = cssText(ctx, 14f, theme.primaryTextColor).apply {
                maxLines = 1
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
            }
            var control: EntityRowControls.Control? = null
            var stateCard: MoreInfoStateCard? = null
            if (number) {
                // state-card-number / state-card-input_number: state-info, then the slider and its state (or the box)
                // in the `.flex` that takes the rest of the row.
                row.removeView(badge)
                val card = StateCardRow(ctx.context, badge, labels, ctx.dp)
                val c = EntityRowControls.stateCardNumber(ctx, id, { HaDisplay.nameParts(id, ctx.store[id]?.friendlyName ?: id).let { it.entity ?: it.device ?: id } },
                    rowWidthCss = { card.rowWidthPx / ctx.dp }, flexWidthCss = { card.flexWidthPx / ctx.dp })
                control = c
                card.setControl(c.view)
                body.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    marginStart = side
                    marginEnd = side
                    if (historyLoaded() || logbook) bottomMargin = ctx.px(16f)
                })
            } else {
                // Every other domain's row ([MoreInfoStateCard]): the state on the right, or a select's menu, a button's
                // Press, an alert's toggle, an event's time and type.
                val card = MoreInfoStateCard(ctx, id)
                stateCard = card
                body.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    marginStart = side
                    marginEnd = side
                    if (historyLoaded() || logbook) bottomMargin = ctx.px(16f)
                })
            }
            update = update@{ s ->
                stateCard?.let { it.bind(s); return@update }
                control?.update?.invoke(s)
                // state-info's state-badge (`stateColor`): an active entity in its state's color (a tracker at home
                // green), anything else in the icon color.
                val tint = s?.takeIf { it.isActive }?.let { HaStateColor.of(ctx, it) } ?: theme.stateIconColor
                icon.setIcon(MdiIcons.resolveIconName(null, s), tint)
                // formatEntityName(stateObj, { type: "entity" }): the entity's own name, else its device's.
                val parts = HaDisplay.nameParts(id, s?.friendlyName ?: id)
                name.text = parts.entity ?: parts.device ?: s?.friendlyName ?: id
                // No age without a last change (0: HA never sent one), as ha-relative-time shows nothing then. state-info's
                // is `capitalize`d (state-info.ts): "Yesterday", where a tile's reads "yesterday".
                time.text = s?.takeIf { it.lastChanged > 0.0 }?.let { HaFormat.capitalize(HaFormat.relativeTime((it.lastChanged * 1000).toLong(), ctx.now())) }.orEmpty()
                value.text = s?.let { MoreInfoStateHeader.stateCardDisplay(it, ctx.now()) } ?: HaText.ui("state.default.unknown")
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
            body.addView(history, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (stateRow) bottomMargin = ctx.px(16f) })
        }
        if (!logbook) return update
        val view = if (stateRow) "info" else "history"
        val cfg = ctx.context.resources.configuration
        val activity = MoreInfoLogbookView(ctx, id, MoreInfoLogbookView.capped(cfg.screenWidthDp, cfg.screenHeightDp),
            onEntry = {
                // HA's row opens its logbook detail dialog (the entry, its cause, the run's trace), which only HA's
                // frontend has: its More Info dialog takes over, on the view the entry is in.
                inFrontend?.invoke(id, view, "More Info: an Activity entry's detail")
            },
            onShowMore = { href ->
                // HA's link, as the history's: the dialog closes as the page moves to /logbook.
                dismiss()
                ctx.navigate(href)
            },
            onUnsupported = { reason -> inFrontend?.invoke(id, view, "More Info: $reason") },
        )
        logbookView = activity
        releasers += {
            activity.stop()
            if (logbookView === activity) logbookView = null
        }
        body.addView(activity, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            // `ha-more-info-history + ha-more-info-logbook` on the History tab; under the default view's history it's
            // not the last child (more-info-content follows), so 16 px under it.
            if (!stateRow && withHistory) topMargin = ctx.px(16f)
            if (stateRow) bottomMargin = ctx.px(16f)
        })
        return { st ->
            update(st)
            activity.tick()
        }
    }

    /** The Activity section showing, if any. */
    private var logbookView: MoreInfoLogbookView? = null

    /**
     * Opens HA's own More Info dialog for an entity on one of its views (`more-info-view`: `info`, `history`), in
     * HA's frontend, for what only it has: an Activity entry's detail. Null (no page, a test): nothing opens.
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
        if (compact) return
        MoreInfoFlex.addGap(body)
        fillHeight()
    }

    private fun iconButton(icon: MdiIconView, name: String): FrameLayout = FrameLayout(ctx.context).apply {
        icon.setIcon(name, theme.primaryTextColor)
        // ha-icon-button: a 24 px icon in its 48 px circle.
        addView(icon, LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
        }
        isClickable = true
        ripple(this)
    }

    /** HA's ripple on a sheet control, clipped to [radiusPx] (a pill or circle by default). */
    private fun ripple(v: View, radiusPx: Float = 999f) = applyHaRipple(v, radiusPx, theme.dark)

    private fun circleButton(name: String, label: String, sizeDp: Float, iconDp: Float, onClick: () -> Unit): FrameLayout =
        circleButton(MdiIconView(ctx.context), name, label, sizeDp, iconDp, onClick)

    /** A round icon button, named [label] for TalkBack (HA's `.label`). */
    private fun circleButton(icon: MdiIconView, name: String, label: String, sizeDp: Float, iconDp: Float, onClick: () -> Unit): FrameLayout =
        FrameLayout(ctx.context).apply {
            contentDescription = label
            icon.setIcon(name, theme.primaryTextColor)
            addView(icon, LayoutParams(ctx.px(iconDp), ctx.px(iconDp), Gravity.CENTER))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(BUTTON_SURFACE)
            }
            minimumWidth = ctx.px(sizeDp)
            minimumHeight = ctx.px(sizeDp)
            isClickable = true
            ripple(this)
            setOnGuardedClick { onClick() }
        }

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

    private fun pillLabel(caption: String, selected: Boolean, onClick: () -> Unit): TextView =
        text(14f, if (selected) Color.WHITE else theme.primaryTextColor, Inter.MEDIUM).apply {
            this.text = caption
            gravity = Gravity.CENTER
            setPadding(ctx.px(16f), 0, ctx.px(16f), 0)
            background = GradientDrawable().apply {
                cornerRadius = 999f
                setColor(if (selected) theme.primaryColor else BUTTON_SURFACE)
            }
            isClickable = true
            ripple(this)
            setOnGuardedClick { onClick() }
        }

    private class Favorite(val name: String, val color: Int, val kelvin: Int? = null)

    private companion object {
        /** Locks with a write out, by entity id (main thread only): see buildLock. */
        val PENDING_LOCK_WRITES = HashMap<String, Any>()

        /** How long a lock write may go unanswered before its guard is released and its flip given up. */
        const val LOCK_WRITE_TIMEOUT_MS = 30_000L

        /** `ha-adaptive-dialog`'s bottom sheet: a window at most this wide or this tall (CSS px). */
        const val SHEET_MAX_WIDTH_DP = 870
        const val SHEET_MAX_HEIGHT_DP = 500

        /** The dialog's width (`--ha-dialog-width-md`) and the height it leaves the window (`--ha-space-20`). */
        const val DIALOG_WIDTH = 580f
        const val DIALOG_MARGIN = 80f
        const val DIALOG_RADIUS = 24f
        const val SHEET_RADIUS = 20f

        /** The bottom sheet's top gap: `100vh - max(var(--safe-area-inset-top), 48px)`. */
        const val SHEET_TOP = 48f

        /** ha-dialog-header's height. */
        const val HEADER_HEIGHT = 68f

        /** The domains whose state row is a slider or a box (`state-card-number`, `state-card-input_number`). */
        val NUMBER_DOMAINS = setOf("number", "input_number")

        /** Below this viewport height (dp) the sheet uses its compact landscape sizes. */
        const val COMPACT_HEIGHT_DP = 580
        const val SCRIM = 0x40000000
        const val BUTTON_SURFACE = 0x14888888
        const val ENTER_SHEET_MS = 240L
        const val ENTER_WIDE_MS = 200L
        const val EXIT_MS = 180L
        const val CROSS_FADE_MS = 150L
        const val ENTER_SCALE = 0.94f

        /** The bottom sheet's start offset before its real height is known, and its least exit travel. */
        const val SHEET_FALLBACK_DP = 220f
        const val EXIT_MIN_DP = 180f
        const val TIME_REFRESH_MS = 30_000L

        const val DOCK_LIGHT = 0xFFF2F2F2.toInt()
        const val DOCK_DARK = 0xFF2A2A2A.toInt()

        /** HA 2026's favorite colors: warm whites, then colors. */
        val FAVORITES_WARM = listOf(
            Favorite("Deep orange", LightColor.pack(255, 140, 0), 2000),
            Favorite("Warm amber", LightColor.pack(255, 190, 133), 2700),
            Favorite("Soft peach", LightColor.pack(252, 224, 197), 3500),
            Favorite("Warm white", LightColor.pack(255, 250, 240), 4500),
        )
        val FAVORITES_COLOR = listOf(
            Favorite("Sky blue", LightColor.pack(126, 176, 255)),
            Favorite("Lavender", LightColor.pack(204, 142, 255)),
            Favorite("Pink", LightColor.pack(255, 153, 230)),
            Favorite("Coral", LightColor.pack(255, 110, 84)),
        )
        val COVER_ACTIONS = listOf("mdi:arrow-up" to "open_cover", "mdi:stop" to "stop_cover", "mdi:arrow-down" to "close_cover")

        /** HA's `CoverEntityFeature` bits for the buttons, and for setting a position. */
        val COVER_ACTION_BITS = mapOf("open_cover" to 1, "close_cover" to 2, "stop_cover" to 8)
        const val COVER_SET_POSITION = 4
        val COVER_PRESETS = listOf(0, 25, 75, 100)

        fun listAttr(s: EntityState?, key: String): List<String> = when (val v = s?.attributes?.get(key)) {
            is List<*> -> v.mapNotNull { it?.toString() }
            is JSONArray -> (0 until v.length()).map { v.optString(it) }
            else -> emptyList()
        }

        fun alarmIcon(state: String): String = when (state) {
            "disarmed" -> "mdi:shield-off"
            "armed_home" -> "mdi:shield-home"
            "triggered" -> "mdi:bell"
            else -> if (state.startsWith("armed") || state == "arming" || state == "pending") "mdi:shield-lock" else "mdi:shield-home"
        }

        fun alarmColor(state: String): Int = when {
            state == "triggered" -> 0xFFF44336.toInt()
            state == "arming" || state == "pending" -> 0xFFFF9800.toInt()
            state.startsWith("armed") -> 0xFF4CAF50.toInt()
            else -> 0xFF9E9E9E.toInt()
        }

        fun humanize(raw: String): String = raw.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }


        /** `<ha-relative-time capitalize>` of the last change ("Now", "5 minutes ago"); empty without a timestamp. */
        fun relativeTime(lastChangedSec: Double, nowMs: Long): String {
            if (lastChangedSec <= 0.0) return ""
            return HaFormat.capitalize(HaFormat.relativeTime((lastChangedSec * 1000).toLong(), nowMs))
        }
    }
}
