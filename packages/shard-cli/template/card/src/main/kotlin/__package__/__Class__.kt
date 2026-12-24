package @@PACKAGE@@

import android.os.Handler
import android.os.Looper
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent

/** Home Assistant gets a button on the panel's device. Pressing it shows the owner's message over the dashboard. */
class @@CLASS@@ : Shard {
    private lateinit var shard: ShardContext
    private lateinit var show: ButtonEntity
    private val main = Handler(Looper.getMainLooper())
    private var card: Overlay? = null

    override fun start(context: ShardContext) {
        shard = context
        // A command can come on any thread, and overlays are shown from the main one.
        show = ButtonEntity(context.objectId("show"), context.words("card.show"), icon = "mdi:message-text") { main.post(::showCard) }
        showSettings()
    }

    override fun stop() {
        main.removeCallbacksAndMessages(null)
        card?.dismiss()
    }

    override fun entities(): List<ApiEntity> = listOf(show)

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.LanguageChanged -> showSettings()
            else -> {} // Later SDKs add events: ignore the ones you don't know.
        }
    }

    private fun showSettings() {
        val words = shard.words
        shard.settings.show(
            listOf(Setting.Text(MESSAGE, words("card.message"), words("card.message.detail"), words("card.message.default"), SettingEntity.DISABLED_BY_DEFAULT)),
        )
    }

    private fun showCard() {
        val message = shard.prefs.getString(MESSAGE, null) ?: shard.words("card.message.default")
        card = shard.overlays.showText(shard.words("card.title"), message, OverlayOptions(timeoutMs = 10_000, wakeScreen = true))
    }

    private companion object {
        const val MESSAGE = "message"
    }
}
