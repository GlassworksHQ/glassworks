/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.glassworks.esphome.ActionArg
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionResponse
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardDiagnostics
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The SIP intercom (#940): the panel answers and places calls with other panels, out of the box with no server
 * (#2289, [Panels]), and with a door station or phone system over the account the owner sets up. baresip does the SIP
 * and the audio ([NativeBaresip]); this wires it to the panel's overlay, its microphone and speaker claims, its
 * settings and its Home Assistant entities and actions.
 *
 * Home Assistant sees the call's state, who called last, a ring event and this panel's peer record (how other panels
 * find it), and gets actions to call, answer and hang up: all through the panel's ESPHome device, nothing installed
 * in Home Assistant.
 */
class IntercomShard(
    private val makeSip: () -> Sip = { NativeBaresip.load(); NativeBaresip() },
    private val makeNetwork: (Context) -> NetworkWatch = { DefaultNetworkWatch(it) },
    private val makeRinger: (Context, RingSound) -> Ringer = ::SystemRinger,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val makeCallStream: (ShardContext) -> CallStream = { c ->
        CallStream(AndroidStream(c.appContext, AudioManager.STREAM_VOICE_CALL), PrefsCallStreamStore(c.prefs)) { Log.i(TAG, it) }
    },
    /** This panel's key for calls between panels: in the Android Keystore, made once. */
    private val makeIdentity: (ShardContext) -> PanelIdentity = { KeystoreIdentity(it.prefs) },
    private val makeNetworkPanels: (Context) -> NetworkPanels = { c -> NsdNetworkPanels(c) { Log.i(TAG, it) } },
    private val makePairingUi: (ShardContext, IntercomCards, (Boolean) -> Unit) -> Pairing.Ui = ::PairingCards,
    /** The wall clock, which a call's proof is dated with. */
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val hasCamera: (Context) -> Boolean = { it.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) },
    private val makeRing: (ShardContext, () -> Unit) -> RingSettings = ::androidRing,
    /** What everything else is timed with. */
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    /** How often a pairing that ran out is looked for, besides once when an answer is due ([replyMs]). */
    private val expireEveryS: Long = 5L,
    private val replyMs: Long = Pairing.REPLY_MS + 100,
) : Shard {
    private lateinit var shard: ShardContext
    private lateinit var thread: ScheduledThreadPoolExecutor
    private lateinit var commands: ExecutorService
    /** Asks Home Assistant for the other panels' peer entities: a round trip, kept off [thread]. */
    private lateinit var lookups: ExecutorService
    private lateinit var network: NetworkWatch
    @Volatile private var sip: Sip? = null
    @Volatile private var calls: Calls? = null
    /** Calls between panels; null until baresip runs, or if this panel's key couldn't be made. */
    @Volatile private var panels: Panels? = null
    private var networkPanels: NetworkPanels? = null
    /** Where a pairing stands, for the settings, and since when they say it. Written on [thread]. */
    @Volatile private var pairingLine: Panels.Line? = null
    private var lineAt = -SETTLE_MS
    /** What's asked or said about a panel being removed, and since when. */
    @Volatile private var removal: Panels.Removal? = null
    private var removalAt = -SETTLE_MS
    /** The rows with Call as they were last shown, and since when they stand like that. */
    private var callRows: List<String> = emptyList()
    @Volatile private var callRowsAt = -SETTLE_MS
    private lateinit var cards: IntercomCards
    /** The ring plays for the owner to hear ([Calls.tryRing]). */
    @Volatile private var tryingRing = false
    /** When Home Assistant was last asked for the other panels ([elapsedMs]); on [thread]. */
    private var askedHa = 0L
    @Volatile private var screen: OverlayCallScreen? = null
    private var camera: PanelCamera? = null
    private lateinit var callStream: CallStream
    private lateinit var volume: CallVolume
    private lateinit var ringSettings: RingSettings
    @Volatile private var ringer: Ringer? = null
    private lateinit var retry: RegistrationRetry
    /** What the settings page says about the account. */
    @Volatile private var status: Status = Status.NotSetUp
    private var entities: List<ApiEntity> = emptyList()
    private lateinit var ring: EventEntity
    private lateinit var callAction: EventEntity

    private sealed class Status {
        object NotSetUp : Status()
        object Registering : Status()
        object Registered : Status()
        data class Failed(val why: String) : Status()
        object Unavailable : Status()
    }

    override fun start(context: ShardContext) {
        shard = context
        // A retry or a poll still waiting when the shard stops is dropped, not waited for: stop stays quick.
        thread = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "intercom") }.apply {
            executeExistingDelayedTasksAfterShutdownPolicy = false
            removeOnCancelPolicy = true
        }
        commands = Executors.newSingleThreadExecutor { r -> Thread(r, "intercom-commands") }
        lookups = Executors.newSingleThreadExecutor { r -> Thread(r, "intercom-lookups") }
        ringSettings = makeRing(context) { post(::showSettings) }
        cards = IntercomCards({ shard.overlays }, elapsedMs)
        makeEntities()
        showSettings()
        callStream = makeCallStream(context)
        volume = CallVolume(context.volume, apply = { g -> sip?.playbackGain(g) }, shown = { l -> screen?.volume(l) })
        // A call stream the app died with at full goes back first. Loading and starting baresip take a moment: off the
        // main thread, as start must return quickly.
        retry = RegistrationRetry(
            schedule = { delay, action ->
                try { thread.schedule({ action() }, delay, TimeUnit.MILLISECONDS) } catch (e: RejectedExecutionException) { /* stopping */ }
            },
            register = { sip?.register() },
            log = { Log.i(TAG, it) },
        )
        thread.execute {
            callStream.restore()
            ringSettings.end()
            ringSettings.own.resume()
        }
        thread.execute(::startSip)
        lookups.execute {
            ringSettings.load()
            post(::showSettings)
        }
    }

    private fun startSip() {
        val s = try {
            makeSip()
        } catch (e: LinkageError) {
            Log.w(TAG, "the native libraries didn't load", e)
            status = Status.Unavailable
            showSettings()
            return
        }
        val err = s.start(SipConfig.config(sdk))
        if (err != 0) {
            Log.w(TAG, "baresip didn't start ($err)")
            status = Status.Unavailable
            showSettings()
            return
        }
        sip = s
        volume.start()
        val screen = OverlayCallScreen(shard, cards, commands, { calls!! }, volume) { calls?.closedFromFrame() }
        this.screen = screen
        val panels = startPanels(s)
        val camera = PanelCamera(shard.camera, wanted = { shard.prefs.getBoolean(CAMERA, false) }, preview = screen::selfView, log = { Log.i(TAG, it) })
        this.camera = camera
        val ringer = makeRinger(shard.appContext, ringSettings)
        this.ringer = ringer
        calls = Calls(
            s, shard.microphone, shard.speaker, screen, ringer, thread,
            changed = {
                shard.publishStates()
                publishDiagnostics()
            },
            rang = { shard.sendEvent(ring, RING) },
            log = { Log.i(TAG, it) },
            registration = { ok, why ->
                status = if (ok) Status.Registered else Status.Failed(why)
                showSettings()
                retry.result(ok, why)
            },
            audio = { open -> if (open) callStream.raise() else callStream.restore() },
            gate = panels,
            camera = camera,
            actionConfig = ::actionConfig,
            actionPressed = { shard.sendEvent(callAction, PRESS) },
            onDiagnostics = { publishDiagnostics(it) },
            later = { ms, action ->
                try { thread.schedule({ action() }, ms, TimeUnit.MILLISECONDS) } catch (e: RejectedExecutionException) { /* stopping */ }
            },
            why = { end, name -> shard.words(end.key, "name" to name) },
            tried = { ringing, problem ->
                if (problem != null) shard.settings.finished(RingSettings.TRY, problem(problem), ok = false)
                if (tryingRing != ringing) {
                    tryingRing = ringing
                    showSettings()
                }
            },
        )
        network = makeNetwork(shard.appContext)
        network.start({ ips ->
            post {
                lastIps = ips
                bindAgain = 0
                bind()
                retry.addresses(ips)
                ringSettings.own.resume()
                panels?.let { p ->
                    p.addresses(ips)
                    publish(p)
                }
            }
        }, { post { retry.validated() } })
        if (panels != null) {
            thread.scheduleWithFixedDelay({ askHomeAssistant() }, 0, HA_EVERY_S, TimeUnit.SECONDS)
            thread.scheduleWithFixedDelay({ panels.pairing.expire() }, expireEveryS, expireEveryS, TimeUnit.SECONDS)
        }
        applyAccount()
    }

    /**
     * On [thread]: the panel-to-panel side (#2289). This panel's key, its agent for calls from other panels (alongside
     * any server account), and the [Panels] that decide who may ring. Null, with server calls still working, if the
     * key can't be made.
     */
    // Anything at all: the Keystore and its vendor providers throw what they like, and whatever fails here must leave
    // server calls as they were.
    @Suppress("TooGenericExceptionCaught")
    private fun startPanels(s: Sip): Panels? {
        val identity = try {
            makeIdentity(shard)
        } catch (e: Exception) {
            Log.w(TAG, "no key for calls between panels", e)
            return null
        }
        val cards = makePairingUi(shard, cards) { yes -> post { answerPairing(yes) } }
        // The cards, and the same in the settings: a card stays below them while they're open.
        val w = shard.words
        val ui = object : Pairing.Ui {
            override fun contacting(address: String) {
                pairing(Panels.Line(w("intercom.pair.contacting", "address" to address), Panels.Waits.THERE))
                cards.contacting(address)
            }
            override fun confirmThere(name: String, code: String) {
                pairing(Panels.Line(w("intercom.pair.there", "name" to name, "code" to PairingCards.spaced(code)), Panels.Waits.THERE))
                cards.confirmThere(name, code)
            }
            override fun askHere(name: String, code: String) {
                pairing(Panels.Line(w("intercom.pair.here", "name" to name, "code" to PairingCards.spaced(code)), Panels.Waits.HERE))
                cards.askHere(name, code)
            }
            override fun done(name: String?, outcome: Pairing.Outcome) {
                val text = PairingCards.doneText(w, name, outcome)
                // The one under way goes on, and keeps its buttons and its card.
                if (outcome == Pairing.Outcome.BUSY) return besides(text)
                over(text)
                cards.done(name, outcome)
            }
        }
        // Anything here failing (the key's fingerprint, the saved panels, DNS-SD) leaves server calls as they were:
        // the panel account goes again, and the shard runs without calls between panels.
        var agent = false
        return try {
            val p = Panels(identity, shard.prefs, { shard.words }, ::myName, { sip }, { nowMs() / 1000 }, elapsedMs, ui) { Log.i(TAG, it) }
            val err = s.local(SipConfig.panelAor(myName()))
            if (err != 0) {
                Log.w(TAG, "the panel-to-panel account didn't start ($err)")
                return null
            }
            agent = true
            panels = p
            publish(p)
            p
        } catch (e: Exception) {
            Log.w(TAG, "calls between panels couldn't start", e)
            panels = null
            networkPanels?.let { n -> runCatching { n.stop() } }
            networkPanels = null
            if (agent) s.local(null)
            null
        }
    }

    private fun pairing(line: Panels.Line?) {
        pairingLine = line
        lineAt = elapsedMs()
        showSettings()
    }

    /** On [thread]: a pairing is over, as [text] says. Its question's row stays and puts that away ([Panels.rows]). */
    private fun over(text: String) {
        val before = pairingLine
        pairing(when (before?.waits) {
            Panels.Waits.THERE -> Panels.Line(text, ok = Panels.PAIR_CANCEL)
            // Nobody answered here: the question had two rows, and the second's place is kept.
            Panels.Waits.HERE -> Panels.Line(text, ok = answered ?: Panels.PAIR_YES, below = if (answered == null) shard.words("intercom.pair.start_again") else null)
            else -> Panels.Line(text, ok = before?.ok, below = before?.below)
        })
    }

    /** On [thread]: says [text] where a panel is added, above the pairing that's under way, if there is one. */
    private fun besides(text: String) {
        val now = pairingLine
        pairing(if (now == null || now.waits == Panels.Waits.NOTHING) Panels.Line(text, ok = now?.ok, below = now?.below)
            else Panels.Line(text + "\n" + now.text.substringAfterLast('\n'), now.waits, now.ok))
    }

    /** The row the person answered with, while that's being done. */
    private var answered: String? = null

    /** On [thread]: this panel's person confirmed or declined, on the card or in the settings. */
    private fun answerPairing(yes: Boolean) {
        answered = if (yes) Panels.PAIR_YES else Panels.PAIR_NO
        panels?.pairing?.answer(yes)
        answered = null
    }

    /**
     * On [thread]: the row under Add a panel was tapped. Whatever it says came there a moment ago doesn't count: the tap was
     * for what stood there before, or the second of two.
     */
    private fun pairingTapped(key: String) {
        val line = pairingLine ?: return
        if (elapsedMs() - lineAt < SETTLE_MS) return
        when {
            key == line.ok -> pairing(null)
            key == Panels.PAIR_CANCEL -> if (line.waits == Panels.Waits.THERE) panels?.pairing?.cancel()
            line.waits == Panels.Waits.HERE -> answerPairing(key == Panels.PAIR_YES)
        }
    }

    /** The panel's addresses as the network watch last gave them, and how many times binding them has failed since. */
    private var lastIps: List<String> = emptyList()
    private var bindAgain = 0

    /**
     * On [thread]: hands baresip the addresses. Binding can fail for a moment (a port another socket still holds, just
     * after a start), which leaves the panel deaf to calls until the next network change, so it tries again: 1, 2, 4…
     * up to 60 s apart, until it works or the addresses change. [stop] drops a try still waiting (the thread's
     * delayed tasks don't run after its shutdown), and so does turning the shard off, which stops it.
     */
    private fun bind() {
        val s = sip ?: return
        val ips = lastIps
        val err = s.addresses(ips)
        if (err == 0 || ips.isEmpty()) {
            bindAgain = 0 // the next failure starts at 1 s again
            return
        }
        val delayS = minOf(1L shl minOf(bindAgain, 6), BIND_MAX_S)
        bindAgain++
        Log.w(TAG, "binding the panel's addresses failed ($err); again in ${delayS}s")
        try {
            thread.schedule({ if (lastIps === ips) bind() }, delayS, TimeUnit.SECONDS)
        } catch (e: RejectedExecutionException) { /* stopping */ }
    }

    /** The name other panels show for this one: the panel's own, as Home Assistant knows it. */
    private fun myName(): String = shard.device.friendlyName.ifBlank { shard.device.name }

    /** On [thread]: this panel's record changed (its addresses): DNS-SD again, and Home Assistant's peer entity. */
    private fun publish(p: Panels) {
        networkPanels?.stop()
        val n = networkPanels ?: makeNetworkPanels(shard.appContext).also { networkPanels = it }
        n.start(p.me()) { records -> post { panels?.network(records); showSettings() } }
        shard.publishStates()
        showSettings()
    }

    /**
     * On [thread]: asks Home Assistant for the other panels' peer entities, once a minute and when it connects, never
     * more than once in [HA_MIN_MS]. The round trip runs on [lookups]; what it finds comes back here.
     */
    private fun askHomeAssistant() {
        val p = panels ?: return
        val now = elapsedMs()
        if (askedHa != 0L && now - askedHa < HA_MIN_MS) return
        askedHa = now
        try {
            lookups.execute {
                // Couldn't ask (PeerDirectory.list's contract): keep what Home Assistant last said.
                val values = try {
                    shard.peers.list().map { it.value }
                } catch (e: java.io.IOException) {
                    return@execute
                } catch (e: IllegalStateException) {
                    return@execute
                }
                post { p.homeAssistant(values); showSettings() }
            }
        } catch (e: RejectedExecutionException) { /* stopping */ }
    }

    /**
     * Calls another panel: the one path for the settings' Call button and Home Assistant's `call` with its name.
     * Runs off [thread] ([Calls.dialPanel] waits for it).
     */
    internal fun callPanel(entry: PanelDirectory.Entry): Calls.Problem? {
        val c = calls ?: return Calls.Problem(NOT_RUNNING)
        val p = panels ?: return Calls.Problem(NOT_RUNNING)
        if (entry.addresses.isEmpty()) return Calls.Problem(NO_ADDRESS)
        return c.dialPanel(entry.name, entry.id, p.uri(entry), p.signer(entry))
    }

    /** On [thread]: the account from the settings, or none. The password comes from the secrets, alone. */
    private fun applyAccount() {
        val s = sip ?: return
        val aor = SipConfig.aor(account())
        status = if (aor == null) Status.NotSetUp else Status.Registering
        retry.accountChanged()
        val err = s.account(aor, if (aor == null) null else shard.secrets.get(ACCOUNT))
        if (err != 0) status = Status.Failed("($err)")
        // No answer comes from the registrar then: the retry hears the outcome here.
        if (aor == null || err != 0) retry.result(false, if (aor == null) "" else "[$err]")
        showSettings()
    }

    private fun account() = SipConfig.Account(
        server = shard.prefs.getString(SERVER, "").orEmpty(),
        user = shard.prefs.getString(ACCOUNT, "").orEmpty(),
        displayName = shard.prefs.getString(DISPLAY_NAME, "").orEmpty(),
    )

    /**
     * Runs [block] on the intercom's thread; dropped once [stop] has shut it down, so a network callback or setting
     * that arrives while the shard stops can't throw on Android's thread.
     */
    private fun post(block: () -> Unit) {
        try { thread.execute(block) } catch (e: java.util.concurrent.RejectedExecutionException) { /* stopping */ }
    }

    override fun stop() {
        val started = System.nanoTime()
        // Here on the main thread, and first: should the intercom's thread hang, no card is left that tries to come back.
        if (::cards.isInitialized) cards.stop()
        screen?.dismiss()
        commands.shutdownNow()
        lookups.shutdownNow()
        // On the intercom's thread, after a start that may still be going: the call ends and its claims go, then the
        // network watch and DNS-SD, then baresip.
        thread.execute {
            calls?.endNow()
            camera?.shutdown()
            camera = null
            calls = null
            ringer = null
            ringSettings.own.stop()
            screen = null
            panels = null
            callStream.restore()
            ringSettings.end()
            if (::network.isInitialized) network.stop()
            networkPanels?.stop()
            networkPanels = null
            sip?.stop()
            sip = null
        }
        thread.shutdown()
        if (!thread.awaitTermination(STOP_WAIT_S, TimeUnit.SECONDS)) Log.w(TAG, "the intercom took over ${STOP_WAIT_S}s to stop")
        else Log.i(TAG, "stopped in ${(System.nanoTime() - started) / 1_000_000} ms")
    }

    override fun entities(): List<ApiEntity> =
        if (entities.isNotEmpty() && actionCaller().isNotEmpty()) entities + callAction else entities

    private fun actionCaller() = shard.prefs.getString(ACTION_CALLER, "").orEmpty().trim()

    private fun actionConfig(peer: String): CallAction.Config? {
        if (!SipConfig.matchesCaller(peer, actionCaller())) return null
        val label = shard.prefs.getString(ACTION_LABEL, "").orEmpty().trim().ifEmpty { shard.words("intercom.action.default") }
        return CallAction.Config(label, shard.prefs.getString(ACTION_WHEN, CallAction.BOTH).orEmpty())
    }

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.LanguageChanged -> showSettings()
            is ShardEvent.SettingChanged -> when (event.key) {
                SERVER, ACCOUNT, DISPLAY_NAME -> post(::applyAccount)
                ACTION_CALLER -> shard.entitiesChanged()
                RingSettings.TONE -> calls?.ringtoneChanged()
                RingSettings.VOLUME -> post { ringer?.volume() }
                OwnSound.ADDRESS -> post { ringSettings.own.set() }
                Panels.ADD -> post(::addPanel)
                CAMERA -> {
                    if (!shard.prefs.getBoolean(CAMERA, false)) calls?.cameraOff()
                    post(::showSettings)
                }
            }
            is ShardEvent.ButtonPressed -> pressed(event.key)
            is ShardEvent.HomeAssistantConnected -> post(::askHomeAssistant)
            // Its own claim raises this when the pictures stop: the privacy switch went on, or another app took the camera.
            is ShardEvent.ClaimHeld -> if (event.claim == Claim.Kind.CAMERA && event.held) calls?.cameraTaken()
            is ShardEvent.VolumeGain -> if (::volume.isInitialized) volume.changed(event.level)
            else -> {}
        }
    }

    /** A Panels row's button: Call runs off [thread] (it waits for the call to be placed), Remove on it. */
    private fun pressed(key: String) {
        if (key == Panels.PAIR_YES || key == Panels.PAIR_NO || key == Panels.PAIR_CANCEL) return post { pairingTapped(key) }
        if (key == RingSettings.TRY) return calls?.tryRing() ?: Unit
        val p = panels ?: return
        if (key.startsWith(Panels.REMOVE_NOW)) return post { removeTapped(key) }
        val (kind, entry) = p.button(key) ?: return
        entry ?: return
        when (kind) {
            Panels.CALL -> try {
                // The rows moved under the finger, by themselves or after the tap before this one: whose Call was meant?
                if (elapsedMs() - callRowsAt < SETTLE_MS) return shard.settings.finished(key, shard.words("intercom.panels.moved"), ok = false)
                // On the row that was tapped: a card would be under the settings. Once the call is placed, its card closes them.
                commands.execute { callPanel(entry)?.let { shard.settings.finished(key, problem(it), ok = false) } }
            } catch (e: RejectedExecutionException) { /* stopping */ }
            // The same row asks and, while it asks, keeps. The second of two quick taps does neither.
            Panels.REMOVE -> post {
                if (elapsedMs() - removalAt < SETTLE_MS) return@post
                removing(if (removal?.id == entry.id && removal?.done == false) null else Panels.Removal(entry.id, entry.name))
            }
        }
    }

    private fun removing(next: Panels.Removal?) {
        removal = next
        removalAt = elapsedMs()
        showSettings()
    }

    /** On [thread]: Remove after the question, or the OK once it's done. Without the question, a key does nothing. */
    private fun removeTapped(key: String) {
        val now = removal?.takeIf { key == Panels.REMOVE_NOW + Panels.key(it.id) } ?: return
        if (elapsedMs() - removalAt < SETTLE_MS) return
        if (now.done) return removing(null)
        if (panels?.remove(now.id) != true) return shard.settings.finished(key, shard.words("intercom.problem.failed"), ok = false)
        removing(Panels.Removal(now.id, now.name, done = true))
    }

    /** On [thread]: "Add a panel" was saved. Pairing starts, or the line under the field says why not. The field empties. */
    private fun addPanel() {
        val p = panels ?: return
        val text = shard.prefs.getString(Panels.ADD, "").orEmpty()
        if (text.isBlank()) return
        shard.prefs.edit().remove(Panels.ADD).apply()
        if (!p.add(text)) return besides(shard.words("intercom.panels.add_invalid"))
        // On time, and not only at the next look.
        try {
            thread.schedule({ panels?.pairing?.expire() }, replyMs, TimeUnit.MILLISECONDS)
        } catch (e: RejectedExecutionException) { /* stopping */ }
        showSettings()
    }

    /** Made once per start: Home Assistant keeps an entity's name from when it first saw it. */
    private fun makeEntities() {
        val w = shard.words
        val state = TextSensorEntity(shard.objectId("call_state"), w("intercom.entity.state"), "mdi:phone") {
            calls?.state?.word ?: Calls.State.Idle.word
        }
        val last = TextSensorEntity(shard.objectId("last_caller"), w("intercom.entity.last_caller"), "mdi:account-voice") { calls?.lastCaller }
        ring = EventEntity(shard.objectId("ring"), w("intercom.entity.ring"), "mdi:doorbell", deviceClass = "doorbell", eventTypes = listOf(RING))
        callAction = EventEntity(shard.objectId("call_action"), w("intercom.entity.action"), "mdi:gesture-tap-button",
            deviceClass = "button", eventTypes = listOf(PRESS))
        // Another panel's name first, then a SIP user or URI on the account's server.
        val call = ApiAction(shard.objectId("call"), listOf(ActionArg("target", ActionArgType.STRING)), ActionResponse.STATUS) { c ->
            val c2 = calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))
            val target = c.string("target")
            when (val found = panels?.directory?.byName(target) ?: PanelDirectory.Found.None) {
                is PanelDirectory.Found.One -> callPanel(found.entry)?.let { throw IllegalStateException(problem(it)) }
                is PanelDirectory.Found.Several -> throw IllegalArgumentException(problem(Calls.Problem(SEVERAL_PANELS)))
                PanelDirectory.Found.None -> {
                    val uri = SipConfig.target(target, account().server)
                        ?: throw IllegalArgumentException(problem(Calls.Problem(NOT_A_TARGET)))
                    c2.dial(uri)?.let { throw IllegalStateException(problem(it)) }
                }
            }
            null
        }
        val answer = ApiAction(shard.objectId("answer"), supportsResponse = ActionResponse.STATUS) {
            (calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))).answer(here = false)?.let { throw IllegalStateException(problem(it)) }
            null
        }
        val hangUp = ApiAction(shard.objectId("hang_up"), supportsResponse = ActionResponse.STATUS) {
            (calls ?: throw IllegalStateException(problem(Calls.Problem(NOT_RUNNING)))).hangUp()?.let { throw IllegalStateException(problem(it)) }
            null
        }
        // How other panels find this one through Home Assistant: on by default, as a diagnostic.
        val peer = TextSensorEntity(shard.objectId("peer"), w("intercom.entity.peer"), "mdi:lan",
            category = EntityCategory.DIAGNOSTIC, disabledByDefault = false) { panels?.me()?.format() }
        entities = listOf(state, last, ring, call, answer, hangUp, peer)
    }

    /** A problem in the panel's language, as Home Assistant shows an action's error. */
    private fun problem(p: Calls.Problem): String = shard.words("intercom.problem.${p.key}", "code" to p.code)

    private fun showSettings() {
        val w = shard.words
        val p = panels
        val (line, state) = when (val s = status) {
            Status.NotSetUp -> if (p != null) w("intercom.status.panels_only") to ShardStatus.State.OK
                else w("intercom.status.not_set_up") to ShardStatus.State.PROBLEM
            Status.Registering -> w("intercom.status.registering") to ShardStatus.State.WORKING
            Status.Registered -> w("intercom.status.registered") to ShardStatus.State.OK
            is Status.Failed -> w("intercom.status.failed", "why" to s.why.take(80)) to ShardStatus.State.PROBLEM
            Status.Unavailable -> w("intercom.status.unavailable") to ShardStatus.State.PROBLEM
        }
        // The same line, on the Shards page (#2492).
        shard.status.show(line, state)
        publishDiagnostics()
        val rows = p?.rows(pairingLine, removal).orEmpty()
        rowsMoved(rows)
        // The ring's settings start with a line that does nothing, and come before the camera's switch: a row of a pairing
        // that's over makes way for that line, never for a switch.
        shard.settings.show(rows + ringSettings.settings(tryingRing) + listOfNotNull(
            cameraSetting(),
        ) + listOf(
            Setting.Note(w("intercom.server.heading")),
            Setting.Note(line),
            Setting.Text(SERVER, w("intercom.server.title"), w("intercom.server.detail"), "", SettingEntity.DISABLED_BY_DEFAULT),
            Setting.SignIn(ACCOUNT, w("intercom.account.title")),
            Setting.Text(DISPLAY_NAME, w("intercom.display_name.title"), w("intercom.display_name.detail"), "", SettingEntity.DISABLED_BY_DEFAULT),
            Setting.Note(w("intercom.beta")),
            Setting.Note(w("intercom.action.heading")),
            Setting.Text(ACTION_CALLER, w("intercom.action.caller"), w("intercom.action.caller_detail"), "", SettingEntity.NONE),
            Setting.Text(ACTION_LABEL, w("intercom.action.label"), w("intercom.action.label_detail"), w("intercom.action.default"), SettingEntity.NONE),
            Setting.Choice(ACTION_WHEN, w("intercom.action.when"), "", listOf(
                Setting.Option(CallAction.BOTH, w("intercom.action.both")),
                Setting.Option(CallAction.RINGING, w("intercom.action.ringing")),
                Setting.Option(CallAction.IN_CALL, w("intercom.action.in_call")),
            ), CallAction.BOTH, SettingEntity.NONE),
        ))
    }

    /** Notes when a Call row last came, went or moved. The first list doesn't count: nobody has seen one before it. */
    @Synchronized private fun rowsMoved(rows: List<Setting>) {
        val now = rows.mapIndexedNotNull { i, s -> (s as? Setting.Button)?.takeIf { it.key.startsWith(Panels.CALL) }?.let { "$i ${it.key}" } }
        if (now == callRows) return
        if (callRows.isNotEmpty()) callRowsAt = elapsedMs()
        callRows = now
    }

    /**
     * Publishes redacted, machine-readable SIP and video call diagnostics through [ShardContext.diagnostics] (#4812).
     * Exposes no credentials, caller names/URIs, SDP, audio, video frames, or door controls.
     */
    private fun publishDiagnostics(video: Calls.VideoDiagnostics = calls?.diagnostics ?: Calls.VideoDiagnostics()) {
        if (!::shard.isInitialized || shard.apiVersion < 2) return
        val regStatus = status
        val regCode = when (regStatus) {
            Status.NotSetUp -> "not_configured"
            Status.Registering -> "registering"
            Status.Registered -> "registered"
            is Status.Failed -> "failed"
            Status.Unavailable -> "unavailable"
        }
        val callState = calls?.state?.word ?: Calls.State.Idle.word
        val diagState = when {
            regStatus is Status.Failed || regStatus is Status.Unavailable || (regStatus is Status.NotSetUp && panels == null) || video.isProblem -> ShardStatus.State.PROBLEM
            regStatus is Status.Registering || callState == "ringing" || callState == "calling" -> ShardStatus.State.WORKING
            else -> ShardStatus.State.OK
        }
        val summary = when {
            video.scope != "none" && video.audioEstablished -> "video_${video.diagnosis}"
            regStatus is Status.NotSetUp && panels != null -> "panels_only"
            else -> regCode
        }
        val fields = linkedMapOf(
            "sip_registration" to regCode,
            "panels_ready" to (panels != null).toString(),
            "call_state" to callState,
            "call_scope" to video.scope,
            "call_direction" to video.direction,
            "audio_established" to video.audioEstablished.toString(),
            "video_offered" to video.videoOffered.toString(),
            "video_direction" to video.videoDirection,
            "video_packets_received" to video.packetsReceived.toString(),
            "video_packets_dropped" to video.packetsDropped.toString(),
            "video_surface_attached" to video.surfaceAttached.toString(),
            "video_decoder_configured" to video.decoderConfigured.toString(),
            "video_first_frame_displayed" to video.firstFrameDisplayed.toString(),
            "video_width" to video.width.toString(),
            "video_height" to video.height.toString(),
            "video_diagnosis" to video.diagnosis,
        )
        if (regStatus is Status.Failed && regStatus.why.isNotBlank()) {
            val cleaned = regStatus.why.replace(SIP_URI, "<sip-uri>").take(60)
            fields["sip_registration_detail"] = cleaned
        }
        try {
            shard.diagnostics.publish(ShardDiagnostics.Snapshot(DIAGNOSTICS_SCHEMA, diagState, summary, fields))
        } catch (_: LinkageError) {
            // Earlier apiVersion=2 dev host without ShardContext.diagnostics: keep Intercom running without failing start.
        }
    }

    /**
     * Whether calls may show this panel's camera: off until the owner turns it on, here or on Manage only. It isn't an
     * entity: letting others see into a room is for someone who's in the house to decide, not an automation.
     */
    private fun cameraSetting(): Setting? {
        if (!hasCamera(shard.appContext)) return null
        val w = shard.words
        val detail = if (shard.camera.isAvailable) "intercom.camera.detail" else "intercom.camera.unavailable"
        return Setting.Switch(CAMERA, w("intercom.camera.title"), w(detail), default = false, entity = SettingEntity.NONE)
    }

    private companion object {
        /** The ring's settings on a real panel. */
        private fun androidRing(c: ShardContext, changed: () -> Unit): RingSettings {
            val stream = AndroidStream(c.appContext, AudioManager.STREAM_RING)
            return RingSettings(
                c.prefs, { c.words }, stream,
                CallStream(stream, PrefsCallStreamStore(c.prefs, PrefsCallStreamStore.RING), "ring") { Log.i(TAG, it) },
                OwnSound(c.prefs, c.files, changed, SystemRinger::plays, log = { Log.i(TAG, it) }),
            ) { SystemRinger.ringtones(c.appContext) }
        }

        const val CAMERA = "camera"
        const val TAG = "Glassworks.Intercom"
        const val SERVER = "server"
        const val ACCOUNT = "account"
        const val DISPLAY_NAME = "display_name"
        const val ACTION_CALLER = "action_caller"
        const val ACTION_LABEL = "action_label"
        const val ACTION_WHEN = "action_when"
        const val PRESS = "press"
        const val RING = "ring"
        const val NOT_RUNNING = "not_running"
        const val NOT_A_TARGET = "not_a_target"
        const val SEVERAL_PANELS = "several_panels"
        const val NO_ADDRESS = "no_address"
        const val STOP_WAIT_S = 5L
        /** Home Assistant's peer entities: asked once a minute, and when it connects, but never more often than this. */
        const val HA_EVERY_S = 60L
        const val HA_MIN_MS = 10_000L
        /** How long a row has to stand before a tap is for it. */
        const val SETTLE_MS = 1_000L
        const val BIND_MAX_S = 60L
        const val DIAGNOSTICS_SCHEMA = 1
        val SIP_URI = Regex("(?i)\\bsips?:[^\\s;>]+")
    }
}
