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

/**
 * The radio's step after Panes in setup (#63 round 2): what it should do ([RadioAnswers]), applied only with
 * Continue through the same request as the installer's `radio.set_mode`; then, unless it's left off, the mode's
 * follow-up card, the one Settings → Radio shows, with what to do in Home Assistant. A Thread router can join Home Assistant's Thread
 * network from that card here: setup signed in before Panes. Main thread. Public for tests.
 */
class RadioSetupScreen(
    private val context: Context,
    private val host: SetupHost,
    private val def: RadioDefinition,
) : SetupScreen {

    private enum class Phase { CHOOSE, APPLYING, FOLLOW_UP, DONE }

    private val main = Handler(Looper.getMainLooper())
    private var phase = Phase.CHOOSE

    /** What went wrong, until something else is picked. It's setup's, as the request was: another screen shows it too. */
    private val problem: String? get() = if (host.preview) null else def.failed?.problem

    /** What the radio was last asked for. */
    private var asked = RadioMode.OFF
    private var language = radioText.language()

    private val picker: RadioChoiceTiles = RadioChoiceTiles(context) { touched = true; if (!host.preview) def.failed = null; host.picked(turnsOn()); host.redraw() }

    /** Somebody picked an answer: what the radio does, or what's learned about Home Assistant's network, no longer changes it. */
    private var touched = false

    private fun turnsOn(): Boolean = picker.pick.choice.let { it != RadioAnswers.Choice.OFF && (it != null || def.role() != RadioMode.OFF) }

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
        val now = def.role()
        if (entered && phase != Phase.APPLYING) {
            touched = false
            phase = if (def.followUpOpen) Phase.FOLLOW_UP else Phase.CHOOSE
        }
        // Android made the activity again meanwhile: this screen goes on with what the last one began, or with how that failed.
        if (!host.preview && phase != Phase.APPLYING) (def.attempt ?: def.failed.takeIf { entered })?.let { a ->
            asked = a.mode
            val mode = a.mode.takeIf { it != RadioMode.OFF } ?: now
            val offers = RadioAnswers.offered(RadioMode.entries.toSet(), ThreadKnown.THERE, mode)
            picker.show(offers, RadioAnswers.of(mode, offers), now)
            host.picked(turnsOn())
            if (a === def.failed) touched = true
            else if (a.mode != RadioMode.OFF && a.over()) show(a)
            else { phase = Phase.APPLYING; watch(a) }
        }
        // What the radio does now, until somebody picks: on a fresh panel that's Not now. What's offered can change
        // meanwhile: a frame may offer more once its agent runs.
        val was = picker.pick
        val own = touched || phase == Phase.APPLYING
        val offers = RadioAnswers.offered(def.supportedModes, network, now, if (own) was else RadioAnswers.Pick())
        picker.show(offers, if (own) RadioAnswers.still(was, offers) else RadioAnswers.of(now, offers), now)
        if (phase == Phase.CHOOSE && (entered || was != picker.pick)) host.picked(turnsOn())
        when (phase) {
            Phase.CHOOSE, Phase.APPLYING, Phase.DONE -> {
                val idle = phase != Phase.APPLYING
                card.title(radioText("radio.setup.title"))
                card.body(radioText("radio.setup.body"))
                card.content(picker)
                card.fillsCard()
                card.tightButtons()
                picker.isEnabled = idle
                when {
                    problem != null && idle -> card.status(problem, SetupCard.Tone.ROSE)
                    else -> card.status(null)
                }
                val go = when {
                    !idle -> when (asked) {
                        RadioMode.OFF -> radioText("radio.turningOff")
                        RadioMode.THREAD_ROUTER -> radioText("radio.setup.joining")
                        else -> radioText("radio.setup.starting")
                    }
                    problem != null -> radioText("radio.setup.again")
                    else -> radioText("radio.continue")
                }
                if (idle && problem == null && RadioAnswers.mode(picker.pick) == null) card.notYet(go)
                else card.primary(go, enabled = idle) { apply() }
                if (problem != null && idle && asked != RadioMode.OFF) card.secondary(radioText("radio.turnOff")) { ask(RadioMode.OFF) }
                if (idle) card.more(radioText("radio.setup.more"), names())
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

    /** What the four ways to use the radio are called elsewhere, in the order the choices have them. */
    private fun names(): List<Pair<String, String>> = listOf(RadioMode.ZIGBEE_ROUTER, RadioMode.THREAD_ROUTER, RadioMode.ZIGBEE_TCP, RadioMode.THREAD)
        .filter { it in def.supportedModes }
        .map { m ->
            RadioStep.shortName(m) to when (m) {
                RadioMode.THREAD_ROUTER -> radioText("radio.setup.more.join")
                RadioMode.ZIGBEE_TCP -> radioText("radio.setup.more.new")
                RadioMode.THREAD -> radioText("radio.setup.more.border")
                else -> radioText("radio.setup.more.repeater")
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

    /** Continue. */
    private fun apply() {
        // A second tap can already be queued when the button is disabled.
        if (phase != Phase.CHOOSE) return
        if (problem != null) return ask(asked)
        val mode = RadioAnswers.mode(picker.pick) ?: return
        if (host.preview && mode != RadioMode.OFF) { phase = Phase.FOLLOW_UP; host.redraw(); return }
        // "Not now" asks nothing of the radio, whatever it does: it only answers the step.
        if (mode == RadioMode.OFF) { if (!host.preview) def.stepDone = true; return finish(host.preview) }
        ask(mode)
    }

    /** Off the main thread, within [BUDGET_MS] (the helper can take a while). */
    private fun ask(mode: RadioMode) {
        if (phase != Phase.CHOOSE) return
        asked = mode
        phase = Phase.APPLYING
        val attempt = def.begin(mode)
        host.redraw()
        watch(attempt)
    }

    /** Looks for [attempt]'s answer. The attempt is setup's: when this activity is replaced, the next screen goes on with it. */
    private fun watch(attempt: RadioDefinition.Attempt) {
        main.postDelayed({
            if (!active) return@postDelayed
            // Answered in Kiln meanwhile: nothing is asked here anymore.
            if (def.attempt !== attempt) { phase = Phase.CHOOSE; touched = false }
            else if (!attempt.over()) return@postDelayed watch(attempt)
            else if (show(attempt)) return@postDelayed finish(preview = false)
            host.redraw()
        }, 250)
    }

    /** How [attempt] went. True when the radio is off, as asked, and the step over with it. */
    private fun show(attempt: RadioDefinition.Attempt): Boolean {
        def.shown(attempt)
        touched = attempt.problem != null
        phase = if (def.followUpOpen) Phase.FOLLOW_UP else Phase.CHOOSE
        return attempt.problem == null && attempt.mode == RadioMode.OFF
    }

    /** The step is answered. A second tap may be queued already: it counts for nothing. */
    private fun finish(preview: Boolean) {
        if (!preview) def.answered()
        phase = Phase.DONE
        if (active) host.next()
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
