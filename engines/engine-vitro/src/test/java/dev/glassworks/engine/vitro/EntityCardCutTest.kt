/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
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
import org.robolectric.shadows.ShadowLooper.idleMainLooper

/**
 * Where the entity card cuts a value that doesn't fit: at the line's right end, or in a right-to-left page at its left end, as
 * HA's browser does ("\u2026" and the last digits; rtl-he-entity-monetary on the device run, 150 px).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class EntityCardCutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val previous = HaLocale.current

    @After fun restore() = HaLocale.set(previous, notify = false)

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The value's line as drawn, without direction marks, in a card [css] px wide. */
    private fun value(language: String, css: Int, state: String, vararg attributes: Pair<String, Any>): String {
        HaLocale.set(FrontendLocale(language = language), notify = false)
        val store = EntityStore()
        store.putLocal(EntityState("sensor.a", state, mapOf("friendly_name" to "A") + attributes))
        val card = EntityCardView(testContext(activity, store), LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.a"}""")))
        activity.setContentView(card, ViewGroup.LayoutParams(Math.round(css * 1.5f), ViewGroup.LayoutParams.WRAP_CONTENT))
        idleMainLooper()
        val v = all(card).filterIsInstance<TextView>().first { it.text.any(Char::isDigit) }
        val line = v.layout
        val hidden = line.getEllipsisStart(0).let { it until it + line.getEllipsisCount(0) }
        return line.text.filterIndexed { i, c -> i !in hidden || c == '\u2026' }.filter { it.isDigit() || it in ".,\u2026" }.toString()
    }

    private val money = arrayOf("device_class" to "monetary", "unit_of_measurement" to "ILS", "state_class" to "total")
    private val plain = arrayOf("unit_of_measurement" to "kWh", "state_class" to "total")

    @Test
    fun aValueThatDoesNotFitKeepsTheEndHomeAssistantKeeps() {
        for ((what, attributes) in listOf("money" to money, "a plain number" to plain)) {
            val whole = value("en", 400, "1234567.51", *attributes)
            assertEquals("$what, left to right, not cut", "1,234,567.51", whole)
            assertEquals("$what, right to left, not cut", "1,234,567.51", value("he", 400, "1234567.51", *attributes))
            val ltr = value("en", 150, "1234567.51", *attributes)
            assertTrue("$what, left to right: $ltr", ltr.endsWith("\u2026") && whole.startsWith(ltr.dropLast(1)) && ltr.length in 3 until whole.length)
            val rtl = value("he", 150, "1234567.51", *attributes).replace("\u2026", "")
            assertTrue("$what, right to left: $rtl", whole.endsWith(rtl) && rtl.length in 2 until whole.length)
        }
    }
}
