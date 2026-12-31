/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.DateCardView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A large date card in a section, and where the tile after it goes, before January and from it (#5561). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DateCardSectionSizeTest {
    private var open: FirstReadPage? = null
    @After fun close() { open?.close() }

    /** The date card's width as a share of the section's, its height and how far under its top the tile starts, CSS px. */
    private fun laidOut(version: String?, density: Float, more: String = ""): Triple<Float, Float, Float> {
        open?.close()
        val p = FirstReadPage(version, """{"type":"date","date_size":"large"$more}""", density, states = emptyList(), sections = true).also { open = it }
        val date = p.all().filterIsInstance<DateCardView>().single()
        fun top(v: android.view.View) = IntArray(2).also(v::getLocationInWindow)[1] - IntArray(2).also(p.root::getLocationInWindow)[1]
        val tile = p.all().filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>().single()
        return Triple(date.width.toFloat() / tile.width, date.height / density, (top(tile) - top(date)) / density)
    }

    @Test fun fromJanuaryItHasTheWholeRow() {
        for (version in listOf("2027.1.0b0", "2027.1.0", null)) for (density in FirstReadPage.DENSITIES) {
            val (width, height, tile) = laidOut(version, density)
            assertEquals("$version at $density: two tiles wide and the gap", 2f, width, 0.1f)
            assertEquals("$version at $density: three rows", 3 * 56f + 2 * 8f, height, 1f)
            assertEquals("$version at $density: the tile under it", 3 * 56f + 3 * 8f, tile, 1f)
        }
    }

    @Test fun beforeItTheTileStandsBesideIt() {
        for (density in FirstReadPage.DENSITIES) {
            val (width, height, tile) = laidOut("2026.12.4", density)
            assertEquals("$density", 1f, width, 0.02f)
            assertEquals("$density", 2 * 56f + 8f, height, 1f)
            assertEquals("$density", 0f, tile, 1f)
        }
    }

    @Test fun itsOwnSizeWins() {
        val (width, height, tile) = laidOut("2027.1.0", 1.5f, ""","grid_options":{"columns":6,"rows":2}""")
        assertEquals(1f, width, 0.02f)
        assertEquals(2 * 56f + 8f, height, 1f)
        assertEquals(0f, tile, 1f)
    }
}
