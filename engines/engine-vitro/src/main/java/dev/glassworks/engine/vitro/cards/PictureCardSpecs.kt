/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.ui.HaGridSize
import org.json.JSONArray

internal object PictureCardSpec : CardSpec(
    type = "picture",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 5 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = { if (!truthy("image") && !truthy("image_entity")) "Image required" else null },
)

internal object PictureEntityCardSpec : CardSpec(
    type = "picture-entity",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = {
        when {
            !truthy("entity") -> "Entity must be specified"
            domainOf("entity") !in setOf("camera", "image", "person") && !truthy("image") && !truthy("state_image") &&
                !truthy("camera_image") && !truthy("show_entity_picture") -> "No image source configured"
            else -> null
        }
    },
)

internal object PictureGlanceCardSpec : CardSpec(
    type = "picture-glance",
    build = { PictureCardView(ctx, card) },
    masonry = MasonrySize.Static { 3 },
    // Measured in HA: the picture cards span the section's full width at their image's height.
    gridDefaults = { HaGridSize(12, null) },
    fullHeight = true,
    configError = {
        val e = raw.opt("entities")
        if (e !is JSONArray || !hasImage(raw, ::truthy)) "Invalid configuration" else processConfigEntities(e)
    },
)
