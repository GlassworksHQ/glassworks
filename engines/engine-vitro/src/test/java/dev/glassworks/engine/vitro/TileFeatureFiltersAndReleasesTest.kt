/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.BarGauge
import dev.glassworks.engine.vitro.cards.ControlNumberButtons
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TileLightColor
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ErrorCardFill
import dev.glassworks.engine.vitro.ui.ErrorCardRow
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Tile feature filter validation, empty-option handling, and Home Assistant release gates
 * (2026.10 / 2026.11 / 2026.12).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileFeatureFiltersAndReleasesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private val navigated = ArrayList<String>()

    private fun context(
        store: EntityStore,
        version: String? = "2026.12.0",
        isAdmin: Boolean = true,
        cardLayout: String = "masonry",
    ): VitroCardContext {
        val cfg = JSONObject().put("unit_system", JSONObject().put("temperature", "°C"))
        if (version != null) cfg.put("version", version)
        return VitroCardContext(
            context = activity,
            haBase = FakeHaServer.BASE,
            store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { d, s, data, _ -> calls += "$d.$s $data" },
            callServiceThen = { d, s, data, _, done ->
                calls += "$d.$s $data"
                done(true)
            },
            navigate = { navigated += it },
            openMoreInfo = {},
            fetchHistory = { _, _, _ -> },
            subscribeTemplate = { _, _ -> {} },
            haConfig = { cfg },
            haUser = { JSONObject().put("is_admin", isAdmin) },
        ).apply { this.cardLayout = cardLayout }
    }

    private fun mountTile(
        json: String,
        state: EntityState,
        version: String? = "2026.12.0",
        isAdmin: Boolean = true,
        cardLayout: String = "masonry",
        widthCss: Float = 360f,
        fixedHeightCss: Float? = null,
    ): Pair<TileCardView, EntityStore> {
        val store = EntityStore().also { it.putLocal(state) }
        val raw = JSONObject(json)
        val ctx = context(store, version, isAdmin = isAdmin, cardLayout = cardLayout)
        val view = TileCardView(ctx, CardConfig("tile", raw))
        val widthPx = (widthCss * ctx.dp).roundToInt()
        val heightSpec = fixedHeightCss?.let {
            View.MeasureSpec.makeMeasureSpec((it * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY)
        } ?: View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), heightSpec)
        view.layout(0, 0, widthPx, view.measuredHeight)
        ShadowLooper.idleMainLooper()
        return view to store
    }

    private fun View.all(): List<View> =
        if (this is ViewGroup) listOf(this) + (0 until childCount).flatMap { getChildAt(it).all() } else listOf(this)

    @Test
    fun scalarFiltersAreRejectedInRoutingAndNeverExpandNativeButtons() {
        val cases = listOf(
            Triple(
                """{"type":"tile","entity":"input_select.scene","features":[{"type":"select-options","style":"buttons","options":"Night"}]}""",
                """{"type":"tile","entity":"input_select.scene","features":[{"type":"select-options","style":"buttons","options":["Night"]}]}""",
                EntityState("input_select.scene", "Day", mapOf("friendly_name" to "Scene", "options" to listOf("Day", "Night"))),
            ),
            Triple(
                """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes","modes":"armed_home"}]}""",
                """{"type":"tile","entity":"alarm_control_panel.home","features":[{"type":"alarm-modes","modes":["armed_home"]}]}""",
                EntityState("alarm_control_panel.home", "disarmed", mapOf("friendly_name" to "Home", "supported_features" to 63)),
            ),
            Triple(
                """{"type":"tile","entity":"media_player.tv","features":[{"type":"media-player-playback","controls":"media_play"}]}""",
                """{"type":"tile","entity":"media_player.tv","features":[{"type":"media-player-playback","controls":["media_play"]}]}""",
                EntityState("media_player.tv", "paused", mapOf("friendly_name" to "TV", "supported_features" to 21177)),
            ),
            Triple(
                """{"type":"tile","entity":"vacuum.bot","features":[{"type":"vacuum-commands","commands":"stop"}]}""",
                """{"type":"tile","entity":"vacuum.bot","features":[{"type":"vacuum-commands","commands":["stop"]}]}""",
                EntityState("vacuum.bot", "cleaning", mapOf("friendly_name" to "Bot", "supported_features" to 9244)),
            ),
        )

        for ((scalarJson, arrayJson, state) in cases) {
            assertTrue("scalar filter must be rejected by NativeOptions: $scalarJson", NativeOptions.cardReasons("tile", JSONObject(scalarJson)).isNotEmpty())
            assertTrue("array filter must stay native: $arrayJson", NativeOptions.cardReasons("tile", JSONObject(arrayJson)).isEmpty())

            val (scalarTile) = mountTile(scalarJson, state)
            val featureTag = JSONObject(scalarJson).getJSONArray("features").getJSONObject(0).getString("type")
            val featureRoot = scalarTile.all().single { it.tag == "tile-feature:$featureTag" }
            val clickableChildren = featureRoot.all().filter { it !== featureRoot && it.isShown && it.isClickable }
            assertEquals("scalar filter must not expose buttons for $featureTag", emptyList<View>(), clickableChildren)
        }
    }

    @Test
    fun tappingAnEmptySelectOptionSendsNoCommandAndKeepsState() {
        val state = EntityState("select.profile", "Day", mapOf("friendly_name" to "Profile", "options" to listOf("Day", "", "Night")))
        val (tile, store) = mountTile(
            """{"type":"tile","entity":"select.profile","features":[{"type":"select-options","style":"buttons"}]}""",
            state,
        )
        val select = tile.all().filterIsInstance<HaControlSelect>().single { it.isShown }
        val buttons = (0 until select.childCount).map { select.getChildAt(it) }
        assertEquals(3, buttons.size)

        // Tapping the empty option sends nothing and does not overwrite local state.
        buttons[1].performClick()
        ShadowLooper.idleMainLooper()
        assertTrue("empty option must send no command: $calls", calls.isEmpty())
        assertEquals("Day", store["select.profile"]!!.state)

        // Tapping a valid non-empty option still sends select_option.
        buttons[2].performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(1, calls.size)
        assertTrue(calls[0].startsWith("select.select_option "))
        assertEquals("Night", store["select.profile"]!!.state)
    }

    @Test
    fun barGaugeThresholdsRequireHa202612() {
        val sensor = EntityState("sensor.level", "85", mapOf("friendly_name" to "Level", "unit_of_measurement" to "%"))
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val errorRed = theme.color("error-color")
        val segmentRed = dev.glassworks.engine.vitro.cards.HaStateColor.cssColor(context(EntityStore()), "red")!!
        val blueColor = dev.glassworks.engine.vitro.cards.HaStateColor.cssColor(context(EntityStore()), "blue")!!

        for ((json, expected12) in listOf(
            """{"type":"tile","entity":"sensor.level","color":"blue","features":[{"type":"bar-gauge","severity":{"red":70}}]}""" to errorRed,
            """{"type":"tile","entity":"sensor.level","color":"blue","features":[{"type":"bar-gauge","segments":[{"from":70,"color":"red"}]}]}""" to segmentRed,
        )) {
            val (t10) = mountTile(json, sensor, version = "2026.10.0")
            assertEquals("2026.10 ignores bar-gauge thresholds", blueColor, t10.all().filterIsInstance<BarGauge>().single().color)
            val (t11) = mountTile(json, sensor, version = "2026.11.0")
            assertEquals("2026.11 ignores bar-gauge thresholds", blueColor, t11.all().filterIsInstance<BarGauge>().single().color)
            val (t12) = mountTile(json, sensor, version = "2026.12.0")
            assertEquals("2026.12 applies bar-gauge thresholds", expected12, t12.all().filterIsInstance<BarGauge>().single().color)
        }
    }

    @Test
    fun targetTemperatureSliderRequiresHa202611() {
        val climate = EntityState(
            "climate.den",
            "heat",
            mapOf("friendly_name" to "Den", "supported_features" to 1, "temperature" to 21.0, "min_temp" to 16.0, "max_temp" to 28.0),
        )
        val tileJson = """{"type":"tile","entity":"climate.den","features":[{"type":"target-temperature","style":"slider"}]}"""
        val (t10) = mountTile(tileJson, climate, version = "2026.10.0")
        assertTrue("2026.10 renders buttons instead of slider", t10.all().filterIsInstance<ControlNumberButtons>().any { it.isShown })
        assertTrue("2026.10 renders no temperature slider", t10.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })

        val (t11) = mountTile(tileJson, climate, version = "2026.11.0")
        assertTrue("2026.11 renders temperature slider", t11.all().filterIsInstance<HaHorizontalSliderView>().any { it.isShown })

        val (t12) = mountTile(tileJson, climate, version = "2026.12.0")
        assertTrue("2026.12 renders temperature slider", t12.all().filterIsInstance<HaHorizontalSliderView>().any { it.isShown })

        // Thermostat card shares FeatureHost.buildTargetTemperatureFeature.
        val store = EntityStore().also { it.putLocal(climate) }
        val thermRaw = JSONObject("""{"type":"thermostat","entity":"climate.den","features":[{"type":"target-temperature","style":"slider"}]}""")
        val therm10 = ThermostatCardView(context(store, "2026.10.0"), CardConfig("thermostat", thermRaw))
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(therm10, FrameLayout.LayoutParams(800, ViewGroup.LayoutParams.WRAP_CONTENT))
        ShadowLooper.idleMainLooper()
        assertTrue("thermostat on 2026.10 renders buttons", therm10.all().filterIsInstance<ControlNumberButtons>().any { it.isShown })
        assertTrue("thermostat on 2026.10 renders no slider", therm10.all().filterIsInstance<HaHorizontalSliderView>().none { it.isShown })
    }

    @Test
    fun lightColorFeatureRequiresHa202611() {
        val light = EntityState(
            "light.desk",
            "on",
            mapOf("friendly_name" to "Desk", "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb", "hs_color" to listOf(120, 80)),
        )
        val json = """{"type":"tile","entity":"light.desk","features":[{"type":"light-color"}]}"""
        val (t10) = mountTile(json, light, version = "2026.10.0")
        val (t11) = mountTile(json, light, version = "2026.11.0")
        val (t12) = mountTile(json, light, version = "2026.12.0")

        assertTrue("2026.10 does not render TileLightColor", t10.all().filterIsInstance<TileLightColor>().isEmpty())
        assertTrue("2026.10 renders error card for unknown light-color feature", t10.all().filterIsInstance<ErrorCardRow>().isNotEmpty())
        assertEquals("2026.11 renders TileLightColor", 1, t11.all().filterIsInstance<TileLightColor>().size)
        assertEquals("2026.12 renders TileLightColor", 1, t12.all().filterIsInstance<TileLightColor>().size)
    }

    @Test
    fun errorFeatureTakesNaturalHeightInOneAndTwoColumnsAcrossFiveDensities() {
        val light = EntityState(
            "light.desk",
            "on",
            mapOf(
                "friendly_name" to "Desk",
                "supported_color_modes" to listOf("rgb"),
                "color_mode" to "rgb",
                "brightness" to 200,
                "hs_color" to listOf(120, 80),
            ),
        )
        val singleJson = """{"type":"tile","entity":"light.desk","features":[{"type":"light-color"}]}"""
        val twoColJson = """{"type":"tile","entity":"light.desk","features_position":"inline","features":[{"type":"toggle"},{"type":"light-color"},{"type":"light-brightness"}]}"""
        val metrics = activity.resources.displayMetrics
        val savedDensity = metrics.density
        val savedScaled = metrics.scaledDensity
        val savedDpi = metrics.densityDpi
        try {
            for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = density
                metrics.scaledDensity = density
                metrics.densityDpi = (density * 160f).roundToInt()

                // 1) Single-column natural height (admin): error feature is ~56 CSS px, glyphs whole & centered.
                val (single) = mountTile(singleJson, light, version = "2026.10.0", isAdmin = true, widthCss = 360f)
                val singleError = single.all().filterIsInstance<ErrorCardFill>().single()
                val singleHeader = singleError.all().filterIsInstance<ErrorCardRow>().single()
                val singleTitle = singleHeader.all().filterIsInstance<TextView>().single()
                val singleIcon = singleHeader.all().filterIsInstance<MdiIconView>().single()
                assertTrue("[$density] 1-col error height ${singleError.height} >= 56dp", singleError.height >= (56f * density).toInt())
                assertTrue("[$density] 1-col error height ${singleError.height} > 42dp", singleError.height > (42f * density).roundToInt())
                assertEquals("[$density] title text", "Configuration error", singleTitle.text.toString())
                assertTitleWholeAndCentered(density, "1-col", singleError, singleHeader, singleTitle, singleIcon)
                // Tile auto-height accounts for the ~56 CSS px error feature instead of capping at 42 CSS px.
                assertTrue(
                    "[$density] tile auto height ${single.height} >= 56+56+12 dp",
                    single.height >= ((56f + 56f + 12f) * density).toInt() - 1,
                )

                // 2) Two-column paired row (inline + 2 features below): error feature keeps natural height,
                // sibling stays 42 CSS px, and both title and icon stay whole and centered.
                val (twoCol) = mountTile(twoColJson, light, version = "2026.10.0", isAdmin = true, widthCss = 560f)
                val pairError = twoCol.all().filterIsInstance<ErrorCardFill>().single()
                val pairHeader = pairError.all().filterIsInstance<ErrorCardRow>().single()
                val pairTitle = pairHeader.all().filterIsInstance<TextView>().single()
                val pairIcon = pairHeader.all().filterIsInstance<MdiIconView>().single()
                val pairSlider = twoCol.all().filterIsInstance<HaHorizontalSliderView>().single()
                assertTrue("[$density] 2-col error height ${pairError.height} >= 56dp", pairError.height >= (56f * density).toInt())
                assertEquals("[$density] 2-col sibling stays 42dp", (42f * density).toInt(), pairSlider.height)
                assertTitleWholeAndCentered(density, "2-col", pairError, pairHeader, pairTitle, pairIcon)

                // 3) Sections grid with fixed default rows (2 rows = 120 CSS px): grid options match HA (6x2),
                // and the error feature still renders unclipped at its full natural height inside the 2-row tile.
                val singleCfg = CardConfig("tile", JSONObject(singleJson))
                assertEquals(HaGridSize(6, 2), HaGridSize.defaults(singleCfg))
                assertEquals(HaGridSize(6, 2), HaGridSize.minimums(singleCfg))
                val (gridTile) = mountTile(singleJson, light, version = "2026.10.0", isAdmin = true, cardLayout = "grid", widthCss = 360f, fixedHeightCss = 120f)
                val gridError = gridTile.all().filterIsInstance<ErrorCardFill>().single()
                val gridHeader = gridError.all().filterIsInstance<ErrorCardRow>().single()
                val gridTitle = gridHeader.all().filterIsInstance<TextView>().single()
                val gridIcon = gridHeader.all().filterIsInstance<MdiIconView>().single()
                assertTrue("[$density] grid error height ${gridError.height} >= 56dp", gridError.height >= (56f * density).toInt())
                assertTitleWholeAndCentered(density, "grid", gridError, gridHeader, gridTitle, gridIcon)
                val loc = IntArray(2)
                val cardLoc = IntArray(2)
                gridError.getLocationInWindow(loc)
                gridTile.getLocationInWindow(cardLoc)
                assertTrue(
                    "[$density] grid error fits inside 2-row tile (${loc[1] - cardLoc[1] + gridError.height} <= ${gridTile.height})",
                    loc[1] - cardLoc[1] + gridError.height <= gridTile.height,
                )

                // 4) Non-admin user: icon only (no title TextView), icon whole and centered inside natural height.
                val (member) = mountTile(singleJson, light, version = "2026.10.0", isAdmin = false, widthCss = 360f)
                val memberError = member.all().filterIsInstance<ErrorCardFill>().single()
                val memberHeader = memberError.all().filterIsInstance<ErrorCardRow>().single()
                val memberIcon = memberHeader.all().filterIsInstance<MdiIconView>().single()
                assertTrue("[$density] non-admin hides title", memberHeader.all().filterIsInstance<TextView>().isEmpty())
                assertTrue("[$density] non-admin error height ${memberError.height} >= 56dp", memberError.height >= (56f * density).toInt())
                assertEquals("[$density] non-admin a11y label", "Configuration error", memberError.contentDescription)
                assertTrue("[$density] non-admin icon top >= paddingTop", memberIcon.top >= memberHeader.paddingTop)
                assertTrue("[$density] non-admin icon bottom <= inner bottom", memberIcon.bottom <= memberHeader.height - memberHeader.paddingBottom)
                assertTrue("[$density] non-admin icon centered", abs((memberIcon.top + memberIcon.bottom) - memberHeader.height) <= 1)
            }
        } finally {
            metrics.density = savedDensity
            metrics.scaledDensity = savedScaled
            metrics.densityDpi = savedDpi
        }
    }

    private fun assertTitleWholeAndCentered(
        density: Float,
        label: String,
        error: ErrorCardFill,
        header: ErrorCardRow,
        title: TextView,
        icon: MdiIconView,
    ) {
        assertTrue("[$density $label] header fits error box (${header.bottom} <= ${error.height})", header.bottom <= error.height)
        assertTrue("[$density $label] title top ${title.top} >= pad ${header.paddingTop}", title.top >= header.paddingTop)
        assertTrue(
            "[$density $label] title bottom ${title.bottom} <= ${header.height - header.paddingBottom}",
            title.bottom <= header.height - header.paddingBottom,
        )
        assertTrue(
            "[$density $label] title centered (${title.top}+${title.bottom} vs ${header.height})",
            abs((title.top + title.bottom) - header.height) <= 1,
        )
        assertTrue(
            "[$density $label] icon centered (${icon.top}+${icon.bottom} vs ${header.height})",
            abs((icon.top + icon.bottom) - header.height) <= 1,
        )
        val layout = title.layout
        assertNotNull("[$density $label] title has layout", layout)
        assertEquals("[$density $label] single line", 1, layout.lineCount)
        assertTrue(
            "[$density $label] glyph line height ${layout.getLineBottom(0) - layout.getLineTop(0)} <= view height ${title.height}",
            layout.getLineBottom(0) - layout.getLineTop(0) <= title.height,
        )
    }

    @Test
    fun holdOnlyAndDoubleTapOnlyTileIconsRequireHa202611() {
        val sensor = EntityState("sensor.room", "21", mapOf("friendly_name" to "Room"))
        for (actionKey in listOf("icon_hold_action", "icon_double_tap_action")) {
            val json = """{"type":"tile","entity":"sensor.room","$actionKey":{"action":"navigate","navigation_path":"/lovelace/detail"}}"""
            val (t10) = mountTile(json, sensor, version = "2026.10.0")
            val (t11) = mountTile(json, sensor, version = "2026.11.0")
            val (t12) = mountTile(json, sensor, version = "2026.12.0")

            val icon10 = t10.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().parent as View
            val icon11 = t11.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().parent as View
            val icon12 = t12.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().parent as View

            assertFalse("2026.10 keeps $actionKey-only icon passive", icon10.isClickable)
            assertNull("2026.10 draws no tinted circle on $actionKey-only icon", icon10.background)
            assertTrue("2026.11 makes $actionKey icon interactive", icon11.isClickable)
            assertNotNull("2026.11 draws tinted circle on $actionKey icon", icon11.background)
            assertTrue("2026.12 makes $actionKey icon interactive", icon12.isClickable)
            assertNotNull("2026.12 draws tinted circle on $actionKey icon", icon12.background)
        }

        // A toggleable entity still has an interactive icon on 2026.10 because icon_tap_action defaults to toggle.
        val light = EntityState("light.desk", "on", mapOf("friendly_name" to "Desk"))
        val (light10) = mountTile(
            """{"type":"tile","entity":"light.desk","icon_hold_action":{"action":"navigate","navigation_path":"/lovelace/detail"}}""",
            light,
            version = "2026.10.0",
        )
        val lightIcon10 = light10.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().parent as View
        assertTrue("2026.10 still activates icon when icon_tap_action defaults to toggle", lightIcon10.isClickable)
        assertNotNull("2026.10 still draws tinted circle when icon_tap_action defaults to toggle", lightIcon10.background)
    }
}
