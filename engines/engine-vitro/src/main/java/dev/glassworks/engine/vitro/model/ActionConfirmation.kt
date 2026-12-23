/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

/**
 * HA's `confirmation:` on an action (`ConfirmationRestrictionConfig`): the dialog's [text], [title] and button words
 * ([dismissText], [confirmText]), each null for HA's own, and who is never asked ([exemptions], the users' ids; null
 * with none, as HA's `exemptions` is absent).
 */
data class ActionConfirmation(
    val text: String? = null,
    val title: String? = null,
    val dismissText: String? = null,
    val confirmText: String? = null,
    val exemptions: List<String?>? = null,
) {
    /**
     * Whether [userId] (the signed-in user, null while unknown) is exempt: HA's `exemptions.some((e) => e.user ===
     * hass.user?.id)`. HA's page always knows its user, so an exemption without a user matches nobody there. Vitro asks
     * whoever it doesn't know yet (#3885).
     */
    fun exempts(userId: String?): Boolean = userId != null && exemptions?.contains(userId) == true
}
