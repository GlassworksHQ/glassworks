/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.SidebarNow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * card_mod on Mushroom's title card (#4012). The sizes are what Mushroom 5.3.0 with card-mod 4.2.1 measures in Home
 * Assistant's page: Mushroom's own rules come after card-mod's, so at the same weight a rule needs `!important`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomTitleCardModTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val theme = ThemeResolver.resolve(ThemeCatalog(), false)
    /** What each template on the card waits for, by its text: started ones only. */
    private val answers = LinkedHashMap<String, (String) -> Unit>()
    private val answer get() = answers.entries.lastOrNull { "font-size" in it.key || "color" in it.key }?.value

    private fun card(css: String, sidebar: Boolean = false, title: String = "Title", subtitle: String = "Subtitle"): MushroomTitleCardView {
        val page = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(), theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { text, got -> answers[text] = got; { answers.remove(text) } },
            subscribeWs = { ask, got, _ ->
                val text = ask.getString("template")
                answers[text] = { got(JSONObject().put("result", it)) }
                { answers.remove(text) }
            },
        )
        val ctx = VitroCardContext(page.session, page.scope.copy(sidebar = SidebarNow(open = { sidebar })))
        val config = JSONObject().put("type", "custom:mushroom-title-card").put("title", title).put("subtitle", subtitle).put("card_mod", JSONObject().put("style", css))
        return MushroomTitleCardView(ctx, LovelaceParser.parseCard(config)).also(::layout)
    }

    private fun layout(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(464, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun MushroomTitleCardView.title() = getChildAt(0) as TextView
    private fun MushroomTitleCardView.subtitle() = getChildAt(1) as TextView

    /** A text's size, line, letter spacing (px) and top in the card. */
    private fun of(t: TextView) = listOf(t.textSize, t.height.toFloat(), t.letterSpacing * t.textSize, t.top.toFloat())

    private fun check(css: String, height: Float, title: List<Float>? = null, subtitle: List<Float>? = null): MushroomTitleCardView {
        val v = card(css)
        assertEquals("$css: the card", height, v.height.toFloat(), 1f)
        for ((t, want) in listOf(v.title() to title, v.subtitle() to subtitle)) want?.forEachIndexed { i, n -> assertEquals("$css: ${t.text} $i", n, of(t)[i], if (i % 2 == 0) 0.06f else 1f) }
        return v
    }

    private val own = listOf(24f, 32f, -0.288f, 24f)

    @Test fun mushroomsOwnRulesWinWithoutImportant() {
        val v = check(".title { color: red; font-size: 40px; line-height: 50px; letter-spacing: 3px; font-weight: 700; margin: 7px; } .subtitle { color: red; }", 96f, own)
        assertEquals(theme.primaryTextColor, v.title().currentTextColor)
        assertEquals(theme.secondaryTextColor, v.subtitle().currentTextColor)
        check("ha-card { padding: 5px; } .header { padding: 3px; }", 96f, own)
        check("h1 { font-size: 40px; }", 96f, own)
    }

    @Test fun aHeavierOrImportantRuleWins() {
        assertEquals(Color.RED, check("ha-card .title { color: red; font-size: 40px; }", 96f, listOf(40f, 32f, -0.288f, 24f)).title().currentTextColor)
        assertEquals(Color.BLUE, check("ha-card.header { padding: 2px; } .header .title { color: blue; } h1.title { letter-spacing: 2px; }", 68f, listOf(24f, 32f, 2f, 2f)).title().currentTextColor)
        check("h1 { font-size: 40px !important; }", 96f, listOf(40f, 32f, -0.288f, 24f))
        check(".title { font-size: 20px !important; } .title { font-size: 30px; }", 96f, listOf(20f, 32f, -0.288f, 24f))
        check("ha-card { padding: 5px !important; }", 74f, listOf(24f, 32f, -0.288f, 5f))
        check("ha-card { padding: 5px !important; } .header { padding: 0 !important; gap: 4px !important; }", 64f, listOf(24f, 32f, -0.288f, 0f), listOf(16f, 24f, 0f, 40f))
        check(".header { padding: 6px !important; padding-top: 10px !important; }", 80f, listOf(24f, 32f, -0.288f, 10f))
    }

    @Test fun lengthsFollowTheFontAndTheWindow() {
        val css = ".title { font-size: clamp(34px, 6vw, 52px) !important; line-height: 1.05 !important; letter-spacing: -0.02em !important; margin: 0 !important; } .subtitle { font-size: 10vw !important; line-height: 1.5 !important; }"
        check(css, 147.7f, listOf(34f, 35.7f, -0.68f, 24f), listOf(48f, 72f, 0f, 67.7f))
        check(".title { font-size: 2em !important; line-height: 2em !important; } .subtitle { font-size: 200% !important; line-height: 150% !important; }", 138f, listOf(28f, 56f, -0.288f, 24f), listOf(28f, 42f, 0f, 88f))
        check(".title { font-size: min(10vw, 30px) !important; line-height: max(1em, 40px) !important; letter-spacing: 0.1rem !important; }", 104f, listOf(30f, 40f, 1.4f, 24f))
    }

    /** The window's width, not the card's, which is 464 px in each. */
    @Test @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun vwIsTheWholeWindows() {
        check(".title { font-size: clamp(34px, 6vw, 52px) !important; line-height: 1.05 !important; }", 118.6f, listOf(52f, 54.6f, -0.288f, 24f))
        check(".title { font-size: 2.5vw !important; line-height: 5vh !important; }", 104f, listOf(32f, 40f, -0.288f, 24f))
        assertEquals("beside the open sidebar too", 32f, card(".title { font-size: 2.5vw !important; }", sidebar = true).title().textSize, 0f)
    }

    /** `unset`: the text's inherited 14 px on 1.6, and no padding. */
    @Test fun aVariableThatDoesntExistLeavesTheInheritedValue() {
        val v = check(".title { color: var(--nope) !important; font-size: var(--nope) !important; line-height: var(--nope) !important; letter-spacing: var(--nope) !important; }", 86.4f, listOf(14f, 22.4f, 0f, 24f))
        assertEquals(theme.primaryTextColor, v.title().currentTextColor)
        check("ha-card { padding: var(--nope) !important; }", 64f, listOf(24f, 32f, -0.288f, 0f))
        check(".title { font-size: var(--nope, 30px) !important; }", 96f, listOf(30f, 32f, -0.288f, 24f))
    }

    /** What Home Assistant's page declares itself, as on any card (#3984): its sizes are a length times the font scale. */
    @Test fun homeAssistantsOwnVariablesAreThere() {
        val v = check(".title { font-size: var(--ha-font-size-xl) !important; line-height: var(--ha-line-height-condensed) !important; color: var(--ha-color-text-secondary) !important; }", 88f, listOf(20f, 24f, -0.288f, 24f))
        assertEquals(theme.secondaryTextColor, v.title().currentTextColor)
        check(".title { font-size: clamp(var(--ha-font-size-s), 100vw, var(--ha-font-size-3xl)) !important; }", 96f, listOf(28f, 32f, -0.288f, 24f))
        check("ha-card { --big: var(--ha-font-size-2xl); --pad: calc(2.5 * 4px); padding: var(--pad) !important; } .title { font-size: var(--big) !important; }", 84f, listOf(24f, 32f, -0.288f, 10f))
        check("ha-card { --big: var(--ha-font-size-2xl); --pad: CaLc(2.5 * 4px); padding: var(--pad) !important; } .title { font-size: var(--big) !important; }", 84f, listOf(24f, 32f, -0.288f, 10f))
        check(".title { font-size: var(--ha-font-size-nope) !important; }", 96f, listOf(14f, 32f, -0.288f, 24f))
    }

    @Test fun theFontIsTheListsFirstThatsThere() {
        fun face(list: String?, weight: Int = 400) = VitroFonts.typeface(activity, weight, 24f, fontFamily = list)
        assertSame(face("serif"), card(".title { font-family: 'Fraunces', Georgia, serif; }").title().typeface)
        assertSame(face("monospace"), card(".title { font-family: monospace !important; }").title().typeface)
        assertSame("only the title", face(null, 400), card(".subtitle { font-family: monospace; }").title().typeface)
        assertSame(face(null, 700), card(".title { font-weight: bold !important; }").title().typeface)
    }

    @Test fun aTemplateStylesTheCardOnceItAnswers() {
        val v = card("{% if true %}.title { font-size: 40px !important; }{% endif %} .header { padding: 0 !important; }")
        assertEquals(24f, v.title().textSize, 0f)
        answer!!(".title { font-size: 40px !important; } .header { padding: 0 !important; }")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        layout(v)
        assertEquals(listOf(40f, 0f), listOf(v.title().textSize, v.title().top.toFloat()))
        assertEquals(2, v.childCount)
        answer!!(".title { color: red; }")
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        layout(v)
        assertEquals(listOf(24f, 24f), listOf(v.title().textSize, v.title().top.toFloat()))
    }

    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test fun aSheetThatAnswersTheSameLeavesTheLinesAlone() {
        val css = "{% if true %}.title { font-size: 40px !important; }{% endif %}"
        val sheet = ".title { font-size: 40px !important; }"
        val v = card(css, title = "{{ now() }}")
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        parent.addView(v)
        idle()
        answers.getValue(css)(sheet)
        idle()
        answers.getValue("{{ now() }}")("Noon")
        idle()
        val title = v.title()
        assertEquals("Noon", title.text.toString())
        parent.removeView(v)
        idle()
        assertEquals("nothing is followed off the page", 0, answers.size)
        assertEquals("Noon", title.text.toString())
        parent.addView(v)
        idle()
        assertEquals(setOf(css, "{{ now() }}"), answers.keys)
        answers.getValue(css)(sheet)
        idle()
        assertSame(title, v.title())
        assertEquals("Noon", v.title().text.toString())
    }

    @Test fun aNewSheetKeepsATemplatesLastText() {
        val css = "{% if true %}.title { font-size: 40px !important; }{% endif %}"
        val v = card(css, title = "{{ now() }}")
        answers.getValue("{{ now() }}")("Noon")
        idle()
        answers.getValue(css)(".title { font-size: 40px !important; }")
        idle()
        assertEquals("Noon" to 40f, v.title().text.toString() to v.title().textSize)
        assertEquals("and still follows it", setOf(css, "{{ now() }}"), answers.keys)
        answers.getValue("{{ now() }}")("One")
        idle()
        assertEquals("One", v.title().text.toString())
    }

    @Test fun aColorThatInheritsIsThePrimaryText() {
        for (word in listOf("inherit", "unset", "currentColor")) {
            val v = card(".subtitle { color: $word !important; font-family: inherit !important; }")
            assertEquals(word, theme.primaryTextColor, v.subtitle().currentTextColor)
            assertSame(word, card("").subtitle().typeface, v.subtitle().typeface)
        }
    }

    /** A share of the card's width, which only the web view works out: one a variable brings leaves Mushroom's padding. */
    @Test fun aPaddingInPercentFromAVariableIsLeftOut() {
        check("ha-card { --pad: 5%; padding: var(--pad) !important; }", 96f, own)
        check("ha-card { --pad: 5%; padding-top: var(--pad) !important; }", 96f, own)
        check("ha-card { --pad: clamp(1px, 5%, 90px); padding: var(--pad) !important; }", 96f, own)
    }

    /** Device parity run, `x-census-mushroom-title-cardmod-subtitle`: the tail of a "g" was cut at its low line. */
    @Test fun lettersTallerThanTheirLineShowWhole() {
        fun inkBottom(line: String): Int {
            val css = ".title { font-size: 40px !important; line-height: $line !important; } .header { padding: 20px 0 40px !important; }"
            val v = card(css, title = "gggg", subtitle = "")
            val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(b))
            val bottom = (b.height - 1 downTo 0).first { y -> (0 until b.width).any { x -> Color.alpha(b.getPixel(x, y)) > 60 } }
            return bottom - v.title().top - v.title().baseline
        }
        assertEquals(inkBottom("60px"), inkBottom("0.8"))
    }

    /** #4199: a viewport resize updates a `vw` templated title in place without re-subscribing, and ignores losing `vw` rules. */
    @Test fun viewportChangeRestylesInPlaceAndKeepsTemplateSubscriptions() {
        var subscribes = 0
        val viewport = dev.glassworks.engine.vitro.ui.HostViewport(activity.resources)
        viewport.resized(800, 600)
        val page = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(), theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { text, got -> subscribes++; answers[text] = got; { answers.remove(text) } },
            subscribeWs = { ask, got, _ ->
                subscribes++
                val text = ask.getString("template")
                answers[text] = { got(JSONObject().put("result", it)) }
                { answers.remove(text) }
            },
        ).apply { session.viewport = viewport }
        fun build(css: String, title: String = "{{ now() }}") = MushroomTitleCardView(
            page,
            LovelaceParser.parseCard(JSONObject().put("type", "custom:mushroom-title-card").put("title", title).put("card_mod", JSONObject().put("style", css))),
        ).also(::layout)

        val v = build(".title { font-size: 5vw !important; letter-spacing: 0.5vw !important; }")
        answers.getValue("{{ now() }}")("Hello")
        idle()
        layout(v)
        val tv = v.title()
        assertEquals(1, subscribes)
        assertTrue(v.followsPageSize)
        assertEquals("Hello", tv.text.toString())
        assertEquals(40f, tv.textSize, 0.06f)
        assertEquals(4f, tv.letterSpacing * tv.textSize, 0.06f)

        viewport.resized(600, 600)
        v.viewportChanged()
        layout(v)
        assertSame("restyles existing TextView in place", tv, v.title())
        assertEquals("does not re-subscribe template on resize", 1, subscribes)
        assertEquals("Hello", tv.text.toString())
        assertEquals(30f, tv.textSize, 0.06f)
        assertEquals(3f, tv.letterSpacing * tv.textSize, 0.06f)

        // Losing non-!important vw rule must not mark the card as viewport-dependent.
        val losing = build(".title { font-size: 5vw; }", title = "Static")
        val losingTv = losing.title()
        assertFalse(losing.followsPageSize)
        assertEquals(24f, losingTv.textSize, 0.06f)
        viewport.resized(1000, 600)
        losing.viewportChanged()
        assertSame(losingTv, losing.title())
        assertEquals(24f, losingTv.textSize, 0.06f)
    }
}
