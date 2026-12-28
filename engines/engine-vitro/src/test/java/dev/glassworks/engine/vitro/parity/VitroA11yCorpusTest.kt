/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.AdapterView
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAccessibilityManager
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.ref.WeakReference
import java.time.Duration
import java.util.Locale

/**
 * Every control Vitro draws can be found and used without sight or touch, as HA's page can: the parity corpus
 * rendered on the S1 with TalkBack on, and the More Info sheet of every entity it shows, walked view by view. A
 * control (a clickable or long-clickable view on screen that TalkBack sees) fails without a name (its own description
 * or text, the text inside it, or virtual nodes of its own), without a role (a button, a switch…, as HA's `role`), or
 * without keyboard focus of its own (Android 6 and 7 have no automatic focus, so DPAD and Enter wouldn't reach it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
open class VitroA11yCorpusTest {
    /** The shard of the selected cases this class walks (ParityShards.kt). Null: all of them. */
    protected open val shard: Int? = null

    @Test
    fun everyControlInTheCorpusHasANameAndTakesFocus() {
        val (root, shared, frame) = A11yWalk.setUp()
        val cases = A11yWalk.corpus(root, frame).filter { ParityFiles.inShard(it.id, shard) }
        val problems = LinkedHashSet<String>()
        val missing = ArrayList<String>()
        val frames = ParityFrame.load()
        val extra = cases.filter { it.panel != null || !it.runsOn(frame) }
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            for (case in cases.filter { it.panel == null && it.runsOn(frame) }) {
                val walked = A11yWalk.case(root, frame, shared, case)
                problems += walked.problems
                missing += walked.missingLines(case)
            }
            // One layout per extra case, together by size so Robolectric doesn't switch configurations for each.
            val start = System.nanoTime()
            val counts = linkedMapOf<String, Int>()
            for ((size, group) in extra.groupBy { c -> c.device?.frame(frame) ?: frames.first { c.runsOn(it) } }) {
                RuntimeEnvironment.setQualifiers(size.qualifiers)
                for (case in group) {
                    val walked = try {
                        A11yWalk.case(root, size, shared, case)
                    } catch (e: Exception) {
                        problems += "${case.id}: $e at ${e.stackTrace.firstOrNull { it.className.startsWith("dev.glassworks") }}"
                        continue
                    }
                    problems += walked.problems
                    missing += walked.missingLines(case)
                    println("${case.id}: controls ${walked.counts}")
                    for ((surface, n) in walked.counts) counts[surface] = (counts[surface] ?: 0) + n
                }
            }
            println("A11y: ${extra.size} extra cases in ${(System.nanoTime() - start) / 1_000_000} ms, controls $counts")
        } finally {
            Locale.setDefault(locale)
        }
        // As in VitroParityHarnessTest: a picture Vitro asks for and the corpus doesn't have is a gap in the inputs. The
        // walk also opens every More Info sheet, whose pictures nothing else asks for.
        if (missing.isNotEmpty()) {
            fail("${missing.size} picture(s) Vitro asked for, on a card or in a More Info sheet, that the corpus doesn't have:\n" + missing.joinToString("\n"))
        }
        // Known problems, each with its issue (a11y-open.json): reported, never a failure until they're fixed, when
        // the line must go.
        val known = File(root, "a11y-open.json").takeIf { it.isFile }?.let { org.json.JSONObject(it.readText()) } ?: org.json.JSONObject()
        val listed = known.keys().asSequence().filter { !it.startsWith("_") }.toSet()
        listed.forEach { require(Regex("^#\\d+$").matches(known.getString(it))) { "a11y-open.json: \"$it\" needs the issue that tracks it (#123)" } }
        val fresh = problems.filter { it !in listed }
        // A listed control is fixed when its case ran and the walk no longer finds it (a run of part of the corpus
        // can't tell for the cases it left out).
        val ran = cases.map { it.id }.toSet()
        val fixed = listed.filter { it.substringBefore(':').substringBefore(" more-info") in ran && it !in problems }
        if (fresh.isNotEmpty() || fixed.isNotEmpty()) {
            fail("${fresh.size} control(s) TalkBack or a keyboard can't use:\n" + fresh.joinToString("\n") +
                (if (fixed.isEmpty()) "" else "\nfixed now, drop from a11y-open.json:\n" + fixed.joinToString("\n")))
        }
    }
}

/** The walk: what makes a control usable without sight or touch. */
internal object A11yWalk {
    /**
     * A case walked: the [problems] found, named by the case, its view, which nothing should keep ([view]), and the
     * pictures its own server was asked for and didn't have, less those HA couldn't load either ([picturesMissing]).
     */
    class Walked(val problems: List<String>, val view: WeakReference<View>, val picturesMissing: List<String>, val counts: Map<String, Int>) {
        /** What the walk fails with for [case]: each of its missing pictures, named by the case that asked for it. */
        fun missingLines(case: ParityCase): List<String> = picturesMissing.map { "${case.id}: $it" }
    }

    /** The committed corpus, its shared HA data and the S1 frame the walk draws on, with Inter loaded as on a panel. */
    fun setUp(): Triple<File, ParityShared?, ParityFrame> {
        val fontFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { fontFile.readBytes() }
        val root = ParityFiles.committed
        return Triple(root, ParityShared.load(root), ParityFrame.load().first { it.id == "s1" })
    }

    /**
     * Walk each selected case once. Prefer [frame], falling back to its own declared size for a different frame
     * or a device-only screen. Island screens require a host that draws islands.
     */
    fun corpus(root: File, frame: ParityFrame, selected: Boolean = true): List<ParityCase> =
        ParityCase.loadAll(root).filter {
            (!selected || ParityFiles.selects(it.id)) && (!it.islands || ParityIslands.available)
        }.sortedBy { !it.runsOn(frame) }

    /**
     * [case] drawn with TalkBack on, walked, and each entity's More Info sheet over it walked too, in an activity of its
     * own that ends with it (#1943). One activity for the whole corpus held native drawing memory for every case it drew,
     * which no Java object of it kept: a third of the corpus took 5 GB, the whole of it about 13 GB, against 1.4 GB for a
     * third with an activity per case. The caller sets the frame's qualifiers.
     */
    fun case(
        root: File,
        frame: ParityFrame,
        shared: ParityShared?,
        case: ParityCase,
        drainTimeoutMs: Long = ParityRenderer.IMAGE_TIMEOUT_MS,
        onBeforeClose: () -> Unit = {},
        onSheetOpened: (VitroView) -> Unit = {},
    ): Walked {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val renderer = ParityRenderer(activity, frame, root, shared)
        var view: VitroView? = null
        val picturesMissing = ArrayList<String>()
        val ref = ParityReference.find(root, frame, case)
        val result = runCatching {
            // TalkBack on: VitroView gives its controls their focus and roles as it would on a panel.
            shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
            val found = ArrayList<String>()
            // Without one (a case only the device run compares), its fixture's own states: its cards would say their entity isn't there.
            val given = if (ref == null) case.withFixture(root) else case
            val surfaces = A11ySurfaces(case, renderer, found)
            val extra = case.device != null || case.panel != null || case.frames?.contains("s1") == false
            val render = renderer.render(given, ref, drawBitmap = false, drawIslands = case.device != null && case.islands,
                probeDisabledTaps = false, keepServing = true) {
                view = it.root as VitroView
                if (extra) surfaces.visit(it)
            }
            val v = render.root as VitroView
            if (!extra) found += problems(v).map { "${case.id}: $it" }
            // Each entity's More Info sheet, over the same view.
            // A recorder or generated panel has the whole home's states, not a card's set of entities.
            val ids = if (case.panel != null) emptyList() else ref?.states?.keys()?.asSequence()?.toList() ?: v.store.all().keys.toList()
            for (id in ids) {
                v.openMoreInfo(id)
                onSheetOpened(v)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
                // Drain image/font/graph jobs started by the sheet before walking or destroying the activity (#2199).
                renderer.drainPending(v, drainTimeoutMs)
                v.measure(View.MeasureSpec.makeMeasureSpec(v.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(v.height, View.MeasureSpec.EXACTLY))
                v.layout(0, 0, v.width, v.height)
                found += problems(v).map { "${case.id} more-info ${id.substringBefore('.')}: $it" }
            }
            Walked(found, WeakReference(v), picturesMissing, surfaces.counts)
        }
        val drainError = try {
            // Close any open sheet and drain pending async work before tearing down the activity so no job leaks into
            // the next case's settle (#2199).
            onBeforeClose()
            view?.let { v ->
                v.closeMoreInfo()
                runCatching {
                    // A picture waiting to show (PictureAsk) enters the count only on the next looper turn.
                    shadowOf(Looper.getMainLooper()).idle()
                    renderer.drainPending(v, drainTimeoutMs)
                }.exceptionOrNull()
            }
        } finally {
            // Only now: the sheets above ask it for their pictures too.
            val asked = renderer.stopServing()
            picturesMissing += ref?.let { ParityInputs.missingImages(asked, it).first } ?: asked.distinct().sorted()
            // This fixture exercises the missing-image path. Require that exact request, and still fail any other miss.
            if (case.id == "picture-broken" && !picturesMissing.remove("/local/missing.jpg")) {
                picturesMissing += "expected a failed /local/missing.jpg request"
            }
            // Whatever the case did, even a throw: Robolectric's AccessibilityManager keeps every event sent while
            // TalkBack is on (sentAccessibilityEvents, static), and each event its view's whole tree, every case's for
            // the whole run (#1943). Its reset lets this case's go; the next case's activity turns TalkBack on again.
            ShadowAccessibilityManager.reset()
            activity.setContentView(View(activity))
            controller.pause().stop().destroy()
        }
        result.exceptionOrNull()?.let { primary ->
            drainError?.let(primary::addSuppressed)
            throw primary
        }
        drainError?.let { throw it }
        return result.getOrThrow()
    }

    fun problems(root: View, onControl: (View) -> Unit = {}): List<String> {
        val out = ArrayList<String>()
        fun visit(v: View, path: String) {
            if (v.visibility != View.VISIBLE) return
            val here = "$path/${v.javaClass.simpleName}"
            if (v is AdapterView<*>) {
                // Asked as TalkBack asks: a list may take the keyboard's focus and a tap for its rows, and still be neither to it.
                val node = v.createAccessibilityNodeInfo()
                if (node.isClickable || node.isFocusable) out += "$here is a stop of its own (${node.className})"
                if (v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) out += "$here hides its rows"
                val rows = (0 until v.childCount).map(v::getChildAt).filter { it.visibility == View.VISIBLE && it.height > 0 }
                rows.filterNot(::reached).forEach { out += "$here has a row TalkBack can't reach (${it.javaClass.simpleName})" }
            } else if (VitroAccess.isControl(v)) {
                onControl(v)
                if (!named(v)) out += "$here has no name"
                if (!VitroAccess.explicitlyFocusable(v)) out += "$here (${name(v)}) isn't focusable"
                val role = v.createAccessibilityNodeInfo().className?.toString()
                if (role !in ROLES) out += "$here (${name(v)}) has no role ($role)"
            }
            (v as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) visit(g.getChildAt(i), here) }
        }
        visit(root, "")
        return out
    }

    /** Whether TalkBack finds something to read in [v]: a name or text, its own or of anything in it that isn't hidden. */
    private fun reached(v: View): Boolean {
        if (v.visibility != View.VISIBLE || v.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) return false
        if (v.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO && named(v)) return true
        return v is ViewGroup && (0 until v.childCount).any { reached(v.getChildAt(it)) }
    }

    /** The roles a control may have: HA's (A11yRole) and the widgets that bring their own. */
    private val ROLES = A11yRole.values().map { it.className }.toSet() + setOf("android.widget.SeekBar", "android.widget.EditText")

    private fun name(v: View): String = v.contentDescription?.toString() ?: (v as? android.widget.TextView)?.text?.toString() ?: "?"

    /** A name TalkBack reads: the view's own, a text inside it that isn't a control of its own, or virtual nodes. */
    fun named(v: View): Boolean {
        // What TalkBack reads: the node's description or text (a view may name itself only there).
        val node = v.createAccessibilityNodeInfo()
        if (!node.contentDescription.isNullOrBlank() || !node.text.isNullOrBlank()) return true
        if (v.accessibilityNodeProvider != null) return true
        val g = v as? ViewGroup ?: return false
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.visibility != View.VISIBLE || c.isClickable || c.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) continue
            if (named(c)) return true
        }
        return false
    }
}
