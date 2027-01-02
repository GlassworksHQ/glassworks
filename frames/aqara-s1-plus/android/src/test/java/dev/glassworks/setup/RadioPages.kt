/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.view.ViewGroup
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.i18n.Language
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ThreadRouterState
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.radio.ui.RadioSetupScreen
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import org.robolectric.RuntimeEnvironment

/** Setup's radio pages, for its tests and pictures: the only ones with devices around the stack. Made-up addresses. */
internal object RadioPages {
    /** What the page is about: the question, then each way the radio can be doing. */
    enum class Page(val mode: RadioMode, val status: String = "ok on", val thread: ThreadRouterState? = null) {
        QUESTION(RadioMode.OFF),
        STARTING(RadioMode.THREAD_ROUTER, "applying Thread router (repeater): waiting for otbr-agent"),
        ZIGBEE(RadioMode.ZIGBEE_TCP),
        BORDER(RadioMode.THREAD),
        JOINING(RadioMode.THREAD_ROUTER, thread = ThreadRouterState(dataset = true, role = "detached", network = "Example-Thread")),
        JOINED(RadioMode.THREAD_ROUTER, thread = ThreadRouterState(dataset = true, role = "router", network = "Example-Thread")),
        ERROR(RadioMode.ZIGBEE_TCP, "error Zigbee coordinator (TCP): cpcd socket missing"),
    }

    class Screen(val w: Int, val h: Int, val dpi: Int) {
        override fun toString() = "$w x $h px at $dpi dpi"
        val dp get() = w * 160 / dpi to h * 160 / dpi
        /** The picture is over the words, not beside them. */
        val over get() = w < h * 1.2f
    }

    /** Every panel there is, and phones and tablets. */
    val SCREENS = listOf(
        Screen(480, 480, 160), Screen(480, 408, 160), Screen(750, 1334, 240), Screen(750, 1334, 250), Screen(1440, 720, 240),
        Screen(720, 720, 240), Screen(720, 1280, 160), Screen(720, 1280, 240), Screen(720, 1280, 320), Screen(1280, 800, 160), Screen(800, 1280, 160), Screen(1024, 600, 160),
        Screen(1080, 1920, 160), Screen(1080, 1920, 320), Screen(1080, 1920, 480), Screen(1920, 1080, 160), Screen(720, 1600, 320), Screen(1600, 720, 320),
    )

    private const val HA = "http://homeassistant.local:8123"

    fun facts(page: Page, ip: String) = RadioFollowUp.Facts(page.mode, page.status, HelperFacts(true, 4), ZigbeeStack.AQARA, page.thread?.dataset, page.thread, HA, ip)

    /** Draws the radio's page on [s] as it is now. */
    fun draw(s: SetupOverlay, on: Screen, step: String = "radio") {
        val done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.HA)
        s.render(SetupOverlay.Model(step, if (step == "radio") done + SetupFlow.PANES else done,
            WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi"), HA, "mdns", "192.0.2.10", true))
        Mockup.idle()
        Mockup.layout(s, on.w, on.h)
    }

    /**
     * [first]: it's what setup shows as the app starts, before it knows the screen. Else the page before it was there.
     * [letters] is the size of the letters as Android has it, and [readout] what a test may change afterward.
     */
    fun show(on: Screen, language: String, page: Page, ip: String = "192.0.2.10", first: Boolean = false, letters: Float = 1f,
             timeout: Boolean = false, known: dev.glassworks.auth.ThreadKnown = dev.glassworks.auth.ThreadKnown.THERE, readout: FixedReadout = if (page == Page.QUESTION) FixedReadout(null, mode = RadioMode.OFF, haBase = HA, panelIp = ip) else FixedReadout(facts(page, ip))): SetupOverlay {
        val (wide, high) = on.dp
        RuntimeEnvironment.setQualifiers("w${wide}dp-h${high}dp-${if (on.w > on.h) "land" else "port"}-${on.dpi}dpi")
        RuntimeEnvironment.setFontScale(letters)
        Language.setProfile(language)
        val a = Mockup.activity()
        val radio = radioDefinition(a, readout, known).apply { followUpOpen = page != Page.QUESTION }
        // A timeout keeps the question open. Show it without waiting for the radio thread.
        val step = if (!timeout) radio.step else object : SetupStep by radio.step {
            override fun screen(context: Context, host: SetupHost): SetupScreen {
                val question = radio.step.screen(context, host)
                return object : SetupScreen by question {
                    override fun bind(card: SetupCard, entered: Boolean) {
                        question.bind(card, entered)
                        card.status(RadioSetupScreen.DIDNT_ANSWER, SetupCard.Tone.ROSE)
                    }
                }
            }
        }
        val s = SetupOverlay(a, TestFrames.s1(), listOf(SetupPane(radio.setupChoice, listOf(step))))
        a.setContentView(s, ViewGroup.LayoutParams(-1, -1))
        SetupEyes.stage(s).inPlace = true
        if (!first) draw(s, on, SetupFlow.PANES)
        draw(s, on)
        return s
    }
}
