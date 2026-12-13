/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.hello

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent

/**
 * The hello shard, the template for shard authors. Home Assistant gets a "Wave" button on the panel's device; pressing
 * it shows the owner's greeting over the dashboard for a few seconds. The greeting is the shard's one setting.
 */
class HelloShard : Shard {
    private lateinit var shard: ShardContext
    private val main = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    private var waves = 0

    // Made once per start: Home Assistant keeps an entity's name from when it first saw it.
    private lateinit var wave: ButtonEntity

    override fun start(context: ShardContext) {
        shard = context
        wave = ButtonEntity(context.objectId("wave"), context.words("hello.wave"), icon = "mdi:hand-wave") {
            main.post(::showGreeting)
        }
        showSettings()
    }

    override fun stop() {
        main.removeCallbacksAndMessages(null)
        overlay?.dismiss()
        overlay = null
    }

    override fun entities(): List<ApiEntity> = listOf(wave)

    override fun onEvent(event: ShardEvent) {
        // The settings page speaks the panel's language: draw it again in the new one.
        if (event is ShardEvent.LanguageChanged) showSettings()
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
                Setting.Note(words("hello.waves", "count" to waves)),
            ),
        )
    }

    /** On the main thread: the greeting, over the dashboard, for five seconds. */
    private fun showGreeting() {
        waves++
        val greeting = shard.prefs.getString(GREETING, null) ?: shard.words("hello.greeting.default")
        val view = TextView(shard.context).apply {
            text = greeting
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
        }
        overlay?.dismiss()
        val shown = shard.overlays.show(view, wakeScreen = true) { overlay = null }
        overlay = shown
        // This greeting's own timer: a later wave's overlay gets its full five seconds.
        main.postDelayed({ shown.dismiss() }, 5_000)
        showSettings()
    }

    private companion object {
        const val GREETING = "greeting"
    }
}
