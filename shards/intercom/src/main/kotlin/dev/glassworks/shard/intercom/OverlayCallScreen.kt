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
 * buttons. Each button's command runs on [commands], off the main thread: [Calls] waits for its own thread.
 */
class OverlayCallScreen(
    private val shard: ShardContext,
    private val commands: java.util.concurrent.Executor,
    private val calls: () -> Calls,
    private val onClosed: () -> Unit,
) : CallScreen {
    private val main = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    /** Set while the shard takes its own overlay down, so that dismissal isn't the owner closing it. */
    private var dismissing = false
    private var timer: Runnable? = null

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
        ), line)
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

    override fun dismiss() = main.post {
        stopTimer()
        val o = overlay ?: return@post
        overlay = null
        dismissing = true
        try { o.dismiss() } finally { dismissing = false }
    }.let {}

    private fun stopTimer() {
        timer?.let(main::removeCallbacks)
        timer = null
    }

    private class Button(val label: String, val color: Int, val run: () -> Calls.Problem?)

    /** On the main thread: shows the call, or updates the overlay already up. */
    private fun present(title: String, line: String, buttons: List<Button>, lineView: TextView = TextView(ctx)) {
        stopTimer()
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(text(title, 26f, bold = true))
            addView(lineView.apply { styled(this, line, 17f, bold = false); alpha = 0.8f })
            // Step 7c's door camera goes here; until then it takes no room.
            addView(FrameLayout(ctx).apply { id = VIDEO_ID; visibility = View.GONE }, LinearLayout.LayoutParams(-1, px(0f)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, px(20f), 0, 0)
                for (b in buttons) addView(pill(b), LinearLayout.LayoutParams(0, px(56f), 1f).apply { marginStart = px(6f); marginEnd = px(6f) })
            }, -1, -2)
        }
        val options = OverlayOptions(urgent = true, wakeScreen = true, onDismissed = {
            stopTimer()
            if (!dismissing) { overlay = null; onClosed() }
        })
        val o = overlay
        if (o != null && o.isShowing) o.update(view, options) else overlay = shard.overlays.show(view, options)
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

        /** The video area's id, for step 7c. */
        const val VIDEO_ID = 0x6c0001
    }
}
