/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarToggleGroup
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * The calendar's header under the card's title (67.2 device px at 1.5x) and the warning (84.25): GeckoView keeps both
 * fractions and rounds once, where it draws each part, so the header starts at 67.2 or 151.45 px, not 67 or 151. The
 * tops are HA's own page's in Firefox at 1.5x (2026-12-21), the first card's of the device run's screen b016 among them:
 * the previous button's icon, Today, the view buttons and the month's name's first baseline, from the card's top.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarHeaderTopTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @Before
    fun icons() = MdiIcons.init(activity)

    private fun tops(width: Int, title: String?, fails: Boolean): List<Int> = headerOf(width, title, fails).first

    /** The header's tops as [tops] has them, and the previous button's icon's left. */
    private fun headerOf(width: Int, title: String?, fails: Boolean): Pair<List<Int>, Int> {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeWs = { _, onEvent, onError -> if (fails) onError(JSONObject().put("code", "home_assistant_error")) else onEvent(JSONObject().put("events", JSONArray())); {} },
            now = { Instant.parse("2026-11-12T16:08:00Z").toEpochMilli() },
        )
        val config = JSONObject().put("type", "calendar").put("entities", JSONArray().put("calendar.family"))
        title?.let { config.put("title", it) }
        val card = CalendarCardView(ctx, LovelaceParser.parseCard(config))
        activity.setContentView(card)
        repeat(2) {
            shadowOf(Looper.getMainLooper()).idle()
            card.measure(View.MeasureSpec.makeMeasureSpec(width * 3 / 2, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(756, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        }
        fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        fun top(v: View): Int = v.top + if (v.parent === card) 0 else top(v.parent as View)
        fun left(v: View): Int = v.left + if (v.parent === card) 0 else left(v.parent as View)
        val views = all(card)
        val icon = all(views.single { it.contentDescription == "Previous" }).filterIsInstance<MdiIconView>().single()
        val month = views.filterIsInstance<TextView>().single { it.text.toString() == "November 2026" }
        return listOf(
            top(icon),
            top(views.filterIsInstance<TextView>().single { it.text.toString() == "Today" }),
            top(views.filterIsInstance<CalendarToggleGroup>().single()),
            top(month) + month.baseline,
        ) to left(icon)
    }

    @Test
    fun theButtonsStartAtTheMonthsExactWidth() {
        // "November" is 165.35 px wide: HA's icon is 196.35 px from the card's left, drawn at 196.
        assertEquals(196, headerOf(150, "Calendar", fails = false).second)
    }

    @Test
    fun underTheTitleAndTheWarningTheHeaderKeepsTheirFractions() {
        for (width in listOf(672, 498, 324)) assertEquals("$width px", listOf(180, 244, 244, 211), tops(width, "Calendar", fails = true))
        assertEquals("150 px", listOf(178, 287, 343, 211), tops(150, "Calendar", fails = true))
    }

    @Test
    fun underTheTitleAlone() {
        // Today and the view buttons are at 159.65 px, the month's name's baseline at 126.4.
        for (width in listOf(672, 498, 324)) assertEquals("$width px", listOf(96, 160, 160, 126), tops(width, "Calendar", fails = false))
        assertEquals("150 px", listOf(94, 203, 258, 126), tops(150, "Calendar", fails = false))
    }

    @Test
    fun withNothingOverItTheHeaderStaysWhereItWas() {
        for (width in listOf(672, 498, 324)) assertEquals("$width px", listOf(29, 92, 92, 59), tops(width, null, fails = false))
        assertEquals("150 px", listOf(26, 136, 191, 59), tops(150, null, fails = false))
    }
}
