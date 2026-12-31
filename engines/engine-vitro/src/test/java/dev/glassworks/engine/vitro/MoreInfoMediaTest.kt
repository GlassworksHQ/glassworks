/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MediaCover
import dev.glassworks.engine.vitro.cards.GroupSpeakersDialog
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The sheet's media player against more-info-media_player and data/media-player, frontend 20261125.1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoMediaTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = mutableListOf<Pair<String, JSONObject>>()
    private val web = mutableListOf<String>()
    private var now = 1800000000000L
    private var version = "2026.12.0"
    private lateinit var sheet: MoreInfoSheet

    private fun context(dark: Boolean = true) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, now = { now }, haConfig = { JSONObject().put("version", version) },
        callService = { domain, action, data, _ -> calls += "$domain.$action" to checkNotNull(data) },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun show(state: String, features: Int, vararg attrs: Pair<String, Any>) {
        store.putLocal(EntityState(ID, state, mapOf("supported_features" to features) + attrs))
        if (!::sheet.isInitialized) {
            sheet = MoreInfoSheet(context()) {}
            sheet.inFrontend = { id, view, reason -> web += "$id/$view/$reason" }
            activity.setContentView(sheet)
            sheet.show(ID)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun visible(v: View = sheet): List<View> = if (!v.isShown) emptyList() else
        listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { visible(v.getChildAt(it)) } else emptyList()
    private fun labels() = visible().mapNotNull { it.contentDescription?.toString() }
    private fun texts() = visible().filterIsInstance<TextView>().map { it.text.toString() }
    private fun button(label: String): View {
        assertTrue("$label in ${labels()}", label in labels())
        return visible().single { it.contentDescription == label }
    }
    private fun last(action: String): JSONObject {
        assertEquals("media_player.$action", calls.last().first)
        return calls.last().second.also { assertEquals(ID, it.getString("entity_id")) }
    }
    private fun click(label: String, action: String): JSONObject {
        val before = calls.size
        button(label).performClick()
        assertEquals(before + 1, calls.size)
        return last(action)
    }

    @Test fun urlTitlesDecodeEscapesWithoutLosingLiteralPlusSigns() {
        show("playing", 0, "media_title" to "https://homeassistant.local/music/A+B%20%2B%20C.mp3")
        assertTrue(texts().toString(), "A+B + C.mp3" in texts())
    }

    @Test fun assumedStateMovesStopEvenWithIdenticalActions() {
        version = "2026.11.0"
        show("playing", 1 or 4096)
        assertFalse("Stop" in labels())
        show("playing", 1 or 4096, "assumed_state" to true)
        click("Stop", "media_stop")
        show("playing", 1 or 4096)
        assertFalse("Stop" in labels())
    }

    @Test fun pausingDuringVolumeDragDoesNotDetachTheSlider() {
        val features = 1 or 4 or 16384
        show("playing", features, "volume_level" to .4)
        val bar = visible().filterIsInstance<SeekBar>().single()
        bar.layout(0, 0, 300, 40)
        var detached = false
        bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) { detached = true }
        })
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(0, 10, action, x, 20f, 0)
            bar.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 120f)
        touch(MotionEvent.ACTION_MOVE, 210f)
        show("paused", features, "volume_level" to .4)
        assertFalse(detached)
        // The thumb overhangs each end. Release at 80% of the visible track after relayout.
        touch(MotionEvent.ACTION_UP, bar.paddingLeft + (bar.width - bar.paddingLeft - bar.paddingRight) * .8f)
        assertEquals(.8, last("volume_set").getDouble("volume_level"), .0001)
    }

    private fun artwork(state: String) = EntityState(ID, state, mapOf("entity_picture" to "/local/cover.png?t=1"))

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theUnavailableLabelFitsAcrossTheSmallCoverInBothThemes() {
        // S1 refs at 20261125.1: x426.5, width 107 CSS px, centered at x480 on the 100 px tile.
        // more-info-media_player.ts:361–366, 834–854 lets the flex text extend beyond the cover.
        for (dark in listOf(true, false)) {
            val ctx = context(dark)
            val cover = MediaCover(ctx) { _, _, _ -> }
            activity.setContentView(cover, ViewGroup.LayoutParams(ctx.px(960f), cover.boxHeight))
            cover.bind(artwork("unavailable"))
            ShadowLooper.idleMainLooper()
            val tile = visible(cover).single { it.contentDescription == "Unavailable" }
            val label = visible(cover).filterIsInstance<TextView>().single()
            assertEquals(150 to 150, tile.width to tile.height)
            assertEquals(31.5f, label.textSize, 0.01f)
            val line = label.layout
            assertEquals(1, line.lineCount)
            assertEquals("visible text", "Unavailable", line.text.toString())
            assertEquals("no letters lost on the small cover", 0, line.getEllipsisCount(0))
            val start = IntArray(2).also(label::getLocationInWindow)
            val origin = IntArray(2).also(cover::getLocationInWindow)
            val center = start[0] - origin[0] - label.scrollX + (line.getLineLeft(0) + line.getLineRight(0)) / 2f
            assertEquals("center of the S1 cover", 720f, center, 0.5f)
            assertTrue("text extends past the tile", line.getLineWidth(0) > tile.width)

            for (state in listOf("idle", "playing")) {
                cover.bind(artwork("unavailable"))
                assertTrue(label.isShown)
                cover.bind(artwork(state))
                ShadowLooper.idleMainLooper()
                assertTrue("artwork in $state", visible(cover).none { it is TextView })
            }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theCoverShadowFollowsTheTileInBothThemes() {
        // more-info-media_player.ts:812-819 (20261125.1): 0 2px 8px rgba(0,0,0,.15).
        // GeckoView at 1.5x, alpha over white at the edge and 5 and 9 device pixels farther out.
        for (dark in listOf(false, true)) {
            val ctx = context(dark)
            val cover = MediaCover(ctx) { _, _, _ -> }
            activity.setContentView(cover, ViewGroup.LayoutParams(ctx.px(960f), cover.boxHeight))
            for (state in listOf("unavailable", "playing", "idle")) {
                cover.bind(artwork(state))
                ShadowLooper.idleMainLooper()
                val tile = cover.getChildAt(0)
                val pad = 30
                val bitmap = Bitmap.createBitmap(cover.width, cover.height + 2 * pad, Bitmap.Config.ARGB_8888)
                cover.draw(Canvas(bitmap).apply { translate(0f, pad.toFloat()) })
                fun alpha(x: Int, y: Int) = Color.alpha(bitmap.getPixel(x, y + pad))
                fun edge(x: Int, y: Int, dx: Int, dy: Int, expected: List<Int>) {
                    for ((i, offset) in listOf(0, 5, 9).withIndex()) {
                        val actual = alpha(x + dx * offset, y + dy * offset)
                        assertEquals("$state dark=$dark at ($x,$y) +$offset", expected[i].toDouble(), actual.toDouble(), 1.0)
                    }
                }
                val x = cover.width / 2
                val y = cover.height / 2
                edge(x, tile.top - 1, 0, -1, listOf(10, 3, 1))
                edge(x, tile.bottom, 0, 1, listOf(25, 13, 5))
                edge(tile.left - 1, y - 34, -1, 0, listOf(18, 7, 2))
                edge(tile.right, y - 34, 1, 0, listOf(18, 7, 2))
                // The pending image has no pixels yet. Its interior must stay transparent.
                if (state == "playing") assertEquals(0, alpha(x, y))
                assertEquals(0f, tile.elevation, 0f)
            }
        }
    }

    @Test fun anUnchangedArtworkUrlIsLoadedOnceEvenAfterFailure() {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val cover = MediaCover(context()) { _, _, done -> callbacks += done }
        val s = artwork("playing")
        cover.bind(s)
        cover.bind(s)
        assertEquals(1, callbacks.size)
        callbacks.single()(null)
        repeat(5) { cover.bind(artwork("paused")) }
        assertEquals(1, callbacks.size)
        cover.bind(artwork("unavailable"))
        cover.bind(s)
        assertEquals(2, callbacks.size)
        callbacks.last()(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        cover.bind(s)
        assertEquals(2, callbacks.size)
    }

    @Test fun staleArtCannotReplaceANewerLoadOfTheSameUrl() {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        lateinit var image: android.widget.ImageView
        val cover = MediaCover(context()) { _, target, done -> image = target; callbacks += done }
        cover.bind(artwork("playing"))
        cover.bind(artwork("unavailable"))
        cover.bind(artwork("playing"))
        assertEquals(2, callbacks.size)
        callbacks.last()(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        val current = checkNotNull(image.drawable)
        callbacks.first()(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))
        assertTrue(current === image.drawable)
    }

    @Test fun memberTranslationsForSourceChoicesStartWithDecember() {
        try {
            HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray()
                .put(JSONObject().put("ei", "media_player.study").put("pl", "demo").put("tk", "speaker"))))
            HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
                .put("component.demo.entity.media_player.speaker.state_attributes.source.state.fm", "Radio")), false, listOf("demo"))
            fun label(release: String): String {
                version = release
                show("playing", 2048, "source_list" to listOf("fm"), "group_entities" to listOf("media_player.study"))
                button("Source").performClick()
                val menu = activity.shownDropdown()
                return menu.dropdownRows().single().contentDescription.toString().also { menu.dismiss() }
            }
            assertEquals("fm", label("2026.11.0"))
            assertEquals("Radio", label("2026.12.0"))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test fun theOpenPickerKeepsItsPressedRowWhenPlaybackAndSelectionChange() {
        fun update(state: String, selected: String) = show(state, 2048,
            "source_list" to listOf("TV", "Music", "Game", "Radio", "Aux"), "source" to selected)
        update("playing", "TV")
        button("Source").performClick()
        fun music() = visible().filterIsInstance<TextView>().single { it.text.toString() == "Music" }
        val row = music()
        row.isPressed = true
        update("paused", "TV")
        assertTrue(row === music() && row.isPressed)
        update("paused", "Music")
        assertTrue(row === music() && row.isSelected)
        update("playing", "Aux")
        assertFalse(row.isSelected)
        row.performClick()
        assertEquals("Music", last("select_source").getString("source"))
    }

    @Test fun aShorterReorderedSourceListKeepsMovedRowsAndDropsThePressedOne() {
        fun options(items: List<String>) = show("playing", 2048, "source_list" to items)
        val original = listOf("TV", "Music", "Game", "Radio", "Aux", "Video", "Line")
        options(original)
        button("Source").performClick()
        fun rows() = visible().filterIsInstance<TextView>().filter { it.text.toString() in original }
        val before = rows().associateBy { it.text.toString() }
        val dropped = before.getValue("Music")
        dropped.isPressed = true
        val remaining = listOf("Line", "Radio", "TV", "Aux", "Game")
        options(remaining)
        assertEquals(remaining.map { before.getValue(it) }, rows())
        assertTrue(dropped.parent == null)
        assertFalse(dropped.isPressed)
        assertTrue(rows().none { it.isPressed })
        options(remaining + "Music")
        assertTrue(rows().last() !== dropped)
        assertFalse(rows().last().isPressed)
        assertTrue(calls.isEmpty())
    }

    @Test fun openPickerTracksTheOptionsAndSelectionWithoutLosingTheFilter() {
        fun update(modes: List<String>, selected: String) =
            show("playing", 65536, "sound_mode_list" to modes, "sound_mode" to selected)
        update(listOf("Stereo", "Movie", "Game", "Hall", "Music"), "Movie")
        button("Sound mode").performClick()
        val filter = visible().filterIsInstance<android.widget.EditText>().single()
        filter.setText("m")
        update(listOf("Stereo", "Cinema", "Game", "Hall", "Music"), "Music")
        assertFalse("Movie" in texts())
        assertTrue("Cinema" in texts() && "Hall" !in texts())
        assertTrue(visible().filterIsInstance<TextView>().single { it.text.toString() == "Music" }.isSelected)
        update(listOf("Stereo", "Cinema", "Hall", "Music"), "Cinema")
        assertTrue("Sound mode" in labels())
        assertTrue(calls.isEmpty())
    }

    @Test fun missingOrEmptySourcesStillOpenAnEmptyDropdown() {
        show("on", 2048)
        button("Source").performClick()
        val first = activity.shownDropdown()
        assertEquals(0, first.dropdownRows().size)
        first.dismiss()
        show("on", 2048, "source_list" to emptyList<String>())
        button("Source").performClick()
        val next = activity.shownDropdown()
        assertTrue(next !== first)
        assertEquals(0, next.dropdownRows().size)
        next.dismiss()
        assertTrue(calls.isEmpty())
    }

    @Test fun volumeCoercesNumericStringsAndKeepsTheRowOnInvalidInput() {
        fun level(raw: Any): Int {
            show("playing", 4, "volume_level" to raw)
            return visible().filterIsInstance<SeekBar>().single().progress
        }
        assertEquals(40, level("0.4"))
        assertEquals(0, level("  "))
        assertEquals(100, level(true))
        assertEquals(0, level("unknown"))
        assertTrue(calls.isEmpty())
    }

    @Test fun transportAndPowerFollowTheLiveFeaturesAndState() {
        val bits = 1 or 16 or 32 or 128 or 256 or 4096 or 16384
        show("playing", bits)
        click("Pause", "media_pause")
        click("Previous track", "media_previous_track")
        click("Next track", "media_next_track")
        click("Stop", "media_stop")
        click("Turn off", "turn_off")
        assertFalse("Play" in labels())
        show("paused", bits)
        click("Play", "media_play")
        assertFalse("Pause" in labels())
        show("idle", bits)
        assertTrue(labels().none { it in listOf("Previous track", "Next track", "Stop") })
        show("off", bits)
        click("Turn on", "turn_on")
        assertTrue(labels().none { it in listOf("Play", "Pause", "Turn off") })
        show("on", 1)
        click("Play", "media_play")
        show("playing", 4096)
        click("Stop", "media_stop")
        assertFalse("Pause" in labels())
    }

    @Test fun thePreviousReleaseDoesNotOfferSecondaryStop() {
        version = "2026.11.0"
        show("playing", 1 or 4096)
        assertFalse("Stop" in labels())
        show("playing", 4096)
        click("Stop", "media_stop")
        show("paused", 4096)
        assertFalse("A paused player only gained Stop in 2026.12", "Stop" in labels())
    }

    @Test fun assumedStateHasIndependentPlayPauseStopAndPowerButtons() {
        show("unknown", 1 or 128 or 256 or 4096 or 16384, "assumed_state" to true)
        click("Play", "media_play")
        click("Pause", "media_pause")
        click("Stop", "media_stop")
        click("Turn on", "turn_on")
        click("Turn off", "turn_off")
    }

    @Test fun repeatCyclesAndShuffleInvertsTheReportedValue() {
        for ((from, to) in listOf("off" to "all", "all" to "one", "one" to "off")) {
            show("paused", 32768 or 262144, "repeat" to from, "shuffle" to (from == "all"))
            assertEquals(to, click("Repeat mode", "repeat_set").getString("repeat"))
            assertEquals(from != "all", click("Shuffle", "shuffle_set").getBoolean("shuffle"))
        }
    }

    @Test fun stepVolumeYieldsToSetAndMuteAloneDoesNotMakeARow() {
        show("playing", 8 or 1024, "is_volume_muted" to true, "volume_level" to .6)
        assertTrue(visible().none { it is SeekBar })
        assertFalse(click("Volume unmute", "volume_mute").getBoolean("is_volume_muted"))
        click("Volume up", "volume_up")
        click("Volume down", "volume_down")
        show("playing", 4 or 8 or 1024)
        assertTrue(visible().any { it is SeekBar })
        assertFalse("Volume up" in labels())
        assertTrue(click("Volume mute", "volume_mute").getBoolean("is_volume_muted"))
        show("playing", 8, "volume_level" to .4)
        assertFalse("Volume mute" in labels())
        assertTrue(visible().none { it is SeekBar })
        show("off", 4, "volume_level" to .4)
        assertTrue(visible().none { it is SeekBar })
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun missingVolumeStartsWithTheThumbInsideTheTrackButZeroCentersItOnTheStart() {
        show("on", 4)
        val slider = button("Volume") as SeekBar
        val row = slider.parent as ViewGroup
        fun checkThumb(center: Int) {
            row.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            val bitmap = Bitmap.createBitmap(row.width, row.height, Bitmap.Config.ARGB_8888)
            row.draw(android.graphics.Canvas(bitmap))
            for (x in listOf(center - 10, center + 10)) {
                assertEquals("volume thumb at x=$x", context().theme.primaryColor, bitmap.getPixel(x, row.height / 2))
            }
        }
        // HA's 320 px row at 1.5x. Its non-interactive icon shrinks to 14.2 px plus 4 px padding per side.
        checkThumb(75)
        show("on", 4, "volume_level" to 0.0)
        checkThumb(63)
        show("on", 4, "volume_level" to "unknown")
        checkThumb(75)
        show("on", 4, "volume_level" to "  ")
        checkThumb(63)
    }

    @Test fun tappingVolumeStepsTwoPercentInsteadOfJumpingToTheTouch() {
        show("playing", 4, "volume_level" to .4)
        val bar = visible().filterIsInstance<SeekBar>().single()
        bar.layout(0, 0, 300, 40)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 10, action, 270f, 20f, 0)
            bar.dispatchTouchEvent(event)
            event.recycle()
        }
        assertEquals(1, calls.size)
        assertEquals(.42, last("volume_set").getDouble("volume_level"), .0001)
    }

    @Test
    @Config(qualifiers = "w1080dp-h5400dp-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun marqueeLineBoxesPlaceTheControlsAtGeckoViewsHeight() {
        checkMarquees(24, 42, 6, 34)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun marqueeLinesRoundAtTheTabletsDensity() {
        // At 2x, Roboto's normal lines are 53 and 42 px. The inline blocks' vertical-align
        // adds 3.43 and 2.55 px respectively, before the final pixel snap.
        checkMarquees(32, 56, 8, 45)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun marqueeMeasuresAgainWithTheCurrentFacesXHeight() {
        show("playing", 1024, "media_title" to "Midday")
        val title = visible().filterIsInstance<TextView>().single { it.text.toString() == "Midday" }
        val info = title.parent as View
        fun measure(): Int {
            info.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return title.measuredHeight
        }
        measure()
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 28f)
        // Inter at 28 device px has a 34 px normal line, 27 above and 7 below the baseline.
        // Changing optical size changes the x-height from 1118 to 1084 units per 2048.
        title.typeface = dev.glassworks.ui.Inter.typeface(activity, 400, 14f)
        assertEquals(36, measure())
        title.typeface = dev.glassworks.ui.Inter.typeface(activity, 400, 24f)
        assertEquals(37, measure())
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun filledTransportSlotsKeepTheirWidthsAndOnlyEmptySpacersShrink() {
        val tracks = 1 or 16 or 32 or 4096 or 16384
        fun layout(extra: Int): ViewGroup {
            show("unknown", tracks or extra, "assumed_state" to true)
            val row = button("Previous track").parent as ViewGroup
            val dialog = row.parent.parent as View
            dialog.measure(View.MeasureSpec.makeMeasureSpec(1064, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            dialog.layout(0, 0, dialog.measuredWidth, dialog.measuredHeight)
            return row
        }
        val full = layout(32768 or 262144)
        // HA places the first icon at the usual start and lets the last extend 46 CSS px.
        assertEquals(96, button("Repeat mode").width)
        assertEquals(96, button("Previous track").left)
        assertEquals(636, button("Shuffle").left)
        assertEquals(96, button("Shuffle").width)
        assertTrue("the last button remains inside the touch target", full.width >= button("Shuffle").right)
        assertEquals(212, (full.parent as View).left + full.left)
        layout(32768)
        assertEquals(4, button("Previous track").left)
        layout(0)
        assertEquals(50, button("Previous track").left)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-160dpi")
    fun wrapControlsAt160dpi() = wrapControls()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-213dpi")
    fun wrapControlsAt213dpi() = wrapControls()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-240dpi")
    fun wrapControlsAt240dpi() = wrapControls()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-320dpi")
    fun wrapControlsAt320dpi() = wrapControls()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-420dpi")
    fun wrapControlsAt420dpi() = wrapControls()

    private fun px(css: Int) = (activity.resources.displayMetrics.density * css).toInt()

    // The sheet can extend the dialog into its padding so overflowing controls receive taps.
    private fun layoutControls(button: View, cssWidth: Int) {
        val dialog = button.parent.parent.parent as View
        val lp = dialog.layoutParams as ViewGroup.MarginLayoutParams
        val width = px(cssWidth) - lp.leftMargin - lp.rightMargin
        dialog.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        dialog.layout(0, 0, width, dialog.measuredHeight)
    }

    private fun fiveTransportSlotsNeedTwoHundredAndFiftyCssPixels() {
        show("playing", 1 or 16 or 32 or 32768 or 262144)
        layoutControls(button("Repeat mode"), 249)
        assertTrue(button("Shuffle").top >= button("Repeat mode").bottom)
        layoutControls(button("Repeat mode"), 250)
        assertEquals(button("Repeat mode").top, button("Shuffle").top)
    }

    private fun secondaryControlsFollowThePageAndTransportAndVolumeStayLtr() {
        show("unknown", 316849, "assumed_state" to true, "repeat" to "all", "shuffle" to true)
        val previous = HaLocale.current
        try {
            HaLocale.set(FrontendLocale(language = "he"), notify = false)
            val bottom = button("Turn on").parent.parent as View
            layoutControls(button("Turn on"), 220)
            previewShot(bottom, "media-rtl")
            assertTrue(button("Turn on").left > button("Turn off").left)
            assertTrue(button("Repeat mode").left < button("Previous track").left)
            assertTrue(button("Volume down").left < button("Volume up").left)
        } finally {
            HaLocale.set(previous, notify = false)
        }
    }

    private fun muteAndSliderWrapAt140And60() {
        show("playing", 4 or 8, "volume_level" to .6)
        val slider = button("Volume")
        val mute = button("Volume mute").parent as View
        val row = slider.parent as View
        val tracks = listOf(140, 60, 160).map { w ->
            layoutControls(slider, w)
            if (w < 160) previewShot(row, "media-volume-$w", side = px(24) - (row.width - px(w)) / 2, below = px(16))
            if (w == 60) tapTrackEnds(slider)
            val track = slider.width - slider.paddingLeft - slider.paddingRight
            track to (slider.top >= mute.bottom)
        }
        assertEquals(listOf(
            px(140) - 2 * px(8) to true,
            px(100) to true,
            px(160) - 2 * px(8) - px(32) - px(12) to false,
        ), tracks)
    }

    private fun tapTrackEnds(slider: View) {
        val dialog = slider.parent.parent.parent as ViewGroup
        val bounds = android.graphics.Rect()
        slider.getDrawingRect(bounds)
        dialog.offsetDescendantRectToMyCoords(slider, bounds)
        val y = bounds.exactCenterY()
        for (x in listOf(bounds.left + slider.paddingLeft, bounds.right - slider.paddingRight - 1)) {
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 10, action, x.toFloat(), y, 0)
                dialog.dispatchTouchEvent(event)
                event.recycle()
            }
        }
        val levels = calls.filter { it.first == "media_player.volume_set" }.map { it.second.getDouble("volume_level") }
        assertEquals(listOf(.58, .60), levels)
    }

    private fun wrapControls() {
        previewIcons(activity)
        version = "2027.1.0b1"
        show("unknown", 316849, "assumed_state" to true, "repeat" to "all", "shuffle" to true)
        val transport = button("Repeat mode").parent as ViewGroup
        fun layout(width: Int) = layoutControls(button("Previous track"), width)
        layout(220)
        previewShot(transport.parent as View, "media")
        assertEquals(px(220), transport.width)
        assertEquals(px(56) * 2, transport.height)
        assertEquals(px(48), button("Repeat mode").width)
        assertTrue(button("Shuffle").top >= button("Repeat mode").bottom)
        assertTrue(button("Shuffle").right <= transport.width)
        assertEquals((transport.width - 2 * px(48) - 2 * px(58)) / 2, button("Repeat mode").left)
        assertFalse(click("Shuffle", "shuffle_set").getBoolean("shuffle"))
        layout(480)
        assertEquals(px(320), transport.width)
        assertEquals(0, button("Repeat mode").left)
        assertEquals(px(56) + px(48), transport.height)
        show("playing", 1 or 16 or 32)
        layout(250)
        assertEquals((px(250) - 2 * px(48) - px(58)) / 2, button("Previous track").left)
        layout(251)
        assertTrue(button("Previous track").left >= px(48))
        show("unknown", 316849 or 8, "assumed_state" to true)
        layout(100)
        assertTrue(button("Volume up").top >= button("Volume down").bottom)
        layout(90)
        assertTrue(button("Turn off").top >= button("Turn on").bottom + px(8))
        secondaryControlsFollowThePageAndTransportAndVolumeStayLtr()
        muteAndSliderWrapAt140And60()
        fiveTransportSlotsNeedTwoHundredAndFiftyCssPixels()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun fullTransportStartsAtTheSamePixelAsTheVolumeRowWithOddOverflow() {
        previewIcons(activity)
        show("unknown", 316849, "assumed_state" to true, "repeat" to "all", "shuffle" to true)
        val transport = button("Repeat mode").parent as View
        val volume = button("Volume up").parent.parent as View
        val dialog = transport.parent.parent as View
        // At 1.5x the extra 46 CSS px take 69 device px. Center the original 480 px once.
        for (width in listOf(894, 895, 576, 577, 330)) {
            dialog.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            dialog.layout(0, 0, width, dialog.measuredHeight)
            assertEquals((width - 480) / 2, volume.left)
            assertEquals("sheet width $width", volume.left, transport.left)
        }
        previewShot(transport.parent as View, "media-before")
    }

    @Test
    @Config(qualifiers = "w384dp-h800dp-port-mdpi")
    fun aNarrowSheetDispatchesTapsToBothEndsOfTheFullTransportRow() {
        show("unknown", 316849, "assumed_state" to true, "repeat" to "all", "shuffle" to true)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(600))
        assertEquals(384, sheet.width)
        fun tap(label: String, x: Int) {
            val target = button(label)
            val bounds = android.graphics.Rect()
            target.getDrawingRect(bounds)
            sheet.offsetDescendantRectToMyCoords(target, bounds)
            assertEquals(label, x, bounds.centerX())
            assertTrue(label, bounds.centerY() in 0 until sheet.height)
            val time = android.os.SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time, action, x.toFloat(), bounds.exactCenterY(), 0)
                sheet.dispatchTouchEvent(event)
                event.recycle()
            }
            ShadowLooper.idleMainLooper()
        }
        // HA starts at x=32. Shuffle's center is visible in the sheet's right padding (x=360..383).
        tap("Repeat mode", 56)
        assertEquals("one", last("repeat_set").getString("repeat"))
        tap("Shuffle", 374)
        assertFalse(last("shuffle_set").getBoolean("shuffle"))
        assertEquals(2, calls.size)
    }

    private fun checkMarquees(padding: Int, titleHeight: Int, margin: Int, artistHeight: Int) {
        // Device parity at 1.5x: HA's title contributes 28.05 CSS px and its artist 22.78.
        // Check each line alone and together so their rounding cannot cancel out.
        fun height(vararg attrs: Pair<String, Any>): Int {
            show("playing", 1024, "media_content_type" to "music", *attrs)
            val row = visible().filterIsInstance<TextView>().first { it.text == "Midday" || it.text == "Quartet" }.parent as View
            row.measure(View.MeasureSpec.makeMeasureSpec(798, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return row.measuredHeight
        }
        val title = "media_title" to "Midday"
        val artist = "media_artist" to "Quartet"
        // 8 CSS px top and bottom, plus 4 below a title even if the artist is absent.
        assertEquals(padding + titleHeight + margin, height(title))
        assertEquals(padding + artistHeight, height(artist))
        assertEquals(padding + titleHeight + margin + artistHeight, height(title, artist))
    }

    @Test
    @Config(qualifiers = "hdpi")
    fun previousWithoutACenterButtonSharesTheThreeRemainingGaps() {
        show("playing", 263184, "repeat" to "off")
        val prev = button("Previous track")
        val row = prev.parent as ViewGroup
        row.measure(View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        // Four 72 px slots, three 64 px spaces. The second slot starts after the first space.
        assertEquals(136, prev.left)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun seekThumbCentersOnBothTrackEndpoints() {
        show("playing", 2, "media_duration" to 240)
        val slider = button("Track position") as SeekBar
        val row = slider.parent as ViewGroup
        val dialog = row.parent as ViewGroup
        val body = dialog.parent as ViewGroup
        body.measure(View.MeasureSpec.makeMeasureSpec(870, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        body.layout(0, 0, body.measuredWidth, body.measuredHeight)
        // Draw through the sheet body. The 16 CSS px thumb extends halfway into its 24 px padding.
        val bitmap = Bitmap.createBitmap(body.width, body.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        for ((value, center) in listOf(0 to 36, 240 to 834)) {
            slider.progress = value
            bitmap.eraseColor(0)
            body.draw(canvas)
            val y = dialog.top + row.top + slider.top + slider.height / 2
            for (x in listOf(center - 10, center + 10)) {
                assertEquals("thumb at $value, x=$x", context().theme.primaryColor, bitmap.getPixel(x, y))
            }
        }
        sheet.dismiss()
        assertTrue(body.clipChildren)
        assertTrue(body.clipToPadding)
    }

    @Test fun theWholePositionThumbAndItsTouchTargetFitInsideTheRow() {
        show("paused", 2, "media_duration" to 200, "media_position" to 100)
        val slider = button("Track position")
        val row = slider.parent as ViewGroup
        row.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        assertTrue("slider laid out", slider.width > 0 && slider.height > 0)
        assertTrue("top of the touch target clipped at ${slider.top}", slider.top >= 0)
        assertTrue("bottom of the touch target clipped", slider.bottom <= row.height)
    }

    @Test fun positionUsesSecondsHoldsASeekUntilTimeoutAndHonorsReadOnlyPlayers() {
        fun update(features: Int, position: Int) =
            show("paused", features, "media_position" to position, "media_duration" to 3661)
        update(0, 90)
        assertTrue(texts().containsAll(listOf("01:30", "01:01:01")))
        assertFalse(button("Track position").isEnabled)
        update(2, 90)
        val bar = button("Track position") as SeekBar
        assertTrue(bar.isEnabled)
        // HA immediately considers a seek within two seconds of the current position complete.
        // Hold the arrow for three steps to get a genuinely pending seek, committed on key-up.
        repeat(3) { bar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)) }
        assertTrue(calls.isEmpty())
        bar.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(93, last("media_seek").getInt("seek_position"))
        update(2, 10)
        assertEquals(93, bar.progress)
        now += 5100L
        update(2, 11)
        assertEquals(11, bar.progress)
    }

    @Test fun titleDescriptionAndUnavailableCoverFollowThePlayer() {
        show("paused", 1, "media_title" to "https://homeassistant.local/Spring%20Day",
            "media_content_type" to "tvshow", "media_series_title" to "Crossing", "media_season" to 2, "media_episode" to 3)
        assertTrue(texts().toString(), texts().containsAll(listOf("Spring Day", "Crossing S2E3")))
        show("unavailable", 1 or 4 or 131072 or 524288, "media_title" to "Hidden")
        assertTrue("Unavailable" in texts())
        assertFalse("Hidden" in texts())
        assertTrue(labels().none { it in listOf("Play", "Pause", "Browse media", "Join") })
    }

    @Test fun sourceAndSoundMenusIgnoreCurrentAndSendTheRawOption() {
        show("off", 2048 or 65536, "source_list" to listOf("Radio", "Line in"), "source" to "Radio",
            "sound_mode_list" to listOf("Hall", "Stereo"), "sound_mode" to "Hall")
        fun pick(label: String, index: Int) {
            button(label).performClick()
            val popup = activity.shownDropdown()
            assertTrue(popup.dropdownRows()[0].isSelected)
            popup.dropdownRows()[index].performClick()
            assertFalse(popup.isShowing)
        }
        pick("Source", 0)
        pick("Sound mode", 0)
        assertTrue(calls.isEmpty())
        pick("Source", 1)
        assertEquals("Line in", last("select_source").getString("source"))
        pick("Sound mode", 1)
        assertEquals("Stereo", last("select_sound_mode").getString("sound_mode"))
        show("on", 2048 or 65536)
        assertTrue("Source" in labels())
        assertFalse("Sound mode" in labels())
    }

    @Test fun browseOpensHasDialogWithAReasonEvenForUnknownState() {
        show("unknown", 131072 or 524288, "group_members" to listOf(ID, "media_player.study"))
        assertTrue("2" in texts())
        button("Browse media").performClick()
        assertTrue(web.single().startsWith("$ID/browse_media/"))
        assertTrue(web.single().contains("browse", ignoreCase = true))
        // Joining is Vitro's own dialog (GroupSpeakersDialogTest).
        button("Join").performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(GroupSpeakersDialog.lastShown!!.isShowing)
        GroupSpeakersDialog.lastShown!!.dismiss()
        assertEquals(1, web.size)
        assertTrue(calls.isEmpty())
    }

    @Test fun soundModeSearchRequiresEveryTermAndPreservesThePlayerOrderOnRefresh() {
        val first = listOf("Music Demo Hall", "Stereo", "Demo Music", "Game", "Music")
        val next = listOf("Stereo", "Demo Music", "Game", "Music", "Demo Live Music")
        fun update(modes: List<String>) = show("playing", 65536, "sound_mode_list" to modes)
        fun matches() = texts().filter { it in first || it in next }
        update(first)
        button("Sound mode").performClick()
        val filter = visible().filterIsInstance<android.widget.EditText>().single()
        filter.setText("demo mu")
        assertEquals(listOf("Music Demo Hall", "Demo Music"), matches())
        filter.setText("demo mu zzzz")
        assertTrue(matches().isEmpty())
        filter.setText("demo mu")
        update(next)
        assertEquals(listOf("Demo Music", "Demo Live Music"), matches())
        filter.setText("")
        assertEquals(next, matches())
    }

    @Test fun soundModeSearchFoldsAccentsAndAllowsSmallTypos() {
        val modes = listOf("Été", "Hall", "Movie", "Game", "Stereo")
        show("playing", 65536, "sound_mode_list" to modes)
        button("Sound mode").performClick()
        val filter = visible().filterIsInstance<android.widget.EditText>().single()
        fun matches(query: String): List<String> {
            filter.setText(query)
            return texts().filter { it in modes }
        }
        assertEquals(listOf("Été"), matches("ETE"))
        assertEquals(listOf("Hall"), matches("holl"))
        assertTrue(matches("hxxl").isEmpty())
    }

    @Test fun sourceSearchMatchesTheTranslatedLabelAndTheServiceIdTogether() {
        try {
            HaDisplay.applyRegistry(JSONObject().put("entities", org.json.JSONArray()
                .put(JSONObject().put("ei", "media_player.study").put("pl", "demo").put("tk", "speaker"))))
            HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
                .put("component.demo.entity.media_player.speaker.state_attributes.source.state.aux1", "Turntable")), false, listOf("demo"))
            show("playing", 2048, "group_entities" to listOf("media_player.study"),
                "source_list" to listOf("TV", "Radio", "aux1", "Music", "Game"))
            button("Source").performClick()
            assertTrue("Turntable" in texts())
            val filter = visible().filterIsInstance<android.widget.EditText>().single()
            filter.setText("aux1")
            assertTrue("Turntable" in texts() && "TV" !in texts())
            filter.setText("turn aux1")
            visible().filterIsInstance<TextView>().single { it.text.toString() == "Turntable" }.performClick()
            assertEquals("aux1", last("select_source").getString("source"))
        } finally {
            HaDisplay.reset()
        }
    }

    @Test fun aLongSoundModeListKeepsItsOrderAndFiltersBeforePicking() {
        val modes = listOf("Stereo", "Movie", "Game", "Hall", "Music")
        show("playing", 65536, "sound_mode_list" to modes, "sound_mode" to "Movie")
        button("Sound mode").performClick()
        assertEquals(modes, texts().filter { it in modes })
        visible().filterIsInstance<android.widget.EditText>().single().setText("mu")
        val option = visible().filterIsInstance<TextView>().single { it.text.toString() in modes }
        assertEquals("Music", option.text.toString())
        option.performClick()
        assertEquals("Music", last("select_sound_mode").getString("sound_mode"))
        assertTrue("Sound mode" in labels())
    }

    @Test fun playbackAdvancesWithTheClockAndStopsOnPause() {
        val attrs = arrayOf("media_duration" to 240, "media_position" to 10,
            "media_position_updated_at" to java.time.Instant.ofEpochMilli(now - 3000L).toString())
        show("playing", 2, *attrs)
        assertTrue("00:13" in texts())
        now += 1000L
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("00:14" in texts())
        show("paused", 2, *attrs)
        now += 1000L
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertTrue("00:10" in texts())
        sheet.dismiss()
    }

    @Test fun aVerticalScrollOverVolumeDoesNotSetIt() {
        show("playing", 4, "volume_level" to .4)
        val bar = visible().filterIsInstance<SeekBar>().single()
        bar.layout(0, 0, 300, 40)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val y = if (action == MotionEvent.ACTION_DOWN) 10f else 70f
            val event = MotionEvent.obtain(0, 10, action, 220f, y, 0)
            bar.dispatchTouchEvent(event)
            event.recycle()
        }
        assertTrue(calls.isEmpty())
        assertEquals(40, bar.progress)
    }

    private companion object {
        const val ID = "media_player.lounge"
    }
}
