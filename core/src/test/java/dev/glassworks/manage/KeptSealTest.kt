/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom

/** A remembered browser's Home Assistant sign-in on disk: only that browser's cookie opens it, for that session. */
class KeptSealTest {
    private val random = SecureRandom()
    private val kept = HaSignIn.Kept("http://192.0.2.10:8123", "http://192.0.2.40:8099/", "REFRESH")
    private val cookie = "example-cookie"

    @Test fun onlyItsOwnCookieAndSessionOpenIt() {
        val sealed = KeptSeal.seal(kept, cookie, "one", random)!!
        assertFalse(sealed.contains("REFRESH"))
        val k = KeptSeal.open(sealed, cookie, "one")!!
        assertEquals(listOf(kept.haBase, kept.clientId, kept.refreshToken), listOf(k.haBase, k.clientId, k.refreshToken))
        assertNull(KeptSeal.open(sealed, "another-cookie", "one"))
        assertNull(KeptSeal.open(sealed, cookie, "two"))
        // What the panel stores of the cookie doesn't open it either.
        assertNull(KeptSeal.open(sealed, SessionStore.hash(cookie), "one"))
    }

    @Test fun aDamagedOneOpensNothing() {
        val sealed = KeptSeal.seal(kept, cookie, "one", random)!!
        assertNull(KeptSeal.open(sealed.dropLast(2) + if (sealed.endsWith("00")) "01" else "00", cookie, "one"))
        for (bad in listOf("", "zz", "00", sealed.take(20))) assertNull(KeptSeal.open(bad, cookie, "one"))
    }

    @Test fun theSameSignInNeverLooksTheSameTwice() {
        assertNotEquals(KeptSeal.seal(kept, cookie, "one", random), KeptSeal.seal(kept, cookie, "one", random))
    }
}
