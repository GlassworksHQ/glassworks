/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.content.Context

/**
 * Reads the Git commit SHA baked into the application's assets at build time (`glassworks-build-commit.txt`),
 * or `""` when built outside a Git checkout. Lets local Manage clients match the exact Vitro engine
 * rules and docs for the build running on the panel, even for untagged builds from `main`.
 */
object BuildCommit {
    private val HEX = Regex("^[0-9a-f]{7,40}$")
    const val ASSET = "glassworks-build-commit.txt"

    fun read(context: Context): String {
        val raw = runCatching {
            context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        return parse(raw)
    }

    internal fun parse(raw: String?): String {
        val normalized = raw?.trim()?.lowercase().orEmpty()
        return if (HEX.matches(normalized)) normalized else ""
    }
}
