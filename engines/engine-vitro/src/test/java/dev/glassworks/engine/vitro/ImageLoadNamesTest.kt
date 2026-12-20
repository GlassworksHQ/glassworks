/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

/**
 * Each picture load the harness waits on is named while it's counted (#2199): a test that gives up waiting says which
 * loads, from where and since when, and never with a URL's token or a `data:` URI's payload.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageLoadNamesTest {
    private val pendingBefore = VitroCardContext.pendingImageLoads.get()
    private val namedBefore = ImageLoads.size

    private val png: ByteArray = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888).let { bmp ->
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
    private val dataPng = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png)
    private val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path d="M0 0h24v24H0z"/></svg>""".toByteArray()

    /** HA's server: a PNG and an SVG, nothing else (404). */
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = when {
                ex.requestURI.path.endsWith("ok.png") || ex.requestURI.path.contains("camera_proxy") -> png
                ex.requestURI.path.endsWith("icon.svg") -> svg
                else -> null
            }
            if (body == null) {
                ex.sendResponseHeaders(404, -1)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"

    @After fun stop() {
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        server.stop(0)
    }

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private val ctx by lazy {
        VitroCardContext(
            context = activity, haBase = base, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, showToast = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
    }

    /** Starts one load of each kind and returns the name each must have while it's counted. */
    private fun startEachKind(ok: Boolean, done: MutableList<String>): List<String> {
        val image = if (ok) "/local/ok.png" else "/local/missing.png"
        val data = if (ok) dataPng else "data:image/png;base64,!!!!"
        val icon = if (ok) "/local/icon.svg" else "/local/missing.svg"
        ctx.loadImage(image) { done += "image" }
        ctx.loadImage(data) { done += "data image" }
        ctx.loadSvg(icon) { done += "svg" }
        ctx.decodeEmbedded(data) { done += "embedded" }
        return listOf(
            "image $base$image started",
            "data image data:image/png, ${data.length} chars started",
            "svg $base$icon started",
            "embedded data:image/png, ${data.length} chars started",
        )
    }

    @Test fun eachKindOfLoadIsNamedWhileItsCountedAndLeavesNoEntryOnceItsPictureArrives() {
        val done = mutableListOf<String>()
        val names = startEachKind(ok = true, done)
        // Every answer reaches its card through the main looper, which hasn't run: all four are still counted.
        val now = ImageLoads.describe()
        for (name in names) assertTrue("$name in: $now", name in now)
        assertEquals(namedBefore + 4, ImageLoads.size)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(listOf("data image", "embedded", "image", "svg"), done.sorted())
        assertEquals("every load's entry went with its count", namedBefore, ImageLoads.size)
        val after = ImageLoads.describe()
        for (name in names) assertFalse("$name gone from: $after", name.substringBefore(" started") in after)
    }

    @Test fun aLoadThatFailsLeavesNoEntryEither() {
        val done = mutableListOf<String>()
        val names = startEachKind(ok = false, done)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(listOf("data image", "embedded", "image", "svg"), done.sorted())
        assertEquals("every failed load's entry went with its count", namedBefore, ImageLoads.size)
        val after = ImageLoads.describe()
        for (name in names) assertFalse("$name gone from: $after", name.substringBefore(" started") in after)
    }

    @Test fun theSamePictureLoadingTwiceAtOnceIsTwoLoads() {
        // The second waits for the first one's request (InFlight), and each is counted until its own delivery.
        ctx.loadImage("/local/ok.png") {}
        ctx.loadImage("/local/ok.png") {}
        val now = ImageLoads.describe()
        assertEquals(now, 2, Regex(Regex.escape("image $base/local/ok.png started")).findAll(now).count())
        assertEquals(namedBefore + 2, ImageLoads.size)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
        assertEquals(namedBefore, ImageLoads.size)
    }

    @Test fun aPicturesTokenNeverReachesItsName() {
        // A camera's snapshot URL carries its access token in the query, an entity picture its authSig.
        ctx.loadImage("/api/camera_proxy/camera.front?token=fixture-camera-token#live") {}
        ctx.loadImage("/api/image/serve/fixture/512x512?authSig=fixture-signature") {}
        val now = ImageLoads.describe()
        assertTrue(now, "image $base/api/camera_proxy/camera.front started" in now)
        assertTrue(now, "image $base/api/image/serve/fixture/512x512 started" in now)
        for (secret in listOf("fixture-camera-token", "token=", "#live", "fixture-signature", "authSig")) assertFalse("$secret in: $now", secret in now)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
    }

    @Test fun aNameIsTheUrlWithoutItsUserQueryOrFragmentAndADataUriIsItsTypeAndLength() {
        assertEquals("http://192.0.2.10:8123/api/camera_proxy/camera.front", ImageLoads.name("http://192.0.2.10:8123/api/camera_proxy/camera.front?token=abc"))
        assertEquals("http://192.0.2.10:8123/local/a.png", ImageLoads.name("http://192.0.2.10:8123/local/a.png#frag"))
        assertEquals("https://192.0.2.10/local/a.png", ImageLoads.name("https://user:fixture-password@192.0.2.10/local/a.png"))
        // A path that has an `@` in it keeps it: only a user before the host goes.
        assertEquals("http://192.0.2.10/local/a@2x.png", ImageLoads.name("http://192.0.2.10/local/a@2x.png"))
        assertEquals("data:image/svg+xml, 34 chars", ImageLoads.name("data:image/svg+xml;base64,PHN2Zz4="))
        assertEquals("data:?, 10 chars", ImageLoads.name("DATA:,abcd"))
    }

    @Test fun aTokenInAPathNeverReachesItsName() {
        // An add-on's ingress session and a webhook's id ride in the path, where dropping the query doesn't reach them.
        assertEquals(
            "http://192.0.2.10:8123/api/hassio_ingress/<token>/local/cam.jpg",
            ImageLoads.name("http://192.0.2.10:8123/api/hassio_ingress/fixture-ingress-token/local/cam.jpg"),
        )
        assertEquals("http://192.0.2.10:8123/api/hassio_ingress/<token>", ImageLoads.name("http://192.0.2.10:8123/api/hassio_ingress/fixture-ingress-token"))
        assertEquals("http://192.0.2.10:8123/api/webhook/<token>", ImageLoads.name("http://192.0.2.10:8123/api/webhook/fixture-webhook-id?x=1"))
        // As a load names it: the token never shows.
        ctx.loadImage("/api/hassio_ingress/fixture-ingress-token/local/ok.png") {}
        val now = ImageLoads.describe()
        assertTrue(now, "image $base/api/hassio_ingress/<token>/local/ok.png started" in now)
        assertFalse(now, "fixture-ingress-token" in now)
        awaitImageLoads(pendingBefore, timeoutMs = 30_000)
    }

    @Test fun aDataUriWithNoCommaNeverEchoesItsPayload() {
        // Malformed: no comma ends its media type, so all of it would read as one.
        val payload = "AAAAfixturepayload" + "B".repeat(80)
        val name = ImageLoads.name("data:$payload")
        assertEquals("data:?, ${5 + payload.length} chars", name)
        assertFalse(name, "AAAAfixture" in name)
    }

    @Test fun endingALoadTwiceCountsItOutOnce() {
        val load = ImageLoads.start("image", "http://192.0.2.10/local/twice.png")
        ImageLoads.end(load)
        ImageLoads.end(load)
        assertEquals("a second end() leaves the count alone", pendingBefore, VitroCardContext.pendingImageLoads.get())
        assertEquals(namedBefore, ImageLoads.size)
    }

    @Test fun aCountWithNoLoadBehindItIsSaidAsANumber() {
        // As a test counts a fake load in itself (A11yCorpusRetentionTest): there's no source to name.
        VitroCardContext.pendingImageLoads.incrementAndGet()
        try {
            assertTrue(ImageLoads.describe(), Regex("; \\d+ counted without a name$").containsMatchIn(ImageLoads.describe()))
        } finally {
            VitroCardContext.pendingImageLoads.decrementAndGet()
        }
    }

    @Test fun aTestThatGivesUpWaitingSaysWhichLoadsItWaitedFor() {
        val held = ImageLoads.start("image", "http://192.0.2.10/local/held.png?token=fixture-token")
        try {
            val e = assertThrows(AssertionError::class.java) { awaitImageLoads(pendingBefore, timeoutMs = 200) }
            val message = e.message.orEmpty()
            val age = Regex("image http://192\\.0\\.2\\.10/local/held\\.png started at [0-9:.]+, (\\d+) ms ago").find(message)?.groupValues?.get(1)
            assertNotNull(message, age)
            assertTrue(message, age!!.toLong() >= 200)
            assertFalse(message, "fixture-token" in message)
        } finally {
            ImageLoads.end(held)
        }
    }
}
