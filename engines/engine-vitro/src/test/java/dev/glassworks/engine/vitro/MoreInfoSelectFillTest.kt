/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoStateCard
import dev.glassworks.engine.vitro.cards.disabledColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * More Info's `ha-control-select-menu`s (the vacuum's fan speed, a select's or input_select's row) paint their fill,
 * `.select-anchor::before`, over the value as HA does: a positioned pseudo-element over unpositioned content. On HA's
 * dark theme the value's `--primary-text-color` (225) reads 194 through the disabled color at 20 %. Drawn as the
 * row's background instead, the value showed its full 225. The parity cases `more-info-vacuum-*`, `more-info-select`
 * and `more-info-input-select` compare the whole sheet; this checks the value's own pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoSelectFillTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(vararg states: EntityState): Pair<MoreInfoSheet, VitroCardContext> {
        val store = EntityStore().apply { states.forEach(::putLocal) }
        val ctx = context(store)
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(states.first().entityId)
        ShadowLooper.idleMainLooper()
        return sheet to ctx
    }

    /** The brightest red channel among [value]'s pixels, as [menu] draws them (text, then fill). */
    private fun brightestInValue(menu: View, value: TextView): Int {
        assertTrue("the menu is laid out", menu.width > 0 && menu.height > 0)
        val bmp = Bitmap.createBitmap(menu.width, menu.height, Bitmap.Config.ARGB_8888)
        menu.draw(Canvas(bmp))
        val r = Rect()
        value.getDrawingRect(r)
        (menu as ViewGroup).offsetDescendantRectToMyCoords(value, r)
        r.intersect(0, 0, bmp.width, bmp.height)
        var max = 0
        for (y in r.top until r.bottom) for (x in r.left until r.right) max = maxOf(max, Color.red(bmp.getPixel(x, y)))
        return max
    }

    private fun assertFillOverValue(menu: View, value: TextView, ctx: VitroCardContext) {
        val text = ctx.theme.primaryTextColor
        val fill = disabledColor(ctx)
        // `.select-anchor::before`: the disabled color at 20 % over the value's full-coverage pixels.
        val expected = Math.round(Color.red(text) * 0.8f + Color.red(fill) * 0.2f)
        val seen = brightestInValue(menu, value)
        assertTrue("the fill dims the value: ${Color.red(text)} → $expected", expected < Color.red(text) - 10)
        assertEquals("the value's brightest pixel, read through the fill", expected.toFloat(), seen.toFloat(), 3f)
        assertTrue(menu is HaSelectMenuBox)
        assertNull("the fill isn't a background under the value", menu.background)
    }

    @Test
    fun theVacuumsFanSpeedMenuDrawsItsFillOverTheValue() {
        val robot = EntityState(
            "vacuum.robot", "docked",
            mapOf("friendly_name" to "Robot", "supported_features" to (32 or 4096 or 8192), "fan_speed" to "Quiet", "fan_speed_list" to listOf("Quiet", "Max")),
        )
        val (sheet, ctx) = open(robot)
        val menu = all(sheet).filterIsInstance<HaControlSelectMenu>().single()
        val value = all(menu).filterIsInstance<TextView>().single { it.text.toString() == "Quiet" }
        assertFillOverValue(menu, value, ctx)
    }

    @Test
    fun aSelectsMenuDrawsItsFillOverTheValue() {
        val dryer = EntityState("select.dryer_program", "Cotton", mapOf("options" to listOf("Cotton", "Wool"), "friendly_name" to "Dryer Program"))
        val (sheet, ctx) = open(dryer)
        val row = all(sheet).filterIsInstance<MoreInfoStateCard>().single()
        val menu = all(row).single { it.contentDescription?.toString()?.endsWith(", Cotton") == true }
        val value = all(menu).filterIsInstance<TextView>().single { it.text.toString() == "Cotton" }
        assertFillOverValue(menu, value, ctx)
    }
}
