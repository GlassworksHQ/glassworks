/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * The panel's addresses, now and each time they change: Wi-Fi joining, a new address, another network. baresip reads
 * its addresses once, so a panel whose Wi-Fi comes up after the shard starts would register and then fail every call
 * (docs/research/sip-intercom-baresip.md, item 13); the intercom hands each new set to baresip instead.
 */
interface NetworkWatch {
    /**
     * Starts watching: [changed] gets the addresses now, then on each change, on a thread of the system's;
     * [validated] runs each time Android finds the default network reaches the internet.
     */
    fun start(changed: (List<String>) -> Unit, validated: () -> Unit = {})

    fun stop()
}

/** [NetworkWatch] over Android's default network. */
class DefaultNetworkWatch(context: Context) : NetworkWatch {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun start(changed: (List<String>) -> Unit, validated: () -> Unit) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var last: List<String>? = null
            private var valid = false
            private fun send(lp: LinkProperties?) {
                val now = addresses(lp)
                if (now != last) { last = now; changed(now) }
            }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = send(lp)
            override fun onLost(network: Network) { valid = false; send(null) }
            override fun onCapabilitiesChanged(network: Network, caps: android.net.NetworkCapabilities) {
                val now = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (now && !valid) validated()
                valid = now
            }
        }
        callback = cb
        cm.registerDefaultNetworkCallback(cb)
    }

    override fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }

    companion object {
        /** The addresses SIP can use: IPv4 first, then global IPv6; no loopback or link-local ones. */
        fun addresses(lp: LinkProperties?): List<String> {
            val all = lp?.linkAddresses?.map { it.address }.orEmpty().filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            return all.filterIsInstance<Inet4Address>().map { it.hostAddress!! } +
                all.filterIsInstance<Inet6Address>().map { it.hostAddress!!.substringBefore('%') }
        }
    }
}

/**
 * [Ringer] with the panel's ringtone, repeating until the call is answered or ends, or a ring tone when it has none
 * (some panels ship without sounds). It rings as a phone's ringtone does, so Android's Do not disturb settings
 * decide whether it's heard; the call's card shows either way.
 */
class SystemRinger(private val context: Context) : Ringer {
    private var ringtone: Ringtone? = null
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @Synchronized override fun start() {
        stop()
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
        if (uri != null && android.os.Build.VERSION.SDK_INT >= 28) {
            val r = RingtoneManager.getRingtone(context, uri)
            if (r != null) {
                r.audioAttributes = attributes
                r.isLooping = true
                runCatching { r.play() }.onSuccess { ringtone = r }
            }
        } else if (uri != null) {
            // Ringtone can't loop before API 28: a MediaPlayer that repeats until stop.
            val p = MediaPlayer()
            runCatching {
                p.setAudioAttributes(attributes)
                p.setDataSource(context, uri)
                p.isLooping = true
                p.prepare()
                p.start()
            }.onSuccess { player = p }.onFailure { p.release() }
        }
        if (ringtone == null && player == null) {
            tone = runCatching { ToneGenerator(AudioManager.STREAM_RING, 80) }.getOrNull()
                ?.also { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        }
    }

    @Synchronized override fun stop() {
        ringtone?.stop()
        ringtone = null
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        tone?.let { it.stopTone(); it.release() }
        tone = null
    }
}

/** [CallStream.Stream] on Android's STREAM_VOICE_CALL. A refusal (Do Not Disturb on some devices) leaves it as it was. */
class VoiceCallStream(context: Context) : CallStream.Stream {
    private val audio = context.getSystemService(AudioManager::class.java)
    override val max: Int get() = runCatching { audio?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 0 }.getOrDefault(0)
    override var index: Int
        get() = runCatching { audio?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ?: 0 }.getOrDefault(0)
        set(v) { runCatching { audio?.setStreamVolume(AudioManager.STREAM_VOICE_CALL, v, 0) } }
}

/** [CallStream.Store] in the shard's prefs, committed before the stream moves so a crash right after still finds it. */
class PrefsCallStreamStore(private val prefs: android.content.SharedPreferences) : CallStream.Store {
    override var raisedFrom: Int
        get() = prefs.getInt(KEY, -1)
        set(v) { prefs.edit().apply { if (v < 0) remove(KEY) else putInt(KEY, v) }.commit() }

    private companion object { const val KEY = "call_stream_raised_from" }
}
