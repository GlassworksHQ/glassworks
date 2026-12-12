/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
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
                    ParityHarnessCase.run("committed", root, frame, case, ParityRenderer(activity, frame, root, shared), baseline, open, out, LinkedHashMap())
                }
            }
            // Off CI every measured case writes its strip (on CI a clean match makes none, and keeps no image).
            for (r in results) if (r.image != null) {
                assertTrue("${r.key}: its diff image's pixels are still held after its strip was written", r.measure!!.pixel.image.isRecycled)
            }
            assertTrue("the first case's activity is still held after ${cases.size - 1} more cases, ${GC_DEADLINE_MS / 1000} s of collections later",
                collected(first!!))
        } finally {
            Locale.setDefault(locale)
        }
    }

    /** Whether [ref]'s object is collected within [GC_DEADLINE_MS], asking for collections meanwhile. */
    private fun collected(ref: WeakReference<*>): Boolean {
        val deadline = System.nanoTime() + GC_DEADLINE_MS * 1_000_000
        while (ref.get() != null && System.nanoTime() < deadline) {
            System.gc()
            System.runFinalization()
            Thread.sleep(100)
        }
        return ref.get() == null
    }

    private companion object {
        const val GC_DEADLINE_MS = 10_000L
    }
}
