/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.FakeHaServer
import dev.glassworks.engine.vitro.cards.ChartScene
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.useTestSession
import kotlin.math.abs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroDumpTest {
    @Test
    @Config(sdk = [29, 34], qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fallbackBoxesContainTheDrawnDotsAndVowels() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val store = EntityStore()
            val names = mapOf("script.daily" to "يومي", "sensor.lamp" to "ไฟห้องครัว")
            names.forEach { (id, name) ->
                store.putLocal(EntityState(id, "off", mapOf("friendly_name" to name)))
            }
            val view = VitroView(activity.get(), store, 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[
                {"type":"entities","entities":["script.daily","sensor.lamp"]}
            ]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
            view.layout(0, 0, 600, 480)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            val texts = VitroDump.dump(view, 1.5f).getJSONArray("texts")
            val missed = names.values.associateWith { name ->
                val run = (0 until texts.length()).map { texts.getJSONObject(it) }.single { it.getString("visible") == name }
                val box = run.getJSONObject("box")
                val x = box.getInt("x") - at[0]
                val top = box.getInt("y") - at[1]
                val bottom = top + box.getInt("h")
                // Both rows have clear space around the label. Read the screen independently of the reported box.
                val bg = Color.red(bitmap.getPixel(x, top - 8))
                val ink = (top - 8 until bottom + 8).filter { y ->
                    (x until x + box.getInt("w")).any { abs(Color.red(bitmap.getPixel(it, y)) - bg) > 32 }
                }
                assertTrue("no ink for $name", ink.isNotEmpty())
                ink.filter { it !in top until bottom }
            }
            assertTrue("ink rows outside the dump: $missed", missed.values.all { it.isEmpty() })
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun captureReadsTheExistingStatisticsSceneWithoutAssumingTheTickMargin() = captureReadsTheStatisticsScene()

    /**
     * #2980: the font loader's count ([WebFonts.pending]) is one for the whole test JVM, and an earlier test can leave it
     * up: work whose result was posted to that test's main looper never comes back (FontViewsTest). This test's own
     * `fontsReady` reads don't depend on it, and the count is left as the earlier test left it.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fontWorkLeftByAnEarlierTestDoesntChangeWhatThisOneReads() {
        // Whatever this JVM's earlier tests left, plus one more as a leaking test leaves it.
        val left = WebFonts.pending.incrementAndGet()
        try {
            captureReadsTheStatisticsScene()
            assertEquals("the earlier tests' count is left as it was", left, WebFonts.pending.get())
        } finally {
            WebFonts.pending.decrementAndGet()
        }
    }

    private fun captureReadsTheStatisticsScene() {
        // Its fontsReady reads count only this test's font work: a count another test left up is set aside meanwhile.
        val leftover = WebFonts.pending.getAndSet(0)
        try {
            readStatisticsScene()
        } finally {
            WebFonts.pending.addAndGet(leftover)
        }
    }

    private fun readStatisticsScene() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"sections","sections":[{"type":"grid","cards":[
                {"type":"statistics-graph","entities":["sensor.temperature"]}
            ]}]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            ShadowLooper.idleMainLooper()
            view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 720)
            val chart = VitroDump.all(view).filterIsInstance<ChartView>().single()
            var builds = 0
            chart.setScene {
                builds++
                ChartScene().apply {
                    val grid = Path().apply { moveTo(25.5f, 60f); lineTo(205f, 60f) }
                    stroke(ChartScene.Stroke(grid, 0, 1f, null))
                    text(ChartScene.Text("first", 17.5f, 60f, Paint.Align.RIGHT, 0, false))
                    text(ChartScene.Text("unit", 25.5f, 10f, Paint.Align.LEFT, 0, false))
                    text(ChartScene.Text("second", 25.5f, 30f, Paint.Align.RIGHT, 0, false))
                }
            }
            fun sample(capture: Boolean = true) = VitroDump.dump(view, 1f, captureStatistics = capture).getJSONArray("charts").getJSONObject(0)
            assertFalse(sample(capture = false).has("axis"))
            val entry = sample()
            assertEquals(0, entry.getInt("section"))
            assertEquals(chart.width, entry.getInt("w"))
            val axis = entry.getJSONObject("axis")
            assertEquals(25.5, axis.getDouble("gridLeftCss"), 0.001)
            assertEquals("[17.5,25.5]", axis.getJSONArray("tickXCss").toString())
            assertTrue(axis.getBoolean("fontsReady"))
            WebFonts.pending.incrementAndGet()
            try {
                assertFalse(sample().getJSONObject("axis").getBoolean("fontsReady"))
            } finally {
                WebFonts.pending.decrementAndGet()
            }
            assertEquals(1, builds)
            chart.setScene {
                ChartScene().apply {
                    val axisOnly = Path().apply { moveTo(1.5f, 15f); lineTo(1.5f, 200f) }
                    stroke(ChartScene.Stroke(axisOnly, 0, 1f, null))
                }
            }
            assertTrue(sample().getJSONObject("axis").isNull("gridLeftCss"))
        }
    }

    @Test
    fun connectingDoesNotSatisfyTheSlotCountBeforeTheDashboardArrives() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), EntityStore(), 0xFF000000.toInt())
            view.useTestSession(accessToken = { FakeHaServer.TOKEN })
            activity.get().setContentView(view)
            fun dump(): JSONObject {
                ShadowLooper.idleMainLooper()
                view.measure(MeasureSpec.makeMeasureSpec(960, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(480, MeasureSpec.EXACTLY))
                view.layout(0, 0, 960, 480)
                return VitroDump.dump(view, view.resources.displayMetrics.density)
            }

            // Both #2047 captures counted the loading screen as four panels before the two stacks routed to HA.
            view.showStatus("Connecting to Home Assistant…")
            val connecting = dump()
            assertTrue(connecting.getBoolean("native"))
            val count = connecting.getJSONArray("slots").length()
            assertFalse(ScreenReadiness.ready(count, expect = 2, waitedMs = 9_000, loaded = false, otherSlots = 2))
            assertEquals(0, count)
            assertEquals(0, connecting.getJSONArray("texts").length())

            view.hideStatus()
            view.holdFirstBuildForStatesMs = 0
            val dashboard = """{"views":[{"type":"panel","cards":[{"type":"markdown","content":"Hello"}]}]}"""
            view.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
            val cards = dump().getJSONArray("slots").length()
            assertEquals(1, cards)
            assertTrue(ScreenReadiness.ready(cards, expect = 1, waitedMs = 500, loaded = true, otherSlots = 1))
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun rtlEllipsizedLineBoxIncludesLeftSideEllipsis() {
        val prev = dev.glassworks.engine.vitro.data.HaLocale.current
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
                val host = android.widget.FrameLayout(activity.get())
                val tv = dev.glassworks.engine.vitro.ui.GeckoCutText(activity.get()).apply {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14f)
                    setTextColor(0xFFE1E1E1.toInt())
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    // Without pageParagraph, GeckoCutText hands RTL text to Android's own END ellipsis (like dateView on device).
                    text = "12 בנובמבר 2026"
                }
                host.addView(tv, android.widget.FrameLayout.LayoutParams(72, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
                activity.get().setContentView(host)
                host.measure(MeasureSpec.makeMeasureSpec(72, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(100, MeasureSpec.EXACTLY))
                host.layout(0, 0, 72, 100)
                val layout = tv.layout
                val es = layout.getLineStart(0) + layout.getEllipsisStart(0)
                assertTrue("Hebrew date is ellipsized in 72 px", layout.getEllipsisCount(0) > 0)
                assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(0))
                val caret = tv.compoundPaddingLeft + layout.getPrimaryHorizontal(es)
                val ew = tv.paint.measureText("…")
                val texts = org.json.JSONArray()
                VitroDump.appendTextsAndDescribed(host, 0, 1.5f, texts, org.json.JSONArray())
                val run = texts.getJSONObject(0)
                assertTrue("dump reports ellipsized ($run)", run.getBoolean("ellipsized"))
                val box = run.getJSONObject("box")
                assertTrue("RTL ellipsis widens box left of caret (box.x=${box.getInt("x")}, caret=$caret, ew=$ew)", box.getInt("x") <= (caret - ew + 1f).toInt())
                assertTrue("RTL ellipsis box does not overshoot right past caret (box.r=${box.getInt("x") + box.getInt("w")}, caret=$caret)", box.getInt("x") + box.getInt("w") >= caret.toInt())
            }
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(prev, notify = false)
        }
    }
}
