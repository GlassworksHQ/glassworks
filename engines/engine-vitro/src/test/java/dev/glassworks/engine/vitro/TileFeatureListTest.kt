/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tile feature's view and its line in `native-options.json` are written in two places. Without the line Home
 * Assistant's page draws the whole view and the native feature never shows (January's `time-set` and `timer-progress`).
 */
class TileFeatureListTest {
    @Test
    fun everyFeatureTheTileBuildsIsListed() {
        val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
        val source = RepoFiles.code(atLeast = 200, inModules = listOf(engine)).single { it.name == "TileCardFeatures.kt" }.readText()
        val body = source.replace("\r", "").substringAfter("private fun TileCardView.buildFeatureView(").substringBefore("\n}\n")
        val built = Regex("""(?m)^ {8}((?:"[a-z-]+",?\s*)+)->""").findAll(body)
            .flatMap { line -> Regex("\"([a-z-]+)\"").findAll(line.groupValues[1]).map { it.groupValues[1] } }.toSet()
        assertTrue("read ${built.size} features", built.size > 40)
        val listed = NativeOptions.schema.getJSONObject("defs").getJSONObject("tileFeature").getJSONObject("cases").keys().asSequence().toSet()
        assertEquals("built, but not in native-options.json", emptySet<String>(), built - listed)
    }
}
