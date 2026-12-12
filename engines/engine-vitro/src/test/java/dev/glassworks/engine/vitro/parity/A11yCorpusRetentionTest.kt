/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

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
        val fontFile = File(RepoFiles.root, "core/src/main/res/font/inter.ttf")
        Inter.load = { fontFile.readBytes() }
        val root = ParityFiles.committed
        val shared = ParityShared.load(root)
        val frame = ParityFrame.load().first { it.id == "s1" }
        // Cases with a More Info sheet to open (a reference with states), as most of the corpus has.
        val cases = ParityCase.loadAll(root).filter { it.runsOn(frame) && !it.islands && it.panel == null }
            .filter { ParityReference.find(root, frame, it)?.states?.length()?.let { n -> n > 0 } == true }
            .take(3)
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            RuntimeEnvironment.setQualifiers(frame.qualifiers)
            val first = A11yWalk.case(root, frame, shared, cases[0]).view
            for (case in cases.drop(1)) A11yWalk.case(root, frame, shared, case)
            repeat(5) { System.gc(); System.runFinalization(); Thread.sleep(50) }
            assertNull("the first case's view is still held after ${cases.size - 1} more cases", first.get())
        } finally {
            Locale.setDefault(locale)
        }
    }
}
