/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.radio.RadioFirmware
import dev.glassworks.radio.radioText
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ThreadRouterState
import dev.glassworks.radio.ZigbeeStack

/**
 * The follow-up card for the radio's active mode: what to do next in Home Assistant (or Zigbee2MQTT),
 * with a QR code where a phone helps, and the role's own buttons. One definition, two versions ([Place]):
 * the setup screen's radio step after Apply (short, RadioFollowUpView) and the kiosk settings menu's
 * Radio section (chips + panel, radio/ui/RadioSectionView). Pure (RadioFollowUpTest).
 *
 * Every button runs the same RadioController call as the Home Assistant entity it mirrors (`Radio mode`,
 * `Zigbee stack`, `Join/Leave Zigbee network`, `Leave Thread network`, `Thread dataset`). On the panel,
 * being physically there is the authorization, as for the radio allow-list in the same menu.
 */
object RadioFollowUp {

    enum class Place { SETUP, SETTINGS }

    /** What the card is drawn from. [mode] is the applied mode (RadioController.mode), not a highlighted one. */
    data class Facts(
        val mode: RadioMode,
        /** RadioController.statusText(). */
        val status: String,
        val helper: HelperFacts,
        val stack: ZigbeeStack,
        /** A Thread router network is stored (helper's yes/no); null when the helper doesn't say. */
        val threadStored: Boolean?,
        val thread: ThreadRouterState?,
        val haBase: String?,
        val panelIp: String?,
        val panelDetail: (() -> String)? = null,
        /** Whether this frame offers the S1's Aqara vs Silicon Labs zigbeed stack choice. */
        val stackChoiceSupported: Boolean = true,
        /** The mode before the last switch (RadioController.switchedFrom): where Cancel on the backup question goes back to. */
        val switchedFrom: RadioMode? = null,
    )

    /** The role buttons, with the HA button each one mirrors. */
    enum class Action(val copyKey: String, private val nameText: () -> String, private val busyText: () -> String) {
        ROUTER_JOIN("Join Zigbee network", { radioText("radio.joinZigbee") }, { radioText("radio.joining") }),       // zigbee_router_join
        ROUTER_LEAVE("Leave Zigbee network", { radioText("radio.leaveZigbee") }, { radioText("radio.leaving") }),     // zigbee_router_leave
        THREAD_LEAVE("Leave Thread network", { radioText("radio.leaveThread") }, { radioText("radio.leaving") }),     // thread_leave
        /** auth/ThreadJoin: the preferred network's dataset from Home Assistant (QR code for an admin sign-in if needed). */
        THREAD_JOIN_HA("Get it from Home Assistant", { radioText("radio.get") }, { radioText("radio.getting") });

        val label: String get() = nameText()
        val busyLabel: String get() = busyText()
    }

    /** Something the user asked for: a role button, a Zigbee stack, or (settings menu picker) a mode. */
    sealed class Request {
        data class Act(val action: Action) : Request()
        data class Stack(val stack: ZigbeeStack) : Request()
        /** A switch back is valid only while the agent is still waiting for [cancelBackupFor]. */
        data class Mode(val mode: RadioMode, val cancelBackupFor: RadioMode? = null) : Request()
        /**
         * The agent waits for the owner to confirm a Zigbee backup before it replaces the radio's firmware for [to]
         * ([backupWaiting]): Cancel switches back only if [back] is known and different from [to].
         */
        data class Backup(val to: RadioMode, val back: RadioMode?) : Request()
    }

    /**
     * A confirmation shown before [request] runs (the settings menu's centred dialog): [title], the
     * consequence in plain words ([body]), and the button: white "Switch", or red ([destructive]) "Leave".
     * [from] -> [to]: the roles a mode switch goes between (the dialog's icons), else null.
     */
    data class Ask(
        val request: Request,
        val title: String,
        val body: String,
        val button: String,
        val destructive: Boolean = false,
        val from: RadioMode? = null,
        val to: RadioMode? = null,
    ) {
        val text: String get() = "$title $body"
    }

    /** How the active role is doing, for the panel's status pill and the tile's dot. */
    enum class Health(private val nameText: () -> String) {
        OFF({ radioText("radio.off") }),
        RUNNING({ radioText("radio.running") }),
        JOINED({ radioText("radio.joined") }),
        WAITING({ radioText("radio.waiting") }),
        STARTING({ radioText("radio.starting") }),
        ERROR({ radioText("radio.error") });

        val label: String get() = nameText()
    }

    /** [Health] from RadioController's status (and the Thread router's parsed state). */
    fun health(f: Facts): Health {
        val s = f.status.trim()
        return when {
            f.mode == RadioMode.OFF -> if (s.startsWith("error")) Health.ERROR else Health.OFF
            s.startsWith("error") || s.contains("needs the root helper") -> Health.ERROR
            !s.startsWith("ok ") -> Health.STARTING // "applying …", "helper: …", "… applying…", no status yet
            f.mode == RadioMode.THREAD_ROUTER -> when {
                f.thread?.joined == true -> Health.JOINED
                else -> Health.WAITING
            }
            f.mode == RadioMode.ZIGBEE_ROUTER -> when {
                rawDetail(f).startsWith("in a network") -> Health.JOINED
                rawDetail(f).startsWith("router host error") -> Health.ERROR
                else -> Health.WAITING
            }
            else -> Health.RUNNING
        }
    }

    /** What a role does, for the tile preview (before it is turned on). */
    fun pitch(m: RadioMode): String = when (m) {
        RadioMode.OFF -> radioText("radio.pitchOff")
        RadioMode.ZIGBEE_TCP -> radioText("radio.pitchCoordinator")
        RadioMode.ZIGBEE_ROUTER -> radioText("radio.pitchZigbee")
        RadioMode.THREAD -> radioText("radio.pitchBorder")
        RadioMode.THREAD_ROUTER -> radioText("radio.pitchThread")
    }

    /** A refused mode switch (RadioController's status) in plain words. */
    fun refusedText(status: String): String = problem(status) ?: status

    private fun problem(status: String): String? = when {
        status.startsWith("error") -> failure(status)
        status.contains("needs the root helper v") ->
            radioText("radio.oldSystem")
        status.contains("needs the root helper") ->
            radioText("radio.helperNeeded")
        status.contains("firmware update is running") -> radioText("radio.updating")
        status.contains("is not offered on this panel") -> radioText("radio.notOffered")
        else -> null
    }

    data class Kv(val label: String, val value: String, val big: Boolean = false)
    data class Qr(val url: String, val caption: String)

    data class Card(
        val mode: RadioMode,
        val title: String,
        /** Paragraphs and numbered steps, in order. */
        val lines: List<String>,
        val kv: List<Kv> = emptyList(),
        val qr: Qr? = null,
        /** Live state of the role (router status, Thread role), or null. */
        val state: String? = null,
        /** Offer the Zigbee stack choice (Aqara / Silicon Labs). */
        val stackChoice: Boolean = false,
        /** A write-only Thread dataset field (settings menu only), behind a collapsed "Advanced" disclosure. */
        val datasetField: Boolean = false,
        val actions: List<Action> = emptyList(),
        /** A faint extra line under the card. */
        val note: String? = null,
        /** Settings: a large line instead of the title (the joined Thread network's name), and its second line. */
        val headline: String? = null,
        val subline: String? = null,
        /** Settings: a small neutral pill (the dataset state). */
        val badge: String? = null,
        /** Settings: the longer explanation behind "How does this work?". */
        val more: List<String> = emptyList(),
    )

    val DATASET_DISCLOSURE: String get() = radioText("radio.advanced")
    val DATASET_HINT: String get() =
        radioText("radio.datasetPath")
    val DATASET_KEY: String get() = radioText("radio.datasetWarning")

    /** Labels for the stack choice (short). */
    fun stackTitle(z: ZigbeeStack): String = when (z) {
        ZigbeeStack.AQARA -> radioText("radio.aqara")
        ZigbeeStack.SISDK -> radioText("radio.silabs")
    }

    /**
     * `Leave Thread network` is offered with helper v4: whenever the helper reports a stored Thread
     * router network (any mode, Off included, to clean up), or, when the helper doesn't say, in both
     * Thread modes. Never when the helper says nothing is stored.
     */
    fun showThreadLeave(f: Facts): Boolean = f.helper.canLeaveThread && when (f.threadStored) {
        true -> true
        false -> false
        null -> f.mode == RadioMode.THREAD || f.mode == RadioMode.THREAD_ROUTER
    }

    /** The part of RadioController's status after "ok <mode>: ", or the whole status otherwise. */
    private fun rawDetail(f: Facts): String {
        val prefix = "ok ${f.mode.label}: "
        return if (f.status.startsWith(prefix)) f.status.removePrefix(prefix) else f.status
    }

    fun statusDetail(f: Facts): String {
        if (health(f) != Health.ERROR) return displayDetail(f, rawDetail(f))
        // An ok bridge can still have a failed Zigbee router host.
        return problem(f.status.trim()) ?: failure(f.status)
    }

    // The two agents report prose, not error codes. Match the start of the detail: Android can
    // truncate it at 91 bytes and the controller can append notes or a different requested role.
    private val errorPrefixes by lazy {
        RadioFollowUp::class.java.getResourceAsStream("/dev/glassworks/radio/error-prefixes.txt")
            ?.bufferedReader()?.useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith('#') }
                    .map { it.substringBefore(' ') to it.substringAfter(' ') }.toList()
            }.orEmpty()
    }

    private fun failure(status: String): String {
        if (status.startsWith("error:") && '=' in status) return radioText("radio.fix.stop")
        val detail = status.substringAfter(": ", "")
        val key = errorPrefixes.firstOrNull { (_, prefix) -> detail.startsWith(prefix) }?.first
        return when (key) {
            null -> radioText("radio.failed")
            "role" -> radioText("radio.notOffered")
            "stack" -> radioText("radio.fix.stack", "stack" to radioText("radio.aqara"))
            "stock" -> radioText("radio.fix.stock", "image" to RadioFirmware.STOCK)
            else -> radioText("radio.fix.${key}")
        }
    }

    // The raw status drives health and action tracking. Render known states from their source data.
    private fun displayDetail(f: Facts, detail: String): String {
        if (radioText.language() == "en") return detail
        f.panelDetail?.let { return it() }
        val t = f.thread
        if (f.mode == RadioMode.THREAD_ROUTER && t != null && detail.startsWith(t.describe())) {
            return t.describe(panel = true) + detail.removePrefix(t.describe())
        }
        return detail
    }

    /**
     * The radio's line under its name on the Overview and in the nav: its role, then how it is doing, once
     * ("Thread router (repeater) · not on a Thread network yet"). RadioController's status repeats the role
     * after the helper's state word ("ok Thread router (repeater): …"), which is for `Radio status`, not here.
     */
    fun paneLine(f: Facts): String {
        if (health(f) == Health.ERROR) return RadioStep.modeLabel(f.mode) + " · " + statusDetail(f)
        val label = f.mode.label
        val s = f.status.trim()
        val state = s.substringBefore(' ').takeIf { it in HELPER_STATES }
        var rest = if (state != null) s.substringAfter(' ') else s
        if (rest.startsWith(label)) rest = rest.removePrefix(label).trimStart().removePrefix(":").trim()
        // The helper still runs another role: "ok Zigbee coordinator (TCP) (wanted Thread router (repeater))".
        val wanted = " (wanted $label)"
        if (state != null && wanted in rest) {
            val active = rest.replace(wanted, "")
            val mode = RadioMode.entries.firstOrNull { it.label == active }
            rest = radioText("radio.still", "mode" to (mode?.let(RadioStep::modeLabel) ?: active))
        } else {
            rest = displayDetail(f, rest)
        }
        val words = when (state) {
            "applying" -> rest.ifEmpty { radioText("radio.startingDetail") }
            else -> rest
        }
        return listOf(RadioStep.modeLabel(f.mode), words).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** The root helper's state words, first in its status (RadioReports.parseStatus). */
    private val HELPER_STATES = setOf("ok", "applying", "error")

    fun card(f: Facts, place: Place): Card {
        if (place == Place.SETUP) return setupCard(f)
        val leave = if (showThreadLeave(f)) listOf(Action.THREAD_LEAVE) else emptyList()
        val allowHint = radioText("radio.allowHint")
        return when (f.mode) {
            RadioMode.OFF -> Card(
                f.mode, radioText("radio.offTitle"), listOf(radioText("radio.offTip")),
                actions = leave,
                note = if (leave.isNotEmpty()) radioText("radio.stored") else null,
            )
            RadioMode.ZIGBEE_TCP -> {
                val add = RadioStep.zhaAddUrl(f.haBase)
                val sisdk = f.stackChoiceSupported && f.stack == ZigbeeStack.SISDK && f.helper.v4
                val kv = mutableListOf(Kv(radioText("radio.type"), "EZSP"), Kv(radioText("radio.serial"), RadioStep.zhaPath(f.panelIp)))
                var note: String? = null
                if (sisdk) {
                    kv += Kv(radioText("radio.adapter"), "ember")
                    kv += Kv(radioText("radio.port"), RadioStep.z2mPort(f.panelIp))
                    note = radioText("radio.otherHost")
                } else if (f.stackChoiceSupported && !f.helper.v4) {
                    note = radioText("radio.updateStack")
                }
                val more = buildList {
                    add(if (add != null) radioText("radio.addZhaDetailScan") else radioText("radio.addZhaDetail"))
                    if (f.stackChoiceSupported) add(radioText("radio.mqttDetail"))
                    add(allowHint)
                }
                Card(
                    f.mode, if (add != null) radioText("radio.addZhaScan") else radioText("radio.addZha"), emptyList(), kv,
                    qr = add?.let { Qr(it, radioText("radio.scanPair")) },
                    stackChoice = f.stackChoiceSupported && f.helper.v4,
                    actions = leave, note = note,
                    more = more,
                )
            }
            RadioMode.ZIGBEE_ROUTER -> {
                val add = RadioStep.zhaAddUrl(f.haBase)
                // In a network there's nothing left to join: what it says and offers is the way out.
                if (health(f) == Health.JOINED) Card(
                    f.mode, radioText("radio.joinedZigbee"), emptyList(),
                    state = statusDetail(f),
                    actions = listOf(Action.ROUTER_LEAVE) + leave,
                    more = listOf(radioText("radio.forgetZigbee")),
                ) else Card(
                    f.mode, radioText("radio.openZha"), emptyList(),
                    qr = add?.let { Qr(it, radioText("radio.scanJoin")) },
                    state = statusDetail(f),
                    actions = listOf(Action.ROUTER_JOIN, Action.ROUTER_LEAVE) + leave,
                    more = listOf(
                        if (add != null) radioText("radio.routerInfoScan") else radioText("radio.routerInfo"),
                        radioText("radio.forgetZigbee"),
                    ),
                )
            }
            RadioMode.THREAD -> {
                val add = RadioStep.otbrAddUrl(f.haBase)
                Card(
                    f.mode, if (add != null) radioText("radio.scanOtbr") else radioText("radio.addOtbr"),
                    listOf(radioText("radio.enterUrl")),
                    kv = listOf(Kv("URL", RadioStep.otbrUrl(f.panelIp), big = true)),
                    qr = add?.let { Qr(it, radioText("radio.scanOtbr")) },
                    actions = leave,
                    note = radioText("radio.ownNetwork"),
                    more = listOf(
                        radioText("radio.borderDetail"),
                        radioText("radio.extend"),
                        allowHint,
                    ),
                )
            }
            RadioMode.THREAD_ROUTER -> {
                val t = f.thread
                val more = listOf(
                    radioText("radio.datasetInfo"),
                    radioText("radio.paste", "warning" to DATASET_KEY),
                    radioText("radio.admin"),
                    radioText("radio.promotion"),
                )
                if (t?.joined == true) Card(
                    f.mode, "", emptyList(),
                    headline = t.network ?: radioText("radio.network"),
                    subline = when (t.role) {
                        "child" -> radioText("radio.child")
                        "leader" -> radioText("radio.leader")
                        else -> radioText("radio.router")
                    },
                    badge = radioText("radio.datasetSet"),
                    datasetField = true, actions = leave, more = more,
                ) else Card(
                    f.mode, radioText("radio.giveThread"),
                    listOf(radioText("radio.getDetail")),
                    // No network yet: the title says it all, and the one way forward is Get it from Home Assistant.
                    // A network but not in it yet (joining): Leave, to start over.
                    state = if (t?.dataset == true) t.describe(panel = true) else if (t == null) statusDetail(f) else null,
                    badge = if (t?.dataset == true) radioText("radio.joiningBadge") else radioText("radio.notJoined"),
                    note = DATASET_KEY,
                    datasetField = true,
                    actions = if (t?.dataset == true) leave else listOf(Action.THREAD_JOIN_HA), more = more,
                )
            }
        }
    }

    /**
     * The setup screen's version: calm and short, so it fits the step card (480 dp screen) without
     * scrolling. What to do and the QR code, the URL or serial path, the live state and the one button
     * the step needs (Join). The full explanation, the Zigbee stack choice, Leave buttons and notes are
     * in the settings menu's card and frames/aqara-s1-plus/docs/radio-guide.md.
     */
    private fun setupCard(f: Facts): Card = when (f.mode) {
        RadioMode.OFF -> Card(f.mode, radioText("radio.offTitle"), listOf(radioText("radio.later")))
        RadioMode.ZIGBEE_TCP -> {
            val add = RadioStep.zhaAddUrl(f.haBase)
            val kv = mutableListOf(Kv(radioText("radio.zhaPath"), RadioStep.zhaPath(f.panelIp)))
            if (f.stack == ZigbeeStack.SISDK && f.helper.v4) kv += Kv("Zigbee2MQTT", "ember · ${RadioStep.z2mPort(f.panelIp)}")
            Card(
                f.mode, radioText("radio.addRadio"),
                listOf(if (add != null) radioText("radio.zhaShortScan") else radioText("radio.zhaShort")),
                kv, qr = add?.let { Qr(it, radioText("radio.scanPair")) },
            )
        }
        RadioMode.ZIGBEE_ROUTER -> {
            val add = RadioStep.zhaAddUrl(f.haBase)
            Card(
                f.mode, radioText("radio.joinZigbeeTitle"),
                listOf(if (add != null) radioText("radio.openJoinScan") else radioText("radio.openJoin")),
                qr = add?.let { Qr(it, radioText("radio.scanJoin")) },
                state = statusDetail(f),
                actions = listOf(Action.ROUTER_JOIN),
            )
        }
        RadioMode.THREAD -> {
            val add = RadioStep.otbrAddUrl(f.haBase)
            Card(
                f.mode, radioText("radio.border"),
                listOf(
                    if (add != null) radioText("radio.scanBorder")
                    else radioText("radio.enterBorder"),
                ),
                kv = listOf(Kv("URL", RadioStep.otbrUrl(f.panelIp), big = true)),
                qr = add?.let { Qr(it, radioText("radio.scanOtbr")) },
                note = radioText("radio.borderNote"),
            )
        }
        RadioMode.THREAD_ROUTER -> {
            Card(
                f.mode, radioText("radio.joinThread"),
                listOf(radioText("radio.getDetail")),
                state = f.thread?.short() ?: statusDetail(f),
                actions = if (f.thread?.joined == true) emptyList() else listOf(Action.THREAD_JOIN_HA),
            )
        }
    }

    /**
     * The agent holds a switch to the mode in effect until the owner confirms a ZHA or Zigbee2MQTT backup
     * (`applying <mode>: confirm ZHA/Z2M backup in Settings`, RadioController.confirmBackup).
     */
    fun backupWaiting(f: Facts): Boolean =
        f.mode != RadioMode.OFF && f.status.trim().startsWith("applying ${f.mode.label}: $BACKUP_WAIT")

    /** The agent's words for [backupWaiting]. */
    const val BACKUP_WAIT = "confirm ZHA/Z2M backup"

    /** After a restart the previous role is unknown. Leave the switch waiting for an explicit choice. */
    fun backupRequest(f: Facts): Request.Backup =
        Request.Backup(f.mode, f.switchedFrom?.takeIf { it != f.mode })

    /** An old role's "ok … (wanted …)" is still applying, but an error for any role needs attention now. */
    fun switchSettled(target: RadioMode, status: String): Boolean =
        RadioStep.classify(target, true, status) != RadioStep.Result.APPLYING

    /** The confirmation [r] needs, or null when it runs at once. */
    fun ask(r: Request, f: Facts?): Ask? = when (r) {
        is Request.Act -> when (r.action) {
            Action.ROUTER_JOIN -> null
            Action.ROUTER_LEAVE -> Ask(r, radioText("radio.leaveZigbeeTitle"), radioText("radio.leaveZigbeeBody"), radioText("radio.leave"), destructive = true)
            Action.THREAD_LEAVE -> Ask(r, radioText("radio.leaveThreadTitle"), radioText("radio.leaveThreadBody"), radioText("radio.leave"), destructive = true)
            Action.THREAD_JOIN_HA -> null
        }
        is Request.Stack -> if (f != null && f.stack == r.stack) null else Ask(
            r, radioText("radio.switchStack", "stack" to stackTitle(r.stack)),
            if (f?.mode == RadioMode.ZIGBEE_TCP) radioText("radio.restartStack") else radioText("radio.reset"),
            radioText("radio.switch"),
        )
        is Request.Mode -> if (f != null && f.mode == r.mode) null else {
            // The short name, as the picker says it (#63 D3).
            val to = RadioStep.shortName(r.mode)
            Ask(
                r,
                if (r.mode == RadioMode.OFF) radioText("radio.turnOffTitle") else radioText("radio.switchTitle", "to" to to),
                switchConsequence(f?.mode, r.mode),
                if (r.mode == RadioMode.OFF) radioText("radio.turnOff") else radioText("radio.switch"),
                from = f?.mode, to = r.mode,
            )
        }
        is Request.Backup -> Ask(
            r, radioText("radio.backupAskTitle"),
            radioText("radio.backupAskBody", "mode" to RadioStep.shortName(r.to)) + " " +
                if (r.back != null) radioText("radio.backupAskBack", "mode" to RadioStep.shortName(r.back))
                else radioText("radio.backupAskWait"),
            radioText("radio.continue"), from = r.back, to = r.to,
        )
    }

    /** What a mode switch costs, in plain words. */
    fun switchConsequence(from: RadioMode?, to: RadioMode): String {
        val lose = when (from) {
            RadioMode.ZIGBEE_TCP -> radioText("radio.stopCoordinator")
            RadioMode.ZIGBEE_ROUTER -> radioText("radio.stopZigbee")
            RadioMode.THREAD -> radioText("radio.stopBorder")
            RadioMode.THREAD_ROUTER -> radioText("radio.stopThread")
            RadioMode.OFF, null -> null
        }
        val start = if (to == RadioMode.OFF) radioText("radio.stops") else if (from == RadioMode.OFF || from == null) radioText("radio.starts") else radioText("radio.restarts")
        return listOfNotNull(start, lose).joinToString(" ")
    }

    /**
     * Whether a role button's request ([action]) has run its course: the status moved on from [before], or it
     * waited long enough ([waitedMs]). Join and Leave have no answer of their own. The panel's card ([Flow])
     * and the Manage page's guard (RadioTwin.Guard) both ask this.
     */
    fun actDone(action: Action, status: String, before: String, waitedMs: Long): Boolean = when (action) {
        Action.ROUTER_JOIN -> (status != before && !status.contains(": joining")) || waitedMs > 120_000
        Action.ROUTER_LEAVE -> status != before || waitedMs > 30_000
        Action.THREAD_LEAVE -> status.contains("Thread network left") || status.contains("Thread leave") || waitedMs > 40_000
        // Runs on its own screen (setup/ThreadJoinOverlay): the button is free again at once.
        Action.THREAD_JOIN_HA -> true
    }

    /**
     * Inline confirmation and "request running" for one card. [press] returns the request to run now
     * (no confirmation needed) or null (it asks first, or something is already running). The host
     * calls [started] when it hands the request to RadioController, then [finish] with the outcome, or
     * [tick] with the status for requests that have no answer of their own (Join/Leave).
     */
    class Flow(private val clock: () -> Long = System::currentTimeMillis) {
        companion object {
            /** A switch whose agent never says it is applying it stops showing as starting after this. */
            const val SWITCH_LOST_MS = 60_000L
        }

        var asking: Ask? = null
            private set
        var running: Request? = null
            private set
        /** The last outcome, shown under the buttons; null = nothing to say. */
        var result: String? = null
            private set
        private var since = 0L
        private var before = ""

        /**
         * A mode switch the radio took and hasn't finished (#2823): from its answer until the agent reports that mode
         * running or failed ([settle]). The card shows it starting, and the picker keeps it lit.
         */
        var switching: RadioMode? = null
            private set
        private var switchSince = 0L

        fun press(r: Request, f: Facts?): Request? {
            if (running != null) return null
            val a = ask(r, f)
            if (a != null) { asking = a; result = null; return null }
            asking = null
            return r
        }

        /** The asked request, to run now. */
        fun confirm(): Request? {
            val a = asking ?: return null
            asking = null
            return if (running == null) a.request else null
        }

        fun cancel() { asking = null }

        fun dismissResult() { result = null }

        fun started(r: Request, status: String) {
            running = r; since = clock(); before = status; result = null
        }

        /** The request's own answer: null message = accepted (the status line tells the rest). */
        fun finish(message: String?) {
            val r = running
            running = null
            result = message
            if (r is Request.Mode) {
                switching = r.mode.takeIf { message == null }
                if (switching != null) switchSince = clock()
            }
        }

        /**
         * Ends [switching] with the radio as it is now ([f]): once its agent reports the mode running or failed
         * ([switchSettled]), once another mode is in effect (a later request from anywhere), or when the agent hasn't
         * even started on it after [SWITCH_LOST_MS].
         */
        fun settle(f: Facts) {
            val m = switching ?: return
            val s = f.status.trim()
            val lost = clock() - switchSince > SWITCH_LOST_MS && !s.startsWith("applying ${m.label}")
            if (f.mode != m || switchSettled(m, s) || lost) switching = null
        }

        /** Requests without an answer of their own end when the status says so (or after a while). */
        fun tick(status: String): Boolean {
            val r = running as? Request.Act ?: return false
            if (!actDone(r.action, status, before, clock() - since)) return false
            running = null
            result = when {
                r.action == Action.THREAD_LEAVE && status.contains("Thread network left") -> radioText("radio.threadLeft")
                r.action == Action.THREAD_JOIN_HA -> null
                status == before -> radioText("radio.noChange")
                else -> null
            }
            return true
        }
    }
}
