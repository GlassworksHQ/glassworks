/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.ErrorCardView
import dev.glassworks.engine.vitro.ui.OutlineClip
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The gap between cards is CSS `gap`: between two that show, whichever are hidden, and none around a hidden one. In
 * stack-in-card too, whose cards sit in one of HA's own stacks (`${mode}-stack`, stack-in-card.ts:99-105).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h800dp-mdpi")
class HiddenCardGapsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val names = listOf("a", "b", "c")
    private val store = EntityStore()

    private fun show(shown: Set<String>) {
        for (n in names) store.putLocal(EntityState("input_boolean.$n", if (n in shown) "on" else "off", emptyMap()))
        ShadowLooper.idleMainLooper()
    }

    private fun lay(vv: VitroView) = repeat(2) {
        ShadowLooper.idleMainLooper()
        vv.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 960, 800)
    }

    private fun render(view: String): VitroView {
        for (n in names) store.putLocal(EntityState("light.$n", "on", mapOf("friendly_name" to n)))
        val vv = VitroView(activity, store, 0xFF000000.toInt()).apply { holdFirstBuildForStatesMs = 0; useTestSession(haUser = { JSONObject().put("is_admin", true) }) }
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        activity.setContentView(vv)
        lay(vv)
        return vv
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** [v]'s box in [ancestor]: its start and end down, or across. */
    private fun span(v: View, ancestor: View, down: Boolean): Pair<Int, Int> {
        var at = 0
        var cur: View = v
        while (cur !== ancestor) {
            at += if (down) cur.top else cur.left
            cur = cur.parent as View
        }
        return at to at + if (down) v.height else v.width
    }

    /** The gaps between the shown tiles of [stack], the room before the first and after the last. */
    private fun rooms(stack: View, down: Boolean): List<Int> {
        val tiles = all(stack).filterIsInstance<TileCardView>().filter { it.isShown }.map { span(it, stack, down) }
        return listOf(tiles.first().first) + tiles.zipWithNext { a, b -> b.first - a.second } + ((if (down) stack.height else stack.width) - tiles.last().second)
    }

    private fun tile(n: String, conditional: Boolean): String {
        val conditions = """[{"condition": "state", "entity": "input_boolean.$n", "state": "on"}]"""
        return if (conditional) """{"type": "conditional", "conditions": $conditions, "card": {"type": "tile", "entity": "light.$n"}}"""
        else """{"type": "tile", "entity": "light.$n", "visibility": $conditions}"""
    }

    private val some = (1..7).map { bits -> names.filterIndexed { i, _ -> bits and (1 shl i) != 0 }.toSet() }

    private fun assertGapsOnlyBetweenShown(type: String, down: Boolean, edge: Int, view: (String) -> View) {
        for (conditional in listOf(true, false)) {
            show(names.toSet())
            val cards = names.joinToString { tile(it, conditional) }
            val stack = view(""""type": "$type", "cards": [$cards]""")
            // Hidden and shown again while the view is open, in every combination.
            for (shown in some + some.reversed()) {
                show(shown)
                lay(all(activity.window.decorView).filterIsInstance<VitroView>().single())
                val want = listOf(edge) + List(shown.size - 1) { 8 } + edge
                assertEquals("$type, ${if (conditional) "conditional" else "visibility"}, only $shown", want, rooms(stack, down))
            }
        }
    }

    /** Its gaps are room alone, so a stack-in-card isn't clipped to its round corners for them, which costs on every frame of a scroll. */
    @Test
    fun aStackInCardsGapsNeedNoRoundedClip() {
        show(names.toSet())
        for (mode in listOf("vertical", "horizontal")) {
            val stack = stackIn(render("""{"cards": [{"type": "custom:stack-in-card", "mode": "$mode", "cards": [${names.joinToString { tile(it, conditional = false) }}]}]}"""))
            assertEquals("$mode: a tile at a corner, not the stack", "container TileCardView", OutlineClip.needsClip(stack))
        }
    }

    private fun stackIn(view: VitroView) = all(view).filterIsInstance<StackInCardView>().single()

    @Test
    fun aStackInCardHasThemOnlyBetweenShownCards() {
        // Its own border is around them.
        assertGapsOnlyBetweenShown("custom:stack-in-card", down = true, edge = 1) { stackIn(render("""{"cards": [{$it}]}""")) }
        assertGapsOnlyBetweenShown("custom:stack-in-card\", \"mode\": \"horizontal", down = false, edge = 1) { stackIn(render("""{"cards": [{$it}]}""")) }
    }

    @Test
    fun aStackInCardWithNothingToShowIsItsBorderAndItsTitle() {
        show(names.toSet())
        fun height(more: String): Int {
            val cards = names.joinToString { tile(it, conditional = true) }
            show(names.toSet())
            val vv = render("""{"cards": [{"type": "custom:stack-in-card", $more "cards": [$cards]}]}""")
            show(emptySet())
            lay(vv)
            return stackIn(vv).height
        }
        assertEquals(2, height(""))
        assertEquals("ha-card's header: 20 + 1.2 x 24 + 24", 2 + 73, height(""""title": "Room", """))
    }

    @Test
    fun aScrollingRowOfBadgesHasThemOnlyBetweenShownBadges() {
        show(names.toSet())
        val badges = names.joinToString { """{"type": "entity", "entity": "light.$it", "visibility": [{"condition": "state", "entity": "input_boolean.$it", "state": "on"}]}""" }
        val vv = render("""{"type": "sections", "header": {"layout": "start", "badges_wrap": "scroll"}, "badges": [$badges],
            "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "light.a"}]}]}""")
        for (shown in some) {
            show(shown)
            lay(vv)
            val pills = all(vv).filterIsInstance<BadgePill>().filter { it.isShown }.map { p -> IntArray(2).also(p::getLocationInWindow)[0].let { it to it + p.width } }
            assertEquals("only $shown", List(shown.size - 1) { 8 }, pills.zipWithNext { a, b -> b.first - a.second })
            assertEquals("the first at the row's start, only $shown", IntArray(2).also((all(vv).filterIsInstance<TileCardView>().single())::getLocationInWindow)[0], pills.first().first)
        }
    }

    /** `hui-error-card`'s `ha-card { border-width: 0 }` also where stack-in-card takes its surface off, which leaves a border alone. */
    @Test
    fun anErrorCardInAStackInCardIsAsHighAsAnywhere() {
        fun height(cards: String) = all(render("""{"cards": [$cards]}""")).filterIsInstance<ErrorCardView>().map { it.height }.distinct()
        val alone = height("""{"type": "divider"}""")
        for (keep in listOf("", """"keep": {"background": true}, """, """"keep": {"border_radius": true}, """)) {
            assertEquals(keep, alone, height("""{"type": "custom:stack-in-card", $keep "cards": [{"type": "tile", "entity": "light.a"}, {"type": "divider"}, {"type": "section", "label": "x"}]}"""))
        }
    }
}
