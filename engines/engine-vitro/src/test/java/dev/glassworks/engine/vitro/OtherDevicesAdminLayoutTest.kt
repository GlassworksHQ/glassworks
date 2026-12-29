/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import kotlin.math.roundToInt

/** Home's Other devices for an administrator: "Assign area" stays whole beside a short and a long device name (#1893). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OtherDevicesAdminLayoutTest {
    @Test fun at1() = check(160)
    @Test fun at133() = check(213)
    @Test fun at15() = check(240)
    @Test fun at2() = check(320)
    @Test fun at2625() = check(420)

    private fun check(dpi: Int) {
        val previous = HaLocale.current
        val case = JSONObject(File("src/test/parity/corpus/home-other-devices-admin-multiple.json").readText()).getJSONObject("view_config")
        try {
            for (language in listOf("en", "he")) for ((w, h) in listOf(480 to 480, 720 to 1280, 1280 to 800)) {
                HaLocale.set(previous.copy(language = language))
                // The page's window too: how many columns a view has depends on it.
                RuntimeEnvironment.setQualifiers("w${w}dp-h${h}dp-${if (w > h) "land" else "port"}-${dpi}dpi")
                Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                    val view = VitroView(controller.get(), EntityStore(), 0xFF000000.toInt()).apply {
                        useTestSession(testSession(store = store, haUser = { JSONObject().put("id", "wall").put("is_admin", true) },
                            pageUrl = { "http://192.0.2.10:8123/home/other-devices" }))
                        holdFirstBuildForStatesMs = 0
                    }
                    controller.get().setContentView(view)
                    view.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(JSONObject(case.toString())))), null)
                    repeat(2) {
                        ShadowLooper.idleMainLooper()
                        view.measure(MeasureSpec.makeMeasureSpec((w * view.dp).roundToInt(), MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec((h * view.dp).roundToInt(), MeasureSpec.EXACTLY))
                        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                    }
                    fun left(v: View) = IntArray(2).also(v::getLocationInWindow)[0]
                    val all = ParityViews.all(view).filter { it.isShown }.toList()
                    val buttons = all.filter { it.isClickable && it.contentDescription?.toString() == "Assign area" }
                    val names = all.filterIsInstance<TextView>().filter { it.text.toString() == "Desk" || it.text.startsWith("Weather station") }
                    val at = "$language, $w x $h"
                    assertEquals("$at: one button for each device", 2, buttons.size)
                    assertEquals(at, 2, names.size)
                    for ((button, name) in buttons.zip(names)) {
                        assertTrue("$at: on screen", left(button) >= 0 && left(button) + button.width <= view.width)
                        assertEquals(at, view.px(26f), button.height)
                        val words = ParityViews.all(button).filterIsInstance<TextView>().single()
                        assertEquals("$at: the words are whole", 0, words.layout.getEllipsisCount(0))
                        if (language == "he") assertTrue("$at: ${name.text}", left(button) + button.width <= left(name))
                        else assertTrue("$at: ${name.text}", left(name) + name.width <= left(button))
                    }
                }
            }
        } finally {
            HaLocale.set(previous)
        }
    }
}
