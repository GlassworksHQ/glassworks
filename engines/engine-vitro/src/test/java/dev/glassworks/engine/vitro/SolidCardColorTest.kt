/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.CalendarSurface
import dev.glassworks.engine.vitro.cards.dialogSurface
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardShape
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.SidebarTabsView
import dev.glassworks.engine.vitro.ui.plainCardColor
import dev.glassworks.engine.vitro.ui.withCardShape
import dev.glassworks.engine.vitro.ui.withoutCardSurface
import dev.glassworks.testing.RepoFiles
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Home Assistant has two colors for a card: `--ha-card-background` is a card's own surface, and `--card-background-color`
 * what a menu, a chart's tooltip or a gauge's needle takes. A theme with see-through cards sets both, and its menus are solid.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SolidCardColorTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun theme(vararg vars: Pair<String, String>, dark: Boolean = true): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars.toMap()))).put("default_theme", "T")), dark, "T")

    private fun check(what: String, surface: Long, solid: Long, t: ResolvedTheme) {
        fun hex(c: Int) = Integer.toHexString(c)
        assertEquals("$what: a card's surface", java.lang.Long.toHexString(surface), hex(t.cardBackgroundColor))
        assertEquals("$what: a menu", java.lang.Long.toHexString(solid), hex(t.plainCardColor))
        assertEquals("$what: a dialog", java.lang.Long.toHexString(solid), hex(dialogSurface(t, wide = true)))
        assertEquals("$what: a Bubble button's icon", java.lang.Long.toHexString(solid), hex(BubbleColors(testContext(activity, theme = t)).iconBackground()))
    }

    @Test
    fun withoutAThemeBothAreHomeAssistantsOwn() {
        check("dark", 0xFF1C1C1C, 0xFF1C1C1C, theme())
        check("light", 0xFFFFFFFF, 0xFFFFFFFF, theme(dark = false))
    }

    @Test
    fun aThemesOneCardColorIsBoth() {
        check("a color", 0xFF104276, 0xFF104276, theme("card-background-color" to "#104276"))
        check("through another variable", 0xFF104276, 0xFF104276, theme("card-background-color" to "var(--mine)", "mine" to "#104276"))
        check("said twice", 0xFF104276, 0xFF104276, theme("card-background-color" to "#104276", "ha-card-background" to "var(--card-background-color)"))
    }

    @Test
    fun aSeeThroughCardLeavesTheRestSolid() {
        check("both set", 0x4D78A0DC, 0xFF27231E, theme("card-background-color" to "#27231e", "ha-card-background" to "rgba(120, 160, 220, 0.3)"))
        // `var(--card-background-color)` is Home Assistant's own where the theme sets a card's surface alone.
        check("the surface alone", 0x4D78A0DC, 0xFF1C1C1C, theme("ha-card-background" to "rgba(120, 160, 220, 0.3)"))
        check("in light mode", 0x4D78A0DC, 0xFFFFFFFF, theme("ha-card-background" to "rgba(120, 160, 220, 0.3)", dark = false))
    }

    @Test
    fun aMenuAndAViewsTabsAreDrawnSolid() {
        val glass = theme("card-background-color" to "#27231e", "ha-card-background" to "rgba(120, 160, 220, 0.3)")
        val menu = HaDropdown(View(activity), glass) {}
        assertEquals("ha-dropdown.ts", 0xFF27231E.toInt(), (menu.surface.background as GradientDrawable).color!!.defaultColor)
        val tabs = SidebarTabsView(testContext(activity, theme = glass), "Rooms", "Now", false) {}
        tabs.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST))
        tabs.layout(0, 0, tabs.measuredWidth, tabs.measuredHeight)
        val drawn = Bitmap.createBitmap(tabs.width, tabs.height, Bitmap.Config.ARGB_8888).also { tabs.draw(Canvas(it)) }
        assertEquals("hui-sections-view.ts `.sidebar-tabs`", 0xFF27231E.toInt(), drawn.getPixel(tabs.width / 2, 2))
    }

    @Test
    fun aCardsOwnSurfaceLeavesItToo() {
        val t = theme("card-background-color" to "#104276")
        check("a card_mod's", 0xFF00FF00, 0xFF104276, t.withCardShape(mapOf(CardShape.BACKGROUND to "#00ff00")))
    }

    @Test
    fun overThePhotosWhatAViewOpensStaysAsItWas() {
        val t = theme("card-background-color" to "#104276", "ha-card-background" to "rgba(120, 160, 220, 0.3)").withoutCardSurface()
        assertEquals(Color.TRANSPARENT, t.cardBackgroundColor)
        assertEquals(Color.TRANSPARENT, t.plainCardColor)
    }

    @Test
    fun aCalendarsDaysHaveTheCardsColorAgainWhereItIsSeeThrough() {
        fun days(color: Pair<String, String>) = Integer.toHexString(CalendarSurface.days(theme(color)))
        fun weekdays(color: Pair<String, String>) = CalendarSurface.weekdays(theme(color), Color.RED).map { Integer.toHexString(it.color) }
        val solid = "ha-card-background" to "#104276"
        assertEquals("ff104276", days(solid))
        assertEquals("the row's tint alone, as ever", listOf("ffff0000"), weekdays(solid))
        val glass = "ha-card-background" to "rgba(120, 160, 220, 0.3)"
        // 0.3 is 77 of 255, and two of them let (178 / 255)² through: 131 of 255.
        assertEquals("8378a0dc", days(glass))
        assertEquals(listOf("4d78a0dc", "ffff0000"), weekdays(glass))
        assertEquals("nothing for no color", "0", days("ha-card-background" to "transparent").trimStart('0').ifEmpty { "0" })
    }

    /** Where Home Assistant's source takes `--ha-card-background`, the same in 20260930.5, 20261028.8 and 20261125.6. */
    private val surfaces = mapOf(
        "ui/CardSurface.kt" to "ha-card.ts",
        "ui/CardSurfaceStyling.kt" to "ha-card.ts",
        "ui/CardShape.kt" to "ha-card.ts, set by a card_mod",
        "ui/CardGlass.kt" to "ha-card.ts, over its `backdrop-filter`",
        "ui/ViewBadge.kt" to "ha-badge.ts",
        "ui/IdleBlock.kt" to "takes the cards' surface off over the photos",
        "theme/ThemeResolver.kt" to "reads it",
        "theme/ThemeCardSheet.kt" to "ha-card.ts, the theme's card_mod sheet with the card's own variables",
        "cards/ButtonCardPicture.kt" to "ha-card.ts, under a button-card's picture",
        "cards/CalendarCard.kt" to "hui-error-card.ts is an ha-card",
        "cards/CalendarHeader.kt" to "ha-full-calendar.ts `#calendar`, fullcalendar-theme.ts `--fc-classic-background`",
        "cards/CalendarListView.kt" to "`--fc-page-bg-color`, then fullcalendar-theme.ts `--fc-classic-background`",
        "cards/EnergyDevicesChart.kt" to "ha-chart-base.ts `textBorderColor`",
        "cards/SankeyChart.kt" to "ha-chart-base.ts `textBorderColor`",
        "cards/GaugeCard.kt" to "hui-error-card.ts is an ha-card",
        "cards/PlantStatusCard.kt" to "hui-error-card.ts is an ha-card",
        "cards/MiniMediaPlayerCard.kt" to "mini-media-player's style.ts, the card",
        "cards/MmpTheme.kt" to "mini-media-player's style.ts, the card",
        "cards/MushroomChipStyle.kt" to "Mushroom's theme.ts `--chip-background`",
        "cards/UnavailableView.kt" to "ha-more-info-unavailable.ts renders the details in hac-card.ts (2027.1)",
        "cards/WebIslandCardView.kt" to "ha-card.ts, a stack's behind an island",
        "cards/WebIslandPage.kt" to "ha-card.ts, the island's own surface until first paint",
        "panels/MediaList.kt" to "ha-media-player-browse.ts: a folder's cell is an ha-card",
        "panels/MediaPlayerBar.kt" to "ha-bar-media-player.ts `:host`",
        "panels/ChartZoomBar.kt" to "ha-panel-history.ts: the bar is an ha-card",
    )

    @Test
    fun onlyWhatIsACardsSurfaceInHomeAssistantReadsIt() {
        val main = File(RepoFiles.root, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro")
        val readers = main.walkTopDown().filter { it.extension == "kt" && Regex("\\bcardBackgroundColor\\b").containsMatchIn(it.readText()) }
            .map { it.relativeTo(main).invariantSeparatorsPath }.toSortedSet()
        assertEquals("a menu, a tooltip or the like takes plainCardColor; a card's surface is listed here with Home Assistant's source",
            surfaces.keys.toSortedSet().toList(), readers.toList())
    }
}
