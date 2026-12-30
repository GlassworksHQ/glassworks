/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Debug
import android.util.Log
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyInk
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.plotted
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyCap
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/**
 * What one step of zooming an energy chart costs (#3830). No Home Assistant, no network, nothing written but the log.
 *
 * `bars`: six sources beside the period before, a bar a day for a year: a step is the main thread's CPU time from one frame's
 * callback to the next one's. `power`: a week of seven sources, a value every five minutes, which a card draws on the graph
 * thread: `main` is the part of a step that stays on the main thread, `aside` the rest, called here one after the other.
 * Five rounds of each; the first only warms up. Opt in with `-e energy_zoom true`.
 */
class EnergyZoomCostProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val end = 1_800_000_000_000L

    /** [count] series of [size] points, [step] ms apart, up to [end]; [line]: as lines. */
    private fun series(count: Int, size: Int, step: Long, line: EnergySeries.Line?, stack: String, compare: Boolean = false) = List(count) { n ->
        EnergySeries("$stack$n", "Source $n", stack, EnergyColor("--energy-solar-color", n), compare, List(size) { i ->
            EnergyPoint(end - (size - i) * step, 1.0 + n + sin(i / 9.0 + n), cap = if (n == count - 1) EnergyCap.TOP else EnergyCap.FLAT)
        }, line)
    }

    private fun window(step: Int): Pair<Double, Double> {
        val share = if (step < STEPS / 2) 0.95 - 0.8 * step / (STEPS / 2) else 0.15
        val from = if (step < STEPS / 2) (1 - share) / 2 else 0.85 * (step - STEPS / 2) / (STEPS / 2)
        return from * 100 to (from + share) * 100
    }

    private fun List<Double>.said() = sorted().let { "median %.1f, p95 %.1f, max %.1f".format(java.util.Locale.ROOT, it[it.size / 2], it[it.size * 95 / 100], it.last()) }

    @Test fun oneStep() {
        assumeTrue("-e energy_zoom true", InstrumentationRegistry.getArguments().getString("energy_zoom") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            val day = 86_400_000L
            val bars = EnergyChart(series(6, 365, day, null, "now") + series(6, 365, day, null, "before", compare = true), EnergyAxis(end - 365 * day, end, null), "kWh")
            val power = EnergyChart(series(7, 2_016, 300_000, EnergySeries.Line.POWER, "positive"), EnergyAxis(end - 7 * day, end, null), "kW")
            for (round in 0..4) {
                lateinit var host: ZoomableChart
                lateinit var ctx: VitroCardContext
                ins.runOnMainSync {
                    ctx = VitroCardContext(
                        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { end },
                    )
                    host = ZoomableChart(ctx).apply { draw(250f) { z, w, h -> bars.at(z).Layout(w, h).scene(EnergyInk(ctx)) } }
                    activity.root.removeAllViews()
                    activity.root.addView(host, FrameLayout.LayoutParams(minOf(activity.resources.displayMetrics.widthPixels, ctx.px(500f)), WRAP_CONTENT))
                }
                for (i in 0 until 200) {
                    var there = false
                    ins.waitForIdleSync()
                    ins.runOnMainSync { there = host.chart.plotted }
                    if (there) break
                    Thread.sleep(50)
                }
                val times = ArrayList<Double>()
                val done = CountDownLatch(1)
                ins.runOnMainSync {
                    host.listen(null) { _, _ -> }
                    fun touch(action: Int) = MotionEvent.obtain(0, 0, action, host.width / 2f, host.height / 2f, 0).let { host.chart.dispatchTouchEvent(it); it.recycle() }
                    var step = 0
                    var before = 0L
                    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                        override fun doFrame(now: Long) {
                            val t = Debug.threadCpuTimeNanos()
                            if (step > 0) times += (t - before) / 1e6
                            before = t
                            if (step == 0) touch(MotionEvent.ACTION_DOWN)
                            if (step == STEPS + 1) { touch(MotionEvent.ACTION_CANCEL); return done.countDown() }
                            if (step < STEPS) window(step).let { (from, to) -> host.show(from, to) }
                            step++
                            Choreographer.getInstance().postFrameCallback(this)
                        }
                    })
                }
                check(done.await(60, TimeUnit.SECONDS)) { "the steps never ended" }
                Log.i("EnergyZoomCost", "bars round $round: first %.1f, ${times.drop(3).said()} ms".format(java.util.Locale.ROOT, times.take(3).max()))

                val main = ArrayList<Double>()
                val aside = ArrayList<Double>()
                for (step in 0 until STEPS step 4) {
                    val (from, to) = window(step)
                    lateinit var layout: EnergyChart.Layout
                    lateinit var ink: EnergyInk
                    ins.runOnMainSync {
                        val t = Debug.threadCpuTimeNanos()
                        ink = EnergyInk(ctx)
                        layout = power.at(dev.glassworks.engine.vitro.cards.ChartZoom(from, to)).Layout(480f, 214f)
                        main += (Debug.threadCpuTimeNanos() - t) / 1e6
                    }
                    val t = Debug.threadCpuTimeNanos()
                    val scene: ChartScene = layout.scene(ink)
                    aside += (Debug.threadCpuTimeNanos() - t) / 1e6
                    check(scene.strokes.isNotEmpty())
                }
                Log.i("EnergyZoomCost", "power round $round: main ${main.said()} | aside ${aside.said()} ms")
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private companion object {
        const val STEPS = 120
    }
}
