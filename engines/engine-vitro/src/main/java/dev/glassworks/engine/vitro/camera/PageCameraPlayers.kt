/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import android.content.Context
import android.os.Handler
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient

/**
 * The camera players for the dashboard on [haBase] (HLS and MJPEG, WebRTC once its player registers), on the
 * dashboard's own WebSocket ([client], the page's current one): one for the page's session, which looks each kind's
 * player up as a camera asks ([CameraPlayers.forHost]), so a player registered meanwhile counts. Moved out of
 * VitroEngine (#1736).
 */
internal fun pageCameraPlayers(
    context: Context, main: Handler, haBase: String, accessToken: () -> String?, client: () -> HaDashboardClient?, store: EntityStore,
): CameraPlayers? {
    if (haBase.isEmpty()) return null
    val host = CameraStreamHost(
        context = context,
        main = main,
        haBase = haBase.trimEnd('/'),
        accessToken = accessToken,
        callWs = { msg, done ->
            val c = client()
            if (c != null) c.callWs(msg, done) else done(false, null, null)
        },
        // A camera's exchange (a WebRTC offer and its candidates) belongs to one connection: it isn't sent again
        // on the next one, as a card's subscription is.
        subscribeWs = { msg, onEvent, onError ->
            val c = client()
            if (c != null) c.subscribeWs(msg, onEvent, onError, resubscribe = false) else { onError(null); {} }
        },
    )
    return CameraPlayers.forHost(host) { id -> store[id]?.entityPicture }
}
