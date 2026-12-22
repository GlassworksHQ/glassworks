/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import android.util.Log
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.island.VitroIslandServer
import org.json.JSONObject

/** The hosts of a page's web islands (moved out of [VitroEngine]): what each island's page may load and ask for, and what's done when its content is gone. */
internal class IslandPages(
    /** The activity's own host. */
    private val host: PageHost,
    private val server: VitroIslandServer,
    private val main: Handler,
    private val logTag: String,
    /** The origin of the Home Assistant on screen. */
    private val origin: () -> String?,
    private val disposed: () -> Boolean,
    /** Opens a link the panel's way, with back. */
    private val navigate: (String) -> Unit,
    /** Island pages whose content went away, on the main thread. */
    private val gone: (Set<Page>) -> Unit,
) {
    /** Those whose content went away this turn, handled together. Main thread. */
    private val dead = LinkedHashSet<Page>()
    private var posted = false

    /**
     * What one island's page reports: its own host, so a crashed or killed content process names the island it
     * took. Only permissions go on to the activity's host.
     */
    inner class Host : PageHost {
        /** The page this host is for, set once the engine opened it. */
        var page: Page? = null
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() {}
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        // The island's page stays the island's: a card's link or `window.open` (a calendar event's link, an `<a
        // href>`) would load that site at card size with no way back. It opens as a native card's `url` action
        // does instead ([navigate]: the panel's page, with back).
        override fun allowsLoad(url: String): Boolean {
            // An island document of the island server (`/<cap>/__vitro/island/<id>`), never another of its paths or hosts.
            if (url == "about:blank" || server.isIslandPage(url)) return true
            val haPath = server.haPath(url) ?: ingressHaPath(url, server)
            when {
                // Another document the island server proxies from HA (a `/local/help.html`): HA's own page for it,
                // with back, never in the card's window, and without the island server's capability.
                haPath != null -> if (!islandLeaks(haPath, server)) main.post { if (!disposed()) navigate(haPath) }
                (url.startsWith("http://") || url.startsWith("https://")) && !islandLeaks(url, server) -> main.post { if (!disposed()) navigate(url) }
            }
            return false
        }
        // The activity's host decides, as for every page (#847). An island document of this app's own island server
        // (its capability path, never another of its paths, port or host) stands in for the Home Assistant page its
        // card would be on: trusted when that Home Assistant's origin is (#1923, a camera card's talk button). A
        // frame of another site inside the island asks for itself, as on HA's page.
        override fun trusts(url: String): Boolean =
            host.trusts(url) || (server.isIslandPage(url) && origin()?.let(host::trusts) == true)
        // The island's page draws nothing again: it never goes to another build of its card, and its card gets a
        // new one. Islands whose content lives on keep theirs.
        override fun onContentGone(killed: Boolean) {
            dead += page ?: return
            if (posted) return
            posted = true
            main.post {
                posted = false
                val pages = dead.toSet()
                dead.clear()
                if (disposed()) return@post
                Log.w(logTag, "${pages.size} island page(s) lost their content process (${if (killed) "killed" else "crashed"}); reopening them unless they keep dying")
                gone(pages)
            }
        }
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) =
            host.onAndroidPermissions(permissions, answer)
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }
}
