/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.ShardContext

/**
 * The cards pairing shows (#2289). None is urgent and none wakes the screen: Do not disturb holds them back, and a
 * pairing request never rings like a call, and during a call none shows at all ([IntercomCards]). [answer] takes the other panel's person's Confirm or Decline.
 */
class PairingCards(
    private val shard: ShardContext,
    private val cards: IntercomCards,
    private val answer: (Boolean) -> Unit,
) : Pairing.Ui {
    private val main = Handler(Looper.getMainLooper())
    private var card: Overlay? = null

    private val words get() = shard.words
    private val ctx get() = shard.appContext

    override fun confirmThere(name: String, code: String) = main.post {
        show(words("intercom.pair.there_title", "name" to name), words("intercom.pair.there", "name" to name, "code" to spaced(code)), null)
    }.let {}

    override fun askHere(name: String, code: String) = main.post {
        show(words("intercom.pair.here_title", "name" to name), words("intercom.pair.here", "name" to name, "code" to spaced(code)),
            listOf(words("intercom.pair.confirm") to true, words("intercom.pair.decline") to false))
    }.let {}

    override fun done(name: String?, outcome: Pairing.Outcome) = main.post {
        card?.dismiss()
        card = null
        // Whoever cancelled, or typed an address that came to nothing, is in the settings, which say it.
        if (outcome in IN_SETTINGS) return@post
        card = cards.say(words("intercom.pair.title"), doneText(words, name, outcome), DONE_MS)
    }.let {}

    private fun show(title: String, text: String, buttons: List<Pair<String, Boolean>>?) {
        card?.dismiss()
        val theme = shard.theme
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(theme.title(ctx, title).apply { gravity = Gravity.CENTER }, -1, -2)
            addView(theme.body(ctx, text).apply {
                gravity = Gravity.CENTER
                breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED
                setPadding(0, px(8f), 0, 0)
            }, -1, -2)
            if (buttons != null) addView(CallButtons(ctx, buttons.map { (word, yes) -> button(word, yes) }, px(44f), px(12f), air = 0).apply {
                setPadding(px(6f), px(16f), px(6f), 0)
            }, -1, -2)
        }
        // Not urgent: Do not disturb holds it, and it never wakes the screen. Gone after the pairing's own time. Core's
        // close control stays: closing it leaves the pairing to run out, like ignoring it.
        card = cards.show(view, Pairing.EXPIRES_MS)
    }

    private fun button(word: String, yes: Boolean) = shard.theme.button(ctx, word, if (yes) ButtonKind.PRIMARY else ButtonKind.QUIET).apply {
        contentDescription = word
        setOnClickListener {
            card?.dismiss()
            card = null
            answer(yes)
        }
    }

    private fun px(dp: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics).toInt()

    internal companion object {
        private const val DONE_MS = 6_000L
        private val IN_SETTINGS = setOf(Pairing.Outcome.CANCELLED, Pairing.Outcome.NO_ANSWER, Pairing.Outcome.OTHER_BUSY)

        /** "123456" as "123 456", as the Manage code shows. */
        fun spaced(code: String) = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code

        /** How a pairing ended, as the card and the settings say it. */
        fun doneText(words: dev.glassworks.shard.Words, name: String?, outcome: Pairing.Outcome): String {
            val n = name ?: "?"
            return when (outcome) {
                Pairing.Outcome.PAIRED -> words("intercom.pair.paired", "name" to n)
                Pairing.Outcome.DECLINED -> words("intercom.pair.declined", "name" to n)
                Pairing.Outcome.EXPIRED -> words("intercom.pair.expired")
                Pairing.Outcome.BUSY -> words("intercom.pair.busy")
                Pairing.Outcome.FAILED -> words("intercom.pair.failed")
                Pairing.Outcome.NO_ANSWER -> words("intercom.pair.no_answer", "address" to n)
                Pairing.Outcome.OTHER_BUSY -> words("intercom.pair.other_busy")
                Pairing.Outcome.CANCELLED -> words("intercom.pair.cancelled")
            }
        }
    }
}
