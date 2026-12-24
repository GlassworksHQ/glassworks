/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import android.content.SharedPreferences
import dev.glassworks.sendspin.SendspinPlayer

/**
 * The music pane's settings, in the file `PaneContext.prefs("sendspin")` gives it (`kiosk.xml` on
 * the S1, where they were before panes). Its secrets live in `sendspin.xml` ([PrefsSsStore]). The player
 * reads the three it needs ([SendspinPlayer.Settings]) at each connection.
 */
class SendspinPrefs(private val sp: SharedPreferences) : SendspinPlayer.Settings {

    /** Run the music pane ([SendspinDefinition.switch] writes it). Its key is Sendspin's from before AirPlay. */
    val enabled: Boolean get() = sp.getBoolean(KEY_ENABLED, true)

    /** Run the Sendspin player while the pane runs: Music Assistant's speaker. */
    var sendspin: Boolean
        get() = sp.getBoolean(KEY_SENDSPIN, true)
        set(v) = sp.edit().putBoolean(KEY_SENDSPIN, v).apply()

    /** Run the AirPlay receiver while the pane runs. Off until someone turns it on. */
    var airplay: Boolean
        get() = sp.getBoolean(KEY_AIRPLAY, false)
        set(v) = sp.edit().putBoolean(KEY_AIRPLAY, v).apply()

    /**
     * Show the Now playing card over the dashboard while music plays ([MusicCard]). Off by default, so music playing
     * through the whole house never covers a panel's dashboard unless someone asks for it (maintainer, 2026-12-05).
     */
    var card: Boolean
        get() = sp.getBoolean(KEY_CARD, false)
        set(v) { sp.edit().putBoolean(KEY_CARD, v).apply() }

    /** AirPlay's hardware id: made once ([AirPlaySpeaker.newHardwareId]) and kept, so senders know the panel again. */
    fun airplayId(): ByteArray = synchronized(this) {
        sp.getString(KEY_AIRPLAY_ID, null)?.let(::hexBytes)?.takeIf { it.size == 6 }
            // commit, not apply: a new id lost to a crash would show senders a different speaker next time.
            ?: AirPlaySpeaker.newHardwareId().also { id -> sp.edit().putString(KEY_AIRPLAY_ID, id.joinToString("") { "%02x".format(it) }).commit() }
    }

    /** `auto` (mDNS `_sendspin-server._tcp`, else `ws://<HA host>:8927/sendspin`) or a host[:port][/path] / ws:// URL. */
    override var server: String
        get() = sp.getString(KEY_SERVER, AUTO)?.takeIf { it.isNotBlank() } ?: AUTO
        set(v) = sp.edit().putString(KEY_SERVER, v.trim().ifEmpty { AUTO }).apply()

    /**
     * Sendspin "unpaired access" (guest mode): a server may play without pairing. Off by default:
     * Home Assistant hands Music Assistant the pairing token over the ESPHome API instead.
     */
    override var unpairedAccess: Boolean
        get() = sp.getBoolean(KEY_UNPAIRED, false)
        set(v) = sp.edit().putBoolean(KEY_UNPAIRED, v).apply()

    /** Offer FLAC (decoded with MediaCodec) before PCM to the Sendspin server. PCM only when off. */
    override var flac: Boolean
        get() = sp.getBoolean(KEY_FLAC, true)
        set(v) = sp.edit().putBoolean(KEY_FLAC, v).apply()

    companion object {
        const val AUTO = SendspinPlayer.AUTO
        const val KEY_ENABLED = "sendspin_enabled"
        const val KEY_SERVER = "sendspin_server"
        const val KEY_UNPAIRED = "sendspin_unpaired_access"
        const val KEY_FLAC = "sendspin_flac"
        const val KEY_SENDSPIN = "music_sendspin"
        const val KEY_AIRPLAY = "music_airplay"
        const val KEY_AIRPLAY_ID = "airplay_hardware_id"
        /** Panels keep this key: never rename it. */
        const val KEY_CARD = "music_card"

        private fun hexBytes(s: String): ByteArray? =
            if (s.length % 2 != 0) null else runCatching { ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() } }.getOrNull()
    }
}
