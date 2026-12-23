/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.StateDraws
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/** Clarity times a sensor's number until it's drawn, however it comes to be: a change it loses counts as never shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClarityWaitsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val main get() = shadowOf(Looper.getMainLooper())
    private val store = EntityStore()

    private fun watts(id: String, state: String) = store.putLocal(EntityState(id, state, mapOf("unit_of_measurement" to "W")))

    private val view: VitroView by lazy {
        watts("sensor.a", "1")
        watts("sensor.b", "1")
        VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(accessToken = { FakeHaServer.TOKEN })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"path": "one", "cards": [
                {"type": "tile", "entity": "sensor.a"}, {"type": "tile", "entity": "sensor.b"}]}]}""")), null)
            activity.setContentView(this)
        }
    }

    private val clarity by lazy { VitroClarity("http://homeassistant.local", view, store, "one") }
    private val live by lazy { ReflectionHelpers.getField<Any>(clarity, "live") }
    private fun told(what: String, id: String, context: String) = ReflectionHelpers.callInstanceMethod<Unit>(
        clarity, what, ClassParameter.from(String::class.java, id), ClassParameter.from(String::class.java, context),
    )

    /** [id]'s new number as the store tells it, on whatever thread that is: read, the cards told, delivered. */
    private fun change(id: String, state: String, context: String) {
        told("onState", id, context)
        watts(id, state)
        told("onDelivered", id, context)
    }

    private fun drawnAt(context: String): Double? {
        val changes = ReflectionHelpers.getField<List<Any>>(live, "changes")
        assertEquals("$context was registered", 1, changes.size)
        return ReflectionHelpers.getField(changes.single(), "dom")
    }

    private fun waitingFor(id: String) {
        view
        main.idleFor(Duration.ofSeconds(10))
        ReflectionHelpers.getField<MutableMap<String, View>>(live, "watch")[id] = view
        ReflectionHelpers.setField(live, "on", true)
        watts("sensor.a", "2")
        main.idle()
        main.idleFor(Duration.ofMillis(StateDraws.TOGETHER_MS + 10))
    }

    @Test
    fun aNumberCountsUntilItsDrawn() {
        waitingFor("sensor.b")
        change("sensor.b", "2", "ctx")
        main.idle()
        assertNull("it waits", drawnAt("ctx"))
        main.idleFor(Duration.ofMillis(StateDraws.WINDOW_MS))
        assertNotNull(drawnAt("ctx"))
        clarity.stop()
    }

    @Test
    fun aFrameThatComesBeforeTheChangeIsRegisteredDoesntLoseIt() {
        waitingFor("sensor.b")
        change("sensor.b", "2", "ctx")
        // The next frame draws it before the main thread gets to the task that registers it: a frame passes ordinary tasks.
        checkNotNull(view.session).stateDraws.frame()
        main.idle()
        assertNotNull("drawn, not lost", drawnAt("ctx"))
        clarity.stop()
    }
}
