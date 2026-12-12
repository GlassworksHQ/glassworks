/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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
}
