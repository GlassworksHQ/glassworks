/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HA_CARD_FULL_HEIGHT
import dev.glassworks.engine.vitro.ui.HaGridSize
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * HA 20261125.1's tile-like cards (#1661): `tileCardStyle` (`ha-card { height: 100% }`, tile-card-style.ts), or the
 * toggle-group's and empty-state card's own `height: 100%`, which a card pinned with card-mod's `position: fixed`
 * resolves against the viewport (a grid cell already stretches every card); and `getGridOptions`' `min_columns` /
 * `min_rows`, 6 x 1 (3 x 2 vertical), which HA clamps a smaller `grid_options` to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileLikeCardsGridTest {
    private fun size(json: String) = HaGridSize.of(LovelaceParser.parseCard(JSONObject(json)))

    @Test fun eachTileLikeCardFillsTheViewportWhenPinned() {
        for (type in listOf("home-summary", "shortcut", "alert", "toggle-group", "updates", "repairs", "discovered-devices", "empty-state")) {
            assertTrue("$type: ha-card { height: 100% }", type in HA_CARD_FULL_HEIGHT)
        }
    }

    @Test fun aShortcutAlertOrToggleGroupNarrowerThanItsMinimumIsClampedToIt() {
        // hui-shortcut-card.ts, hui-alert-card.ts and hui-toggle-group-card.ts: min_columns 6 and min_rows 1, or 3 and 2
        // vertical.
        for (card in listOf(""""type": "shortcut"""", """"type": "alert", "entity": "binary_sensor.door"""",
                """"type": "toggle-group", "entities": ["light.a"]""")) {
            assertEquals(card, HaGridSize(6, 1), size("""{$card, "grid_options": {"columns": 3}}"""))
            assertEquals(card, HaGridSize(3, 2), size("""{$card, "vertical": true, "grid_options": {"columns": 1, "rows": 1}}"""))
            // Wider and taller than the minimums: kept.
            assertEquals(card, HaGridSize(9, 3), size("""{$card, "grid_options": {"columns": 9, "rows": 3}}"""))
        }
    }
}
