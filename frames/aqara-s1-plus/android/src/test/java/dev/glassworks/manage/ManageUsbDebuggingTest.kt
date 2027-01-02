/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.Collections
import kotlin.random.Random

/** "Allow a new computer" on the Security page (#435), through the real server. Made-up keys only. */
class ManageUsbDebuggingTest {
    private fun key(seed: Int, name: String): AdbKey {
        val b = Random(seed).nextBytes(524).also { it[0] = 64; it[1] = 0; it[2] = 0; it[3] = 0 }
        return AdbKey.parse(Base64.getEncoder().encodeToString(b) + " " + name)!!
    }

    private val a = key(1, "alex@laptop")
    private val b = key(2, "sam@desktop")
    private val allowed = Collections.synchronizedList(ArrayList<String>())
    private val events = Collections.synchronizedList(ArrayList<String>())
    private val file = File(Files.createTempDirectory("adb").toFile(), "adb-computers.json")
    /** Android's answer once the approval is sent: a refusal comes back through the log. */
    private var refuseFor: String? = null
    private val computers: AdbComputers = AdbComputers(file, allow = { k ->
        allowed += k.base64
        refuseFor?.let { computers.refused(k.fingerprint, it.takeIf { w -> w != "null" }) }
        null
    }, event = { events += it }, confirmMs = 20)
    private val f = ManageFixture(usb = ManageUsbDebugging(computers, { "09:41" }, { events += it }))

    private fun ha() = f.Browser().apply { signInWithHa() }

    private fun withCode() = f.Browser().apply {
        get("/")
        post("/manage/code", mapOf("next" to "/"))
        post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
    }

    private fun ManageFixture.Browser.allow(fingerprint: String, remember: Boolean = true) =
        post(ManageUsbDebugging.ALLOW, mapOf("csrf" to csrf(), "fingerprint" to fingerprint) + if (remember) mapOf("remember" to "1") else emptyMap())

    private fun ManageFixture.Browser.remove(fingerprint: String) =
        post(ManageUsbDebugging.REMOVE, mapOf("csrf" to csrf(), "fingerprint" to fingerprint))

    @Test fun `the Security page shows the computer asking, its fingerprint and Allow`() {
        computers.asked(a)
        val page = ha().get("/security").text()
        assertTrue(page.contains("Allow a new computer"))
        assertTrue(page.contains("Fingerprint ${a.fingerprint.replace(":", ":<wbr>")}"))
        assertTrue(page.contains("Reported name: alex@laptop"))
        assertTrue(page.contains("""name="fingerprint" value="${a.fingerprint}""""))
        assertTrue(page.contains(">Allow this computer</button>"))
        assertFalse("never the key", page.contains(a.base64.take(40)))
    }

    /** Access is what counts: a computer whose name can't be shown is listed by its fingerprint, and can be removed. */
    @Test fun `computers without a name we can show are listed with their fingerprint and Remove`() {
        val unnamed = listOf(key(3, "José@PC"), key(4, "a".repeat(65)))
        val br = ha()
        for (k in unnamed) { computers.asked(k); br.allow(k.fingerprint) }
        val page = br.get("/security").text()
        for (k in unnamed) {
            assertEquals(null, k.name)
            assertTrue(page.contains("Fingerprint ${k.fingerprint.replace(":", ":<wbr>")}"))
            assertTrue(page.contains("""name="fingerprint" value="${k.fingerprint}""""))
        }
        assertEquals("both titled so", 3, page.split(">A computer<").size)
        br.remove(unnamed[0].fingerprint)
        assertEquals(listOf(unnamed[1]), computers.list().map { it.key })
    }

    @Test fun `an administrator signed in with Home Assistant allows it, and the Log says so with the fingerprint`() {
        computers.asked(a)
        val br = ha()
        val r = br.allow(a.fingerprint)
        assertEquals("/security?usb=allowed", r.headers["Location"])
        assertEquals(listOf(a.base64), allowed)
        assertEquals(listOf(a), computers.list().map { it.key })
        assertTrue(events.contains("Alex allowed adb key ${a.fingerprint} (alex@laptop) over USB, from now on; Android didn't refuse it"))
        val page = br.get("/security?usb=allowed").text()
        assertTrue(page.contains(ManageUsbDebugging.Result.FROM_NOW_ON.text))
        assertTrue("listed with Remove", page.contains(">Remove</button>") && page.contains("Added 09:41 by Alex"))
    }

    @Test fun `allowed once, it isn't listed`() {
        computers.asked(a)
        assertEquals("/security?usb=once", ha().allow(a.fingerprint, remember = false).headers["Location"])
        assertEquals(listOf(a.base64), allowed)
        assertTrue(computers.list().isEmpty())
    }

    @Test fun `signed in with the panel code there are no buttons, and a forged form is refused`() {
        computers.asked(a)
        computers.asked(b)
        computers.allowAsking(b.fingerprint, remember = true, who = "Alex")
        allowed.clear()
        computers.asked(a)
        val br = withCode()
        val page = br.get("/security").text()
        assertTrue(page.contains(a.fingerprint.replace(":", ":<wbr>")))
        assertFalse(page.contains("Allow this computer</button>"))
        assertFalse(page.contains(">Remove</button>"))
        assertTrue(page.contains(ManageUsbDebugging.NEEDS_HA))
        assertEquals("/security?usb=signin", br.allow(a.fingerprint).headers["Location"])
        assertEquals("/security?usb=signin", br.remove(b.fingerprint).headers["Location"])
        assertTrue("Android got nothing", allowed.isEmpty())
        assertEquals(listOf(b), computers.list().map { it.key })
        assertTrue(events.any { it.startsWith("Code sign-in tried to allow adb key ${a.fingerprint}") && it.contains("refused") })
        assertTrue(events.any { it.startsWith("Code sign-in tried to remove adb key ${b.fingerprint}") && it.contains("refused") })
    }

    @Test fun `another computer asking between showing and pressing is refused`() {
        computers.asked(a)
        val br = ha()
        assertTrue(br.get("/security").text().contains(a.fingerprint))
        computers.asked(b)
        assertEquals("/security?usb=changed", br.allow(a.fingerprint).headers["Location"])
        assertTrue(allowed.isEmpty())
        assertTrue(computers.list().isEmpty())
        assertTrue(br.get("/security?usb=changed").text().contains("""value="${b.fingerprint}""""))
    }

    @Test fun `removed by an administrator, it doesn't get in again`() {
        computers.asked(a)
        val br = ha()
        br.allow(a.fingerprint)
        assertEquals("/security?usb=removed", br.remove(a.fingerprint).headers["Location"])
        assertTrue(computers.list().isEmpty())
        assertTrue(events.contains("Alex removed adb key ${a.fingerprint} (alex@laptop) from the allowed list"))
        allowed.clear()
        computers.asked(a)
        assertTrue(allowed.isEmpty())
        assertEquals("/security?usb=gone", br.remove(a.fingerprint).headers["Location"])
    }

    @Test fun `a removal or a remembering that can't be saved says so`() {
        computers.asked(a)
        val br = ha()
        file.delete()
        File(file, "x").apply { parentFile.mkdirs(); writeText("x") }
        assertEquals("/security?usb=unsaved", br.allow(a.fingerprint).headers["Location"])
        assertEquals(listOf(a.base64), allowed)
        assertTrue(br.get("/security?usb=unsaved").text().contains("Allowed for this connection only"))
        file.deleteRecursively()
        computers.asked(a)
        br.allow(a.fingerprint)
        file.delete()
        File(file, "x").apply { parentFile.mkdirs(); writeText("x") }
        assertEquals("/security?usb=notremoved", br.remove(a.fingerprint).headers["Location"])
        assertEquals(listOf(a), computers.list().map { it.key })
    }

    @Test fun `Android refusing the approval says so, and nothing is listed`() {
        computers.asked(a)
        refuseFor = b.fingerprint
        val br = ha()
        assertEquals("/security?usb=refused", br.allow(a.fingerprint).headers["Location"])
        assertTrue(computers.list().isEmpty())
        assertTrue(br.get("/security?usb=refused").text().contains(ManageUsbDebugging.Result.REFUSED.text))
        assertFalse(events.any { it.contains("allowed adb key") })
    }

    @Test fun `while the panel can't read Android's log, Allow says so`() {
        val quiet = AdbComputers(File(file.parentFile, "quiet.json"), allow = { allowed += it.base64; null }, event = { events += it }, listening = { false })
        quiet.asked(a)
        val g = ManageFixture(usb = ManageUsbDebugging(quiet, { "09:41" }, { events += it }))
        val br = g.Browser().apply { signInWithHa() }
        assertEquals("/security?usb=unconfirmed", br.post(ManageUsbDebugging.ALLOW, mapOf("csrf" to br.csrf(), "fingerprint" to a.fingerprint, "remember" to "1")).headers["Location"])
        assertTrue(allowed.isEmpty())
        assertTrue(br.get("/security?usb=unconfirmed").text().contains(ManageUsbDebugging.Result.UNCONFIRMED.text))
    }

    @Test fun `Android refusing with no computer waiting says that, as the Log does`() {
        computers.asked(a)
        refuseFor = "null"
        val br = ha()
        assertEquals("/security?usb=notwaiting", br.allow(a.fingerprint).headers["Location"])
        assertTrue(br.get("/security?usb=notwaiting").text().contains("no computer is waiting now"))
        assertTrue(events.last(), events.last().endsWith("Android refused it, no computer is waiting"))
        assertTrue(computers.list().isEmpty())
    }

    @Test fun `forms without the session's token, from another site, or without a fingerprint are refused`() {
        computers.asked(a)
        val br = ha()
        assertEquals(403, br.post(ManageUsbDebugging.ALLOW, mapOf("fingerprint" to a.fingerprint, "remember" to "1")).status)
        assertEquals(403, br.post(ManageUsbDebugging.ALLOW, mapOf("csrf" to br.csrf(), "fingerprint" to a.fingerprint),
            headers = mapOf("origin" to "http://evil.example")).status)
        assertEquals(400, br.post(ManageUsbDebugging.ALLOW, mapOf("csrf" to br.csrf(), "fingerprint" to "x\ny")).status)
        assertEquals("signed out", "/", f.Browser().post(ManageUsbDebugging.ALLOW, mapOf("fingerprint" to a.fingerprint)).headers["Location"])
        assertTrue(allowed.isEmpty())
    }

    @Test fun `the diagnostics file drops the fingerprints the Log page shows`() {
        computers.asked(a)
        val br = ha()
        br.allow(a.fingerprint)
        f.log.append(LogEntry(f.now, LogEntry.Level.INFO, "Manage", events.last()))
        assertTrue(br.get("/log").text().contains("adb key ${a.fingerprint}"))
        val file = br.get("/log/diagnostics.txt").text()
        assertTrue(file, file.contains("adb key <fingerprint>"))
        assertFalse(file.contains(a.fingerprint))
    }

    @Test fun `a panel whose app can't answer has no such card or route`() {
        val plain = ManageFixture()
        val br = plain.Browser().apply { signInWithHa() }
        assertFalse(br.get("/security").text().contains("Allow a new computer"))
        assertEquals(404, br.post(ManageUsbDebugging.ALLOW, mapOf("csrf" to br.csrf(), "fingerprint" to a.fingerprint)).status)
        assertEquals(404, br.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to br.csrf(), "duration" to "30m")).status)
        assertEquals(404, br.post(ManageUsbDebugging.NET_DISABLE, mapOf("csrf" to br.csrf())).status)
    }

    @Test fun `a USB-only panel hides Network ADB and rejects its routes`() {
        val br = ha()
        val page = br.get("/security").text()
        assertFalse(page.contains("Network ADB"))
        assertEquals(404, br.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to br.csrf(), "duration" to "30m")).status)
        assertEquals(404, br.post(ManageUsbDebugging.NET_DISABLE, mapOf("csrf" to br.csrf())).status)
    }

    @Test fun `Network ADB card renders all 5 durations, live status, disable action, and enforces HA admin`() {
        var netState: NetworkAdb.State = NetworkAdb.State.Off
        val netCalls = Collections.synchronizedList(ArrayList<String>())
        val netEvents = Collections.synchronizedList(ArrayList<String>())
        val netController = object : NetworkAdb {
            override fun state(): NetworkAdb.State = netState
            override fun enable(duration: NetworkAdb.Duration, who: String): NetworkAdb.Outcome {
                netCalls += "enable:${duration.key}:$who"
                netEvents += "$who enabled Network ADB on port 5556 (${duration.label})"
                netState = if (duration == NetworkAdb.Duration.FOREVER) {
                    NetworkAdb.State.Active(5556, remainingSec = null, expiresEpochMs = null)
                } else {
                    NetworkAdb.State.Active(5556, remainingSec = duration.seconds, expiresEpochMs = 1_800_000_000_000L + duration.seconds * 1000L)
                }
                return NetworkAdb.Outcome.ENABLED
            }
            override fun disable(who: String): NetworkAdb.Outcome {
                netCalls += "disable:$who"
                netEvents += "$who disabled Network ADB"
                netState = NetworkAdb.State.Off
                return NetworkAdb.Outcome.DISABLED
            }
        }
        val netComputers = object : UsbComputers by computers {
            override val networkAdb: NetworkAdb get() = netController
        }
        val nf = ManageFixture(usb = ManageUsbDebugging(netComputers, { "10:11" }, { netEvents += it }, panelAddress = { "192.0.2.40" }))
        val admin = nf.Browser().apply { signInWithHa() }

        // Off state shows all 5 duration options with 30 mins selected by default
        val offPage = admin.get("/security").text()
        assertTrue(offPage.contains("Network ADB"))
        assertTrue(offPage.contains("USB or network ADB"))
        for (d in NetworkAdb.Duration.entries) {
            assertTrue("missing duration ${d.label}", offPage.contains("""value="${d.key}"""") && offPage.contains(d.label))
        }
        assertTrue(offPage.contains("""value="30m" checked"""))

        // Panel code sign-in cannot see Enable/Disable buttons and POST is refused
        val codeBrowser = nf.Browser().apply {
            get("/")
            post("/manage/code", mapOf("next" to "/"))
            post("/manage/code", mapOf("next" to "/", "code" to nf.shown.last()!!.code))
        }
        val codePage = codeBrowser.get("/security").text()
        assertFalse(codePage.contains(ManageUsbDebugging.NET_ENABLE))
        assertTrue(codePage.contains(ManageUsbDebugging.NET_NEEDS_HA))
        assertEquals("/security?net=signin", codeBrowser.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to codeBrowser.csrf(), "duration" to "30m")).headers["Location"])
        assertEquals("/security?net=signin", codeBrowser.post(ManageUsbDebugging.NET_DISABLE, mapOf("csrf" to codeBrowser.csrf())).headers["Location"])
        assertTrue("code sign-in must never reach controller", netCalls.isEmpty())

        // Invalid duration, missing CSRF, and cross-origin POST are refused
        assertEquals(400, admin.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to admin.csrf(), "duration" to "999d")).status)
        assertEquals(403, admin.post(ManageUsbDebugging.NET_ENABLE, mapOf("duration" to "30m")).status)
        assertEquals(403, admin.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to admin.csrf(), "duration" to "30m"),
            headers = mapOf("origin" to "http://evil.example")).status)

        // Enable 30 mins -> shows live target, remaining time, and Disable button
        val rOn = admin.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to admin.csrf(), "duration" to "30m"))
        assertEquals("/security?net=enabled", rOn.headers["Location"])
        assertEquals(listOf("enable:30m:Alex"), netCalls.toList())
        val activePage = admin.get("/security?net=enabled").text()
        assertTrue(activePage.contains("Active on 192.0.2.40:5556"))
        assertTrue(activePage.contains("adb connect 192.0.2.40:5556"))
        assertTrue(activePage.contains("30 min remaining · until 10:11"))
        assertTrue(activePage.contains(ManageUsbDebugging.NET_DISABLE))
        assertTrue(activePage.contains(">Disable</button>"))

        // Enable Until disabled -> shows Until disabled text
        admin.post(ManageUsbDebugging.NET_ENABLE, mapOf("csrf" to admin.csrf(), "duration" to "forever"))
        val foreverPage = admin.get("/security").text()
        assertTrue(foreverPage.contains("Until disabled"))

        // Disable -> returns to Off
        val rOff = admin.post(ManageUsbDebugging.NET_DISABLE, mapOf("csrf" to admin.csrf()))
        assertEquals("/security?net=disabled", rOff.headers["Location"])
        assertTrue(netEvents.contains("Alex disabled Network ADB"))
        assertTrue(admin.get("/security?net=disabled").text().contains(ManageUsbDebugging.NetResult.DISABLED.text))

        // Blocked & Unsupported states
        netState = NetworkAdb.State.Blocked("ro.adb.secure is not 1")
        val blockedPage = admin.get("/security").text()
        assertTrue(blockedPage.contains("Blocked"))
        assertTrue(blockedPage.contains("ro.adb.secure is not 1"))

        netState = NetworkAdb.State.Unsupported
        val unsupPage = admin.get("/security").text()
        assertTrue(unsupPage.contains(ManageUsbDebugging.NET_UNSUPPORTED))
    }

    @Test fun `security page loads security js and sets busy labels when ADB controls are present`() {
        var netState: NetworkAdb.State = NetworkAdb.State.Off
        val netController = object : NetworkAdb {
            override fun state(): NetworkAdb.State = netState
            override fun enable(duration: NetworkAdb.Duration, who: String) = NetworkAdb.Outcome.ENABLED
            override fun disable(who: String) = NetworkAdb.Outcome.DISABLED
        }
        val netComputers = object : UsbComputers by computers {
            override val networkAdb: NetworkAdb get() = netController
        }
        val nf = ManageFixture(usb = ManageUsbDebugging(netComputers, { "10:11" }, {}, panelAddress = { "192.0.2.40" }))
        val br = nf.Browser().apply { signInWithHa() }
        computers.asked(b)
        br.allow(b.fingerprint)
        computers.asked(a)

        val r = br.get("/security")
        val page = r.text()
        assertTrue(page.contains("""<script src="${ManagePages.SECURITY_SCRIPT}" defer></script>"""))
        assertTrue(page.contains("""data-working="Enabling…""""))
        assertTrue(page.contains("""data-working="Allowing…""""))
        assertTrue(page.contains("""data-working="Removing…""""))
        val csp = r.headers["Content-Security-Policy"]!!
        assertTrue(csp, csp.contains("script-src 'self'"))
        assertFalse(csp, csp.contains("unsafe-eval"))

        netState = NetworkAdb.State.Active(5556, 1800, null)
        assertTrue(br.get("/security").text().contains("""data-working="Disabling…""""))

        val js = br.get(ManagePages.SECURITY_SCRIPT)
        assertEquals(200, js.status)
        assertTrue(js.text().contains("aria-busy"))
    }

    @Test fun `formatRemaining formats durations cleanly`() {
        assertEquals("Less than 1 min", ManageUsbDebugging.formatRemaining(30))
        assertEquals("1 min", ManageUsbDebugging.formatRemaining(60))
        assertEquals("30 min", ManageUsbDebugging.formatRemaining(1800))
        assertEquals("1 hr", ManageUsbDebugging.formatRemaining(3600))
        assertEquals("1 hr 15 min", ManageUsbDebugging.formatRemaining(4500))
        assertEquals("8 hrs", ManageUsbDebugging.formatRemaining(28800))
        assertEquals("1 day", ManageUsbDebugging.formatRemaining(86400))
    }

    @Test fun `a stale or demoted HA session cannot allow or remove ADB computers`() {
        computers.asked(a)
        val stale = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val r = stale.allow(a.fingerprint)
        assertEquals(403, r.status)
        assertTrue(r.text().contains("needs to confirm it's you") && r.text().contains("name=\"next\" value=\"/security\""))
        assertTrue(allowed.isEmpty())

        val br = ha()
        f.user = HaUser("Alex", isAdmin = false)
        assertEquals(403, br.allow(a.fingerprint).status)
        assertTrue(allowed.isEmpty())
    }
}
