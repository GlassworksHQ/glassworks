/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import dev.glassworks.update.Optimization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** About's star line: the panel shows GitHub's address, and the Manage page's row links to it, in a new tab. */
class ManageAboutStarTest {
    @Test fun onlyFullCommitsLinkToGitHub() {
        val f = ManageFixture()
        val b = f.Browser().also { it.signInWithHa() }
        fun page(commit: String): String {
            f.statusFn = { f.status.copy(gitCommit = commit, about = listOf("Frame" to "One & <two>")) }
            return b.get("/about").text()
        }
        val sha = "abcdef0123456789abcdef0123456789abcdef01"
        val full = page(" ${sha.uppercase()}\n")
        val link = full.substringAfter("""href="https://github.com/GlassworksHQ/glassworks/commit/$sha"""", "").substringBefore("</a>")
        assertTrue(link, """target="_blank" rel="noopener noreferrer"""" in link && """title="$sha"""" in link)
        assertTrue(link, "<b>Commit</b>" in link && ">abcdef0</span>" in link)
        assertTrue("One &amp; &lt;two&gt;" in full)
        for (short in listOf("abcdef0", "abcdef012345")) {
            val text = page(short)
            assertTrue("<b>Commit</b>" in text && "<em>abcdef0</em>" in text)
            assertFalse("/commit/" in text)
        }
        for (bad in listOf("", "123456", sha + "a", """abcdef0"><script>bad()</script>""")) {
            val text = page(bad)
            assertFalse("<b>Commit</b>" in text || "/commit/" in text || "bad()" in text)
        }
    }

    @Test fun optimizeRequiresAnEligibleAnswerAndASignedInPostWithCsrf() {
        val f = ManageFixture()
        val version = SettingsItem.Info({ "Glassworks 1.3" }, { "" })
        f.statusFn = { f.status.copy(sections = f.status.sections + SettingsSection("about", "About", listOf(version))) }
        val b = f.Browser()
        val path = "/action/optimize"
        f.optimization = Optimization.NO
        f.canOptimize = true
        b.post(path, emptyMap())
        b.signInWithHa()
        assertEquals(403, b.post(path, emptyMap()).status)
        b.get(path)
        assertEquals(0, f.optimizeRequests)
        for (state in Optimization.entries) {
            f.optimization = state
            val page = b.get("/about").text()
            val allowed = state == Optimization.NO || state == Optimization.INCONCLUSIVE
            assertEquals(allowed, path in page)
            assertEquals(allowed, "Makes Glassworks open faster. Takes a few minutes." in page)
            if (allowed) {
                val row = page.substringAfter("""<div class="row go">""", "").substringBefore("</form>")
                assertTrue(row, "<b>Optimized: " in row)
                assertTrue(row, if (state == Optimization.NO) "No</b>" in row else "Couldn" in row)
                assertFalse(row, "<em>" in row)
                assertTrue(row, """<button class="pill sm" type="submit">Optimize</button>""" in row)
            }
        }
        f.optimization = Optimization.NO
        val form = mapOf("csrf" to b.csrf())
        assertEquals(303, b.post(path, form).status)
        assertEquals(1, f.optimizeRequests)
        f.attempted = true
        assertTrue("still isn’t optimized. Try again later." in b.get("/about").text())
        f.canOptimize = false
        assertFalse(path in b.get("/about").text())
        b.post(path, form)
        assertEquals(1, f.optimizeRequests)
    }

    @Test fun failedOptimizationGivesAFirstStepEvenWhenTheSizeIsInconclusive() {
        val f = ManageFixture()
        val b = f.Browser().also { it.signInWithHa() }
        f.optimizationFailed = true
        for (state in Optimization.entries) {
            f.optimization = state
            f.canOptimize = true
            val page = b.get("/about").text()
            val retry = "Try again in a few minutes, or restart the panel first. The last try didn't finish."
            assertEquals(state.name, state != Optimization.YES, retry in page)
            if (state == Optimization.YES) assertTrue("<em>Yes</em>" in page)
            assertFalse(state.name, "Makes Glassworks open faster" in page)
        }
    }

    @Test fun aboutFollowsAnOptimizationAndOnlyOffersIdleAdviceForNo() {
        val f = ManageFixture()
        val version = SettingsItem.Info({ "Glassworks 1.3" }, { "" })
        f.statusFn = { f.status.copy(sections = f.status.sections + SettingsSection("about", "About", listOf(version))) }
        val b = f.Browser().also { it.signInWithHa() }
        assertFalse("<b>Optimized</b>" in b.get("/about").text())
        for ((state, word) in mapOf(
            Optimization.NO to "No", Optimization.YES to "Yes", Optimization.CHECKING to "Checking…",
            Optimization.RUNNING to "Optimizing…", Optimization.UNKNOWN to "Couldn",
        )) {
            f.optimization = state
            val page = b.get("/about").text()
            val row = page.substringAfter("<b>Glassworks 1.3</b>", "").substringAfter("<b>Optimized</b>", "").substringBefore("</div>\n").substringBefore("<div class=\"row")
            assertTrue(row, row.contains("<em>$word"))
            assertTrue(row, ("plugged in and idle" in row.substringAfter("</em>")) == (state == Optimization.NO))
            val live = state == Optimization.RUNNING || state == Optimization.CHECKING
            assertTrue(("http-equiv=\"refresh\"" in page) == live)
            assertTrue(("This page reloads every 3 seconds" in page) == live)
            assertFalse("http-equiv=\"refresh\"" in b.get("/about?live=off").text())
        }
    }

    @Test
    fun theStarRowLinksToTheRepositoryInANewTab() {
        val f = ManageFixture()
        val star = SettingsItem.Info({ CoreSettings.STAR_TITLE }, { "${CoreSettings.STAR_DETAIL}\n${CoreSettings.STAR_ADDRESS}" })
        f.statusFn = { f.status.copy(sections = f.status.sections + SettingsSection("about", "About", listOf(star))) }
        val b = f.Browser().also { it.signInWithHa() }
        val page = b.get("/about").text()
        val row = page.substringAfter("""<a class="row" href="https://github.com/GlassworksHQ/glassworks" target="_blank" rel="noopener noreferrer">""", "")
        assertTrue(page, row.isNotEmpty())
        val inRow = row.substringBefore("</a>")
        assertTrue(inRow, inRow.contains("<b>Enjoying Glassworks?</b>") && inRow.contains("Star it on GitHub to help others find it."))
        // the address on its own line, as on the panel: the detail's line break kept, not run on
        assertTrue(inRow, inRow.contains("<span class=\"lines\">Star it on GitHub to help others find it.\ngithub.com/GlassworksHQ/glassworks</span>"))
        assertTrue(page, page.contains(".row span.lines{white-space:pre-line}"))
        assertFalse("not the static row other Info items get", page.contains("""<div class="row static"><div><b>Enjoying Glassworks?</b>"""))
    }
}
