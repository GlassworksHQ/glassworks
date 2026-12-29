/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.GraphFooterView
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Where a sensor card's graph footer sits in a sections-grid cell, against where HA's frontend (20261125.1) leaves it in
 * GeckoView once it has settled (#1408), at the device run's density (1.5) and its four card widths.
 *
 * What HA does (`hui-graph-base`, `hui-entity-card`'s `.with-fixed-footer`): the footer is pinned to the bottom of the
 * card's padding box, as wide as it, so its width is the card's less its two borders (a CSS px of border is 1 device px
 * at 1.5x, as Gecko rounds a border down to whole device px). The graph reads that width once its coordinates change
 * (`clientWidth`, rounded to a whole CSS px) and the height of the svg it drew (`clientHeight`, rounded again): a viewBox
 * `round(w)` x `round(w / 5)`, and an svg as tall as that ratio makes it at the footer's real width. The footer's top is
 * the padding box's bottom less that height, and Gecko snaps what the svg draws to a device px by rounding it.
 *
 * Verified 2026-12-02 against the real frontend served by the harness's fake HA, in desktop Gecko (Firefox 161) at 1.5x
 * and the run's grid: the footer's svg is 29.933, 64.933, 99.100 and 133.933 CSS px tall at 150, 324, 497.8 and 672 px
 * (a three-column section is 497.8 px wide in Gecko, not 498: its 36 sub-columns' widths add up to it), and the line the
 * card draws sits on the same rows as Vitro's at all four widths. The device run's web side drew it 0, 0, 1 and 2 device
 * px higher at 150, 324, 498 and 672 px (the shards of run 46863748797, measured from their pixels), which is a viewBox a
 * px or two taller than the settled one; `graphSettle` (tools/vitro-parity/lib/devicepage.mjs) measures it again before
 * a capture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class GraphFooterRowsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density
    private val nowMs = 1_800_000_000_000L

    /** The card's CSS width at each of the run's widths, as Gecko lays it out (the 498 px section is 497.8). */
    private val cssWidths = listOf(150.0, 324.0, 497.8, 672.0)

    /** A card 120 CSS px (two rows) tall, the device run's slot. */
    private val cardCssHeight = 120

    /** The settled footer in Gecko: its top and height in device px, in the card's border box. */
    private class Settled(val top: Int, val height: Int, val footerCssWidth: Double, val viewBoxWidth: Int)

    /**
     * HA's settled footer at 1.5x for a card [cssWidth] CSS px wide: the footer's CSS width is the card's device width
     * (a fraction: Gecko lays out in 1/60 px) less 2 device px of border; the viewBox is `round(w)` x `round(w / 5)`; the svg is as tall as it makes
     * it; its top is the padding box's bottom (the card's height less a device px of border) less that, rounded.
     */
    private fun settled(cssWidth: Double): Settled {
        val w = (cssWidth * dp - 2) / dp
        val vbW = w.roundToInt()
        val vbH = (w / 5).roundToInt()
        val h = w * vbH / vbW
        val bottom = cardCssHeight * dp - 1
        val top = (bottom - h * dp).roundToInt()
        return Settled(top, (bottom - top).toInt(), w, vbW)
    }

    private fun ctx(
        config: JSONObject = JSONObject(),
        watch: (onChange: (JSONObject) -> Unit) -> () -> Unit = { { } },
        deliver: (((JSONObject) -> Unit)) -> Unit,
    ): VitroCardContext {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.attic_temperature", "22.8", mapOf("friendly_name" to "Attic", "unit_of_measurement" to "°C", "device_class" to "temperature")))
        return VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, ev, _ -> deliver(ev); {} }, now = { nowMs },
            haConfig = { config }, watchConfig = watch,
        ).apply { cardLayout = "grid" }
    }

    @Test fun waitForHistoryBeforeSubscribingAndStopWatchingAfterDetach() {
        val config = JSONObject().put("components", JSONArray().put("sensor"))
        var changed: ((JSONObject) -> Unit)? = null
        var requests = 0
        val context = ctx(config, { listener -> changed = listener; { changed = null } }) { requests++ }
        val card = EntityCardView(context, LovelaceParser.parseCard(JSONObject(
            """{"type":"sensor","entity":"sensor.attic_temperature","graph":"line"}""",
        )))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card)
        assertEquals(0, requests)
        root.removeView(card)
        assertEquals(null, changed)
        root.addView(card)
        config.getJSONArray("components").put("history")
        changed!!.invoke(config)
        changed?.invoke(config)
        ShadowLooper.idleMainLooper()
        assertEquals(1, requests)
        root.removeView(card)
        assertEquals(null, changed)
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The sensor card in its cell, laid out with its history in, as [widthPx] x 180 device px; null `value` is no history. */
    private fun sensorCard(widthPx: Int, history: List<Pair<Double, String>>): Pair<EntityCardView, GraphFooterView> {
        var send: ((JSONObject) -> Unit)? = null
        val c = ctx { send = it }
        val card = EntityCardView(c, LovelaceParser.parseCard(JSONObject("""{"type": "sensor", "entity": "sensor.attic_temperature", "graph": "line"}""")))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(widthPx, (cardCssHeight * dp).roundToInt()))
        card.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((cardCssHeight * dp).roundToInt(), MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val states = JSONArray()
        for ((agoSeconds, value) in history) states.put(JSONObject().put("s", value).put("lu", nowMs / 1000.0 - agoSeconds))
        send!!(JSONObject().put("states", JSONObject().put("sensor.attic_temperature", states)))
        ShadowLooper.idleMainLooper()
        // The stream is merged and the path built on the graph thread, then the card is laid out again for its width.
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            ShadowLooper.idleMainLooper()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        ShadowLooper.idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(widthPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((cardCssHeight * dp).roundToInt(), MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val footer = all(card).filterIsInstance<GraphFooterView>().single()
        return card to footer
    }

    /** [v]'s top inside [root], in device px. */
    private fun topIn(v: View, root: View): Int {
        var y = 0
        var c: View = v
        while (c !== root) {
            y += c.top
            c = c.parent as View
        }
        return y
    }

    @Test
    fun theFooterSitsWhereGeckoLeavesItAtEveryWidth() {
        // A footer is a fifth as tall as it is wide, in whole device px, pinned inside the card's bottom border.
        val flat = listOf(86_400.0 to "22.8", 3_600.0 to "22.8")
        for (css in cssWidths) {
            val want = settled(css)
            val (card, footer) = sensorCard((css * dp).roundToInt(), flat)
            assertEquals("footer height at $css", want.height, footer.measuredHeight)
            assertEquals("footer top at $css, in the card's border box", want.top, topIn(footer, card))
        }
        // The values themselves, so a change in either side shows up here: the device run's four widths at 1.5x.
        assertEquals(listOf(134, 82, 30, -22), cssWidths.map { settled(it).top })
        assertEquals(listOf(45, 97, 149, 201), cssWidths.map { settled(it).height })
    }

    @Test
    fun aFlatLineSitsOnTheRowGeckoDrawsItAtEveryWidth() {
        // A quiet sensor: every state the same, so HA's line runs along the middle of the viewBox (the value axis is
        // padded 10 % each way around it: y = h / 2). Gecko draws that at the snapped top plus half the viewBox's
        // height (a fifth of its width, so a tenth), in the svg's scale (the footer's width over the viewBox's): a tenth
        // of the footer's CSS width, in device px.
        val flat = listOf(86_400.0 to "22.8", 3_600.0 to "22.8")
        for (css in cssWidths) {
            val want = settled(css)
            val (card, footer) = sensorCard((css * dp).roundToInt(), flat)
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            card.draw(Canvas(bitmap))
            // A column well away from the name, value and icon: the line's rows are those that differ most from the fill
            // below them (the 10 % fill and the 80 % line are the same color).
            val x = (card.width * 0.6).toInt()
            val rows = (maxOf(2, footer.top + 2) until card.height - 2)
            val fill = bitmap.getPixel(x, card.height - 4)
            fun dist(y: Int): Int {
                val p = bitmap.getPixel(x, y)
                return abs(android.graphics.Color.red(p) - android.graphics.Color.red(fill)) +
                    abs(android.graphics.Color.green(p) - android.graphics.Color.green(fill)) +
                    abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(fill))
            }
            val peak = rows.maxOf(::dist)
            val lineRows = rows.filter { dist(it) > peak / 2 }
            val centre = lineRows.map { it + 0.5 }.average()
            val geckoCentre = want.top + 0.1 * want.footerCssWidth * dp
            assertEquals("the line's centre at $css (rows $lineRows)", geckoCentre, centre, 0.6)
        }
    }

    /**
     * #1826: a rejected history stream leaves HA's alert and asks nothing again ([GraphFooterView]'s subscribe): its
     * minute redraw of a line that isn't there stops too.
     */
    @Test
    fun aRejectedStreamStopsTheMinuteRedraw() {
        val store = EntityStore()
        store.putLocal(EntityState("sensor.kitchen", "20.0", mapOf("friendly_name" to "Kitchen", "unit_of_measurement" to "°C")))
        var reject: ((JSONObject?) -> Unit)? = null
        val ctx = testContext(activity, store, session = testSession(store = store, subscribeWs = { _, _, onError -> reject = onError; {} }))
        val footer = GraphFooterView(ctx, JSONObject().put("entity", "sensor.kitchen"))
        activity.setContentView(footer)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("redrawn every minute while it streams", footer.redrawPosted)
        reject!!(JSONObject().put("code", "unauthorized"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertFalse("nothing redrawn every minute once rejected", footer.redrawPosted)
    }
}
