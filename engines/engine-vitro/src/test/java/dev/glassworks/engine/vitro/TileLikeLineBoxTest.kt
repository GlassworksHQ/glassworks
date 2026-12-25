/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.ShortcutCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.ToggleGroupCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ha-tile-container's info lines cut at the container's own box: `margin: calc(-1 * var(--ha-card-border-width, 1px))`
 * over a border GeckoView floors to one device px puts the container half a px past each edge of the card. GeckoView's
 * line box in a 150 px alert card at 1.5 runs from 781.67 to 866.33 CSS px (84.67, 127 device px; device parity run
 * 46832386994, `w150/t-alert-available-to-unavailable`'s web dump), where Vitro's row gave 126, and "Unavailable · 1 min.
 * ago" lost the space GeckoView keeps before its "…".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TileLikeLineBoxTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val now = 1_780_000_000_000L

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = "http://homeassistant.local:8123", store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { "made-up-token" }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun lay(v: View, px: Int) {
        v.measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test fun anAlertsLinesCutAtTheContainersBoxNotTheRows() {
        store.putLocal(EntityState("binary_sensor.back_door", "unavailable", mapOf("friendly_name" to "Back Door", "device_class" to "door"),
            lastChanged = (now - 60_000) / 1000.0))
        val card = AlertCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "alert", "entity": "binary_sensor.back_door"}""")))
        shadowOf(Looper.getMainLooper()).idle()
        lay(card, 225)
        val secondary = all(card).filterIsInstance<GeckoCutText>().single { it.text.startsWith("Unavailable") }
        // The alert's row already runs to the container's far edge (AlertCardView.measureCard's margin, batch 5), so the
        // 127 px is the row's own and no exact box is left over; a tile whose row doesn't (a fractional width) cuts at
        // the exact box, which [GeckoCutText] reads before its own width.
        fun box(t: GeckoCutText) = t.exactBox ?: (t.width - t.compoundPaddingLeft - t.compoundPaddingRight).toFloat()
        assertEquals("127 device px, as GeckoView's line box", 127f, box(secondary), 0.01f)
        val primary = all(card).filterIsInstance<GeckoCutText>().single { it.text == "Back Door" }
        assertEquals(127f, box(primary), 0.01f)
    }

    /** Where [card] draws each of its lines' baselines, px from its top. */
    private fun baselines(card: View): List<Int> {
        shadowOf(Looper.getMainLooper()).idle()
        lay(card, 225)
        return all(card).filterIsInstance<GeckoCutText>().map { t ->
            var y = t.drawnBaseline
            var v: View = t
            while (v !== card) {
                y += v.top
                v = v.parent as View
            }
            y
        }
    }

    @Test fun aHebrewTitleStandsOnALatinTitlesBaseline() {
        // Hebrew letters come from a fallback font taller than Roboto. Its height moved the title down 2 px in a card
        // like a tile (#4232), where the line box is HA's `line-height` whatever font draws it.
        for (vertical in listOf(true, false)) {
            fun shortcut(label: String, description: String) = baselines(ShortcutCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type": "shortcut", "icon": "mdi:home", "label": "$label", "description": "$description", "vertical": $vertical}""",
            ))))
            fun tile(name: String) = baselines(TileCardView(ctx, LovelaceParser.parseCard(JSONObject(
                """{"type": "tile", "entity": "light.kitchen", "name": "$name", "vertical": $vertical}""",
            ))))
            assertEquals("a shortcut, vertical: $vertical", shortcut("Kitchen", "Lights"), shortcut("מטבח", "אורות"))
            store.putLocal(EntityState("light.kitchen", "off", emptyMap()))
            assertEquals("a tile, vertical: $vertical", tile("Kitchen"), tile("מטבח"))
        }
    }

    @Test fun theToggleGroupKeepsTheBoxItsRowGives() {
        store.putLocal(EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen")))
        val card = ToggleGroupCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "toggle-group", "entities": ["light.kitchen"]}""")))
        shadowOf(Looper.getMainLooper()).idle()
        lay(card, 225)
        assertTrue(all(card).filterIsInstance<GeckoCutText>().all { it.exactBox == null })
    }
}
