/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Application
import android.content.Context
import dev.glassworks.frame.FrameRelease
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.radio.MemoryAllowStore
import dev.glassworks.radio.RadioController
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.RadioPrefs
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** As OldPanelAnswersTest, for an NSPanel Pro 120: its agent looks at the mode every few seconds, and may not run at all. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
class OldNsPanelAnswersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val out = Recording()

    private object Core : SetupChannel.Backend {
        override fun state() = ChannelState(
            ip = "192.0.2.50", online = true,
            ha = ChannelState.Ha(null, "http://homeassistant.local:8123", signedIn = true, signinUrl = "http://192.0.2.50:8099/signin"),
        )
        override fun setHa(url: String) = SetupChannel.Change()
    }

    /** glassworks_radio.sh after zr_give_up: only another mode than the one it gave up on clears that. It has time to look before each request. */
    private fun record(name: String, agentRuns: Boolean, vararg asks: String) {
        val app = RuntimeEnvironment.getApplication()
        val sp = app.getSharedPreferences("old-nspanel", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val prefs = RadioPrefs(sp).apply { mode = RadioMode.ZIGBEE_TCP.id; setupDone = true }
        val told = CopyOnWriteArrayList<String>()
        val props = java.util.concurrent.ConcurrentHashMap(mapOf(FrameRelease.ID_PROP to NsPanelFrame.ID, NsPanelAgent.RADIO_MODE_PROP to "zigbee_tcp"))
        if (agentRuns) props += mapOf(NsPanelAgent.SERVICE to "running", NsPanelAgent.VERSION to "3", NsPanelAgent.RADIO_STATUS to GAVE_UP)
        val agent = NsPanelAgent(
            read = { props[it].orEmpty() }, write = { k, v -> told += "$k=$v"; props[k] = v },
            bluetoothFile = File(tmp.root, "bt"), bundleState = File(tmp.root, "bundle"), ownerUid = { 0 },
        )
        var seen = "zigbee_tcp"
        var runs = agentRuns
        val loop = thread(isDaemon = true) {
            while (runs) {
                Thread.sleep(700)
                val m = props[NsPanelAgent.RADIO_MODE_PROP] ?: "off"
                if (m != seen) { seen = m; props[NsPanelAgent.RADIO_STATUS] = if (m == "off") "ok off" else "ok $m: EZSP on tcp:6638" }
            }
        }
        val modes = { NsPanelFrame.radioModes(agent.version()) }
        val radio = RadioDefinition.app(prefs, { true }, agent, { "192.0.2.50" }, modes) { "http://homeassistant.local:8123" }
        radio.running.controller = RadioController(
            agent = agent, load = { prefs.mode }, store = { prefs.mode = it }, inline = true, log = {}, panelIp = { "192.0.2.50" },
            filesDir = tmp.newFolder(), allow = MemoryAllowStore(), supportedModes = modes,
        ).also { it.start() }
        val panes = PanesStep(listOf(SetupPane(radio.setupChoice!!, radio.setupSteps, "radio")))
        out.panel(name, SetupChannel(Core, radio.setupSteps, panes = panes), asks.toList(), told, before = { Thread.sleep(1_500) }) { prefs.mode }
        runs = false
        loop.join()
    }

    @Test fun record() {
        fun mode(m: String) = """{"op":"set_radio","mode":"$m"}"""
        record("zigbee_tcp, no agent: Not now", agentRuns = false, STATE, """{"op":"radio.answer"}""", STATE)
        record("zigbee_tcp given up: the same again", agentRuns = true, STATE, mode("zigbee_tcp"))
        record("zigbee_tcp given up: Try again", agentRuns = true, STATE, mode("off"), mode("off"), mode("zigbee_tcp"))
        record("zigbee_tcp given up: Turn off", agentRuns = true, STATE, mode("off"), mode("off"))
        out.write()
    }

    private companion object {
        const val GAVE_UP = "error zigbee_tcp: SONOFF's Zigbee stack keeps restarting; stock Zigbee restored"
        const val STATE = """{"op":"state"}"""
    }
}
