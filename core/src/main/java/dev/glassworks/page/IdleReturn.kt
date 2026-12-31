/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.page

import dev.glassworks.auth.FrontendUrls

/**
 * When the return to the dashboard opens it. Once a return has led somewhere, another one from there with the same aim
 * would only load the same page again, at every idle timeout: a page Home Assistant sends elsewhere stays. Main thread.
 */
class IdleReturn {
    /** The last return's dashboard and starting view, and the page it ended on. */
    private var aim: Pair<String, String?>? = null
    private var landed: String? = null

    /** Whether to open [dashboard], whose starting view is [start], from the page at [url]. */
    fun opens(url: String?, dashboard: String, start: String?): Boolean {
        if (!FrontendUrls.shouldReturnOnIdle(url, dashboard, start)) return false
        val next = dashboard to start
        if (next == aim && landed?.let { FrontendUrls.samePath(it, url) } == true) return false
        aim = next
        landed = null
        return true
    }

    /** The dashboard opened, at [url]. */
    fun landed(url: String?) {
        if (landed == null) landed = url
    }
}
