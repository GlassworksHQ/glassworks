/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Native routing and rendering for `custom:mushroom-climate-card` `fill_container: true` and
 * `custom:mushroom-chips-card` entity chip `icon_color` + unread template chip `badge` (Mushroom 5.3.0).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomClimateAndChipsNativeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val theme = testTheme()
    private val ctx get() = testContext(activity, store, theme)

    private fun put(entity: String, state: String, attributes: Map<String, Any?> = emptyMap()) {
        store.putLocal(EntityState(entity, state, mapOf("friendly_name" to "Name") + attributes))
        idleMainLooper()
    }

    private fun chip(fields: String): ViewGroup {
        val raw = JSONObject("""{"type":"custom:mushroom-chips-card","chips":[{$fields}]}""")
        val card = MushroomChipsCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(FrameLayout(activity).apply { addView(card) })
        idleMainLooper()
        showWindow(card)
        idleMainLooper()
        return card.getChildAt(0) as ViewGroup
    }

    private val ViewGroup.icon get() = getChildAt(0) as MdiIconView

    @Test
    fun entityChipIconColorAppliesOnlyWhileActive() {
        val named = chip(""""type":"entity","entity":"light.desk","icon":"mdi:lamp","icon_color":"red"""")
        for ((state, expected) in listOf(
            "on" to Color.rgb(244, 67, 54),
            "off" to theme.primaryTextColor,
            "unavailable" to theme.primaryTextColor,
            "unknown" to theme.primaryTextColor,
        )) {
            put("light.desk", state)
            assertEquals("state=$state", expected, named.icon.tintColor)
        }

        put("light.desk", "on")
        assertEquals(
            Color.rgb(0x22, 0xAA, 0x66),
            chip(""""type":"entity","entity":"light.desk","icon":"mdi:lamp","icon_color":"#22aa66"""").icon.tintColor,
        )
        assertEquals(
            Color.rgb(34, 170, 102),
            chip(""""type":"entity","entity":"light.desk","icon":"mdi:lamp","icon_color":"34, 170, 102"""").icon.tintColor,
        )
        assertEquals(
            theme.primaryTextColor,
            chip(""""type":"entity","entity":"light.desk","icon":"mdi:lamp","icon_color":""""" ).icon.tintColor,
        )
        val cond = chip(
            """"type":"conditional","conditions":[{"condition":"state","entity":"light.desk","state":"on"}],"chip":{"type":"entity","entity":"light.desk","icon":"mdi:check","icon_color":"green"}""",
        )
        assertEquals(View.VISIBLE, cond.visibility)
        assertEquals(Color.rgb(76, 175, 80), cond.icon.tintColor)
    }

    @Test
    fun templateChipIgnoredBadgeStaysNativeWhileRealGapsRouteToIsland() {
        fun reasons(json: String) = NativeOptions.cardReasons("custom:mushroom-chips-card", JSONObject(json))

        assertTrue(
            reasons("""{"type":"custom:mushroom-chips-card","chips":[{"type":"template","icon":"mdi:alert","content":"Hi","badge":"3"}]}""").isEmpty(),
        )
        assertTrue(
            reasons("""{"type":"custom:mushroom-chips-card","chips":[{"type":"conditional","conditions":[{"condition":"state","entity":"light.desk","state":"on"}],"chip":{"type":"template","icon":"mdi:alert","content":"Hi","badge":"3"}}]}""").isEmpty(),
        )
        assertTrue(
            reasons("""{"type":"custom:mushroom-chips-card","chips":[{"type":"template","icon":"mdi:alert","content":"Hi","picture":"/local/a.png"}]}""").isNotEmpty(),
        )
        assertTrue(
            reasons("""{"type":"custom:mushroom-chips-card","chips":[{"type":"conditional","conditions":[],"chip":{"type":"template","icon":"mdi:alert","content":"Hi","picture":"/local/a.png"}}]}""").isNotEmpty(),
        )
        assertTrue(
            reasons("""{"type":"custom:mushroom-chips-card","chips":[{"type":"entity","entity":"light.desk","icon_color":"var(--my-rgb)"}]}""").isNotEmpty(),
        )
    }

    @Test
    fun climateCardWithFillContainerRoutesNativelyAndStretchesToTallerSlot() {
        val raw = JSONObject(
            """{"type":"custom:mushroom-climate-card","entity":"climate.hall","show_temperature_control":true,"hvac_modes":["off","heat"],"fill_container":true}""",
        )
        assertTrue(NativeOptions.cardReasons("custom:mushroom-climate-card", raw).isEmpty())
        assertTrue(
            NativeOptions.cardReasons(
                "custom:mushroom-climate-card",
                JSONObject("""{"type":"custom:mushroom-climate-card","entity":"climate.hall","fill_container":"yes"}"""),
            ).isNotEmpty(),
        )

        put(
            "climate.hall",
            "heat",
            mapOf(
                "hvac_modes" to listOf("off", "heat"),
                "min_temp" to 7,
                "max_temp" to 30,
                "target_temp_step" to 0.5,
                "current_temperature" to 19.5,
                "temperature" to 22,
                "supported_features" to 385,
            ),
        )
        val card = MushroomClimateCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(FrameLayout(activity).apply { addView(card) })
        idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val naturalH = card.measuredHeight
        val stretchedH = naturalH + 100
        card.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(stretchedH, MeasureSpec.EXACTLY))
        card.layout(0, 0, 300, stretchedH)
        assertEquals(stretchedH, card.height)
        val column = card.getChildAt(0) as ViewGroup
        val header = column.getChildAt(0)
        val controls = column.getChildAt(1)
        // Verifies `fill_container: true` stretches (header expands above bottom controls) while `false` keeps height: auto (#4234).
        assertTrue("header expands to fill extra height above controls", header.height > controls.height)
        assertEquals(column.height, controls.bottom)

        val rawFalse = JSONObject(
            """{"type":"custom:mushroom-climate-card","entity":"climate.hall","show_temperature_control":true,"hvac_modes":["off","heat"],"fill_container":false}""",
        )
        val cardFalse = MushroomClimateCardView(ctx, LovelaceParser.parseCard(rawFalse))
        activity.setContentView(FrameLayout(activity).apply { addView(cardFalse) })
        idleMainLooper()
        cardFalse.measure(MeasureSpec.makeMeasureSpec(300, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(stretchedH, MeasureSpec.EXACTLY))
        cardFalse.layout(0, 0, 300, cardFalse.measuredHeight)
        assertEquals("fill_container: false keeps natural height in a taller slot", naturalH, cardFalse.height)
    }

    @Test
    fun climateCardAtNarrowWidthShowsModeSwitchWithoutCutTemperature() {
        val raw = JSONObject(
            """{"type":"custom:mushroom-climate-card","entity":"climate.hall","show_temperature_control":true,"hvac_modes":["off","heat"],"fill_container":true}""",
        )
        put(
            "climate.hall",
            "heat",
            mapOf(
                "hvac_modes" to listOf("off", "heat"),
                "min_temp" to 7,
                "max_temp" to 30,
                "target_temp_step" to 0.5,
                "current_temperature" to 19.5,
                "temperature" to 22,
                "supported_features" to 385,
            ),
        )
        val card = MushroomClimateCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(FrameLayout(activity).apply { addView(card) })
        idleMainLooper()
        val narrowW = ctx.px(71f)
        card.measure(MeasureSpec.makeMeasureSpec(narrowW, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, narrowW, card.measuredHeight)

        val column = card.getChildAt(0) as ViewGroup
        val controls = column.getChildAt(1) as ViewGroup
        val row = controls.getChildAt(0) as ViewGroup
        // Index 0 is tempControl (weight 1); switchButtons sit after temp/range/modeRow.
        val tempControl = row.getChildAt(0)
        assertEquals("0-px temperature pill is dropped instead of showing a cut number", 0, tempControl.width)
        val switchButton = (0 until row.childCount)
            .map { row.getChildAt(it) }
            .first { it.visibility == View.VISIBLE && it.contentDescription == "HVAC modes" }
        assertTrue("mode switch button remains visible", switchButton.width > 0 && switchButton.height > 0)
    }
}
