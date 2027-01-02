/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.EventEntity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PanelEvent
import dev.glassworks.pane.SettingsSection
import dev.glassworks.shard.Claim
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardDiagnostics
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardSdk
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.Words
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the panel's device gives every running shard: the same services a pane gets, narrowed to the SDK. */
class ShardServices(
    val context: Context,
    val device: () -> DeviceIdentity,
    val publishStates: () -> Unit,
    /** The device builds its entity list again (every pane's and every shard's) and gives it to Home Assistant. */
    val entitiesChanged: () -> Unit,
    val sendEvent: (EventEntity, String) -> Unit,
    /** Raises a [PanelEvent] to the panes: how a shard's speaker claim reaches the panel's audio. */
    val emit: (PanelEvent) -> Unit,
    /** The shard's current version started ([ShardStore.markStarted]). */
    val started: (id: String) -> Unit,
    val overlays: ShardOverlays = ShardOverlays(),
    val microphone: ShardMicrophone = ShardMicrophone(null),
    /** The panel's master volume, as a shard sees it ([dev.glassworks.audio.MasterVolume]). */
    val volume: PanelVolume = FixedVolume,
    /** A shard's directory of its own kind on the other panels, by shard id ([HaPeers]). */
    val peers: (String) -> dev.glassworks.shard.PeerDirectory = { NoPeers("$it-peer/") },
    /** The panel's own UI ([ShardPanel]); none for a panel without a screen of its own (tests, previews). */
    val panel: ShardPanel? = null,
    /** The panel's camera for shards ([ShardCameraClaim]); none by default (tests, frames without a camera). */
    val camera: ShardCameraClaim = ShardCameraClaim { null },
    /** Home Assistant's entities, for an entity picker setting ([ShardEntityList]); none in tests and previews. */
    val entities: ShardEntityList = ShardEntityList.NONE,
    /** The shards' full screen ([FullScreens]). */
    val fullScreens: FullScreens = FullScreens(),
    /** Home Assistant's media players ([HaMediaPlayers]); none by default (tests, previews). */
    val mediaPlayers: HaMediaPlayers = HaMediaPlayers(dev.glassworks.device.HomeAssistantLink.None, { _, _, _ -> false }),
)

/** Controls for a panel without a screen of its own (tests, previews): it hears nothing and says no to each. */
object NoPanel : dev.glassworks.shard.PanelControls {
    override fun listen(kinds: Set<dev.glassworks.shard.PanelEventKind>) {}
    override fun wakeScreen() = false
    override fun letScreenSleep() {}
    override fun showView(path: String) = false
    override fun startVoiceTurn() = false
}

/** A directory with no Home Assistant behind it (tests, previews): it lists nothing. */
class NoPeers(override val prefix: String) : dev.glassworks.shard.PeerDirectory {
    override fun list(): List<dev.glassworks.shard.Peer> = emptyList()
}

/** A volume nothing can change, at full: for a panel without a master volume (tests, previews). */
object FixedVolume : PanelVolume {
    override val level: Float get() = 1f
    override fun set(level: Float) {}
    override fun stepUp() {}
    override fun stepDown() {}
}

/**
 * One running shard, as the panel's device runs a pane: it starts after the panes and stops before them, its
 * entities join the device's, and it hears the panel's events as [ShardEvent]s. Every call into the shard's code is
 * guarded like [dev.glassworks.pane.forEachPane]: what throws is logged and skipped, and the panel carries on. Its
 * entities are checked ([ShardEntities]); a shard that breaks the rules is stopped, alone.
 */
class ShardPane(
    private val loaded: RunningShard,
    private val words: Words,
    private val prefs: SharedPreferences,
    private val files: File,
    private val secrets: ShardSecrets,
    private val services: ShardServices,
    private val main: Handler = Handler(Looper.getMainLooper()),
) : Pane {
    override val id: String = "shard_${loaded.id}"

    /** The shard's id, from its manifest. */
    val shardId: String get() = loaded.id

    /** Whether it may use the camera: Android's permission is asked for while it's on. */
    val usesCamera: Boolean get() = loaded.may("camera")
    private val declaresCamera get() = "camera" in loaded.uses

    /** Its switch for the camera says what stands in the way, Android's permission too: it looks again. */
    fun permissionGranted() { loaded.switches["camera"]?.let { deliver(ShardEvent.SettingChanged(it)) } }

    /** The class loader its code runs in. */
    val classLoader: ClassLoader get() = loaded.loader

    private val shard: Shard get() = loaded.shard
    @Volatile private var running = false
    @Volatile private var refused: String? = null
    @Volatile private var checked: List<ApiEntity> = emptyList()
    @Volatile private var settingItems: List<Setting> = emptyList()
    private val speaker = SpeakerClaim()
    private val othersHolding = HashSet<String>()
    /** The last volume the panel sent, before the shard started too: it hears it right after its start. */
    @Volatile private var lastGain: PanelEvent.VolumeGain? = null
    private val languageListener: () -> Unit = { deliver(ShardEvent.LanguageChanged(Language.current)) }
    /** Whether another shard held the microphone when this one last heard: [ShardEvent.ClaimHeld] says each change. */
    @Volatile private var microphoneHeld = false
    /** The newest [ShardMicrophone.Holding.version] heard: an older change arriving late is ignored. */
    private var microphoneVersion = -1L
    private val microphoneListener: (ShardMicrophone.Holding) -> Unit = { holding -> microphoneChanged(holding) }
    /** Whether another shard held the camera when this one last heard ([ShardEvent.ClaimHeld]). */
    @Volatile private var cameraHeld = false
    private var cameraVersion = -1L
    private val cameraListener: (ShardCameraClaim.Holding) -> Unit = { holding -> cameraChanged(holding) }

    /** Why the shard was stopped for breaking an entity rule, or null. */
    val refusal: String? get() = refused

    override fun entities(): List<ApiEntity> = if (running && refused == null) checked else emptyList()

    // One ShardPane per start. A retained SDK context cannot acquire another claim after stop.
    private val session = PanelContext()
    internal val screensaver: IdleHost? get() = session.screensaver.takeIf { running && it.registered }

    /** The shard's status line (#2492), for the Shards pages; none while it isn't running. */
    private val status = ShardStatusLine(main)
    val statusLine: ShardStatusLine.Line? get() = if (running) status.current else null

    /** Structured, redacted diagnostics contributed by the shard (#4812); none while it isn't running. */
    private val diagnosticsStore = ShardDiagnosticsStore()
    val diagnosticsSnapshot: ShardDiagnosticsStore.Stored? get() = if (running) diagnosticsStore.current else null
    /** Whether [start] has completed and [stop] has not yet run. */
    internal val isRunning: Boolean get() = running
    private var starting = false

    override fun start() {
        if (running || refused != null) return
        // A start that throws, or doesn't return in time, doesn't count: the shard stays stopped, what it took is let
        // go, and an update that never started can roll back.
        when (onMain("start") {
            starting = true
            try { shard.start(session) } finally { starting = false }
        }) {
            Outcome.DONE -> {}
            // It ran and threw: its stop runs now, and what it took is let go.
            Outcome.FAILED -> { onMain("stop") { shard.stop() }; failedStart(); return }
            // It never ran: nothing to stop.
            Outcome.ABANDONED -> { failedStart(); return }
            // Still running when the wait gave up: its stop runs right after it, on the main thread.
            Outcome.LATE -> { main.post { guard("stop") { shard.stop() } }; failedStart(); return }
        }
        running = true
        recheck()
        if (running && refused == null) {
            Language.addListener(languageListener)
            services.microphone.addListener(microphoneListener)
            // Only a shard that declares the camera hears of it: one built before Claim.Kind.CAMERA never does.
            if (declaresCamera) services.camera.addListener(cameraListener)
            services.started(loaded.id)
            EspHomeLog.i("Shard ${loaded.id} started")
            // It runs now: the current values of what it listened for during its start reach it.
            main.post { session.panelRunning() }
            // What the panel already told the panes: someone else holding the speaker or the microphone, and the volume.
            if (synchronized(othersHolding) { othersHolding.isNotEmpty() }) deliver(ShardEvent.ClaimHeld(Claim.Kind.SPEAKER, true))
            microphoneChanged(services.microphone.holding)
            if (declaresCamera) cameraChanged(services.camera.holding)
            lastGain?.let { deliver(ShardEvent.VolumeGain(it.gain, it.level)) }
        }
    }

    /** After a start that failed: what the shard took is let go, its entities with the rest. */
    private fun failedStart() {
        session.closePanel()
        session.microphone.stop()
        session.camera.stop()
        session.overlays.stop()
        session.fullScreen.stop()
        session.mediaPlayers.stop()
        speaker.release()
        diagnosticsStore.stop()
        checked = emptyList()
        settingItems = emptyList()
        buttonLines.clear()
        services.entitiesChanged()
    }

    override fun stop() {
        if (!running) return
        running = false
        Language.removeListener(languageListener)
        services.microphone.removeListener(microphoneListener)
        services.camera.removeListener(cameraListener)
        try {
            onMain("stop") {
                session.screensaver.hide()
                shard.stop()
            }
        } finally {
            session.closePanel()
            session.microphone.stop()
            session.camera.stop()
            session.overlays.stop()
            session.fullScreen.stop()
            session.mediaPlayers.stop()
            speaker.release()
            status.stop()
            diagnosticsStore.stop()
            buttonLines.clear()
        }
    }

    override fun onEvent(event: PanelEvent) {
        val mapped: ShardEvent = when (event) {
            is PanelEvent.SpeakerClaimed -> {
                if (event.owner == speaker.owner) return
                val held = synchronized(othersHolding) {
                    val before = othersHolding.isNotEmpty()
                    if (event.claimed) othersHolding += event.owner else othersHolding -= event.owner
                    othersHolding.isNotEmpty().takeIf { it != before }
                } ?: return
                ShardEvent.ClaimHeld(Claim.Kind.SPEAKER, held)
            }
            is PanelEvent.VolumeGain -> ShardEvent.VolumeGain(event.gain, event.level).also { lastGain = event }
            is PanelEvent.HomeAssistantSubscribed -> ShardEvent.HomeAssistantConnected(event.authenticated)
            else -> return
        }
        deliver(mapped)
    }

    /**
     * The microphone's holder changed ([ShardMicrophone]): tell the shard when another one's holding it changes. Only the
     * newest version counts, so changes heard out of order, or a snapshot read after a newer change, can't flip it back.
     * The event is posted to the main thread under the lock, so the shard hears them in version order, and no lock is held
     * while its code runs: a shard that takes or lets go of the microphone from its own onEvent can't deadlock another.
     */
    private fun microphoneChanged(holding: ShardMicrophone.Holding) {
        synchronized(microphoneLock) {
            if (holding.version <= microphoneVersion) return
            microphoneVersion = holding.version
            session.overlays.microphoneChanged()
            val held = holding.holder != null && holding.holder !== session.microphone
            if (held == microphoneHeld) return
            microphoneHeld = held
            val event = ShardEvent.ClaimHeld(Claim.Kind.MICROPHONE, held)
            main.post { deliver(event) }
        }
    }
    private val microphoneLock = Any()

    /** The camera's holder changed ([ShardCameraClaim]): as [microphoneChanged], for [Claim.Kind.CAMERA]. */
    private fun cameraChanged(holding: ShardCameraClaim.Holding) {
        synchronized(cameraLock) {
            if (holding.version <= cameraVersion) return
            cameraVersion = holding.version
            val held = holding.holder != null && holding.holder !== session.camera
            if (held == cameraHeld) return
            cameraHeld = held
            val event = ShardEvent.ClaimHeld(Claim.Kind.CAMERA, held)
            main.post { deliver(event) }
        }
    }
    private val cameraLock = Any()

    /** Hands [event] to the running shard, guarded. */
    private fun deliver(event: ShardEvent) {
        if (running) guard("onEvent") { shard.onEvent(event) }
    }

    /** The shard's entities and its settings' entities again, checked; a shard that breaks a rule stops here. */
    private fun recheck() {
        val own = guard("entities") { shard.entities() } ?: emptyList()
        val all = own + ShardEntities.forSettings(loaded.id, settingItems.flat(), prefs) { key -> deliver(ShardEvent.SettingChanged(key)) }
        try {
            checked = ShardEntities.check(loaded.id, all)
        } catch (e: ShardEntities.Refused) {
            refused = e.message
            EspHomeLog.w("Shard ${loaded.id} refused: ${e.message}")
            checked = emptyList()
            stop()
        }
    }

    /**
     * [block], a call into the shard's code: what it throws is logged and skipped. Exceptions and linkage errors (a
     * class that doesn't link against this SDK) are the shard's; the VM's own errors (out of memory, a stack overflow)
     * aren't caught, so the crash sentinel deals with them.
     */
    @Suppress("TooGenericExceptionCaught") // the boundary around a shard's code, as forEachPane is a pane's: any Exception is the shard's
    private fun <T> guard(op: String, block: () -> T): T? = try {
        block()
    } catch (e: InterruptedException) {
        stopRecordingShard()
        Thread.currentThread().interrupt()
        null
    } catch (e: Exception) {
        stopRecordingShard()
        EspHomeLog.w("shard ${loaded.id} failed in $op", e)
        null
    } catch (e: LinkageError) {
        stopRecordingShard()
        EspHomeLog.w("shard ${loaded.id} failed in $op", e)
        null
    }

    // The shard owns the recorder. Give it its stop callback before returning the claim to Assist.
    // Failed starts and failures inside stop already have their own cleanup paths.
    private fun stopRecordingShard() {
        if (!running || !(session.microphone.isHeld || session.camera.isHeld)) return
        stop()
        services.entitiesChanged()
    }

    /** How a call on the main thread went ([onMain]). */
    private enum class Outcome {
        /** It ran to the end. */
        DONE,

        /** It ran and threw. */
        FAILED,

        /** The wait gave up before it began: it never runs. */
        ABANDONED,

        /** The wait gave up while it ran: it finishes later. */
        LATE,
    }

    /**
     * [block] on the main thread, as the SDK promises for start and stop, guarded; waits up to [MAIN_WAIT_S] for it.
     * A call given up on before it began never runs late.
     */
    private fun onMain(op: String, block: () -> Unit): Outcome {
        if (Looper.myLooper() == main.looper) return if (guard(op) { block(); true } == true) Outcome.DONE else Outcome.FAILED
        val done = CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        // QUEUED, then RUNNING when it begins; ABANDONED when the wait gives up first.
        val state = java.util.concurrent.atomic.AtomicInteger(QUEUED)
        main.post {
            if (!state.compareAndSet(QUEUED, RUNNING)) return@post
            try { ok.set(guard(op) { block(); true } == true) } finally { done.countDown() }
        }
        if (!done.await(MAIN_WAIT_S, TimeUnit.SECONDS)) {
            val never = state.compareAndSet(QUEUED, ABANDONED)
            EspHomeLog.w("shard ${loaded.id} took over ${MAIN_WAIT_S}s in $op; given up")
            return if (never) Outcome.ABANDONED else Outcome.LATE
        }
        return if (ok.get()) Outcome.DONE else Outcome.FAILED
    }

    /** What this shard gets from the panel. */
    private inner class PanelContext : ShardContext {
        override val theme = PanelShardTheme(services.context.applicationContext)
        override val screensaver = IdleHost(loaded.id, loaded.name, loaded.may("network"),
            starting = { starting }, guard = { block -> guard("screensaver", block) })
        override val microphone = services.microphone.Handle(loaded.may("microphone"))
        override val overlays = services.overlays.Host(loaded.id, loaded.name, microphone.takeIf { loaded.id == "intercom" }) {
            guard("onDismissed", it)
        }
        override val fullScreen = services.fullScreens.Host(loaded.id, loaded.name) { guard("fullScreen", it) }
        override val mediaPlayers = services.mediaPlayers.Host { guard("mediaPlayers", it) }
        override val apiVersion: Int get() = ShardSdk.API_VERSION
        override val id: String get() = loaded.id
        override val appContext: android.content.Context get() = services.context.applicationContext
        override val prefs: SharedPreferences get() = this@ShardPane.prefs
        override val files: File get() = this@ShardPane.files.also { it.mkdirs() }
        override val secrets: dev.glassworks.shard.SecretStore get() = this@ShardPane.secrets
        override val assets: dev.glassworks.shard.ShardAssets get() = loaded.assets
        override val words: Words get() = this@ShardPane.words
        override val device: DeviceIdentity get() = services.device()
        override val speaker: Claim get() = this@ShardPane.speaker
        override val volume: PanelVolume get() = services.volume
        override val peers: dev.glassworks.shard.PeerDirectory = services.peers(loaded.id)
        // Its analyzer is the shard's code, guarded like the rest; its frames stopping or coming back is a ClaimHeld to it.
        override val camera = services.camera.Handle(
            loaded.id, declaresCamera, allowed = { usesCamera },
            guard = { block -> guard("analyze") { block() } },
            selfLost = { lost -> main.post { deliver(ShardEvent.ClaimHeld(Claim.Kind.CAMERA, lost)) } },
        )
        override val settings: SettingsHost get() = settingsHost
        override val status: ShardStatus get() = this@ShardPane.status
        override val diagnostics: ShardDiagnostics get() = this@ShardPane.diagnosticsStore
        private val panelControls = services.panel?.Controls(loaded.id) { deliver(it) }
        override val panel: dev.glassworks.shard.PanelControls = panelControls ?: NoPanel

        /** The shard stopped: no more of the panel's events, and its wake ends. */
        fun closePanel() { panelControls?.close() }

        /** The shard runs: [ShardPanel.Controls.running]. Main thread. */
        fun panelRunning() { if (running) panelControls?.running() }

        override fun entitiesChanged() {
            recheck()
            services.entitiesChanged()
        }

        override fun publishStates() = services.publishStates()

        override fun sendEvent(entity: EventEntity, type: String) {
            if (entity in checked) services.sendEvent(entity, type)
            else EspHomeLog.w("shard ${loaded.id}: an event for ${entity.objectId}, which isn't one of its entities; dropped")
        }
    }

    /** The speaker, claimed the way voice and video claim it: a [PanelEvent.SpeakerClaimed] the panel's audio hears. */
    private inner class SpeakerClaim : Claim {
        val owner = "shard:${loaded.id}"
        @Volatile private var held = false
        override val isHeld: Boolean get() = held

        override fun take(): Boolean {
            if (!held) { held = true; services.emit(PanelEvent.SpeakerClaimed(true, owner)) }
            return true
        }

        override fun release() {
            if (held) { held = false; services.emit(PanelEvent.SpeakerClaimed(false, owner)) }
        }
    }

    /** The same live section for Manage and the panel. Its source changes when the shard replaces the list. */
    fun section(): SettingsSection? {
        val items = settingItems
        if (!running || refused != null || items.isEmpty()) return null
        return shardSection(id, loaded.name, items, prefs, secrets, current = { key ->
            if (running) settingItems.flat().firstOrNull { it.settingKey() == key } else null
        }, pressed = { key -> buttonLines.remove(key); services.overlays.asked(id); deliver(ShardEvent.ButtonPressed(key)) },
            entities = services.entities, buttonLine = { key -> buttonLines[key] }) { key ->
            services.overlays.asked(id)
            deliver(ShardEvent.SettingChanged(key))
            services.publishStates()
        }
    }

    /** What each button's row says while its work runs and after (SettingsHost.progress and finished), by its key. */
    private val buttonLines = java.util.concurrent.ConcurrentHashMap<String, ShardButtonLine>()

    private val settingsHost = object : SettingsHost {
        override fun show(items: List<Setting>) {
            val before = ShardEntities.definitions(settingItems.flat())
            val keys = items.flat().mapNotNull { it.settingKey() }
            if (keys.distinct().size != keys.size) throw IllegalArgumentException("Duplicate shard setting key")
            // A ShownWhen follows a setting shown before it, never one of its own or a later one.
            items.forEachIndexed { n, s ->
                if (s is Setting.ShownWhen && items.take(n).flat().none { it.settingKey() == s.key }) {
                    throw IllegalArgumentException("ShownWhen follows ${s.key}, which no setting before it has")
                }
            }
            settingItems = items.toList()
            // An entity picker's list is read now, in the background, so it's there by the time someone opens the page.
            if (items.flat().any { it is Setting.EntityPicker }) services.entities.now()
            // A button that's gone takes its line with it.
            buttonLines.keys.retainAll(keys.toSet())
            // Any change to what the entities say (a title, the options, the bounds, on by default), not only their
            // ids: Home Assistant learns it when the device lists its entities again.
            if (ShardEntities.definitions(settingItems.flat()) != before && running) {
                recheck()
                services.entitiesChanged()
            }
        }

        override fun progress(key: String, fraction: Float?) {
            if (running && settingItems.flat().any { it is Setting.Button && it.key == key }) buttonLines[key] = ShardButtonLine(fraction, null, true)
        }

        override fun finished(key: String, result: String, ok: Boolean) {
            if (running && settingItems.flat().any { it is Setting.Button && it.key == key }) {
                buttonLines[key] = ShardButtonLine(null, ShardStatusLine.clean(result), ok)
            }
        }
    }

    private companion object {
        const val MAIN_WAIT_S = 10L
        const val QUEUED = 0
        const val RUNNING = 1
        const val ABANDONED = 2
    }
}
