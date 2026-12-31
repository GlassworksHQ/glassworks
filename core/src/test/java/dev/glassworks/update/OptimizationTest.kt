/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.testing.RepoFiles
import java.io.File
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OptimizationTest {
    @get:Rule val folder = TemporaryFolder()

    private fun supportedAgent() = mutableMapOf(
        "sys.glassworks.agent.source" to "bundle 1.2.3", "init.svc.glassworks_agent" to "running",
        "sys.glassworks.optimize.version" to "1:bundle 1.2.3",
    )

    @Test fun fallbackToBootLosesSupportEvenWhenTheOldCapabilityPropertySurvives() {
        val props = supportedAgent()
        val check = OptimizationCheck(123, "arm", { true }, { 0L }) { props[it].orEmpty() }
        assertEquals(true, check.report(Optimization.NO, folder.root, false).canOptimize)
        props["sys.glassworks.agent.source"] = "boot (bundle 1.2.3: its agent script kept exiting)"
        assertEquals(false, check.request(Optimization.NO, folder.root, false))
    }

    @Test fun aRestartBetweenAgentPickupAndFirstStatusDoesNotQueueTwice() {
        val props = supportedAgent()
        fun process() = OptimizationCheck(123, "arm", { true }, { 123L }) { props[it].orEmpty() }
        assertEquals(true, process().request(Optimization.NO, folder.root, false))
        assertEquals(true, File(folder.root, "optimize").delete())
        assertEquals(Optimization.RUNNING, process().report(Optimization.NO, folder.root, false).state)
        assertEquals(false, process().request(Optimization.NO, folder.root, false))
        props["sys.glassworks.compile.status"] = "ok: manual, versionCode 123, job 456, 42 s"
        assertEquals(Optimization.NO, process().report(Optimization.NO, folder.root, false).state)
    }

    @Test fun staleUpdatePropertiesDoNotHideTheButtonWhenBothServicesHaveStopped() {
        val props = supportedAgent()
        val check = OptimizationCheck(123, "arm", { true }, { 0L }) { props[it].orEmpty() }
        for (name in listOf("update", "bundle")) {
            props["init.svc.glassworks_$name"] = "stopped"
            for (stale in listOf("running: checking the request", "requested")) {
                props["sys.glassworks.$name.status"] = stale
                assertEquals(true, check.report(Optimization.NO, folder.root, false).canOptimize)
            }
        }
        val pending = File(folder.newFolder("update"), "pending.apk")
        pending.writeText("apk")
        assertEquals(false, check.report(Optimization.NO, folder.root, false).canOptimize)
        assertEquals(true, pending.delete())
        val manifest = File(folder.newFolder("frame", "bundle-in"), "manifest")
        manifest.writeText("frame")
        assertEquals(false, check.report(Optimization.NO, folder.root, false).canOptimize)
        assertEquals(true, manifest.delete())
        props["sys.glassworks.bundle.staged"] = "1.2.4"
        assertEquals(false, check.report(Optimization.NO, folder.root, false).canOptimize)
    }

    @Test fun onlyMeasuredResultsOnIdleCapableFramesCanRequestOptimization() {
        val props = mutableMapOf<String, String>()
        val check = OptimizationCheck(123, "arm", { true }, { 0L }) { props[it].orEmpty() }
        fun send() = check.request(Optimization.NO, folder.root, false)
        assertEquals(false, send())
        props["init.svc.glassworks_agent"] = "running"
        assertEquals(false, send())
        props.putAll(supportedAgent())
        assertEquals(false, check.request(Optimization.NO, folder.root, true))
        for ((key, value) in listOf(
            "init.svc.glassworks_bundle" to "running",
            "init.svc.glassworks_update" to "running",
            "persist.glassworks.compile_after_update" to "off",
        )) {
            props[key] = value
            assertEquals(false, send())
            props.remove(key)
        }
        for (state in Optimization.entries) {
            val allowed = state == Optimization.NO || state == Optimization.INCONCLUSIVE
            assertEquals(allowed, check.report(state, folder.root, false).canOptimize)
            if (!allowed) assertEquals(false, check.request(state, folder.root, false))
        }
        assertEquals(0, folder.root.listFiles()!!.size)
        assertEquals(true, check.request(Optimization.INCONCLUSIVE, folder.root, false))
        assertEquals("optimize", File(folder.root, "optimize").readText())
    }

    @Test fun aFailedWriteIsReportedIndependentlyOfTheMeasurementUntilTheNextRequest() {
        val props = supportedAgent()
        val check = OptimizationCheck(123, "arm", { true }, { 0L }) { props[it].orEmpty() }
        folder.newFolder("optimize.tmp")
        assertEquals(false, check.request(Optimization.INCONCLUSIVE, folder.root, false))
        for (state in Optimization.entries) assertEquals(true, check.report(state, folder.root, false).failed)
        assertEquals(true, check.request(Optimization.INCONCLUSIVE, folder.root, false))
        assertEquals(false, check.report(Optimization.INCONCLUSIVE, folder.root, false).failed)
        props["sys.glassworks.compile.status"] = "error: manual, versionCode 123, job 456"
        assertEquals(true, check.report(Optimization.INCONCLUSIVE, folder.root, false).failed)
        props["sys.glassworks.compile.status"] = "ok: manual, versionCode 123, job 789"
        assertEquals(false, check.report(Optimization.INCONCLUSIVE, folder.root, false).failed)
    }

    @Test fun skippedManualAttemptsAreVisibleWhateverTheMeasurementAndCanBeRetried() {
        val props = supportedAgent()
        val check = OptimizationCheck(123, "arm", { true }, { 0L }) { props[it].orEmpty() }
        val status = "sys.glassworks.compile.status"
        props[status] = "skipped: manual, versionCode 122, low memory"
        assertEquals(false, check.report(Optimization.INCONCLUSIVE, folder.root, false).failed)
        props[status] = "skipped: manual, versionCode 123, low memory"
        for (state in Optimization.entries) assertEquals(state.name, true, check.report(state, folder.root, false).failed)
        assertEquals(true, check.request(Optimization.INCONCLUSIVE, folder.root, false))
        assertEquals(false, check.report(Optimization.INCONCLUSIVE, folder.root, false).failed)
    }

    @Test fun aFreshTapAfterRestartCanReplaceARequestFromThePreviousBoot() {
        val props = supportedAgent()
        fun process(uptime: Long) = OptimizationCheck(123, "arm", { true }, { uptime }) { props[it].orEmpty() }
        assertEquals(true, process(900_000L).request(Optimization.INCONCLUSIVE, folder.root, false))
        val restarted = process(45_000L)
        assertEquals(true, restarted.request(Optimization.INCONCLUSIVE, folder.root, false))
        assertEquals("optimize", File(folder.root, "optimize").readText())
        props["sys.glassworks.compile.status"] = "ok: manual, versionCode 123, job 789"
        assertEquals(false, restarted.report(Optimization.YES, folder.root, false).failed)
    }

    @Test fun queuedAndRunningJobsCoalesceAndOnlyThisVersionsManualResultCounts() {
        var now = 0L
        val props = supportedAgent()
        val check = OptimizationCheck(123, "arm", { true }, { now }) { props[it].orEmpty() }
        fun send() = check.request(Optimization.NO, folder.root, false)
        fun report() = check.report(Optimization.NO, folder.root, false)
        assertEquals(true, send())
        assertEquals(false, send())
        assertEquals(true, File(folder.root, "optimize").delete())
        assertEquals(Optimization.RUNNING, report().state)
        assertEquals(false, send())
        props["init.svc.glassworks_update"] = "running"
        props["sys.glassworks.compile.status"] = "running: manual, versionCode 123, speed-profile"
        assertEquals(false, send())
        props["init.svc.glassworks_update"] = "stopped"
        for (s in listOf("ok: manual, versionCode 1234,", "ok: speed-profile, versionCode 123,")) {
            props["sys.glassworks.compile.status"] = s
            assertEquals(false, report().attempted)
        }
        for (result in listOf("ok", "error", "skipped")) {
            props["sys.glassworks.compile.status"] = "$result: manual, versionCode 123, details"
            assertEquals(true, report().attempted)
        }
        assertEquals(0, folder.root.listFiles()!!.size)
        assertEquals(true, send())
        now += 30_000L
        assertEquals(Optimization.NO, report().state)
        assertEquals(true, report().attempted)
        assertEquals(0, folder.root.listFiles()!!.size)
    }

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
            assertEquals(Optimization.INCONCLUSIVE, optimization(api, isa, listed, 4 * listed - 1))
            assertEquals(Optimization.INCONCLUSIVE, optimization(api, isa, listed, 2 * listed + 1))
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
        assertEquals(Optimization.INCONCLUSIVE, optimization(27, "arm64", min, yes - 1))
        assertEquals(Optimization.INCONCLUSIVE, optimization(27, "arm64", min, no + 1))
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
