/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.compat.CardModTemplate
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.whileShown
import org.json.JSONObject

/** How long a changed template may go unanswered before its old style goes, ms. */
private const val ANSWER_MS = 2_000L

/**
 * Renders a card's `card_mod` [template] with the variables card-mod gives it: the card's `config` as the dashboard has
 * it, the signed-in `user`'s name, the address's `hash`, and `panel` (the dashboard and the view). Only the ones it names
 * are sent, so any other template goes as it is. It's asked again when one changes, as card-mod asks on
 * `location-changed`. The style on the card stays until the answer, or goes after a while without one: Home Assistant
 * says nothing about a template it can't render. `browser` is an ID card-mod makes up for each browser, which Vitro
 * hasn't got.
 */
internal fun VitroCardContext.subscribeCardModTemplate(template: String, config: JSONObject, render: (String) -> Unit): () -> Unit {
    val names = CardModTemplate.named(template) - "browser"
    if (names.isEmpty()) return whileShown.subscribeTemplate(template) { main.post { render(it) } }
    var generation = 0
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
        val version = ++generation
        cancel?.invoke()
        if (styled) {
            main.removeCallbacks(clear)
            main.postDelayed(clear, ANSWER_MS)
        }
        val request = JSONObject().put("type", "render_template").put("template", template).put("variables", variables)
        cancel = whileShown.subscribeWs(request, { event ->
            val text = event.opt("result")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
            main.post {
                if (generation == version) {
                    main.removeCallbacks(clear)
                    styled = true
                    render(text)
                }
            }
        }, {})
    }
    val again = { main.post { if (generation >= 0) subscribe() }; Unit }
    val watches = listOfNotNull(
        if ("user" in names) watchToken(again) else null,
        if ("hash" in names || "panel" in names) session.watchPage(again) else null,
        if ("panel" in names) session.viewport?.watch(again) else null, // `panel.viewNarrow`
    )
    subscribe()
    return {
        generation = -1
        main.removeCallbacks(clear)
        watches.forEach { it() }
        cancel?.invoke()
    }
}
