/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks direct window creation sites in app modules (`Activity` subclasses, `Dialog`, `AlertDialog`, `AlertDialog.Builder`,
 * `PopupWindow`, and `WindowManager` overlays) so each site:
 * 1. Guards its root against Android 11's missing-autofill crash (#4660).
 * 2. Opens secondary windows (`Dialog`, `AlertDialog`, `AlertDialog.Builder`, `PopupWindow`) through `showForPanel` /
 *    `showPanelDialog` so Android's system bars follow the owning activity's policy without flashing (#4800).
 *
 * This is a source scan of direct sites, not a runtime check of dynamic reflection or third-party shard dialogs.
 */
class WindowAutofillGuardTest {
    private val activityDecl = Regex("""\bclass\s+(\w+)[^{]*:\s*(?:android\.app\.)?Activity\s*\(""")
    private val javaActivityDecl = Regex("""\bclass\s+(\w+)[^{]*\bextends\s+(?:android\.app\.)?Activity\b""")
    private val dialogSite = Regex("""(?<!\w)(?:android\.app\.)?Dialog\s*\(""")
    private val alertSite = Regex("""(?<!\w)(?:android\.app\.)?AlertDialog(?:\.Builder)?\s*\(""")
    private val popupSite = Regex("""(?<!\w)(?:android\.widget\.)?PopupWindow\s*\(""")
    private val wmBinding = Regex("""(?:val|var)\s+(\w+)\s*(?::\s*(?:android\.view\.)?WindowManager\b[^=\n]*|[^=\n]*=\s*[^\n]*(?:WindowManager::class|WINDOW_SERVICE|windowManager))""")
    private val wmParam = Regex("""\b(\w+)\s*:\s*(?:android\.view\.)?WindowManager\b""")
    private val inlineWmAdd = Regex("""getSystemService\s*\([^)]*(?:WindowManager|WINDOW_SERVICE)[^)]*\)\s*\??\.\s*addView\s*\(""")

    private val memberOrTopFun = Regex("""\n(?:    )?(?:private |internal |protected |public |override )?fun\s+""")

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

            // Judge each Activity subclass declaration individually.
            val actMatches = (activityDecl.findAll(code) + javaActivityDecl.findAll(code)).sortedBy { it.range.first }.toList()
            for ((idx, m) in actMatches.withIndex()) {
                activities++
                val end = actMatches.getOrNull(idx + 1)?.range?.first ?: code.length
                val body = code.substring(m.range.first, end)
                if ("guardAutofill(window)" !in body) {
                    problems += "$rel:${lineOf(code, m.range.first)}: Activity ${m.groupValues[1]} must call Platform.guardAutofill(window)"
                }
            }

            // Judge each Dialog(...), AlertDialog.Builder(...), and PopupWindow(...) creation site individually.
            // Combine all secondary window sites in one sorted stream so a guarded popup cannot hide an unguarded
            // Dialog (or vice versa) in the same function.
            val importsDialog = "import android.app.Dialog" in code
            val importsAlert = "import android.app.AlertDialog" in code
            val importsPopup = "import android.widget.PopupWindow" in code
            val rawDialogs = dialogSite.findAll(code).filter { m ->
                val qualified = m.value.startsWith("android.app.")
                val prev = code.substring(maxOf(0, m.range.first - 24), m.range.first)
                val isDecl = prev.trimEnd().endsWith("class")
                val isOtherQualifier = !qualified && prev.trimEnd().endsWith(".")
                !isDecl && !isOtherQualifier && (qualified || importsDialog)
            }
            val rawAlerts = alertSite.findAll(code).filter { m ->
                m.value.startsWith("android.app.") || importsAlert
            }
            val rawPopups = popupSite.findAll(code)
                .filter { it.value.startsWith("android.widget.") || importsPopup }

            val allWindows = (
                rawDialogs.map { false to it } +
                    rawAlerts.map { false to it } +
                    rawPopups.map { true to it }
                ).sortedBy { it.second.range.first }.toList()

            val contentAssignRegex = Regex("""(?:\bcontentView\s*=|\bsetContentView\s*\()""")
            for ((idx, entry) in allWindows.withIndex()) {
                val (isPopup, m) = entry
                val nextStart = allWindows.getOrNull(idx + 1)?.second?.range?.first ?: code.length
                if (!isPopup) {
                    dialogs++
                    val slice = windowSlice(code, m.range.first, nextStart, maxLines = 100)
                    val shownThroughPanel = "showForPanel(" in slice || "showPanelDialog(" in slice
                    if (!shownThroughPanel) {
                        problems += "$rel:${lineOf(code, m.range.first)}: Dialog/AlertDialog must open via showForPanel or showPanelDialog (#4800, #4660)"
                    }
                } else {
                    popups++
                    val slice = windowSlice(code, m.range.first, nextStart, maxLines = 45)
                    val contentAssign = contentAssignRegex.find(slice)?.range?.first ?: -1
                    val panelShowPos = slice.lastIndexOf("showForPanel(")
                    val guardPos = maxOf(slice.lastIndexOf("asksForInput("), slice.lastIndexOf("guardAutofill"), panelShowPos)
                    if (panelShowPos < 0) {
                        problems += "$rel:${lineOf(code, m.range.first)}: PopupWindow must open via showForPanel (#4800, #4660)"
                    } else if (contentAssign >= 0 && panelShowPos < contentAssign) {
                        problems += "$rel:${lineOf(code, m.range.first)}: PopupWindow must call showForPanel after setting contentView"
                    } else if (guardPos < 0 || (contentAssign >= 0 && guardPos < contentAssign)) {
                        problems += "$rel:${lineOf(code, m.range.first)}: PopupWindow must call asksForInput/guardAutofill after setting contentView"
                    }
                }
            }

            // Also require at least as many showForPanel/showPanelDialog calls as secondary windows built in each function.
            if (allWindows.isNotEmpty()) {
                val fnStarts = listOf(0) + memberOrTopFun.findAll(code).map { it.range.first }.toList() + listOf(code.length)
                val helperCall = Regex("""\b(?:showForPanel|showPanelDialog)\s*\(""")
                for (i in 0 until fnStarts.size - 1) {
                    val start = fnStarts[i]
                    val end = fnStarts[i + 1]
                    val built = allWindows.count { it.second.range.first in start until end }
                    if (built > 0) {
                        val shown = helperCall.findAll(code.substring(start, end)).count()
                        if (shown < built) {
                            val firstWindow = allWindows.first { it.second.range.first in start until end }.second.range.first
                            val msg = "$rel:${lineOf(code, firstWindow)}: built $built window(s) in one function but only $shown showForPanel/showPanelDialog call(s)"
                            if (problems.none { it.startsWith("$rel:") }) problems += msg
                        }
                    }
                }
            }

            // Flag any direct WindowManager.addView outside OverlayWindow.kt, regardless of variable name.
            if (rel != "core/src/main/java/dev/glassworks/platform/OverlayWindow.kt") {
                val wmNames = buildSet {
                    add("windowManager")
                    wmBinding.findAll(code).forEach { add(it.groupValues[1]) }
                    wmParam.findAll(code).forEach { add(it.groupValues[1]) }
                }
                for (name in wmNames) {
                    val call = Regex("""(?<!\w)${Regex.escape(name)}\s*\??\.\s*addView\s*\(""")
                    call.findAll(code).forEach { m ->
                        problems += "$rel:${lineOf(code, m.range.first)}: WindowManager overlay ($name.addView) must use OverlayWindow.add"
                    }
                }
                inlineWmAdd.findAll(code).forEach { m ->
                    problems += "$rel:${lineOf(code, m.range.first)}: WindowManager overlay must use OverlayWindow.add"
                }
                overlays += Regex("""OverlayWindow\.add\s*\(""").findAll(code).count()
            }
        }
        return problems to Counts(activities, dialogs, popups, overlays)
    }

    @Test
    fun everyAppWindowSiteGuardsAgainstMissingAutofill() {
        val sources = RepoFiles.code(atLeast = 100, inModules = RepoFiles.appModules)
        val (problems, counts) = scan(sources.map { RepoFiles.rel(it) to it.readText() })
        assertEquals("unguarded windows found:\n${problems.joinToString("\n")}", emptyList<String>(), problems)
        assertTrue("expected >= 7 activities, found ${counts.activities}", counts.activities >= 7)
        // The license list and document share one AlertDialog subclass, down from two builders.
        assertTrue("expected >= 13 dialog sites, found ${counts.dialogs}", counts.dialogs >= 13)
        val licences = sources.single { RepoFiles.rel(it) == "core/src/main/java/dev/glassworks/Licences.kt" }
        assertEquals(1, scan(listOf(licences.name to licences.readText())).second.dialogs)
        assertTrue("expected >= 6 popup sites, found ${counts.popups}", counts.popups >= 6)
        assertTrue("expected >= 4 overlay sites, found ${counts.overlays}", counts.overlays >= 4)
    }

    @Test
    fun sharedWindowHelpersKeepCallingGuardAutofill() {
        val overlay = stripComments(RepoFiles.source("dev/glassworks/platform/OverlayWindow.kt").readText())
        assertTrue("OverlayWindow.add must call Platform.guardAutofill", "Platform.guardAutofill(" in overlay)

        val windowInput = stripComments(RepoFiles.source("dev/glassworks/engine/vitro/cards/WindowInput.kt").readText())
        assertTrue("Window.asksForInput must call Platform.guardAutofill", "Platform.guardAutofill(this)" in windowInput)
        assertTrue("PopupWindow.asksForInput must call Platform::guardAutofill", "Platform::guardAutofill" in windowInput)

        val panelWindow = stripComments(RepoFiles.source("dev/glassworks/engine/PanelWindow.kt").readText())
        assertTrue("PanelWindow must guard dialog autofill", "Platform.guardAutofill(w)" in panelWindow)
        assertTrue("PanelWindow must guard popup autofill", "Platform::guardAutofill" in panelWindow)
        assertTrue("PanelWindow must open dialogs unfocusable first", "FLAG_NOT_FOCUSABLE" in panelWindow)
        assertTrue("PanelWindow must hide dialog bars via Platform", "Platform.hideSystemBarsWithInsets(" in panelWindow)
        assertTrue("PanelWindow must hide popup bars via Platform", "Platform.hideViewSystemBars(" in panelWindow)

        val controls = stripComments(RepoFiles.source("dev/glassworks/engine/vitro/cards/MoreInfoControls.kt").readText())
        assertTrue("showPanelDialog must call asksForInput", "asksForInput(context)" in controls)
        assertTrue("showPanelDialog must delegate to showForPanel", "showForPanel(context)" in controls)
    }

    @Test
    fun scannerJudgesEachSiteAndCatchesQualifiedNamesAndOrdering() {
        val bad = listOf(
            "a/UnguardedAlert.kt" to "class Page(c: Context) : android.app.AlertDialog(c) { fun open() { show() } }",
            "a/BadActivity.kt" to "class BadActivity : Activity() { override fun onCreate(b: Bundle?) { super.onCreate(b) } }",
            "a/TwoAlertsOneMissing.kt" to """
                import android.app.AlertDialog
                fun one(c: Context) { AlertDialog.Builder(c).show() }
                fun two(c: Context) { AlertDialog.Builder(c).showForPanel(c) }
            """.trimIndent(),
            "a/GuardInNextFunction.kt" to """
                import android.app.Dialog
                fun one(c: Context) { Dialog(c).show() }
                fun two(d: Dialog) { d.showForPanel() }
            """.trimIndent(),
            "a/DialogHiddenByPopup.kt" to """
                import android.app.Dialog
                import android.widget.PopupWindow
                fun both(c: Context, v: View) {
                    Dialog(c).show()
                    PopupWindow(v, 1, 1, true).showForPanel(c) { showAtLocation(v, 0, 0, 0) }
                }
            """.trimIndent(),
            "a/PopupHiddenByDialog.kt" to """
                import android.app.Dialog
                import android.widget.PopupWindow
                fun both(c: Context, v: View) {
                    PopupWindow(v, 1, 1, true).showAtLocation(v, 0, 0, 0)
                    Dialog(c).showPanelDialog(c)
                }
            """.trimIndent(),
            "a/QualifiedDialog.kt" to "fun show(c: Context) { android.app.Dialog(c).show() }",
            "a/PopupRawShow.kt" to """
                import android.widget.PopupWindow
                fun show(c: Context, v: View) {
                    val w = PopupWindow(v, 1, 1, true)
                    w.asksForInput(c)
                    w.showAtLocation(v, 0, 0, 0)
                }
            """.trimIndent(),
            "a/PopupWrongOrder.kt" to """
                import android.widget.PopupWindow
                fun show(c: Context, v: View) {
                    val w = PopupWindow(c)
                    w.showForPanel(c) { showAtLocation(v, 0, 0, 0) }
                    w.contentView = v
                }
            """.trimIndent(),
            "a/OtherWmName.kt" to """
                import android.view.WindowManager
                fun show(c: Context, v: View, lp: WindowManager.LayoutParams) {
                    val manager = c.getSystemService(WindowManager::class.java)
                    manager.addView(v, lp)
                }
            """.trimIndent(),
        )
        val (badProblems, _) = scan(bad)
        assertEquals(bad.map { it.first }, badProblems.map { it.substringBefore(':') })

        val good = listOf(
            "a/GoodActivity.kt" to "class GoodActivity : Activity() { override fun onCreate(b: Bundle?) { super.onCreate(b); Platform.guardAutofill(window) } }",
            "a/GoodDialog.kt" to "import android.app.Dialog\nfun show(c: Context) { val d = Dialog(c); d.showPanelDialog(c) }",
            "a/GoodAlert.kt" to "import android.app.AlertDialog\nfun show(c: Context) { AlertDialog.Builder(c).showForPanel(c) }",
            "a/GoodPopup1.kt" to "import android.widget.PopupWindow\nfun show(c: Context, v: View) { PopupWindow(v, 1, 1, true).showForPanel(c) { showAtLocation(v, 0, 0, 0) } }",
            "a/GoodPopup2.kt" to "import android.widget.PopupWindow\nfun show(c: Context, v: View) { val w = PopupWindow(c); w.contentView = v; w.showForPanel(c) { showAtLocation(v, 0, 0, 0) } }",
            "a/GoodOverlay.kt" to "fun show(wm: WindowManager, v: View, lp: LayoutParams) { OverlayWindow.add(wm, v, lp) }",
        )
        val (goodProblems, counts) = scan(good)
        assertEquals(emptyList<String>(), goodProblems)
        assertEquals(Counts(activities = 1, dialogs = 2, popups = 2, overlays = 1), counts)
    }

    private fun windowSlice(code: String, start: Int, limit: Int, maxLines: Int): String {
        val nextFun = memberOrTopFun.find(code, start)?.range?.first ?: code.length
        val end = minOf(limit, nextFun)
        var lines = 0
        var i = start
        while (i < end && lines < maxLines) {
            if (code[i] == '\n') lines++
            i++
        }
        return code.substring(start, i)
    }

    private fun lineOf(code: String, offset: Int): Int = 1 + code.substring(0, offset).count { it == '\n' }

    private fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inBlock = false
        while (i < text.length) {
            when {
                inBlock -> {
                    val end = text.indexOf("*/", i)
                    if (end < 0) break
                    for (k in i until end + 2) if (text[k] == '\n') out.append('\n')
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
