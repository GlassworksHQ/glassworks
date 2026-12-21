/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import dev.glassworks.engine.PagePort
import org.json.JSONObject

/** What the app tells a page as it connects ([MainActivity]'s page host, [dev.glassworks.engine.PageHost.onConnect]). */
internal object PageConnect {
    /** [port]'s greeting: the app's current [state] (presence, light, screen, voice). [config]: the app's settings. */
    fun greet(port: PagePort, state: JSONObject, config: JSONObject) {
        port.post(JSONObject().put("type", "state").put("state", state))
    }
}
