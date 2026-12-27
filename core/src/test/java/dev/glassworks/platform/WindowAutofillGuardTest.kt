/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every window the app opens (activities, dialogs, popups, and WindowManager overlays) must guard its root against
 * missing system autofill services (#4660). A new window added without the guard fails here instead of crashing on
 * stripped Android 10/11 builds.
 */
class WindowAutofillGuardTest {
    private val activityDecl = Regex("""\bclass\s+\w+[^{]*:\s*(?:android\.app\.)?Activity\s*\(""")
    private val javaActivityDecl = Regex("""\bclass\s+\w+[^{]*\bextends\s+(?:android\.app\.)?Activity\b""")
    private val dialogCtor = Regex("""(?<![\w.])Dialog\s*\(""")
    private val alertBuilder = Regex("""AlertDialog\.Builder\s*\(""")
    private val popupCtor = Regex("""(?<![\w.])PopupWindow\s*\(""")
    private val directWmAdd = Regex("""\b(?:wm|windowManager)\s*\.\s*addView\s*\(""")

    private val exempt = setOf(
        // Test-only conformance host module (does not ship and does not depend on pane-api).
        "engines/conformance/src/main/java/dev/glassworks/engine/conformance/HostActivity.kt",
    )

    internal data class Counts(val activities: Int, val dialogs: Int, val popups: Int, val overlays: Int)

    internal fun scan(files: List<Pair<String, String>>): Pair<List<String>, Counts> {
        val problems = mutableListOf<String>()
        var activities = 0
        var dialogs = 0
        var popups = 0
        var overlays = 0

        for ((rel, raw) in files) {
            if (rel in exempt) continue
            val code = stripComments(raw)

            if (activityDecl.containsMatchIn(code) || javaActivityDecl.containsMatchIn(code)) {
                activities++
                if (!code.contains("guardAutofill(window)")) {
                    problems += "$rel: Activity must call Platform.guardAutofill(window) in onCreate"
                }
            }

            val importsDialog = "import android.app.Dialog" in code || "android.app.Dialog(" in code
            val importsAlert = "import android.app.AlertDialog" in code || "android.app.AlertDialog.Builder(" in code
            val hasDialog = (importsDialog && dialogCtor.containsMatchIn(code)) ||
                (importsAlert && alertBuilder.containsMatchIn(code))
            if (hasDialog) {
                dialogs++
                val guarded = "keepPanelFullscreen(" in code || "asksForInput(" in code || "guardAutofill" in code
                if (!guarded) {
                    problems += "$rel: Dialog/AlertDialog must call Platform.guardAutofill, asksForInput, or keepPanelFullscreen"
                }
            }

            val importsPopup = "import android.widget.PopupWindow" in code || "android.widget.PopupWindow(" in code
            if (importsPopup && popupCtor.containsMatchIn(code)) {
                popups++
                if ("asksForInput(" !in code && "guardAutofill" !in code) {
                    problems += "$rel: PopupWindow must guard its contentView via asksForInput or Platform.guardAutofill"
                }
            }

            if (rel != "core/src/main/java/dev/glassworks/platform/OverlayWindow.kt") {
                if (directWmAdd.containsMatchIn(code)) {
                    problems += "$rel: WindowManager overlay must use OverlayWindow.add instead of direct addView"
                }
                if ("OverlayWindow.add(" in code) {
                    overlays++
                }
            }
        }
        return problems to Counts(activities, dialogs, popups, overlays)
    }

    @Test
    fun everyAppWindowGuardsAgainstMissingAutofill() {
        val sources = RepoFiles.code(atLeast = 100, inModules = RepoFiles.appModules)
        val (problems, counts) = scan(sources.map { RepoFiles.rel(it) to it.readText() })
        assertEquals("unguarded windows found:\n${problems.joinToString("\n")}", emptyList<String>(), problems)
        assertTrue("expected >= 7 activities, found ${counts.activities}", counts.activities >= 7)
        assertTrue("expected >= 12 dialog files, found ${counts.dialogs}", counts.dialogs >= 12)
        assertTrue("expected >= 6 popup files, found ${counts.popups}", counts.popups >= 6)
        assertTrue("expected >= 4 overlay callers, found ${counts.overlays}", counts.overlays >= 4)
    }

    @Test
    fun sharedWindowHelpersKeepCallingGuardAutofill() {
        val overlay = stripComments(RepoFiles.source("dev/glassworks/platform/OverlayWindow.kt").readText())
        assertTrue("OverlayWindow.add must call Platform.guardAutofill", "Platform.guardAutofill(" in overlay)

        val windowInput = stripComments(RepoFiles.source("dev/glassworks/engine/vitro/cards/WindowInput.kt").readText())
        assertTrue("Window.asksForInput must call Platform.guardAutofill", "Platform.guardAutofill(this)" in windowInput)
        assertTrue("PopupWindow.asksForInput must call Platform::guardAutofill", "Platform::guardAutofill" in windowInput)

        val controls = stripComments(RepoFiles.source("dev/glassworks/engine/vitro/cards/MoreInfoControls.kt").readText())
        assertTrue("keepPanelFullscreen must call asksForInput", "asksForInput(context)" in controls)
    }

    @Test
    fun scannerCatchesUnguardedWindowsAndAcceptsGuardedOnes() {
        val bad = listOf(
            "a/BadActivity.kt" to "class BadActivity : Activity() { override fun onCreate(b: Bundle?) { super.onCreate(b) } }",
            "a/BadDialog.kt" to "import android.app.Dialog\nfun show(c: Context) { Dialog(c).show() }",
            "a/BadAlert.kt" to "import android.app.AlertDialog\nfun show(c: Context) { AlertDialog.Builder(c).show() }",
            "a/BadPopup.kt" to "import android.widget.PopupWindow\nfun show(c: Context) { PopupWindow(c) }",
            "a/BadOverlay.kt" to "fun show(wm: WindowManager, v: View, lp: LayoutParams) { wm.addView(v, lp) }",
        )
        val (badProblems, _) = scan(bad)
        assertEquals(bad.map { it.first }, badProblems.map { it.substringBefore(':') }.distinct())

        val good = listOf(
            "a/GoodActivity.kt" to "class GoodActivity : Activity() { override fun onCreate(b: Bundle?) { super.onCreate(b); Platform.guardAutofill(window) } }",
            "a/GoodDialog.kt" to "import android.app.Dialog\nfun show(c: Context) { val d = Dialog(c); d.window?.keepPanelFullscreen(c); d.show() }",
            "a/GoodAlert.kt" to "import android.app.AlertDialog\nfun show(c: Context) { AlertDialog.Builder(c).show().apply { window?.let(Platform::guardAutofill) } }",
            "a/GoodPopup.kt" to "import android.widget.PopupWindow\nfun show(c: Context) { PopupWindow(c).apply { asksForInput(c) } }",
            "a/GoodOverlay.kt" to "fun show(wm: WindowManager, v: View, lp: LayoutParams) { OverlayWindow.add(wm, v, lp) }",
        )
        val (goodProblems, counts) = scan(good)
        assertEquals(emptyList<String>(), goodProblems)
        assertEquals(Counts(activities = 1, dialogs = 2, popups = 1, overlays = 1), counts)
    }

    private fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inBlock = false
        while (i < text.length) {
            when {
                inBlock -> {
                    val end = text.indexOf("*/", i)
                    if (end < 0) break
                    i = end + 2
                    inBlock = false
                }
                text.startsWith("/*", i) -> {
                    inBlock = true
                    i += 2
                }
                text.startsWith("//", i) -> {
                    val nl = text.indexOf('\n', i)
                    if (nl < 0) break
                    out.append('\n')
                    i = nl + 1
                }
                else -> {
                    out.append(text[i])
                    i++
                }
            }
        }
        return out.toString()
    }
}
