/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.FavoriteColorsView
import dev.glassworks.engine.vitro.cards.ForecastFadeBox
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.MoreInfoWeatherView
import dev.glassworks.engine.vitro.cards.WeatherIconView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The weather (#3086) and light (#3087) More Info in a right-to-left language. Like [MoreInfoRtlMirrorTest] it never
 * sets FLAG_SUPPORTS_RTL: a panel's app doesn't declare supportsRtl, so every view stays left to right and only HA's
 * profile language says the page reads right to left.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoWeatherLightRtlTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val previousLocale = HaLocale.current

    @After fun tearDown() {
        HaLocale.set(previousLocale, notify = false)
        HaDisplay.reset()
        HaText.reset()
    }

    private fun ctx(lang: String, days: List<ForecastDay> = emptyList(), version: String = "2026.12.0"): VitroCardContext {
        HaLocale.set(previousLocale.copy(language = lang), notify = false)
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("version", version) },
            callWs = { msg, on ->
                // The light's registry entry, so its default favorites show.
                if (msg.optString("type") == "config/entity_registry/get") on(true, JSONObject().put("entity_id", LIGHT), null)
            },
            subscribeForecast = { _, _, on ->
                on(days)
                ({})
            },
        )
    }

    private fun open(ctx: VitroCardContext, id: String, widthPx: Int = 800): MoreInfoSheet {
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet, ViewGroup.LayoutParams(widthPx, 1600))
        sheet.show(id)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun leftIn(v: View, root: View): Int {
        var left = 0
        var cur: View = v
        while (cur !== root) {
            left += cur.left - (cur.parent as View).scrollX
            cur = cur.parent as View
        }
        return left
    }

    private fun weather(lang: String, pressureUnit: String = "hPa"): Pair<MoreInfoWeatherView, VitroCardContext> {
        store.putLocal(EntityState(WEATHER, "sunny", mapOf(
            "friendly_name" to "Cabin", "supported_features" to 3, "temperature" to 21.5, "temperature_unit" to "°C",
            "pressure" to 1013.2, "pressure_unit" to pressureUnit,
        )))
        val days = (0 until 12).map { ForecastDay("2026-12-${(4 + it).toString().padStart(2, '0')}T12:00:00+00:00", "sunny", 20.0 - it, 10.0, 0.0, null) }
        val ctx = ctx(lang, days)
        val sheet = open(ctx, WEATHER, widthPx = 500)
        return all(sheet).filterIsInstance<MoreInfoWeatherView>().single() to ctx
    }

    @Test @Config(qualifiers = "mdpi") fun narrowWeather() = checkNarrowHeader()
    @Test @Config(qualifiers = "tvdpi") fun narrowWeatherTv() = checkNarrowHeader()
    @Test @Config(qualifiers = "hdpi") fun narrowWeatherHdpi() = checkNarrowHeader()
    @Test @Config(qualifiers = "xhdpi") fun narrowWeatherXhdpi() = checkNarrowHeader()
    @Test @Config(qualifiers = "420dpi") fun narrowWeather420dpi() = checkNarrowHeader()

    private fun checkNarrowHeader() {
        for (lang in listOf("en", "he")) for (release in listOf("2026.12.0", "2027.1.0")) {
            val ctx = ctx(lang, version = release)
            store.putLocal(EntityState(WEATHER, "sunny", mapOf(
                "friendly_name" to "Cabin", "temperature" to -123.45, "temperature_unit" to "°F",
            )))
            val sheet = open(ctx, WEATHER, ctx.px(320f))
            val unit = all(sheet).filterIsInstance<TextView>().single { it.text.toString() == "°F" }
            val header = unit.parent as ViewGroup
            val number = all(header).filterIsInstance<TextView>().single { it.text.endsWith('\u00a0') }
            assertEquals(number.right, unit.left)
            if (lang == "he") assertEquals(0, number.left)
            else if (release == "2026.12.0") assertEquals(header.width - ctx.px(24f), number.right)
            else assertEquals(header.width, unit.right)
            if (release == "2027.1.0") assertTrue(number.left >= 0 && unit.right <= header.width)
            header.moreInfoPicture("weather-$lang-$release-${ctx.dp}")
            sheet.dismiss()
        }
    }

    private fun forecastRow(lang: String): ForecastFadeBox {
        ctx(lang)
        return ForecastFadeBox(activity).apply {
            // HorizontalScrollView measures its child with an unbounded width.
            addView(View(activity).apply { minimumWidth = 900 }, 900, 100)
            resize(300)
        }
    }

    private fun ForecastFadeBox.resize(width: Int) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY))
        layout(0, 0, width, 100)
    }

    private fun ForecastFadeBox.frame() {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(32))
        computeScroll()
    }

    @Test @Config(sdk = [29, 34])
    fun resizingASettledForecastKeepsFocusOnTheSelectedButton() {
        val row = forecastRow("he")
        val button = android.widget.Button(activity)
        val parent = android.widget.FrameLayout(activity)
        parent.addView(button)
        parent.addView(row, 300, 100)
        activity.setContentView(parent)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(button.requestFocusFromTouch())
        assertTrue("keyboard navigation", !row.isInTouchMode)
        row.scrollTo(520, 0)
        row.resize(500)
        repeat(4) { row.frame() }
        assertEquals(320, row.scrollX)
        assertTrue("a resize must not take keyboard focus", button.hasFocus())
    }

    @Test @Config(sdk = [29, 34])
    fun anEnglishForecastKeepsItsOffsetFromTheLeft() {
        val row = forecastRow("en")
        assertEquals(0, row.scrollX)
        row.scrollTo(80, 0)
        row.resize(500)
        row.frame()
        assertEquals(80, row.scrollX)
    }

    @Test @Config(sdk = [29, 34])
    fun anOrdinaryLayoutLetsTheForecastKeepFlinging() {
        val row = forecastRow("he")
        row.fling(-1800)
        row.frame()
        val x = row.scrollX
        assertTrue(x in 1..599)
        row.requestLayout()
        row.resize(300)
        row.frame()
        assertTrue("a layout with the same range keeps the fling", row.scrollX < x)
    }

    @Test @Config(sdk = [29, 34])
    fun aFlingCannotUndoTheRightEdgeAfterTheForecastResizes() {
        val scroll = forecastRow("he")
        assertEquals(600, scroll.scrollX)
        scroll.fling(-1800)
        scroll.frame()
        val fromEnd = 600 - scroll.scrollX
        assertTrue("a fling is in progress", fromEnd in 1..399)
        scroll.resize(500)
        assertEquals(400 - fromEnd, scroll.scrollX)
        repeat(4) {
            scroll.frame()
            assertEquals("the old trajectory must not resume", 400 - fromEnd, scroll.scrollX)
        }
    }

    @Test fun weatherMirrorsItsPictureRowsTabsAndForecastInHebrew() {
        val (v, _) = weather("he")
        val w = v.width
        val dp = activity.resources.displayMetrics.density
        // The condition's picture, 64 px: at the right edge.
        val picture = all(v).filterIsInstance<WeatherIconView>().first { it.isShown && it.height == Math.round(64 * dp) }
        assertEquals("the picture at the right edge", w, leftIn(picture, v) + picture.width)
        // The pressure row: its icon at the right, 8 px in, and its value at the left edge.
        val rowIcon = all(v).filterIsInstance<MdiIconView>().first { it.isShown && (it.parent as View).height == Math.round(32 * dp) }
        assertEquals(w - Math.round(8 * dp), leftIn(rowIcon, v) + rowIcon.width)
        val value = all(v).filterIsInstance<TextView>().single { it.text.toString().contains("hPa") }
        assertEquals(0, leftIn(value, v))
        // The Daily tab (HA's first) is at the right.
        val tabs = all(v).filterIsInstance<TextView>().filter { it.isClickable && it.tag in setOf("daily", "hourly") }
        val daily = tabs.single { it.tag == "daily" }
        val hourly = tabs.single { it.tag == "hourly" }
        assertTrue("Daily ${leftIn(daily, v)} right of Hourly ${leftIn(hourly, v)}", leftIn(daily, v) > leftIn(hourly, v))
        // The forecast overflows and opens at its right end, its first day the rightmost shown.
        val scroll = all(v).filterIsInstance<HorizontalScrollView>().single()
        val row = scroll.getChildAt(0)
        assertTrue("the forecast overflows (${row.width} in ${scroll.width})", row.width > scroll.width)
        assertEquals(row.width - scroll.width, scroll.scrollX)
        val first = all(row).filterIsInstance<TextView>().single { it.text.toString() == "20°" }
        val second = all(row).filterIsInstance<TextView>().single { it.text.toString() == "19°" }
        assertTrue("the first day right of the second", first.left > second.left)
    }

    @Test fun aRightToLeftForecastKeepsItsPlaceFromTheEndWhenTheForecastChanges() {
        val (v, _) = weather("he")
        val scroll = all(v).filterIsInstance<HorizontalScrollView>().single()
        val row = scroll.getChildAt(0)
        // The reader scrolls 40 px toward the later days, then the hourly tab shows another forecast.
        scroll.scrollTo(row.width - scroll.width - 40, 0)
        v.selectTab(1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val row2 = scroll.getChildAt(0)
        assertEquals(row2.width - scroll.width - 40, scroll.scrollX)
    }

    @Test fun aValueWhoseFirstLetterIsHebrewStaysLeftToRightAsHaSetsIt() {
        // `.flex > div:last-child { direction: ltr }`: "1,013.2 הקטופסקל" reads from its number on the left, where
        // Android would make it a right-to-left paragraph by its first strong letter.
        val (v, _) = weather("he", pressureUnit = "הקטופסקל")
        val value = all(v).filterIsInstance<TextView>().single { it.text.toString().contains("הקטופסקל") }
        assertEquals('\u200E', value.text[0])
        assertEquals(android.text.Layout.DIR_LEFT_TO_RIGHT, value.layout.getParagraphDirection(0))
    }

    @Test fun weatherInEnglishStaysLeftToRight() {
        val (v, _) = weather("en")
        val scroll = all(v).filterIsInstance<HorizontalScrollView>().single()
        assertEquals(0, scroll.scrollX)
        val daily = all(v).filterIsInstance<TextView>().single { it.isClickable && it.tag == "daily" }
        assertEquals(0, leftIn(daily, v))
        val value = all(v).filterIsInstance<TextView>().single { it.text.toString().contains("hPa") }
        assertEquals(v.width, leftIn(value, v) + value.width)
    }

    private fun light(lang: String): MoreInfoSheet {
        store.putLocal(EntityState(LIGHT, "on", mapOf(
            "friendly_name" to "Ceiling", "supported_features" to 0, "supported_color_modes" to listOf("color_temp", "hs"),
            "color_mode" to "hs", "brightness" to 180, "hs_color" to listOf(30, 70), "rgb_color" to listOf(255, 166, 76),
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6535,
        )))
        val sheet = open(ctx(lang), LIGHT)
        // The color wheel, as the parity case shows it.
        val color = HaText.ui("ui.dialogs.more_info_control.light.color")
        all(sheet).filterIsInstance<LightModeButton>().single { it.contentDescription == color }.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return sheet
    }

    @Test fun lightMirrorsItsButtonGroupEyedropperAndFavoritesInHebrew() {
        val sheet = light("he")
        val power = all(sheet).single { it.contentDescription == HaText.ui("ui.dialogs.more_info_control.light.toggle") }
        val bar = power.parent as ViewGroup
        assertEquals("power at the right end", bar.childCount - 1, bar.indexOfChild(power))
        val eyedropper = all(sheet).single { it.isShown && it.contentDescription?.endsWith("(#RRGGBB)") == true }
        assertEquals("the eyedropper at the picker's left", 0, eyedropper.left)
        val favorites = all(sheet).filterIsInstance<FavoriteColorsView>().single()
        assertEquals(8, favorites.childCount)
        // Two rows of four, each from the right.
        assertTrue(favorites.getChildAt(0).left > favorites.getChildAt(1).left)
        assertEquals(favorites.getChildAt(3).left, favorites.getChildAt(7).left)
        assertTrue(favorites.getChildAt(4).left > favorites.getChildAt(5).left)
    }

    @Test fun lightInEnglishStaysLeftToRight() {
        val sheet = light("en")
        val power = all(sheet).single { it.contentDescription == HaText.ui("ui.dialogs.more_info_control.light.toggle") }
        assertEquals(0, (power.parent as ViewGroup).indexOfChild(power))
        val eyedropper = all(sheet).single { it.isShown && it.contentDescription?.endsWith("(#RRGGBB)") == true }
        assertEquals((eyedropper.parent as View).width, eyedropper.right)
        val favorites = all(sheet).filterIsInstance<FavoriteColorsView>().single()
        assertTrue(favorites.getChildAt(0).left < favorites.getChildAt(1).left)
    }

    private companion object {
        const val WEATHER = "weather.cabin"
        const val LIGHT = "light.living_room"
    }
}
