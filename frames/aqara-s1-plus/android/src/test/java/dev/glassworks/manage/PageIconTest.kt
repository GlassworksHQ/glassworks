package dev.glassworks.manage

import dev.glassworks.testing.RepoFiles
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageIcon
import dev.glassworks.web.PageShell
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The browser tab on the panel's own pages (#5425): its icon ([PageIcon]), and which panel it is once signed in. */
@RunWith(RobolectricTestRunner::class)
class PageIconTest {
    private val icons = mapOf("/favicon.svg" to "image/svg+xml", "/favicon.ico" to "image/x-icon", "/apple-touch-icon.png" to "image/png")

    private fun asset(path: String) = RepoFiles.file("core/src/main/assets/manage$path").readBytes()

    private fun title(r: HttpResponse) = Regex("<title>(.*?)</title>").find(r.text())!!.groupValues[1]

    @Test fun anyoneOnThePanelsAddressGetsThem() {
        for (setUp in listOf(true, false)) for ((path, type) in icons) {
            val f = ManageFixture().apply { this.setUp = setUp }
            val r = f.Browser().get(path)
            assertEquals(path, 200, r.status)
            assertEquals(type, r.headers["Content-Type"])
            assertEquals("public,max-age=86400", r.headers["Cache-Control"])
            assertEquals("nosniff", r.headers["X-Content-Type-Options"])
            assertNull("no cookie with $path", r.headers["Set-Cookie"])
            assertArrayEquals(path, asset(path), r.body)
            assertTrue("no QR page's business", f.qrSeen.isEmpty())
        }
    }

    @Test fun butOnlyByThePanelsOwnNameAndOnlyToRead() {
        val f = ManageFixture()
        for (path in icons.keys) {
            assertEquals(400, f.server.handle(dev.glassworks.web.HttpRequest("GET", path, emptyMap(), mapOf("host" to "evil.example"))).status)
            assertEquals(405, PageIcon.answer("POST", path, ::asset)!!.status)
            assertEquals("a build without them", 404, PageIcon.answer("GET", path) { null }!!.status)
        }
        assertNull(PageIcon.answer("GET", "/favicon.svg/../inter.woff2", ::asset))
        assertNull(PageIcon.answer("GET", "/inter.woff2", ::asset))
    }

    @Test fun everyPageLinksThemAndMayLoadThem() {
        val b = ManageFixture().apply { remoteAllowed = true }.Browser()
        val out = listOf(b.get("/"), b.get("/manage/code"), b.get("/manage/ha/callback?state=no&code=no"))
        b.signInWithHa()
        for (r in out + listOf("/", "/log", "/security", "/nothing-here", ManagePages.PANELS, ManageRemote.PATH).map { b.get(it) }) {
            assertTrue(r.text().take(300), r.text().contains(PageIcon.HEAD))
            val csp = r.headers.getValue("Content-Security-Policy")
            assertTrue(csp, Regex("; img-src 'self'[ ;]").containsMatchIn(csp))
        }
        for (path in icons.keys) assertTrue(path, PageIcon.HEAD.contains("href=\"$path\""))
    }

    /** Tabs show the start of a title, and several panels may be open. */
    @Test fun theTabSaysWhichPanelFirst() {
        val f = ManageFixture()
        val b = f.Browser()
        b.signInWithHa()
        val panel = f.status.frame
        assertTrue(panel.isNotBlank())
        assertEquals("$panel · Glassworks", title(b.get("/")))
        assertEquals("$panel · Log", title(b.get("/log")))
        assertEquals("$panel · All panels", title(b.get(ManagePages.PANELS)))
        // A panel with a name of its own goes by it.
        assertEquals("Kitchen · Glassworks", ManagePages().tab(f.status.copy(name = "Kitchen")))
        assertEquals("Glassworks Panel · Glassworks", ManagePages().tab(f.status.copy(frame = "")))
    }

    /** What Home Assistant calls the panel (#5463), as text: it's somebody's words. */
    @Test fun aNamedPanelGoesByItsNameOnceSignedIn() {
        val f = ManageFixture().apply { status = status.copy(name = "Kitchen <b>") }
        val b = f.Browser()
        b.signInWithHa()
        assertEquals("Kitchen &lt;b&gt; · Log", title(b.get("/log")))
        val page = b.get("/").text()
        assertTrue("the sidebar's name, and its model", page.contains("<b>Kitchen &lt;b&gt;</b><small>${f.status.frame}</small>"))
        assertFalse(page.contains("Kitchen <b>"))
        for (path in listOf("/", "/log", "/manage/code")) assertFalse(path, f.Browser().get(path).text().contains("Kitchen"))
    }

    @Test fun signedOutItNamesNoPanel() {
        val f = ManageFixture()
        for (path in listOf("/", "/log", "/manage/code", "/manage/ha/callback?state=no&code=no")) {
            val r = f.Browser().get(path)
            assertEquals(path, PageShell.PRODUCT_NAME, title(r))
            assertFalse(path, r.text().substringBefore("</title>").contains(f.status.frame))
        }
    }

    /** Made by tools/branding/page-icons.mjs: run it again when glassworks.dev's favicon changes. */
    @Test fun theyAreTheBrandsAndSmall() {
        assertArrayEquals(RepoFiles.file("site/public/brand/favicon.svg").readBytes(), asset("/favicon.svg"))
        assertArrayEquals("an ICO with one picture", byteArrayOf(0, 0, 1, 0, 1, 0, 32, 32), asset("/favicon.ico").copyOf(8))
        assertEquals("PNG", String(asset("/apple-touch-icon.png"), 1, 3, Charsets.US_ASCII))
        assertTrue(icons.keys.sumOf { asset(it).size } < 12_000)
    }
}
