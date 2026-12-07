/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * HA's `home-summary` card drawn natively: the summary's label over what it says of the home, kept up as states and
 * HA's registries change, the alerts summary washed in red, and HA's grid size (`getGridOptions`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h600dp-land-mdpi")
class HomeSummaryCardTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() = HaDisplay.reset()

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))

    private fun render(vararg cards: JSONObject): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.useTestSession(fetchHistory = { _, _, done -> done(emptyMap()) })
        val section = JSONObject().put("type", "grid").put("cards", JSONArray().also { a -> cards.forEach(a::put) })
        val view = JSONObject().put("type", "sections").put("sections", JSONArray().put(section))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", JSONArray().put(view))), null)
        activity.setContentView(vv)
        draw(vv)
        return vv
    }

    private fun draw(v: View) {
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 800, 600)
        val bmp = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun cards(vv: VitroView) = all(vv).filterIsInstance<HomeSummaryCardView>()
    private fun lines(card: View) = all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    private fun summary(kind: String) = JSONObject().put("type", "home-summary").put("summary", kind)

    @Test fun theLightsSummarySaysHowManyAreOnAndFollowsThem() {
        put("light.kitchen", "on"); put("light.hall", "off")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        assertEquals(listOf("Lights", "1 on"), lines(card))
        put("light.kitchen", "off")
        draw(vv)
        assertEquals(listOf("Lights", "All off"), lines(card))
        put("light.hall", "on"); put("light.kitchen", "on")
        draw(vv)
        assertEquals(listOf("Lights", "2 on"), lines(card))
    }

    @Test fun theRegistriesArrivingChangeWhatIsCounted() {
        // HA's registries land after the states: a light hidden in HA no longer counts once they're in.
        put("light.kitchen", "on"); put("light.spot", "on")
        val vv = render(summary("light"))
        val card = cards(vv).single()
        assertEquals(listOf("Lights", "2 on"), lines(card))
        HaDisplay.applyRegistry(JSONObject().put("entity_categories", JSONObject().put("0", "config").put("1", "diagnostic"))
            .put("entities", JSONArray().put(JSONObject().put("ei", "light.spot").put("hb", true))))
        store.renotifyAll()
        draw(vv)
        assertEquals(listOf("Lights", "1 on"), lines(card))
    }

    @Test fun aSummaryWithNothingToSayDrawsItsLabelAlone() {
        val vv = render(summary("climate"))
        assertEquals("no area has a temperature sensor", listOf("Climate"), lines(cards(vv).single()))
    }

    @Test fun theAlertsSummaryIsWashedInRedAndCountsActiveAlerts() {
        put("binary_sensor.smoke", "on", "device_class" to "smoke")
        val vv = render(summary("alerts").put("alert_entities", JSONArray().put(JSONObject().put("entity", "binary_sensor.smoke"))))
        val card = cards(vv).single()
        assertEquals(listOf("Alerts", "1 active alert"), lines(card))
        val wash = card.getChildAt(0)
        assertEquals("`--ha-alert-pulse-opacity`", 0.3f, wash.alpha, 0f)
        assertTrue(wash.width > 0 && wash.height > 0)
    }

    @Test fun aSummaryWithoutAnActionIsNoButtonAndOneWithOneIs() {
        val vv = render(summary("persons"), summary("media_players").put("tap_action", JSONObject().put("action", "navigate").put("navigation_path", "media-players")))
        val (persons, media) = cards(vv)
        assertFalse(persons.isClickable)
        assertTrue(media.isClickable)
    }

    @Test fun itTakesHaGridSize() {
        val defaults = CardSpecs["home-summary"]!!.gridDefaults!!
        fun size(raw: JSONObject) = defaults.invoke(dev.glassworks.engine.vitro.ui.HaGridSize.GridProbe(LovelaceParser.parseCard(raw), null))
        assertEquals("6 columns", 6, size(summary("light")).columns)
        assertEquals("a row", 1, size(summary("light")).rows)
        assertEquals("two rows vertical", 2, size(summary("light").put("vertical", true)).rows)
    }
}
