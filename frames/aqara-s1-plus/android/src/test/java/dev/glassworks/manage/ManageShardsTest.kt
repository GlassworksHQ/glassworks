/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Application
import android.content.Context
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardSigningKey
import dev.glassworks.shards.CatalogInstaller
import dev.glassworks.shards.CatalogPage
import dev.glassworks.shards.OfficialCatalog
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardLinks
import dev.glassworks.shards.ShardsPage
import dev.glassworks.shards.ShardUpdates
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Installing shards on the Manage page (#940): only a live-verified Home Assistant administrator, confirmed on the
 * install screen (no panel code). An upload is refused before its body is read, cut off past the size cap, and leaves
 * nothing behind when it fails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ManageShardsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val work = Files.createTempDirectory("manage-shards").toFile()
    private val host by lazy { ShardHost(app, AppBuild("1.2.0", 10200, debug = false)) }
    private var free = 4L * 1024 * 1024 * 1024
    private var restarts = 0
    private val officialKeys = HashSet<dev.glassworks.shard.format.ShardKey>()
    private val fetched = ArrayList<String>()
    private val served = HashMap<String, () -> ByteArray>()
    private val links = ShardLinks { url, _, _ ->
        fetched += url
        val body = served[url]?.invoke() ?: throw IOException("HTTP 404")
        ShardLinks.Fetched(body.inputStream(), "\"v1\"", null)
    }
    private val incoming get() = File(File(app.filesDir, ShardHost.ROOT), ".incoming").list().orEmpty().toList()

    private lateinit var f: ManageFixture
    private val shards by lazy {
        val updates = ShardUpdates(host.store, links, { app.getSharedPreferences("updates-test", Context.MODE_PRIVATE) }, background = { it() }, now = { f.now })
        ManageShards(host, links, updates, freeSpace = { free }, restart = { restarts++ }, now = { f.now }, official = { it in officialKeys })
    }

    private fun fixture(): ManageFixture = ManageFixture(shards = shards).also { x ->
        f = x
        x.statusFn = { x.status.copy(sections = x.status.sections + ShardsPage(host) {}.section()) }
    }

    private fun gwp(version: String = "1.0.0", uses: List<String> = listOf("network"), key: ShardSigningKey = KEY): ByteArray {
        val src = File(work, "src-$version-${System.nanoTime()}").apply { mkdirs() }
        val dex = File(src, "classes.dex").apply { writeText("dex\n035\u0000 hello $version") }
        val m = ShardManifest("hello", "Hello", version, "Example Labs", "com.example.Hello", 1, 26, emptyList(), uses)
        val out = File(work, "hello-$version-${System.nanoTime()}.gwp")
        ShardPackageWriter.write(out, m, linkedMapOf("classes.dex" to dex, "icon.svg" to File(work, "icon.svg").apply { writeText("<svg/>") }, "words/en.json" to File(work, "words/en.json").apply { parentFile.mkdirs(); writeText("{}") }), key)
        return out.readBytes()
    }

    private fun form(file: ByteArray, boundary: String = "----gwtest7MA4YWxkTrZu0gW"): Pair<ByteArray, String> {
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"package\"; filename=\"hello.gwp\"\r\nContent-Type: application/octet-stream\r\n\r\n"
        val tail = "\r\n--$boundary--\r\n"
        return (head.toByteArray() + file + tail.toByteArray()) to "multipart/form-data; boundary=$boundary"
    }

    private fun admin(): ManageFixture.Browser = fixture().Browser().also { it.signInWithHa() }

    private fun withCode(x: ManageFixture): ManageFixture.Browser = x.Browser(remote = "192.0.2.78").also { b ->
        b.get("/")
        b.post("/manage/code", mapOf("next" to "/"))
        b.post("/manage/code", mapOf("next" to "/", "code" to x.shown.last()!!.code))
    }

    private fun token(page: String): String = Regex("""name="t" value="([0-9a-f]+)"""").find(page)!!.groupValues[1]

    @Test fun catalogCardsRequireAnAdministratorAndConfirmationButNoPanelCode() {
        val b = admin()
        val url = OfficialCatalog.url("hello", "1.0.0")
        val bytes = gwp()
        served[url] = { bytes }
        val entry = OfficialCatalog.Entry(
            "hello", "Hello", "A greeting.", "1.0.0", "Example Labs", 1, 26,
            emptyList(), listOf("network"), emptyList(), KEY.publicKey.fingerprint, "MIT", "https://example.com/",
            OfficialCatalog.Gwp(url, MessageDigest.getInstance("SHA-256").digest(bytes), bytes.size.toLong()),
        )
        val installer = CatalogInstaller(host.store, links, work, { free }, { it() })
        val catalog = CatalogPage(OfficialCatalog(listOf(entry)), host.store, installer, host.panel, { restarts++ }) { true }
        f.statusFn = { f.status.copy(sections = f.status.sections + ShardsPage(host, catalog = catalog) {}.section()) }
        val key = "catalog:hello/install"
        val form = mapOf("key" to key, "section" to "shards", "value" to SettingsItem.Action.RUN)
        val other = withCode(f)
        assertFalse(other.get("/shards").text().contains(key))
        assertEquals(403, other.post("/settings", form + ("csrf" to other.csrf())).status)
        f.now += 31_000
        val page = b.get("/shards").text().also { Mockup.page("shards", it) }
        assertTrue(page.contains("""name="key" value="$key""""))
        assertTrue(page.contains(">Install and enable</button>"))
        assertFalse(page.contains(KEY.publicKey.fingerprint))
        val request = form + ("csrf" to b.csrf())
        val question = b.post("/settings", request)
        assertTrue(question.text().contains("Install and enable Hello?"))
        assertTrue("nothing before the answer", fetched.isEmpty())
        val shown = f.shown.size
        assertEquals(303, b.post("/settings", request + ("answer" to question.answer()!!)).status)
        assertEquals("the pinned hash and key are the trust: the panel shows no code", shown, f.shown.size)
        assertEquals(setOf("hello"), host.store.enabledIds())
        assertEquals(1, restarts)
    }

    @Test fun anUploadWithoutASignInIsRefusedBeforeItsBodyIsRead() {
        val x = fixture()
        val (body, type) = form(gwp())
        val read = AtomicLong()
        val r = x.Browser().upload(body, type, csrf = "anything", read = read)
        assertEquals(403, r.status)
        assertEquals("not a byte of the body", 0L, read.get())
        assertTrue(incoming.isEmpty())
    }

    @Test fun anUploadWithAWrongTokenIsRefusedBeforeItsBodyIsReadAndOneWithOnlyThePanelsCodeIsDropped() {
        val b = admin()
        val (body, type) = form(gwp())
        val read = AtomicLong()
        assertEquals("another site's form", 403, b.upload(body, type, csrf = "forged", read = read).status)
        assertEquals("no token", 403, b.upload(body, type, csrf = null, read = read).status)
        assertEquals(0L, read.get())
        val code = withCode(f)
        val r = code.upload(body, type, csrf = code.csrf(), read = read)
        assertTrue(code.follow(r).text().contains("Only a Home Assistant administrator can do this."))
        assertEquals("read to the end, so the browser shows the answer", body.size.toLong(), read.get())
        assertTrue("and none of it kept", incoming.isEmpty())
        assertTrue(f.events.any { it.contains("tried to upload a shard: refused, that needs a Home Assistant sign-in") })
    }

    /** A form's head, then [fileBytes] zeros, made as they're read: no 100 MB array. [read] counts what was read. */
    private fun generated(fileBytes: Long, boundary: String, read: AtomicLong): java.io.InputStream {
        val head = "--$boundary\r\nContent-Disposition: form-data; name=\"package\"; filename=\"big.gwp\"\r\n\r\n".toByteArray()
        return object : java.io.InputStream() {
            var at = 0L
            val total = head.size + fileBytes
            override fun read(): Int {
                if (at >= total) return -1
                val b = if (at < head.size) head[at.toInt()].toInt() and 0xFF else 0
                at++; read.incrementAndGet()
                return b
            }
            override fun read(buf: ByteArray, off: Int, len: Int): Int {
                if (at >= total) return -1
                val n = minOf(len.toLong(), total - at).toInt()
                for (i in 0 until n) buf[off + i] = if (at + i < head.size) head[(at + i).toInt()] else 0
                at += n; read.addAndGet(n.toLong())
                return n
            }
        }
    }

    private fun streamed(b: ManageFixture.Browser, body: java.io.InputStream, length: Long, boundary: String) =
        f.server.handle(dev.glassworks.web.HttpRequest("POST", ManageShards.UPLOAD, mapOf("csrf" to b.csrf()),
            mapOf("host" to b.host, "origin" to "http://${b.host}", "content-type" to "multipart/form-data; boundary=$boundary",
                "cookie" to b.cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }), ByteArray(0), "192.0.2.77", null, body, length))

    @Test fun anUploadLongerThanTheCapIsRefusedByItsLengthAndDropped() {
        val b = admin()
        val read = AtomicLong()
        val length = ShardPackage.MAX_ZIP + 1024 * 1024
        val r = streamed(b, generated(length, "gwB", read), length, "gwB")
        assertTrue(b.follow(r).text().contains("That file is larger than a shard can be."))
        assertTrue("read to the end, or the browser shows a lost connection instead", read.get() >= length)
        assertTrue(incoming.isEmpty())
        // One far longer isn't worth the wait.
        read.set(0)
        val far = 4 * ShardPackage.MAX_ZIP
        assertEquals(303, streamed(b, generated(far, "gwB", read), far, "gwB").status)
        assertEquals(0L, read.get())
    }

    @Test fun aBodyLargerThanTheCapIsCutOffWhileItStreams() {
        val b = admin()
        val read = AtomicLong()
        // A length under the cap, and a file that runs past it: the copy stops at the cap, not at the body's end.
        val file = ShardPackage.MAX_ZIP + 8L * 1024 * 1024
        val r = streamed(b, generated(file, "gwC", read), ShardPackage.MAX_ZIP, "gwC")
        assertTrue(b.follow(r).text().contains("That file is larger than a shard can be."))
        assertTrue(incoming.isEmpty())
    }

    @Test fun aFailedUploadLeavesNothingBehind() {
        val b = admin()
        val (whole, type) = form(gwp())
        // Cut short: the browser went away mid-upload.
        assertTrue("role=\"alert\"" in b.follow(b.upload(whole.copyOf(whole.size / 2), type, b.csrf())).text())
        // Not a package at all.
        assertTrue("role=\"alert\"" in b.follow(b.upload(form("not a zip".toByteArray()).first, type, b.csrf())).text())
        // Not enough room.
        free = 1024
        assertTrue(b.follow(b.upload(whole, type, b.csrf())).text().contains("doesn't have enough free space"))
        assertTrue(incoming.isEmpty())
        assertEquals(emptySet<String>(), host.store.ids())
    }

    @Test fun anUploadShowsTheInstallScreenThenInstallsWithoutAPanelCode() {
        val b = admin()
        val (body, type) = form(gwp(uses = listOf("network", "speaker")))
        assertEquals(303, b.upload(body, type, b.csrf()).status)
        val screen = b.get("/shards").text().also { Mockup.page("shards-install", it) }
        for (t in listOf("Install Hello?", "Example Labs · key ${KEY.publicKey.fingerprint}", "Network, Speaker",
            "A shard runs with the same access as Glassworks. Only install shards from people you trust.", "It installs turned off.")) {
            assertTrue(t, screen.contains(t))
        }
        assertEquals("nothing installed yet", emptySet<String>(), host.store.ids())
        val t = token(screen)

        val ok = b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t))
        assertEquals(303, ok.status)
        assertEquals("/shards?done=installed", ok.headers["Location"])
        assertEquals(setOf("hello"), host.store.ids())
        assertEquals("installed off", emptySet<String>(), host.store.enabledIds())
        assertNull("an upload has no link", host.store.link("hello"))
        assertTrue("no panel code shown", f.shown.isEmpty())
        assertTrue(b.get("/shards?done=installed").text().contains("The shard is installed."))
        assertTrue(incoming.isEmpty())
        assertTrue(f.events.any { it.contains("installed shard hello 1.0.0, key ${KEY.publicKey.fingerprint}") })
    }

    @Test fun aStaleTokenDoesntInstallAReplacedPackageAndAStaleHaSessionIsAskedToContinue() {
        val b = admin()
        val (first, type) = form(gwp("1.0.0"))
        b.upload(first, type, b.csrf())
        val firstToken = token(b.get("/shards").text())
        // Another package replaces it on the install screen before Install is clicked.
        b.upload(form(gwp("1.0.1")).first, type, b.csrf())
        val r = b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to firstToken))
        assertEquals(410, r.status)
        assertEquals(emptySet<String>(), host.store.ids())

        // A 30-day session with no Home Assistant sign-in left: nothing is kept, and the Shards page asks to continue.
        val stale = f.Browser().also { it.cookies[ManageServer.SESSION] = f.sessions.create("Alex", SignedInWith.HOME_ASSISTANT, "Safari on Mac", true, f.haBase).first }
        val page = stale.follow(stale.upload(first, type, stale.csrf()))
        assertEquals(403, page.status)
        assertTrue(page.text().contains("name=\"next\" value=\"/shards\""))
        assertEquals("only then", 200, stale.get("/shards").status)
        assertTrue("b's own waits still, nothing of this one", incoming.size <= 1)
    }

    /** An install that waits goes on after Continue, for the same person: the package needn't be uploaded again. */
    @Test fun aWaitingInstallGoesOnAfterContinue() {
        val b = admin()
        val (body, type) = form(gwp())
        b.upload(body, type, b.csrf())
        val t = token(b.get("/shards").text())
        f.monoMs += ManageServer.KEEP_MS
        assertEquals(403, b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t)).status)
        b.signInWithHa(next = "/shards")
        assertEquals("the same one", t, token(b.get("/shards").text()))
        assertEquals("nothing installed by itself", emptySet<String>(), host.store.ids())
        assertEquals(303, b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t)).status)
        assertEquals(setOf("hello"), host.store.ids())
    }

    @Test fun aWaitingInstallIsNobodyElses() {
        val b = admin()
        val (body, type) = form(gwp())
        b.upload(body, type, b.csrf())
        val t = token(b.get("/shards").text())
        f.user = HaUser("Sam", isAdmin = true)
        b.signInWithHa(next = "/shards")
        assertFalse(b.get("/shards").text().contains(t))
    }

    @Test fun aLinkComesBackAfterContinueAndIsntFetchedByItself() {
        val b = admin()
        f.monoMs += ManageServer.KEEP_MS
        assertEquals(403, b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to "https://example.com/hello.gwp")).status)
        b.signInWithHa(next = "/shards")
        assertTrue(b.get("/shards").text().contains("value=\"https://example.com/hello.gwp\""))
        assertTrue(fetched.isEmpty())
    }

    @Test fun aBrowserSignedInWithTheCodeSeesWhoCanInstallAndCantPost() {
        val x = fixture()
        val b = withCode(x)
        val page = b.get("/shards").text()
        assertTrue(page.contains("Install a shard"))
        assertTrue(page.contains("Only a Home Assistant administrator can do this."))
        assertFalse("no upload form", page.contains("enctype=\"multipart/form-data\""))
        assertEquals(403, b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to "https://example.com/hello.gwp")).status)
        assertTrue(fetched.isEmpty())
    }

    @Test fun aLinkMustBeHttpsAndInstallsLikeAnUploadRememberingTheLink() {
        val b = admin()
        assertTrue(b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to "http://example.com/hello.gwp")).text().contains("https://"))
        assertTrue(fetched.isEmpty())
        val link = "https://example.com/hello.gwp"
        served[link] = { gwp("1.0.0") }
        assertEquals(303, b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to link)).status)
        val t = token(b.get("/shards").text())
        assertEquals(303, b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t)).status)
        assertEquals(link, host.store.link("hello"))
    }

    @Test fun anUpdateOnTheLinkShowsWhenManageOpensAndAsksAgainForWhatItNowUses() {
        val b = admin()
        val link = "https://example.com/hello.gwp"
        served[link] = { gwp("1.0.0", uses = listOf("network")) }
        b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to link))
        val t = token(b.get("/shards").text())
        b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t))
        host.turnOn("hello")

        served[link] = { gwp("1.1.0", uses = listOf("network", "camera")) }
        f.now += ShardUpdates.INTERVAL_MS
        val page = b.get("/").let { b.get("/shards").text() }
        assertTrue(page.contains("Version 1.1.0 is available."))

        assertEquals(303, b.post(ManageShards.UPDATE, mapOf("csrf" to b.csrf(), "id" to "hello")).status)
        val screen = b.get("/shards").text()
        assertTrue(screen.contains("Update Hello to 1.1.0?"))
        assertTrue(screen.contains("1.1.0, replacing 1.0.0"))
        assertTrue("what it now also uses", screen.contains("Now also uses") && screen.contains("Camera"))
        assertTrue(screen.contains("Glassworks restarts to run the new version."))
        val u = token(screen)
        assertEquals("/shards?done=updated", b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to u)).headers["Location"])
        assertEquals("1.1.0", host.store.installed("hello")!!.manifest.version)
        assertEquals("it was on: the app restarts", 1, restarts)
        assertEquals(setOf("hello"), host.store.enabledIds())
        assertTrue("no panel code shown", f.shown.isEmpty())
    }

    @Test fun anUpdateWithAnotherKeyIsRefused() {
        val b = admin()
        val link = "https://example.com/hello.gwp"
        served[link] = { gwp("1.0.0") }
        b.post(ManageShards.LINK, mapOf("csrf" to b.csrf(), "url" to link))
        val t = token(b.get("/shards").text())
        b.post(ManageShards.INSTALL, mapOf("csrf" to b.csrf(), "t" to t))
        served[link] = { gwp("1.1.0", key = OTHER) }
        f.now += ShardUpdates.INTERVAL_MS
        b.get("/")
        assertNull("no update offered", shards.updates.available("hello"))
        val r = b.post(ManageShards.UPDATE, mapOf("csrf" to b.csrf(), "id" to "hello"))
        assertTrue(r.text().contains("signed with a different key"))
        assertTrue(incoming.isEmpty())
    }

    @Test fun theInstallScreenSaysFromGlassworksOnlyForGlassworksKeys() {
        val b = admin()
        val (body, type) = form(gwp())
        b.upload(body, type, b.csrf())
        assertTrue(b.get("/shards").text().contains("Example Labs · key ${KEY.publicKey.fingerprint}"))
        officialKeys += KEY.publicKey
        val screen = b.get("/shards").text()
        assertTrue(screen.contains("From Glassworks"))
        assertFalse(screen.contains(KEY.publicKey.fingerprint))
        assertFalse(screen.contains("Example Labs"))
    }

    @Test fun cancelDropsTheCopy() {
        val b = admin()
        val (body, type) = form(gwp())
        b.upload(body, type, b.csrf())
        assertEquals(1, incoming.size)
        b.post(ManageShards.CANCEL, mapOf("csrf" to b.csrf(), "t" to token(b.get("/shards").text())))
        assertTrue(incoming.isEmpty())
        assertNotNull(b.get("/shards").text().takeIf { it.contains("Install a shard") })
    }

    private companion object {
        val KEY: ShardSigningKey by lazy { ShardSigningKey.generate() }
        val OTHER: ShardSigningKey by lazy { ShardSigningKey.generate() }
    }
}
