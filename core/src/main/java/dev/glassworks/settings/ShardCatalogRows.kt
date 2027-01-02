/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import java.io.InputStream

internal class ShardCatalogRows(
    val intro: SettingsItem.Note,
    val cards: List<Card>,
    remaining: List<SettingsItem>,
) : AbstractList<SettingsItem>() {
    /** What went wrong, if anything did: over the cards, where it's seen. */
    val urgent: SettingsItem.Status? = remaining.firstNotNullOfOrNull { (it as? SettingsItem.Status)?.takeIf { s -> s.problem() } }
    val remaining = remaining.filter { it !== urgent }
    private val items = listOfNotNull(urgent, intro) + cards.map { it.group } + this.remaining
    override val size get() = items.size
    override fun get(index: Int) = items[index]

    class Card(
        val id: String,
        val name: String,
        val description: SettingsItem.Note,
        val uses: SettingsItem.Info,
        val state: SettingsItem,
        private val artworkProvider: () -> InputStream? = { bundledArtwork(id) },
        /** The panel is installing it now. */
        val working: () -> Boolean = { false },
    ) {
        val group = SettingsItem.Group(name, listOf(description, uses, state)).keyed("catalog:$id")
        val usesLine get() = "${uses.title()} · ${uses.detail()}"
        fun status(): String? = when (state) {
            is SettingsItem.Info -> listOf(state.title(), state.detail()).filter(String::isNotEmpty).joinToString(" · ")
            is SettingsItem.Action -> state.detail().takeIf { it.isNotBlank() }
            else -> null
        }

        fun artwork(): InputStream? = artworkProvider()
    }

    companion object {
        internal fun bundledArtwork(id: String): InputStream? = when (id) {
            "photos", "intercom", "nowplaying", "gestures", "mcp" ->
                ShardCatalogRows::class.java.getResourceAsStream("/dev/glassworks/shards/$id.webp")
            else -> null
        }
    }
}
