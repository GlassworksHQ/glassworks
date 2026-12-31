/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AdminCountCardView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.DateCardView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MmpArtView
import dev.glassworks.engine.vitro.cards.MmpProgressBar
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.StatisticsGraphCardView
import dev.glassworks.engine.vitro.cards.ToggleGroupCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The padding box of ha-card, its content box, and the padding owned by children (#4406). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1200dp-mdpi")
class CardModPaddingTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        putLocal(EntityState("sensor.room", "21", mapOf("unit_of_measurement" to "°C")))
        putLocal(EntityState("weather.home", "sunny", mapOf("temperature" to 21)))
        putLocal(EntityState("media_player.den", "playing", mapOf(
            "friendly_name" to "Den", "media_title" to "Song", "media_duration" to 240, "media_position" to 60,
            "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
        )))
    }

    private fun densities(check: VitroCardContext.() -> Unit) {
        val metrics = activity.resources.displayMetrics
        val original = metrics.density
        try {
            for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
                metrics.density = density
                val session = testSession(store, haUser = { JSONObject().put("is_admin", true) })
                testContext(activity, store, session = session).check()
            }
        } finally {
            metrics.density = original
        }
    }

    private fun config(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun CardSurface.pad(value: String = "4px 8px") = applyStyleCss("ha-card { padding: $value !important; }")
    private fun exact(px: Int) = MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY)
    private fun View.place(w: Int, h: Int? = null) {
        measure(exact(w), h?.let(::exact) ?: MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
        if (this is CardSurface) assertNull(failure)
    }

    private fun View.label(value: String) = ParityViews.all(this).filterIsInstance<TextView>().first { it.text.toString() == value }

    private fun CardSurface.checkOverlay(child: View) {
        val border = contentInsets
        assertEquals(border[0], child.left)
        assertEquals(width - border[2], child.right)
        assertEquals(height - border[3], child.bottom)
        if (paddingLeft > border[0]) assertFalse(clipToPadding)
    }

    private fun picture(json: String) = densities {
        val card = PictureCardView(this, config(json))
        val image = card.getChildAt(0)
        val bar = card.getChildAt(card.childCount - 1)
        for (padding in listOf("4px 8px", "2px 9px 11px 5px", "0")) {
            card.pad(padding)
            card.place(px(324f))
            assertEquals(card.paddingLeft, image.left)
            assertEquals(card.width - card.paddingRight, image.right)
            card.checkOverlay(bar)
        }
    }

    @Test fun pictureEntityFooter() = picture("""{"type":"picture-entity","entity":"light.desk"}""")
    @Test fun singleCaption() = picture("""{"type":"picture-entity","entity":"light.desk","show_state":false}""")
    @Test fun pictureGlanceBar() = picture("""{"type":"picture-glance","title":"Room","entities":["light.desk"]}""")

    @Test fun playerMovesButProgressSpansTheCard() = densities {
        val card = MiniMediaPlayerCardView(this, config("""{"type":"custom:mini-media-player","entity":"media_player.den"}"""))
        val width = px(498f)
        card.layoutParams = CarrierParams(width, -2).apply { exactWidthPx = width.toFloat() }
        card.place(width)
        val name = card.label("Den")
        val x = name.left
        val y = name.top
        val h = card.exactHeightPx
        card.pad("4px 10px 6px 8px")
        card.place(width)
        assertEquals(8f * dp, (name.left - x).toFloat(), 1f)
        assertEquals(4f * dp, (name.top - y).toFloat(), 1f)
        assertEquals(h + 10f * dp, card.exactHeightPx, 0.01f)
        assertEquals(card.exactHeightPx, card.height.toFloat(), 0.51f)
        val progress = ParityViews.all(card).filterIsInstance<MmpProgressBar>().single()
        assertEquals(View.VISIBLE, progress.visibility)
        card.checkOverlay(progress)
    }

    @Test fun fullCoverShadesOnlyThePlayer() = densities {
        val card = MiniMediaPlayerCardView(this, config("""{"type":"custom:mini-media-player","entity":"media_player.den"}"""))
        card.pad("4px 16px 6px 8px")
        val art = ParityViews.all(card).filterIsInstance<MmpArtView>().single()
        art.visibility = View.VISIBLE
        art.opacity = 1f
        art.bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        art.mode = "full-cover"
        art.setOverlay(Color.BLACK, "80%")
        card.place(px(498f))
        val bitmap = Bitmap.createBitmap(art.width, art.height, Bitmap.Config.ARGB_8888)
        art.draw(Canvas(bitmap))
        assertEquals(Color.BLACK, bitmap.getPixel(art.width / 2, art.height / 2))
        assertEquals(Color.WHITE, bitmap.getPixel(px(4f), art.height / 2))
        assertEquals(Color.WHITE, bitmap.getPixel(art.width - px(12f), art.height / 2))
    }

    @Test fun calendarReplacesOnlyTheOuterPadding() = densities {
        val card = CalendarCardView(this, config("""{"type":"calendar","title":"Agenda","entities":["calendar.home"]}"""))
        val column = card.getChildAt(0) as ViewGroup
        val days = column.getChildAt(column.childCount - 1)
        fun checkBox(side: Int) {
            card.place(px(498f), px(480f))
            val start = card.contentInsetPx + side
            assertEquals(start.toFloat(), ParityViews.offsetIn(card, days).first, 0f)
            assertEquals(card.width - 2 * start, days.width)
            assertEquals((start + px(8f)).toFloat(), ParityViews.offsetIn(card, card.label("Agenda")).first, 0f)
        }
        checkBox(px(8f))
        card.pad()
        checkBox(px(8f))
        card.checkOverlay(card.getChildAt(1))
        card.pad("0")
        checkBox(0)
        card.applyStyleCss("ha-card {}")
        checkBox(px(8f))
    }

    @Test fun dateWrapperKeepsItsOwnPadding() = densities {
        for (size in listOf("small", "medium", "large")) {
            val card = DateCardView(this, config("""{"type":"date","title":"Today","date_size":"$size"}"""))
            card.pad()
            card.place(px(150f))
            val title = card.label("Today")
            val x = card.paddingLeft + px(if (size == "small") 8f else 16f)
            val y = card.paddingTop + px(if (size == "small") 6f else 16f)
            assertEquals(card.width - 2 * x, title.width)
            assertEquals(y.toFloat(), ParityViews.offsetIn(card, title).second, 1f)
        }
    }

    private fun tileLike(type: String, kind: AdminCountCardView.Kind? = null) = densities {
        val config = config("""{"type":"$type","entities":["light.desk"]}""")
        val card = if (kind == null) ToggleGroupCardView(this, config) else AdminCountCardView(this, config, kind)
        val row = card.getChildAt(0) as ViewGroup
        val icon = row.getChildAt(0)
        card.place(px(324f), px(56f))
        val x = ParityViews.offsetIn(card, icon).first
        card.pad()
        card.place(px(324f), px(56f))
        assertEquals("$type at $dp", x + px(8f), ParityViews.offsetIn(card, icon).first, 0f)
        assertEquals(px(56f), row.height)
        assertEquals((row.top + (px(56f) - icon.height) / 2).toFloat(), ParityViews.offsetIn(card, icon).second, 1f)
    }

    @Test fun toggleGroup() = tileLike("toggle-group")
    @Test fun updates() = tileLike("updates", AdminCountCardView.Kind.UPDATES)
    @Test fun repairs() = tileLike("repairs", AdminCountCardView.Kind.REPAIRS)
    @Test fun discoveredDevices() = tileLike("discovered-devices", AdminCountCardView.Kind.DISCOVERED)

    @Test fun weatherReplacesTheCardsVerticalPaddingAndKeepsTheContentSides() = densities {
        val card = WeatherCardView(this, config("""{"type":"weather-forecast","entity":"weather.home","show_forecast":false}"""))
        val content = ParityViews.all(card).filterIsInstance<WeatherCardView.WeatherContent>().single()
        for (width in listOf(150f, 324f)) {
            card.pad()
            card.place(px(width))
            assertEquals((card.paddingLeft + px(16f)).toFloat() to card.paddingTop.toFloat(), ParityViews.offsetIn(card, content))
            assertEquals(content.height + card.paddingTop + card.paddingBottom, card.height)
            card.applyStyleCss("ha-card {}")
            card.place(px(width))
            assertEquals((card.contentInsetPx + px(16f)).toFloat(), ParityViews.offsetIn(card, content).second, 0f)
        }
    }

    @Test fun unstyledWeatherKeepsItsColumnAndLinesInAStackAndAShortSectionSlot() = densities {
        val config = config("""{"type":"weather-forecast","entity":"weather.home","show_forecast":false}""")
        val width = px(150f)
        // At this width the icon, 4 px gap and two 24 px lines stack inside the column's 16 px ends.
        val columnHeight = ExactOrigin.roundHalfUp(2 * 16.0 * dp + px(48f) + px(4f) + 2 * Math.round(24f * 1.2f * dp))
        val stackCard = WeatherCardView(this, config)
        val stack = ExactStackColumn(activity).apply {
            addView(stackCard, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        stack.place(width)
        val natural = columnHeight + 2 * stackCard.contentInsetPx
        assertEquals(natural, stack.height)
        val slot = WeatherCardView(withCardLayout("grid"), config)
        HaGridLayout(activity, 12, px(8f), px(8f), stretch = true).apply {
            addView(slot, HaGridLayout.LayoutParams(12, fixedHeight = px(120f), full = true))
        }.place(width)
        for ((card, height) in listOf(stackCard to natural, slot to px(120f))) {
            assertEquals(height, card.height)
            val border = card.contentInsetPx
            val top = border + (height - 2 * border - columnHeight) / 2
            assertEquals(top, card.getChildAt(0).top)
            val first = GeckoSnap.au((top + px(16f) + px(48f)).toFloat() + 4f * dp, dp)
            val line = GeckoSnap.au(24f * 1.2f * dp, dp)
            val texts = ParityViews.all(card).filterIsInstance<TextView>()
            for ((label, offset) in listOf("Sunny" to 0, "21" to line, "°C" to line + GeckoSnap.au(dp, dp))) {
                val text = texts.first { it.text.toString().trim() == label }
                val baseline = GeckoSnap.baselineInLine(text.paint, GeckoSnap.au(1.2f * text.textSize, dp), dp)
                assertEquals("$label at $dp", GeckoSnap.snap(first + offset + baseline, dp), GeckoSnap.topIn(text, card) + text.drawnBaseline)
            }
        }
    }

    @Test fun unavailableWeatherKeepsItsHundredPixelBox() = checkUnavailableWeather("2026.12.0", 100f)

    @Test fun januaryUnavailableWeatherFillsItsSlot() = checkUnavailableWeather("2027.1.0", 248f)

    private fun checkUnavailableWeather(version: String, boxHeight: Float) = densities {
        val unavailable = EntityStore().apply { putLocal(EntityState("weather.home", "unavailable", emptyMap())) }
        val session = testSession(unavailable, haConfig = { JSONObject().put("version", version) })
        val ctx = testContext(activity, unavailable, session = session)
        val card = WeatherCardView(ctx, config("""{"type":"weather-forecast","entity":"weather.home"}"""))
        card.pad("3px 6px 5px 7px")
        card.place(px(498f), px(248f))
        val message = card.getChildAt(1)
        assertEquals(card.paddingTop, message.top)
        assertEquals(px(boxHeight) - card.paddingBottom, message.bottom)
        assertEquals(card.width - card.paddingLeft - card.paddingRight, message.width)
    }

    @Test fun solarGraphUsesThePlotWidthAndLetsTheMessageCoverThePadding() = densities {
        val card = EnergyGraphCardView(this, config("""{"type":"energy-solar-graph"}"""), EnergyGraphCardView.Kind.SOLAR)
        card.pad()
        // At 1.33x Gecko uses 45 app units per device pixel, so the 200 CSS px minimum rounds to 267.
        val chartDp = 60f / GeckoSnap.perPx(dp)
        for (width in listOf(498f, 324f, 800f)) {
            card.place(px(width))
            val chart = ParityViews.all(card).filterIsInstance<ChartView>().single()
            val plot = card.width - card.paddingLeft - card.paddingRight - 32f * chartDp
            val expected = (plot / 2).coerceIn(200f * chartDp, 350f * chartDp)
            assertEquals("solar chart at $width CSS px and density $dp", expected, chart.height.toFloat(), 0.51f)
            card.checkOverlay(card.getChildAt(1))
        }
    }

    @Test fun historyGraph() = graph("history-graph")
    @Test fun statisticsGraph() = graph("statistics-graph")

    private fun graph(type: String) = withGraphWork {
        val before = graphWorkLeft()
        val point = JSONObject().put("s", "21").put("lu", (VitroClock.now() - 600_000L) / 1000.0)
        val data = JSONObject().put("sensor.room", JSONArray().put(point))
        val graphSession = testSession(store, subscribeWs = { msg, event, _ ->
            if (msg.optString("type") == "history/stream") event(JSONObject().put("states", data))
            val cancel: () -> Unit = {}
            cancel
        }, callWs = { msg, done ->
            // Blank axes are still a chart. The statistics card measures them after receiving the series.
            if (type == "statistics-graph" && msg.optString("type") == "recorder/statistics_during_period") {
                done(true, JSONObject().put("sensor.room", JSONArray()), null)
            } else done(false, null, null)
        })
        densities {
            val ctx = testContext(activity, store, session = graphSession)
            val config = config("""{"type":"$type","entities":["sensor.room"]}""")
            val card: CardSurface = if (type == "history-graph") HistoryGraphCardView(ctx, config) else StatisticsGraphCardView(ctx, config)
            val w = px(498f)
            val params = CarrierParams(w, -2).apply { exactWidthPx = w.toFloat() }
            card.pad()
            activity.setContentView(LinearLayout(activity).apply { addView(card, params) })
            for (padding in listOf("4px 8px", "4px 64px", "0")) {
                card.pad(padding)
                repeat(3) {
                    awaitGraphWork(before)
                    card.place(w)
                }
                val chart = ParityViews.all(card).filterIsInstance<ChartView>().single()
                val plot = (w - card.paddingLeft - card.paddingRight) / dp - 32f
                val expected = (plot / 2).coerceIn(200f, 350f)
                assertEquals("$type at $dp with $padding", expected, chart.heightCss, 1f)
                assertEquals(expected * dp, chart.height.toFloat(), 1.01f)
                val natural = card.height - chart.height + expected * dp
                assertEquals(natural, (card as ExactHeight).exactHeightPx, 0.01f)
            }
            activity.setContentView(View(activity))
        }
    }

    @Test fun sectionStacksOverflowByTheirVerticalPaddingAndBorderWithoutAMargin() = densities {
        val view = VitroView(activity, store, Color.BLACK)
        view.useTestSession()
        val h = px(120f)
        for (type in listOf("horizontal-stack", "vertical-stack", "grid")) {
            val raw = JSONObject("""{"type":"$type","cards":[{"type":"date"}],"card_mod":{
                "style":":host { padding: 4px 6px; border-top: 2px solid red; }"}}""")
            val stack = view.buildCard(LovelaceParser.parseCard(raw), this, false, layout = "grid")
            stack.place(px(324f), h)
            val box = ParityViews.all(stack).first { it.paddingLeft == px(6f) && it.paddingBottom == px(4f) }
            assertEquals(h, stack.height)
            assertEquals(type, h + 2 * px(4f) + CardSurface.borderPx(2f, dp), box.height)
        }
    }
}
