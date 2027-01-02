/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.platform.AppBuild
import dev.glassworks.radio.RadioController
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.TestInit
import dev.glassworks.radio.TestReadout
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.runningRadio
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.frame.S1Agent
import dev.glassworks.s1.radio.RadioHelper
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Writes down what this release's S1 answers Kiln, and what its radio is told for it ([Recording] says how to run it). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OldPanelAnswersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val out = Recording()
    private val app get() = RuntimeEnvironment.getApplication()

    private class Core(val prefs: KioskPrefs) : SetupChannel.Backend {
        override fun state() = ChannelState(
            ip = "192.0.2.10", online = true,
            ha = ChannelState.Ha(null, "http://homeassistant.local:8123", signedIn = true, signinUrl = "http://192.0.2.10:8099/signin"),
        )
        override fun setHa(url: String) = SetupChannel.Change()
    }

    private fun status(m: RadioMode) = when (m) {
        RadioMode.OFF -> "ok off: Aqara radio services stopped, radio idle"
        RadioMode.ZIGBEE_TCP -> "ok zigbee_tcp: listening on :6638 (clients from 192.0.2.20)"
        RadioMode.THREAD -> "ok thread: otbr-agent running"
        else -> "ok ${m.id}: running"
    }

    /** One panel: its stored role, what its helper says, and which roles [fail] when asked for. */
    private fun record(name: String, stored: RadioMode?, helperStatus: String, answered: Boolean?, offered: Set<RadioMode>? = null,
        cardOpen: Boolean = false, hasRadio: Boolean = true, mayChange: Boolean = true, fail: RadioMode? = null, asks: (List<String>) -> List<String>) {
        app.getSharedPreferences("kiosk", 0).edit().clear().commit()
        app.getSharedPreferences("panes", 0).edit().clear().commit()
        val prefs = KioskPrefs(app)
        val panePrefs = PanePrefs(app)
        val init = TestInit(helper = true).apply {
            props[RadioHelper.PROP_MODE] = (stored ?: RadioMode.OFF).id
            props[RadioHelper.PROP_STATUS] = helperStatus
        }
        val told = ArrayList<String>()
        val props = object : dev.glassworks.radio.SysProps by init {
            override fun set(name: String, value: String) {
                told += "$name=$value"
                init.set(name, value)
                // The helper does as it's told.
                if (name == RadioHelper.PROP_MODE) init.props[RadioHelper.PROP_STATUS] = RadioMode.fromId(value)?.let { if (it == fail) "error ${it.id}: cpcd socket missing" else status(it) } ?: ""
            }
        }
        val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val defs = runtime.paneDefinitions(app)
        stored?.let { panePrefs.radio.mode = it.id }
        answered?.let { panePrefs.radio.setupDone = it }
        val c = RadioController(
            S1Agent(props), load = { panePrefs.radio.mode }, store = { panePrefs.radio.mode = it }, inline = true, log = {}, filesDir = tmp.newFolder(),
            supportedModes = { offered ?: RadioMode.entries.toSet() },
        ).also { it.start() }
        runtime.runningRadio(app).controller = c
        val radio = defs.filterIsInstance<RadioDefinition>().single()
        radio.followUpOpen = cardOpen
        val cards = runtime.panesStep(app).panes.filter { hasRadio || it.id != "radio" }
        val channel = SetupChannel(Core(prefs), if (hasRadio) defs.flatMap { it.setupSteps } else emptyList(), mayChange = { mayChange }, panes = PanesStep(cards))
        told.clear(); init.restarts.clear()
        out.panel(name, channel, asks(cards.map { it.id }), told) { panePrefs.radio.mode }
    }

    @Test fun record() {
        val state = """{"op":"state"}"""
        val answer = """{"op":"radio.answer"}"""
        fun change(on: String = "", off: String = "") = """{"op":"panes.change","on":"$on","off":"$off"}"""
        fun set(ids: List<String>) = """{"op":"panes.set","on":"${ids.joinToString(",")}"}"""
        fun mode(m: RadioMode) = """{"op":"set_radio","mode":"${m.id}"}"""
        val notNow: (List<String>) -> List<String> = { listOf(state, answer, state) }
        fun panes(off: String = "", then: List<String> = emptyList()): (List<String>) -> List<String> =
            { ids -> listOf(state, change(off = off), state, set(ids - off)) + then }
        val open = listOf(answer, state)
        record("fresh: Not now", null, status(RadioMode.OFF), null) { listOf("""{"op":"state","firstDashboard":0}""") + notNow(it) }
        record("fresh: Panes", null, status(RadioMode.OFF), null, asks = panes(then = open))
        record("fresh: Zigbee", null, status(RadioMode.OFF), null) { listOf(state, mode(RadioMode.ZIGBEE_TCP)) }
        for (m in RadioMode.entries.filter { it != RadioMode.OFF }) {
            val waits = setOf(RadioMode.OFF)
            record("${m.id}: Not now", m, status(m), true, asks = notNow)
            record("${m.id}: Panes", m, status(m), true, asks = panes())
            record("${m.id}: Panes, music off", m, status(m), true, asks = panes("sendspin"))
            record("${m.id}: Panes, radio off", m, status(m), true, asks = panes("radio"))
            record("${m.id} with its card open: Not now", m, status(m), true, cardOpen = true, asks = notNow)
            record("${m.id} failed: Not now", m, "error ${m.id}: cpcd socket missing", true, asks = notNow)
            record("${m.id} failed: Try again", m, "error ${m.id}: cpcd socket missing", true) { listOf(state, mode(m)) }
            record("${m.id} waiting: Not now", m, status(RadioMode.OFF), true, offered = waits, asks = notNow)
            record("${m.id} waiting: Panes", m, status(RadioMode.OFF), true, offered = waits, asks = panes(then = open))
            record("${m.id} waiting with its card open: Not now", m, status(RadioMode.OFF), true, offered = waits, cardOpen = true, asks = notNow)
            record("${m.id} waiting with its card open: Off", m, status(RadioMode.OFF), true, offered = waits, cardOpen = true) { listOf(state, mode(RadioMode.OFF)) }
        }
        val (works, fails) = RadioMode.THREAD_ROUTER to RadioMode.ZIGBEE_TCP
        for ((name, then) in listOf("Turn off" to RadioMode.OFF, "the first again" to works)) {
            record("${works.id}, then ${fails.id} fails: $name", works, status(works), true, fail = fails) { listOf(state, mode(fails), state, mode(then)) }
        }
        record("no radio: Panes", null, "", null, hasRadio = false, asks = panes())
        record("thread_router, not paired: Not now", RadioMode.THREAD_ROUTER, status(RadioMode.THREAD_ROUTER), true, mayChange = false) { listOf(state, answer) }
        record("thread_router, not paired: Panes", RadioMode.THREAD_ROUTER, status(RadioMode.THREAD_ROUTER), true, mayChange = false) { listOf(state, change()) }
        out.write()
    }
}
