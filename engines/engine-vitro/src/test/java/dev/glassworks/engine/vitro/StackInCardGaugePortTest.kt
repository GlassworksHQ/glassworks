/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.McgDialView
import dev.glassworks.engine.vitro.cards.ModernCircularGaugeCardView
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.VerticalStackInCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.drawsShadow
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * vertical-stack-in-card 1.1.4 and modern-circular-gauge 0.15.0, as ported from their sources: the stack takes its
 * cards' borders and shadows off and keeps their fill, with no gap; the gauge fills the slot it's given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StackInCardGaugePortTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    /** A stand-in for VitroView.buildCard: a card with the theme's surface, 56 px tall, its card_mod applied. */
    private fun builder(store: EntityStore): (CardConfig) -> View = { c ->
        object : CardSurface(context(store)) {}.apply {
            addView(View(context), android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, 56))
            applyCardMod(c)
        }
    }

    private fun View.layoutAt(widthPx: Int, heightPx: Int? = null) {
        measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            heightPx?.let { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }

    /**
     * A card whose content is the type's px tall (`short`: 38, `tall` and `wholeTall`: 56) and 0.4 px more exact (0 for
     * `wholeTall`) (a heading's 25.6 CSS px
     * line at 1.5x), reporting its own exact height when stretched taller; `plain` reports none.
     */
    private fun exactCard(store: EntityStore): (CardConfig) -> View = { c ->
        if (c.type == "plain") builder(store)(c) else {
            val inner = View(activity)
            object : CardSurface(context(store)), dev.glassworks.engine.vitro.ui.ExactHeight {
                override val exactHeightPx: Float get() = paddingTop + paddingBottom + inner.measuredHeight + if (c.type == "wholeTall") 0f else 0.4f
            }.apply {
                addView(inner, android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, if (c.type == "short") 38 else 56))
            }
        }
    }

    @Test
    fun anInvalidModeReplacesOnlyTheInnerStackWithAnError() {
        val st = EntityStore()
        for (mode in listOf("null", "\"\"", "\"unknown\"", "false", "0")) {
            val config = card("""{"type":"custom:stack-in-card","title":"Room","mode":$mode,"cards":[{"type":"entities","entities":["light.a"]}]}""")
            val stack = StackInCardView(context(st), config, { error("mode $mode must not build the cards") })
            stack.layoutAt(400)
            assertTrue(mode, "Room" in stack.texts())
            assertTrue(mode, stack.all().filterIsInstance<ErrorCardView>().single().height > 0)
            assertEquals(mode, 1.0, HaCardSize.of(config), 0.0)
        }
    }

    @Test
    fun aHorizontalVerticalStackInCardReportsItsTallestCardsExactHeight() {
        // #3305: `horizontal: true` lays its cards out in a row as tall as the tallest. It reported no exact height, so a
        // section under it started at a whole px, the fraction above it lost (#3298's device run, batch b706b).
        val st = EntityStore()
        fun row(vararg types: String) = VerticalStackInCardView(context(st), card(
            """{"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [${types.joinToString(",") { "{\"type\": \"$it\"}" }}]}"""),
            exactCard(st)).apply { layoutAt(400) }
        val same = row("short", "short")
        assertEquals(same.measuredHeight + 0.4f, same.exactHeightPx, 1e-3f)
        // A short card beside a tall one is stretched to the row; the row's exact height is the tall card's 56.4, read
        // at each card's own height (#3319 review: reading the stretched one's against the row's gave none).
        val mixed = row("short", "tall")
        assertEquals(mixed.measuredHeight + 0.4f, mixed.exactHeightPx, 1e-3f)
        assertEquals("the short card stretched to the row", mixed.children[1].height, mixed.children[0].height)
        // A card in the row that reports none: the row reports none, as a vertical stack does.
        assertTrue(row("short", "plain").exactHeightPx.isNaN())
    }

    @Test
    fun aNestedStackStretchedInAHorizontalRowCountsAtItsOwnHeight() {
        // #3319 review (Codacy): a vertical-stack-in-card of a 38.4 px card beside a whole 56 px one. Stretched to the
        // row, the nested stack reports its stretched height plus its fraction, 56.4; the row is the whole 56's, so it
        // reads each card's exact height at its own height, before the stretch.
        val st = EntityStore()
        lateinit var build: (CardConfig) -> View
        build = { c -> if (c.type == "custom:vertical-stack-in-card") VerticalStackInCardView(context(st), c, build) else exactCard(st)(c) }
        val stack = VerticalStackInCardView(context(st), card("""{"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [
            {"type": "custom:vertical-stack-in-card", "cards": [{"type": "short"}]}, {"type": "wholeTall"}]}"""), build)
        stack.layoutAt(400)
        assertEquals("the nested stack stretched to the row", stack.children[1].height, stack.children[0].height)
        assertEquals(stack.measuredHeight.toFloat(), stack.exactHeightPx, 1e-3f)
    }

    @Test
    fun aHorizontalRowOfEntitiesCardsOfTwoSizesReportsTheTallerOnesExactHeight() {
        // #3319 review: an entities card of one row beside one of two, each its own exact height (#3305); the row is the
        // taller card's, the shorter stretched to it.
        val st = EntityStore().apply {
            for (id in listOf("light.a", "light.b")) putLocal(dev.glassworks.engine.vitro.data.EntityState(id, "on", mapOf("friendly_name" to id)))
        }
        val stack = VerticalStackInCardView(context(st), card("""{"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [
            {"type": "entities", "entities": ["light.a"]}, {"type": "entities", "entities": ["light.a", {"type": "divider"}, "light.b"]}]}"""),
            { c -> dev.glassworks.engine.vitro.cards.EntitiesCardView(context(st), c) })
        stack.layoutAt(400)
        val tall = stack.children[1] as dev.glassworks.engine.vitro.cards.EntitiesCardView
        assertTrue(stack.children[0].height == tall.height)
        assertEquals(stack.measuredHeight - tall.measuredHeight + tall.exactHeightPx, stack.exactHeightPx, 1e-3f)
        assertTrue(!stack.exactHeightPx.isNaN())
    }

    @Test
    fun verticalStackInCardTakesItsCardsBordersAndShadowsOffAndKeepsTheirFill() {
        val st = EntityStore()
        val theme = context(st).theme
        val stack = VerticalStackInCardView(
            context(st),
            card(
                """{"type": "custom:vertical-stack-in-card", "title": "Lights", "cards": [
                   {"type": "tile", "entity": "light.a"},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { border: 3px solid red; background: #0000ff; }"}}]}""",
            ),
            builder(st),
        )
        assertEquals(2, stack.children.size)
        for ((i, child) in stack.children.withIndex()) {
            val surface = child as CardSurface
            // `box-shadow: none; border: none` inline (vertical-stack-in-card.js:234-235): no card_mod brings them back.
            assertTrue("card $i is borderless", surface.borderless)
            assertEquals("card $i has no border", 0, surface.drawnBorderSides.sum())
            assertEquals("card $i has no shadow", 0f, child.elevation, 0f)
            // Its fill and its corners stay: vertical-stack-in-card doesn't touch them.
            val fill = child.background as GradientDrawable
            assertNotEquals("card $i keeps its fill", Color.TRANSPARENT, fill.color!!.defaultColor)
            assertTrue("card $i keeps its corners", fill.cornerRadius > 0f)
        }
        assertEquals("the theme's fill", theme.cardBackgroundColor, (stack.children[0].background as GradientDrawable).color!!.defaultColor)
        assertEquals("the card's own card_mod fill", Color.BLUE, (stack.children[1].background as GradientDrawable).color!!.defaultColor)
        // The stack's own ha-card keeps the theme's border, and the title is its header.
        assertTrue(stack.drawnBorderSides.sum() > 0)
        assertTrue(stack.texts().contains("Lights"))
        // No gap: each card starts where the one before ends, each 56 px tall now that its border is gone.
        stack.layoutAt(400)
        assertEquals(stack.children[0].bottom, stack.children[1].top)
        assertEquals(56, stack.children[0].height)
    }

    @Test
    fun verticalStackInCardLeavesTheCardsOfAStackInsideItAlone() {
        val st = EntityStore()
        // HA's page draws a vertical stack inside it with its cards' borders and its gap (vertical-stack-in-card-nested):
        // _styleCard runs before the stack's hui-cards have built their cards.
        val inner = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val build: (CardConfig) -> View = { c ->
            if (c.type == "vertical-stack") inner.apply { c.childCards.forEach { addView(builder(st)(it)) } } else builder(st)(c)
        }
        val stack = VerticalStackInCardView(
            context(st),
            card("""{"type": "custom:vertical-stack-in-card", "cards": [{"type": "vertical-stack", "cards": [{"type": "tile"}, {"type": "tile"}]}, {"type": "tile"}]}"""),
            build,
        )
        for (i in 0 until inner.childCount) {
            val c = inner.getChildAt(i) as CardSurface
            assertTrue("the stack's card $i keeps its border", !c.borderless && c.drawnBorderSides.sum() > 0)
        }
        assertTrue("a card of its own loses it", (stack.children[1] as CardSurface).borderless)
    }

    @Test
    fun verticalStackInCardWeighsARowByColumns() {
        val st = EntityStore()
        val stack = VerticalStackInCardView(
            context(st),
            card(
                """{"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [
                   {"type": "tile", "grid_options": {"columns": 9}}, {"type": "tile", "grid_options": {"columns": 3}}]}""",
            ),
            builder(st),
        )
        stack.layoutAt(402)
        // `flex: cols cols 0; min-width: 0` (vertical-stack-in-card.js:172-176) inside the stack's 1 px border, no gap.
        assertEquals(300, stack.children[0].width)
        assertEquals(100, stack.children[1].width)
        assertEquals(stack.children[0].right, stack.children[1].left)
    }

    @Test
    fun verticalStackInCardDrawsDividerRowAndLeavesDynamicContainersBordered() {
        // #3377 slice 3: vertical-stack-in-card 1.1.4 builds `divider` via createRowElement (1 px line, no ha-card)
        // and leaves conditional, entity-filter, custom:auto-entities and custom:layout-card with their inner cards'
        // borders untouched (both on first draw and as children appear, disappear or change after first draw).
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Light B")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "cards": [
                            {"type": "tile", "entity": "light.a"},
                            {"type": "divider"},
                            {"type": "conditional", "conditions": [{"condition": "state", "entity": "light.b", "state": "on"}], "card": {"type": "tile", "entity": "light.b"}},
                            {"type": "entity-filter", "entities": ["light.a", "light.b"], "state_filter": ["on"]},
                            {"type": "custom:auto-entities", "card": {"type": "entities"}, "filter": {"include": [{"entity_id": "light.a", "state": "on"}]}},
                            {"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr"}, "cards": [
                                {"type": "tile", "entity": "light.a"},
                                {"type": "tile", "entity": "light.b"}
                            ]}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        val vsic = vv.all().filterIsInstance<VerticalStackInCardView>().single()
        assertEquals(6, vsic.children.size)

        // Child 0: plain tile loses its border.
        val plainTile = vsic.children[0] as CardSurface
        assertTrue("direct tile is borderless", plainTile.borderless && plainTile.drawnBorderSides.sum() == 0)

        // Child 1: divider is a 1 px line (exact height 1 dp, no CardSurface).
        val divider = vsic.children[1]
        assertTrue("divider is not a CardSurface", divider !is CardSurface)
        assertEquals("divider is 1 px tall", 1, divider.height)
        assertEquals("divider exact height", 1f, dev.glassworks.engine.vitro.ui.ExactHeight.of(divider, divider.measuredHeight).toFloat(), 0.01f)

        // Child 2: conditional starts hidden (light.b is off) and keeps its border when it appears later.
        val cond = vsic.children[2] as CardSurface
        assertEquals("conditional starts hidden", View.GONE, cond.visibility)
        assertTrue("conditional inner card keeps border", !cond.borderless && cond.drawnBorderSides.sum() > 0)

        // Child 3: entity-filter inner card keeps its border on first draw and after state updates.
        val ef = vsic.children[3].all().filterIsInstance<dev.glassworks.engine.vitro.cards.EntityFilterCardView>().single()
        val efInner1 = ef.getChildAt(0) as CardSurface
        assertTrue("entity-filter keeps border", !efInner1.borderless && efInner1.drawnBorderSides.sum() > 0)

        // Child 4: auto-entities inner card keeps its border on first draw and after rebuild.
        val ae = vsic.children[4].all().filterIsInstance<dev.glassworks.engine.vitro.cards.AutoEntitiesCardView>().single()
        val aeInner1 = ae.getChildAt(0) as CardSurface
        assertTrue("auto-entities inner card keeps border", !aeInner1.borderless && aeInner1.drawnBorderSides.sum() > 0)

        // Child 5: layout-card inner tiles keep their borders.
        val lc = vsic.children[5].all().filterIsInstance<dev.glassworks.engine.vitro.cards.LayoutCardView>().single()
        val lcCards = lc.all().filterIsInstance<CardSurface>()
        assertEquals(2, lcCards.size)
        lcCards.forEachIndexed { idx, c -> assertTrue("layout-card tile $idx keeps border", !c.borderless && c.drawnBorderSides.sum() > 0) }

        // Dynamic state changes after first draw: light.b turns on (conditional appears, entity-filter gains a row),
        // light.a turns off (auto-entities rebuilds with 0 matches, show_empty default true).
        st.putLocal(EntityState("light.b", "on", mapOf("friendly_name" to "Light B")))
        st.putLocal(EntityState("light.a", "off", mapOf("friendly_name" to "Light A")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        assertEquals("conditional appears when condition becomes true", View.VISIBLE, cond.visibility)
        assertTrue("conditional still keeps border after appearing", !cond.borderless && cond.drawnBorderSides.sum() > 0)
        val efInner2 = ef.getChildAt(0) as CardSurface
        assertTrue("entity-filter still keeps border after update", !efInner2.borderless && efInner2.drawnBorderSides.sum() > 0)
        val aeInner2 = ae.getChildAt(0) as CardSurface
        assertTrue("auto-entities rebuilt inner card keeps border", !aeInner2.borderless && aeInner2.drawnBorderSides.sum() > 0)
    }

    @Test
    fun horizontalVerticalStackInCardKeepsAutoEntitiesEmptySlotAndStretchedDivider() {
        // #3377 slice 3: in HA `horizontal: true` vertical-stack-in-card, an empty auto-entities with
        // `show_empty: false` has no hui-card listener and keeps its flex slot blank (display: block), while a
        // hidden conditional collapses (display: none) and a divider stretches its slot with a 1 px bar at the top.
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Light B")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [
                            {"type": "tile", "entity": "light.a"},
                            {"type": "conditional", "conditions": [{"condition": "state", "entity": "light.b", "state": "on"}], "card": {"type": "tile", "entity": "light.b"}},
                            {"type": "custom:auto-entities", "show_empty": false, "card": {"type": "entities"}, "filter": {"include": [{"entity_id": "light.b", "state": "on"}]}},
                            {"type": "divider"}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        // Sections view has 8 px horizontal padding on each side (16 px) plus the card's 1 px borders (2 px) -> 300 px inner.
        vv.layoutAt(318)
        val vsic = vv.all().filterIsInstance<VerticalStackInCardView>().single()
        // 300 px inner width split evenly across 3 visible flex items: tile, empty auto-entities, divider (100 px each);
        // hidden conditional takes 0 px.
        assertEquals(View.GONE, vsic.children[1].visibility)
        assertEquals(View.VISIBLE, vsic.children[2].visibility)
        assertEquals(100, vsic.children[0].width)
        assertEquals(100, vsic.children[2].width)
        assertEquals(100, vsic.children[3].width)
        assertEquals("divider host stretches to row height", vsic.children[0].height, vsic.children[3].height)
        val bar = (vsic.children[3] as ViewGroup).getChildAt(0)
        assertEquals("divider line is 1 px tall at top", 1, bar.height)
        assertEquals("divider line sits at top", 0, bar.top)
    }

    @Test
    fun verticalStackInCardVerticalWithFixedRowsKeepsHaCardAtContentHeight() {
        // #3377 slice 2: in vertical-stack-in-card 1.1.4 (vertical-stack-in-card.js:158-166), vertical stacks omit
        // `height: 100%` so `<ha-card>` stays at its content height while the sections cell holds the fixed rows.
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Light B")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "grid_options": {"columns": 12, "rows": 4}, "cards": [
                            {"type": "tile", "entity": "light.a"},
                            {"type": "tile", "entity": "light.b"}
                        ]},
                        {"type": "tile", "entity": "light.a", "grid_options": {"columns": 12, "rows": 1}},
                        {"type": "custom:vertical-stack-in-card", "grid_options": {"columns": 12, "rows": 1}, "cards": [
                            {"type": "tile", "entity": "light.a"},
                            {"type": "tile", "entity": "light.b"}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(516)
        val grid = vv.all().filterIsInstance<dev.glassworks.engine.vitro.ui.HaGridLayout>().last()
        assertEquals(3, grid.childCount)
        val tallSlot = grid.getChildAt(0)
        val nextTile = grid.getChildAt(1)
        val shortSlot = grid.getChildAt(2)
        // 4 rows = 4 * (56 + 8) - 8 = 248 px at 1x; next tile sits 8 px below the 4-row slot.
        assertEquals("4-row slot height", 248, tallSlot.height)
        assertEquals("next tile starts below 4-row slot", 248 + 8, nextTile.top)
        // The painted ha-card stays at its 2-tile content height (~110 px, 2 * 54 + 2 border), not stretched to 248.
        val tallCard = tallSlot.all().filterIsInstance<VerticalStackInCardView>().single()
        assertTrue("vertical ha-card stays content height (${tallCard.height} < 140)", tallCard.height in 100..140)
        // 1-row slot is 56 px, while the 2-tile ha-card stays ~110 px and spills past its slot.
        assertEquals("1-row slot height", 56, shortSlot.height)
        val shortCard = shortSlot.all().filterIsInstance<VerticalStackInCardView>().single()
        assertEquals("short slot ha-card keeps same content height", tallCard.height, shortCard.height)
    }

    @Test
    fun verticalStackInCardHorizontalWithFixedRowsStretchesCardAndChildren() {
        // #3377 slice 2: `horizontal: true` sets `height: 100%` on both `<ha-card>` and its flex row, so a fixed
        // `grid_options.rows` (or legacy `layout_options.grid_rows`) stretches the card and every child (1 or more).
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Light B")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "horizontal": true, "grid_options": {"columns": 12, "rows": 3}, "cards": [
                            {"type": "tile", "entity": "light.a", "grid_options": {"columns": 8}},
                            {"type": "tile", "entity": "light.b", "grid_options": {"columns": 4}}
                        ]},
                        {"type": "custom:vertical-stack-in-card", "horizontal": true, "layout_options": {"grid_columns": 4, "grid_rows": 3}, "cards": [
                            {"type": "tile", "entity": "light.a"}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(516)
        val vsics = vv.all().filterIsInstance<VerticalStackInCardView>()
        assertEquals(2, vsics.size)
        // 3 rows = 3 * (56 + 8) - 8 = 184 px at 1x; inner height inside 1 px top+bottom borders is 182 px.
        assertEquals("two-child horizontal card fills 3 rows", 184, vsics[0].height)
        assertEquals("first child stretches to 3-row inner height", 182, vsics[0].children[0].height)
        assertEquals("second child stretches to 3-row inner height", 182, vsics[0].children[1].height)
        assertEquals("single-child horizontal card fills 3 rows (legacy grid_rows)", 184, vsics[1].height)
        assertEquals("single child stretches to 3-row inner height", 182, vsics[1].children[0].height)
    }

    private fun humidity() = EntityStore().apply {
        putLocal(
            EntityState(
                "sensor.living_room_humidity", "47.3",
                mapOf("unit_of_measurement" to "%", "device_class" to "humidity", "friendly_name" to "Living Room Humidity"),
            ),
        )
    }

    private val gaugeConfig = """{"type": "custom:modern-circular-gauge", "entity": "sensor.living_room_humidity", "min": 0, "max": 100, "name": "Humidity"}"""

    /** The view the ring is drawn in: the card's biggest view that isn't a text or a layout. */
    private fun View.drawing(): View = all().filter { it !is TextView && it !is ViewGroup }.maxByOrNull { it.width * it.height }!!

    @Test
    fun theGaugeFillsTheSlotItIsGiven() {
        val gauge = ModernCircularGaugeCardView(context(humidity()), card(gaugeConfig))
        // A sections slot of 6 columns by 4 rows on the S1 (246 x 248 CSS px; density 1 here).
        gauge.layoutAt(246, 248)
        val border = gauge.drawnBorderSides
        // `ha-card { width: 100%; height: 100%; padding: 10px }`: the ring's box is the card less its border and padding.
        assertEquals(246 - border[0] - border[2] - 20, gauge.drawing().width)
        assertEquals(248 - border[1] - border[3] - 20, gauge.drawing().height)
        // Its 270° ring of radius 47 (stroke 6) fills that box's square: the top of the ring's track at the box's top.
        val bmp = Bitmap.createBitmap(246, 248, Bitmap.Config.ARGB_8888)
        gauge.draw(Canvas(bmp))
        val box = gauge.drawing()
        val square = minOf(box.width, box.height)
        val top = border[1] + 10 + (box.height - square) / 2
        val trackY = top + Math.round(square * (50 - 47) / 100f)
        assertEquals("the track at the ring's top", 0xFF111111.toInt(), bmp.getPixel(123, trackY))
        // The value is on the left of the ring (47 % of 270° from the bottom left): its color at the ring's left.
        assertEquals("the value's arc at the ring's left", 0xFF03A9F4.toInt(), bmp.getPixel(border[0] + 10 + (box.width - square) / 2 + Math.round(square * 3 / 100f), top + square / 2))
        // The name sits at the bottom of the content box.
        assertEquals(box.bottom, gauge.nameView.bottom)
        assertEquals("Humidity", gauge.nameView.text.toString())
        // No display precision here: the state as it came, with its unit after it.
        assertEquals("47.3 %", box.contentDescription.toString())
    }

    @Test
    fun theGaugeIsAsTallAsItIsWideWhereNothingFixesItsHeight() {
        val gauge = ModernCircularGaugeCardView(context(humidity()), card(gaugeConfig))
        // A masonry column: the SVG's square viewBox at `height: 100%` of an auto height.
        gauge.layoutAt(300)
        val box = gauge.drawing()
        assertEquals(box.width, box.height)
        assertEquals(300 - gauge.drawnBorderSides[0] - gauge.drawnBorderSides[2] - 20, box.width)
    }

    @Test
    fun theGaugeShowsHomeAssistantsWarningForAnUnavailableEntity() {
        val st = EntityStore().apply {
            putLocal(EntityState("sensor.living_room_humidity", "unavailable", mapOf("friendly_name" to "Living Room Humidity")))
        }
        val gauge = ModernCircularGaugeCardView(context(st), card(gaugeConfig.replace("}", ", \"show_header\": false}")))
        gauge.layoutAt(246, 248)
        // `_renderWarning`: the header always, the bare track, "Unavailable" as the state.
        assertEquals(View.VISIBLE, gauge.nameView.visibility)
        assertEquals(dev.glassworks.engine.vitro.data.HaText.ui("state.default.unavailable"), gauge.drawing().contentDescription.toString())
    }

    // ---- Review of #1582 ----

    @Test
    fun verticalStackInCardKeepsAZeroColumnWeight() {
        val st = EntityStore()
        // `columns ?? 1` (vertical-stack-in-card.js:173) keeps 0: `flex: 0 0 0` leaves that card no width.
        val stack = VerticalStackInCardView(
            context(st),
            card(
                """{"type": "custom:vertical-stack-in-card", "horizontal": true, "cards": [
                   {"type": "tile", "grid_options": {"columns": 0}}, {"type": "tile", "grid_options": {"columns": 1}}]}""",
            ),
            builder(st),
        )
        stack.layoutAt(402)
        assertEquals(0, stack.children[0].width)
        assertEquals(400, stack.children[1].width)
    }

    @Test
    fun verticalStackInCardLeavesAOneCardStackInsideItAlone() {
        val st = EntityStore()
        // One card in HA's stack, as two: _styleCard runs before the stack's hui-card has built it.
        val inner = android.widget.LinearLayout(activity).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val build: (CardConfig) -> View = { c ->
            if (c.type == "vertical-stack") inner.apply { c.childCards.forEach { addView(builder(st)(it)) } } else builder(st)(c)
        }
        VerticalStackInCardView(
            context(st),
            card("""{"type": "custom:vertical-stack-in-card", "cards": [{"type": "vertical-stack", "cards": [{"type": "tile"}]}]}"""),
            build,
        )
        val tile = inner.getChildAt(0) as CardSurface
        assertTrue("the stack's one card keeps its border", !tile.borderless && tile.drawnBorderSides.sum() > 0)
    }

    @Test
    fun verticalStackInCardKeepsACardModBorderSetImportant() {
        val st = EntityStore()
        // The inline `border: none` (vertical-stack-in-card.js:235) is a normal declaration: card_mod's `!important` wins.
        val stack = VerticalStackInCardView(
            context(st),
            card(
                """{"type": "custom:vertical-stack-in-card", "cards": [
                   {"type": "tile", "card_mod": {"style": "ha-card { border: 3px solid red !important; }"}},
                   {"type": "tile", "card_mod": {"style": "ha-card { border: 3px solid red; border-color: blue !important; }"}}]}""",
            ),
            builder(st),
        )
        assertEquals("the important border stays", 12, stack.children[0].let { (it as CardSurface).drawnBorderSides.sum() })
        // An important color alone leaves the inline `none` style: no border.
        assertEquals(0, (stack.children[1] as CardSurface).drawnBorderSides.sum())
    }

    private fun sensor(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState("sensor.living_room_humidity", state, mapOf("unit_of_measurement" to "%", "friendly_name" to "Humidity") + attrs)

    @Test
    fun theGaugeKeepsItsSweepWhenItsValueHoldsStill() {
        val st = EntityStore().apply { putLocal(sensor("40")) }
        val gauge = ModernCircularGaugeCardView(context(st), card(gaugeConfig))
        activity.setContentView(gauge)
        gauge.layoutAt(246, 248)
        // The card's first render (40) runs before the change, so 80 arrives as an update.
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        st.putLocal(sensor("80"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("a new value sweeps the arc", 1, gauge.dial.sweepsStarted)
        // Another attribute, the same value: no new sweep, so one under way runs on.
        st.putLocal(sensor("80", "icon" to "mdi:water"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("no second sweep", 1, gauge.dial.sweepsStarted)
        // A new value sweeps again.
        st.putLocal(sensor("20", "icon" to "mdi:water"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(2, gauge.dial.sweepsStarted)
    }

    @Test
    fun theGaugeShowsItsValueAtOnceWhenAWarningClears() {
        val dial = McgDialView(context(EntityStore()))
        activity.setContentView(dial)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        fun at(v: Double) = McgDialView.Arc.of(v, 0.0, 100.0, false)
        fun show(v: Double) = dial.show(at(v), Color.BLUE, v.toInt().toString(), "%", null, false, Color.GRAY)
        show(40.0)
        // 80 starts a sweep from 40. The looper runs no frame until it idles, so the arc is where the sweep starts: a
        // sweep under way, as when the entity goes unavailable half way through it.
        show(80.0)
        assertEquals(1, dial.sweepsStarted)
        assertEquals("the sweep hasn't moved yet", 0.4f, dial.shownArc.end, 0.001f)
        dial.showWarning("Unavailable", null, Color.GRAY)
        // It comes back at the same value: HA's card draws a new gauge, at 80 at once, not the arc the sweep stopped at.
        show(80.0)
        assertEquals(0.8f, dial.shownArc.end, 0.001f)
        assertEquals("no sweep: a new gauge's first dash starts no transition", 1, dial.sweepsStarted)
        // Back at another value: there at once too.
        dial.showWarning("Unavailable", null, Color.GRAY)
        show(30.0)
        assertEquals(0.3f, dial.shownArc.end, 0.001f)
        assertEquals(1, dial.sweepsStarted)
        // A new value with no warning between sweeps as before.
        show(60.0)
        assertEquals(2, dial.sweepsStarted)
    }

    @Test
    fun theGaugeTakesNoTapWhileItsEntityIsGone() {
        val st = EntityStore().apply { putLocal(sensor("40")) }
        val navigated = ArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = st,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { navigated += it }, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val gauge = ModernCircularGaugeCardView(ctx, card(gaugeConfig.replace("}", ", \"tap_action\": {\"action\": \"navigate\", \"navigation_path\": \"/lights\"}}")))
        assertTrue(gauge.performClick())
        assertEquals(1, navigated.size)
        // HA removes the entity: the card's warning takes no tap (`@action` only with a state object).
        st.applyCompressedEvent(JSONObject("""{"r": ["sensor.living_room_humidity"]}"""))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("sensor.living_room_humidity", gauge.nameView.text.toString())
        gauge.performClick()
        assertEquals("no tap while it's gone", 1, navigated.size)
        // It comes back: so does the tap.
        st.putLocal(sensor("41"))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(gauge.performClick())
        assertEquals(2, navigated.size)
    }

    @Test
    fun theGaugeCountsDownToATimestampSensorsTime() {
        var now = 1_794_499_680_000L
        val at = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+00:00'", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(now + 90_000L))
        val st = EntityStore().apply {
            putLocal(EntityState("sensor.next_alarm", at, mapOf("device_class" to "timestamp", "friendly_name" to "Next alarm")))
        }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = st,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val gauge = ModernCircularGaugeCardView(ctx, card("""{"type": "custom:modern-circular-gauge", "entity": "sensor.next_alarm", "max": 300}"""))
        activity.setContentView(gauge)
        gauge.layoutAt(246, 248)
        // `getTimestampRemainingSeconds` and `secondsToDuration`: 90 s to go, never "NaN".
        assertEquals("1:30", gauge.dial.contentDescription.toString())
        // It redraws every second.
        now += 1_000L
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("1:29", gauge.dial.contentDescription.toString())
        // Past its time: 00:00. Not a date: the card's own "NaN" warning, as modern-circular-gauge shows it.
        now += 120_000L
        org.robolectric.shadows.ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("00:00", gauge.dial.contentDescription.toString())
        st.putLocal(EntityState("sensor.next_alarm", "soon", mapOf("device_class" to "timestamp", "friendly_name" to "Next alarm")))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals("NaN", gauge.dial.contentDescription.toString())
    }

    @Test
    fun verticalStackInCardKeepsOnlyTheSideCardModSetsImportant() {
        val st = EntityStore()
        // `border-left: … !important` beats the inline `border: none` on the left alone; the other sides lose theirs.
        val stack = VerticalStackInCardView(
            context(st),
            card(
                """{"type": "custom:vertical-stack-in-card", "cards": [
                   {"type": "tile", "card_mod": {"style": "ha-card { border: 3px solid red; border-left: 4px solid blue !important; }"}}]}""",
            ),
            builder(st),
        )
        assertEquals(listOf(4, 0, 0, 0), (stack.children[0] as CardSurface).drawnBorderSides.toList())
    }

    @Test
    fun theGaugeKeepsWhatItsFirstStateSetUp() {
        // observe() binds the first state inside the constructor: what it sets (the countdown, the actions) must survive
        // the fields' own initializers, before the card is ever attached (and re-binds) or updated.
        var now = 1_794_499_680_000L
        val at = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+00:00'", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(now + 90_000L))
        val st = EntityStore().apply {
            putLocal(EntityState("sensor.next_alarm", at, mapOf("device_class" to "timestamp", "friendly_name" to "Next alarm")))
        }
        val navigated = ArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = st,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { navigated += it }, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val gauge = ModernCircularGaugeCardView(
            ctx,
            card("""{"type": "custom:modern-circular-gauge", "entity": "sensor.next_alarm", "max": 300,
                   "tap_action": {"action": "navigate", "navigation_path": "/alarm"}}"""),
        )
        assertTrue("the countdown runs from the first state", gauge.countingDown)
        assertTrue(gauge.performClick())
        assertEquals(1, navigated.size)
        // Its entity goes before the card is attached: the warning takes no tap.
        st.applyCompressedEvent(JSONObject("""{"r": ["sensor.next_alarm"]}"""))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        gauge.performClick()
        assertEquals("no tap while it's gone", 1, navigated.size)
    }

    @Test
    fun stackInCardKeepBorderRadiusWithoutBackgroundKeepsRoundedStroke() {
        // #3377 slice 1: stack-in-card 0.2.0 strips background (`background: transparent`) and border-radius
        // (`border-radius: 0`) independently: `keep: { background: false, border_radius: true }` keeps the child's
        // rounded border with a transparent fill (both theme default and card_mod border-radius).
        val st = EntityStore()
        val themeRadiusPx = context(st).theme.cardBorderRadiusDp * context(st).dp
        val stack = StackInCardView(
            context(st),
            card(
                """{"type": "custom:stack-in-card", "keep": {"background": false, "border_radius": true}, "cards": [
                   {"type": "tile", "entity": "light.a"},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { border-radius: 20px; background: #0000ff; }"}}]}""",
            ),
            builder(st),
        )
        val first = stack.children[0] as CardSurface
        val second = stack.children[1] as CardSurface
        assertTrue("first child is seamless (transparent)", first.seamless)
        val firstBg = first.background as GradientDrawable
        assertEquals("first child fill is transparent", Color.TRANSPARENT, firstBg.color!!.defaultColor)
        assertEquals("first child keeps theme border radius", themeRadiusPx, firstBg.cornerRadius, 0.01f)
        val secondBg = second.background as GradientDrawable
        assertEquals("second child fill stays transparent", Color.TRANSPARENT, secondBg.color!!.defaultColor)
        assertEquals("second child keeps card_mod border radius", 20f * context(st).dp, secondBg.cornerRadius, 0.01f)
    }

    @Test
    fun stackInCardKeepsEachCardsShadowWithOrWithoutItsBackground() {
        // #3377: with `background: true` each card keeps its elevation and an outline that casts it. #3533: without it
        // the cards are see-through, and draw their `box-shadow` themselves.
        val st = EntityStore()
        val catalog = ThemeCatalog(
            defaultTheme = "elevated",
            themes = mapOf("elevated" to ThemeCatalog.ThemeDefinition(mapOf("ha-card-box-shadow" to "0px 2px 4px rgba(0,0,0,0.3)"))),
        )
        val theme = ThemeResolver.resolve(catalog, false)
        assertTrue("theme has non-zero card elevation", theme.cardElevationDp > 0f)
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = st,
            theme = theme, resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        val build: (CardConfig) -> View = { c ->
            object : CardSurface(ctx) {}.apply {
                addView(View(context), android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT, 56))
                applyCardMod(c)
            }
        }
        val kept = StackInCardView(
            ctx,
            card(
                """{"type": "custom:stack-in-card", "keep": {"background": true, "box_shadow": true}, "cards": [
                   {"type": "tile", "entity": "light.a"},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { box-shadow: 0px 4px 12px rgba(0,0,0,0.4); }"}}]}""",
            ),
            build,
        )
        kept.layoutAt(400)
        assertTrue("kept theme elevation stays > 0", kept.children[0].elevation > 0f)
        assertEquals("kept theme elevation matches theme", theme.cardElevationDp * ctx.dp, kept.children[0].elevation, 0.01f)
        assertTrue("kept card_mod elevation stays > 0", kept.children[1].elevation > 0f)
        for ((idx, c) in kept.children.withIndex()) {
            val outline = android.graphics.Outline()
            c.background.getOutline(outline)
            assertTrue("child $idx outline alpha > 0 so elevation shadow casts", outline.alpha > 0f)
        }

        val stripped = StackInCardView(
            ctx,
            card(
                """{"type": "custom:stack-in-card", "keep": {"background": true, "box_shadow": false}, "cards": [
                   {"type": "tile", "entity": "light.a"},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { box-shadow: 0px 4px 12px rgba(0,0,0,0.4); }"}}]}""",
            ),
            build,
        )
        val seeThrough = StackInCardView(
            ctx,
            card(
                """{"type": "custom:stack-in-card", "keep": {"box_shadow": true}, "cards": [
                   {"type": "tile", "entity": "light.a"},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { background: red; box-shadow: 0px 4px 12px rgba(0,0,0,0.4); }"}},
                   {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { box-shadow: none; }"}}]}""",
            ),
            build,
        )
        assertEquals("the theme's, the card's own, and none", listOf(true, true, false), seeThrough.children.map { (it as CardSurface).drawsShadow })
        assertTrue("no elevation under a see-through card", seeThrough.children.all { it.elevation == 0f })
        // stack-in-card's own `ha-card` has `overflow: hidden`: round cards stay inside its corners, their shadows don't.
        for ((shadow, clips) in listOf("0px 4px 12px red" to true, "none" to false)) {
            val stack = StackInCardView(
                ctx,
                card(
                    """{"type": "custom:stack-in-card", "keep": {"box_shadow": true, "border_radius": true}, "cards": [
                       {"type": "tile", "entity": "light.a", "card_mod": {"style": "ha-card { box-shadow: $shadow; }"}}]}""",
                ),
                build,
            )
            stack.layoutAt(400)
            stack.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(stack.width, stack.height, android.graphics.Bitmap.Config.ARGB_8888)))
            assertEquals("box-shadow: $shadow", clips, stack.clipToOutline)
        }
        assertEquals("stripped theme elevation is 0", 0f, stripped.children[0].elevation, 0f)
        assertEquals("stripped card_mod elevation is 0", 0f, stripped.children[1].elevation, 0f)
    }

    @Test
    fun nestedStackInCardKeepsItsOwnKeepAndNestedVsicKeepsItsChildren() {
        // #3377 review finding 2: stack-in-card.ts:112 stops at a nested STACK-IN-CARD without touching it or its
        // children, and stack-in-card.ts:124-131 styles only the outer ha-card of containers such as
        // vertical-stack-in-card without recursing into their inner cards.
        val st = EntityStore()
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:stack-in-card", "cards": [
                            {"type": "custom:stack-in-card", "keep": {"background": true, "border_radius": true}, "cards": [
                                {"type": "tile", "entity": "light.a", "card_mod": {"style": "ha-card { background: #112233; border-radius: 20px; }"}}
                            ]},
                            {"type": "custom:vertical-stack-in-card", "cards": [
                                {"type": "tile", "entity": "light.b", "card_mod": {"style": "ha-card { background: #224466; }"}}
                            ]}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        val outer = vv.all().filterIsInstance<StackInCardView>().first()
        val innerStack = outer.children[0].all().filterIsInstance<StackInCardView>().single()
        assertTrue("nested stack-in-card keeps its own surface (not stripped)", !innerStack.seamless)
        val innerTile = innerStack.children[0] as CardSurface
        assertTrue("nested stack-in-card's child keeps its own keep: background", !innerTile.seamless)
        val innerBg = innerTile.background as GradientDrawable
        assertEquals("nested stack-in-card's child keeps its fill", 0xFF112233.toInt(), innerBg.color!!.defaultColor)
        assertEquals("nested stack-in-card's child keeps its border radius", 20f * activity.resources.displayMetrics.density, innerBg.cornerRadius, 0.01f)

        val innerVsic = outer.children[1].all().filterIsInstance<VerticalStackInCardView>().single()
        assertTrue("outer stack-in-card strips vertical-stack-in-card's own outer surface", innerVsic.seamless)
        val vsicTile = innerVsic.children[0] as CardSurface
        assertTrue("vertical-stack-in-card's inner tile is not stripped to transparent by outer stack-in-card", !vsicTile.seamless)
        assertEquals("vertical-stack-in-card's inner tile keeps its fill", 0xFF224466.toInt(), (vsicTile.background as GradientDrawable).color!!.defaultColor)
    }

    @Test
    fun verticalStackInCardFixedHeightDoesNotShrinkOverflowingChildren() {
        // #3377 review finding 3: when a fixed-row slot is shorter than the children (vertical + rows: 1 + card_mod
        // height: 100% + two tiles, or horizontal + rows: 1 + a 2-tile vertical-stack), the content measures
        // UNSPECIFIED so later children never shrink to 0 while the outer ha-card keeps the slot height.
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("light.b", "off", mapOf("friendly_name" to "Light B")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "grid_options": {"columns": 12, "rows": 1},
                         "card_mod": {"style": "ha-card { height: 100%; }"},
                         "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]},
                        {"type": "custom:vertical-stack-in-card", "horizontal": true, "grid_options": {"columns": 12, "rows": 1},
                         "cards": [
                           {"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]},
                           {"type": "tile", "entity": "light.a"}
                         ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        val (vert, horiz) = vv.all().filterIsInstance<VerticalStackInCardView>()
        assertEquals("vertical ha-card keeps 1-row slot height", 56, vert.height)
        assertTrue("vertical card lets content spill (overflow: visible)", vert.contentSpills)
        assertEquals("vertical borderless tile 0 keeps full height", 54, vert.children[0].height)
        assertEquals("vertical borderless tile 1 is not shrunk to 0", 54, vert.children[1].height)
        assertEquals("vertical tile 1 sits right below tile 0", vert.children[0].bottom, vert.children[1].top)

        assertEquals("horizontal ha-card keeps 1-row slot height", 56, horiz.height)
        assertTrue("horizontal card lets content spill (overflow: visible)", horiz.contentSpills)
        val stackedTiles = horiz.children[0].all().filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>()
        assertEquals(2, stackedTiles.size)
        assertTrue("horizontal nested vertical-stack tile 0 keeps full height (${stackedTiles[0].height})", stackedTiles[0].height >= 56)
        assertTrue("horizontal nested vertical-stack tile 1 is not shrunk to 0 (${stackedTiles[1].height})", stackedTiles[1].height >= 56)
    }

    @Test
    fun verticalStackInCardSpilledSecondTileTakesTaps() {
        // #3377 finding 4: when children spill past a fixed 1-row slot (default OwnHeightSlot, card_mod
        // height: 100%, or horizontal with a 2-tile vertical-stack), tapping the spilled second tile still delivers
        // the tap via SpillTouch, while a later covering sibling still wins taps on the covered spot.
        val st = EntityStore().apply {
            for (id in listOf("light.a", "light.b", "light.c", "light.d", "light.e", "light.f", "light.tall")) {
                putLocal(EntityState(id, "on", mapOf("friendly_name" to id)))
            }
        }
        val opened = mutableListOf<String>()
        val calls = mutableListOf<String>()
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(
            testSession(
                store = st,
                openMoreInfo = { opened += it },
                callService = { domain, service, data, target ->
                    val id = target?.optString("entity_id")?.takeIf { it.isNotEmpty() } ?: data?.optString("entity_id")
                    calls += "$domain.$service:$id"
                },
            ),
        )
        vv.holdFirstBuildForStatesMs = 0
        activity.setContentView(vv)
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [
                        {"type": "grid", "cards": [
                            {"type": "custom:vertical-stack-in-card", "grid_options": {"columns": 6, "rows": 1},
                             "cards": [{"type": "tile", "entity": "light.a"}, {"type": "tile", "entity": "light.b"}]},
                            {"type": "tile", "entity": "light.tall", "grid_options": {"columns": 6, "rows": 3}}
                        ]},
                        {"type": "grid", "cards": [
                            {"type": "custom:vertical-stack-in-card", "grid_options": {"columns": 6, "rows": 1},
                             "card_mod": {"style": "ha-card { height: 100%; }"},
                             "cards": [{"type": "tile", "entity": "light.c"}, {"type": "tile", "entity": "light.d"}]},
                            {"type": "tile", "entity": "light.tall", "grid_options": {"columns": 6, "rows": 3}}
                        ]},
                        {"type": "grid", "cards": [
                            {"type": "custom:vertical-stack-in-card", "horizontal": true, "grid_options": {"columns": 6, "rows": 1},
                             "cards": [{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.e"}, {"type": "tile", "entity": "light.f"}]}]},
                            {"type": "tile", "entity": "light.tall", "grid_options": {"columns": 6, "rows": 3}}
                        ]}
                    ]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452, 900)
        val (vertDefault, vertFixed, horiz) = vv.all().filterIsInstance<VerticalStackInCardView>()

        fun boxIn(v: View, host: ViewGroup) =
            android.graphics.Rect(0, 0, v.width, v.height).also { host.offsetDescendantRectToMyCoords(v, it) }

        fun tap(host: View, x: Float, y: Float) {
            opened.clear()
            calls.clear()
            val now = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                android.view.MotionEvent.obtain(now, now, action, x, y, 0).let {
                    host.dispatchTouchEvent(it)
                    it.recycle()
                }
                org.robolectric.shadows.ShadowLooper.idleMainLooper()
            }
        }

        // 1. Vertical default (OwnHeightSlot): second tile light.b sits past the 1-row slot.
        val slot1 = vertDefault.parent as View
        val tileB = vertDefault.children[1]
        val boxB = boxIn(tileB, vv)
        val boxSlot1 = boxIn(slot1, vv)
        assertTrue("tile B ($boxB) spills past slot ($boxSlot1)", boxB.centerY() > boxSlot1.bottom)
        tap(vv, boxB.exactCenterX(), boxB.exactCenterY())
        assertEquals("tapping spilled second tile (vertical default) opens light.b", listOf("light.b"), opened)
        // Tapping the spilled second tile's icon button toggles light.b.
        val iconB = tileB.all().first { (tileB as dev.glassworks.engine.vitro.cards.TileCardView).isIconView(it) }
        val boxIconB = boxIn(iconB, vv)
        tap(vv, boxIconB.exactCenterX(), boxIconB.exactCenterY())
        assertEquals("tapping spilled second tile icon turns light.b off", listOf("light.turn_off:light.b"), calls)
        tap(vv, boxIconB.exactCenterX(), boxIconB.exactCenterY())
        assertEquals("and on again", listOf("light.turn_on:light.b"), calls)

        // 2. Vertical with card_mod height: 100%: second tile light.d sits past ha-card and slot.
        val tileD = vertFixed.children[1]
        val boxD = boxIn(tileD, vv)
        val boxFixed = boxIn(vertFixed, vv)
        assertTrue("tile D ($boxD) spills past fixed ha-card ($boxFixed)", boxD.centerY() > boxFixed.bottom)
        tap(vv, boxD.exactCenterX(), boxD.exactCenterY())
        assertEquals("tapping spilled second tile (vertical height: 100%) opens light.d", listOf("light.d"), opened)

        // 3. Horizontal with 2-tile vertical-stack: second tile light.f sits past ExactRow and ha-card.
        val tileF = horiz.children[0].all().filterIsInstance<dev.glassworks.engine.vitro.cards.TileCardView>()[1]
        val boxF = boxIn(tileF, vv)
        val boxHoriz = boxIn(horiz, vv)
        assertTrue("tile F ($boxF) spills past horizontal ha-card ($boxHoriz)", boxF.centerY() > boxHoriz.bottom)
        tap(vv, boxF.exactCenterX(), boxF.exactCenterY())
        assertEquals("tapping spilled second tile (horizontal vertical-stack) opens light.f", listOf("light.f"), opened)

        // 4. Detach + re-attach at the same size re-installs SpillTouch cleanly.
        activity.setContentView(View(activity))
        activity.setContentView(vv)
        vv.layoutAt(452, 900)
        tap(vv, boxB.exactCenterX(), boxB.exactCenterY())
        assertEquals("re-attached spilled second tile still takes taps", listOf("light.b"), opened)
    }

    @Test
    fun stackInCardKeepBackgroundStripsRadiusFromCssBackgroundGradient() {
        // #3377 review finding 5: `keep: { background: true, border_radius: false }` on a card with a card_mod CSS
        // gradient must square both the border and the CssBackgroundDrawable fill.
        val st = EntityStore()
        val stack = StackInCardView(
            context(st),
            card(
                """{"type": "custom:stack-in-card", "keep": {"background": true, "border_radius": false}, "cards": [
                   {"type": "tile", "entity": "light.a", "card_mod": {"style": "ha-card { background: linear-gradient(90deg, #ff0000 0%, #0000ff 100%); border-radius: 18px; }"}}]}""",
            ),
            builder(st),
        )
        stack.layoutAt(400)
        val child = stack.children[0] as CardSurface
        val layers = child.background as android.graphics.drawable.LayerDrawable
        val cssBg = layers.getDrawable(0) as dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
        assertEquals("gradient fill corner radius is squared to 0", 0f, cssBg.cornerRadiusForTests, 0f)
        val border = layers.getDrawable(1) as GradientDrawable
        assertEquals("border corner radius is squared to 0", 0f, border.cornerRadius, 0f)
    }

    @Test
    fun verticalStackInCardDividerResolvesCardModVars() {
        // #3377 review finding 6: dividerView resolves --entities-divider-color and --divider-color through
        // ctx.styleVars() so card_mod variables on the stack apply.
        val st = EntityStore()
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card",
                         "card_mod": {"style": "ha-card { --entities-divider-color: #ff1122; }"},
                         "cards": [{"type": "divider"}]},
                        {"type": "custom:vertical-stack-in-card",
                         "card_mod": {"style": "ha-card { --divider-color: #11aa33; }"},
                         "cards": [{"type": "divider"}]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        val (first, second) = vv.all().filterIsInstance<VerticalStackInCardView>()
        assertEquals(0xFFFF1122.toInt(), (first.children[0].background as android.graphics.drawable.ColorDrawable).color)
        assertEquals(0xFF11AA33.toInt(), (second.children[0].background as android.graphics.drawable.ColorDrawable).color)
    }

    @Test
    fun stackInCardStripRadiusWithKeepBackgroundSurvivesCardModReapply() {
        // #3377 slice 1: `keep: { background: true, border_radius: false }` sets inline `border-radius: 0`, so a
        // subsequent templated card_mod re-render with `border-radius` cannot restore rounded corners.
        val st = EntityStore()
        val stack = StackInCardView(
            context(st),
            card(
                """{"type": "custom:stack-in-card", "keep": {"background": true, "border_radius": false}, "cards": [
                   {"type": "tile", "entity": "light.a"}]}""",
            ),
            builder(st),
        )
        val child = stack.children[0] as CardSurface
        assertEquals(0f, (child.background as GradientDrawable).cornerRadius, 0f)
        child.applyStyleCss("ha-card { background: #112233; border-radius: 16px; }")
        val bg = child.background as GradientDrawable
        assertEquals("kept background updates from card_mod", 0xFF112233.toInt(), bg.color!!.defaultColor)
        assertEquals("stripped border-radius stays 0 after card_mod re-apply", 0f, bg.cornerRadius, 0f)
    }

    @Test
    fun verticalStackInCardLeavesLazyLoadedCoreCardsBorderedAndStripsAlwaysLoaded() {
        // #3480: on a fresh HA page load (pinned frontend create-card-element.ts), only the 12 non-grid
        // ALWAYS_LOADED_TYPES core cards (plus custom cards outside auto-entities/layout-card) get
        // `border: none; box-shadow: none`; every other built-in card (`grid` and every LAZY_LOAD_TYPES card,
        // including any future native core card added to VitroSupport.CORE_CARD_TYPES) keeps its border and shadow.
        val alwaysLoadedStyledTypes = listOf(
            "button", "entities", "entity", "entity-button", "glance", "heading",
            "light", "section", "sensor", "thermostat", "tile", "weather-forecast",
        )
        val unstyledCoreTypes = (dev.glassworks.engine.vitro.compat.VitroSupport.CORE_CARD_TYPES - alwaysLoadedStyledTypes.toSet()).sorted()
        assertTrue("covers lazy-loaded core cards plus grid", unstyledCoreTypes.containsAll(listOf("gauge", "markdown", "grid")))
        val unstyledCustomTypes = listOf("custom:auto-entities", "custom:layout-card")
        val styledCustomTypes = listOf("custom:mushroom-entity-card", "custom:bubble-card")
        val st = EntityStore()
        val shadowStyle = """"card_mod": {"style": "ha-card { box-shadow: 0 2px 4px rgba(0,0,0,0.4); }"}"""
        val unstyledTypes = unstyledCoreTypes + unstyledCustomTypes + listOf("energy-distribution")
        val styledTypes = alwaysLoadedStyledTypes + styledCustomTypes
        val cardsJson = (unstyledTypes.map { """{"type": "$it", $shadowStyle}""" } +
            styledTypes.map { """{"type": "$it", $shadowStyle}""" } +
            listOf("""{$shadowStyle}""")).joinToString(",")
        val stack = VerticalStackInCardView(
            context(st),
            card("""{"type": "custom:vertical-stack-in-card", "cards": [$cardsJson]}"""),
            builder(st),
        )
        assertEquals(unstyledTypes.size + styledTypes.size + 1, stack.children.size)
        for ((i, type) in unstyledTypes.withIndex()) {
            val surface = stack.children[i] as CardSurface
            assertTrue("unstyled `$type` keeps borderless=false", !surface.borderless)
            assertTrue("unstyled `$type` keeps its border", surface.drawnBorderSides.sum() > 0)
            assertTrue("unstyled `$type` keeps its shadow", surface.elevation > 0f)
        }
        for ((j, type) in styledTypes.withIndex()) {
            val surface = stack.children[unstyledTypes.size + j] as CardSurface
            assertTrue("styled `$type` is borderless", surface.borderless)
            assertEquals("styled `$type` loses its border", 0, surface.drawnBorderSides.sum())
            assertEquals("styled `$type` loses its shadow", 0f, surface.elevation, 0f)
        }
        // A card with no `type` defaults to `entities` (in ALWAYS_LOADED_TYPES) and still loses its border/shadow.
        val noType = stack.children.last() as CardSurface
        assertTrue("card with no type is borderless", noType.borderless)
        assertEquals("card with no type loses its border", 0, noType.drawnBorderSides.sum())
        assertEquals("card with no type loses its shadow", 0f, noType.elevation, 0f)
    }

    @Test
    fun verticalStackInCardRealGaugeAndMarkdownKeepBordersWhileTileLosesItsBorder() {
        // #3480: end-to-end check with real Vitro card renderers inside vertical-stack-in-card.
        val st = EntityStore().apply {
            putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Light A")))
            putLocal(EntityState("sensor.ink", "74", mapOf("friendly_name" to "Black ink", "unit_of_measurement" to "%")))
        }
        val vv = dev.glassworks.engine.vitro.ui.VitroView(activity, st, Color.BLACK)
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.holdFirstBuildForStatesMs = 0
        vv.setDashboard(
            LovelaceParser.parseDashboard(
                JSONObject(
                    """{"views": [{"type": "sections", "max_columns": 1, "sections": [{"type": "grid", "cards": [
                        {"type": "custom:vertical-stack-in-card", "title": "Status", "cards": [
                            {"type": "tile", "entity": "light.a"},
                            {"type": "gauge", "entity": "sensor.ink", "name": "Black ink"},
                            {"type": "markdown", "content": "Hello **world**"}
                        ]}
                    ]}]}]}""",
                ),
            ),
            null,
        )
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vv.layoutAt(452)
        val vsic = vv.all().filterIsInstance<VerticalStackInCardView>().single()
        assertEquals(3, vsic.children.size)
        val tile = vsic.children[0] as CardSurface
        val gauge = vsic.children[1] as CardSurface
        val markdown = vsic.children[2] as CardSurface
        assertTrue("always-loaded tile loses its border", tile.borderless && tile.drawnBorderSides.sum() == 0)
        assertTrue("lazy-loaded gauge keeps its border", !gauge.borderless && gauge.drawnBorderSides.sum() > 0)
        assertTrue("lazy-loaded markdown keeps its border", !markdown.borderless && markdown.drawnBorderSides.sum() > 0)
    }

    private fun View.all(): List<View> {
        val out = ArrayList<View>()
        out += this
        if (this is ViewGroup) for (i in 0 until childCount) out += getChildAt(i).all()
        return out
    }

    private fun View.texts(): List<String> = all().filterIsInstance<TextView>().map { it.text.toString() }
}
