/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The card inside a `conditional` hides by its own conditions as well (#3785): each is in a `hui-card` of its own, in all three
 * supported releases (20260930.5, 20261028.8, 20261125.6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp")
class ConditionalInnerVisibilityTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = mutableListOf<String>()
    private val asked = mutableListOf<String>()

    private fun set(id: String, on: Boolean) = store.putLocal(EntityState(id, if (on) "on" else "off", mapOf("friendly_name" to id.substringAfter('.'))))

    private fun idle(ms: Long = 1_000) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun show(view: String, version: String? = null): VitroView {
        set("light.outer", true)
        set("light.inner", false)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
            haConfig = { JSONObject().put("version", version) },
            callService = { d, s, _, _ -> services += "$d.$s" },
            callWs = { msg, done -> asked += msg.optString("type"); done(false, null, null) },
            fetchHistory = { _, _, done -> done(emptyMap()) },
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        activity.setContentView(vv)
        idle()
        return vv
    }

    /** Whether the text "Secret" is on screen: shown, and with a size. */
    private fun secret(root: View): TextView? = all(root).filterIsInstance<TextView>()
        .firstOrNull { it.text.toString() == "Secret" && it.isShown && it.getGlobalVisibleRect(Rect()) }

    private val inner = """[{"condition": "state", "entity": "light.inner", "state": "on"}]"""
    private val outer = """[{"condition": "state", "entity": "light.outer", "state": "on"}]"""
    private fun button(extra: String = "") = """{"type": "button", "name": "Secret", "show_icon": false,
        "tap_action": {"action": "perform-action", "perform_action": "script.secret"}$extra}"""
    private fun conditional(conditions: String, card: String, extra: String = "") = """{"type": "conditional", "conditions": $conditions, "card": $card$extra}"""
    private fun own() = conditional(outer, button(""", "visibility": $inner"""))
    private fun masonry(card: String) = """{"cards": [$card]}"""

    @Test
    fun januaryHidesTheCardWhileEitherLightIsOn() {
        val neither = """[{"condition":"not","conditions":[${outer.drop(1).dropLast(1)},${inner.drop(1).dropLast(1)}]}]"""
        for (card in listOf(conditional(neither, button()), button(""", "visibility": $neither"""))) {
            assertEquals(true, secret(show(masonry(card), "2026.12.3")) != null)
            val page = show(masonry(card), "2027.1.0")
            assertEquals(null, secret(page))
            set("light.outer", false)
            idle()
            assertEquals(true, secret(page) != null)
        }
    }

    /** Hidden with light.inner off, shown with it on, hidden again, and gone with the outer one. */
    private fun follows(what: String, view: String, root: (VitroView) -> View = { it }) {
        val vv = show(view)
        fun check(on: Boolean, step: String) = assertEquals("$what: $step", on, secret(root(vv)) != null)
        check(false, "at first")
        set("light.inner", true); idle(); check(true, "its condition is met")
        set("light.outer", false); idle(); check(false, "the outer one's isn't")
        set("light.outer", true); idle(); check(true, "both again")
        set("light.inner", false); idle(); check(false, "its own isn't")
    }

    @Test
    fun theInnerCardFollowsItsOwnConditionsToo() {
        follows("its visibility", masonry(own()))
        follows("a conditional in it", masonry(conditional(outer, conditional(inner, button()))))
        follows("three deep", masonry(conditional(outer, conditional(outer, conditional(inner, button())))))
        follows("three deep, the middle one", masonry(conditional(outer, conditional(inner, conditional(outer, button())))))
        follows("the inner conditional's own visibility", masonry(conditional(outer, conditional(outer, button(), """, "visibility": $inner"""))))
        // This one worked already.
        follows("the conditional's own visibility", masonry(conditional(outer, button(), """, "visibility": $inner""")))
    }

    /** The inner card's conditions are answered as any card's: what HA's core turns down hides it (#3748, #3749), and a screen's shape counts (#3751). */
    @Test
    fun theInnerCardsConditionsAreAnsweredAsAnyCards() {
        fun shows(visibility: String): Boolean = secret(show(masonry(conditional(outer, button(""", "visibility": $visibility"""))))) != null
        assertEquals("an entity that's gone", false, shows("""[{"condition": "state", "entity": "light.gone", "state_not": "on"}]"""))
        assertEquals("true without quotes", false, shows("""[{"condition": "state", "entity": "light.outer", "state": true}]"""))
        assertEquals("the same as text", true, shows("""[{"condition": "state", "entity": "light.outer", "state": "on"}]"""))
        assertEquals("this window is taller than wide", true, shows("""[{"condition": "screen", "media_query": "(orientation: portrait)"}]"""))
        assertEquals(false, shows("""[{"condition": "screen", "media_query": "(orientation: landscape)"}]"""))
    }

    @Test
    fun inEveryPlaceACardCanBe() {
        for (type in listOf("vertical-stack", "horizontal-stack", "grid")) follows(type, masonry("""{"type": "$type", "cards": [${own()}]}"""))
        follows("panel", """{"type": "panel", "cards": [${own()}]}""")
        follows("sidebar", """{"type": "sidebar", "cards": [{"type": "markdown", "content": "x"}, ${conditional(outer, button(""", "visibility": $inner"""), """, "view_layout": {"position": "sidebar"}""")}]}""")
        follows("sections", """{"type": "sections", "sections": [{"type": "grid", "cards": [${own()}]}]}""")
        val row = """{"type": "entities", "entities": [{"type": "conditional", "conditions": $outer,
            "row": {"type": "conditional", "conditions": $inner, "row": {"type": "section", "label": "Secret"}}}]}"""
        follows("a row of an entities card", masonry(row))
        val elements = """{"type": "picture-elements", "image": "/local/a.png", "elements": [{"type": "conditional", "conditions": $outer,
            "elements": [{"type": "conditional", "conditions": $inner, "elements": [{"type": "state-label", "entity": "light.outer", "attribute": "friendly_name",
            "style": {"left": "50%", "top": "50%"}}]}]}]}"""
        val vv = show(masonry(elements))
        fun label() = all(vv).filterIsInstance<TextView>().any { it.text.toString() == "outer" && it.isShown }
        assertEquals(false, label())
        set("light.inner", true); idle()
        assertEquals(true, label())
    }

    @Test
    fun inAPopUp() {
        val popUp = """{"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#den", "name": "Den", "cards": [${own()}]}"""
        var opened = false
        follows("pop-up", masonry("""{"type": "markdown", "content": "x"}, $popUp""")) { vv ->
            if (!opened) {
                opened = true
                vv.popUps.follow(vv.dashboard!!.views[0], "http://homeassistant.local:8123/lovelace/0#den")
                idle()
            }
            vv.popUps.sheet!!
        }
    }

    private fun tap(root: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t + 20, a, x, y, 0).also { root.rootView.dispatchTouchEvent(it); it.recycle() }
        idle()
    }

    @Test
    fun aHiddenOneTakesNoRoomNoTapsAndAsksForNothing() {
        val statistics = """{"type": "statistics-graph", "entities": ["sensor.a"], "visibility": $inner}"""
        val below = """{"type": "markdown", "content": "Below"}"""
        val vv = show(masonry("""{"type": "vertical-stack", "cards": [${own()}, ${conditional(outer, statistics)}, $below]}"""))
        fun top() = Rect().also { all(vv).filterIsInstance<TextView>().first { it.text.toString() == "Below" }.getGlobalVisibleRect(it) }.top
        assertEquals("asked for", emptyList<String>(), asked.filter { "recorder" in it })
        val closed = top()
        set("light.inner", true); idle()
        val at = Rect().also { secret(vv)!!.getGlobalVisibleRect(it) }
        assertTrue("both take their room", top() > closed + 100)
        assertTrue("and it asks now", asked.any { "recorder" in it })
        tap(vv, at.exactCenterX(), at.exactCenterY())
        assertEquals(listOf("script.secret"), services)
        set("light.inner", false); idle()
        assertEquals("the room is given back", closed, top())
        tap(vv, at.exactCenterX(), at.exactCenterY())
        assertEquals("no tap reaches it", listOf("script.secret"), services)
    }

    @Test
    fun aWebCardInItHidesToo() {
        val vv = show(masonry(conditional(outer, """{"type": "custom:some-card", "visibility": $inner}""")))
        fun web() = all(vv).single { it is IslandCard }
        assertEquals(false, web().isShown)
        set("light.inner", true); idle()
        assertEquals(true, web().isShown)
    }
}
