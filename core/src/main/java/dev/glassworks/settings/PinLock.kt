/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Base64
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.discovery.HaUrls
import dev.glassworks.manage.HaSignIn
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The optional PIN in front of managing this panel: the settings menu asks for it before it opens, and the Manage page
 * asks for it after the code the panel shows. The dashboard is never locked. It keeps people at the panel out of its
 * settings; it's no protection against someone with adb or the hardware.
 *
 * One per app ([dev.glassworks.Glassworks.pinLock]), so both surfaces share the PIN and the count of wrong tries. A
 * Home Assistant administrator may [set] or [clear] it without knowing it, which is the way back when it's forgotten: a
 * caller checks who asks, this class doesn't.
 *
 * That goes for the Home Assistant the PIN was set with only ([trustsHome]). Another address can come from the setup page,
 * or from anything on the network that says it is Home Assistant, and its administrators are whoever made it.
 *
 * Stored: a salted PBKDF2 hash, never the PIN, which is in no message or log line either. [check] and [set] take a
 * noticeable part of a second and write to disk, so they stay off the main thread. The rest is quick. Thread-safe.
 */
class PinLock(
    private val store: SharedPreferences,
    /** Someone could still get in without the PIN (Home Assistant's administrators, on the Manage page). None, no PIN. */
    private val wayBack: () -> Boolean = { true },
    /**
     * The address Manage signs people in at now ([dev.glassworks.KioskPrefs.haBase]), never the setting's name for it: before
     * Android 12 a `.local` name stands for whatever last answered to it. The PIN remembers which one it was set with ([trustsHome]).
     */
    private val home: () -> String? = { null },
    /** A line for the Log. Never gets a PIN. */
    private val log: (String) -> Unit = {},
    /** Time since the device started, asleep too: a changed clock neither shortens a wait nor stretches it. */
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) {
    sealed interface Check {
        /** The right PIN, or none is set. */
        data object Ok : Check
        /** [left] more tries before a wait. */
        data class Wrong(val left: Int) : Check
        /** Nothing is checked for [ms] more. */
        data class Wait(val ms: Long) : Check
    }

    private class Record(val rounds: Int, val salt: ByteArray, val hash: ByteArray)

    init {
        // The device started again since the last wrong try, so that clock did too. Count from its start: less time than
        // really passed, never more, so a restart can't shorten a wait.
        if (store.getLong(TRIED_AT, 0L) > elapsed()) store.edit().putLong(TRIED_AT, 0L).commit()
    }

    val isSet: Boolean get() = store.contains(PIN)

    /**
     * Offline Wi-Fi setup stays behind this PIN on a panel with touch: losing the network doesn't open the setup screen,
     * its hotspot or Bluetooth setup by themselves, and the owner opens Wi-Fi setup through Settings after entering the
     * PIN. Without touch there is no menu or keypad to reach, so offline recovery stays automatic.
     */
    fun locksWifiSetup(input: dev.glassworks.frame.Input): Boolean = isSet && input == dev.glassworks.frame.Input.TOUCH

    /** Names the PIN set now, and changes with it; null without one. Says nothing about the PIN itself. */
    val id: String? get() = store.getString(PIN, null)?.split(':')?.getOrNull(1)

    /** How long until a PIN is checked again; 0 when it is now. */
    fun waitMs(): Long {
        val wait = waitAfter(store.getInt(TRIES, 0))
        return if (wait == 0L) 0L else (store.getLong(TRIED_AT, 0L) + wait - elapsed()).coerceIn(0L, wait)
    }

    @Synchronized
    fun check(pin: String): Check {
        val stored = store.getString(PIN, null) ?: return Check.Ok
        waitMs().let { if (it > 0) return Check.Wait(it) }
        // Counted before it's checked: ending the app meanwhile is no free try.
        val tries = store.getInt(TRIES, 0) + 1
        store.edit().putInt(TRIES, tries).putLong(TRIED_AT, elapsed()).commit()
        val r = decode(stored)
        if (r != null && MessageDigest.isEqual(r.hash, hash(pin, r.salt, r.rounds))) {
            store.edit().remove(TRIES).remove(TRIED_AT).commit()
            return Check.Ok
        }
        val wait = waitMs()
        log(if (wait > 0) "Wrong settings PIN, $tries in a row: the next try waits ${waitAfter(tries) / 1000} s" else "Wrong settings PIN, $tries in a row")
        return if (wait > 0) Check.Wait(wait) else Check.Wrong(FREE_TRIES - tries)
    }

    /** Sets or replaces the PIN and forgets the wrong tries. [by]: who, for the Log; null is the person at the panel. Null, or why not, in words for them. */
    @Synchronized
    fun set(pin: String, by: String? = null): String? {
        problem(pin)?.let { return it }
        val had = isSet
        if (!had && !wayBack()) return settingsText("settings.pin.noWayBack")
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val rounds = rounds(salt)
        val record = listOf(rounds.toString(), encode(salt), encode(hash(pin, salt, rounds))).joinToString(":")
        if (!store.edit().putString(PIN, record).putString(HOME, home()).remove(TRIES).remove(TRIED_AT).commit()) return settingsText("settings.pin.notSaved")
        log("The settings PIN was ${if (had) "changed" else "set"} by ${by ?: "someone at the panel"}")
        return null
    }

    /** Removes the PIN and forgets the wrong tries. As [set]. */
    @Synchronized
    fun clear(by: String? = null): String? {
        if (!isSet) return null
        if (!store.edit().remove(PIN).remove(HOME).remove(TRIES).remove(TRIED_AT).commit()) return settingsText("settings.pin.notSaved")
        log("The settings PIN was turned off by ${by ?: "someone at the panel"}")
        return null
    }

    /** Whether the panel's Home Assistant is the one the PIN was set with, or none is set: only then its administrators get in without it. */
    fun trustsHome(): Boolean = !isSet || store.getString(HOME, null) == home()

    /** Someone past the PIN changed the panel's Home Assistant address: [to], which [homeProblem] looked at, counts from now on. */
    @Synchronized
    fun trustHome(to: String? = home()) {
        if (isSet) store.edit().putString(HOME, to).commit()
    }

    /** As [trustHome], to be saved in the same step as the new address: the app may stop between two. */
    fun homeEntry(to: String): (SharedPreferences.Editor) -> Unit = { if (isSet) it.putString(HOME, to) }

    private fun decode(s: String): Record? = runCatching {
        val (rounds, salt, hash) = s.split(':')
        Record(rounds.toInt(), Base64.decode(salt, FLAGS), Base64.decode(hash, FLAGS))
    }.getOrNull()

    companion object {
        /** In `kiosk.xml`, so a factory reset clears them ([dev.glassworks.KioskPrefs.resetSettings]). */
        const val PIN = "manage_pin"
        private const val HOME = "manage_pin_home"
        private const val TRIES = "manage_pin_tries"
        private const val TRIED_AT = "manage_pin_tried_at"

        val LENGTH = 4..8

        /** Wrong tries before the first wait. */
        private const val FREE_TRIES = 5
        private val WAITS_S = longArrayOf(30, 60, 300, 900)

        /** The wait after [tries] wrong ones in a row: from the fifth on, each makes the next wait longer, up to 15 min. */
        private fun waitAfter(tries: Int): Long =
            if (tries < FREE_TRIES) 0L else WAITS_S[minOf(tries - FREE_TRIES, WAITS_S.size - 1)] * 1000

        /**
         * Why Home Assistant at [base] can't be the way back from a forgotten PIN, in words, or null: it's off the network, or
         * nothing answers there. A set PIN may not go with such an address: one that has changed since the panel found it
         * would never be the panel's again. Looks a name up and asks the address, so off the main thread.
         */
        fun homeProblem(base: String?, local: (String) -> Boolean = { HaSignIn.isLocal(it) }, answers: (String) -> Boolean = ::answersAsHome): String? = when {
            base != null && !local(base) -> settingsText("settings.pin.homeAway")
            base == null || !answers(base) -> settingsText("settings.pin.homeSilent")
            else -> null
        }

        /** Whether [base] answers as Home Assistant now, as discovery checks it. */
        private fun answersAsHome(base: String): Boolean {
            val (status, body) = UrlConnectionPoster(timeoutMs = 5_000).get("$base/manifest.json", 32 * 1024)
            return HaUrls.looksLikeHaManifest(status, body)
        }

        /** Why [pin] can't be one, in words, or null. */
        fun problem(pin: String): String? =
            if (pin.length in LENGTH && pin.all { it in '0'..'9' }) null else settingsText("settings.pin.digits")

        private const val HASH_MS = 200L
        private const val SAMPLE = 2_000
        private const val MIN_ROUNDS = 10_000
        private const val MAX_ROUNDS = 200_000

        /**
         * As many rounds as this device does in about [HASH_MS], measured: panels differ tenfold, and the slowest (the
         * 32-bit S1 Plus) still has to answer at once.
         */
        private fun rounds(salt: ByteArray): Int {
            val from = System.nanoTime()
            hash("0000", salt, SAMPLE)
            val ns = (System.nanoTime() - from).coerceAtLeast(1)
            return (HASH_MS * 1_000_000 * SAMPLE / ns).coerceIn(MIN_ROUNDS.toLong(), MAX_ROUNDS.toLong()).toInt()
        }

        /** The one PBKDF2 Android 6 has. What's weak in SHA-1 (collisions) doesn't matter in it. */
        private fun hash(pin: String, salt: ByteArray, rounds: Int): ByteArray {
            val spec = PBEKeySpec(pin.toCharArray(), salt, rounds, 160)
            return try { SecretKeyFactory.getInstance("pbkdf2withhmacsha1").generateSecret(spec).encoded } finally { spec.clearPassword() }
        }

        private const val FLAGS = Base64.NO_WRAP or Base64.NO_PADDING
        private fun encode(b: ByteArray) = Base64.encodeToString(b, FLAGS)
    }
}
