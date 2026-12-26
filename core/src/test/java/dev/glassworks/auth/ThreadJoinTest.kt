/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.glassworks.auth.HaThreadClientTest.FakeHa
import java.util.concurrent.Executor

class ThreadJoinTest {

    /** Records /auth/revoke calls; nothing else is expected. */
    private class FakeHttp : HttpPoster {
        val revoked = ArrayList<String>()
        var reachable = true
        override fun postForm(url: String, body: String): Pair<Int, String> {
            assertTrue(url, url.endsWith("/auth/revoke"))
            if (!reachable) return -1 to ""
            revoked += OAuth.parseQuery(body)["token"]!!
            return 200 to ""
        }
        override fun get(url: String, maxBytes: Int): Pair<Int, String> = error("unexpected GET $url")
    }

    private val direct = Executor { it.run() }
    private var now = 1_000L
    private val http = FakeHttp()
    private val delivered = ArrayList<ThreadFetch.Ok>()

    private fun join(
        ha: () -> FakeHa,
        panelToken: String? = null,
        haBase: String? = "http://ha:8123",
        deliverError: String? = null,
        exec: Executor = direct,
    ) = ThreadJoin(
        client = HaThreadClient { ha() },
        tokens = HaTokenClient(http),
        haBase = { haBase },
        panelToken = { done -> done(panelToken) },
        exec = exec,
        armMs = 600_000L,
        clock = { now },
    ).apply { deliver = { r -> delivered += r; deliverError } }

    @Test
    fun adminPanelJoinsWithoutAQrCode() {
        val j = join({ FakeHa(token = "PANEL") }, panelToken = "PANEL")
        j.start()
        assertTrue(j.state.toString(), j.state is ThreadJoin.State.Joined)
        assertEquals("ha-thread-1234", (j.state as ThreadJoin.State.Joined).networkName)
        assertEquals("0e080000000000010000000300000f", delivered.single().tlv)
        assertTrue("the panel's own sign-in is not revoked", http.revoked.isEmpty())
        assertFalse(j.armed())
    }

    @Test
    fun nonAdminPanelShowsTheQrCode() {
        val j = join({ FakeHa(token = "PANEL", admin = false) }, panelToken = "PANEL")
        j.start()
        assertTrue(j.state is ThreadJoin.State.NeedsAdmin)
        assertTrue(j.armed())
        assertTrue(delivered.isEmpty())
        now += 600_000L
        assertFalse("the QR route expires", j.armed())
    }

    /** #449: the panel's token goes only to the address its sign-in is for, not to one discovery found later. */
    @Test
    fun aSignInForAnotherAddressShowsTheQrCodeAndSendsNoToken() {
        val j = ThreadJoin(
            client = HaThreadClient { url -> error("no fetch to $url") },
            tokens = HaTokenClient(http),
            haBase = { "http://192.0.2.11:8123" },
            panelToken = { error("no token asked for") },
            exec = direct,
            tokenBase = { "http://192.0.2.10:8123" },
            clock = { now },
        )
        j.start()
        assertTrue(j.armed())
        assertEquals("the panel's sign-in is for another Home Assistant address", (j.state as ThreadJoin.State.NeedsAdmin).why)
    }

    /** A sign-in stored before #449 kept a user and password in its base: it still matches the base without them. */
    @Test
    fun aSignInStoredWithAUserAndPasswordStillMatches() {
        val j = ThreadJoin(
            client = HaThreadClient { FakeHa(token = "PANEL") },
            tokens = HaTokenClient(http),
            haBase = { "http://192.0.2.10:8123" },
            panelToken = { done -> done("PANEL") },
            exec = direct,
            tokenBase = { "http://user:secret@192.0.2.10:8123" },
            clock = { now },
        ).apply { deliver = { r -> delivered += r; null } }
        j.start()
        assertTrue(j.state.toString(), j.state is ThreadJoin.State.Joined)
    }

    @Test
    fun notSignedInShowsTheQrCode() {
        val j = join({ error("no fetch without a token") }, panelToken = null)
        j.start()
        assertTrue(j.armed())
        assertTrue((j.state as ThreadJoin.State.NeedsAdmin).why.contains("isn't signed in"))
    }

    @Test
    fun adminGrantIsUsedOnceAndRevoked() {
        val j = join({ FakeHa(token = "ADMIN") })
        j.arm()
        val o = j.onGrant(StoredAuth("http://ha:8123", "http://panel:8099/", "ADMIN-RT"), TokenResult.Ok("ADMIN", 1800, "ADMIN-RT"))
        assertTrue(o.ok)
        assertTrue(o.title.contains("ha-thread-1234"))
        assertEquals(listOf("ADMIN-RT"), http.revoked)
        assertEquals(1, delivered.size)
        assertFalse(j.armed())
        assertFalse("the page never shows the dataset", o.text.contains(delivered.single().tlv))
    }

    @Test
    fun grantIsRevokedEvenWhenItFails() {
        val j = join({ FakeHa(token = "ADMIN", admin = false) })
        j.arm()
        val o = j.onGrant(StoredAuth("http://ha:8123", "http://panel:8099/", "USER-RT"), TokenResult.Ok("ADMIN", 1800, "USER-RT"))
        assertFalse(o.ok)
        assertTrue(o.title.contains("administrator"))
        assertEquals(listOf("USER-RT"), http.revoked)
        assertTrue("still waiting for an administrator", j.armed())

        val crash = join({ throw IllegalStateException("boom") })
        assertFalse(crash.onGrant(StoredAuth("http://ha:8123", "c", "RT2"), TokenResult.Ok("AT", 1800, "RT2")).ok)
        assertEquals(listOf("USER-RT", "RT2"), http.revoked)
        assertTrue(crash.state is ThreadJoin.State.Failed)
    }

    @Test
    fun deliveryAndHaProblemsAreReported() {
        val refused = join({ FakeHa(token = "PANEL") }, panelToken = "PANEL", deliverError = "Thread router needs a newer root helper")
        refused.start()
        assertTrue((refused.state as ThreadJoin.State.Failed).reason.contains("root helper"))

        val noNet = join({ FakeHa(token = "PANEL", datasets = "[]") }, panelToken = "PANEL")
        noNet.start()
        assertTrue((noNet.state as ThreadJoin.State.Failed).reason.contains("no Thread network"))

        val noHa = join({ FakeHa() }, haBase = null)
        noHa.start()
        assertTrue(noHa.state is ThreadJoin.State.Failed)
    }

    /**
     * docs/i18n.md: a failure the panel words itself is in the panel's language on the overlay ([ThreadJoin.State.Failed.shown]);
     * the reason stays English for the Thread join sensor ([ThreadJoin.describe]) and the log. One the radio gave has no words of the panel's.
     */
    @Test
    fun aNoNetworkFailureIsGermanOnTheOverlayAndEnglishForTheSensor() {
        dev.glassworks.i18n.Language.android = { java.util.Locale.US }
        dev.glassworks.i18n.Language.reset()
        try {
            dev.glassworks.i18n.Language.setProfile("de")
            val noNet = join({ FakeHa(token = "PANEL", datasets = "[]") }, panelToken = "PANEL")
            noNet.start()
            val failed = noNet.state as ThreadJoin.State.Failed
            assertTrue(failed.reason, failed.reason.startsWith("Home Assistant has no Thread network yet"))
            assertTrue(ThreadJoin.describe(failed), ThreadJoin.describe(failed).startsWith("Couldn't join: Home Assistant has no Thread network yet"))
            assertEquals("Home Assistant hat noch kein Thread-Netzwerk (Einstellungen → Geräte & Dienste → Thread)", failed.shown?.invoke())

            val noHa = join({ FakeHa() }, haBase = null).apply { start() }.state as ThreadJoin.State.Failed
            assertEquals("Home Assistant's address isn't known yet", noHa.reason)
            assertEquals("Die Adresse von Home Assistant ist noch nicht bekannt", noHa.shown?.invoke())

            val refused = join({ FakeHa(token = "PANEL") }, panelToken = "PANEL", deliverError = "Thread router needs a newer root helper")
            refused.start()
            assertEquals(null, (refused.state as ThreadJoin.State.Failed).shown)
        } finally {
            dev.glassworks.i18n.Language.android = { java.util.Locale.getDefault() }
            dev.glassworks.i18n.Language.reset()
        }
    }

    @Test
    fun aRevokeThatFailsIsReported() {
        http.reachable = false
        val j = join({ FakeHa(token = "ADMIN") })
        j.arm()
        val o = j.onGrant(StoredAuth("http://ha:8123", "c", "ADMIN-RT"), TokenResult.Ok("ADMIN", 1800, "ADMIN-RT"))
        assertTrue(o.ok)
        assertTrue(o.text, o.text.contains("Refresh tokens"))
        assertFalse((j.state as ThreadJoin.State.Joined).revoked)
    }

    @Test
    fun anOlderAttemptsResultIsDropped() {
        val queued = ArrayList<Runnable>()
        val admin = join({ FakeHa(token = "ADMIN") }, panelToken = "PANEL", exec = { queued += it })
        admin.start() // the panel's own (non-admin) fetch is still out
        admin.onGrant(StoredAuth("http://ha:8123", "c", "RT2"), TokenResult.Ok("ADMIN", 1800, "RT2"))
        assertTrue(admin.state is ThreadJoin.State.Joined)
        queued.forEach { it.run() } // the panel's fetches answer late
        assertTrue("an admin's join isn't undone by the panel's late answer", admin.state is ThreadJoin.State.Joined)
    }

    @Test
    fun disarm() {
        val j = join({ FakeHa() })
        j.arm()
        j.disarm()
        assertEquals(ThreadJoin.State.Idle, j.state)
        assertFalse(j.armed())
    }

    @Test
    fun urlAndDescriptions() {
        assertEquals("http://10.0.0.5:8099/thread", ThreadJoin.url("10.0.0.5"))
        assertTrue(ThreadJoin.describe(ThreadJoin.State.NeedsAdmin(2_000, "x"), now = 1_000).contains("Scan the QR code"))
        assertTrue(ThreadJoin.describe(ThreadJoin.State.NeedsAdmin(2_000, "x"), now = 3_000).contains("expired"))
        assertTrue(ThreadJoin.describe(ThreadJoin.State.Joined("net")).contains("net"))
    }

    /** Somebody picked something else for the radio while Home Assistant was asked: that's no failure. */
    @Test
    fun aJoinNobodyWantsAnyMoreEndsQuietly() {
        val j = join({ FakeHa(token = "PANEL") }, panelToken = "PANEL", deliverError = ThreadJoin.NOT_WANTED)
        j.start()
        assertTrue(j.state.toString(), j.state is ThreadJoin.State.Idle)
    }
}
