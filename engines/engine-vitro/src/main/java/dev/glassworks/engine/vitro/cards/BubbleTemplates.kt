/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject

/** Bubble 3.4.3, tools/jinja.js and tools/render-template.js. Share identical requests within the card,
 * including across sub-buttons when the template reads no entity. A result is text, never another config key.
 */
internal class BubbleTemplates {
    private data class Key(val template: String, val entity: String?)
    private val requests = mutableMapOf<Key, MutableList<(String) -> Unit>>()

    private val lastUsers = mutableMapOf<Key, String?>()

    /** Register during card construction. Leave literal fields out, and pending answers blank. */
    fun bind(raw: JSONObject, entity: String?, content: List<String>?, changed: () -> Unit): Map<String, String> {
        val answers = mutableMapOf<String, String>()
        fun register(text: String) {
            if (text in answers || ("{{" !in text && "{%" !in text)) return
            answers[text] = ""
            watch(text, entity) { answer ->
                if (answers.put(text, answer) != answer) changed()
            }
        }
        raw.text("name")?.let(::register)
        raw.text("icon")?.let(::register)
        content?.forEach(::register)
        return answers
    }

    fun watch(text: String, entity: String?, receive: (String) -> Unit) {
        val key = Key(text, entity.takeIf { ENTITY.containsMatchIn(text) })
        requests.getOrPut(key) { mutableListOf() }.add(receive)
    }

    val active get() = requests.isNotEmpty()

    fun start(ctx: VitroCardContext): () -> Unit {
        val stops = requests.map { (key, sinks) ->
            ctx.whileShown.hold { subscribe(ctx, key) { value -> sinks.forEach { it(value) } } }
        }
        return { stops.forEach { it() } }
    }

    private fun subscribe(ctx: VitroCardContext, key: Key, render: (String) -> Unit): () -> Unit {
        val vars = JSONObject()
        if (ENTITY.containsMatchIn(key.template)) {
            val entity = key.entity ?: JSONObject.NULL
            vars.put("entity", entity).put("config", JSONObject().put("entity", entity))
        }
        val readsUser = USER.containsMatchIn(key.template)
        var live = true
        var generation = 0
        var failures = 0
        var retry: Runnable? = null
        var cancel: (() -> Unit)? = null
        fun open() {
            if (!live) return
            val current = ++generation
            cancel?.invoke()
            val request = JSONObject().put("type", "render_template").put("template", key.template)
                .put("strict", false).put("report_errors", false)
            if (vars.length() > 0) request.put("variables", JSONObject(vars.toString()))
            cancel = ctx.subscribeWs(request, { event ->
                val result = event.opt("result")
                ctx.main.post {
                    if (!live || current != generation) return@post
                    failures = 0
                    render(when (result) {
                        null, JSONObject.NULL -> ""
                        is Number -> JSONObject.numberToString(result)
                        else -> result.toString()
                    })
                }
            }, {
                ctx.main.post {
                    if (!live || current != generation) return@post
                    generation++
                    cancel?.invoke()
                    cancel = null
                    // render-template.js: ten seconds per refusal, up to one minute.
                    failures = minOf(failures + 1, 6)
                    retry = Runnable { open() }.also { ctx.main.postDelayed(it, 10_000L * failures) }
                }
            })
        }
        fun refresh() {
            if (!live) return
            if (readsUser) {
                val user = ctx.haUser().opt("name") as? String
                if (vars.has("user") && lastUsers[key] == user) return
                // Keep the previous result through a hide/show, but never across a user change.
                if (key in lastUsers && lastUsers[key] != user) render("")
                lastUsers[key] = user
                vars.put("user", user ?: JSONObject.NULL)
            }
            retry?.let { ctx.main.removeCallbacks(it) }
            failures = 0
            open()
        }
        val unwatch = if (readsUser) ctx.watchToken { ctx.main.post { refresh() } } else null
        refresh()
        return {
            live = false
            retry?.let { ctx.main.removeCallbacks(it) }
            unwatch?.invoke()
            cancel?.invoke()
        }
    }

    private companion object {
        val ENTITY = Regex("""(?:^|[^A-Za-z_0-9])(?:entity|config)(?![A-Za-z_0-9])""")
        val USER = Regex("""(?:^|[^A-Za-z_0-9])user(?![A-Za-z_0-9])""")
    }
}

/** Check each result, including the colors its variables name in this theme. An empty branch clears the styles. */
internal fun renderedBubbleColors(css: String, ctx: VitroCardContext, card: CardConfig): BubbleLook? {
    if ("{%" in css || NativeOptions.defReasons("bubbleButtonColors", css).isNotEmpty()) return null
    return BubbleLook.of(BubbleStyles.parse(css), ctx.theme, ctx.cardVars, BubbleUses(card.raw, card.entity))
        .takeUnless { it.unreadable }
}

/** Keep the slot the parent measured. The web card owns future updates until a rebuild
 * (including a theme change) tries the native card again. */
internal fun CardBuild.conditionalBubble(look: BubbleLook): FrameLayout {
    val slot = FrameLayout(ctx.context)
    val button = BubbleCardView(ctx, card, look) {
        val native = slot.getChildAt(0) as? BubbleCardView ?: return@BubbleCardView
        slot.removeView(native)
        releaseBuildListeners(native)
        slot.addView(island())
    }
    slot.addView(button, MATCH_PARENT, MATCH_PARENT)
    return slot
}
