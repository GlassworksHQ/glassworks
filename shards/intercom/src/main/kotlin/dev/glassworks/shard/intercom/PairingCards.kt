/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.ShardContext

/**
 * The cards pairing shows (#2289). None is urgent and none wakes the screen: Do not disturb holds them back, and a
 * pairing request never rings like a call. [answer] takes the other panel's person's Confirm or Decline.
 */
class PairingCards(
    private val shard: ShardContext,
    private val answer: (Boolean) -> Unit,
) : Pairing.Ui {
    private val main = Handler(Looper.getMainLooper())
    private var card: Overlay? = null

    private val words get() = shard.words
    private val ctx get() = shard.context

    override fun confirmThere(name: String, code: String) = main.post {
        show(words("intercom.pair.there_title", "name" to name), words("intercom.pair.there", "name" to name, "code" to spaced(code)), null)
    }.let {}

    override fun askHere(name: String, code: String) = main.post {
        show(words("intercom.pair.here_title", "name" to name), words("intercom.pair.here", "name" to name, "code" to spaced(code)),
            listOf(words("intercom.pair.confirm") to true, words("intercom.pair.decline") to false))
    }.let {}

    override fun done(name: String?, outcome: Pairing.Outcome) = main.post {
        val n = name ?: "?"
        val text = when (outcome) {
            Pairing.Outcome.PAIRED -> words("intercom.pair.paired", "name" to n)
            Pairing.Outcome.DECLINED -> words("intercom.pair.declined", "name" to n)
            Pairing.Outcome.EXPIRED -> words("intercom.pair.expired")
            Pairing.Outcome.BUSY -> words("intercom.pair.busy")
            Pairing.Outcome.FAILED -> words("intercom.pair.failed")
        }
        card?.dismiss()
        card = shard.overlays.showText(words("intercom.pair.title"), text, OverlayOptions(timeoutMs = DONE_MS))
    }.let {}

    private fun show(title: String, text: String, buttons: List<Pair<String, Boolean>>?) {
        card?.dismiss()
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label(title, 24f, bold = true))
            addView(label(text, 17f, bold = false).apply { setPadding(0, px(8f), 0, 0) })
            if (buttons != null) addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, px(20f), 0, 0)
                for ((word, yes) in buttons) addView(pill(word, yes), LinearLayout.LayoutParams(0, px(52f), 1f).apply {
                    marginStart = px(6f); marginEnd = px(6f)
                })
            }, -1, -2)
        }
        // Not urgent: Do not disturb holds it, and it never wakes the screen. Gone after the pairing's own time.
        card = shard.overlays.show(view, OverlayOptions(timeoutMs = Pairing.EXPIRES_MS))
    }

    private fun pill(word: String, yes: Boolean) = TextView(ctx).apply {
        text = word
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        background = GradientDrawable().apply { cornerRadius = px(26f).toFloat(); setColor(if (yes) CONFIRM else NEUTRAL) }
        isClickable = true
        isFocusable = true
        contentDescription = word
        setOnClickListener {
            card?.dismiss()
            card = null
            answer(yes)
        }
    }

    private fun label(s: String, size: Float, bold: Boolean) = TextView(ctx).apply {
        text = s
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    private companion object {
        const val DONE_MS = 6_000L
        val CONFIRM = Color.rgb(0x2E, 0x7D, 0x32)
        val NEUTRAL = Color.argb(0x40, 0xFF, 0xFF, 0xFF)

        /** "123456" as "123 456", as the Manage code shows. */
        fun spaced(code: String) = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code
    }
}
