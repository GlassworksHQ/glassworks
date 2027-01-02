/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A remembered browser's Home Assistant sign-in as 1.3.0-beta.2 left it on disk: only that browser's cookie opens it, for that session. */
class KeptSealTest {
    private val cookie = "example-cookie-0123456789abcdefghijklmnopq"

    /** Made outside this code, in beta.2's format: an iv, then AES-256-GCM of `{"ha":…,"client":…,"refresh":"REFRESH"}`. */
    private val sealed = "000102030405060708090a0b55b6174c6f312086bb5d015f62fb93e62f542589720597a239df13f4d86225d03b6efb6344c8c416" +
        "53e84e058f659f44fba017db9157df21941b6b43a470966609a1af3846a9cc01698d4dba31e8bab33ca2d1692d27a3c8853d8a2d7acfa47c9dc09e680d6e"

    @Test fun onlyItsOwnCookieAndSessionOpenIt() {
        val k = KeptSeal.open(sealed, cookie, "SESSION1")!!
        assertEquals(listOf("http://192.0.2.10:8123", "http://192.0.2.40:8099/", "REFRESH"), listOf(k.haBase, k.clientId, k.refreshToken))
        assertEquals("not used until it's given a time", 0L, k.untilMs)
        assertNull(KeptSeal.open(sealed, "another-cookie", "SESSION1"))
        assertNull(KeptSeal.open(sealed, cookie, "SESSION2"))
        // What the panel stores of the cookie doesn't open it either.
        assertNull(KeptSeal.open(sealed, SessionStore.hash(cookie), "SESSION1"))
    }

    @Test fun aDamagedOneOpensNothing() {
        assertNull(KeptSeal.open(sealed.dropLast(2) + "00", cookie, "SESSION1"))
        for (bad in listOf("", "zz", "00", sealed.take(20))) assertNull(KeptSeal.open(bad, cookie, "SESSION1"))
    }
}
