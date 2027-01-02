/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardCss
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HostViewport
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.ViewMedia
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.renderView
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The page's own size decides its layout, not the display's (#4159): here 1280 x 800 CSS px at 1.5x. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30, 34], qualifiers = "w1280dp-h800dp-hdpi")
class HostViewportTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { for (i in 0..5) putLocal(EntityState("light.l$i", "on", mapOf("friendly_name" to "Lamp $i"))) }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)) }

    private fun page(widthCss: Int, heightCss: Int, view: String, before: (VitroView) -> Unit = {}): VitroView {
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
        }
        before(vv)
        activity.setContentView(FrameLayout(activity).apply { addView(vv, vv.layoutParams ?: FrameLayout.LayoutParams(widthCss * 3 / 2, heightCss * 3 / 2)) })
        settle()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        settle()
        return vv
    }

    private fun VitroView.resize(widthCss: Int, heightCss: Int) {
        layoutParams = FrameLayout.LayoutParams(widthCss * 3 / 2, heightCss * 3 / 2)
        settle()
    }

    /** Six cards of 5 or more `getCardSize` units each: a column for every one there's room for. */
    private val masonry = (0..5).joinToString(prefix = """{"cards": [""", postfix = "]}") {
        """{"type": "vertical-stack", "cards": [${List(6) { _ -> """{"type": "tile", "entity": "light.l$it"}""" }.joinToString()}]}"""
    }

    private fun columns(vv: VitroView) = all(vv).filterIsInstance<MasonryColumnsLayout>().single { it.isShown }.childCount

    private fun shownTiles(vv: VitroView) = all(vv).filterIsInstance<TileCardView>().filter { it.isShown && it.height > 0 }.map { it.titleView.text.toString() }

    /** Three tiles, each on a `screen` condition: from 600 px wide, up to 700 px high, and in portrait. */
    private val conditions = listOf("(min-width: 600px)", "(max-height: 700px)", "(orientation: portrait)").withIndex().joinToString(prefix = """{"cards": [""", postfix = "]}") { (i, q) ->
        """{"type": "tile", "entity": "light.l$i", "visibility": [{"condition": "screen", "media_query": "$q"}]}"""
    }

    @Test fun screenConditionsSeeEvenOnePhysicalPixelBeyondTheBoundary() {
        val queries = listOf("(max-width: 400px)", "(min-width: 400.5px)", "(max-height: 400px)", "(orientation: landscape)")
        val cards = queries.mapIndexed { i, q ->
            """{"type":"tile","entity":"light.l$i","visibility":[{"condition":"screen","media_query":"$q"}]}"""
        }
        // 601 x 600 physical pixels at 1.5x. Both used to be truncated to 400 CSS px.
        val vv = page(400, 400, """{"cards":$cards}""") { it.layoutParams = FrameLayout.LayoutParams(601, 600) }
        assertEquals(listOf("Lamp 1", "Lamp 2", "Lamp 3"), shownTiles(vv))
        vv.layoutParams = FrameLayout.LayoutParams(600, 601)
        settle()
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
    }

    @Test fun cardModMediaQueriesSeeFractionalWidthAndHeight() {
        val viewport = HostViewport(activity.resources)
        viewport.resized(601, 600)
        val media = ViewMedia(viewport)
        val css = "@media (min-width: 400.5px) and (max-height: 400px) { ha-card { opacity: 0.5; } }"
        media.of(LovelaceParser.parseView(0, JSONObject("""{"cards":[${tile(0, css)}]}""")))
        assertEquals(listOf(true), media.answers())
        viewport.resized(601, 601)
        assertEquals(listOf(false), media.answers())
    }

    @Test fun aNarrowPageOnAWideDisplayHasItsOwnColumnsAndConditions() {
        assertEquals("the whole display", 4, columns(page(1280, 800, masonry)))
        assertEquals("500 px of it", 1, columns(page(500, 800, masonry)))
        assertEquals("500 x 800: portrait only", listOf("Lamp 2"), shownTiles(page(500, 800, conditions)))
        assertEquals("1280 x 600", listOf("Lamp 0", "Lamp 1"), shownTiles(page(1280, 600, conditions)))
    }

    @Test fun aPageThatChangesItsSizeIsBuiltAgainOnceForOtherColumns() {
        val vv = page(1250, 800, masonry)
        val first = vv.viewCache[0]
        vv.resize(1210, 780)
        assertSame("four columns still", first, vv.viewCache[0])
        vv.resize(700, 780)
        val second = vv.viewCache[0]
        assertNotSame("two now", first, second)
        assertEquals(2, columns(vv))
        settle()
        vv.requestLayout()
        settle()
        assertSame("and that's all", second, vv.viewCache[0])
    }

    @Test fun conditionsFollowAPageThatChangesItsSize() {
        val vv = page(1280, 800, conditions)
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
        vv.resize(500, 650)
        assertEquals(listOf("Lamp 1", "Lamp 2"), shownTiles(vv))
        vv.resize(1280, 800)
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
    }

    /** A view with layout-card's grid as its own layout is drawn here, its `mediaquery` with it (#3760): only the first that holds, and only its grid. */
    @Test fun aGridViewFollowsItsMediaQueries() {
        val view = """{"type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr", "margin": "0px", "mediaquery": {
            "(max-width: 600px)": {"grid-template-columns": "1fr", "margin": "90px"}, "(max-width: 700px)": {"grid-template-columns": "1fr 1fr 1fr"}}},
            "cards": [{"type": "tile", "entity": "light.l0"}, {"type": "tile", "entity": "light.l1"}, {"type": "tile", "entity": "light.l2"}]}"""
        assertEquals(null, WebFallback.viewReason(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")).views.single()))
        val vv = page(1280, 800, view)
        fun places() = all(vv).filterIsInstance<TileCardView>().map { t -> IntArray(2).also(t::getLocationInWindow) }
        fun lines() = places().groupBy { it[1] }.toSortedMap().values.map { it.size }
        assertEquals(listOf(2, 1), lines())
        vv.resize(650, 800)
        assertEquals(listOf(3), lines())
        vv.resize(500, 800)
        assertEquals(listOf(1, 1, 1), lines())
        assertEquals("not its margin", 6, places().first()[0])
        vv.resize(1280, 800)
        assertEquals(listOf(2, 1), lines())
    }

    /** Android's bars shown for a moment: the configuration's height is another, the page's isn't. */
    /** The soft keyboard comes up, and takes [heightCss] of the page. */
    private fun VitroView.keyboardOver(widthCss: Int, heightCss: Int, left: Int) {
        viewport.keyboardOpen = { true }
        resize(widthCss, left)
        assertEquals(heightCss, viewport.heightDp)
    }

    /** What a card is filled with: its card_mod background as drawn, by the card's name. */
    private fun fills(vv: VitroView) = all(vv).filterIsInstance<TileCardView>().filter { it.isShown }.associate { t ->
        val bmp = android.graphics.Bitmap.createBitmap(t.width, t.height, android.graphics.Bitmap.Config.ARGB_8888)
        t.draw(android.graphics.Canvas(bmp))
        t.titleView.text.toString() to (bmp.getPixel(t.width - 30, t.height / 2) and 0xFFFFFF)
    }

    private fun tile(i: Int, css: String, more: String = "") = """{"type": "tile", "entity": "light.l$i", "card_mod": {"style": "$css"}$more}"""

    /** #4016: `@media` in card_mod, on a card, in a stack and in a card that auto-entities makes, against the page's size. */
    @Test fun cardModsMediaQueriesFollowThePage() {
        val green = "ha-card { background: #00ff00; }"
        val auto = """{"type": "custom:auto-entities", "filter": {"include": [{"entity_id": "light.l3", "options": {"type": "tile", "card_mod": {"style": "@media (max-width: 600px) { $green }"}}}]},
            "card": {"type": "vertical-stack"}, "card_param": "cards"}"""
        val vv = page(1150, 800, """{"cards": [${tile(0, "@media (max-width: 600px) { $green }")},
            {"type": "vertical-stack", "cards": [${tile(1, "@media (orientation: portrait) { $green }")}]},
            ${tile(2, "ha-card { background: #ff0000; } @media (prefers-contrast: more) { $green }")}, $auto]}""")
        assertEquals("at 1150 x 800 none holds, and prefers-contrast isn't read", listOf(false, false, false, false), (0..3).map { fills(vv)["Lamp $it"] == 0x00FF00 })
        assertEquals(0xFF0000, fills(vv)["Lamp 2"])
        val first = vv.viewCache[0]
        vv.resize(1100, 780)
        assertSame("the same answers: not built again", first, vv.viewCache[0])
        store.putLocal(EntityState("light.l0", "off", mapOf("friendly_name" to "Lamp 0")))
        settle()
        assertSame("nor for a state", first, vv.viewCache[0])
        vv.resize(500, 780)
        assertEquals("at 500 x 780", listOf(true, true, false, true), (0..3).map { fills(vv)["Lamp $it"] == 0x00FF00 })
        val second = vv.viewCache[0]
        assertNotSame(first, second)
        vv.keyboardOver(500, 780, left = 400)
        assertSame("the keyboard takes nothing from the page", second, vv.viewCache[0])
    }

    /** Modern `@media` queries (ranges, em/rem, hover, prefers-color-scheme) in card_mod and a theme's `card-mod-card`. */
    @Test fun modernMediaQueriesAndThemeMediaRulesFollowThePage() {
        var darkScheme = false
        var hoverable = false
        var inputListener: InputManager.InputDeviceListener? = null
        val theme = dev.glassworks.engine.vitro.theme.ThemeCatalog(
            defaultTheme = "T",
            themes = mapOf(
                "T" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "card-mod-theme" to "T",
                        "card-mod-card" to "ha-card { background: #112233; } " +
                            "@media (width <= 37.5em) { ha-card { background: #00aa44; } } " +
                            "@media (prefers-color-scheme: dark) { :host(.type-tile) ha-card { background: #220066; } }",
                    ),
                ),
            ),
        )
        val cards = listOf(
            tile(0, ""),
            tile(1, "@media (400px <= width <= 800px) { ha-card { background: #00ff00; } }"),
            tile(2, "@media (hover: none) { ha-card { background: #0000ff; } } @media (hover: hover) { ha-card { background: #ffff00; } }"),
        ).joinToString()
        val vv = page(1000, 800, """{"cards": [$cards]}""") {
            it.viewport.prefersDark = { darkScheme }
            it.viewport.canHover = { hoverable }
            it.viewport.watchInputDevices = { l -> inputListener = l; ({ inputListener = null }) }
            it.setThemes(theme)
            it.setUserTheme("T", dark = false)
        }
        assertEquals("wide light touch: theme base", 0x112233, fills(vv)["Lamp 0"])
        assertEquals("1000px outside 400..800", 0x112233, fills(vv)["Lamp 1"])
        assertEquals("touch matches hover: none", 0x0000FF, fills(vv)["Lamp 2"])
        val wide = vv.viewCache[0]
        vv.resize(900, 800)
        assertSame("still outside every breakpoint", wide, vv.viewCache[0])
        vv.resize(500, 800)
        assertNotSame("crossed 37.5em (600px) and 800px", wide, vv.viewCache[0])
        assertEquals("500px matches theme width <= 37.5em", 0x00AA44, fills(vv)["Lamp 0"])
        assertEquals("500px matches 400px <= width <= 800px", 0x00FF00, fills(vv)["Lamp 1"])
        darkScheme = true
        vv.dispatchConfigurationChanged(Configuration(activity.resources.configuration))
        settle()
        assertEquals("prefers-color-scheme: dark activates theme class rule", 0x220066, fills(vv)["Lamp 0"])
        darkScheme = false
        vv.dispatchConfigurationChanged(Configuration(activity.resources.configuration))
        settle()
        hoverable = true
        inputListener!!.onInputDeviceAdded(1)
        settle()
        assertEquals("mouse matches hover: hover", 0xFFFF00, fills(vv)["Lamp 2"])
    }

    /** Hover and scheme are cached in HostViewport; InputManager is watched only once hover is queried while attached. */
    @Test fun hoverIsCachedAcrossLookupsAndRebuildsOnceWhenADeviceArrives() {
        var hoverable = false
        var deviceReads = 0
        var schemeReads = 0
        var registrations = 0
        var unregistrations = 0
        var listener: InputManager.InputDeviceListener? = null

        // A dashboard with no hover queries never lists input devices or registers an InputManager listener.
        val plain = page(1000, 800, """{"cards": [${tile(0, "@media (min-width: 600px) { ha-card { background: #00ff00; } }")}]}""") {
            it.viewport.canHover = { deviceReads++; hoverable }
            it.viewport.watchInputDevices = { l -> registrations++; listener = l; ({ unregistrations++; listener = null }) }
        }
        repeat(10) { plain.themes() }
        assertEquals("no hover query: zero device reads", 0, deviceReads)
        assertEquals("no hover query: no InputManager listener", 0, registrations)

        // With hover + scheme queries: many themes()/ViewMedia/layout lookups still do only one device read and one scheme read.
        val cards = listOf(
            tile(0, "@media (hover: none) { ha-card { background: #0000ff; } } @media (hover: hover) { ha-card { background: #ffff00; } }"),
            tile(1, "@media (prefers-color-scheme: dark) { ha-card { background: #220066; } }"),
            """{"type": "tile", "entity": "light.l2", "visibility": [{"condition": "screen", "media_query": "(hover: hover)"}]}""",
        ).joinToString()
        val vv = page(1000, 800, """{"cards": [$cards]}""") {
            it.viewport.canHover = { deviceReads++; hoverable }
            it.viewport.prefersDark = { schemeReads++; false }
            it.viewport.watchInputDevices = { l -> registrations++; listener = l; ({ unregistrations++; listener = null }) }
        }
        repeat(20) { vv.themes() }
        vv.resize(900, 800)
        assertEquals("many lookups and layout: one device read", 1, deviceReads)
        assertEquals("many lookups and layout: one scheme read", 1, schemeReads)
        assertEquals("InputManager listener registered once while attached", 1, registrations)
        assertEquals(0x0000FF, fills(vv)["Lamp 0"])
        assertEquals(listOf("Lamp 0", "Lamp 1"), shownTiles(vv))

        // A non-pointer device arrives: re-reads once, hover unchanged -> view is NOT rebuilt.
        val before = vv.viewCache[0]
        listener!!.onInputDeviceAdded(10)
        settle()
        assertEquals(2, deviceReads)
        assertSame("unchanged hover does not rebuild", before, vv.viewCache[0])

        // A mouse arrives (even with a follow-up changed event in the same frame): answer flips and the view rebuilds once.
        hoverable = true
        listener!!.onInputDeviceAdded(11)
        listener!!.onInputDeviceChanged(11)
        settle()
        val after = vv.viewCache[0]
        assertNotSame("mouse arrival rebuilds the view", before, after)
        assertEquals("mouse matches hover: hover", 0xFFFF00, fills(vv)["Lamp 0"])
        assertEquals(listOf("Lamp 0", "Lamp 1", "Lamp 2"), shownTiles(vv))
        val readsAfterArrive = deviceReads
        repeat(20) { vv.themes() }
        vv.requestLayout()
        settle()
        assertSame("view follows once and stays cached", after, vv.viewCache[0])
        assertEquals("no further device reads on lookups after rebuild", readsAfterArrive, deviceReads)

        // Detaching unregisters the InputManager listener.
        (vv.parent as ViewGroup).removeView(vv)
        settle()
        assertEquals("listener unregistered on detach", 1, unregistrations)
    }

    /** Preparing another view whose theme asks a new `@media` query must not rebuild the view on screen. */
    @Test fun preparingAnotherViewWithANewThemeMediaQueryDoesNotRebuildTheViewOnScreen() {
        val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog(
            defaultTheme = "A",
            themes = mapOf(
                "A" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "card-mod-theme" to "A",
                        "card-mod-card" to "ha-card { background: #112233; } @media (width <= 600px) { ha-card { background: #00aa44; } }",
                    ),
                ),
                "B" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "card-mod-theme" to "B",
                        "card-mod-card" to "ha-card { background: #223344; } @media (width <= 900px) { ha-card { background: #aa4400; } }",
                    ),
                ),
                "C" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "card-mod-theme" to "C",
                        "card-mod-card" to "ha-card { background: #334455; } @media (prefers-color-scheme: dark) { ha-card { background: #440088; } }",
                    ),
                ),
            ),
        )
        val viewAJson = """{"title": "A", "theme": "A", "cards": [{"type": "tile", "entity": "light.l0"}]}"""
        val viewBJson = """{"title": "B", "theme": "B", "cards": [{"type": "tile", "entity": "light.l1", "theme": "C"}]}"""
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            viewport.prefersDark = { false }
            viewport.canHover = { false }
            setThemes(catalog)
            setUserTheme("A", dark = false)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(1000 * 3 / 2, 800 * 3 / 2)) })
        settle()
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$viewAJson, $viewBJson]}""")), null)
        settle()

        val viewA = vv.viewCache[0]
        assertEquals(0x112233, fills(vv)["Lamp 0"])

        // Prepare view B in the background: it evaluates B's and C's new theme @media queries on the shared DashboardThemes.
        val viewBCfg = vv.dashboard!!.views[1]
        vv.buildView(1, viewBCfg, vv.resolveViewTheme(viewBCfg))
        settle()
        assertNotSame(null, vv.viewCache[1])

        // A layout pass on view A — at a width where nothing flipped, and crossing B's 900px breakpoint — must NOT rebuild view A.
        vv.requestLayout()
        settle()
        vv.resize(950, 800)
        assertSame("layout pass after preparing B keeps view A", viewA, vv.viewCache[0])
        vv.resize(800, 800)
        assertSame("crossing B's breakpoint does not rebuild view A", viewA, vv.viewCache[0])

        // Crossing A's own 600px breakpoint rebuilds view A once.
        vv.resize(500, 800)
        val rebuilt = vv.viewCache[0]
        assertNotSame("crossing A's own breakpoint rebuilds A", viewA, rebuilt)
        assertEquals(0x00AA44, fills(vv)["Lamp 0"])
        vv.requestLayout()
        settle()
        assertSame("rebuilt once", rebuilt, vv.viewCache[0])
    }

    /** Rotating while no theme has asked an `@media` query yet must update DashboardThemes' MediaEnv for later views. */
    @Test fun rotatingBeforeAnyThemeAsksMediaGivesLaterThemeTheNewOrientation() {
        val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog(
            defaultTheme = "Plain",
            themes = mapOf(
                "Plain" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf("card-background-color" to "#111111"),
                ),
                "Orient" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                    base = mapOf(
                        "card-mod-theme" to "Orient",
                        "card-mod-card" to "ha-card { background: #112233; } @media (orientation: landscape) { ha-card { background: #00aa44; } }",
                    ),
                ),
            ),
        )
        val vv = VitroView(activity, store, Color.BLACK).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            viewport.prefersDark = { false }
            viewport.canHover = { false }
            setThemes(catalog)
            setUserTheme("Plain", dark = false)
        }
        // Start in portrait (400 x 800 dp) on a view whose theme asks no @media queries.
        activity.setContentView(FrameLayout(activity).apply { addView(vv, FrameLayout.LayoutParams(400 * 3 / 2, 800 * 3 / 2)) })
        settle()
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views":[
                      {"path":"plain","theme":"Plain","cards":[{"type":"tile","entity":"light.l0"}]},
                      {"path":"orient","theme":"Orient","cards":[{"type":"tile","entity":"light.l1"}]}
                    ]}""",
                ),
            ),
            "plain",
        )
        settle()

        // Rotate to landscape (800 x 400 dp), then open the first view whose theme asks @media (orientation: landscape).
        vv.resize(800, 400)
        vv.navigateToView("orient")
        settle()
        assertEquals("landscape view gets the landscape @media answer", 0x00AA44, fills(vv)["Lamp 1"])
    }

    /** #3883: a pinned card that a turn shows or takes is in the overlay, once, or nowhere. */
    @Test fun aPinnedCardComesAndGoesWithThePage() {
        val view = """{"type": "custom:masonry-layout", "cards": [{"type": "tile", "entity": "light.l0"},
            ${tile(1, "ha-card { position: fixed; bottom: 20px; left: 10px; right: 30px; }", """, "view_layout": {"show": {"mediaquery": "(min-width: 600px)"}}""")},
            {"type": "tile", "entity": "light.l2"}]}"""
        val vv = page(900, 700, view)
        fun pinned() = vv.overlayLayer.let(::all).filterIsInstance<TileCardView>().filter { it.isShown }
        assertEquals(listOf("Lamp 0", "Lamp 1", "Lamp 2"), shownTiles(vv).sorted())
        assertEquals("stretched from left to right", 860 * 3 / 2, pinned().single().width)
        vv.resize(500, 700)
        assertEquals("gone", listOf("Lamp 0", "Lamp 2"), shownTiles(vv).sorted())
        vv.resize(800, 700)
        assertEquals("back, and only once", listOf("Lamp 0", "Lamp 1", "Lamp 2"), shownTiles(vv).sorted())
        assertEquals("over the page", 760 * 3 / 2, pinned().single().width)
        val now = vv.viewCache[0]
        vv.resize(700, 650)
        assertSame("still shown: not built again", now, vv.viewCache[0])
        vv.keyboardOver(700, 650, left = 300)
        assertSame("nor for the keyboard", now, vv.viewCache[0])
    }

    /**
     * What somebody types stays as the page's size gives another answer to an `@media` (#4061): the card with the query in its
     * own sheet, whose config is another one then, one in a stack with it, and one beside it.
     */
    @Test fun whatIsTypedStaysAsAMediaQueryAnswersOtherwise() {
        store.putLocal(EntityState("todo.shopping", "0", mapOf("supported_features" to 127)))
        store.putLocal(EntityState("input_text.note", "old", mapOf("min" to 0, "max" to 100, "mode" to "text")))
        val css = """"card_mod": {"style": "@media (max-width: 600px) { ha-card { background: #00ff00; } }"}"""
        val note = """{"type": "entities", "entities": ["input_text.note"]"""
        for ((what, cards) in listOf(
            "its own query" to """{"type": "todo-list", "entity": "todo.shopping", $css}""",
            "a row's card" to "$note, $css}",
            "a stack's query" to """{"type": "vertical-stack", $css, "cards": [$note}]}""",
            "in a stack beside one" to """{"type": "vertical-stack", "cards": [${tile(0, "@media (max-width: 600px) { ha-card { opacity: 0.5; } }")}, $note, $css}]}""",
            "in a conditional card" to """{"type": "conditional", "conditions": [], "card": $note, $css}}""",
            "beside one" to """$note}, ${tile(0, "@media (max-width: 600px) { ha-card { opacity: 0.5; } }")}""",
        )) {
            val vv = page(700, 700, """{"cards": [$cards]}""")
            fun field() = all(vv).filterIsInstance<EditText>().single { it.isShown }
            for ((width, text) in listOf(500 to "Milk and br", 700 to "Milk and bread")) {
                val old = field()
                old.requestFocus()
                old.setText(text)
                old.setSelection(4, 8)
                vv.resize(width, 700)
                assertNotSame("$what, $width: built again", old, field())
                assertEquals("$what, $width: the text", text, field().text.toString())
                assertEquals("$what, $width: its focus and cursor", Triple(true, 4, 8), Triple(field().isFocused, field().selectionStart, field().selectionEnd))
            }
        }
    }

    /** A web card beside a card with an `@media` keeps its page and its size as the view is built again for the answer, as it does without one. */
    @Test fun aWebCardOutlivesAnotherAnswer() {
        val green = "@media (max-width: 600px) { ha-card { background: #00ff00; } }"
        val web = """{"type": "custom:acme-card", "card_mod": {"style": "$green"}}"""
        fun view(css: String) = """{"type": "sidebar", "cards": [{"type": "vertical-stack", "cards": [${tile(0, css)}, $web]},
            {"type": "grid", "columns": 1, "cards": [${tile(1, css)}, {"type": "custom:other-card", "view_layout": {}}]}]}"""
        for (css in listOf("ha-card { background: #00ff00; }", green)) {
            val pages = ArrayList<RecordingPage>()
            val islands = VitroIslandServer(haBase = { "http://192.0.2.10:8123" }, accessToken = { null })
            try {
                val vv = page(700, 700, view(css)) {
                    it.useTestSession(accessToken = { FakeHaServer.TOKEN }, islandServer = islands, openIslandPage = { RecordingPage(activity).also { p -> pages += p } })
                }
                assertEquals("$css: a page for each web card", 2, pages.size)
                val built = vv.viewCache[0]
                val raw = JSONObject(web)
                IslandCardSizes.record(raw, 7.0)
                if (css == green) vv.resize(500, 700) else { vv.renderView(0, forceRebuild = true, pushHistory = false); settle() }
                assertNotSame("$css: built again", built, vv.viewCache[0])
                assertEquals("$css: the same pages, still open", listOf(false, false), pages.map { it.closed })
                assertEquals("$css: with the size it said", 7.0, IslandCardSizes.size(raw)!!, 0.0)
            } finally {
                islands.stop()
            }
        }
    }

    /** What auto-entities makes a web card from stays as it is written: its own page answers its `@media`. */
    @Test fun aWebCardMadeLaterKeepsItsConfig() {
        fun options(type: String) = """{"type": "$type", "card_mod": {"style": "@media (max-width: 9000px) { ha-card { padding: 0; } }"}}"""
        val view = LovelaceParser.parseView(0, JSONObject("""{"cards": [{"type": "custom:auto-entities", "card": {"type": "vertical-stack"}, "card_param": "cards",
            "filter": {"include": [{"domain": "light", "options": ${options("tile")}}, {"domain": "fan", "options": ${options("custom:acme-card")}}]}}]}"""))
        val include = ViewMedia(HostViewport(activity.resources)).of(view).cards.single().raw.getJSONObject("filter").getJSONArray("include")
        fun style(i: Int) = include.getJSONObject(i).getJSONObject("options").getJSONObject("card_mod").getString("style")
        assertEquals("the tile's is answered", " ha-card { padding: 0; } ", style(0))
        assertEquals("the web card's isn't", JSONObject(options("custom:acme-card")).getJSONObject("card_mod").getString("style"), style(1))
    }

    /** #4016's bar, on a narrow page only: as tall as its cards, where HA's lies over the whole page. */
    @Test fun aPinnedStackIsABar() {
        val vv = page(900, 700, """{"cards": [{"type": "tile", "entity": "light.l0"},
            {"type": "horizontal-stack", "cards": [{"type": "tile", "entity": "light.l1"}, {"type": "tile", "entity": "light.l2"}],
             "card_mod": {"style": ":host { display: block; padding: 4px 6px; } @media (max-width: 870px) { :host { position: fixed !important; bottom: 12px !important; left: 12px !important; right: 12px !important; z-index: 999 !important; } }"}}]}""")
        fun bar() = all(vv.overlayLayer).filterIsInstance<TileCardView>().filter { it.isShown }
        assertEquals("in its column at 900", 0, bar().size)
        vv.resize(500, 700)
        val (a, b) = bar()
        val page = IntArray(2).also(vv::getLocationInWindow)
        val at = { v: View -> IntArray(2).also(v::getLocationInWindow).let { listOf(it[0] - page[0], it[1] - page[1]) } }
        assertEquals("12 and 6 px in from each side", listOf(18 * 3 / 2, (500 - 18) * 3 / 2), listOf(at(a)[0], at(b)[0] + b.width))
        assertEquals("12 and 4 px over the bottom", (700 - 16) * 3 / 2, at(a)[1] + a.height)
        assertEquals("as tall as the tile in its column", all(vv).filterIsInstance<TileCardView>().single { it.titleView.text.toString() == "Lamp 0" }.height, a.height)
    }

    @Test fun androidsBarsShownForAMomentChangeNothing() {
        val vv = page(1280, 720, conditions)
        val built = vv.viewCache[0]
        val shown = shownTiles(vv)
        val was = activity.resources.configuration.screenHeightDp
        vv.dispatchConfigurationChanged(Configuration(activity.resources.configuration).apply { screenHeightDp = was - 110 })
        settle()
        assertSame(built, vv.viewCache[0])
        assertEquals(shown, shownTiles(vv))
        assertEquals(1280 to 720, vv.viewport.widthDp to vv.viewport.heightDp)
    }

    /** A phone in landscape with Android's bars beside the page, then half of a split screen: the window is 1920 x 1080 px, 736 x 414 in CSS px. */
    @Config(qualifiers = "w731dp-h411dp-land-420dpi")
    @Test fun aPageSmallerThanItsWindowGoesByItsOwnSize() {
        fun page(widthPx: Int, heightPx: Int) = page(0, 0, masonry) { it.layoutParams = FrameLayout.LayoutParams(widthPx, heightPx) }
        val besideTheBars = page(1794, 1017)
        assertEquals(687 to 389, besideTheBars.viewport.run { widthDp to heightDp })
        assertEquals("from 600 px", 2, columns(besideTheBars))
        val half = page(948, 1017)
        assertEquals(363 to 389, half.viewport.run { widthDp to heightDp })
        assertEquals(1, columns(half))
    }

    /** The keyboard takes 400 px of the page's height, and gives them back. */
    @Test fun theHeightStaysWhileTheKeyboardIsOpen() {
        var open = false
        val vv = page(1280, 800, conditions)
        vv.viewport.keyboardOpen = { open }
        assertEquals(listOf("Lamp 0"), shownTiles(vv))
        open = true
        vv.resize(1280, 400)
        assertEquals("open", listOf("Lamp 0"), shownTiles(vv))
        assertEquals(800, vv.viewport.heightDp)
        open = false
        vv.resize(1280, 800)
        assertEquals("closed", 800, vv.viewport.heightDp)
        vv.resize(1280, 650)
        assertEquals("lower without a keyboard", listOf("Lamp 0", "Lamp 1"), shownTiles(vv))
    }

    @Test fun aLengthInVwOrVhIsOfItsOwnPage() {
        val (small, large) = page(500, 400, masonry) to page(1280, 800, masonry)
        fun px(raw: String, vv: VitroView) = ButtonCardCss.length(raw, page = vv.viewport)!!.px(0f)
        assertEquals(listOf(50f, 40f, 128f, 80f), listOf(px("10vw", small), px("10vh", small), px("10vw", large), px("10vh", large)))
    }

    /** The rows of a button-card's own grid: 10 and 20 % of the page's height, and again once it has another. */
    @Test fun aButtonCardsGridInVhFollowsItsPage() {
        val vv = page(1280, 800, """{"cards": [{"type": "custom:button-card", "entity": "light.l0", "name": "Lamp", "styles": {"grid": [
            {"grid-template-areas": "\"i\" \"n\""}, {"grid-template-columns": "50vw"}, {"grid-template-rows": "10vh 20vh"}]}}]}""")
        fun middle(v: View) = IntArray(2).also(v::getLocationInWindow).let { it[0] + v.width / 2f to it[1] + v.height / 2f }
        /** From the icon's middle to the name's: half of each row. In CSS px. */
        fun apart(): Float {
            val card = all(vv).filterIsInstance<CustomButtonCardView>().single()
            val name = all(card).filterIsInstance<TextView>().single { it.text.toString() == "Lamp" }
            val icon = all(card).filterIsInstance<MdiIconView>().single { it.isShown }
            return (middle(name).second - middle(icon).second) / 1.5f
        }
        assertEquals("10vh / 2 + 20vh / 2 of 800", 120f, apart(), 1.5f)
        vv.resize(1280, 400)
        assertEquals("and of 400", 60f, apart(), 1.5f)
    }

    /** #4199: a Mushroom title card sized in `vw` or `vh` follows the page's size (and stays put when the keyboard opens or when sized in `px`). */
    @Test fun aMushroomTitleInVwOrVhFollowsItsPage() {
        val clampCss = ".title { font-size: clamp(30px, 6vw, 44px) !important; line-height: 10vh !important; } .header { padding-top: 5vh !important; }"
        val varCss = "ha-card { --sz: 5vw; } .title { font-size: var(--sz) !important; }"
        val pxCss = ".title { font-size: 32px !important; }"
        val vv = page(1000, 800, """{"type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr"}, "cards": [
            {"type": "custom:mushroom-title-card", "title": "Clamp", "card_mod": {"style": "$clampCss"}},
            {"type": "custom:mushroom-title-card", "title": "Var", "card_mod": {"style": "$varCss"}},
            {"type": "custom:mushroom-title-card", "title": "Fixed", "card_mod": {"style": "$pxCss"}}
        ]}""")
        val firstView = vv.viewCache[0]
        fun titleCard(text: String) = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomTitleCardView>()
            .single { (it.getChildAt(0) as TextView).text.toString() == text }
        fun titleTv(text: String) = titleCard(text).getChildAt(0) as TextView
        val clampCard = titleCard("Clamp")
        val clampTv = titleTv("Clamp")
        val fixedTv = titleTv("Fixed")
        // At 1000 x 800 (density 1.5): 6vw = 60 -> clamped 44px (66 dev px), line-height 10vh = 80px (120 dev px), padTop 5vh = 40px (60 dev px).
        assertEquals(44f * 1.5f, clampTv.textSize, 0.2f)
        assertEquals(80f * 1.5f, clampTv.height.toFloat(), 1.5f)
        assertEquals(40f * 1.5f, clampCard.paddingTop.toFloat(), 1.5f)
        assertEquals(50f * 1.5f, titleTv("Var").textSize, 0.2f)
        assertEquals(32f * 1.5f, fixedTv.textSize, 0.2f)

        // Resize to 600 x 500: view is not rebuilt; 6vw = 36px, 10vh = 50px, padTop 5vh = 25px, var 5vw = 30px.
        vv.resize(600, 500)
        assertSame("single-column grid view is not rebuilt", firstView, vv.viewCache[0])
        assertSame(clampTv, titleTv("Clamp"))
        assertSame(fixedTv, titleTv("Fixed"))
        assertEquals(36f * 1.5f, clampTv.textSize, 0.2f)
        assertEquals(50f * 1.5f, clampTv.height.toFloat(), 1.5f)
        assertEquals(25f * 1.5f, clampCard.paddingTop.toFloat(), 1.5f)
        assertEquals(30f * 1.5f, titleTv("Var").textSize, 0.2f)
        assertEquals(32f * 1.5f, fixedTv.textSize, 0.2f)

        // Resize to 400 x 500: 6vw = 24 -> clamped at 30px.
        vv.resize(400, 500)
        assertSame(firstView, vv.viewCache[0])
        assertEquals(30f * 1.5f, clampTv.textSize, 0.2f)
        assertEquals(20f * 1.5f, titleTv("Var").textSize, 0.2f)

        // Keyboard opens at 400 x 250: viewport height stays 500 so vh does not shrink.
        vv.keyboardOver(400, 500, left = 250)
        assertEquals(50f * 1.5f, clampTv.height.toFloat(), 1.5f)
        assertEquals(25f * 1.5f, clampCard.paddingTop.toFloat(), 1.5f)
    }

    /** GeckoView on Android 10: 1080 x 1920 px at 2.625x is a page of 414 x 736. */
    @Config(qualifiers = "w411dp-h731dp-420dpi")
    @Test fun aPageIsAsLargeInCssPxAsGeckoViewSaysAtAnOddDensity() {
        val page = HostViewport(activity.resources).apply { resized(1080, 1920) }
        assertEquals(414 to 736, page.widthDp to page.heightDp)
    }

    /** `ui/DisplaySize.kt` is the one place that asks for the display: a dialog or a memory budget goes through it, the page's layout asks `CardScope.viewport`. */
    @Test fun nothingElseReadsTheDisplaysSize() {
        val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }
        val reads = Regex("""\b(widthPixels|heightPixels|screenWidthDp|screenHeightDp|smallestScreenWidthDp)\b""")
        val files = RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .filter { reads.containsMatchIn(KotlinComments.code(it.readText())) }.map { RepoFiles.packagePath(it) }
        assertEquals(listOf("dev/glassworks/engine/vitro/ui/DisplaySize.kt"), files)
    }
}
