/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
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

    /** [DeviceParityReportTest.report] on a folder of [batches] drawn screens, with a summary listing [drawn] of them or none. */
    private fun report(batches: Int, summary: List<String>?): String? {
        val dir = tmp.newFolder()
        val outDir = tmp.newFolder()
        val knownFile = File(tmp.newFolder(), "device-known.json").apply { writeText(JSONObject().put("_comment", "synthetic").toString(1)) }
        repeat(batches) { i -> File(dir, "b%03d".format(i)).apply { mkdirs() }.let { File(it, "batch.json").writeText("{}") } }
        summary?.let { s -> File(dir, "run-0-of-1.json").writeText(JSONObject().put("screenMs", JSONObject().apply { s.forEach { put(it, 1) } }).toString()) }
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
}
