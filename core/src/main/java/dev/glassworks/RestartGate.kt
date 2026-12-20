/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

/**
 * A restart ends the process (exitProcess). A test that must outlive one holds it here: [MainActivity] then logs
 * `restart deferred` and stays up, which the test can read. Never held in the app.
 */
object RestartGate {
    @Volatile var held = false
}