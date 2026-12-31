/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.ButtonGroup
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A panel view's card is as tall as the view, as `ha-card { height: 100% }` is in hui-panel-view (#3904). What's inside goes
 * where each card's own styles put it. The device run of 2026-12-24 drew HA 2026.12's page for all of these.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelFillTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp")))
        putLocal(EntityState("sensor.a", "21.5", mapOf("friendly_name" to "Room", "unit_of_measurement" to "°C")))
        putLocal(EntityState("fan.a", "on", mapOf("friendly_name" to "Fan", "supported_features" to 1, "percentage" to 20, "percentage_step" to 10)))
        putLocal(EntityState("climate.a", "heat", mapOf("friendly_name" to "Heat", "temperature" to 20, "current_temperature" to 19, "min_temp" to 7, "max_temp" to 35, "hvac_modes" to listOf("heat", "off"), "supported_features" to 1)))
        putLocal(EntityState("media_player.a", "playing", mapOf("friendly_name" to "Speaker", "supported_features" to 16385, "media_title" to "Song")))
    }

    /** What taps asked for: More Info of an entity, or a service. */
    private val asked = ArrayList<String>()

    private fun panel(card: String, height: Int? = null, version: String? = null, check: (PanelScrollView) -> Unit) {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), store, 0xFF000000.toInt()).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(
                    haConfig = { JSONObject().put("version", version) },
                    accessToken = { FakeHaServer.TOKEN }, openMoreInfo = { asked += "more $it" },
                    callService = { domain, service, _, _ -> asked += "$domain.$service" },
                )
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"type":"panel","cards":[$card]}]}""")), null)
            }
            activity.get().setContentView(view) // attached, so that a tap's click runs
            ShadowLooper.idleMainLooper()
            val display = view.resources.displayMetrics
            val room = height ?: display.heightPixels
            view.measure(MeasureSpec.makeMeasureSpec(display.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY))
            view.layout(0, 0, display.widthPixels, room)
            check(ParityViews.all(view).filterIsInstance<PanelScrollView>().single())
        }
    }

    private fun cards(scroll: PanelScrollView) = ParityViews.all(scroll).filterIsInstance<CardSurface>().toList()

    private fun PanelScrollView.at(v: View) = Rect(0, 0, v.width, v.height).also { offsetDescendantRectToMyCoords(v, it) }
    private fun PanelScrollView.text(t: String) = at(ParityViews.all(this).filterIsInstance<TextView>().first { it.visibility == View.VISIBLE && it.text.toString() == t })

    @Test
    fun panelHeightReachesTheVisibleShoppingListAndSectionButton() {
        store.putLocal(EntityState("todo.shopping", "0", emptyMap()))
        val button = """{"type":"custom:button-card","entity":"light.a","section_mode":true,"show_icon":false}"""
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            for (card in listOf("""{"type":"shopping-list","entity":"todo.shopping"}""", button)) {
                panel(card) { scroll ->
                    assertEquals("$card at $dpi dpi", scroll.height, cards(scroll).first().height)
                }
            }
            panel(button.replace("true", "false")) { scroll ->
                assertTrue(cards(scroll).first().height < scroll.height)
            }
        }
    }

    @Test
    fun shoppingListKeepsThePanelHeightBelowAMultipleCardWarning() {
        store.putLocal(EntityState("todo.shopping", "0", emptyMap()))
        val pair = """{"type":"shopping-list","entity":"todo.shopping"},{"type":"tile","entity":"light.a"}"""
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            panel(pair) { scroll ->
                val list = scroll.at(cards(scroll).first())
                assertTrue(list.top > 0)
                assertEquals(scroll.height, list.height())
                assertEquals(scroll.height + list.top, scroll.getChildAt(0).height)
            }
        }
    }

    @Test
    fun onlyTheNewAlertSurfaceFillsThePanel() {
        store.putLocal(EntityState("binary_sensor.door", "on", emptyMap()))
        val card = """{"type":"alert","entity":"binary_sensor.door"}"""
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            for (cardsJson in listOf(card, """$card,{"type":"tile","entity":"light.a"}""")) {
                for (version in listOf("2026.12.4", "2027.1.0b0")) panel(cardsJson, version = version) { scroll ->
                    val alert = cards(scroll).single() as AlertCardView
                    if (version == "2026.12.4") assertEquals(56.0, alert.cardBoxHeight * 160.0 / dpi, 1.0)
                    else {
                        assertEquals(scroll.height, alert.cardBoxHeight)
                        assertEquals(scroll.height + scroll.at(alert).top, scroll.getChildAt(0).height)
                    }
                }
            }
        }
    }

    @Test
    fun theCardIsAsTallAsTheView() {
        for (card in listOf(
            """{"type":"entities","entities":["light.a"]}""", """{"type":"glance","entities":["light.a"]}""", """{"type":"markdown","content":"Hi"}""",
            """{"type":"entity","entity":"sensor.a"}""", """{"type":"button","entity":"light.a","icon_height":"60px"}""", """{"type":"light","entity":"light.a"}""",
            """{"type":"tile","entity":"light.a"}""", """{"type":"thermostat","entity":"climate.a"}""", """{"type":"gauge","entity":"sensor.a"}""",
            """{"type":"media-control","entity":"media_player.a"}""", """{"type":"clock"}""", """{"type":"date"}""", """{"type":"energy-sankey"}""", """{"type":"power-sankey"}""",
            """{"type":"entity-filter","entities":["light.a"],"conditions":[{"condition":"state","state":"on"}]}""",
            """{"type":"conditional","conditions":[],"card":{"type":"entities","entities":["light.a"]}}""",
            """{"type":"custom:auto-entities","card":{"type":"entities"},"entities":["light.a"]}""", """{"type":"custom:auto-entities","card":{"type":"glance"},"entities":["light.a"]}""",
            """{"type":"custom:mushroom-template-card","primary":"Hi"}""", """{"type":"custom:mushroom-light-card","entity":"light.a","fill_container":true}""",
        )) panel(card) { scroll -> assertEquals(card, 480, cards(scroll).last().height) }
    }

    @Test
    fun aCardLongerThanTheViewScrolls() = panel("""{"type":"entities","entities":[${List(20) { "\"light.a\"" }.joinToString()}]}""") { scroll ->
        assertEquals(20 * 40 + 19 * 8 + 32, cards(scroll).single().height)
        assertTrue(scroll.canScrollVertically(1))
    }

    @Test
    fun cardsSideBySideAreEachAsTallAsTheView() {
        val two = """{"type":"entities","entities":["light.a"]},{"type":"thermostat","entity":"climate.a"}"""
        panel("""{"type":"horizontal-stack","cards":[$two]}""") { scroll -> assertEquals(listOf(480, 480), cards(scroll).map { it.height }) }
        panel("""{"type":"grid","columns":2,"square":false,"cards":[$two]}""") { scroll -> assertEquals(listOf(480, 480), cards(scroll).map { it.height }) }
    }

    @Test
    fun aVerticalStacksCardsAndCardsWithoutAFullHeightKeepTheirOwn() {
        panel("""{"type":"vertical-stack","cards":[{"type":"entities","entities":["light.a"]}]}""") { scroll -> assertEquals("a row, 16 px around it and the border it has in a stack", 40 + 32 + 2, cards(scroll).single().height) }
        panel("""{"type":"custom:mushroom-light-card","entity":"light.a"}""") { scroll -> assertTrue("`height: auto` without fill_container", cards(scroll).single().height in 1 until 100) }
        panel("""{"type":"custom:stack-in-card","cards":[{"type":"entities","entities":["light.a"]}]}""") { scroll -> assertTrue(cards(scroll).all { it.height < 480 }) }
    }

    @Test
    fun whatsInsideGoesWhereTheCardsOwnStylesPutIt() {
        panel("""{"type":"entities","title":"Rooms","entities":["light.a"]}""") { scroll ->
            assertTrue("rows stay at the top", scroll.at(ParityViews.all(scroll).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>().single()).bottom < 140)
        }
        panel("""{"type":"heading","heading":"Rooms"}""") { assertTrue("a heading sits at the bottom", it.text("Rooms").bottom > 460) }
        panel("""{"type":"custom:mushroom-template-card","primary":"Hi"}""") { assertEquals("centered", 240, it.text("Hi").centerY(), 2) }
        panel("""{"type":"tile","entity":"fan.a","features":[{"type":"fan-speed"}]}""") { assertEquals("centered over its feature", (480 - 54) / 2, it.text("Fan").bottom, 6) }
        panel("""{"type":"media-control","entity":"media_player.a"}""") { scroll ->
            assertTrue("the name at the top", scroll.text("Speaker").top < 40)
            val lowest = ParityViews.all(scroll).filterIsInstance<MdiIconView>().filter { it.visibility == View.VISIBLE && it.height > 0 }.maxOf { scroll.at(it).bottom }
            assertTrue("its buttons at the bottom: $lowest", lowest > 440)
        }
    }

    /**
     * The room a filled card has under its content belongs to the card where HA's `ha-card` or its tile's background takes the
     * action (tile, button, entity, gauge), and to nothing where only a part of the card does (the light's bulb, rows).
     */
    @Test
    fun aTapOnTheEmptyPartIsTheCards() {
        fun tapped(card: String): List<String> {
            asked.clear()
            panel(card) { scroll ->
                val at = android.os.SystemClock.uptimeMillis()
                for ((k, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).withIndex()) {
                    MotionEvent.obtain(at, at + 40 * k, action, 30f, 470f, 0).also(scroll::dispatchTouchEvent).recycle()
                    ShadowLooper.idleMainLooper()
                }
                ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
            }
            return asked.toList()
        }
        assertEquals(listOf("more light.a"), tapped("""{"type":"tile","entity":"light.a"}"""))
        assertEquals(listOf("more sensor.a"), tapped("""{"type":"entity","entity":"sensor.a"}"""))
        assertEquals(listOf("more sensor.a"), tapped("""{"type":"gauge","entity":"sensor.a"}"""))
        assertEquals("a button's tap toggles", 1, tapped("""{"type":"button","entity":"light.a","icon_height":"60px"}""").size)
        assertEquals("only the bulb takes one", emptyList<String>(), tapped("""{"type":"light","entity":"light.a"}"""))
        assertEquals("only the rows do", emptyList<String>(), tapped("""{"type":"entities","entities":["light.a"]}"""))
    }

    /** A narrow tile's button that runs past it takes its tap in the gap (TileRowSpillTest) in a row that fills the view too. */
    @Test
    fun aTapPastATileInAFilledRowIsItsButtons() {
        store.putLocal(EntityState("lock.front", "locked", emptyMap()))
        val lock = """{"type":"tile","entity":"lock.front","features_position":"inline","features":[{"type":"lock-commands"}]}"""
        val row = (listOf(lock) + List(11) { """{"type":"tile","entity":"light.a"}""" }).joinToString()
        panel("""{"type":"horizontal-stack","cards":[$row]}""") { scroll ->
            fun tiles() = cards(scroll).map { scroll.at(it) }
            fun unlock() = scroll.at(ParityViews.all(scroll).filterIsInstance<ButtonGroup>().single().getChildAt(1))
            assertEquals("the row fills the view", List(12) { scroll.height }, cards(scroll).map { it.height })
            for (tap in 0..2) {
                ShadowLooper.idleMainLooper()
                val (x, y) = tiles()[0].right + 2 to unlock().centerY()
                assertTrue("in the gap: $x, $y, ${unlock()}, ${tiles()[0]}", unlock().contains(x, y) && tiles().none { it.contains(x, y) })
                asked.clear()
                val at = android.os.SystemClock.uptimeMillis()
                for ((k, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP).withIndex()) {
                    MotionEvent.obtain(at, at + 40 * k, action, x + 0.5f, y + 0.5f, 0).also(scroll::dispatchTouchEvent).recycle()
                    ShadowLooper.idleMainLooper()
                }
                ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                assertEquals(listOf("lock.unlock"), asked)
            }
        }
    }

    /** A height card_mod sets counts only with `!important`: without it the card's own `height: 100%` wins (card-mod's style comes first). */
    @Test
    fun aCardModHeightCountsOnlyWhenItsImportant() {
        fun card(height: String) = """{"type":"entities","entities":["light.a"],"card_mod":{"style":"ha-card { height: $height; }"}}"""
        panel(card("260px !important")) { assertEquals(260, cards(it).single().height) }
        panel(card("260px")) { assertEquals(480, cards(it).single().height) }
    }

    /** The row at the end of a card lower than its content is cut there, not squeezed into what's left (`panel-entities-height`). */
    /** HA's stacks have no `ha-card` for a rule to match: neither its height, nor its margin or variables, changes anything (#4281). */
    @Test
    fun aRuleForHaCardDoesNothingOnAStack() {
        for (stack in listOf(""""type":"horizontal-stack"""", """"type":"grid","columns":2,"square":false""")) {
            fun height(css: String): Int {
                var h = 0
                panel("""{$stack,"card_mod":{"style":"$css"},"cards":[{"type":"entities","entities":["light.a"]},{"type":"entities","entities":["light.a"]}]}""") { h = cards(it).first().height }
                return h
            }
            for (css in listOf("ha-card { height: 200px !important; }", ":host ha-card, ha-card.x { height: 200px !important; margin: 40px; }")) assertEquals("$stack $css", 480, height(css))
            if ("horizontal" in stack) assertEquals("`:host` is the stack", 200, height("ha-card { height: 90px !important; } :host { height: 200px !important; }"))
        }
        val css = "ha-card { --ha-card-border-radius: 1px; margin: 9px; } :host, ha-card { --vertical-stack-card-gap: 40px; }"
        fun mod(type: String) = ThemeResolver.cardStyleForLayout(JSONObject().put("type", type).put("card_mod", JSONObject().put("style", css)), emptyMap())
        assertEquals(setOf("vertical-stack-card-gap"), mod("vertical-stack").customProperties.keys)
        assertEquals(setOf("ha-card-border-radius", "vertical-stack-card-gap"), mod("entities").customProperties.keys)
    }

    /** The same inside `@media`: the block's own `ha-card` rule finds nothing on a stack, its `:host` one is the stack's. */
    @Test
    fun aRuleForHaCardInAMediaQueryDoesNothingOnAStackEither() {
        val two = """[{"type":"entities","entities":["light.a"]},{"type":"entities","entities":["light.a"]}]"""
        fun height(css: String): Int {
            var h = 0
            panel("""{"type":"horizontal-stack","card_mod":{"style":"$css"},"cards":$two}""") { h = cards(it).first().height }
            return h
        }
        val holds = "@media (min-width: 1px)"
        val not = "@media (max-width: 1px)"
        assertEquals(480, height("$holds { ha-card { height: 90px !important; } }"))
        assertEquals(200, height("$holds { :host { height: 200px !important; } }"))
        assertEquals(200, height("$holds { ha-card { height: 90px !important; } :host { height: 200px !important; } }"))
        assertEquals(200, height("$holds { :host { height: 200px !important; } ha-card { height: 90px !important; } }"))
        assertEquals(200, height("$holds { @media (min-height: 1px), (orientation: portrait) { :host, ha-card { height: 200px !important; } ha-card { height: 90px !important; } } }"))
        assertEquals(480, height("$not { ha-card { height: 90px !important; } :host { height: 200px !important; } }"))
        assertEquals(200, height("$not { :host { height: 90px !important; } } ha-card { height: 70px !important; } :host { height: 200px !important; }"))
        panel("""{"type":"entities","entities":["light.a"],"card_mod":{"style":"$holds { ha-card { height: 200px !important; } }"}}""") { assertEquals("a card with one", 200, cards(it).single().height) }
    }

    @Test
    fun aLowCardCutsItsRowsAndKeepsTheirHeight() {
        val five = List(5) { "\"light.a\"" }.joinToString()
        panel("""{"type":"entities","entities":[$five],"card_mod":{"style":"ha-card { height: 130px !important; }"}}""") { scroll ->
            assertEquals(130, cards(scroll).single().height)
            val rows = ParityViews.all(scroll).filterIsInstance<dev.glassworks.engine.vitro.cards.EntityRowView>().toList()
            assertEquals(List(5) { 40 }, rows.map { it.height })
            assertEquals(List(5) { 16 + it * 48 }, rows.map { scroll.at(it).top })
        }
    }

    /** What's drawn of such a row: down to the card's edge, over the 16 px of padding under the rows, and nothing past it (`entities-section-low`). */
    @Test
    fun aCutRowIsDrawnToTheCardsEdge() {
        val five = List(5) { "\"light.a\"" }.joinToString()
        // The third row is 112 to 152 px down, its icon and name around 132: the card ends in the middle of them.
        panel("""{"type":"entities","entities":[$five],"card_mod":{"style":"ha-card { height: 136px !important; }"}}""") { scroll ->
            val card = cards(scroll).single()
            assertEquals(136, card.height)
            val page = android.graphics.Bitmap.createBitmap(960, 480, android.graphics.Bitmap.Config.ARGB_8888)
            scroll.draw(android.graphics.Canvas(page))
            fun ink(rows: IntRange) = rows.count { y -> (17 until 900).any { x -> page.getPixel(x, y) != page.getPixel(8, y) } }
            assertEquals("rows of the icon and the name over the padding", 12, ink(122..133))
            assertEquals("none under the card", 0, ink(136..200))
        }
    }

    /** The card is asked for its own height before the view's: that measures the card and the row that changed twice, and the other rows not at all. */
    @Test
    fun aRowThatChangesHasNoOtherMeasuredAgain() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            class Row(var css: Int) : View(activity.get()) {
                var measures = 0
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    measures++
                    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), css)
                }
            }
            val rows = List(5) { Row(40) }
            val card = LinearLayout(activity.get()).apply { orientation = LinearLayout.VERTICAL }
            for (row in rows) card.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            val scroll = PanelScrollView(activity.get()).apply { fill(true) }
            scroll.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            fun measure() {
                scroll.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                scroll.layout(0, 0, 960, 480)
            }
            measure()
            assertEquals(480, card.measuredHeight)
            rows.forEach { it.measures = 0 }
            scroll.requestLayout()
            measure()
            assertEquals("nothing changed in the card", listOf(0, 0, 0, 0, 0), rows.map { it.measures })
            rows[2].requestLayout()
            measure()
            assertEquals("a new text in a row: only that one, for each of the two", listOf(0, 0, 2, 0, 0), rows.map { it.measures })
            rows.forEach { it.measures = 0 }
            rows[2].css = 60
            rows[2].requestLayout()
            measure()
            assertEquals("a taller row moves the ones under it, which measure once", listOf(0, 0, 2, 1, 1), rows.map { it.measures })
            // Longer than the view now, and measured once from the next change on.
            rows[0].css = 400
            rows[0].requestLayout()
            measure()
            assertEquals(400 + 40 + 60 + 80, card.measuredHeight)
            rows.forEach { it.measures = 0 }
            rows[2].requestLayout()
            measure()
            assertEquals(listOf(0, 0, 1, 0, 0), rows.map { it.measures })
        }
    }

    /** `height: 100%` is without the margin, on the page and here: the card keeps the view's height, and the page scrolls by the margin. */
    @Test
    fun aCardsMarginComesOnTop() = panel("""{"type":"entities","entities":["light.a"],"card_mod":{"style":"ha-card { margin: 24px; }"}}""") { scroll ->
        assertEquals(960 - 48 to 480, cards(scroll).single().let { it.width to it.height })
        assertEquals(24, scroll.at(cards(scroll).single()).top)
        assertTrue(scroll.canScrollVertically(1))
    }

    /**
     * The view changes its size (the header shows, a keyboard, a sidebar): the card follows, also narrower alone, where its text takes
     * more lines and makes it taller than the view, and back.
     */
    @Test
    fun theCardFollowsTheViewsSize() {
        val text = List(60) { "word" }.joinToString(" ")
        panel("""{"type":"markdown","content":"$text"}""") { scroll ->
            fun at(w: Int, h: Int): Pair<Int, Int> {
                scroll.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                scroll.layout(0, 0, w, h)
                return cards(scroll).single().let { it.width to it.height }
            }
            assertEquals(960 to 300, at(960, 300))
            assertEquals(960 to 420, at(960, 420))
            assertEquals(480 to 420, at(480, 420))
            val narrow = at(100, 420)
            assertTrue("taller than the view: $narrow", narrow.first == 100 && narrow.second > 420)
            assertEquals(960 to 420, at(960, 420))
        }
    }

    /** A weather card from 235 px up is drawn larger. Being asked for its own height first doesn't build it small and large again each time. */
    @Test
    fun aWeatherCardKeepsItsSizeThroughAChange() {
        val days = List(3) { mapOf("datetime" to "2026-12-2${it + 4}T12:00:00+00:00", "temperature" to 10 + it, "templow" to it, "condition" to "sunny") }
        fun weather(temperature: Double) =
            store.putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to temperature, "temperature_unit" to "°C", "forecast" to days)))
        weather(4.5)
        panel("""{"type":"weather-forecast","entity":"weather.home","show_forecast":true}""") { scroll ->
            val card = cards(scroll).single()
            assertEquals(480, card.height)
            fun icons() = ParityViews.all(card).filterIsInstance<WeatherIconView>().toList()
            val before = icons()
            assertTrue("the large icon, 64 px, and the forecast's: ${before.map { it.width }}", before.size == 4 && before.maxOf { it.width } == 64)
            card.requestLayout()
            scroll.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            assertTrue("the forecast isn't built again", icons().zip(before).all { (a, b) -> a === b })
            // Lower than 235 px it's small, and tall again after.
            for ((height, icon) in listOf(200 to 48, 480 to 64)) {
                scroll.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                scroll.layout(0, 0, 960, height)
                assertEquals("$height px", icon, icons().maxOf { it.width })
            }
        }
    }

    /** Hidden by its conditions, then shown, hidden and shown again: it fills the view each time (#3834 builds such a card later). */
    @Test
    fun aCardShownByItsConditionsFillsTheView() {
        fun door(state: String) = store.putLocal(EntityState("binary_sensor.door", state, emptyMap()))
        val rule = """"visibility":[{"condition":"state","entity":"binary_sensor.door","state":"on"}]"""
        for (card in listOf(
            """{"type":"entities","entities":["light.a"],$rule}""",
            """{"type":"horizontal-stack","cards":[{"type":"entities","entities":["light.a"],$rule}]}""",
            """{"type":"conditional","conditions":[{"condition":"state","entity":"binary_sensor.door","state":"on"}],"card":{"type":"entities","entities":["light.a"]}}""",
        )) {
            door("off")
            panel(card) { scroll ->
                fun shown(): List<Int> {
                    ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
                    val root = scroll.rootView
                    root.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                    root.layout(0, 0, 960, 480)
                    return cards(scroll).filter { it.isShown }.map { it.height }
                }
                assertEquals("hidden: $card", emptyList<Int>(), shown())
                repeat(2) {
                    door("on")
                    assertEquals("shown: $card", listOf(scroll.height), shown())
                    door("off")
                    assertEquals("hidden again: $card", emptyList<Int>(), shown())
                }
            }
        }
    }

    /** `--view-container-inset-bottom` is padding of the view's container: the card ends above it, and nothing scrolls. */
    @Test
    fun theCardEndsAboveTheBottomInset() = panel("""{"type":"entities","entities":["light.a"]}""") { scroll ->
        scroll.applyBottomInset(40)
        scroll.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
        scroll.layout(0, 0, 960, 480)
        assertEquals(440, cards(scroll).single().height)
        assertFalse(scroll.canScrollVertically(1))
    }

    private fun assertEquals(what: String, want: Int, got: Int, within: Int) = assertTrue("$what: $got, not $want", kotlin.math.abs(want - got) <= within)
}
