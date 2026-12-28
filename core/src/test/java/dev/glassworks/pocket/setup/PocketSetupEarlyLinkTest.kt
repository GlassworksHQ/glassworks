/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import dev.glassworks.testing.FreshFrames
import dev.glassworks.ui.SetupLight
import dev.glassworks.ui.Uplight
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

/** Early GPU program linking timing and cancellation through Pocket's [SetupStage] (#4726). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketSetupEarlyLinkTest {
    @get:Rule val frames = FreshFrames()

    private val bakeOn = Uplight.bakeOn
    private val picture = Uplight.picture
    private val setScale = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)

    @Before fun setUp() {
        Uplight.warmedPrograms = 0
        SetupLight.now = SetupLight.BRAND
        Uplight.bakeOn = { it.run() }
        val plain = picture
        if (plain(1, 1, byteArrayOf(-1, 0, 0, -1)).getPixel(0, 0) == Color.BLUE) {
            Uplight.picture = { w, h, rgba ->
                for (i in rgba.indices step 4) { val r = rgba[i]; rgba[i] = rgba[i + 2]; rgba[i + 2] = r }
                plain(w, h, rgba)
            }
        }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        setScale.invoke(null, 1f)
    }

    @After fun tearDown() {
        Uplight.warmedPrograms = 0
        SetupLight.now = SetupLight.BRAND
        Uplight.bakeOn = bakeOn
        Uplight.picture = picture
        setScale.invoke(null, 1f)
        ShadowChoreographer.setPaused(false)
    }

    private fun uplightOf(root: View): Uplight {
        if (root is Uplight) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = runCatching { uplightOf(root.getChildAt(i)) }.getOrNull()
                if (found != null) return found
            }
        }
        error("Uplight not found under $root")
    }

    private fun stepFrames(light: Uplight, ms: Long, stopAt: Int = Int.MAX_VALUE) {
        val bmp = Bitmap.createBitmap(maxOf(1, light.width), maxOf(1, light.height), Bitmap.Config.ARGB_8888)
        repeat((ms / 16).toInt()) {
            if (Uplight.warmedPrograms >= stopAt) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (light.width > 0 && light.height > 0) light.draw(Canvas(bmp))
        }
    }

    private fun mountStage(scale: Float): Pair<SetupStage, Uplight> {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        setScale.invoke(null, scale)
        val stage = SetupStage(activity)
        activity.setContentView(stage, ViewGroup.LayoutParams(-1, -1))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        val light = uplightOf(stage)
        assertTrue("stage laid out", stage.width > 0 && stage.height > 0 && light.width > 0)
        return stage to light
    }

    @Test fun twoXAnimatorScaleDoesNotLinkDuringOpening() {
        val (stage, light) = mountStage(scale = 2f)
        stage.show(SetupScene(stage.context, "Choose"), SetupStage.Pose.CHOOSE)

        // At 2x scale, Pocket's opening animations run ~1.6-2.0 s; linking must not start at the 1x 1.1 s delay.
        stepFrames(light, 1_800L)
        assertEquals("must not link while 2x opening is still running", 0, Uplight.warmedPrograms)

        // Once the scaled delay (2.2 s) has elapsed and opening has settled, all 4 programs link.
        stepFrames(light, 1_000L)
        assertEquals("all 4 warm programs link after 2x opening settles", Uplight.WARM_STEPS, Uplight.warmedPrograms)

        // At 1x scale, the original 1.1 s timing still links all 4 programs within 1.4 s.
        Uplight.warmedPrograms = 0
        val (oneX, oneXLight) = mountStage(scale = 1f)
        oneX.show(SetupScene(oneX.context, "Choose"), SetupStage.Pose.CHOOSE)
        stepFrames(oneXLight, 1_400L)
        assertEquals("1x timing links all 4 programs unchanged", Uplight.WARM_STEPS, Uplight.warmedPrograms)
    }

    @Test fun enteringLaunchHalfwayStopsAndResumesOnAllowedPose() {
        val (stage, light) = mountStage(scale = 1f)
        stage.show(SetupScene(stage.context, "Choose"), SetupStage.Pose.CHOOSE)

        // Let 2 of the 4 warm steps draw, then transition to Pose.LAUNCH.
        stepFrames(light, 1_600L, stopAt = 2)
        assertEquals("reached step 2 before LAUNCH", 2, Uplight.warmedPrograms)

        stage.show(SetupScene(stage.context, "Launch"), SetupStage.Pose.LAUNCH)
        stepFrames(light, 400L)
        assertEquals("stopped at step 2 while in Pose.LAUNCH", 2, Uplight.warmedPrograms)

        // Returning to an allowed pose re-schedules and finishes steps 3 and 4.
        stage.show(SetupScene(stage.context, "Choose"), SetupStage.Pose.CHOOSE)
        stepFrames(light, 1_500L)
        assertEquals("resumed and finished all 4 warm programs", Uplight.WARM_STEPS, Uplight.warmedPrograms)
    }
}
