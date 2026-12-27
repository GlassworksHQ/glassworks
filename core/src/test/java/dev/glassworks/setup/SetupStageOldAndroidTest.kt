/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.app.Activity
import android.app.Application
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android 6 says it with other calls when a view goes out of sight and comes back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class SetupStageOldAndroidTest {
    @Test fun nothingMovesBehindTheDashboard() {
        val a: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val screen = FrameLayout(a)
        val stage = SetupStage(a)
        screen.addView(stage)
        a.setContentView(screen)
        val exactly = { v: Int -> View.MeasureSpec.makeMeasureSpec(v, View.MeasureSpec.EXACTLY) }
        screen.measure(exactly(960), exactly(480)); screen.layout(0, 0, 960, 480)
        stage.show(SetupStage.Scene(seeks = true))
        assertTrue("it looks for something", stage.running)
        screen.visibility = View.GONE
        assertFalse("behind the dashboard it rests", stage.running)
        screen.visibility = View.VISIBLE
        assertTrue("and goes on", stage.running)
    }
}
