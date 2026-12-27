/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.view.View
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.Claim
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardCamera
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.ShardTheme
import dev.glassworks.shard.testing.FakeHomeAssistantMedia
import dev.glassworks.shard.testing.FakeShardAssets
import dev.glassworks.shard.testing.FakeShardContext
import java.io.File

/** What outlives a reload: the owner's settings, the shard's secrets and files, and the panel's language and volume. */
internal class Kept(val files: File) {
    val prefs = LinkedHashMap<String, Any?>()
    val secrets = LinkedHashMap<String, String>()
    var language = "en"
    var volume = 0.5f
}

/**
 * One run of the shard on the simulated panel: from its `start` to its `stop`. Main thread. The panel's side of the SDK
 * is shard-sdk-testing's, with Studio's own screen, theme and words in front.
 */
internal class Session(
    private val config: StudioConfig, classes: File, private val kept: Kept, val screen: StudioScreen, private val log: (String) -> Unit,
    /** Runs when the shard changes something the page shows, on whatever thread it does. */
    private val changed: () -> Unit,
) {
    val fake = FakeShardContext(org.robolectric.RuntimeEnvironment.getApplication(), config.id, kept.files.apply { mkdirs() }, FakeShardAssets(config.assets))
    val words = StudioWords(config.words, log).also { it.chosen = kept.language }
    private val loader = PanelClasses.shard(classes, config.libraries, Session::class.java.classLoader!!)
    val context: ShardContext = Panel()
    val shard: Shard

    /** The entities a panel would list, or none once it refused them. */
    var entities: List<ApiEntity> = emptyList()
        private set

    private var saver = false
    val screensaverShowing: Boolean get() = saver

    init {
        fake.prefs.values.putAll(kept.prefs)
        fake.secrets.values.putAll(kept.secrets)
        fake.volume.set(kept.volume)
        val type = loader.loadClass(config.main)
        check(Shard::class.java.isAssignableFrom(type)) { "${config.main} doesn't implement Shard" }
        shard = type.getDeclaredConstructor().newInstance() as Shard
    }

    fun start() {
        val began = System.nanoTime()
        shard.start(context)
        val took = (System.nanoTime() - began) / 1_000_000
        if (took > SLOW_MS) log("start() took $took ms on the panel's main thread. Move network and disk work to a thread of your own.")
        recheck()
        send(ShardEvent.VolumeGain(1f, fake.volume.level))
        send(ShardEvent.HomeAssistantConnected(true))
    }

    /** Stops the shard, says what it kept hold of, and saves what the next run gets back. */
    fun stop() {
        try {
            try {
                hideScreensaver()
            } finally {
                shard.stop()
            }
        } finally {
            if (fake.speaker.isHeld) log("After stop, it still held the speaker. Call release() in stop().")
            if (fake.microphone.isHeld) log("After stop, it still held the microphone. Call release() in stop().")
            if (fake.camera.isHeld) log("After stop, it still held the camera. Call release() in stop().")
            if (screen.overlayShowing) log("After stop, its overlay was still up. Dismiss it in stop().")
            screen.closeOverlays()
            kept.prefs.apply { clear(); putAll(fake.prefs.all) }
            kept.secrets.apply { clear(); putAll(fake.secrets.values) }
            kept.volume = fake.volume.level
            loader.close()
        }
    }

    fun send(event: ShardEvent) = shard.onEvent(event)

    fun showScreensaver() {
        val registered = fake.screensaver.registered ?: return log("The shard has no screensaver: it registers one in start().")
        if (saver) return
        val view: View = registered.create(screen.context, media())
        screen.screensaver(view)
        saver = true
    }

    fun hideScreensaver() {
        if (!saver) return
        saver = false
        screen.screensaver(null)
        fake.screensaver.registered?.onHidden()
    }

    /** The pictures in the module's `studio/media` folder stand for Home Assistant's. */
    private fun media() = FakeHomeAssistantMedia().apply {
        File(config.project, "studio/media").listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }.forEach { add("", it.name, it.readBytes()) }
    }

    /** The shard's entities again, under the rules a panel holds them to (Core's `ShardEntities`). */
    fun recheck() {
        val all = shard.entities()
        val prefix = "shard_${config.id}_"
        val primary = all.count { it.category == EntityCategory.NONE && it !is ApiAction }
        val problem = all.firstOrNull { !it.objectId.startsWith(prefix) }?.let { "${it.objectId} doesn't start with $prefix. Make ids with context.objectId()." }
            ?: all.groupBy { it.objectId }.values.firstOrNull { it.size > 1 }?.let { "two entities share the id ${it[0].objectId}" }
            ?: "$primary uncategorised entities, more than $MAX_PRIMARY. Put settings under CONFIG and status under DIAGNOSTIC.".takeIf { primary > MAX_PRIMARY }
        if (problem != null) log("A panel would refuse this shard: $problem")
        entities = if (problem == null) all else emptyList()
    }

    /** Whether the manifest declares [use], which a panel asks before it hands the claim over. */
    private fun declares(use: String): Boolean {
        if (use in config.uses) return true
        log("take() returned false: the manifest doesn't declare the $use. Add \"$use\" to shard { uses } and start Studio again.")
        return false
    }

    private inner class Microphone : Claim by fake.microphone {
        override fun take() = declares("microphone") && fake.microphone.take()
    }

    private inner class Camera : ShardCamera by fake.camera {
        override fun take() = declares("camera") && fake.camera.take()
    }

    private inner class Panel : ShardContext by fake {
        override val overlays: OverlayHost get() = screen.overlays
        override val theme: ShardTheme = StudioTheme(screen.context)
        override val words get() = this@Session.words
        override val microphone: Claim = Microphone()
        override val camera: ShardCamera = Camera()

        override val status: ShardStatus = object : ShardStatus {
            override fun show(text: String, state: ShardStatus.State) { fake.status.show(text, state); changed() }
            override fun clear() { fake.status.clear(); changed() }
        }
        override val settings: SettingsHost = object : SettingsHost {
            override fun show(items: List<Setting>) { fake.settings.show(items); changed() }
            override fun progress(key: String, fraction: Float?) { fake.settings.progress(key, fraction); changed() }
            override fun finished(key: String, result: String, ok: Boolean) { fake.settings.finished(key, result, ok); changed() }
        }

        override fun publishStates() { fake.publishStates(); changed() }
        override fun entitiesChanged() { fake.entitiesChanged(); recheck(); changed() }

        override fun sendEvent(entity: EventEntity, type: String) {
            if (type !in entity.eventTypes) log("${entity.objectId} fired \"$type\", which isn't one of its eventTypes. Home Assistant drops it.")
            fake.sendEvent(entity, type)
            log("Event ${entity.objectId}: $type")
        }
    }

    /** The settings that show now, a ShownWhen's among them only while its condition holds. */
    fun settings(items: List<Setting> = fake.settings.current): List<Setting> = items.flatMap { s ->
        if (s !is Setting.ShownWhen) listOf(s) else if (current(s.key) in s.values) settings(s.settings) else emptyList()
    }

    private fun current(key: String): String? = fake.prefs.all[key]?.toString() ?: flat(fake.settings.current).firstNotNullOfOrNull {
        when (it) {
            is Setting.Switch -> if (it.key == key) it.default.toString() else null
            is Setting.Choice -> if (it.key == key) it.default else null
            else -> null
        }
    }

    private fun flat(items: List<Setting>): List<Setting> = items.flatMap { if (it is Setting.ShownWhen) flat(it.settings) else listOf(it) }

    private companion object {
        const val MAX_PRIMARY = 5
        const val SLOW_MS = 100
    }
}
