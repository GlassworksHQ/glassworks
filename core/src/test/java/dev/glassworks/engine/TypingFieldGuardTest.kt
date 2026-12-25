/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A plain `EditText` goes unheard: a panel would go dark under somebody who types in it (#4190). */
class TypingFieldGuardTest {
    private val made = Regex("""(?<![\w.])(EditText|AutoCompleteTextView|MultiAutoCompleteTextView|SearchView)\s*\(""")

    @Test fun everyFieldOfTheAppsCounts() {
        val code = RepoFiles.code(atLeast = 100, inModules = RepoFiles.appModules)
        val plain = code.filterNot { it.name == "Typing.kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> if (made.containsMatchIn(line)) "${RepoFiles.rel(f)}:${i + 1}: ${line.trim()}" else null }
        }
        assertEquals("make it a TypingField", emptyList<String>(), plain)
        assertTrue("the scan sees the fields there are", code.count { "TypingField(" in it.readText() } >= 10)
    }
}
