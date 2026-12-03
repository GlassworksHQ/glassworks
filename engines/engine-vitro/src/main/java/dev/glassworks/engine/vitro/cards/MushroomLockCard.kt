/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.VitroCardContext

private const val LOCKED_GREEN = 0xFF4CAF50.toInt()
private const val ALERT_RED = 0xFFF44336.toInt()
private const val PENDING_ORANGE = 0xFFFF9800.toInt()

/** Native `custom:mushroom-lock-card`: green while locked, red while unlocked, one button that does the opposite. */
class MushroomLockCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val row = controlRow()
    private val lockButton = mushroomButton("mdi:lock-outline", "Lock") { call("lock", "lock") }
    private val unlockButton = mushroomButton(iconOr("mdi:lock-open-variant-outline", "mdi:lock-open"), "Unlock") { call("lock", "unlock") }
    private val openButton = mushroomButton(iconOr("mdi:door-open", "mdi:lock-open"), "Open") { call("lock", "open") }

    init {
        addCell(row, lockButton)
        addCell(row, unlockButton)
        addCell(row, openButton)
        start()
    }

    override fun render(s: EntityState?) {
        val state = s?.state.orEmpty()
        val (icon, color) = when (state) {
            "locked" -> "mdi:lock" to LOCKED_GREEN
            "unlocked", "open" -> "mdi:lock-open" to ALERT_RED
            "jammed" -> iconOr("mdi:lock-alert", "mdi:lock") to ALERT_RED
            "locking", "unlocking", "opening" -> iconOr("mdi:lock-clock", "mdi:lock") to PENDING_ORANGE
            else -> "mdi:lock" to ctx.theme.secondaryTextColor
        }
        // lock-card.ts `renderIcon`: `.disabled=${!isAvailable(stateObj)}`, an unknown lock included.
        setShape(icon, color, s != null && s.state != "unavailable")
        setSecondary(s?.let { titleCase(it.state) } ?: "…")
        val supportsOpen = ((s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0) and 1 != 0
        lockButton.visibility = if (state == "locked" || state == "locking") GONE else VISIBLE
        unlockButton.visibility = if (state == "unlocked" || state == "unlocking" || state == "open") GONE else VISIBLE
        openButton.visibility = if (supportsOpen && state == "locked") VISIBLE else GONE
        controls.visibility = if (s == null || s.isUnavailable) GONE else VISIBLE
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-alarm-control-panel-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomLockCardSpec : CardSpec(
    type = "custom:mushroom-lock-card",
    build = { MushroomLockCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
