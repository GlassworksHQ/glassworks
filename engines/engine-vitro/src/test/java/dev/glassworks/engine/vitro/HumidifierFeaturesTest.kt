package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaControlSelect
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.HaStateColor
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The humidifier card's `features` (frontend 20261125.5, `hui-humidifier-card.ts` with `hui-card-features`, #3339). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w480dp-h1200dp-port-mdpi")
class HumidifierFeaturesTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    /** HA refuses the calls: the optimistic state goes back. */
    private var refuse = false
    private val ctx by lazy {
        testContext(activity, store, session = testSession(store,
            callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; done(!refuse) }))
    }
    private val host by lazy { FrameLayout(activity).also { activity.setContentView(it) } }

    private val bedroom = EntityState("humidifier.bedroom", "on", mapOf(
        "supported_features" to 1, "available_modes" to listOf("normal", "eco", "sleep"), "mode" to "eco", "action" to "humidifying",
        "min_humidity" to 30, "max_humidity" to 80, "humidity" to 45, "current_humidity" to 41, "device_class" to "humidifier",
    ))

    @Before fun setup() {
        dev.glassworks.engine.vitro.ui.MdiIcons.init(activity)
        HaDisplay.applyIcons(JSONObject("""{"resources": {"humidifier": {"_": {"state_attributes": {"mode": {"default": "mdi:circle-medium",
            "state": {"eco": "mdi:leaf", "normal": "mdi:water-percent", "sleep": "mdi:power-sleep"}}}}}}}"""), true, listOf("humidifier"))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.humidifier.entity_component._.state_attributes.action.state.humidifying", "Befeuchtet")), true, listOf("humidifier"))
        store.putLocal(bedroom)
    }

    @After fun restore() = HaDisplay.reset()

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun json(entity: String, features: Array<out String>) =
        """{"type": "humidifier", "entity": "$entity", "features": [${features.joinToString()}]}"""

    /** The card on screen, [height] CSS px tall (a sections cell) or as tall as it wants (a masonry column). */
    private fun card(vararg features: String, entity: String = "humidifier.bedroom", height: Int = ViewGroup.LayoutParams.WRAP_CONTENT): HumidifierCardView {
        val view = HumidifierCardView(ctx, LovelaceParser.parseCard(JSONObject(json(entity, features))))
        host.removeAllViews()
        host.addView(view, FrameLayout.LayoutParams(400, height))
        showWindow(activity.window.decorView)
        idle()
        return view
    }

    private inline fun <reified T : View> shown(v: View) = all(v).filterIsInstance<T>().filter { it.isShown }
    private fun icons(v: View) = shown<MdiIconView>(v).map { it.icon }
    private fun top(card: View, v: View): Int = generateSequence(v) { (it.parent as? View)?.takeIf { p -> p !== card } }.sumOf { it.top }

    private fun tapOption(select: HaControlSelect, i: Int) {
        (select.getChildAt(i)).performClick()
        idle()
    }

    private fun touch(v: View, x: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, v.height / 2f, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
        idle()
    }

    @Test
    fun theCardsFeaturesAreClaimedAndAnythingElseFallsBack() {
        fun reason(f: String) = WebFallback.cardReason(LovelaceParser.parseCard(JSONObject(json("humidifier.bedroom", arrayOf(f)))))
        // `humidifier-toggle` is what HA's card picker adds to every new humidifier card.
        assertNull(reason("""{"type": "humidifier-toggle"}"""))
        assertNull(reason("""{"type": "humidifier-modes", "style": "icons", "modes": ["eco"]}"""))
        assertNull(reason("""{"type": "target-humidity", "style": "buttons"}"""))
        assertNotNull(reason("""{"type": "toggle"}"""))
        assertNotNull(reason("""{"type": "custom:my-feature"}"""))
    }

    @Test
    fun theToggleIsOffAndOnInTheStatesColorAndTurnsTheHumidifierOnAndOff() {
        val select = shown<HaControlSelect>(card("""{"type": "humidifier-toggle"}""")).single()
        assertEquals(listOf("mdi:power", "mdi:water-percent"), icons(select))
        assertEquals(HaStateColor.of(ctx, bedroom), (select.getChildAt(1).background as GradientDrawable).color!!.defaultColor)
        assertNull(select.getChildAt(0).background)
        // On already: nothing sent.
        tapOption(select, 1)
        assertTrue(calls.isEmpty())
        tapOption(select, 0)
        assertEquals("""humidifier.turn_off {"entity_id":"humidifier.bedroom"}""", calls.single())
        assertNotNull(select.getChildAt(0).background)
        tapOption(select, 1)
        assertEquals("""humidifier.turn_on {"entity_id":"humidifier.bedroom"}""", calls.last())
        // Turned down by HA: back to on.
        refuse = true
        tapOption(select, 0)
        assertEquals("on", store["humidifier.bedroom"]?.state)
        assertNotNull(select.getChildAt(1).background)
        assertNull(select.getChildAt(0).background)
    }

    @Test
    fun theModesShowAsADropdownOrIconsAndSetTheMode() {
        val view = card("""{"type": "humidifier-modes"}""", """{"type": "humidifier-modes", "style": "icons", "modes": ["sleep", "normal", "baby"]}""")
        val menu = shown<HaSelectMenuBox>(view).single()
        assertEquals(listOf("mdi:leaf", "mdi:menu-down"), icons(menu))
        menu.performClick()
        idle()
        val rows = activity.shownDropdown().dropdownRows()
        assertEquals(listOf("mdi:water-percent", "mdi:leaf", "mdi:power-sleep"), rows.map { r -> all(r).filterIsInstance<MdiIconView>().single().icon })
        rows[2].performClick()
        idle()
        assertEquals("""humidifier.set_mode {"entity_id":"humidifier.bedroom","mode":"sleep"}""", calls.single())
        val select = shown<HaControlSelect>(view).single()
        assertEquals(listOf("mdi:power-sleep", "mdi:water-percent"), icons(select))
        tapOption(select, 1)
        assertEquals("""humidifier.set_mode {"entity_id":"humidifier.bedroom","mode":"normal"}""", calls.last())
        // A humidifier without MODES has neither.
        store.putLocal(bedroom.copy(attributes = bedroom.attributes + ("supported_features" to 0)))
        idle()
        assertTrue(shown<HaSelectMenuBox>(view).isEmpty() && shown<HaControlSelect>(view).isEmpty())
    }

    @Test
    fun theTargetHumidityIsSentThroughTheHumidifiersDomainWithinItsRange() {
        val view = card("""{"type": "target-humidity"}""", """{"type": "target-humidity", "style": "buttons"}""")
        val slider = shown<HaHorizontalSliderView>(view).single()
        touch(slider, slider.width - 1f)
        assertEquals("""humidifier.set_humidity {"entity_id":"humidifier.bedroom","humidity":80}""", calls.single())
        // At the top of the range + is off, − steps by 1.
        val plus = shown<View>(view).last { it.contentDescription == HaText.ui("ui.components.number-buttons.increment") }
        assertFalse(plus.isEnabled)
        shown<View>(view).last { it.contentDescription == HaText.ui("ui.components.number-buttons.decrement") }.performClick()
        idle()
        assertEquals("""humidifier.set_humidity {"entity_id":"humidifier.bedroom","humidity":79}""", calls.last())
        assertTrue(shown<TextView>(view).any { it.text.toString() == "79%" })
    }

    @Test
    fun anUnavailableHumidifierSendsNothingAndTheDialNamesTheActionInHasWords() {
        val view = card("""{"type": "humidifier-toggle"}""", """{"type": "humidifier-modes"}""", """{"type": "target-humidity"}""")
        assertTrue(shown<ThermostatDialView>(view).single().contentDescription.startsWith("Befeuchtet"))
        store.putLocal(bedroom.copy(state = "unavailable", attributes = bedroom.attributes - "humidity" - "mode" - "action"))
        idle()
        val select = shown<HaControlSelect>(view).single()
        assertTrue((0..1).none { select.getChildAt(it).isEnabled })
        (0..1).forEach { tapOption(select, it) }
        val menu = shown<HaSelectMenuBox>(view).single()
        assertFalse(menu.isEnabled)
        menu.performClick()
        touch(shown<HaHorizontalSliderView>(view).single(), 50f)
        assertTrue(calls.toString(), calls.isEmpty())
    }

    @Test
    fun aRightToLeftPagePutsThePercentBeforeTheTarget() {
        // `.value` is a flex row: the unit's box is on the number's left, where the text "45%" alone would keep it right.
        fun unitIsLeft(): Boolean {
            val v = shown<TextView>(card("""{"type": "target-humidity", "style": "buttons"}""")).single { "45" in it.text && "%" in it.text }
            val text = v.layout.text.toString()
            // The glyphs' own bounds: a caret position sits on the run's edge, not the character's.
            fun left(c: Char) = FloatArray(4).also { b -> text.indexOf(c).let { v.layout.fillCharacterBounds(it, it + 1, b, 0) } }[0]
            return left('%') < left('4')
        }
        assertFalse(unitIsLeft())
        val previous = HaLocale.current
        HaLocale.set(previous.copy(language = "he"), notify = false)
        try {
            assertTrue(unitIsLeft())
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    @Test
    fun anOffHumidifiersDialHandleIsInTheInactiveColor() {
        store.putLocal(bedroom.copy(state = "off", attributes = bedroom.attributes + ("action" to "off")))
        val dial = shown<ThermostatDialView>(card("""{"type": "humidifier-toggle"}""")).single()
        val bitmap = android.graphics.Bitmap.createBitmap(dial.width, dial.height, android.graphics.Bitmap.Config.ARGB_8888)
        dial.draw(android.graphics.Canvas(bitmap))
        val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        assertTrue(pixels.count { it == ctx.theme.stateInactiveColor } > 50)
    }

    @Test
    fun aCardThatLeavesAndComesBackFollowsItsEntityOnce() {
        val before = store.listenerCount("humidifier.bedroom")
        val view = card("""{"type": "humidifier-toggle"}""")
        val following = store.listenerCount("humidifier.bedroom")
        val lp = view.layoutParams
        repeat(2) {
            host.removeView(view)
            idle()
            assertEquals(before, store.listenerCount("humidifier.bedroom"))
            host.addView(view, lp)
            idle()
            assertEquals(following, store.listenerCount("humidifier.bedroom"))
        }
        tapOption(shown<HaControlSelect>(view).single(), 0)
        assertEquals(1, calls.size)
    }
}
