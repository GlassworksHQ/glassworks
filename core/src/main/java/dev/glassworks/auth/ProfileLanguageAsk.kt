/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

/**
 * Asks Home Assistant for the signed-in user's profile language ([HaGatewayClient.profileLanguage]) for one sign-in:
 * the one stored when it starts. A token goes only to that sign-in's Home Assistant. If the panel is signed in again
 * (another user, another Home Assistant, a sign-out) before the token arrives, or before the socket opens, nothing is
 * sent and the answer is null. [HaAuth.askProfileLanguage] runs it; tests run its steps.
 */
internal object ProfileLanguageAsk {
    fun ask(
        /** The stored sign-in now ([HaAuth.stored]): read at the start, and again before anything goes out. */
        stored: () -> StoredAuth?,
        /** An access token for the stored sign-in, or null; answers on any thread. */
        token: (done: (String?) -> Unit) -> Unit,
        /** Off the caller's thread: [read] opens a socket. */
        background: (() -> Unit) -> Unit,
        read: (base: String, token: String) -> HaGatewayClient.ProfileLanguage?,
        done: (HaGatewayClient.ProfileLanguage?) -> Unit,
    ) {
        val asked = stored() ?: return done(null)
        token { t ->
            if (t == null || stored() != asked) return@token done(null)
            background {
                // The sign-in may have changed while the thread started: the token stays home then too.
                done(if (stored() == asked) read(asked.haBase, t) else null)
            }
        }
    }
}
