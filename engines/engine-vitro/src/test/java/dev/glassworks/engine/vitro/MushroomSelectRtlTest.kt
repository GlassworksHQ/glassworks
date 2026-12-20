/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomSelectCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Mushroom select mirrors in a right-to-left HA language on a panel without `supportsRtl` (#3107): the icon moves to
 * the right of the name and state, the dropdown's arrow moves to the left, and the value sits on the left next to the
 * arrow (HA's physical `.select-anchor { text-align: left }`). In English it stays left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MushroomSelectRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(view: View, widthPx: Int = 516): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun x(v: View): Int = IntArray(2).also { v.getLocationInWindow(it) }[0]

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun selectCard(): MushroomSelectCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "input_select.blind_position", "open",
                    mapOf("options" to listOf("open", "closed"), "icon" to "mdi:blinds", "friendly_name" to "Blind Position"),
                ),
            )
        }
        val raw = JSONObject("""{"type":"custom:mushroom-select-card","entity":"input_select.blind_position"}""")
        return MushroomSelectCardView(ctx(store), CardConfig("custom:mushroom-select-card", raw))
    }

    @Test
    fun hebrewMirrorsIconNameAndDropdownArrow() {
        hebrew()
        val card = show(selectCard()) as MushroomSelectCardView
        val views = all(card)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Blind Position" }
        val arrow = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:menu-down" }
        val dropdown = arrow.parent as ViewGroup
        val value = all(dropdown).filterIsInstance<TextView>().single()
        val icon = card.iconView

        assertTrue("card icon sits right of name in Hebrew (${x(icon)} vs ${x(name)})", x(icon) > x(name))
        assertEquals("name aligns right in Hebrew", Gravity.RIGHT, name.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertTrue("dropdown arrow sits left of value in Hebrew (${x(arrow)} vs ${x(value)})", x(arrow) < x(value))
        assertEquals("dropdown value keeps physical left alignment next to the arrow", Gravity.LEFT, value.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
    }

    @Test
    fun englishKeepsIconNameAndDropdownArrowLeftToRight() {
        val card = show(selectCard()) as MushroomSelectCardView
        val views = all(card)
        val name = views.filterIsInstance<TextView>().first { it.text.toString() == "Blind Position" }
        val arrow = views.filterIsInstance<MdiIconView>().first { it.icon == "mdi:menu-down" }
        val dropdown = arrow.parent as ViewGroup
        val value = all(dropdown).filterIsInstance<TextView>().single()
        val icon = card.iconView

        assertTrue("card icon sits left of name in English (${x(icon)} vs ${x(name)})", x(icon) < x(name))
        assertTrue("dropdown arrow sits right of value in English (${x(arrow)} vs ${x(value)})", x(arrow) > x(value))
    }
}
