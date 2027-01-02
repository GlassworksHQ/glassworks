/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil

/**
 * The call as an overlay over the dashboard, in the panel's frame and its theme ([ShardContext.theme]). Every card has
 * its own way to end the call (Decline or Hang up), so Core shows no Close ([OverlayOptions.ownDismiss]); Back still
 * declines or hangs up ([onClosed]). Urgent, so a call gets through Do not disturb, and it wakes the screen.
 *
 * The call's pictures ([CallPicture]) sit beside or above the controls. Each button's command runs on [commands],
 * off the main thread because [Calls] waits for its own thread. During a call, − and + step the panel's volume
 * ([CallVolume]). Mute mic affects only the microphone, Start and Stop video only this panel's camera.
 */
class OverlayCallScreen(
    private val shard: ShardContext,
    private val commands: java.util.concurrent.Executor,
    private val calls: () -> Calls,
    private val volume: CallVolume,
    private val onClosed: () -> Unit,
) : CallScreen {
    private val main = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    /** Which card a late dismissal belongs to: only the owner closing the card up now ends the call. */
    private val cards = CardDismissals()
    /** The number of the card up now ([CardDismissals.shown]). */
    private var card = 0
    private var timer: Runnable? = null
    /** The in-call card's volume read-out, while it shows. */
    private var levelView: VolumeRow? = null
    /** The in-call card while it's up. A change to the call updates it: a new one would lose the decoder's surface. */
    private class InCallCard(
        val peer: String, val sinceMs: Long, val video: CallVideo?, val picture: CallPicture?, val mute: TextView, val film: TextView?,
    )
    private var inCall: InCallCard? = null
    /** This panel's camera is on in the call that's up. */
    private var filming = false

    override fun videoSize(video: CallVideo, width: Int, height: Int) = main.post {
        inCall?.takeIf { it.video === video }?.picture?.sourceSize(width, height)
    }.let {}

    private val words get() = shard.words
    private val ctx: Context get() = shard.appContext

    override fun incoming(caller: String, camera: Boolean, action: CallAction?) = main.post {
        present(words("intercom.incoming.title"), caller, listOf(
            button(words("intercom.decline"), ButtonKind.QUIET) { calls().hangUp() },
            button(words("intercom.answer"), ButtonKind.POSITIVE) { calls().answer(here = true) },
        ), note = seen(camera), action = action)
    }.let {}

    override fun calling(target: String, camera: Boolean) = main.post {
        present(words("intercom.calling.title"), target, listOf(hangUp()), note = seen(camera))
    }.let {}

    /** Nobody is shown without knowing it: the card says so before the call is on. */
    private fun seen(camera: Boolean) = if (camera) words("intercom.camera.will_show") else null

    override fun inCall(peer: String, sinceMs: Long, muted: Boolean, video: CallVideo?, camera: CameraButton?, action: CallAction?) = main.post {
        val up = inCall?.takeIf {
            overlay?.isShowing == true && it.peer == peer && it.sinceMs == sinceMs && it.video === video && (it.film == null) == (camera == null)
        }
        val card = up ?: inCallCard(peer, sinceMs, video, camera != null, action)
        set(card.mute, words(if (muted) "intercom.unmute" else "intercom.mute")) { calls().mute(!muted) }
        card.film?.let { b ->
            val on = camera?.on == true
            set(b, words(if (on) "intercom.camera.stop" else "intercom.camera.start")) { calls().camera(!on) }
        }
        filming = camera?.on == true
        if (!filming) card.picture?.self(null)
    }.let {}

    /** What this panel's camera sends, from the camera's thread. One that arrives after it went off isn't shown. */
    fun selfView(view: SelfView) {
        // Only the newest: a slow main thread doesn't get a queue of them.
        if (newest.getAndSet(view) != null) return
        main.post { newest.getAndSet(null)?.let { if (filming) inCall?.picture?.self(it) } }
    }

    private val newest = AtomicReference<SelfView?>()

    private fun set(button: TextView, label: String, run: () -> Calls.Problem?) {
        button.text = label
        button.contentDescription = label
        button.setOnClickListener { commands.execute { run() } }
    }

    private fun inCallCard(peer: String, sinceMs: Long, video: CallVideo?, camera: Boolean, action: CallAction?): InCallCard {
        val line = shard.theme.title(ctx, "").apply {
            textSize = 26f
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
        }
        val mute = shard.theme.button(ctx, "", ButtonKind.QUIET)
        val film = if (camera) shard.theme.button(ctx, "", ButtonKind.QUIET) else null
        val picture = if (video != null || camera) CallPicture(ctx, shard.theme, video) else null
        present(words("intercom.in_call"), peer, listOf(hangUp()), line, loose = listOfNotNull(mute, film), picture = picture, action = action)
        val elapsedAtStart = System.currentTimeMillis() - sinceMs
        val startedAt = SystemClock.elapsedRealtime() - elapsedAtStart
        val tick = object : Runnable {
            override fun run() {
                val s = ((SystemClock.elapsedRealtime() - startedAt) / 1000).coerceAtLeast(0)
                line.text = "%d:%02d".format(s / 60, s % 60)
                main.postDelayed(this, 1000)
            }
        }
        timer = tick
        tick.run()
        return InCallCard(peer, sinceMs, video, picture, mute, film).also { inCall = it }
    }

    override fun volume(level: Float) = main.post { levelView?.refresh() }.let {}

    override fun dismiss() = main.post {
        stopTimer()
        val o = overlay ?: return@post
        overlay = null
        cards.dismissedByUs()
        o.dismiss()
    }.let {}

    /** The call card goes, and a plain one says why for a moment. It has nothing to answer, and wakes no screen. */
    override fun failed(name: String, message: String) = main.post { explain(name, message, FAILED_MS, ROOM_FOR_A_CALL) }.let {}

    override fun ended(name: String, message: String) = main.post { explain(name, message, ENDED_MS, ROOM_FOR_MANY) }.let {}

    /** On the main thread. Nothing is said once [most] cards came in the last minute: the next may be a call's. */
    private fun explain(name: String, message: String, ms: Long, most: Int) {
        stopTimer()
        overlay?.let { cards.dismissedByUs(); it.dismiss() }
        overlay = null
        if (lately() >= most) return
        counted { shard.overlays.showText(name, message, OverlayOptions(timeoutMs = ms)) }
    }

    /** When this screen's last cards came up: the panel takes six a minute from a shard, its calls' among them. */
    private val shown = ArrayDeque<Long>()

    private fun lately(): Int {
        val now = SystemClock.elapsedRealtime()
        while (shown.isNotEmpty() && now - shown.first() >= MINUTE_MS) shown.removeFirst()
        return shown.size
    }

    private fun <T> counted(show: () -> T): T {
        shown.addLast(SystemClock.elapsedRealtime())
        return show()
    }

    private fun stopTimer() {
        levelView = null
        inCall = null
        filming = false
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private fun hangUp() = button(words("intercom.hang_up"), ButtonKind.NEGATIVE) { calls().hangUp() }

    /**
     * On the main thread: shows the call, or updates the overlay already up. [buttons] stay on the screen whatever its
     * size and the text's, and so does the action's; [loose] may scroll ([CallLayout]).
     */
    private fun present(
        status: String, peer: String, buttons: List<TextView>, elapsed: TextView? = null, loose: List<TextView> = emptyList(),
        picture: CallPicture? = null, note: String? = null,
        action: CallAction? = null,
    ) {
        stopTimer()
        val theme = shard.theme
        val heading = body(status).apply {
            textSize = 17f
            typeface = theme.medium
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(theme.positive)
                setBounds(0, 0, px(7f), px(7f))
            }
            setCompoundDrawablesRelative(dot, null, null, null)
            compoundDrawablePadding = px(8f)
            accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            // Set the live text once attached, including when the same person calls again.
            post { if (isAttachedToWindow) contentDescription = listOfNotNull(status, peer, note).joinToString(". ") }
        }
        val name = theme.title(ctx, peer).apply {
            gravity = Gravity.CENTER
            typeface = theme.bold
            importantForAccessibility = TextView.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val rowHeight = maxOf(theme.buttonHeightPx, px(if (elapsed == null) 56f else 48f))
        val above = px(if (elapsed == null) 22f else 12f)
        val rest = if (loose.isEmpty()) null else CallButtons(ctx, loose, rowHeight, px(10f)).apply { setPadding(0, above, 0, 0) }
        val pinned = CallButtons(ctx, buttons, rowHeight, px(10f)).apply { if (rest == null) setPadding(0, above, 0, 0) }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(heading, -2, -2)
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6f) })
            if (note != null) addView(body(note).apply {
                importantForAccessibility = TextView.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            if (elapsed != null) {
                addView(elapsed, -1, -2)
                addView(VolumeRow().also { levelView = it }, -2, -2)
            }
            if (rest != null) addView(rest, -1, -2)
        }
        val view = CallLayout(ctx, picture, column, name, pinned, rest, action?.let(::actionButton), px(10f))
        val o = overlay
        val updating = o != null && o.isShowing
        val n = if (updating) card else cards.shown().also { card = it }
        // Core calls this later, on the main thread: by then another call's card may be up, which it must leave alone.
        val options = OverlayOptions(urgent = true, wakeScreen = true, ownDismiss = true, onDismissed = {
            if (cards.dismissed(n)) {
                stopTimer()
                overlay = null
                onClosed()
            }
        })
        if (updating) o.update(view, options) else overlay = counted { shard.overlays.show(view, options) }
    }

    /** A separate row keeps the action away from Answer and Hang up. Only its text changes during the pause. */
    private fun actionButton(action: CallAction) = shard.theme.button(ctx, action.config.label, ButtonKind.PRIMARY).apply {
        accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_POLITE
        fun refresh() {
            val wait = action.remainingMs
            isEnabled = wait == 0L
            text = if (isEnabled) action.config.label else words("intercom.action.requested")
            if (!isEnabled) postDelayed({ refresh() }, wait)
        }
        setOnClickListener {
            if (isShown && isEnabled) {
                action.press()
                refresh()
            }
        }
        refresh()
    }

    /** − , the level, + : the panel's volume, for everyone (it's the master, so the Sound page moves too). */
    private inner class VolumeRow : LinearLayout(ctx) {
        private val level = body("").apply {
            textSize = 15f
            maxLines = 1
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val levelPx = level.textSize
        private val stepPx = maxOf(px(48f), shard.theme.buttonHeightPx)
        private val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            id = android.R.id.progress
            isIndeterminate = false
            max = 100
            progressTintList = ColorStateList.valueOf(shard.theme.accent)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            gravity = Gravity.CENTER
            setPadding(0, px(8f), 0, 0)
            addView(step("−", words("intercom.volume_down"), false), stepPx, stepPx)
            addView(LinearLayout(ctx).apply {
                orientation = VERTICAL
                setPadding(px(8f), 0, px(8f), 0)
                addView(level, -1, -2)
                addView(bar, LayoutParams(-1, px(6f)).apply { topMargin = px(6f) })
            }, LayoutParams(0, -2, 1f))
            addView(step("+", words("intercom.volume_up"), true), stepPx, stepPx)
            refresh()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // As wide as large text needs, and where even that isn't there, the text is a little smaller: never broken.
            val around = 2 * stepPx + 2 * px(8f)
            val label = level.paint.measureText(level.text.toString()) * levelPx / level.textSize + 2
            val width = minOf(maxOf(px(268f), around + ceil(label).toInt()), MeasureSpec.getSize(widthMeasureSpec))
            val size = levelPx * minOf(1f, (width - around).coerceAtLeast(1) / label)
            if (abs(level.textSize - size) > 0.5f) level.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }

        fun refresh() {
            level.text = words("intercom.volume", "level" to volume.percent)
            bar.progress = volume.percent
            requestLayout()
        }
    }

    private fun step(sign: String, label: String, up: Boolean) = shard.theme.button(ctx, sign, ButtonKind.QUIET).apply {
        contentDescription = label
        setPadding(0, 0, 0, 0)
        textSize = 22f
        setOnClickListener { commands.execute { volume.step(up) } }
    }

    private fun button(label: String, kind: ButtonKind, run: () -> Calls.Problem?) =
        shard.theme.button(ctx, label, kind).apply {
            contentDescription = label
            val icon = Handset(this, kind == ButtonKind.POSITIVE).apply { setBounds(0, 0, px(20f), px(20f)) }
            setCompoundDrawablesRelative(icon, null, null, null)
            compoundDrawablePadding = px(8f)
            setOnClickListener { commands.execute { run() } }
        }

    /** The theme's supporting text, centred on the card. */
    private fun body(s: String) = shard.theme.body(ctx, s).apply { gravity = Gravity.CENTER }

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    companion object {
        /** How long a call that didn't go through says why, and one the other side ended says that. */
        private const val FAILED_MS = 8_000L
        private const val ENDED_MS = 4_000L
        private const val MINUTE_MS = 60_000L
        /** How many cards a minute may have had for one more that isn't a call's: news nobody asked for waits sooner. */
        private const val ROOM_FOR_A_CALL = 5
        private const val ROOM_FOR_MANY = 2
    }
}
