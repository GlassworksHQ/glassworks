/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomHumidifierCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * `custom:mushroom-humidifier-card` as Mushroom 5.3.0 draws it (`src/cards/humidifier-card/`): the state line, the tap
 * that toggles, the action badge and the target humidity slider.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomHumidifierCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private val moreInfo = ArrayList<String>()
    private val store = EntityStore()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    @Before fun icons() = MdiIcons.init(activity)

    private fun ctx() = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = theme,
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ ->
            val extra = data?.let { d -> d.keys().asSequence().filter { it != "entity_id" }.map { "$it=${d.get(it)}" }.joinToString(" ") }.orEmpty()
            calls += "$domain.$service ${data?.optString("entity_id")}${if (extra.isEmpty()) "" else " $extra"}"
        },
        navigate = {},
        openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun put(state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(
        "humidifier.bedroom", state,
        mapOf("friendly_name" to "Bedroom", "min_humidity" to 30, "max_humidity" to 80, "humidity" to 45) + attrs,
    ))

    private fun humidifier(extra: String = ""): MushroomHumidifierCardView = MushroomHumidifierCardView(
        ctx(),
        LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bedroom"$extra}""")),
    ).also { ShadowLooper.idleMainLooper() }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    private fun visible(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { visible(it) } ?: true)

    private fun View.texts(): List<String> = all().filterIsInstance<TextView>().filter { visible(it) }.map { it.text.toString() }

    /** Mushroom's badge: the shape's sibling with one icon, shown; null when none shows. */
    private fun MushroomHumidifierCardView.badge(): Pair<String, Int?>? {
        val holder = iconView.parent as ViewGroup
        val b = (0 until holder.childCount).map { holder.getChildAt(it) }.filterIsInstance<FrameLayout>()
            .singleOrNull { it !== iconView && visible(it) } ?: return null
        val icon = (b.getChildAt(0) as MdiIconView).icon
        return icon to (b.background as? GradientDrawable)?.color?.defaultColor
    }

    private fun MushroomHumidifierCardView.slider(): HaHorizontalSliderView? =
        all().filterIsInstance<HaHorizontalSliderView>().singleOrNull { visible(it) }

    private fun drop(v: View, fraction: Float) {
        v.layout(0, 0, 400, 42)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val t = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(t, t, action, fraction * 400f, 21f, 0)
            v.dispatchTouchEvent(e)
            e.recycle()
        }
        ShadowLooper.idleMainLooper()
    }

    @Test fun theHumidifierCardDrawsNativelyWithItsControlOptions() {
        fun tier(json: String) = CardRouter.tier(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bedroom"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bedroom",
            "show_target_humidity_control": true, "collapsible_controls": true, "layout": "vertical", "hide_state": true}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type": "custom:mushroom-humidifier-card", "entity": "humidifier.bedroom", "not_an_option": 1}"""))
    }

    @Test fun theStateLineIsTheStateAndTheCurrentHumidity() {
        put("on", "current_humidity" to 41)
        assertTrue(humidifier().texts().toString(), "On ⸱ 41%" in humidifier().texts())
        // `current_humidity !== null`: a null attribute adds nothing.
        put("off", "current_humidity" to null)
        assertTrue(humidifier().texts().toString(), "Off" in humidifier().texts())
        // A missing attribute isn't null: formatEntityAttributeValue writes HA's "Unknown".
        put("on")
        assertTrue(humidifier().texts().toString(), "On ⸱ Unknown" in humidifier().texts())
    }

    @Test fun aTapTogglesUnlessTheConfigSaysOtherwise() {
        put("on", "current_humidity" to 41)
        humidifier().performClick()
        assertEquals(listOf("humidifier.turn_off humidifier.bedroom"), calls)
        // No toggle on the icon of its own: the icon is part of the state item, whose tap is the card's.
        humidifier(""", "tap_action": {"action": "more-info"}""").performClick()
        assertEquals(listOf("humidifier.turn_off humidifier.bedroom"), calls)
        assertEquals(listOf("humidifier.bedroom"), moreInfo)
    }

    @Test fun theBadgeShowsTheAction() {
        put("on", "action" to "humidifying")
        assertEquals("mdi:water-percent" to Color.rgb(146, 107, 199), humidifier().badge())
        put("on", "action" to "drying")
        assertEquals("mdi:water-percent" to Color.rgb(146, 107, 199), humidifier().badge())
        // `idle`: a clock on --rgb-disabled (111, 111, 111 in the dark theme).
        put("on", "action" to "idle")
        assertEquals("mdi:clock-outline" to Color.rgb(111, 111, 111), humidifier().badge())
        put("off", "action" to "off")
        assertNull(humidifier().badge())
        put("on")
        assertNull(humidifier().badge())
    }

    @Test fun theIconIsPurpleWhileOnAndDisabledWhileOff() {
        put("on")
        assertEquals(Color.rgb(146, 107, 199), (humidifier().iconView.all().filterIsInstance<MdiIconView>().first()).tintColor)
        put("off")
        assertEquals(Color.rgb(111, 111, 111), (humidifier().iconView.all().filterIsInstance<MdiIconView>().first()).tintColor)
    }

    @Test fun theSliderSetsTheTargetHumidityWithinTheEntityRange() {
        put("on", "current_humidity" to 41)
        assertNull("no control without show_target_humidity_control", humidifier().slider())
        val card = humidifier(""", "show_target_humidity_control": true""")
        val s = card.slider()!!
        // 30..80 in steps of 1: half way is 55.
        drop(s, 0.5f)
        assertEquals(listOf("humidifier.set_humidity humidifier.bedroom humidity=55"), calls)
    }

    @Test fun collapsibleControlsHideTheSliderWhileOff() {
        put("off")
        assertNull(humidifier(""", "show_target_humidity_control": true, "collapsible_controls": true""").slider())
        // Without collapsible_controls an off humidifier keeps its (inactive) slider.
        assertTrue(humidifier(""", "show_target_humidity_control": true""").slider() != null)
        put("on")
        assertTrue(humidifier(""", "show_target_humidity_control": true, "collapsible_controls": true""").slider() != null)
    }
}
