/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.floor

/**
 * The climate dialog's − and + where GeckoView snaps them (#2235 (d)), at a density where CSS sizes aren't whole px
 * (tvdpi, 1.33125x: 40 CSS px is 53.25, 320 is 426, 48 is 63.9). HA's column, from its CSS alone: `.current`'s lines
 * (16.8 + 24) and the 4 px between them, its 40 px margin, the 320 px dial, 24 px over the menus and one row of
 * them, 48 px; the gaps share what's left of the column, half over the dial; `.buttons` sits 10 px over the dial's
 * bottom, 48 px tall, its border box snapped to the nearest device px.
 */
// The menu now contributes its measured line heights to the space above and below the dial.
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "tvdpi")
class MoreInfoClimateSteppersTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() {
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun topIn(v: View, root: View): Int {
        var top = 0
        var cur: View = v
        while (cur !== root) {
            top += cur.top
            cur = cur.parent as View
        }
        return top
    }

    @Test fun theStepperButtonsSitOnGeckoViewsSnappedPxAtAFractionalDensity() {
        val state = EntityState(
            "climate.living_room", "cool",
            mapOf(
                "friendly_name" to "Living Room", "hvac_modes" to listOf("off", "cool"), "min_temp" to 16.0, "max_temp" to 30.0,
                "temperature" to 24.0, "current_temperature" to 26.0, "supported_features" to 1,
            ),
        )
        store.putLocal(state)
        val ctx = ctx()
        val dp = ctx.dp
        assertEquals("tvdpi", 213f / 160f, dp, 1e-4f)
        val view = MoreInfoClimateView(ctx, state.entityId)
        view.bind(state)
        val width = 960
        val height = 1200
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)

        val frame = all(view).filterIsInstance<ThermostatDialView>().map { it.parent as FrameLayout }.first { it.visibility == View.VISIBLE }
        val steps = frame.getChildAt(1)
        assertEquals("the steppers are shown", View.VISIBLE, steps.visibility)
        val above = ((14f + 20f) * 1.2f + 4f + 40f) * dp
        val content = above + (320f + 24f + 48f) * dp
        val exactTop = above + (height - content) / 2f + (320f - 10f - 48f) * dp
        assertEquals("the buttons' top (HA's exact $exactTop)", floor(exactTop + 0.5f).toInt(), topIn(steps, view))
    }
}
