/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.animation.ObjectAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.LegacyWeatherCardView
import dev.glassworks.engine.vitro.cards.browserTimeText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HostViewport
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.TimeZone

/** What weather-card 1.5.0, button-card 7.1.1 and clock-weather-card 3.1.0 do with a language's direction, a theme and a narrow screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w600dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomCardDetailsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val opened = ArrayList<String>()
    private val deviceLocale = HaLocale.deviceLocale
    private val zone = TimeZone.getDefault()

    @After fun restore() {
        HaLocale.deviceLocale = deviceLocale
        HaLocale.set(FrontendLocale(), notify = false)
        TimeZone.setDefault(zone)
    }

    private fun theme(vars: Map<String, String>): dev.glassworks.engine.vitro.theme.ResolvedTheme {
        val themes = JSONObject().put("themes", JSONObject().put("t", JSONObject(vars))).put("default_theme", "t")
        return ThemeResolver.resolve(ThemeCatalog.parse(themes), true)
    }

    /** The page the cards are in; null: the display's size. */
    private var page: HostViewport? = null

    private fun ctx(vars: Map<String, String> = emptyMap()) = testContext(activity, store, session = testSession(store, openMoreInfo = { opened += it }).also { it.viewport = page },
        theme = if (vars.isEmpty()) testTheme() else theme(vars))

    private fun <V : View> show(v: V, width: Int): V {
        activity.setContentView(v, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idle()
            v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, width, v.measuredHeight)
        }
        return v
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(v: View) = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
    private fun x(root: View, v: View): Int { var at = 0; var c: View? = v; while (c != null && c !== root) { at += c.left; c = c.parent as? View }; return at }
    private fun weather(entity: String = "weather.home") = LovelaceParser.parseCard(JSONObject("""{"type": "custom:weather-card", "entity": "$entity", "name": "Home", "icons": "/none/"}"""))
    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, attrs.toMap()))
    private fun sunny() = put("weather.home", "sunny", "temperature" to 21.5, "humidity" to 40, "pressure" to 1014, "wind_speed" to 3, "wind_bearing" to 0, "visibility" to 9)

    @Test fun weatherCardsTimesAreTheBrowsers() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val ms = (6 * 60 + 42) * 60_000L
        for ((locale, text) in listOf(Locale.GERMANY to "06:42:00", Locale("es", "ES") to "6:42:00", Locale("fi", "FI") to "6.42.00", Locale.FRANCE to "06:42:00")) {
            HaLocale.deviceLocale = { locale }
            assertEquals(locale.toString(), text, browserTimeText(ms))
        }
        HaLocale.deviceLocale = { Locale.US }
        assertEquals("6:42:00 AM", browserTimeText(ms).replace('\u202f', ' '))
        HaLocale.deviceLocale = { Locale("es", "ES") }
        assertEquals("only the zero in front", "16:42:00", browserTimeText(ms + 10 * 3_600_000L))
    }

    /** Lit draws nothing for a value that isn't there (lit-html `_$setValue`), so its unit stands alone. */
    @Test fun weatherCardLeavesAMissingValueOut() {
        put("weather.home", "sunny", "wind_speed" to 3)
        fun texts() = shown(show(LegacyWeatherCardView(ctx(), weather()), 400)).map { it.text.toString().replace(Regex("\\s+"), " ").trim() }
        val little = texts()
        assertTrue("$little", little.none { "undefined" in it || "null" in it })
        assertTrue("$little", little.containsAll(listOf("%", "3 km/h", "hPa", "km")))
        put("weather.home", "sunny", "temperature" to null, "humidity" to null, "pressure" to null, "wind_bearing" to null, "wind_speed" to null, "visibility" to null)
        val none = texts()
        assertTrue("$none", none.none { "undefined" in it || "null" in it })
        assertTrue("$none", none.containsAll(listOf("%", "km/h", "hPa", "km")))
    }

    @Test fun weatherCardSaysItsEntityIsntThere() {
        val card = show(LegacyWeatherCardView(ctx(), weather("weather.gone")), 400)
        val warning = shown(card).single()
        assertEquals("Entity not available: weather.gone", warning.text.toString())
        assertEquals(Color.YELLOW, (warning.background as ColorDrawable).color)
        // 18.2 px of the card above and below, 8 px of yellow, a 22.4 px line.
        assertEquals(18.2f * 2 + 16f + 22.4f, (card.measuredHeight - card.paddingTop - card.paddingBottom).toFloat(), 1.5f)
        card.performClick()
        assertEquals(emptyList<String>(), opened)
        put("weather.gone", "sunny", "temperature" to 21.5)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shown(card).none { "available" in it.text })
        card.performClick()
        assertEquals("a card of its own entity opens it", listOf("weather.gone"), opened)
    }

    @Test fun weatherCardIsSmallerOnANarrowScreen() {
        sunny()
        fun sizes(): List<Float> = show(LegacyWeatherCardView(ctx(), weather()), 400).let { c -> shown(c).filter { it.text.toString() in listOf("Home", "21.5") }.map { Math.round(it.textSize * 10) / 10f } }
        assertEquals(listOf(42f, 56f), sizes())
        page = HostViewport(activity.resources).apply { resized(460, 800) }
        assertEquals("2.2em and 3em", listOf(30.8f, 42f), sizes())
        val card = show(LegacyWeatherCardView(ctx(), weather()), 400)
        val inner = card.paddingLeft
        assertEquals("left: 4em of 30.8 px", 123 + inner, x(card, shown(card).first { it.text.toString() == "Home" }))
    }

    @Test fun weatherCardsIconsTakeTheThemesColor() {
        sunny()
        fun colors(vars: Map<String, String> = emptyMap()) = all(show(LegacyWeatherCardView(ctx(vars), weather()), 400)).filterIsInstance<MdiIconView>().filter { it.visibility == View.VISIBLE }.map { it.tintColor }.distinct()
        assertEquals(listOf(testTheme().primaryTextColor), colors())
        assertEquals(listOf(Color.RED), colors(mapOf("paper-item-icon-color" to "#ff0000")))
    }

    private fun button(json: String) = show(CustomButtonCardView(ctx(), LovelaceParser.parseCard(JSONObject(json))), 200)

    @Test fun buttonCardsGridAndLockRunFromTheRightInHebrew() {
        put("light.a", "on")
        val json = """{"type": "custom:button-card", "entity": "light.a", "name": "Desk", "layout": "icon_name", "lock": {"enabled": true}%s}"""
        fun places(extra: String): Triple<Int, Int, Int> {
            val card = button(json.format(extra))
            val icons = all(card).filterIsInstance<MdiIconView>().filter { it.isShown }
            val name = shown(card).first { it.text.toString() == "Desk" }
            fun middle(v: View) = x(card, v) + v.width / 2
            return Triple(middle(icons.first()), middle(name), middle(icons.last()))
        }
        val (icon, name, lock) = places("")
        assertTrue("$icon $name $lock", icon < 100 && name > icon && lock > 150)
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val mirrored = places("")
        assertEquals(200 - icon.toDouble(), mirrored.first.toDouble(), 1.0)
        assertEquals(200 - name.toDouble(), mirrored.second.toDouble(), 1.0)
        assertEquals(200 - lock.toDouble(), mirrored.third.toDouble(), 1.0)
        // `left` is the left side in either direction, `start` the page's.
        val toLeft = places(""", "styles": {"name": [{"justify-self": "left"}]}""")
        assertTrue("${toLeft.second}", toLeft.second < 40)
    }

    @Test fun buttonCardMovesItsPicture() {
        put("light.a", "on", "entity_picture" to "/none.png")
        fun checkMotion(extra: String, target: Class<out View>? = null, property: String? = null) {
            val card = button("""{"type": "custom:button-card", "entity": "light.a"$extra}""")
            val animator = card.javaClass.getDeclaredField("iconAnimator").apply { isAccessible = true }.get(card) as ObjectAnimator?
            if (target == null) {
                assertNull(animator)
            } else {
                assertSame(extra, all(card).single { it.isShown && target.isInstance(it) }, animator?.target)
                assertEquals(extra, property, animator?.propertyName)
            }
        }
        checkMotion(""", "rotate": true""", MdiIconView::class.java, "rotation")
        checkMotion(""", "show_entity_picture": true, "rotate": true""", ImageView::class.java, "rotation")
        checkMotion(""", "show_entity_picture": true, "styles": {"icon": [{"animation": "blink 1s infinite"}]}""", ImageView::class.java, "alpha")
        checkMotion(""", "rotate": true, "styles": {"icon": [{"animation": "blink 1s infinite"}]}""", MdiIconView::class.java, "alpha")
        checkMotion(""", "show_entity_picture": true""")
    }

    @Test fun clockWeatherCardsBarsTakeTheThemesColors() {
        put("weather.home", "sunny", "temperature" to 14, "temperature_unit" to "°C", "supported_features" to 1)
        val now = 1_790_000_000_000L
        val day = java.time.Instant.ofEpochMilli(now)
        val forecast = JSONArray()
        for (k in 0L..2L) forecast.put(JSONObject().put("datetime", day.plusSeconds(k * 86_400).toString()).put("condition", "sunny").put("temperature", 20 + k).put("templow", 8))
        fun drawn(vars: Map<String, String>): Pair<Set<Int>, Int> {
            val context = testContext(activity, store, theme = theme(vars), session = testSession(store, now = { now },
                subscribeWs = { _, onEvent, _ -> onEvent(JSONObject().put("type", "daily").put("forecast", forecast)); {} }))
            val card = show(ClockWeatherCardView(context, LovelaceParser.parseCard(JSONObject("""{"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"forecast_strip": {"hide": true}}}"""))), 400)
            val tracks = HashSet<Int>(); var dot = 0
            card.draw(object : Canvas(Bitmap.createBitmap(400, card.height, Bitmap.Config.ARGB_8888)) {
                override fun drawRoundRect(rect: android.graphics.RectF, rx: Float, ry: Float, paint: Paint) {
                    if (paint.shader == null && paint.maskFilter == null) tracks += paint.color
                    super.drawRoundRect(rect, rx, ry, paint)
                }
                override fun drawOval(oval: android.graphics.RectF, paint: Paint) {
                    if (paint.style == Paint.Style.FILL) dot = paint.color
                    super.drawOval(oval, paint)
                }
            })
            return tracks to dot
        }
        val (tracks, dot) = drawn(mapOf("clock-weather-card-bar-track-color" to "#00ff00", "card-background-color" to "#112233", "ha-card-background" to "rgba(0,0,0,0.1)"))
        assertTrue(tracks.toString(), Color.GREEN in tracks)
        assertEquals(Color.rgb(0x11, 0x22, 0x33), dot)
        assertTrue(Color.GREEN !in drawn(mapOf("card-background-color" to "#112233")).first)
    }
}
