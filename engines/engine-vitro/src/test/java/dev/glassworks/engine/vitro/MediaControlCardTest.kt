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
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ArtworkColors
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MediaControlCardView.Control
import dev.glassworks.engine.vitro.cards.StackInCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** HA 2026's media control card: its controls, its text, and the artwork colors (node-vibrant's MMCQ + HA's pick). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaControlCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun player(state: String, features: Int, attrs: Map<String, Any?> = emptyMap()) =
        EntityState("media_player.lounge", state, mapOf("friendly_name" to "Lounge", "supported_features" to features) + attrs)

    private fun actions(s: EntityState) =
        MediaControlCardView.removeSecondaryStop(s, MediaControlCardView.mediaControls(s))?.map(Control::action)

    @Test
    fun theControlsFollowHasRules() {
        val all = MediaControlCardView.PAUSE or MediaControlCardView.PREVIOUS_TRACK or MediaControlCardView.NEXT_TRACK or
            MediaControlCardView.STOP or MediaControlCardView.PLAY
        assertEquals(listOf("media_play"), actions(player("idle", all)))
        // Stop goes while pause is there; previous and next only while playing or paused.
        assertEquals(listOf("media_previous_track", "media_pause", "media_next_track"), actions(player("playing", all)))
        assertEquals(listOf("media_previous_track", "media_play", "media_next_track"), actions(player("paused", all)))
        assertEquals(listOf("media_previous_track", "media_stop", "media_next_track"),
            actions(player("playing", all and MediaControlCardView.PAUSE.inv())))
        // `on`: one play-pause button.
        assertEquals(listOf("media_play"), actions(player("on", all)))
        assertEquals("mdi:play-pause", MediaControlCardView.mediaControls(player("on", all))!!.single().icon)
        // Off: the power button, or nothing without turn_on; unavailable: nothing.
        assertEquals(listOf("turn_on"), actions(player("off", all or MediaControlCardView.TURN_ON)))
        assertNull(actions(player("off", all)))
        assertNull(actions(player("unavailable", all or MediaControlCardView.TURN_ON)))
        // turn_off comes first while on.
        assertEquals("turn_off", actions(player("playing", all or MediaControlCardView.TURN_OFF))!!.first())
    }

    @Test
    fun aCenteredBoxIsCenteredWithItsMarginsAndAGoneOneIsLeftAlone() {
        // 50 px between 0 and 50, a 36 px box: 7 px in, the half going down (geckoCenter's rounding), as before.
        assertEquals(7, dev.glassworks.engine.vitro.cards.geckoCenter(0, 50, 36))
        // With 4 px above and 0 under it, its margin box (40 px) is centered, and the box sits 4 px into that.
        assertEquals(9, dev.glassworks.engine.vitro.cards.geckoCenter(0, 50, 36, 4, 0))
        val frame = dev.glassworks.engine.vitro.cards.GeckoCenterFrame(activity)
        val margined = View(activity)
        val gone = View(activity).apply { visibility = View.GONE }
        frame.addView(margined, android.widget.FrameLayout.LayoutParams(36, 36, android.view.Gravity.CENTER).apply { topMargin = 4; leftMargin = 6 })
        frame.addView(gone, android.widget.FrameLayout.LayoutParams(10, 10, android.view.Gravity.CENTER))
        frame.measure(View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(50, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, 100, 50)
        // Across: 6 px of margin and 36 of box in 100 px, centered as a 42 px box (29 in), the box 6 px into it.
        assertEquals(35, margined.left)
        assertEquals(9, margined.top)
        assertEquals("a gone child is not placed", 0, gone.top)
    }

    @Test
    fun theTitleAndDescriptionFollowHa() {
        val music = player("playing", 0, mapOf("media_content_type" to "music", "media_title" to "Song", "media_artist" to "Band"))
        assertEquals("Band", MediaControlCardView.mediaDescription(music))
        val tv = player("playing", 0, mapOf("media_content_type" to "tvshow", "media_series_title" to "Show", "media_season" to 2, "media_episode" to 5))
        assertEquals("Show S2E5", MediaControlCardView.mediaDescription(tv))
        assertEquals("App", MediaControlCardView.mediaDescription(player("playing", 0, mapOf("app_name" to "App"))))
        assertEquals("a song.mp3", MediaControlCardView.cleanupMediaTitle("https://example.com/files/a%20song.mp3?authSig=x"))
        assertNull(MediaControlCardView.cleanupMediaTitle(""))
    }

    /** node-vibrant 4.0.4's MMCQ on the same picture (tools: its `MMCQ` with `colorCount: 16`), in its order. */
    @Test
    fun mmcqMatchesNodeVibrant() {
        val w = 40
        val h = 30
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            var r = 18; var g = 20; var b = 24; var a = 255
            if (x >= 24 && y >= 6 && y < 22) { r = 200; g = 120 + (x - 24) * 3; b = 40 }
            if (y >= 24) { r = 30 + x * 5; g = 60 + x * 3; b = 140 }
            if (x < 3 && y < 3) { r = 255; g = 255; b = 255 }
            if (x == 10 && y < 10) { a = 60; r = 0; g = 255; b = 0 }
            Color.argb(a, r, g, b)
        }
        val swatches = ArtworkColors.quantize(px).map { it.rgb.toList() to it.population }
        assertEquals(listOf(
            listOf(204, 147, 44) to 208, listOf(65, 81, 140) to 90, listOf(204, 124, 44) to 48, listOf(116, 111, 140) to 30,
            listOf(20, 20, 28) to 685, listOf(185, 153, 140) to 102, listOf(134, 124, 140) to 18,
        ), swatches)
        assertEquals(Pair(Color.rgb(20, 20, 28), Color.rgb(204, 147, 44)), ArtworkColors.fromPixels(px))
    }

    /**
     * HA's pick on the swatches Chrome's canvas gave for a real album cover (HA drew #0c0c0c behind #7c7c7c): the
     * second color fails the 4.5 contrast, so a similar one that passes is taken instead.
     */
    @Test
    fun theForegroundFallsBackToASimilarColorWithContrast() {
        fun sw(v: Int, n: Int) = ArtworkColors.Swatch(intArrayOf(v, v, v), n)
        val swatches = listOf(sw(12, 11580), sw(98, 956), sw(167, 856), sw(20, 596), sw(47, 356), sw(28, 350), sw(36, 221),
            sw(60, 128), sw(68, 118), sw(116, 108), sw(124, 107))
        assertEquals(Pair(Color.rgb(12, 12, 12), Color.rgb(124, 124, 124)), ArtworkColors.pick(swatches))
        // Nothing with contrast: white on a dark background, black on a light one (YIQ 200).
        assertEquals(Color.WHITE, ArtworkColors.pick(listOf(sw(40, 10), sw(50, 5))).second)
        assertEquals(Color.BLACK, ArtworkColors.pick(listOf(sw(230, 10), sw(220, 5))).second)
    }

    @Test
    fun aFifthTheSize() {
        val (px, w, h) = ArtworkColors.downscale(IntArray(640 * 480) { Color.rgb(10, 20, 30) }, 640, 480)
        assertEquals(128 to 96, w to h)
        assertEquals(Color.rgb(10, 20, 30), px.toSet().single())
    }

    /**
     * GeckoView's canvas samples, it doesn't average (`DrawTargetSkia::DrawSurface`, bilinear without mipmaps): at a
     * whole fifth each small pixel is the source pixel at 5x + 2, and the four others in its 5 px run are never read.
     * A Chrome-style mipmap would average them in (a box of 2x2, then bilinear).
     */
    @Test
    fun aWholeFifthReadsOneSourcePixelAsGeckoSamplesIt() {
        val w = 20
        val h = 10
        val src = IntArray(w * h) { i -> if ((i % w) % 5 == 2 && (i / w) % 5 == 2) Color.rgb(200, 100, 50) else Color.rgb(0, 0, 0) }
        val (px, tw, th) = ArtworkColors.downscale(src, w, h)
        assertEquals(4 to 2, tw to th)
        assertEquals(setOf(Color.rgb(200, 100, 50)), px.toSet())
    }

    private val calls = ArrayList<String>()

    /** The progress bar (HA's ha-slider) and the share of it filled. */
    private fun progressOf(card: View): View = all(card).single { it.javaClass.simpleName == "MediaProgressBar" }
    private fun fractionOf(bar: View): Float = bar.javaClass.getDeclaredMethod("getFraction").apply { isAccessible = true }.invoke(bar) as Float

    private fun card(s: EntityState?, haVersion: String? = null): MediaControlCardView {
        s?.let(store::putLocal)
        return MediaControlCardView(context(haVersion), LovelaceParser.parseCard(JSONObject("""{"type": "media-control", "entity": "media_player.lounge"}""")))
    }

    private fun context(haVersion: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        haConfig = { haVersion?.let { JSONObject().put("version", it) } ?: JSONObject() },
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { d, sv, data, _ -> calls += "$d.$sv ${data ?: ""}" },
        navigate = { calls += it }, openMoreInfo = { calls += "info:$it" },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(root: View, v: View): Boolean {
        var c: View? = v
        while (c != null && c !== root) { if (c.visibility != View.VISIBLE) return false; c = c.parent as? View }
        return true
    }
    private fun texts(card: View) = all(card).filterIsInstance<TextView>().filter { shown(card, it) && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun buttons(card: View) = all(card).filter { shown(card, it) && it.isClickable && it.contentDescription != null }.map { it.contentDescription.toString() }

    @Test
    fun browseOpensThePlayersLibraryAndOnlyTheMenuOpensDetails() {
        val card = card(player("idle", MediaControlCardView.PLAY or MediaControlCardView.BROWSE_MEDIA))
        all(card).single { it.contentDescription == "Browse media" }.performClick()
        assertEquals(listOf("/media-browser/media_player.lounge"), calls)
        all(card).single { it.contentDescription == "More info" }.performClick()
        assertEquals(listOf("/media-browser/media_player.lounge", "info:media_player.lounge"), calls)
    }

    @Test
    fun aPlayingSpeakerUsesTheLocalizedPauseLabel() {
        val language = HaText.language
        val previous = HaText.installed()
        try {
            HaText.install("es", mapOf("ui.card.media_player.media_pause" to "Pausar"))
            val c = card(player("playing", 1))
            assertTrue("Pausar" in buttons(c))
        } finally {
            if (language == null) HaText.reset() else HaText.install(language, previous)
        }
    }

    @Test
    fun anIdleSonosShowsPlayBrowseAndJoin() {
        // The corpus's speaker: idle, every feature but power.
        val c = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        assertEquals(listOf("Lounge"), texts(c))
        assertEquals(listOf("More info", "Play", "Browse media", "Join"), buttons(c))
    }

    @Test
    fun aPausedTrackShowsItsTitleArtistAndProgress() {
        val c = card(player("paused", 8321599, mapOf(
            "media_content_type" to "music", "media_title" to "Song", "media_artist" to "Band",
            "media_duration" to 200, "media_position" to 50,
        )))
        c.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        assertEquals(listOf("Lounge", "Song", "Band"), texts(c))
        assertEquals(listOf("More info", "Previous track", "Play", "Next track", "Browse media", "Join"), buttons(c))
        // 50 s of 200: a quarter of the bar.
        val bar = progressOf(c)
        assertEquals(View.VISIBLE, bar.visibility)
        assertEquals(0.25f, fractionOf(bar), 0.001f)
    }

    private fun playingSpeaker() = card(player("playing", 152511, mapOf(
        "friendly_name" to "Den Speaker", "media_content_type" to "music", "media_title" to "Evening Tide",
        "media_artist" to "The Placeholder Trio", "media_duration" to 245, "media_position" to 92,
        "entity_picture" to "/local/vitro-harness-fixtures/images/album.png",
    )))

    private fun topInCard(card: View, child: View): Int {
        var y = 0
        var v = child
        while (v !== card) {
            y += v.top
            v = v.parent as View
        }
        return y
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun tabletHomeSnapsTheProgressBarAndCardBottomFromTheSameOrigin() {
        val c = playingSpeaker()
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:stack-in-card","cards":[
            {"type":"media-control","entity":"media_player.lounge"}]}"""))
        val stack = StackInCardView(context(), config, { c })
        measureAt(stack, 492)
        // r-tablet-home, slot 2. GeckoView's 8 CSS px track occupies rows 264 through 275.
        val bar = progressOf(c)
        assertEquals(264, topInCard(stack, bar))
        assertEquals(12, bar.height)
        assertEquals(300, c.height)
        assertEquals(300.1f, c.exactHeightPx, 0.001f)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theTitleAndControlsSnapTheirOwnEdgesWhenOnlyTheOriginChanges() {
        val c = playingSpeaker()
        val params = ExactStackColumn.CardParams(ViewGroup.LayoutParams(645, ViewGroup.LayoutParams.WRAP_CONTENT))
        c.layoutParams = params
        measureAt(c, 430)
        val title = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Evening Tide" }
        val pause = all(c).single { it.contentDescription == "Pause" }
        val bar = progressOf(c)
        // A 36.25 px name row followed by 69.85 px of title and artist. At +0.3 only the
        // title moves. At +0.4 the cumulative height hits the half pixel and the controls move too.
        // Without the outer stack's 1 px border, the track starts at 85 + 70 + 108 = 263.
        val positions = listOf(Triple(0f, 85, 263), Triple(0.3f, 86, 263),
            Triple(0.4f, 86, 264), Triple(-0.5f, 85, 263), Triple(0f, 85, 263))
        for ((fy, titleY, trackY) in positions) {
            params.originFractionY = fy
            ExactOrigin.relayoutY(c)
            measureAt(c, 430)
            assertEquals("title at $fy", titleY, topInCard(c, title))
            assertEquals("pause at $fy", trackY - 96, topInCard(c, pause))
            assertEquals("track at $fy", trackY, topInCard(c, bar))
            assertEquals("bottom at $fy", trackY + 37, c.height)
            assertEquals(300.1f, c.exactHeightPx, 0.001f)
        }
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTitleWithoutAnArtistDoesNotReserveADescriptionLine() {
        val c = card(player("playing", 152511, mapOf(
            "media_title" to "Solo", "media_duration" to 245, "media_position" to 92,
        )))
        measureAt(c, 430)
        // Name and title each use 36.25 px. Their sum is a half-pixel tie.
        // No artwork, so the controls take 84 px with no vertical padding.
        assertEquals(242.5f, c.exactHeightPx, 0.001f)
        assertEquals(206, topInCard(c, progressOf(c)))
        assertEquals(243, c.height)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStackCarriesThePlayersFractionToTheNextTrack() {
        val stack = ExactStackColumn(activity)
        val players = List(6) { playingSpeaker().also { stack.addView(it) } }
        measureAt(stack, 430)
        // The fifth player starts at 1200.4 and ends at 1500.5. Only that card needs the extra pixel.
        assertEquals(listOf(300, 300, 300, 300, 301, 300), players.map { it.height })
        assertEquals(listOf(263, 563, 863, 1163, 1464, 1764), players.map { topInCard(stack, progressOf(it)) })
        assertEquals(1801, stack.height)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun artistIsClippedAtTheFourthPlayersSnappedTitleBlock() {
        checkTitleInk(0.3f, 69)
    }

    @Test
    @Config(qualifiers = "xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun artistIsClippedAtTheSnappedTitleBlockAtTripleDensity() {
        checkTitleInk(0f, 139)
    }

    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun artistStartsAtTheSnappedEndOfTheMarqueeAndItsGap() {
        val c = playerAt(0.1f)
        val artist = all(c).filterIsInstance<TextView>().single { it.text.toString() == "The Placeholder Trio" }
        // The two 36.25 px runs end at +72.6. Rounding them individually starts the artist a pixel early.
        assertEquals(1 + 48 + 73, topInCard(c, artist))
        assertEquals(263, topInCard(c, progressOf(c)))
    }

    @Test
    @Config(qualifiers = "216dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun bothPaddingFractionsCountWhenPlacingTheTitleAndControls() {
        val c = playerAt(0f)
        val labels = all(c).filterIsInstance<TextView>()
        val name = labels.single { it.text.toString() == "Den Speaker" }.parent as View
        val title = labels.single { it.text.toString() == "Evening Tide" }
        val player = name.parent as View
        // At 1.35x the two 16 px insets each take 21.6 px, the name 32.625 and the title block 62.865.
        assertEquals(22, name.top)
        assertEquals(54, name.bottom)
        assertEquals(76, topInCard(player, title))
        val info = title.parent as ViewGroup
        assertEquals(139, topInCard(player, (info.parent as ViewGroup).getChildAt(1)))
    }

    private fun playerAt(fraction: Float): MediaControlCardView {
        val c = playingSpeaker()
        c.layoutParams = ExactStackColumn.CardParams(ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )).apply { originFractionY = fraction }
        measureAt(c, 430)
        return c
    }

    private fun checkTitleInk(fraction: Float, blockHeight: Int) {
        val c = playerAt(fraction)
        val labels = all(c).filterIsInstance<TextView>()
        val title = labels.single { it.text.toString() == "Evening Tide" }
        val artist = labels.single { it.text.toString() == "The Placeholder Trio" }
        val info = artist.parent as ViewGroup
        val column = info.parent as ViewGroup
        assertEquals(blockHeight, info.height)
        assertEquals(info.height + 1, artist.bottom)
        assertEquals(info.bottom, column.getChildAt(1).top)
        // Color the last device row too, so clipping is observable even for a font with short descenders.
        artist.setBackgroundColor(Color.MAGENTA)
        val expected = Bitmap.createBitmap(info.width, artist.bottom, Bitmap.Config.ARGB_8888)
        val actual = Bitmap.createBitmap(info.width, artist.bottom, Bitmap.Config.ARGB_8888)
        try {
            val ink = Canvas(expected)
            ink.clipRect(0, 0, info.width, info.height)
            title.draw(ink)
            ink.translate(0f, artist.top.toFloat())
            artist.draw(ink)
            val canvas = Canvas(actual)
            canvas.translate(-info.left.toFloat(), -info.top.toFloat())
            column.draw(canvas)
            assertEquals(Color.TRANSPARENT, actual.getPixel(0, artist.bottom - 1))
            assertTrue("only the snapped block is visible", expected.sameAs(actual))
            assertTrue("HA clips .media-info", info.clipChildren)
        } finally {
            expected.recycle()
            actual.recycle()
        }
    }

    /** In a right-to-left page the song starts at the bar's right: a quarter in from the left is three quarters of it (#3027). */
    @Test
    fun theProgressBarSeeksFromTheRightInARightToLeftPage() {
        val before = HaLocale.current
        HaLocale.set(before.copy(language = "he"), notify = false)
        try {
            val c = card(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
            c.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            c.layout(0, 0, c.measuredWidth, c.measuredHeight)
            val bar = progressOf(c)
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP))
                bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 10L, action, bar.width / 4f, 1f, 0))
            assertTrue(calls.single(), calls.single().contains("\"seek_position\":90"))
            // The arrow that points where the song goes on is the left one.
            calls.clear()
            for (action in listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP))
                bar.dispatchKeyEvent(android.view.KeyEvent(action, android.view.KeyEvent.KEYCODE_DPAD_LEFT))
            assertTrue(calls.toString(), calls.single().contains("\"seek_position\":91"))
        } finally {
            HaLocale.set(before, notify = false)
        }
    }

    @Test
    fun theProgressBarSeeksOnAPlayerThatCan() {
        val c = card(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
        c.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val bar = progressOf(c)
        val mid = bar.width / 2f
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, mid, 1f, 0))
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_UP, mid, 1f, 0))
        assertEquals(1, calls.size)
        assertTrue(calls.single(), calls.single().startsWith("media_player.media_seek"))
        assertTrue(calls.single(), calls.single().contains("\"seek_position\":60"))
        // Without SEEK the bar only shows the position.
        calls.clear()
        val noSeek = card(player("paused", 8321599 and 2.inv(), mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
        noSeek.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        noSeek.layout(0, 0, noSeek.measuredWidth, noSeek.measuredHeight)
        val still = progressOf(noSeek)
        still.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, still.width / 2f, 1f, 0))
        still.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_UP, still.width / 2f, 1f, 0))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun theSeekBarIsASliderForTalkBackAndKeys() {
        // HA's ha-slider: 0 to media_duration in seconds, step 1; a change seeks.
        val c = card(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
        c.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val bar = progressOf(c)
        assertTrue(bar.isFocusable)
        val info = bar.createAccessibilityNodeInfo()
        assertEquals("android.widget.SeekBar", info.className)
        assertEquals(120f, info.rangeInfo.max, 0f)
        assertEquals(10f, info.rangeInfo.current, 0f)
        // TalkBack: a tenth (12 s), sent at once.
        assertTrue(bar.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertTrue(calls.toString(), calls.single().contains("\"seek_position\":22"))
        calls.clear()
        val args = android.os.Bundle().apply { putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 90f) }
        assertTrue(bar.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args))
        assertTrue(calls.toString(), calls.single().contains("\"seek_position\":90"))
        calls.clear()
        // A key: shown on the press, sent when it comes up, and HA's position meanwhile doesn't move it back.
        assertTrue(bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(calls.isEmpty())
        store.putLocal(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 30)))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(91f / 120f, fractionOf(bar), 0.001f)
        bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(calls.toString(), calls.single().contains("\"seek_position\":91"))
        // Then HA's position shows again.
        store.putLocal(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 60)))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0.5f, fractionOf(bar), 0.001f)
        // Without SEEK: no slider, nothing to move.
        val noSeek = card(player("paused", 8321599 and 2.inv(), mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
        val still = progressOf(noSeek)
        assertFalse(still.isFocusable)
        assertFalse(still.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
    }

    @Test
    fun aKeyEditKeepsItsPositionWhenTheDurationChanges() {
        val c = card(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 120, "media_position" to 10)))
        c.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val bar = progressOf(c)
        assertTrue(bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_RIGHT)))
        // HA reports a longer track while the key is held: the edit still means second 11, drawn on the new length.
        store.putLocal(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 240, "media_position" to 10)))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(11f / 240f, fractionOf(bar), 0.001f)
        bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(calls.toString(), calls.single().contains("\"seek_position\":11"))
        // A shorter one: the edit is clamped to its end.
        calls.clear()
        assertTrue(bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MOVE_END)))
        store.putLocal(player("paused", 8321599, mapOf("media_title" to "Song", "media_duration" to 100, "media_position" to 10)))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        // TalkBack reads the clamped value meanwhile, never one past the new end.
        val held = bar.createAccessibilityNodeInfo().rangeInfo
        assertEquals(100f, held.max, 0f)
        assertEquals(100f, held.current, 0f)
        bar.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MOVE_END))
        assertTrue(calls.toString(), calls.single().contains("\"seek_position\":100"))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongNameWrapsAndTheFirstButtonKeepsItsLeftEdge() {
        // hui-media-control-card's name div has no `white-space` rule: in a 150 px card "Living Room Speaker" wraps
        // instead of being cut. `.controls` reaches 12 px left into the player's padding, and nothing around it clips.
        val c = card(player("idle", 8321599, mapOf("friendly_name" to "Living Room Speaker", "media_content_type" to "music")))
        val dp = activity.resources.displayMetrics.density
        c.measure(View.MeasureSpec.makeMeasureSpec((150 * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val name = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Living Room Speaker" }
        assertTrue("lines: ${name.lineCount}", name.lineCount >= 2)
        assertEquals(0, name.layout.getEllipsisCount(name.lineCount - 1))
        // The first button starts 12 px left of the name, at no negative offset anything could clip it at.
        val play = all(c).single { it.contentDescription == "Play" }
        fun leftIn(v: View): Int { var x = 0; var p: View = v; while (p !== c) { assertTrue("${p.javaClass.simpleName} at ${p.left}", p.left >= 0); x += p.left; p = p.parent as View }; return x }
        assertEquals((12 * dp).toInt(), leftIn(name.parent as View) - leftIn(play))
    }

    /**
     * A 150 px card's name on two 22.4 px lines (33.6 device px at 1.5x), as GeckoView sets them: each line's top
     * unrounded and its baseline snapped, 23.8 px under it (14 px Roboto's 20 + 6 rounded out, the rest split). The
     * device run (2026-12-02, `media-control` at w150) has HA's baselines on canvas rows 1971 and 2004 from a first line
     * at 1947: 24 and 57 px down, the block 67 px tall. Rounding the second line's top (34) before adding the split (24)
     * put its text a row under HA's, and the card a px taller.
     */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "hdpi")
    fun aWrappedNamesSecondLineSitsWhereGeckoViewSnapsIt() {
        val c = card(player("idle", 8321599, mapOf("friendly_name" to "Living Room Speaker", "media_content_type" to "music")))
        measureAt(c, 150)
        assertEquals(1.5f, activity.resources.displayMetrics.density)
        val name = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Living Room Speaker" }
        assertEquals(2, name.lineCount)
        assertEquals(24, name.layout.getLineBaseline(0))
        assertEquals(57, name.layout.getLineBaseline(1))
        assertEquals(67, name.height)
        // A 1 px border, 24 px of padding, the name, 24 px over the controls' 84 px row, no padding under it, the border:
        // HA's 201.2 px card, which GeckoView ends on the canvas's whole px (2123 from 1922).
        assertEquals(1 + 24 + 67 + 24 + 84 + 1, c.measuredHeight)
    }

    /**
     * A narrow card (300 to 350 px) at 1.5x, as the device run drew HA's (2026-12-02, `media-control` at w324): the 36 px
     * play icon 10.5 px into its 50 px button, and the 40 px end buttons 7.5 px down the 50 px row, each on the device
     * px GeckoView snaps the half to (11 and 8, where Android's centering gave 10 and 7); and the join icon 28 px, as
     * `.narrow ha-icon-button` sizes it (42 device px tall in HA's screenshot), browse's 24.
     */
    @Test
    @Config(qualifiers = "hdpi")
    fun aNarrowCardsIconsSitWhereGeckoViewSnapsThem() {
        val c = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        measureAt(c, 324)
        val play = all(c).single { it.contentDescription == "Play" } as ViewGroup
        assertEquals(75, play.height)
        val icon = play.getChildAt(0)
        assertEquals(54, icon.width)
        assertEquals(11, icon.left)
        assertEquals(11, icon.top)
        val browse = all(c).single { it.contentDescription == "Browse media" } as ViewGroup
        fun topIn(v: View, root: View): Int { var y = 0; var p: View = v; while (p !== root) { y += p.top; p = p.parent as View }; return y }
        assertEquals(60, browse.height)
        assertEquals(8, topIn(browse, play.parent.parent as View) - topIn(play, play.parent.parent as View))
        assertEquals(36, browse.getChildAt(0).width)
        val join = all(c).single { it.contentDescription == "Join" } as ViewGroup
        assertEquals(42, join.getChildAt(0).width)
        assertEquals(9, join.getChildAt(0).top)
        // A 150 px card isn't `.narrow`: its join icon keeps 24 px.
        val tiny = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        measureAt(tiny, 150)
        assertEquals(36, (all(tiny).single { it.contentDescription == "Join" } as ViewGroup).getChildAt(0).width)
    }

    /**
     * #1613: the color gradient over the artwork is made once for its ends and color, not on every draw: two draws at the
     * same size draw with the same shader, and a new color makes a new one.
     */
    @Test
    fun theArtworksColorGradientIsMadeOnceForItsSizeAndColor() {
        val c = card(player("playing", 0))
        measureAt(c, 400)
        val bg = all(c).single { it.javaClass.simpleName == "MediaBackgroundView" }
        val apply = bg.javaClass.getDeclaredMethod("apply", Int::class.javaPrimitiveType, android.graphics.Bitmap::class.java,
            Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        val shader = bg.javaClass.getDeclaredField("gradientShader").apply { isAccessible = true }
        val art = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(android.graphics.Bitmap.createBitmap(bg.width, bg.height, android.graphics.Bitmap.Config.ARGB_8888))
        apply.invoke(bg, Color.rgb(40, 60, 80), art, false, false)
        bg.draw(canvas)
        val first = shader.get(bg)
        assertTrue("a gradient", first != null)
        bg.draw(canvas)
        assertTrue("the same one, drawn again at the same size", first === shader.get(bg))
        apply.invoke(bg, Color.rgb(200, 30, 30), art, false, false)
        bg.draw(canvas)
        assertFalse("a new one for a new color", first === shader.get(bg))
    }

    /** HA's `.unavailable .no-img` also hides the placeholder for an off player without TURN_ON. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anOffPlayerOnlyShowsThePlaceholderWhenItCanTurnOn() {
        fun drawsPicture(state: String, features: Int): Boolean {
            val c = card(player(state, features))
            val picture = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            c.javaClass.getDeclaredField("placeholder").apply { isAccessible = true }.set(c, picture)
            measureAt(c, 400)
            val bg = all(c).single { it.javaClass.simpleName == "MediaBackgroundView" }
            val bitmap = Bitmap.createBitmap(bg.width, bg.height, Bitmap.Config.ARGB_8888)
            bg.draw(Canvas(bitmap))
            return bitmap.getPixel(bg.width * 3 / 4, bg.height / 2) != bitmap.getPixel(bg.width / 4, bg.height / 2)
        }
        assertFalse(drawsPicture("off", 0))
        assertTrue(drawsPicture("off", MediaControlCardView.TURN_ON))
        assertFalse(drawsPicture("unavailable", MediaControlCardView.TURN_ON))
        assertTrue(drawsPicture("idle", 0))
    }

    private fun measureAt(c: View, cssWidth: Int) {
        val dp = activity.resources.displayMetrics.density
        c.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
    }

    /**
     * hui-media-control-card.ts at 20261125.6 (#56256): a narrow card (300 to 349 px) gives Pause and Stop the play
     * button's 50 px with a 36 px icon. A missing comma had joined their two selectors into one that matched nothing, so
     * 2026.11 leaves both at `.narrow ha-icon-button`'s 40 and 28. A card of 350 px and more keeps 56 and 40.
     */
    @Test
    fun aNarrowCardsPauseAndStopTakeThePlayButtonsSize() {
        val dp = activity.resources.displayMetrics.density
        fun px(css: Float) = Math.round(css * dp)
        val pause = MediaControlCardView.PAUSE
        val stop = MediaControlCardView.STOP
        for ((features, label) in listOf(pause to "Pause", stop to "Stop")) {
            for ((version, narrow) in listOf(null to 50f, "2026.12.2" to 50f, "2026.11.3" to 40f)) {
                for ((width, size) in listOf(300 to narrow, 349 to narrow, 350 to 56f)) {
                    val c = card(player("playing", features), version)
                    measureAt(c, width)
                    val button = all(c).single { it.contentDescription == label }
                    assertEquals("$label at $width on ${version ?: "the newest"}", px(size), button.layoutParams.width)
                    val icon = (button as ViewGroup).getChildAt(0)
                    assertEquals("$label icon at $width on ${version ?: "the newest"}", px(if (size == 50f) 36f else if (size == 56f) 40f else 28f), icon.layoutParams.width)
                }
            }
        }
    }

    /**
     * hui-media-control-card.ts: `.narrow ha-icon-button { --ha-icon-button-size: 40px; --mdc-icon-size: 28px }` has no
     * `.controls` in front of it, so it reaches the More info button too: 40 px with 28 px dots (the device run's
     * w324 and the masonry view's media card measure 7 css px between the dots, not 6). The `narrow` class is
     * `narrow && !veryNarrow`: a 150 px card keeps the 48 px button, and so does one of 350 px and more.
     */
    @Test
    fun theMoreInfoButtonShrinksOnlyInANarrowPlayer() {
        val dp = activity.resources.displayMetrics.density
        fun px(css: Float) = Math.round(css * dp)
        for ((width, size, icon) in listOf(Triple(324, 40f, 28f), Triple(349, 40f, 28f), Triple(350, 48f, 24f), Triple(150, 48f, 24f), Triple(299, 48f, 24f), Triple(300, 40f, 28f), Triple(498, 48f, 24f))) {
            val c = card(player("playing", 8321599, mapOf("media_title" to "Song", "media_artist" to "Band", "media_duration" to 200, "media_position" to 50)))
            measureAt(c, width)
            val more = all(c).single { it.contentDescription == "More info" }
            assertEquals("button at $width", px(size), more.layoutParams.width)
            assertEquals("button at $width", px(size), more.layoutParams.height)
            val dots = (more as ViewGroup).getChildAt(0)
            assertEquals("icon at $width", px(icon), dots.layoutParams.width)
            // `top: 4px; inset-inline-end: 4px`: the box hangs from the card's top right corner.
            val lp = more.layoutParams as android.widget.FrameLayout.LayoutParams
            assertEquals(px(4f), lp.topMargin)
            assertEquals(px(4f), lp.rightMargin)
        }
        // The size follows the card when it is measured again at another width.
        val c = card(player("idle", 8321599))
        measureAt(c, 324)
        assertEquals(px(40f), all(c).single { it.contentDescription == "More info" }.layoutParams.width)
        measureAt(c, 498)
        assertEquals(px(48f), all(c).single { it.contentDescription == "More info" }.layoutParams.width)
    }

    /**
     * `.controls > .start { flex-grow: 1 }` can't shrink under its buttons, so a 150 px idle player (play 56, browse 44
     * and join 44 in a 130 px row, which reaches 12 px into the 16 px padding) lays browse and join out past the row's
     * right edge instead of squeezing the play button: the device run's w150 idle card put browse 15 px too far left.
     */
    @Test
    fun theEndButtonsOverflowAFullRowInsteadOfShrinkingTheStartOnes() {
        val dp = activity.resources.displayMetrics.density
        fun px(css: Float) = Math.round(css * dp)
        val c = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        measureAt(c, 150)
        fun leftIn(v: View): Int { var x = 0; var p: View = v; while (p !== c) { x += p.left; p = p.parent as View }; return x }
        val play = all(c).single { it.contentDescription == "Play" }
        val browse = all(c).single { it.contentDescription == "Browse media" }
        val join = all(c).single { it.contentDescription == "Join" }
        assertEquals(px(56f), play.width)
        assertEquals(px(44f), browse.width)
        // Play's own 56 px, then browse, then join, side by side from play's left edge.
        assertEquals(leftIn(play) + px(56f), leftIn(browse))
        assertEquals(leftIn(browse) + px(44f), leftIn(join))
        // Past the row's width, so no parent clips them where HA's card (overflow: hidden on the card only) doesn't.
        assertTrue(leftIn(join) + join.width > c.measuredWidth - px(16f))
        // The row and the rows around it, up to the player (the card's width), keep what spills out.
        var p: View = (browse.parent as View).parent as View
        while (p.parent !== c) {
            assertFalse("${p.javaClass.simpleName} clips its children", (p as ViewGroup).clipChildren)
            p = p.parent as View
        }
        // The player itself, which holds the row inside its 16 px padding: HA's `.player` doesn't clip, and the device
        // run's w150 idle card (2026-12-02) drew the join icon cut in half at the padding's edge while it did.
        assertFalse("the player clips at its padding", (p as ViewGroup).clipToPadding)
        assertFalse("the player clips the rows to their bounds, which end at its padding", p.clipChildren)
        // With room to spare the end buttons sit at the row's right edge, as `.start { flex-grow: 1 }` puts them.
        val wide = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        measureAt(wide, 498)
        fun wideLeft(v: View): Int { var x = 0; var q: View = v; while (q !== wide) { x += q.left; q = q.parent as View }; return x }
        val wideJoin = all(wide).single { it.contentDescription == "Join" }
        // Inside the card's 1 px border and the player's 16 px padding.
        assertEquals((wide.measuredWidth - px(16f) - 1).toLong(), (wideLeft(wideJoin) + wideJoin.width).toLong())
    }

    /**
     * The player itself clips nothing either: HA's `.player` has no `overflow` rule, only `ha-card` hides what spills.
     * The device run's w150 `media-control` (run 46932897871) had Vitro's join icon cut 3 device px short at the
     * player's 16 px padding, which a LinearLayout clips its children to by default.
     */
    @Test
    fun thePlayerLetsTheEndButtonsDrawIntoItsPadding() {
        val dp = activity.resources.displayMetrics.density
        fun px(css: Float) = Math.round(css * dp)
        val c = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
        measureAt(c, 150)
        val join = all(c).single { it.contentDescription == "Join" }
        var p: View = join.parent as View
        while (p.parent !== c) p = p.parent as View
        val player = p as ViewGroup
        fun leftIn(v: View): Int { var x = 0; var q: View = v; while (q !== c) { x += q.left; q = q.parent as View }; return x }
        // The join button reaches into the player's right padding...
        assertTrue(leftIn(join) + join.width > player.width - player.paddingRight)
        // ...and the player draws it there.
        assertFalse("the player clips to its padding", player.clipToPadding)
        assertFalse("the player clips its children", player.clipChildren)
        // Still inside the card, which clips at its own edge as `ha-card { overflow: hidden }` does.
        assertTrue(leftIn(join) + join.width <= c.measuredWidth)
        assertEquals(px(44f), join.width)
    }

    /**
     * hui-media-control-card's styles: `ha-icon-button.browse-media, ha-icon-button.join-media { --mdc-icon-size: 24px }`,
     * then `.narrow ha-icon-button { --mdc-icon-size: 28px }` (as specific, and later), and only
     * `.narrow ha-icon-button.browse-media { --mdc-icon-size: 24px }` takes browse back. A narrow player's join icon is
     * 28 px: the device run's HA drew it 42 device px tall at w324 (Vitro 36), 36 at w150 and w672 (run 46932897871).
     */
    @Test
    fun theJoinIconIs28PxOnlyInANarrowPlayer() {
        val dp = activity.resources.displayMetrics.density
        fun px(css: Float) = Math.round(css * dp)
        for ((width, joinIcon, button) in listOf(Triple(324, 28f, 40f), Triple(349, 28f, 40f), Triple(150, 24f, 44f), Triple(299, 24f, 44f), Triple(498, 24f, 44f))) {
            val c = card(player("idle", 8321599, mapOf("media_content_type" to "music")))
            measureAt(c, width)
            val join = all(c).single { it.contentDescription == "Join" } as ViewGroup
            val browse = all(c).single { it.contentDescription == "Browse media" } as ViewGroup
            assertEquals("join's icon at $width", px(joinIcon), join.getChildAt(0).layoutParams.width)
            assertEquals("join's icon at $width", px(joinIcon), join.getChildAt(0).layoutParams.height)
            assertEquals("browse's icon at $width", px(24f), browse.getChildAt(0).layoutParams.width)
            assertEquals("join at $width", px(button), join.layoutParams.width)
        }
    }

    /**
     * A name that wraps stacks its 22.4 px lines as GeckoView does: unrounded, each baseline on the device px nearest
     * its exact place. At 1.5x, 33.6 px lines are 34 + 33 px tall (HA's 150 px card: "Speaker" 33 px under "Living
     * Room", the controls and the card's bottom a px higher than 34 + 34 put them, run 46932897871).
     */
    @Test
    @Config(qualifiers = "hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aWrappedNameStacksItsLinesAsGeckoViewDoes() {
        assertEquals(1.5f, activity.resources.displayMetrics.density, 0f)
        val c = card(player("idle", 8321599, mapOf("friendly_name" to "Living Room Speaker", "media_content_type" to "music")))
        measureAt(c, 150)
        val name = all(c).filterIsInstance<TextView>().single { it.text.toString() == "Living Room Speaker" }
        assertEquals(2, name.lineCount)
        // Two lines of 33.6 px: 67 px, not 68.
        assertEquals(67, name.layout.height)
        assertEquals(67, name.height)
        // Each baseline where GeckoView snaps it: the line's exact top plus GeckoView's split, rounded.
        val fm = name.paint.fontMetrics
        val above = dev.glassworks.engine.vitro.cards.CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, name.textSize, 33.6f)
        assertEquals(Math.round(above), name.layout.getLineBaseline(0))
        assertEquals(Math.round(33.6f + above), name.layout.getLineBaseline(1))
    }

    @Test
    fun anUnavailablePlayerShowsOnlyItsName() {
        val c = card(player("unavailable", 8321599))
        assertEquals(listOf("Lounge"), texts(c))
        assertEquals(listOf("More info"), buttons(c))
    }
}
