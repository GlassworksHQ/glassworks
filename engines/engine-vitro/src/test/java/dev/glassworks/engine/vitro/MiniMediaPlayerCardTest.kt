/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MmpConfig
import dev.glassworks.engine.vitro.cards.MmpPlayer
import dev.glassworks.engine.vitro.cards.MmpProgressBar
import dev.glassworks.engine.vitro.cards.MmpSlider
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Native mini-media-player's controls, each checked against the service mini-media-player 1.16.12 calls for it
 * (src/model.ts:245-367, src/components/mediaControls.js, powerstrip.js), and the card tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
// Real text measures: the card's flex rows size the info by its text, as the page does.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniMediaPlayerCardTest {
    @get:Rule val pictures = PictureLoads()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    data class Call(val service: String, val data: JSONObject)

    private val calls = ArrayList<Call>()
    private val actions = ArrayList<String>()

    private fun context(store: EntityStore) = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += Call("$domain.$service", data ?: JSONObject()) },
        navigate = { actions += "navigate:$it" },
        openMoreInfo = { actions += "more-info:$it" },
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val playing = arrayOf<Pair<String, Any?>>(
        "volume_level" to 0.31, "is_volume_muted" to false, "shuffle" to false, "repeat" to "off", "supported_features" to 152511,
        "media_title" to "Evening Tide", "media_artist" to "The Placeholder Trio", "media_duration" to 245, "media_position" to 92,
        "media_position_updated_at" to "2026-11-12T16:07:00+00:00",
    )

    private fun entity(state: String, vararg attrs: Pair<String, Any?>) =
        EntityState("media_player.den", state, mapOf<String, Any?>("friendly_name" to "Den Speaker") + attrs)

    private fun card(store: EntityStore, extra: String = ""): MiniMediaPlayerCardView = MiniMediaPlayerCardView(
        context(store),
        LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"$extra}""")),
    ).also { ShadowLooper.idleMainLooper() }

    private fun store(s: EntityState) = EntityStore().apply { putLocal(s) }

    private fun View.all(): List<View> {
        val out = arrayListOf(this)
        if (this is ViewGroup) for (i in 0 until childCount) out += getChildAt(i).all()
        return out
    }

    private fun View.find(description: String): View? =
        all().firstOrNull { it.contentDescription?.toString() == description && it.visibility == View.VISIBLE }

    private fun View.click(description: String): Call {
        val v = find(description)
        assertNotNull("no visible '$description' in ${all().filter { it.visibility == View.VISIBLE }.mapNotNull { it.contentDescription }}", v)
        val before = calls.size
        assertTrue(v!!.performClick())
        assertEquals("one call for '$description'", before + 1, calls.size)
        return calls.last()
    }

    private fun Call.entity() = data.optString("entity_id")

    @Test
    fun playPauseNextPreviousAndStop() {
        val v = card(store(entity("playing", *playing)), """, "hide": {"play_stop": false}""")
        // mediaControls.js renderPlayButtons: one button. Send the command its glyph promises (#5198).
        v.click("Pause").let { assertEquals("media_player.media_pause", it.service); assertEquals("media_player.den", it.entity()) }
        assertEquals("media_player.media_next_track", v.click("Next track").service)
        assertEquals("media_player.media_previous_track", v.click("Previous track").service)
        // With play_pause shown, the stop button stops (handleStop).
        assertEquals("media_player.media_stop", v.click("Stop").service)
    }

    @Test
    fun aSnapshotBetweenPressAndReleaseCannotReversePlayOrPause() {
        for ((before, after, glyph) in listOf(Triple("playing", "paused", "Pause"), Triple("paused", "playing", "Play"))) {
            val states = store(entity(before, "supported_features" to 152511))
            val card = card(states)
            activity.setContentView(card)
            laidOut(card, 400f)
            val button = requireNotNull(card.find(glyph))
            button.draw(android.graphics.Canvas())
            fun touch(action: Int) {
                val event = MotionEvent.obtain(0, 10, action, button.width / 2f, button.height / 2f, 0)
                try { assertTrue(button.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            // One update arrives under the finger. The other has rebound the icon but has not drawn yet.
            if (glyph == "Pause") touch(MotionEvent.ACTION_DOWN)
            states.putLocal(entity(after, "supported_features" to 152511))
            ShadowLooper.idleMainLooper()
            if (glyph == "Play") touch(MotionEvent.ACTION_DOWN)
            assertEquals(if (glyph == "Play") "Pause" else "Play", button.contentDescription)
            touch(MotionEvent.ACTION_UP)
            ShadowLooper.idleMainLooper()
            assertEquals("media_player.media_" + glyph.lowercase(), calls.single().service)
            calls.clear()
        }
    }

    @Test
    fun aPlayGlyphSendsPlayForEveryNonPlayingStateThatShowsIt() {
        for (state in listOf("paused", "buffering", "on", "idle", "standby")) {
            val card = card(store(entity(state, "supported_features" to 152511)))
            assertEquals(state, "media_player.media_play", card.click("Play").service)
        }
    }

    @Test
    fun withPlayPauseHiddenStopPlaysOrStops() {
        // mediaControls.js:258-260 and model.ts:290-293 playStop: play when not playing, else stop.
        val p = card(store(entity("paused", *playing)), """, "hide": {"play_pause": true, "play_stop": false}""")
        assertEquals("media_player.media_play", p.click("Play").service)
        val s = card(store(entity("playing", *playing)), """, "hide": {"play_pause": true, "play_stop": false}""")
        assertEquals("media_player.media_stop", s.click("Stop").service)
    }

    @Test
    fun anAssumedStatePlayerHasPlayAndPause() {
        val v = card(store(entity("playing", *playing, "assumed_state" to true)))
        assertEquals("media_player.media_play", v.click("Play").service)
        assertEquals("media_player.media_pause", v.click("Pause").service)
    }

    @Test
    fun powerTogglesByDefaultOrTurnsOnAndOff() {
        // config.ts:33 `toggle_power: true` and model.ts:245-249.
        assertEquals("media_player.toggle", card(store(entity("playing", *playing))).click("Power").service)
        val st = store(entity("playing", *playing))
        val v = card(st, """, "toggle_power": false""")
        assertEquals("media_player.turn_off", v.click("Power").service)
        st.putLocal(entity("off"))
        ShadowLooper.idleMainLooper()
        assertEquals("media_player.turn_on", v.click("Power").service)
    }

    @Test
    fun muteSendsTheOppositeOfTheCurrentMute() {
        val v = card(store(entity("playing", *playing)))
        v.click("Mute").let {
            assertEquals("media_player.volume_mute", it.service)
            assertTrue(it.data.getBoolean("is_volume_muted"))
        }
        val m = card(store(entity("playing", *playing, "is_volume_muted" to true)))
        assertFalse(m.click("Unmute").data.getBoolean("is_volume_muted"))
    }

    @Test
    fun theSliderSetsTheVolumeInItsSteps() {
        val v = card(store(entity("playing", *playing)))
        val slider = v.all().filterIsInstance<MmpSlider>().single()
        // A key moves it one step (1 %) and sends `volume_set` with the volume in 0..1 (handleVolumeChange).
        assertTrue(slider.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        slider.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        val call = calls.last()
        assertEquals("media_player.volume_set", call.service)
        assertEquals(0.32, call.data.getDouble("volume_level"), 1e-9)
        assertEquals("media_player.den", call.entity())
        // Muted, the slider is disabled (`?disabled=${muted}`) and doesn't move.
        val m = card(store(entity("playing", *playing, "is_volume_muted" to true)))
        val ms = m.all().filterIsInstance<MmpSlider>().single()
        val before = calls.size
        ms.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(before, calls.size)
    }

    @Test
    fun fineVolumeButtonsAndArrowKeysPreserveTheStep() {
        for (step in listOf(0.001, 1e-9)) {
            val player = store(entity("playing", *playing))
            val buttons = card(player, """, "volume_stateless": true, "volume_step": $step""")
            for ((direction, sign) in listOf("up" to 1, "down" to -1)) {
                val call = buttons.click("Volume $direction")
                assertEquals("media_player.volume_set", call.service)
                assertEquals(0.31 + sign * step / 100, call.data.getDouble("volume_level"), 1e-14)
            }
            val slider = card(player, """, "volume_step": $step""").all().filterIsInstance<MmpSlider>().single()
            val right = KeyEvent.KEYCODE_DPAD_RIGHT
            assertTrue(slider.onKeyDown(right, KeyEvent(KeyEvent.ACTION_DOWN, right)))
            assertTrue(slider.onKeyUp(right, KeyEvent(KeyEvent.ACTION_UP, right)))
            assertEquals(0.31 + step / 100, calls.last().data.getDouble("volume_level"), 1e-14)
        }
    }

    private fun volumeSlider(step: Double, options: String = ""): MmpSlider {
        val v = card(store(entity("playing", *playing)), """, "volume_step": $step$options""")
        return laidOut(v, 500f).all().filterIsInstance<MmpSlider>().single()
    }

    private fun MmpSlider.press(key: Int) {
        assertTrue(onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
        assertTrue(onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key)))
    }

    @Test fun volumeKeysSnapFromTheMinimumAndReadTheLivePercentage() {
        val slider = volumeSlider(0.00009)
        slider.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(0.3100005, calls.last().data.getDouble("volume_level"), 1e-14)
        assertEquals("31.00005%", slider.createAccessibilityNodeInfo().stateDescription.toString())
        slider.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(0.3099996, calls.last().data.getDouble("volume_level"), 1e-14)
        val limited = volumeSlider(0.001, """, "min_volume": 30.999, "max_volume": 31.001""")
        limited.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(0.30999, calls.last().data.getDouble("volume_level"), 1e-14)
        assertFalse(limited.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
    }

    @Test fun talkBackScrollMovesOneVolumeStepEvenWhenTheRangeIndexStaysPut() {
        for ((step, text) in listOf(0.001 to "31.001%", 1e-9 to "31.000000001%")) {
            for (sign in listOf(1, -1)) {
                val slider = volumeSlider(step)
                val action = if (sign > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                val before = calls.size
                assertTrue(slider.performAccessibilityAction(action, null))
                assertEquals(before + 1, calls.size)
                assertEquals(0.31 + sign * step / 100, calls.last().data.getDouble("volume_level"), 1e-14)
                if (sign > 0) assertEquals(text, slider.createAccessibilityNodeInfo().stateDescription.toString())
            }
        }
    }

    @Test fun draggingSnapsToAnInteriorFineStep() {
        for ((step, expected) in listOf(0.001 to 0.32123, 0.00009 to 0.3212343)) {
            val slider = volumeSlider(step)
            val inset = 8f * activity.resources.displayMetrics.density
            val x = inset + (slider.width - 2 * inset) * 0.3212342f
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 5, action, if (action == MotionEvent.ACTION_DOWN) inset else x, slider.height / 2f, 0)
                try { assertTrue(slider.onTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals(expected, calls.last().data.getDouble("volume_level"), 1e-14)
        }
    }

    @Test fun touchingTheEndOfTheTrackKeepsAnOffGridMaximum() {
        val slider = volumeSlider(0.00009)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 5, action, slider.width - 1f, slider.height / 2f, 0)
            try { assertTrue(slider.onTouchEvent(event)) } finally { event.recycle() }
        }
        assertEquals(1.0, calls.single().data.getDouble("volume_level"), 0.0)
        assertEquals("100%", slider.createAccessibilityNodeInfo().stateDescription.toString())
    }

    @Test fun talkBackSetsAnOffGridMaximumExactly() {
        val slider = volumeSlider(0.00009)
        val args = android.os.Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, slider.createAccessibilityNodeInfo().rangeInfo.max)
        }
        assertTrue(slider.performAccessibilityAction(android.R.id.accessibilityActionSetProgress, args))
        assertEquals(1.0, calls.single().data.getDouble("volume_level"), 0.0)
        assertEquals(100.0, slider.value, 0.0)
    }

    @Test fun theNextStepStartsAtThePreciseVolumeReportedByHa() {
        val player = store(entity("playing", *playing))
        val v = card(player, """, "volume_step": 0.001""")
        val slider = v.all().filterIsInstance<MmpSlider>().single()
        slider.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val reported = calls.single().data.getDouble("volume_level")
        assertEquals(0.31001, reported, 1e-14)
        player.putLocal(entity("playing", *playing, "volume_level" to reported))
        ShadowLooper.idleMainLooper()
        slider.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(0.31002, calls.last().data.getDouble("volume_level"), 1e-14)
    }

    @Test
    fun statelessVolumeStepsUpAndDown() {
        // model.ts:317-336: `volume_up` / `volume_down`, or with `volume_step` a `volume_set` that far, kept in 0..1.
        val v = card(store(entity("playing", *playing)), """, "volume_stateless": true""")
        assertEquals("media_player.volume_up", v.click("Volume up").service)
        assertEquals("media_player.volume_down", v.click("Volume down").service)
        val s = card(store(entity("playing", *playing)), """, "volume_stateless": true, "volume_step": 5""")
        s.click("Volume up").let { assertEquals("media_player.volume_set", it.service); assertEquals(0.36, it.data.getDouble("volume_level"), 1e-9) }
        s.click("Volume down").let { assertEquals(0.26, it.data.getDouble("volume_level"), 1e-9) }
        val top = card(store(entity("playing", *playing, "volume_level" to 0.98)), """, "volume_stateless": true, "volume_step": 5""")
        assertEquals(1.0, top.click("Volume up").data.getDouble("volume_level"), 1e-9)
    }

    @Test
    fun shuffleAndRepeat() {
        val extra = """, "hide": {"shuffle": false, "repeat": false}"""
        assertTrue(card(store(entity("playing", *playing)), extra).click("Shuffle").data.getBoolean("shuffle"))
        // model.ts:268-274: off, all, one, off.
        for ((now, next) in listOf("off" to "all", "all" to "one", "one" to "off")) {
            val c = card(store(entity("playing", *playing, "repeat" to now)), extra).click("Repeat")
            assertEquals("media_player.repeat_set", c.service)
            assertEquals(next, c.data.getString("repeat"))
        }
    }

    @Test
    fun jumpSeeksWithinTheTrack() {
        // model.ts:339-344: the position moved by `jump_amount` (10 s by default), kept between 0 and the duration.
        val v = card(store(entity("paused", *playing)), """, "hide": {"jump": false}""")
        assertEquals(102.0, v.click("Fast forward").data.getDouble("seek_position"), 1e-9)
        assertEquals("media_player.media_seek", calls.last().service)
        assertEquals(82.0, v.click("Rewind").data.getDouble("seek_position"), 1e-9)
        val end = card(store(entity("paused", *playing, "media_position" to 240)), """, "hide": {"jump": false}, "jump_amount": 30""")
        assertEquals(245.0, end.click("Fast forward").data.getDouble("seek_position"), 1e-9)
    }

    @Test
    fun replaceMuteSwapsTheMuteButton() {
        val state = entity("playing").let { it.copy(attributes = it.attributes + playing) }
        assertEquals("media_player.media_pause", card(store(state), """, "replace_mute": "play_pause", "hide": {"controls": true}""").click("Pause").service)
        assertEquals("media_player.media_stop", card(store(state), """, "replace_mute": "stop", "hide": {"controls": true}""").click("Stop").service)
        assertEquals("media_player.media_next_track", card(store(state), """, "replace_mute": "next", "hide": {"controls": true}""").click("Next track").service)
    }

    @Test
    fun theIdleViewPlaysAPausedPlayer() {
        // powerstrip.js renderIdleView: a paused player in the idle view gets a play button.
        val v = card(store(entity("paused", *playing)), """, "idle_view": {"when_paused": true}""")
        assertEquals("media_player.media_play", v.click("Play").service)
        assertTrue(v.find("Next track") == null)
    }

    @Test
    fun theSourceMenuSelectsAnotherSource() {
        val v = card(store(entity("playing", *playing, "source_list" to listOf("Radio", "Turntable"), "source" to "Radio")))
        activity.setContentView(v)
        val button = v.find("Source: Radio")
        assertNotNull(button)
        button!!.performClick()
        val menu = activity.shownDropdown()
        // dropdown.js onChange: the selected source sends nothing; another one `select_source` (model.ts:276-278).
        val before = calls.size
        menu.dropdownRows()[0].performClick()
        assertEquals(before, calls.size)
        button.performClick()
        activity.shownDropdown().dropdownRows()[1].performClick()
        assertEquals("media_player.select_source", calls.last().service)
        assertEquals("Turntable", calls.last().data.getString("source"))
    }

    @Test
    fun aNullSourceIsAnEmptyMenuItemThatSelectsNull() {
        // A `source_list` entry that's null (#1666): dropdown.js draws an item with no label (its label span only when
        // `item.name` is set), never the text "null"; picking it sends sourceMenu.ts's `id`, null, to select_source.
        val v = card(store(entity("playing", *playing, "source_list" to listOf("Radio", null), "source" to "Radio")))
        activity.setContentView(v)
        v.find("Source: Radio")!!.performClick()
        val menu = activity.shownDropdown()
        assertEquals(listOf("Radio", ""), menu.dropdownRows().map { it.contentDescription.toString() })
        menu.dropdownRows()[1].performClick()
        assertEquals("media_player.select_source", calls.last().service)
        assertTrue("source is null: ${calls.last().data}", calls.last().data.has("source") && calls.last().data.isNull("source"))
    }

    @Test
    fun theCardTapOpensMoreInfo() {
        val v = card(store(entity("playing", *playing)))
        assertTrue(v.performClick())
        assertEquals("more-info:media_player.den", actions.last())
    }

    @Test
    fun theMediaLineAndTheName() {
        val v = card(store(entity("playing", *playing)), """, "name": "Den"""")
        val texts = v.all().filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertTrue(texts.toString(), "Den" in texts)
        // style.ts:373-378: the attributes joined by " - ".
        assertTrue(texts.toString(), "Evening Tide - The Placeholder Trio" in texts)
    }

    @Test
    fun syncVolumeSetsEachMemberWithItsOffset() {
        val raw = JSONObject(
            """{"entity": "media_player.den", "speaker_group": {"sync_volume": true, "entities": [
                {"entity_id": "media_player.den"}, {"entity_id": "media_player.kitchen", "volume_offset": 10}]}}""",
        )
        val p = MmpPlayer(entity("playing", "group_members" to listOf("media_player.den", "media_player.kitchen", "media_player.attic")), MmpConfig(raw))
        val calls = p.setVolume(0.95)
        assertEquals(listOf("media_player.den", "media_player.kitchen"), calls.map { it.data.getString("entity_id") })
        assertEquals(0.95, calls[0].data.getDouble("volume_level"), 1e-9)
        assertEquals(1.0, calls[1].data.getDouble("volume_level"), 1e-9)
        assertEquals(listOf("media_player.den", "media_player.kitchen", "media_player.attic"), p.toggleMute().map { it.data.getString("entity_id") })
    }

    @Test
    fun timesAreWrittenAsTheCardWritesThem() {
        assertEquals("02:32", MmpPlayer.time(152.4))
        assertEquals("01:02:03", MmpPlayer.time(3723.0))
        assertEquals("01:33", MmpPlayer.time(-93.0))
    }

    // ---- device parity run 47921266114 (#1638) ----

    /** Lays [v] out [cssWidth] CSS px wide. */
    private fun laidOut(v: View, cssWidth: Float): View {
        val dp = activity.resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.measure(View.MeasureSpec.makeMeasureSpec((cssWidth * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    /**
     * #1666: the entity icon is `--mdc-icon-size: calc(var(--mmp-unit) * 0.6)`, as the strip's buttons are, centered in
     * its circle. HA's page (tools/vitro-parity/debug/mini-media-probe.mjs, w324, `artwork: none`): the glyph 24 px at
     * x 25 at scale 1, 30 px at x 27 at scale 1.25 (its circle 40 and 50 px at x 17), from the card's edge.
     */
    @Test
    fun theEntityIconIsSixTenthsOfAUnitAtEveryScale() {
        val dp = activity.resources.displayMetrics.density
        for ((scale, size, x) in listOf(Triple("", 24f, 25f), Triple(""", "scale": 1.25""", 30f, 27f))) {
            // With a picture too, as the corpus's player has: `artwork: none` draws the icon all the same.
            val v = laidOut(card(store(entity("playing", *playing, "entity_picture" to "/local/album.png")), """, "artwork": "none"$scale"""), 324f) as ViewGroup
            val icon = (0 until v.childCount).map(v::getChildAt).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
            assertEquals("scale '$scale': its width", size * dp, icon.width.toFloat(), 1f)
            assertEquals("scale '$scale': its height", size * dp, icon.height.toFloat(), 1f)
            assertEquals("scale '$scale': its left", x * dp, icon.left.toFloat(), 1f)
        }
    }

    @Test
    fun aShrunkButtonKeepsItsIconWhereItsInnerButtonCentersIt() {
        // Collapsed, the power button shrinks to its 40 px unit; HA's inner button stays 48 px, its icon 12 px in
        // (mini-media-player-hide-volume and -hide-controls, shape SSIM 0.05 at w498).
        val v = laidOut(card(store(entity("playing", *playing)), """, "hide": {"volume": true}"""), 500f)
        val dp = activity.resources.displayMetrics.density
        val power = v.find("Power") as ViewGroup
        assertEquals(40f * dp, power.width.toFloat(), 1f)
        assertEquals(Math.round(12f * dp), power.getChildAt(0).left)
    }

    @Test
    fun aMutedSliderStillDrawsItsThumb() {
        // GeckoView draws a disabled slider's thumb at half opacity (mini-media-player-muted, SSIM 0.24 at every width).
        val v = laidOut(card(store(entity("playing", *playing, "is_volume_muted" to true))), 500f)
        val s = v.all().filterIsInstance<MmpSlider>().single()
        val bmp = android.graphics.Bitmap.createBitmap(s.width, s.height, android.graphics.Bitmap.Config.ARGB_8888)
        s.draw(android.graphics.Canvas(bmp))
        val dp = activity.resources.displayMetrics.density
        // The thumb's middle, 31 % along the track, above the track's 2 px half-height.
        val x = (8f * dp + (s.width - 16f * dp) * 0.31f).toInt()
        val y = (s.height / 2f - 5f * dp).toInt()
        assertTrue("no thumb at ($x, $y)", android.graphics.Color.alpha(bmp.getPixel(x, y)) > 0)
    }

    @Test
    fun aMutedSliderFadesAsOneLayerSoTrackDoesNotShowThroughKnob() {
        // #4274: fading track, fill and thumb individually makes the track bleed through the knob and lightens the fill.
        val v = laidOut(card(store(entity("playing", *playing, "is_volume_muted" to true))), 500f)
        val s = v.all().filterIsInstance<MmpSlider>().single()
        val bmp = android.graphics.Bitmap.createBitmap(s.width, s.height, android.graphics.Bitmap.Config.ARGB_8888)
        s.draw(android.graphics.Canvas(bmp))
        val dp = activity.resources.displayMetrics.density
        val x = (8f * dp + (s.width - 16f * dp) * 0.31f).toInt()
        val cy = s.height / 2
        val knobTop = bmp.getPixel(x, (cy - 5f * dp).toInt())
        val knobCenter = bmp.getPixel(x, cy)
        val filledTrack = bmp.getPixel((8f * dp + 12f * dp).toInt(), cy)
        assertEquals("track must not bleed through muted knob", knobTop, knobCenter)
        assertEquals("muted filled track must match muted knob color", knobTop, filledTrack)
    }

    @Test
    fun aShortLineHoldsOnlyItsPartsCharacters() {
        // The " - " between the parts is each span's `::before`, not text: the device run read the page's cut line as
        // "Evening TideThe Placeholder T…" (mini-media-player-hide-controls, -idle-view-paused, s-…-info-short).
        val v = laidOut(card(store(entity("playing", *playing)), """, "hide": {"volume": true}"""), 324f)
        val media = v.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }
        assertEquals("Evening TideThe Placeholder Trio", media.text.toString())
        assertEquals("Evening Tide - The Placeholder Trio", media.contentDescription)
        // A short line that fits reads part by part, as the page's spans: "Evening Tide" and "The Placeholder Trio"
        // (s-mini-media-player-info-short w498 and w672, device run 47953829703: Vitro read "Evening TideThe Placeholder
        // Trio" there).
        // and mini-media-player-short-name-icon, the same at both widths.
        val shortNameIcon = """, "info": "short", "name": "Kitchen radio", "icon": "mdi:radio", "artwork": "none""""
        for (extra in listOf(""", "info": "short"""", shortNameIcon)) for (w in listOf(498f, 672f)) {
            val f = laidOut(card(store(entity("playing", *playing)), extra), w)
            assertEquals("$extra at $w", "Evening Tide - The Placeholder Trio", f.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }.text.toString())
        }
        // A wrapping line keeps its separators as text, where it breaks after the dash as the page does.
        val w = laidOut(card(store(entity("playing", *playing))), 500f)
        assertTrue(w.all().filterIsInstance<TextView>().any { it.text.toString() == "Evening Tide - The Placeholder Trio" })
    }

    @Test
    fun aShortLineTooNarrowForALetterAndTheEllipsisIsClipped() {
        // GeckoView draws no lone "…": the 12 px info of a 150 px card shows "Ev" (s-mini-media-player-info-short w150).
        val v = laidOut(card(store(entity("playing", *playing)), """, "info": "short""""), 150f)
        val media = v.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }
        assertEquals(null, media.ellipsize)
        val wide = laidOut(card(store(entity("playing", *playing)), """, "info": "short""""), 500f)
        assertEquals(android.text.TextUtils.TruncateAt.END, wide.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }.ellipsize)
    }

    @Test
    fun controlsWiderThanTheCardSpillPastIt() {
        // `ha-card { overflow: visible }`: at 150 px the stateless level and the volume group run past the card, over the
        // next one (mini-media-player-stateless-level w150: "31%" missing in Vitro).
        val narrow = laidOut(card(store(entity("playing", *playing)), """, "volume_stateless": true, "hide": {"volume_level": false}"""), 150f) as CardSurface
        assertTrue(narrow.contentSpills)
        val wide = laidOut(card(store(entity("playing", *playing))), 500f) as CardSurface
        assertFalse(wide.contentSpills)
    }

    @Test
    fun aShortLineThatFitsIsNotCut() {
        // The info is as wide as the media line's one-line width, so the drawn line must fit it exactly: the device run
        // (47935915945) had "Evening TideThe Placeholder Tr…" where the page shows the whole line (hide-volume w672,
        // hide-controls w672, short-name-icon w498 and w672), the separators' whole-pixel widths over the line's measure.
        org.robolectric.RuntimeEnvironment.setQualifiers("+hdpi")
        val short = """, "info": "short", "name": "Kitchen radio", "icon": "mdi:radio", "artwork": "none""""
        // The device run's cases: a 498 px collapsed card narrows the info below the line's width (the page cuts it too).
        for ((extra, w) in listOf(""", "hide": {"volume": true}""" to 672f, """, "hide": {"controls": true}""" to 672f, short to 498f, short to 672f,
            // s-mini-media-player-info-short (the branch sweep's: the thumbnail, its own name)
            """, "info": "short"""" to 498f, """, "info": "short"""" to 672f)) {
            run {
                val v = laidOut(card(store(entity("playing", *playing)), extra), w)
                val media = v.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }
                assertEquals("$extra at $w: cut (view ${media.width}, layout ${media.layout.width}, desired ${android.text.Layout.getDesiredWidth(media.text, media.paint)}, " +
                    "line ${media.layout.getLineWidth(0)}, ellipsize ${media.ellipsize})", 0, media.layout.getEllipsisCount(0))
            }
        }
    }

    @Test
    fun aNameTooNarrowForALetterAndTheEllipsisIsClipped() {
        // GeckoView draws no lone "…": the 12 px info of a 150 px card shows "Re" of "Reading Lamp", clipped
        // (s-mini-media-player-name-reading-lamp w150, where Vitro's cut kept "R").
        val v = laidOut(card(store(entity("playing", *playing)), """, "name": "Reading Lamp""""), 150f)
        val name = v.all().filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Reading Lamp" }
        assertTrue(name.clip)
        // Cut bare, it says where GeckoView lays each char out (its advances), for a reader to decide the edge letter.
        assertNotNull((name as dev.glassworks.engine.vitro.ui.ExactTextClip).drawnX(1))
        val wide = laidOut(card(store(entity("playing", *playing)), """, "name": "Reading Lamp""""), 500f)
        val wideName = wide.all().filterIsInstance<dev.glassworks.engine.vitro.ui.GeckoCutText>().single { it.text.toString() == "Reading Lamp" }
        assertFalse(wideName.clip)
        assertEquals(null, (wideName as dev.glassworks.engine.vitro.ui.ExactTextClip).drawnX(1))
    }

    @Test
    fun aThrowingTickShowsTheErrorCardAndStops() {
        // The progress tick reposts itself from the main looper, outside the card's guards (#1638 review): a throw from
        // updateProgress must show HA's error card in the card's place, not end the app, and the tick must stop.
        var boom = false
        var reads = 0
        val st = store(entity("playing", *playing))
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = st, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
            callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            now = { reads++; if (boom) throw IllegalStateException("clock gone") else System.currentTimeMillis() },
        )
        val v = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"}""")))
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        boom = true
        ShadowLooper.idleMainLooper(1_100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNotNull("the card shows its error card", v.failure)
        val after = reads
        ShadowLooper.idleMainLooper(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("the tick stopped", after, reads)
    }

    @Test
    fun aWordWiderThanTheLineBreaksBetweenLettersAsManyAsFit() {
        // `.entity__info__media { word-break: break-word }` (style.ts:317-324): words wrap at spaces, and only a word
        // wider than the line on its own breaks between letters, each line holding as many as fit
        // (mini-media-player-long-title w150). A 324 px card's info is 186 px wide; "Supercalifragilisticexpialidocious" is
        // wider than that in any Roboto.
        org.robolectric.RuntimeEnvironment.setQualifiers("+hdpi")
        val v = laidOut(card(store(entity("playing", *playing, "media_title" to "Supercalifragilisticexpialidocious and more",
            "media_artist" to "Trio"))), 324f)
        val media = v.all().filterIsInstance<TextView>().single { it.contentDescription?.startsWith("Supercali") == true }
        val l = media.layout
        val box = (media.width - media.totalPaddingLeft - media.totalPaddingRight).toFloat()
        val lines = (0 until l.lineCount).map { media.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim() }
        val word = "Supercalifragilisticexpialidocious"
        // The word's pieces, in order, each as many letters as fit; its last piece starts the line the rest wraps on.
        var at = 0
        var i = 0
        var tail = ""
        while (at < word.length) {
            val line = lines[i]
            val rest = word.substring(at)
            if (line.startsWith(rest)) { tail = line.substring(rest.length).trim(); at = word.length; i++; break }
            assertTrue("line $i \"$line\" is the word's next letters ($lines)", rest.startsWith(line) && line.isNotEmpty())
            at += line.length
            assertTrue("line $i could hold one more letter ($lines, box $box px)", media.paint.measureText(word, at - line.length, at + 1) > box)
            i++
        }
        assertTrue("the word was broken ($lines)", i > 1)
        assertEquals("the words after it wrap at spaces ($lines)", "and more - Trio", (listOf(tail) + lines.drop(i)).filter { it.isNotEmpty() }.joinToString(" "))
    }

    // ---- CodeRabbit review of d355e19 (#1638) ----

    @Test
    fun aTapActionWithoutAnActionDoesNothing() {
        // config.ts:31-35 replaces the `{action: 'more-info'}` default with the supplied object; handleClick.js:10 finds
        // no `action` and does nothing. Absent, the tap still opens More Info.
        val v = card(store(entity("playing", *playing)), """, "tap_action": {"entity": "light.kitchen"}""")
        v.performClick()
        assertTrue(actions.toString(), actions.isEmpty())
        card(store(entity("playing", *playing))).performClick()
        assertEquals("more-info:media_player.den", actions.last())
    }

    @Test
    fun aFailedArtLoadDropsThePreviousTracksArt() {
        val st = store(entity("playing", *playing, "entity_picture" to "about:a.png"))
        val v = card(st)
        val bmp = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        v.onArtLoaded("about:a.png", bmp)
        assertTrue(v.shownArt === bmp)
        // The next track's picture (b.png) fails to load: no art, not the last track's.
        st.putLocal(entity("playing", *playing, "entity_picture" to "about:b.png"))
        ShadowLooper.idleMainLooper()
        v.onArtLoaded("about:b.png", null)
        assertEquals(null, v.shownArt)
    }

    /** A playing card whose clock throws once [boom] says so; [reads] counts the clock's reads. */
    private inner class Clocked {
        var boom = false
        var reads = 0
        val view: MiniMediaPlayerCardView = MiniMediaPlayerCardView(
            VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store(entity("playing", *playing, "entity_picture" to "about:a.png")),
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                now = { reads++; if (boom) throw IllegalStateException("clock gone") else System.currentTimeMillis() },
            ),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"}""")),
        )
    }

    @Test
    fun anArtCompletionRunsUnderTheCardsGuard() {
        // The tick fails first (the card shows its error card); an image that arrives then renders nothing and throws
        // nothing, though the clock still throws.
        val c = Clocked()
        activity.setContentView(c.view)
        ShadowLooper.idleMainLooper()
        c.boom = true
        ShadowLooper.idleMainLooper(1_100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNotNull(c.view.failure)
        val reads = c.reads
        assertFalse(c.view.artArrived("about:a.png", android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)))
        assertEquals(reads, c.reads)
    }

    @Test
    fun aResumeAfterAFailedTickThrowsNothing() {
        // After the tick failed, a resume (culled, then shown) neither catches up nor ticks again: the clock isn't read.
        val c = Clocked()
        activity.setContentView(c.view)
        ShadowLooper.idleMainLooper()
        c.boom = true
        ShadowLooper.idleMainLooper(1_100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNotNull(c.view.failure)
        val reads = c.reads
        c.view.setCulled(true)
        c.view.setCulled(false)
        ShadowLooper.idleMainLooper(5_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(reads, c.reads)
    }

    @Test
    fun aHealthyResumeCatchesUpUnderTheGuard() {
        // A card whose clock throws only once it's culled: the resume's catch-up shows the error card, not a crash.
        val c = Clocked()
        activity.setContentView(c.view)
        ShadowLooper.idleMainLooper()
        c.view.setCulled(true)
        c.boom = true
        c.view.setCulled(false)
        assertNotNull(c.view.failure)
    }

    @Test
    fun anUnreadablePositionTimeSeeksNowhere() {
        // model.ts:189-195: an unparseable `media_position_updated_at` makes the progress NaN; the jump sends nothing
        // rather than a NaN `seek_position`, and the times read as getProgress.ts writes NaN.
        val v = card(store(entity("playing", *playing, "media_position_updated_at" to "not a time")), """, "hide": {"jump": false}""")
        val before = calls.size
        v.find("Fast forward")!!.performClick()
        assertEquals(before, calls.size)
        assertEquals(null, v.failure)
        assertEquals("NaN:NaN:NaN", MmpPlayer.time(Double.NaN))
    }

    @Test
    fun aMuteMidDragEndsTheDragAndTheSliderFollowsTheVolume() {
        val v = laidOut(card(store(entity("playing", *playing))), 500f)
        val s = v.all().filterIsInstance<MmpSlider>().single()
        val y = s.height / 2f
        s.onTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, s.width * 0.9f, y, 0))
        // Muted mid-drag: the drag ends, the rest of the gesture sends nothing.
        s.bind(0.0, 100.0, 1.0, 31.0, disabled = true, label = "Volume")
        s.bind(0.0, 100.0, 1.0, 31.0, disabled = false, label = "Volume")
        val before = calls.size
        // The ended drag's moves don't move it.
        s.onTouchEvent(android.view.MotionEvent.obtain(0, 5, android.view.MotionEvent.ACTION_MOVE, s.width * 0.8f, y, 0))
        assertEquals(31.0, s.value, 1e-9)
        s.onTouchEvent(android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, s.width * 0.8f, y, 0))
        assertEquals(before, calls.size)
        s.bind(0.0, 100.0, 1.0, 45.0, disabled = false, label = "Volume")
        assertEquals(45.0, s.value, 1e-9)
    }

    @Test
    fun aKeyStepPendingOverAnUpdateIsStillSent() {
        val v = card(store(entity("playing", *playing)))
        val s = v.all().filterIsInstance<MmpSlider>().single()
        s.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        // A track update reports the old volume before the key comes up.
        s.bind(0.0, 100.0, 1.0, 31.0, disabled = false, label = "Volume")
        s.onKeyUp(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("media_player.volume_set", calls.last().service)
        assertEquals(0.32, calls.last().data.getDouble("volume_level"), 1e-9)
    }

    @Test
    fun theProgressBarSeeksWhereItsTapped() {
        // progress.js:56-65, 99-124 and 140-143: a tap on the bar's strip seeks there; the bar takes the tap.
        val v = laidOut(card(store(entity("paused", *playing))), 500f)
        val bar = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpProgressBar>().single()
        val y = bar.height - 2f
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, bar.width / 2f, y, 0))
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, bar.width / 2f, y, 0))
        assertEquals("media_player.media_seek", calls.last().service)
        assertEquals(122.5, calls.last().data.getDouble("seek_position"), 1.0)
        // Above its strip, the touch isn't the bar's.
        assertFalse(bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 20, android.view.MotionEvent.ACTION_DOWN, bar.width / 2f, bar.height / 2f, 0)))
    }

    @Test
    fun aBackwardsVolumeRangeFallsBack() {
        // `min_volume` above `max_volume` routes to the island; an ordered or equal range stays native.
        fun reasons(extra: String) = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"$extra}""")).compat.reasons
        assertTrue(reasons(""", "min_volume": 80, "max_volume": 20""").isNotEmpty())
        assertTrue(reasons(""", "min_volume": 20, "max_volume": 60""").isEmpty())
        assertTrue(reasons(""", "min_volume": 40, "max_volume": 40""").isEmpty())
        // JS Number() semantics (matching vitroCompat.ts mmpNum & upstream config.ts): hex strings parse as numbers
        // while Java float suffixes like "50f" are NaN.
        val backwards = "mini-media-player `min_volume` above `max_volume`"
        assertEquals(96.0, MmpConfig.number("0x60")!!, 1e-9)
        assertTrue(MmpConfig.number("50f")!!.isNaN())
        assertTrue(MmpConfig.number("\u001C10")!!.isNaN())
        assertEquals(0.0, MmpConfig.number("  ")!!, 1e-9)
        assertTrue(backwards in reasons(""", "min_volume": "0x60", "max_volume": 50"""))
        assertFalse(backwards in reasons(""", "min_volume": "50f", "max_volume": 40"""))
    }

    // ---- Neon review of af5eb30 (#1638) ----

    @Test
    fun jsonNullsAreNoValues() {
        // Android's optString writes JSON null as "null" (#1659): a null url or path is no action, a null entity none.
        fun tap(t: String) = MmpConfig(JSONObject("""{"entity": "media_player.den", "tap_action": $t}""")).tapActionJson()
        assertEquals("none", tap("""{"action": "url", "url": null}""").getString("action"))
        assertEquals("none", tap("""{"action": "navigate", "navigation_path": null}""").getString("action"))
        assertEquals("none", tap("""{"action": null}""").getString("action"))
        assertEquals("none", tap("""{"action": ""}""").getString("action"))
        assertEquals("/lounge", tap("""{"action": "navigate", "navigation_path": "/lounge"}""").getString("navigation_path"))
        assertEquals("https://example.com", tap("""{"action": "url", "url": "https://example.com"}""").getString("url_path"))
        assertEquals(null, MmpConfig(JSONObject("""{"entity": null}""")).entity)
        assertEquals("sonos", MmpConfig(JSONObject("""{"entity": "media_player.den", "speaker_group": {"platform": null}}""")).groupPlatform)
        assertEquals(emptyList<Pair<String, Double?>>(), MmpConfig(JSONObject("""{"speaker_group": {"entities": [{"entity_id": null}]}}""")).groupEntities)
    }

    @Test
    fun aNumberNameIsWrittenAsTheTemplateWritesIt() {
        // main.ts:108 `this.config.name || this.player.name`: `name: 2` shows "2".
        val v = card(store(entity("playing", *playing)), """, "name": 2""")
        assertTrue(v.all().filterIsInstance<TextView>().any { it.text.toString() == "2" })
    }

    @Test
    fun aSeekOnATrackShorterThanATenthOfASecondDoesntThrow() {
        // progress.js:140-143: min(max(pos, 0.1), duration), which doesn't throw where 0.1 > duration.
        val v = laidOut(card(store(entity("paused", *playing, "media_duration" to 0.05, "media_position" to 0))), 500f)
        val bar = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpProgressBar>().single()
        val y = bar.height - 2f
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, bar.width / 2f, y, 0))
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, bar.width / 2f, y, 0))
        assertEquals(null, (v as CardSurface).failure)
        assertEquals(0.05, calls.last().data.getDouble("seek_position"), 1e-9)
    }

    @Test
    fun theTimesAreOneLineEachInBoxesWideEnough() {
        // Over many positions, so some time's width rounds down to a fraction under its text.
        org.robolectric.RuntimeEnvironment.setQualifiers("+hdpi")
        for (pos in 0 until 240 step 7) {
            val v = laidOut(card(store(entity("paused", *playing, "media_position" to pos)), """, "hide": {"runtime": false}"""), 500f)
            val times = v.all().filterIsInstance<TextView>().filter { it.text.contains(":") && it.visibility == View.VISIBLE }
            assertEquals(times.map { it.text.toString() }.toString(), 3, times.size)
            for (t in times) {
                assertEquals("\"${t.text}\" on one line", 1, t.layout.lineCount)
                // Its box is its text's width rounded up, never down (where it would wrap or lose its last glyph).
                assertEquals("\"${t.text}\" box", Math.ceil(t.paint.measureText(t.text.toString()).toDouble()).toInt(), t.width)
            }
        }
    }

    /**
     * #1666: over the art, the theme's `--mini-media-player-overlay-*` variables (style.ts:11-15, 42-48, 196-215), as
     * HA's page draws them with a theme that sets them (probed: green text and icons, a blue slider fill and progress,
     * the red overlay over the whole cover and as the slider's track, the full-cover gradient held to its 60 % stop).
     */
    @Test
    fun theThemesOverlayVariablesColorTheCardOverItsArt() {
        val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog.parse(JSONObject("""{"default_theme": "o", "themes": {"o": {
            "mini-media-player-overlay-color": "rgba(200, 0, 0, 0.5)", "mini-media-player-overlay-color-stop": "60%",
            "mini-media-player-overlay-base-color": "rgb(0, 255, 0)", "mini-media-player-overlay-accent-color": "rgb(0, 0, 255)"}}}"""))
        val red = android.graphics.Color.argb(128, 200, 0, 0)
        val green = android.graphics.Color.rgb(0, 255, 0)
        val blue = android.graphics.Color.rgb(0, 0, 255)
        for (artwork in listOf("cover", "full-cover")) {
            val st = store(entity("playing", *playing, "entity_picture" to "about:a.png"))
            val v = MiniMediaPlayerCardView(context(st).withTheme(ThemeResolver.resolve(catalog, true)),
                LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den", "artwork": "$artwork", "hide": {"runtime": false}}""")))
            ShadowLooper.idleMainLooper()
            v.onArtLoaded("about:a.png", whiteArt())
            laidOut(v, 324f)
            val name = v.all().filterIsInstance<TextView>().single { it.text.toString() == "Den Speaker" }
            assertEquals("$artwork: the overlay base color", android.graphics.Color.rgb(0, 255, 0), name.currentTextColor)
            val slider = v.all().filterIsInstance<MmpSlider>().single()
            assertEquals("$artwork: the overlay accent", android.graphics.Color.rgb(0, 0, 255), slider.indicator)
            assertEquals("$artwork: the overlay color as its track (--disabled-color)", red, slider.track)
            val art = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpArtView>().single()
            // Drawn over the white art: the red overlay, half opaque (#1841 review: the pixels, not its fields).
            val tinted = over(red)
            if (artwork == "cover") assertPixel("cover: the overlay over the whole art", tinted, art, art.width / 2, art.height / 2)
            else assertPixel("full-cover: the overlay up to its 60 % stop", tinted, art, art.width / 2, below(art, 0.5f))
            // #1841 review: everything else that takes --mmp-text-color over the art, and the accent's other use.
            val icons = v.all().filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().filter { it.visibility == View.VISIBLE }
            val entityIcon = icons.single { it.parent === v }
            assertEquals("$artwork: the entity icon", green, entityIcon.tintColor)
            val next = (v.find("Next track") as ViewGroup).getChildAt(0) as dev.glassworks.engine.vitro.ui.MdiIconView
            assertEquals("$artwork: a control's icon", green, next.tintColor)
            val media = v.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }
            assertEquals("$artwork: the media line, no cover info color set", green, media.currentTextColor)
            assertEquals("$artwork: the progress bar", blue, v.all().filterIsInstance<MmpProgressBar>().single().fill)
            val times = v.all().filterIsInstance<TextView>().filter { it.text.contains(":") && it.visibility == View.VISIBLE }
            assertEquals("$artwork: the three times", 3, times.size)
            for (t in times) assertEquals("$artwork: \"${t.text}\"", green, t.currentTextColor)
        }
        // --mini-media-player-media-cover-info-color, set: the media line over the art takes it (style.ts:369-371).
        val withInfo = dev.glassworks.engine.vitro.theme.ThemeCatalog.parse(JSONObject("""{"default_theme": "o", "themes": {"o": {
            "mini-media-player-overlay-base-color": "rgb(0, 255, 0)", "mini-media-player-media-cover-info-color": "rgb(255, 0, 255)",
            "mini-media-player-overlay-color-stop": "var(--stop)", "stop": "40%"}}}"""))
        val st = store(entity("playing", *playing, "entity_picture" to "about:a.png"))
        val v = MiniMediaPlayerCardView(context(st).withTheme(ThemeResolver.resolve(withInfo, true)),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den", "artwork": "full-cover"}""")))
        ShadowLooper.idleMainLooper()
        v.onArtLoaded("about:a.png", whiteArt())
        laidOut(v, 324f)
        assertEquals(android.graphics.Color.rgb(255, 0, 255), v.all().filterIsInstance<TextView>().single { it.text.startsWith("Evening") }.currentTextColor)
        assertEquals("the title keeps the overlay base color", green, v.all().filterIsInstance<TextView>().single { it.text.toString() == "Den Speaker" }.currentTextColor)
        // The stop through a var(), as the colors are resolved (#1841 review): the default black overlay, whole up to 40 %
        // of the player's height, fading past it.
        val art = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpArtView>().single()
        val black = over(android.graphics.Color.argb(128, 0, 0, 0))
        assertPixel("inside the 40 % stop", black, art, art.width / 2, below(art, 0.3f))
        assertTrue("past it, fading", android.graphics.Color.red(pixel(art, art.width / 2, below(art, 0.6f))) > android.graphics.Color.red(black) + 10)
    }

    /**
     * #1841 review: the full-cover gradient fades to its own color at no opacity, as CSS interpolates `transparent`
     * (premultiplied): a colored overlay doesn't darken on its way out. And a stop in CSS px is that far up the player.
     */
    @Test
    fun theFullCoverGradientFadesWithoutDarkeningAndTakesAStopInPixels() {
        val art = dev.glassworks.engine.vitro.cards.MmpArtView(context(store(entity("playing"))))
        art.bitmap = whiteArt()
        art.mode = "full-cover"
        val dp = activity.resources.displayMetrics.density
        val h = Math.round(200 * dp)
        art.layout(0, 0, h, h)
        art.playerTop = 0f
        art.playerBottom = h.toFloat()
        val red = android.graphics.Color.argb(128, 200, 0, 0)
        art.setOverlay(red, "40%")
        // 70 % up from the bottom: halfway between the 40 % stop and the top, the overlay at half its alpha (64).
        val mid = pixel(art, h / 2, Math.round(h * 0.3f))
        assertEquals("premultiplied: still red, half as opaque", over(android.graphics.Color.argb(64, 200, 0, 0)), mid, 3)
        // A stop in CSS px: 120 px up a 200 px player is 60 %: halfway up is still inside it (the card's 25 %, which a
        // length used to fall back to, would have it fading there).
        art.setOverlay(red, "120px")
        assertPixel("inside 120 px", over(red), art, h / 2, Math.round(h - 100 * dp))
        assertTrue("past it, fading", android.graphics.Color.green(pixel(art, h / 2, Math.round(h - 170 * dp))) > android.graphics.Color.green(over(red)) + 5)
    }

    /**
     * #1843: a negative stop (`-100%`, `-100px`) is before the player's bottom, and CSS interpolates from there
     * (style.ts:213 passes it straight in): at the bottom the overlay has already faded part of the way.
     */
    @Test
    fun aNegativeOverlayStopFadesFromBelowThePlayer() {
        val art = dev.glassworks.engine.vitro.cards.MmpArtView(context(store(entity("playing"))))
        art.bitmap = whiteArt()
        art.mode = "full-cover"
        val dp = activity.resources.displayMetrics.density
        val h = Math.round(200 * dp)
        art.layout(0, 0, h, h)
        art.playerTop = 0f
        art.playerBottom = h.toFloat()
        val red = android.graphics.Color.argb(128, 200, 0, 0)
        // -100 %: the color at -1, transparent at 1. A quarter up (p = .25) is 1.25 of the 2 along: alpha 128 * .75 / 2.
        art.setOverlay(red, "-100%")
        assertEquals("-100 %, a quarter up", over(android.graphics.Color.argb(48, 200, 0, 0)), pixel(art, h / 2, Math.round(h * 0.75f)), 3)
        assertEquals("-100 %, halfway up", over(android.graphics.Color.argb(32, 200, 0, 0)), pixel(art, h / 2, h / 2), 3)
        // -100 px on a 200 px player is -50 %: halfway up, alpha 128 * .5 / 1.5.
        art.setOverlay(red, "-100px")
        assertEquals("-100 px, halfway up", over(android.graphics.Color.argb(43, 200, 0, 0)), pixel(art, h / 2, h / 2), 3)
        // 0 % stays as it was: the color at the bottom, half of it halfway up.
        art.setOverlay(red, "0%")
        assertEquals("0 %, halfway up", over(android.graphics.Color.argb(64, 200, 0, 0)), pixel(art, h / 2, h / 2), 3)
    }

    /** An opaque white picture: what an overlay drawn over it reads plainly in the pixels. */
    private fun whiteArt() = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }

    /** [c] composited over white. */
    private fun over(c: Int): Int {
        val a = android.graphics.Color.alpha(c) / 255f
        fun ch(x: Int) = Math.round(255 * (1 - a) + x * a)
        return android.graphics.Color.rgb(ch(android.graphics.Color.red(c)), ch(android.graphics.Color.green(c)), ch(android.graphics.Color.blue(c)))
    }

    /** The y [fraction] of the player's height up from its bottom, in [art]. */
    private fun below(art: dev.glassworks.engine.vitro.cards.MmpArtView, fraction: Float) =
        Math.round(art.playerBottom - (art.playerBottom - art.playerTop) * fraction)

    private fun pixel(v: View, x: Int, y: Int): Int {
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        return bmp.getPixel(x, y)
    }

    private fun assertPixel(what: String, expected: Int, v: View, x: Int, y: Int) = assertEquals(what, expected, pixel(v, x, y), 3)

    private fun assertEquals(what: String, expected: Int, actual: Int, tolerance: Int) {
        val ok = listOf(android.graphics.Color::red, android.graphics.Color::green, android.graphics.Color::blue)
            .all { kotlin.math.abs(it(expected) - it(actual)) <= tolerance }
        assertTrue("$what: #${Integer.toHexString(expected)} against #${Integer.toHexString(actual)}", ok)
    }

    @Test
    fun nullArtworkDrawsThePictureBehindTheOrdinaryControls() {
        // 1.16.12 config.ts:35 spreads null over "default". main.ts:240–254 draws the image, but
        // style.ts:40–48,215–220 only change the colors and add a veil for named cover modes.
        fun withArt(extra: String) = card(store(entity("playing", *playing, "entity_picture" to "about:a.png")), extra).also {
            it.onArtLoaded("about:a.png", whiteArt())
            laidOut(it, 324f)
        }
        fun View.thumb() = all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpThumbView>().single()
        fun View.nameColor() = all().filterIsInstance<TextView>().single { it.text.toString() == "Den Speaker" }.currentTextColor
        val ordinary = withArt("")
        assertEquals(View.VISIBLE, ordinary.thumb().visibility)
        val usualColor = ordinary.nameColor()
        assertEquals(View.VISIBLE, withArt(""", "artwork": "default"""").thumb().visibility)
        val blank = withArt(""", "artwork": null""")
        val art = blank.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpArtView>().single()
        assertEquals("full background", View.VISIBLE, art.visibility)
        assertPixel("no cover veil", android.graphics.Color.WHITE, art, art.width / 2, art.height / 2)
        assertEquals(View.GONE, blank.thumb().visibility)
        assertTrue(blank.all().any { it is dev.glassworks.engine.vitro.ui.MdiIconView && it.parent === blank && it.visibility == View.VISIBLE })
        assertEquals(usualColor, blank.nameColor())
    }

    @Test
    fun theUntintedBackgroundKeepsTheAlbumGradientAndThumbnailsStayCompact() {
        // Twice as large as the fixture: a cover that's small itself is in full color in both ([PictureColorsTest]).
        val album = android.graphics.BitmapFactory.decodeFile("src/test/parity/fixtures/images/album.png")
        val png = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createScaledBitmap(album, 600, 600, true).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val uri = "data:image/png;base64," + android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
        fun decoded(extra: String): android.graphics.Bitmap {
            val attrs = mapOf<String, Any?>("friendly_name" to "Den Speaker", "entity_picture" to uri) + playing.toMap()
            val v = MiniMediaPlayerCardView(
                context(store(EntityState("media_player.den", "playing", attrs))),
                LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"$extra}""")),
            )
            activity.setContentView(v)
            laidOut(v, 672f)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (v.shownArt == null && System.nanoTime() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(5)
            }
            return checkNotNull(v.shownArt)
        }
        val thumb = decoded("")
        val background = decoded(""", "artwork": null""")
        assertEquals(android.graphics.Bitmap.Config.RGB_565, thumb.config)
        assertEquals(android.graphics.Bitmap.Config.ARGB_8888, background.config)
        assertEquals(600 * 600 * 2, thumb.byteCount)
        assertEquals(600 * 600 * 4, background.byteCount)
    }

    @Test
    fun aThumbNoLongerShownLetsItsBitmapGo() {
        val st = store(entity("playing", *playing, "entity_picture" to "about:a.png"))
        val v = card(st)
        v.onArtLoaded("about:a.png", android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888))
        val thumb = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpThumbView>().single()
        assertNotNull(thumb.bitmap)
        st.putLocal(entity("off"))
        ShadowLooper.idleMainLooper()
        assertEquals(null, thumb.bitmap)
    }

    @Test
    fun theSourceMenuClosesWithTheCard() {
        val v = card(store(entity("playing", *playing, "source_list" to listOf("Radio", "Turntable"), "source" to "Radio")))
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.find("Source: Radio")!!.performClick()
        val menu = activity.shownDropdown()
        assertTrue(menu.isShowing)
        activity.setContentView(View(activity))
        assertFalse(menu.isShowing)
    }

    @Test
    fun aRightToLeftPageRendersNativelyWithoutHandoff() {
        // mini-media-player mirrors itself in a right-to-left language (main.ts:405-411); Vitro now renders it natively
        // in RTL (#3108), so neither an RTL nor an LTR page is handed off to HA's frontend.
        val reasons = ArrayList<String>()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store(entity("playing", *playing)), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, matchedNeedFrontend = { _, why -> reasons += why },
        )
        // As the app declares (android:supportsRtl), so a view resolves a right-to-left direction.
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        val v = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"}""")))
        v.layoutDirection = View.LAYOUT_DIRECTION_RTL
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        assertTrue(reasons.isEmpty())
        val ltr = MiniMediaPlayerCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"}""")))
        activity.setContentView(ltr)
        ShadowLooper.idleMainLooper()
        assertTrue(reasons.isEmpty())
    }

    @Test
    fun aWordWiderThanTheInfoBreaksWhereGeckoBreaksIt() {
        // mini-media-player-long-title w150 on the device: GeckoView floors the card's 1 px border to one device px (0.67
        // CSS px at 1.5), so the info is 12.67 px wide, and by Gecko's advances "at" (12.2 px) keeps to one line: "A",
        // "R", "at", "h".
        org.robolectric.RuntimeEnvironment.setQualifiers("+hdpi")
        val v = laidOut(card(store(entity("playing", *playing, "media_title" to "A Rather Long Title for an Evening Tide Recording, Live",
            "media_artist" to "The Placeholder Trio and Friends"))), 150f)
        val media = v.all().filterIsInstance<TextView>().single { it.contentDescription?.startsWith("A Rather") == true }
        val l = media.layout
        val lines = (0 until minOf(4, l.lineCount)).map { media.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim() }
        assertEquals(listOf("A", "R", "at", "h"), lines)
    }

    // ---- CodeRabbit review of b01e637 (#1638) ----

    @Test
    fun aSeekStartedBeforeThePlayerTurnedOffSendsNothing() {
        val st = store(entity("paused", *playing))
        val v = laidOut(card(st), 500f)
        val bar = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpProgressBar>().single()
        val y = bar.height - 2f
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, bar.width / 2f, y, 0))
        // Off, it still reports its track (a player that keeps its attributes): the bar's gone all the same.
        st.putLocal(entity("off", *playing))
        ShadowLooper.idleMainLooper()
        val before = calls.size
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 10, android.view.MotionEvent.ACTION_UP, bar.width / 2f, y, 0))
        assertEquals(before, calls.size)
    }

    @Test
    fun theTimesShowThePositionUnderTheFingerWhileSeeking() {
        // progress.js:65-75: `seekProgress || progress`. A paused 240 s track at 00:30, pressed halfway, shows 02:00.
        val v = laidOut(card(store(entity("paused", *playing, "media_duration" to 240, "media_position" to 30)), """, "hide": {"runtime": false}"""), 500f)
        val bar = v.all().filterIsInstance<dev.glassworks.engine.vitro.cards.MmpProgressBar>().single()
        fun texts() = v.all().filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertTrue(texts().toString(), "00:30" in texts())
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, bar.width / 2f, bar.height - 2f, 0))
        assertTrue(texts().toString(), "02:00" in texts() && "-02:00 | " in texts())
        // A cancel puts the reported position back.
        bar.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 5, android.view.MotionEvent.ACTION_CANCEL, bar.width / 2f, bar.height - 2f, 0))
        assertTrue(texts().toString(), "00:30" in texts())
    }

    @Test
    fun aVeryFineVolumeStepStillReachesTheTop() {
        val v = laidOut(card(store(entity("playing", *playing))), 500f)
        val s = v.all().filterIsInstance<MmpSlider>().single()
        s.bind(0.0, 100.0, 0.000000001, 31.0, disabled = false, label = "Volume")
        val y = s.height / 2f
        s.onTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, s.width.toFloat(), y, 0))
        s.onTouchEvent(android.view.MotionEvent.obtain(0, 5, android.view.MotionEvent.ACTION_UP, s.width.toFloat(), y, 0))
        assertEquals(1.0, calls.last().data.getDouble("volume_level"), 1e-6)
    }

    @Test
    fun aLongUnbrokenTitleBreaksInLinearTime() {
        // #1674 / #1700: a 1M-char word at one char per line breaks in linear time with prefix sums (~0.3 s), whereas
        // quadratic summing takes >100 s. Enforce the 3 s limit preemptively on a worker thread because
        // RobolectricTestRunner ignores JUnit 4's @Test(timeout = ...).
        val paint = android.text.TextPaint().apply { textSize = 21f }
        val word = "W".repeat(1_000_000)
        val exec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "mmp-linear-time").apply { isDaemon = true }
        }
        val future = exec.submit<List<String>?> {
            dev.glassworks.engine.vitro.cards.breakWordLines(word, paint, 10f, 1.5f)
        }
        val lines = try {
            future.get(3, java.util.concurrent.TimeUnit.SECONDS)!!
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            throw AssertionError("breakWordLines exceeded 3000ms for ${word.length} chars", e)
        } finally {
            exec.shutdownNow()
        }
        assertEquals(word.length, lines.size)
        assertEquals(word, lines.joinToString(""))
    }

    @Test
    fun aQuotedJumpAmountFallsBack() {
        // mediaControls.js:36-38 and model.ts:357-361: a quoted `jump_amount` is added to the position as text ("30" + "5" seeks to 305).
        fun reasons(extra: String) = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-media-player", "entity": "media_player.den"$extra}""")).compat.reasons
        assertTrue(reasons(""", "jump_amount": "5"""").isNotEmpty())
        assertTrue(reasons(""", "jump_amount": 5""").isEmpty())
    }

    @Test
    fun ownTapActionsRunCallServiceUrlNewTabAndIgnoreUnknownActions() {
        // handleClick.js: call-service reads `service` + `service_data`; url reads `url` + `new_tab`; unknown is a no-op (#3371).
        val svc = card(
            store(entity("playing", *playing)),
            """, "tap_action": {"action": "call-service", "service": "media_player.play_media", "service_data": {"entity_id": "media_player.den", "media_content_type": "music"}}""",
        )
        svc.performClick()
        assertEquals("media_player.play_media", calls.last().service)
        assertEquals("music", calls.last().data.getString("media_content_type"))

        val url = card(
            store(entity("playing", *playing)),
            """, "tap_action": {"action": "url", "url": "https://example.com/radio", "new_tab": true}""",
        )
        url.performClick()
        assertEquals("navigate:https://example.com/radio", actions.last())

        val beforeCalls = calls.size
        val beforeActions = actions.size
        card(store(entity("playing", *playing)), """, "tap_action": {"action": "toggle"}""").performClick()
        card(store(entity("playing", *playing)), """, "tap_action": {"action": "call-service", "service": ""}""").performClick()
        card(store(entity("playing", *playing)), """, "tap_action": {"action": "call-service", "service": "no_dot"}""").performClick()
        assertEquals(beforeCalls, calls.size)
        assertEquals(beforeActions, actions.size)
    }

    @Test
    fun scaleTwoPinsIconButtonToInlineStartAndOffsetsForStrut() {
        val dp = activity.resources.displayMetrics.density
        val v = laidOut(card(store(entity("playing", *playing)), """, "scale": 2"""), 500f)
        val power = v.find("Power") as ViewGroup
        val icon = power.getChildAt(0)
        // Host is 80 x 51.3 CSS px; inner 48 px button is pinned at x=0 and shifted down by 3.30 CSS px.
        assertEquals(80f * dp, power.width.toFloat(), 1.5f)
        assertEquals(51.3f * dp, power.height.toFloat(), 1.5f)
        assertEquals(0f, icon.left.toFloat(), 1f)
        assertEquals(3.3f * dp, icon.top.toFloat(), 1.5f)
        assertEquals(48f * dp, icon.width.toFloat(), 1f)
    }
}
