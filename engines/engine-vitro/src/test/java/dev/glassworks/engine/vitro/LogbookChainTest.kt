/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.LogbookChain
import dev.glassworks.engine.vitro.cards.LogbookChainResolver
import dev.glassworks.engine.vitro.cards.LogbookEntry
import dev.glassworks.engine.vitro.cards.LogbookQuery
import dev.glassworks.engine.vitro.data.EntityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What led to a logbook entry ([LogbookChainResolver]). The first nine are the cases of HA's own
 * `logbook-chain-resolver.test.ts` (frontend 20261125.5), the rest what `ha-logbook-chain` shows and what its cases leave out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogbookChainTest {
    private val alice = HaLogbook.Users(mapOf("user_1" to "Alice"), emptySet(), emptyMap())
    private val asked = ArrayList<LogbookQuery>()

    private fun state(id: String, at: Double, state: String = "on") = LogbookEntry(id, null, null, state, at)

    private fun run(at: Double, context: String, source: String? = "state of binary_sensor.motion", id: String = "automation.wake_up") =
        LogbookEntry(id, "Wake up", null, null, at, domain = id.substringBefore('.'), source = source, contextId = context)

    private fun effect(at: Double) = LogbookEntry(
        "light.ceiling", "Ceiling light", null, "on", at, contextEventType = "automation_triggered", contextName = "Wake up",
        contextEntityId = "automation.wake_up",
    )

    private fun resolve(
        entry: LogbookEntry, users: HaLogbook.Users = HaLogbook.Users.NONE, store: (String) -> EntityState? = { null },
        rows: (LogbookQuery) -> List<LogbookEntry> = { emptyList() },
    ): LogbookChain {
        val done = ArrayList<LogbookChain>()
        LogbookChainResolver(users, store) { query, then ->
            asked += query
            then(rows(query))
        }.resolve(entry) { done += it }
        return done.single()
    }

    @Test
    fun anEntryWithAContextIsAskedForByIt() {
        val run = run(10.0, "ctx_run")
        val effect = effect(11.0).copy(contextId = "ctx_run")
        val chain = resolve(effect) {
            when {
                it.contextId == "ctx_run" -> listOf(run, effect)
                it.entityId == "binary_sensor.motion" -> listOf(state("binary_sensor.motion", 9.8))
                else -> emptyList()
            }
        }
        assertEquals("one for the context, one for the trigger", listOf("ctx_run", null), asked.map { it.contextId })
        assertSame(run, chain.runRow)
        assertEquals(listOf(run, effect), chain.rows)
        assertEquals("state" to "binary_sensor.motion", chain.origins.single().let { it.type to it.entityId })
        assertNull(chain.syntheticRun)
        assertEquals(9.8, chain.triggerRow!!.whenSec, 0.0)
    }

    @Test
    fun theRunIsFoundThroughTheAutomationTheEffectNames() {
        val effect = effect(11.0)
        val other = run(10.9, "ctx_other")
        val good = run(10.0, "ctx_good")
        val chain = resolve(effect) {
            when {
                it.entityId == "automation.wake_up" -> listOf(good, other)
                // The closest run hasn't got the entry.
                it.contextId == "ctx_other" -> listOf(other, state("light.desk", 11.0))
                it.contextId == "ctx_good" -> listOf(good, effect)
                else -> emptyList()
            }
        }
        assertEquals("automation.wake_up", asked[0].entityId)
        assertEquals(listOf("ctx_other", "ctx_good"), asked.subList(1, 3).map { it.contextId })
        assertEquals("ctx_good", chain.runRow!!.contextId)
        assertEquals(listOf(good, effect), chain.rows)
    }

    @Test
    fun aRunThatCannotBeFoundIsTheOneTheEntryNames() {
        val effect = effect(11.0)
        val chain = resolve(effect) { if (it.entityId == "automation.wake_up") listOf(run(10.0, "ctx_unrelated")) else emptyList() }
        assertNull(chain.runRow)
        assertEquals(listOf(effect), chain.rows)
        assertEquals("automation" to "Wake up", chain.syntheticRun!!.let { it.type to it.name })
        assertTrue(chain.origins.isEmpty())
    }

    @Test
    fun whatAPersonDidIsCausedByThemAndNothingIsAsked() {
        val direct = state("light.ceiling", 5.0).copy(contextUserId = "user_1", contextEventType = "call_service", contextDomain = "light")
        val chain = resolve(direct, alice)
        assertTrue(asked.isEmpty())
        assertEquals(listOf(direct), chain.rows)
        assertEquals("user" to "Alice", chain.origins.single().let { it.type to it.name })
        assertNull(chain.syntheticRun)
    }

    @Test
    fun theTriggerIsTheLastStateBeforeTheRunEvenMinutesEarlier() {
        val effect = effect(601.0).copy(contextId = "ctx_run")
        val chain = resolve(effect) {
            when {
                it.contextId == "ctx_run" -> listOf(run(600.0, "ctx_run"), effect)
                it.entityId == "binary_sensor.motion" ->
                    listOf(state(it.entityId!!, 100.0), state(it.entityId!!, 480.0, "off"), state(it.entityId!!, 640.0))
                else -> emptyList()
            }
        }
        assertEquals(480.0 to "off", chain.triggerRow!!.let { it.whenSec to it.state })
    }

    @Test
    fun theFeedsCopyOfARunReplacesTheFetchedOne() {
        val fetched = run(10.0, "ctx_run", source = null)
        val clicked = fetched.copy(contextUserId = "user_1", contextEventType = "call_service", contextDomain = "automation")
        val effect = effect(11.0).copy(contextId = "ctx_run")
        val chain = resolve(clicked, alice) { if (it.contextId == "ctx_run") listOf(fetched, effect) else emptyList() }
        assertSame(clicked, chain.runRow)
        assertEquals(listOf(clicked, effect), chain.rows)
        assertEquals("user" to "Alice", chain.origins.single().let { it.type to it.name })
    }

    @Test
    fun theIntegrationThatStartedTheRunIsItsOrigin() {
        val fetched = run(20.0, "ctx_run", source = null)
        val clicked = fetched.copy(contextEventType = "call_service", contextDomain = "homekit")
        val chain = resolve(clicked) { if (it.contextId == "ctx_run") listOf(fetched, effect(21.0)) else emptyList() }
        assertSame(clicked, chain.runRow)
        assertEquals("integration" to "homekit", chain.origins.single().let { it.type to it.brandDomain })
    }

    @Test
    fun aRunWithoutItsUserTakesTheEntrys() {
        val fetched = run(10.0, "ctx_run", source = null)
        val effect = effect(11.0).copy(contextId = "ctx_run", contextUserId = "user_1")
        val chain = resolve(effect, alice) { if (it.contextId == "ctx_run") listOf(fetched, effect) else emptyList() }
        assertSame(fetched, chain.runRow)
        assertEquals("user" to "Alice", chain.origins.single().let { it.type to it.name })
    }

    @Test
    fun aRunWithItsUserNamesThemOnce() {
        val fetched = run(10.0, "ctx_run", source = null).copy(contextUserId = "user_1")
        val effect = effect(11.0).copy(contextId = "ctx_run", contextUserId = "user_1")
        val chain = resolve(effect, alice) { if (it.contextId == "ctx_run") listOf(fetched, effect) else emptyList() }
        assertEquals(listOf("user"), chain.origins.map { it.type })
    }

    @Test
    fun theUserStandsOverTheStateThatSetOffTheRun() {
        val effect = effect(11.0).copy(contextId = "ctx_run", contextUserId = "user_1")
        val chain = resolve(effect, alice) { if (it.contextId == "ctx_run") listOf(run(10.0, "ctx_run"), effect) else emptyList() }
        assertEquals(listOf("user", "state"), chain.origins.map { it.type })
        assertNull("the logbook doesn't have the trigger's states", chain.triggerRow)
    }

    @Test
    fun aScriptsEffectIsTheScripts() {
        val effect = effect(11.0).copy(contextEventType = "script_started", contextEntityId = "script.night", contextName = "Night", contextUserId = "user_1")
        val chain = resolve(effect, alice)
        assertEquals("script" to "Night", chain.syntheticRun!!.let { it.type to it.name })
        assertEquals("who started it stays above it", listOf("Alice"), chain.origins.map { it.name })
    }

    @Test
    fun onlyTheThreeLastRunsAreTriedAndNoneAfterTheEntry() {
        val runs = listOf(1.0, 2.0, 3.0, 4.0, 11.0005, 11.5).map { run(it, "ctx_$it") } + run(5.0, "").copy(contextId = null)
        resolve(effect(11.0)) { if (it.entityId == "automation.wake_up") runs else emptyList() }
        assertEquals(listOf(null, "ctx_11.0005", "ctx_4.0", "ctx_3.0"), asked.map { it.contextId })
    }

    @Test
    fun nothingKnownIsSaidSo() {
        assertTrue(resolve(state("light.ceiling", 5.0)).noKnownCause)
        assertFalse(resolve(effect(11.0)).noKnownCause)
        assertFalse("an automation's own row is a chain", resolve(run(10.0, "ctx_run", source = null)).noKnownCause)
    }

    @Test
    fun theChainShowsTheRunsBeforeTheEntryAndNotWhatElseTheyDid() {
        val automation = run(10.0, "ctx")
        val script = run(10.1, "ctx", id = "script.night")
        val desk = state("light.desk", 10.2)
        val first = effect(10.3).copy(contextId = "ctx")
        val later = run(10.4, "ctx", id = "script.after")
        val second = effect(10.5).copy(state = "off")
        val chain = resolve(first) { if (it.contextId == "ctx") listOf(automation, script, desk, first, later, second) else emptyList() }
        assertEquals(listOf(automation, script, first, second), chain.visibleRows(first))
        // One without an entity is told apart by what it says.
        val note = LogbookEntry(null, "Backup", "finished", null, 10.2)
        val noted = resolve(note.copy(contextId = "ctx")) { if (it.contextId == "ctx") listOf(automation, note, note.copy(message = "sent"), later) else emptyList() }
        assertEquals(listOf(automation, note), noted.visibleRows(note))
    }

    @Test
    fun theLogbookIsAskedAsHasPageAsksIt() {
        // 2026-11-12T16:08:00.123Z and a bit: JavaScript's Date drops what's under a millisecond.
        val at = 1_794_499_680.1239
        resolve(effect(at)) { if (it.entityId == "automation.wake_up") listOf(run(at - 1, "ctx")) else emptyList() }
        val (runs, rows) = asked.map { it.request() }
        assertEquals(setOf("type", "start_time", "end_time", "entity_ids"), runs.keys().asSequence().toSet())
        assertEquals("logbook/get_events", runs.getString("type"))
        assertEquals("2026-11-11T16:08:00.123Z", runs.getString("start_time"))
        assertEquals("2026-11-12T16:08:01.123Z", runs.getString("end_time"))
        assertEquals("""["automation.wake_up"]""", runs.getJSONArray("entity_ids").toString())
        assertEquals(setOf("type", "start_time", "context_id"), rows.keys().asSequence().toSet())
        assertEquals("ctx", rows.getString("context_id"))
    }
}
