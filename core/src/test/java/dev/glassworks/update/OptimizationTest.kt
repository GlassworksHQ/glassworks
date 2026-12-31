/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.testing.RepoFiles
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Test

class OptimizationTest {
    @Test fun unmeasuredProcessesHaveNoCheckEvenOnAMeasuredDevice() {
        assertEquals("arm64", measuredIsa(27, "arm64-v8a"))
        assertEquals("arm", measuredIsa(29, "armeabi-v7a"))
        assertEquals("arm64", measuredIsa(30, "arm64-v8a"))
        assertEquals(null, measuredIsa(30, "armeabi-v7a"))
        assertEquals(null, measuredIsa(27, "x86_64"))
        assertEquals(null, measuredIsa(36, "arm64-v8a"))
        assertEquals(null, measuredIsa(23, "armeabi-v7a"))
    }

    @Test fun usesOnlyMeasuredPairsAndDecidesAtBothEdges() {
        val samples = listOf(
            Sample(27, "arm64", 3_516_646, 26_700_000),
            Sample(27, "arm64", 6_697_940, 49_656_448), // Dahua VTH5341G-W, 1.3.0-beta.2
            Sample(29, "arm", 6_924_946, 44_044_448),
            Sample(30, "arm64", 6_707_968, 41_547_160),
        )
        assertEquals(samples.map { it.api to it.isa }.toSet(), measured)
        for ((api, isa, listed, compiled) in samples) {
            assertEquals(Optimization.YES, optimization(api, isa, listed, compiled))
            assertEquals(Optimization.YES, optimization(api, isa, listed, 4 * listed))
            assertEquals(Optimization.UNKNOWN, optimization(api, isa, listed, 4 * listed - 1))
            assertEquals(Optimization.UNKNOWN, optimization(api, isa, listed, 2 * listed + 1))
            assertEquals(Optimization.NO, optimization(api, isa, listed, 2 * listed))
        }
        assertEquals(Optimization.NO, optimization(29, "arm", 3_085_434, 564_000))
        assertEquals(Optimization.NO, optimization(27, "arm64", 3_516_646, 5_800_000))
        assertEquals(Optimization.UNKNOWN, optimization(29, "arm", 1_000_000, 0))
        assertEquals(Optimization.UNKNOWN, optimization(29, "arm", 999_999, 6_000_000))
        assertEquals(Optimization.UNKNOWN, optimization(29, "arm64", 1_000_000, 6_000_000))
        assertEquals(Optimization.UNKNOWN, optimization(30, "arm", 1_000_000, 564_000))
        assertEquals(Optimization.UNKNOWN, optimization(36, "arm64", 1_000_000, 564_000))
    }

    private data class Sample(val api: Int, val isa: String, val listed: Long, val compiled: Long)

    @Test fun agreesWithKilnsMeasurementsAndLimits() {
        val file = RepoFiles.root.resolve("kiln/packages/app-adb/src/fastStart.ts")
        // The two halves of #4769 ship separately. Compare as soon as Kiln's check lands.
        if (!file.exists()) return
        val kiln = file.readText()
        val table = kiln.substringAfter("const MEASURED:").substringBefore("];")
        val pairs = Regex("""sdk:\s*(\d+),\s*isa:\s*['"]([a-z0-9]+)['"]""").findAll(table)
        assertEquals(measured, pairs.map { it.groupValues[1].toInt() to it.groupValues[2] }.toSet())
        fun number(key: String): Long = Regex("""$key\s*[:=]\s*([\d_]+)""").find(kiln)!!.groupValues[1].replace("_", "").toLong()
        val min = number("LISTED_MIN")
        val yes = number("prepared") * min
        val no = number("notPrepared") * min
        assertEquals(Optimization.YES, optimization(27, "arm64", min, yes))
        assertEquals(Optimization.UNKNOWN, optimization(27, "arm64", min - 1, yes))
        assertEquals(Optimization.UNKNOWN, optimization(27, "arm64", min, yes - 1))
        assertEquals(Optimization.UNKNOWN, optimization(27, "arm64", min, no + 1))
        assertEquals(Optimization.NO, optimization(27, "arm64", min, no))
    }

    @Test fun onlyALiveJobForThisReleaseCanShowProgress() {
        var now = 0L
        val job = CompileProgress(123) { now }
        val running = "running: speed-profile, versionCode 123, 541 MB available, profman"
        assertEquals(null, job.read(running, false))
        assertEquals(null, job.read(running.replace("123", "1234"), true))
        assertEquals(Optimization.RUNNING, job.read("waiting: versionCode 123, the kiosk's first start", true))
        assertEquals(Optimization.RUNNING, job.read("waiting: low memory, 230 MB available", true))
        assertEquals(Optimization.RUNNING, job.read("waiting: another update is running", true))
        assertEquals(Optimization.RUNNING, job.read(running, true))
        now += 15 * 60_000
        assertEquals(null, job.read(running, true))
        assertEquals(null, job.read(running, true))
        assertEquals(null, job.read("ok: speed-profile, versionCode 123, 44 s, odex 0 MB", false))
        assertEquals(Optimization.RUNNING, job.read(running, true))
        assertEquals(null, job.read("", false))
    }

    @Test fun aSlowScanKeepsThePageLiveUntilItFinishes() {
        var now = 0L
        val check = OptimizationCheck(123, "arm", { true }, { now }) { "" }
        val scan = FutureTask { Optimization.YES }
        assertEquals(Optimization.CHECKING, check.await(scan, 0))
        now += 120_000
        assertEquals(Optimization.UNKNOWN, check.await(scan, 0))
        scan.run()
        assertEquals(Optimization.YES, check.await(scan, 0))
        assertEquals(Optimization.CHECKING, check.await(FutureTask { Optimization.NO }, 0))
    }
}
