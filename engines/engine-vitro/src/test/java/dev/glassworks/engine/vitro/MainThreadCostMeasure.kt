/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What an entities card's layout and a stretched chart's labels cost on the main thread, on this computer (Robolectric's
 * host Skia and Minikin, not the panel): a measure, run only when asked, with `VITRO_MAIN_THREAD_MEASURE=1` in the
 * environment. It prints each case's median and keeps nothing.
 *
 * ```
 * VITRO_MAIN_THREAD_MEASURE=1 ./gradlew :engine-vitro:testDebugUnitTest --tests '*MainThreadCostMeasure*' -i
 * ```
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MainThreadCostMeasure {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = dev.glassworks.engine.vitro.ui.VitroFontContext(activity, "Inter, sans-serif"), haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { NOW },
    )

    private fun median(runs: Int, block: () -> Unit): Double {
        repeat(3) { block() }
        val t = (0 until runs).map { val s = System.nanoTime(); block(); (System.nanoTime() - s) / 1e6 }.sorted()
        return t[t.size / 2]
    }

    private fun forceAll(v: View) {
        v.forceLayout()
        (v as? ViewGroup)?.let { g -> for (i in 0 until g.childCount) forceAll(g.getChildAt(i)) }
    }

    private val rooms = listOf("Kitchen", "Living room", "Bedroom", "Office", "Hall", "Garage", "Patio", "Bathroom", "Attic", "Basement")
    private val things = listOf("ceiling light", "lamp", "temperature", "humidity", "door", "window", "motion", "fan", "plug", "speaker")

    /** A card of [n] plain rows, as Clarity's heavy view has them: lights and switches with toggles, sensors with states. */
    private fun heavyCard(n: Int): String {
        val ids = JSONArray()
        for (i in 0 until n) {
            val name = "${rooms[i % rooms.size]} ${things[(i / rooms.size) % things.size]} ${i / 100 + 1}"
            val (id, state, extra) = when (i % 3) {
                0 -> Triple("light.l$i", if (i % 2 == 0) "on" else "off", emptyArray<Pair<String, Any?>>())
                1 -> Triple("sensor.s$i", "${20 + i % 7}.${i % 10}", arrayOf<Pair<String, Any?>>("unit_of_measurement" to "°C", "device_class" to "temperature", "state_class" to "measurement"))
                else -> Triple("switch.w$i", "on", emptyArray())
            }
            store.putLocal(EntityState(id, state, mapOf("friendly_name" to name, *extra), lastChanged = (NOW - 60_000) / 1000.0))
            ids.put(id)
        }
        return JSONObject().put("type", "entities").put("title", "Heavy").put("entities", ids).toString()
    }

    @Test
    fun entitiesCardLayout() {
        assumeTrue(System.getenv("VITRO_MAIN_THREAD_MEASURE") == "1")
        val json = heavyCard(250)
        // A wide card, where most names fit, and two narrow ones (300 and 225 device px: 200 and 150 CSS px at 1.5),
        // where most names are cut. Each width built a few times first, so the first one measured doesn't pay for the
        // JIT and the font caches.
        val widths = listOf(464, 300, 225)
        repeat(3) {
            for (px in widths) {
                val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
                card.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
        }
        for (px in widths) {
            val root = FrameLayout(activity)
            activity.setContentView(root)
            val w = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            val h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            // A card made and laid out for the first time: the column places each row and gives it its unrounded top.
            val first = median(15) {
                val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject(json)))
                root.removeAllViews()
                root.addView(card, FrameLayout.LayoutParams(px, ViewGroup.LayoutParams.WRAP_CONTENT))
                card.measure(w, h)
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            val card = root.getChildAt(0)
            // The same card laid out again, every view asked to (a page's relayout).
            val again = median(30) {
                forceAll(card)
                card.measure(w, h)
                card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            }
            println("MEASURE entities 250 rows at $px px: build + first measure and layout median %.2f ms; forced relayout median %.2f ms".format(first, again))
        }
    }

    @Test
    fun nameCutPerRow() {
        assumeTrue(System.getenv("VITRO_MAIN_THREAD_MEASURE") == "1")
        // One row name's cut, as GeckoView makes it (GeckoTextCut.keep: the advances at 32 times the size) and as
        // Android does (NativeCut.keep, what the row asks now), for 250 names in boxes that cut most of them.
        val paint = dev.glassworks.engine.vitro.cards.EntityRowView.paint(ctx())
        val names = (0 until 250).map { "${rooms[it % rooms.size]} ${things[(it / rooms.size) % things.size]} ${it / 100 + 1}" }
        for (box in listOf(260f, 120f)) {
            val gecko = median(30) { for (n in names) dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(n, paint, box, 1.5f) }
            val native = median(30) { for (n in names) dev.glassworks.engine.vitro.ui.NativeCut.keep(n, paint, box) }
            println("MEASURE name cut, 250 names at $box px: GeckoTextCut.keep median %.2f ms; NativeCut.keep median %.2f ms".format(gecko, native))
        }
    }

    @Test
    fun stretchedChartLabels() {
        assumeTrue(System.getenv("VITRO_MAIN_THREAD_MEASURE") == "1")
        fun texts(shift: Float) = (0 until 7).map { ChartScene.Text("${it * 4}:00", 40f + it * 90f, 190f, Paint.Align.CENTER, Color.WHITE, false) } +
            (0 until 6).map { ChartScene.Text("${15 + it * 2 + shift}", 36f, 20f + it * 30f, Paint.Align.RIGHT, Color.WHITE, false) } +
            listOf(ChartScene.Text("Living room temperature", 50f, 6f, Paint.Align.LEFT, Color.WHITE, true, size = 14f))
        fun scene(shift: Float) = ChartScene().apply { for (t in texts(shift)) text(t) }
        val bmp = Bitmap.createBitmap(960, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // 958 device px: 639 CSS px, a stretched canvas, and 201 CSS px tall.
        val spec = View.MeasureSpec.makeMeasureSpec(958, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(302, View.MeasureSpec.EXACTLY)
        val firstDraw = median(30) {
            val v = ChartView(activity, 1.5f)
            v.heightCss = 201f
            v.setSizedScene { _, _ -> scene(0f) }
            v.measure(spec, hSpec)
            v.layout(0, 0, 958, 302)
            v.draw(canvas)
        }
        val v = ChartView(activity, 1.5f)
        v.heightCss = 201f
        v.measure(spec, hSpec)
        v.layout(0, 0, 958, 302)
        var n = 0
        // New data with the same axes: a scene with the same labels, drawn.
        val update = median(30) {
            v.setSizedScene { _, _ -> scene(0f) }
            v.draw(canvas)
            n++
        }
        // Laid out with the page, not drawn (a culled card).
        val laidOutOnly = median(30) {
            val c = ChartView(activity, 1.5f)
            c.heightCss = 201f
            c.setSizedScene { _, _ -> scene(0f) }
            c.measure(spec, hSpec)
            c.layout(0, 0, 958, 302)
        }
        println("MEASURE chart 14 labels at 958 px: first draw median %.2f ms; same-labels update + draw median %.2f ms; laid out, not drawn median %.2f ms".format(firstDraw, update, laidOutOnly))
    }

    private companion object {
        const val NOW = 1_764_000_000_000L
    }
}
