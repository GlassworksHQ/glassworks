/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.ui.ScrollPath
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The PC's picture of Vitro is of the same thing as Home Assistant's: the whole page, without what a panel shows only for
 * a moment. Each of these had a fill on one side alone ([StrayColor]) that no person looking at a panel would see.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ParityWholePageTest {
    private val zone = TimeZone.getDefault()

    @After fun home() = inZone(zone)

    private fun inZone(z: TimeZone) {
        TimeZone.setDefault(z)
        HaLocale.deviceZoneChanged(null)
    }

    private fun stray(case: String): PixelDiff {
        val root = ParityFiles.committed
        val frame = ParityFrame.load().first { it.id == "s1" }
        RuntimeEnvironment.setQualifiers(frame.qualifiers)
        val c = ParityCase.loadAll(root).first { it.id == case }
        val ref = ParityReference.find(root, frame, c)!!
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val shared = ParityShared.load(root)!!
        // In the zone HA's page was captured in, as the harness draws it.
        inZone(TimeZone.getTimeZone(shared.haConfig!!.getString("time_zone")))
        val render = ParityRenderer(activity, frame, root, shared).render(c, ref)
        return ParityCompare.measureVisual(c, frame, ref, render).first
    }

    private fun check(what: String, case: String) = stray(case).let { assertTrue("$what: ${it.stray} at ${it.strayAt}", it.stray < StrayColor.LIMIT) }

    @Test
    fun theCardsBelowTheWindowAreInThePicture() {
        assertTrue("a panel leaves them out", ScrollPath.cull)
        check("a view two screens tall", "view-sections-footer-scroll")
        assertTrue("and does so again after it", ScrollPath.cull)
    }

    @Test fun aScrollbarThatFadesIsNot() = check("the History panel's sources, longer than the window", "history-panel-stored-type-light")

    @Test fun aWebPagesCardIsWithoutItsPage() = check("a page only a browser can draw", "null-option-iframe-masonry")

    @Test fun anImageEntitysPictureIs() = check("a door's snapshot on two cards", "picture-image-entity")
}
