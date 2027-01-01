/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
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
 * Mushroom chips follow HA's page direction on a panel without `supportsRtl` (#3105): in Hebrew, the row runs from
 * the right, each chip places its icon to the right of its label, and its label's paragraph direction is RTL so
 * `"21.4 °C"` reads `"C° 21.4"`. In English, the row and chips remain left to right.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class MushroomChipsRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(view: View, widthPx: Int = 480): View {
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

    @Test
    fun centeredIconsSnapAtTheirOwnEdgesInHebrew() {
        hebrew()
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = dp
                for (type in listOf("quickbar", "action")) {
                    val raw = JSONObject(
                        """{"alignment":"center","chips":[
                            {"type":"$type","icon":"mdi:magnify"},
                            {"type":"$type","icon":"mdi:devices","card_mod":{"style":"ha-card { --chip-height: 44px; --chip-icon-size: 26px; }"}},
                            {"type":"$type","icon":"mdi:console"}
                        ]}""",
                    )
                    val card = MushroomChipsCardView(ctx(EntityStore()), CardConfig("custom:mushroom-chips-card", raw))
                    for (css in listOf(150, 324, 498, 672)) {
                        val width = Math.round(css * dp)
                        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                        card.layout(0, 0, width, card.measuredHeight)
                        // The middle chip is 48 CSS px plus its borders. The neighbors' icons start
                        // 8px (gap) + 9px (padding) and two borders beyond either edge of its content.
                        val halfGap = (24 + 8 + 9) * dp + 2 * dp.toInt()
                        val center = width / 2f
                        val expected = listOf(center + halfGap, center - 13 * dp, center - halfGap - 18 * dp)
                        val actual = (0..2).map {
                            val chip = card.getChildAt(it)
                            chip.left + all(chip).filterIsInstance<MdiIconView>().single().left
                        }
                        assertEquals("$type at w$css, density $dp", expected.map { Math.round(it) }, actual)
                    }
                }
            }
        } finally {
            metrics.density = original
        }
    }

    private fun chipsCard(): MushroomChipsCardView {
        val store = EntityStore().apply {
            putLocal(
                EntityState(
                    "sensor.temp", "21.4",
                    mapOf("unit_of_measurement" to "°C", "device_class" to "temperature", "friendly_name" to "Temp"),
                ),
            )
            putLocal(
                EntityState(
                    "sensor.hum", "47",
                    mapOf("unit_of_measurement" to "%", "device_class" to "humidity", "friendly_name" to "Humidity"),
                ),
            )
        }
        val raw = JSONObject(
            """
            {
              "type": "custom:mushroom-chips-card",
              "chips": [
                {"type": "entity", "entity": "sensor.temp"},
                {"type": "entity", "entity": "sensor.hum"}
              ]
            }
            """.trimIndent(),
        )
        return MushroomChipsCardView(ctx(store), CardConfig("custom:mushroom-chips-card", raw))
    }

    @Test
    fun hebrewMirrorsRowOrderChipIconAndLabelDirection() {
        hebrew()
        val card = show(chipsCard()) as ViewGroup
        val firstChip = card.getChildAt(0) as ViewGroup
        val secondChip = card.getChildAt(1) as ViewGroup
        assertTrue("first chip sits right of second chip in Hebrew (${x(firstChip)} vs ${x(secondChip)})", x(firstChip) > x(secondChip))

        val icon = all(firstChip).filterIsInstance<MdiIconView>().single()
        val label = all(firstChip).filterIsInstance<TextView>().single()
        assertTrue("chip icon sits right of its label in Hebrew (${x(icon)} vs ${x(label)})", x(icon) > x(label))
        assertTrue("label keeps its own text without bidi marks", label.text.none { it == '\u200F' || it == '\u200E' })

        val layout = label.layout
        assertTrue("label layout is initialized", layout != null)
        assertEquals("label paragraph is RTL in Hebrew", Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
    }

    @Test
    fun englishKeepsRowAndChipLeftToRight() {
        val card = show(chipsCard()) as ViewGroup
        val firstChip = card.getChildAt(0) as ViewGroup
        val secondChip = card.getChildAt(1) as ViewGroup
        assertTrue("first chip sits left of second chip in English (${x(firstChip)} vs ${x(secondChip)})", x(firstChip) < x(secondChip))

        val icon = all(firstChip).filterIsInstance<MdiIconView>().single()
        val label = all(firstChip).filterIsInstance<TextView>().single()
        assertTrue("chip icon sits left of its label in English (${x(icon)} vs ${x(label)})", x(icon) < x(label))
        assertEquals("label paragraph is LTR in English", Layout.DIR_LEFT_TO_RIGHT, label.layout.getParagraphDirection(0))
    }
}
