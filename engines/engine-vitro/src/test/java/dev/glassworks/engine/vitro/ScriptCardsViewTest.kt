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
