/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.MarkdownEmphasis
import dev.glassworks.engine.vitro.cards.MdHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** A 20 KB Markdown text (a template can write one) with marks all over it, many of them unclosed, is read and shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MarkdownLongTextTest {
    private fun long(s: String) = s.repeat(SIZE / s.length + 1).take(SIZE)

    /** What [markdown] says, read on a stack no deeper than a phone's main thread has. */
    private fun read(name: String, markdown: String): String {
        val task = FutureTask { MdHtml.fromMarkdown(markdown).textContent() }
        Thread(null, task, name, STACK).apply { isDaemon = true }.start()
        return task.get(SECONDS, TimeUnit.SECONDS)
    }

    private fun words(s: String) = s.count { it.isLetter() }

    @Test fun textsOfUnclosedMarksKeepEveryWord() {
        for (mark in listOf("*", "**", "***", "_", "__", "~", "~~", "*a _", "`a ``", "<", "[", "[a", "\\*", "a*", "a*b", "*a **b _c __d ~~e ")) {
            val text = long("${mark}a ") + "\n\nEnd *of* it"
            val said = read("unclosed $mark", text)
            assertTrue("$mark: the end is there", said.trimEnd().endsWith("End of it"))
            assertEquals("$mark: every letter", words(text), words(said))
        }
    }

    @Test fun marksInsideMarksStopSomewhereAndKeepEveryWord() {
        val text = "*a **b ".repeat(1400) + "c** d* ".repeat(1400)
        assertEquals(words(text), words(read("deep", text)))
        val links = "[a ".repeat(3000) + "](/x)".repeat(3000)
        // CommonMark / marked forbids nested links, so only the innermost `[a ](/x)` links and the outer `[a ` stay text.
        val readLinks = read("links", links)
        assertTrue(readLinks.startsWith("[a [a [a "))
        assertEquals(3000, readLinks.count { it == 'a' })
        // An image's words are its alt text: the picture is there, and so is the word after it.
        assertEquals("after", read("images", "![".repeat(1400) + "a" + "](a)".repeat(1400) + "after").trim())
    }

    @Test fun aMarkMayBeAskedAboutInAnyOrder() {
        val text = "**a** b ***c** d* *e*"
        fun said(s: MarkdownEmphasis.Span?) = s?.run { "$tag $from-$to, $end" }
        // Alone, each on a reader of its own.
        val alone = text.indices.filter { text[it] == '*' }.associateWith { said(MarkdownEmphasis(text) { _, _ -> null }.at(it, "")) }
        assertEquals("strong 2-3, 5", alone[0])
        val one = MarkdownEmphasis(text) { _, _ -> null }
        assertEquals("the first mark", alone[0], said(one.at(0, "")))
        assertEquals("the first mark again", alone[0], said(one.at(0, "")))
        for (at in alone.keys + alone.keys.reversed() + alone.keys.shuffled(Random(3))) assertEquals("the mark at $at", alone[at], said(one.at(at, "")))
    }

    @Test fun aLinkCodeOrTagThatNeverEndsIsText() {
        for (start in listOf("[a](", "[", "`", "<a ", "<!-- ", "[a](/x (", "[a](/x \"")) {
            val said = read("open $start", "a " + start + long("word ") + "*end*")
            assertTrue("$start: ${said.takeLast(20)}", said.trimEnd().endsWith("end"))
        }
    }

    @Test fun anyMixOfMarksIsRead() {
        val random = Random(7)
        val bits = listOf("*", "**", "***", "_", "__", "`", "``", "[", "](", ")", "]", "~~", "~", "<", ">", "\\", "word", "a", " ", " ", " ", ".", "!", "ü", "🌡")
        repeat(3) { n -> read("mix $n", buildString { while (length < SIZE) append(bits[random.nextInt(bits.size)]) }) }
    }

    @Test fun longHostileReferenceLinksEmailsAndTasksAreReadQuickly() {
        val cases = listOf(
            "unclosed refs" to "[a ".repeat(6_000) + "[x]: /u",
            "open ref brackets" to "[a][b".repeat(4_000) + "\n\n[a]: /u",
            "many defs" to (1..1_500).joinToString("\n") { "[k$it]: /p/$it" } + "\n\n[k1] [k1500]",
            "long label def" to "[" + "a".repeat(2_000) + "]: /u\n\nend",
            "bare email dots" to "a.".repeat(6_000) + "@b.c",
            "many at signs" to "a@b.".repeat(5_000) + "c",
            "unclosed angle email" to "<a@b".repeat(5_000) + " end",
            "many task items" to "- [ ] item\n".repeat(1_500),
            "many alert markers" to "> [!NOTE]\n".repeat(1_500) + "> end",
        )
        for ((name, md) in cases) {
            assertTrue("$name returned text", read(name, md).isNotEmpty())
        }
    }

    private companion object {
        const val SIZE = 20_000
        const val STACK = 512L * 1024

        /** Each takes well under a second; this only tells reading from being stuck, on a busy machine too. */
        const val SECONDS = 30L
    }
}
