/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

/**
 * A dashboard whose last view was deleted. Home Assistant shows its name, its pencil to add one and its place in the
 * sidebar over an empty page (hui-root.ts, seen on 2026.11). There's no view to build that would bring them.
 */
internal fun VitroView.showWithoutViews() {
    closePooledIslands()
    refreshHeader()
}
