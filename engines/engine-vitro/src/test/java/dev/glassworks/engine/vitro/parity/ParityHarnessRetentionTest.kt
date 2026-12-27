/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.view.View
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * VitroParityHarnessTest draws every corpus case, one after another, and peaked at 6.5 GB (#1943's follow-up). What a
 * case leaves must go once it's judged:
 * - its diff image's pixels: the results keep its numbers only, but kept the image too, every case's, in native memory
 *   until the run's end;
 * - its activity: one for a frame's whole corpus held native drawing memory for every case it drew.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityHarnessRetentionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun aRenderWithoutAReferenceIsRecycledBeforeReturning() {
        val root = tmp.root
        val frame = ParityFrame.load().first { it.id == "s1" }
        val case = ParityCase.parse("no-reference", JSONObject("""{"card":{"type":"heading","heading":"Kitchen"}}"""))
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val result = ParityHarnessCase.run("local", root, frame, case, { _, _ ->
            VitroRender(bitmap, frame.density, emptyList(), emptyList(), View(RuntimeEnvironment.getApplication()),
                emptyList(), emptyList(), emptyList())
        }, ParityBaseline(File(root, "baseline.json")), ParityOpen(File(root, "open.json")), root, LinkedHashMap())
        assertEquals(result.reasons.toString(), if (ParityFiles.collect) ParityStatus.COLLECTED else ParityStatus.NO_REFERENCE, result.status)
        assertTrue("the unjudged render is still held", bitmap.isRecycled)
    }

    /** A test that draws a case without its entities' states fails; the harness, which collects a new case's inputs that way, doesn't. */
    @Test
    fun aCaseWithStatesNeedsItsReferenceButNotToBeCollected() {
        val root = tmp.root
        val frame = ParityFrame.load().first { it.id == "s1" }
        val json = JSONObject("""{"card":{"type":"heading","heading":"Kitchen"},"fixture":{"states":{"light.a":{"state":"on"}}}}""")
        File(root, "corpus").mkdirs()
        File(root, "corpus/new-case.json").writeText(json.toString())
        val case = ParityCase.parse("new-case", json)
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        ParityActivity.use(frame) { activity ->
            val renderer = ParityRenderer(activity, frame, root, null)
            val e = org.junit.Assert.assertThrows(IllegalStateException::class.java) { renderer.render(case, null) }
            assertTrue(e.message, "its fixture has states" in e.message.orEmpty())
            val result = ParityHarnessCase.run("local", root, frame, case, renderer::renderForHarness, ParityBaseline(File(root, "baseline.json")), ParityOpen(File(root, "open.json")), root, LinkedHashMap())
            assertEquals(result.reasons.toString(), if (ParityFiles.collect) ParityStatus.COLLECTED else ParityStatus.NO_REFERENCE, result.status)
        }
    }

    @Test
    fun aFailedStripWriteStillRecyclesBothImages() {
        val side = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        val diff = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        // Opening a directory as a PNG fails before compression.
        assertThrows(IOException::class.java) { ParityHarnessCase.writeStrip(tmp.root, PixelDiff(0.0, 0.0, 0.0, diff), side) }
        assertTrue("the strip is still held", side.isRecycled)
        assertTrue("the diff is still held", diff.isRecycled)
    }

    @Test
    fun aCasesBitmapsAndActivityGoOnceItIsJudged() {
        val fontFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { fontFile.readBytes() }
        val root = ParityFiles.committed
        val shared = ParityShared.load(root)
        val frame = ParityFrame.load().first { it.id == "s1" }
        // Whatever a run selects (this checks what the harness keeps, not a case): cases with a reference to measure
        // against, no islands to draw, not a panel.
        val cases = ParityCase.loadAll(root).filter { it.runsOn(frame) && !it.islands && it.panel == null && ParityReference.find(root, frame, it) != null }
            .take(3)
        require(cases.size >= 3) { "the retention check runs 3 corpus cases with a reference, got ${cases.size}" }
        val baseline = ParityBaseline(File(root, "baseline.json"))
        val open = ParityOpen(File(root, "open.json"))
        val out = tmp.newFolder("parity")
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            var first: WeakReference<Activity>? = null
            val results = cases.map { case ->
                ParityActivity.use(frame) { activity ->
                    if (first == null) first = WeakReference(activity)
                    ParityHarnessCase.run("committed", root, frame, case, ParityRenderer(activity, frame, root, shared)::renderForHarness, baseline, open, out, LinkedHashMap())
                }
            }
            // Off CI every measured case writes its strip (on CI a clean match makes none, and keeps no image).
            for (r in results) if (r.image != null) {
                assertTrue("${r.key}: its diff image's pixels are still held after its strip was written", r.measure!!.pixel.image.isRecycled)
            }
            assertCollected(first!!, "activity", cases.size - 1)
        } finally {
            Locale.setDefault(locale)
        }
    }
}
