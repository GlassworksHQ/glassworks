/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.HaMasonry
import android.app.Application
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Where HA's layouts put cards (#1046, #1047, #1042): CSS grid's placement and row sizing as HA's grid sections use
 * them, and the `getCardSize` weights the masonry view deals cards by. The numbers are HA's own, read from its
 * frontend on the fake HA (tools/vitro-parity/layout-probe.mjs); HaLayoutAnswersTest checks every card of the corpus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LayoutPlacementTest {
    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    @Test fun aGridSectionPlacesCardsAsCssAutoPlacementDoes() {
        // r-subview-room's first section: a heading (full width), a Mushroom light with a brightness bar (6 columns,
        // 2 rows), a light without one (6 x 1) and a cover with a position bar (6 x 2). HA puts the second light beside
        // the first and the cover under it, still beside the first light.
        val cells = HaCssGrid.place(12, listOf(12 to 1, 6 to 2, 6 to 1, 6 to 2))
        assertEquals(listOf(0 to 0, 1 to 0, 1 to 6, 2 to 6), cells)
    }

    @Test fun autoPlacementNeverGoesBackBeforeTheCardAheadOfIt() {
        // Sparse placement: a 6-column card after a 12-column one starts a new row even with room left above it.
        val cells = HaCssGrid.place(12, listOf(6 to 1, 12 to 1, 6 to 1))
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 0), cells)
        // A card wider than the grid takes the grid's width.
        assertEquals(listOf(0 to 0), HaCssGrid.place(12, listOf(24 to 1)))
    }

    @Test fun rowsASpanningCardCrossesGrowOnlyWhereTheyHaveRoom() {
        // HA's r-subview-room on the S1: heading 25.6 px (26 here), then the rows the light and the cover span. The
        // 2-row light (120 px) gets its second row from the row nothing else sizes, so the 1-row light's row stays 56
        // px and the cover starts at 56 + 8 under it.
        val items = listOf(HaCssGrid.Item(0, 1, 26), HaCssGrid.Item(1, 2, 120), HaCssGrid.Item(1, 1, 56), HaCssGrid.Item(2, 2, 120))
        assertArrayEquals(intArrayOf(26, 56, 56, 56), HaCssGrid.rows(4, items, 8))
    }

    @Test fun rowsPastTheirLimitsShareWhatASpanningCardStillLacks() {
        // Both rows are sized by their own cards (56 and 40): the 2-row card's 16 missing px go half to each.
        val items = listOf(HaCssGrid.Item(0, 1, 56), HaCssGrid.Item(1, 1, 40), HaCssGrid.Item(0, 2, 120))
        assertArrayEquals(intArrayOf(64, 48), HaCssGrid.rows(2, items, 8))
        // A spanning card that fits adds nothing.
        assertArrayEquals(intArrayOf(56, 56), HaCssGrid.rows(2, listOf(HaCssGrid.Item(0, 1, 56), HaCssGrid.Item(1, 1, 56), HaCssGrid.Item(0, 2, 100)), 8))
        // Two rows nothing else sizes share it.
        assertArrayEquals(intArrayOf(56, 56), HaCssGrid.rows(2, listOf(HaCssGrid.Item(0, 2, 120)), 8))
    }

    @Test fun stackInCardWeighsItsInnerStack() {
        // stack-in-card 0.2.0's getCardSize is its `${mode}-stack`'s. HA's masonry view asks before the stack's cards
        // have `hass`, so the Mushroom light inside has no state object and no controls: r-wall-panel's room stack
        // weighs 3 when HA places it (layout-probe.mjs's first answer), 4 only once drawn.
        val inner = """[{"type": "custom:mushroom-template-card", "primary": "Kitchen", "icon": "mdi:silverware-fork-knife"},
            {"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true},
            {"type": "custom:mushroom-chips-card", "chips": []}]"""
        assertEquals(3.0, HaCardSize.of(card("""{"type": "custom:stack-in-card", "cards": $inner}""")), 0.0)
        assertEquals(1.0, HaCardSize.of(card("""{"type": "custom:stack-in-card", "mode": "horizontal", "cards": $inner}""")), 0.0)
        assertEquals(3.0, HaCardSize.of(card("""{"type": "custom:vertical-stack-in-card", "cards": $inner}""")), 0.0)
        // On its own, the light has its state and its brightness bar.
        assertEquals(2.0, HaCardSize.of(card("""{"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true}""")), 0.0)
        // The fan's controls follow its config alone (fan-card.ts hasControls), nested or not.
        assertEquals(2.0, HaCardSize.of(card("""{"type": "vertical-stack", "cards": [{"type": "custom:mushroom-fan-card", "entity": "fan.a", "show_percentage_control": true}]}""")), 0.0)
    }

    @Test fun mushroomTemplateCardWeighsItsContentLayoutAndFeatures() {
        assertEquals(1.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card", "primary": "A"}""")), 0.0)
        assertEquals(0.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card"}""")), 0.0)
        assertEquals(2.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card", "primary": "A", "vertical": true}""")), 0.0)
        assertEquals(2.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card", "primary": "A", "layout": "vertical"}""")), 0.0)
        assertEquals(3.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card", "primary": "A", "features": [{}, {}]}""")), 0.0)
        // Inline: the first feature beside the info, the other three below in two columns.
        assertEquals(3.0, HaCardSize.of(card("""{"type": "custom:mushroom-template-card", "features_position": "inline", "features": [{}, {}, {}, {}]}""")), 0.0)
    }

    @Test fun aWallPanelsThermostatGoesToTheSecondColumnAsInHa() {
        // r-wall-panel: HA weighs the title stack 2, the room stack-in-card 3, the thermostat 7, the button grid 5 and
        // the fan 2. On the tablet (4 columns) the thermostat starts the second column; on the S1 (3 columns) the
        // first column is full at 5, and the fan goes back to it, the smallest with the grid's.
        val view = card(
            """{"type": "vertical-stack", "cards": [
              {"type": "vertical-stack", "cards": [{"type": "custom:mushroom-title-card", "title": "T"}, {"type": "custom:mushroom-chips-card", "chips": []}]},
              {"type": "custom:stack-in-card", "mode": "vertical", "cards": [
                {"type": "custom:mushroom-template-card", "primary": "Kitchen", "icon": "mdi:silverware-fork-knife"},
                {"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true},
                {"type": "custom:mushroom-chips-card", "chips": []}]},
              {"type": "thermostat", "entity": "climate.a"},
              {"type": "grid", "columns": 3, "square": false, "cards": [{"type": "button", "entity": "light.a"}, {"type": "button", "entity": "light.b"}, {"type": "button", "entity": "light.c"}]},
              {"type": "custom:mushroom-fan-card", "entity": "fan.a", "show_percentage_control": true}]}""",
        ).childCards
        assertEquals(listOf(2.0, 3.0, 7.0, 5.0, 2.0), view.map { HaCardSize.of(it) })
        val (columns, count) = HaMasonry.place(view, 1280)
        assertEquals(4, count)
        assertEquals(listOf(0, 0, 1, 2, 3), columns.toList())
        val (s1, s1Count) = HaMasonry.place(view, 960)
        assertEquals(3, s1Count)
        assertEquals(listOf(0, 0, 1, 2, 0), s1.toList())
    }

    @Test fun anIslandInAGridSlotIsToldItsLayoutAndHeight() {
        val ctx = VitroCardContext(
            context = RuntimeEnvironment.getApplication(),
            haBase = "http://homeassistant.local:8123",
            store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { "made-up-token" },
            callService = { _, _, _, _ -> },
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
        )
        val lock = card("""{"type": "custom:mushroom-lock-card", "entity": "lock.a"}""")
        val html = WebIslandCardView.buildIslandHtml(ctx, lock, grid = IslandGrid(120f))
        // hui-card's `layout = "grid"`, and a mount as tall as the slot's two rows, which the card's ha-card fills.
        assertTrue("const VITRO_LAYOUT = 'grid';" in html)
        assertTrue("#mount { width: 100%; height: 120.0px; }" in html)
        val plain = WebIslandCardView.buildIslandHtml(ctx, lock)
        assertTrue("const VITRO_LAYOUT = null;" in plain)
        // A page built for one slot isn't handed to another build's card in another.
        assertNotEquals(WebIslandCardView.keyOf(lock, false, "sections", IslandGrid(120f)), WebIslandCardView.keyOf(lock, false, "sections", null))
    }
}
