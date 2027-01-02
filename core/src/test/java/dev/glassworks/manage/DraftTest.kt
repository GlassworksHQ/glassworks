/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a form that waits for a sign-in keeps ([Draft]), and what it never does. */
class DraftTest {
    @Test fun onlyTheFieldsThatHoldNoSecretAreKept() {
        fun draft(path: String, vararg form: Pair<String, String>): Draft? {
            val body = form.joinToString("&") { (k, v) -> HttpServer.enc(k) + "=" + HttpServer.enc(v) }
            return Draft.of(HttpRequest("POST", path, emptyMap(), mapOf("content-type" to "application/x-www-form-urlencoded"), body.toByteArray(), null), "/x", "Alex", 1)
        }
        val wifi = draft("/settings", "csrf" to "c", "section" to "network", "key" to "k", "network" to "Garden Shed", "password" to "p", "code" to "123456", "answer" to "a", "pin" to "1470", "new" to "2580")!!
        assertEquals(setOf("section", "key", "network"), wifi.values.keys)
        assertEquals("https://example.com/a.gwp", draft(Draft.SHARD_LINK, "url" to "https://example.com/a.gwp")!!.values["url"])
        for (u in listOf("https://example.com/a.gwp?token=x", "https://a:b@example.com/a.gwp", "https://example.com/#t")) assertNull(u, draft(Draft.SHARD_LINK, "url" to u))
        assertNull("a listed shard's checks would be lost", draft(Draft.SHARD_LINK, "url" to "https://example.com/a.gwp", "expected_key" to "k"))
        assertNull("a PIN's form, an ADB key's: nothing of theirs", draft("/security/usb/allow", "fingerprint" to "f"))
        assertNull(draft("/settings", "section" to "s", "key" to "k", "value" to "http://192.0.2.9/?t=secret"))
    }
}
