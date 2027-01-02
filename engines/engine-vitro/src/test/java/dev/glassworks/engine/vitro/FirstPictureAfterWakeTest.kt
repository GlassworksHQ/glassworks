/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The cards wait while the panel sleeps. What they show as it wakes has to be true. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1280dp-mdpi")
class FirstPictureAfterWakeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val main get() = shadowOf(Looper.getMainLooper())

    /** What the next frame shows: laid out and drawn now, before anything posted has run. */
    private fun VitroView.nextFrame(): Bitmap {
        measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY))
        layout(0, 0, 720, 1280)
        return Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }
    }

    /** What nobody may miss. The first picture after a wake is the whole current one: no moment of the old state, and no fade from it. */
    @Test fun theFirstPictureAfterAWakeIsWhatChangedInTheDark() {
        val store = EntityStore()
        fun home(safe: Boolean) {
            fun say(id: String, state: String, name: String, more: Map<String, Any?> = emptyMap()) =
                store.putLocal(EntityState(id, state, more + ("friendly_name" to name)))
            say("alarm_control_panel.home", if (safe) "armed_away" else "disarmed", "Alarm", mapOf("supported_features" to 3, "code_arm_required" to false))
            say("lock.front", if (safe) "locked" else "unlocked", "Front door")
            say("cover.garage", if (safe) "closed" else "open", "Garage", mapOf("device_class" to "garage", "supported_features" to 3))
            say("timer.oven", if (safe) "idle" else "paused", "Oven", mapOf("duration" to "0:10:00", "remaining" to "0:04:00"))
            say("binary_sensor.leak", if (safe) "off" else "on", "Leak", mapOf("device_class" to "moisture"))
        }
        home(safe = true)
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(testSession(store = store, accessToken = { FakeHaServer.TOKEN }, now = { 1_765_382_400_000L }))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(
            """{"views": [{"title": "One", "path": "one", "type": "panel", "cards": [{"type": "vertical-stack", "cards": [
                {"type": "conditional", "conditions": [{"condition": "state", "entity": "binary_sensor.leak", "state": "on"}], "card": {"type": "tile", "entity": "binary_sensor.leak"}},
                {"type": "alarm-panel", "entity": "alarm_control_panel.home", "states": ["arm_home", "arm_away"]},
                {"type": "tile", "entity": "lock.front"}, {"type": "tile", "entity": "cover.garage"}, {"type": "tile", "entity": "timer.oven"},
                {"type": "entities", "entities": ["lock.front", "cover.garage", "timer.oven", "binary_sensor.leak"]}
            ]}]}]}""",
        )), null)
        activity.setContentView(vv)
        main.idleFor(Duration.ofSeconds(2))
        // Black is gone as the finger comes down; [DashboardCover.dark] lasts until it's up again.
        val sleeps = listOf<Pair<() -> Unit, () -> Unit>>(
            { vv.cover.setDark(true); vv.cover.set(true) } to { vv.cover.set(false) },
            { vv.cover.set(true) } to { vv.cover.set(false) },
            { vv.activityShown = false } to { vv.activityShown = true },
        )
        var safe = true
        for ((way, sleep) in listOf("black", "photos", "the display off").zip(sleeps)) {
            val before = vv.nextFrame()
            sleep.first()
            safe = !safe
            home(safe)
            main.idleFor(Duration.ofMinutes(1))
            assertTrue("$way: nothing is drawn while nobody looks", before.sameAs(vv.nextFrame()))
            sleep.second()
            val first = vv.nextFrame()
            main.idleFor(Duration.ofSeconds(3))
            val settled = vv.nextFrame()
            assertFalse(way, before.sameAs(settled))
            assertTrue("$way: the first picture is the current one, in full", first.sameAs(settled))
            vv.cover.setDark(false)
        }
    }
}
