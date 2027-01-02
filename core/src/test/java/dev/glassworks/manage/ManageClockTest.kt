/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** A panel without a clock of its own starts with a wrong date after a power cut, and every clock is put right by a little now and then. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ManageClockTest {
    private val ha = "http://192.0.2.10:8123"
    private val t0 = 1_780_000_000_000L
    private val dir = Files.createTempDirectory("gw-clock").toFile()
    private var wall = t0
    private var mono = 10_000L
    private fun clients() = ClientStore(File(dir, "clients.json"), clock = { wall }, mono = { mono })
    private fun signedIn(s: ClientStore) = s.createOAuth("App", setOf(ManageScope.DIAGNOSTICS), "Alex", ha, "mcp", "app-1")!!

    /** Refused would be for good: the app drops its sign-in. */
    @Test fun anAppRenewsItsSignInBeforeTheDateIsRightAgain() {
        val t = signedIn(clients())
        wall = 100_000L; mono = 5_000L
        assertTrue(clients().refresh(t.refresh, "app-1", ha) is ClientStore.Refreshed.Ok)
    }

    @Test fun aSmallCorrectionBackRefusesNothing() {
        val s = clients()
        val t = signedIn(s)
        wall -= 3_000L; mono += 1_000L
        assertTrue("access token", s.lookup(t.access, ha) is ClientStore.Lookup.Ok)
        assertTrue("refresh", s.refresh(t.refresh, "app-1", ha) is ClientStore.Refreshed.Ok)
    }

    @Test fun aBrowserStaysSignedInThroughIt() {
        val s = SessionStore(File(dir, "sessions.json"), clock = { wall })
        val (token, session) = s.create("Alex", SignedInWith.HOME_ASSISTANT, "Chrome", remember = true, haBase = ha)
        wall -= 3_000L
        assertNotNull("signed in", s.lookup(token, ha))
        assertTrue("the sweep ends the Home Assistant sign-in of one that isn't here", session.id in s.liveIds())
    }

    @Test fun aReplacedRefreshTokenRunsOutByTheTimeThatPassedNotByTheDate() {
        for (jump in listOf(600_000L, -600_000L)) {
            val s = clients()
            val first = signedIn(s)
            val renewed = s.refresh(first.refresh, "app-1", ha) as ClientStore.Refreshed.Ok
            wall += jump; mono += 2_000L
            val again = s.refresh(first.refresh, "app-1", ha)
            assertTrue("a retry 2 s later, the date $jump off: $again", again is ClientStore.Refreshed.Ok)
            assertEquals(renewed.tokens.refresh, (again as ClientStore.Refreshed.Ok).tokens.refresh)
            mono += ClientStore.REUSE_MS
            assertTrue("too late", s.refresh(first.refresh, "app-1", ha) is ClientStore.Refreshed.Replayed)
        }
    }

    @Test fun aRetryDoesntRunTwiceForASmallCorrectionBack() {
        val s = ApiIdempotency(null, clock = { wall })
        var ran = 0
        fun ask() = s.execute("o", "r1", "fp", null, { _, _ -> }, {}, {}, { ran++; Triple(200, JSONObject(), true) }, { _, _ -> })
        ask()
        wall -= 1_000L; ask()
        wall -= ApiIdempotency.TTL_MS - 1_000L; ask()
        assertEquals(1, ran)
        wall -= 1L; ask()
        assertEquals("kept under a date that was wrong: it says nothing about now", 2, ran)
    }

    @Test fun whatIsWrittenIsThereWholeOrTheOldFileStays() {
        val f = File(dir, "new/folder/kept.json")
        assertTrue("it makes the folder", writeSynced(f, "one".toByteArray()))
        assertTrue(writeSynced(f, "two".toByteArray()))
        assertEquals("two", f.readText())
        assertEquals("nothing left beside it", listOf("kept.json"), f.parentFile!!.list()!!.toList())
        // It can't be written: a folder is where the other file would go.
        File(f.parentFile, "kept.json.tmp/in the way").apply { parentFile!!.mkdirs(); writeText("x") }
        assertFalse(writeSynced(f, "three".toByteArray()))
        assertEquals("two", f.readText())
    }

    /** The app's start reads this file on the main thread: it may not wait for the flash there. */
    @Test fun readingAtTheStartWritesNothingAndTheSweepDoes() {
        val f = File(dir, "sessions.json")
        SessionStore(f, clock = { wall }).create("Alex", SignedInWith.HOME_ASSISTANT, "Chrome", remember = true, haBase = ha)
        val before = f.readText()
        wall += 31L * 24 * 3600 * 1000
        val s = SessionStore(f, clock = { wall })
        assertTrue(s.liveIds().isEmpty())
        assertEquals("as it was", before, f.readText())
        s.dropExpired()
        assertEquals("[]", f.readText())
    }
}
