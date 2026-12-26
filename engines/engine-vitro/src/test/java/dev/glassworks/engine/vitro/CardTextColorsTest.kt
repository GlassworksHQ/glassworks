/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.StateLabelView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardTextColorsTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Desk")))
        putLocal(EntityState("sensor.a", "12", mapOf("friendly_name" to "Reading")))
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk lamp")))
    }
    private val answers = mutableMapOf<String, (String) -> Unit>()
    private val view = VitroView(activity, store, Color.BLACK)
    private val session = view.useTestSession(subscribeTemplate = { text, answer -> answers[text] = answer; { answers.remove(text) } })
    private val ctx = testContext(activity, store, session = session)
    private fun card(json: String) = view.buildCard(LovelaceParser.parseCard(JSONObject(json)), ctx, false)
    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()
    private fun View.text(name: String) = all<TextView>().first { it.text.toString() == name }.currentTextColor
    private fun answer(name: String, css: String) {
        answers.entries.single { name in it.key }.value(css)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun bothTileLinesTakeThePrimaryTextColorEvenWithAnIgnoredTheme() {
        val root = card("""{"type":"vertical-stack","card_mod":{"style":":host { --primary-text-color:#ff5252; }"},"cards":[
            {"type":"tile","entity":"light.desk"},
            {"type":"tile","entity":"light.desk","theme":"Vitro Glass"},
            {"type":"tile","entity":"light.desk","theme":"Vitro Mirror"}]}""")
        val tiles = root.all<TileCardView>()
        assertEquals(3, tiles.size)
        for (tile in tiles) {
            assertEquals(0xffff5252.toInt(), tile.titleView.currentTextColor)
            assertEquals(0xffff5252.toInt(), tile.stateView.currentTextColor)
            for (line in listOf(tile.titleView, tile.stateView)) {
                line.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY), 0)
                line.layout(0, 0, 240, line.measuredHeight)
                val bitmap = Bitmap.createBitmap(line.width, line.height, Bitmap.Config.ARGB_8888)
                line.draw(Canvas(bitmap))
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                assertTrue("the letters of ${line.text} are red", pixels.any { it == 0xffff5252.toInt() })
            }
        }
    }

    @Test fun theStackDropsItsColorAndNeitherATileNorItsSiblingKeepsTheOldAnswer() {
        val root = card("""{"type":"vertical-stack","title":"Top","card_mod":{"style":":host { --primary-text-color: {{ outer }}; }"},"cards":[
            {"type":"tile","entity":"switch.a","card_mod":{"style":"ha-card { --ha-tile-info-secondary-color: blue; }"}},
            {"type":"grid","card_mod":{"style":":host { --primary-text-color: red; }"},"cards":[{"type":"tile","entity":"switch.a"}]},
            {"type":"tile","entity":"switch.a","card_mod":{"style":"{% if inner %} ha-card { --primary-text-color: lime; } {% endif %}"}}]}""")
        val tiles = root.all<TileCardView>()
        fun check(top: Int, last: Int) {
            assertEquals(top, root.text("Top"))
            assertEquals(listOf(top, Color.RED, last), tiles.map { it.titleView.currentTextColor })
            assertEquals(listOf(Color.BLUE, Color.RED, last), tiles.map { it.stateView.currentTextColor })
        }
        answer("outer", ":host { --primary-text-color: red; }")
        answer("inner", "ha-card { --primary-text-color: lime; }")
        check(Color.RED, Color.GREEN)
        answer("outer", ":host { --primary-text-color: cyan; }")
        check(Color.CYAN, Color.GREEN)
        answer("inner", "")
        check(Color.CYAN, Color.CYAN)
        answer("outer", "ha-card { --primary-text-color: blue; }")
        check(ctx.theme.primaryTextColor, ctx.theme.primaryTextColor)
        releaseBuildListeners(root)
        assertTrue(answers.isEmpty())
    }

    @Test fun cardTitleAndBothKindsOfRowsFollowTheStack() {
        val root = card("""{"type":"horizontal-stack","card_mod":{"style":":host { --primary-text-color: {{ rows }}; }"},"cards":[
            {"type":"entities","title":"Devices","entities":["switch.a",{"entity":"sensor.a","secondary_info":"entity-id"}]}]}""")
        val row = root.all<EntityRowView>().single()
        answer("rows", ":host { --primary-text-color: red; --secondary-text-color: blue; --state-switch-active-color: lime; }")
        root.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        root.layout(0, 0, 440, root.measuredHeight)
        assertEquals(Color.RED, root.text("Devices"))
        assertEquals(Color.RED, root.text("Reading"))
        assertEquals(Color.BLUE, root.text("sensor.a"))
        assertEquals(Color.RED, row.drawnTexts().first().paint.color)
        assertEquals(Color.GREEN, row.iconColor)
        answer("rows", "")
        assertEquals(ctx.theme.primaryTextColor, root.text("Devices"))
        assertEquals(ctx.theme.secondaryTextColor, root.text("sensor.a"))
        assertEquals(ctx.theme.primaryTextColor, row.drawnTexts().first().paint.color)
    }

    @Test fun aTileCreatedAfterAnAnswerStartsWithItAndLosesItWhenWithdrawn() {
        val root = card("""{"type":"grid","columns":1,"card_mod":{"style":":host { --primary-text-color: {{ shade }}; }"},"cards":[
          {"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
           "filter":{"include":[{"domain":"switch","state":"off","options":{"type":"tile"}}]}}]}""")
        activity.setContentView(root)
        answer("shade", ":host { --primary-text-color: cyan; --state-switch-inactive-color: lime; }")
        assertTrue(root.all<TileCardView>().isEmpty())
        store.putLocal(EntityState("switch.a", "off", mapOf("friendly_name" to "Desk")))
        shadowOf(Looper.getMainLooper()).idle()
        val tile = root.all<TileCardView>().single()
        assertEquals(Color.CYAN, tile.titleView.currentTextColor)
        assertEquals(Color.GREEN, tile.tileColor(store["switch.a"]))
        answer("shade", "")
        assertEquals(ctx.theme.primaryTextColor, tile.titleView.currentTextColor)
        assertEquals(ctx.theme.stateInactiveColor, tile.tileColor(store["switch.a"]))
    }

    @Test fun anElementsVariablesAreLocalAndExplicitTextWins() {
        val root = card("""{"type":"picture-elements","image":"/local/example.png",
          "card_mod":{"style":"ha-card { --primary-text-color: red; --state-icon-color: cyan; }"},"elements":[
          {"type":"state-label","entity":"switch.a","style":{"--primary-text-color":"blue"}},
          {"type":"state-label","entity":"switch.a","style":{"color":"lime"}},
          {"type":"state-label","entity":"switch.a","style":{}},
          {"type":"state-icon","entity":"switch.a","style":{"--state-switch-active-color":"blue"}},
          {"type":"state-icon","entity":"switch.a","state_color":false,"style":{}}]}""")
        assertEquals(listOf(Color.BLUE, Color.GREEN, Color.RED), root.all<StateLabelView>().map { it.label.currentTextColor })
        assertEquals(listOf(Color.BLUE, Color.CYAN), root.all<MdiIconView>().map { it.tintColor })
    }
}
