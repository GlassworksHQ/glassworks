/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.EventEntity
import dev.glassworks.i18n.Language
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PanelEvent
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardSdk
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
)

/**
 * One running shard, as the panel's device runs a pane: it starts after the panes and stops before them, its
 * entities join the device's, and it hears the panel's events as [ShardEvent]s. Every call into the shard's code is
 * guarded like [dev.glassworks.pane.forEachPane]: what throws is logged and skipped, and the panel carries on. Its
 * entities are checked ([ShardEntities]); a shard that breaks the rules is stopped, alone.
 */
class ShardPane(
    private val loaded: ShardLoader.Loaded,
    private val words: Words,
    private val prefs: SharedPreferences,
    private val files: File,
    private val services: ShardServices,
    private val main: Handler = Handler(Looper.getMainLooper()),
) : Pane {
    override val id: String = "shard_${loaded.id}"

    /** The shard's id, from its manifest. */
    val shardId: String get() = loaded.id

    /** The class loader its code runs in. */
    val classLoader: ClassLoader get() = loaded.loader

    private val shard: Shard get() = loaded.shard
    @Volatile private var running = false
    @Volatile private var refused: String? = null
    @Volatile private var checked: List<ApiEntity> = emptyList()
    @Volatile private var settingItems: List<Setting> = emptyList()
    private val speaker = SpeakerClaim()
    private val othersHolding = HashSet<String>()
    /** The last volume gain the panel sent, before the shard started too: it hears it right after its start. */
    @Volatile private var lastGain: Float? = null
    private val languageListener: () -> Unit = { deliver(ShardEvent.LanguageChanged(Language.current)) }

    /** Why the shard was stopped for breaking an entity rule, or null. */
    val refusal: String? get() = refused

    override fun entities(): List<ApiEntity> = if (refused == null) checked else emptyList()

    override fun start() {
        if (running || refused != null) return
        // A start that throws, or doesn't return in time, doesn't count: the shard stays stopped, what it took is let
        // go, and an update that never started can roll back.
        when (onMain("start") { shard.start(PanelContext()) }) {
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
        if (refused == null) {
            Language.addListener(languageListener)
            services.started(loaded.id)
            EspHomeLog.i("Shard ${loaded.id} started")
            // What the panel already told the panes: someone else holding the speaker, and the volume.
            if (synchronized(othersHolding) { othersHolding.isNotEmpty() }) deliver(ShardEvent.SpeakerHeld(true))
            lastGain?.let { deliver(ShardEvent.VolumeGain(it)) }
        }
    }

    /** After a start that failed: what the shard took is let go, its entities with the rest. */
    private fun failedStart() {
        speaker.release()
        checked = emptyList()
        settingItems = emptyList()
        services.entitiesChanged()
    }

    override fun stop() {
        if (!running) return
        running = false
        Language.removeListener(languageListener)
        onMain("stop") { shard.stop() }
        speaker.release()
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
                ShardEvent.SpeakerHeld(held)
            }
            is PanelEvent.VolumeGain -> ShardEvent.VolumeGain(event.gain).also { lastGain = event.gain }
            is PanelEvent.HomeAssistantSubscribed -> ShardEvent.HomeAssistantConnected(event.authenticated)
            else -> return
        }
        deliver(mapped)
    }

    /** Hands [event] to the running shard, guarded. */
    private fun deliver(event: ShardEvent) {
        if (running) guard("onEvent") { shard.onEvent(event) }
    }

    /** The shard's entities and its settings' entities again, checked; a shard that breaks a rule stops here. */
    private fun recheck() {
        val own = guard("entities") { shard.entities() } ?: emptyList()
        val all = own + ShardEntities.forSettings(loaded.id, settingItems, prefs) { key -> deliver(ShardEvent.SettingChanged(key)) }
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
        Thread.currentThread().interrupt()
        null
    } catch (e: Exception) {
        EspHomeLog.w("shard ${loaded.id} failed in $op", e)
        null
    } catch (e: LinkageError) {
        EspHomeLog.w("shard ${loaded.id} failed in $op", e)
        null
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
        override val apiVersion: Int get() = ShardSdk.API_VERSION
        override val id: String get() = loaded.id
        override val context: android.content.Context get() = services.context.applicationContext
        override val prefs: SharedPreferences get() = this@ShardPane.prefs
        override val files: File get() = this@ShardPane.files.also { it.mkdirs() }
        override val words: Words get() = this@ShardPane.words
        override val device: DeviceIdentity get() = services.device()
        override val speaker: Claim get() = this@ShardPane.speaker
        override val microphone: Claim get() = MicrophoneClaim
        override val overlays: OverlayHost get() = overlayHost
        override val settings: SettingsHost get() = settingsHost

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

    /**
     * The microphone claim, for now always refused: voice's side, letting go of its wake word while a shard holds the
     * microphone, comes in step 5 of the shard plan. Until then a shard can't take the microphone from the panel.
     */
    private object MicrophoneClaim : Claim {
        override val isHeld: Boolean get() = false
        override fun take(): Boolean {
            EspHomeLog.i("A shard asked for the microphone: not yet, voice's side of the claim comes in step 5")
            return false
        }
        override fun release() {}
    }

    /**
     * Overlays, for now only logged: the host that draws them over the dashboard, below voice and timers, comes in step
     * 5. The overlay is dismissed at once, so a shard that waits for [onDismissed] isn't left waiting.
     */
    private val overlayHost = object : OverlayHost {
        override fun show(view: View, wakeScreen: Boolean, onDismissed: () -> Unit): Overlay {
            android.util.Log.i(LOG_TAG, "Shard ${loaded.id} overlay: ${view.javaClass.simpleName} (wakeScreen=$wakeScreen); not drawn until step 5")
            main.post { guard("onDismissed", onDismissed) }
            return object : Overlay {
                override val isShowing: Boolean get() = false
                override fun update(view: View) {}
                override fun dismiss() {}
            }
        }
    }

    /**
     * The settings section: kept, and its `CONFIG` entities made ([ShardEntities.forSettings]). The panel's and the
     * Manage page's drawing of it comes in step 5; until then it's logged.
     */
    private val settingsHost = object : SettingsHost {
        override fun show(items: List<Setting>) {
            val before = ShardEntities.definitions(settingItems)
            settingItems = items.toList()
            EspHomeLog.i("Shard ${loaded.id} settings: ${items.size} items; drawn on the panel from step 5")
            // Any change to what the entities say (a title, the options, the bounds, on by default), not only their
            // ids: Home Assistant learns it when the device lists its entities again.
            if (ShardEntities.definitions(settingItems) != before && running) {
                recheck()
                services.entitiesChanged()
            }
        }
    }

    companion object {
        private const val MAIN_WAIT_S = 10L
        private const val QUEUED = 0
        private const val RUNNING = 1
        private const val ABANDONED = 2

        /** The logcat tag of what the stub hosts log until step 5 draws them: a shard's overlays. */
        const val LOG_TAG = "Glassworks.Shards"
    }
}
