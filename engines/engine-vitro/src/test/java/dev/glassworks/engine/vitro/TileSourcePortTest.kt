/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.HaSelectMenuBox
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CarrierParams
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.CSS_TEXT_FLAGS
import dev.glassworks.engine.vitro.ui.NO_OPTIONAL_LIGATURES
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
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
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * The arms of `hui-tile-card` (frontend 20261028.5) that the parity harness can't see because they act rather than
 * draw: its action defaults, the icon's label, the pulse and the timer's blink, and its grid options. The table they
 * come from is engines/engine-vitro/docs/source-audit/tile.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TileSourcePortTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<String>()
    private val moreInfo = mutableListOf<String>()

    /** The clock every card here reads (`VitroCardContext.now`). */
    private val nowMs = 1_800_000_000_000L

    private fun ctx(dark: Boolean = true) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, now = { nowMs },
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += "$domain.$service ${data?.optString("entity_id")}" },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))

    private fun put(id: String, state: String, attrs: Map<String, Any?> = emptyMap()) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.').replace('_', ' ')) + attrs,
            lastChanged = (nowMs - 3_600_000) / 1000.0, lastUpdated = (nowMs - 3_600_000) / 1000.0))

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The tile's icon box: the clickable parent of its glyph. */
    private fun icon(tile: View): View = all(tile).filterIsInstance<MdiIconView>().first().parent as View

    @Test
    fun aLongPressIsATapWithoutAHoldAction() {
        put("light.porch", "off")
        // getTileActionDefaults: no hold action, so the long press is the tap, as HA's action handler takes it.
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.porch", "tap_action": {"action": "toggle"}}"""))
        assertFalse(tile.isLongClickable)
        assertTrue(tile.isClickable)
        // The icon's own long press is its tap too (icon_hold_action is none).
        assertFalse(icon(tile).isLongClickable)
        // A configured hold action still runs.
        val held = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.porch", "hold_action": {"action": "more-info"}}"""))
        assertTrue(held.isLongClickable)
        held.performLongClick()
        assertEquals(listOf("light.porch"), moreInfo)
    }

    @Test
    fun aTileWithNoActionIsNotAButton() {
        put("sensor.rain", "4")
        // hasTileCardAction false: ha-tile-container gets no button role and its ripple is off.
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.rain", "tap_action": {"action": "none"}}"""))
        assertFalse(tile.isClickable)
        assertTrue(TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.rain"}""")).isClickable)
    }

    @Test
    fun theIconIsNamedForWhatItsToggleDoes() {
        put("light.porch", "off")
        put("button.hallway_chime", "2026-11-28T09:00:00+00:00")
        put("scene.movie_night", "2026-11-28T09:00:00+00:00")
        fun label(id: String) = icon(TileCardView(ctx(), card("""{"type": "tile", "entity": "$id", "name": "X"}"""))).contentDescription.toString()
        assertEquals("Toggle X", label("light.porch"))
        assertEquals("Press X", label("button.hallway_chime"))
        assertEquals("Activate X", label("scene.movie_night"))
    }

    @Test
    fun thePressedIconGrows() {
        put("light.porch", "off")
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.porch"}"""))
        val wrap = icon(tile)
        val frame = wrap.parent as View
        fun touch(action: Int) = wrap.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, action, 1f, 1f, 0))
        touch(android.view.MotionEvent.ACTION_DOWN)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(1.2f, frame.scaleX, 0.01f)
        touch(android.view.MotionEvent.ACTION_UP)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(400, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(1f, frame.scaleX, 0.01f)
    }

    @Test
    fun alarmsAndJammedLocksPulseOtherStatesDont() {
        fun pulsing(id: String, state: String): Boolean {
            put(id, state)
            return TileCardView(ctx(), card("""{"type": "tile", "entity": "$id"}""")).isPulsing
        }
        for (s in listOf("pending", "arming", "triggered")) assertTrue(s, pulsing("alarm_control_panel.house", s))
        assertFalse(pulsing("alarm_control_panel.house", "armed_away"))
        assertTrue(pulsing("lock.front_door", "jammed"))
        assertFalse(pulsing("lock.front_door", "unlocked"))
    }

    @Test
    fun timerJustFinishedIsHasRule() {
        fun s(state: String, transition: String? = null) =
            EntityState("timer.tea", state, if (transition == null) emptyMap() else mapOf("last_transition" to transition))
        assertTrue(TileCardView.timerJustFinished(s("active"), s("idle", "finished")))
        assertTrue(TileCardView.timerJustFinished(s("paused"), s("idle", "finished")))
        // Cancelled, already idle, or no state before: no blink.
        assertFalse(TileCardView.timerJustFinished(s("active"), s("idle", "cancelled")))
        assertFalse(TileCardView.timerJustFinished(s("idle"), s("idle", "finished")))
        assertFalse(TileCardView.timerJustFinished(null, s("idle", "finished")))
    }

    @Test
    fun gridOptionsAreClampedToTheTilesMinimums() {
        // getGridOptions: 6 columns minimum (3 vertical, 12 inline) and min_rows = rows.
        assertEquals(HaGridSize(6, 2), HaGridSize.of(card("""{"type": "tile", "entity": "light.porch",
            "features": [{"type": "light-brightness"}], "grid_options": {"columns": 3, "rows": 1}}""")))
        assertEquals(HaGridSize(3, 2), HaGridSize.of(card("""{"type": "tile", "entity": "light.porch", "vertical": true,
            "grid_options": {"columns": 3}}""")))
        assertEquals(HaGridSize(12, 2), HaGridSize.of(card("""{"type": "tile", "entity": "light.porch",
            "features_position": "inline", "features": [{"type": "toggle"}, {"type": "light-brightness"}],
            "grid_options": {"columns": 6}}""")))
        // computeCardFeatureRows: inline, the features after the first fill two columns.
        assertEquals(false to 2, HaGridSize.tileFeatureLayout(JSONObject("""{"features": [{}, {}]}""")))
        assertEquals(true to 1, HaGridSize.tileFeatureLayout(JSONObject("""{"features_position": "inline", "features": [{}, {}, {}]}""")))
        assertEquals(true to 2, HaGridSize.tileFeatureLayout(JSONObject("""{"features_position": "inline", "features": [{}, {}, {}, {}]}""")))
        assertEquals(false to 2, HaGridSize.tileFeatureLayout(JSONObject("""{"vertical": true, "features_position": "inline", "features": [{}, {}]}""")))
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** The tile on screen: attached to the activity's window, laid out at the S1's width. */
    private fun attach(tile: TileCardView): TileCardView {
        activity.setContentView(tile, ViewGroup.LayoutParams(600, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle(0)
        return tile
    }

    private fun stateText(tile: View): String =
        all(tile).filterIsInstance<android.widget.TextView>().map { it.text.toString() }.drop(1).first()

    @Test
    fun buttonsScenesAndInputButtonsShowTheirStateAsARelativeTime() {
        // HA's state-display: `hui-timestamp-display` relative, capitalized (T24).
        fun iso(agoMs: Long) = Instant.ofEpochMilli(nowMs - agoMs).toString()
        put("button.hallway_chime", iso(5 * 60_000))
        put("input_button.reset_filter", iso(3 * 86_400_000L))
        put("scene.movie_night", iso(2 * 3_600_000L))
        put("scene.reading_corner", "unknown")
        fun text(id: String) = stateText(TileCardView(ctx(), card("""{"type": "tile", "entity": "$id"}""")))
        assertEquals("5 minutes ago", text("button.hallway_chime"))
        assertEquals("3 days ago", text("input_button.reset_filter"))
        assertEquals("2 hours ago", text("scene.movie_night"))
        assertEquals("Unknown", text("scene.reading_corner"))
    }

    @Test
    fun thePulseFadesOutAndBackEachSecond() {
        // `pulse`: opacity 1 → 0 → 1 over 1 s, each half on CSS's ease.
        assertEquals(1f, TileCardView.pulseAlpha(0f), 0.001f)
        assertEquals(0f, TileCardView.pulseAlpha(0.5f), 0.001f)
        assertEquals(1f, TileCardView.pulseAlpha(0.9999f), 0.01f)
        // ease is fast in the middle: a quarter in, the icon is mostly gone.
        assertTrue(TileCardView.pulseAlpha(0.25f) < 0.25f)
    }

    @Test
    fun thePulseRunsOnlyWhileTheTileIsDrawn() {
        put("lock.front_door", "jammed")
        val tile = attach(TileCardView(ctx(), card("""{"type": "tile", "entity": "lock.front_door"}""")))
        val frame = icon(tile).parent as View
        assertTrue(tile.isPulseRunning)
        // Culled (outside the drawn band): it stops, whole; drawn again, it pulses again.
        tile.setCulled(true)
        assertFalse(tile.isPulseRunning)
        assertEquals(1f, frame.alpha, 0f)
        tile.setCulled(false)
        assertTrue(tile.isPulseRunning)
        // A hidden cached view (its root hidden): it stops too, and starts when shown.
        (tile.parent as View).visibility = View.GONE
        assertFalse(tile.isPulseRunning)
        (tile.parent as View).visibility = View.VISIBLE
        assertTrue(tile.isPulseRunning)
        // Unjammed: the pulse ends and the icon stays whole.
        put("lock.front_door", "locked")
        idle(0)
        assertFalse(tile.isPulsing)
        assertFalse(tile.isPulseRunning)
        assertEquals(1f, frame.alpha, 0f)
        // Detached: nothing runs.
        put("lock.front_door", "jammed")
        idle(0)
        assertTrue(tile.isPulseRunning)
        activity.setContentView(View(activity))
        assertFalse(tile.isPulseRunning)
    }

    @Test
    fun theTimerBlinksTheErrorColorTwice() {
        // Error from 125 to 375 ms of each 500 ms run, twice; nothing after the second run.
        val on = (0 until 1100 step 25).filter { TileCardView.timerBlinkShowsError(it.toFloat()) }
        assertEquals((125 until 375 step 25).toList() + (625 until 875 step 25).toList(), on)
    }

    @Test
    fun aStateChangeDuringTheBlinkKeepsTheErrorColor() {
        val errorRed = 0xFFDB4437.toInt()
        put("timer.tea", "active")
        val tile = attach(TileCardView(ctx(), card("""{"type": "tile", "entity": "timer.tea", "icon_tap_action": {"action": "toggle"}}""")))
        val glyph = all(tile).filterIsInstance<MdiIconView>().first()
        tile.paintTileIcon(errorRed)
        // The finish redraws the tile (its color fades to inactive): the blink keeps the icon until it ends.
        put("timer.tea", "idle", mapOf("last_transition" to "finished"))
        idle(200)
        assertEquals(errorRed, glyph.tintColor)
        tile.paintTileIcon(null)
        assertTrue(glyph.tintColor != errorRed)
    }

    @Test
    fun aTimerBlinksWhenItFinishesButNotWhenTheFinishIsSeenLate() {
        put("timer.tea", "active")
        val tile = attach(TileCardView(ctx(), card("""{"type": "tile", "entity": "timer.tea"}""")))
        // Finished now: the blink starts.
        store.putLocal(EntityState("timer.tea", "idle", mapOf("last_transition" to "finished"), lastChanged = nowMs / 1000.0))
        idle(0)
        assertEquals(1, tile.blinksStarted)
        // Active again, then finished a minute ago (the tile was culled and catches up now): HA blinked at the finish,
        // off screen, so nothing blinks now.
        put("timer.tea", "active")
        idle(0)
        store.putLocal(EntityState("timer.tea", "idle", mapOf("last_transition" to "finished"), lastChanged = (nowMs - 60_000) / 1000.0))
        idle(0)
        assertEquals(1, tile.blinksStarted)
        // Only a timer blinks (hui-tile-card's willUpdate checks the domain).
        put("input_boolean.tea", "on")
        val other = attach(TileCardView(ctx(), card("""{"type": "tile", "entity": "input_boolean.tea"}""")))
        store.putLocal(EntityState("input_boolean.tea", "idle", mapOf("last_transition" to "finished"), lastChanged = nowMs / 1000.0))
        idle(0)
        assertEquals(0, other.blinksStarted)
    }

    // tile-light and tile-light-off-light-theme, HA 20261125.1 at 1.5x. The off light has no dimmer.
    private fun lightTile(on: Boolean, width: Int): TileCardView {
        put("light.reading", if (on) "on" else "off", mapOf(
            "supported_color_modes" to listOf(if (on) "xy" else "onoff"),
            "brightness" to if (on) 13 else null, "rgb_color" to listOf(255, 152, 9),
        ))
        val c = ctx(dark = on).apply { cardLayout = "grid" }
        val config = card("""{"type":"tile","entity":"light.reading","name":"Reading","features":[{"type":"light-brightness"}]}""")
        return TileCardView(c, config).also { layoutTile(it, 180, width) }
    }

    @Test @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tileLabelsStartAtTheFractionalContentEdge() {
        for (on in listOf(true, false)) {
            val tile = lightTile(on, 1008)
            for (width in listOf(1008, 486, 747, 225)) {
                layoutTile(tile, 180, width)
                val lines = all(tile).filterIsInstance<android.widget.TextView>()
                assertEquals(2, lines.size)
                val starts = paintedStarts(tile, lines)
                // GeckoView's text range starts at 85 2/3 CSS px in the tile at x=30.
                assertEquals("width $width", listOf(83.5f, 83.5f), starts)
                assertTrue("keep the outline fast path", (lines.first().parent as View).matrix.isIdentity)
            }
        }
    }

    @Test @Config(qualifiers = "ldpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLabelsKeepTheFractionOfBothGapsAtThreeQuarterZoom() {
        val tile = lightTile(false, 184)
        val lines = listOf(tile.titleView, tile.stateView)
        // The foreground records the column's drawing offset. Each line also translates its own text.
        val origins = paintedStarts(tile, lines).zip(lines) { x, line ->
            x + (line as GeckoCutText).textOriginPx
        }
        // 1 px border, minus 0.75 px of margin, plus (10 + 36 + 10) CSS px to the text.
        assertEquals(listOf(42.25f, 42.25f), origins)
    }

    @Test @Config(qualifiers = "ldpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewTileAtThreeQuarterZoom() = hebrewStart(42.25f)

    @Test @Config(qualifiers = "208dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewTileAtOnePointThreeZoom() = hebrewStart(72.5f)

    // ha-tile-container: from the right, 1 device px of border and (-1 + 10 + 36 + 10) CSS px.
    private fun hebrewStart(inset: Float) {
        val saved = HaLocale.current
        try {
            HaLocale.set(saved.copy(language = "he"), notify = false)
            put("sensor.room", "דולק", mapOf("friendly_name" to "מאוורר"))
            val tile = TileCardView(ctx(), card("""{"type":"tile","entity":"sensor.room"}"""))
            val lines = listOf(tile.titleView, tile.stateView)
            // Also try a stack cell starting 0.375 px before its view and ending 0.125 px past it.
            for (fractional in listOf(false, true)) {
                if (fractional) tile.layoutParams = CarrierParams(421, 180).apply {
                    originFraction = -0.375f
                    exactWidthPx = 421.5f
                    widthKnown = true
                }
                layoutTile(tile, 180, 421)
                val right = if (fractional) 421.125f else 421f
                val starts = paintedStarts(tile, lines).zip(lines) { x, line ->
                    right - (x + line.width + rtlInkOffset(line as GeckoCutText))
                }
                assertEquals(listOf(inset, inset), starts)
            }
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    @Test @Config(qualifiers = "ldpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hebrewTileInACenteredSection() {
        val saved = HaLocale.current
        try {
            HaLocale.set(saved.copy(language = "he"), notify = false)
            put("switch.fan", "on", mapOf("friendly_name" to "מאוורר"))
            val grid = HaGridLayout(activity, 6, 18, 18, false)
            val tiles = listOf(4, 2, 3, 1).map { span ->
                val tile = TileCardView(ctx(), card("""{"type":"tile","entity":"switch.fan"}"""))
                val inner = HaGridLayout(activity, 12 * span, 6, 6, false)
                inner.addView(tile, HaGridLayout.LayoutParams(1, full = true))
                grid.addView(inner, HaGridLayout.LayoutParams(span))
                tile
            }
            val page = SectionsViewLayout(activity, 18, 18, 112.5f, grid, null, null).apply { columnCount = 6 }
            page.measure(View.MeasureSpec.makeMeasureSpec(1620, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            page.layout(0, 0, 1620, page.measuredHeight)
            val lines = tiles.map { it.titleView }
            val ends = paintedStarts(page, lines).zip(lines) { x, line ->
                x + line.width + rtlInkOffset(line as GeckoCutText)
            }
            // 765 px of tracks and gaps centered at 810. GeckoView's four right edges less 42.25 px.
            assertEquals(listOf(1150.25f, 628.25f, 1150.25f, 758.75f), ends)
        } finally {
            HaLocale.set(saved, notify = false)
        }
    }

    // Android puts half the tracking to the right of the first Hebrew glyph. Gecko puts it all to the left.
    private fun rtlInkOffset(line: GeckoCutText) = line.textOriginPx - line.letterSpacing * line.textSize / 2f

    private fun paintedStarts(root: View, lines: List<View>): List<Float> {
        val starts = mutableListOf<Float>()
        for (line in lines) {
            // Sample the software canvas at each label, including any parent drawing offset.
            line.foreground = object : ColorDrawable() {
                override fun draw(canvas: Canvas) {
                    val point = floatArrayOf(0f, 0f)
                    canvas.matrix.mapPoints(point)
                    starts.add(point[0])
                }
            }
        }
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        bitmap.recycle()
        return starts
    }

    @Test @Config(qualifiers = "208dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tileLabelsUseTheRightEdgeRemainderInRtl() {
        val app = activity.applicationInfo
        val flags = app.flags
        try {
            app.flags = flags or ApplicationInfo.FLAG_SUPPORTS_RTL
            val tile = lightTile(true, 421)
            tile.layoutDirection = View.LAYOUT_DIRECTION_RTL
            layoutTile(tile, 180, 421)
            val lines = all(tile).filterIsInstance<android.widget.TextView>()
            val starts = paintedStarts(lines.first().parent as View, lines)
            // 1.3x: the 1 px border minus 1.3 px of margin gives back 0.3 px on the right.
            // The 46.8 px icon takes 0.8 px more than its view, so the text moves 0.5 px left.
            assertEquals(2, starts.size)
            for (x in starts) assertEquals(-0.5f, x, 0.001f)
        } finally {
            app.flags = flags
        }
    }

    @Test @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tileBrightnessHandleSnapsBothEdgesWithoutMovingTheTrack() {
        for ((w, x) in listOf(1008 to 64, 486 to 43, 747 to 53, 225 to 32)) {
            val tile = lightTile(true, w)
            val slider = all(tile).filterIsInstance<HaHorizontalSliderView>().single()
            assertEquals(18, slider.left)
            assertEquals(100, slider.top)
            assertEquals(w - 35, slider.width)
            assertEquals(63, slider.height)
            val b = Bitmap.createBitmap(w, 180, Bitmap.Config.ARGB_8888)
            slider.draw(Canvas(b).apply { translate(slider.x, slider.y) })
            // The white ::after bar on the orange 5% fill. Sample clear of its rounded corners.
            val rows = (100..162).filter { Color.blue(b.getPixel(x + 2, it)) > 120 }
            assertEquals("height at $w", (115..146).toList(), rows)
            val columns = (x - 1..x + 6).filter { Color.blue(b.getPixel(it, 131)) == 255 }
            assertEquals("width at $w", (x..x + 5).toList(), columns)
            b.recycle()
        }
    }

    @Test @Config(qualifiers = "208dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tileBrightnessHandleIncludesTheFractionalFeatureInset() {
        val slider = all(lightTile(true, 195)).filterIsInstance<HaHorizontalSliderView>().single()
        // 1.3x: the 12 px inset is 15.6, offset by the container's -0.3. The CSS track
        // runs from 15.3 to 179.7. At 5%, its 5.2 px handle spans x=27.94..33.14.
        assertEquals(15, slider.left)
        assertEquals(165, slider.width)
        val b = Bitmap.createBitmap(195, slider.height, Bitmap.Config.ARGB_8888)
        slider.draw(Canvas(b).apply { translate(slider.x, 0f) })
        val columns = (26..35).filter { Color.blue(b.getPixel(it, b.height / 2)) == 255 }
        assertEquals((28..32).toList(), columns)
        val rows = (0 until b.height).filter { Color.blue(b.getPixel(30, it)) > 120 }
        // Down too: the tile's column ends at 180.3 px, so its 54.6 px track over a 15.6 px gap runs from 110.1 to 164.7, drawn from
        // 110 to 165. The handle in its middle half spans 123.75..151.05: 14 to 41 px down the track.
        assertEquals(55, slider.height)
        assertEquals((14..40).toList(), rows)
        b.recycle()
    }

    private fun layoutTile(tile: TileCardView, height: Int, width: Int = 360) {
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        tile.measure(exact(width), exact(height))
        tile.layout(0, 0, width, height)
    }

    @Test @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun verticalAndSingleLineTilesKeepTheirOwnLabelBoxes() {
        put("lock.front_door", "locked")
        fun labels(option: String, value: Any): List<android.widget.TextView> {
            val config = JSONObject().put("type", "tile").put("entity", "lock.front_door").put(option, value)
            val tile = TileCardView(ctx().apply { cardLayout = "grid" }, LovelaceParser.parseCard(config))
            layoutTile(tile, 192)
            return all(tile).filterIsInstance<android.widget.TextView>()
        }

        // The fixed vertical layout has a 32 dp title and a 2 dp gap.
        val (title, state) = labels("vertical", true)
        assertEquals(48, title.height)
        assertEquals(title.bottom + 3, state.top)

        val (empty, onlyState) = labels("name", "")
        assertEquals(View.GONE, empty.visibility)
        assertEquals(0, onlyState.top)
        assertEquals(onlyState.height, (onlyState.parent as View).height)

        val (onlyTitle, hidden) = labels("hide_state", true)
        assertEquals(View.GONE, hidden.visibility)
        assertEquals(onlyTitle.height, (onlyTitle.parent as View).height)
    }

    @Test @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aResizeLeavesTheLastStateBoxAloneWhenHiddenOrReplacedByAWarning() {
        fun checkResize(warning: Boolean) {
            val tile = TileCardView(ctx(), card("""{"type":"tile","entity":"lock.front_door"}"""))
            layoutTile(tile, 84)
            val state = all(tile).filterIsInstance<android.widget.TextView>()[1]
            assertTrue(state.height > 0)
            val top = state.top
            if (warning) {
                store.markSnapshot(setOf("lock.front_door"))
                idle(0)
                assertTrue(tile.missingWarning != null)
            } else {
                // Hide a previously measured label so it still has a text layout.
                state.visibility = View.GONE
            }
            layoutTile(tile, 192)
            assertEquals(top, state.top)
        }
        checkResize(false)
        checkResize(true)
    }

    @Test
    fun aHiddenStateKeepsItsEmptyLineInAFixedInfoHeight() {
        put("light.reading_lamp", "off")
        // A vertical tile in a sections grid (the fixed info height), with hide_state: HA keeps an empty secondary, so
        // the 32 px primary and its 2 px gap are centred in the 48 px block: the name's box starts 7 px down, not 8.
        val c = ctx().apply { cardLayout = "grid" }
        val tile = TileCardView(c, card("""{"type": "tile", "entity": "light.reading_lamp", "vertical": true, "hide_state": true}"""))
        tile.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
        tile.layout(0, 0, 300, 240)
        val texts = all(tile).filterIsInstance<android.widget.TextView>()
        val name = texts[0]
        val labels = name.parent as View
        val dp = activity.resources.displayMetrics.density
        assertEquals(48f * dp, labels.height.toFloat(), 1f)
        assertEquals(7f * dp, name.top.toFloat(), 1f)
        assertEquals(View.INVISIBLE, texts[1].visibility)
    }

    @Test
    fun anUnavailableTileKeepsItsIconShapeInTheUnavailableColor() {
        // ha-tile-icon draws `.container.background` whenever it's interactive (hasTileIconAction, from the config
        // alone) and shows no image: an unavailable fan keeps its round shape, in --state-unavailable-color at 20%.
        put("fan.bedroom_ceiling", "unavailable")
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "fan.bedroom_ceiling"}"""))
        val shape = icon(tile).background as android.graphics.drawable.GradientDrawable
        val glyph = all(tile).filterIsInstance<MdiIconView>().first()
        assertEquals(glyph.tintColor and 0xFFFFFF, shape.color!!.defaultColor and 0xFFFFFF)
        assertEquals(0x33, shape.color!!.defaultColor ushr 24)
        // An icon without an action (a sensor) has no shape, unavailable or not.
        put("sensor.hall", "unavailable")
        val bare = TileCardView(ctx(), card("""{"type": "tile", "entity": "sensor.hall"}"""))
        assertEquals(null, icon(bare).background)
    }

    @Test
    fun theTilesLinesKeepTheirFractionalLetterSpacing() {
        // ha-tile-info: 0.1 px on the 14 px name, 0.4 px on the 12 px state. Android 10's Minikin rounds letter spacing
        // to whole pixels unless the paint is linear, which moved the name's ellipsis a character later than HA's.
        put("light.hallway", "on")
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.hallway"}"""))
        val (name, state) = all(tile).filterIsInstance<android.widget.TextView>()
        assertEquals(0.1f / 14f, name.letterSpacing, 1e-6f)
        assertEquals(0.4f / 12f, state.letterSpacing, 1e-6f)
        for (t in listOf(name, state)) assertTrue(t.paintFlags and android.graphics.Paint.LINEAR_TEXT_FLAG != 0)
        // Spacing turns the optional ligatures off, as Gecko does (cssFontFeatures), only where the text has a pair its face
        // joins (fi, fl in Roboto): "Hallway" and "On" have none, so no features, and minikin keeps them cached.
        for (t in listOf(name, state)) assertEquals(null, t.fontFeatureSettings)
        name.text = "Office"
        assertEquals(NO_OPTIONAL_LIGATURES, name.fontFeatureSettings)
        // Back to `normal`: still linear, as all of Vitro's text is (CSS_TEXT_FLAGS), so it measures as a fresh view does.
        name.setCssLetterSpacing(0f)
        assertEquals(CSS_TEXT_FLAGS, name.paintFlags and CSS_TEXT_FLAGS)
        assertEquals(null, name.fontFeatureSettings)
        val paint = android.graphics.Paint().apply { setCssLetterSpacing(0.01f); setCssLetterSpacing(0f) }
        assertEquals(CSS_TEXT_FLAGS, paint.flags and CSS_TEXT_FLAGS)
        assertEquals(android.graphics.Paint.HINTING_OFF, paint.hinting)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSmallLetterSpacingStillDrawsNoLigature() {
        // hui-heading-card's title: 16 px with `letter-spacing: 0.1px`, 0.006 em. Gecko draws "Office" without Roboto's
        // "ffi" (43.45 px with HA's Roboto, where the ligature makes it 41.5 + 0.6); Minikin keeps the ligature under
        // 0.03 em, and the device run measured Vitro's heading 4.7% narrower than HA's.
        // Minikin past 0.03 em, as Gecko for any spacing: "Office" as its glyphs apart.
        val size = 48f
        val spacing = 0.1f / 16f
        fun paint(em: Float) = android.graphics.Paint().apply { textSize = size; setCssLetterSpacing(em) }
        val ligated = paint(0f).measureText("Office")
        val apart = paint(0f).apply { fontFeatureSettings = NO_OPTIONAL_LIGATURES }.measureText("Office")
        // The host's sans-serif must have the ligature for this to say anything (125 and 129 px on Robolectric's Roboto).
        org.junit.Assume.assumeTrue("the host font forms “ffi”", apart - ligated > 1f)
        // With the heading's spacing: the glyphs apart plus six spacings, where Minikin alone kept the ligature.
        assertEquals(apart + 6 * spacing * size, paint(spacing).measureText("Office"), 1f)
        // Without spacing the ligature stays, as it does in HA.
        assertEquals(ligated, paint(spacing).apply { setCssLetterSpacing(0f) }.measureText("Office"), 0.01f)
    }

    @Test
    fun everyTextIsSetAsABrowserSetsIt() {
        // GeckoView on the panel draws HA's text unhinted, scaled to the exact size and placed by subpixel. Android's
        // default (hinted, whole pixels) drew the S1's in-between sizes (13 px is 19.5 px there) up to 10% heavier.
        put("light.hallway", "on", mapOf("brightness" to 120, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness"))
        put("select.mode", "eco", mapOf("options" to listOf("eco", "comfort")))
        val cards = listOf(
            TileCardView(ctx(), card("""{"type": "tile", "entity": "light.hallway"}""")),
            TileCardView(ctx(), card("""{"type": "tile", "entity": "select.mode", "features": [{"type": "select-options"}]}""")),
            GlanceCardView(ctx(), card("""{"type": "glance", "title": "Rooms", "entities": ["light.hallway", "select.mode"]}""")),
            ButtonCardView(ctx(), card("""{"type": "button", "entity": "light.hallway", "show_state": true}""")),
        )
        for (c in cards) {
            val texts = all(c).filterIsInstance<android.widget.TextView>()
            assertTrue("${c.javaClass.simpleName} has text", texts.isNotEmpty())
            for (t in texts) {
                assertEquals("${c.javaClass.simpleName}: “${t.text}”", CSS_TEXT_FLAGS, t.paintFlags and CSS_TEXT_FLAGS)
                assertEquals("${c.javaClass.simpleName}: “${t.text}”", android.graphics.Paint.HINTING_OFF, t.paint.hinting)
            }
        }
    }

    @Test
    fun theSelectFeaturesFillDrawsOverItsValue() {
        // ha-control-select-menu's fill is `.select-anchor:before`, a positioned pseudo-element: HA paints it over the
        // value (225 reads 194 on the dark theme), so Vitro draws it after the value, not as the row's background.
        put("select.mode", "eco", mapOf("options" to listOf("eco", "comfort")))
        val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "select.mode", "features": [{"type": "select-options"}]}"""))
        val box = all(tile).filterIsInstance<HaSelectMenuBox>().single()
        assertEquals(null, box.background)
        val value = all(box).filterIsInstance<android.widget.TextView>().single()
        assertEquals(0.25f / 14f, value.letterSpacing, 1e-6f)
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun aTilesContainerSnapsWhereGeckoViewSnapsIt() {
        // ha-tile-container's `.container { margin: calc(-1 * var(--ha-card-border-width, 1px)) }` takes the variable
        // (1.5 px at density 1.5), but GeckoView floors the card's border to 1 px: the container runs from -0.5 to
        // 0.5 past the far edges and snaps half up, to 0 and one px past the card. In a 120 px tile with a feature, the
        // info row is 100 px tall, so the 54 px icon sits 23 px down (22.5 snapped), and the feature box at 100.
        put("cover.office_blind", "open", mapOf("supported_features" to 15, "current_position" to 100))
        val c = ctx().apply { cardLayout = "grid" }
        val tile = TileCardView(c, card("""{"type": "tile", "entity": "cover.office_blind", "features": [{"type": "cover-open-close"}]}"""))
        tile.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY))
        tile.layout(0, 0, 486, 180)
        val iconBox = icon(tile).parent as View
        val row = iconBox.parent as View
        val container = row.parent as ViewGroup
        assertEquals(listOf(0, 0, 487, 181), listOf(container.left, container.top, container.right, container.bottom))
        assertEquals(100, row.height)
        assertEquals(23, iconBox.top)
        assertEquals(100, container.getChildAt(1).top)
        // Without a feature the row is 85 px, and the icon keeps its 15 px (15.5 floored; GeckoView's 15.0).
        put("light.hallway", "on")
        val plain = TileCardView(c, card("""{"type": "tile", "entity": "light.hallway"}"""))
        plain.measure(View.MeasureSpec.makeMeasureSpec(486, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(84, View.MeasureSpec.EXACTLY))
        plain.layout(0, 0, 486, 84)
        assertEquals(15, (icon(plain).parent as View).top)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aNameWithNoRoomForALetterIsCutNotEllipsized() {
        // ha-tile-info's spans (`overflow: hidden; text-overflow: ellipsis`): where not even the first letter fits
        // before the ellipsis, GeckoView draws no lone "…" but the first letters, cut at the span's box (device parity
        // run: tile-grid-clamped's "R" and "50"). With room for a letter, the name keeps its ellipsis.
        put("light.reading_lamp", "on", mapOf("brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness"))
        fun name(width: Int): android.widget.TextView {
            val tile = TileCardView(ctx(), card("""{"type": "tile", "entity": "light.reading_lamp"}"""))
            activity.setContentView(tile, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
            // CutNameText sets its ellipsis in its layout pass, which asks for one more.
            idle(0)
            idle(0)
            return all(tile).filterIsInstance<android.widget.TextView>().first().also { assertEquals("reading lamp", it.text.toString()) }
        }
        val dp = activity.resources.displayMetrics.density
        // 72 px: 10 px of padding each side, the 36 px icon and its 10 px gap leave the name 6 px, under "r…".
        val narrow = name((72 * dp).toInt())
        assertEquals(null, narrow.ellipsize)
        val wide = name((300 * dp).toInt())
        assertEquals(android.text.TextUtils.TruncateAt.END, wide.ellipsize)
    }

    @Test
    fun aTileWithoutAnEntityIsSizedAsHasErrorCard() {
        // hui-error-card: 6 x 1, and a card size of 1, whatever the tile asked for.
        assertEquals(HaGridSize(6, 1), HaGridSize.of(card("""{"type": "tile", "vertical": true, "features": [{"type": "toggle"}]}""")))
        assertEquals(1.0, dev.glassworks.engine.vitro.model.HaCardSize.of(card("""{"type": "tile", "vertical": true}""")), 0.0)
        // The config's own grid_options still apply on top, as hui-card's do.
        assertEquals(HaGridSize(12, 1), HaGridSize.of(card("""{"type": "tile", "grid_options": {"columns": 12}}""")))
    }
}
