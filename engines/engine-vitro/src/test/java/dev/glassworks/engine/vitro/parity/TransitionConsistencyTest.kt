/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * A card updated to a state draws what a card built in that state draws (#1073, #1074, #1075).
 *
 * HA's cards render from the current `hass` every time, so what they show never depends on what came before. Vitro
 * builds a card once and updates it, and an update that doesn't reset everything a fresh bind sets (a color, an enabled
 * control, a hidden view, a warning) leaves the card looking like neither. The parity harness's transition cases
 * (`t-*`) compare the update with HA, where a text-engine difference can hide such a bug or look like one. This test
 * takes HA out: for each transition case, Vitro's card after the change must be the same picture, pixel for pixel, as
 * Vitro's card built straight into the new states, and the change backwards as the card built into the old ones.
 *
 * Both directions matter: `removed-to-added` backwards is the entity disappearing from a card built while it was
 * there, and forwards it's a card built while it was missing.
 *
 * Needs no Home Assistant: it reads the committed references' states (`states`, `statesBefore`). -PvitroParityCases
 * selects cases as for the harness.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransitionConsistencyTest {
    /**
     * Cases whose update differs from a fresh bind, each with why: HA's own card keeps its first drawing there too
     * (Vitro follows HA, which is the spec), or a bug another change owns. A case here that matches now fails the
     * test, so the list only shrinks.
     */
    private val known: Map<String, String> = buildMap {
        // hui-button-row sizes itself on its first render and doesn't grow or shrink when its entity comes or goes
        // (SpecialRows: the harness's references show HA keeping it in both directions).
        for (c in listOf("t-row-button-added-to-removed", "t-row-button-removed-to-added")) for (d in listOf("forward", "backward")) {
            put("$c $d", "HA's button row keeps the size of its first render")
        }
        // ha-logbook colors each entry's dot from the state object it had when it processed the entry, and keeps it
        // when the entity comes or goes; an entity HA didn't have gets no dot.
        for (c in listOf("t-logbook-added-to-removed", "t-logbook-removed-to-added")) for (d in listOf("forward", "backward")) {
            put("$c $d", "HA's logbook keeps the dots of the entity as it was when the entries came")
        }
        // hui-media-player-playback-card-feature measures its width once, on its first render: built with its card it
        // reads 0 on the panel's GeckoView and drops previous and next; a player that appears in the laid-out card
        // (where HA's not-found warning stood) measures the card's real width and keeps all four (device parity run
        // 47549894283: HA shows four buttons after removed-to-added, two in every other playback case).
        put("t-feature-media-player-playback-removed-to-added forward", "HA's playback feature measures its width on its first render")
        put("t-feature-media-player-playback-added-to-removed backward", "HA's playback feature measures its width on its first render")
        // mini-media-player takes a new player only from an entity HA has (main.ts:43-53): one that goes away leaves the
        // card drawing its last state, and a card built without it draws nothing until it comes (main.ts:115-126). The
        // harness's reference for t-mini-media-player-added-to-removed shows HA keeping the card.
        put("t-mini-media-player-added-to-removed forward", "mini-media-player keeps drawing its last state when its entity goes away")
        // A history graph built while its entity is missing asks for history the reference recorded no answer to (HA's
        // page drew it with the entity there), so it waits on "Loading state history…": a gap in this test's inputs.
        for (d in listOf("forward", "backward")) {
            put("t-history-graph-added-to-removed $d", "a graph built without its entity waits for history the reference has no answer to")
        }
    }

    @Test
    fun updatesDrawWhatAFreshBindDraws() {
        val fontFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { fontFile.readBytes() }
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        val cases = ParityCase.loadAll(root).filter { it.id.startsWith("t-") && ParityFiles.asked(it.id) && it.runsOn(frame) }
        // A run of other cases (-PvitroParityCases) has nothing to check. What the harness skips (-PvitroParitySkip) says nothing here.
        assumeTrue("no transition cases selected", cases.isNotEmpty())
        val shared = ParityShared.load(root)
        val out = File(RepoFiles.root, "engines/engine-vitro/build/reports/vitro-transition-consistency").apply { mkdirs() }
        val tz = TimeZone.getDefault()
        val locale = Locale.getDefault()
        val differs = LinkedHashMap<String, String>()
        val errors = ArrayList<String>()
        var compared = 0
        val done = HashSet<String>()  // the comparisons that drew both sides
        try {
            Locale.setDefault(Locale.US)
            shared?.haConfig?.optString("time_zone")?.takeIf { it.isNotBlank() }?.let { TimeZone.setDefault(TimeZone.getTimeZone(it)) }
            dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            val renderer = ParityRenderer(activity, frame, root, shared)
            for (case in cases) {
                val ref = ParityReference.find(root, frame, case) ?: continue
                val before = ref.statesBefore ?: continue
                // A route other than native has no card of Vitro's own to update (an island draws it, or HA's frontend).
                if (ParityRoute.of(case, root)?.first != ParityRoute.NATIVE) continue
                for ((dir, from, to) in listOf(Triple("forward", before, ref.states), Triple("backward", ref.states, before))) {
                    val key = "${case.id} $dir"
                    try {
                        val updated = renderer.render(case, withStates(ref, from, to))
                        val fresh = renderer.render(case, withStates(ref, null, to))
                        compared++
                        done += key
                        val why = difference(updated.bitmap, fresh.bitmap, frame.density) ?: continue
                        differs[key] = why
                        strip(out, "${case.id}-$dir", fresh.bitmap, updated.bitmap, why, frame.density)
                    } catch (t: Throwable) {
                        errors += "$key: ${t.javaClass.simpleName}: ${t.message}"
                    }
                }
            }
            activity.setContentView(View(activity))
        } finally {
            TimeZone.setDefault(tz)
            dev.glassworks.engine.vitro.data.HaLocale.deviceZoneChanged(null)
            Locale.setDefault(locale)
        }
        // Only a comparison that drew both sides can say a known case matches now: a skipped or failed one says nothing.
        val fixedNow = known.keys.filter { k -> k in done && k !in differs }
        val fresh = differs.filterKeys { it !in known }
        println("Transition consistency: $compared compared, ${differs.size} differ (${fresh.size} not known), ${errors.size} error(s); strips in $out")
        differs.forEach { (k, v) -> println("  $k: $v${if (k in known) " (known)" else ""}") }
        val problems = errors + fresh.map { (k, v) -> "$k: the update draws other than a fresh bind: $v" } +
            fixedNow.map { "$it: matches a fresh bind now: drop it from `known`" }
        if (problems.isNotEmpty()) fail("Transition consistency (strips: $out):\n" + problems.joinToString("\n"))
    }

    /** [ref] with its states set to [to], drawn after [from] (null: drawn straight into [to], no change). */
    private fun withStates(ref: ParityReference, from: JSONObject?, to: JSONObject): ParityReference {
        val json = JSONObject(ref.json.toString())
        json.put("states", JSONObject(to.toString()))
        if (from == null) json.remove("statesBefore") else json.put("statesBefore", JSONObject(from.toString()))
        return ParityReference(ref.png, json)
    }

    /**
     * Why [a] and [b] aren't the same picture, or null when they are. A channel may differ by 2 (Skia's rounding of a
     * blend that ran in another order), and up to 0.05% of the pixels by more (a caret's or an animation's last frame).
     */
    private fun difference(a: Bitmap, b: Bitmap, density: Float): String? {
        if (a.width != b.width || a.height != b.height) {
            return "size ${(a.width / density).toInt()}x${(a.height / density).toInt()} after the change, ${(b.width / density).toInt()}x${(b.height / density).toInt()} fresh (CSS px)"
        }
        val pa = IntArray(a.width * a.height).also { a.getPixels(it, 0, a.width, 0, 0, a.width, a.height) }
        val pb = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        var n = 0
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        for (i in pa.indices) {
            val x = pa[i]; val y = pb[i]
            if (x == y) continue
            if (abs(Color.red(x) - Color.red(y)) <= 2 && abs(Color.green(x) - Color.green(y)) <= 2 && abs(Color.blue(x) - Color.blue(y)) <= 2) continue
            n++
            val px = i % a.width; val py = i / a.width
            if (px < minX) minX = px; if (px > maxX) maxX = px
            if (py < minY) minY = py; if (py > maxY) maxY = py
        }
        if (n <= pa.size * 0.0005) return null
        val d = density
        return "%.2f%% of pixels differ, within CSS px (%d,%d)-(%d,%d)".format(100.0 * n / pa.size, (minX / d).toInt(), (minY / d).toInt(), (maxX / d).toInt(), (maxY / d).toInt())
    }

    /** Fresh | after the change | where they differ, for the report folder. */
    private fun strip(out: File, name: String, fresh: Bitmap, updated: Bitmap, why: String, density: Float) {
        val w = maxOf(fresh.width, updated.width)
        val h = maxOf(fresh.height, updated.height)
        val a = ParityDiff.crop(fresh, 0, 0, w, h, Color.BLACK)
        val b = ParityDiff.crop(updated, 0, 0, w, h, Color.BLACK)
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        val diff = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        diff.setPixels(IntArray(w * h) { i -> if (pa[i] == pb[i]) Color.rgb(40, 40, 40) else Color.RED }, 0, w, 0, 0, w, h)
        val side = ParityDiff.sideBySide(a, b, diff, why, density, listOf("Fresh bind", "After the change", "Diff"))
        File(out, "$name.png").outputStream().use { side.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
