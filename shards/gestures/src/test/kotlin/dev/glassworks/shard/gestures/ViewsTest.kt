/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gestures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewsTest {
    @Test fun `a path is taken as people type or paste it`() {
        for (typed in listOf("/lovelace/kitchen", "lovelace/kitchen", " /lovelace/kitchen/ ", "http://homeassistant.local:8123/lovelace/kitchen?edit=1#top")) {
            assertEquals(typed, "/lovelace/kitchen", Views.path(typed))
        }
        assertEquals("", Views.path("  "))
        assertEquals("", Views.path("https://homeassistant.local:8123"))
    }

    @Test fun `next and previous go round the list`() {
        val views = listOf("/lovelace/a", "/lovelace/b", "/hall/0")
        assertEquals("/lovelace/b", Views.next(views, "/lovelace/a", 1))
        assertEquals("/lovelace/a", Views.next(views, "/hall/0", 1))
        assertEquals("/hall/0", Views.next(views, "/lovelace/a", -1))
        assertEquals("from elsewhere, the first", "/lovelace/a", Views.next(views, "/lovelace/hidden", 1))
        assertEquals("or the last", "/hall/0", Views.next(views, null, -1))
        assertNull(Views.next(emptyList(), "/lovelace/a", 1))
    }

    @Test fun `a dashboard on its own is where Home Assistant opened it`() {
        // Home Assistant shows /lovelace as /lovelace/0: Next must go on from there, not back to the start.
        val views = listOf("/lovelace", "/lovelace/kitchen", "/hall")
        assertEquals("/lovelace/kitchen", Views.next(views, "/lovelace/0", 1))
        assertEquals("/hall", Views.next(views, "/lovelace/kitchen", 1))
        assertEquals("/lovelace", Views.next(views, "/hall/0", 1))
        assertEquals("not a dashboard whose name only starts the same", "/lovelace", Views.next(views, "/hallway/0", 1))
    }
}
