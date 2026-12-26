/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.junit.Assume.assumeTrue
import org.junit.Test
import dev.glassworks.web.PageShell.Look
import java.io.File

/**
 * The pages the panel serves from its QR codes (#63), as HTML files to render in a browser at phone and
 * desktop sizes. Illustrative values only. Skipped unless asked:
 *   ./gradlew :glassworks-core:testDebugUnitTest --tests '*SignInPageMockups*' -Ps1MockupDir=<dir>
 */
class SignInPageMockups {
    private val ha = "http://homeassistant.local:8123"

    private fun save(name: String, r: SignInServer.Response) {
        val out = File(System.getProperty("s1.mockupDir")!!, "qr").apply { mkdirs() }
        File(out, "$name.html").writeBytes(r.body)
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)
        val server = SignInServer(0, { ha }, HaTokenClient(UrlConnectionPoster()), { _, _ -> })
        save("01-sign-in", server.handle(SignInServer.Request("GET", "/signin", emptyMap(), emptyMap())))
        val auth = dev.glassworks.i18n.Catalog("auth")
        save("02-signed-in", SignInServer.page(200, "OK", auth("auth.page.done.title"), auth("auth.page.done.body"), Look.DONE,
            tile = SignInServer.haTile(ha, dot = true), footHtml = SignInServer.MANAGE_FOOT))
        for ((device, name) in listOf("s1" to "Aqara S1 Plus", "tablet" to "Pixel Tablet")) {
            for (state in PanelPage.State.entries) {
                save("add-$device-${state.name.lowercase()}", PanelPage.draw(state, name, "Harbour House", entry = "Garden light"))
            }
        }
        save("03-thread", SignInServer.page(200, "OK", "Share your Thread network", "The panel joins it as a Thread router.", Look.START,
            tile = SignInServer.infoTile("Sign in as a Home Assistant <b>administrator</b>. The panel uses it once to copy the network's settings, then signs out."),
            button = SignInServer.button("Continue to Home Assistant", SignInServer.THREAD_CONTINUE), foot = "Your network key is never shown or logged."))
        save("04-joining", SignInServer.page(200, "OK", "Joining Example Thread", "The panel has the network's settings and is joining as a router. You can close this page.",
            Look.DONE, tile = SignInServer.networkTile("Example Thread", 15)))
        save("05-expired", server.handle(SignInServer.Request("GET", "/callback", mapOf("state" to "nope", "code" to "x"), emptyMap())))
        save("06-ha-not-found", SignInServer(0, { null }, HaTokenClient(UrlConnectionPoster()), { _, _ -> })
            .handle(SignInServer.Request("GET", "/signin", emptyMap(), emptyMap())))
        save("07-cancelled", server.handle(SignInServer.Request("GET", "/callback", mapOf("error" to "access_denied"), emptyMap())))
        save("08-not-waiting", SignInServer(0, { ha }, HaTokenClient(UrlConnectionPoster()), { _, _ -> }, thread = null)
            .handle(SignInServer.Request("GET", "/nope", emptyMap(), emptyMap())))
        // A sign-in the setup page started (#453): its errors lead back to the setup page.
        val fromSetup = mapOf("cookie" to "${SignInServer.HANDOFF}0=nope")
        // Kiln's sign-in window (#453), where the browser didn't let it close itself
        save("11-kiln-signed-in", SignInServer.page(200, "OK", "Signed in", "Kiln has moved on.", Look.DONE))
        save("09-expired-from-setup", server.handle(SignInServer.Request("GET", "/callback", mapOf("state" to "nope", "code" to "x"), fromSetup)))
        save("10-another-browser", SignInServer(0, { ha }, HaTokenClient(UrlConnectionPoster()), { _, _ -> }).let { s ->
            val host = mapOf("host" to "192.0.2.10:8099")
            val state = OAuth.parseQuery(java.net.URI(s.handle(SignInServer.Request("GET", SignInServer.CONTINUE, mapOf("then" to "setup"), host)).headers["Location"]!!).rawQuery)["state"]!!
            s.handle(SignInServer.Request("GET", "/callback", mapOf("state" to state, "code" to "x"), host))
        })
        // Kiln's sign-in on an Android that can't resolve .local names, with no address found for the name yet.
        val offline = object : HttpPoster {
            override fun postForm(url: String, body: String) = -1 to "Unable to resolve host"
            override fun get(url: String, maxBytes: Int) = -1 to ""
        }
        save("12-not-found-yet", SignInServer(0, { ha }, HaTokenClient(offline), { _, _ -> },
            reach = { dev.glassworks.web.LocalRoute.NoAddressYet(it, "homeassistant.local") }, addressWaitMs = 0).let { s ->
            val host = mapOf("host" to "192.0.2.20:8099")
            val state = OAuth.parseQuery(java.net.URI(s.handle(SignInServer.Request("GET", SignInServer.CONTINUE, mapOf("then" to "kiln"), host)).headers["Location"]!!).rawQuery)["state"]!!
            s.handle(SignInServer.Request("GET", "/callback", mapOf("state" to state, "code" to "x"), host))
        })
    }
}
