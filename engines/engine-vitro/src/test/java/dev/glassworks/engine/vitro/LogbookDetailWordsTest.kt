/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookChain
import dev.glassworks.engine.vitro.cards.LogbookChainResolver
import dev.glassworks.engine.vitro.cards.LogbookDetailWords
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookQuery
import dev.glassworks.engine.vitro.cards.LogbookTraces
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the logbook's detail says ([LogbookDetailWords]), next to HA's `dialog-logbook-detail.ts` and `ha-logbook-chain.ts`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogbookDetailWordsTest {
    private val states = HashMap<String, EntityState>()
    private val alice = HaLogbook.Users(mapOf("user_1" to "Alice"), emptySet(), emptyMap())
    private val traces = LogbookTraces.parse(JSONObject().put("ctx", JSONObject().put("domain", "automation").put("item_id", "17").put("run_id", "r1")))

    @After fun tearDown() = HaDisplay.reset()

    private fun has(id: String, name: String, vararg more: Pair<String, Any?>) {
        states[id] = EntityState(id, "off", mapOf("friendly_name" to name, *more))
    }

    private fun words(e: LogbookEntry, logged: Boolean = false) = LogbookDetailWords(e, states::get, { d, s -> "$d/$s" }, logged)

    private fun chain(e: LogbookEntry, users: HaLogbook.Users = HaLogbook.Users.NONE, rows: (LogbookQuery) -> List<LogbookEntry> = { emptyList() }): LogbookChain {
        lateinit var out: LogbookChain
        LogbookChainResolver(users, states::get) { q, then -> then(rows(q)) }.resolve(e) { out = it }
        return out
    }

    private val run = LogbookEntry("automation.wake_up", "Wake up", null, null, 10.0, domain = "automation", source = "state of binary_sensor.motion", contextId = "ctx")
    private val light = LogbookEntry("light.ceiling", null, null, "on", 11.0, contextEventType = "automation_triggered", contextName = "Wake up", contextEntityId = "automation.wake_up", contextId = "ctx")

    @Test
    fun aChangeSaysWhatItWasAndWhatItBecame() {
        has("light.ceiling", "Ceiling")
        val f = words(light).facts("off")
        assertEquals(listOf("Ceiling", "light.ceiling", "Off", "On", null), listOf(f.name, f.entityId, f.before, f.state, f.event))
        assertNull("not known", words(light).facts(null).before)
        assertNull("the same state again", words(light).facts("on").before)
    }

    @Test
    fun anEntityHomeAssistantDoesNotHaveIsSaidAsItCame() {
        val f = words(light.copy(name = "Old lamp")).facts("off")
        assertEquals(listOf("Old lamp", null, "off", "on"), listOf(f.name, f.entityId, f.before, f.state))
        assertEquals("light.ceiling", words(light).facts(null).name)
    }

    /** An entry written with `logbook.log` for an entity: from 2027.1 it's called what it was logged as. */
    @Test
    fun aLoggedEntryKeepsItsNameFromJanuary() {
        has("light.ceiling", "Ceiling")
        has("automation.wake_up", "Wake up")
        fun name(e: LogbookEntry, logged: Boolean) = words(e, logged).facts(null).name
        val note = LogbookEntry("light.ceiling", "Party lights", "are on", null, 5.0, domain = "homekit")
        assertEquals("Ceiling" to "Party lights", name(note, false) to name(note, true))
        assertEquals("no name of its own", "Ceiling", name(note.copy(name = ""), true))
        assertEquals("a change is the entity's", "Ceiling", name(light.copy(name = "Lamp"), true))
        // Core writes a run's row with the automation's name of then.
        assertEquals("Wake up", name(run.copy(name = "Old alias", message = "triggered by state of binary_sensor.motion"), true))
        assertEquals("Old alias", name(run.copy(name = "Old alias", message = "skipped"), true))
        // An entity Home Assistant doesn't have has the entry's name either way.
        for (logged in listOf(false, true)) assertEquals("Party lights", name(note.copy(entityId = "light.gone"), logged))
    }

    @Test
    fun whatIsNoChangeIsAnEvent() {
        has("automation.wake_up", "Wake up")
        val f = words(run).facts(null)
        assertNull(f.state)
        assertEquals(HaText.ui("ui.components.logbook.automation_triggered"), f.event)
        val note = words(LogbookEntry(null, "Backup", "finished", null, 5.0, domain = "backup")).facts(null)
        assertEquals(listOf("Backup", null, "finished"), listOf(note.name, note.entityId, note.event))
    }

    @Test
    fun theStepsRunFromTheTriggerToTheEntry() {
        has("light.ceiling", "Ceiling"); has("automation.wake_up", "Wake up"); has("binary_sensor.motion", "Motion", "device_class" to "motion")
        val trigger = LogbookEntry("binary_sensor.motion", null, null, "on", 9.8)
        val steps = words(light).steps(chain(light) { if (it.contextId == "ctx") listOf(run, light) else listOf(trigger) }, traces)
        assertEquals(listOf("Motion", "Wake up", "Ceiling"), steps.map { it.name })
        assertEquals(listOf(9.8, 10.0, 11.0), steps.map { it.whenSec })
        assertEquals("the state in the entity's words", "Detected", steps[0].state)
        assertEquals("on", steps[0].historic!!.state)
        assertEquals(listOf(false, true, false), steps.map { it.run })
        assertEquals(listOf(null, "/config/automation/trace/17?run_id=r1", null), steps.map { it.trace })
        assertEquals(listOf("binary_sensor.motion", "automation.wake_up", "light.ceiling"), steps.map { it.entityId })
    }

    @Test
    fun aPersonsStepSaysTheActionTheyUsed() {
        has("light.ceiling", "Ceiling")
        val direct = LogbookEntry("light.ceiling", null, null, "on", 5.0, contextUserId = "user_1", contextEventType = "call_service", contextDomain = "light", contextService = "turn_on")
        val step = words(direct).steps(chain(direct, alice), LogbookTraces.NONE).first()
        assertEquals("Alice", step.name)
        assertEquals(HaText.ui("ui.dialogs.logbook_detail.action_used", "name" to "light/turn_on"), step.secondary)
        assertNull("a person has no state and no time", step.state ?: step.whenSec)
        assertNull("nor an entity to open", step.entityId)
    }

    @Test
    fun aRunWithoutItsRowStandsForItselfWithWhatSetItOff() {
        has("light.ceiling", "Ceiling")
        val e = light.copy(contextSource = "time pattern")
        val steps = words(e).steps(chain(e), traces)
        assertEquals(listOf("Wake up", "Ceiling"), steps.map { it.name })
        assertEquals(HaText.ui("ui.components.logbook.time_pattern"), steps[0].secondary)
        assertTrue(steps[0].run)
        assertEquals("/config/automation/trace/17?run_id=r1", steps[0].trace)
        assertEquals(HaText.ui("ui.components.logbook.automation_triggered"), words(light).steps(chain(light), traces)[0].secondary)
        assertNull("an automation Home Assistant doesn't have opens nothing", steps[0].entityId)
    }

    @Test
    fun aTriggerIsSaidInTheUsersLanguageWithItsEntityAsItIs() {
        assertEquals(HaText.ui("ui.components.logbook.state_of") + " light.desk", LogbookDetailWords.triggerSource("state of light.desk"))
        assertEquals("before time alone", HaText.ui("ui.components.logbook.time_pattern"), LogbookDetailWords.triggerSource("time pattern"))
        assertEquals(HaText.ui("ui.components.logbook.homeassistant_starting"), LogbookDetailWords.triggerSource("Home Assistant starting"))
        assertEquals("a phrase core hasn't sent before", "mqtt topic a/b", LogbookDetailWords.triggerSource("mqtt topic a/b"))
    }

    @Test
    fun anEntryNothingIsKnownToHaveCausedHasNoSteps() {
        val e = LogbookEntry("light.ceiling", null, null, "on", 5.0)
        assertEquals(0, words(e).steps(chain(e), LogbookTraces.NONE).size)
    }
}
