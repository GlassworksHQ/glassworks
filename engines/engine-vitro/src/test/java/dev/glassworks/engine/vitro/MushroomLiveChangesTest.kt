/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.sun.net.httpserver.HttpServer
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView
import dev.glassworks.engine.vitro.cards.MushroomChipsCardView
import dev.glassworks.engine.vitro.cards.MushroomClimateCardView
import dev.glassworks.engine.vitro.cards.MushroomFanCardView
import dev.glassworks.engine.vitro.cards.MushroomLightCardView
import dev.glassworks.engine.vitro.cards.MushroomShellCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.mushroomIconColor
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

/** What a Mushroom card does as its entity changes under it, or its reader's language does (#5510, second review). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1280dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MushroomLiveChangesTest {
    private val store = EntityStore()
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private var base = FakeHaServer.BASE

    @Before fun setUp() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    @After fun tearDown() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun put(id: String, state: String, vararg a: Pair<String, Any?>) = put(id, state, a.toMap())

    private fun put(id: String, state: String, a: Map<String, Any?>) {
        store.putLocal(EntityState(id, state, mapOf<String, Any?>("friendly_name" to id) + a, lastChanged = NOW / 1000.0 - 300, lastUpdated = NOW / 1000.0 - 300))
        idle()
    }

    private fun gone() {
        store.clear()
        store.markSnapshot(emptySet())
        idle()
    }

    private fun card(json: String): CardConfig = LovelaceParser.parseCard(JSONObject(json))

    private fun ctx(host: Activity = activity): VitroCardContext = testContext(
        host, store, session = testSession(store = store, haBase = base, callService = { d, s, _, _ -> calls += "$d.$s" }, openMoreInfo = { calls += "more-info" }, now = { NOW }),
    )

    private fun <V : View> show(v: V, host: Activity = activity, widthDp: Int = 246): V {
        host.setContentView(FrameLayout(host).apply { addView(v) })
        idle()
        showWindow(v)
        lay(v, widthDp)
        return v
    }

    private fun lay(v: View, widthDp: Int = 246) {
        v.measure(View.MeasureSpec.makeMeasureSpec(Math.round(widthDp * v.resources.displayMetrics.density), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified V : View> one(v: View) = all(v).filterIsInstance<V>().first()
    private fun left(v: View, within: View): Int = generateSequence(v) { it.parent as? View }.takeWhile { it !== within }.sumOf { it.left }

    /** A sections view with [cards] in its one section. */
    private fun section(cards: String): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(accessToken = { FakeHaServer.TOKEN })
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[{"title":"Home","type":"sections","sections":[{"type":"grid","cards":[$cards]}]}]}""")), null)
        // Its size in the window itself: at another width a sections view builds its cards again.
        activity.setContentView(vv, ViewGroup.LayoutParams(500, 800))
        idle()
        showWindow(vv)
        lay(vv)
        return vv
    }

    private fun lay(vv: VitroView) {
        idle()
        assertEquals("the page's width", 500, vv.width)
        assertFalse("laid out", vv.isLayoutRequested)
    }

    /** The slot that holds [card]: its columns and rows, and whether it's as wide as they say beside the section's 12. */
    private fun slot(card: View): Pair<Int, Int> {
        val cell = generateSequence(card) { it.parent as? View }.first { it.parent is HaGridLayout }
        val lp = cell.layoutParams as HaGridLayout.LayoutParams
        val grid = cell.parent as View
        val gap = 8f
        assertEquals("its width", (grid.width + gap) * lp.span / 12f - gap, cell.width.toFloat(), 1.5f)
        return lp.span to lp.rowSpan
    }

    @Test fun aControlComesAndGoesWithWhatTheEntitySupports() {
        for ((id, option, more) in listOf(
            Triple("fan.attic", "show_percentage_control", listOf("percentage" to 50, "supported_features" to 1)),
            Triple("light.lamp", "show_brightness_control", listOf("brightness" to 128, "supported_color_modes" to listOf("brightness"))),
            Triple("cover.blind", "show_position_control", listOf("current_position" to 60, "supported_features" to 4)),
        )) {
            val on = if (id.startsWith("cover")) "open" else "on"
            fun supported(yes: Boolean) = if (yes) put(id, on, more.toMap()) else put(id, on, "supported_features" to 0, "supported_color_modes" to listOf("onoff"))
            put(id, "unavailable")
            val vv = section("""{"type":"custom:mushroom-${id.substringBefore('.')}-card","entity":"$id","$option":true}""")
            val card = one<MushroomShellCardView>(vv)
            fun slider() = all(card).filterIsInstance<HaHorizontalSliderView>().any { it.isShown }
            assertFalse("$id unavailable: no slider", slider())
            // fan-card.ts counts a configured control whatever the fan supports.
            val without = 6 to if (id.startsWith("fan")) 2 else 1
            assertEquals("$id unavailable", without, slot(card))
            supported(true)
            lay(vv)
            assertTrue("$id supports it: the slider", slider())
            assertEquals(id, 6 to 2, slot(card))
            supported(false)
            lay(vv)
            assertFalse("$id doesn't any more", slider())
            assertEquals(id, without, slot(card))
            // Home Assistant leaves the attributes out while it's unavailable.
            put(id, "unavailable")
            lay(vv)
            assertFalse("$id unavailable again", slider())
            assertEquals("$id unavailable again", without, slot(card))
            supported(true)
            lay(vv)
            assertTrue("$id again", slider())
            assertEquals(id, 6 to 2, slot(card))
        }
    }

    @Test fun aThermostatsModesTakeTheirRowOnlyWhileItHasThem() {
        val modes = "hvac_modes" to listOf("heat", "off")
        put("climate.den", "unavailable")
        val vv = section("""{"type":"custom:mushroom-climate-card","entity":"climate.den","hvac_modes":["heat","off"]}""")
        val card = one<MushroomClimateCardView>(vv)
        assertEquals("unavailable", 6 to 1, slot(card))
        put("climate.den", "heat", modes)
        lay(vv)
        assertEquals("with its modes", 6 to 2, slot(card))
        put("climate.den", "unavailable")
        lay(vv)
        assertEquals("unavailable again", 6 to 1, slot(card))
    }

    /** `if (!this._stateObj) return []`: the light, cover, climate and vacuum cards have no control for an entity that's gone. */
    @Test fun aRemovedEntitysSlotKeepsTheRowOnlyOfACardThatAlwaysHasControls() {
        for ((config, row) in listOf(
            """"type":"custom:mushroom-light-card","entity":"light.lamp","show_brightness_control":true""" to 1,
            """"type":"custom:mushroom-cover-card","entity":"cover.blind","show_position_control":true""" to 1,
            """"type":"custom:mushroom-climate-card","entity":"climate.den","show_temperature_control":true""" to 1,
            """"type":"custom:mushroom-vacuum-card","entity":"vacuum.dusty","commands":["start_pause"]""" to 1,
            """"type":"custom:mushroom-fan-card","entity":"fan.attic","show_percentage_control":true""" to 2,
            """"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.shed","states":["armed_home"]""" to 2,
            """"type":"custom:mushroom-number-card","entity":"number.boost"""" to 2,
        )) {
            val id = JSONObject("{$config}").getString("entity")
            fun there() = put(id, if (id.startsWith("climate")) "heat" else "on", "temperature" to 21, "brightness" to 99, "supported_color_modes" to listOf("brightness"), "supported_features" to 8213)
            there()
            val vv = section("{$config}")
            assertEquals(id, 6 to 2, slot(one<MushroomShellCardView>(vv)))
            gone()
            lay(vv)
            assertEquals("$id removed", 6 to row, slot(one<MushroomShellCardView>(vv)))
            there()
            lay(vv)
            assertEquals("$id there again", 6 to 2, slot(one<MushroomShellCardView>(vv)))
            gone()
            assertEquals("$id gone before the page is built", 6 to row, slot(one<MushroomShellCardView>(section("{$config}"))))
        }
    }

    @Test fun withoutAControlTheTileStillDrawsThem() {
        put("fan.attic", "on")
        put("light.lamp", "on")
        put("cover.blind", "open")
        for (c in listOf("fan" to "fan.attic", "light" to "light.lamp", "cover" to "cover.blind"))
            assertEquals(c.first, 1, all(section("""{"type":"custom:mushroom-${c.first}-card","entity":"${c.second}","show_percentage_control":false}""")).filterIsInstance<TileCardView>().size)
    }

    @Test fun aSectionSlotTakesTheColumnsOfItsControls() {
        fun fan(on: Boolean) = put("fan.attic", if (on) "on" else "off", "percentage" to 50, "supported_features" to 1)
        val icon = """"type":"custom:mushroom-fan-card","entity":"fan.attic","primary_info":"none","secondary_info":"none","show_percentage_control":true,"collapsible_controls":true"""
        fan(false)
        val vv = section("{$icon}")
        val card = one<MushroomFanCardView>(vv)
        assertEquals(3 to 1, slot(card))
        fan(true)
        lay(vv)
        assertEquals("its control came", 6 to 2, slot(card))
        fan(false)
        lay(vv)
        assertEquals("and went", 3 to 1, slot(card))
        // The config's own columns stay; the rows it leaves out follow.
        val wide = section("""{$icon,"grid_options":{"columns":12}}""")
        assertEquals(12 to 1, slot(one<MushroomFanCardView>(wide)))
        fan(true)
        lay(wide)
        assertEquals(12 to 2, slot(one<MushroomFanCardView>(wide)))
        val tall = section("""{$icon,"grid_options":{"rows":3}}""")
        assertEquals("and its own rows", 6 to 3, slot(one<MushroomFanCardView>(tall)))
        fan(false)
        lay(tall)
        assertEquals(3 to 3, slot(one<MushroomFanCardView>(tall)))
    }

    @Test fun aCardWithNoContentTakesNoTapBesideItsSlider() {
        put("fan.attic", "on", "percentage" to 50, "supported_features" to 1)
        for (layout in listOf("default", "horizontal", "vertical")) {
            val v = show(MushroomFanCardView(ctx(), card("""{"type":"custom:mushroom-fan-card","entity":"fan.attic","layout":"$layout","icon_type":"none",
                "primary_info":"none","secondary_info":"none","show_percentage_control":true}""")))
            assertFalse(layout, v.isClickable || v.isLongClickable)
            assertNull("$layout: no ripple", v.foreground)
            val node = android.view.accessibility.AccessibilityNodeInfo.obtain()
            v.onInitializeAccessibilityNodeInfo(node)
            assertFalse("$layout: no button", node.className == "android.widget.Button" || node.isClickable)
            assertEquals("$layout: TalkBack hears whose slider it is", "fan.attic", node.contentDescription?.toString())
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(0, 10, action, 3f, 3f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            idle()
            assertEquals("$layout: nothing sent", emptyList<String>(), calls)
            val slider = one<HaHorizontalSliderView>(v)
            assertEquals("$layout: 10 px in from the start", 10f, left(slider, v).toFloat(), 1.5f)
            assertEquals("$layout: and from the end", 236f, (left(slider, v) + slider.width).toFloat(), 1.5f)
            assertEquals("$layout: 36 px high", 36f, slider.height.toFloat(), 1f)
        }
        val named = show(MushroomFanCardView(ctx(), card("""{"type":"custom:mushroom-fan-card","entity":"fan.attic","show_percentage_control":true}""")))
        assertTrue("a card with content does", named.isClickable)
    }

    private fun disc(v: MushroomShellCardView) = (v.iconView.background as GradientDrawable).color!!.defaultColor ushr 24

    @Test fun aPressOnItsControlLeavesThePictureWithoutADisc() = withPictures {
        val pic = "entity_picture" to "/red.png"
        put("light.lamp", "on", "brightness" to 128, "color_temp_kelvin" to 3000, "supported_color_modes" to listOf("color_temp"), pic)
        put("climate.den", "heat", "temperature" to 21, "hvac_modes" to listOf("heat", "off"), "supported_features" to 1, pic)
        val light = show(MushroomLightCardView(ctx(), card("""{"type":"custom:mushroom-light-card","entity":"light.lamp","icon_type":"entity-picture","show_brightness_control":true,"show_color_temp_control":true}""")))
        val climate = MushroomClimateCardView(ctx(), card("""{"type":"custom:mushroom-climate-card","entity":"climate.den","icon_type":"entity-picture","show_temperature_control":true}"""))
        for (v in listOf(light, climate)) {
            if (v !== light) show(v)
            awaitTrue { one<ImageView>(v.iconView).visibility == View.VISIBLE }
            assertEquals(0, disc(v))
            // The light's button to its other slider, the thermostat's −: each draws the card itself, no new state has come.
            all(v).first { it !== v && it is FrameLayout && it.isClickable && it.isShown }.performClick()
            assertEquals("${v.javaClass.simpleName}: no disc behind the picture", 0, disc(v))
        }
        put("climate.den", "heat", "temperature" to 21, "supported_features" to 1)
        assertTrue("its picture gone, the icon has its disc", disc(climate) > 0 && one<MdiIconView>(climate.iconView).visibility == View.VISIBLE)
    }

    @Test fun aRemovedAlarmStandsStill() {
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        put("alarm_control_panel.shed", "disarmed")
        val v = show(MushroomAlarmControlPanelCardView(ctx(), card("""{"type":"custom:mushroom-alarm-control-panel-card","entity":"alarm_control_panel.shed"}""")))
        framesWithTime()
        put("alarm_control_panel.shed", "triggered")
        assertNotNull(v.pulse?.animator)
        gone()
        assertNull(v.pulse?.animator)
        assertEquals(1f, v.iconView.alpha, 0f)
        put("alarm_control_panel.shed", "triggered")
        assertNotNull("back, and still triggered", v.pulse?.animator)
    }

    @Test fun aMissingEntitysLinesDontTick() {
        put("light.lamp", "on")
        val v = show(MushroomLightCardView(ctx(), card("""{"type":"custom:mushroom-light-card","entity":"light.lamp","primary_info":"last-changed","secondary_info":"last-updated"}""")))
        fun lines() = all(v).filterIsInstance<TextView>().take(2)
        assertTrue(lines().all(TimestampText::isTicking))
        gone()
        assertFalse(lines().any(TimestampText::isTicking))
        shadowOf(Looper.getMainLooper()).idleFor(5, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf("light.lamp", "Entity not found"), lines().map { it.text.toString() })
        put("light.lamp", "on")
        assertEquals(listOf("5 minutes ago", "5 minutes ago"), lines().map { it.text.toString() })
        assertTrue(lines().all(TimestampText::isTicking))
    }

    @Test fun theBadgeIsOnTheUpperLeftOfAVerticalIconInHebrew() {
        for (dpi in listOf(160, 213, 240, 320, 420)) for (hebrew in listOf(false, true)) {
            RuntimeEnvironment.setQualifiers("w800dp-h600dp-${dpi}dpi")
            HaLocale.set(FrontendLocale(language = if (hebrew) "he" else "en"), notify = false)
            Robolectric.buildActivity(Activity::class.java).setup().use { a ->
                val dp = a.get().resources.displayMetrics.density
                for ((type, id) in listOf("climate" to "climate.den", "light" to "light.lamp")) {
                    put("climate.den", "heat", "hvac_action" to "heating")
                    put("light.lamp", "unavailable")
                    val config = card("""{"type":"custom:mushroom-$type-card","entity":"$id","layout":"vertical"}""")
                    val v = show(if (type == "climate") MushroomClimateCardView(ctx(a.get()), config) else TileCardView(ctx(a.get()), config), a.get())
                    // The badge's icon is the white one, the shape's the other.
                    val badge = all(v).filterIsInstance<MdiIconView>().first { it.tintColor == Color.WHITE && it.isShown }.parent as View
                    val want = v.width / 2f + if (hebrew) -(18 + 3) * dp else (18 + 3 - 16) * dp
                    assertEquals("$type at $dp, Hebrew $hebrew", want, left(badge, v).toFloat(), 1.5f)
                }
            }
        }
    }

    @Test fun aClosedCoverTakesTheThemesColor() {
        val themed = VitroCardContext(ctx().session, ctx().scope.copy(cardVars = mapOf("mush-rgb-state-cover-closed" to "1, 2, 3")))
        fun color(state: String) = mushroomIconColor("custom:mushroom-cover-card", JSONObject(), EntityState("cover.blind", state, emptyMap()), themed)
        assertEquals(Color.rgb(1, 2, 3), color("closed"))
        assertEquals(Color.rgb(1, 2, 3), color("closing"))
        assertNull("only unavailable is disabled", color("unavailable"))
    }

    @Test fun aChipGoesFromPictureToPictureToIcon() = withPictures {
        put("person.sam", "home", "entity_picture" to "/red.png")
        val v = show(MushroomChipsCardView(ctx(), card("""{"type":"custom:mushroom-chips-card","chips":[{"type":"entity","entity":"person.sam","use_entity_picture":true}]}""")))
        val chip = v.getChildAt(0) as ViewGroup
        fun pixel(): Int = Bitmap.createBitmap(chip.width, chip.height, Bitmap.Config.ARGB_8888).also { chip.draw(Canvas(it)) }.getPixel(19, chip.height / 2)
        awaitTrue { pixel() == Color.RED }
        val width = chip.width
        put("person.sam", "home", "entity_picture" to "/blue.png")
        assertFalse("the old one goes at once", pixel() == Color.RED)
        awaitTrue { pixel() == Color.BLUE }
        lay(v)
        assertEquals("its place stays", width, chip.width)
        put("person.sam", "home")
        lay(v)
        assertEquals(View.VISIBLE, one<MdiIconView>(chip).visibility)
        assertFalse(pixel() == Color.BLUE)
        // 9 + 18 (the icon) + 5.4 + the text + 9 for 3.6 + 28.8 + 9 + the text + 9.
        assertEquals("the icon's place, not the picture's", width - 9f, chip.width.toFloat(), 1.5f)
    }

    private fun awaitTrue(check: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000L
        while (!check() && System.nanoTime() < end) {
            Thread.sleep(10)
            idle()
        }
        assertTrue(check())
    }

    private fun withPictures(block: () -> Unit) {
        fun png(color: Int) = ByteArrayOutputStream().also {
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val files = mapOf("/red.png" to png(Color.RED), "/blue.png" to png(Color.BLUE))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = files.getValue(ex.requestURI.path)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
        try { block() } finally { server.stop(0) }
    }

    private companion object {
        const val NOW = 1_794_499_680_000L
    }
}
