/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Google Play bans an app that installs its own updates: nothing of Pocket's updater is in this build (#1499). */
class PocketHasNoUpdaterOnPlayTest {
    @Test fun noneOfItIsCompiledIn() {
        for (name in listOf("PocketUpdates", "PocketUpdateCard", "PocketUpdateStore", "AndroidUpdateWork", "UpdateWork")) {
            assertTrue(name, runCatching { Class.forName("dev.glassworks.pocket.$name") }.exceptionOrNull() is ClassNotFoundException)
        }
        val factory = PocketUpdatingFactory::class.java.declaredFields.map { it.type.name }
        assertFalse(factory.any { it.startsWith("dev.glassworks.pocket.PocketUpdates") })
    }

    /** Each file of the updater is where this build doesn't look for code. */
    @Test fun itsFilesAreOutsideThisBuildsSources() {
        val own = File("src/selfUpdate/java/dev/glassworks/pocket").list().orEmpty().toSet() - "PocketUpdatingFactory.kt"
        assertTrue(own.size >= 4)
        for (dir in listOf("src/main", "src/play", "src/shardHost")) assertTrue(File(dir).walkTopDown().none { it.name in own })
    }
}
