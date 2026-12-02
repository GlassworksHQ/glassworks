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
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Where the clock card's parts start across, against HA's page on the device run (46917921912, S1 frame, 1.5x): the
 * x of each text run in its dump, in device px from the card's left (#1347). `s-clock-border-true` and
 * `s-clock-clock_size-medium` failed ink at w150 only, where the parts' whole-px widths and Android's floored centering
 * moved them by more than a px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ClockGeckoLayoutTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val dp: Float get() = activity.resources.displayMetrics.density

    // The card writes the time in the device's zone: hold it at UTC, where the run's 10:08 is built.
    private val zone = java.util.TimeZone.getDefault()

    @Before
    fun utc() = java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))

    @After
    fun restore() = java.util.TimeZone.setDefault(zone)

    private fun clock(card: String, wCss: Int, hCss: Int): ClockCardView {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            haConfig = { JSONObject().put("time_zone", "UTC") },
        )
        val c = ClockCardView(ctx, LovelaceParser.parseCard(JSONObject(card)))
        val holder = FrameLayout(activity).apply { addView(c, FrameLayout.LayoutParams((wCss * dp).toInt(), (hCss * dp).toInt())) }
        activity.setContentView(holder)
        val tenOhEight = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"), java.util.Locale.US).apply {
            clear(); set(2026, java.util.Calendar.NOVEMBER, 12, 10, 8)
        }.time
        c.renderAt(tenOhEight)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        return c
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** Where [v] draws from across [root], device px: its layout and its translation, and each parent's, up to [root]. */
    private fun xIn(v: View, root: View): Float {
        var x = 0f
        var c: View = v
        while (c !== root) {
            x += c.left + c.translationX
            c = c.parent as View
        }
        return x
    }

    private fun startOf(c: ClockCardView, text: String): Float {
        val views = all(c).filterIsInstance<TextView>()
        val v = views.firstOrNull { it.text.toString() == text }
            ?: throw AssertionError("no \"$text\" in ${views.map { it.text.toString() }}")
        return xIn(v, c)
    }

    @Test
    fun aSmallClockInANarrowCellStartsItsPartsWhereGeckoViewDoes() {
        // w150, `border: true` (a 56 px row). HA's runs: "10" at 236.85, "08" at 274.48 and "AM" at 305.75 CSS px, the card
        // at 204: 49.28, 105.72 and 152.63 device px in. Vitro's were 48, 105 and 152: its parts 41, 10 and 24 px wide,
        // where GeckoView's are 40.9, 9.55 and 23.1, and the 1.55 px wider group centered by a floored half.
        val c = clock("""{"type": "clock", "border": true}""", 150, 56)
        assertEquals("10", 49.28f, startOf(c, "10"), 0.2f)
        assertEquals("08", 105.72f, startOf(c, "08"), 0.2f)
        assertEquals("AM", 152.63f, startOf(c, "AM"), 0.2f)
    }

    @Test
    fun aMediumClockWiderThanItsCellOverflowsBothEdgesAsGeckoViewDoes() {
        // w150, `clock_size: medium` (a 120 px row): the 48 px digits are wider than the card, centered with the
        // overflow on both sides. HA's runs: "10" at 548.75, "08" at 620.05 and "AM" at 680.62 CSS px, the card at 552:
        // -4.88, 102.08 and 192.93 device px in. Vitro's were -5, 103 and 194: the minutes a px right of HA's.
        val c = clock("""{"type": "clock", "clock_size": "medium"}""", 150, 120)
        assertEquals("10", -4.88f, startOf(c, "10"), 0.2f)
        assertEquals("08", 102.08f, startOf(c, "08"), 0.2f)
        assertEquals("AM", 192.93f, startOf(c, "AM"), 0.2f)
    }

    @Test
    fun aWideCellPutsTheClockOnHasRunsToo() {
        // w324 passed the gates 0.78 px left of HA's: "10" at 845.85 and "AM" at 914.75 CSS px, the card at 726
        // (179.78 and 283.13 device px in), where Vitro's were 179 and 283.
        val c = clock("""{"type": "clock", "border": true}""", 324, 56)
        assertEquals("10", 179.78f, startOf(c, "10"), 0.2f)
        assertEquals("AM", 283.13f, startOf(c, "AM"), 0.2f)
    }
}
