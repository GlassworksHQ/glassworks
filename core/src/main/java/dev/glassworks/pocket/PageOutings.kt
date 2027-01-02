/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.os.Handler
import android.os.Looper
import dev.glassworks.engine.PageHost.Unavailable
import dev.glassworks.i18n.Catalog

private val T = Catalog("pocket")

/**
 * What the page in front starts that isn't about Home Assistant's own pages: a link that leads out of the home, a file, a
 * camera on the whole screen. A link that fails says nothing about the home. Gecko may have put an empty page in place of
 * the one it was on, and doesn't tell (`PageAsksTest`): [reopen] opens that one again. Main thread.
 */
internal class PageOutings(private val say: (String) -> Unit, private val reopen: () -> Unit) {
    /** A link that leads out of the home loads, and the page someone has in front of them stays until it comes. */
    private var link = false
    private var leave: (() -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private val failed = Runnable {
        say(T("pocket.link.failed"))
        reopen()
    }

    /** A page starts to load. [over]: a page is there, and stays until this one comes. [out]: it's none of the home's. */
    fun started(over: Boolean, out: Boolean) {
        handler.removeCallbacks(failed)
        link = over && out
    }

    /** That load is over. True when it failed and the home has nothing to do with it. */
    fun stopped(success: Boolean): Boolean {
        val failedLink = link && !success
        link = false
        // A second tap ends the first one's load too: then the next one starts at once.
        if (failedLink) handler.postDelayed(failed, SAID_AFTER_MS)
        return failedLink
    }

    fun unavailable(what: Unavailable) = say(if (what == Unavailable.UPLOAD) T("pocket.file.upload") else T("pocket.file.download"))

    fun fullScreen(leave: (() -> Unit)?) { this.leave = leave }

    /** Back leaves the whole screen first. True when something had it. Once: the next one goes on whatever the page makes of it. */
    fun back(): Boolean {
        val it = leave ?: return false
        leave = null
        it()
        return true
    }

    /** The page goes, and all it started. */
    fun over() {
        handler.removeCallbacks(failed)
        link = false
        leave = null
    }

    private companion object { const val SAID_AFTER_MS = 300L }
}
