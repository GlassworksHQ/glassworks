/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.hello

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent

/**
 * The hello shard, the template for shard authors. Home Assistant gets a "Wave" button on the panel's device; pressing
 * it shows the owner's greeting over the dashboard for a few seconds, beside the shard's own picture (an asset,
 * `src/main/shard/assets/wave.png`). The greeting is the shard's one setting.
 */
class HelloShard : Shard {
    private lateinit var shard: ShardContext
    private val main = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    private var waves = 0
    private var view: String? = null

    // Made once per start: Home Assistant keeps an entity's name from when it first saw it.
    private lateinit var wave: ButtonEntity

    override fun start(context: ShardContext) {
        shard = context
        wave = ButtonEntity(context.objectId("wave"), context.words("hello.wave"), icon = "mdi:hand-wave") {
            main.post(::showGreeting)
        }
        // The panel's own events: only the kinds you ask for, so the panel does no work for the rest.
        context.panel.listen(setOf(PanelEventKind.VIEW))
        showSettings()
    }

    override fun stop() {
        main.removeCallbacksAndMessages(null)
        overlay?.dismiss()
        overlay = null
    }

    override fun entities(): List<ApiEntity> = listOf(wave)

    override fun onEvent(event: ShardEvent) {
        when (event) {
            // The settings page speaks the panel's language: draw it again in the new one.
            is ShardEvent.LanguageChanged -> showSettings()
            // The dashboard shows another view: the settings page says which.
            is ShardEvent.ViewChanged -> {
                view = event.path
                showSettings()
            }
            // Later SDKs add events: ignore the ones you don't know.
            else -> {}
        }
    }

    private fun showSettings() {
        val words = shard.words
        shard.settings.show(
            listOf(
                Setting.Text(
                    key = GREETING,
                    title = words("hello.greeting.title"),
                    detail = words("hello.greeting.detail"),
                    default = words("hello.greeting.default"),
                    entity = SettingEntity.DISABLED_BY_DEFAULT,
                ),
            ) + listOfNotNull(
                view?.let { Setting.Note(words("hello.view", "path" to it)) },
                Setting.Note(words("hello.waves", "count" to waves)),
            ),
        )
    }

    /** On the main thread: the greeting, over the dashboard, for five seconds. */
    private fun showGreeting() {
        waves++
        val greeting = shard.prefs.getString(GREETING, null) ?: shard.words("hello.greeting.default")
        overlay = showGreetingCard(shard.appContext, shard.theme, shard.words, shard.overlays, greeting, wave())
        showSettings()
    }

    /** The picture the shard ships in its assets; none if it doesn't read, and the card goes on without it. */
    private fun wave(): Bitmap? =
        runCatching { shard.assets.open("wave.png").use(BitmapFactory::decodeStream) }.getOrNull()

    private companion object {
        const val GREETING = "greeting"
    }
}
