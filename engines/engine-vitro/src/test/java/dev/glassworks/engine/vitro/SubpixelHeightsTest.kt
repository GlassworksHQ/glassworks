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
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Heights Chrome lays out at fractional CSS px and snaps to device pixels by their edges, where Vitro rounded each
 * piece on its own (#1048): at 1.5x the pieces lost a device pixel each, and a column of them drifted. The numbers are
 * HA's own on the fake HA (tools/vitro-parity/layout-probe.mjs, r-tablet-home), and the named color is HA's
 * `--disabled-color` per mode (theme/ha-root-vars.json).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubpixelHeightsTest {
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
        // --chip-height 36 and a 1 px border on each side, content-box: 38 CSS px, 57 device px at 1.5x (2 + 54 + 1),
        // as Chromium draws it. Each border rounded on its own made 56.
        assertEquals(57, chipHeight())
    }

    @Test @Config(qualifiers = "xhdpi")
    fun aChipIsItsCssHeightAt2x() {
        assertEquals(76, chipHeight())
    }

    private fun historyCard() = dev.glassworks.engine.vitro.cards.HistoryGraphCardView(context(),
        card("""{"type": "history-graph", "entities": ["sensor.pressure"]}""")).also { it.measureAt((498 * activity.resources.displayMetrics.density).toInt()) }

    @Test @Config(qualifiers = "hdpi")
    fun aChartGetsGeckosContentBoxAt15x() {
        // GeckoView draws the 1 px border as 1 device px on each side, where the card pads Chrome's 2 and 1: HA's
        // content box, and the chart's canvas in it, starts a pixel earlier and is a pixel wider.
        val card = historyCard()
        assertEquals(2, card.paddingLeft)
        assertEquals(1, card.paddingRight)
        assertEquals(-1, card.geckoContentShift)
        assertEquals(1, card.geckoContentExtra)
    }

    @Test @Config(qualifiers = "xhdpi")
    fun aWholePixelBorderLeavesTheChartWhereItIsAt2x() {
        val card = historyCard()
        assertEquals(0, card.geckoContentShift)
        assertEquals(0, card.geckoContentExtra)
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
