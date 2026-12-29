/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** The same queue for reports and for removing a home's copy. It lives across Robolectric tests. */
internal val pageWriter = HaPageStorage::class.java.getDeclaredField("writes").apply { isAccessible = true }
    .get(null) as ExecutorService

/**
 * Finish the edits before Robolectric resets QueuedWork (#5195). Seeing the value in memory isn't enough:
 * apply() can still be waiting for disk work that the reset throws away, blocking the next test's report.
 */
internal fun finishPageWrites() {
    pageWriter.submit {}.get(5, TimeUnit.SECONDS)
}
