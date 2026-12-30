/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Custom cards with text sizes of their own don't follow the page's, and what follows it does by either variable (#5527). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h800dp-mdpi")
class OwnTextSizesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("light.hall", "on", mapOf("friendly_name" to "Hall")))
        putLocal(EntityState("sensor.power", "42", mapOf("friendly_name" to "Power", "unit_of_measurement" to "%")))
        putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C")))
    }

    private fun theme(vararg vars: Pair<String, String>) = ThemeResolver.resolve(
        ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(mapOf(*vars, "a" to "b"))))), dark = true, overrideTheme = "T",
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())

    /** Each text of the card and its size, as the dashboard builds it. */
    private fun sizes(config: String, vararg vars: Pair<String, String>): List<Pair<String, Float>> {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        val session = vv.useTestSession()
        val card = vv.buildCard(LovelaceParser.parseCard(JSONObject(config)), testContext(activity, store, theme = theme(*vars), session = session), false)
        activity.setContentView(card)
        ShadowLooper.idleMainLooper()
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return all(card).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.map { it.text.toString() to Math.round(it.textSize * 100) / 100f }
    }

    @Test fun aCardWithItsOwnSizesKeepsThem() {
        for (config in listOf(
            """{"type":"custom:bubble-card","card_type":"button","entity":"light.hall","name":"Hall","show_state":true}""",
            """{"type":"custom:bubble-card","card_type":"separator","name":"Lights","icon":"mdi:lamp"}""",
            """{"type":"custom:button-card","entity":"light.hall","name":"Hall","show_state":true}""",
            """{"type":"custom:mushroom-light-card","entity":"light.hall"}""",
            """{"type":"custom:mushroom-title-card","title":"Home","subtitle":"Sweet"}""",
            """{"type":"custom:clock-weather-card","entity":"weather.home"}""",
        )) {
            val own = sizes(config)
            assertTrue("$config has texts", own.isNotEmpty())
            assertEquals(config, own, sizes(config, "ha-font-size-m" to "20px"))
            assertEquals(config, own, sizes(config, "ha-font-size-scale" to "1.25"))
            val larger = sizes(config, "vitro-font-scale" to "1.5")
            assertEquals("Vitro's own multiplier: $config", own.map { it.first }, larger.map { it.first })
            for ((a, b) in own.zip(larger)) assertEquals("Vitro's own multiplier: $config", a.second * 1.5f, b.second, 0.05f)
        }
    }

    /** Its two lines are Home Assistant's `ha-tile-info`, not Mushroom's own. */
    @Test fun mushroomsTemplateCardFollowsThePage() {
        val config = """{"type":"custom:mushroom-template-card","entity":"light.hall","primary":"Hall","secondary":"Bright","icon":"mdi:lamp"}"""
        for ((vars, lines) in listOf(
            ("a" to "b") to listOf("Hall" to 14f, "Bright" to 12f),
            ("ha-font-size-m" to "20px") to listOf("Hall" to 20f, "Bright" to 12f),
            ("ha-font-size-scale" to "1.25") to listOf("Hall" to 17.5f, "Bright" to 15f),
        )) assertEquals("$vars", lines, sizes(config, vars))
        val page = theme("ha-font-size-m" to "20px")
        assertSame(page, page.sizedFor("custom:mushroom-template-card"))
    }

    /** A Bubble Card pop-up has other cards in it. */
    @Test fun aCardInsideOneFollowsThePageAgain() {
        for ((vars, scale) in listOf(("ha-font-size-m" to "20px") to 20f / 14f, ("ha-font-size-scale" to "1.25") to 1.25f)) {
            val page = theme(vars)
            val own = page.sizedFor("custom:bubble-card")
            assertEquals("$vars", 1f, own.fontScale, 0.001f)
            assertEquals("$vars", scale, own.sizedFor("tile").fontScale, 0.001f)
            assertSame("the page's own theme stays as it is", page, page.sizedFor("tile"))
            assertSame("one for all such cards", own, page.sizedFor("custom:mushroom-light-card"))
        }
        val plain = theme()
        assertSame("nothing set: no other theme", plain, plain.sizedFor("custom:bubble-card"))
    }

    @Test fun whatTakesThePagesSizeDoesByEitherVariable() {
        for ((vars, m) in listOf(("a" to "b") to 14f, ("ha-font-size-m" to "20px") to 20f, ("ha-font-size-scale" to "1.25") to 17.5f)) {
            val ctx = testContext(activity, store, theme = theme(vars))
            assertEquals("$vars", m, 14f * ctx.theme.fontScale, 0.01f)
            assertEquals("$vars: a corner in em", 2 * m, theme(vars, "ha-card-border-radius" to "2em").cardBorderRadiusDp, 0.05f)
            assertEquals("$vars: and in rem", 28f, theme(vars, "ha-card-border-radius" to "2rem").cardBorderRadiusDp, 0.05f)
        }
    }
}
