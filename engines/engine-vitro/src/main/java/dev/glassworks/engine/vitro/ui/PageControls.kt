/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * What a card can ask of the page it's on, as a Mushroom `back` or `menu` chip does. A session without a page (More
 * Info's, a test) has none, and such a chip does nothing.
 */
internal class PageControls(
    /** The browser's `history.back()`: the page before this one, a subview's `back_path` not read. Nothing without one. */
    val back: () -> Unit,
    /** HA's `hass-toggle-menu` event: what the header's menu button does. */
    val toggleMenu: () -> Unit,
    /** Mushroom's hass-quick-bar-trigger. Home Assistant checks the signed-in user's access to each section. */
    val quickBar: (mode: String) -> Unit = {},
    /** HA's own device dialog over its Other devices page, for this device's area. */
    val assignArea: (deviceId: String) -> Unit = {},
    private val directions: () -> ((Double, Double) -> Boolean)? = { null },
) {
    // A page can outlive a pause or a lock. Check the host again when opening the menu and on the tap.
    val openDirections get() = directions()
}
