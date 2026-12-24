/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * A card context for the chart tests: a Robolectric activity, an empty store, the dark default theme, no Home Assistant
 * behind it, and its clock stopped at [now].
 */
internal fun chartTestContext(now: Long): VitroCardContext {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
    return VitroCardContext(
        context = activity, haBase = "http://192.0.2.1", store = dev.glassworks.engine.vitro.data.EntityStore(),
        theme = dev.glassworks.engine.vitro.theme.ThemeResolver.resolve(dev.glassworks.engine.vitro.theme.ThemeCatalog(), true),
        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
    )
}
