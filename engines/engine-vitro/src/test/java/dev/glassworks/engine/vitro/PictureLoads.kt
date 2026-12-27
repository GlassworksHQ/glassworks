/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.ImageLoads
import org.junit.rules.ExternalResource
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Check before Robolectric discards the looper that delivers the last image callback.
 * Layout and gesture fixtures need no images. Tests that decode pictures let their own work finish first.
 */
class PictureLoads(private val awaitPictures: Boolean = false, private val close: () -> Unit = {}) : ExternalResource() {
    private val started = System.nanoTime()

    override fun after() = try {
        checkPictures()
    } finally {
        close()
    }

    private fun checkPictures() {
        if (awaitPictures) {
            val deadline = System.nanoTime() + 10_000_000_000L
            while (ImageLoads.startedSince(started) > 0 && System.nanoTime() < deadline) {
                idleMainLooper()
                if (ImageLoads.startedSince(started) > 0) Thread.sleep(5)
            }
        }
        val pending = ImageLoads.startedSince(started)
        if (pending != 0) throw AssertionError("Pending image loads from this test: $pending. All pending loads: ${ImageLoads.describe()}")
    }
}
