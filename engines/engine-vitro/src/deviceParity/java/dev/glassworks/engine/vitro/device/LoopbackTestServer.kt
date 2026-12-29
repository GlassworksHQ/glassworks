/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.web.HttpServer
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI

/** The fixture owns the port. A path cannot select another server, even through a redirect. */
private fun loopback(port: Int, path: String, prefix: String = ""): HttpURLConnection {
    require(port in 1..65535 && path.startsWith("/") && !path.startsWith("//"))
    val endpoint = URI("http", null, "127.0.0.1", port, prefix + path, null, null)
    return (endpoint.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 5_000
        readTimeout = 5_000
    }
}

internal fun HttpServer.openTestPath(path: String) = loopback(localPort, path)

internal fun VitroIslandServer.openTestPath(path: String): HttpURLConnection {
    ensureStarted()
    return loopback(port, path, capPath)
}
