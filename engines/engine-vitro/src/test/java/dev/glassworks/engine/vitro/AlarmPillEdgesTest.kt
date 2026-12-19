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
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
}
