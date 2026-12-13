/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.os.Handler
import android.os.Looper
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Photos from Home Assistant's My media or an Immich album, under a clock, while the panel is idle. Loading the shard
 * lists no pictures and starts no clock. With Immich chosen it connects in the background to fill the album choice,
 * again when the address or the key changes, and at most every [ImmichSource.LIST_EVERY_MS] after that.
 */
class PhotosShard : Shard {
    private lateinit var shard: ShardContext
    private val main = Handler(Looper.getMainLooper())
    private var showing: PhotoView? = null
    @Volatile private var stopped = false
    private val immich = ImmichSource()
    private var connection: ExecutorService? = null
    /** What the last connection said; null while one runs. */
    @Volatile private var status: ImmichSource.Status? = null

    private val refresh = Runnable { connect() }

    override fun start(context: ShardContext) {
        shard = context
        // 1.0 had "This panel", which read photos pushed into the app's own folder; it reads as Home Assistant now.
        val saved = context.prefs.getString(PhotoKeys.SOURCE, null)
        if (saved != null && saved != PhotoKeys.source(saved)) context.prefs.edit().putString(PhotoKeys.SOURCE, PhotoKeys.HA).apply()
        settings()
        if (source() == PhotoKeys.IMMICH) connect()
        context.screensaver.register({ activity, media ->
            PhotoView(activity, context, media, immich).also { showing = it }
        }, ::hide)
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

    override fun onEvent(event: ShardEvent) {
        if (event !is ShardEvent.LanguageChanged && event !is ShardEvent.SettingChanged) return
        main.post {
            if (stopped) return@post
            val key = (event as? ShardEvent.SettingChanged)?.key
            if (key == PhotoKeys.SOURCE || key == PhotoKeys.IMMICH_URL || key == PhotoKeys.IMMICH_KEY) {
                if (source() == PhotoKeys.IMMICH) connect() else { main.removeCallbacks(refresh); settings() }
            } else if (event is ShardEvent.LanguageChanged) {
                settings()
            }
            showing?.refresh()
        }
    }

    /** On the main thread: connects in the background, then draws the section with what it said. */
    private fun connect() {
        main.removeCallbacks(refresh)
        status = null
        settings()
        val url = shard.prefs.getString(PhotoKeys.IMMICH_URL, "").orEmpty()
        val key = shard.secrets.get(PhotoKeys.IMMICH_KEY)
        val worker = connection ?: Executors.newSingleThreadExecutor().also { connection = it }
        worker.execute {
            val said = runCatching { immich.connect(url, key) }.getOrElse { ImmichSource.Status.NotSet }
            main.post {
                if (stopped || source() != PhotoKeys.IMMICH) return@post
                status = said
                settings()
                if (said is ImmichSource.Status.Connected) main.postDelayed(refresh, ImmichSource.LIST_EVERY_MS)
            }
        }
    }

    private fun settings() {
        shard.settings.show(photoSettings(shard.words, source(), status))
    }
}
