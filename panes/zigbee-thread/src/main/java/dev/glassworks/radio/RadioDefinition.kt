/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameAgent
import dev.glassworks.frame.Capability
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.PaneChoice
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.auth.ThreadKnown
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.radio.ui.RadioSettingsView
import dev.glassworks.radio.ui.RadioTwin
import dev.glassworks.radio.ui.RadioSetupScreen
import dev.glassworks.radio.ui.RadioStep

/** The controller of the running [RadioPane], null while none runs: the app's [RadioDefinition] reads it. */
class RunningRadio {
    @Volatile var controller: RadioController? = null

    /**
     * Whether the Thread join under way is still wanted: one that setup, Kiln or the settings began belongs to the choice of
     * mode it was begun for ([RadioDefinition]). Null for Home Assistant's own button, which takes the radio to Thread
     * router from any mode.
     */
    @Volatile internal var joinWanted: (() -> Boolean)? = null
}

/**
 * What the radio's setup step and settings section read. The app's comes from the running
 * [RadioController] ([RunningRadio]); the mock-ups give fixed values.
 */
interface RadioReadout {
    /** Null while the kiosk service (and so the controller) isn't running. */
    fun controller(): RadioController?

    /** The controller runs: the settings' picker and follow-up card can drive it. */
    fun running(): Boolean = controller() != null

    /** The mode in effect: the controller's, else the stored one. */
    fun mode(): RadioMode

    /** The radio as the follow-up cards and the settings picker show it; null without a controller. */
    fun facts(): RadioFollowUp.Facts?

    /** Home Assistant's address, for the follow-up cards' links. */
    fun haBase(): String?

    /** The panel's LAN address, for the addresses Home Assistant needs. */
    fun panelIp(): String?

    /** The owner's allow-list as typed ("" = Home Assistant only), as `Radio allowed clients` shows it. */
    fun allowedClients(): String = controller()?.allowedClients().orEmpty()

    /** Who the helper's firewall lets in now; null when none is active, or it isn't reported yet. */
    fun allowedNow(): String? = controller()?.allowedNow()

    /** The radio runs and its helper has no firewall: anyone on the network may connect. */
    fun lacksFirewall(): Boolean = controller()?.lacksFirewall() == true

    /** "Connected now" read afresh (#217), for the page's live row; null without a controller. */
    fun connectedNow(): String? = controller()?.connectedNow(panel = true)
}

/**
 * The radio pane ([RadioPane]) for the whole process: the setup step (docs/onboarding.md, "Radio"),
 * the settings menu's Radio section, and the requests both send to the [RadioController]. Built once
 * by the app (S1Panes.paneDefinitions).
 */
class RadioDefinition(
    /** The radio namespace's settings (`kiosk.xml`), the step's two flags included. */
    private val prefs: RadioPrefs,
    /** The panel shows any trace of an earlier setup (SetupState.setUpBefore): the core's facts. */
    private val setUpBefore: () -> Boolean,
    internal val readout: RadioReadout,
    /** Where the running [RadioPane] puts its controller ([pane]); the app's [readout] reads it there ([app]). */
    val running: RunningRadio,
    /** "Join Home Assistant's Thread network": the panel's one join, whoever starts it. */
    private val threadJoin: () -> ThreadJoin = { HaAuth.threadJoin },
    /** The panel is signed in to Home Assistant (the setup channel's `ha.signedIn`). */
    private val signedIn: () -> Boolean = { HaAuth.signedIn },
    /** Asks whether Home Assistant has a Thread network, off the main thread or on it ([HaAuth.askThreadNetwork]). */
    private val askThread: (done: (ThreadKnown) -> Unit) -> Unit = HaAuth::askThreadNetwork,
    /** The frame's agent, which the running [RadioPane]'s controller talks to the radio through ([pane]). */
    private val agent: FrameAgent? = null,
    /**
     * Modes offered on this frame now (default: every mode, as on the S1). Read on every use: a frame whose roles
     * depend on its agent's version offers more once the agent starts, maybe after the app (#2819).
     */
    private val modes: () -> Set<RadioMode> = { RadioMode.entries.toSet() },
) : PaneDefinition {

    /** The modes this frame offers now ([modes]). */
    val supportedModes: Set<RadioMode> get() = modes()

    override val id = "radio"
    override val requires = setOf(Capability.SILABS_RADIO)

    private val hasThread: Boolean get() = RadioMode.THREAD in supportedModes || RadioMode.THREAD_ROUTER in supportedModes
    /** Its name in setup, where nothing else says what the radio is. */
    private val radioHeading: String get() = if (hasThread) radioText("radio.heading") else radioText("radio.headingZigbee")

    private val main by lazy { Handler(Looper.getMainLooper()) }

    init {
        migrate()
    }

    // ------------------------------------------------------------------ setup step

    /** The step was answered (a mode applied, or skipped = Off). */
    var stepDone: Boolean
        get() = prefs.setupDone
        set(v) { prefs.setupDone = v }

    /**
     * Once per install of a build with the radio step: a panel that was already set up before it never
     * sees the step. Runs when the definition is made, which the app does before discovery can save an
     * HA URL in this process (KioskService.onCreate, MainActivity.onCreate); later runs do nothing.
     */
    private fun migrate() {
        if (prefs.setupMigrated) return
        val done = setUpBefore() || prefs.mode != null
        prefs.setupMigrated = true
        if (done) prefs.setupDone = true
    }

    /**
     * The radio's setup sub-step shows the follow-up card for the mode it just applied: the step stays
     * current until Continue there. In memory only: after a restart there is nothing left to show.
     */
    @Volatile var followUpOpen = false
        set(value) {
            field = value
            if (!value) joinDue = null
        }

    /** The choice that asked to join, while the open card is waiting for the radio's first answer. */
    @Volatile internal var joinDue: Int? = null

    /**
     * Settings' switch turned on while the radio is off: the picker shows, and the radio stays off until a
     * role is picked (#63 round 2). Cleared once a mode is on, or the switch goes off.
     */
    @Volatile var choosing = false

    /** Counts each mode that somebody asked for, here or in Kiln: what belongs to an earlier one is over. */
    private val choices = java.util.concurrent.atomic.AtomicInteger()
    internal val choice: Int get() = choices.get()

    /** The Manage page's radio requests, one at a time as on the panel's card (#269). */
    internal val twinGuard = RadioTwin.Guard()

    /**
     * Setup's radio step is being answered: from its Continue (or "Change the mode") until its
     * follow-up's Continue. The controller stores the mode before the helper answers, so without this the
     * 2 s setup tick read the step as done mid-apply and showed Done over a failure (verifier 4bc205dc).
     */
    @Volatile var answering = false

    /** The role the radio has, or had and takes again: until the frame's agent answers, or offers it, Off stands in for the stored one. */
    internal fun role(): RadioMode = readout.mode().takeIf { it != RadioMode.OFF } ?: RadioMode.parse(prefs.mode)

    /** Whether anybody still waits for a request. The radio [take]s it before it does anything with it; given up before that, it never will. */
    internal class Wanted {
        private val state = java.util.concurrent.atomic.AtomicInteger(OPEN)
        fun take() = state.compareAndSet(OPEN, TAKEN)
        /** False when the radio has it already: then what it does is the answer. */
        fun giveUp() = state.compareAndSet(OPEN, GONE)
        val gone: Boolean get() = state.get() == GONE
        private companion object { const val OPEN = 0; const val TAKEN = 1; const val GONE = 2 }
    }

    /** Setup's request for a mode, from a tap until a screen shows how it went. Activities come and go meanwhile. */
    internal inner class Attempt(val mode: RadioMode) {
        val wanted = Wanted()
        private val since = SystemClock.elapsedRealtime()
        @Volatile private var ended = false
        @Volatile var problem: String? = null
            private set

        fun start() = apply {
            Thread({
                val why = try {
                    synchronized(turn) { if (wanted.gone) RadioSetupScreen.DIDNT_ANSWER else keepOrSet(mode.id, SETUP, panel = true, wanted) }
                } catch (e: RejectedExecutionException) { // the radio was stopped: its thread takes nothing any more
                    Log.w(TAG, "setup's radio request failed", e)
                    RadioSetupScreen.DIDNT_ANSWER
                }
                end(why)
            }, "s1-setup-radio").apply { isDaemon = true }.start()
        }

        @Synchronized private fun end(why: String?) { if (!ended) { problem = why; ended = true } }

        /** There's an answer, or none came in time. Then none will. Main thread. */
        fun over(): Boolean {
            if (!ended && SystemClock.elapsedRealtime() - since >= RadioSetupScreen.BUDGET_MS && wanted.giveUp()) end(RadioSetupScreen.DIDNT_ANSWER)
            return ended
        }
    }

    /** One of setup's requests at a time. */
    private val turn = Any()

    @Volatile internal var attempt: Attempt? = null
        private set

    /** The last one, when it failed: on screen until something else is picked or asked for, also on a new screen. */
    @Volatile internal var failed: Attempt? = null

    /** What's open of the step changes in one go: Kiln may answer it at any moment. */
    private val open = Any()

    /** Setup asks the radio for [mode]. */
    internal fun begin(mode: RadioMode): Attempt = synchronized(open) {
        answering = true // held from here until the follow-up's Continue, also through a failure
        attempt?.wanted?.giveUp()
        failed = null
        Attempt(mode).also { attempt = it }.start()
    }

    /** A screen shows how [a] went: it failed, or its card is open now. Nothing when the step was answered meanwhile. */
    internal fun shown(a: Attempt) = synchronized(open) {
        if (attempt !== a) return@synchronized
        attempt = null
        if (a.problem != null) failed = a
        else if (a.mode != RadioMode.OFF) { followUpOpen = true; joinDue = choice.takeIf { a.mode == RadioMode.THREAD_ROUTER } }
    }

    /** The step is answered, here or in Kiln: nothing is open anymore. Any thread. */
    internal fun answered() = synchronized(open) {
        attempt?.wanted?.giveUp()
        attempt = null
        failed = null
        answering = false
        followUpOpen = false
    }

    /** Whether Home Assistant has a Thread network, as far as setup knows. Null until it has asked. */
    @Volatile internal var threadKnown: ThreadKnown? = null
        private set
    private var askingThread = false

    /** Ask ahead after sign-in. Only entering the step retries an inconclusive answer. Main thread. */
    internal fun learnThread(entered: Boolean, then: () -> Unit) {
        if (askingThread || threadKnown != null && !(entered && threadKnown == ThreadKnown.UNKNOWN)) return
        if (!hasThread || !signedIn()) return
        askingThread = true
        askThread { k -> main.post { askingThread = false; threadKnown = k; then() } }
    }

    val step: SetupStep = object : SetupStep {
        override val id = "radio"
        override val title get() = radioText("radio.title")
        override val reason get() = radioText("radio.reason")

        /**
         * Answered in setup (the mode, then its follow-up) or over the setup channel, or a mode was
         * chosen with HA's `Radio mode` select.
         */
        override fun done() = (stepDone || prefs.mode != null) && !followUpOpen && !answering

        override fun channelState() = channelJson()

        override val ops = mapOf(
            "set_mode" to SetupOp { setMode(it.optString("mode", "")) },
            // "Not now" in Kiln: as on the panel, it asks nothing of the radio.
            "answer" to SetupOp { stepDone = true; answered(); null },
            "set_allow" to SetupOp { setAllow(it.optString("allow", "")) },
            "thread_join" to SetupOp { joinThread() },
        )

        /** What the S1's Kiln (kiln/packages/setup-channel) sends. */
        override val legacyOps = mapOf("set_radio" to "set_mode", "set_radio_allow" to "set_allow")

        override fun screen(context: Context, host: SetupHost): SetupScreen = RadioSetupScreen(context, host, this@RadioDefinition)
    }

    override val setupSteps = listOf(step)

    /**
     * The Panes step's radio card, for the setup channel (Kiln): on means a mode other than Off. Off applies Off through
     * [setMode] and answers the step; on leaves the mode to the radio's own step, which is where the panel's own setup
     * asks whether to use it.
     */
    override val setupChoice get() = PaneChoice(
        titleProvider = { radioHeading },
        detail = radioText("radio.devices"),
        on = { role() != RadioMode.OFF }, // one that waits for its agent too
        // Off on Panes also lets go of the radio's own step, half answered or not.
        apply = { on -> if (on) null else { answered(); setFromSetup(RadioMode.OFF) } },
        icon = "mdi:zigbee",
        asksItself = true,
    )

    /**
     * Continue on setup's radio step with [mode], Off too. The mode the radio is in already only answers the step, so
     * walking back through setup never takes a network down. One that failed or was refused (the controller stores it
     * before applying) asks again. Public for tests.
     */
    fun setFromSetup(mode: RadioMode): String? = keepOrSet(mode.id, SETUP, panel = true)

    /**
     * A request for the mode in effect, from any [source], would restart the helper for nothing: it only answers the
     * step. Not while another request is queued: the mode read here isn't the one that will run, so
     * this one goes after it (as the settings switch's Off does). Nor for a role whose helper has stopped: its last
     * status may still say it's fine.
     */
    private fun keepOrSet(id: String, source: String, panel: Boolean, wanted: Wanted = Wanted()): String? {
        val r = readout.controller()
        val mode = readout.mode()
        if (r != null && !r.modeChangePending && mode.id == id && (mode == RadioMode.OFF || !r.helperStopped()) &&
            RadioStep.classify(mode, true, r.agentSaid()) in setOf(RadioStep.Result.OK, RadioStep.Result.APPLYING)
        ) return if (wanted.take()) { stepDone = true; null } else radioText("radio.late")
        return setModeFrom(id, source, panel, wanted)
    }

    // ------------------------------------------------------------------ setup channel

    @Volatile private var helper = false
    @Volatile private var helperAt = 0L

    /** helperInstalled() spawns getprop: not on every 1.5 s poll of the setup channel. */
    private fun helperInstalled(): Boolean {
        val r = readout.controller() ?: return false
        val now = SystemClock.elapsedRealtime()
        if (helperAt == 0L || now - helperAt > HELPER_CACHE_MS) {
            helper = r.helperInstalled()
            helperAt = now
        }
        return helper
    }

    /** The `radio` part of the setup channel's state (channel.ts `SetupState.radio`). */
    internal fun channelJson(): JSONObject {
        val r = readout.controller()
        val mode = readout.mode()
        return channelJson(
            mode = role().id, // also one that waits for its agent
            status = r?.statusText() ?: "The radio controller isn't running yet",
            helper = helperInstalled(),
            allowed = r?.allowedNow(),
            answered = step.done(),
            threadJoin = if (mode != RadioMode.THREAD_ROUTER) null else threadJoinJson(
                mode, threadJoin().state, r?.threadHandOff() ?: RadioController.ThreadHandOff.ANSWERED,
                r?.threadRouterState(), r?.statusText(), readout::panelIp,
            ),
            supportedModes = supportedModes,
        )
    }

    /**
     * Through RadioController.request, like the panel's radio step: waits for the controller to take the
     * request, then up to [RADIO_FOLLOW_MS] for it to report how it went (the client waits 30 s), and
     * marks the step answered on success. The mode in effect already only answers the step ([keepOrSet]):
     * Kiln sends it for a fresh panel kept on Off.
     */
    internal fun setMode(id: String): String? = keepOrSet(id, "the installer", panel = false).also { if (it == null) answered() }

    /** How long setup waits for the radio to take a mode (public for tests, which shorten it). */
    var acceptMs = RADIO_ACCEPT_MS

    /**
     * [setMode], saying in the log where the request came from ([source]). Requests run in the order they were made, and one
     * the radio hasn't taken in time is given up: whoever was told that it didn't answer finds nothing changed later.
     */
    internal fun setModeFrom(id: String, source: String, panel: Boolean = true, wanted: Wanted = Wanted()): String? {
        val mode = RadioMode.fromId(id)?.takeIf { m -> m in supportedModes && RadioStep.OPTIONS.any { it.mode == m } }
            ?: return if (panel) radioText("radio.unknownMode", "id" to id) else "Unknown radio mode '$id'."
        val r = readout.controller() ?: return if (panel) radioText("radio.notRunning") else CHANNEL_NOT_RUNNING
        val late = if (panel) radioText("radio.late") else "The radio didn't answer in time."
        if (wanted.gone) return late
        Log.i(TAG, "radio mode ${mode.label} from $source")
        choices.incrementAndGet()
        val handled = CountDownLatch(1)
        val accepted = java.util.concurrent.atomic.AtomicBoolean()
        r.request(mode.label, "installer", take = wanted::take) { ok -> accepted.set(ok); handled.countDown() }
        if (!handled.await(acceptMs, TimeUnit.MILLISECONDS) && wanted.giveUp()) return late
        fun problem(status: String) = if (panel) RadioFollowUp.refusedText(status) else status
        val until = SystemClock.elapsedRealtime() + RADIO_FOLLOW_MS
        // It has it, and may take a while with it: no answer by then is one that's still applying.
        val through = handled.await(RADIO_FOLLOW_MS, TimeUnit.MILLISECONDS)
        if (through && !accepted.get()) return if (wanted.gone) late else problem(r.statusText())
        while (true) {
            val status = r.statusText()
            // Somebody else's came after it: this one isn't on. The status may still speak of it.
            if (through && r.mode != mode) return if (r.mode == RadioMode.OFF) radioText("radio.offTitle") else radioText("radio.active", "mode" to RadioStep.shortName(r.mode))
            when (RadioStep.classify(mode, true, status)) {
                RadioStep.Result.OK -> break
                RadioStep.Result.REFUSED, RadioStep.Result.ERROR -> return problem(status)
                // Still applying (root helper): the panel's step lets you go on too; the status follows.
                // Not where that is only what's shown over the agent's old error: a slow look can end the wait first.
                RadioStep.Result.APPLYING -> if (SystemClock.elapsedRealtime() > until) {
                    val said = r.agentSaid()
                    if (RadioStep.classify(mode, true, said) == RadioStep.Result.ERROR) return problem(said)
                    break
                }
            }
            r.refreshSoon()
            Thread.sleep(500)
        }
        stepDone = true // the panel's own radio step doesn't ask again
        return null
    }

    /** Who may reach the radio's TCP services, as the `Radio allowed clients` entity. */
    internal fun setAllow(text: String): String? {
        val r = readout.controller() ?: return CHANNEL_NOT_RUNNING
        r.setAllowedClients(text)?.let { return it }
        Log.i(TAG, "radio allowed clients from the installer")
        // The helper re-reads the list within 3 s; give the reply the enforced state.
        val until = SystemClock.elapsedRealtime() + 5_000
        val want = r.wantedAllow()
        // Poll the helper's one prop here (this isn't the radio thread), then refresh once.
        while (SystemClock.elapsedRealtime() < until) {
            Thread.sleep(500)
            val a = r.enforcedAllow() ?: break // Off / no firewall
            if ((if (a.any) RadioAllow.ANY else a.addresses.joinToString(" ")) == want) break
        }
        val refreshed = CountDownLatch(1)
        r.refreshSoon()
        r.afterPending { refreshed.countDown() } // the status text in the reply names the new list
        refreshed.await(3, TimeUnit.SECONDS)
        return null
    }

    /**
     * `radio.thread_join` (#166): starts the join from Home Assistant, as the panel's and HA's join buttons
     * do, and answers at once. Its progress is the state's `threadJoin`. A join already running is left to
     * run. Refused outside Thread router, and without the panel's sign-in (it fetches the dataset with it).
     */
    internal fun joinThread(): String? {
        readout.controller() ?: return CHANNEL_NOT_RUNNING
        if (readout.mode() != RadioMode.THREAD_ROUTER) return JOIN_NOT_ROUTER
        if (!signedIn()) return JOIN_NOT_SIGNED_IN
        startThreadJoin("the installer")
        return null
    }

    internal fun startThreadJoin(source: String, automatic: Boolean = false) {
        Log.i(MAIN_TAG, "Join Home Assistant's Thread network ($source)")
        val mine = choice
        // The answer may take a while. By then somebody may have picked another mode, here, in Kiln or in Home Assistant.
        if (threadJoin().state !is ThreadJoin.State.Working) {
            running.joinWanted = {
                val radio = readout.controller()
                choice == mine && readout.mode() == RadioMode.THREAD_ROUTER && radio?.modeChangePending != true &&
                    // A dataset entered meanwhile is only a file until the helper takes it, and doesn't count as stored yet.
                    (!automatic || radio?.threadStored() == false && radio.threadHandOff() == RadioController.ThreadHandOff.ANSWERED)
            }
        }
        threadJoin().start()
    }

    // ------------------------------------------------------------------ requests from the panel

    /**
     * A request from a follow-up card or the settings menu's picker, on the same RadioController calls as
     * the HA entities (`Radio mode`, `Zigbee stack`, `Join/Leave Zigbee network`, `Leave Thread network`).
     * [done] runs on the main thread: null = accepted (the status line tells the rest), else why not.
     * Join/Leave have no answer of their own: their card follows the status. [refresh] redraws the view
     * that asked, on the main thread.
     */
    fun run(req: RadioFollowUp.Request, source: String, done: (String?) -> Unit, refresh: () -> Unit) {
        val r = readout.controller() ?: run { done(NOT_RUNNING); return }
        Log.i(MAIN_TAG, "$source: radio request $req")
        when (req) {
            is RadioFollowUp.Request.Mode -> {
                choices.incrementAndGet()
                r.request(req.mode.label, source, req.cancelBackupFor) { ok -> val st = r.statusText(); main.post { done(if (ok) null else st); refresh() } }
            }
            // Only the switch the agent holds now: confirmBackup checks the mode and the agent's status again.
            is RadioFollowUp.Request.Backup -> r.confirmBackup(req.to) { why -> main.post { done(why); refresh() } }
            is RadioFollowUp.Request.Stack -> r.setZigbeeStack(req.stack.label) { ok ->
                val why = r.helperStatusText().substringBefore(". v"); main.post { done(if (ok) null else why); refresh() }
            }
            is RadioFollowUp.Request.Act -> when (req.action) {
                RadioFollowUp.Action.ROUTER_JOIN -> r.routerJoin()
                RadioFollowUp.Action.ROUTER_LEAVE -> r.routerLeave()
                RadioFollowUp.Action.THREAD_LEAVE -> r.threadLeave()
                RadioFollowUp.Action.THREAD_JOIN_HA -> startThreadJoin(source)
            }
        }
        main.postDelayed(refresh, 400)
    }

    /**
     * `Thread dataset` typed or pasted in the settings menu, the same path as HA's text entity: null when
     * the radio took it, else why not. Never logged. Public for tests.
     */
    fun setDataset(hex: String): String? {
        val r = readout.controller() ?: return NOT_RUNNING
        return r.setThreadDataset(hex, panel = true)
    }

    // ------------------------------------------------------------------ settings

    /**
     * The settings menu's Radio section: on/off at the top right (asks before Off), the roles (design C)
     * and the panel, then who may connect. Its dot, after its name, follows the radio's status; without the
     * root helper the radio can't run, and the nav says so.
     */
    override fun settings(): List<SettingsSection> {
        val running = readout.running()
        val allow = SettingsItem.Text(
            radioText("radio.addresses"), radioText("radio.placeholder"), SettingsItem.TextKind.ADDRESS,
            // Same setting as HA's "Radio allowed clients" (frames/aqara-s1-plus/docs/radio.md "Firewall"): empty = Home Assistant only.
            value = readout::allowedClients,
            enabled = { running },
            shown = { it.ifBlank { radioText("radio.only") } },
            save = ::saveAllow,
        ).keyed("IP addresses or ranges, or any")
        val allowedNow = when {
            // Off or a repeater, nobody can connect: nothing to say.
            running && !readout.mode().listens -> null
            running && readout.lacksFirewall() -> SettingsItem.Info({ radioText("radio.noFirewall") }, { radioText("radio.noFirewallDetail") }, fixable = { true })
            else -> SettingsItem.Note { allowedNow(running, readout.allowedNow()) }
        }
        // The backup the agent waits for before it replaces the radio's firmware is asked for when it waits (#2821):
        // the panel's card opens its dialog by itself, and the Manage page's twin offers it only then.
        val items = if (running) listOf(
            // The panel draws the roles and card itself; the Manage page draws their twin (#269).
            SettingsItem.Native(NATIVE_KEY, radioText("radio.roles"), twin = { RadioTwin.items(this) }) { host -> RadioSettingsView(host, this) },
            SettingsItem.Group(radioText("radio.access"), listOfNotNull(allow, allowedNow)).keyed("Who may connect"),
        ) else listOfNotNull(allow, allowedNow) // nothing to drive without the controller: no picker or card
        return listOf(SettingsSection(
            id, radioText("radio.title"), items, master = master(),
            status = ::settingsStatus,
            // The radio thread's cached facts: this runs on the main thread whenever the menu draws, and
            // helperInstalled() can spawn getprop. Unknown until the radio's first refresh: not "can't run".
            unavailable = { if (readout.controller()?.helperShownIfKnown()?.installed == false) NO_HELPER else null },
        ))
    }

    /**
     * The same section and, while the radio's pane is built, "The radio": who is connected now (#217), its
     * firmware and the root helper, as Home Assistant has them (#212).
     */
    override fun settings(running: Pane?): List<SettingsSection> {
        val own = settings()
        val entities = running?.entities().orEmpty().associateBy { it.objectId }
        val rows = listOf("radio_connected" to radioText("radio.connected"), "radio_firmware" to radioText("radio.firmware"), "radio_helper" to radioText("radio.helper")).mapNotNull { (objectId, title) ->
            // Connected now is read afresh while the page is open; Home Assistant's sensor lags up to 15 s.
            val live: () -> String? = if (objectId == "radio_connected") readout::connectedNow else { -> null }
            entities[objectId]?.let { e -> SettingsItem.Info({ title }, { live() ?: e.shownState() ?: dev.glassworks.pane.UNKNOWN }) }
        }
        if (rows.isEmpty()) return own
        return own.map { s -> SettingsSection(s.id, s.title, s.items + SettingsItem.Group(radioText("radio.group"), rows), s.heading, s.master, s.status, s.unavailable) }
    }

    /** The section's on/off: on shows the roles; off asks first, then turns the radio off (settings' log source). */
    private fun master() = SettingsItem.Switch(
        radioHeading, "", value = { readout.mode() != RadioMode.OFF || choosing },
        confirm = { on ->
            val now = readout.mode()
            if (on || now == RadioMode.OFF) null
            else SettingsItem.Confirm(radioText("radio.turnOffTitle"), RadioFollowUp.switchConsequence(now, RadioMode.OFF), radioText("radio.turnOff"))
        },
        // On with no role yet: the radio is still off, and picking one is what's next.
        see = if (choosing) RadioTwin.ROLE_KEY else null,
    ) { on, done ->
        choosing = on && readout.mode() == RadioMode.OFF
        // A role picked a moment ago may still be queued on the radio thread with the mode still Off:
        // send Off anyway, so it runs after that request instead of the radio starting after "Off".
        val pending = readout.controller()?.modeChangePending == true
        if (on || (readout.mode() == RadioMode.OFF && !pending)) done(null)
        else Thread({ done(setModeFrom(RadioMode.OFF.id, "settings menu")) }, "s1-radio-off").apply { isDaemon = true; start() }
    }

    /**
     * The radio's chip and line (#243), from the same health the radio's card shows (RadioFollowUp.health):
     * Problem when it failed (also a Zigbee router whose router host failed under an `ok` helper), else
     * Running, with its role and status under it ([RadioFollowUp.paneLine]). Off is the switch's ([paneState]).
     * Null until the radio's first report.
     */
    private fun settingsStatus(): PaneState? {
        val f = readout.facts() ?: return null
        val detail = RadioFollowUp.paneLine(f)
        return when (RadioFollowUp.health(f)) {
            RadioFollowUp.Health.OFF -> null
            RadioFollowUp.Health.ERROR -> PaneState(PaneState.Kind.PROBLEM, detail)
            else -> PaneState(PaneState.Kind.RUNNING, detail)
        }
    }

    /** A new allow-list: the old list stays on an error; otherwise done once the radio thread handed it to the helper. */
    private fun saveAllow(text: String, done: (String?) -> Unit) {
        val r = readout.controller()
        val wanted = text.trim()
        if (r == null || wanted == r.allowedClients()) { done(null); return }
        val err = r.setAllowedClients(wanted, panel = true)
        if (err != null) done(radioText("radio.allowError", "err" to err))
        else r.afterPending { done(null) }
    }

    /** The device shell's radio pane, which puts its controller where this definition's step and section read it. */
    fun pane(ctx: PaneContext, panelIp: () -> String?): RadioPane =
        RadioPane(ctx, running, panelIp, requireNotNull(agent) { "the radio pane needs the frame agent (RadioDefinition.app)" }, supportedModes = modes)

    /** The app's: the controller [RadioPane] puts in [running] while it runs. */
    class AppReadout(
        private val running: RunningRadio,
        private val prefs: RadioPrefs,
        private val haBase: () -> String?,
        private val panelIp: () -> String?,
        private val stackChoiceSupported: Boolean = true,
    ) : RadioReadout {
        override fun controller() = running.controller
        override fun mode() = running.controller?.mode ?: RadioMode.parse(prefs.mode)

        /** Cached values: no getprop here. */
        override fun facts(): RadioFollowUp.Facts? {
            val r = running.controller ?: return null
            val reading = r.shown
            return RadioFollowUp.Facts(
                mode = r.mode, status = reading.english, helper = r.helperShown(), stack = r.zigbeeStack,
                threadStored = r.threadStored(), thread = r.threadRouterState(),
                haBase = haBase(), panelIp = panelIp(), panelDetail = reading.panelDetail,
                stackChoiceSupported = stackChoiceSupported,
                switchedFrom = r.switchedFrom,
            )
        }

        override fun haBase() = haBase.invoke()
        override fun panelIp() = panelIp.invoke()
    }

    companion object {
        /**
         * The app's definition: its step and section read the controller of the running [RadioPane]. [panelIp]: the
         * panel's LAN address ([dev.glassworks.platform.PanelAddress]), null while it has none.
         */
        fun app(
            prefs: RadioPrefs,
            setUpBefore: () -> Boolean,
            agent: FrameAgent,
            panelIp: () -> String?,
            /** The modes the frame offers now: read on every use, not once ([RadioDefinition.modes]). */
            supportedModes: () -> Set<RadioMode> = { RadioMode.entries.toSet() },
            haBase: () -> String?,
        ): RadioDefinition {
            val running = RunningRadio()
            val stackChoice = AgentCapability.RADIO_FIRMWARE in agent.declared
            return RadioDefinition(
                prefs, setUpBefore, AppReadout(running, prefs, haBase, panelIp, stackChoiceSupported = stackChoice),
                running, agent = agent, modes = supportedModes,
            )
        }

        private const val TAG = "Glassworks.SetupChannel"
        private const val SETUP = "setup screen"
        private const val MAIN_TAG = "Glassworks"
        internal const val NATIVE_KEY = "radio"
        internal val NOT_RUNNING: String get() = radioText("radio.startingUp")
        /** Why the radio can't run (the settings page; the nav says "Can't run"). Public for tests. */
        val NO_HELPER: String get() = radioText("radio.needsHelper")
        private const val CHANNEL_NOT_RUNNING = "The radio controller isn't running yet; try again in a moment."
        const val JOIN_NOT_ROUTER = "The radio isn't a Thread router: set the mode to thread_router first."
        const val HANDOFF_NOT_TAKEN = "the radio's root helper didn't take the Thread network's settings within a minute (see the Radio helper sensor)"
        const val JOIN_NOT_SIGNED_IN = "The panel isn't signed in to Home Assistant: sign in first, then join."
        /** Wait for RadioController to take the request, then for it to report how it went (client waits 30 s). */
        private const val RADIO_ACCEPT_MS = 15_000L
        private const val RADIO_FOLLOW_MS = 10_000L
        private const val HELPER_CACHE_MS = 10_000L

        /** The line under the radio allow-list: who may connect right now. */
        fun allowedNow(radioRunning: Boolean, allowNow: String?): String = when {
            !radioRunning -> radioText("radio.noRadio")
            allowNow == null -> radioText("radio.allowUnknown")
            allowNow.isEmpty() -> radioText("radio.localOnly")
            else -> radioText("radio.allowedNow", "addresses" to allowNow.replace(" ", ", "))
        }

        /** The modes onboarding offers, as the setup channel lists them (the panel's radio step, same texts). */
        fun channelOptions(supportedModes: Set<RadioMode> = RadioMode.entries.toSet()): JSONArray = JSONArray().apply {
            RadioStep.OPTIONS.filter { it.mode in supportedModes }.forEach { o ->
                put(JSONObject().apply {
                    put("id", o.mode.id)
                    put("label", o.title)
                    put("detail", o.line)
                    // optional in channel.ts RadioOption: only sent when true
                    if (o.experimental) put("experimental", true)
                    if (o.repeater) put("repeater", true)
                })
            }
        }

        /**
         * channel.ts `SetupState.radio`. [allowed]: who the helper's firewall lets reach the radio's TCP
         * services (EZSP :6638, OTBR REST :8081): "any", "" (nobody but the panel yet: Home Assistant
         * hasn't connected), or space-separated addresses/CIDRs. Left out when unknown: Off, no helper,
         * or a helper without the firewall. [answered]: the panel's radio step is answered (Kiln then
         * leaves a kept mode alone).
         */
        fun channelJson(
            mode: String, status: String, helper: Boolean, allowed: String? = null, answered: Boolean? = null,
            threadJoin: JSONObject? = null, supportedModes: Set<RadioMode> = RadioMode.entries.toSet(),
        ): JSONObject = JSONObject().apply {
            put("mode", mode)
            put("status", status)
            put("options", channelOptions(supportedModes))
            put("helper", helper)
            allowed?.let { put("allowed", it) }
            answered?.let { put("answered", it) }
            threadJoin?.let { put("threadJoin", it) }
        }

        /**
         * channel.ts `SetupState.radio.threadJoin`: how the join from Home Assistant goes. Only phases,
         * roles and plain reasons, never the dataset or anything in it. Left out (null) outside Thread
         * router: [joinThread] refuses there, and a join from the panel's button switches to it.
         *  - `idle`: not started in this process. [router]'s `role` says if the panel is on a network anyway.
         *  - `fetching`: getting the dataset from Home Assistant with the panel's sign-in.
         *  - `needs_admin`: the panel's user isn't an administrator; the panel shows a QR code for
         *    `adminUrl` (left out while the panel has no address), where an administrator signs in once.
         *    `reason` says why.
         *  - `joining`: the dataset is fetched and handed to the radio; the radio hasn't attached yet.
         *    The radio's error after the hand-off ([status], RadioController.statusText) is `failed`.
         *    [router] and [status] count only once the helper answered the hand-off ([handOff]): until
         *    then they describe the network before it. A hand-off the helper never takes is `failed`.
         *  - `joined`: the radio is on the network; `role` is `child`, `router` or `leader`.
         *    Once the radio has no dataset again (Leave Thread network), the join is over: `idle`.
         *  - `failed`: `reason` says why, in plain words.
         */
        fun threadJoinJson(mode: RadioMode, join: ThreadJoin.State, handOff: RadioController.ThreadHandOff,
            router: ThreadRouterState?, status: String?, panelIp: () -> String?, now: Long = System.currentTimeMillis()): JSONObject? {
            if (mode != RadioMode.THREAD_ROUTER) return null
            val answered = handOff == RadioController.ThreadHandOff.ANSWERED
            val router = router.takeIf { answered }
            val o = JSONObject()
            fun phase(p: String, reason: String? = null) { o.put("phase", p); reason?.let { o.put("reason", it) } }
            when (join) {
                ThreadJoin.State.Idle -> phase("idle")
                ThreadJoin.State.Working -> phase("fetching")
                is ThreadJoin.State.NeedsAdmin ->
                    if (now < join.until) { phase("needs_admin", join.why); panelIp()?.let { o.put("adminUrl", ThreadJoin.url(it)) } }
                    else phase("failed", "nobody signed in as an administrator in time; start again")
                is ThreadJoin.State.Joined -> when {
                    handOff == RadioController.ThreadHandOff.NOT_TAKEN -> phase("failed", HANDOFF_NOT_TAKEN)
                    router?.joined == true -> phase("joined")
                    router?.dataset == false -> phase("idle")
                    answered && status != null && RadioStep.classify(mode, true, status) == RadioStep.Result.ERROR -> phase("failed", status)
                    else -> phase("joining")
                }
                is ThreadJoin.State.Failed -> phase("failed", join.reason)
            }
            router?.role?.takeIf { router.dataset }?.let { o.put("role", it) }
            return o
        }
    }
}
