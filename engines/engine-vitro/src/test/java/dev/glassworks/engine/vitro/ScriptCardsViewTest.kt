/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptRunner
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A whole view with button-cards whose JavaScript Vitro runs: one that turns out to need a browser becomes its web card, in its place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScriptCardsViewTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Lamp"))) }

    /** Answers each script with its own text, and with nothing (a browser's) for one that says so. */
    private inner class Runner : CardScriptRunner {
        val asked = ArrayList<String>()
        override fun space(name: String, source: ByteArray) = Unit
        override fun changed(ids: Collection<String>) = Unit
        override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
            val script = JSONObject(args().decodeToString()).getJSONArray("scripts").getJSONArray(0).getString(1)
            asked += script.trim()
            answered(CardScriptAnswer(if ("browser" in script) null else """[{"v":"ran"}]""", listOf("light.a")))
            return object : CardScriptUnit { override fun pause(paused: Boolean) = Unit; override fun end() = Unit }
        }
    }

    @After fun off() = ScriptCards.reset()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }

    private fun shown(view: VitroView) = all(view).mapNotNull { v ->
        when (v) { is WebIslandCardView -> "web ${v.islandConfig.raw.opt("name")}"; is CustomButtonCardView -> "native"; else -> null }
    }

    private fun page(on: Boolean, runner: Runner): VitroView {
        ScriptCards.provider = { _, _ -> runner }
        ScriptCards.start(EngineSettings(emptyList(), 1f, false, cardScripts = on))
        val view = VitroView(activity, store, 0).apply { useTestSession() }
        view.resourcesList = listOf(LovelaceResource("/hacsfiles/button-card/button-card.js", "module"))
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[
            {"type":"custom:button-card","entity":"light.a","name":"[[[ fine ]]]"},
            {"type":"custom:button-card","entity":"light.a","name":"[[[ browser ]]]"},
            {"type":"custom:button-card","entity":"light.a","name":"plain"}]}]}""")), null)
        settle()
        return view
    }

    @Test fun `a card whose script needs a browser changes places with its web card, and only that one`() {
        val runner = Runner()
        val view = page(on = true, runner)
        assertEquals(listOf("native", "web [[[ browser ]]]", "native"), shown(view))
        assertEquals("the rebuilt card doesn't try again", 1, runner.asked.count { it == "browser" })
        // Opened again, it's a web card from the start.
        view.renderView(0, forceRebuild = true)
        settle()
        assertEquals(listOf("native", "web [[[ browser ]]]", "native"), shown(view))
        assertEquals(1, runner.asked.count { it == "browser" })
    }

    /** The dashboard as kept or as it comes, before its page is built ([dev.glassworks.engine.vitro.compat.CompatWarmup]). */
    @Test fun `only a first page with a script Vitro runs has the process start early, and once`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        fun opens(vararg views: String, path: String? = null, on: Boolean = true, twice: Boolean = false): Int {
            ScriptCards.reset()
            asked.set(0)
            ScriptCards.provider = { _, _ -> Runner() }
            ScriptCards.prepare = { asked.incrementAndGet() }
            ScriptCards.start(EngineSettings(emptyList(), 1f, false, cardScripts = on), activity)
            repeat(if (twice) 2 else 1) {
                val config = LovelaceParser.parseDashboard(JSONObject("""{"views":[${views.withIndex().joinToString(",") { (i, cards) -> """{"path":"v$i","cards":[$cards]}""" }}]}"""))
                dev.glassworks.engine.vitro.compat.CompatWarmup.warm(config, path)
            }
            return asked.get()
        }
        val script = """{"type":"custom:button-card","entity":"light.a","name":"[[[ return 1 ]]]"}"""
        val plain = """{"type":"custom:button-card","entity":"light.a","name":"plain"},{"type":"markdown","content":"[[[ x ]]]"}"""
        assertEquals(1, opens(script))
        assertEquals("the kept one and then the live one", 1, opens(script, twice = true))
        assertEquals("inside another card", 1, opens("""{"type":"vertical-stack","cards":[$plain,$script]}"""))
        assertEquals(1, opens(plain, script, path = "v1"))
        assertEquals("with the setting off", 0, opens(script, on = false))
        assertEquals("no script", 0, opens(plain))
        assertEquals("on another page only", 0, opens(plain, script))
        assertEquals("one that only a browser runs", 0, opens("""{"type":"custom:button-card","entity":"light.a","name":"[[[ return 1 ]]]","hidden":"[[[ return true ]]]"}"""))
    }

    private val rows = (1..30).joinToString(",") { """{"type":"markdown","content":"Row $it"}""" }

    private fun scripted(cards: String, runner: CardScriptRunner): VitroView {
        ScriptCards.provider = { _, _ -> runner }
        ScriptCards.start(EngineSettings(emptyList(), 1f, false, cardScripts = true))
        val view = VitroView(activity, store, 0).apply { useTestSession() }
        view.resourcesList = listOf(LovelaceResource("/hacsfiles/button-card/button-card.js", "module"))
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[$cards]}]}""")), null)
        settle()
        return view
    }

    /** Says so when it's told to. */
    private class Later : CardScriptRunner {
        var say: () -> Unit = {}
        override fun space(name: String, source: ByteArray) = Unit
        override fun changed(ids: Collection<String>) = Unit
        override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
            args()
            say = { answered(CardScriptAnswer(null, emptyList())) }
            return object : CardScriptUnit { override fun pause(paused: Boolean) = Unit; override fun end() = Unit }
        }
    }

    @Test fun `the page is built again when nobody is at it, and stays where it was`() {
        val runner = Later()
        val view = scripted("""{"type":"custom:button-card","entity":"light.a","name":"[[[ x ]]]"},$rows""", runner)
        val first = view.viewCache[0]
        val scroll = all(first!!).filterIsInstance<android.widget.ScrollView>().first()
        scroll.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)); scroll.layout(0, 0, 600, 300)
        scroll.scrollTo(0, 120)
        view.session!!.stateDraws.touched(true)
        runner.say()
        repeat(4) { settle() }
        assertSame("a finger is on it", first, view.viewCache[0])
        view.session!!.stateDraws.touched(false)
        repeat(4) { settle() }
        assertEquals(listOf("web [[[ x ]]]"), shown(view))
        val key = view.viewCache.viewKey(view.dashboard!!.views[0])
        val now = all(view.viewCache[0]!!).filterIsInstance<android.widget.ScrollView>().first()
        assertTrue("${view.viewCache.droppedScrolls} ${now.scrollY}", view.viewCache.droppedScrolls[key] == 120 || now.scrollY == 120 || (now as? ViewportCull.Scroller)?.restoreTargetY == 120)
    }

    @Test fun `one in a picture sends its view to Home Assistant's page, and never shows its script`() {
        val runner = Later()
        val view = scripted("""{"type":"picture-elements","image":"/local/a.png","elements":[{"type":"custom:button-card","entity":"light.a","name":"[[[ x ]]]","style":{"left":"50%","top":"50%","width":"50%"}}]}""", runner)
        val config = view.dashboard!!.views[0]
        assertEquals(null, config.webFallbackReason)
        runner.say()
        repeat(4) { settle() }
        assertTrue("${config.webFallbackReason}", config.webFallbackReason != null)
        assertTrue(all(view).filterIsInstance<android.widget.TextView>().none { "[[[" in it.text })
    }

    private fun texts(v: View): List<String> = all(v).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }

    @Test fun `while something holds the view up, a card that gave up shows what it can`() {
        val runner = Later()
        val view = scripted("""{"type":"custom:button-card","entity":"light.a","show_label":true,"name":"[[[ x ]]]","label":"fixed"}""", runner)
        assertEquals("what it can say until it answers, and no script", true, "fixed" in texts(view) && texts(view).none { "[[[" in it })
        view.session!!.stateDraws.touched(true)
        runner.say()
        repeat(3) { settle() }
        assertEquals(listOf("native"), shown(view))
        assertTrue("${texts(view)}", "fixed" in texts(view) && texts(view).none { "[[[" in it })
        view.session!!.stateDraws.touched(false)
        repeat(3) { settle() }
        assertEquals(listOf("web [[[ x ]]]"), shown(view))
    }

    @Test fun `in an open pop-up it changes places with its web card at once`() {
        val runner = Later()
        val view = scripted("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#pop","name":"Pop","cards":[{"type":"custom:button-card","entity":"light.a","name":"[[[ x ]]]"}]},{"type":"markdown","content":"Under it"}""", runner)
        view.popUps.follow(view.dashboard!!.views[0], "http://192.0.2.10:8123/lovelace/home#pop")
        repeat(4) { settle() }
        assertTrue("it's open", view.popUps.showing)
        assertEquals(listOf("native"), all(view.popUps.content!!).mapNotNull { (it as? CustomButtonCardView)?.let { "native" } })
        runner.say()
        repeat(4) { settle() }
        assertTrue("it stays open", view.popUps.showing)
        assertEquals(listOf("web [[[ x ]]]"), all(view.popUps.content!!).mapNotNull { v -> (v as? WebIslandCardView)?.let { "web ${it.islandConfig.raw.opt("name")}" } })
    }

    /** Each card of a page is asked, and its config may be long. */
    @Test fun `a card of another kind isn't turned into text to see whether it was given up`() {
        ScriptCards.giveUp(LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","name":"[[[ x ]]]"}""")))
        var texts = 0
        class Counted(json: String) : JSONObject(json) { override fun toString(): String { texts++; return super.toString() } }
        fun gaveUp(json: String) = LovelaceParser.parseCard(JSONObject(json)).copy(raw = Counted(json)).let(ScriptCards::gaveUp)
        assertEquals(false, gaveUp("""{"type":"tile","entity":"light.a"}"""))
        assertEquals(0, texts)
        assertEquals(false, gaveUp("""{"type":"custom:button-card","name":"[[[ y ]]]"}"""))
        assertEquals(true, gaveUp("""{"type":"custom:button-card","name":"[[[ x ]]]"}"""))
    }

    @Test fun `with the setting off both are web cards, and nobody is asked`() {
        val runner = Runner()
        assertEquals(listOf("web [[[ fine ]]]", "web [[[ browser ]]]", "native"), shown(page(on = false, runner)))
        assertTrue(runner.asked.isEmpty())
    }

    @Test fun `without the card's own script there's no web card to change to`() {
        val runner = Runner()
        ScriptCards.provider = { _, _ -> runner }
        ScriptCards.start(EngineSettings(emptyList(), 1f, false, cardScripts = true))
        val view = VitroView(activity, store, 0).apply { useTestSession() }
        view.resourcesList = emptyList()
        activity.setContentView(FrameLayout(activity).apply { addView(view) })
        view.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[{"type":"custom:button-card","entity":"light.a","name":"[[[ browser ]]]"}]}]}""")), null)
        settle()
        assertEquals(listOf("native"), shown(view))
        val card = all(view).filterIsInstance<CustomButtonCardView>().single()
        settle()
        assertSame("it isn't built again and again", card, all(view).filterIsInstance<CustomButtonCardView>().single())
        assertEquals(1, runner.asked.size)
    }
}
