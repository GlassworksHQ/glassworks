/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Native `custom:mushroom-person-card` (Mushroom 5.3.0, `src/cards/person-card/person-card.ts`): the base card's icon in
 * the shape's own colors, the entity picture with `icon_type: entity-picture`, and a badge for where the person is.
 * Every layout, info and icon type is the shared shell's ([MushroomShellCardView]); there are no controls.
 */
class MushroomPersonCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** The badge colors (`utils/theme.ts:155-168`), read while the card is built: the card scope is the build's. */
    private val homeColor = mushroomRgb(ctx, listOf("mush-rgb-state-person-home", "mush-rgb-success", "mush-rgb-green"), MUSH_GREEN)
    private val notHomeColor = mushroomRgb(ctx, listOf("mush-rgb-state-person-not-home", "mush-rgb-danger", "mush-rgb-red"), MUSH_RED)
    private val zoneColor = mushroomRgb(ctx, listOf("mush-rgb-state-person-zone", "mush-rgb-info", "mush-rgb-blue"), MUSH_BLUE)
    private val unknownColor = mushroomRgb(ctx, listOf("mush-rgb-state-person-unknown", "mush-rgb-grey"), MUSH_GREY)

    /**
     * The zones the badge follows ([followZones]); declared before `init`, whose first render fills it. Read on the
     * store's thread by the listener below, so a set that's safe to read while the main thread adds to it.
     */
    private val followedZones: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    init {
        // One listener for every zone the badge follows, made in the card's setup so CardSurface renews it each time a
        // cached card comes back to the window. Following a new zone only adds to [followedZones]: never a subscription
        // of its own, which a detach would drop for good, or which, made while CardSurface catches the card up on its
        // return, would change the list it walks.
        renewing { ctx.store.subscribeAny { changed -> if (changed.any { it in followedZones }) ctx.main.post { drawZoneBadge() } } }
        start()
    }

    override fun render(s: EntityState?) {
        if (s == null) {
            setShapeDisabled("mdi:account")
            setSecondary("…")
            return
        }
        // base-card.ts:263-273 renderIcon: `mushroom-shape-icon .disabled=${!isActive(stateObj)}` with HA's state icon
        // and no inline colors, so an active person's shape takes mushroom-shape-icon's own (`shared/shape-icon.ts`:
        // `--icon-color: var(--primary-text-color)`, `--shape-color: rgba(var(--rgb-primary-text-color), 0.05)`).
        val icon = MdiIcons.resolveIconName(null, s)
        if (mushroomActive(s)) setShapeOwnColors(icon) else setShapeDisabled(icon)
        // person-card.ts:86 computeEntityPicture: the picture in a mushroom-shape-avatar with `icon_type: entity-picture`.
        if (appearance.iconType == "entity-picture") {
            setShapePicture((s.attributes["entity_picture_local"] as? String)?.ifEmpty { null } ?: s.entityPicture)
        }
        // base-card.ts:295 renderStateInfo: HA's formatEntityState ("Home", "Away", a zone's name).
        setSecondary(s.plainState())
        // person-card.ts:133-140 renderBadge: the state badge while available; the shell draws base-card.ts's `mdi:help`
        // over it while unavailable.
        if (s.state != "unavailable") {
            followZones(s)
            val (badgeIcon, color) = stateBadge(s, zones())
            setBadge(badgeIcon, color)
        }
    }

    /** `mushroom-shape-icon` without a `disabled` flag or inline colors: the text color on its 5 % disc. */
    private fun setShapeOwnColors(iconName: String) {
        val c = ctx.theme.primaryTextColor
        shapeIcon.setIcon(config.icon ?: iconName, c)
        val radius = mushIconRadiusPx(ctx)
        shape.background = GradientDrawable().apply {
            if (radius != null) {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radius
            } else {
                shape = GradientDrawable.OVAL
            }
            setColor(CardSurface.withAlpha(c, 0.05f))
        }
    }

    /**
     * person-card.ts:115-131 renderStateBadge: `getStateIcon` and `getStateColor` (`utils.ts:4-36`) over every zone HA
     * holds. Unknown is `mdi:help` in `--rgb-state-person-unknown`, `not_home` `mdi:home-export-outline` in
     * `--rgb-state-person-not-home`, `home` `mdi:home` in `--rgb-state-person-home`; any other state is a zone's name:
     * the zone's own icon (else `mdi:home`) in `--rgb-state-person-zone` when a zone has that `friendly_name`, else
     * `mdi:home` in the home color.
     */
    internal fun stateBadge(s: EntityState, zones: List<EntityState>): Pair<String, Int> = when (s.state) {
        "unknown" -> "mdi:help" to unknownColor
        "not_home" -> "mdi:home-export-outline" to notHomeColor
        "home" -> "mdi:home" to homeColor
        else -> {
            // `zones.find((z) => state === z.attributes.friendly_name)`: the first zone, in the order HA lists them.
            val zone = zones.firstOrNull { (it.attributes["friendly_name"] as? String) == s.state }
            val zoneIcon = (zone?.attributes?.get("icon") as? String)?.takeIf { it.isNotEmpty() }
            (zoneIcon ?: "mdi:home") to (if (zone != null) zoneColor else homeColor)
        }
    }

    /** `Object.values(this.hass.states).filter((s) => s.entity_id.startsWith("zone."))`: the zones the store holds. */
    private fun zones(): List<EntityState> =
        ctx.store.all().keys.filter { it.startsWith("zone.") }.sorted().mapNotNull { ctx.store[it] }

    /**
     * Mushroom reads every zone in `hass.states`. Vitro asks HA for the zones the person may be in, its `in_zones` and
     * the registry's zones, each on its own ([VitroCardContext.watchEntity]), never for every entity, as the tile's
     * person badge does; a zone's change draws the badge again (the listener in `init`).
     */
    private fun followZones(s: EntityState) {
        val ids = ((s.attributes["in_zones"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()) +
            HaDisplay.registry.keys.filter { it.startsWith("zone.") }
        for (id in ids) if (followedZones.add(id)) ctx.watchEntity(id)
    }

    /** A followed zone changed: the badge again, for the person as the store holds them (none while unavailable or gone). */
    private fun drawZoneBadge() {
        val p = eid?.let { ctx.store[it] }?.takeIf { it.state != "unavailable" } ?: return
        val (badgeIcon, color) = stateBadge(p, zones())
        setBadge(badgeIcon, color)
    }
}

internal object MushroomPersonCardSpec : CardSpec(
    type = "custom:mushroom-person-card",
    build = { MushroomPersonCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
