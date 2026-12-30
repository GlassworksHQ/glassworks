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
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.EntityTogglePair
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Which command a toggle sends, by HA's own rules (frontend 20261125.5): `toggle-entity.ts`, `get_toggle_action.ts`,
 * `ha-entity-toggle.ts` and `turn-on-off-entities.ts`. Every expectation is the service call HA's page makes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class ToggleCommandsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val opened = ArrayList<String>()
    private val ctx = testContext(activity, session = testSession(store = store, callService = { d, s, data, _ -> calls += "$d.$s ${data?.opt("entity_id")}" }, openMoreInfo = { opened += it }))

    /** A question another test in this process left open: this one's wouldn't be asked, and the old one would answer for it. */
    @Before fun noQuestionOpen() = dev.glassworks.engine.vitro.cards.HaConfirmDialog.forget()

    @After fun reset() {
        dev.glassworks.engine.vitro.cards.HaConfirmDialog.forget()
        EntityRowView.enabled = true
        HaLocale.set(FrontendLocale(), notify = false)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun put(id: String, state: String, vararg attributes: Pair<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "It") + attributes))
        idle()
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun card(vararg rows: String, more: String = "") = cardOf(rows.asList(), more)

    private fun cardOf(rows: List<String>, more: String = ""): EntitiesCardView {
        val card = EntitiesCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "entities"$more, "entities": [${rows.joinToString()}]}""")))
        activity.setContentView(FrameLayout(activity).apply { addView(card, FrameLayout.LayoutParams(486, FrameLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        return card
    }

    /** What the card shows of `ha-entity-toggle`: "switch", or the two buttons by what TalkBack reads. */
    private fun toggles(card: View): List<String> = all(card).filter { it.isShown }.mapNotNull { v ->
        if (v is HaSwitchView) "switch" else v.takeIf { (it.parent as? View) is EntityTogglePair }?.contentDescription?.toString()
    }

    private fun press(card: View, label: String) {
        all(card).single { it.isShown && it.contentDescription?.toString() == label }.performClick()
        idle()
    }

    /** Both forms of a row: drawn in one view, and with a second line under its name. */
    private val forms = listOf("""{"entity": "ID"}""", """{"entity": "ID", "secondary_info": "last-changed"}""")

    @Test
    fun aStateHaCantBeSureOfHasTwoButtonsThatEachSendTheirOwn() {
        for (form in forms) for ((id, state, sent) in listOf(
            Triple("valve.water", "unknown", listOf("valve.close_valve valve.water", "valve.open_valve valve.water")),
            Triple("switch.rf", "unknown", listOf("switch.turn_off switch.rf", "switch.turn_on switch.rf")),
            Triple("switch.rf", "on", listOf("switch.turn_off switch.rf", "switch.turn_on switch.rf")),
            Triple("light.strip", "off", listOf("light.turn_off light.strip", "light.turn_on light.strip")),
        )) {
            put(id, state, "assumed_state" to (state != "unknown"))
            val card = card(form.replace("ID", id))
            assertEquals("$form $state", listOf("Turn It off", "Turn It on"), toggles(card))
            calls.clear()
            press(card, "Turn It off")
            press(card, "Turn It on")
            assertEquals("$form $state", sent, calls)
            assertEquals("no tap reaches the row", emptyList<String>(), opened)
        }
    }

    @Test
    fun theButtonOfTheLastKnownStateHasThePrimaryColor() {
        fun colors(state: String): List<Int?> {
            put("switch.rf", state, "assumed_state" to (state != "unknown"))
            return all(card("\"switch.rf\"")).filterIsInstance<EntityTogglePair>().single().let(::all).filterIsInstance<MdiIconView>().map { it.tintColor }
        }
        val (active, plain) = ctx.theme.primaryColor to ctx.theme.primaryTextColor
        assertEquals(listOf(plain, active), colors("on"))
        assertEquals(listOf(active, plain), colors("off"))
        assertEquals("an unknown one matches neither", listOf(plain, plain), colors("unknown"))
    }

    @Test
    fun theRowGoesBackToTheSwitchOnceTheStateIsKnown() {
        for (form in forms) {
            put("switch.rf", "unknown")
            val card = card(form.replace("ID", "switch.rf"))
            assertEquals(2, toggles(card).size)
            put("switch.rf", "on")
            assertEquals(form, listOf("switch"), toggles(card))
            put("switch.rf", "unavailable", "assumed_state" to true)
            assertEquals(form, listOf("Turn It off", "Turn It on"), toggles(card))
            calls.clear()
            press(card, "Turn It on")
            assertEquals("nothing for an unavailable one", emptyList<String>(), calls)
            put("switch.rf", "off")
            assertEquals(form, listOf("switch"), toggles(card))
        }
    }

    @Test
    fun theTwoButtonsAre40PxEachAtTheRowsEnd() {
        for (form in forms) for (rtl in listOf(false, true)) {
            HaLocale.set(FrontendLocale(language = if (rtl) "he" else "en"), notify = false)
            put("switch.rf", "unknown")
            val card = card(form.replace("ID", "switch.rf"))
            val pair = all(card).filterIsInstance<EntityTogglePair>().single()
            val at = generateSequence(pair as View) { it.parent as View }.takeWhile { it !== card }.sumOf { it.left }
            assertEquals("$form rtl $rtl", 120 to 60, pair.width to pair.height)
            // 16 CSS px from the card's inline end, inside its 1 px border.
            assertEquals("$form rtl $rtl", if (rtl) 25 else 486 - 25 - 120, at)
            assertEquals("off comes first", if (rtl) 60 else 0, pair.getChildAt(0).left)
        }
    }

    /**
     * `toggleEntity`: on from `closed`, `locked` or `off`, off from anything else, with `getToggleAction`'s command. The last
     * two of each are an unknown and an unavailable state. An assumed state is the state it says, for a tap.
     */
    @Test
    fun aToggleActionSendsHasCommandForEveryDomainAndState() {
        val sent = mapOf(
            "light" to listOf("off" to "light.turn_on", "on" to "light.turn_off", "light.turn_off"),
            "switch" to listOf("off" to "switch.turn_on", "on" to "switch.turn_off", "switch.turn_off"),
            "input_boolean" to listOf("off" to "input_boolean.turn_on", "on" to "input_boolean.turn_off", "input_boolean.turn_off"),
            "fan" to listOf("off" to "fan.turn_on", "on" to "fan.turn_off", "fan.turn_off"),
            "siren" to listOf("off" to "siren.turn_on", "on" to "siren.turn_off", "siren.turn_off"),
            "humidifier" to listOf("off" to "humidifier.turn_on", "on" to "humidifier.turn_off", "humidifier.turn_off"),
            "automation" to listOf("off" to "automation.turn_on", "on" to "automation.turn_off", "automation.turn_off"),
            "script" to listOf("off" to "script.turn_on", "on" to "script.turn_off", "script.turn_off"),
            "climate" to listOf("off" to "climate.turn_on", "heat" to "climate.turn_off", "climate.turn_off"),
            "media_player" to listOf("off" to "media_player.turn_on", "playing" to "media_player.turn_off", "idle" to "media_player.turn_off", "media_player.turn_off"),
            // No rule of its own: anything but `off` is turned off, a docked one too.
            "vacuum" to listOf("docked" to "vacuum.turn_off", "cleaning" to "vacuum.turn_off", "vacuum.turn_off"),
            "cover" to listOf("closed" to "cover.open_cover", "open" to "cover.close_cover", "opening" to "cover.close_cover", "closing" to "cover.close_cover", "cover.close_cover"),
            "valve" to listOf("closed" to "valve.open_valve", "open" to "valve.close_valve", "opening" to "valve.close_valve", "valve.close_valve"),
            "lock" to listOf("locked" to "lock.unlock", "unlocked" to "lock.lock", "jammed" to "lock.lock", "lock.lock"),
            // Only one command each, whatever the state.
            "button" to listOf("2026-12-01T00:00:00+00:00" to "button.press", "button.press"),
            "input_button" to listOf("2026-12-01T00:00:00+00:00" to "input_button.press", "input_button.press"),
            "scene" to listOf("2026-12-01T00:00:00+00:00" to "scene.turn_on", "scene.turn_on"),
            // A group with one light on and one off is `on`: all of it goes off.
            "group" to listOf("off" to "homeassistant.turn_on", "on" to "homeassistant.turn_off", "homeassistant.turn_off"),
        )
        for ((domain, wanted) in sent) {
            val other = wanted.last() as String
            val states = wanted.dropLast(1).map { (it as Pair<*, *>).let { p -> p.first as String to p.second as String } } + listOf("unknown" to other, "unavailable" to other)
            for ((state, service) in states) for (assumed in listOf(false, true)) {
                put("$domain.a", state, "assumed_state" to assumed)
                calls.clear()
                ctx.performAction(ActionConfig("toggle"), "$domain.a")
                idle()
                assertEquals("$domain $state, assumed $assumed", listOf("$service $domain.a"), calls)
            }
        }
    }

    @Test
    fun januaryUsesCoreToggleOnlyForDomainsThatRegisterIt() {
        var version = "2027.1.0b0"
        val page = testContext(activity, session = testSession(
            store = store,
            haConfig = { JSONObject().put("version", version) },
            callService = { d, s, data, target -> calls += "$d.$s $data $target" },
        ))
        fun check(id: String, state: String, service: String) {
            put(id, state)
            calls.clear()
            page.performAction(ActionConfig("toggle"), id)
            idle()
            assertEquals("$version $id", listOf("""$service {"entity_id":"$id"} null"""), calls)
        }
        check("cover.a", "opening", "cover.toggle")
        check("valve.a", "closing", "valve.toggle")
        check("light.a", "unknown", "light.toggle")
        for (domain in listOf(
            "alert", "automation", "climate", "fan", "homeassistant", "humidifier", "input_boolean",
            "media_player", "remote", "script", "siren", "switch",
        )) check("$domain.a", "on", "$domain.toggle")
        check("group.a", "on", "homeassistant.turn_off")
        check("lock.a", "locked", "lock.unlock")
        check("vacuum.a", "docked", "vacuum.turn_off")
        check("custom_domain.a", "off", "custom_domain.turn_on")
        calls.clear()
        page.toggleEntity("cover.missing")
        assertTrue(calls.isEmpty())

        for (older in listOf("", "unknown", "2026.10.4", "2026.11.3", "2026.12.3")) {
            version = older
            check("cover.a", "opening", "cover.close_cover")
            check("valve.a", "closing", "valve.close_valve")
            check("light.a", "unknown", "light.turn_off")
        }
    }

    /** `ha-entity-toggle` in a row: the switch sends the other state's command, and each of the two buttons its own. */
    @Test
    fun aRowsToggleSendsHasCommandForEveryDomain() {
        val rows = mapOf(
            "light" to ("light.turn_on" to "light.turn_off"), "switch" to ("switch.turn_on" to "switch.turn_off"),
            "input_boolean" to ("input_boolean.turn_on" to "input_boolean.turn_off"), "fan" to ("fan.turn_on" to "fan.turn_off"),
            "siren" to ("siren.turn_on" to "siren.turn_off"), "automation" to ("automation.turn_on" to "automation.turn_off"),
            "remote" to ("remote.turn_on" to "remote.turn_off"), "alert" to ("alert.turn_on" to "alert.turn_off"),
            "valve" to ("valve.open_valve" to "valve.close_valve"), "group" to ("homeassistant.turn_on" to "homeassistant.turn_off"),
        )
        put("light.member", "on")
        for ((domain, commands) in rows) {
            val (turnOn, turnOff) = commands
            val (off, on) = if (domain == "valve") "closed" to "open" else "off" to "on"
            val id = "$domain.a"
            fun row(state: String, assumed: Boolean = false): View {
                put(id, state, "assumed_state" to assumed, "supported_features" to 0xFFFF, "entity_id" to listOf("light.member"))
                calls.clear()
                return card("\"$id\"")
            }
            row(off).let { press(it, "Toggle It") }
            assertEquals("$domain off", listOf("$turnOn $id"), calls)
            row(on).let { press(it, "Toggle It") }
            assertEquals("$domain on", listOf("$turnOff $id"), calls)
            for ((state, assumed) in listOf("unknown" to false, on to true, off to true)) {
                row(state, assumed).let { press(it, "Turn It on"); press(it, "Turn It off") }
                assertEquals("$domain $state, assumed $assumed", listOf("$turnOn $id", "$turnOff $id"), calls)
            }
            val gone = row("unavailable")
            press(gone, "Toggle It")
            assertEquals("$domain unavailable", emptyList<String>(), calls)
        }
    }

    @Test
    fun aToggleOfAnEntityThatIsGoneSendsNothing() {
        store.markSnapshot(setOf("light.gone"))
        for (id in listOf("light.gone", "lock.new", "cover.new")) ctx.performAction(ActionConfig("toggle"), id)
        idle()
        assertEquals(emptyList<String>(), calls)
        // One the page hasn't heard of yet: HA's page has every state, and this one may be there.
        ctx.performAction(ActionConfig("toggle"), "light.new")
        idle()
        assertEquals(listOf("light.toggle light.new"), calls)
    }

    @Test
    fun theHeadersSwitchOpensValvesAndLeavesOutWhatIsAlready() {
        put("light.a", "on"); put("switch.b", "off"); put("valve.c", "closed"); put("light.d", "unavailable")
        val rows = listOf("light.a", "switch.b", "valve.c", "light.d").map { "\"$it\"" }
        fun header(card: View) = all(card).filterIsInstance<HaSwitchView>().single { it.contentDescription == "Toggle entities" }
        // On, as light.a is: everything that isn't off goes off.
        header(cardOf(rows, more = ""","title": "All"""")).performClick()
        idle()
        assertEquals(listOf("""homeassistant.turn_off ["light.a","light.d"]"""), calls)
        put("light.a", "off"); put("light.d", "off")
        calls.clear()
        header(cardOf(rows, more = ""","title": "All"""")).performClick()
        idle()
        assertEquals(setOf("""homeassistant.turn_on ["light.a","switch.b","light.d"]""", """valve.open_valve ["valve.c"]"""), calls.toSet())
        put("light.a", "on"); put("switch.b", "on"); put("light.d", "on"); put("valve.c", "open")
        calls.clear()
        header(cardOf(rows, more = ""","title": "All"""")).performClick()
        idle()
        assertTrue(calls.toString(), """valve.close_valve ["valve.c"]""" in calls)
    }

    /**
     * `hui-entities-toggle`'s `.checked` is written only when what it computes changes, and a valve is never `on`: its switch
     * stays where the tap put it, so the next tap closes what the first opened.
     */
    @Test
    fun theHeadersSwitchStaysWhereATapPutItSoTheNextTapClosesTheValves() {
        put("valve.a", "closed"); put("valve.b", "closed")
        val card = card("\"valve.a\"", "\"valve.b\"", more = ""","title": "All"""")
        val header = all(card).filterIsInstance<HaSwitchView>().single { it.contentDescription == "Toggle entities" }
        header.performClick()
        idle()
        assertEquals(listOf("""valve.open_valve ["valve.a","valve.b"]"""), calls)
        put("valve.a", "opening"); put("valve.b", "open"); put("valve.a", "open")
        assertTrue("still on", header.isOn)
        calls.clear()
        header.performClick()
        idle()
        assertEquals(listOf("""valve.close_valve ["valve.a","valve.b"]"""), calls)
        // Once a light's state changes what it computes, the switch follows it.
        put("light.c", "off")
        val mixed = card("\"valve.a\"", "\"light.c\"", more = ""","title": "All"""")
        val sw = all(mixed).filterIsInstance<HaSwitchView>().single { it.contentDescription == "Toggle entities" }
        sw.performClick()
        put("light.c", "off")
        assertTrue("on until Home Assistant's lights say otherwise", sw.isOn)
        put("light.c", "on")
        put("light.c", "off")
        assertTrue("off with the last light", !sw.isOn)
    }

    /** `_callService`'s `this._isOn = turnOn`: the switch flips at once, and goes back 2 s after an answer no state followed. */
    @Test
    fun aRowsSwitchFlipsAtOnceSoASecondTapSendsTheOtherCommand() {
        val rows = listOf(
            Triple("valve.a", "\"valve.a\"", listOf("valve.open_valve valve.a", "valve.close_valve valve.a")),
            Triple("valve.a", """{"entity": "valve.a", "secondary_info": "last-changed"}""", listOf("valve.open_valve valve.a", "valve.close_valve valve.a")),
            Triple("switch.a", "\"switch.a\"", listOf("switch.turn_on switch.a", "switch.turn_off switch.a")),
        )
        for ((id, row, sent) in rows) {
            val (off, on) = if (id == "valve.a") "closed" to "open" else "off" to "on"
            put(id, off)
            val card = card(row)
            val sw = all(card).filterIsInstance<HaSwitchView>().single()
            calls.clear()
            press(card, "Toggle It")
            assertTrue(row, sw.isOn)
            press(card, "Toggle It")
            assertTrue(row, !sw.isOn)
            assertEquals(row, sent, calls)
            // HA's own state wins at once, whatever the tap said.
            press(card, "Toggle It")
            put(id, on)
            assertTrue(row, sw.isOn)
            press(card, "Toggle It")
            put(id, on, "battery" to 80)
            assertTrue("$row: Home Assistant says it's still on", sw.isOn)
        }
        put("valve.a", "closed")
        val card = card("\"valve.a\"")
        val sw = all(card).filterIsInstance<HaSwitchView>().single()
        press(card, "Toggle It")
        // The switch's own slide moves the test's clock too, so not up to the last millisecond.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        assertTrue("waits for a state", sw.isOn)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        assertTrue("no state came: back to closed", !sw.isOn)
    }

    /** `hui-fan-entity-row`: a switch only for a fan that turns on or off, else a slider past 6 speeds, else its state. */
    @Test
    fun aFanWithoutOnAndOffHasASliderOrItsStateInPlaceOfASwitch() {
        fun shows(card: View) = all(card).filter { it.isShown }.mapNotNull { v ->
            when (v) { is HaSwitchView -> "switch"; is HaRowSlider -> "slider"; else -> (v as? TextView)?.text?.toString()?.takeIf { it == "On" } }
        } + listOfNotNull(all(card).filterIsInstance<EntityRowView>().singleOrNull()?.stateText?.toString()?.takeIf { it == "On" })
        for (form in listOf(forms.first(), """{"entity": "ID", "secondary_info": "entity-id"}""")) {
            fun row(features: Int, step: Any?) = put("fan.a", "on", "supported_features" to features, "percentage_step" to step, "percentage" to 40)
                .let { card(form.replace("ID", "fan.a")) }
            assertEquals("$form on and off", listOf("switch"), shows(row(1 or 16 or 32, 1)))
            assertEquals("$form off alone", listOf("switch"), shows(row(16, 1)))
            assertEquals("$form 4 speeds", listOf("On"), shows(row(1, 100.0 / 3)))
            assertEquals("$form none", listOf("On"), shows(row(0, null)))
            val card = row(1, 10)
            // This row is 292 px wide, and HA hides the state beside a slider in one of 300 px or less.
            assertEquals("$form 11 speeds", listOf("slider"), shows(card))
            val slider = all(card).filterIsInstance<HaRowSlider>().single()
            assertEquals(40.0, slider.value, 0.0)
            calls.clear()
            assertTrue(slider.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            idle()
            assertEquals(listOf("fan.set_percentage fan.a"), calls)
            assertEquals(50, (store["fan.a"]!!.attributes["percentage"] as Number).toInt())
            put("fan.a", "unavailable", "supported_features" to 1)
            assertTrue("$form unavailable", !slider.isEnabled)
            // A fan the page has no state for as the card is built: the row follows what it turns out to be.
            for ((features, expected) in listOf(1 to listOf("slider"), 49 to listOf("switch"), 0 to listOf("On"))) {
                val late = "fan.late$features"
                val lateCard = card(form.replace("ID", late))
                put(late, "on", "supported_features" to features, "percentage_step" to 1, "percentage" to 40)
                assertEquals("$form late, $features", expected, shows(lateCard))
            }
            // What it supports changes while the card is open.
            val changing = row(49, 1)
            for ((features, expected) in listOf(1 to listOf("slider"), 0 to listOf("On"), 1 to listOf("slider"), 49 to listOf("switch"))) {
                put("fan.a", "on", "supported_features" to features, "percentage_step" to 1, "percentage" to 40)
                assertEquals("$form then $features", expected, shows(changing))
            }
        }
    }

    /** #3755: ha-entity-toggle lights up the On button for 2 s after a press while state is unknown, then reverts. */
    @Test
    fun pressingOnWhileUnknownLightsUpOnButtonForTwoSecondsAndConfirmationCancelDoesNot() {
        val (active, plain) = ctx.theme.primaryColor to ctx.theme.primaryTextColor
        fun colors(card: View): List<Int?> =
            all(card).filterIsInstance<EntityTogglePair>().single().let(::all).filterIsInstance<MdiIconView>().map { it.tintColor }

        put("switch.rf", "unknown")
        val card = card("\"switch.rf\"")
        assertEquals("unknown starts with neither button lit", listOf(plain, plain), colors(card))

        calls.clear()
        press(card, "Turn It on")
        assertEquals(listOf("switch.turn_on switch.rf"), calls)
        assertEquals("on button lights up right after press", listOf(plain, active), colors(card))

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        assertEquals("stays lit before 2 s elapse", listOf(plain, active), colors(card))

        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        assertEquals("reverts after 2 s when no state came", listOf(plain, plain), colors(card))

        // Pressing Off while optimistically lit clears On immediately without lighting Off (state is still unknown).
        press(card, "Turn It on")
        assertEquals(listOf(plain, active), colors(card))
        press(card, "Turn It off")
        assertEquals("off clears optimistic on and stays unlit while unknown", listOf(plain, plain), colors(card))

        // Assumed state (valve: no local state flip in callOptimistic): pressing On switches highlight from Off to On, then reverts after 2 s.
        put("valve.rf", "closed", "assumed_state" to true)
        val valveCard = card("\"valve.rf\"")
        assertEquals(listOf(active, plain), colors(valveCard))
        press(valveCard, "Turn It on")
        assertEquals("assumed_state closed -> open lights On optimistically", listOf(plain, active), colors(valveCard))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_500))
        assertEquals("assumed_state stays lit before 2 s", listOf(plain, active), colors(valveCard))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        assertEquals("assumed_state reverts to Off after 2 s without a new state", listOf(active, plain), colors(valveCard))

        // Row with tap_action confirmation: cancelling confirmation must not send a call or light the On button,
        // and the 250 ms early-touch guard on the confirmation dialog still blocks premature touches on OK.
        put("switch.rf", "unknown")
        val confirmedCard = card("""{"entity": "switch.rf", "tap_action": {"action": "toggle", "confirmation": true}}""")
        calls.clear()
        val row = all(confirmedCard).filterIsInstance<EntityRowView>().single()
        row.performClick()
        // The dialog is up now. Its opening draws frames, and each moves the clock: after idle() a touch would hardly be early.
        val now = android.os.SystemClock.uptimeMillis()
        idle()
        val confirmDialog = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastShown!!
        val confirmView = dev.glassworks.engine.vitro.cards.HaConfirmDialog.lastView!!
        assertTrue("confirmation dialog opened", confirmDialog.isShowing)
        val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val up = android.view.MotionEvent.obtain(now, now + 10, android.view.MotionEvent.ACTION_UP, 10f, 10f, 0)
        confirmView.confirmButton.dispatchTouchEvent(down)
        confirmView.confirmButton.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        idle()
        assertTrue("early touch (< 250 ms) on confirmation OK leaves dialog open", confirmDialog.isShowing)
        assertEquals("early touch (< 250 ms) on confirmation OK sends nothing", emptyList<String>(), calls)
        assertEquals("early touch on confirmation OK does not light On button", listOf(plain, plain), colors(confirmedCard))
        confirmView.dismissButton.performClick()
        idle()
        assertEquals("cancelled confirmation sends nothing", emptyList<String>(), calls)
        assertEquals("cancelled confirmation does not light On button", listOf(plain, plain), colors(confirmedCard))

        // Row with double_tap_action (250 ms double-tap wait): a double tap within 250 ms runs double_tap_action
        // instead of tap_action toggle and does not light the On button.
        put("switch.rf", "unknown")
        val doubleTapCard = card("""{"entity": "switch.rf", "tap_action": {"action": "toggle"}, "double_tap_action": {"action": "more-info"}}""")
        calls.clear()
        opened.clear()
        val dtRow = all(doubleTapCard).filterIsInstance<EntityRowView>().single()
        val t0 = android.os.SystemClock.uptimeMillis()
        fun tapRow(at: Long) {
            val d = android.view.MotionEvent.obtain(at, at, android.view.MotionEvent.ACTION_DOWN, 20f, 20f, 0)
            val u = android.view.MotionEvent.obtain(at, at + 10, android.view.MotionEvent.ACTION_UP, 20f, 20f, 0)
            dtRow.dispatchTouchEvent(d)
            dtRow.dispatchTouchEvent(u)
            d.recycle()
            u.recycle()
            idle()
        }
        tapRow(t0)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
        tapRow(t0 + 100)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        assertEquals("double tap opened more-info", listOf("switch.rf"), opened)
        assertEquals("double tap suppressed toggle tap_action", emptyList<String>(), calls)
        assertEquals("double tap did not light On button", listOf(plain, plain), colors(doubleTapCard))
    }
}
