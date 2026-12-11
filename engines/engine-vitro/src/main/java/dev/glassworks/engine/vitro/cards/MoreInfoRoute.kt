/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore

/**
 * Which More Info dialogs Vitro's sheet ([MoreInfoSheet]) draws, and which go to Home Assistant's frontend instead.
 *
 * HA's dialog (frontend 20261125.1, `src/dialogs/more-info/`, for the HA release the panel talks to) is the spec. A domain with a dialog of its own
 * (`DOMAINS_WITH_MORE_INFO`) or a control in its state row (`input_text`, `text`) that the sheet doesn't draw, or a
 * feature of one it does draw that the sheet leaves out, opens HA's own dialog: never a generic sheet with the controls
 * missing. The rest are HA's default dialog (the state row, the history, the Activity section), which the sheet draws:
 * a number's and an input_number's state row is its slider or box (`state-card-number`); a select's its menu, a
 * button's its Press, an alert's its toggle and an event's its last event ([MoreInfoStateCard]).
 */
internal object MoreInfoRoute {
    /**
     * Why [s]'s dialog goes to HA's frontend, or null when the sheet draws it as HA does. [entityId] names it when
     * there's no state yet (the sheet then waits for one, as HA's dialog does). A domain with a presenter
     * ([MoreInfoPresenters]) decides for itself ([MoreInfoPresenter.handOff]); for the rest, the sheet draws HA's
     * default dialog unless HA has a dialog of its own for them. [store]'s connection tells what HA has answered about
     * the entity so far (a camera's capabilities).
     */
    fun handOff(entityId: String, s: EntityState?, store: EntityStore? = null): String? {
        val domain = entityId.substringBefore('.')
        MoreInfoPresenters[domain]?.let { return it.handOff(entityId, s, store) }
        customUi(s)?.let { return it }
        return if (domain in HA_DIALOGS || domain in HA_ROW_CONTROLS) "$domain's dialog" else null
    }

    /** A custom more-info element (`custom_ui_more_info`): HA's frontend, whatever the domain. */
    fun customUi(s: EntityState?): String? =
        if (s?.attributes?.containsKey("custom_ui_more_info") == true) "a custom more-info element (custom_ui_more_info)" else null

    /**
     * What every control view of the sheet's own leaves to HA's frontend: a custom more-info element ([customUi]). A
     * group's or a scene's members, which more-info-content lists under its control, the sheet draws itself
     * ([MoreInfoMembers], #1894).
     */
    fun entityGap(s: EntityState?): String? = customUi(s)

    /** A domain HA has a dialog of its own for, which the sheet doesn't draw: HA's frontend, after [customUi]. */
    fun haDialog(domain: String, s: EntityState?): String? = customUi(s) ?: "$domain's dialog"

    /**
     * HA's `DOMAINS_WITH_MORE_INFO` with no presenter: the sheet has no view for them. Humidifier's is decided by its
     * presenter ([MoreInfoSheet.Presenters.HA_DIALOG_TOGGLE]), vacuum's and update's by their
     * features.
     */
    internal val HA_DIALOGS = setOf(
        "calendar", "configurator", "conversation", "counter", "date", "datetime", "group", "image", "input_datetime",
        "lawn_mower", "person", "remote", "sun", "time",
        // HA 2026.12's timer list (more-info-timer_list).
        "timer_list", "valve", "water_heater",
    )

    /** `DOMAINS_HIDE_DEFAULT_MORE_INFO` whose state row is a control the sheet doesn't draw. */
    internal val HA_ROW_CONTROLS = setOf("input_text", "text")
}

/** HA's `supportsFeature`: [bit] is set in the entity's `supported_features`. */
internal fun EntityState?.supports(bit: Int): Boolean =
    ((this?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0) and bit != 0

/**
 * What HA's lock, fan and climate dialogs draw that the sheet's don't, by HA's `LockEntityFeature`, `FanEntityFeature`
 * and `ClimateEntityFeature` bits (`src/data/lock.ts`, `src/data/fan.ts`, `src/data/feature/climate_entity_feature.ts`):
 * each sends the dialog to HA's frontend, with its reason.
 */
internal object MoreInfoGaps {
    const val LOCK_OPEN = 1
    const val FAN_OSCILLATE = 2
    const val FAN_DIRECTION = 4
    const val FAN_PRESET_MODE = 8

    /** more-info-lock's Open button, for a lock that supports `OPEN`. */
    fun lock(s: EntityState?): String? = if (s.supports(LOCK_OPEN)) "lock's Open button" else null

    /** HA's `ClimateEntityFeature` bits behind the controls the sheet's climate view doesn't draw (#1906). */
    const val CLIMATE_TARGET_HUMIDITY = 4
    const val CLIMATE_FAN_MODE = 8
    const val CLIMATE_SWING_MODE = 32
    const val CLIMATE_SWING_HORIZONTAL_MODE = 512

    /**
     * more-info-climate's controls the sheet doesn't draw yet (#1906): the temperature/humidity toggle (`TARGET_HUMIDITY`
     * alone), and the fan, swing and horizontal swing menus, each with its list (`fan_modes`, `swing_modes`,
     * `swing_horizontal_modes`), as `render()` checks them.
     */
    fun climate(s: EntityState?): String? {
        fun menu(bit: Int, list: String) = s.supports(bit) && s?.attributes?.get(list) != null
        val gap = s.supports(CLIMATE_TARGET_HUMIDITY) || menu(CLIMATE_FAN_MODE, "fan_modes") ||
            menu(CLIMATE_SWING_MODE, "swing_modes") || menu(CLIMATE_SWING_HORIZONTAL_MODE, "swing_horizontal_modes")
        return if (gap) "climate's fan, swing and target humidity controls" else null
    }

    /** HA's `LightEntityFeature.EFFECT` (`data/light.ts`). */
    const val LIGHT_EFFECT = 4

    /**
     * more-info-light's effect menu (#1908), which the sheet's light view doesn't draw yet: `supportsEffects &&
     * stateObj.attributes.effect_list`, as its `render()` checks.
     */
    fun light(s: EntityState?): String? =
        if (s.supports(LIGHT_EFFECT) && s?.attributes?.get("effect_list") != null) "light's effect menu" else null

    /** more-info-fan's preset mode menu (with its `preset_modes`), its direction and its oscillation switch. */
    fun fan(s: EntityState?): String? {
        val preset = s.supports(FAN_PRESET_MODE) && s?.attributes?.get("preset_modes") != null
        return if (preset || s.supports(FAN_OSCILLATE or FAN_DIRECTION)) "fan's preset mode, direction and oscillation controls" else null
    }
}

/** HA's `VacuumEntityFeature` (`src/data/vacuum.ts`). */
internal object VacuumFeatures {
    const val PAUSE = 4
    const val STOP = 8
    const val RETURN_HOME = 16
    const val FAN_SPEED = 32
    const val STATUS = 128
    const val LOCATE = 512
    const val CLEAN_SPOT = 1024
    const val STATE = 4096
    const val START = 8192
    const val CLEAN_AREA = 16384

    fun has(s: EntityState?, bit: Int): Boolean = s.supports(bit)
}

/** HA's `UpdateEntityFeature` (`src/data/update.ts`). */
internal object UpdateFeatures {
    const val INSTALL = 1
    const val SPECIFIC_VERSION = 2
    const val PROGRESS = 4
    const val BACKUP = 8
    const val RELEASE_NOTES = 16

    fun has(s: EntityState?, bit: Int): Boolean = s.supports(bit)
}
