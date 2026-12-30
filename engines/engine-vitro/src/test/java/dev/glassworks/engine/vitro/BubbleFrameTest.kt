/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.BubbleCardView
import dev.glassworks.engine.vitro.cards.BubbleFrame
import dev.glassworks.engine.vitro.cards.BubblePopUpSheet
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.BubblePopUps
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.HorizontalStackRow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.drawsShadow
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The border and shadow a theme gives Bubble's cards (#3858). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class BubbleFrameTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("switch.fan", "off", mapOf("friendly_name" to "Fan")))
        putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den")))
    }

    private fun themes(vars: Map<String, String>) = ThemeCatalog("mine", themes = mapOf("mine" to ThemeCatalog.ThemeDefinition(vars)))
    private fun theme(vars: Map<String, String> = emptyMap()) = ThemeResolver.resolve(themes(vars), true, "mine")
    private fun frame(type: String, vars: Map<String, String>) = BubbleFrame.of(type, theme(vars))
    private fun frame(type: String, name: String, value: String) = frame(type, mapOf(name to value))
    private fun border(css: String) = frame("button", "bubble-border", css).border?.let { it.width to it.color }

    private fun context(vars: Map<String, String>) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = theme(vars), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private val button = """{"type": "custom:bubble-card", "card_type": "button", "entity": "switch.fan"}"""
    private val separator = """{"type": "custom:bubble-card", "card_type": "separator", "name": "Den"}"""
    private val player = """{"type": "custom:bubble-card", "card_type": "media-player", "entity": "media_player.den"}"""

    @Test @Config(qualifiers = "tvdpi") fun conditionalStylesInAStackAtTvdpi() = compareStyles(grid = false)
    @Test @Config(qualifiers = "420dpi") fun conditionalStylesInAStackAt420dpi() = compareStyles(grid = false)
    @Test @Config(qualifiers = "tvdpi") fun conditionalStylesInAGridAtTvdpi() = compareStyles(grid = true)
    @Test @Config(qualifiers = "420dpi") fun conditionalStylesInAGridAt420dpi() = compareStyles(grid = true)

    private fun templateHost(replies: MutableList<(JSONObject) -> Unit>, vars: Map<String, String>): Pair<VitroView, VitroCardContext> {
        val owner = VitroView(activity, store, Color.BLACK)
        val session = owner.useTestSession(testSession(store, subscribeWs = { msg, answer, _ ->
            if (msg.optString("type") == "render_template") replies.add(answer)
            val stop: () -> Unit = {}
            stop
        }))
        val ctx = testContext(activity, store, theme(vars),
            resources = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module")), session = session)
        return owner to ctx
    }

    @Test fun aLateWebCardPaintsItsShadowIntoTheHorizontalStackGap() {
        val replies = mutableListOf<(JSONObject) -> Unit>()
        // A transparent surface draws the theme shadow itself. A plain card_mod shadow
        // belongs to the embedded page and can't exercise the row's clipping here.
        val (owner, ctx) = templateHost(replies, mapOf(
            "ha-card-background" to "transparent", "ha-card-box-shadow" to "0 0 0 4px #0f0",
        ))
        val first = JSONObject(button).put("styles", "{% if true %}\n.bubble-name { color: red }\n{% endif %}")
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"horizontal-stack","cards":[$first,$button]}"""))
        val root = owner.buildCard(config, ctx, false)
        fun layout() {
            ShadowLooper.idleMainLooper()
            root.measure(View.MeasureSpec.makeMeasureSpec(324, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        layout()
        replies.single()(JSONObject().put("result", ".bubble-name { transform: rotate(12deg) }"))
        layout()
        val row = all(root).filterIsInstance<HorizontalStackRow>().single()
        val web = all(row.getChildAt(0)).filterIsInstance<WebIslandCardView>().single()
        assertTrue("the web card paints its theme shadow", web.drawsShadow)
        val pixels = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(pixels))
        assertEquals("web shadow in the gap", Color.GREEN, pixels.getPixel(row.getChildAt(0).right + 1, row.height / 2))
    }

    /** The middle button is 75.2 CSS px. Its shadow paints into the gap before the next card. */
    private fun compareStyles(grid: Boolean) {
        val css = ".bubble-name { color: #ef0066 }"
        val dp = activity.resources.displayMetrics.density
        fun drawGroup(conditional: Boolean, mod: Boolean): Pair<List<List<Number>>, Bitmap> {
            val replies = mutableListOf<(JSONObject) -> Unit>()
            val (owner, ctx) = templateHost(replies, mapOf("bubble-box-shadow" to "0 4px 0 1px #0f0"))
            val style = if (conditional) "{% if true %}\n$css\n{% endif %}" else css
            val middle = JSONObject(button).put("styles", style).put("card_layout", "large").put("rows", 1.3)
            if (mod) middle.put("card_mod", JSONObject().put("style", "ha-card { border: 6px solid #ff0000; padding: 2px; }"))
            val layout = if (grid) """"type":"grid","columns":1,"square":false"""
                else """"type":"vertical-stack""""
            fun buildGroup(): View {
                val config = LovelaceParser.parseCard(JSONObject("""{$layout,"cards":[$button,$middle,$button]}"""))
                return owner.buildCard(config, ctx, false)
            }
            fun layoutGroup(root: View): ViewGroup {
                ShadowLooper.idleMainLooper()
                root.measure(View.MeasureSpec.makeMeasureSpec((324 * dp).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                return all(root).filterIsInstance<ViewGroup>().single { if (grid) it is GridCardLayout else it is ExactStackColumn }
            }
            val root = buildGroup()
            val row = layoutGroup(root)
            if (row is GridCardLayout) assertFalse(row.square)
            if (conditional) {
                replies.single()(JSONObject().put("result", css))
                layoutGroup(root)
            }
            val boxes = (0..2).map { i ->
                val child = row.getChildAt(i)
                // A grid can stretch its cards after recording their own heights.
                val own = (child.layoutParams as? GridCardLayout.CellParams)?.own
                val exact = own?.exact ?: ExactHeight.of(child, child.measuredHeight)
                val main = own?.main ?: ExactHeight.mainOf(child, child.measuredHeight)
                assertTrue("fraction lost on child $i: ${child.javaClass.simpleName} ($conditional, $mod)", exact.isFinite())
                listOf<Number>(child.top, child.bottom, child.measuredHeight, exact, main)
            }
            val pixels = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
            row.draw(Canvas(pixels))
            if (!mod) assertEquals("shadow in the gap", Color.GREEN, pixels.getPixel(row.width / 2, row.getChildAt(1).bottom + 1))
            if (mod) {
                val middleView = row.getChildAt(1)
                val surface = middleView as CardSurface
                assertTrue("border", surface.drawnBorderSides.all { it >= (6 * dp).toInt() })
                assertEquals("padding", ctx.px(2f), surface.paddingTop)
                if (conditional) {
                    val unsupported = ".bubble-name { transform: rotate(12deg) }"
                    replies.single()(JSONObject().put("result", unsupported))
                    layoutGroup(root)
                    val web = all(row).filterIsInstance<WebIslandCardView>().single()
                    assertTrue("native button released", all(row.getChildAt(1)).none { it is BubbleCardView })
                    assertTrue("web frame border", web.drawnBorderSides.all { it >= (6 * dp).toInt() })
                    assertEquals("the page owns its padding", 0, web.cssPaddingBottomPx)
                    assertEquals("no extra padding around web card", row.getChildAt(1).width, web.width)
                    middle.put("styles", unsupported)
                    val direct = layoutGroup(buildGroup())
                    assertTrue(direct.getChildAt(1) is WebIslandCardView)
                    assertEquals(ExactHeight.expected(direct.getChildAt(1)), ExactHeight.expected(middleView))
                    for (i in 0..2) {
                        val expected = direct.getChildAt(i)
                        val actual = row.getChildAt(i)
                        assertEquals("web child $i top", expected.top, actual.top)
                        assertEquals("web child $i bottom", expected.bottom, actual.bottom)
                    }
                }
            }
            return boxes to pixels
        }
        for (mod in listOf(false, true)) {
            val plain = drawGroup(false, mod)
            val styled = drawGroup(true, mod)
            assertEquals("geometry with card_mod=$mod", plain.first, styled.first)
            assertTrue("paint with card_mod=$mod", plain.second.sameAs(styled.second))
        }
    }

    /** The card with 20 px around it, as drawn. */
    private fun draw(json: String, vars: Map<String, String> = emptyMap()): Pair<BubbleCardView, Bitmap> {
        val card = BubbleCardView(context(vars), LovelaceParser.parseCard(JSONObject(json)))
        val page = FrameLayout(activity).apply { setPadding(20, 20, 20, 20); clipChildren = false; clipToPadding = false; addView(card) }
        ShadowLooper.idleMainLooper()
        page.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        return card to Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).also { page.draw(Canvas(it)) }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    @Test fun aBorderIsReadInAnyOrder() {
        for (css in listOf("2px solid #f00", "solid 2px #f00", "#f00 solid 2px")) assertEquals(css, 2f to Color.RED, border(css))
        assertEquals("a width by name", 1f to Color.RED, border("thin solid red"))
        assertEquals("no width is medium", 3f to Color.RED, border("solid red"))
        assertEquals("no color is the text's", theme().primaryTextColor, border("1px solid")?.second)
        for (css in listOf("none", "0", "2px red", "0 solid red", "2px none red")) {
            assertNull(css, border(css)); assertFalse(css, frame("button", "bubble-border", css).unreadable)
        }
    }

    @Test fun aMixedColorIsOneLikeAnyOther() {
        assertEquals(0xFF800080.toInt(), border("2px solid color-mix(in srgb, red, blue)")!!.second)
        assertFalse(frame("button", "bubble-box-shadow", "0 0 4px color-mix(in srgb, red, blue)").unreadable)
    }

    @Test fun whatVitroDoesntDrawIsUnreadable() {
        for (css in listOf("2px dashed red", "1em solid red", "2px solid oklch(0.7 0.1 150)", "2px solid red blue")) {
            assertTrue(css, frame("button", "bubble-border", css).unreadable)
        }
        for (css in listOf("inset 0 0 4px red", "0 0 4px red, inset 0 0 4px red", "0 0 1em red", "0 0 4px oklch(0.7 0.1 150)")) {
            assertTrue(css, frame("button", "bubble-box-shadow", css).unreadable)
        }
        assertFalse("one no browser takes is none", frame("button", "bubble-box-shadow", "0 2 4px red").unreadable)
    }

    @Test fun aTypesOwnComesFirst() {
        val vars = mapOf("bubble-border" to "2px dashed red", "bubble-button-border" to "none", "bubble-media-player-border" to "1px solid red")
        assertFalse(frame("button", vars).unreadable)
        assertNull(frame("button", vars).border)
        assertEquals(1f, frame("media-player", vars).border?.width)
        assertFalse("a separator has none", frame("separator", vars).unreadable)
        assertTrue(frame("pop-up", vars).unreadable)
        assertEquals("the cards around it come before the theme", 5f, BubbleFrame.of("button", theme(vars), mapOf("bubble-button-border" to "5px solid red")).border?.width)
    }

    @Test fun aButtonAndAPlayerHaveTheBorderAndTheShadow() {
        for (card in listOf(button, player)) {
            val (_, plain) = draw(card)
            val (view, drawn) = draw(card, mapOf("bubble-border" to "3px solid #f00", "bubble-box-shadow" to "0 6px 0 2px #0f0"))
            assertEquals("$card takes the same room", plain.height, drawn.height)
            val x = drawn.width / 2
            assertEquals(card, listOf(Color.RED, Color.RED), listOf(drawn.getPixel(x, 20), drawn.getPixel(x, 22)))
            assertFalse("3 px, no more", drawn.getPixel(x, 23) == Color.RED)
            val end = 20 + view.height
            assertEquals("the shadow is 8 px under it", listOf(Color.GREEN, Color.GREEN, 0), listOf(end, end + 7, end + 8).map { drawn.getPixel(x, it) })
            assertEquals("and hidden over it", 0, drawn.getPixel(x, 19))
            assertTrue("no row or layer cuts it", view.contentSpills)
            assertFalse(draw(card).first.contentSpills)
        }
    }

    @Test fun aSeparatorHasOnlyTheShadow() {
        val (view, drawn) = draw(separator, mapOf("bubble-border" to "3px solid #f00", "bubble-box-shadow" to "0 6px 0 2px #0f0"))
        val x = drawn.width / 2
        assertEquals("nothing of it inside", 0, drawn.getPixel(x, 20))
        assertEquals(Color.GREEN, drawn.getPixel(x, 20 + view.height + 7))
    }

    @Test fun theCardsOwnBorderBeatsTheThemes() {
        fun top(css: String) = draw(button.dropLast(1) + """, "styles": ".bubble-button-card-container { border: $css }"}""", mapOf("bubble-border" to "3px solid #f00")).second.run { getPixel(width / 2, 20) }
        assertEquals(Color.BLUE, top("1px solid #00f"))
        assertFalse("none is none", top("none") == Color.RED)
    }

    @Test fun aPopUpHasItsOwnBorderAndItsCloseButtonToo() {
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#den", "name": "Den", "cards": [$button]}]}"""))
        val popUp = BubblePopUps.of(view).values.first()
        fun sheet(vars: Map<String, String>) = BubblePopUpSheet(context(vars), popUp, View(activity), onClose = {}, onClosed = {})
        fun stroked(v: View) = v.background is LayerDrawable
        for ((vars, has) in listOf(
            emptyMap<String, String>() to (false to false),
            mapOf("bubble-border" to "1px solid red") to (true to true),
            mapOf("bubble-border" to "1px solid red", "bubble-pop-up-border" to "none") to (false to false),
            mapOf("bubble-pop-up-border" to "none", "bubble-pop-up-close-button-border" to "1px solid red") to (false to true),
        )) assertEquals(vars.toString(), has, sheet(vars).let { stroked(it.shell) to stroked(it.closeButton) })
        assertNotNull("its header's shadow is the sheet's to draw", sheet(mapOf("bubble-box-shadow" to "0 0 4px red")).header?.castShadow)
    }

    @Test fun aBorderVitroDoesntDrawMakesItAWebCardAndItsPopUpTheFrontends() {
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#den", "name": "Den", "cards": [$separator]}"""
        val host = VitroView(activity, store, Color.BLACK)
        host.holdFirstBuildForStatesMs = 0
        host.useTestSession(accessToken = { FakeHaServer.TOKEN })
        host.resourcesList = listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module"))
        host.setThemes(themes(mapOf("bubble-border" to "1px solid red")))
        host.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"cards": [$button, $separator, $popUp]}]}""")), null)
        fun cards(): Triple<Int, Int, Boolean> {
            ShadowLooper.idleMainLooper()
            val shown = all(host)
            return Triple(shown.count { it is BubbleCardView }, shown.count { it is WebIslandCardView }, host.popUps.draws(host.dashboard!!.views[0], "https://ha.example/lovelace/0#den"))
        }
        assertEquals(Triple(2, 0, true), cards())
        host.setThemes(themes(mapOf("bubble-border" to "1px dashed red")))
        assertEquals("the separator has no border", Triple(1, 1, false), cards())
        assertEquals("counted", 1, host.lastMetrics.webIslandCards)
        host.setThemes(themes(emptyMap()))
        assertEquals(Triple(2, 0, true), cards())
    }
}
