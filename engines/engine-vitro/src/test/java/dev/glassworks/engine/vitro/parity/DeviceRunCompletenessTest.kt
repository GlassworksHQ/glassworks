/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** A device run's folder is judged only when its run finished (#2945): never green over nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceRunCompletenessTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A shard's summary listing [screens] as drawn. */
    private fun summary(screens: List<String> = emptyList()) = JSONObject().put("screenMs", JSONObject().apply { screens.forEach { put(it, 1) } })

    /** A shard's plan of [screens] (lib/runfiles.mjs). */
    private fun plan(vararg screens: String) = JSONObject().put("screens", JSONArray(screens.toList()))

    /** [DeviceParityReportTest.report] on a folder of [batches] drawn screens, with a summary listing [drawn] of them or none. */
    private fun report(batches: Int, summary: List<String>?): String? =
        report((0 until batches).map { "b%03d".format(it) }, summary?.let { mapOf("run-0-of-1.json" to summary(it)) }.orEmpty())

    /** [DeviceParityReportTest.report] on a folder of the [batches] named, holding [files] (summaries and plans). */
    private fun report(batches: List<String>, files: Map<String, JSONObject>): String? {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply { writeText(JSONObject().put("_comment", "synthetic").toString(1)) }
        batches.forEach { b -> File(dir, b).apply { mkdirs() }.let { File(it, "batch.json").writeText("{}") } }
        files.forEach { (name, o) -> File(dir, name).writeText(o.toString()) }
        val props = listOf("vitro.device.dir", "vitro.device.report", "vitro.device.known", "vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected")
        val saved = props.associateWith { System.getProperty(it) }
        try {
            System.setProperty("vitro.device.dir", dir.absolutePath)
            System.setProperty("vitro.device.report", outDir.absolutePath)
            System.setProperty("vitro.device.known", knownFile.absolutePath)
            listOf("vitro.device.updateKnown", "vitro.device.pruneKnown", "vitro.device.affected").forEach { System.clearProperty(it) }
            DeviceParityReportTest().report()
            return null
        } catch (e: AssertionError) {
            return e.message
        } finally {
            saved.forEach { (k, v) -> if (v == null) System.clearProperty(k) else System.setProperty(k, v) }
        }
    }

    @Test fun aDrawKilledBeforeItsSummaryFailsInsteadOfPassingOverNothing() {
        val why = report(batches = 19, summary = null) ?: fail("a run with 19 drawn screens and no summary passed").let { "" }
        assertTrue(why, "the run left 19 drawn screen(s) and no run summary" in why)
    }

    @Test fun aFolderWithNoRunAtAllFails() {
        val why = report(batches = 0, summary = null) ?: fail("an empty folder passed").let { "" }
        assertTrue(why, "no run here" in why)
    }

    @Test fun aSummaryThatDrewNoneOfTheScreensHereFails() {
        val why = report(batches = 3, summary = emptyList()) ?: fail("a summary listing none of 3 screens passed").let { "" }
        assertTrue(why, "lists none of the 3 screen(s) here" in why)
    }

    /**
     * A shard with nothing planned (a pull request's selection with fewer screens than shards): device.mjs draws
     * nothing and still writes its summary, so the empty folder is judged and passes.
     */
    @Test fun anEmptyShardThatWroteItsSummaryPasses() {
        val why = report(batches = 0, summary = emptyList())
        assertTrue("an empty shard with its summary failed: $why", why == null)
    }

    /**
     * One folder, two shards: 1/2 finished (its summary lists b900), 2/2 was killed after drawing b000 and b001. Its
     * plan has no summary, so it fails by name, where the batches 1/2's summary doesn't list were skipped unsaid.
     */
    @Test fun aShardThatLeftItsPlanAndNoSummaryFailsByName() {
        val why = report(
            listOf("b000", "b001"),
            mapOf("plan-1-of-2.json" to plan("b900"), "run-1-of-2.json" to summary(listOf("b900")), "plan-2-of-2.json" to plan("b000", "b001")),
        ) ?: fail("a shard killed after its plan passed").let { "" }
        assertTrue(why, "shard 2/2 planned 2 screen(s) (b000, b001) and left no run summary (run-2-of-2.json)" in why)
        assertTrue(why, "shard 1/2" !in why)
    }

    /** A selection with fewer screens than shards: a shard planned nothing, drew nothing and wrote its summary. It passes. */
    @Test fun anEmptyPlanWithItsSummaryPasses() {
        val why = report(emptyList(), mapOf("plan-3-of-4.json" to plan(), "run-3-of-4.json" to summary()))
        assertTrue("an empty plan with its summary failed: $why", why == null)
    }

    /** A summary that lists a screen whose folder is gone: nothing of it can be judged, so the run fails (Codacy on #2947). */
    @Test fun aSummaryListingAScreenWithNoFolderFails() {
        val why = report(listOf("b001"), mapOf("run-0-of-1.json" to summary(listOf("b005"))))
            ?: fail("a summary listing a screen with no folder passed").let { "" }
        assertTrue(why, "lists 1 drawn screen(s) with no folder here (b005)" in why)
    }

    /** device.mjs writes its summary, then throws its heap failure: the summary says so, and the run fails. */
    @Test fun aSummaryThatStoppedOnTheHeapFails() {
        val why = report(emptyList(), mapOf("run-0-of-1.json" to summary().put("heapError", "Runtime.maxMemory() 192 MB, under 512 MB")))
            ?: fail("a run that stopped on its heap passed").let { "" }
        assertTrue(why, "run-0-of-1.json: the run stopped on the emulator's heap: Runtime.maxMemory() 192 MB, under 512 MB" in why)
    }
}
