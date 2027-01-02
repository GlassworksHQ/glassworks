/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.immich.ImmichException
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Photos from Home Assistant's My media or an Immich album under a clock, or a large clock alone, while the panel is idle. Loading the shard
 * lists no pictures and starts no clock. With Immich chosen it connects in the background to fill the album choice,
 * again when the address or the key changes, and at most every [ImmichSource.LIST_EVERY_MS] after that. A failed
 * connection is tried again after a minute, then less often, up to the same quarter hour.
 */
class PhotosShard internal constructor(
    private val immich: ImmichSource,
    /** Makes the single thread connections run on. Tests hand one they run by hand. */
    private val newWorker: () -> ExecutorService,
) : Shard {
    /** The panel loads the shard through this. */
    constructor() : this(ImmichSource(), { Executors.newSingleThreadExecutor() })

    private lateinit var shard: ShardContext
    private val main = Handler(Looper.getMainLooper())
    private var showing: PhotoView? = null
    private lateinit var room: RoomLight
    /** Whether the settings last had the light sensor's row. */
    private var lightSensor = false
    @Volatile private var stopped = false
    private var connection: ExecutorService? = null
    /** What the last connection said; null while one runs. */
    @Volatile private var status: ImmichSource.Status? = null
    /** Counts connections, so one for an address or key changed since isn't made, and its answer is dropped. Written on the main thread. */
    @Volatile private var attempt = 0
    /** The wait before trying a failed connection again: doubles from [RETRY_FIRST_MS] up to [ImmichSource.LIST_EVERY_MS]. */
    private var retryMs = RETRY_FIRST_MS

    private val refresh = Runnable { connect() }

    override fun start(context: ShardContext) {
        shard = context
        room = RoomLight(context.appContext, context::roomLux) { showing?.updateNight() }
        // 1.0 had "This panel", which read photos pushed into the app's own folder; it reads as Home Assistant now.
        val saved = context.prefs.getString(PhotoKeys.SOURCE, null)
        if (saved != null && saved != PhotoKeys.source(saved)) context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.HA).apply()
        settings()
        if (source() == PhotoKeys.IMMICH) connect()
        context.screensaver.register(object : Screensaver {
            override fun create(context: Context, media: HomeAssistantMedia): View {
                // The light sensor wasn't there yet when the settings were drawn: its row comes now.
                if (!lightSensor && room.available) settings()
                return PhotoView(context, shard, media, immich, room).also { showing = it }
            }

            override fun onHidden() = hide()
        })
    }

    private fun source() = PhotoKeys.source(shard.prefs.getString(PhotoKeys.SOURCE, null))

    private fun hide() {
        showing?.close()
        showing = null
    }

    override fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        connection?.shutdownNow()
        hide()
    }

    /**
     * Night mode, for automations. The shard's own and not its setting's entity, which would take the setting's name in the
     * panel's language: the docs and the Panel night mode blueprint call it by this one.
     */
    override fun entities(): List<ApiEntity> = listOf(
        SwitchEntity(shard.objectId(PhotoKeys.NIGHT), name = "Screensaver night mode", icon = "mdi:weather-night", category = EntityCategory.CONFIG,
            get = { shard.prefs.getBoolean(PhotoKeys.NIGHT, false) },
            set = { on ->
                shard.prefs.edit().putBoolean(PhotoKeys.NIGHT, on).apply()
                onEvent(ShardEvent.SettingChanged(PhotoKeys.NIGHT))
            }),
    )

    override fun onEvent(event: ShardEvent) {
        if (event is ShardEvent.ButtonPressed && event.key == PhotoKeys.REFRESH) {
            main.post {
                // While it connects it's doing just that: more taps would only queue more of the twelve calls a minute.
                if (stopped || source() != PhotoKeys.IMMICH || status == null) return@post
                immich.listAgain()
                retryMs = RETRY_FIRST_MS
                connect()
                showing?.refresh()
            }
            return
        }
        if (event !is ShardEvent.LanguageChanged && event !is ShardEvent.SettingChanged) return
        main.post {
            if (stopped) return@post
            val key = (event as? ShardEvent.SettingChanged)?.key
            if (key == PhotoKeys.SOURCE || key == PhotoKeys.IMMICH_URL || key == PhotoKeys.IMMICH_KEY) {
                retryMs = RETRY_FIRST_MS
                if (source() == PhotoKeys.IMMICH) connect() else { attempt++; main.removeCallbacks(refresh); settings() }
            } else if (event is ShardEvent.LanguageChanged || key == PhotoKeys.IMMICH_ALBUM) {
                settings()
            }
            if (key == PhotoKeys.NIGHT || key == PhotoKeys.NIGHT_AUTO) {
                showing?.updateNight()
                shard.publishStates()
            } else {
                showing?.refresh()
            }
        }
    }

    /** On the main thread: connects in the background, then draws the section with what it said. */
    private fun connect() {
        main.removeCallbacks(refresh)
        status = null
        settings()
        val url = shard.prefs.getString(PhotoKeys.IMMICH_URL, "").orEmpty()
        val key = shard.secrets.get(PhotoKeys.IMMICH_KEY)
        val mine = ++attempt
        val worker = connection ?: newWorker().also { connection = it }
        worker.execute {
            if (stopped || mine != attempt) return@execute
            val said = runCatching { immich.connect(url, key) }
                .getOrElse { ImmichSource.Status.Failed(ImmichException.Reason.UNREACHABLE, null) }
            main.post {
                if (stopped || mine != attempt || source() != PhotoKeys.IMMICH) return@post
                status = said
                settings()
                when (said) {
                    is ImmichSource.Status.Connected -> {
                        retryMs = RETRY_FIRST_MS
                        main.postDelayed(refresh, ImmichSource.LIST_EVERY_MS)
                    }
                    // An outage, or a key given its permissions in Immich, shows up without touching the settings.
                    is ImmichSource.Status.Failed -> {
                        main.postDelayed(refresh, retryMs)
                        retryMs = (retryMs * 2).coerceAtMost(ImmichSource.LIST_EVERY_MS)
                    }
                    // Nothing set, or an address Photos doesn't use: only a settings change helps.
                    else -> Unit
                }
            }
        }
    }

    private fun settings() {
        // On already: it stays on the page when the panel hasn't listed its sensors yet, so it can be turned off.
        lightSensor = room.available || shard.prefs.getBoolean(PhotoKeys.NIGHT_AUTO, false)
        shard.settings.show(photoSettings(shard.words, source(), status, lightSensor))
        val (line, state) = photoStatus(shard.words, source(), status, album = !shard.prefs.getString(PhotoKeys.IMMICH_ALBUM, "").isNullOrBlank())
        shard.status.show(line, state)
    }

    private companion object {
        /** The first wait before a failed connection is tried again. */
        const val RETRY_FIRST_MS = 60 * 1000L
    }
}
