/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.ShardCatalogRows
import java.util.Base64

private val html = Fragments("/dev/glassworks/manage/shards.html")

internal fun shardCatalog(
    rows: ShardCatalogRows,
    homeAssistant: Boolean,
    fields: (SettingsItem.Group, SettingsItem.Action) -> String,
): String {
    val cards = rows.cards.joinToString("") { card ->
        val image = card.artwork()?.use { html.fill("art", "webp" to Base64.getEncoder().encodeToString(it.readBytes())) }
        val action = card.state as? SettingsItem.Action
        val restricted = action?.needsHomeAssistant == true && !homeAssistant
        val button = if (action == null || restricted) "" else html.fill("action",
            "fields_html" to fields(card.group, action), "run" to SettingsItem.Action.RUN,
            "label" to action.label, "title" to action.title)
        val status = if (restricted) manageText("manage.action.admin") else card.status()
        html.fill("offer", "image_html" to image.orEmpty(), "name" to card.name, "button_html" to button,
            "description" to card.description.text(), "status" to status.orEmpty(), "uses" to card.usesLine)
    }
    return html.fill("catalog", "intro" to rows.intro.text(), "cards_html" to cards)
}
