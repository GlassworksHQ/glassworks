/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import org.junit.Assert.assertNull
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** Collection can lag behind a GC request. Give the first case's object time to disappear. */
internal fun assertCollected(ref: WeakReference<*>, what: String, laterCases: Int) {
    val timeoutSeconds = 10L
    val start = System.nanoTime()
    while (ref.get() != null && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(timeoutSeconds)) {
        System.gc()
        System.runFinalization()
        Thread.sleep(100)
    }
    assertNull("The first case's $what is still held after $laterCases more cases and $timeoutSeconds s of collections", ref.get())
}
