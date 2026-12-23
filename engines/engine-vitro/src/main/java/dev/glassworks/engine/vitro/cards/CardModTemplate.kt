/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** The variables card-mod 4.2.1 gives a style's template (`bind_template`, helpers/templates.ts). */
internal object CardModTemplate {
    private val JINJA = Regex("""\{\{.*?\}\}|\{%.*?%\}""", RegexOption.DOT_MATCHES_ALL)
    private val NAMES = Regex("""\b(config|user|browser|hash|panel)\b""")

    /** The ones [template] names in its Jinja, not in the CSS round it (`user-select`). */
    fun named(template: String): Set<String> =
        JINJA.findAll(template).flatMapTo(LinkedHashSet()) { block -> NAMES.findAll(block.value).map { it.value } }
}

/**
 * Renders a card's `card_mod` [template] with the variables card-mod gives it: the card's `config` ([raw]), the signed-in
 * `user`'s name, the address's `hash`, and `panel` (the dashboard and the view). Only the ones it names are sent, so any
 * other template goes as it is. It's asked again when one changes, as card-mod asks on `location-changed`; the style on
 * the card stays until the answer. Home Assistant never answers a template it can't render, and the card keeps its own
 * style. `browser` is an ID card-mod makes up for each browser, which Vitro hasn't got.
 */
internal fun VitroCardContext.subscribeCardModTemplate(template: String, raw: JSONObject, render: (String) -> Unit): () -> Unit {
    val names = CardModTemplate.named(template) - "browser"
    if (names.isEmpty()) return subscribeTemplate(template) { main.post { render(it) } }
    var generation = 0
    var sent: String? = null
    var cancel: (() -> Unit)? = null
    fun subscribe() {
        val variables = JSONObject()
        // The signed-in user can come after the card: a style that asks for them waits.
        if ("user" in names) variables.put("user", haUser().opt("name") as? String ?: return)
        if ("config" in names) variables.put("config", JSONObject(raw.toString()))
        if ("hash" in names) variables.put("hash", pageUrl()?.substringAfter('#', "").orEmpty())
        if ("panel" in names) variables.put("panel", session.cardModPanel(scope.build))
        val key = variables.toString()
        if (key == sent) return
        sent = key
        val version = ++generation
        cancel?.invoke()
        val request = JSONObject().put("type", "render_template").put("template", template).put("variables", variables)
        cancel = subscribeWs(request, { event ->
            val text = event.opt("result")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
            main.post { if (generation == version) render(text) }
        }, {})
    }
    val again = { main.post { if (generation >= 0) subscribe() }; Unit }
    val watches = listOfNotNull(
        if ("user" in names) watchToken(again) else null,
        if ("hash" in names || "panel" in names) session.watchPage(again) else null,
    )
    subscribe()
    return {
        generation = -1
        watches.forEach { it() }
        cancel?.invoke()
    }
}
