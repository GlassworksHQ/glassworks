/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.awaitImageLoads
import dev.glassworks.engine.vitro.cards.LiveCameraFeed
import dev.glassworks.engine.vitro.testContext
import dev.glassworks.engine.vitro.testTheme
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * VitroA11yCorpusTest walks every corpus case with TalkBack on, one after another (#1943). A case's views must be
 * gone once the next case is walked: the run took about 13 GB on a build host. Robolectric's AccessibilityManager kept
 * them, through every event sent while TalkBack was on (sentAccessibilityEvents, static), each event holding its view's
 * whole tree; and one activity for every case kept native drawing memory for each of them (A11yWalk.case gives each
 * case its own).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class A11yCorpusRetentionTest {
    @Test
    fun aCasesViewsAreGoneOnceTheNextCaseIsWalked() {
        val (root, shared, frame) = A11yWalk.setUp()
        // The corpus walk's own cases, whatever a run selects (it checks what the walk keeps, not a case): the first with
        // a More Info sheet to open (a reference with states), as most of the corpus has, and no islands to draw.
        val cases = A11yWalk.corpus(root, frame, selected = false).filter { !it.islands }
            .filter { ParityReference.find(root, frame, it)?.states?.length()?.let { n -> n > 0 } == true }
            .take(3)
        require(cases.size >= 3) { "the retention check walks 3 corpus cases with states, got ${cases.size}" }
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val first = A11yWalk.case(root, frame, shared, cases[0]).view
            for (case in cases.drop(1)) A11yWalk.case(root, frame, shared, case)
            assertCollected(first, "view", cases.size - 1)
        } finally {
            Locale.setDefault(locale)
        }
    }

    @Test
    fun aCasesMoreInfoImageLoadsDrainBeforeReturning() {
        val (root, shared, frame) = A11yWalk.setUp()
        val case = A11yWalk.corpus(root, frame, selected = false).first {
            !it.islands && (ParityReference.find(root, frame, it)?.states?.length() ?: 0) > 0
        }
        val locale = Locale.getDefault()
        val before = VitroCardContext.pendingImageLoads.get()
        val main = Handler(Looper.getMainLooper())
        val posted = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        var simulated = false
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            A11yWalk.case(root, frame, shared, case) {
                if (!simulated) {
                    simulated = true
                    VitroCardContext.pendingImageLoads.incrementAndGet()
                    Thread {
                        Thread.sleep(150L)
                        main.post {
                            VitroCardContext.pendingImageLoads.decrementAndGet()
                            delivered.countDown()
                        }
                        posted.countDown()
                    }.start()
                }
            }
            assertEquals("More Info image loads must finish before A11yWalk.case returns (#2199)", before, VitroCardContext.pendingImageLoads.get())
            assertEquals("simulated load callback must have run on the main looper", 0L, delivered.count)
        } finally {
            // Ensure the background thread's callback drains even when the assertion fails.
            posted.await(2, TimeUnit.SECONDS)
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
            Locale.setDefault(locale)
        }
    }

    @Test
    fun aDeferredImageBelongsToTheCaseThatPostedIt() {
        val (root, shared, frame) = A11yWalk.setUp()
        val case = A11yWalk.corpus(root, frame, selected = false).first { it.id == "more-info-media-playing" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val before = VitroCardContext.pendingImageLoads.get()
        val png = root.resolve("fixtures/images/album.png").readBytes()
        val album = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
        var delivered = false
        lateinit var ctx: VitroCardContext
        try {
            A11yWalk.case(root, frame, shared, case, onBeforeClose = {
                // An unattached picture asks (PictureAsk) on the next turn. It isn't in the count yet.
                ctx.loadImage(album, View(ctx.context)) { delivered = it != null }
            }) { view ->
                ctx = requireNotNull(view.cardContext(testTheme(), -1))
            }
            assertTrue("the closing case must deliver its queued picture", delivered)
            assertEquals(before, VitroCardContext.pendingImageLoads.get())
        } finally {
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle()
            awaitImageLoads(before)
        }
    }

    @Test
    fun aPictureOnlyASheetAsksForIsMissedByItsOwnCase() {
        // #3936: the update entity's sheet asked the case's closed server for its picture, whose port was another test
        // process's by then, and its own case never failed for it. The heading card itself doesn't show the picture.
        val (committed, shared, frame) = A11yWalk.setUp()
        val case = A11yWalk.corpus(committed, frame, selected = false).first { it.id == "heading-badges-options" }
        val refs = "refs/${frame.id}/${case.id}"
        val gone = "/static/images/not-in-the-corpus.png"
        val reference = File(committed, "$refs.json").readText()
        val held = "/local/vitro-harness-fixtures/images/brand-dark.png"
        assertTrue("the case's update entity has the corpus's picture", held in reference)
        val locale = Locale.getDefault()
        val root = java.nio.file.Files.createTempDirectory("a11y-pictures").toFile()
        fun walk(json: String): List<String> {
            File(root, "$refs.json").apply { parentFile!!.mkdirs() }.writeText(json)
            File(committed, "$refs.png").copyTo(File(root, "$refs.png"), overwrite = true)
            return A11yWalk.case(root, frame, shared, case).missingLines(case)
        }
        File(committed, "assets").copyRecursively(File(root, "assets")) // the other sheets' own pictures
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val lacking = org.json.JSONObject(reference.replace(held, gone))
            assertEquals(listOf("${case.id}: $gone"), walk(lacking.toString()))
            // One HA couldn't load either is no gap, as in VitroParityHarnessTest.
            assertEquals(emptyList<String>(), walk(lacking.put("imagesHaMissing", org.json.JSONArray().put(gone)).toString()))
            // And with the picture the corpus holds, nothing is missing.
            assertEquals(emptyList<String>(), A11yWalk.case(committed, frame, shared, case).missingLines(case))
        } finally {
            Locale.setDefault(locale)
            root.deleteRecursively()
        }
    }

    @Test
    fun aDrainWithoutARenderWaitsForItsOwnLoadsNotAnEarlierTestsLostOnes() {
        // #2199, CI run 50015989377: earlier tests in the JVM left 11 loads counted for good (Robolectric dropped their
        // deliveries with those tests' loopers). A drain on a renderer that never rendered, as the test below does,
        // waited for them as well and timed out with "parity: 11 image … still pending".
        val (root, shared, frame) = A11yWalk.setUp()
        val lost = ImageLoads.start("image", "http://192.0.2.10:8123/local/left-by-an-earlier-test.png")
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val renderer = ParityRenderer(activity, frame, root, shared)
            // This test's own load, delivered through the main looper as a picture is.
            val own = ImageLoads.start("image", "http://192.0.2.10:8123/local/own.png")
            Handler(Looper.getMainLooper()).post { ImageLoads.end(own) }
            renderer.drainPending(View(activity), 2_000)
            val left = ImageLoads.describe()
            assertTrue("the drain waited for its own load: $left", "own.png" !in left)
            assertTrue("the lost one is still counted, and wasn't waited for: $left", "left-by-an-earlier-test.png" in left)
        } finally {
            ImageLoads.end(lost)
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun aStaleLoadLandingMidDrainDoesntStandInForTheDrainsOwnLoad() {
        // An earlier test's load still on the image pool when this renderer is made lands later, through the same main
        // looper, here after landing gave up on it (a slow fetch outlasts landingMs too). Its count-down must not end a
        // drain whose own picture hasn't landed (a false pass, not a hang).
        val (root, shared, frame) = A11yWalk.setUp()
        val landing = ParityRenderer.landingMs
        ParityRenderer.landingMs = 100
        val main = Handler(Looper.getMainLooper())
        val stale = ImageLoads.start("image", "http://192.0.2.10:8123/local/stale-from-an-earlier-test.png")
        val staleLands = Thread { Thread.sleep(300); main.post { ImageLoads.end(stale) } }.apply { start() }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        var own: ImageLoads.Load? = null
        var ownLands: Thread? = null
        try {
            val activity = controller.get()
            val renderer = ParityRenderer(activity, frame, root, shared)
            own = ImageLoads.start("image", "http://192.0.2.10:8123/local/own-late.png")
            val mine = own
            ownLands = Thread { Thread.sleep(1_000); main.post { ImageLoads.end(mine) } }.apply { start() }
            renderer.drainPending(View(activity), 5_000)
            val left = ImageLoads.describe()
            assertTrue("the drain ended only once its own load had landed: $left", "own-late.png" !in left)
        } finally {
            staleLands.join()
            ownLands?.join()
            shadowOf(Looper.getMainLooper()).idle()
            own?.let(ImageLoads::end)
            ImageLoads.end(stale)
            controller.pause().stop().destroy()
            ParityRenderer.landingMs = landing
        }
    }

    @Test
    fun aCameraPollIsNotPartOfDrainingAnInFlightImage() {
        val (root, shared, frame) = A11yWalk.setUp()
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val renderer = ParityRenderer(activity, frame, root, shared)
        val main = shadowOf(Looper.getMainLooper())
        val ctx = testContext(activity)
        var requests = 0
        val feed = LiveCameraFeed(ctx, "camera.porch", { requests++; null }) {}
        val before = VitroCardContext.pendingImageLoads.get()
        try {
            feed.start()
            main.idle()
            assertTrue(feed.isPolling)
            main.idleFor(Duration.ofMillis(LiveCameraFeed.POLL_MS - 1))
            assertEquals(1, requests)
            VitroCardContext.pendingImageLoads.incrementAndGet()
            ctx.main.post { VitroCardContext.pendingImageLoads.decrementAndGet() }
            renderer.drainPending(View(activity))
            assertEquals("delivering an image must not start the next snapshot", 1, requests)
            main.idleFor(Duration.ofMillis(1))
            assertEquals("the camera still polls on its own deadline", 2, requests)
        } finally {
            feed.stop()
            main.idle()
            awaitImageLoads(before)
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun aFinalDrainFailurePropagatesInsteadOfBeingSwallowed() {
        val (root, shared, frame) = A11yWalk.setUp()
        val case = A11yWalk.corpus(root, frame, selected = false).first {
            !it.islands && (ParityReference.find(root, frame, it)?.states?.length() ?: 0) > 0
        }
        val locale = Locale.getDefault()
        var leaked = false
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            try {
                A11yWalk.case(root, frame, shared, case, drainTimeoutMs = 100L, onBeforeClose = {
                    VitroCardContext.pendingImageLoads.incrementAndGet()
                    leaked = true
                })
                fail("expected final drainPending failure to propagate instead of being swallowed")
            } catch (e: IllegalStateException) {
                assertTrue("unexpected message: ${e.message}", "1 image" in (e.message ?: ""))
                assertTrue("timeout must name its case: ${e.message}", case.id in e.message.orEmpty())
            }
        } finally {
            if (leaked) VitroCardContext.pendingImageLoads.decrementAndGet()
            Locale.setDefault(locale)
        }
    }

    @Test
    fun aFinalDrainFailureAttachesAsSuppressedWithoutMaskingCaseFailure() {
        val (root, shared, frame) = A11yWalk.setUp()
        val case = A11yWalk.corpus(root, frame, selected = false).first {
            !it.islands && (ParityReference.find(root, frame, it)?.states?.length() ?: 0) > 0
        }
        val locale = Locale.getDefault()
        val boom = IllegalArgumentException("case boom")
        var leaked = false
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            try {
                A11yWalk.case(
                    root, frame, shared, case,
                    drainTimeoutMs = 100L,
                    onBeforeClose = {
                        VitroCardContext.pendingImageLoads.incrementAndGet()
                        leaked = true
                    },
                    onSheetOpened = { throw boom },
                )
                fail("expected primary case failure to propagate")
            } catch (e: IllegalArgumentException) {
                assertSame("primary failure must not be masked by drain error", boom, e)
                assertTrue(
                    "drain error must be attached as suppressed: ${e.suppressed.toList()}",
                    e.suppressed.any { it is IllegalStateException && "1 image" in (it.message ?: "") },
                )
            }
        } finally {
            if (leaked) VitroCardContext.pendingImageLoads.decrementAndGet()
            Locale.setDefault(locale)
        }
    }
}
