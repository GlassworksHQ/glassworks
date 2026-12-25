/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.res.Resources

/*
 * The display's size, for what isn't laid out in the dashboard's page (#4159): dialogs, which are windows of their own over
 * the whole screen, how far a sheet slides in, and what pictures and card layers may hold in memory. A card, a view or a
 * condition asks the page for its size instead.
 */

internal val Resources.displayWidthPx: Int get() = displayMetrics.widthPixels
internal val Resources.displayHeightPx: Int get() = displayMetrics.heightPixels

/** As media queries see it, whole CSS px. */
internal val Resources.displayWidthDp: Int get() = configuration.screenWidthDp
internal val Resources.displayHeightDp: Int get() = configuration.screenHeightDp
