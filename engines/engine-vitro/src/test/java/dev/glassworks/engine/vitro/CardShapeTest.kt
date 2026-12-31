/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GaugeCanvasView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.CssBackground
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.CardShape
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.drawnBorderPx
import dev.glassworks.engine.vitro.ui.withCardShape
import dev.glassworks.engine.vitro.ui.withoutCardSurface
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Assert.assertTrue
import java.io.File
import java.time.Duration
import kotlin.math.floor
import kotlin.math.roundToInt

/** The `--ha-card-*` variables a card_mod sets on a card or round it (ha-card.ts, [CardShape]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w480dp-h800dp-mdpi")
class CardShapeTest {
    private lateinit var activity: Activity
    private val store = EntityStore()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        store.putLocal(EntityState("sensor.a", "5", mapOf("friendly_name" to "A")))
    }

    private fun idle() = repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun tile(css: String, more: String = "") = """{"type": "tile", "entity": "sensor.a"$more, "card_mod": {"style": "$css"}}"""

    private fun show(vararg cards: String, type: String = "masonry"): List<CardSurface> {
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "$type", "cards": [${cards.joinToString()}]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        return all(vv).filterIsInstance<CardSurface>()
    }

    private val CardSurface.fill get() = (background as? GradientDrawable)?.color?.defaultColor
    private val CardSurface.corner get() = (background as GradientDrawable).cornerRadius
    private val page: ResolvedTheme = ThemeResolver.resolve(ThemeCatalog())
    private fun shape(name: String, value: String) = page.withCardShape(mapOf(name to value))

    @Test fun aCardsOwnVariablesShapeIt() {
        val card = show(tile("ha-card { --ha-card-background: #223344; --ha-card-border-radius: 28px; --ha-card-border-width: 4px; }")).single()
        assertEquals(0xFF223344.toInt(), card.fill)
        assertEquals(28f, card.corner)
        assertEquals(4, card.drawnBorderSides[0])
        assertEquals("a tile's container runs out by the variable", 4f, card.cardTheme.cardBorderWidthDp)
    }

    @Test fun aCardsFallbackColorsLeaveExplicitSurfaceVariablesAlone() {
        val colors = mapOf("card-background-color" to "lime", "divider-color" to "cyan")
        fun check(base: ResolvedTheme, fill: Int, border: Int) {
            val card = base.withCardShape(colors)
            assertEquals(fill, card.cardBackgroundColor)
            assertEquals(border, card.cardBorderColor)
        }
        val explicit = mapOf(CardShape.BACKGROUND to "red", CardShape.COLOR to "blue")
        check(page, Color.GREEN, Color.CYAN)
        check(page.withCardShape(explicit), Color.RED, Color.BLUE)
        check(ThemeResolver.resolve(ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(explicit)))), Color.RED, Color.BLUE)
        val reset = explicit.mapValues { "initial" }
        check(page.withCardShape(explicit).withCardShape(reset), Color.GREEN, Color.CYAN)
    }

    @Test fun thePhotoOverlayStaysClearWithALocalFill() {
        val overlay = page.withoutCardSurface().withCardShape(mapOf("card-background-color" to "red", "divider-color" to "blue"))
        assertEquals(Color.TRANSPARENT, overlay.cardBackgroundColor)
        assertEquals(Color.TRANSPARENT, overlay.cardBorderColor)
    }

    @Test fun emptyColorsArePresentButInvalidOnTheSurface() {
        val dark = ThemeResolver.resolve(ThemeCatalog(), true)
        val css = "ha-card { --card-background-color: ; --divider-color: ; }"
        val empty = dark.withCardShape(ThemeResolver.parseCardMod(css, dark.vars, dark).declarations)
        assertEquals(Color.TRANSPARENT, empty.cardBackgroundColor)
        assertEquals(dark.primaryTextColor, empty.cardBorderColor)
        val direct = dark.withCardShape(mapOf(CardShape.BACKGROUND to "", CardShape.COLOR to "",
            "card-background-color" to "blue", "divider-color" to "red"))
        assertEquals(Color.TRANSPARENT, direct.cardBackgroundColor)
        assertEquals(dark.primaryTextColor, direct.cardBorderColor)
    }

    @Test fun anEmptyDividerTakesTheCurrentTextColorOnEveryAnswer() {
        val card = show(tile("ha-card { }")).single()
        val before = card.cardTheme.cardBorderColor
        card.applyStyleCss("ha-card { --divider-color: ; --primary-text-color: cyan; }")
        assertEquals(Color.CYAN, card.cardTheme.cardBorderColor)
        card.applyStyleCss("ha-card { --divider-color: ; --primary-text-color: cyan; color: red; }")
        assertEquals(Color.RED, card.cardTheme.cardBorderColor)
        card.applyStyleCss("ha-card { }")
        assertEquals(before, card.cardTheme.cardBorderColor)
    }

    @Test fun resettingBothFallbacksUsesTheLiteralHaCardDefaults() {
        for (value in listOf("initial", "var(--missing)")) {
            val reset = page.withCardShape(mapOf("card-background-color" to value, "divider-color" to value))
            assertEquals(Color.WHITE, reset.cardBackgroundColor)
            assertEquals(0xffe0e0e0.toInt(), reset.cardBorderColor)
        }
    }

    @Test fun thePropertyWins() {
        val card = show(tile("ha-card { background: #112233; border-radius: 6px; --ha-card-background: #223344; --ha-card-border-radius: 28px; }")).single()
        assertEquals(0xFF112233.toInt(), card.fill)
        assertEquals(6f, card.corner)
    }

    @Test fun aStacksReachItsCardsAndTheInnerOneWins() {
        val stack = """{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "sensor.a"}, ${tile("ha-card { --ha-card-background: #112233; }")}],
            "card_mod": {"style": ":host { --ha-card-background: #223344; --ha-card-border-radius: 28px; }"}}"""
        assertEquals(listOf(0xFF223344.toInt(), 0xFF112233.toInt()), show(stack).map { it.fill })
        assertEquals(listOf(28f, 28f), show(stack).map { it.corner })
        // hui-stack-card.ts `:host([ispanel]) #root`: the view's own shape again, but for the background.
        assertEquals(listOf(12f, 12f), show(stack, type = "panel").map { it.corner })
        assertEquals(0xFF223344.toInt(), show(stack, type = "panel").first().fill)
    }

    @Test fun cardsThatSetTheSameShareOneTheme() {
        val css = "ha-card { --ha-card-background: #4e4b4b10; }"
        val (a, b, plain, other) = show(tile(css), tile(css, """, "name": "B""""), """{"type": "tile", "entity": "sensor.a"}""", """{"type": "tile", "entity": "sensor.a"}""")
        assertSame(a.cardTheme, b.cardTheme)
        assertNotSame(a.cardTheme, plain.cardTheme)
        assertSame("a card without variables keeps the page's", plain.cardTheme, other.cardTheme)
        assertEquals(emptyMap<String, String>(), plain.cardTheme.cardShape)
        assertSame("what it has already", a.cardTheme, a.cardTheme.withCardShape(mapOf(CardShape.BACKGROUND to "#4e4b4b10")))
    }

    /** A template's answers: on, the same again, another line, off, on. */
    @Test fun aTemplatedOneComesAndGoes() {
        val card = show("""{"type": "tile", "entity": "sensor.a"}""").single()
        val plain = card.background
        card.applyStyleCss("ha-card { --ha-card-background: #223344; --ha-card-border-radius: 28px; --ha-card-border-width: 4px; }")
        val on = card.background
        assertEquals(listOf(0xFF223344.toInt(), 28f, 4, 4f), listOf(card.fill, card.corner, card.drawnBorderPx(), card.cardTheme.cardBorderWidthDp))
        card.applyStyleCss("/* 21:05 */ ha-card { --ha-card-background: #223344; --ha-card-border-radius: 28px; --ha-card-border-width: 4px; }")
        assertSame("the same values: the same surface, not drawn again", on, card.background)
        card.applyStyleCss("ha-card { }")
        assertSame(plain, card.background)
        assertEquals(listOf(1, 1f), listOf(card.drawnBorderPx(), card.cardTheme.cardBorderWidthDp))
        card.applyStyleCss("ha-card { --ha-card-background: #223344; }")
        assertEquals(listOf(0xFF223344.toInt(), 12f), listOf(card.fill, card.corner))
    }

    /** A template that is on through a switch to light and back: the page's shape is the new mode's, the card's own stays. */
    @Test fun aTemplatedOneStaysThroughDarkAndLight() {
        val answers = ArrayList<(String) -> Unit>()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> answers += answer; {} })
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        for (dark in listOf(true, false, true)) {
            vv.darkMode = dark
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [${tile("ha-card { {{ x }} }")}]}]}""")), null)
            idle()
            val card = all(vv).filterIsInstance<CardSurface>().single { it.isShown }
            val plain = ThemeResolver.resolve(ThemeCatalog(), dark = dark)
            assertEquals("before it answers", plain.cardBackgroundColor, card.fill)
            answers.last()("ha-card { --ha-card-border-radius: 28px; }")
            idle()
            assertEquals("dark $dark", listOf(plain.cardBackgroundColor, 28f), listOf(card.fill, card.corner))
            answers.last()("ha-card { }")
            idle()
            assertEquals(12f, card.corner)
        }
    }

    /** `--ha-card-header-font-family` from a template, on every card that has `ha-card`'s title. */
    @Test fun aTitleFollowsTheFontATemplateSets() {
        store.putLocal(EntityState("todo.a", "1", emptyMap()))
        store.putLocal(EntityState("alarm_control_panel.a", "disarmed", emptyMap()))
        val cards = show(
            """{"type": "markdown", "title": "Notes", "content": "Text"}""", """{"type": "entities", "title": "Notes", "entities": ["sensor.a"]}""",
            """{"type": "glance", "title": "Notes", "entities": ["sensor.a"]}""", """{"type": "history-graph", "title": "Notes", "entities": ["sensor.a"]}""",
            """{"type": "todo-list", "title": "Notes", "entity": "todo.a"}""", """{"type": "alarm-panel", "name": "Notes", "entity": "alarm_control_panel.a"}""",
        )
        assertEquals(6, cards.size)
        for (card in cards) {
            val title = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Notes" }
            val own = title.typeface
            card.applyStyleCss("ha-card { --ha-card-header-font-family: monospace; }")
            val mono = title.typeface
            assertNotSame("${card.cardType}: the font the template gives", own, mono)
            card.applyStyleCss("ha-card { color: red; }")
            assertSame("${card.cardType}: the card's own again", own, title.typeface)
            card.applyStyleCss("ha-card { --ha-card-header-font-family: monospace; }")
            assertSame(mono, title.typeface)
            assertEquals("Notes", title.text.toString())
        }
    }

    /** ha-gauge.ts outlines the needle in `--card-background-color`, which a `--ha-card-background` on the card leaves alone. */
    @Test fun aGaugesNeedleKeepsTheThemesOutline() {
        val (plain, red) = show(
            """{"type": "gauge", "entity": "sensor.a", "needle": true}""",
            """{"type": "gauge", "entity": "sensor.a", "needle": true, "card_mod": {"style": "ha-card { --ha-card-background: red; }"}}""",
        )
        fun outline(card: CardSurface) = all(card).filterIsInstance<GaugeCanvasView>().single().needleStroke
        assertEquals(Color.RED, red.fill)
        assertEquals("the theme's", plain.fill, outline(red))
        assertEquals(outline(plain), outline(red))
    }

    private fun CardSurface.drawnBorderPx() = drawnBorderSides[0]

    /** As the card is built its template hasn't answered: what may change waits, for the cards inside it too. */
    @Test fun aTemplateWaitsForItsAnswer() {
        val own = mapOf(CardShape.BACKGROUND to "red", CardShape.RADIUS to "28px", "x" to "1")
        fun settled(css: String) = CardShape.settled(own) { css }.keys
        assertEquals(setOf(CardShape.BACKGROUND, CardShape.RADIUS), settled("ha-card { --ha-card-background: red; --ha-card-border-radius: 28px }"))
        assertEquals(setOf(CardShape.RADIUS), settled("ha-card { --ha-card-background: {{ x }}; --ha-card-border-radius: 28px }"))
        assertEquals(emptySet<String>(), settled("ha-card { {% if x %} --ha-card-background: red; {% endif %} --ha-card-border-radius: 28px }"))
    }

    /** One the browser can't read isn't the fallback's: each property has its initial value (captured: `cardmod-shape-invalid`). */
    @Test fun aValueThatIsNotOne() {
        assertEquals(Color.TRANSPARENT, shape(CardShape.BACKGROUND, "\"rgba(0, 0, 0, 0.0)\"").cardBackgroundColor)
        assertEquals(0f, shape(CardShape.RADIUS, "28").cardBorderRadiusDp)
        shape(CardShape.WIDTH, "4").let { assertEquals(listOf(3f, 0f), listOf(it.cardBorderDrawnDp, it.cardBorderWidthDp)) }
        assertEquals("none", shape(CardShape.SHADOW, "'none'").cardShadowCss)
        assertEquals(page.primaryTextColor, shape(CardShape.COLOR, "nope").cardBorderColor)
        // An empty custom property still substitutes. It makes background invalid, so its initial value is transparent.
        assertEquals(Color.TRANSPARENT, shape(CardShape.BACKGROUND, "").cardBackgroundColor)
        assertEquals(page.cardBorderRadiusDp, shape(CardShape.RADIUS, "2vw").cardBorderRadiusDp)
        for (value in listOf("50%", "20px 4px", "20px / 10px")) {
            assertEquals(value, shape(CardShape.RADIUS, value).cardBorderRadiusCss)
        }
        assertEquals(page.cardBackgroundColor, shape(CardShape.BACKGROUND, "url(/local/a.png)").cardBackgroundColor)
    }

    /** The initial width an invalid one leaves is rounded; a written one, `medium` too, is floored (border.rs, prim_store/borders.rs). */
    @Test fun theBorderOfAnInvalidWidthIsRoundedAsGeckoViewPaintsIt() {
        val densities = listOf(1f, 1.5f, 1.75f, 2f, 2.25f, 2.625f)
        fun at(width: String) = shape(CardShape.WIDTH, width).let { theme -> densities.map(theme::drawnBorderPx) }
        assertEquals(listOf(3, 5, 5, 6, 7, 8), at("nope"))
        assertEquals(listOf(3, 4, 5, 6, 6, 7), at("3px"))
        assertEquals(at("3px"), at("medium"))
    }

    /** At 1.5x that border is laid out at 4.5 px and painted at 5: 9 px of the card's height go to its two sides, not 10. */
    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-hdpi") fun theBorderOfAnInvalidWidthTakesItsExactRoom() {
        fun entities(css: String) = show("""{"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { $css }"}}""").single()
        val card = entities("--ha-card-border-width: nope;")
        assertEquals(listOf(5, 5, 5, 5), card.drawnBorderSides.toList())
        assertEquals(listOf(5, 5, 4, 4), card.contentInsets.toList())
        assertEquals(listOf(4, 4, 4, 4), entities("--ha-card-border-width: 3px;").contentInsets.toList())
        assertEquals("a property's width is its own", listOf(4, 4, 4, 4), entities("--ha-card-border-width: nope; border-width: 3px;").contentInsets.toList())
    }

    @Test fun lengthsAndGradients() {
        assertEquals(14f, shape(CardShape.RADIUS, "1rem").cardBorderRadiusDp)
        assertEquals(24f, shape(CardShape.RADIUS, "calc(12px * 2)").cardBorderRadiusDp)
        assertEquals(5f, shape(CardShape.WIDTH, "thick").cardBorderDrawnDp)
        assertNotNull(shape(CardShape.BACKGROUND, "linear-gradient(90deg, red, blue)").cardBackgroundLayers)
        assertEquals("none", shape(CardShape.SHADOW, "none").cardShadowCss)
    }

    /** What a card of the page's theme reads, a theme of its own sets again; the rest stays. */
    @Test fun aThemePropertyWinsToo() {
        val themed = ThemeResolver.resolve(ThemeCatalog()).copy(cardMod = dev.glassworks.engine.vitro.theme.CardModStyle(borderRadiusDp = 6f), cardBorderRadiusDp = 6f)
        val own = themed.withCardShape(mapOf(CardShape.RADIUS to "28px", CardShape.BACKGROUND to "red"))
        assertEquals(listOf(6f, Color.RED), listOf(own.cardBorderRadiusDp, own.cardBackgroundColor))
    }

    /** The pixels of [card] at its left and right edges, drawn over green. */
    private fun ends(card: View): List<String> {
        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.GREEN); card.draw(Canvas(it)) }
        return listOf(3, card.width - 4).map { x ->
            val p = bmp.getPixel(x, card.height / 2)
            listOf("red" to Color.red(p), "green" to Color.green(p), "blue" to Color.blue(p)).maxBy { it.second }.first
        }
    }

    private fun themed(background: String, css: String = "", vararg more: Pair<String, String>, view: String? = null): List<View> {
        val vars = mapOf("card-background-color" to "#0000ff", "ha-card-background" to background, "ha-card-border-width" to "0px") + more
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setThemes(ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(vars))))
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [${view ?: """{"cards": [${tile(css)}]}"""}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        return all(vv)
    }

    /** A theme's gradient fills every card, over what's behind it when it has no color of its own (#4297). */
    @Test fun aThemesGradientFillsTheCards() {
        fun card(background: String, css: String = "", vararg more: Pair<String, String>) = ends(themed(background, css, *more).filterIsInstance<CardSurface>().single())
        assertEquals(listOf("red", "blue"), card("linear-gradient(90deg, #ff0000, #000066)"))
        assertEquals("nothing under it", listOf("red", "green"), card("linear-gradient(90deg, #ff0000, transparent)"))
        assertEquals("its own color under it", listOf("red", "blue"), card("linear-gradient(90deg, #ff0000, transparent), #0000aa"))
        assertEquals("one through another variable", listOf("red", "blue"), card("var(--g)", more = arrayOf("g" to "linear-gradient(90deg, #ff0000, #000066)")))
        assertEquals("the card's own color", listOf("green", "green"), card("linear-gradient(90deg, #ff0000, #000066)", "ha-card { background: #00aa00; }"))
        assertEquals("the card's own gradient", listOf("blue", "red"), card("linear-gradient(90deg, #ff0000, #000066)", "ha-card { background: linear-gradient(90deg, #0000ff, #aa0000); }"))
        // Placed, sized, or a picture: not drawn, the cards keep their color.
        for (css in listOf("linear-gradient(90deg, #ff0000, #aa0000) left top / 100% 4px no-repeat", "linear-gradient(#ff0000, #aa0000), url(/local/a.png)", "repeating-linear-gradient(90deg, #ff0000 0 5px, transparent 5px 8px)")) {
            assertEquals(css, listOf("blue", "blue"), card(css))
        }
    }

    @Test @Config(sdk = [27])
    fun aLayeredGradientsOutlineHasTheShapeOfItsFill() {
        val layers = CssBackground.parse("linear-gradient(red, transparent), linear-gradient(blue, green)", strict = true)!!
        val d = CssBackgroundDrawable(layers, 1f)
        d.setBounds(10, 20, 210, 120)
        d.surfaceCorners = dev.glassworks.engine.vitro.ui.SurfaceCorners(dev.glassworks.engine.vitro.cards.CssCorners.parse("25% 0 / 50% 0", 14f)!!, 1f)
        val outline = android.graphics.Outline()
        d.getOutline(outline)
        assertFalse(outline.isEmpty)
        assertFalse("an uneven outline isn't a round rect", outline.getRect(android.graphics.Rect()))
        d.clearCornerRadius()
        d.getOutline(outline)
        assertEquals(0f, outline.radius, 0f)
    }

    /** `#0000c8 200%`: at the end of the box, the gradient is halfway; Android's own would be at its last color there. */
    @Test fun aGradientRunsOnPastItsBox() {
        fun at(css: String, x: Int): Int {
            val d = CssBackgroundDrawable(CssBackground.parse(css, strict = true)!!, 1f).apply { setBounds(0, 0, 200, 200) }
            return Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).also { d.draw(Canvas(it)) }.getPixel(x, 100)
        }
        for ((css, x, blue) in listOf(
            Triple("linear-gradient(90deg, #000000 0%, #0000c8 200%)", 199, 100), Triple("linear-gradient(90deg, #000000 0%, #0000c8 200%)", 100, 50),
            Triple("linear-gradient(90deg, #000000 -100%, #0000c8 100%)", 0, 100), Triple("linear-gradient(90deg, #000000 0%, #0000c8 100%)", 199, 199),
            Triple("radial-gradient(circle closest-side at 0px 100px, #000000, #0000c8)", 199, 200), Triple("radial-gradient(100px 100px at 0px 100px, #000000 0%, #0000c8 200%)", 100, 100),
        )) assertEquals("$css at $x", blue.toFloat(), Color.blue(at(css, x)).toFloat(), 3f)
    }

    /** It rounds itself: a card clips to its outline for its content alone, as with a color, not for every gradient. */
    @Test fun aGradientIsRoundWithoutAClip() {
        val card = themed("linear-gradient(90deg, #ff0000, #000066)", more = arrayOf("ha-card-border-radius" to "20px")).filterIsInstance<CardSurface>().single()
        val bmp = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.GREEN); card.draw(Canvas(it)) }
        assertEquals("its corner", Color.GREEN, bmp.getPixel(1, 1))
        assertEquals("inside it", 0, Color.green(bmp.getPixel(card.width - 10, card.height / 2)))
        assertFalse("a tile's content stays inside", card.clipToOutline)
    }

    @Test fun aThemesGradientFillsItsBadges() {
        val badge = themed("linear-gradient(90deg, #ff0000, #000066)", view = """{"badges": [{"type": "entity", "entity": "sensor.a"}], "cards": [${tile("")}]}""")
            .filterIsInstance<BadgePill>().single()
        assertEquals(listOf("red", "blue"), ends(badge))
    }

    /** A blue badge on green, in a theme that sets [name] to [value] too. */
    private fun badge(name: String, value: String): Bitmap {
        val badge = themed("#0000ff", more = arrayOf("ha-card-border-color" to "#ff0000", name to value), view = """{"badges": [{"type": "entity", "entity": "sensor.a"}], "cards": [${tile("")}]}""")
            .filterIsInstance<BadgePill>().single()
        return Bitmap.createBitmap(badge.width, badge.height, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.GREEN); badge.draw(Canvas(it)) }
    }

    @Test fun aThemesBadgeCornersCount() {
        fun corner(value: String) = badge("ha-badge-border-radius", value).getPixel(1, 1)
        for (round in listOf("18px", "999px", "var(--nobody)")) assertEquals("$round", Color.GREEN, corner(round))
        for (square in listOf("0", "0px", "var(--ha-border-radius-square)")) assertEquals(square, Color.BLUE, corner(square))
        for (unread in listOf("50%", "1px 2px")) assertEquals("$unread stays a pill", Color.GREEN, corner(unread))
    }

    @Test fun aThemesCardBorderIsItsBadgesToo() {
        fun left(width: String) = badge("ha-card-border-width", width)
            .let { b -> (0 until 5).map { b.getPixel(it, b.height / 2) }.takeWhile { it == Color.RED }.size to b.width }
        val (one, wide) = left("1px")
        assertEquals(1, one)
        assertEquals("none, and its content is that much closer together", 0 to wide - 2, left("0"))
        assertEquals("3 px, and that much wider", 3 to wide + 4, left("3px"))
    }

    @Test fun inheritedTextColorBorderFollowsStackAndCardTextColorAndLiveTemplates() {
        // Static stack with empty --divider-color or currentcolor border and its own --primary-text-color:
        // a plain child card without card_mod must take the stack's text color, not the page's.
        val emptyDividerStack = """{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "sensor.a"}],
            "card_mod": {"style": ":host { --divider-color: ; --primary-text-color: cyan; }"}}"""
        val currentColorStack = """{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "sensor.a"}, ${tile("ha-card { color: red; }")}],
            "card_mod": {"style": ":host { --ha-card-border-color: currentcolor; --primary-text-color: cyan; }"}}"""
        assertEquals("plain child inherits cyan border from stack --divider-color: ;", Color.CYAN, show(emptyDividerStack).single().cardTheme.cardBorderColor)
        val (plainChild, redChild) = show(currentColorStack)
        assertEquals("plain child inherits cyan border from stack currentcolor", Color.CYAN, plainChild.cardTheme.cardBorderColor)
        assertEquals("child with ha-card { color: red } takes red border for inherited currentcolor", Color.RED, redChild.cardTheme.cardBorderColor)

        // Stack template changes --primary-text-color later: child card's currentcolor border updates live.
        val answers = ArrayList<(String) -> Unit>()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> answers += answer; {} })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                {"type": "vertical-stack", "card_mod": {"style": ":host { {{ x }} }"}, "cards": [{"type": "tile", "entity": "sensor.a"}]}
            ]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        val liveCard = all(vv).filterIsInstance<CardSurface>().single()
        val baseBorder = liveCard.cardTheme.cardBorderColor
        answers.single()(":host { --ha-card-border-color: currentcolor; --primary-text-color: cyan; }")
        idle()
        assertEquals("live stack template sets cyan currentcolor border", Color.CYAN, liveCard.cardTheme.cardBorderColor)
        answers.single()(":host { --ha-card-border-color: currentcolor; --primary-text-color: magenta; }")
        idle()
        assertEquals("live stack template updates currentcolor border when only --primary-text-color changes", Color.MAGENTA, liveCard.cardTheme.cardBorderColor)
        answers.single()(":host { }")
        idle()
        assertEquals("withdrawing stack template restores original border color", baseBorder, liveCard.cardTheme.cardBorderColor)
    }

    @Test fun invalidBorderColorUsesCardTextColorAndFollowsTemplates() {
        val stack = """{"type": "vertical-stack", "cards": [
            {"type": "tile", "entity": "sensor.a"},
            ${tile("ha-card { color: red; }")}
        ], "card_mod": {"style": ":host { --ha-card-border-color: nope; --primary-text-color: cyan; }"}}"""
        val (plainChild, redChild) = show(stack)
        assertTrue("invalid border color marks cardBorderUsesInk", plainChild.cardTheme.cardBorderUsesInk)
        assertEquals("plain child with invalid border color takes stack text color", Color.CYAN, plainChild.cardTheme.cardBorderColor)
        assertEquals("child with ha-card { color: red } takes red for invalid border color", Color.RED, redChild.cardTheme.cardBorderColor)

        val answers = ArrayList<(String) -> Unit>()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> answers += answer; {} })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                {"type": "vertical-stack", "card_mod": {"style": ":host { {{ x }} }"}, "cards": [{"type": "tile", "entity": "sensor.a"}]}
            ]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        val liveCard = all(vv).filterIsInstance<CardSurface>().single()
        answers.single()(":host { --ha-card-border-color: nope; --primary-text-color: cyan; }")
        idle()
        assertEquals(Color.CYAN, liveCard.cardTheme.cardBorderColor)
        answers.single()(":host { --ha-card-border-color: nope; --primary-text-color: magenta; }")
        idle()
        assertEquals("invalid border color follows live --primary-text-color change", Color.MAGENTA, liveCard.cardTheme.cardBorderColor)
    }

    @Test fun emptyBorderWidthAndRadiusTakeCssInitialMediumAndSquare() {
        val emptyCard = show("""{"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { --ha-card-border-width: ; --ha-card-border-radius: ; }"}}""").single()
        assertEquals("empty --ha-card-border-width draws CSS initial medium (3 px)", listOf(3, 3, 3, 3), emptyCard.drawnBorderSides.toList())
        assertEquals("empty --ha-card-border-width takes 3 px space in layout", listOf(3, 3, 3, 3), emptyCard.contentInsets.toList())
        assertEquals("empty --ha-card-border-width keeps cardBorderWidthDp=0 for calc(-1 * var(...))", 0f, emptyCard.cardTheme.cardBorderWidthDp)
        assertTrue("empty --ha-card-border-width sets cardBorderInitial", emptyCard.cardTheme.cardBorderInitial)
        assertEquals("empty --ha-card-border-radius is square (0 px), not 12 px", 0f, emptyCard.corner)

        val resetCard = show("""{"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { --ha-card-border-width: initial; --ha-card-border-radius: initial; }"}}""").single()
        assertEquals("initial --ha-card-border-width uses HA var() fallback 1 px", listOf(1, 1, 1, 1), resetCard.drawnBorderSides.toList())
        assertEquals("initial --ha-card-border-radius uses HA var() fallback 12 px", 12f, resetCard.corner)

        // Capture visual mockup of all three border fixes for side-by-side comparison with HA.
        val dir = System.getProperty("vitro.mockupDir")
        if (dir != null) {
            val vv = VitroView(activity, store, Color.BLACK).apply {
                darkMode = true
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                    {"type": "vertical-stack", "card_mod": {"style": ":host { --ha-card-border-width: ; --ha-card-border-radius: ; --ha-card-border-color: currentcolor; --primary-text-color: #00eeff; }"},
                     "cards": [{"type": "tile", "entity": "sensor.a", "name": "Empty width/radius + currentcolor"}]},
                    {"type": "vertical-stack", "card_mod": {"style": ":host { --ha-card-border-color: nope; --primary-text-color: #ff00ff; --ha-card-border-width: 2px; }"},
                     "cards": [{"type": "tile", "entity": "sensor.a", "name": "Invalid border color (nope)"}]}
                ]}]}""")), null)
            }
            val frame = FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 260)) }
            activity.setContentView(frame)
            idle()
            frame.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, 480, 260)
            idle()
            val bmp = Bitmap.createBitmap(480, 260, Bitmap.Config.ARGB_8888)
            vv.draw(Canvas(bmp))
            File(dir, "5443b-vitro-borders.png").apply { parentFile?.mkdirs(); outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            bmp.recycle()
        }
    }

    @Test fun themeBorderCurrentcolorInvalidAndBlankFollowCardTextColorAndTemplates() {
        val catalog = ThemeCatalog.parse(JSONObject("""{"themes": {
            "Normal": {"divider-color": "#445566", "primary-text-color": "#00eeff"},
            "BorderCurrent": {"ha-card-border-color": "currentcolor", "divider-color": "#445566", "primary-text-color": "#00eeff"},
            "BorderInvalid": {"ha-card-border-color": "nope", "divider-color": "#445566", "primary-text-color": "#00eeff"},
            "BorderEmpty": {"ha-card-border-color": "", "divider-color": "#445566", "primary-text-color": "#00eeff"},
            "BorderSpace": {"ha-card-border-color": " ", "divider-color": "#445566", "primary-text-color": "#00eeff"},
            "DividerSpace": {"divider-color": " ", "primary-text-color": "#00eeff"},
            "DividerEmpty": {"divider-color": "", "primary-text-color": "#00eeff"},
            "WidthSpace": {"ha-card-border-width": " ", "ha-card-border-radius": " "},
            "WidthInvalid": {"ha-card-border-width": "nope", "ha-card-border-radius": "nope"},
            "WidthEmpty": {"ha-card-border-width": "", "ha-card-border-radius": ""}
        }}"""))

        val normal = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "Normal")
        assertFalse("normal theme keeps cardBorderUsesInk=false", normal.cardBorderUsesInk)
        assertEquals(0xFF445566.toInt(), normal.cardBorderColor)

        val current = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "BorderCurrent")
        assertTrue("currentcolor theme marks cardBorderUsesInk", current.cardBorderUsesInk)
        assertEquals("currentcolor theme uses primary text color", 0xFF00EEFF.toInt(), current.cardBorderColor)
        assertEquals("dividerColor stays #445566", 0xFF445566.toInt(), current.dividerColor)

        val empty = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "BorderEmpty")
        assertFalse("empty string theme var is dropped like CSSOM setProperty", empty.cardBorderUsesInk)
        assertEquals("empty string ha-card-border-color falls back to divider", 0xFF445566.toInt(), empty.cardBorderColor)

        val divEmpty = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "DividerEmpty")
        assertFalse("empty string divider-color is dropped", divEmpty.cardBorderUsesInk)
        assertEquals(ThemeResolver.resolve(ThemeCatalog(), dark = true).dividerColor, divEmpty.cardBorderColor)

        val wEmpty = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "WidthEmpty")
        assertEquals(1f, wEmpty.cardBorderWidthDp)
        assertFalse(wEmpty.cardBorderInitial)
        assertEquals(12f, wEmpty.cardBorderRadiusDp)

        val answers = ArrayList<(String) -> Unit>()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            setThemes(catalog)
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> answers += answer; {} })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderCurrent"},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderCurrent", "card_mod": {"style": "ha-card { color: red; }"}},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderCurrent", "card_mod": {"style": "ha-card { {{ c }} }"}},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderInvalid"},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderInvalid", "card_mod": {"style": "ha-card { color: red; }"}},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderSpace"},
                {"type": "entities", "entities": ["sensor.a"], "theme": "BorderSpace", "card_mod": {"style": "ha-card { color: red; }"}},
                {"type": "entities", "entities": ["sensor.a"], "theme": "DividerSpace"},
                {"type": "entities", "entities": ["sensor.a"], "theme": "WidthSpace"},
                {"type": "entities", "entities": ["sensor.a"], "theme": "WidthInvalid"}
            ]}]}""")), null)
        }
        val frame = FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 1200)) }
        activity.setContentView(frame)
        idle()
        frame.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, 480, 1200)
        idle()
        val cards = all(vv).filterIsInstance<CardSurface>()
        assertEquals(10, cards.size)
        assertEquals("plain card with currentcolor theme gets #00eeff", 0xFF00EEFF.toInt(), cards[0].cardTheme.cardBorderColor)
        assertEquals("ha-card { color: red } with currentcolor theme gets red", Color.RED, cards[1].cardTheme.cardBorderColor)
        assertEquals("plain card with invalid theme border gets #00eeff", 0xFF00EEFF.toInt(), cards[3].cardTheme.cardBorderColor)
        assertEquals("ha-card { color: red } with invalid theme border gets red", Color.RED, cards[4].cardTheme.cardBorderColor)
        assertEquals("plain card with space border gets #00eeff", 0xFF00EEFF.toInt(), cards[5].cardTheme.cardBorderColor)
        assertEquals("ha-card { color: red } with space border gets red", Color.RED, cards[6].cardTheme.cardBorderColor)
        assertEquals("plain card with space divider gets #00eeff", 0xFF00EEFF.toInt(), cards[7].cardTheme.cardBorderColor)
        for (i in listOf(8, 9)) {
            assertEquals("space/invalid theme width draws 3 px medium", listOf(3, 3, 3, 3), cards[i].drawnBorderSides.toList())
            assertEquals("space/invalid theme width lays out 3 px", listOf(3, 3, 3, 3), cards[i].contentInsets.toList())
            assertEquals("space/invalid theme radius is 0 px square", 0f, cards[i].corner)
        }

        // Card's own template changes and withdraws its text color on the currentcolor theme.
        val tmplCard = cards[2]
        assertEquals(0xFF00EEFF.toInt(), tmplCard.cardTheme.cardBorderColor)
        answers.single()("ha-card { color: red; }")
        idle()
        assertEquals("own template color: red updates border", Color.RED, tmplCard.cardTheme.cardBorderColor)
        answers.single()("ha-card { color: lime; }")
        idle()
        assertEquals("own template color: lime updates border", Color.GREEN, tmplCard.cardTheme.cardBorderColor)
        answers.single()("ha-card { }")
        idle()
        assertEquals("withdrawing own template color restores theme text border", 0xFF00EEFF.toInt(), tmplCard.cardTheme.cardBorderColor)
    }

    @Test fun directEmptyBorderColorAndOwnCardTemplateTextColor() {
        val direct = show("""{"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { --ha-card-border-color: ; color: #ff00aa; }"}}""").single()
        assertTrue("direct empty --ha-card-border-color sets cardBorderUsesInk", direct.cardTheme.cardBorderUsesInk)
        assertEquals("direct empty --ha-card-border-color takes card's own color", 0xFFFF00AA.toInt(), direct.cardTheme.cardBorderColor)

        val answers = ArrayList<(String) -> Unit>()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN }, subscribeTemplate = { _, answer -> answers += answer; {} })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                {"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { --ha-card-border-color: ; {{ c }} }"}}
            ]}]}""")), null)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(480, 600)) })
        idle()
        val card = all(vv).filterIsInstance<CardSurface>().single()
        val baseBorder = card.cardTheme.cardBorderColor
        val baseInk = card.cardTheme.primaryTextColor
        answers.single()("ha-card { --ha-card-border-color: ; color: #ff00aa; }")
        idle()
        assertEquals("own template color updates direct empty border", 0xFFFF00AA.toInt(), card.cardTheme.cardBorderColor)
        answers.single()("ha-card { --ha-card-border-color: ; color: lime; }")
        idle()
        assertEquals("changing own template color updates direct empty border", Color.GREEN, card.cardTheme.cardBorderColor)
        answers.single()("ha-card { --ha-card-border-color: ; }")
        idle()
        assertEquals("withdrawing own template color restores base text color", baseInk, card.cardTheme.cardBorderColor)
        answers.single()("ha-card { }")
        idle()
        assertEquals("withdrawing empty border restores theme divider border", baseBorder, card.cardTheme.cardBorderColor)
    }

    private fun checkBordersAtDensity(expectedDp: Float) {
        val dp = activity.resources.displayMetrics.density
        assertEquals(expectedDp, dp, 0.02f)
        val wPx = (480f * dp).roundToInt()
        val hPx = (800f * dp).roundToInt()
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [
                {"type": "entities", "entities": ["sensor.a"], "card_mod": {"style": "ha-card { --ha-card-border-width: ; --ha-card-border-radius: ; }"}},
                {"type": "vertical-stack", "card_mod": {"style": ":host { --ha-card-border-color: currentcolor; --primary-text-color: cyan; }"}, "cards": [{"type": "tile", "entity": "sensor.a"}]},
                {"type": "vertical-stack", "card_mod": {"style": ":host { --ha-card-border-color: nope; --primary-text-color: magenta; }"}, "cards": [{"type": "tile", "entity": "sensor.a"}]}
            ]}]}""")), null)
        }
        val frame = FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(wPx, hPx)) }
        activity.setContentView(frame)
        idle()
        frame.measure(View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, wPx, hPx)
        idle()
        val cards = all(vv).filterIsInstance<CardSurface>()
        assertEquals(3, cards.size)
        val drawn = (3f * dp).roundToInt()
        val laid = floor(3f * dp).toInt()
        assertEquals("empty border width drawn px at dp=$expectedDp", listOf(drawn, drawn, drawn, drawn), cards[0].drawnBorderSides.toList())
        assertEquals("empty border width layout inset at dp=$expectedDp", listOf(drawn, drawn, laid, laid), cards[0].contentInsets.toList())
        assertEquals("empty border radius square at dp=$expectedDp", 0f, cards[0].corner)
        assertEquals("inherited currentcolor border at dp=$expectedDp", Color.CYAN, cards[1].cardTheme.cardBorderColor)
        assertEquals("inherited invalid border color at dp=$expectedDp", Color.MAGENTA, cards[2].cardTheme.cardBorderColor)
    }

    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-mdpi") fun bordersAtDensity100() = checkBordersAtDensity(1f)
    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-tvdpi") fun bordersAtDensity133() = checkBordersAtDensity(1.33125f)
    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-hdpi") fun bordersAtDensity150() = checkBordersAtDensity(1.5f)
    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-xhdpi") fun bordersAtDensity200() = checkBordersAtDensity(2f)
    @Test @Config(sdk = [34], qualifiers = "w480dp-h800dp-420dpi") fun bordersAtDensity2625() = checkBordersAtDensity(2.625f)
}
