/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardContext
import java.util.concurrent.atomic.AtomicReference

/**
 * The call as an overlay over the dashboard, in the panel's frame and its theme ([ShardContext.theme]). Every card has
 * its own way to end the call (Decline or Hang up), so Core shows no Close ([OverlayOptions.ownDismiss]); Back still
 * declines or hangs up ([onClosed]). Urgent, so a call gets through Do not disturb, and it wakes the screen.
 *
 * The call's pictures ([CallPicture]) sit between the caller and the controls. Each button's command runs on [commands],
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
    private var levelView: TextView? = null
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
            button(words("intercom.answer"), ButtonKind.POSITIVE) { calls().answer(here = true) },
            button(words("intercom.decline"), ButtonKind.NEGATIVE) { calls().hangUp() },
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
        val line = body("")
        val mute = shard.theme.button(ctx, "", ButtonKind.QUIET)
        val film = if (camera) shard.theme.button(ctx, "", ButtonKind.QUIET) else null
        val picture = if (video != null || camera) CallPicture(ctx, shard.theme, video) else null
        present(peer, "", listOfNotNull(mute, film, hangUp()), line, volumeRow = true, picture = picture, action = action)
        val elapsedAtStart = System.currentTimeMillis() - sinceMs
        val startedAt = SystemClock.elapsedRealtime() - elapsedAtStart
        val tick = object : Runnable {
            override fun run() {
                val s = ((SystemClock.elapsedRealtime() - startedAt) / 1000).coerceAtLeast(0)
                line.text = words("intercom.in_call", "time" to "%d:%02d".format(s / 60, s % 60))
                main.postDelayed(this, 1000)
            }
        }
        timer = tick
        tick.run()
        return InCallCard(peer, sinceMs, video, picture, mute, film).also { inCall = it }
    }

    override fun volume(level: Float) = main.post { levelView?.let { showLevel(it) } }.let {}

    override fun dismiss() = main.post {
        stopTimer()
        levelView = null
        val o = overlay ?: return@post
        overlay = null
        cards.dismissedByUs()
        o.dismiss()
    }.let {}

    /**
     * The call card goes, and a plain one says why for a moment: the person who tapped Call sees it, so it wakes the
     * screen like the call card did, but it has nothing to answer.
     */
    override fun failed(name: String, message: String) = main.post {
        stopTimer()
        levelView = null
        overlay?.let { cards.dismissedByUs(); it.dismiss() }
        overlay = null
        shard.overlays.showText(name, message, OverlayOptions(timeoutMs = FAILED_MS))
    }.let {}

    private fun stopTimer() {
        inCall = null
        filming = false
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private fun hangUp() = button(words("intercom.hang_up"), ButtonKind.NEGATIVE) { calls().hangUp() }

    /** On the main thread: shows the call, or updates the overlay already up. */
    private fun present(
        title: String, line: String, buttons: List<TextView>, lineView: TextView = body(line),
        volumeRow: Boolean = false, picture: CallPicture? = null, note: String? = null,
        action: CallAction? = null,
    ) {
        stopTimer()
        levelView = null
        val theme = shard.theme
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(theme.title(ctx, title).apply { gravity = Gravity.CENTER; maxLines = 2 }, -1, -2)
            addView(lineView.apply { text = line }, -1, -2)
            if (note != null) addView(body(note), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            // Only the picture can shrink. Reserve both rows of controls on short landscape panels.
            if (picture != null) addView(picture, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = px(16f) })
            if (volumeRow) addView(volumeRow(), -1, -2)
            addView(CallButtons(ctx, buttons, theme.buttonHeightPx, px(12f)).apply { setPadding(px(6f), px(20f), px(6f), 0) }, -1, -2)
            if (action != null) addView(actionButton(action), LinearLayout.LayoutParams(-1, theme.buttonHeightPx).apply {
                setMargins(px(6f), px(12f), px(6f), 0)
            })
        }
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
        if (updating) o!!.update(view, options) else overlay = shard.overlays.show(view, options)
    }

    /** A separate row keeps the action away from Answer and Hang up. Only its text changes during the pause. */
    private fun actionButton(action: CallAction) = shard.theme.button(ctx, action.config.label, ButtonKind.PRIMARY).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = TextView.ACCESSIBILITY_LIVE_REGION_POLITE
        fun refresh() {
            val wait = action.remainingMs
            isEnabled = wait == 0L
            alpha = if (isEnabled) 1f else 0.65f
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
    private fun volumeRow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(0, px(16f), 0, 0)
        val level = body("").also { it.maxLines = 1; showLevel(it) }
        levelView = level
        val h = shard.theme.buttonHeightPx
        addView(step("−", words("intercom.volume_down"), up = false), LinearLayout.LayoutParams(px(64f), h))
        addView(level, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(16f); marginEnd = px(16f) })
        addView(step("+", words("intercom.volume_up"), up = true), LinearLayout.LayoutParams(px(64f), h))
    }

    private fun showLevel(t: TextView) {
        t.text = words("intercom.volume", "level" to volume.percent)
    }

    private fun step(sign: String, label: String, up: Boolean) = shard.theme.button(ctx, sign, ButtonKind.QUIET).apply {
        contentDescription = label
        setOnClickListener { commands.execute { volume.step(up) } }
    }

    private fun button(label: String, kind: ButtonKind, run: () -> Calls.Problem?) =
        shard.theme.button(ctx, label, kind).apply {
            contentDescription = label
            setOnClickListener { commands.execute { run() } }
        }

    /** The theme's supporting text, centred on the card. */
    private fun body(s: String) = shard.theme.body(ctx, s).apply { gravity = Gravity.CENTER; maxLines = 2 }

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    companion object {
        /** How long a panel call that didn't go through says why. */
        private const val FAILED_MS = 8_000L
    }
}
