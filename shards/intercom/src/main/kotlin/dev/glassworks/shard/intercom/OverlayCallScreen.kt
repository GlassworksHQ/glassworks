/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardContext

/**
 * The call as an overlay over the dashboard, in the panel's frame (its label and close come from Core; closing it
 * declines or hangs up, [onClosed]). Urgent, so a call gets through Do not disturb, and it wakes the screen.
 *
 * The view is a title, a line, an empty video area (gone until step 7c puts a door station's picture there) and the
 * buttons. Each button's command runs on [commands], off the main thread: [Calls] waits for its own thread. During a
 * call, − and + under the line step the panel's volume ([CallVolume]), which the line between them reads out; Mute mic
 * is the microphone's alone.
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

    private val words get() = shard.words
    private val ctx: Context get() = shard.context

    override fun incoming(caller: String) = main.post {
        present(words("intercom.incoming.title"), caller, listOf(
            Button(words("intercom.answer"), ANSWER) { calls().answer() },
            Button(words("intercom.decline"), HANG_UP) { calls().hangUp() },
        ))
    }.let {}

    override fun calling(target: String) = main.post {
        present(words("intercom.calling.title"), target, listOf(Button(words("intercom.hang_up"), HANG_UP) { calls().hangUp() }))
    }.let {}

    override fun inCall(peer: String, sinceMs: Long, muted: Boolean) = main.post {
        val line = TextView(ctx)
        present(peer, "", listOf(
            Button(if (muted) words("intercom.unmute") else words("intercom.mute"), NEUTRAL) { calls().mute(!muted) },
            Button(words("intercom.hang_up"), HANG_UP) { calls().hangUp() },
        ), line, volumeRow = true)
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
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private class Button(val label: String, val color: Int, val run: () -> Calls.Problem?)

    /** On the main thread: shows the call, or updates the overlay already up. */
    private fun present(title: String, line: String, buttons: List<Button>, lineView: TextView = TextView(ctx), volumeRow: Boolean = false) {
        stopTimer()
        levelView = null
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(text(title, 26f, bold = true))
            addView(lineView.apply { styled(this, line, 17f, bold = false); alpha = 0.8f })
            if (volumeRow) addView(volumeRow(), -1, -2)
            // Step 7c's door camera goes here; until then it takes no room.
            addView(FrameLayout(ctx).apply { id = VIDEO_ID; visibility = View.GONE }, LinearLayout.LayoutParams(-1, px(0f)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, px(20f), 0, 0)
                for (b in buttons) addView(pill(b), LinearLayout.LayoutParams(0, px(56f), 1f).apply { marginStart = px(6f); marginEnd = px(6f) })
            }, -1, -2)
        }
        val o = overlay
        val updating = o != null && o.isShowing
        val n = if (updating) card else cards.shown().also { card = it }
        // Core calls this later, on the main thread: by then another call's card may be up, which it must leave alone.
        val options = OverlayOptions(urgent = true, wakeScreen = true, onDismissed = {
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
        val level = TextView(ctx).also { styled(it, "", 17f, bold = false); it.maxLines = 1; showLevel(it) }
        levelView = level
        addView(stepPill("−", words("intercom.volume_down"), up = false), LinearLayout.LayoutParams(px(64f), px(48f)))
        addView(level, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(16f); marginEnd = px(16f) })
        addView(stepPill("+", words("intercom.volume_up"), up = true), LinearLayout.LayoutParams(px(64f), px(48f)))
    }

    private fun showLevel(t: TextView) {
        t.text = words("intercom.volume", "level" to volume.percent)
    }

    private fun stepPill(sign: String, label: String, up: Boolean) = TextView(ctx).apply {
        text = sign
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        background = GradientDrawable().apply { cornerRadius = px(24f).toFloat(); setColor(NEUTRAL) }
        isClickable = true
        isFocusable = true
        contentDescription = label
        setOnClickListener { commands.execute { volume.step(up) } }
    }

    private fun pill(b: Button) = TextView(ctx).apply {
        text = b.label
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        background = GradientDrawable().apply { cornerRadius = px(28f).toFloat(); setColor(b.color) }
        isClickable = true
        isFocusable = true
        contentDescription = b.label
        setOnClickListener { commands.execute { b.run() } }
    }

    private fun text(s: String, size: Float, bold: Boolean) = TextView(ctx).also { styled(it, s, size, bold) }

    private fun styled(t: TextView, s: String, size: Float, bold: Boolean) {
        t.text = s
        t.gravity = Gravity.CENTER
        t.setTextColor(Color.WHITE)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        t.maxLines = 2
        if (bold) t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
    }

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    companion object {
        private val ANSWER = Color.rgb(0x2E, 0x7D, 0x32)
        private val HANG_UP = Color.rgb(0xC6, 0x28, 0x28)
        private val NEUTRAL = Color.argb(0x40, 0xFF, 0xFF, 0xFF)

        /** How long a panel call that didn't go through says why. */
        private const val FAILED_MS = 8_000L

        /** The video area's id, for step 7c. */
        const val VIDEO_ID = 0x6c0001
    }
}
