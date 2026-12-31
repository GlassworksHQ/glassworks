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

    /** Only when Settings opens. Test builds already name their commit in [AppBuild.shown]. */
    internal fun aboutVersion(build: AppBuild, commit: String, version: String = build.shown): String {
        val short = parse(commit).take(7)
        return if (build.testBuild.isNotEmpty() || short.isEmpty()) version else "$version · $short"
    }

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
