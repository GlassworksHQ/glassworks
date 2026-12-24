/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.guestwifi

import android.os.Handler
import android.os.Looper
import com.google.zxing.WriterException
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent

/**
 * A QR code guests scan to join the Wi-Fi. A button in Home Assistant, which can sit on the dashboard, shows it for two
 * minutes. The password is the panel's secret: it's sealed in [ShardContext.secrets], it's never an entity or in a log,
 * and nobody reads it on the card unless the owner asks for that.
 */
class GuestWifiShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var show: ButtonEntity
    private val main = Handler(Looper.getMainLooper())
    private var card: Overlay? = null

    override fun start(context: ShardContext) {
        shard = context
        show = ButtonEntity(context.objectId("show"), context.words("wifi.show"), icon = "mdi:wifi-star") { main.post(::showCode) }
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
            is ShardEvent.ButtonPressed -> if (event.key == TRY) main.post(::showCode)
            else -> {}
        }
    }

    private fun showSettings() {
        val words = shard.words
        shard.settings.show(
            listOf(
                Setting.Text(NETWORK, words("wifi.network"), "", "", SettingEntity.NONE),
                Setting.Password(WIFI_KEY, words("wifi.password")),
                Setting.Switch(HIDDEN, words("wifi.hidden"), words("wifi.hidden.detail"), false, SettingEntity.NONE),
                Setting.Switch(READABLE, words("wifi.readable"), words("wifi.readable.detail"), false, SettingEntity.NONE),
                Setting.Button(TRY, words("wifi.try"), "", words("wifi.try.label")),
            ),
        )
    }

    private fun showCode() {
        val words = shard.words
        val network = shard.prefs.getString(NETWORK, null)?.trim().orEmpty()
        if (network.isEmpty()) {
            card = shard.overlays.showText(words("wifi.title"), words("wifi.none"), OverlayOptions(timeoutMs = 10_000, wakeScreen = true))
            return
        }
        val password = shard.secrets.get(WIFI_KEY).orEmpty()
        val code = try {
            WifiCode.modules(WifiCode.text(network, password, shard.prefs.getBoolean(HIDDEN, false)))
        } catch (_: WriterException) {
            // More than a QR code holds: something else was pasted there.
            card = shard.overlays.showText(words("wifi.title"), words("wifi.long"), OverlayOptions(timeoutMs = 10_000, wakeScreen = true))
            return
        }
        val view = WifiCard(
            shard.appContext, shard.theme, code,
            network = network, hint = words("wifi.scan"),
            password = password.takeIf { it.isNotEmpty() && shard.prefs.getBoolean(READABLE, false) },
        )
        card = shard.overlays.show(view, OverlayOptions(timeoutMs = 120_000, wakeScreen = true))
    }

    private companion object {
        const val NETWORK = "network"
        const val WIFI_KEY = "password"
        const val HIDDEN = "hidden"
        const val READABLE = "readable"
        const val TRY = "try"
    }
}
