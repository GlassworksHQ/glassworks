/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmModesSelect
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The warnings over a More Info dialog (`ha-more-info-info.ts`, frontend 20261125.5, #3698). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoWarningsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var entry: JSONObject? = null
    private val asked = ArrayList<String>()

    @After fun tearDown() = HaDisplay.reset()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun MoreInfoSheet.warning() = all(this).filterIsInstance<HaAlert>().singleOrNull { it.isShown }?.contentDescription?.toString()
    private fun MoreInfoSheet.texts() = all(this).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun idle() = ShadowLooper.idleMainLooper()

    private fun open(id: String): MoreInfoSheet {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") { asked += msg.getString("entity_id"); done(entry != null, entry, null) } },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        idle()
        return sheet
    }

    /** Home Assistant answers for [id]: it has it only if the store does. */
    private fun answered(id: String) {
        store.markSnapshot(setOf(id))
        idle()
    }

    @Test fun anEntityHomeAssistantDoesntHaveSaysSoOnceItAnswered() {
        store.resetSnapshot()
        val s = open("sensor.gone")
        assertEquals("nothing while it hasn't answered", null, s.warning())
        assertTrue(asked.isEmpty())
        answered("sensor.gone")
        assertEquals("This entity is unavailable.", s.warning())
        assertFalse("no row for a state there isn't", "Unknown" in s.texts())
    }

    @Test fun aDisabledOneSaysThat() {
        entry = JSONObject("""{"entity_id":"light.off","disabled_by":"user"}""")
        store.resetSnapshot()
        val s = open("light.off")
        answered("light.off")
        assertEquals("This entity is disabled.", s.warning())
        assertEquals(listOf("light.off"), asked.distinct())
        entry = JSONObject("""{"entity_id":"light.gone","disabled_by":null}""")
        val gone = open("light.gone")
        answered("light.gone")
        assertEquals("This entity is unavailable.", gone.warning())
    }

    @Test fun theDialogComesBackWithTheEntity() {
        val light = EntityState("light.lamp", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 128))
        store.putLocal(light)
        val s = open("light.lamp")
        assertEquals(null, s.warning())
        fun slider() = all(s).filterIsInstance<VerticalSliderPillView>().any { it.isShown }
        assertTrue(slider())
        store.applyCompressedEvent(JSONObject("""{"r":["light.lamp"]}"""))
        answered("light.lamp")
        assertEquals("This entity is unavailable.", s.warning())
        assertFalse(slider())
        store.putLocal(light)
        idle()
        assertEquals(null, s.warning())
        assertTrue(slider())
    }

    @Test fun anAlarmThatComesBackTriggeredShowsOnlyItsStatus() {
        fun alarm(state: String) = EntityState("alarm_control_panel.home", state, mapOf("supported_features" to 3, "friendly_name" to "Alarm"))
        store.putLocal(alarm("armed_home"))
        val s = open("alarm_control_panel.home")
        fun modes() = all(s).filterIsInstance<AlarmModesSelect>().any { it.isShown }
        assertTrue(modes())
        for (state in listOf("triggered", "arming", "pending")) {
            store.applyCompressedEvent(JSONObject("""{"r":["alarm_control_panel.home"]}"""))
            answered("alarm_control_panel.home")
            assertEquals("This entity is unavailable.", s.warning())
            assertFalse(modes())
            store.putLocal(alarm(state))
            idle()
            assertEquals(null, s.warning())
            assertFalse("$state: not the modes beside the icon", modes())
        }
        store.putLocal(alarm("disarmed"))
        idle()
        assertTrue(modes())
    }

    @Test fun aRestoredOneSaysItsIntegrationIsGone() {
        store.putLocal(EntityState("sensor.old", "unavailable", mapOf("restored" to true, "friendly_name" to "Old")))
        assertEquals("not without a registry entry", null, open("sensor.old").warning())
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"sensor.old","pl":"zwave_js"}]}"""))
        val s = open("sensor.old")
        assertEquals("This entity is no longer being provided by the zwave_js integration. If the entity is no longer in use, delete it in settings.", s.warning())
        assertTrue("its row stays", "Unavailable" in s.texts())
        store.putLocal(EntityState("sensor.old", "20", mapOf("friendly_name" to "Old")))
        idle()
        assertEquals(null, s.warning())
    }

    @Test fun aFirstStateReplacesTheMissingWarningWithTheRestoredWarning() {
        val id = "light.old"
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"light.old","pl":"zwave_js"}]}"""))
        val sheet = open(id)
        answered(id)
        assertEquals("This entity is unavailable.", sheet.warning())
        store.putLocal(EntityState(id, "unavailable", mapOf("restored" to true)))
        idle()
        assertTrue(sheet.warning().orEmpty().contains("zwave_js"))
        store.putLocal(EntityState(id, "on", mapOf("supported_color_modes" to listOf("brightness"))))
        idle()
        assertEquals(null, sheet.warning())
        sheet.dismiss()
    }

    /** It's over the body's padding, as `.container`'s is over `.content`'s: all of it is drawn (it was cut at its top). */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun allOfItIsDrawn() {
        HaDisplay.applyRegistry(JSONObject("""{"entities":[{"ei":"sensor.old","pl":"zwave_js"}]}"""))
        store.putLocal(EntityState("sensor.old", "unavailable", mapOf("restored" to true, "friendly_name" to "Old")))
        val s = open("sensor.old")
        val alert = all(s).filterIsInstance<HaAlert>().single { it.isShown }
        val at = android.graphics.Rect(0, 0, alert.width, alert.height).also { s.offsetDescendantRectToMyCoords(alert, it) }
        val shot = android.graphics.Bitmap.createBitmap(s.width, s.height, android.graphics.Bitmap.Config.ARGB_8888)
        s.draw(android.graphics.Canvas(shot))
        val x = at.right - 3
        assertTrue("the alert has its size", at.height() > 20)
        val fill = shot.getPixel(x, at.bottom - 3)
        assertNotEquals("the dialog's own color under it", fill, shot.getPixel(x, at.bottom + 3))
        assertEquals("its top", fill, shot.getPixel(x, at.top + 2))
    }
}
