/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The engine and its process know nothing of Vitro or of a card type: the next kind of script brings a space of its own. */
class ScriptsBoundaryTest {
    private val module = File(RepoFiles.root, "engines/engine-vitro-scripts")

    @Test fun `nothing in the process knows who uses it`() {
        val files = (File(module, "src/main/java/dev/glassworks/scripts").walk() + File(module, "src/main/resources").walk() + File(module, "native/src").walk()).filter { it.isFile }.toList()
        assertTrue("the scan sees them", files.size >= 8)
        val words = Regex("""engine\.vitro|button-?card|lovelace""", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), files.filter { words.containsMatchIn(it.readText()) }.map { it.name })
    }

    @Test fun `nothing here writes to a log`() {
        val main = File(module, "src/main/java").walk().filter { it.extension == "kt" } + File(module, "native/src").walk().filter { it.isFile }
        assertEquals(emptyList<String>(), main.filter { Regex("""\bLog\.|println|printf\(|__android_log|printStackTrace""").containsMatchIn(it.readText()) }.map { it.name }.toList())
    }

    /** GitHub's runners name another one in ANDROID_NDK_HOME, and the library would differ with who builds it. */
    @Test fun `the library is built with the one NDK this module names`() {
        val build = File(module, "build.gradle.kts").readText()
        assertTrue("ndkVersion.set(\"27.2.12479018\")" in build)
        assertTrue("environmentVariable" !in build)
    }
}
