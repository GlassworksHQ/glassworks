/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import android.os.SystemClock
import dev.glassworks.auth.HaGatewayClient.ProfileLanguage

/**
 * Where the panel's language comes from (docs/i18n.md): the Android language until the panel is signed in to Home
 * Assistant, then the HA user's profile language. It tells [Language] (pane-api), which picks among Glassworks's
 * languages and fires the one change signal.
 *
 * The profile is read three ways:
 * - from the engine's own HA connection, live, when it has one ([dev.glassworks.engine.Engine.watchLanguage]: Vitro);
 * - once at start and at each sign-in, with a one-off websocket ([read]), in any engine;
 * - again when the settings menu opens ([menuOpened]), at most once a minute: in GeckoView nothing else hears a
 *   profile change, since HA's own page holds the only long-lived connection.
 *
 * A sign-out goes back to the Android language. Every source shares one count of what happened ([seq]): a read's
 * answer counts only if nothing came after the read started (a live tag, a sign-in change, a newer read), so an older
 * answer never overwrites a newer one.
 */
class PanelLanguage(
    private val signedIn: () -> Boolean,
    /** Asks HA for the profile language; answers on any thread, null when HA couldn't be asked or didn't answer. */
    private val ask: (done: (ProfileLanguage?) -> Unit) -> Unit,
    private val setProfile: (String?) -> Unit = Language::setProfile,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val log: (String) -> Unit = {},
) {
    /** Counts live tags, sign-in changes and reads started. Guarded by this. */
    private var seq = 0L
    @Volatile private var lastRead: Long? = null

    /** At start: the engine's live language if it has one, and one read now when signed in. */
    fun start(watch: ((String) -> Unit) -> AutoCloseable?) {
        // Kept for the process, as this is: MainActivity makes one PanelLanguage per process.
        val live = watch(::heard) != null
        log("Language: the HA profile's, ${if (live) "live from the engine and " else ""}read at start, at sign-in and when the menu opens")
        if (signedIn()) read()
    }

    /** The engine heard the profile's language ([tag]), live: the newest word, while signed in. */
    fun heard(tag: String) {
        if (!signedIn()) return
        synchronized(this) { seq++; setProfile(tag) }
    }

    /** The sign-in changed ([now]: signed in). */
    fun signedInChanged(now: Boolean) {
        if (now) read() else synchronized(this) { seq++; lastRead = null; setProfile(null) }
    }

    /** The settings menu opened: the profile is read again if the last read is a minute old. */
    fun menuOpened() {
        val last = lastRead
        if (signedIn() && (last == null || clock() - last >= REREAD_MS)) read()
    }

    /** Asks HA once; its answer sets the profile language, or clears it when the profile has none. */
    fun read() {
        val asked = synchronized(this) { ++seq }
        lastRead = clock()
        ask { answer ->
            if (answer == null) return@ask
            synchronized(this) { if (seq == asked) setProfile(answer.tag) }
        }
    }

    companion object {
        const val REREAD_MS = 60_000L
    }
}
