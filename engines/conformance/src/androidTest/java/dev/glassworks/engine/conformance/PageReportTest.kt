/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Test

class PageReportTest {
    @Test fun aLateReportCannotUndoTheResizeOrTheTyping() {
        val ha = FakeHomeAssistant()
        try {
            fun deliver(path: String) { URI(ha.origin + path).toURL().readText() }
            // Replay the delivery order from #5649 without depending on how long either connection takes.
            deliver("/said/405/345/389/INPUT/10")
            deliver("/said/640/400/444/INPUT/9")
            deliver("/typed/text/milk/0/own/4")
            deliver("/typed/text/-/0/own/3")
            assertEquals("/said/405/345/389/INPUT", ha.latestReport("/said/"))
            assertEquals("/typed/text/milk/0/own", ha.latestReport("/typed/"))
        } finally {
            ha.stop()
        }
    }
}
