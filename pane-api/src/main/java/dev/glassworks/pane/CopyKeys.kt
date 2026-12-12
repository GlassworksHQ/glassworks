/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import java.util.Collections
import java.util.WeakHashMap

/**
 * Gives [this] item a copy key: a stable name for it that doesn't change with the panel's language, and returns the
 * same item, so it reads where the item is made:
 *
 * ```kotlin
 * SettingsItem.Switch(T("radio.wake"), …).keyed("wake")
 * ```
 *
 * The Manage page names a setting by its titles, `/`-joined from the section down ("Who may connect/IP addresses"),
 * when it copies settings from one panel to others and when it changes one ([SettingsChange.keyed]). Titles are in
 * the panel's language, so a pane whose titles come from a catalog keys each item it shows, and each [SettingsItem.Group]
 * and [SettingsItem.Link] above one, with the same key on every panel: then a setting copied from a German panel finds
 * its twin on an English one. An item without a key goes by its title, as before keys.
 *
 * [key] is a short word or two (`wake`, `ip-addresses`): not empty, no `/`, and not [SettingsChange.MASTER] (`on`),
 * a section's own on/off. Keys need only be unique among the items beside it. Never rename one a release has shipped:
 * panels still running it name the setting by the old key.
 *
 * The key belongs to this object, made fresh with the page each time ([copyKey] reads it back); nothing else changes.
 */
fun <T : SettingsItem> T.keyed(key: String): T {
    if (key.isEmpty() || '/' in key) throw IllegalArgumentException("a copy key is a short name with no '/': \"$key\"")
    if (key == SettingsChange.MASTER) throw IllegalArgumentException("\"${SettingsChange.MASTER}\" is a section's own on/off, not a copy key")
    synchronized(CopyKeys.byItem) { CopyKeys.byItem[this] = key }
    return this
}

/** The key [keyed] gave this item, or null for one that goes by its title. */
val SettingsItem.copyKey: String? get() = synchronized(CopyKeys.byItem) { CopyKeys.byItem[this] }

/** Items' copy keys, by the item object itself: an item a page dropped is forgotten with it. */
private object CopyKeys {
    // Identity is what counts: no SettingsItem class overrides equals.
    val byItem: MutableMap<SettingsItem, String> = Collections.synchronizedMap(WeakHashMap())
}
