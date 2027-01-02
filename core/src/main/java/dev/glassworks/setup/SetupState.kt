/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import dev.glassworks.frame.Input
import dev.glassworks.improv.ImprovState
import dev.glassworks.pane.PaneChoice
import dev.glassworks.pane.SetupStep

/**
 * Decides whether the first-boot setup screen is shown and which step it is on (pure JVM, see
 * SetupStateTest). docs/onboarding.md, step 4.
 *
 * Two separate questions:
 * - **Is the panel "not set up"?** ([SetupDecision.show]) Only strong evidence counts, so the screen
 *   never covers a panel that already works (the desk panel: Wi-Fi, an ESPHome connection from HA,
 *   a saved dashboard URL and a cookie-based HA session without a refresh token):
 *   1. no network for [SetupRules.offlineGraceMs] (boot takes a few seconds to join Wi-Fi), and no answer from Home
 *      Assistant on the dashboard's own connection for as long ([SetupInputs.homeAnsweredAgoMs]);
 *   2. Home Assistant isn't known at all (no saved dashboard URL, nothing discovered);
 *   3. Home Assistant never added the panel: no HA client connected within
 *      [SetupRules.haGraceMs] of startup *and* nothing was ever recorded (no `ha_seen`, no API key,
 *      not skipped by the user);
 *   4. no HA session: no refresh token *and* the page actually landed on HA's login page (or the
 *      user signed out on this panel), unless "Sign in on this panel instead" was chosen;
 *   5. a pane's step isn't done (online, HA step done), e.g. the radio mode was never chosen; the
 *      person answers it under Panes;
 *   and, without the grace period, (1) while Improv (Wi-Fi over Bluetooth) is running or Wi-Fi
 *   details came from the computer: Improv's Allow prompt and the join's progress live in the
 *   Wi-Fi step. On a screen without touch ([Input.NONE]), also (1) whenever no Wi-Fi join is underway
 *   or expected: the loading screen's offline text would point at a button nobody can press (#448).
 *   Once shown, it stays until every step is done (no flicker between steps).
 * - **Which step is current while it's shown?** The first one that isn't done, in order Wi-Fi →
 *   Home Assistant (sign in, add it) → Panes (choose, then each step of a pane that is on) → the device's own
 *   steps (Silent updates) → Done.
 *   Done means: online; HA has subscribed to the panel's states (it added the panel) or the user
 *   skipped it; signed in, or the dashboard loaded without asking; Continue on the Panes step (or
 *   nothing to ask); the pane's step says so.
 *
 * Home Assistant comes first, adding and signing in together (#63 round 2): a pane's step can then use
 * the sign-in, e.g. the radio joins Home Assistant's Thread network. Nothing in Panes is needed to sign in.
 * Sign in comes before Add it: the panel signs in (on its screen, or from the setup page without touch), then waits
 * for Home Assistant to add it (#484). If Home Assistant added it first, Add it is done and Sign in is current.
 */
object SetupFlow {
    const val WIFI = "wifi"
    /** Home Assistant's second sub-step: Home Assistant adds the panel. */
    const val HA = "ha"
    /** Home Assistant's third sub-step (wall panels only, once per fresh admin sign-in): give the panel its own account. */
    const val ACCOUNT = "account"
    /** Home Assistant's first sub-step: sign in. */
    const val SIGNIN = "signin"
    /** Panes' first sub-step: which panes are on (one card per PaneDefinition.setupChoice). */
    const val PANES = "panes"
    const val DONE = "done"

    /**
     * The rail's groups: a step id to the group it sits under, null for a step of its own. [own]: the device's steps
     * (after Panes, each a row of its own).
     */
    fun group(id: String, own: Collection<String> = emptyList()): String? = when (id) {
        WIFI, DONE -> null
        HA, SIGNIN, ACCOUNT -> HA
        in own -> null
        else -> PANES
    }

    /**
     * Every step in order. [panes]: some pane has a card, so the Panes group is there; [paneSteps]: the
     * ids of the steps of the panes that are on, which follow the Panes step in its group; [own]: the device's
     * steps (#403's This device, #422's Silent updates), each a row of its own after Panes.
     */
    fun ids(
        panes: Boolean,
        paneSteps: List<String> = emptyList(),
        own: List<String> = emptyList(),
        account: Boolean = false,
    ): List<String> =
        listOf(WIFI, SIGNIN, HA) + (if (account) listOf(ACCOUNT) else emptyList()) +
            (if (panes) listOf(PANES) + paneSteps else emptyList()) + own + DONE

    private val CORE = setOf(WIFI, HA, ACCOUNT, PANES, SIGNIN, DONE)

    /**
     * The panes' [steps] that setup can take, in order. A step is left out, with why in [skipped], when
     * its id is a core step's or a key of the setup channel's state (its card would never show, its
     * state would overwrite the core's), or an earlier step's, or when one of its request names is
     * already taken: the core's, or an earlier step's. A bad step costs only itself: it never stops the
     * setup screen or the setup channel.
     */
    fun usable(steps: List<SetupStep>, skipped: (String) -> Unit): List<SetupStep> {
        val ids = HashSet(CORE + SetupChannel.CORE_KEYS)
        val names = HashSet(SetupChannel.CORE_OPS)
        return steps.filter { s ->
            val own = s.ops.keys.map { "${s.id}.$it" } + s.legacyOps.keys
            val clash = own.filter { it in names || own.count { o -> o == it } > 1 }.distinct()
            val why = when {
                s.id in ids -> "its id is a core step ($CORE), a setup-channel state key (${SetupChannel.CORE_KEYS}) or an earlier step's"
                clash.isNotEmpty() -> "request names already taken: $clash"
                else -> null
            }
            if (why != null) skipped("Setup step '${s.id}' left out: $why") else { ids += s.id; names += own }
            why == null
        }
    }

    /** A step id from `--es setup_step <id>` (a pane's step too, e.g. `radio`, or the device's, `silent_updates`), or null. */
    fun parse(
        s: String?,
        panes: Boolean,
        paneSteps: List<String> = emptyList(),
        own: List<String> = emptyList(),
        account: Boolean = false,
    ): String? {
        val t = s?.trim() ?: return null
        return ids(panes, paneSteps, own, account).firstOrNull { it.equals(t, ignoreCase = true) }
    }
}

/**
 * A pane on setup's Panes step: its card, and the steps it adds under Panes while the card is on. [id] is the pane's
 * ([dev.glassworks.pane.PaneDefinition.id]): the setup channel names the card by it, and Kiln finds its icon by it. Tests
 * may leave it to the card's title.
 */
class SetupPane(val choice: PaneChoice, val steps: List<SetupStep>, val id: String = choice.title)

/** A pane's setup step as [SetupState] sees it. */
data class PaneStepFacts(
    val id: String,
    val done: Boolean,
    /** Why the screen shows while it isn't done, for the log. */
    val reason: String,
    /** Its pane is on (as chosen on the Panes step, or as it runs): only then is it a sub-step. */
    val wanted: Boolean = true,
    /** Back opened a completed step after Panes. Its answer is in progress again. */
    val reopened: Boolean = false,
)

data class SetupInputs(
    /** A network with internet/LAN connectivity is up. */
    val online: Boolean,
    /** How long the panel has been offline (0 when online). */
    val offlineForMs: Long,
    /**
     * How long ago Home Assistant last answered on the dashboard's live connection ([dev.glassworks.engine.Page.homeAnswering]):
     * 0 while that is up, null if it never was. Android may report no network all the same: Ethernet it doesn't know, a
     * bridge, `adb reverse`.
     */
    val homeAnsweredAgoMs: Long? = null,
    /** Home Assistant's base URL is known (saved dashboard URL, discovery, or manual entry). */
    val haKnown: Boolean,
    /** Persisted: an HA client subscribed to the panel's states at some point (`ha_seen`). */
    val haSeen: Boolean,
    /** An ESPHome API key is set (HA provisioned one, or it was set by hand). */
    val apiKeySet: Boolean,
    /** Persisted: the user chose "Skip" on the Add-to-HA step. */
    val haSkipped: Boolean,
    /** The panel came from another address, and whether that is another Home Assistant is to be answered ([dev.glassworks.KioskPrefs.leftHome]). */
    val leftHome: Boolean = false,
    /** A client identifying as Home Assistant said Hello in this process (also HA's discovery probe). */
    val haHelloThisProcess: Boolean,
    /** Persisted: Add it was up before the app restarted ([SetupPrefs.addingBegan]), so no Home Assistant knows the panel already. */
    val addingBegan: Boolean = false,
    /** Time since the app process started, or since the dashboard moved to another address. */
    val uptimeMs: Long,
    /** A refresh token is stored (the QR code's sign-in or the panel's own), for the dashboard's Home Assistant. */
    val signedIn: Boolean,
    /** The GeckoView is on HA's `/auth/authorize` page. */
    val onAuthPage: Boolean,
    /** The user signed out on this panel (this process) and hasn't signed in again. */
    val signedOut: Boolean,
    /** "Sign in on this panel instead" was chosen (this process). */
    val usePanelLogin: Boolean,
    /** The setup screen is already up (not a preview), or was when the app restarted itself: it stays until every step is done. */
    val showing: Boolean = false,
    /**
     * The dashboard's address is new, with the setup screen up (it found Home Assistant, or the app restarted for that): the
     * Sign in step holds until the page shows whether a sign-in is needed ([SetupDecision.signinChecking]).
     */
    val addressIsNew: Boolean = false,
    /**
     * The setup screen was up when the person chose "Sign in on this panel instead", and hid for Home Assistant's login
     * page. Once that sign-in ends ([usePanelLogin] is cleared: signed in, or it failed) it is up again, like [showing],
     * so the steps left follow the sign-in (#665).
     */
    val hidForPanelLogin: Boolean = false,
    /** The page is at Home Assistant and not at its login page (a session it already has, or it hasn't been sent there yet). */
    val dashboardLoaded: Boolean = false,
    /** That page is drawn too. Home Assistant's own page always comes first, and only then sends whoever has no session to sign in. */
    val dashboardDrawn: Boolean = true,
    /** Continue on the Panes step, in this process. */
    val panesChosen: Boolean = false,
    /** The panes' steps, in order. */
    val paneSteps: List<PaneStepFacts> = emptyList(),
    /**
     * The device's own steps, in order (#422's Silent updates): after every pane's step, whatever the Panes step chose,
     * and never part of it. Their [PaneStepFacts.wanted] is ignored.
     */
    val ownSteps: List<PaneStepFacts> = emptyList(),
    /** Improv (Wi-Fi over Bluetooth), for the Wi-Fi step. */
    val improv: ImprovFacts = ImprovFacts(),
    /** No trace of an earlier setup at all (see [SetupState.neverSetUp]): a fresh panel. */
    val neverSetUp: Boolean = false,
    /** A Wi-Fi join sent from the computer (web installer) in this process, if any. */
    val installer: InstallerWifi? = null,
    /** Whether the screen takes a tap (the frame's [dev.glassworks.frame.Frame.input]). */
    val input: Input = Input.TOUCH,
    /** A sign-in is stored, but the dashboard's Home Assistant is at another address than its own (HaAuth.movedAway, #467). */
    val signinMoved: Boolean = false,
    /** Someone asked how to add the panel: the step shows at once, also on one Home Assistant has removed. */
    val addRequested: Boolean = false,
    /** Offline, and Wi-Fi is joining or has a network to join ([OfflineText.expectsJoin]). Read only without touch. */
    val joinExpected: Boolean = false,
    /**
     * Offline Wi-Fi setup stays behind the settings PIN (a PIN is set on a panel with touch, and nobody past it opened
     * Wi-Fi setup): losing the network doesn't bring the setup screen up by itself, and a setup screen that is up for
     * another step doesn't turn into Wi-Fi setup. Only a join under way shows, until it ends. Not on a panel that was
     * [neverSetUp].
     */
    val wifiSetupLocked: Boolean = false,
    /** Someone opened Wi-Fi setup from Settings while offline: show the Wi-Fi step at once, without waiting for the grace period. */
    val wifiSetupRequested: Boolean = false,
    /** How long stored credentials have been unreadable (`prefs.authUnavailable`) continuously; 0 when readable or absent. */
    val authUnavailableForMs: Long = 0L,
    /** Setup has an unanswered panel-account offer, active creation, or unconfirmed admin revoke after Add this panel. */
    val accountPending: Boolean = false,
    /** Setup has a leftover-user notice that must show even while nobody is signed in. */
    val accountNotice: Boolean = false,
)

data class SetupRules(
    val offlineGraceMs: Long = 30_000,
    val haGraceMs: Long = 120_000,
    /**
     * How long after the app starts, or finds Home Assistant, the Sign in step waits for the page to show whether a sign-in is needed (Home
     * Assistant's login page, or the dashboard with a session it has) before it asks anyway ([SetupDecision.signinChecking]).
     */
    val signinCheckMs: Long = 20_000,
    /** How long an unreadable Keystore may last before setup offers the sign-in QR code so a Vitro panel is never stranded. */
    val authUnavailableGraceMs: Long = 60_000,
)

data class SetupDecision(
    val show: Boolean,
    /** The current step's id while shown ([SetupFlow.DONE] when nothing is left). */
    val step: String,
    val wifiDone: Boolean,
    val haDone: Boolean,
    val signinDone: Boolean,
    /** Why it is shown (for the log), empty when hidden. */
    val reasons: List<String>,
    /** Improv's status block for the Wi-Fi step. */
    val improv: WifiStep.ImprovLine = WifiStep.improv(ImprovFacts()),
    /** The Panes step is answered (or there was nothing to ask). */
    val panesDone: Boolean = true,
    /** The ids of the panes' steps, and of the device's own, that are done. */
    val paneDone: Set<String> = emptySet(),
    /**
     * Home Assistant hasn't added the panel, and [SetupRules.haGraceMs] still runs: an entry it already has may
     * connect first. Add it says it checks instead of only waiting (#665).
     */
    val haChecking: Boolean = false,
    /**
     * Sign in is the step, but the page hasn't shown yet whether one is needed, and the app started moments ago (it
     * restarts itself once it finds Home Assistant): the screen says it connects, rather than asking to sign in and then
     * going away when a session it has loads the dashboard (a Mirror run, 2026-11-20).
     */
    val signinChecking: Boolean = false,
    /** Android reports no network, but Home Assistant answers on the dashboard's connection: there's no Wi-Fi to set up. */
    val homeAnswers: Boolean = false,
) {
    /** Every step that is done, by id ([SetupFlow.DONE] never is: it's where the screen ends). */
    val done: Set<String>
        get() = paneDone + listOfNotNull(
            SetupFlow.WIFI.takeIf { wifiDone }, SetupFlow.HA.takeIf { haDone },
            SetupFlow.SIGNIN.takeIf { signinDone }, SetupFlow.PANES.takeIf { panesDone },
        )
}

object SetupState {

    fun decide(i: SetupInputs, rules: SetupRules = SetupRules()): SetupDecision {
        val authUnavailableStuck = i.authUnavailableForMs >= rules.authUnavailableGraceMs
        val wantsSignin = !i.signedIn && !i.usePanelLogin && (i.onAuthPage || i.signedOut || i.signinMoved || authUnavailableStuck)
        val haEverRecorded = !i.addRequested && (i.haSeen || i.apiKeySet || i.haSkipped)

        val haDone = i.haKnown && haEverRecorded && !i.leftHome
        val pending = i.paneSteps.firstOrNull { !it.done }
        val panesDone = i.panesChosen || i.paneSteps.none { !it.done && !it.reopened }
        val pendingWanted = i.paneSteps.firstOrNull { (it.wanted || it.reopened) && !it.done }
        val ownPending = i.ownSteps.firstOrNull { !it.done }

        val reasons = ArrayList<String>(4)
        val locked = i.wifiSetupLocked && !i.neverSetUp
        val joining = i.improv.state == ImprovState.PROVISIONING || i.installer?.phase == InstallerWifi.Phase.CONNECTING
        // Improv's Allow prompt, the installer's join progress, and an explicit open from Settings live in the Wi-Fi step: no grace then.
        // Behind the PIN only the progress does: a failed join would bring the way in back to whoever is there.
        // While a set-up panel's Home Assistant still answers, Bluetooth setup that only started by itself doesn't count: it ends.
        val homeCounts = !i.online && i.input == Input.TOUCH && !i.neverSetUp && !locked
        val homeUp = homeCounts && i.homeAnsweredAgoMs == 0L
        val wifiSetupActive = i.wifiSetupRequested || joining ||
            (!locked && ((i.improv.running && !(homeUp && i.improv.byItself)) || (i.installer != null && i.installer.phase != InstallerWifi.Phase.CONNECTED)))
        // As good as a network, unless someone is setting up Wi-Fi. Once it's lost too, the grace starts.
        val homeAnswers = homeUp && !wifiSetupActive
        val online = i.online || homeAnswers
        val wifiDone = online
        val offlineForMs = if (homeCounts) minOf(i.offlineForMs, i.homeAnsweredAgoMs ?: Long.MAX_VALUE) else i.offlineForMs
        // A fresh panel has no network to wait for: show setup at once instead of a "waiting" screen.
        // Without touch, nothing waits for Wi-Fi it won't get: only this screen says how to set it up.
        val noTouchStuck = i.input == Input.NONE && !i.joinExpected
        if (!online && (wifiSetupActive || i.neverSetUp || (!locked && (offlineForMs >= rules.offlineGraceMs || noTouchStuck)))) reasons += "offline"
        if (online && !i.haKnown) reasons += "home assistant not found"
        // Not while the person signs in on Home Assistant's own login page ("Sign in on this panel instead"), from the tap
        // on, while that page loads too: Add it follows Sign in, so it asks once the page shows Home Assistant.
        val panelLoginOpen = i.usePanelLogin && !i.dashboardLoaded
        val haGrace = online && i.haKnown && !haEverRecorded && !i.haHelloThisProcess && !i.addRequested
        val askedHow = online && i.haKnown && i.addRequested
        if ((askedHow || haGrace && (i.uptimeMs >= rules.haGraceMs || i.addingBegan)) && !panelLoginOpen) reasons += "not added to home assistant"
        if (online && i.haKnown && wantsSignin) reasons += "sign-in needed"
        if (i.accountNotice || (wifiDone && i.signedIn && haDone && i.accountPending)) reasons += "panel_account"
        // Before Continue on Panes every pending step asks; after it, only those of panes that are on.
        val asking = if (i.panesChosen) pendingWanted else pending
        if (wifiDone && haDone && asking != null) reasons += asking.reason
        // The device's own come after, and not over Home Assistant's own login page while the person signs in there
        // (CodeRabbit on #513): they ask once the dashboard shows.
        else if (wifiDone && haDone && ownPending != null && !panelLoginOpen) reasons += ownPending.reason

        // Only "done" once it's actually known: a stored sign-in, or Wi-Fi is done, HA is known and nothing
        // asks for one. While a later step still waits (Add it, Panes, a pane's step), "not asked yet" isn't
        // enough: the screen would move on, then come back when HA's login page loads. It waits for the
        // dashboard to load without asking (a session it already has) or the panel's own login page.
        val laterWaiting = !haDone || !panesDone || pendingWanted != null || ownPending != null
        // Up, moments after it found Home Assistant: not done until the page shows
        // whether a sign-in is needed, so the screen doesn't move on, then come back when the login page loads.
        // Only once Home Assistant's address is known: until then the step finds it (its address field stays put).
        val loaded = i.dashboardLoaded && (i.dashboardDrawn || !i.addressIsNew)
        val signinUnknown = i.addressIsNew && i.haKnown && !i.signedIn && !loaded && !i.usePanelLogin && !wantsSignin &&
            i.uptimeMs < rules.signinCheckMs
        val signinDone = i.signedIn ||
            (wifiDone && i.haKnown && !wantsSignin && !signinUnknown && (!laterWaiting || loaded || i.usePanelLogin))
        val step = when {
            i.accountNotice -> SetupFlow.ACCOUNT
            !wifiDone -> SetupFlow.WIFI
            !signinDone -> SetupFlow.SIGNIN
            !haDone -> SetupFlow.HA
            i.accountPending && i.signedIn -> SetupFlow.ACCOUNT
            !panesDone -> SetupFlow.PANES
            pendingWanted != null -> pendingWanted.id
            ownPending != null -> ownPending.id
            else -> SetupFlow.DONE
        }
        // Once up, the screen stays until everything is done, so it doesn't flicker away between
        // steps (e.g. Wi-Fi joined, HA not discovered yet). It can't start on its own though.
        // Hidden for Home Assistant's login page, it comes back once that sign-in ends (#665). Not on the page's URL: right
        // after the tap it is still the dashboard's until the login page loads.
        val up = i.showing || (i.hidForPanelLogin && !i.usePanelLogin)
        // Offline behind the PIN it goes away instead of turning into Wi-Fi setup, and is up again once the network is back.
        val show = reasons.isNotEmpty() || (up && step != SetupFlow.DONE && !(locked && step == SetupFlow.WIFI))
        val paneDone = (i.paneSteps + i.ownSteps).filter { it.done }.map { it.id }.toSet()
        return SetupDecision(show, step, wifiDone, haDone, signinDone, reasons, WifiStep.improv(i.improv, i.input), panesDone, paneDone,
            haChecking = haGrace && i.uptimeMs < rules.haGraceMs && !i.addingBegan,
            signinChecking = show && step == SetupFlow.SIGNIN && signinUnknown, homeAnswers = homeAnswers)
    }

    /**
     * True when nothing shows this panel was ever set up: no Home Assistant known or recorded, no API
     * key, no skipped or answered steps, no sign-in. Such a panel skips the offline grace period.
     */
    fun neverSetUp(
        haKnown: Boolean, haSeen: Boolean, apiKeySet: Boolean, haSkipped: Boolean, paneStepDone: Boolean, signedIn: Boolean,
    ): Boolean = !(haKnown || haSeen || apiKeySet || haSkipped || paneStepDone || signedIn)

    /**
     * Any trace of an earlier setup: a known Home Assistant (saved dashboard URL or discovered), HA
     * added the panel or provisioned an API key, or the HA step was skipped. A step added in a later
     * build is marked done on a panel like that, so it never sees it. A fresh install has none of these.
     */
    fun setUpBefore(haKnown: Boolean, haSeen: Boolean, apiKeySet: Boolean, haSkipped: Boolean): Boolean =
        haKnown || haSeen || apiKeySet || haSkipped
}

/**
 * The setup screen holds Panes while Continue applies or after a refusal (SetupOverlay.holdsPanes), but
 * never over a lost Wi-Fi: Panes has no way to fix that, so the Wi-Fi step comes first, and Panes again
 * once the panel is back on.
 */
fun SetupDecision.holdingPanes(held: Boolean): SetupDecision =
    if (held && wifiDone) copy(show = true, step = SetupFlow.PANES) else this
