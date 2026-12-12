/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.accessibility.AccessibilityManager
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * VitroA11yCorpusTest walks every corpus case with TalkBack on, one after another (#1943). A case's views must be
 * gone once the next case is on screen: kept, each case's views and their native drawing added up to about 13 GB on a
 * build host. Robolectric's AccessibilityManager kept them, through every event sent while TalkBack was on
 * (sentAccessibilityEvents, static), each event holding its view's whole tree.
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
            val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
            val renderer = ParityRenderer(activity, frame, root, shared)
            A11yWalk.case(renderer, root, frame, cases[0])
            val first = WeakReference(activity.findViewById<View>(android.R.id.content).let { (it as android.view.ViewGroup).getChildAt(0) })
            for (case in cases.drop(1)) A11yWalk.case(renderer, root, frame, case)
            activity.setContentView(View(activity))
            repeat(5) { System.gc(); System.runFinalization(); Thread.sleep(50) }
            assertNull("the first case's view is still held after ${cases.size - 1} more cases", first.get())
        } finally {
            Locale.setDefault(locale)
        }
    }
}
