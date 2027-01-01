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
import dev.glassworks.engine.vitro.cards.BarCardView
import dev.glassworks.engine.vitro.cards.BubbleColors
import dev.glassworks.engine.vitro.cards.BubbleFrame
import dev.glassworks.engine.vitro.cards.BubbleLook
import dev.glassworks.engine.vitro.cards.BubbleStyles
import dev.glassworks.engine.vitro.cards.ChipStyle
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.StateLabelView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.bubbleRowGap
import dev.glassworks.engine.vitro.cards.bubbleRowHeight
import dev.glassworks.engine.vitro.cards.mushroomDisabledColor
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.ThemedBubbles
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackDecision
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.cardGap
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                // A letter's stem needn't cover any pixel whole: the one it covers most is in the text's color.
                val most = pixels.maxByOrNull { it ushr 24 }!!
                assertTrue("the letters of ${line.text} are red: ${Integer.toHexString(most)}", most ushr 24 > 0xe0 && most and 0xffffff == 0xff5252)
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

    @Test fun aLateEntitiesCardReappliesItsThemeAboveTheStacksCurrentAndFutureAnswers() {
        val themes = JSONObject("""{"Page":{"primary-text-color":"#123456","ha-card-border-radius":"8px"},
            "Edge":{"ha-card-border-width":"2px"},"Alias":{"primary-text-color":"var(--brand, #555555)"}}""")
        view.setThemes(ThemeCatalog.parse(JSONObject().put("themes", themes)))
        view.setUserTheme("Page", false)
        val root = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack",
            "card_mod":{"style":":host { --brand: {{ shade }}; }"},"cards":[
            {"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
             "filter":{"include":[{"domain":"switch","state":"off","options":{"type":"entities","title":"Late",
             "theme":"Page","entities":[]}}]}},
            {"type":"entities","theme":"Edge","title":"Edge","entities":[]},
            {"type":"entities","theme":"Alias","title":"Alias","entities":[]},
            {"type":"entities","title":"Plain","entities":[]},
            {"type":"tile","entity":"light.desk","theme":"Page"}]}""")), ctx.withTheme(view.headerTheme()), false)
        activity.setContentView(root)
        answer("shade", ":host { --brand: red; --primary-text-color: cyan; --ha-card-border-radius: 3px; }")
        store.putLocal(EntityState("switch.a", "off", mapOf("friendly_name" to "Desk")))
        shadowOf(Looper.getMainLooper()).idle()
        fun check(alias: Int, plain: Int, radius: Float) {
            assertEquals(0xff123456.toInt(), root.text("Late"))
            assertEquals(0xff141414.toInt(), root.text("Edge"))
            assertEquals(alias, root.text("Alias"))
            assertEquals(plain, root.text("Plain"))
            assertEquals(plain, root.all<TileCardView>().single().titleView.currentTextColor)
            val cards = root.all<CardSurface>().filter { it.cardType == "entities" }
            assertEquals(listOf(8f, radius, radius, radius), cards.map { it.cardTheme.cardBorderRadiusDp })
        }
        check(Color.RED, Color.CYAN, 3f)
        answer("shade", ":host { --brand: lime; --primary-text-color: red; --ha-card-border-radius: 5px; }")
        check(Color.GREEN, Color.RED, 5f)
        answer("shade", "")
        check(0xff555555.toInt(), 0xff123456.toInt(), 8f)
    }

    private fun stack(children: String) = card("""{"type":"vertical-stack",
        "card_mod":{"style":":host { --brand: {{ shade }}; }"},"cards":[$children]}""")

    @Test fun anAliasIsComputedWhereDeclaredWithTheCurrentParentAnswer() {
        val root = stack("""{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: var(--brand, blue); }"}},
            {"type":"grid","cards":[{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --brand: lime; }"}}],
            "card_mod":{"style":":host { --primary-text-color: var(--brand, blue); }"}}""")
        val titles = root.all<TileCardView>().map { it.titleView }
        fun check(color: Int) = assertEquals(listOf(color, color), titles.map { it.currentTextColor })
        check(Color.BLUE)
        answer("shade", ":host { --brand: red; }")
        check(Color.RED)
        answer("shade", ":host { --brand: cyan; }")
        check(Color.CYAN)
        answer("shade", "")
        check(Color.BLUE)
    }

    @Test fun aChildTemplateKeepsTheStacksLiveBackgroundAndRadiusInEitherOrder() {
        val root = stack("""{"type":"entities","entities":[],"card_mod":{"style":"ha-card { background: {{ child }}; }"}}""")
        val card = root.all<CardSurface>().single { it.cardType == "entities" }
        fun check(color: Int?, radius: Float) {
            assertEquals(color, card.activeCardMod.backgroundColor)
            assertEquals(radius, card.cardTheme.cardBorderRadiusDp)
        }
        answer("shade", ":host { --brand: cyan; --ha-card-border-radius: 5px; }")
        answer("child", "ha-card { background: var(--brand, red); }")
        check(Color.CYAN, 5f)
        answer("shade", ":host { --brand: lime; --ha-card-border-radius: 7px; }")
        check(Color.GREEN, 7f)
        answer("child", "ha-card { --brand: blue; background: var(--brand); --ha-card-border-radius: 4px; }")
        check(Color.BLUE, 4f)
        answer("child", "ha-card { background: var(--brand, red); }")
        check(Color.GREEN, 7f)
        answer("shade", "")
        check(Color.RED, 12f)
    }

    @Test fun aThemedCardMasksTheStackVariableWithInitialBeforeComputingItsAlias() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Inner":{"brand":"initial","primary-text-color":"var(--brand, var(--outer, lime))"}}}""")))
        val root = stack("""{"type":"entities","title":"Inner","theme":"Inner","entities":[]}""")
        answer("shade", ":host { --brand: red; --outer: cyan; }")
        assertEquals(Color.CYAN, root.text("Inner"))
        answer("shade", "")
        assertEquals(Color.GREEN, root.text("Inner"))
    }

    @Test fun aStackTemplateCanReadAnActualPageVariable() {
        val root = stack("""{"type":"tile","entity":"light.desk"}""")
        answer("shade", ":host { --primary-text-color: var(--ha-color-red-50, blue); }")
        assertEquals(0xffdc3146.toInt(), root.all<TileCardView>().single().titleView.currentTextColor)
    }

    @Test fun aStackTemplateDoesNotSeeVitrosOwnDefaultAsADeclaration() {
        val root = stack("""{"type":"entities","entities":[]}""")
        answer("shade", ":host { --ha-card-border-width: var(--ha-card-border-radius, 3px); }")
        assertEquals(3f, root.all<CardSurface>().single { it.cardType == "entities" }.cardTheme.cardBorderWidthDp)
    }

    @Test fun unrelatedStackAnswersKeepTheThemedSurfaceAndWithdrawalRestoresIt() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Edge":{"ha-card-border-width":"2px"}}}""")))
        val root = stack("""{"type":"entities","theme":"Edge","entities":[]}""")
        val card = root.all<CardSurface>().single { it.cardType == "entities" }
        answer("shade", ":host { --brand: red; --ha-card-border-radius: 7px; }")
        val background = card.background
        assertEquals(7f, card.cardTheme.cardBorderRadiusDp)
        answer("shade", ":host { --brand: blue; --ha-card-border-radius: 7px; }")
        assertTrue("a color-only change replaced the background", card.background === background)
        answer("shade", ":host { --brand: blue; }")
        assertEquals(12f, card.cardTheme.cardBorderRadiusDp)
    }

    @Test fun aBackgroundVariableOnlyReplacesTheDrawableWhenItsValueChanges() {
        val root = stack("""{"type":"entities","entities":[],"card_mod":{"style":"ha-card { background: var(--tone, red); }"}}""")
        val card = root.all<CardSurface>().single { it.cardType == "entities" }
        answer("shade", ":host { --brand: red; --tone: blue; }")
        val before = card.background
        val style = card.activeCardMod
        assertEquals(Color.BLUE, style.backgroundColor)
        answer("shade", ":host { --brand: lime; --tone: blue; }")
        assertTrue("unrelated variables should not reparse the CSS", card.activeCardMod === style)
        assertTrue("changing brand replaced the background", before === card.background)
        answer("shade", ":host { --brand: lime; --tone: cyan; }")
        assertEquals(Color.CYAN, card.activeCardMod.backgroundColor)
    }

    @Test fun aChildAnswerSeesAnEarlierAnswerAndACycleUsesItsFallback() {
        val root = stack("""{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: {{ child }}; }"}}""")
        val title = root.all<TileCardView>().single().titleView
        answer("shade", ":host { --brand: cyan; }")
        answer("child", "ha-card { --primary-text-color: var(--brand, red); }")
        assertEquals(Color.CYAN, title.currentTextColor)
        answer("child", "ha-card { --brand: var(--x); --x: var(--brand); --primary-text-color: var(--brand, red); }")
        assertEquals(Color.RED, title.currentTextColor)
    }

    @Test fun unsetAndInheritKeepTheStacksCustomProperty() {
        for (keyword in listOf("unset", "inherit")) {
            val root = card("""{"type":"vertical-stack","card_mod":{"style":":host { --primary-text-color:red; }"},
                "cards":[{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: $keyword; }"}}]}""")
            assertEquals(keyword, Color.RED, root.all<TileCardView>().single().titleView.currentTextColor)
        }
    }

    @Test fun anInvalidPrimaryColorInheritsTheParentsColorNotItsCustomProperty() {
        // A vertical stack sets no color of its own. GeckoView inherits the page text here.
        val root = stack("""{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: banana; }"}}""")
        answer("shade", ":host { --primary-text-color: red; }")
        assertEquals(ctx.theme.primaryTextColor, root.all<TileCardView>().single().titleView.currentTextColor)
    }

    @Test fun aSetButUnusableStateColorInheritsTextInsteadOfTryingAnotherVariable() {
        val root = stack("""{"type":"tile","entity":"switch.a","card_mod":{"style":"ha-card { --state-switch-on-color: banana; }"}}""")
        val tile = root.all<TileCardView>().single()
        answer("shade", ":host { --primary-text-color: cyan; --state-switch-active-color: lime; }")
        assertEquals(Color.CYAN, tile.tileColor(store["switch.a"]))
    }

    @Test fun aHeadingAndItsSubtitleFollowTheStack() {
        val root = stack("""{"type":"heading","heading":"Kitchen","icon":"mdi:lamp"},
            {"type":"heading","heading":"Lights","heading_style":"subtitle"}""")
        answer("shade", ":host { --primary-text-color: cyan; --secondary-text-color: red; }")
        assertEquals(Color.CYAN, root.text("Kitchen"))
        assertEquals(Color.CYAN, root.all<MdiIconView>().first().tintColor)
        assertEquals(Color.RED, root.text("Lights"))
        answer("shade", "")
        assertEquals(ctx.theme.primaryTextColor, root.text("Kitchen"))
    }

    @Test fun aPictureBadgeTitleUsesTheElementsAndThenTheStacksColor() {
        val before = dev.glassworks.engine.vitro.ui.ImageLoads.startedSince(0)
        val root = stack("""{"type":"picture-elements","camera_image":"camera.floor_plan","elements":[
            {"type":"state-badge","entity":"switch.a","style":{"--primary-text-color":"blue"}},
            {"type":"state-badge","entity":"switch.a","style":{}}]}""")
        answer("shade", ":host { --primary-text-color: cyan; }")
        assertEquals(listOf(Color.BLUE, Color.CYAN), root.all<PictureStateBadge>().map { it.textPaints.first().color })
        assertEquals(before, dev.glassworks.engine.vitro.ui.ImageLoads.startedSince(0))
    }

    @Test fun attributeValuesKeepTheirColorAcrossUpdatesAndLinksKeepTheirOwnColor() {
        fun put(value: String) = store.putLocal(EntityState("sensor.a", "12", mapOf("source" to value)))
        val address = "https://example.org"
        put(address)
        val root = stack("""{"type":"entities","entities":[{"type":"attribute","entity":"sensor.a","attribute":"source","name":"Source"}]}""")
        activity.setContentView(root)
        answer("shade", ":host { --primary-text-color: red; }")
        val link = root.text(address)
        assertTrue(link != Color.RED)
        put("Second")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Color.RED, root.text("Second"))
        put(address)
        shadowOf(Looper.getMainLooper()).idle()
        answer("shade", ":host { --primary-text-color: cyan; }")
        assertEquals(link, root.text(address))
    }

    @Test fun aCoverAndSelectRepaintWithoutWaitingForAStateChange() {
        store.putLocal(EntityState("cover.blind", "closed", mapOf("supported_features" to 3)))
        store.putLocal(EntityState("input_select.mode", "Eco", mapOf("options" to listOf("Eco", "Boost"))))
        val root = stack("""{"type":"tile","entity":"cover.blind","features":[{"type":"cover-open-close"}]},
            {"type":"tile","entity":"input_select.mode","features":[{"type":"select-options"}]}""")
        val (blind, mode) = root.all<TileCardView>()
        answer("shade", ":host { --primary-text-color: red; }")
        assertTrue(blind.all<MdiIconView>().any { it.tintColor == Color.RED })
        assertTrue(mode.all<TextView>().filter { it.text.toString() == "Eco" }.let { it.size >= 2 && it.all { v -> v.currentTextColor == Color.RED } })
    }

    @Test fun aBrightnessFeatureFollowsTheAnswerWithoutAStateChange() {
        store.putLocal(EntityState("light.desk", "on", mapOf("brightness" to 200, "supported_color_modes" to listOf("brightness"))))
        val root = stack("""{"type":"tile","entity":"light.desk","features":[{"type":"light-brightness"}]}""")
        val slider = root.all<HaHorizontalSliderView>().single()
        answer("shade", ":host { --state-light-active-color: red; }")
        slider.measure(View.MeasureSpec.makeMeasureSpec(280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(42, View.MeasureSpec.EXACTLY))
        slider.layout(0, 0, 280, slider.measuredHeight)
        val bitmap = Bitmap.createBitmap(280, slider.height, Bitmap.Config.ARGB_8888)
        slider.draw(Canvas(bitmap))
        assertEquals(Color.RED, bitmap.getPixel(80, slider.height / 2))
    }

    @Test fun anElementsVariablesAreLocalAndExplicitTextWins() {
        val before = dev.glassworks.engine.vitro.ui.ImageLoads.startedSince(0)
        val root = card("""{"type":"picture-elements","camera_image":"camera.floor_plan",
          "card_mod":{"style":"ha-card { --primary-text-color: red; --state-icon-color: cyan; }"},"elements":[
          {"type":"state-label","entity":"switch.a","style":{"--primary-text-color":"blue"}},
          {"type":"state-label","entity":"switch.a","style":{"color":"lime"}},
          {"type":"state-label","entity":"switch.a","style":{}},
          {"type":"state-icon","entity":"switch.a","style":{"--state-switch-active-color":"blue"}},
          {"type":"state-icon","entity":"switch.a","state_color":false,"style":{}}]}""")
        assertEquals(listOf(Color.BLUE, Color.GREEN, Color.RED), root.all<StateLabelView>().map { it.label.currentTextColor })
        assertEquals(listOf(Color.BLUE, Color.CYAN), root.all<MdiIconView>().map { it.tintColor })
        assertEquals(before, dev.glassworks.engine.vitro.ui.ImageLoads.startedSince(0))
    }

    @Test fun aFreshChildAnswerUsesItsFallbackUntilTheStackAnswers() {
        val root = stack("""{"type":"entities","entities":[],"card_mod":{"style":"ha-card { background: {{ child }}; }"}}""")
        val card = root.all<CardSurface>().single { it.cardType == "entities" }
        answer("child", "ha-card { background: var(--brand, red); }")
        assertEquals(Color.RED, card.activeCardMod.backgroundColor)
        answer("shade", ":host { --brand: cyan; --ha-card-border-radius: 5px; }")
        assertEquals(Color.CYAN, card.activeCardMod.backgroundColor)
        assertEquals(5f, card.cardTheme.cardBorderRadiusDp)
        answer("child", "ha-card { background: var(--brand, lime); }")
        assertEquals(Color.CYAN, card.activeCardMod.backgroundColor)
        answer("shade", "")
        assertEquals(Color.GREEN, card.activeCardMod.backgroundColor)
        assertEquals(12f, card.cardTheme.cardBorderRadiusDp)
    }

    @Test fun aThemedChildKeepsItsInitialSurfaceUntilTheStackChangesItsShape() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Edge":{"ha-card-border-width":"2px"}}}""")))
        val root = stack("""{"type":"entities","theme":"Edge","entities":[]}""")
        val card = root.all<CardSurface>().single { it.cardType == "entities" }
        val initial = card.cardScope.theme
        assertEquals(2f, initial.cardBorderWidthDp)
        assertTrue(card.cardTheme === initial)
        assertEquals(null, card.activeCardCss)
        answer("shade", ":host { --brand: blue; }")
        assertTrue(card.cardTheme === initial)
        assertEquals(null, card.activeCardCss)
        answer("shade", ":host { --ha-card-border-radius: 7px; }")
        val applied = card.cardTheme
        assertEquals(7f, applied.cardBorderRadiusDp)
        answer("shade", ":host { --ha-card-border-radius: 7px; --brand: red; }")
        assertTrue("an unrelated answer restyled the card", card.cardTheme === applied)
    }

    @Test fun aLiveMaskHidesThePagesHeaderColor() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Page":{"ha-card-header-color":"red",
            "primary-text-color":"#123456"}}}""")))
        view.setUserTheme("Page", false)
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},
            "cards":[{"type":"entities","title":"Title","entities":[]}]}"""))
        val root = view.buildCard(config, ctx.withTheme(view.headerTheme()), false)
        assertEquals(Color.RED, root.text("Title"))
        answer("shade", ":host { --ha-card-header-color: initial; }")
        assertEquals(0xff123456.toInt(), root.text("Title"))
        answer("shade", "")
        assertEquals(Color.RED, root.text("Title"))
    }

    @Test fun aSideWithoutAColorFollowsTheCurrentText() {
        val root = stack("""{"type":"entities","entities":[],"card_mod":{"style":"ha-card { border-left: 4px solid; }"}}""")
        val child = root.all<CardSurface>().single { it.cardType == "entities" }
        answer("shade", ":host { --primary-text-color: red; }")
        assertEquals(Color.RED, child.activeCardMod.borderSides?.left?.color)
    }

    @Test fun anAliasOnTheChildIsComparedInTheSameScopeOnTheNextAnswer() {
        val root = stack("""{"type":"entities","entities":[],"card_mod":{"style":"ha-card { {{ child }} }"}}""")
        val child = root.all<CardSurface>().single { it.cardType == "entities" }
        answer("shade", ":host { --brand: red; --tone: blue; }")
        answer("child", "ha-card { --brand: var(--tone); background: var(--brand); }")
        val first = child.activeCardMod
        assertEquals(Color.BLUE, first.backgroundColor)
        answer("shade", ":host { --brand: red; --tone: blue; --other: 1; }")
        assertTrue(first === child.activeCardMod)
        answer("shade", ":host { --brand: red; --tone: cyan; }")
        assertEquals(Color.CYAN, child.activeCardMod.backgroundColor)
    }

    @Test fun childrenReadTheWrappersCurrentColor() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Bad":{"primary-text-color":"banana"}}}""")))
        val child = """{"type":"entities","title":"Inside","theme":"Bad","entities":[]}"""
        for (type in listOf("custom:vertical-stack-in-card", "custom:mod-card", "custom:stack-in-card")) {
            val slot = if (type == "custom:mod-card") """"card":$child""" else """"cards":[$child]"""
            for (color in listOf("", "color: #123456;")) {
                val root = stack("""{"type":"$type",$slot,"card_mod":{"style":"ha-card { $color }"}}""")
                answer("shade", ":host { --primary-text-color: #ddaa88; }")
                assertEquals(type, if (color.isEmpty()) 0xffddaa88.toInt() else 0xff123456.toInt(), root.text("Inside"))
                releaseBuildListeners(root)
            }
        }
    }

    @Test fun alternatingThemesShareTheirLiveDeclarationsAndResolveRelativeColors() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"A":{"primary-text-color":"rgb(from var(--brand) r g b / 0.5)"},
            "B":{"primary-text-color":"var(--brand)"}}}""")))
        val root = stack(listOf("A", "B", "A", "B").joinToString(",") {
            """{"type":"entities","title":"$it","theme":"$it","entities":[]}"""
        })
        val scopes = root.all<CardSurface>().filter { it.cardType == "entities" }.map { it.cardScope.colors }
        answer("shade", ":host { --brand: #ff0000; }")
        assertEquals(0x80ff0000.toInt(), root.text("A"))
        assertEquals(Color.RED, root.text("B"))
        assertEquals(2, scopes.toSet().size)
    }

    @Test fun anotherDashboardReleasesThePreviousThemes() {
        fun dashboard() = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[]}]}"""))
        view.setDashboard(dashboard(), null)
        val old = view.themes()
        view.setDashboard(dashboard(), null)
        assertTrue(old !== view.themes())
    }

    @Test fun maskedNamesTakeTheNextStackGapAndThePictureColorFallback() {
        ctx.cardVars = mapOf("brand" to "initial", "vertical-stack-card-gap" to "initial", "stack-card-gap" to "20px")
        assertEquals(20, view.cardGap(ctx, "vertical-stack-card-gap", "stack-card-gap"))
        assertEquals(Color.RED, HaStateColor.rawCssColor(ctx, "var(--brand, red)"))
    }

    @Test fun theInnerStackUsesTheFallbackGapToo() {
        val root = card("""{"type":"custom:stack-in-card","card_mod":{"style":
            "ha-card { --vertical-stack-card-gap: var(--missing); --stack-card-gap: 20px; }"},
            "cards":[{"type":"entities","title":"One","entities":[]},{"type":"entities","title":"Two","entities":[]}]}""")
        root.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, 400, root.measuredHeight)
        val children = root.all<StackInCardView>().single().children
        assertEquals(20, children[1].top - children[0].bottom)
    }

    @Test fun anAnswerCanSetAndWithdrawTheWrappersOwnTextColor() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Bad":{"primary-text-color":"initial"}}}""")))
        val root = stack("""{"type":"custom:stack-in-card","card_mod":{"style":"ha-card { {{ wrap }} }"},
            "cards":[{"type":"entities","title":"Inside","theme":"Bad","entities":[]}]}""")
        answer("shade", ":host { --primary-text-color: red; }")
        answer("wrap", "ha-card { color: cyan; }")
        assertEquals(Color.CYAN, root.text("Inside"))
        answer("wrap", "")
        assertEquals(Color.RED, root.text("Inside"))
    }

    @Test fun aStaticModCardPassesItsColorToAChildWithAnInvalidThemeColor() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Bad":{"primary-text-color":"banana"}}}""")))
        val root = card("""{"type":"custom:mod-card","card_mod":{"style":"ha-card { color: #123456; }"},
            "card":{"type":"entities","title":"Inside","theme":"Bad","entities":[]}}""")
        assertEquals(0xff123456.toInt(), root.text("Inside"))
    }

    @Test fun aMaskedBubbleColorUsesTheNextBackground() {
        ctx.cardVars = mapOf("bubble-button-main-background-color" to "initial", "bubble-main-background-color" to "red")
        assertEquals(Color.RED, BubbleColors(ctx).mainBackground())
    }

    @Test fun aMaskedBarColorUsesItsFallback() {
        ctx.cardVars = mapOf("brand" to "initial")
        val bar = card("""{"type":"custom:bar-card","entity":"sensor.a"}""").all<BarCardView>().single()
        assertEquals(Color.RED, bar.barColor("var(--brand, red)"))
    }

    @Test fun aMaskedChipHeightUsesTheMushroomVariable() {
        ctx.cardVars = mapOf("chip-height" to "initial", "mush-chip-height" to "56px")
        assertEquals(56f, ChipStyle.resolve(ctx, emptyMap()).height)
    }

    @Test fun aHeadingReadsTheColorFallbackWhenTheOuterVariableIsMasked() {
        ctx.cardVars = mapOf("ink" to "initial")
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Desk",
            "card_mod":{"style":"ha-card { --primary-text-color: var(--ink, red); }"}}"""))
        assertEquals(Color.RED, HeadingCardView(ctx, config).text("Desk"))
    }

    @Test fun aMaskedHeadingHeightUsesItsFallback() {
        ctx.cardVars = mapOf("tall" to "initial")
        val root = card("""{"type":"heading","heading":"Desk","card_mod":{"style":"ha-card { height: var(--tall, 48px); }"}}""")
        assertEquals(48, root.all<HeadingCardView>().single().minimumHeight)
    }

    @Test fun aTemplatedModCardDoesNotPaintItsUnansweredColorAndFollowsEmptyAnswers() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{
            "Page":{"primary-text-color":"#ffdd99","modes":{"light":{},"dark":{}}},
            "Bad":{"primary-text-color":"banana"}}}""")))
        view.setUserTheme("Page", true)
        val themed = ctx.withTheme(view.themes().profile)
        val root = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"custom:mod-card",
            "card_mod":{"style":"ha-card { {% if is_state('sensor.x','on') %}color: #123456;{% endif %} }"},
            "card":{"type":"entities","title":"Inside","theme":"Bad","entities":[]}}""")), themed, false)
        assertEquals(0xffffdd99.toInt(), root.text("Inside"))
        answer("sensor.x", "")
        assertEquals(0xffffdd99.toInt(), root.text("Inside"))
        answer("sensor.x", "ha-card { color: #123456; }")
        assertEquals(0xff123456.toInt(), root.text("Inside"))
        answer("sensor.x", "")
        assertEquals(0xffffdd99.toInt(), root.text("Inside"))
    }

    @Test fun maskedOuterVariablesKeepBubbleNativeAndUseTheirFallbacks() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Page":{"brand":"#226633",
            "bubble-button-border":"1px dashed red","card-background-color":"red","ha-card-background":"blue",
            "modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Page", true)
        val dash = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[{
            "type":"vertical-stack",
            "card_mod":{"style":":host { --bubble-button-border: var(--missing); --bubble-box-shadow: var(--missing); --brand: var(--missing); }"},
            "cards":[{"type":"custom:bubble-card","card_type":"button","entity":"light.desk",
                "card_mod":{"style":":host { --bubble-button-border: var(--brand, 1px solid green); }"},
                "styles":".bubble-button-card-container { background: var(--brand, #112233); }"}]}]}]}"""))
        val v = dash.views.single()
        assertEquals(emptyList<ThemedBubbles.Web>(), ThemedBubbles.of(v, IslandScripts.of(emptyList())).web(view.themes(), v))
        val theme = view.themes().profile
        assertFalse(BubbleFrame.of("button", theme, mapOf("bubble-button-border" to "initial")).unreadable)
        val bubble = v.cards.single().childCards.single()
        val look = BubbleLook.of(bubble, theme, mapOf("brand" to "initial"))
        assertFalse(look.unreadable)
        assertEquals(0xff112233.toInt(), look.background(BubbleStyles.CONTAINER))
        val maskedIcon = ctx.withTheme(theme).apply { cardVars = mapOf("card-background-color" to "initial") }
        assertEquals(Color.BLUE, BubbleColors(maskedIcon).iconBackground())
    }

    @Test fun maskedCardVarsDoNotLeakToButtonMarkdownMushroomOrBubbleRows() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Page":{
            "brand":"#226633","markdown-link-color":"#226633","primary-color":"#112233",
            "mush-rgb-disabled":"10, 20, 30","row-height":"90px","ha-section-grid-row-height":"64px",
            "row-gap":"24px","ha-section-grid-row-gap":"16px",
            "modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Page", true)
        val themed = ctx.withTheme(view.themes().profile)
        themed.viewType = "sections"
        assertEquals(64f, bubbleRowHeight(themed))
        assertEquals(16f, bubbleRowGap(themed))
        themed.cardVars = mapOf(
            "brand" to "initial",
            "markdown-link-color" to "initial",
            "mush-rgb-disabled" to "initial",
            "row-height" to "initial",
            "row-gap" to "initial",
        )
        val button = CustomButtonCardView(themed, LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:button-card","entity":"light.desk","styles":{"card":[{"background":"var(--brand, #445566)"}]}}""")))
        assertEquals(0xff445566.toInt(), button.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertFalse(BubbleFrame.ofCloseButton(themed.theme, mapOf("bubble-pop-up-close-button-border" to "initial")).unreadable)
        val mdCustom = MarkdownRenderer(themed).defaultRootStyle().custom
        assertEquals("#112233", MdCascade.resolveVars("var(--markdown-link-color, var(--primary-color))", mdCustom, themed.theme.vars))
        assertEquals(Color.rgb(111, 111, 111), mushroomDisabledColor(themed))
        assertEquals(56f, bubbleRowHeight(themed))
        assertEquals(8f, bubbleRowGap(themed))
    }

    @Test fun anUnansweredJinjaCustomPropertyDoesNotLeakIntoChildren() {
        // #4791: a conditional custom property in a card_mod template must not enter static cardVars before HA answers.
        val modCard = card("""{"type":"custom:mod-card",
            "card_mod":{"style":"ha-card { {% if condition %} --brand: red; {% endif %} }"},
            "card":{"type":"vertical-stack","cards":[
                {"type":"custom:button-card","entity":"light.desk","styles":{"card":[{"background":"var(--brand, #445566)"}]}},
                {"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: var(--brand, #445566); }"}}]}}""")
        val button = modCard.all<CustomButtonCardView>().single()
        val tile = modCard.all<TileCardView>().single()
        assertEquals("button-card before answer", 0xff445566.toInt(), button.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("tile before answer", 0xff445566.toInt(), tile.titleView.currentTextColor)
        assertEquals("not in child cardVars", null, tile.cardScope.cardVars["brand"])
        // Live template answers update cards that follow LiveColors, including button-card (#4834).
        answer("condition", "ha-card { --brand: cyan; }")
        assertEquals("button-card after answer", Color.CYAN, button.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("tile after answer", Color.CYAN, tile.titleView.currentTextColor)
        answer("condition", "")
        assertEquals("button-card after empty answer", 0xff445566.toInt(), button.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("tile after empty answer", 0xff445566.toInt(), tile.titleView.currentTextColor)

        val stack = card("""{"type":"vertical-stack",
            "card_mod":{"style":":host { {% if stack_flag %} --brand: red; {% endif %} }"},
            "cards":[
                {"type":"custom:button-card","entity":"light.desk","styles":{"card":[{"background":"var(--brand, #445566)"}]}},
                {"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: var(--brand, #445566); }"}}]}""")
        val stackButton = stack.all<CustomButtonCardView>().single()
        val stackTile = stack.all<TileCardView>().single()
        assertEquals("stack button before answer", 0xff445566.toInt(), stackButton.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("stack tile before answer", 0xff445566.toInt(), stackTile.titleView.currentTextColor)
        answer("stack_flag", ":host { --brand: cyan; }")
        assertEquals("stack button after answer", Color.CYAN, stackButton.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("stack tile after answer", Color.CYAN, stackTile.titleView.currentTextColor)
        answer("stack_flag", "")
        assertEquals("stack button after empty answer", 0xff445566.toInt(), stackButton.all<CardSurface>().single().activeCardMod.backgroundColor)
        assertEquals("stack tile after empty answer", 0xff445566.toInt(), stackTile.titleView.currentTextColor)

        // Class-matched theme card-mod-card declarations still apply before the card's own Jinja template answers.
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Themed":{
            "card-mod-theme":"Themed","card-mod-card":":host(.type-custom-mod-card) ha-card { --from-theme: lime; }","modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Themed", true)
        val themedMod = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"custom:mod-card",
            "card_mod":{"style":"ha-card { {% if themed_flag %} --brand: red; {% endif %} }"},
            "card":{"type":"tile","entity":"light.desk"}}""")), ctx.withTheme(view.headerTheme()), false)
        val themedTile = themedMod.all<TileCardView>().single()
        assertEquals("lime", themedTile.cardScope.cardVars["from-theme"])
        assertEquals(null, themedTile.cardScope.cardVars["brand"])
    }

    @Test fun nestedStacksUseTheNearestLiveLayerAndNonStackWrappersFollowTemplates() {
        val nested = card("""{"type":"vertical-stack",
            "card_mod":{"style":":host { --brand: red; }"},
            "cards":[{"type":"vertical-stack",
                "card_mod":{"style":":host { {% if inner_stack %} --brand: cyan; {% endif %} }"},
                "cards":[{"type":"entities","entities":[],"card_mod":{"style":"ha-card { background: var(--brand, blue); }"}}]}]}""")
        val entities = nested.all<CardSurface>().single { it.cardType == "entities" }
        assertEquals("before inner answer uses outer stack", Color.RED, entities.activeCardMod.backgroundColor)
        answer("inner_stack", ":host { --brand: cyan; }")
        assertEquals("after inner answer uses nearest live layer", Color.CYAN, entities.activeCardMod.backgroundColor)
        answer("inner_stack", "")
        assertEquals("after inner withdrawal restores outer stack", Color.RED, entities.activeCardMod.backgroundColor)

        val swipe = card("""{"type":"custom:swipe-card",
            "card_mod":{"style":":host { {% if swipe_flag %} --brand: cyan; {% endif %} }"},
            "cards":[{"type":"tile","entity":"light.desk","card_mod":{"style":"ha-card { --primary-text-color: var(--brand, #445566); }"}}]}""")
        val swipeTile = swipe.all<TileCardView>().single()
        assertEquals("swipe child before answer", 0xff445566.toInt(), swipeTile.titleView.currentTextColor)
        // A wrapper without an ha-card ignores ha-card { ... } rules and applies :host { ... }.
        answer("swipe_flag", "ha-card { --brand: red; }")
        assertEquals("ha-card rule ignored on wrapper without ha-card", 0xff445566.toInt(), swipeTile.titleView.currentTextColor)
        answer("swipe_flag", ":host { --brand: cyan; }")
        assertEquals("swipe child after :host answer", Color.CYAN, swipeTile.titleView.currentTextColor)
        answer("swipe_flag", "")
        assertEquals("swipe child after withdrawal", 0xff445566.toInt(), swipeTile.titleView.currentTextColor)

        // A heading card has an ha-card in HA, so ha-card { ... } in its own template applies.
        val heading = card("""{"type":"heading","heading":"Room",
            "card_mod":{"style":"ha-card { {% if heading_flag %} --primary-text-color: cyan; {% endif %} }"}}""")
        assertEquals("heading before answer", ctx.theme.primaryTextColor, heading.text("Room"))
        answer("heading_flag", "ha-card { --primary-text-color: cyan; }")
        assertEquals("heading after ha-card template answer", Color.CYAN, heading.text("Room"))
        answer("heading_flag", "")
        assertEquals("heading after withdrawal", ctx.theme.primaryTextColor, heading.text("Room"))

        // A wrapper whose inner surface builds late (shopping-list) claims the subscription once, not twice.
        val countBefore = answers.size
        dev.glassworks.engine.vitro.data.HaDisplay.reset()
        try {
            val shopping = card("""{"type":"shopping-list",
                "card_mod":{"style":"ha-card { {% if shop_flag %} background: cyan; {% endif %} }"}}""")
            assertEquals("no followStack subscription before inner card builds", countBefore, answers.size)
            store.putLocal(EntityState("todo.groceries", "0", mapOf("friendly_name" to "Groceries")))
            dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(
                JSONObject().put("entities", org.json.JSONArray().put(JSONObject().put("ei", "todo.groceries").put("pl", "shopping_list"))),
            )
            store.renotifyAll()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("single subscription once inner TodoListCardView builds", countBefore + 1, answers.size)
            assertTrue(shopping.all<CardSurface>().isNotEmpty())
        } finally {
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
        }
    }

    @Test fun aLateBuiltModCardInheritsAndRefreshesItsStacksLiveColor() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"BadText":{"primary-text-color":"banana","modes":{"light":{},"dark":{}}}}}""")))
        val root = card("""{"type":"vertical-stack","card_mod":{"style":":host { --brand: {{ shade }}; }"},"cards":[
            {"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
             "filter":{"include":[{"domain":"switch","state":"off","options":{
                 "type":"custom:mod-card",
                 "card_mod":{"style":"ha-card { color: var(--brand, red); }"},
                 "card":{"type":"entities","title":"Inside","theme":"BadText","entities":[]}}}]}}]}""")
        activity.setContentView(root)
        answer("shade", ":host { --brand: cyan; }")
        assertTrue(root.all<CardSurface>().none { it.cardType == "entities" })
        store.putLocal(EntityState("switch.late", "off", mapOf("friendly_name" to "Late")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("late-built mod-card starts with stack's live color", Color.CYAN, root.text("Inside"))
        answer("shade", ":host { --brand: lime; }")
        assertEquals("late-built mod-card updates on next stack answer", Color.GREEN, root.text("Inside"))
        answer("shade", "")
        assertEquals("late-built mod-card falls back when stack withdraws", Color.RED, root.text("Inside"))
    }

    @Test fun iconColorFallbackSeesVariablesInheritedFromAStack() {
        fun decision(stackMod: String, cardTheme: String = "") = view.fallbackDecision(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
            {"type":"vertical-stack",$stackMod"cards":[
                {"type":"entities",$cardTheme"entities":[{"entity":"switch.a","color":"amber"}]}]}]}]}""")).views.single())
        assertEquals("direct unsupported stack icon var triggers fallback without themes", "entities",
            decision(""""card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},""")?.cardType)
        assertEquals("direct valid stack icon var stays native", null,
            decision(""""card_mod":{"style":":host { --amber-color: #00ff00; }"},"""))
        // Drawing uses the same outer variables as iconThemeDecision, and updates when a live stack template answers.
        val drawn = card("""{"type":"vertical-stack","card_mod":{"style":":host { --amber-color: #00ff00; }"},
            "cards":[{"type":"entities","entities":[{"entity":"switch.a","color":"amber"}]}]}""")
        assertEquals("entities row draws stack's --amber-color", Color.GREEN, drawn.all<EntityRowView>().single().iconColor)

        val liveIcons = card("""{"type":"vertical-stack","card_mod":{"style":":host { {% if icon_flag %} --amber-color: cyan; {% endif %} }"},
            "cards":[
                {"type":"entities","entities":[{"entity":"switch.a","color":"amber"}]},
                {"type":"glance","entities":[{"entity":"switch.a","color":"amber"}]}]}""")
        val liveRow = liveIcons.all<EntityRowView>().single()
        val liveGlanceIcon = liveIcons.all<dev.glassworks.engine.vitro.cards.GlanceCardView>().single().all<MdiIconView>().single()
        assertEquals("entities amber before answer", 0xFFFFC107.toInt(), liveRow.iconColor)
        assertEquals("glance amber before answer", 0xFFFFC107.toInt(), liveGlanceIcon.tintColor)
        answer("icon_flag", ":host { --amber-color: cyan; }")
        assertEquals("entities amber after live stack answer", Color.CYAN, liveRow.iconColor)
        assertEquals("glance amber after live stack answer", Color.CYAN, liveGlanceIcon.tintColor)
        answer("icon_flag", "")
        assertEquals("entities amber after withdrawal", 0xFFFFC107.toInt(), liveRow.iconColor)
        assertEquals("glance amber after withdrawal", 0xFFFFC107.toInt(), liveGlanceIcon.tintColor)

        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{
            "Card":{"amber-color":"var(--brand, red)","modes":{"light":{},"dark":{}}},
            "Good":{"amber-color":"green","modes":{"light":{},"dark":{}}}}}""")))
        assertEquals("card theme overrides unsupported stack icon var", null,
            decision(""""card_mod":{"style":":host { --amber-color: oklch(0.7 0.1 150); }"},""", """"theme":"Good","""))
        assertEquals("without unsupported stack var stays native", null, decision("", """"theme":"Card","""))
        assertEquals("unsupported stack var triggers icon fallback", "entities",
            decision(""""card_mod":{"style":":host { --brand: oklch(0.7 0.1 150); }"},""", """"theme":"Card",""")?.cardType)
    }

    @Test fun refusedCardIgnoresItsOwnCardModInIconThemeDecision() {
        // Empty theme catalog: a refused entities card renders as HA's error card and ignores its own card_mod.
        val refusedView = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
            {"type":"entities",
             "card_mod":{"style":"ha-card { --amber-color: oklch(0.7 0.1 150); }"},
             "entities":[{"entity":"switch.a","color":"amber"},{}]}]}]}""")).views.single()
        assertEquals("refused card stays native", null, view.fallbackDecision(refusedView))

        val validView = LovelaceParser.parseDashboard(JSONObject("""{"views":[{"cards":[
            {"type":"entities",
             "card_mod":{"style":"ha-card { --amber-color: oklch(0.7 0.1 150); }"},
             "entities":[{"entity":"switch.a","color":"amber"}]}]}]}""")).views.single()
        assertEquals("same card without invalid row falls back", "entities", view.fallbackDecision(validView)?.cardType)
    }

    @Test fun anUnansweredCardModTemplateDoesNotLeakConditionalFontFamily() {
        val defaultFamily = dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(activity)
        val templatedTile = card("""{"type":"tile","entity":"light.desk",
            "card_mod":{"style":"ha-card { {% if font_flag %} font-family: monospace; {% endif %} }"}}""")
        assertEquals("unanswered tile keeps default font-family", defaultFamily,
            dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(templatedTile.context))

        val templatedStack = card("""{"type":"vertical-stack",
            "card_mod":{"style":":host { {% if stack_font %} font-family: monospace; {% endif %} }"},
            "cards":[{"type":"tile","entity":"light.desk"}]}""")
        val stackChild = templatedStack.all<TileCardView>().single()
        assertEquals("unanswered stack does not leak font-family to child", defaultFamily,
            dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(stackChild.context))

        val staticTile = card("""{"type":"tile","entity":"light.desk",
            "card_mod":{"style":"ha-card { font-family: monospace; }"}}""")
        assertEquals("static card_mod font-family still applies", "monospace",
            dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(staticTile.context))

        // Class-matched theme card-mod-card font-family still applies while the card's own Jinja template is unanswered.
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"SerifCard":{
            "card-mod-theme":"SerifCard","card-mod-card":":host(.type-tile) ha-card { font-family: serif; }","modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("SerifCard", false)
        val themedCard = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.desk",
            "card_mod":{"style":"ha-card { {% if theme_font %} font-family: monospace; {% endif %} }"}}""")),
            ctx.withTheme(view.headerTheme()), false)
        assertEquals("theme card-mod-card font-family applies before template answers", "serif",
            dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(themedCard.context))
    }

    @Test fun cardModTextColorColorsEntityRowsAndPictureLabels() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Profile":{
            "primary-text-color":"#7a2e0b","secondary-text-color":"#555555","primary-color":"#1166aa",
            "modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Profile", false)
        val profile = ctx.withTheme(view.headerTheme())
        val profileInk = 0xff7a2e0b.toInt()

        // Entities card: ha-card { color: red } colors inheriting row names/values and special rows,
        // while explicit CSS rules (.card-header, .secondary, section label, weblink) and sibling cards keep theirs.
        val entitiesStack = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack","cards":[
            {"type":"entities","title":"Room","card_mod":{"style":"ha-card { color: red; }"},"entities":[
                "light.desk",
                {"entity":"sensor.a","secondary_info":"entity-id"},
                {"type":"text","name":"Note","text":"Ready"},
                {"type":"button","name":"Trigger","action_name":"Run"},
                {"type":"weblink","name":"Docs","url":"https://example.org"},
                {"type":"section","label":"More"}]},
            {"type":"entities","entities":["light.desk"]}]}""")), profile, false)
        val rows = entitiesStack.all<EntityRowView>()
        assertEquals(2, rows.size)
        entitiesStack.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        entitiesStack.layout(0, 0, 440, entitiesStack.measuredHeight)
        assertEquals("flat row inherits ha-card color", Color.RED, rows[0].drawnTexts().first().paint.color)
        assertEquals("sibling card does not inherit ha-card color", profileInk, rows[1].drawnTexts().first().paint.color)
        assertEquals("full row name inherits ha-card color", Color.RED, entitiesStack.text("Reading"))
        assertEquals("full row state inherits ha-card color", Color.RED, entitiesStack.text("12"))
        assertEquals("secondary info keeps --secondary-text-color", 0xff555555.toInt(), entitiesStack.text("sensor.a"))
        assertEquals("text row name inherits ha-card color", Color.RED, entitiesStack.text("Note"))
        assertEquals("text row value inherits ha-card color", Color.RED, entitiesStack.text("Ready"))
        assertEquals("button row name inherits ha-card color", Color.RED, entitiesStack.text("Trigger"))
        assertEquals("weblink keeps --primary-color", 0xff1166aa.toInt(), entitiesStack.text("Docs"))
        assertEquals("card title keeps --primary-text-color", profileInk, entitiesStack.text("Room"))
        assertEquals("section label keeps --primary-text-color", profileInk, entitiesStack.text("More"))

        // Picture-elements: state-label and icon inherit ha-card color; explicit color wins; invalid substituted color inherits.
        val pic = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements",
            "camera_image":"camera.floor_plan",
            "card_mod":{"style":"ha-card { color: red; --bad: banana; }"},
            "elements":[
                {"type":"state-label","entity":"switch.a","style":{}},
                {"type":"state-label","entity":"switch.a","style":{"color":"blue"}},
                {"type":"state-label","entity":"switch.a","style":{"color":"var(--bad)"}},
                {"type":"state-label","entity":"switch.a","style":{"font-family":"monospace"}},
                {"type":"icon","icon":"mdi:lamp","style":{}},
                {"type":"icon","icon":"mdi:lamp","style":{"color":"lime"}}]}""")), profile, false)
        assertEquals("picture state-label colors", listOf(Color.RED, Color.BLUE, Color.RED, Color.RED),
            pic.all<StateLabelView>().map { it.label.currentTextColor })
        assertEquals("picture icon colors", listOf(Color.RED, Color.GREEN),
            pic.all<MdiIconView>().map { it.tintColor })

        // Templated ha-card { color } updates both entities rows and picture-elements state-labels live.
        val live = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack","cards":[
            {"type":"entities","card_mod":{"style":"ha-card { {% if live_e %} color: red; {% endif %} }"},"entities":["light.desk"]},
            {"type":"picture-elements","camera_image":"camera.floor_plan",
             "card_mod":{"style":"ha-card { {% if live_p %} color: red; {% endif %} }"},
             "elements":[
                 {"type":"state-label","entity":"switch.a","style":{}},
                 {"type":"state-label","entity":"switch.a","style":{"font-family":"monospace"}},
                 {"type":"state-label","entity":"switch.a","style":{"color":"blue"}}]}]}""")), profile, false)
        val liveRow = live.all<EntityRowView>().single()
        val liveLabels = live.all<StateLabelView>()
        live.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        live.layout(0, 0, 440, live.measuredHeight)
        assertEquals("templated entities before answer", profileInk, liveRow.drawnTexts().first().paint.color)
        assertEquals("templated picture before answer", listOf(profileInk, profileInk, Color.BLUE), liveLabels.map { it.label.currentTextColor })
        answer("live_e", "ha-card { color: red; }")
        answer("live_p", "ha-card { color: red; }")
        assertEquals("templated entities after answer", Color.RED, liveRow.drawnTexts().first().paint.color)
        assertEquals("templated picture after answer", listOf(Color.RED, Color.RED, Color.BLUE), liveLabels.map { it.label.currentTextColor })
        answer("live_e", "")
        answer("live_p", "")
        assertEquals("templated entities after withdrawal", profileInk, liveRow.drawnTexts().first().paint.color)
        assertEquals("templated picture after withdrawal", listOf(profileInk, profileInk, Color.BLUE), liveLabels.map { it.label.currentTextColor })

        // Invalid color after variable substitution on ha-card inherits the parent's computed color, not the card's --primary-text-color.
        val invalidInWrapper = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"custom:mod-card",
            "card_mod":{"style":"ha-card { color: cyan; }"},
            "card":{"type":"entities",
                "card_mod":{"style":"ha-card { --primary-text-color: lime; --bad: banana; color: var(--bad); }"},
                "entities":["light.desk"]}}""")), profile, false)
        val wrappedRow = invalidInWrapper.all<EntityRowView>().single()
        invalidInWrapper.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        invalidInWrapper.layout(0, 0, 440, invalidInWrapper.measuredHeight)
        assertEquals("invalid substituted ha-card color inherits wrapper color", Color.CYAN, wrappedRow.drawnTexts().first().paint.color)

        val invalidStandalone = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"picture-elements",
            "camera_image":"camera.floor_plan",
            "card_mod":{"style":"ha-card { --primary-text-color: lime; --bad: banana; color: var(--bad); }"},
            "elements":[{"type":"state-label","entity":"switch.a","style":{}}]}""")), profile, false)
        assertEquals("invalid substituted ha-card color inherits page color", profileInk,
            invalidStandalone.all<StateLabelView>().single().label.currentTextColor)

        // Uppercase VAR(--nope) also resolves as an inheriting color via CssVarCalls.
        val upperVarInWrapper = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"custom:mod-card",
            "card_mod":{"style":"ha-card { color: cyan; }"},
            "card":{"type":"entities",
                "card_mod":{"style":"ha-card { --primary-text-color: lime; color: VAR(--nope); }"},
                "entities":["light.desk"]}}""")), profile, false)
        val upperVarRow = upperVarInWrapper.all<EntityRowView>().single()
        upperVarInWrapper.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        upperVarInWrapper.layout(0, 0, 440, upperVarInWrapper.measuredHeight)
        assertEquals("uppercase VAR(--nope) inherits wrapper color", Color.CYAN, upperVarRow.drawnTexts().first().paint.color)

        // Plain stacks (vertical-stack / grid) have no ha-card: setting color on them must not leak into child cards,
        // either on first build or after a template answer.
        for (stackType in listOf("vertical-stack", "grid")) {
            val staticStack = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"$stackType",
                "card_mod":{"style":":host { color: red; }"},
                "cards":[{"type":"entities","entities":["light.desk"]}]}""")), profile, false)
            val sRow = staticStack.all<EntityRowView>().single()
            staticStack.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
            staticStack.layout(0, 0, 440, staticStack.measuredHeight)
            assertEquals("static $stackType color does not leak to entities child", profileInk, sRow.drawnTexts().first().paint.color)

            val templatedStack = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"$stackType",
                "card_mod":{"style":":host { {{ stack_col_$stackType }} }"},
                "cards":[{"type":"entities","entities":["light.desk"]}]}""")), profile, false)
            val tRow = templatedStack.all<EntityRowView>().single()
            templatedStack.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
            templatedStack.layout(0, 0, 440, templatedStack.measuredHeight)
            assertEquals("templated $stackType before answer keeps default", profileInk, tRow.drawnTexts().first().paint.color)
            answer("stack_col_$stackType", ":host { color: red; }")
            assertEquals("templated $stackType after answer keeps default", profileInk, tRow.drawnTexts().first().paint.color)
            releaseBuildListeners(templatedStack)
        }

        // A child card that sets only font-family inside a card that sets color keeps its own default text color.
        for (wrapType in listOf("custom:mod-card", "custom:stack-in-card")) {
            val slot = if (wrapType == "custom:mod-card") {
                """"card":{"type":"entities","card_mod":{"style":"ha-card { font-family: monospace; }"},"entities":["light.desk"]}"""
            } else {
                """"cards":[{"type":"entities","card_mod":{"style":"ha-card { font-family: monospace; }"},"entities":["light.desk"]}]"""
            }
            val fontChildInWrap = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"$wrapType",
                "card_mod":{"style":"ha-card { color: red; }"},$slot}""")), profile, false)
            val wrapChildRow = fontChildInWrap.all<EntityRowView>().single()
            fontChildInWrap.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
            fontChildInWrap.layout(0, 0, 440, fontChildInWrap.measuredHeight)
            assertEquals("font-family-only child inside $wrapType keeps default color", profileInk, wrapChildRow.drawnTexts().first().paint.color)
            assertEquals("font-family-only child inside $wrapType keeps monospace", "monospace",
                dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(wrapChildRow.context))
        }

        val fontChildInEntities = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"entities",
            "card_mod":{"style":"ha-card { color: red; }"},
            "entities":["light.desk",
                {"type":"custom:mushroom-template-card","primary":"Inner","card_mod":{"style":"ha-card { font-family: monospace; }"}}]}""")), profile, false)
        val outerRow = fontChildInEntities.all<EntityRowView>().single()
        val innerSurface = fontChildInEntities.all<CardSurface>().single { it.cardType == "custom:mushroom-template-card" }
        fontChildInEntities.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        fontChildInEntities.layout(0, 0, 440, fontChildInEntities.measuredHeight)
        assertEquals("outer entities row keeps red", Color.RED, outerRow.drawnTexts().first().paint.color)
        assertEquals("font-family-only card row inside entities does not inherit parent surfaceColor", null, innerSurface.cardScope.surfaceColor)
        assertEquals("font-family-only card row inside entities keeps default text color", profileInk, fontChildInEntities.text("Inner"))
        assertEquals("font-family-only card row inside entities keeps monospace", "monospace",
            dev.glassworks.engine.vitro.ui.VitroFonts.familyOf(innerSurface.context))

        // conditional and entity-filter have no ha-card of their own: card_mod color on them must not leak to the child card.
        val conditionalCard = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"conditional",
            "conditions":[{"condition":"state","entity":"light.desk","state":"on"}],
            "card_mod":{"style":":host { color: red; } ha-card { color: red; }"},
            "card":{"type":"entities","entities":["light.desk"]}}""")), profile, false)
        val condRow = conditionalCard.all<EntityRowView>().single()
        conditionalCard.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        conditionalCard.layout(0, 0, 440, conditionalCard.measuredHeight)
        assertEquals("conditional card_mod color does not leak to child card", profileInk, condRow.drawnTexts().first().paint.color)

        val filterCard = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"entity-filter",
            "entities":["light.desk"],
            "state_filter":["on"],
            "card_mod":{"style":":host { color: red; } ha-card { color: red; }"},
            "card":{"type":"entities"}}""")), profile, false)
        val filterRow = filterCard.all<EntityRowView>().single()
        filterCard.measure(View.MeasureSpec.makeMeasureSpec(440, View.MeasureSpec.EXACTLY), 0)
        filterCard.layout(0, 0, 440, filterCard.measuredHeight)
        assertEquals("entity-filter card_mod color does not leak to child card", profileInk, filterRow.drawnTexts().first().paint.color)
    }

    @Test fun buttonCardFollowsLiveStackTemplateWithoutPilingUpStateStyles() {
        val root = card("""{"type":"vertical-stack",
            "card_mod":{"style":":host { --brand: {{ btn_shade }}; }"},
            "cards":[{"type":"custom:button-card","entity":"light.desk",
                "card_mod":{"style":"ha-card { border-width: 2px; border-color: var(--brand, blue); }"},
                "styles":{"card":[{"background":"var(--brand, #445566)"}]},
                "state":[
                    {"value":"on","styles":{"card":[{"background":"var(--brand, #112233)"},{"border-radius":"20px"}]}},
                    {"value":"off","styles":{"card":[{"background":"#222222"}]}}]}]}""")
        activity.setContentView(root)
        val surface = root.all<CustomButtonCardView>().single().all<CardSurface>().single()

        assertEquals("before answer uses state fallback background", 0xff112233.toInt(), surface.activeCardMod.backgroundColor)
        assertEquals("before answer uses state border-radius", 20f, surface.activeCardMod.borderRadiusDp)
        assertEquals("before answer uses card_mod border fallback", Color.BLUE, surface.activeCardMod.borderColor)

        answer("btn_shade", ":host { --brand: cyan; }")
        assertEquals("after stack answer updates styles.card background", Color.CYAN, surface.activeCardMod.backgroundColor)
        assertEquals("after stack answer keeps state border-radius", 20f, surface.activeCardMod.borderRadiusDp)
        assertEquals("after stack answer updates card_mod border-color", Color.CYAN, surface.activeCardMod.borderColor)

        answer("btn_shade", ":host { --brand: lime; }")
        assertEquals("second stack answer updates styles.card", Color.GREEN, surface.activeCardMod.backgroundColor)
        assertEquals("second stack answer updates card_mod border", Color.GREEN, surface.activeCardMod.borderColor)

        // Flip entity state: 'on' state's border-radius: 20px must NOT have leaked into cardModCss.
        store.putLocal(EntityState("light.desk", "off", mapOf("friendly_name" to "Desk lamp")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("off state background applies", 0xff222222.toInt(), surface.activeCardMod.backgroundColor)
        assertEquals("on state border-radius cleared when off", null, surface.activeCardMod.borderRadiusDp)
        assertEquals("card_mod border-color preserved when off", Color.GREEN, surface.activeCardMod.borderColor)

        answer("btn_shade", ":host { --brand: red; }")
        assertEquals("stack update while off updates card_mod border", Color.RED, surface.activeCardMod.borderColor)
        assertEquals("stack update while off keeps off background", 0xff222222.toInt(), surface.activeCardMod.backgroundColor)
        assertEquals("stack update while off keeps border-radius cleared", null, surface.activeCardMod.borderRadiusDp)

        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk lamp")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("back on picks up latest stack color", Color.RED, surface.activeCardMod.backgroundColor)
        assertEquals("back on restores state border-radius", 20f, surface.activeCardMod.borderRadiusDp)

        answer("btn_shade", "")
        assertEquals("withdrawal restores state fallback background", 0xff112233.toInt(), surface.activeCardMod.backgroundColor)
        assertEquals("withdrawal restores card_mod border fallback", Color.BLUE, surface.activeCardMod.borderColor)

        // Live mask (var(--missing) -> initial) hides a theme variable in button-card styles.card.
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Branded":{"brand":"#226633","modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Branded", false)
        val maskedRoot = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack",
            "card_mod":{"style":":host { {{ btn_mask }} }"},
            "cards":[{"type":"custom:button-card","entity":"light.desk",
                "styles":{"card":[{"background":"var(--brand, #445566)"}]}}]}""")), ctx.withTheme(view.headerTheme()), false)
        val maskedSurface = maskedRoot.all<CustomButtonCardView>().single().all<CardSurface>().single()
        assertEquals("starts with theme brand", 0xff226633.toInt(), maskedSurface.activeCardMod.backgroundColor)
        answer("btn_mask", ":host { --brand: var(--missing); }")
        assertEquals("live mask falls back past theme brand", 0xff445566.toInt(), maskedSurface.activeCardMod.backgroundColor)
        answer("btn_mask", "")
        assertEquals("withdrawal restores theme brand", 0xff226633.toInt(), maskedSurface.activeCardMod.backgroundColor)
    }

    @Test fun buttonCardFollowsLiveCardModVariablesMaskingAndLateBuilds() {
        view.setThemes(ThemeCatalog.parse(JSONObject("""{"themes":{"Page":{"brand":"#226633","modes":{"light":{},"dark":{}}}}}""")))
        view.setUserTheme("Page", true)
        val themed = ctx.withTheme(view.headerTheme())

        val root = view.buildCard(LovelaceParser.parseCard(JSONObject("""{"type":"vertical-stack",
            "card_mod":{"style":":host { {{ shade }} }"},
            "cards":[
                {"type":"custom:button-card","entity":"light.desk","name":"Lamp",
                 "styles":{"card":[{"background":"var(--brand, #445566)"}],"icon":[{"color":"var(--brand, #112233)"}]}},
                {"type":"custom:stack-in-card","cards":[
                    {"type":"custom:button-card","entity":"light.desk","name":"Nested",
                     "styles":{"card":[{"background":"var(--brand, #445566)"}]}}]},
                {"type":"custom:auto-entities","card":{"type":"vertical-stack"},"card_param":"cards",
                 "filter":{"include":[{"domain":"switch","state":"off","options":{
                     "type":"custom:button-card","name":"Late",
                     "styles":{"card":[{"background":"var(--brand, #445566)"}]}}}]}}]}""")), themed, false)
        activity.setContentView(root)
        val buttons = root.all<CustomButtonCardView>()
        assertEquals(2, buttons.size)
        val mainBtn = buttons[0]
        val mainSurface = mainBtn.all<CardSurface>().single()
        val mainIcon = mainBtn.all<MdiIconView>().single()
        val nestedSurface = buttons[1].all<CardSurface>().single()
        assertEquals("before answer uses theme brand", 0xff226633.toInt(), mainSurface.activeCardMod.backgroundColor)
        assertEquals("icon before answer uses theme brand", 0xff226633.toInt(), mainIcon.tintColor)
        assertEquals("name before answer uses theme text", themed.theme.primaryTextColor, mainBtn.text("Lamp"))

        answer("shade", ":host { --brand: cyan; --primary-text-color: lime; --ha-card-border-radius: 5px; }")
        assertEquals("background follows live stack var", Color.CYAN, mainSurface.activeCardMod.backgroundColor)
        assertEquals("icon follows live stack var", Color.CYAN, mainIcon.tintColor)
        assertEquals("name follows live primary-text-color", Color.GREEN, mainBtn.text("Lamp"))
        assertEquals("surface radius follows live stack var", 5f, mainSurface.cardTheme.cardBorderRadiusDp)
        assertEquals("nested stack-in-card button follows live stack var", Color.CYAN, nestedSurface.activeCardMod.backgroundColor)

        // A button-card created after the stack already answered starts with the live values.
        store.putLocal(EntityState("switch.late_btn", "off", mapOf("friendly_name" to "Late")))
        shadowOf(Looper.getMainLooper()).idle()
        val lateBtn = root.all<CustomButtonCardView>().first { it.all<TextView>().any { tv -> tv.text.toString() == "Late" } }
        val lateSurface = lateBtn.all<CardSurface>().single()
        assertEquals("late button starts with live background", Color.CYAN, lateSurface.activeCardMod.backgroundColor)
        assertEquals("late button starts with live text color", Color.GREEN, lateBtn.text("Late"))
        assertEquals("late button starts with live radius", 5f, lateSurface.cardTheme.cardBorderRadiusDp)

        // Invalid variable masks the theme's brand with initial -> uses var() fallback, not theme #226633.
        answer("shade", ":host { --brand: var(--missing); }")
        assertEquals("masked brand uses fallback", 0xff445566.toInt(), mainSurface.activeCardMod.backgroundColor)
        assertEquals("masked icon uses fallback", 0xff112233.toInt(), mainIcon.tintColor)
        assertEquals("withdrawn radius restored", 12f, mainSurface.cardTheme.cardBorderRadiusDp)

        // Withdrawal restores the theme's brand and text color.
        answer("shade", "")
        assertEquals("withdrawn background restores theme", 0xff226633.toInt(), mainSurface.activeCardMod.backgroundColor)
        assertEquals("withdrawn late button restores theme", 0xff226633.toInt(), lateSurface.activeCardMod.backgroundColor)
        assertEquals("withdrawn text restores theme", themed.theme.primaryTextColor, mainBtn.text("Lamp"))

        // Button-card's own card_mod template updates its styles.card vars and withdraws cleanly.
        val own = card("""{"type":"custom:button-card","entity":"light.desk","name":"Own",
            "styles":{"card":[{"background":"var(--brand, #445566)"}]},
            "card_mod":{"style":"ha-card { {% if own_brand %} --brand: magenta; {% endif %} }"}}""")
        val ownSurface = own.all<CardSurface>().single()
        assertEquals("own template before answer", 0xff445566.toInt(), ownSurface.activeCardMod.backgroundColor)
        answer("own_brand", "ha-card { --brand: magenta; }")
        assertEquals("own template after answer", Color.MAGENTA, ownSurface.activeCardMod.backgroundColor)
        answer("own_brand", "")
        assertEquals("own template after withdrawal", 0xff445566.toInt(), ownSurface.activeCardMod.backgroundColor)
    }

    @Test fun buttonCardStateFlipsDoNotPileUpStylesAndKeepBackgroundPictureAcrossLiveRefreshes() {
        val px = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val pngBytes = java.io.ByteArrayOutputStream().also { px.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val dataUrl = "data:image/png;base64," + android.util.Base64.encodeToString(pngBytes, android.util.Base64.NO_WRAP)

        val root = card("""{"type":"vertical-stack","card_mod":{"style":":host { {{ stack_state }} }"},"cards":[
            {"type":"custom:button-card","entity":"switch.a","name":"Toggle",
             "card_mod":{"style":"ha-card { box-shadow: 0 2px 4px black; }"},
             "state":[
                {"value":"on","styles":{"card":[{"background":"var(--brand, #445566)"},{"border":"3px solid lime"}]}},
                {"value":"off","styles":{"card":[{"background":"var(--brand, #223344)"}]}}]},
            {"type":"custom:button-card","entity":"light.desk","name":"Photo",
             "styles":{"card":[{"background-image":"url('$dataUrl')"},{"background-size":"cover"}]},
             "card_mod":{"style":"ha-card { {% if pic_mod %} border-color: red; {% endif %} }"}}]}""")
        activity.setContentView(root)
        val (toggleBtn, picBtn) = root.all<CustomButtonCardView>()
        val toggleSurface = toggleBtn.all<CardSurface>().single()
        val picSurface = picBtn.all<CardSurface>().single()

        // Measure/layout photo button so ButtonCardPicture.Behind loads and wraps its background.
        root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, 300, root.measuredHeight)
        fun hasPictureDrawable(d: android.graphics.drawable.Drawable?): Boolean = when (d) {
            is dev.glassworks.engine.vitro.ui.CardPictureDrawable -> true
            is android.graphics.drawable.LayerDrawable -> (0 until d.numberOfLayers).any { d.getDrawable(it) is dev.glassworks.engine.vitro.ui.CardPictureDrawable }
            else -> false
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (hasPictureDrawable(picSurface.background)) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("photo button loads CardPictureDrawable", hasPictureDrawable(picSurface.background))

        // Interleave live stack answers with entity state flips: state "on" border must not leak into "off", and own card_mod box-shadow stays.
        answer("stack_state", ":host { --brand: cyan; --ha-card-border-radius: 6px; }")
        assertEquals("on background after live answer", Color.CYAN, toggleSurface.activeCardMod.backgroundColor)
        assertEquals("on border present", 3f, toggleSurface.activeCardMod.borderWidthDp)
        assertEquals("own card_mod shadow kept while on", "0 2px 4px black", toggleSurface.activeCardMod.boxShadow)

        store.putLocal(EntityState("switch.a", "off", mapOf("friendly_name" to "Desk")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("off background keeps live brand", Color.CYAN, toggleSurface.activeCardMod.backgroundColor)
        assertEquals("off state drops on border instead of piling up in cardModCss", null, toggleSurface.activeCardMod.borderWidthDp)
        assertEquals("own card_mod shadow kept while off", "0 2px 4px black", toggleSurface.activeCardMod.boxShadow)

        answer("stack_state", ":host { --brand: red; --ha-card-border-radius: 6px; }")
        assertEquals("off background updates on next live answer", Color.RED, toggleSurface.activeCardMod.backgroundColor)
        assertEquals("off state still has no on border after second live answer", null, toggleSurface.activeCardMod.borderWidthDp)
        assertEquals("own card_mod shadow still kept", "0 2px 4px black", toggleSurface.activeCardMod.boxShadow)

        store.putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Desk")))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("back to on restores border with new live brand", Color.RED, toggleSurface.activeCardMod.backgroundColor)
        assertEquals("back to on restores 3px border", 3f, toggleSurface.activeCardMod.borderWidthDp)
        assertEquals("own card_mod shadow still kept back on", "0 2px 4px black", toggleSurface.activeCardMod.boxShadow)

        // Photo button keeps its background picture cleanly across live stack radius update and repeated own card_mod answer.
        assertTrue("photo button has CardPictureDrawable after live stack answer", hasPictureDrawable(picSurface.background))
        assertEquals("photo button took live stack radius", 6f, picSurface.cardTheme.cardBorderRadiusDp)
        answer("pic_mod", "ha-card { border-color: red; }")
        answer("pic_mod", "ha-card { border-color: red; }")
        assertTrue("photo button keeps CardPictureDrawable after repeated own card_mod answer", hasPictureDrawable(picSurface.background))
    }

    @Test fun buttonCardLockIconAndRippleFollowLiveColors() {
        val root = card("""{"type":"vertical-stack","card_mod":{"style":":host { {{ lock_ripple }} }"},"cards":[
            {"type":"custom:button-card","entity":"light.desk","name":"Locked","lock":{"enabled":true}},
            {"type":"custom:button-card","entity":"light.desk","name":"Filled","color_type":"card"}]}""")
        val (lockedBtn, filledBtn) = root.all<CustomButtonCardView>()
        val lockIcon = lockedBtn.getChildAt(1).all<MdiIconView>().single()
        val ripple = filledBtn.all<CardSurface>().single().foreground as dev.glassworks.engine.vitro.cards.HaRipple

        fun pressColor(): Int? {
            ripple.state = intArrayOf(android.R.attr.state_pressed)
            val c = ripple.lastColor
            ripple.state = intArrayOf()
            return c
        }

        assertEquals("lock icon before answer", ctx.theme.primaryTextColor, lockIcon.tintColor)
        assertEquals("ripple before answer", dev.glassworks.engine.vitro.cards.cardRipple(ctx.theme.secondaryTextColor), pressColor())

        answer("lock_ripple", ":host { --primary-text-color: cyan; --secondary-text-color: magenta; }")
        assertEquals("lock icon follows live primary-text-color", Color.CYAN, lockIcon.tintColor)
        assertEquals("ripple follows live secondary-text-color", dev.glassworks.engine.vitro.cards.cardRipple(Color.MAGENTA), pressColor())

        answer("lock_ripple", "")
        assertEquals("lock icon restores theme primary-text-color", ctx.theme.primaryTextColor, lockIcon.tintColor)
        assertEquals("ripple restores theme secondary-text-color", dev.glassworks.engine.vitro.cards.cardRipple(ctx.theme.secondaryTextColor), pressColor())
    }

    @Test fun theClockWeatherCardTakesItsOwnColorsAndFollowsATemplate() {
        store.putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 14.2, "temperature_unit" to "°C", "supported_features" to 3)))
        store.putLocal(EntityState("sun.sun", "above_horizon", emptyMap()))
        fun weather(style: String) = card("""{"type":"custom:clock-weather-card","entity":"weather.home","title":"Out","card_mod":{"style":"$style"}}""")
        fun check(root: View, ink: Int, line: Int) {
            val texts = root.all<TextView>().filter { it.text.isNotEmpty() }
            assertTrue("${texts.size} texts", texts.size >= 5)
            assertEquals(listOf(ink), texts.map { it.currentTextColor }.distinct())
            assertEquals(listOf(ink), root.all<MdiIconView>().map { it.tintColor }.distinct())
            val lines = root.all<View>().mapNotNull { (it.background as? android.graphics.drawable.ColorDrawable)?.color }
            assertTrue("$lines", lines.size >= 2 && lines.all { it == line })
        }
        check(weather("ha-card { --primary-text-color: #fff; --divider-color: red; }"), Color.WHITE, Color.RED)
        check(weather("ha-card { --ha-card-border-radius: 4px; }"), ctx.theme.primaryTextColor, ctx.theme.dividerColor)
        val live = weather("ha-card { --primary-text-color: {{ sky }}; --divider-color: {{ sky }}; }")
        answer("sky", "ha-card { --primary-text-color: blue; --divider-color: lime; }")
        check(live, Color.BLUE, Color.GREEN)
        answer("sky", "")
        check(live, ctx.theme.primaryTextColor, ctx.theme.dividerColor)
        releaseBuildListeners(live)
    }
}
