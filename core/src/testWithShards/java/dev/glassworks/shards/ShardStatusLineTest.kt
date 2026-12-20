/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.glassworks.shard.ShardStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** A running shard's status line (#2492): one line, at most 80 characters, one change a second, gone on stop. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShardStatusLineTest {
    private val looper = shadowOf(Looper.getMainLooper())
    private var clock = 10_000L
    private val line = ShardStatusLine(Handler(Looper.getMainLooper())) { clock }

    /** Lets [ms] pass, on the clock and the main looper alike. */
    private fun pass(ms: Long) {
        clock += ms
        looper.idleFor(Duration.ofMillis(ms))
    }

    private fun shown() = line.current?.let { "${it.state}: ${it.text}" }

    @Test fun `a line is one line of at most 80 characters`() {
        assertEquals("Connected to 2 panels", ShardStatusLine.clean("  Connected\nto  2\r\npanels "))
        val long = "x".repeat(100)
        assertEquals(80, ShardStatusLine.clean(long).length)
        assertEquals("x".repeat(79) + "…", ShardStatusLine.clean(long))
        assertEquals("y".repeat(80), ShardStatusLine.clean("y".repeat(80)))
    }

    @Test fun `the first change shows at once, then at most one a second, the last of a burst winning`() {
        line.show("Connecting…", ShardStatus.State.WORKING)
        pass(0)
        assertEquals("WORKING: Connecting…", shown())
        line.show("Connected", ShardStatus.State.OK)
        line.show("Couldn't connect", ShardStatus.State.PROBLEM)
        pass(500)
        assertEquals("not yet: a second hasn't passed", "WORKING: Connecting…", shown())
        pass(500)
        assertEquals("PROBLEM: Couldn't connect", shown())
        line.clear()
        pass(1000)
        assertNull(shown())
    }

    @Test fun `stop clears the line, and nothing shown after it shows`() {
        line.show("Connected", ShardStatus.State.OK)
        pass(0)
        line.show("Later", ShardStatus.State.OK)
        line.stop()
        assertNull(shown())
        pass(2000)
        line.show("After stop", ShardStatus.State.OK)
        pass(2000)
        assertNull(shown())
    }
}
