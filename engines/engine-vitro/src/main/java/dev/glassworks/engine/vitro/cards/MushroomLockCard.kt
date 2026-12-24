/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.ActionGestures
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Native `custom:mushroom-lock-card` (Mushroom 5.3.0, `src/cards/lock-card/`): HA's icon for the lock's state in
 * Mushroom's lock colors, and `mushroom-lock-buttons-control`'s buttons for that state. The card has no options of its
 * own: every layout, info and icon type is the shared shell's ([MushroomShellCardView]).
 */
class MushroomLockCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    // utils/theme.ts:176-187 (the lock's colors) and :77 (`--rgb-state-lock`), read while the card is built.
    private val lockedColor = mushroomRgb(ctx, listOf("mush-rgb-state-lock-locked", "mush-rgb-green"), MUSH_GREEN)
    private val unlockedColor = mushroomRgb(ctx, listOf("mush-rgb-state-lock-unlocked", "mush-rgb-red"), MUSH_RED)
    private val pendingColor = mushroomRgb(ctx, listOf("mush-rgb-state-lock-pending", "mush-rgb-orange"), MUSH_ORANGE)
    private val lockColor = mushroomRgb(ctx, listOf("mush-rgb-state-lock", "mush-rgb-blue"), MUSH_BLUE)

    // controls/lock-buttons-control.ts:22-50 LOCK_BUTTONS, in their order, each titled with Mushroom's English
    // `editor.card.lock.*` (its other languages aren't bundled). The pending button has no title (`""`).
    private val lockButton = mushroomButton("mdi:lock", "Lock") { call("lock", "lock") }
    private val unlockButton = mushroomButton("mdi:lock-open", "Unlock") { call("lock", "unlock") }
    private val pendingButton = mushroomButton("mdi:lock-clock", "") {}
    private val openButton = mushroomButton("mdi:door-open", "Open") { call("lock", "open") }

    /** The buttons, in LOCK_BUTTONS' order. */
    internal val buttons: List<FrameLayout> = listOf(lockButton, unlockButton, pendingButton, openButton)

    init {
        // lock-card.ts:113-120: the actions are always drawn (`hasControls` is true), even with no button shown.
        val row = controlRow()
        buttons.forEach {
            ActionGestures.guardTap(it)
            addCell(row, it)
        }
        start()
    }

    override fun render(s: EntityState?) {
        val state = s?.state.orEmpty()
        // lock-card.ts:126-158 renderIcon: `--rgb-state-lock` (blue), the locked, unlocked or pending color over it,
        // and the disabled look only while unavailable (`.disabled=${!isAvailable(stateObj)}`), an unknown lock included.
        val color = when (state) {
            "locked" -> lockedColor
            "unlocked" -> unlockedColor
            "locking", "unlocking" -> pendingColor
            else -> lockColor
        }
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:lock"
        setShape(icon, color, s != null && state != "unavailable")
        // lock-card.ts:89 computeEntityPicture: the picture with `icon_type: entity-picture`, when the lock has one.
        if (appearance.iconType == "entity-picture") {
            setShapePicture(s?.let { (it.attributes["entity_picture_local"] as? String)?.ifEmpty { null } ?: it.entityPicture })
        }
        // base-card.ts:295 renderStateInfo: HA's formatEntityState.
        setSecondary(s?.formattedState() ?: "…")
        // lock-buttons-control.ts:74-86: the buttons whose isVisible holds, each disabled while the lock is unavailable
        // or by its own isDisabled (the pending one always, open while an action is pending).
        val supportsOpen = ((s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0) and LOCK_SUPPORT_OPEN != 0
        val pending = state == "locking" || state == "unlocking"
        lockButton.visibility = if (state == "unlocked") VISIBLE else GONE
        unlockButton.visibility = if (state == "locked") VISIBLE else GONE
        pendingButton.visibility = if (pending) VISIBLE else GONE
        openButton.visibility = if (supportsOpen && state == "unlocked") VISIBLE else GONE
        val available = s != null && state != "unavailable"
        setMushroomButtonEnabled(lockButton, available)
        setMushroomButtonEnabled(unlockButton, available)
        setMushroomButtonEnabled(pendingButton, false)
        setMushroomButtonEnabled(openButton, available && !pending)
        controls.visibility = if (s == null) GONE else VISIBLE
    }

    private companion object {
        /** HA's `LockEntityFeature.OPEN`. */
        const val LOCK_SUPPORT_OPEN = 1
    }
}

internal object MushroomLockCardSpec : CardSpec(
    type = "custom:mushroom-lock-card",
    build = { MushroomLockCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
