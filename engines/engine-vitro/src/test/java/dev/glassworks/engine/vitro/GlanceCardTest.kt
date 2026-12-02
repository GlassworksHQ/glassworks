/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The glance card's content and lines as GeckoView draws them at 1.5x (the device parity run's web dump, frontend
 * 20261028.5): each 22.4 px line ends where the browser rounds its exact edge, and a title wraps. GeckoView's cards
 * hold 199.2 device px inside their borders with names and states, 165.6 with one of them, 115.2 without the icon,
 * and 327.6 under a two-line title. The card's border isn't the glance card's: [content] leaves it out.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: a title that wraps, a name too wide for its column
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class GlanceCardTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(): VitroCardContext {
        val store = EntityStore()
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Pendant")))
        store.putLocal(EntityState("switch.patio", "on", mapOf("friendly_name" to "Patio Heater")))
        store.putLocal(EntityState("sensor.living_temp", "21.4", mapOf("friendly_name" to "Living Room Temperature", "unit_of_measurement" to "°C")))
        return VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
    }

    private fun glance(extra: String = "", entities: String = """["light.kitchen", "switch.patio"]""", cssWidth: Int = 324): GlanceCardView {
        val card = GlanceCardView(context(), LovelaceParser.parseCard(JSONObject("""{"type": "glance", "entities": $entities $extra}""")))
        val dp = activity.resources.displayMetrics.density
        card.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    /** The card's height inside its border (the glance card sets no padding of its own). */
    private fun GlanceCardView.content(): Int = measuredHeight - paddingTop - paddingBottom

    private fun texts(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun aGlanceCardIsAsTallAsGeckoViewDrawsIt() {
        assertEquals(1.5f, activity.resources.displayMetrics.density)
        // 24 + 33.6 + 84 + 33.6 + 18 + 6: lines of 34 and 33, not 34 each.
        assertEquals(199, glance().content())
        assertEquals(166, glance(""", "show_state": false""").content())
        assertEquals(166, glance(""", "show_name": false""").content())
        // Without the icon: 24 + 33.6 + 33.6 + 18 + 6.
        assertEquals(115, glance(""", "show_icon": false""").content())
    }

    @Test
    fun aLongTitleWrapsAsHasCardHeaderDoes() {
        val card = glance(""", "title": "Living Room"""", cssWidth = 150)
        val title = texts(card).first { it.text.toString() == "Living Room" }
        assertEquals(2, title.lineCount)
        assertNull(title.ellipsize)
        // (20 + 2 × 28.8 + 24) and the rows from 152.4: 327.6 in GeckoView.
        assertEquals(328, card.content())
        // One line where it fits: 20 + 28.8 + 24, the rows from 109.2.
        assertEquals(284, glance(""", "title": "Living Room"""").content())
    }

    @Test
    fun aSqueezedItemShowsItsFirstLettersCutAsGeckoViewDoes() {
        val six = """["sensor.living_temp", "light.kitchen", "switch.patio", "sensor.living_temp", "light.kitchen", "switch.patio"]"""
        val narrow = texts(glance(entities = six, cssWidth = 150)).first { it.text.toString() == "Living Room Temperature" }
        // An 11 px column: no letter fits before the "…", so the name is cut at its box, from its start.
        assertNull(narrow.ellipsize)
        assertTrue(narrow.paint.measureText(narrow.text.toString()) > narrow.width)
        // Where a letter and the "…" fit, it shows its ellipsis: Android's, or Gecko's cut where Android keeps other
        // characters (GeckoCutText).
        val wide = texts(glance(entities = six, cssWidth = 672)).first { it.text.toString() == "Living Room Temperature" }
        val line = wide.layout
        assertTrue(line.getEllipsisCount(0) > 0 || line.text.endsWith("…"))
        assertFalse(wide.paint.measureText("L…") > wide.width)
    }

    @Test
    fun aLineCutWithItsEllipsisStartsAtItsBoxLeftEdgeAsCssAlignsAnOverflowingLine() {
        val five = """["sensor.living_temp", "sensor.living_temp", "sensor.living_temp", "sensor.living_temp", "sensor.living_temp"]"""
        val cut = texts(glance(entities = five, cssWidth = 498)).first { it.text.toString() == "Living Room Temperature" }
        val line = cut.layout
        // Cut with its "…" (Android's or Gecko's), not squeezed to a clip.
        assertTrue(line.getEllipsisCount(0) > 0 || line.text.endsWith("…"))
        // CSS start-aligns a line too wide for its box before the ellipsis cuts it: its first glyph at the box's left
        // edge, not centered in the room the "…" leaves (t-glance-added-to-removed).
        assertEquals(android.view.Gravity.START, cut.gravity and android.view.Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK)
        // A line that fits stays centered.
        val whole = texts(glance(cssWidth = 498)).first { it.text.toString() == "Patio Heater" }
        assertEquals(android.view.Gravity.CENTER_HORIZONTAL, whole.gravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
    }
}
