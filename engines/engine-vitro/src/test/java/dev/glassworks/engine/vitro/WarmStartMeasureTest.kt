/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.web.HaPageData
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Local only: how much sooner a restart draws with the warm start ([WarmDashboardCache]) than without, against the
 * scripted Home Assistant ([FakeHaServer]) with a made-up network: each answer waits as long as [PROFILES] says.
 * Set `VITRO_WARM_MEASURE=1` and run
 *
 * ```sh
 * VITRO_WARM_MEASURE=1 ./gradlew :engine-vitro:testDebugUnitTest --tests '*WarmStartMeasureTest' -i
 * ```
 *
 * It prints, per profile, the median of [RUNS] starts with the warm start off (cold) and on (warm, from what an earlier
 * start kept), from `load()` to the frames below. Each start gets a new [WarmDashboardCache] with nothing in memory, as a
 * new process does, so a warm start reads and parses its files from disk.
 * - **first themed frame**: the page's backdrop is the theme's, not the page's neutral color;
 * - **first build**: the first view is built ([VitroView.onMetrics]), which waits for its live states either way.
 *
 * These are JVM times over a fake network: they say how the steps line up, not how long a panel takes. The panel's
 * numbers come from a Clarity run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WarmStartMeasureTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val dashboardUrl = "$base/wall-test/living"
    private val server = FakeHaServer().apply { acceptedTokens = setOf(WarmStartTest.TOKEN) }
    private val host = RecordingHost()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val engines = ArrayList<VitroEngine>()

    @After
    fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private class Result(val themedMs: Long, val buildMs: Long)

    /** One start of the app, warm or cold: the times to its first themed frame and its first build. */
    private fun start(warm: Boolean): Result {
        // A new process: nothing of the last start's cache in memory.
        WarmDashboardCache.forgetShared()
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = dashboardUrl) },
            tokenProvider = { _, done -> done(HaToken.Ok(WarmStartTest.TOKEN)) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also {
            it.warmStart = warm
            engines += it
        }
        val page = engine.open(activity, host, Color.BLACK)
        idle()
        val vv = (page.view as ViewGroup).getChildAt(0) as VitroView
        var built = -1L
        val inner = vv.onMetrics
        val t0 = System.nanoTime()
        vv.onMetrics = { m ->
            if (built < 0) built = System.nanoTime()
            inner?.invoke(m)
        }
        page.load(dashboardUrl)
        var themed = -1L
        val deadline = t0 + 20_000_000_000L
        while (built < 0 && System.nanoTime() < deadline) {
            idle()
            if (themed < 0 && (vv.background as? ColorDrawable)?.color.let { it != null && it != Color.BLACK }) themed = System.nanoTime()
            Thread.sleep(1)
        }
        check(built > 0) { "no build: ${server.describe()}" }
        if (themed < 0) themed = built
        flushCache()
        page.javaClass.getMethod("dispose").invoke(page)
        closeClient(page)
        idle()
        return Result((themed - t0) / 1_000_000, (built - t0) / 1_000_000)
    }

    private fun flushCache() {
        val done = CountDownLatch(1)
        WarmDashboardCache.of(File(activity.applicationContext.cacheDir, HaPageData.WARM_CACHE)).flush { done.countDown() }
        done.await(5, TimeUnit.SECONDS)
    }

    private fun closeClient(page: Page) {
        runCatching {
            val f = page.javaClass.getDeclaredField("client")
            f.isAccessible = true
            (f.get(page) as? HaDashboardClient)?.close()
        }
    }

    @Test
    fun measure() {
        assumeTrue("VITRO_WARM_MEASURE not set", System.getenv("VITRO_WARM_MEASURE") != null)
        val report = StringBuilder("| Profile | Start | First themed frame (ms) | First build (ms) |\n|---|---|---|---|\n")
        for ((name, delays) in PROFILES) {
            server.answerDelayMs = { type -> delays[type] ?: delays.getValue("*") }
            // One warm start keeps the dashboard; the first of each kind also warms the JVM up, and isn't counted.
            start(warm = true)
            start(warm = false)
            val cold = ArrayList<Result>()
            val warm = ArrayList<Result>()
            repeat(RUNS) {
                cold += start(warm = false)
                warm += start(warm = true)
            }
            for ((label, runs) in listOf("cold" to cold, "warm" to warm)) {
                report.append("| $name | $label | ${median(runs.map { it.themedMs })} | ${median(runs.map { it.buildMs })} |\n")
            }
        }
        println("\nWarm start, median of $RUNS starts against the fake Home Assistant:\n$report")
        File("build/reports/vitro-warm-start").apply { mkdirs() }.resolve("results.md").writeText(report.toString())
    }

    private fun median(xs: List<Long>): Long = xs.sorted()[xs.size / 2]

    companion object {
        private const val RUNS = 7

        /**
         * How long each answer takes, by command (`*`: any other). `lan`: a Home Assistant on the same network with a
         * large dashboard. `slow-resources`: the same, with the Lovelace resources late, as when Bubble Card's
         * modules check runs (the first build waits up to 6 s for them without the warm start).
         */
        private val LAN = mapOf(
            "*" to 20L,
            "frontend/get_themes" to 60L,
            "lovelace/resources" to 40L,
            "lovelace/config" to 250L,
            "subscribe_entities" to 80L,
        )
        private val PROFILES = linkedMapOf(
            "lan" to LAN,
            "slow-resources" to LAN + ("lovelace/resources" to 2_000L),
        )
    }
}
