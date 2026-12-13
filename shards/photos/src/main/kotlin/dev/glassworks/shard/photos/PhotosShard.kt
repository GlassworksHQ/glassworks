/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import android.os.Handler
import android.os.Looper
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent

/** Loading a shard doesn't list any pictures, start a clock or open a connection. */
class PhotosShard : Shard {
    private lateinit var shard: ShardContext
    private val main = Handler(Looper.getMainLooper())
    private var showing: PhotoView? = null
    @Volatile private var stopped = false

    override fun start(context: ShardContext) {
        shard = context
        settings()
        context.screensaver.register({ activity, media ->
            PhotoView(activity, context, media).also { showing = it }
        }, ::hide)
    }

    private fun hide() {
        showing?.close()
        showing = null
    }

    override fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        hide()
    }

    override fun onEvent(event: ShardEvent) {
        if (event is ShardEvent.LanguageChanged || event is ShardEvent.SettingChanged) main.post {
            if (!stopped) {
                if (event is ShardEvent.LanguageChanged) settings()
                showing?.refresh()
            }
        }
    }

    private fun settings() {
        val words = shard.words
        shard.settings.show(listOf(
            Setting.Choice("source", words("photos.source"), "", listOf(
                Setting.Option("local", words("photos.local")),
                Setting.Option("ha", words("photos.ha")),
            ), "local", SettingEntity.NONE),
            Setting.Text("folder", words("photos.folder"), "", "", SettingEntity.NONE),
            Setting.Note(words("photos.hint")),
            Setting.Number("interval", words("photos.interval"), "", 10f, 600f, 10f, "s", 60f, SettingEntity.NONE),
            Setting.Switch("clock", words("photos.clock"), "", true, SettingEntity.NONE),
        ))
    }
}
