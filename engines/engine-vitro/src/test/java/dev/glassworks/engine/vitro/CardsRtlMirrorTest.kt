/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.cardHeader
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.ViewHeaderLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * The cards and rows [DashboardRtlMirrorTest] doesn't cover, in a right-to-left HA language as a panel lays them out
 * (#3104): no `supportsRtl`, so every view resolves left to right and only the Hebrew profile says the page reads from
 * the right. HA mirrors an entities row with a control or two lines, a tile's feature rows and the card header's link;
 * the same views in an English profile stay left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class CardsRtlMirrorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { cardLayout = "grid" }

    private fun show(view: View, widthPx: Int): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun store(vararg states: EntityState) = EntityStore().also { s -> states.forEach { s.putLocal(it) } }

    private fun blind(features: Int = 15) = EntityState(
        "cover.office_blind", "open",
        mapOf("friendly_name" to "תריס", "current_position" to 40, "supported_features" to features), lastChanged = 0.0,
    )

    private fun entities(json: String, vararg states: EntityState): View =
        show(EntitiesCardView(ctx(store(*states)), LovelaceParser.parseCard(JSONObject(json))), 600)

    private fun described(card: View, label: String): View = all(card).first { it.contentDescription?.toString() == label }

    private fun text(card: View, s: String): TextView = all(card).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f') == s }

    private fun target() = EntityState(
        "input_number.target", "21.5",
        mapOf("friendly_name" to "יעד", "min" to 15, "max" to 25, "step" to 0.5, "mode" to "slider", "unit_of_measurement" to "°C"),
        lastChanged = 0.0,
    )

    /** A slider row (`EntityRowLayout`): HA's flex row puts the icon on the right, the state on the left, the slider between. */
    @Test
    fun aSliderRowRunsFromTheRight() {
        val json = """{"type": "entities", "entities": ["input_number.target"]}"""
        fun parts(card: View) = Triple(
            all(card).filterIsInstance<MdiIconView>().first(),
            text(card, "יעד"),
            all(card).first { it.javaClass.simpleName == "HaRowSlider" },
        )
        val (icon, name, slider) = parts(entities(json, target()))
        assertTrue("English: the icon left of the name", x(icon) < x(name))
        assertTrue("English: the slider right of the name", x(slider) >= x(name) + name.width)
        hebrew()
        val card = entities(json, target())
        val (rIcon, rName, rSlider) = parts(card)
        val state = all(card).filterIsInstance<TextView>().first { it.text.toString().startsWith("21.5") }
        assertTrue("Hebrew: the icon right of the name (${x(rIcon)} >= ${x(rName) + rName.width})", x(rIcon) >= x(rName) + rName.width)
        assertTrue("Hebrew: the slider left of the name", x(rSlider) + rSlider.width <= x(rName) + 1)
        assertTrue("Hebrew: the state left of the slider (${x(state)} < ${x(rSlider)})", x(state) + state.width <= x(rSlider) + 1)
    }

    /** The slider's arrow keys follow its drawing: Right lowers the value in a right-to-left page, as Web Awesome's does. */
    @Test
    fun aSliderRowsArrowKeysRunFromTheRight() {
        val json = """{"type": "entities", "entities": ["input_number.target"]}"""
        fun slider(card: View) = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.HaRowSlider>().single()
        val right = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
        val ltr = slider(entities(json, target()))
        val from = ltr.value
        ltr.onKeyDown(right.keyCode, right)
        assertTrue("English: Right raises it (${ltr.value} > $from)", ltr.value > from)
        hebrew()
        val rtl = slider(entities(json, target()))
        rtl.onKeyDown(right.keyCode, right)
        assertTrue("Hebrew: Right lowers it (${rtl.value} < $from)", rtl.value < from)
    }

    /** A narrow weather card's forecast opens at its right end, where its first day is, and keeps its place there. */
    @Test
    fun aRightToLeftForecastOpensAtItsFirstDay() {
        hebrew()
        val store = store(EntityState("weather.home", "sunny", mapOf("temperature" to 12.2, "temperature_unit" to "°C", "friendly_name" to "בית"), lastChanged = 0.0))
        var push: ((List<dev.glassworks.engine.vitro.data.ForecastDay>) -> Unit)? = null
        val c = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeForecast = { _, _, onForecast -> push = onForecast; {} },
        ).apply { cardLayout = "grid" }
        val card = dev.glassworks.engine.vitro.cards.WeatherCardView(c, LovelaceParser.parseCard(JSONObject("""{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}""")))
        val day = 86_400_000L
        push!!(List(9) { i ->
            val iso = java.time.Instant.ofEpochMilli(System.currentTimeMillis() + i * day).toString()
            dev.glassworks.engine.vitro.data.ForecastDay(iso, "sunny", 15.0 + i, 8.0, null, null)
        })
        show(card, 300)
        val scroll = all(card).filterIsInstance<dev.glassworks.engine.vitro.ui.PageHorizontalScrollView>().single()
        val max = scroll.getChildAt(0).width - scroll.width
        assertTrue("the forecast overflows ($max px)", max > 0)
        assertEquals("it opens at its right end", max, scroll.scrollX)
        scroll.scrollTo(max - 20, 0)
        scroll.requestLayout()
        repeat(2) { ShadowLooper.idleMainLooper() }
        assertEquals("a layout keeps the reader's place", max - 20, scroll.scrollX)
    }

    /** A row with a secondary line: both lines start on the right, a Latin one ("cover.office_blind") too. */
    @Test
    fun aSecondaryLineStartsOnTheRight() {
        hebrew()
        val json = """{"type": "entities", "entities": [{"entity": "cover.office_blind", "secondary_info": "entity-id"}]}"""
        val card = entities(json, blind())
        val name = text(card, "תריס")
        val secondary = text(card, "cover.office_blind")
        val icon = all(card).filterIsInstance<MdiIconView>().first()
        assertTrue("the icon right of the lines", x(icon) >= x(secondary) + secondary.width)
        val l = secondary.layout
        assertEquals("the Latin line ends at its box's right edge", secondary.width - secondary.compoundPaddingRight, (secondary.compoundPaddingLeft + l.getLineRight(0)).toInt())
        assertEquals("the name reads from the right", Layout.DIR_RIGHT_TO_LEFT, name.layout.getParagraphDirection(0))
        assertEquals("so does the Latin line, as `.secondary` takes the page's direction", Layout.DIR_RIGHT_TO_LEFT, l.getParagraphDirection(0))
    }

    private fun tile(json: String, state: EntityState): View = show(TileCardView(ctx(store(state)), CardConfig("tile", JSONObject(json))), 480)

    @Test fun coverRowButtonsFollowThePageDirection() {
        val json = """{"type":"entities","entities":["cover.office_blind"]}"""
        fun order() = entities(json, blind()).let {
            x(described(it, HaText.ui("ui.card.cover.open_cover"))) < x(described(it, HaText.ui("ui.card.cover.close_cover")))
        }
        assertTrue(order())
        hebrew()
        assertTrue(!order())
    }

    /** The cover's open, stop and close feature: `ha-control-button-group` runs from the right. */
    @Test
    fun aTileCoverFeatureRunsFromTheRight() {
        val json = """{"type": "tile", "entity": "cover.office_blind", "features": [{"type": "cover-open-close"}]}"""
        val ltr = tile(json, blind())
        assertTrue("English: open left of close", x(described(ltr, HaText.ui("ui.card.cover.open_cover"))) < x(described(ltr, HaText.ui("ui.card.cover.close_cover"))))
        hebrew()
        val card = tile(json, blind())
        val open = described(card, HaText.ui("ui.card.cover.open_cover"))
        val close = described(card, HaText.ui("ui.card.cover.close_cover"))
        assertTrue("Hebrew: open right of close (${x(open)} > ${x(close)})", x(open) > x(close))
    }

    @Test
    fun hebrewCoverInAFullThreeSectionGridSnapsTheStopSquareInsideItsSvg() {
        hebrew()
        val json = """{"type":"tile","entity":"cover.office_blind","features":[{"type":"cover-open-close"}],"grid_options":{"columns":"full"}}"""
        val card = TileCardView(ctx(store(blind())), CardConfig("tile", JSONObject(json)))
        val grid = HaGridLayout(activity, 36, 12, 12, stretch = true)
        grid.setPadding(3, 0, 3, 0)
        grid.addView(card, HaGridLayout.LayoutParams(span = 36, fixedHeight = 180, full = true))
        fun stopLeft(origin: Float): Int {
            grid.layoutParams = HaGridLayout.LayoutParams(span = 3).apply { originFraction = origin }
            grid.measure(View.MeasureSpec.makeMeasureSpec(753, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
            grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
            val stop = described(card, HaText.ui("ui.card.cover.stop_cover")) as ViewGroup
            val bounds = Rect()
            grid.offsetDescendantRectToMyCoords(stop.getChildAt(0), bounds)
            return bounds.left - grid.paddingLeft
        }
        // At w498 the 36 tracks occupy 746.7 device px. The 30 px SVG starts at 358.35, the square 8 px inside.
        assertEquals(366, stopLeft(0f))
        // Keep the parent grid's own fraction even when the cell snaps to the next whole pixel.
        assertEquals(367, stopLeft(0.25f))
    }

    @Test
    fun coverButtonsSnapTheirEdgesAndIconsSeparatelyInBothDirections() {
        // The device run's w498 track is 497.8 CSS px. The other three widths have whole device px.
        for (rtl in listOf(false, true)) {
            if (rtl) hebrew()
            checkCoverRow(747, 497.8f, listOf(18, 243, 261, 486, 504, 729), listOf(115, 366, 602))
            checkCoverRow(225, 150f, listOf(18, 69, 87, 138, 156, 208), listOf(28, 106, 167))
            checkCoverRow(486, 324f, listOf(18, 156, 174, 312, 330, 469), listOf(72, 236, 384))
            checkCoverRow(1008, 672f, listOf(18, 330, 348, 660, 678, 991), listOf(159, 497, 819))
        }
    }

    @Test
    @Config(qualifiers = "216dpi")
    fun coverStopSnapsBothEdgesInsideItsSvg() {
        // The middle half of a 27 px viewport runs from 6.75 to 20.25, giving 13 solid px.
        // A tile starts at its outer edge. Its 12 px inset less the border overhang is 15.85 device px.
        checkCoverRow(437, 324f, listOf(16, 140, 156, 281, 297, 422), listOf(65, 212, 346), stopSize = 13)
    }

    @Test
    @Config(qualifiers = "216dpi")
    fun coverRowUsesTheFinalContainerPosition() {
        // The tile content shifts right by one, while the feature's own left edge still rounds to 16.
        checkCoverRow(438, 324f, listOf(16, 141, 157, 281, 298, 422), listOf(65, 213, 346), origin = 0.4f, stopSize = 13)
    }

    @Test
    fun coverStopStartsInsideTheCenteredSvgViewport() {
        fun check(inline: Boolean, height: Int, top: Int) {
            val json = JSONObject("""{"type":"tile","entity":"cover.office_blind","features":[{"type":"cover-open-close"}]}""")
            if (inline) json.put("features_position", "inline")
            val card = TileCardView(ctx(store(blind())), CardConfig("tile", json))
            card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val stop = described(card, HaText.ui("ui.card.cover.stop_cover")) as ViewGroup
            assertEquals(height, stop.height)
            assertEquals("stop top in a $height px button", top, stop.getChildAt(0).top)
        }
        // Center the 30 px SVG, then add its snapped 8 px inset.
        check(inline = false, height = 63, top = 24)
        check(inline = true, height = 54, top = 20)
    }

    @Test
    fun verticalCoverPaintsTheFirstButtonFromItsSnappedLeftEdge() {
        val json = """{"type":"tile","vertical":true,"entity":"cover.office_blind","features":[{"type":"cover-open-close"}]}"""
        val card = TileCardView(ctx(store(blind())), CardConfig("tile", JSONObject(json)))
        card.layoutParams = HaGridLayout.LayoutParams(span = 12).apply { exactWidthCss = 324f; originFraction = -0.25f }
        card.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(375, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val open = described(card, HaText.ui("ui.card.cover.open_cover"))
        val box = Rect(0, 0, open.width, open.height)
        card.offsetDescendantRectToMyCoords(open, box)
        // 12 CSS px at hdpi, less the 0.5 px border overhang and 0.25 px origin shift, gives 17.25.
        assertEquals(17, box.left)
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bitmap))
        val y = box.centerY()
        val fill = bitmap.getPixel(20, y)
        assertTrue("button fill differs from the tile", fill != bitmap.getPixel(16, y))
        assertEquals("the row must not clip the button at x=17", fill, bitmap.getPixel(17, y))
    }

    @Test
    fun coverWithoutStopSplitsTheTrackFromItsFractionalOrigin() {
        hebrew()
        checkCoverRow(747, 497.8f, listOf(17, 364, 382, 729), listOf(176, 541), stop = false, origin = -0.25f)
    }

    private fun checkCoverRow(
        widthPx: Int, track: Float, edges: List<Int>, icons: List<Int>, stop: Boolean = true, origin: Float = 0f,
        stopSize: Int = 15,
    ) {
        val json = """{"type":"tile","entity":"cover.office_blind","features":[{"type":"cover-open-close"}]}"""
        val card = TileCardView(ctx(store(blind(if (stop) 15 else 3))), CardConfig("tile", JSONObject(json)))
        card.layoutParams = HaGridLayout.LayoutParams(span = 12).apply { exactWidthCss = track; originFraction = origin }
        card.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, widthPx, 180)
        fun left(v: View): Int = Rect().also { card.offsetDescendantRectToMyCoords(v, it) }.left
        val actions = if (stop) listOf("open", "stop", "close") else listOf("open", "close")
        val leftToRight = if (HaLocale.current.language == "he") actions.reversed() else actions
        val buttons = leftToRight.map {
            described(card, HaText.ui("ui.card.cover.${it}_cover")) as ViewGroup
        }
        assertEquals("button edges at $track", edges, buttons.flatMap { listOf(left(it), left(it) + it.width) })
        if (stop) {
            val square = buttons[1].getChildAt(0)
            assertEquals("stop width", stopSize, square.width)
            assertEquals("stop height", stopSize, square.height)
        }
        assertEquals("icon origins at $track", icons, buttons.map { left(it.getChildAt(0)) })
    }

    /** The toggle feature: ha-control-switch's off half on the right, on on the left (`:dir(rtl)`). */
    @Test
    fun aTileToggleRunsFromTheRight() {
        hebrew()
        val json = """{"type": "tile", "entity": "input_boolean.vacation", "features": [{"type": "toggle"}]}"""
        val onCard = tile(json, EntityState("input_boolean.vacation", "on", mapOf("friendly_name" to "חופשה"), lastChanged = 0.0))
        val onBar = (all(onCard).single { it.tag == "tile-feature:toggle" } as ViewGroup).getChildAt(0) as ViewGroup
        val onKnob = onBar.getChildAt(0)
        assertEquals("Hebrew: checked knob sits on the left half", x(onBar), x(onKnob))

        val offCard = tile(json, EntityState("input_boolean.vacation", "off", mapOf("friendly_name" to "חופשה"), lastChanged = 0.0))
        val offBar = (all(offCard).single { it.tag == "tile-feature:toggle" } as ViewGroup).getChildAt(0) as ViewGroup
        val offKnob = offBar.getChildAt(0)
        assertTrue("Hebrew: unchecked knob sits right of checked knob (${x(offKnob)} > ${x(onKnob)})", x(offKnob) > x(onKnob))
    }

    /** The target temperature's value takes the page's paragraph ([PageParagraph]): "21.0 °C" reads "C° 21.0" there. */
    @Test
    fun aFeatureValueTakesThePageParagraph() {
        val json = """{"type": "tile", "entity": "climate.hall", "features": [{"type": "target-temperature", "style": "buttons"}]}"""
        val heat = EntityState(
            "climate.hall", "heat",
            mapOf("friendly_name" to "תרמוסטט", "hvac_modes" to listOf("off", "heat"), "min_temp" to 7, "max_temp" to 30,
                "target_temp_step" to 0.5, "temperature" to 21, "current_temperature" to 19.5, "supported_features" to 385),
            lastChanged = 0.0,
        )
        fun value(card: View) = all(card).filterIsInstance<TextView>().first { it.text.toString().startsWith("21") }
        assertEquals("English: left to right", Layout.DIR_LEFT_TO_RIGHT, value(tile(json, heat)).layout.getParagraphDirection(0))
        hebrew()
        val v = value(tile(json, heat))
        assertEquals("Hebrew: right to left", Layout.DIR_RIGHT_TO_LEFT, v.layout.getParagraphDirection(0))
        assertTrue("the text itself is unchanged", v.text.toString().startsWith("21"))
    }

    /**
     * A heading's badges take the page's paragraph (#3027): HA's `hui-entity-heading-badge` and
     * `hui-button-heading-badge` set no `direction`, so a badge's "21.4 °C" reads "C° 21.4" on a Hebrew page, as the
     * tile feature's value does. The title already does ([CutNameText]).
     */
    @Test
    fun aHeadingBadgeTakesThePageParagraph() {
        val json = """{"type": "heading", "heading": "Living Room", "badges": [{"type": "entity", "entity": "sensor.hall_temperature"},
            {"type": "button", "text": "All off", "icon": "mdi:power"}]}"""
        val temp = EntityState("sensor.hall_temperature", "21.4", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C",
            "device_class" to "temperature", "state_class" to "measurement"), lastChanged = 0.0)
        fun card() = show(dev.glassworks.engine.vitro.cards.HeadingCardView(ctx(store(temp)), CardConfig("heading", JSONObject(json))), 480)
        fun line(card: View, start: String) = all(card).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f').startsWith(start) }
        fun dir(card: View, start: String) = line(card, start).layout.getParagraphDirection(0)
        val ltr = card()
        assertEquals("English: the state left to right", Layout.DIR_LEFT_TO_RIGHT, dir(ltr, "21.4"))
        assertEquals("English: the button left to right", Layout.DIR_LEFT_TO_RIGHT, dir(ltr, "All off"))
        hebrew()
        val rtl = card()
        assertEquals("Hebrew: the state right to left", Layout.DIR_RIGHT_TO_LEFT, dir(rtl, "21.4"))
        assertEquals("Hebrew: the button right to left", Layout.DIR_RIGHT_TO_LEFT, dir(rtl, "All off"))
        assertEquals("the title, as before", Layout.DIR_RIGHT_TO_LEFT, dir(rtl, "Living Room"))
        assertTrue("the text itself is unchanged", line(rtl, "21.4").text.toString().startsWith("21.4"))
    }

    /** A heading badge is a flex row: its icon at the inline start, on the right of its text on a Hebrew page (#3027). */
    @Test
    fun aHeadingBadgeRunsFromTheRight() {
        val json = """{"type": "heading", "heading": "Living Room", "badges": [{"type": "entity", "entity": "sensor.hall_temperature"},
            {"type": "button", "text": "All off", "icon": "mdi:power"}]}"""
        val temp = EntityState("sensor.hall_temperature", "21.4", mapOf("friendly_name" to "Hall", "unit_of_measurement" to "°C",
            "device_class" to "temperature", "state_class" to "measurement"), lastChanged = 0.0)
        fun card() = show(dev.glassworks.engine.vitro.cards.HeadingCardView(ctx(store(temp)), CardConfig("heading", JSONObject(json))), 480)
        fun line(card: View, start: String) = all(card).filterIsInstance<TextView>().first { it.text.toString().trim('\u200e', '\u200f').startsWith(start) }
        fun icon(text: View) = all(text.parent as View).filterIsInstance<MdiIconView>().single()
        val ltr = card()
        for (s in listOf("21.4", "All off")) assertTrue("English: $s's icon on its left", x(icon(line(ltr, s))) < x(line(ltr, s)))
        hebrew()
        val rtl = card()
        for (s in listOf("21.4", "All off")) {
            val t = line(rtl, s)
            assertTrue("Hebrew: $s's icon on its right (${x(icon(t))} > ${x(t)})", x(icon(t)) > x(t))
        }
    }

    private fun header(widthPx: Int): Pair<TextView, MdiIconView> {
        val row = cardHeader(ctx(store()), "Kitchen temperature history") {}
        show(row, widthPx)
        return row.title to all(row).filterIsInstance<MdiIconView>().single()
    }

    /** The history and logbook header: a wrapped Latin title takes the page's direction, and the link points to its end. */
    @Test
    fun theCardHeaderTakesThePageDirection() {
        val (title, chevron) = header(240)
        assertTrue("English: the title wraps", title.lineCount > 1)
        assertEquals("English: its lines start on the left", 0f, title.layout.getLineLeft(1))
        assertTrue("English: a right chevron", chevron.icon.endsWith("chevron-right"))
        hebrew()
        val (rTitle, rChevron) = header(240)
        assertEquals("Hebrew: a right-to-left paragraph", Layout.DIR_RIGHT_TO_LEFT, rTitle.layout.getParagraphDirection(0))
        assertEquals("Hebrew: its lines end on the right", rTitle.layout.width.toFloat(), rTitle.layout.getLineRight(1))
        assertTrue("Hebrew: a left chevron", rChevron.icon.endsWith("chevron-left"))
        assertTrue("Hebrew: the chevron left of the title", x(rChevron) + rChevron.width <= x(rTitle) + 1)
    }

    /** `layout: center`: CSS centers the heading either way, so mirroring mustn't move it by the rounding (401 - 100) / 2. */
    @Test
    fun aCenteredViewHeaderStaysCentered() {
        hebrew()
        // A heading shows while its card does (`.heading:has(> *[hidden])`).
        val heading = FrameLayout(activity).apply { addView(View(activity).apply { minimumHeight = 40 }) }
        val header = ViewHeaderLayout(activity, heading, null, center = true, row = false, badgesTop = false, gapV = 0, gapH = 0, headingMax = 100)
        show(header, 401)
        assertEquals((401 - 100) / 2, heading.left)
    }
}
