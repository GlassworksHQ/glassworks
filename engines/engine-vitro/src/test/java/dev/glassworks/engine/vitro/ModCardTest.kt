/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ModCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.cardModVar
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.EmptyCardView
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Native `custom:mod-card` (lovelace-card-mod v4.2.1, `src/mod-card.ts`):
 * - `NO_STYLE` default `ha-card` wrapper (`background: none; box-shadow: none; border: none; transition: none;`),
 * - `mod-card`'s own `card_mod` styling that wrapper (including side borders, padding, templates, and custom properties),
 * - the wrapped child keeping its own `card_mod`,
 * - `report_size` and `getCardSize` (`report_size` when truthy, else 1),
 * - and routing of the maintainer's panel-view dashboard shape (issue #1656).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(
        store: EntityStore = EntityStore(),
        subscribeTemplate: (String, (String) -> Unit) -> (() -> Unit) = { _, _ -> {} },
    ) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = subscribeTemplate,
        haUser = { JSONObject().put("id", "u1").put("is_admin", true) },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun childBuilder(ctx: VitroCardContext): (CardConfig) -> View = { c ->
        object : CardSurface(ctx) {}.apply {
            setPadding(ctx.px(12f), ctx.px(12f), ctx.px(12f), ctx.px(12f))
            addView(View(context), android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, 48))
            applyCardMod(c)
        }
    }

    private fun texts(v: View, into: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) into += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), into)
        return into
    }

    @Test
    fun defaultModCardAppliesNoStyleWrapper() {
        val ctx = context()
        val cfg = card("""{"type": "custom:mod-card", "card": {"type": "tile", "entity": "light.a"}}""")
        val view = ModCardView(ctx, cfg, childBuilder(ctx))
        view.applyCardMod(cfg)
        assertNull("NO_STYLE drops background", view.background)
        assertEquals("NO_STYLE drops border", 0, view.drawnBorderSides.sum())
        assertEquals("NO_STYLE drops border inset", 0, view.contentInsets.sum())
        assertEquals("NO_STYLE drops shadow", 0f, view.elevation, 0f)
        // The child keeps its own surface.
        val inner = view.child as CardSurface
        assertNotNull("child keeps its own card background", inner.background)
        assertTrue("child keeps its own border", inner.drawnBorderSides.sum() > 0)
    }

    @Test
    fun modCardOwnCardModStylesWrapperWhilePreservingChildCardModAndPadding() {
        val ctx = context()
        val cfg = card(
            """{
                "type": "custom:mod-card",
                "card_mod": {"style": "ha-card { background: #223344; padding-bottom: 6px; border-bottom: 2px solid #ffb86b; }"},
                "card": {
                    "type": "tile",
                    "entity": "light.a",
                    "card_mod": {"style": "ha-card { background: #112211; border: 3px solid #00ff00; }"}
                }
            }""",
        )
        val view = ModCardView(ctx, cfg, childBuilder(ctx))
        view.applyCardMod(cfg)
        // Wrapper gets background #223344, only bottom border (NO_STYLE cleared the other 3 sides!), and 6px bottom padding.
        val wrapperBg = view.background as GradientDrawable
        assertEquals(Color.parseColor("#223344"), wrapperBg.color!!.defaultColor)
        assertEquals("left border stays 0 from NO_STYLE", 0, view.drawnBorderSides[0])
        assertEquals("top border stays 0 from NO_STYLE", 0, view.drawnBorderSides[1])
        assertEquals("right border stays 0 from NO_STYLE", 0, view.drawnBorderSides[2])
        assertTrue("bottom border is drawn", view.drawnBorderSides[3] > 0)
        assertEquals("6dp padding + 2dp bottom border inset", ctx.px(6f) + view.contentInsets[3], view.paddingBottom)
        // Child's own card_mod and padding are untouched (clearDefaultInnerPadding does not wipe child padding).
        val inner = view.child as CardSurface
        assertEquals(Color.parseColor("#112211"), (inner.background as GradientDrawable).color!!.defaultColor)
        assertEquals(ctx.px(12f) + inner.contentInsets[0], inner.paddingLeft)
    }

    @Test
    fun templatedCardModKeepsNoStyleBaseEvenWhenTemplateRendersEmpty() {
        var push: ((String) -> Unit)? = null
        val ctx = context(subscribeTemplate = { _, cb -> push = cb; {} })
        val cfg = card(
            """{
                "type": "custom:mod-card",
                "card_mod": {"style": "{% if is_state('light.a', 'on') %}ha-card { background: #334455; }{% endif %}"},
                "card": {"type": "tile", "entity": "light.a"}
            }""",
        )
        val view = ModCardView(ctx, cfg, childBuilder(ctx))
        view.applyCardMod(cfg)
        assertNull("before template renders, NO_STYLE keeps wrapper transparent", view.background)
        push?.invoke("ha-card { background: #334455; }")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Color.parseColor("#334455"), (view.background as GradientDrawable).color!!.defaultColor)
        assertEquals("border stays none from NO_STYLE", 0, view.drawnBorderSides.sum())
        // Template goes empty -> reverts to NO_STYLE (transparent, no border), NOT theme card surface.
        push?.invoke("")
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("empty template stays NO_STYLE transparent", view.background)
        assertEquals("empty template stays NO_STYLE borderless", 0, view.drawnBorderSides.sum())
    }

    @Test
    fun reportSizeAndGetCardSizeMatchUpstreamModCard() {
        val plain = card("""{"type": "custom:mod-card", "card": {"type": "vertical-stack", "cards": [{"type": "tile"}, {"type": "tile"}, {"type": "tile"}]}}""")
        assertEquals("without report_size, v4.2.1 returns 1", 1.0, HaCardSize.of(plain), 0.0)

        val zero = card("""{"type": "custom:mod-card", "report_size": 0, "card": {"type": "tile"}}""")
        assertEquals("report_size: 0 is falsy in JS, returns 1", 1.0, HaCardSize.of(zero), 0.0)

        val sized = card("""{"type": "custom:mod-card", "report_size": 5, "card": {"type": "tile"}}""")
        assertEquals("truthy report_size is returned", 5.0, HaCardSize.of(sized), 0.0)

        val fractional = card("""{"type": "custom:mod-card", "report_size": 2.5, "card": {"type": "tile"}}""")
        assertEquals("fractional report_size is kept", 2.5, HaCardSize.of(fractional), 0.0)

        val stringInt = card("""{"type": "custom:mod-card", "report_size": "5", "card": {"type": "tile"}}""")
        assertEquals("numeric string report_size is parsed", 5.0, HaCardSize.of(stringInt), 0.0)

        val stringFloat = card("""{"type": "custom:mod-card", "report_size": "2.5", "card": {"type": "tile"}}""")
        assertEquals("numeric decimal string report_size is parsed", 2.5, HaCardSize.of(stringFloat), 0.0)

        val stringZero = card("""{"type": "custom:mod-card", "report_size": "0", "card": {"type": "tile"}}""")
        assertEquals("numeric string 0 still falls back to 1", 1.0, HaCardSize.of(stringZero), 0.0)
    }

    @Test
    fun missingCardDrawsEmptyTransparentModCard() {
        val ctx = context()
        val cfg = card("""{"type": "custom:mod-card"}""")
        val view = ModCardView(ctx, cfg, childBuilder(ctx))
        view.applyCardMod(cfg)
        assertTrue("missing card builds EmptyCardView inside mod-card", view.child is EmptyCardView)
        assertNull("NO_STYLE keeps missing-card mod-card transparent", view.background)
        assertEquals("NO_STYLE keeps missing-card mod-card borderless", 0, view.drawnBorderSides.sum())
        assertTrue("missing card draws no error text (matching HA's empty ha-card)", texts(view).isEmpty())
    }

    @Test
    fun customPropertiesFromModCardPropagateToNestedGrid() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Test",
                        "type": "panel",
                        "cards": [{
                            "type": "custom:mod-card",
                            "card": {
                                "type": "grid",
                                "columns": 2,
                                "square": false,
                                "cards": [
                                    {"type": "tile", "entity": "light.desk"},
                                    {"type": "tile", "entity": "light.lamp"}
                                ]
                            },
                            "card_mod": {"style": "ha-card { --grid-card-gap: 12px; background: none; border: none; box-shadow: none; }"}
                        }]
                    }]
                }""",
            ),
        )
        vv.setDashboard(dash, null)
        shadowOf(Looper.getMainLooper()).idle()
        fun findGrid(v: View): GridCardLayout? {
            if (v is GridCardLayout) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findGrid(v.getChildAt(i))?.let { return it }
            return null
        }
        val grid = findGrid(vv)
        assertNotNull("mod-card built native GridCardLayout", grid)
        grid!!.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        grid.layout(0, 0, grid.measuredWidth, grid.measuredHeight)
        val gap = grid.getChildAt(1).left - grid.getChildAt(0).right
        assertEquals("--grid-card-gap: 12px inherited from mod-card", Math.round(12f * activity.resources.displayMetrics.density), gap)
    }

    @Test
    fun routingForIssue1656ShapeDrawsBuiltInsNativelyAndSendsStyledMushroomToIslands() {
        val scripts = IslandScripts.of(
            listOf(
                LovelaceResource("/hacsfiles/lovelace-card-mod/card-mod.js", "module"),
                LovelaceResource("/hacsfiles/lovelace-mushroom/mushroom.js", "module"),
            ),
        )
        assertTrue("card-mod.js provides custom:mod-card", scripts.provides("custom:mod-card"))
        assertEquals(setOf("card-mod.js"), VitroSupport.CARD_SCRIPTS["custom:mod-card"])

        val view = LovelaceParser.parseView(
            0,
            JSONObject(
                """{
                    "title": "Panel",
                    "path": "panel",
                    "type": "panel",
                    "background": "linear-gradient(180deg,#040508 0%,#020304 100%) fixed",
                    "cards": [{
                        "type": "custom:mod-card",
                        "card": {
                            "type": "vertical-stack",
                            "cards": [
                                {
                                    "type": "custom:mod-card",
                                    "card": {
                                        "type": "markdown",
                                        "text_only": true,
                                        "content": "**12:00** *Monday* <ha-icon icon=\"mdi:weather-sunny\"></ha-icon>`sunny 21°`",
                                        "card_mod": {
                                            "style": {
                                                ".": "ha-card{background:none !important;border:none !important;}",
                                                "ha-markdown$": "strong{background:linear-gradient(90deg,#fff,#ffd9b0);-webkit-background-clip:text;}"
                                            }
                                        }
                                    },
                                    "card_mod": {
                                        "style": "ha-card{background:none;border:none;border-bottom:1px solid rgba(255,184,107,0.45);padding-bottom:6px;}"
                                    }
                                },
                                {
                                    "type": "grid",
                                    "columns": 3,
                                    "square": false,
                                    "cards": [{
                                        "type": "vertical-stack",
                                        "cards": [
                                            {
                                                "type": "heading",
                                                "heading": "Lounge",
                                                "heading_style": "subtitle",
                                                "icon": "mdi:sofa",
                                                "badges": [{"type": "entity", "entity": "sensor.lounge_temp", "show_icon": true, "show_state": true, "color": "#ffb86b"}],
                                                "card_mod": {"style": "ha-card{height:36px !important;letter-spacing:.14em;text-transform:uppercase;}"}
                                            },
                                            {
                                                "type": "custom:mushroom-light-card",
                                                "entity": "light.lounge_main",
                                                "name": "All Lights",
                                                "use_light_color": true,
                                                "show_brightness_control": true,
                                                "card_mod": {
                                                    "style": {
                                                        ".": "ha-card::before{content:'';opacity:0.6;}",
                                                        "mushroom-shape-icon$": ".shape{background:none !important;}"
                                                    }
                                                }
                                            },
                                            {
                                                "type": "custom:mod-card",
                                                "card": {
                                                    "type": "grid",
                                                    "columns": 2,
                                                    "square": false,
                                                    "cards": [{
                                                        "type": "custom:mushroom-entity-card",
                                                        "entity": "automation.scene_warm",
                                                        "layout": "vertical",
                                                        "icon_type": "none",
                                                        "secondary_info": "none",
                                                        "card_mod": {
                                                            "style": {
                                                                ".": "ha-card::after{content:'';width:18px;height:2px;background:#ffb86b;}",
                                                                "mushroom-shape-icon$": ".shape{background:none !important;}"
                                                            }
                                                        }
                                                    }]
                                                },
                                                "card_mod": {"style": "ha-card{--grid-card-gap:12px;background:none;border:none;box-shadow:none;}"}
                                            }
                                        ]
                                    }]
                                }
                            ]
                        }
                    }]
                }""",
            ),
        )
        assertNull("whole view stays in Vitro (no WebFallback)", WebFallback.viewReason(view))
        val rootMod = view.cards.single()
        assertFalse("outer mod-card is native", rootMod.inIsland(scripts))
        val vstack = rootMod.childCards.single()
        assertFalse("vertical-stack is native", vstack.inIsland(scripts))
        val mdMod = vstack.childCards[0]
        assertFalse("mod-card around markdown stays native with supported border-bottom/padding", mdMod.inIsland(scripts))
        assertFalse("markdown stays native", mdMod.childCards.single().inIsland(scripts))
        val innerStack = vstack.childCards[1].childCards[0]
        assertFalse("heading stays native", innerStack.childCards[0].inIsland(scripts))
        assertTrue("styled mushroom-light-card goes to island", innerStack.childCards[1].inIsland(scripts))
        val gridMod = innerStack.childCards[2]
        assertFalse("nested mod-card around grid stays native", gridMod.inIsland(scripts))
        assertTrue("styled mushroom-entity-card goes to island", gridMod.childCards.single().childCards.single().inIsland(scripts))

        val counts = CardRouter.tierCounts(view, scripts)
        assertEquals("markdown + heading are Tier 1 native", 2, counts[CardTier.NATIVE_CORE])
        assertEquals("2 styled mushroom cards are Tier 3 islands", 2, counts[CardTier.WEB_ISLAND])
        val refs = CardRouter.referencedEntities(view)
        assertTrue("referencedEntities walks through mod-card", "sensor.lounge_temp" in refs && "light.lounge_main" in refs && "automation.scene_warm" in refs)
    }

    @Test
    fun modCardAroundCustomCardWithUnsupportedCardModGoesToIsland() {
        val scripts = IslandScripts.of(
            listOf(
                LovelaceResource("/hacsfiles/lovelace-card-mod/card-mod.js", "module"),
                LovelaceResource("/hacsfiles/lovelace-mushroom/mushroom.js", "module"),
            ),
        )
        val c = card(
            """{
                "type": "custom:mod-card",
                "card_mod": {"style": "ha-card::after { content: ''; }"},
                "card": {"type": "custom:mushroom-entity-card", "entity": "light.a"}
            }""",
        )
        assertEquals(CardRoute.ISLAND, CardCompat.check(c).route)
        assertTrue("mod-card with only custom child and ::after goes to island", c.inIsland(scripts))
    }

    @Test
    fun modCardAroundBuiltInWithUnsupportedWrapperCardModRoutesToWebFrontend() {
        val cases = listOf(
            "shadow DOM path" to """{"type": "custom:mod-card", "card_mod": {"style": {"hui-horizontal-stack-card$": "#root{justify-content:space-between}"}}, "card": {"type": "horizontal-stack", "cards": [{"type": "tile", "entity": "light.a"}]}}""",
            "pseudo-element" to """{"type": "custom:mod-card", "card_mod": {"style": "ha-card::after { content: ''; }"}, "card": {"type": "markdown", "content": "Hi"}}""",
            "at-rule" to """{"type": "custom:mod-card", "card_mod": {"style": "@media (max-width: 600px) { ha-card { padding: 0; } }"}, "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}]}}""",
            "border-image" to """{"type": "custom:mod-card", "card_mod": {"style": "ha-card { border-image: linear-gradient(90deg, #ffb86b, #9a8cff) 1; }"}, "card": {"type": "markdown", "content": "Hi"}}""",
            "keyframes+animation" to """{"type": "custom:mod-card", "card_mod": {"style": "@keyframes sweep { 0% { opacity: 0; } } ha-card { animation: sweep 1s; }"}, "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}]}}""",
        )
        for ((label, json) in cases) {
            val c = card(json)
            assertNotNull("$label sends mod-card wrapping built-in to HA frontend", WebFallback.cardReason(c))
        }
        val supported = card(
            """{"type": "custom:mod-card", "card_mod": {"style": "ha-card { background: none; border: none; border-bottom: 1px solid #ffb86b; padding-bottom: 6px; }"}, "card": {"type": "markdown", "content": "Hi"}}""",
        )
        assertNull("supported wrapper card_mod with side border stays native", WebFallback.cardReason(supported))
    }

    @Test
    fun modCardIgnoresDirectStackChildOwnCardModWhileApplyingOwnAndGrandchildCardMod() {
        val store = EntityStore().apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")))
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Test",
                        "type": "panel",
                        "cards": [{
                            "type": "custom:mod-card",
                            "card_mod": {"style": "ha-card { --vertical-stack-card-gap: 14px; background: none; border: none; }"},
                            "card": {
                                "type": "vertical-stack",
                                "card_mod": {"style": ":host { padding: 40px; margin: 30px; --vertical-stack-card-gap: 4px; }"},
                                "cards": [
                                    {"type": "tile", "entity": "light.desk", "card_mod": {"style": "ha-card { background: #112233; }"}},
                                    {"type": "tile", "entity": "light.lamp"}
                                ]
                            }
                        }]
                    }]
                }""",
            ),
        )
        vv.setDashboard(dash, null)
        shadowOf(Looper.getMainLooper()).idle()
        fun findMod(v: View): ModCardView? {
            if (v is ModCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findMod(v.getChildAt(i))?.let { return it }
            return null
        }
        val mod = findMod(vv)!!
        mod.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        mod.layout(0, 0, mod.measuredWidth, mod.measuredHeight)
        // The direct vertical-stack child must NOT receive its own 40px padding or 30px margin (no hui-card around it in HA).
        fun findStack(v: View): LinearLayout? {
            if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL && v.childCount == 2) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findStack(v.getChildAt(i))?.let { return it }
            return null
        }
        val stack = findStack(mod)!!
        assertEquals("direct stack child ignores its own card_mod padding", 0, stack.paddingLeft)
        assertEquals("direct stack child ignores its own card_mod top padding", 0, stack.paddingTop)
        assertEquals("direct stack child keeps mod-card's 14px gap (ignoring its own 4px)", Math.round(14f * activity.resources.displayMetrics.density), stack.getChildAt(1).top - stack.getChildAt(0).bottom)
        // Grandchild tile still keeps its own card_mod background.
        val tileSurface = stack.getChildAt(0) as CardSurface
        assertEquals(Color.parseColor("#112233"), (tileSurface.background as GradientDrawable).color!!.defaultColor)
    }

    @Test
    fun modCardLegacyStyleAndChildVisibilityFallBack() {
        val legacy = card("""{"type": "custom:mod-card", "style": "ha-card { background: red; }", "card": {"type": "tile", "entity": "light.a"}}""")
        assertNotNull("legacy top-level style falls back", WebFallback.cardReason(legacy))
        val vis = card(
            """{"type": "custom:mod-card", "card": {"type": "tile", "entity": "light.a", "visibility": [{"condition": "state", "entity": "light.a", "state": "on"}]}}""",
        )
        assertNotNull("child visibility falls back because mod-card skips hui-card", WebFallback.cardReason(vis))
    }

    @Test
    fun panelIslandInheritsZeroBorderWidthUnlessTheEnclosingCardOverridesIt() {
        val ctx = context()
        fun css(inherited: Map<String, String> = emptyMap()) =
            WebIslandCardView.themeCss(ctx, fillViewport = false, inherited = inherited)
        val zero = "--ha-card-border-width: 0;"
        assertFalse(css().contains(zero))
        ctx.viewType = "panel"
        // mod-card-panel-shape: Mushroom subtracts this width on each side. With the 1px
        // fallback its 112px light card shrinks to 110px, moving Loft up 3 device px at hdpi.
        assertTrue(css().contains(zero))
        val override = css(mapOf("ha-card-border-width" to "2px"))
        assertTrue(override.contains("--ha-card-border-width: 2px;"))
        assertFalse(override.contains(zero))
    }

    @Test
    fun headingTextAndIconUseTheCardModColorForTheirStyle() {
        val ctx = context().apply { cardVars = mapOf("secondary-text-color" to "#abcdef") }
        fun check(style: String, css: String, expected: Int) {
            val cfg = card(
                """{"type":"heading","heading":"Loft","heading_style":"$style","icon":"mdi:bed-king",
                    "card_mod":{"style":"ha-card { $css }"}}""",
            )
            val view = dev.glassworks.engine.vitro.cards.HeadingCardView(ctx, cfg)
            fun descendants(v: View): List<View> = if (v is ViewGroup) {
                (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) }
            } else listOf(v)
            val children = descendants(view)
            assertEquals(expected, children.filterIsInstance<TextView>().single().currentTextColor)
            assertEquals(expected, children.filterIsInstance<MdiIconView>().single().tintColor)
        }
        val css = "--primary-text-color:#8a95a8; --secondary-text-color:#6f7b90;"
        check("subtitle", css, Color.parseColor("#6f7b90"))
        check("title", css, Color.parseColor("#8a95a8"))
        check("subtitle", "", Color.parseColor("#abcdef"))
        check("title", "", ctx.theme.primaryTextColor)
    }

    @Test
    fun headingCardHonorsCardModHeightAndKeepsRowAtBottom() {
        val ctx = context()
        val cfg = card(
            """{
                "type": "heading",
                "heading": "Lounge",
                "heading_style": "subtitle",
                "card_mod": {"style": "ha-card { height: 36px !important; }"}
            }""",
        )
        val view = dev.glassworks.engine.vitro.cards.HeadingCardView(ctx, cfg)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertEquals("heading honors card_mod height: 36px", ctx.px(36f), view.measuredHeight)
        assertTrue("row pushed toward bottom for justify-content: flex-end", view.paddingTop > ctx.px(10f))
    }

    @Test
    fun headingCardResolvesInheritedCardVarsAndRejectsCalcHeight() {
        val store = EntityStore()
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Panel",
                        "type": "panel",
                        "cards": [{
                            "type": "custom:mod-card",
                            "card_mod": {"style": "ha-card { --heading-height: 36px; background: none; border: none; }"},
                            "card": {
                                "type": "heading",
                                "heading": "Inherited",
                                "heading_style": "subtitle",
                                "card_mod": {"style": "ha-card { height: var(--heading-height); }"}
                            }
                        }]
                    }]
                }""",
            ),
        )
        vv.setDashboard(dash, null)
        shadowOf(Looper.getMainLooper()).idle()
        vv.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        vv.layout(0, 0, 400, 480)
        fun findHeading(v: View): dev.glassworks.engine.vitro.cards.HeadingCardView? {
            if (v is dev.glassworks.engine.vitro.cards.HeadingCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findHeading(v.getChildAt(i))?.let { return it }
            return null
        }
        val inherited = findHeading(vv)
        assertNotNull("mod-card built HeadingCardView", inherited)
        val dp = activity.resources.displayMetrics.density
        assertEquals("heading resolves var(--heading-height) from mod-card's cardVars", Math.round(36f * dp), inherited!!.measuredHeight)

        // Unsupported calc() height must NOT apply the first operand (40dp); keep default 24dp.
        val ctx = context()
        val calcView = dev.glassworks.engine.vitro.cards.HeadingCardView(
            ctx,
            card("""{"type": "heading", "heading": "Calc", "heading_style": "subtitle", "card_mod": {"style": "ha-card { height: calc(40px + 20px); }"}}"""),
        )
        calcView.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertEquals("calc() height is ignored instead of taking 40px", ctx.px(24f), calcView.measuredHeight)

        // Literal rem length still works.
        val remView = dev.glassworks.engine.vitro.cards.HeadingCardView(
            ctx,
            card("""{"type": "heading", "heading": "Rem", "heading_style": "subtitle", "card_mod": {"style": "ha-card { height: 2.5rem; }"}}"""),
        )
        remView.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertEquals("literal 2.5rem resolves to 40dp", ctx.px(40f), remView.measuredHeight)
    }

    @Test
    fun tallNativeModCardInPanelViewScrollsWhileIslandPanelKeepsFullViewportHeight() {
        val store = EntityStore().apply {
            for (i in 1..12) putLocal(EntityState("light.room_$i", "on", mapOf("friendly_name" to "Room $i")))
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        val tiles = (1..12).joinToString(",") { """{"type": "tile", "entity": "light.room_$it"}""" }
        val dash = LovelaceParser.parseDashboard(
            JSONObject(
                """{
                    "views": [{
                        "title": "Tall Panel",
                        "type": "panel",
                        "cards": [{
                            "type": "custom:mod-card",
                            "card": {"type": "vertical-stack", "cards": [$tiles]}
                        }]
                    }]
                }""",
            ),
        )
        vv.setDashboard(dash, null)
        shadowOf(Looper.getMainLooper()).idle()
        vv.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        vv.layout(0, 0, 960, 480)
        fun findMod(v: View): ModCardView? {
            if (v is ModCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findMod(v.getChildAt(i))?.let { return it }
            return null
        }
        val mod = findMod(vv)
        assertNotNull("panel view builds native ModCardView", mod)
        assertTrue("tall native mod-card keeps full content height (> 480px), got ${mod!!.height}", mod.height > 480)
        val scroller = generateSequence(mod.parent as? View) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().firstOrNull()
        assertNotNull("tall native panel card is wrapped in a ScrollView", scroller)
        assertTrue("scroller can scroll vertically to reveal clipped content", scroller!!.canScrollVertically(1))

        // Full-viewport island panel card still fills the viewport inside a non-scrolling FrameLayout.
        val islandView = VitroView(activity, store, 0xFF000000.toInt())
        islandView.holdFirstBuildForStatesMs = 0
        islandView.useTestSession(accessToken = { FakeHaServer.TOKEN })
        islandView.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject("""{"views": [{"title": "Island Panel", "type": "panel", "cards": [{"type": "custom:acme-panel-card"}]}]}"""),
            ),
            null,
        )
        shadowOf(Looper.getMainLooper()).idle()
        islandView.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        islandView.layout(0, 0, 960, 480)
        fun findIsland(v: View): WebIslandCardView? {
            if (v is WebIslandCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findIsland(v.getChildAt(i))?.let { return it }
            return null
        }
        val island = findIsland(islandView)
        assertNotNull("panel view builds island card", island)
        assertEquals("island panel card keeps full viewport height", 480, island!!.height)
        assertTrue(
            "island panel card is not wrapped in a ScrollView",
            generateSequence(island.parent as? View) { it.parent as? View }.none { it is android.widget.ScrollView },
        )
    }

    @Test
    fun panelViewWithIframeOrIslandAndCardModMarginKeepsViewportHeightWithoutScrollView() {
        val store = EntityStore()
        val dp = activity.resources.displayMetrics.density
        val marginPx = Math.round(8f * dp)

        // 1. iframe panel card with card_mod margin must not collapse to 0 height inside a ScrollView.
        val iframeHost = VitroView(activity, store, 0xFF000000.toInt())
        iframeHost.holdFirstBuildForStatesMs = 0
        iframeHost.useTestSession(accessToken = { FakeHaServer.TOKEN })
        iframeHost.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [{
                            "title": "Frame Panel",
                            "type": "panel",
                            "cards": [{
                                "type": "iframe",
                                "url": "https://example.com/",
                                "card_mod": {"style": "ha-card { margin: 8px; }"}
                            }]
                        }]
                    }""",
                ),
            ),
            null,
        )
        shadowOf(Looper.getMainLooper()).idle()
        iframeHost.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        iframeHost.layout(0, 0, 960, 480)
        fun findIframe(v: View): dev.glassworks.engine.vitro.cards.IframeCardView? {
            if (v is dev.glassworks.engine.vitro.cards.IframeCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findIframe(v.getChildAt(i))?.let { return it }
            return null
        }
        val iframe = findIframe(iframeHost)
        assertNotNull("panel view builds IframeCardView", iframe)
        assertEquals("iframe panel card with 8px margin keeps viewport height minus margin", 480 - 2 * marginPx, iframe!!.height)
        assertTrue(
            "iframe panel card with margin has no ScrollView above it",
            generateSequence(iframe.parent as? View) { it.parent as? View }.none { it is android.widget.ScrollView },
        )

        // 2. WebIslandCardView panel card wrapped in MarginCardFrame (stylesOwnCardMod == false: Jinja present without
        // card-mod.js resource) also keeps viewport height minus margin with no ScrollView above it.
        val islandHost = VitroView(activity, store, 0xFF000000.toInt())
        islandHost.holdFirstBuildForStatesMs = 0
        islandHost.useTestSession(accessToken = { FakeHaServer.TOKEN })
        islandHost.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{
                        "views": [{
                            "title": "Island Margin Panel",
                            "type": "panel",
                            "cards": [{
                                "type": "custom:acme-panel-card",
                                "card_mod": {"style": "ha-card { margin: 8px; } {{ '' }}"}
                            }]
                        }]
                    }""",
                ),
            ),
            null,
        )
        shadowOf(Looper.getMainLooper()).idle()
        islandHost.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        islandHost.layout(0, 0, 960, 480)
        fun findIsland(v: View): WebIslandCardView? {
            if (v is WebIslandCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findIsland(v.getChildAt(i))?.let { return it }
            return null
        }
        val island = findIsland(islandHost)
        assertNotNull("panel view builds WebIslandCardView", island)
        assertEquals("island panel card with 8px margin keeps viewport height minus margin", 480 - 2 * marginPx, island!!.height)
        assertTrue(
            "island panel card with margin has no ScrollView above it",
            generateSequence(island.parent as? View) { it.parent as? View }.none { it is android.widget.ScrollView },
        )
    }

    private fun buildDashboardView(dashboardJson: String, vararg states: EntityState): VitroView {
        val store = EntityStore().apply { states.forEach(::putLocal) }
        return VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboardJson)), null)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun panelViewGivesNativeModCardContentHeightNotViewportHeight() {
        val vv = buildDashboardView(
            """{
                "views": [{
                    "title": "Panel",
                    "type": "panel",
                    "cards": [{
                        "type": "custom:mod-card",
                        "card": {"type": "tile", "entity": "light.desk"}
                    }]
                }]
            }""",
            EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")),
        )
        vv.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        vv.layout(0, 0, 960, 480)
        fun findMod(v: View): ModCardView? {
            if (v is ModCardView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findMod(v.getChildAt(i))?.let { return it }
            return null
        }
        val mod = findMod(vv)
        assertNotNull("panel view builds native ModCardView", mod)
        assertTrue("panel view native mod-card keeps content height (< 480px), got ${mod!!.height}", mod.height in 1 until 400)
    }

    @Test
    fun markdownBackgroundClipTextKeepsVisibleTextWithoutOpaqueBox() {
        val ctx = context()
        val cfg = card(
            """{
                "type": "markdown",
                "text_only": true,
                "content": "**10:08**",
                "card_mod": {
                    "style": {
                        "ha-markdown$": "strong { background: linear-gradient(90deg, #ffffff 0%, #ffd9b0 100%); -webkit-background-clip: text; background-clip: text; color: transparent; }"
                    }
                }
            }""",
        )
        val view = dev.glassworks.engine.vitro.cards.MarkdownCardView(ctx, cfg)
        fun findText(v: View): TextView? {
            if (v is TextView && v.text.toString().contains("10:08")) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i))?.let { return it }
            return null
        }
        val tv = findText(view)
        assertNotNull("markdown renders 10:08", tv)
        val sp = tv!!.text as android.text.Spanned
        val bgSpans = sp.getSpans(0, sp.length, android.text.style.BackgroundColorSpan::class.java)
        assertEquals("background-clip: text does not paint a solid background box", 0, bgSpans.size)
        val fgSpans = sp.getSpans(0, sp.length, android.text.style.ForegroundColorSpan::class.java)
        assertTrue("transparent color falls back to gradient's first color (#ffffff)", fgSpans.any { Color.alpha(it.foregroundColor) == 0xFF })
    }

    @Test
    fun unusedKeyframesOnModCardStaysNative() {
        // #1677: @keyframes alone has no effect without an animation property (which already triggers fallback).
        val c = card("""{"type": "custom:mod-card", "card_mod": {"style": "@keyframes sweep { 0% { opacity: 0; } }"}, "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}]}}""")
        assertNull("unused @keyframes on mod-card stays native (no WebFallback)", WebFallback.cardReason(c))
        assertTrue("unused @keyframes on mod-card has no compat reasons: ${CardCompat.check(c).reasons}", CardCompat.check(c).reasons.isEmpty())
    }

    @Test
    fun modCardDirectSwipeAndLayoutCardChildrenIgnoreTheirOwnCardMod() {
        // #1677: HA creates mod-card's direct child via createCardElement (no hui-card wrapper), so direct children
        // without their own ha-card (such as swipe-card and layout-card) have their own card_mod ignored in HA.
        val vv = buildDashboardView(
            """{
                "views": [{
                    "title": "Test",
                    "cards": [
                        {
                            "type": "custom:mod-card",
                            "card_mod": {"style": "ha-card { --vertical-stack-card-gap: 14px; }"},
                            "card": {
                                "type": "custom:swipe-card",
                                "card_mod": {"style": ":host { opacity: 0.3; margin: 20px; --vertical-stack-card-gap: 4px; }"},
                                "cards": [{
                                    "type": "vertical-stack",
                                    "cards": [
                                        {"type": "tile", "entity": "light.desk"},
                                        {"type": "tile", "entity": "light.lamp"}
                                    ]
                                }]
                            }
                        },
                        {
                            "type": "custom:mod-card",
                            "card_mod": {"style": "ha-card { --vertical-stack-card-gap: 14px; }"},
                            "card": {
                                "type": "custom:layout-card",
                                "layout_type": "vertical-layout",
                                "card_mod": {"style": ":host { margin: 20px; --vertical-stack-card-gap: 4px; }"},
                                "cards": [{
                                    "type": "vertical-stack",
                                    "cards": [
                                        {"type": "tile", "entity": "light.desk"},
                                        {"type": "tile", "entity": "light.lamp"}
                                    ]
                                }]
                            }
                        }
                    ]
                }]
            }""",
            EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")),
            EntityState("light.lamp", "off", mapOf("friendly_name" to "Lamp")),
        )
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        val mods = all(vv).filterIsInstance<ModCardView>()
        assertEquals(2, mods.size)
        val expectedGap = Math.round(14f * activity.resources.displayMetrics.density)
        for (m in mods) {
            m.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            m.layout(0, 0, m.measuredWidth, m.measuredHeight)
        }
        val swipeMod = mods[0]
        val swipe = all(swipeMod).filterIsInstance<dev.glassworks.engine.vitro.cards.SwipeCardView>().single()
        assertEquals("swipe-card direct child ignores its own card_mod opacity", 1f, swipe.alpha, 0f)
        assertFalse("swipe-card direct child ignores its own card_mod margin", swipeMod.child is dev.glassworks.engine.vitro.ui.MarginCardFrame)
        val swipeStack = all(swipeMod).filterIsInstance<LinearLayout>().first { it.orientation == LinearLayout.VERTICAL && it.childCount == 2 }
        assertEquals("swipe-card ignores its own custom property override", expectedGap, swipeStack.getChildAt(1).top - swipeStack.getChildAt(0).bottom)

        val layoutMod = mods[1]
        assertFalse("layout-card direct child ignores its own card_mod margin", layoutMod.child is dev.glassworks.engine.vitro.ui.MarginCardFrame)
        val layoutStack = all(layoutMod).filterIsInstance<LinearLayout>().first { it.orientation == LinearLayout.VERTICAL && it.childCount == 2 }
        assertEquals("layout-card ignores its own custom property override", expectedGap, layoutStack.getChildAt(1).top - layoutStack.getChildAt(0).bottom)
    }

    /**
     * The text color a card_mod gives a heading's card ([cardModVar], #3231 review) follows the CSS cascade: of the
     * card's own `ha-card` declarations, `!important` beats normal and then the later one wins; a `:host` declaration
     * only reaches `ha-card` by inheritance, so it counts when `ha-card` declares none, whatever its importance.
     */
    @Test
    fun aCardModColorFollowsTheCascade() {
        fun color(style: String) = cardModVar(JSONObject().put("type", "heading").put("card_mod", JSONObject().put("style", style)), emptyMap(), "primary-text-color")
        assertEquals("!important beats a later normal one", "red",
            color("ha-card { --primary-text-color: red !important } ha-card { --primary-text-color: blue }"))
        assertEquals("of two normal ones, the later", "blue",
            color("ha-card { --primary-text-color: red } ha-card { --primary-text-color: blue }"))
        assertEquals("of two important ones, the later", "blue",
            color("ha-card { --primary-text-color: red !important; --primary-text-color: blue ! important }"))
        assertEquals("a direct ha-card beats a later :host", "red",
            color("ha-card { --primary-text-color: red } :host { --primary-text-color: blue }"))
        assertEquals("a direct ha-card beats an inherited :host !important", "red",
            color(":host { --primary-text-color: blue !important } ha-card { --primary-text-color: red }"))
        assertEquals("without ha-card's, :host's, !important first", "blue",
            color(":host { --primary-text-color: blue !important } :host { --primary-text-color: green }"))
        assertEquals("a rule for both is ha-card's own", "red",
            color("ha-card, :host { --primary-text-color: red } :host { --primary-text-color: blue !important }"))
        assertNull("none set", color("ha-card { color: red }"))
    }
}
