package dev.glassworks.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class OAuthTest {

    @Test
    fun origin() {
        assertEquals("http://192.168.1.100:8123", OAuth.origin("http://192.168.1.100:8123/s1-panel/home"))
        assertEquals("https://ha.example.com", OAuth.origin("https://HA.example.com/"))
        assertEquals("default http port is stripped", "http://192.0.2.10", OAuth.origin("http://192.0.2.10:80/"))
        assertEquals("default https port is stripped", "https://ha.example.com", OAuth.origin("https://ha.example.com:443/lovelace"))
        assertEquals("IPv6 default http port is stripped", "http://[fd00::5]", OAuth.origin("http://[fd00::5]:80/"))
        assertEquals("IPv6 default https port is stripped", "https://[fd00::5]", OAuth.origin("https://[FD00::5]:443/"))
        assertEquals("non-default port for http stays", "http://192.0.2.10:443", OAuth.origin("http://192.0.2.10:443/"))
        assertEquals("non-default port for https stays", "https://192.0.2.10:80", OAuth.origin("https://192.0.2.10:80/"))
        assertEquals("a user and password aren't part of it", "http://192.0.2.10:8123", OAuth.origin("http://user:secret@192.0.2.10:8123/"))
        assertEquals("userinfo and default port are both stripped", "http://192.0.2.10", OAuth.origin("http://user:pass@192.0.2.10:80/"))
        // The dashboard-loaded check: a page loaded with them is on the base, which has none (#449).
        assertTrue(FrontendUrls.sameOrigin("http://user:secret@192.0.2.10:8123/lovelace/0", "http://192.0.2.10:8123"))
        assertTrue(FrontendUrls.sameOrigin("http://192.0.2.10:8123/lovelace/0", "http://user:secret@192.0.2.10:8123"))
        assertTrue(FrontendUrls.sameOrigin("http://192.0.2.10/?external_auth=1", "http://192.0.2.10:80"))
        assertTrue(FrontendUrls.sameOrigin("https://ha.example.com/?external_auth=1", "https://ha.example.com:443"))
        assertFalse(FrontendUrls.sameOrigin("http://user:secret@192.0.2.11:8123/", "http://192.0.2.10:8123"))
        assertNull(OAuth.origin("ftp://x/"))
        assertNull(OAuth.origin("auto"))
    }

    @Test
    fun accessTokenCache() {
        var now = 0L
        val c = AccessTokenCache(marginMs = 60_000, clock = { now })
        assertNull(c.get())
        c.put("AT", 1800)
        assertEquals("AT", c.get())
        assertEquals(1800L, c.secondsLeft())
        now = 1_739_000L
        assertEquals("AT", c.get())
        now = 1_741_000L // less than 60 s left
        assertNull(c.get())
        c.put("AT2", 1800); c.clear()
        assertNull(c.get())
    }

    @Test
    fun aRefreshOfTheReplacedSignInNeverCachesOverTheNewOne() {
        // HaAuth.accessToken and onSignedIn, interleaved in the order that lost the new sign-in's token: the refresh
        // reads the sign-in (and its generation), the panel is signed in again as another user, then the refresh's
        // answer for the old sign-in comes back.
        val c = AccessTokenCache(clock = { 0L })
        c.replace("old-user-token", 1800)
        val refreshFor = c.generation()
        c.replace("new-user-token", 1800)
        assertFalse("the old sign-in's refresh is dropped", c.putIf(refreshFor, "old-user-refreshed", 1800))
        assertEquals("new-user-token", c.get())
        // A refresh of the sign-in that is still the panel's is cached as before.
        assertTrue(c.putIf(c.generation(), "new-user-refreshed", 1800))
        assertEquals("new-user-refreshed", c.get())
        // Signed out meanwhile: nothing goes back into the cache either.
        val beforeSignOut = c.generation()
        c.clear()
        assertFalse(c.putIf(beforeSignOut, "new-user-refreshed-again", 1800))
        assertNull(c.get())
    }

    @Test
    fun storedAuthToStringHidesTheToken() {
        assertFalse(StoredAuth("http://ha", "cid", "SECRET").toString().contains("SECRET"))
    }

    @Test
    fun externalAuthFlag() {
        assertEquals("http://h:8123/x?external_auth=1", FrontendUrls.withFlag("http://h:8123/x"))
        assertEquals("http://h:8123/x?a=1&external_auth=1#f", FrontendUrls.withFlag("http://h:8123/x?a=1#f"))
        assertEquals("http://h:8123/x?external_auth=1", FrontendUrls.withFlag("http://h:8123/x?external_auth=1"))
        assertTrue(FrontendUrls.hasFlag("http://h/?a=2&external_auth=1"))
        assertFalse(FrontendUrls.hasFlag("http://h/?external_auth=10"))
        val base = "http://192.168.1.100:8123"
        assertTrue(FrontendUrls.needsFlag("http://192.168.1.100:8123/s1-panel/home", base))
        assertFalse(FrontendUrls.needsFlag("http://192.168.1.100:8123/s1-panel/home?external_auth=1", base))
        assertFalse(FrontendUrls.needsFlag("http://192.168.1.100:8123/auth/authorize?x", base))
        assertFalse(FrontendUrls.needsFlag("http://192.168.1.100:8123/api/camera_proxy/x", base))
        assertFalse(FrontendUrls.needsFlag("http://other:8123/", base))
        assertFalse(FrontendUrls.needsFlag("http://192.168.1.100:8123/", null))
        assertTrue(FrontendUrls.isAuthorizePage("http://192.168.1.100:8123/auth/authorize?response_type=code", base))
        assertFalse(FrontendUrls.isAuthorizePage("http://192.168.1.100:8123/lovelace", base))
    }

    @Test
    fun aSignInIsOnlyForItsOwnOrigin() {
        // #467: any other origin is Home Assistant having moved (or another device): the token goes to neither.
        val auth = StoredAuth("http://192.0.2.20:8123", "http://192.0.2.10:8099/", "made-up")
        assertTrue(auth.isFor(null))
        assertTrue(auth.isFor("http://192.0.2.20:8123/lovelace/0?kiosk"))
        assertFalse(auth.isFor("http://192.0.2.21:8123")) // DHCP moved it
        assertFalse(auth.isFor("https://192.0.2.20:8123")) // https turned on at the same host
        assertFalse(auth.isFor("http://192.0.2.20:8124"))
        assertFalse(auth.isFor("http://homeassistant.local:8123"))
        assertTrue(StoredAuth("http://192.0.2.10:80", "cid", "rt").isFor("http://192.0.2.10"))
        assertTrue(StoredAuth("https://ha.example.com:443", "cid", "rt").isFor("https://ha.example.com/lovelace/0"))
    }

}
