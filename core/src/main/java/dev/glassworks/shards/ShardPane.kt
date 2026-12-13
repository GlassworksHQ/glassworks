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
    private val languageListener: () -> Unit = { deliver(ShardEvent.LanguageChanged(Language.current)) }

    /** Why the shard was stopped for breaking an entity rule, or null. */
    val refusal: String? get() = refused

    override fun entities(): List<ApiEntity> = if (refused == null) checked else emptyList()

    override fun start() {
        if (running || refused != null) return
        // A start that throws doesn't count: the shard stays stopped, and an update that never started can roll back.
        if (!onMain("start") { shard.start(PanelContext()) }) return
        running = true
        recheck()
        if (refused == null) {
            Language.addListener(languageListener)
            services.started(loaded.id)
            EspHomeLog.i("Shard ${loaded.id} started")
        }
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
            is PanelEvent.VolumeGain -> ShardEvent.VolumeGain(event.gain)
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

    private fun <T> guard(op: String, block: () -> T): T? = try {
        block()
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (t: Throwable) {
        EspHomeLog.w("shard ${loaded.id} failed in $op", t)
        null
    }

    /**
     * [block] on the main thread, as the SDK promises for start and stop, guarded; waits up to [MAIN_WAIT_S] for it.
     * Returns whether it ran to the end in time.
     */
    private fun onMain(op: String, block: () -> Unit): Boolean {
        if (Looper.myLooper() == main.looper) return guard(op) { block(); true } == true
        val done = CountDownLatch(1)
        val ok = java.util.concurrent.atomic.AtomicBoolean(false)
        main.post { try { ok.set(guard(op) { block(); true } == true) } finally { done.countDown() } }
        if (!done.await(MAIN_WAIT_S, TimeUnit.SECONDS)) {
            EspHomeLog.w("shard ${loaded.id} took over ${MAIN_WAIT_S}s in $op")
            return false
        }
        return ok.get()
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
            EspHomeLog.i("Shard ${loaded.id} overlay: ${view.javaClass.simpleName} (wakeScreen=$wakeScreen); not drawn until step 5")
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
            val hadEntities = ShardEntities.forSettings(loaded.id, settingItems, prefs) {}.map { it.objectId }
            settingItems = items.toList()
            EspHomeLog.i("Shard ${loaded.id} settings: ${items.size} items; drawn on the panel from step 5")
            val now = ShardEntities.forSettings(loaded.id, settingItems, prefs) {}.map { it.objectId }
            if (now != hadEntities && running) {
                recheck()
                services.entitiesChanged()
            }
        }
    }

    private companion object {
        const val MAIN_WAIT_S = 10L
    }
}
