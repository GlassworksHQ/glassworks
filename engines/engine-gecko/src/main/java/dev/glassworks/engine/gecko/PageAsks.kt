/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import dev.glassworks.engine.PageHost
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate

/** What one page asks for besides showing itself, on its way to [host]: a file either way, or the whole screen. */
internal class PageAsks(private val host: PageHost, private val here: (GeckoSession) -> Boolean) {
    /** The session something has the whole screen in. */
    private var full: GeckoSession? = null

    /** Gecko cancels every prompt of a session without a delegate, and this one's too: it only tells of a file picker. */
    fun watch(session: GeckoSession) {
        if (host.onUnavailable == null) return
        session.promptDelegate = object : PromptDelegate {
            override fun onFilePrompt(session: GeckoSession, prompt: PromptDelegate.FilePrompt): GeckoResult<PromptDelegate.PromptResponse>? {
                if (here(session)) host.onUnavailable?.invoke(PageHost.Unavailable.UPLOAD)
                return null
            }
        }
    }

    /** Gecko can't show what came, and nothing saves it. */
    fun download(session: GeckoSession) { if (here(session)) host.onUnavailable?.invoke(PageHost.Unavailable.DOWNLOAD) }

    fun fullScreen(session: GeckoSession, on: Boolean) {
        if (!here(session)) return
        if (!on) return over()
        full = session
        host.onFullScreen { if (full === session) session.exitFullScreen() }
    }

    /** Nothing has the whole screen any more: it left by itself, or its session goes. */
    fun over() {
        if (full == null) return
        full = null
        host.onFullScreen(null)
    }
}
