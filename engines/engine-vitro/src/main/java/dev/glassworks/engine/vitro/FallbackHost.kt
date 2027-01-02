/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.PageHost

/**
 * What the fallback's page asks of the activity's [host] that Vitro has no say in: the answer is the one it gets without
 * Vitro. [VitroEngine] adds what it does have a say in. Main thread.
 */
internal abstract class FallbackHost(
    private val host: PageHost,
    private val inFront: () -> Boolean,
    /** The page that was asked for is a file, which nothing shows or saves. */
    private val nothingToShow: () -> Unit,
) : PageHost {
    override fun onTyped() = host.onTyped()
    override fun redirect(url: String): String? = host.redirect(url)
    override fun opensWindow(url: String): Boolean = host.opensWindow(url)
    // Home Assistant's own frontend: the activity's host decides, as without Vitro (#847).
    override fun trusts(url: String): Boolean = host.trusts(url)
    override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = host.onAndroidPermissions(permissions, answer)

    /** Null where the activity's host has none (a panel): the page then has what it had, and nobody is told. */
    override val onUnavailable: ((PageHost.Unavailable) -> Unit)?
        get() = host.onUnavailable?.let { tell ->
            { what ->
                if (inFront()) {
                    tell(what)
                    if (what == PageHost.Unavailable.DOWNLOAD) nothingToShow()
                }
            }
        }

    /** That it's over is always said: the page may be behind the native view by then. */
    override fun onFullScreen(leave: (() -> Unit)?) { if (leave == null || inFront()) host.onFullScreen(leave) }
}
