package @@PACKAGE@@

import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.glassworks.esphome.ActionArg
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.ButtonKind
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext

/**
 * Home Assistant asks a question with the `shard_@@ID@@_ask` action, and the answer comes back as an event an automation
 * can wait for. The shard decides nothing itself: Home Assistant is the brain.
 */
class @@CLASS@@ : Shard {
    private lateinit var shard: ShardContext
    private lateinit var ask: ApiAction
    private lateinit var answer: EventEntity
    private val main = Handler(Looper.getMainLooper())
    private var card: Overlay? = null

    override fun start(context: ShardContext) {
        shard = context
        answer = EventEntity(context.objectId("answer"), context.words("ask.answer"), icon = "mdi:comment-question", eventTypes = listOf("yes", "no", "none"))
        ask = ApiAction(
            context.objectId("ask"),
            args = listOf(ActionArg("question", ActionArgType.STRING, description = "What to ask", example = "Close the garage?")),
            supportsResponse = ActionResponse.STATUS, // Home Assistant waits to hear whether it worked
        ) { call ->
            // What an action throws, Home Assistant shows in the automation's trace.
            val question = call.string("question").trim()
            require(question.isNotEmpty()) { "question is empty" }
            main.post { showQuestion(question) }
            null
        }
    }

    override fun stop() {
        main.removeCallbacksAndMessages(null)
        card?.dismiss()
    }

    override fun entities(): List<ApiEntity> = listOf(answer, ask)

    private fun showQuestion(question: String) {
        val context = shard.appContext
        val theme = shard.theme
        val gap = (12 * context.resources.displayMetrics.density).toInt()
        var said = "none"
        fun button(key: String, kind: ButtonKind, says: String) = theme.button(context, shard.words(key), kind).apply {
            setOnClickListener { said = says; card?.dismiss() }
        }
        val buttons = LinearLayout(context).apply {
            addView(button("ask.no", ButtonKind.QUIET, "no"), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = gap })
            addView(button("ask.yes", ButtonKind.PRIMARY, "yes"), LinearLayout.LayoutParams(0, -2, 1f))
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(theme.title(context, question))
            addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 2 * gap })
        }
        // onDismissed runs once however the card goes: a button, Back, the timeout or the shard stopping.
        card = shard.overlays.show(view, OverlayOptions(timeoutMs = 60_000, wakeScreen = true) { shard.sendEvent(answer, said) })
    }
}
