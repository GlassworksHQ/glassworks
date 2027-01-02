/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.IslandGrid
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaCssGrid
import dev.glassworks.engine.vitro.ui.HaGridSize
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

    @Test fun densePlacementLooksFromTheStartForEachItem() {
        assertEquals(listOf(0 to 0, 1 to 0, 0 to 2, 1 to 2), HaCssGrid.place(3, listOf(2 to 1, 2 to 1, 1 to 1, 1 to 1), dense = true))
        assertEquals("a hole too small stays", listOf(0 to 0, 1 to 0, 2 to 0), HaCssGrid.place(3, listOf(2 to 1, 2 to 1, 2 to 1), dense = true))
        assertEquals("rows too", listOf(0 to 0, 0 to 1, 2 to 0, 1 to 1), HaCssGrid.place(2, listOf(1 to 2, 1 to 1, 2 to 1, 1 to 1), dense = true))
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

    @Test fun rowsASpanningCardFilledKeepTheirHeightForATallerOne() {
        // Heading, then 2 rows over 3 in one column and 3 over 2 in the other (Chromium 155 and Firefox 159). The 2-row
        // cards leave their rows full, so each 3-row card gives all it lacks to the row they share.
        val items = listOf(HaCssGrid.Item(0, 1, 26), HaCssGrid.Item(1, 2, 120), HaCssGrid.Item(1, 3, 184), HaCssGrid.Item(3, 3, 184), HaCssGrid.Item(4, 2, 120))
        assertArrayEquals(intArrayOf(26, 56, 56, 56, 56, 56), HaCssGrid.rows(6, items, 8))
        // The same where the cards have heights of their own.
        assertArrayEquals(intArrayOf(40, 40, 104), HaCssGrid.rows(3, listOf(HaCssGrid.Item(0, 2, 88), HaCssGrid.Item(0, 3, 200)), 8))
        // A row no 2-row card spans has no limit yet, and takes it all.
        assertArrayEquals(intArrayOf(56, 56, 120, 56, 56), HaCssGrid.rows(5, listOf(HaCssGrid.Item(0, 2, 120), HaCssGrid.Item(3, 2, 120), HaCssGrid.Item(0, 5, 376)), 8))
    }

    @Test fun stackInCardWeighsItsInnerStack() {
        // stack-in-card 0.2.0's getCardSize is its `${mode}-stack`'s. Vitro places HA's settled layout: once the stack
        // is on the page its cards have `hass`, so the Mushroom light inside has its state and its brightness bar, and
        // r-wall-panel's room stack weighs 4 (HA's first pass, before the stack is connected, weighs it 3).
        val inner = """[{"type": "custom:mushroom-template-card", "primary": "Kitchen", "icon": "mdi:silverware-fork-knife"},
            {"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true},
            {"type": "custom:mushroom-chips-card", "chips": []}]"""
        assertEquals(4.0, HaCardSize.of(card("""{"type": "custom:stack-in-card", "cards": $inner}""")), 0.0)
        assertEquals(2.0, HaCardSize.of(card("""{"type": "custom:stack-in-card", "mode": "horizontal", "cards": $inner}""")), 0.0)
        assertEquals(4.0, HaCardSize.of(card("""{"type": "custom:vertical-stack-in-card", "cards": $inner}""")), 0.0)
        // On its own, the light has its state and its brightness bar.
        assertEquals(2.0, HaCardSize.of(card("""{"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true}""")), 0.0)
        // The fan's controls follow its config alone (fan-card.ts hasControls), nested or not.
        assertEquals(2.0, HaCardSize.of(card("""{"type": "vertical-stack", "cards": [{"type": "custom:mushroom-fan-card", "entity": "fan.a", "show_percentage_control": true}]}""")), 0.0)
    }

    @Test fun aCardInAHiddenContainerHasNoStateEvenSettled() {
        // HA takes a hidden card off the page, and a conditional card hands its card `hass` only while its conditions
        // hold: the Mushroom light inside one that's hidden has no state object, so no controls.
        val light = """{"type": "custom:mushroom-light-card", "entity": "light.a", "show_brightness_control": true}"""
        val conditional = card("""{"type": "conditional", "conditions": [{"entity": "light.a", "state": "on"}], "card": {"type": "vertical-stack", "cards": [$light]}}""")
        assertEquals(2.0, HaCardSize.of(conditional), 0.0)
        assertEquals(1.0, HaCardSize.of(conditional, shown = { it.type != "conditional" }), 0.0)
        // A stack hidden by its own `visibility`: its cards too.
        val stack = card("""{"type": "vertical-stack", "visibility": [{"condition": "state", "entity": "light.a", "state": "on"}], "cards": [$light]}""")
        assertEquals(2.0, HaCardSize.of(stack), 0.0)
        assertEquals(1.0, HaCardSize.of(stack, shown = { false }), 0.0)
        // The hidden card itself keeps its state: hui-card hands it `hass` at once, shown or not.
        assertEquals(2.0, HaCardSize.of(card(light), shown = { false }), 0.0)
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
        // r-wall-panel, settled: HA weighs the title stack 2, the room stack-in-card 4, the thermostat 7, the button
        // grid 5 and the fan 2. On the tablet (4 columns) the thermostat starts the second column; on the S1 (3
        // columns) the first column is full at 6, and the fan goes to the third, the smallest with the grid's 5 (the
        // emulator's GeckoView run: HA's columns 1,1,2,3,3 after any pass past its first).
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
        assertEquals(listOf(2.0, 4.0, 7.0, 5.0, 2.0), view.map { HaCardSize.of(it) })
        val (columns, count) = HaMasonry.place(view, 1280)
        assertEquals(4, count)
        assertEquals(listOf(0, 0, 1, 2, 3), columns.toList())
        val (s1, s1Count) = HaMasonry.place(view, 960)
        assertEquals(3, s1Count)
        assertEquals(listOf(0, 0, 1, 2, 2), s1.toList())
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
        val html = WebIslandCardView.buildIslandHtml(ctx, lock, grid = IslandGrid(120f, 2.0, 6))
        // hui-card's `layout = "grid"`, and a mount as tall as the slot's two rows, which the card's ha-card fills.
        assertTrue("const VITRO_LAYOUT = 'grid';" in html)
        // hui-grid-section's variables on the slot, which cards read in their CSS (Bubble Card's separator).
        assertTrue("#mount { width: 100%; height: 120.0px; --row-height: var(--ha-section-grid-row-height, 56px); --row-gap: var(--ha-section-grid-row-gap, 8px); --column-gap: var(--ha-section-grid-column-gap, 8px); --row-size: 2; --column-size: 6; }" in html)
        val plain = WebIslandCardView.buildIslandHtml(ctx, lock)
        assertTrue("const VITRO_LAYOUT = null;" in plain)
        // A page built for a grid slot isn't handed to a card outside one. Between slots of other heights it is: the
        // card that takes it tells the page its own slot's height as the page reconnects.
        assertNotEquals(WebIslandCardView.keyOf(lock, false, "sections", IslandGrid(120f)), WebIslandCardView.keyOf(lock, false, "sections", null))
        assertEquals(WebIslandCardView.keyOf(lock, false, "sections", IslandGrid(120f)), WebIslandCardView.keyOf(lock, false, "sections", IslandGrid(56f)))
        assertEquals("""{"type":"grid","height":43.2,"rowSize":0.8,"columns":12}""", WebIslandCardView.gridMessage(IslandGrid(43.2f, 0.8, 12)).toString())
        assertEquals("""{"type":"grid","height":null,"rowSize":null,"columns":null}""", WebIslandCardView.gridMessage(IslandGrid(null)).toString())
    }

    @Test fun anIslandCardsOwnGridAnswerSizesItsSlotAsHuiCardDoes() {
        // Bubble Card 3.4.3's getGridOptions (#1090, #1093): a separator is 0.8 rows, the horizontal buttons stack 1.3.
        // HA's grid spans one row for either (`grid-row: span 0.8` isn't valid CSS) and sizes the slot by the fraction.
        val separator = card("""{"type": "custom:bubble-card", "card_type": "separator", "name": "Lights"}""")
        val sep = HaGridSize.of(separator, null, JSONObject("""{"columns": 12, "rows": 0.8}"""))
        assertEquals(HaGridSize(12, 1, 0.8), sep)
        val stack = card("""{"type": "custom:bubble-card", "card_type": "horizontal-buttons-stack"}""")
        val hbs = HaGridSize.of(stack, null, JSONObject("""{"columns": 12, "rows": 1.3}"""))
        assertEquals(HaGridSize(12, 1, 1.3), hbs)
        // Vitro knows both the separator's (0.8) and horizontal-buttons-stack's (1.3) defaults before their islands
        // answer (#3860, Bubble Card 3.4.3 src/index.js:569-573). Other island types stay full width at their own height until then.
        assertEquals(sep, HaGridSize.of(separator, null, null))
        assertEquals(hbs, HaGridSize.of(stack, null, null))
        val calendar = card("""{"type": "custom:bubble-card", "card_type": "calendar", "entity": "light.a"}""")
        assertEquals(HaGridSize(12, null), HaGridSize.of(calendar, null, null))
        // A card that answers nothing gets computeCardGridSize's defaults; the config's grid_options still win, key by key.
        assertEquals(HaGridSize(12, null), HaGridSize.of(separator, null, JSONObject()))
        val sized = card("""{"type": "custom:bubble-card", "card_type": "separator", "grid_options": {"rows": 2}}""")
        assertEquals(HaGridSize(12, 2), HaGridSize.of(sized, null, JSONObject("""{"columns": 12, "rows": 0.8}""")))
        // A config the card's setConfig refused is HA's error card in its place (#1090): 6 columns, one row.
        assertEquals(HaGridSize(6, 1), HaGridSize.of(calendar, null, HaGridSize.errorCardOptions()))
        // Mushroom 5.3.0's template card with a feature (#1095): a row for its content and one per feature.
        val template = card("""{"type": "custom:mushroom-template-card", "primary": "Lamp", "features": [{"type": "toggle"}]}""")
        assertEquals(HaGridSize(6, 2), HaGridSize.of(template, null, JSONObject("""{"columns": 6, "rows": 2}""")))
    }

    @Test fun aPagesGridAnswerKeepsOnlyHaGridOptions() {
        val kept = WebIslandCardView.gridOptionsOf(JSONObject("""{"columns": "full", "rows": 0.8, "min_rows": 1, "max_columns": 1e9, "min_columns": -3, "rows_extra": 4, "max_rows": "many"}"""))!!
        assertEquals("""{"columns":"full","rows":0.8,"min_rows":1}""", kept.toString())
        assertEquals("{}", WebIslandCardView.gridOptionsOf(JSONObject("""{"columns": "auto", "rows": "full"}""")).toString())
        assertEquals(null, WebIslandCardView.gridOptionsOf(null))
    }
}
