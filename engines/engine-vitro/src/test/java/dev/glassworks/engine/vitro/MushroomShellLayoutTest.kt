/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomPersonCardView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.cards.MushroomVacuumCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Where Mushroom 5.3.0's cards with controls put their parts (`shared/card.ts`, `shared/state-item.ts`,
 * `utils/card-styles.ts`, `utils/base-card.ts`), for the parity bugs the harness found: the horizontal row's halves
 * (#1013), a vacuum card without commands (#1040), and a collapsible card's grid rows following its state (#1023).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomShellLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    /** Context for a sections grid slot (`layout="grid"`, which [place] simulates). */
    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { cardLayout = "grid" }

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.')) + attrs))
        ShadowLooper.idleMainLooper()
    }

    /** Lays [v] out [w] px wide, as tall as it wants. */
    private fun layout(v: View, w: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
    }

    private fun leftIn(root: View, v: View): Int {
        var x = 0
        var cur: View? = v
        while (cur != null && cur !== root) { x += cur.left; cur = cur.parent as? View }
        return x
    }

    private fun density() = activity.resources.displayMetrics.density

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun verticalSymbolsAndBadgesSnapIndependentlyOfTheDisc() {
        put("person.robin", "home")
        put("cover.office", "open", mapOf("current_position" to 40, "device_class" to "blind", "supported_features" to 15))
        for ((track, x, badgeX) in listOf(Triple(150f, 94, 120), Triple(324f, 225, 251),
            Triple(497.8f, 355, 381), Triple(672f, 486, 512))) {
            for (entity in listOf("cover.office", "person.robin")) {
                val config = card("""{"type":"custom:mushroom-${entity.substringBefore('.')}-card","entity":"$entity","layout":"vertical"}""")
                val view = if (entity == "cover.office") TileCardView(ctx(), config) else MushroomPersonCardView(ctx(), config)
                view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
                place(view, Math.round(track * density()), 180)
                val shape = if (view is TileCardView) all(view).single { view.isIconView(it) } as ViewGroup
                    else (view as MushroomPersonCardView).iconView as ViewGroup
                val symbol = shape.getChildAt(0)
                assertEquals("disc top for $entity at $track", 29, topIn(view, shape))
                assertEquals("symbol $entity at $track", x to 37, leftIn(view, symbol) to topIn(view, symbol))
                if (entity == "person.robin") {
                    val badge = (shape.parent as ViewGroup).getChildAt(1)
                    assertEquals(View.VISIBLE, badge.visibility)
                    assertEquals("badge at $track", badgeX to 24, leftIn(view, badge) to topIn(view, badge))
                }
                // With an even amount of free space, the centered symbol already lands on the right row.
                place(view, Math.round(track * density()), 181)
                assertEquals(38, topIn(view, symbol))
            }
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun anInvisibleBadgeKeepsItsLayoutMargin() {
        put("person.robin", "home")
        val view = MushroomPersonCardView(ctx(), card("""{"type":"custom:mushroom-person-card","entity":"person.robin","layout":"vertical"}"""))
        val badge = (view.iconView.parent as ViewGroup).getChildAt(1)
        badge.visibility = View.INVISIBLE
        place(view, 486, 180)
        assertEquals("invisible badge keeps its layout margin", -4, badge.top)
    }

    private fun verticalTile(options: String = ""): TileCardView {
        put("cover.office", "unavailable")
        return TileCardView(ctx(), card("""{"type":"custom:mushroom-cover-card","entity":"cover.office","layout":"vertical"$options}"""))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun tileCentersOnlyTheVisibleLinesAndSnapsTheUnavailableBadge() {
        for ((options, symbolY, badgeY) in listOf(
            Triple("", 37, 24),
            Triple(""","hide_state":true""", 49, 36),
            Triple(",\"name\":\"\"", 52, 39),
            // An empty name has no line, but the enabled primary still creates an info slot and gap.
            Triple(""","name":"","hide_state":true""", 64, 51),
        )) {
            val tile = verticalTile(options)
            place(tile, 486, 180)
            val disc = all(tile).single { tile.isIconView(it) } as ViewGroup
            val badge = (disc.parent as ViewGroup).getChildAt(1)
            assertEquals("symbol with $options", symbolY, topIn(tile, disc.getChildAt(0)))
            assertEquals(View.VISIBLE, badge.visibility)
            assertEquals("badge with $options", 251 to badgeY, leftIn(tile, badge) to topIn(tile, badge))
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun iconOnlyShellCentersTheDiscWithoutAnInfoGap() {
        put("person.robin", "home")
        val view = MushroomPersonCardView(ctx(), card("""{"type":"custom:mushroom-person-card","entity":"person.robin",
            "layout":"vertical","primary_info":"none","secondary_info":"none"}"""))
        val disc = view.iconView as ViewGroup
        place(view, 486, 180)
        assertEquals(63, topIn(view, disc))
        assertEquals(72, topIn(view, disc.getChildAt(0)))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun verticalTileAndShellCenterWithinFractionalPaddingEvenWithoutAUsableTrack() {
        put("person.robin", "home")
        for (track in listOf(null, 150f, 324f)) {
            val tile = verticalTile()
            val person = MushroomPersonCardView(ctx(), card("""{"type":"custom:mushroom-person-card","entity":"person.robin","layout":"vertical"}"""))
            for (view in listOf(tile, person)) {
                if (track != null) view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
                view.applyStyleCss("ha-card { padding: 0 2px 0 3px; }")
                place(view, 486, 180)
                val disc = if (view === tile) all(tile).single { tile.isIconView(it) } as ViewGroup else person.iconView as ViewGroup
                val badge = (disc.parent as ViewGroup).getChildAt(1)
                // (486 + 4.5 - 3) / 2 = 243.75. Rounding the padding first loses a column.
                assertEquals("symbol at $track", 226, leftIn(view, disc.getChildAt(0)))
                assertEquals("badge at $track", 251, leftIn(view, badge))
                view.applyStyleCss("ha-card { padding: 0 3px 0 2px; }")
                place(view, 486, 180)
                assertEquals(224, leftIn(view, disc.getChildAt(0)))
                assertEquals(250, leftIn(view, badge))
            }
        }
    }


    /**
     * `layout: horizontal`: mushroom-card's halves are `flex: 1` with a 0 basis, and the actions keep their 10 px end
     * padding in a border box, so the state item gets (width - 10) / 2 and the slider runs from there to 10 px before
     * the end (HA: a 400 px card's slider from 195 to 390 px).
     */
    @Test
    fun theHorizontalSliderStartsWhereMushroomsHalvesSplitTheRow() {
        put("light.kitchen", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 166))
        val card = MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.kitchen", "layout": "horizontal", "show_brightness_control": true}"""))
        val w = (400 * density()).toInt()
        layout(card, w)
        val slider = all(card).filterIsInstance<HaHorizontalSliderView>().single()
        val left = leftIn(card, slider) / density()
        assertEquals(195f, left, 1f)
        assertEquals(390f, left + slider.width / density(), 1f)
    }

    /**
     * A vacuum card without `commands` has no actions block (`isCommandsControlVisible`): in its one 56 px grid row the
     * state item keeps the whole height, and the state line under the name ends inside its 10 px padding. With
     * commands, the 42 px controls and their 12 px below come under the state item.
     */
    @Test
    fun aVacuumWithoutCommandsKeepsItsStateLineInsideItsOneRow() {
        put("vacuum.robot", "docked", mapOf("supported_features" to (8192 or 16)))
        val plain = MushroomVacuumCardView(ctx(), card("""{"type": "custom:mushroom-vacuum-card", "entity": "vacuum.robot"}"""))
        val w = (300 * density()).toInt()
        val h = (56 * density()).toInt()
        plain.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        plain.layout(0, 0, w, h)
        val state = all(plain).filterIsInstance<TextView>().single { it.text == "Docked" }
        var bottom = state.bottom
        var cur = state.parent as View
        while (cur !== plain) { bottom += cur.top; cur = cur.parent as View }
        assertTrue("the state line ends at ${bottom / density()} px, inside the row's 46", bottom / density() <= 46.5f)
        val withCommands = MushroomVacuumCardView(ctx(), card("""{"type": "custom:mushroom-vacuum-card", "entity": "vacuum.robot", "commands": ["start_pause", "return_home"]}"""))
        fun shownIn(root: View, v: View): Boolean {
            var cur: View? = v
            while (cur != null && cur !== root) { if (cur.visibility != View.VISIBLE) return false; cur = cur.parent as? View }
            return true
        }
        assertEquals(listOf("Start", "Return home"), all(withCommands).filter { it.contentDescription != null && shownIn(withCommands, it) }.map { it.contentDescription.toString() })
        assertTrue(all(plain).none { it.contentDescription == "Start" })
    }

    /**
     * `collapsible_controls`: `getGridOptions` counts the controls' row only while the entity is active, and HA's grid
     * sizes the slot again on every state: 2 rows (120 px) while the light is on, 1 (56 px) once it's off, 2 again.
     */
    @Test
    fun aCollapsibleCardsGridSlotFollowsItsEntitysState() {
        val dims = mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 166)
        put("light.pendant", "on", dims)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(
            fetchHistory = { _, _, done -> done(emptyMap()) },
        )
        val cards = JSONArray().put(JSONObject("""{"type": "custom:mushroom-light-card", "entity": "light.pendant", "collapsible_controls": true, "show_brightness_control": true}"""))
        val view = JSONObject().put("type", "sections").put("title", "Home")
            .put("sections", JSONArray().put(JSONObject().put("type", "grid").put("cards", cards)))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        fun slot(): HaGridLayout.LayoutParams {
            drawAll(vv)
            var v: View = all(vv).filterIsInstance<MushroomLightCardView>().single()
            while (v.layoutParams !is HaGridLayout.LayoutParams) v = v.parent as View
            return v.layoutParams as HaGridLayout.LayoutParams
        }
        fun rowsAndHeight() = slot().let { it.rowSpan to (it.fixedHeight ?: -1) / density() }
        assertEquals(2 to 120f, rowsAndHeight())
        put("light.pendant", "off", dims)
        assertEquals(1 to 56f, rowsAndHeight())
        put("light.pendant", "on", dims)
        assertEquals(2 to 120f, rowsAndHeight())
    }

    private fun topIn(root: View, v: View): Int {
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== root) { y += cur.top; cur = cur.parent as? View }
        return y
    }

    /** Lays [v] out [w] x [h] px, as a sections grid slot does. */
    private fun place(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theSelectArrowFollowsTheExactEndOfTheTrack() {
        put("select.pump", "Eco", mapOf("options" to listOf("Eco", "Comfort")))
        val starts = listOf(150f to 163, 324f to 424, 497.8f to 684, 672f to 946).map { (track, x) ->
            val view = MushroomSelectCardView(ctx(), card(
                """{"type":"custom:mushroom-select-card","entity":"select.pump","icon_type":"none"}"""))
            view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
            val width = Math.round(track * density())
            place(view, width, 180)
            val arrow = all(view).filterIsInstance<MdiIconView>().single { it.icon == "mdi:menu-down" }
            val menu = arrow.parent as View
            val value = all(view).filterIsInstance<TextView>().single { it.text.toString() == "Eco" && it.parent === menu }
            // GeckoView's fill is 711 px at 497.8 CSS px, where its host snaps short of Vitro's whole-px card.
            assertEquals("menu at $track", width - if (track == 497.8f) 36 else 35, menu.width)
            assertEquals("arrow at $track", x, leftIn(view, arrow))
            // The first visible column of "Eco" in GeckoView, inside the menu and clear of the arrow.
            val bitmap = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val ink = (42..90).first { col -> (114..145).any { y -> android.graphics.Color.red(bitmap.getPixel(col, y)) > 126 } }
            leftIn(view, value) to ink
        }
        assertEquals(List(4) { 47 to 49 }, starts)
    }

    /**
     * #2786: GeckoView's filled dropdown spans [18, 729) at 497.8 CSS px (746.7 device px): its host ends at the exact
     * card end plus the 0.5 px overhang, snapped to 747, where Vitro's whole-px card puts it at 748. At 150, 324 and 672
     * the two agree. The fill ends with the dropdown's box, so the box and the drawn fill both stop there.
     */
    @Test
    @Config(qualifiers = "hdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun theSelectFillEndsAtTheExactEndOfTheTrack() {
        put("select.pump", "Eco", mapOf("options" to listOf("Eco", "Comfort")))
        val spans = listOf(150f, 324f, 497.8f, 672f).map { track ->
            val view = MushroomSelectCardView(ctx(), card(
                """{"type":"custom:mushroom-select-card","entity":"select.pump","icon_type":"none"}"""))
            view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
            val width = Math.round(track * density())
            place(view, width, 180)
            val menu = all(view).filterIsInstance<HaSelectMenuBox>().single()
            // The card asks for layout on its own (a padding or theme change does): its parent measures and lays it
            // out again at the same size. The rows' measures come from the cache and their bounds don't change, so
            // they aren't laid out again and the menu keeps the end the first pass gave it. Shortened from that end
            // rather than from its measured width, it would lose another pixel (728 at 497.8).
            view.requestLayout()
            place(view, width, 180)
            val left = leftIn(view, menu)
            val right = left + menu.width
            // The drawn fill on the menu's middle scanline: its last column differs from the card past it.
            val bitmap = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val y = topIn(view, menu) + menu.height / 2
            val card = bitmap.getPixel(width - 6, y)
            // Inside the card's own border, which differs from its background too.
            val lastFill = (left until width - 3).last { bitmap.getPixel(it, y) != card }
            Triple(left, right, lastFill + 1)
        }
        assertEquals(listOf(Triple(18, 208, 208), Triple(18, 469, 469), Triple(18, 729, 729), Triple(18, 991, 991)), spans)
    }

    @Test
    @Config(qualifiers = "mdpi")
    fun theSelectValueKeepsItsWholePixelStart() {
        put("select.pump", "Eco", mapOf("options" to listOf("Eco", "Comfort")))
        val view = MushroomSelectCardView(ctx(), card(
            """{"type":"custom:mushroom-select-card","entity":"select.pump","icon_type":"none"}"""))
        place(view, 324, 120)
        val value = all(view).filterIsInstance<TextView>().single { it.text.toString() == "Eco" && it.parent is HaSelectMenuBox }
        assertEquals(32, leftIn(view, value))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun theSelectArrowKeepsItsLeftEdgeInRtl() {
        put("select.pump", "Eco", mapOf("options" to listOf("Eco", "Comfort")))
        val flags = activity.applicationInfo.flags
        activity.applicationInfo.flags = flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        try {
            val bounds = listOf(497.8f, 324f).map { track ->
                val view = MushroomSelectCardView(ctx(), card(
                    """{"type":"custom:mushroom-select-card","entity":"select.pump","icon_type":"none"}"""))
                view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = track }
                view.layoutDirection = View.LAYOUT_DIRECTION_RTL
                place(view, Math.round(track * density()), 180)
                val arrow = all(view).filterIsInstance<MdiIconView>().single { it.icon == "mdi:menu-down" }
                assertEquals(View.LAYOUT_DIRECTION_RTL, (arrow.parent as View).layoutDirection)
                arrow.left to arrow.right
            }
            // LinearLayout puts the 20 CSS px arrow after the menu's physical 20 CSS px left padding.
            assertEquals(listOf(30 to 60, 30 to 60), bounds)
        } finally {
            activity.applicationInfo.flags = flags
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun theSelectArrowIgnoresAStaleGridWidthAfterResize() {
        put("select.pump", "Eco", mapOf("options" to listOf("Eco", "Comfort")))
        val view = MushroomSelectCardView(ctx(), card(
            """{"type":"custom:mushroom-select-card","entity":"select.pump","icon_type":"none"}"""))
        view.layoutParams = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 497.8f }
        place(view, 747, 180)
        val arrow = all(view).filterIsInstance<MdiIconView>().single { it.icon == "mdi:menu-down" }
        place(view, 486, 180)
        assertEquals(424, leftIn(view, arrow))
        place(view, 747, 180)
        assertEquals(684, leftIn(view, arrow))
    }

    /**
     * mushroom-card's `margin: calc(-1 * var(--ha-card-border-width, 1px))` takes the variable (1.5 px at density 1.5),
     * while GeckoView floors the card's border to 1 px: the card's content runs from -0.5 to 0.5 px past the far edges
     * and snaps half up, to 0 and one px past the card. In a 120 px select card the state item is 100 px tall, so the
     * 54 px icon sits 23 px down (22.5 snapped) and the 63 px select at 100; the info is a px wider (device run:
     * s-mushroom-select-icon_type-none, and "Heat Pump …" where GeckoView keeps the space before its ellipsis).
     */
    @Test
    @Config(qualifiers = "hdpi")
    fun theCardsContentSnapsWhereGeckoViewSnapsIt() {
        put("select.heat_pump_mode", "Eco", mapOf("options" to listOf("Eco", "Comfort"), "friendly_name" to "Heat Pump Mode"))
        val card = MushroomSelectCardView(ctx(), card("""{"type": "custom:mushroom-select-card", "entity": "select.heat_pump_mode"}"""))
        place(card, 486, 180)
        val shape = card.iconView
        var container: View = shape
        while (container.parent !== card) container = container.parent as View
        assertEquals(listOf(0, 0, 487, 181), listOf(container.left, container.top, container.right, container.bottom))
        assertEquals(23, topIn(card, shape))
        // The info: 487 - 15 - 54 - 15 - 15.
        val name = all(card).filterIsInstance<TextView>().first { it.text.toString() == "Heat Pump Mode" }
        assertEquals(84, leftIn(card, name))
        assertEquals(388, name.width)
    }

    /**
     * mushroom-button-group spaces the buttons Mushroom renders: an armed alarm draws only Disarm, so it starts at the
     * actions' 12 px padding, with no gap left by the arm buttons it hides (device run: every armed alarm card).
     */
    @Test
    fun anArmedAlarmsDisarmButtonKeepsNoGapForTheHiddenArmButtons() {
        put("alarm_control_panel.house", "armed_away")
        val card = MushroomAlarmControlPanelCardView(ctx(), card("""{"type": "custom:mushroom-alarm-control-panel-card", "entity": "alarm_control_panel.house", "states": ["armed_home", "armed_away"]}"""))
        val w = (324 * density()).toInt()
        place(card, w, (120 * density()).toInt())
        val disarm = all(card).first { it.contentDescription == "Disarm" }
        assertEquals(12f, leftIn(card, disarm) / density(), 1f)
        assertEquals(324f - 24f, disarm.width / density(), 1.5f)
        // Disarmed, the arm buttons share the row with a 10 px gap between them.
        put("alarm_control_panel.house", "disarmed")
        place(card, w, (120 * density()).toInt())
        val home = all(card).first { it.contentDescription == "Arm home" }
        val away = all(card).first { it.contentDescription == "Arm away" }
        assertEquals(12f, leftIn(card, home) / density(), 1f)
        assertEquals(10f, (leftIn(card, away) - leftIn(card, home) - home.width) / density(), 1f)
    }

    /** mushroom-light-brightness-control's slider runs from 1 (`min=1`): 5 % fills 4/99 of the track, 50 % 49/99. */
    @Test
    fun theBrightnessSliderStartsAtOne() {
        fun fill(brightness: Int): Float {
            put("light.pendant", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to brightness))
            val card = MushroomLightCardView(ctx(), card("""{"type": "custom:mushroom-light-card", "entity": "light.pendant", "show_brightness_control": true}"""))
            layout(card, (324 * density()).toInt())
            return all(card).filterIsInstance<HaHorizontalSliderView>().single().value
        }
        assertEquals(4f / 99f, fill(13), 1e-4f)
        assertEquals(49f / 99f, fill(128), 1e-4f)
        assertEquals(1f, fill(255), 1e-4f)
    }

    /**
     * A heat/cool range at 150 px: Mushroom's two input numbers are `width: 0; flex: 1 1 126px`, so they halve the row
     * and each cuts what it can't hold; nothing scrolls (device run: m-mushroom-climate-climate-heat-cool, whose 24.0
     * Vitro had scrolled out of the card).
     */
    @Test
    fun aNarrowRangeHalvesTheRow() {
        put("climate.hall", "heat_cool", mapOf(
            "hvac_modes" to listOf("heat_cool"), "target_temp_low" to 19.0, "target_temp_high" to 24.0,
            "supported_features" to 2, "min_temp" to 7, "max_temp" to 35, "current_temperature" to 21.3,
        ))
        val card = MushroomClimateCardView(ctx(), card("""{"type": "custom:mushroom-climate-card", "entity": "climate.hall", "show_temperature_control": true}"""))
        place(card, (150 * density()).toInt(), (120 * density()).toInt())
        val low = all(card).filterIsInstance<TextView>().first { it.text.toString() == "19.0" }
        val high = all(card).filterIsInstance<TextView>().first { it.text.toString() == "24.0" }
        val lowBox = low.parent as View
        val highBox = high.parent as View
        assertEquals(lowBox.width, highBox.width)
        assertTrue("the upper value is drawn in the card", leftIn(card, high) + high.width <= card.width)
        // Each value centered on its input.
        assertEquals(lowBox.width / 2f, low.left + low.width / 2f, 1f)
        assertEquals(null, low.ellipsize)
        // `min-width: auto`: the value's box is at least its text, so the − sits before the text, not under it; the
        // buttons overflow to the input's edge, clipped there and not at its padding.
        val minus = all(card).first { it.contentDescription == "Decrease lower target temperature" }
        assertTrue(minus.right <= low.left)
        assertEquals(false, (lowBox as ViewGroup).clipToPadding)
    }

    private fun drawAll(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1440, 720)
        val bmp = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }
}
