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
        val root = stack("""{"type":"picture-elements","image":"/local/example.png","elements":[
            {"type":"state-badge","entity":"switch.a","style":{"--primary-text-color":"blue"}},
            {"type":"state-badge","entity":"switch.a","style":{}}]}""")
        answer("shade", ":host { --primary-text-color: cyan; }")
        assertEquals(listOf(Color.BLUE, Color.CYAN), root.all<PictureStateBadge>().map { it.textPaints.first().color })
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
}
