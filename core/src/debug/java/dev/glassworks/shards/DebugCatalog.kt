/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.update.Releases
import java.io.File

/**
 * A **debug build's** test catalog (#2483): `files/shard-drop/catalog-override.json`, dropped there as
 * [ShardDebugReceiver] says, in place of the catalog the app ships. It may list shards signed with any key, whose
 * packages are on a throwaway `shards-test/…` pre-release of this repo, so "Add a shard" can be tried on a panel before
 * the real shards are released. A release build compiles `src/release`'s [debugCatalog] instead, which has no file to
 * read (ShardDebugHookTest).
 */
internal fun debugCatalog(context: Context): OfficialCatalog? {
    val file = File(File(context.filesDir, ShardDebugReceiver.DROP), OVERRIDE)
    if (!file.isFile) return null
    return try {
        OfficialCatalog.parse(file.readText(), official = { true }, packageUrl = { _, _, url -> url.startsWith(TEST_RELEASES) && url.endsWith(".gwp") })
            .also { c ->
                // Once per file, not on every draw of the page.
                val seen = "${file.lastModified()}:${file.length()}"
                if (logged != seen) {
                    logged = seen
                    EspHomeLog.w("Using the test shard catalog ${file.path}: ${c.entries.joinToString { e -> "${e.id} ${e.version}" }}")
                }
            }
    } catch (e: OfficialCatalog.Refused) {
        EspHomeLog.w("The test shard catalog ${file.path} left out: ${e.message}")
        null
    }
}

/** The test catalog last logged, by its file's time and size. */
@Volatile private var logged: String? = null

/** The test catalog's file name, in the debug hook's drop folder. */
private const val OVERRIDE = "catalog-override.json"

/** Where a test catalog's packages may be: a `shards-test/…` release of this repo, never a real shard's. */
private const val TEST_RELEASES = "https://github.com/" + Releases.REPO + "/releases/download/shards-test/"
