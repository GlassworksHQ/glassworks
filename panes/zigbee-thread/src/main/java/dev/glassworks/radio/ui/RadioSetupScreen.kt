/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.radio.radioText
import dev.glassworks.auth.ThreadKnown
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import java.util.concurrent.atomic.AtomicReference

/**
 * The radio's step after Panes in setup (#63 round 2): what it should do ([RadioAnswers]), applied with
 * Continue through the same request as the installer's `radio.set_mode`; then, unless it's left off, the mode's
 * follow-up card, the one Settings → Radio shows, with what to do in Home Assistant. A Thread router can join Home Assistant's Thread
 * network from that card here: setup signed in before Panes. Main thread. Public for tests.
 */
class RadioSetupScreen(
    private val context: Context,
    private val host: SetupHost,
    private val def: RadioDefinition,
) : SetupScreen {

    private enum class Phase { CHOOSE, APPLYING, FOLLOW_UP }

    private val main = Handler(Looper.getMainLooper())
    private var phase = Phase.CHOOSE
    private var problem: String? = null
    private var language = radioText.language()

    private val picker = RadioChoiceTiles(context) { a -> touched = true; host.picked(a.mode != RadioMode.OFF); host.redraw() }

    /** Somebody picked an answer: what's learned about Home Assistant's network no longer changes it. */
    private var touched = false

    private val active: Boolean get() = (context as? android.app.Activity)?.let { !it.isDestroyed && !it.isFinishing } != false

    /** The follow-up card. In a preview every request is inert: nothing reaches the radio or Home Assistant. */
    val section = RadioSectionView(context, def.supportedModes).apply {
        onRun = { r, done -> if (host.preview) done(PREVIEW_INERT) else def.run(r, SOURCE, done) { host.redraw() } }
        onDataset = { hex -> if (host.preview) PREVIEW_INERT else def.setDataset(hex) }
        // No onAsk: setup has no dialog layer, so the controls that ask first (the Zigbee stack, Leave)
        // are hidden here; they're in Settings → Radio.
    }
    private val followUp = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(section.panel, LinearLayout.LayoutParams(-1, -2)) }

    override fun bind(card: SetupCard, entered: Boolean) {
        def.learnThread(entered) { if (active) host.redraw() }
        val network = def.threadKnown ?: ThreadKnown.UNKNOWN
        val now = def.readout.mode()
        val offered = RadioAnswers.offered(def.supportedModes, network, now)
        val recommended = RadioAnswers.recommended(offered, network)
        if (entered && phase != Phase.APPLYING) {
            touched = false
            phase = if (def.followUpOpen) Phase.FOLLOW_UP else Phase.CHOOSE
            problem = null
        }
        // The answer in effect, or on a fresh panel the recommended one, until somebody picks. The answer lies on what's
        // offered: a frame may offer more once its agent runs.
        if (phase == Phase.CHOOSE && (!touched || picker.chosen !in offered)) {
            val was = picker.chosen
            picker.chosen = if (now != RadioMode.OFF) RadioAnswers.of(now).takeIf { it in offered } ?: recommended else if (def.step.done()) RadioAnswers.Answer.OFF else recommended
            if (entered || was != picker.chosen) host.picked(picker.chosen.mode != RadioMode.OFF)
        }
        picker.offer(offered, recommended)
        when (phase) {
            Phase.CHOOSE, Phase.APPLYING -> {
                card.title(radioText("radio.setup.title"))
                card.body(radioText("radio.setup.body"))
                card.content(picker)
                card.tightButtons()
                picker.isEnabled = phase == Phase.CHOOSE
                when {
                    problem != null && phase == Phase.CHOOSE -> card.status(problem, SetupCard.Tone.ROSE)
                    else -> card.status(null)
                }
                val go = when {
                    phase == Phase.APPLYING -> if (picker.chosen == RadioAnswers.Answer.JOIN) radioText("radio.setup.joining") else radioText("radio.setup.starting")
                    problem != null -> radioText("radio.setup.again")
                    else -> radioText("radio.continue")
                }
                card.primary(go, enabled = phase == Phase.CHOOSE) { apply() }
                if (problem != null && phase == Phase.CHOOSE) card.secondary(radioText("radio.setup.off")) { touched = true; picker.chosen = RadioAnswers.Answer.OFF; apply() }
                if (phase == Phase.CHOOSE) card.more(radioText("radio.setup.more"), names())
            }
            Phase.FOLLOW_UP -> {
                val facts = def.readout.facts()
                val mode = facts?.mode ?: now
                val name = if (mode == RadioMode.OFF) radioText("radio.group") else RadioStep.shortName(mode)
                card.title(when (facts?.let(RadioFollowUp::health)) {
                    RadioFollowUp.Health.ERROR -> radioText("radio.setup.failure", "mode" to name)
                    RadioFollowUp.Health.STARTING -> name
                    else -> if (mode == RadioMode.OFF) radioText("radio.onTitle") else radioText("radio.active", "mode" to name)
                })
                card.body(null)
                facts?.let { f -> section.bind(f); joinOnce(f) }
                card.content(followUp)
                section.toCopy?.let { card.inSight(it, spare = section.header, sign = section.sign) }
                card.tightButtons()
                card.primary(radioText("radio.continue")) { if (phase == Phase.FOLLOW_UP) finish(host.preview) }
                card.secondary(radioText("radio.change")) {
                    phase = Phase.CHOOSE
                    // Live only: the step stays until a mode is applied and its card closed. A preview's
                    // tap must not end the live step (verifier 6d0f2cd7).
                    if (!host.preview) { def.answering = true; def.followUpOpen = false }
                    host.redraw()
                }
            }
        }
    }

    /**
     * "Join the network you have" was the answer, so nobody has to ask for it again: the card's own "Get it from Home
     * Assistant" is pressed for them, once. Only when the radio has said that it has no network: one it has is never
     * replaced by itself, and while nobody knows yet, nothing happens. The button is there for whoever wants it.
     */
    private fun joinOnce(f: RadioFollowUp.Facts) {
        if (def.joinDue == null || host.preview || !def.followUpOpen) return
        if (def.joinDue != def.choice || f.threadStored == true) { def.joinDue = null; return }
        if (f.mode != RadioMode.THREAD_ROUTER || f.threadStored != false) return
        if (RadioFollowUp.Action.THREAD_JOIN_HA !in RadioFollowUp.card(f, RadioFollowUp.Place.SETUP).actions) return
        if (def.readout.controller() == null) return
        def.joinDue = null
        def.startThreadJoin(SOURCE, automatic = true)
        main.postDelayed({ if (active) host.redraw() }, 400)
    }

    /** What the answers are called elsewhere, with the two that only Settings has. */
    private fun names(): List<Pair<String, String>> = listOf(RadioMode.THREAD_ROUTER, RadioMode.ZIGBEE_TCP, RadioMode.ZIGBEE_ROUTER, RadioMode.THREAD)
        .filter { it in def.supportedModes }
        .map { m ->
            when (m) {
                RadioMode.THREAD_ROUTER -> radioText("radio.setup.join") to radioText("radio.setup.more.join")
                RadioMode.ZIGBEE_TCP -> radioText("radio.setup.new") to radioText("radio.setup.more.new")
                RadioMode.THREAD -> RadioStep.shortName(m) to radioText("radio.setup.more.border")
                else -> RadioStep.shortName(m) to radioText("radio.setup.more.repeater")
            }
        }

    override fun tick(current: Boolean) {
        def.learnThread(entered = false) { if (active) host.redraw() }
        if (current && language != radioText.language()) {
            language = radioText.language()
            host.redraw()
        }
        if (current && phase == Phase.FOLLOW_UP) {
            if (!host.preview) def.readout.controller()?.refreshSoon() // a preview doesn't poll the helper
            host.redraw()
        }
    }

    /** Continue on the mode: off the main thread, within [BUDGET_MS] (the helper can take a while). */
    private fun apply() {
        // A second tap can already be queued when the button is disabled.
        if (phase != Phase.CHOOSE) return
        val mode = picker.chosen.mode
        if (host.preview) { if (mode == RadioMode.OFF) host.next() else { phase = Phase.FOLLOW_UP; host.redraw() }; return }
        def.answering = true // held from here until the follow-up's Continue, also through a failure
        phase = Phase.APPLYING
        problem = null
        host.redraw()
        val result = AtomicReference<String?>()
        val worker = Thread({ result.set(def.setFromSetup(mode)) }, "s1-setup-radio").apply { isDaemon = true; start() }
        val started = System.currentTimeMillis()
        fun check() {
            if (worker.isAlive && System.currentTimeMillis() - started < BUDGET_MS) {
                main.postDelayed(::check, 250)
                return
            }
            // The answer belongs to setup even if this activity was replaced while waiting.
            problem = if (worker.isAlive) DIDNT_ANSWER else result.get()
            when {
                problem != null -> { touched = true; phase = Phase.CHOOSE }
                mode == RadioMode.OFF -> return finish(preview = false)
                else -> {
                    def.joinDue = def.choice.takeIf { mode == RadioMode.THREAD_ROUTER }
                    def.followUpOpen = true
                    phase = Phase.FOLLOW_UP
                }
            }
            if (active) host.redraw()
        }
        main.postDelayed(::check, 250)
    }

    /** Off or Continue on the follow-up answers the step even if the old window is gone. */
    private fun finish(preview: Boolean) {
        if (!preview) { def.answering = false; def.followUpOpen = false }
        phase = Phase.CHOOSE
        if (active) host.next()
    }

    /** For the mock-ups: a phase without the radio. */
    internal fun preview(followUp: Boolean, problem: String? = null) {
        phase = if (followUp) Phase.FOLLOW_UP else Phase.CHOOSE
        this.problem = problem
    }

    companion object {
        /** Who asks, for the log. */
        private const val SOURCE = "setup screen"

        /** RadioDefinition.setMode waits up to 25 s for the controller; past this, setup says so. */
        const val BUDGET_MS = 30_000L
        val DIDNT_ANSWER: String get() = radioText("radio.timeout")
        val PREVIEW_INERT: String get() = radioText("radio.preview")
    }
}
