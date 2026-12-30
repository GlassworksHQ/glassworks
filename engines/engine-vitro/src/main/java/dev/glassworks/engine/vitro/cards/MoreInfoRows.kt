/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.net.Uri
import dev.glassworks.engine.vitro.data.EntityState

/**
 * What More Info's header offers beside History (`ha-more-info-dialog.ts`, the same in 2026.10 to 2026.12, but
 * 2026.10 has no snapshot, which Vitro offers there too): the gear and the ⋮ menu's rows. All of who gets which is in [of] (#2473).
 */
internal class MoreInfoRows private constructor(
    /** The gear: Home Assistant's settings of the entity. */
    val settings: Boolean,
    /** The menu's rows in order, in the groups a line parts. No menu without one. */
    val groups: List<List<Row>>,
) {
    enum class Row { SNAPSHOT, DIRECTIONS, ADD_TO, EDIT_FAVORITES, DEVICE, SERVICE, EDIT, RELATED, DETAILS }

    /** An entity as the rows see it. */
    class About(
        val domain: String,
        /** `getFavoritesDialogHandler` knows it, and it's in the registry. */
        val favorites: Boolean = false,
        /** It has a device, or a service ([service], the registry's `entry_type`). */
        val device: Boolean = false, val service: Boolean = false,
        /** Home Assistant's page to edit it ([editPath]). */
        val edit: String? = null,
        val snapshot: Boolean = domain == "camera",
        val directions: Boolean = false,
    )

    companion object {
        /**
         * An administrator gets all of them where Home Assistant's sidebar is in view. Without one, as a panel is by default,
         * none that leads into Home Assistant's settings, which its owner has put out of reach (docs/vitro-differences.md):
         * the details stay, which Vitro shows itself and which lead nowhere. Anybody has a camera's snapshot, as in Home Assistant.
         */
        fun of(about: About, admin: Boolean, sidebarHidden: Boolean): MoreInfoRows {
            val common = listOfNotNull(Row.SNAPSHOT.takeIf { about.snapshot }, Row.DIRECTIONS.takeIf { about.directions })
            val groups = when {
                !admin -> listOf(common)
                sidebarHidden -> listOf(common, listOf(Row.DETAILS))
                else -> listOf(
                    common, listOf(Row.ADD_TO),
                    if (about.favorites) listOf(Row.EDIT_FAVORITES) else emptyList(),
                    listOfNotNull(
                        if (about.service) Row.SERVICE else if (about.device) Row.DEVICE else null,
                        Row.EDIT.takeIf { about.edit != null }, Row.RELATED, Row.DETAILS,
                    ),
                )
            }
            return MoreInfoRows(admin && !sidebarHidden, groups.filter { it.isNotEmpty() })
        }

        /** `getFavoritesDialogHandler`, for an entity of the registry. */
        fun hasFavorites(s: EntityState): Boolean {
            val features = (s.attributes["supported_features"] as? Number)?.toInt() ?: 0
            return when (s.domain) {
                "light" -> (s.attributes["supported_color_modes"] as? List<*>).orEmpty().any { it in COLOR_MODES }
                "cover" -> features and (SET_POSITION or SET_TILT_POSITION) != 0
                "valve" -> features and SET_POSITION != 0
                "timer" -> true
                else -> false
            }
        }

        private const val SET_POSITION = 4
        private const val SET_TILT_POSITION = 128
        private val COLOR_MODES = setOf("color_temp", "hs", "xy", "rgb", "rgbw", "rgbww")

        /**
         * `_shouldShowEditIcon` and `_goToEdit`: an automation's or a scene's by its `id`, a person's too, a script's by its
         * [uniqueId] in the registry. Home Assistant compares `editable` with the word "false" and so offers a person from YAML too,
         * whose page can't be edited: not here. Null for the rest, and without the id its page would be nobody's.
         */
        fun editPath(s: EntityState, uniqueId: String?): String? {
            val id = when (s.domain) {
                "automation", "scene" -> s.attributes["id"]?.toString()
                "person" -> s.attributes["id"]?.toString().takeIf { s.attributes["editable"]?.toString() != "false" }
                "script" -> uniqueId
                else -> null
            }
            return id?.takeIf { it.isNotEmpty() }?.let { listOf("/config", s.domain, "edit", Uri.encode(it)).joinToString("/") }
        }
    }
}
