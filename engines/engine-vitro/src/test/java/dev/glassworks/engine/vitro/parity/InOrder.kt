/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Work on several items at once, with the results in the items' order, whichever ended first. */
internal object InOrder {
    /** [work] on each of [items], [threads] at a time. One that throws, an [OutOfMemoryError] too, is a failure in its place: the others go on. */
    fun <T, R> map(items: List<T>, threads: Int, work: (T) -> R): List<Result<R>> {
        val pool = Executors.newFixedThreadPool(threads)
        return try {
            items.map { item -> pool.submit(Callable { runCatching { work(item) } }) }.map { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
