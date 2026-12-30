/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** A waiting page takes memory itself, so there's less of it free once it's built, and more again once it's gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedPageRestTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val built = mutableListOf<Int>()

    private fun page(spareMb: Long, eachTakesMb: Long): VitroView {
        val owner = VitroView(activity, EntityStore(), Color.BLACK)
        owner.useTestSession()
        owner.resourcesList = emptyList()
        owner.idlePreparer.runWarmup = { it() }
        owner.idlePreparer.memoryInfo = {
            val spare = spareMb - eachTakesMb * owner.viewCache.preparedViews.size
            IdleViewPreparer.MemorySnapshot((128 + spare) shl 20, 128L shl 20, 2_048L shl 20, false)
        }
        owner.idlePreparer.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
        activity.setContentView(owner, FrameLayout.LayoutParams(1024, 600))
        owner.measure(View.MeasureSpec.makeMeasureSpec(1024, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        owner.layout(0, 0, 1024, 600)
        val views = (0..6).map { """{"path":"p$it","cards":[${(1..5).joinToString { n -> """{"type":"markdown","content":"$it $n"}""" }}]}""" }
        owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${views.joinToString()}]}""")), "p0")
        return owner
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun rests(spareMb: Long) {
        built.clear()
        val owner = page(spareMb, eachTakesMb = 2)
        idle(30_000)
        val soon = built.toList()
        idle(60 * 60_000L)
        assertTrue("$spareMb MiB: built $soon, and ${built.size - soon.size} more in the hour after", built.size - soon.size <= 2)
        assertFalse("$spareMb MiB: still at it", owner.idlePreparer.isScheduled)
    }

    /** Wherever the free memory ends up, the panel comes to rest. */
    @Test fun aPageThatTakesItsOwnRoomIsNotBuiltOverAndOver() {
        for (spareMb in 16L..120L step 2) rests(spareMb)
    }
}
