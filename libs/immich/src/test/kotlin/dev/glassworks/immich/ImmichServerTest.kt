/* SPDX-License-Identifier: MIT */

package dev.glassworks.immich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** Which addresses the client talks to: HTTPS anywhere, plain HTTP only on the local network. */
class ImmichServerTest {
    @Test fun `what people paste comes out as one base`() {
        for (raw in listOf("https://photos.example.com", " https://photos.example.com/ ", "https://photos.example.com/api", "https://photos.example.com/api/")) {
            val s = ImmichServer.parse(raw)!!
            assertEquals(raw, "https://photos.example.com", s.base)
            assertEquals("https://photos.example.com/api", s.api)
            assertFalse(s.plainHttp)
        }
        assertEquals("https://example.com:8443/immich", ImmichServer.parse("https://Example.com:8443/immich/api")!!.base)
    }

    @Test fun `plain http only to a local address or a local name`() {
        for (ok in listOf("http://192.168.1.20:2283", "http://10.0.0.5", "http://172.20.1.1", "http://169.254.10.10", "http://100.101.102.103",
            "http://immich.local:2283", "http://[fd12:3456::1]:2283", "http://[fe80::1]", "http://127.0.0.1:2283", "http://localhost:2283")) {
            val s = ImmichServer.parse(ok)
            assertTrue(ok, s != null && s.plainHttp)
        }
        for (bad in listOf("http://photos.example.com", "http://198.51.100.7", "http://[2001:db8::1]", "http://172.32.0.1")) {
            assertNull(bad, ImmichServer.parse(bad))
        }
        // A name is local when every address it has is: the caller's lookup decides.
        val home = ImmichServer.parse("http://nas.home.arpa:2283") { listOf(InetAddress.getByName("192.168.1.30")) }
        assertTrue(home!!.plainHttp)
        assertNull(ImmichServer.parse("http://nas.home.arpa") { listOf(InetAddress.getByName("192.168.1.30"), InetAddress.getByName("203.0.113.9")) })
    }

    @Test fun `anything else is no server`() {
        for (bad in listOf("", "photos.example.com", "ftp://photos.example.com", "https://", "https://user:pw@photos.example.com",
            "https://photos.example.com/?x=1", "https://photos.example.com/#a", "https://photos .example.com", "https://" + "a".repeat(3000))) {
            assertNull(bad, ImmichServer.parse(bad))
        }
    }
}
