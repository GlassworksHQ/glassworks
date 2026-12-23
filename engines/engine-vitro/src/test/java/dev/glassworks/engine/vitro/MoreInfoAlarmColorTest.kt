/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.AlarmModesSelect
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An alarm's dialog takes its colors from the theme (`stateColorCss` in `more-info-alarm_control_panel` and its modes, #3697). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoAlarmColorTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun sheet(state: String, vars: Map<String, String>): MoreInfoSheet {
        val store = EntityStore().apply { putLocal(EntityState(ID, state, mapOf("supported_features" to 3, "friendly_name" to "Alarm"))) }
        val catalog = ThemeCatalog(defaultTheme = "test", themes = mapOf("test" to ThemeCatalog.ThemeDefinition(base = vars)))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(catalog, true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return MoreInfoSheet(ctx) {}.also { it.show(ID) }
    }

    private fun hex(color: Int?) = String.format(java.util.Locale.ROOT, "%08x", color)

    /** The 144 px circle behind the large icon. */
    private fun circle(state: String, vars: Map<String, String>): String {
        val oval = all(sheet(state, vars)).mapNotNull { v -> (v.background as? GradientDrawable)?.takeIf { it.shape == GradientDrawable.OVAL && (v as? ViewGroup)?.getChildAt(0) is MdiIconView && v.layoutParams.width > 100 } }
        return hex(oval.single().color?.defaultColor)
    }

    private fun chosen(state: String, vars: Map<String, String>): String {
        val select = all(sheet(state, vars)).filterIsInstance<AlarmModesSelect>().single()
        return hex((select.options.getValue(state).background as GradientDrawable).color?.defaultColor)
    }

    @Test fun theLargeIconIsInTheThemesColorForTheState() {
        assertEquals("33112233", circle("triggered", mapOf("state-alarm_control_panel-triggered-color" to "#112233")))
        assertEquals("33445566", circle("arming", mapOf("state-alarm_control_panel-arming-color" to "#445566")))
        // The state's own color is the theme's orange, and its red.
        assertEquals("33778899", circle("pending", mapOf("orange-color" to "#778899")))
        assertEquals("33aabbcc", circle("triggered", mapOf("red-color" to "#aabbcc")))
    }

    @Test fun theChosenModeIsToo() {
        assertEquals("ff112233", chosen("armed_home", mapOf("state-alarm_control_panel-armed_home-color" to "#112233")))
        assertEquals("ff445566", chosen("armed_away", mapOf("green-color" to "#445566")))
        assertEquals("ff778899", chosen("disarmed", mapOf("state-alarm_control_panel-disarmed-color" to "#778899")))
    }

    private companion object {
        const val ID = "alarm_control_panel.home"
    }
}
