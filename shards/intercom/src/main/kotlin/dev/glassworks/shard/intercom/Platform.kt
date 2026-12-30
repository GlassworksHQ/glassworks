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
import android.net.Uri
import android.util.Log
import java.io.File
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
 * [Ringer] with the sound the owner chose, or the panel's ringtone, repeating until the call is answered or ends, or a
 * ring tone when it has none (some panels ship without sounds). It rings as a phone's ringtone does, so Android's Do not
 * disturb settings decide whether it's heard; the call's card shows either way.
 */
class SystemRinger(private val context: Context, private val sound: RingSound) : Ringer {
    private var ringtone: Ringtone? = null
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @Synchronized override fun start() {
        stop()
        val gain = sound.begin()
        player = sound.chosen?.let { play(gain) { p -> if (it.startsWith("/")) p.setDataSource(it) else p.setDataSource(context, Uri.parse(it)) } }
        if (player != null) return
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
        if (uri != null && android.os.Build.VERSION.SDK_INT >= 28) {
            val r = RingtoneManager.getRingtone(context, uri)
            if (r != null) {
                r.audioAttributes = attributes
                r.isLooping = true
                r.volume = gain
                runCatching { r.play() }.onSuccess { ringtone = r }
            }
        } else if (uri != null) {
            // Ringtone can't loop before API 28: a MediaPlayer that repeats until stop.
            player = play(gain) { it.setDataSource(context, uri) }
        }
        if (ringtone == null && player == null) {
            tone = runCatching { ToneGenerator(AudioManager.STREAM_RING, (TONE_VOLUME * gain).toInt()) }.getOrNull()
                ?.also { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        }
    }

    /** A player that repeats [source] until [stop], or null when it can't. */
    private fun play(gain: Float, source: (MediaPlayer) -> Unit): MediaPlayer? {
        val p = MediaPlayer()
        return runCatching {
            p.setAudioAttributes(attributes)
            source(p)
            p.isLooping = true
            p.setVolume(gain, gain)
            p.prepare()
            p.start()
            p
        }.onFailure { p.release() }.getOrNull()
    }

    @Synchronized override fun volume() {
        if (ringtone == null && player == null) return
        val gain = sound.begin()
        player?.let { runCatching { it.setVolume(gain, gain) } }
        if (android.os.Build.VERSION.SDK_INT >= 28) ringtone?.volume = gain
    }

    @Synchronized override fun stop() {
        ringtone?.stop()
        ringtone = null
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        tone?.let { it.stopTone(); it.release() }
        tone = null
        sound.end()
    }

    companion object {
        private const val TONE_VOLUME = 80

        /** The panel's ringtones, as Android's own sound settings list them. Blocks. */
        fun ringtones(context: Context): List<RingSettings.Tone> = runCatching {
            val manager = RingtoneManager(context).apply { setType(RingtoneManager.TYPE_RINGTONE) }
            manager.cursor.use { c ->
                List(c.count) { n ->
                    val uri = manager.getRingtoneUri(n).toString()
                    c.moveToPosition(n)
                    RingSettings.Tone(c.getString(RingtoneManager.TITLE_COLUMN_INDEX).orEmpty(), uri)
                }
            }
        }.onFailure { Log.w("Glassworks.Intercom", "couldn't read the panel's ringtones", it) }.getOrDefault(emptyList())

        /** Whether Android can play [file]. Blocks. */
        fun plays(file: File): Boolean {
            val p = MediaPlayer()
            return runCatching {
                p.setDataSource(file.path)
                p.prepare()
                p.trackInfo.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }
            }.getOrDefault(false).also { p.release() }
        }
    }
}

/** [CallStream.Stream] on one of Android's streams, [type]. A refusal (Do Not Disturb on some devices) leaves it as it was. */
class AndroidStream(context: Context, private val type: Int) : CallStream.Stream {
    private val audio = context.getSystemService(AudioManager::class.java)
    override val max: Int get() = runCatching { audio?.getStreamMaxVolume(type) ?: 0 }.getOrDefault(0)
    override var index: Int
        get() = runCatching { audio?.getStreamVolume(type) ?: 0 }.getOrDefault(0)
        set(v) { runCatching { audio?.setStreamVolume(type, v, 0) } }
    // Silent and vibrate are STREAM_RING at 0. Moving it then switches the ringer back on, or Android refuses.
    override val movable: Boolean
        get() = type != AudioManager.STREAM_RING || runCatching { audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL }.getOrDefault(false)
}

/** [CallStream.Store] in the shard's prefs, committed before the stream moves so a crash right after still finds it. */
class PrefsCallStreamStore(private val prefs: android.content.SharedPreferences, private val key: String = CALL) : CallStream.Store {
    override var raisedFrom: Int
        get() = prefs.getInt(key, -1)
        set(v) { prefs.edit().apply { if (v < 0) remove(key) else putInt(key, v) }.commit() }

    companion object {
        const val CALL = "call_stream_raised_from"
        const val RING = "ring_stream_raised_from"
    }
}
