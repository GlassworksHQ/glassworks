/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.Context
import android.media.AudioAttributes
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
    /** Starts watching: [changed] gets the addresses now, then on each change, on a thread of the system's. */
    fun start(changed: (List<String>) -> Unit)

    fun stop()
}

/** [NetworkWatch] over Android's default network. */
class DefaultNetworkWatch(context: Context) : NetworkWatch {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun start(changed: (List<String>) -> Unit) {
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var last: List<String>? = null
            private fun send(lp: LinkProperties?) {
                val now = addresses(lp)
                if (now != last) { last = now; changed(now) }
            }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = send(lp)
            override fun onLost(network: Network) = send(null)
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

/** [Ringer] with the panel's ringtone, or a ring tone when it has none (some panels ship without sounds). */
class SystemRinger(private val context: Context) : Ringer {
    private var ringtone: Ringtone? = null
    private var tone: ToneGenerator? = null

    @Synchronized override fun start() {
        stop()
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
        val r = uri?.let { RingtoneManager.getRingtone(context, it) }
        if (r != null) {
            r.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (android.os.Build.VERSION.SDK_INT >= 28) r.isLooping = true
            runCatching { r.play() }.onSuccess { ringtone = r }
        }
        if (ringtone == null) {
            tone = runCatching { ToneGenerator(AudioManager.STREAM_RING, 80) }.getOrNull()
                ?.also { it.startTone(ToneGenerator.TONE_SUP_RINGTONE) }
        }
    }

    @Synchronized override fun stop() {
        ringtone?.stop()
        ringtone = null
        tone?.let { it.stopTone(); it.release() }
        tone = null
    }
}
