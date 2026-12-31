/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.dashboard.HomeLook
import dev.glassworks.platform.AppWindow
import dev.glassworks.platform.Platform
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.SetupStage as PanelStage
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.StackView
import dev.glassworks.welcome.WelcomeMotion
import dev.glassworks.welcome.WelcomeScene
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Where the setup happens: the sky over the whole window, and within what's clear of Android's bars and the keyboard the
 * plates, one [SetupScene] at a time and the sign-in sheet. The plates stay where they're wanted if the words leave them
 * room, get smaller where they don't, and leave where there's none. On a low, wide screen they stand beside the words.
 */
@SuppressLint("ViewConstructor")
internal class SetupStage(context: Context) : FrameLayout(context) {
    /** Where the plates are, in dp from the top of a phone 690 dp high, how large, and how many of the three are lit. */
    enum class Pose(val y: Float, val scale: Float, val lit: Int) {
        CHOOSE(84f, 1.65f, 0), FIND(102f, 1.45f, 0), FOUND(86f, 1.6f, 1), LOST(113f, 1.35f, 0), SIGN(34f, 0.68f, 1),
        HELLO(92f, 1.6f, 2), PICK(-140f, 0.5f, 2), LAUNCH(232f, 1.9f, 2)
    }

    private val dp = resources.displayMetrics.density
    val sky = SetupSky(context)
    private val rings = SetupRings(context)
    private val plates = PlateStack(context, 60f, 60f, 9f)
    var sheet: SignInSheet? = null
        set(v) { field?.let(::removeView); field = v; v?.let { addView(it, LayoutParams(0, 0)) } }
    /** What stands beside the words on a low, wide screen, in the plates' place. It leaves with its scene. */
    private var aside: View? = null
    private var scene: SetupScene? = null
    private var pose: Pose? = null
    private var at = PlateStack.Place(0f, 0f, 0f)

    /** Clear of the bars and the cutout; [keyboard] is the room it takes above them. */
    val safe = Rect()
    private var keyboard = 0

    /** The keyboard is up. */
    val typing get() = keyboard > 0

    init {
        unclipped()
        addView(sky, fill())
        addView(rings, LayoutParams((SetupRings.WIDTH_DP * dp).toInt(), (SetupRings.HEIGHT_DP * dp).toInt()))
        addView(plates, fill())
        plates.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        plates.plates.forEach { it.look.set(PlateStack.Look()) }
    }

    private val areaW get() = width - safe.left - safe.right
    private val areaH get() = height - safe.top - safe.bottom

    /** When the home answers, its colors light the plates as well as the space behind them. */
    fun theme(look: HomeLook?) {
        val colors = SetupLight.fromColors(look?.primary, look?.accent) ?: SetupLight.BRAND
        if (colors == sky.lamp.colors) return
        plates.setColors(colors.a, colors.middle, colors.b)
        sky.lamp.lamp(colors, if (isLaidOut && Motion.animatorsOn(context)) 1_600L else 0L)
    }

    /** Low and wide, a phone on its side: the plates on one half, the words on the other. */
    val beside: Boolean get() = beside(areaW, areaH)
    private fun beside(w: Int, h: Int) = w > h && h < 480 * dp

    /** A tall window has room to spare above and below what a phone shows. */
    private val spare get() = if (beside) 0f else maxOf(0f, (areaH - 790 * dp) / 2)

    val wordsWidth get() = if (beside) minOf(areaW / 2, (440 * dp).toInt()) else minOf(areaW, (480 * dp).toInt())

    /** Where the picked dashboard lies down on the stack: the corner of the top plate, and its side, in px. */
    fun topPlate(): FloatArray = place(Pose.LAUNCH).let { floatArrayOf(it.left + 60 * it.unit, it.top + 11 * it.unit, 60 * it.unit) }

    /** "Welcome to Glassworks" over all of this, until it has handed its mark to the plates ([handOver]). */
    private var welcome: WelcomeScene? = null
    private var welcomeLit = false

    /** What TalkBack makes of the next scene once it's there: its title, as a pane's. */
    private var heard = IMPORTANT_FOR_ACCESSIBILITY_AUTO

    /** The mark of Android's launch picture, still there until the welcome has begun over it. */
    private var launch: StackView? = null

    /**
     * The box of the launch picture's mark (values-v31/themes.xml), 200 dp wide. Its plates are lifted as the boot animation
     * leaves them, and it's those that stand in the middle of the window (branding/boot/splash_mark.py): the box is lower.
     */
    private val launched: PlateStack.Place get() {
        val unit = LAUNCH_DP * dp / 120
        val lower = (LoadingOverlay.BOOT_LIFTS[0] + LoadingOverlay.BOOT_LIFTS[2]) / 2
        return PlateStack.Place(width / 2f - 60 * unit, height / 2f + (lower - 60) * unit, unit)
    }

    /**
     * [over] takes the whole window, before any scene, and goes on from Android's launch picture: the first picture here is the
     * same one. The sky's lights come when the welcome brings its own, or as it begins without a background.
     */
    fun welcome(over: WelcomeScene) {
        stopWarm()
        welcome = over
        welcomeLit = false
        plates.alpha = 0f
        sky.lights = 0f
        val still = !Motion.animatorsOn(context)
        launch = StackView(context).apply {
            viewBox = true
            lifts = LoadingOverlay.BOOT_LIFTS
            glow = LoadingOverlay.BOOT_GLOW
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            this@SetupStage.addView(this, underSheet, LayoutParams((LAUNCH_DP * dp).toInt(), (LAUNCH_DP * dp).toInt()))
            // Before Android 12 the launch picture is only the night.
            if (!still && !AppWindow.launchesWithIcon) { alpha = 0f; animate().alpha(1f).setDuration(200).start() }
        }
        addView(over, underSheet, fill())
        // The glass turns transparent before its words are ready. Let it reveal the sky, never a second mark.
        over.onBehind = { dropLaunch(); sky.lights = 1f }
        over.onLamp = { still ->
            welcomeLit = true
            lightWelcome(still)
        }
        over.onPlain = { plain(false) }
        over.show(button = true, boot = { WelcomeScene.Boot(launched) })
        if (!over.drawsAll) plain(still)
    }

    /** The welcome has no glass, and so no background: the sky comes up as the launch picture's mark goes. */
    private fun plain(still: Boolean) {
        if (still) { sky.lights = 1f; return dropLaunch() }
        val mark = launch ?: return
        mark.animate().alpha(0f).setDuration(250).setUpdateListener { sky.lights = maxOf(sky.lights, it.animatedFraction) }
            .withEndAction { sky.lights = 1f; dropLaunch() }.start()
    }

    private fun dropLaunch() {
        val mark = launch ?: return
        launch = null
        mark.animate().setUpdateListener(null).cancel()
        removeView(mark)
    }

    private fun lightWelcome(still: Boolean) {
        val over = welcome ?: return
        if (welcomeLit && scene == null) sky.welcome(over, height - safe.bottom.toFloat(), still)
    }

    private val underSheet get() = sheet?.let(::indexOfChild)?.takeIf { it >= 0 } ?: childCount

    fun screen(on: Boolean) {
        sky.screen(on)
        welcome?.screen(on)
        if (on) scheduleWarm() else stopWarm()
    }

    private val warmLamp = Runnable {
        if (welcome == null && sky.lamp.awake && isAttachedToWindow && pose != Pose.LAUNCH &&
            AppWindow.movingShaders && Motion.animatorsOn(context)) {
            sky.lamp.warmSpread()
        }
    }

    private fun stopWarm() {
        removeCallbacks(warmLamp)
        sky.lamp.cancelWarm()
    }

    /** Schedules early linking of the light spread's GPU programs once Pocket setup has opened and settled. */
    private fun scheduleWarm() {
        if (welcome != null || !sky.lamp.awake || pose == Pose.LAUNCH ||
            !AppWindow.movingShaders || !Motion.animatorsOn(context)) {
            stopWarm()
            return
        }
        removeCallbacks(warmLamp)
        postDelayed(warmLamp, (WARM_DELAY_MS * Motion.durationScale(context).coerceAtLeast(1f)).roundToLong())
    }

    fun dropWelcome() {
        val over = welcome ?: return
        welcome = null
        scene?.let { // there to be used from here on
            it.importantForAccessibility = heard
            it.descendantFocusability = FOCUS_AFTER_DESCENDANTS
        }
        over.gone()
        removeView(over)
        dropLaunch()
        sky.lights = 1f
        plates.alpha = 1f
    }

    /**
     * The first scene after the welcome. It's laid out first, unseen, since its words say where its stack stands: the
     * welcome's mark flies there, and is gone as the plates take its place. The words come in meanwhile, over the welcome,
     * whose glass covers what's under it until it's nearly gone. Where there's no room for the plates the mark flies nowhere.
     */
    private fun handOver(over: WelcomeScene, next: SetupScene, to: Pose) {
        if (to == Pose.LAUNCH) stopWarm()
        scene = next
        pose = to
        next.alpha = 0f
        heard = next.importantForAccessibility
        next.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        next.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        addView(next, indexOfChild(over) + 1, LayoutParams(0, 0))
        next.onceLaidOut {
            if (welcome !== over || scene !== next) return@onceLaidOut
            stand(to, leaving = true)
            var came = false
            fun comes() {
                if (came) return
                came = true
                rings.going = to == Pose.FIND
                if (Motion.animatorsOn(context)) next.animate().alpha(1f).setDuration(500).start() else next.alpha = 1f
            }
            over.leave(at.takeIf { it.unit >= LEAST * dp }, arriving = {
                plates.alpha = it
                if (it > 0f) comes()
            }, next = {
                sky.lights = 1f
                if (over.drawsAll) comes() // else the welcome's own words are still going
            }) {
                dropWelcome()
                comes()
                follow(next)
                if (pose == to) seek(to == Pose.FIND)
                scheduleWarm()
            }
        }
    }

    /**
     * Until the welcome has gone, a finger reaches nothing of the next scene: a second tap on "Get started" would land on
     * the question's last answer. Nor does TalkBack ([handOver]).
     */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = welcome != null && scene != null || super.onInterceptTouchEvent(e)

    /** The plates stand where [to] has them, at once: a move they were in is over. */
    private fun stand(to: Pose, leaving: Boolean = false) {
        at = place(to)
        light(to, if (leaving) 800L else 0L)
        rings.translationX = at.left + 60 * at.unit - rings.width / 2f
        rings.translationY = at.top + 41 * at.unit - rings.height / 2f
        plates.plates.forEachIndexed { i, plate -> plate.to(plates.stacked(i, at), look(i, to), ms = 0) }
    }

    /** The keyboard, or a word on what went wrong, pushes the words of [next] up: the plates make room. */
    private fun follow(next: SetupScene) {
        var top = next.contentTop
        next.column.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (scene === next && next.contentTop != top) { top = next.contentTop; post { if (scene === next) move(false) } }
        }
    }

    fun show(next: SetupScene, to: Pose, beside: View? = null) {
        welcome?.let { if (scene == null) return handOver(it, next, to) else dropWelcome() }
        aside?.let(::removeView)
        aside = beside
        val old = scene
        val still = !Motion.animatorsOn(context)
        old?.let {
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            it.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            if (still || !isLaidOut) removeView(it)
            else it.animate().alpha(0f).translationY(8 * dp).setDuration(350).withEndAction { removeView(it) }.start()
        }
        scene = next
        val above = underSheet
        addView(next, above, LayoutParams(0, 0))
        beside?.let { addView(it, above, LayoutParams(0, 0)) }
        if (!still) {
            next.alpha = 0f
            next.translationY = 16 * dp
            next.animate().alpha(1f).translationY(0f).setStartDelay(if (old == null) 0 else 180).setDuration(600).setInterpolator(PathInterpolator(0.2f, 0.8f, 0.3f, 1f)).start()
        }
        val first = pose == null
        pose = to
        if (to == Pose.LAUNCH) stopWarm()
        rings.going = to == Pose.FIND
        seek(false)
        next.onceLaidOut {
            if (scene !== next) return@onceLaidOut
            move(first)
            follow(next)
            scheduleWarm()
        }
    }

    // ---- the plates

    /** The mark's box for [to], in the window. */
    private fun place(to: Pose): PlateStack.Place {
        var u = to.scale * dp
        if (beside) {
            u = minOf(u, (areaH - 24 * dp) / 120)
            val half = (areaW - wordsWidth) / 2f
            val y = if (to == Pose.PICK) -140 * dp else (areaH - 120 * u) / 2
            return PlateStack.Place(safe.left + half - 60 * u, safe.top + y, u)
        }
        // A phone's own place in the 690 dp the drawing was made on, moved with the height there is.
        var y = spare + to.y * dp * minOf(1f, areaH / (690 * dp))
        val words = scene?.contentTop?.toFloat() ?: areaH.toFloat()
        if (to != Pose.PICK && to != Pose.SIGN && to != Pose.LAUNCH) {
            // Keep the line between the plates and the words. Give up the line before giving up the plates.
            val gap = if (keyboard == 0 && words >= (18 + BOTTOM * LEAST + 38) * dp) 38f else 14f
            val bottom = words - gap * dp
            y = minOf(y, maxOf(18 * dp, bottom - BOTTOM * u))
            u = minOf(u, (bottom - y).coerceAtLeast(0f) / BOTTOM)
        }
        return PlateStack.Place(safe.left + areaW / 2f - 60 * u, safe.top + y, u)
    }

    private fun look(i: Int, to: Pose) = PlateStack.Look().apply {
        val n = 3 - i // from the bottom up, as they light
        when {
            to == Pose.PICK || at.unit < LEAST * dp -> Unit // no room for them, or no part to play
            to == Pose.HELLO && n <= to.lit -> {
                // The two plates catch the same light as the panel's, with some of the glow coming through.
                glass = .78f
                lit = if (n == 2) .8f else .62f
                sheen = .9f
                flash = .2f
                rim = if (n == 2) .7f else .55f
            }
            n <= to.lit -> when (n) { 3 -> glassAt(1f); 2 -> { glass = 1f; lit = 0.42f; rim = 0.7f }; else -> { glass = 1f; lit = 0.3f; rim = 0.55f } }
            to == Pose.LAUNCH -> Unit // the dashboard itself is the third
            else -> empty = WelcomeMotion.EMPTY
        }
    }

    private fun light(to: Pose, ms: Long) {
        val foot = height - safe.bottom.toFloat()
        val words = safe.top + (scene?.contentTop ?: areaH)
        val top = if (to == Pose.SIGN) sheet?.top ?: words else words
        val visible = keyboard == 0 && at.unit >= LEAST * dp && to != Pose.PICK
        val level = PanelStage.LEVELS[if (to == Pose.LAUNCH) 3 else to.lit]
        sky.under(at.left + 60 * at.unit, at.top + BOTTOM * at.unit, top.toFloat(), foot, level, visible, ms)
    }

    private fun move(first: Boolean) {
        val to = pose ?: return
        val before = at.unit
        at = place(to)
        light(to, if (first) 800L else 900L)
        rings.translationX = at.left + 60 * at.unit - rings.width / 2f
        rings.translationY = at.top + 41 * at.unit - rings.height / 2f
        plates.plates.forEachIndexed { i, plate ->
            val pose = plates.stacked(i, at)
            val look = look(i, to)
            if (first) { // they fall into place, the lowest first
                plate.pose.set(pose).lift(150f)
                plate.look.set(PlateStack.Look())
            } else if (before < LEAST * dp) {
                plate.pose.set(pose)
            }
            plate.to(pose, look, ms = if (first) 800 else 900, delay = if (first) (2 - i) * 90L else 0, ease = PlateStack.SETTLE) {
                if (i == 0 && this.pose == to) seek(to == Pose.FIND)
            }
        }
    }

    /** A flash through the plate the dashboard just became. */
    fun pop() = plates.plates.drop(1).forEach { p ->
        val rest = PlateStack.Look().apply { set(p.look) }
        p.look.flash = 0.35f
        p.to(look = rest, ms = 500)
    }

    /** The plates give way to the dashboard that opens over them. */
    fun clear() = plates.plates.forEach { it.to(look = PlateStack.Look(), ms = 600) }

    private var seeking: ValueAnimator? = null

    /** Each plate in turn lifts a little, from the top down, for as long as it looks for the home. */
    private fun seek(on: Boolean) {
        seeking?.cancel()
        seeking = null
        if (!on || !isAttachedToWindow || !Motion.animatorsOn(context)) return
        seeking = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_500
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                plates.plates.forEachIndexed { i, p ->
                    if (p.moving) return@forEachIndexed
                    val k = sin(PI * ((t - (2 - i) * 0.107f + 1f) % 1f)).toFloat().let { s -> s * s }
                    plates.stacked(i, at, p.pose).lift(4f * k)
                    p.look.empty = WelcomeMotion.EMPTY + 0.24f * k
                }
                plates.invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        stopWarm()
        seek(false)
        super.onDetachedFromWindow()
    }

    // ---- the room there is

    override fun dispatchApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val (left, top, right, bottom, keys) = Platform.barsAndKeyboard(insets, rootView)
        if (safe.left != left || safe.top != top || safe.right != right || safe.bottom != bottom || keyboard != keys) {
            safe.set(left, top, right, bottom)
            keyboard = keys
            requestLayout()
            post { move(false) }
        }
        return insets
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        val areaW = w - safe.left - safe.right
        val areaH = h - safe.top - safe.bottom
        val low = beside(areaW, areaH)
        welcome?.pocketLampBelowButton = low
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as LayoutParams
            when (child) {
                sheet -> {
                    // A strip of the plates stays in view above it, unless the keyboard needs the room.
                    val full = areaH - keyboard
                    val high = if (low || keyboard > 0) full - (8 * dp).toInt() else minOf(full - (24 * dp).toInt(), (areaH * 0.81f).toInt())
                    child.setPadding(0, 0, 0, if (keyboard > 0) 0 else safe.bottom)
                    exactly(child, minOf(areaW, (560 * dp).toInt()), high + if (keyboard > 0) 0 else safe.bottom)
                }
                is SetupScene -> {
                    val wide = if (low) minOf(areaW / 2, (440 * dp).toInt()) else minOf(areaW, (480 * dp).toInt())
                    val gap = if (low) 0 else maxOf(0f, (areaH - 790 * dp) / 2).toInt()
                    child.column.setPadding(0, (12 * dp).toInt(), 0, (26 * dp).toInt() + gap)
                    if (low) child.column.gravity = Gravity.CENTER_VERTICAL
                    else child.column.gravity = Gravity.BOTTOM
                    child.begins = if (low) 0 else (maxOf(0f, (areaH - 790 * dp) / 2) + WORDS_DP * dp * minOf(1f, areaH / (690 * dp))).toInt()
                    exactly(child, wide, areaH - keyboard)
                }
                is DashboardLeaf -> exactly(child, areaW, areaH)
                aside -> child.measure(MeasureSpec.makeMeasureSpec(maxOf(0, areaW - minOf(areaW / 2, (440 * dp).toInt())), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(areaH, MeasureSpec.AT_MOST))
                else -> exactly(child, if (lp.width > 0) lp.width else w, if (lp.height > 0) lp.height else h)
            }
        }
    }

    private fun exactly(v: View, w: Int, h: Int) =
        v.measure(MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h.coerceAtLeast(0), MeasureSpec.EXACTLY))

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var resized = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val w = child.measuredWidth
            val h = child.measuredHeight
            when (child) {
                sky -> { sky.layout(0, 0, w, h); resized = sky.room(beside) }
                sheet -> { val x = safe.left + (areaW - w) / 2; val y = height - h - if (keyboard > 0) keyboard + safe.bottom else 0; child.layout(x, y, x + w, y + h) }
                is SetupScene -> { val x = if (beside) width - safe.right - w else safe.left + (areaW - w) / 2; child.layout(x, safe.top, x + w, safe.top + h) }
                aside -> { val y = safe.top + (areaH - h) / 2; child.layout(safe.left, y, safe.left + w, y + h); child.clipBounds = Rect(0, -h, w, 2 * h) }
                is DashboardLeaf -> child.layout(safe.left, safe.top, safe.left + w, safe.top + h)
                launch -> { val x = launched.left.roundToInt(); val y = launched.top.roundToInt(); child.layout(x, y, x + w, y + h) }
                else -> child.layout(0, 0, w, h)
            }
        }
        if (resized && welcome == null) pose?.let { stand(it); seek(it == Pose.FIND) }
        lightWelcome(still = true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw <= 0) return
        // Turned while the welcome's mark is on its way: the next scene is simply there, where it stands now.
        val next = scene
        if (welcome != null && next != null) post {
            if (welcome == null || scene !== next) return@post
            dropWelcome()
            next.animate().cancel()
            next.alpha = 1f
            follow(next)
            pose?.let { stand(it); rings.going = it == Pose.FIND; seek(it == Pose.FIND) }
        }
    }

    private companion object {
        /** The lowest point of the plates in their box of 120. */
        const val BOTTOM = 110f

        const val LAUNCH_DP = 200f

        /** Where the words of a [SetupScene.steady] one begin, as [Pose.y]: under the foot that [Pose.FIND], [Pose.FOUND] and [Pose.LOST] share. */
        const val WORDS_DP = 300f

        /** Smaller than this they say nothing, and leave. */
        const val LEAST = 0.5f

        /** Still pause after Pocket setup has opened and its plates have settled before pre-linking spread programs. */
        private const val WARM_DELAY_MS = 1_100L
    }
}

/** Runs [block] once, after this view's next layout, which it asks for. */
internal fun View.onceLaidOut(block: () -> Unit) {
    addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            removeOnLayoutChangeListener(this)
            post(block)
        }
    })
    requestLayout()
}
