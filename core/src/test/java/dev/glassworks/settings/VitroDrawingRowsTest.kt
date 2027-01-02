/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.engine.CardInBrowser
import dev.glassworks.engine.Drawing
import dev.glassworks.engine.ViewDrawing
import dev.glassworks.i18n.Language
import dev.glassworks.manage.AppManage
import dev.glassworks.manage.Tile
import dev.glassworks.pane.SettingsItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings → Vitro details while Vitro draws (maintainer, 2026-11-28): the view on screen, its islands and why, and each view. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VitroDrawingRowsTest {
    private val media = CardInBrowser("home › section 2 › card 3 (custom:mushroom-media-player-card)", "`custom:mushroom-media-player-card` isn't drawn natively")
    private val clock = CardInBrowser("home › card 4 (custom:acme-clock-card)", "`custom:acme-clock-card` isn't a card Vitro draws")
    private val home = ViewDrawing("Home", islands = listOf(media, clock))
    private val energy = ViewDrawing("Energy", frontend = "the built-in `energy-date-selection` card")
    private val rooms = ViewDrawing("Rooms")

    private fun info(i: SettingsItem) = (i as SettingsItem.Info).let { it.title() to it.detail() }

    @Test fun nothingWhileVitroIsOff() {
        assertTrue(VitroDrawingRows.items { null }.isEmpty())
    }

    @Test fun beforeAViewIsUpItSaysSo() {
        val items = VitroDrawingRows.items { Drawing(null) }
        val group = items.single() as SettingsItem.Group
        assertEquals(VitroDrawingRows.SHOWN_TITLE, group.title)
        assertEquals(VitroDrawingRows.NOTHING_YET to VitroDrawingRows.NOTHING_YET_DETAIL, info(group.items.single()))
    }

    @Test fun theViewOnScreenListsEachIslandWithWhereAndWhy() {
        val items = VitroDrawingRows.items { Drawing(home) { listOf(home, energy, rooms) } }
        val group = items[0] as SettingsItem.Group
        assertEquals(
            listOf(
                "Home" to "Vitro draws it natively, with 2 cards in browser views of their own.",
                media.where to media.why,
                clock.where to clock.why,
            ),
            group.items.map(::info),
        )
        val each = items[1] as SettingsItem.States
        assertEquals(VitroDrawingRows.VIEWS_TITLE, each.title)
        assertEquals(
            listOf("Home" to "2 browser views", "Energy" to "Home Assistant's frontend", "Rooms" to "Native"),
            each.rows().map { it.name to it.value },
        )
    }

    @Test fun aViewHomeAssistantsFrontendDrawsSaysWhyAndCountsNoIslands() {
        val group = VitroDrawingRows.items { Drawing(energy) }.single() as SettingsItem.Group
        assertEquals(
            "Energy" to "Home Assistant's frontend shows it, because Vitro doesn't draw the built-in `energy-date-selection` card.",
            info(group.items.single()),
        )
    }

    @Test fun aNativeViewAndOneIsland() {
        assertEquals("Vitro draws every card natively.", VitroDrawingRows.detail(rooms))
        assertEquals("Vitro draws it natively, with 1 card in a browser view of its own.", VitroDrawingRows.detail(ViewDrawing("Home", islands = listOf(media))))
        assertEquals("1 browser view", VitroDrawingRows.summary(ViewDrawing("Home", islands = listOf(media))))
    }

    @Test fun iconSetsThatCantBeReadAreListedWhileThereAreAny() {
        var sets = listOf("kuf", "old")
        val group = VitroDrawingRows.items { Drawing(rooms, { sets }) }.last() as SettingsItem.Group
        assertEquals("Icon sets", group.title)
        assertEquals("kuf" to "Vitro can't read the icon set kuf, so its icons stay empty.", info(group.items.first()))
        assertEquals(2, group.items.size)
        sets = emptyList()
        assertEquals(1, VitroDrawingRows.items { Drawing(rooms, { sets }) }.size)
    }

    @Test fun aDashboardWithOneViewListsItOnce() {
        val items = VitroDrawingRows.items { Drawing(rooms) { listOf(rooms) } }
        assertEquals(1, items.size)
        assertFalse(items.any { it is SettingsItem.States })
    }

    @Test fun theEngineTileSaysHowTheViewOnScreenIsDrawnAndOpensDetails() {
        val name = "Vitro 0.0.1 (Beta)"
        assertEquals(Tile("Engine", "Vitro", "2 browser views", Tile.Tone.OK, href = "/vitro"),
            AppManage.engineTile(name, drawing = Drawing(home)))
        assertEquals("HA's frontend", AppManage.engineTile(name, drawing = Drawing(energy)).detail)
        assertEquals("All native", AppManage.engineTile(name, drawing = Drawing(rooms)).detail)
        // A running renderer has a details page even before the first view appears.
        assertEquals(Tile("Engine", "Vitro", "Version 0.0.1", Tile.Tone.OK, href = "/vitro"), AppManage.engineTile(name, drawing = Drawing(null)))
        assertNull(AppManage.engineTile("GeckoView 159.0").href)
        // Turned off after crashes wins.
        assertEquals(AppManage.VITRO_OFF_TILE, AppManage.engineTile(name, vitroTurnedOff = true, drawing = Drawing(home)).detail)
    }

    /** The panel's menu keeps the rows while it's open and reads them again: they follow the engine, not the first read. */
    @Test fun theRowsReadTheDrawingEachTime() {
        var now: Drawing? = Drawing(home) { listOf(home, energy) }
        val items = VitroDrawingRows.items { now }
        val head = (items[0] as SettingsItem.Group).items[0]
        val each = items[1] as SettingsItem.States
        now = Drawing(ViewDrawing("Home", islands = listOf(clock))) { listOf(rooms, energy) }
        assertEquals("Home" to "Vitro draws it natively, with 1 card in a browser view of its own.", info(head))
        assertEquals(clock.where, info((items[0] as SettingsItem.Group).items[1]).first)
        assertEquals("the second island row is gone with its card", "", info((items[0] as SettingsItem.Group).items[2]).first)
        assertEquals(listOf("Rooms", "Energy"), each.rows().map { it.name })
        now = null
        assertEquals(VitroDrawingRows.NOTHING_YET, info(head).first)
    }

    @Test fun theViewsAreWorkedOutOnceAndAFailureListsNone() {
        var calls = 0
        val d = Drawing(rooms) { calls++; listOf(rooms, home) }
        d.views; d.views
        assertEquals(1, calls)
        assertTrue(Drawing(rooms) { error("no config") }.views.isEmpty())
    }

    @Test fun subviewsAndHiddenViewsCarryQuietBadgesInEachLanguage() {
        val detail = ViewDrawing("Detail", subview = true)
        val hidden = ViewDrawing("Maintenance", frontend = "the built-in map card", hidden = true)
        val both = ViewDrawing("Debug", subview = true, hidden = true)
        val each = VitroDrawingRows.items { Drawing(rooms) { listOf(rooms, detail, hidden, both) } }[1] as SettingsItem.States
        try {
            Language.setProfile("en")
            assertEquals(
                listOf(emptyList(), listOf("Subview"), listOf("Hidden"), listOf("Subview", "Hidden")),
                each.rows().map { it.badges },
            )
            Language.setProfile("de")
            assertEquals(
                listOf(emptyList(), listOf("Unteransicht"), listOf("Ausgeblendet"), listOf("Unteransicht", "Ausgeblendet")),
                each.rows().map { it.badges },
            )
        } finally {
            Language.reset()
        }
    }
}
