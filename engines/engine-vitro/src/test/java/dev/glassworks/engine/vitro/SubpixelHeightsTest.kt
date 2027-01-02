/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule

/**
 * Heights Chrome lays out at fractional CSS px and snaps to device pixels by their edges, where Vitro rounded each
 * piece on its own (#1048): at 1.5x the pieces lost a device pixel each, and a column of them drifted. The numbers are
 * HA's own on the fake HA (tools/vitro-parity/layout-probe.mjs, r-tablet-home), and the named color is HA's
 * `--disabled-color` per mode (theme/ha-root-vars.json).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubpixelHeightsTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(store: EntityStore = EntityStore(), dark: Boolean = true) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun View.measureAt(widthPx: Int): View = apply {
        measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    private fun chipHeight(): Int {
        val chips = MushroomChipsCardView(context(), card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "action", "icon": "mdi:play"}]}"""))
        chips.measureAt((430 * activity.resources.displayMetrics.density).toInt())
        return (chips.getChildAt(0)).measuredHeight
    }

    @Test @Config(qualifiers = "hdpi")
    fun aChipIsItsCssHeightAt15x() {
        // --chip-height 36 and a 1 px border on each side, content-box. GeckoView, the engine panels run HA's frontend
        // in, snaps each border down to one device pixel before layout: 54 + 1 + 1 = 56 px (37.33 CSS px), as the
        // device run measures it. Chromium keeps the 1 px in layout (57 px), which Vitro drew before.
        assertEquals(56, chipHeight())
    }

    @Test @Config(qualifiers = "xhdpi")
    fun aChipIsItsCssHeightAt2x() {
        assertEquals(76, chipHeight())
    }

    private fun historyCard() = dev.glassworks.engine.vitro.cards.HistoryGraphCardView(context(),
        card("""{"type": "history-graph", "entities": ["sensor.pressure"]}""")).also { it.measureAt((498 * activity.resources.displayMetrics.density).toInt()) }

    @Test @Config(qualifiers = "hdpi")
    fun aChartGetsGeckosContentBoxAt15x() {
        // GeckoView draws the 1 px border as 1 device px on each side (CardSurface.borderPx): HA's content box, and the
        // chart's canvas in it, starts 1 px in and is 2 px narrower than the card, where Chrome's 1.5 px border would
        // start it at 2 and leave it 3 px narrower.
        val card = historyCard()
        assertEquals(1, card.paddingLeft)
        assertEquals(1, card.paddingRight)
        assertEquals(1, card.paddingTop)
        assertEquals(1, CardSurface.borderPx(1f, 1.5f))
    }

    @Test @Config(qualifiers = "xhdpi")
    fun aWholePixelBorderLeavesTheChartWhereItIsAt2x() {
        val card = historyCard()
        assertEquals(2, card.paddingLeft)
        assertEquals(2, card.paddingRight)
    }

    @Test fun geckoFloorsABorderToWholeDevicePixelsNeverUnderOne() {
        assertEquals(0, CardSurface.borderPx(0f, 1.5f))
        assertEquals(1, CardSurface.borderPx(0.5f, 1.5f))
        assertEquals(1, CardSurface.borderPx(1f, 1f))
        assertEquals(2, CardSurface.borderPx(1f, 2f))
        assertEquals(2, CardSurface.borderPx(1f, 2.625f))
        assertEquals(3, CardSurface.borderPx(2f, 1.5f))
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aShrunkChipKeepsTheColumnWidthWhenAndroidServesItsMeasurementFromTheCache() {
        // A chip wider than the column shrinks to it. When a neighbor asks for layout, Android serves the long chip's
        // measurements from its cache without calling onMeasure; the row must still lay it out at the column's width.
        val chips = MushroomChipsCardView(
            context(),
            card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "content": "A very long chip label that cannot fit a narrow column"}, {"type": "action", "icon": "mdi:play"}]}"""),
        )
        val width = (150 * activity.resources.displayMetrics.density).toInt()
        chips.measureAt(width)
        val long = chips.getChildAt(0)
        val first = long.right - long.left
        assertTrue("the long chip fits the column: $first <= $width", first <= width)
        chips.getChildAt(1).requestLayout()
        chips.measureAt(width)
        assertEquals("the same width after a cached measurement", first, long.right - long.left)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aChipLabelFoldsItsNewlinesIntoSpacesAsHaDoes() {
        // Mushroom's chip label is a plain span with white-space: normal: "Temperature\nHumidity" reads on one line.
        val chips = MushroomChipsCardView(
            context(),
            card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "template", "content": "Temperature\n  Humidity"}]}"""),
        )
        chips.measureAt((430 * activity.resources.displayMetrics.density).toInt())
        val label = generateSequence(listOf<View>(chips)) { level -> level.flatMap { v -> (v as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty() }.ifEmpty { null } }
            .flatten().filterIsInstance<TextView>().first { it.text.isNotEmpty() }
        assertEquals("Temperature Humidity", label.text.toString())
        assertEquals(1, label.lineCount)
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aChipLabelSitsOnTheBaselineGeckoRoundsTo() {
        // Mushroom's label is a `line-height: 1` span centered in the chip's 54 px row: its baseline is the row's middle
        // plus half of (ascent - descent), at fractional px, and GeckoView draws it from the device pixel that rounds
        // to (34 on the device run, where Android's floored centering of its whole-pixel font box drew it at 33).
        val store = EntityStore()
        store.putLocal(EntityState("person.robin", "home", mapOf("friendly_name" to "Robin")))
        val chips = MushroomChipsCardView(
            context(store),
            card("""{"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": "person.robin"}, {"type": "template", "content": "21.4 °C"}]}"""),
        )
        chips.measureAt((430 * activity.resources.displayMetrics.density).toInt())
        for (i in 0 until chips.childCount) {
            val chip = chips.getChildAt(i) as ViewGroup
            val label = (0 until chip.childCount).map(chip::getChildAt).filterIsInstance<TextView>().single()
            assertEquals(56, chip.height)
            val fm = label.paint.fontMetrics
            val expected = Math.round(1 + 54 / 2f + (-fm.ascent - fm.descent) / 2f)
            assertEquals("chip $i: ${label.text}", expected, label.top + label.baseline)
        }
    }

    private fun mediaInfoHeight(): Int {
        val store = EntityStore()
        store.putLocal(EntityState("media_player.den", "playing", mapOf(
            "friendly_name" to "Den Speaker", "media_title" to "Evening Tide", "media_artist" to "The Placeholder Trio", "media_content_type" to "music",
            "supported_features" to 152463,
        )))
        val view = MediaControlCardView(context(store), card("""{"type": "media-control", "entity": "media_player.den"}"""))
        view.measureAt((430 * activity.resources.displayMetrics.density).toInt())
        fun find(v: View): TextView? = when (v) {
            is TextView -> v.takeIf { it.text.toString() == "Evening Tide" }
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return (find(view)!!.parent as View).measuredHeight
    }

    @Test @Config(qualifiers = "hdpi")
    fun mediaInfoIsSnappedAsOneBlockAt15x() {
        // HA's .media-info: the 20.16 px marquee, 4 px, the 22.4 px artist line: 46.56 CSS px, 70 device px at 1.5x
        // (69.84 rounded). Each line rounded on its own made 30 + 6 + 33 = 69.
        assertEquals(70, mediaInfoHeight())
    }

    @Test @Config(qualifiers = "xhdpi")
    fun mediaInfoAt2x() {
        assertEquals(93, mediaInfoHeight())
    }

    @Test
    fun theDisabledColorFollowsTheMode() {
        // A Mushroom template card's `color: disabled` is HA's `var(--disabled-color)`: dim in dark mode, light gray in
        // light mode. Vitro gave light gray in both.
        assertEquals(0xFF464646.toInt(), HaStateColor.cssColor(context(dark = true), "disabled"))
        assertEquals(0xFFBDBDBD.toInt(), HaStateColor.cssColor(context(dark = false), "disabled"))
        // The other named colors are the same in both modes.
        assertEquals(0xFFFFC107.toInt(), HaStateColor.cssColor(context(dark = true), "amber"))
        assertEquals(0xFFFFC107.toInt(), HaStateColor.cssColor(context(dark = false), "amber"))
    }
}
