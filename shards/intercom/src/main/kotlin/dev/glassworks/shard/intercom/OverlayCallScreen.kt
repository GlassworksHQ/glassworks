/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardContext

/**
 * The call as an overlay over the dashboard, in the panel's frame and its theme ([ShardContext.theme]). Every card has
 * its own way to end the call (Decline or Hang up), so Core shows no Close ([OverlayOptions.ownDismiss]); Back still
 * declines or hangs up ([onClosed]). Urgent, so a call gets through Do not disturb, and it wakes the screen.
 *
 * A negotiated door camera sits between the caller and the controls. Each button's command runs on [commands],
 * off the main thread because [Calls] waits for its own thread. During a call, − and + step the panel's
 * volume ([CallVolume]). Mute mic affects only the microphone.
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
    private var videoCard: Pair<CallVideo, TextView>? = null
    private var picture: DoorVideo? = null

    override fun videoSize(video: CallVideo, width: Int, height: Int) = main.post {
        if (videoCard?.first === video) picture?.sourceSize(width, height)
    }.let {}

    private val words get() = shard.words
    private val ctx: Context get() = shard.appContext

    override fun incoming(caller: String) = main.post {
        present(words("intercom.incoming.title"), caller, listOf(
            button(words("intercom.answer"), ButtonKind.POSITIVE) { calls().answer() },
            button(words("intercom.decline"), ButtonKind.NEGATIVE) { calls().hangUp() },
        ))
    }.let {}

    override fun calling(target: String) = main.post {
        present(words("intercom.calling.title"), target, listOf(hangUp()))
    }.let {}

    override fun inCall(peer: String, sinceMs: Long, muted: Boolean, video: CallVideo?) = main.post {
        val label = if (muted) words("intercom.unmute") else words("intercom.mute")
        // Replacing the card on mute would destroy the decoder surface and wait for another keyframe.
        videoCard?.let { (stream, button) ->
            if (stream === video && overlay?.isShowing == true) {
                button.text = label
                button.contentDescription = label
                button.setOnClickListener { commands.execute { calls().mute(!muted) } }
                return@post
            }
        }
        val line = body("")
        val mute = button(label, ButtonKind.QUIET) { calls().mute(!muted) }
        present(peer, "", listOf(mute, hangUp()), line, volumeRow = true, video = video)
        if (video != null) videoCard = video to mute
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
    }.let {}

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
        videoCard = null
        picture = null
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private fun hangUp() = button(words("intercom.hang_up"), ButtonKind.NEGATIVE) { calls().hangUp() }

    /** On the main thread: shows the call, or updates the overlay already up. */
    private fun present(
        title: String, line: String, buttons: List<TextView>, lineView: TextView = body(line),
        volumeRow: Boolean = false, video: CallVideo? = null,
    ) {
        stopTimer()
        levelView = null
        val theme = shard.theme
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(theme.title(ctx, title).apply { gravity = Gravity.CENTER; maxLines = 2 }, -1, -2)
            addView(lineView.apply { text = line }, -1, -2)
            if (video != null) {
                // Only the picture can shrink. Reserve both rows of controls on short landscape panels.
                val camera = DoorVideo(ctx, theme, video)
                picture = camera
                addView(camera, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = px(16f) })
            }
            if (volumeRow) addView(volumeRow(), -1, -2)
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, px(20f), 0, 0)
                for (button in buttons) {
                    addView(button, LinearLayout.LayoutParams(0, theme.buttonHeightPx, 1f).apply { marginStart = px(6f); marginEnd = px(6f) })
                }
            }, -1, -2)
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
