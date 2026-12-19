/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.roundToInt

/**
 * The alarm panel's arm and disarm pills have the edges GeckoView draws (#3053):
 * HA's `ha-button size="s"` includes Web Awesome's transparent 1 px border on each side,
 * and `CenteredWrapRow` lays each pill out from its label's app-unit run and snaps both edges
 * with [dev.glassworks.engine.vitro.ui.ExactOrigin].
 *
 * Expected edges are the HA side of the device parity run (#3053, run 50393790797), px from the
 * card's left at 1.5x.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class AlarmPillEdgesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private val dp get() = activity.resources.displayMetrics.density

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pillEdges(span: Int): List<Pair<Int, Int>> {
        store.putLocal(EntityState("alarm_control_panel.house", "disarmed", mapOf(
            "friendly_name" to "House Alarm", "code_format" to "number", "code_arm_required" to false, "supported_features" to 63,
        )))
        val section = HaGridLayout(activity, 12 * span, (8 * dp).roundToInt(), (8 * dp).roundToInt(), stretch = false)
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        root.addView(section, FrameLayout.LayoutParams(((150 * span + 24 * (span - 1)) * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}""")))
        section.addView(card, HaGridLayout.LayoutParams(12 * span, full = true))
        repeat(3) { idle() }
        return listOf("Arm home", "Arm away").map { label ->
            val tv = all(card).filterIsInstance<TextView>().single { it.text.toString() == label }
            var x = 0
            var v: View = tv
            while (v !== card) { x += v.left; v = v.parent as View }
            x to x + tv.width
        }
    }

    @Test
    fun armPillsMatchHaEdges() {
        assertEquals("w150", 45 to 181, pillEdges(1)[0])
        assertEquals("w324", listOf(103 to 239, 251 to 383), pillEdges(2))
        assertEquals("w498", listOf(234 to 370, 382 to 513), pillEdges(3))
        assertEquals("w672", listOf(364 to 500, 512 to 644), pillEdges(4))
    }

    private fun layoutCardAtWidth(cardWidth: Int): AlarmPanelCardView {
        store.putLocal(EntityState("alarm_control_panel.house", "disarmed", mapOf(
            "friendly_name" to "House Alarm", "code_format" to "number", "code_arm_required" to false, "supported_features" to 63,
        )))
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        val card = AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}""")))
        root.addView(card, FrameLayout.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    private fun geckoPill(tv: TextView, per: Int, density: Float): Double {
        val side = 720.0 / per + CardSurface.borderPx(1f, density)
        return side + GeckoTextCut.cachedAdvances(tv.text, tv.paint, per).sum().toDouble() / per + side
    }

    private fun edgesIn(card: View, labels: List<String>): List<Pair<Int, Int>> = labels.map { label ->
        val tv = all(card).filterIsInstance<TextView>().single { it.text.toString() == label }
        var x = 0
        var v: View = tv
        while (v !== card) { x += v.left; v = v.parent as View }
        x to x + tv.width
    }

    private fun topsIn(card: View, labels: List<String>): List<Int> = labels.map { label ->
        val tv = all(card).filterIsInstance<TextView>().single { it.text.toString() == label }
        var y = 0
        var v: View = tv
        while (v !== card) { y += v.top; v = v.parent as View }
        y
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun armPillsMatchGeckoEdgesAtFractionalDensity() {
        assertEquals(2.625f, dp)
        val per = GeckoTextCut.appUnitsPerDevPx(dp)
        assertEquals(23, per)
        val labels = listOf("Arm home", "Arm away")
        val cardW = 600
        val card = layoutCardAtWidth(cardW)
        val pills = labels.map { label -> all(card).filterIsInstance<TextView>().single { it.text.toString() == label } }
        val row = pills[0].parent as View
        val border = CardSurface.borderPx(1f, dp)
        val innerW = (cardW - 2 * border).toDouble()
        val origin = ExactOrigin.of(row)
        val margin = 240.0 / per
        val widths = pills.map { geckoPill(it, per, dp) }
        val lineW = widths.sumOf { it + 2.0 * margin }
        var x = (innerW - lineW) / 2.0
        val expected = widths.map { w ->
            val from = x + margin
            val left = ExactOrigin.snap(origin, from)
            val right = ExactOrigin.snap(origin, from + w)
            x += w + 2.0 * margin
            (border + left) to (border + right)
        }
        assertEquals("420dpi Gecko pill edges", expected, edgesIn(card, labels))
    }

    @Test
    @Config(qualifiers = "w960dp-h480dp-land-420dpi")
    fun wrapBoundaryUsesExactWidths() {
        assertEquals(2.625f, dp)
        val per = GeckoTextCut.appUnitsPerDevPx(dp)
        assertEquals(23, per)
        val labels = listOf("Arm home", "Arm away")
        val probe = layoutCardAtWidth(600)
        val pills = labels.map { label -> all(probe).filterIsInstance<TextView>().single { it.text.toString() == label } }
        val margin = 240.0 / per
        val exactSum = pills.sumOf { geckoPill(it, per, dp) + 2.0 * margin }
        val border = CardSurface.borderPx(1f, dp)

        val tooNarrow = floor(exactSum).toInt()
        val justFits = ceil(exactSum).toInt()
        val narrowCard = layoutCardAtWidth(tooNarrow + 2 * border)
        val narrowTops = topsIn(narrowCard, labels)
        val fitCard = layoutCardAtWidth(justFits + 2 * border)
        val fitTops = topsIn(fitCard, labels)

        assertEquals("inner=$tooNarrow (< exactSum=$exactSum) must wrap onto 2 lines", true, narrowTops[1] > narrowTops[0])
        assertEquals("inner=$justFits (> exactSum=$exactSum) must stay on 1 line", fitTops[0], fitTops[1])
    }
}
