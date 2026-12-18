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
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.AlarmPanelCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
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
 * The alarm panel's state chip has the edges GeckoView draws (#3042). GeckoView lays the chip out in app units and
 * rounds each edge to a device px where it falls. Vitro rounded the label's run up, so its chip came out a px wider in
 * some cards, and at 150 px it ran a px further past the card, into the next section's crop.
 *
 * The expected edges are the HA side of the device parity run (main at 4002bb884, run 50393790797, and #3035's run
 * 50395145948), px from the card's left at 1.5x: the chip's edges from its screenshots, its label's left from its text
 * boxes. Each card sits in a sections cell as the run lays it out, so a 3-column section's card is 497.8 CSS px wide.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class AlarmChipEdgesTest {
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

    /**
     * The chip's left and right edges, px from the card's left, for an alarm named "House Alarm" in [state] in a
     * section [span] columns wide: HA's sections grid of 12 columns per span, 8 px apart, the card across all of them.
     */
    private fun chipEdges(state: String, span: Int): Pair<Int, Int> {
        store.putLocal(EntityState("alarm_control_panel.house", state, mapOf(
            "friendly_name" to "House Alarm", "code_format" to "number", "code_arm_required" to false, "supported_features" to 63,
        )))
        val section = HaGridLayout(activity, 12 * span, (8 * dp).roundToInt(), (8 * dp).roundToInt(), stretch = false)
        val root = FrameLayout(activity).apply { clipChildren = false }
        activity.setContentView(root)
        root.addView(section, FrameLayout.LayoutParams(((150 * span + 24 * (span - 1)) * dp).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = AlarmPanelCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "alarm-panel", "entity": "alarm_control_panel.house"}""")))
        section.addView(card, HaGridLayout.LayoutParams(12 * span, full = true))
        repeat(3) { idle() }
        val chip = all(card).filterIsInstance<LinearLayout>().single { it.isClickable && it.childCount == 2 && it.getChildAt(0) is MdiIconView }
        var x = 0
        var v: View = chip
        while (v !== card) { x += v.left; v = v.parent as View }
        val label = chip.getChildAt(1) as GeckoCutText
        labelLeft = x + label.left + label.compoundPaddingLeft + label.textOriginPx
        return x to x + chip.width
    }

    /** Where the last [chipEdges] card's label draws its glyphs from, px from the card's left. */
    private var labelLeft = Float.NaN

    @Test
    fun aNarrowCardsChipEndsWhereGeckoViewEndsIt() {
        // 150 px: the name wraps, the chip follows its longest word and runs past the card's end (225 px).
        // GeckoView: 126.6 px to 260.875 px, drawn 127 to 261. Vitro drew to 262.
        assertEquals("arming", 127 to 261, chipEdges("arming", 1))
        // Its label's glyphs from the chip's exact left: "Arming" at 177.6 px in HA's page.
        assertEquals("arming's label", 177.6f, labelLeft, 0.01f)
        // "Armed away" doesn't fit the header's 175 px: the chip is that wide (`max-width: 100%`), 126.6 to 301.6 px.
        assertEquals("armed away", 127 to 302, chipEdges("armed_away", 1))
    }

    @Test
    fun aWideCardsChipStartsWhereGeckoViewStartsIt() {
        // The chip ends at the header's padding, and its start is that less the chip's width: rounded where it falls.
        assertEquals("arming at 324", 327 to 461, chipEdges("arming", 2))
        // The label's glyphs from the chip's exact left, 326.725 px, not the 327 its box is drawn at: HA's 377.725 px.
        assertEquals("arming's label at 324", 377.725f, labelLeft, 0.01f)
        assertEquals("arming at 672", 849 to 983, chipEdges("arming", 4))
        assertEquals("armed away at 324", 285 to 461, chipEdges("armed_away", 2))
        assertEquals("armed away's label at 324", 335.65f, labelLeft, 0.01f)
        assertEquals("armed away at 672", 807 to 983, chipEdges("armed_away", 4))
        assertEquals("triggered at 324", 308 to 461, chipEdges("triggered", 2))
        assertEquals("triggered at 672", 830 to 983, chipEdges("triggered", 4))
    }

    @Test
    fun aCardOfAFractionalWidthPlacesItsChipFromItsExactEnd() {
        // A 3-column section's card is 497.8 CSS px (746.7 px), not 747: the header's end is 721.7 px from the card's
        // left, drawn at 722, and the chip starts its width before that, 587.425 px for "Arming": 135 px drawn.
        assertEquals("arming at 498", 587 to 722, chipEdges("arming", 3))
        assertEquals("arming's label at 498", 638.425f, labelLeft, 0.01f)
        assertEquals("armed away at 498", 545 to 722, chipEdges("armed_away", 3))
        assertEquals("triggered at 498", 569 to 722, chipEdges("triggered", 3))
    }
}
