/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.CardModTemplate
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/** How long a changed template may go unanswered before its old style goes, ms. */
private const val ANSWER_MS = 2_000L

/**
 * Renders a card's `card_mod` [template] with the variables card-mod gives it: the card's `config` as the dashboard has
 * it, the signed-in `user`'s name, the address's `hash`, and `panel` (the dashboard and the view). Only the ones it names
 * are sent, so any other template goes as it is. It's asked again when one changes, as card-mod asks on
 * `location-changed`. The style on the card stays until the answer, or goes if Home Assistant refuses the current
 * subscription or (after a variable change) after [ANSWER_MS] without one: Home Assistant says nothing about a template
 * it can't render. `browser` is an ID card-mod makes up for each browser, which Vitro hasn't got.
 */
internal fun VitroCardContext.subscribeCardModTemplate(template: String, config: JSONObject, render: (String) -> Unit): () -> Unit {
    val current = AtomicReference<Any?>()
    fun open(
        start: (onResult: (String) -> Unit, onError: (JSONObject?) -> Unit) -> (() -> Unit),
        onAnswer: (String) -> Unit,
        onFail: () -> Unit,
    ): () -> Unit {
        var endHold: (() -> Unit)? = null
        var refused = false
        val hold = whileShown.hold {
            val token = Any()
            current.set(token)
            val stop = start(
                { css -> main.post { if (current.get() === token) onAnswer(css) } },
                { err ->
                    main.post {
                        if (current.get() !== token) return@post
                        if (err != null) {
                            current.compareAndSet(token, null)
                            val end = endHold
                            if (end != null) end() else refused = true
                        }
                        onFail()
                    }
                },
            )
            val cleanup: () -> Unit = {
                current.compareAndSet(token, null)
                stop()
            }
            cleanup
        }
        endHold = hold
        if (refused) hold()
        return hold
    }

    val names = CardModTemplate.named(template) - "browser"
    if (names.isEmpty()) {
        val end = open(
            start = { onResult, onError -> session.subscribeTemplateWithError(template, onResult, onError) },
            onAnswer = render,
            onFail = { render("") },
        )
        return {
            current.set(null)
            end()
        }
    }
    var live = true
    var dirtyWhileShelved = false
    var sent: String? = null
    var cancel: (() -> Unit)? = null
    var styled = false
    val clear = Runnable {
        styled = false
        render("")
    }
    fun subscribe() {
        val variables = JSONObject()
        if ("user" in names) {
            // Who's signed in can come after the card: a style that asks waits. A user can be without a name.
            val user = haUser().takeIf { it.length() > 0 } ?: return
            variables.put("user", user.opt("name") as? String ?: JSONObject.NULL)
        }
        if ("hash" in names) variables.put("hash", pageUrl()?.substringAfter('#', "").orEmpty())
        if ("panel" in names) variables.put("panel", session.cardModPanel(scope.build))
        // What can change. The card's config can't.
        val key = variables.toString()
        if (key == sent) return
        sent = key
        if ("config" in names) variables.put("config", config)
        cancel?.invoke()
        if (styled) {
            main.removeCallbacks(clear)
            main.postDelayed(clear, ANSWER_MS)
        }
        val request = JSONObject().put("type", "render_template").put("template", template).put("variables", variables)
        cancel = open(
            start = { onResult, onError ->
                session.subscribeWs(request, { event ->
                    onResult(event.opt("result")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty())
                }, onError)
            },
            onAnswer = { text ->
                main.removeCallbacks(clear)
                styled = true
                render(text)
            },
            onFail = {
                main.removeCallbacks(clear)
                styled = false
                render("")
            },
        )
    }
    val again = {
        main.post {
            if (!live) return@post
            if (whileShown.isShelved) dirtyWhileShelved = true else subscribe()
        }
        Unit
    }
    val watches = listOfNotNull(
        if ("user" in names) watchToken(again) else null,
        if ("hash" in names || "panel" in names) session.watchPage(again) else null,
        if ("panel" in names) session.viewport?.watch(again) else null, // `panel.viewNarrow`
        if ("hash" in names || "panel" in names) whileShown.onUnshelved {
            if (live && dirtyWhileShelved) {
                dirtyWhileShelved = false
                subscribe()
            }
        } else null,
    )
    subscribe()
    return {
        live = false
        current.set(null)
        main.removeCallbacks(clear)
        watches.forEach { it() }
        cancel?.invoke()
    }
}
