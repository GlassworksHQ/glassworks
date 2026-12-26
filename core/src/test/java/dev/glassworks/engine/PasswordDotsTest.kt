/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Application
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import dev.glassworks.testing.PasswordDots
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A password stands as dots only while nothing after its input type sets another transformation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34], application = Application::class)
class PasswordDotsTest {
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    private fun field(set: EditText.() -> Unit): EditText = TypingField(RuntimeEnvironment.getApplication()).apply { layoutParams = ViewGroup.LayoutParams(600, 100); set() }

    @Test fun oneLineComesBeforeThePasswordType() {
        PasswordDots.check("one line, then the type", field { setSingleLine(true); inputType = password })
        PasswordDots.check("how many lines it takes is no matter", field { setSingleLine(true); inputType = password; maxLines = 1 })
        PasswordDots.check("another type and back", field { setSingleLine(true); inputType = password; inputType = InputType.TYPE_CLASS_TEXT; inputType = password })
        for ((what, set) in listOf<Pair<String, EditText.() -> Unit>>("one line" to { setSingleLine(true) }, "several lines" to { isSingleLine = false })) {
            assertEquals("$what after the type shows it", "1234", PasswordDots.drawn(field { setSingleLine(true); inputType = password; set(); setText("1234") }))
        }
    }

    private val type = Regex("""\binputType\s*=(?!=)|\bsetInputType\s*\(""")
    private val takesDots = Regex("""\b(setSingleLine|setTransformationMethod|setAllCaps)\s*\(|\b(isSingleLine|transformationMethod|isAllCaps)\s*=(?!=)""")
    private val comment = Regex("""(?<!:)//[^\n]*|/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

    /** The lines of [code] that can take the dots off: after an input type set in the same block or one around it. */
    private fun dotsTaken(code: String): List<Int> {
        val bare = comment.replace(code) { m -> m.value.replace(Regex("[^\n]"), " ") }
        val typed = type.findAll(bare).mapTo(HashSet()) { it.range.first }
        val takes = takesDots.findAll(bare).mapTo(HashSet()) { it.range.first }
        val blocks = ArrayDeque(listOf(false))
        val found = ArrayList<Int>()
        for ((i, c) in bare.withIndex()) {
            if (c == '{') blocks.addLast(false)
            if (c == '}' && blocks.size > 1) blocks.removeLast()
            if (i in typed) blocks[blocks.lastIndex] = true
            if (i in takes && blocks.any { it }) found += bare.substring(0, i).count { it == '\n' } + 1
        }
        return found
    }

    /** In every file with a password field. How many lines a field takes (`maxLines`) leaves the dots, so it may follow. */
    @Test fun nothingTakesTheDotsOffAfterThePasswordType() {
        val files = RepoFiles.code(atLeast = 100, inModules = RepoFiles.appModules).map { it to it.readText() }.filter { (_, code) -> "_VARIATION_PASSWORD" in code }
        assertTrue("the scan sees the password fields there are", files.size >= 5)
        assertEquals("set the one-line rule before the input type", emptyList<String>(), files.flatMap { (f, code) -> dotsTaken(code).map { "${RepoFiles.rel(f)}:$it" } })
    }

    @Test fun theScanSeesTheWrongOrder() {
        assertEquals(listOf(3), dotsTaken("field.apply {\n    inputType = PASSWORD\n    setSingleLine()\n}"))
        assertEquals(listOf(2), dotsTaken("t.inputType = flags\nif (many) { t.isSingleLine = false }"))
        assertEquals(emptyList<Int>(), dotsTaken("a.apply {\n    setSingleLine()\n    inputType = PASSWORD // then no setSingleLine()\n}\nb.apply { setSingleLine() }"))
    }
}
