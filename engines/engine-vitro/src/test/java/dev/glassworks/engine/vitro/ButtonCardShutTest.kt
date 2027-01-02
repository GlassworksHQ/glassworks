/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.cardInk
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.scripts.CardScriptAnswer
import dev.glassworks.engine.vitro.scripts.CardScriptRunner
import dev.glassworks.engine.vitro.scripts.CardScriptUnit
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * A button-card that's drawn natively though a script in it isn't run (no resource provides button-card, so there's no web card): where
 * the script decides over an action, no gesture does anything. A locked gate stays locked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class ButtonCardShutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Gate"))) }
    private val did = ArrayList<String>()

    /** The answer of the card's scripts. */
    private var say: (String) -> Unit = {}
    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = "http://192.0.2.10:8123", store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { null }, haUser = { JSONObject("""{"id":"u1","name":"Anna"}""") }, callService = { d, s, _, _ -> did += "$d.$s" }, navigate = { did += it },
            openMoreInfo = { did += "more $it" }, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }
    private val js = "\"[[[ return true ]]]\""
    private val go = """"action":"navigate","navigation_path":"/gate""""

    private fun setting(on: Boolean) {
        ScriptCards.provider = { _, _ -> object : CardScriptRunner {
            override fun space(name: String, source: ByteArray) = Unit
            override fun changed(ids: Collection<String>) = Unit
            override fun close() = Unit
            override fun unit(space: String, args: () -> ByteArray, answered: (CardScriptAnswer) -> Unit): CardScriptUnit {
                say = { text -> args(); answered(CardScriptAnswer(text, emptyList())) }
                return object : CardScriptUnit { override fun pause(paused: Boolean) = Unit; override fun end() = Unit }
            }
        } }
        ScriptCards.start(EngineSettings(emptyList(), 1f, false, cardScripts = on))
    }

    @After fun off() = ScriptCards.reset()

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun later(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun card(options: String) = CustomButtonCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","entity":"light.a",$options}"""))).also {
        activity.setContentView(it, ViewGroup.LayoutParams(200, 200))
        it.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)); it.layout(0, 0, 200, 200)
        later(50)
    }

    private fun touch(v: View, action: Int, down: Long) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 100f, 40f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
    private fun press(v: View, ms: Long) { val at = SystemClock.uptimeMillis(); touch(v, MotionEvent.ACTION_DOWN, at); later(ms); touch(v, MotionEvent.ACTION_UP, at) }

    /** What [gesture] does on a card with [options], each on a card of its own. */
    private fun does(options: String, gesture: (CustomButtonCardView) -> Unit): List<String> {
        did.clear()
        val card = card(options)
        gesture(card)
        later(600)
        return did.toList()
    }

    private val tap = { c: CustomButtonCardView -> press(c, 20) }
    private val hold = { c: CustomButtonCardView -> press(c, 800) }
    private val double = { c: CustomButtonCardView -> press(c, 20); later(60); press(c, 20) }
    private val click = { c: CustomButtonCardView -> all(c).filterIsInstance<CardSurface>().first().performClick(); Unit }
    private val gestures = mapOf("tap" to tap, "hold" to hold, "double tap" to double, "accessibility click" to click)
    private val everyAction = """"tap_action":{$go},"hold_action":{$go},"double_tap_action":{$go}"""

    @Test fun `the gestures do something on a card without scripts, and on one whose script is only drawn`() {
        setting(true)
        for (options in listOf(everyAction, """$everyAction,"name":$js,"label":$js,"icon":$js,"custom_fields":{"a":$js},"styles":{"icon":[{"width":$js}],"card":[{"color":$js},{"border-color":$js}]},"state":[{"value":"on","name":$js,"styles":{"card":[{"background":$js}]}}]""")) {
            for ((name, gesture) in gestures) assertEquals("$name, $options", "/gate", does(options, gesture).firstOrNull())
        }
    }

    @Test fun `no gesture does anything where a script nobody runs decides over it`() {
        val decides = listOf(
            // The five the review found open.
            """$everyAction,"lock":{"enabled":$js}""", """"tap_action":{$go,"confirmation":$js},"hold_action":{$go,"confirmation":$js},"double_tap_action":{$go,"confirmation":$js}""",
            """"tap_action":{$go,"protect":$js},"hold_action":{$go,"protect":$js},"double_tap_action":{$go,"protect":$js}""", """"tap_action":$js""", """$everyAction,"hidden":$js""",
            // And each other way.
            """$everyAction,"confirmation":$js""", """$everyAction,"confirmation":{"text":$js}""", """$everyAction,"confirmation":{"text":"Sure?","exemptions":[{"user":$js}]}""", """$everyAction,"confirmation":{"exemptions":$js}""",
            """$everyAction,"protect":$js""", """$everyAction,"protect":{"pin":$js}""", """$everyAction,"lock":{"enabled":true,"exemptions":[{"user":$js}]}""", """$everyAction,"lock":{"enabled":true,"unlock":$js}""",
            """$everyAction,"lock":{"enabled":true,"duration":$js}""", """"tap_action":{"action":$js,"navigation_path":"/gate"},"hold_action":{$go}""", """"tap_action":{"action":"navigate","navigation_path":$js}""",
            """"tap_action":{"action":"call-service","service":"lock.open","data":{"code":$js}}""", """"tap_action":{"action":"toggle","entity":$js}""", """"tap_action":{$go,"confirmation":{"text":"Sure?","exemptions":[{"user":$js}]}}""",
            """$everyAction,"hold_action":$js""", """$everyAction,"double_tap_action":$js""", """$everyAction,"icon_tap_action":$js""", """$everyAction,"icon_hold_action":{$go,"confirmation":$js}""", """$everyAction,"icon_double_tap_action":$js""",
            """$everyAction,"press_action":$js""", """$everyAction,"entity":$js""", """$everyAction,"an_option_of_tomorrow":$js""",
            // A cover, or a look that lets no touch through.
            """$everyAction,"spinner":$js""", """$everyAction,"state":[{"value":"on","spinner":$js}]""", """$everyAction,"extra_styles":$js""", """$everyAction,"state":$js""", """$everyAction,"styles":$js""", """$everyAction,"styles":{"card":$js}""",
            """$everyAction,"styles":{"card":[{"pointer-events":$js}]}""", """$everyAction,"styles":{"card":[{"display":$js}]}""", """$everyAction,"styles":{"card":[{"visibility":$js}]}""", """$everyAction,"styles":{"card":[{"height":$js}]}""",
            """$everyAction,"styles":{"card":[{"--x":$js},{"pointer-events":"var(--x)"}]}""", """$everyAction,"state":[{"value":"on","styles":{"card":[{"pointer-events":$js}]}}]""",
            """$everyAction,"state":[{"operator":"template","value":$js,"styles":{"card":[{"pointer-events":"none"}]}}]""", """$everyAction,"styles":{"lock":[{"display":$js}]}""",
        )
        for (named in listOf("", ""","label":$js""")) for (options in decides) {
            setting(true)
            for ((name, gesture) in gestures) {
                assertEquals("$name, $options$named", emptyList<String>(), does(options + named, gesture))
                // A lock opens with a tap: what's under it stays shut.
                if ("lock" in options) assertEquals("the second $name, $options$named", emptyList<String>(), does(options + named) { tap(it); later(400); gesture(it) })
            }
        }
    }

    private fun at(v: View, root: View): Pair<Float, Float> { var x = v.width / 2f; var y = v.height / 2f; var p = v; while (p !== root) { x += p.left; y += p.top; p = p.parent as View }; return x to y }
    private fun tapAt(c: CustomButtonCardView, x: Float, y: Float) { val t = SystemClock.uptimeMillis(); for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t, a, x, y, 0).let { c.dispatchTouchEvent(it); it.recycle() } }

    /** button-card's own sheet: `ha-state-icon#icon.enabled { pointer-events: auto }`, whatever the card has. */
    @Test fun `a fixed pointer-events none leaves the icon alone to touch`() {
        for (on in listOf(true, false)) {
            setting(on)
            val none = """"pointer-events":"none""""
            for (options in listOf(""""styles":{"card":[{$none}]}""", """"state":[{"value":"on","styles":{"card":[{$none}]}}]""", """"styles":{"card":[{"--x":"none"},{"pointer-events":"var(--x)"}]}""")) {
                for ((name, gesture) in listOf("tap" to tap, "hold" to hold, "double tap" to double).map { (n, _) -> n to { c: CustomButtonCardView -> if (n == "double tap") { tapAt(c, 3f, 3f); later(60); tapAt(c, 3f, 3f) } else tapAt(c, 3f, 3f) } })
                    assertEquals("$name, $options", emptyList<String>(), does("""$everyAction,"icon":"mdi:gate",$options""", gesture))
                fun onIcon(more: String) = does("""$everyAction,"icon":"mdi:gate",$options$more""") { c -> at(all(c).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first { it.width > 0 }, c).let { (x, y) -> tapAt(c, x, y) } }
                assertEquals("its icon, $options", "/gate", onIcon("").firstOrNull())
                assertEquals("without an icon, $options", emptyList<String>(), does("""$everyAction,"show_icon":false,$options""", click))
            }
            val both = """"styles":{"card":[{$none}],"icon":[{$none}]}"""
            for ((name, gesture) in gestures) assertEquals("$name, both", emptyList<String>(), does("""$everyAction,"icon":"mdi:gate",$both""", gesture))
            for (options in listOf(""""spinner":true""", """"state":[{"value":"on","spinner":true}]""", """"extra_styles":"ha-card { pointer-events: none; }""""))
                for ((name, gesture) in gestures) assertEquals("$name, $options", emptyList<String>(), does("$everyAction,$options", gesture))
            val hidden = card("""$everyAction,"styles":{"card":[{"visibility":"hidden"}]}""")
            did.clear(); tap(hidden); later(600)
            assertEquals("nothing that isn't there is touched", emptyList<String>(), did.toList())
        }
    }

    /** Where scripts answer already: there it's an empty box for the moment that takes. */
    @Test fun `a card that waits for its first answer takes no gesture, and runs none of them later`() {
        setting(true)
        card(""""name":$js""")
        say("""[{"v":"First"}]""")
        later(50)
        for ((name, gesture) in gestures) {
            did.clear()
            val card = card("""$everyAction,"name":$js,"label":"$name"""") // another config each: a card of one that was there starts with its last look
            gesture(card)
            say("""[{"v":"Gate"}]""") // while a second tap is still waited for
            later(1_000)
            assertEquals("$name on an empty box", emptyList<String>(), did.toList())
            gesture(card)
            later(600)
            assertEquals("$name once it has a look", "/gate", did.firstOrNull())
        }
        // One that began on the empty box goes nowhere, though the card has a look when the finger lifts.
        did.clear()
        val card = card("""$everyAction,"name":$js,"label":"last"""")
        val down = SystemClock.uptimeMillis()
        touch(card, MotionEvent.ACTION_DOWN, down)
        say("""[{"v":"Gate"}]""")
        later(800)
        touch(card, MotionEvent.ACTION_UP, down)
        later(600)
        assertEquals(emptyList<String>(), did.toList())
    }

    /** As without the setting, for the five of the review: one gesture does nothing. */
    /** What is as in Home Assistant now without any script, and with the setting off too. */
    @Test fun `a blank entity is the card's own, an empty color is none, and blanks are one space`() {
        setting(false)
        assertEquals(listOf("more light.a"), does(""""tap_action":{"action":"more-info","entity":null}""", tap))
        fun icon(styles: String) = all(card(""""icon":"mdi:gate","color":"red","styles":{"icon":[$styles]}""")).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first { it.isShown }.tintColor
        assertEquals(0xFFFF0000.toInt(), icon(""))
        assertEquals("the card's own ink", ctx.cardInk, icon("""{"color":""}"""))
        fun fill(styles: String) = all(card(""""color":"red","color_type":"card","styles":{"card":[$styles]}""")).filterIsInstance<CardSurface>().first().activeCardMod.backgroundColor
        assertEquals(0xFFFF0000.toInt(), fill(""))
        assertEquals(null, fill("""{"background-color":""}"""))
        assertTrue(all(card(""""name":"Two  \n lines"""")).filterIsInstance<android.widget.TextView>().any { it.text.toString() == "Two lines" })
    }

    @Test fun `with the setting off those do nothing either`() {
        setting(false)
        for (options in listOf(""""tap_action":{$go},"lock":{"enabled":$js}""", """"tap_action":{$go,"confirmation":$js}""", """"tap_action":{$go,"protect":$js}""", """"tap_action":$js"""))
            assertEquals(options, emptyList<String>(), does(options, tap))
        assertEquals("nothing to touch", View.GONE, card(""""tap_action":{$go},"hidden":$js""").visibility)
    }

    @Test fun `what decides stays as it is, and only what's drawn goes`() {
        setting(true)
        assertEquals(View.GONE, card(""""name":"N","hidden":$js""").visibility)
        val card = card(""""show_label":true,"name":$js,"label":"fixed","lock":{"enabled":$js},"units":$js,"show_state":true""")
        val texts = all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertTrue("$texts", "fixed" in texts && texts.none { "[[[" in it || "return" in it })
        assertTrue("its lock is there", card.childCount > 1)
    }
}
