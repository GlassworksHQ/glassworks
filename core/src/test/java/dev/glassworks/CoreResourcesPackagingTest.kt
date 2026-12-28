/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards `core/src/main/resources` against filenames stripped by AGP's default APK packaging excludes.
 * JVM and Robolectric tests read `src/main/resources` straight off the classpath, so a resource named
 * `overview.html` or `package.html` passes unit tests and then throws `IllegalStateException` on real panels.
 */
class CoreResourcesPackagingTest {
    @Test
    fun noCoreResourceMatchesAgpDefaultExcludes() {
        val dir = listOf(File("src/main/resources"), File("core/src/main/resources")).first(File::isDirectory)
        val forbiddenNames = setOf("overview.html", "package.html", "thumbs.db", "picasa.ini")
        val offenders = dir.walkTopDown()
            .filter(File::isFile)
            .filter { file ->
                val name = file.name.lowercase()
                name in forbiddenNames || name.endsWith(".kotlin_builtins") || name.endsWith("~")
            }
            .map { it.relativeTo(dir).path }
            .toList()
        assertTrue(
            "Resources stripped by AGP default APK packaging excludes: $offenders",
            offenders.isEmpty(),
        )
    }
}
