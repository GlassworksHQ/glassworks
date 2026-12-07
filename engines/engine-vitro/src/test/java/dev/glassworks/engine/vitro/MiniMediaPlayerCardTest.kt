/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniMediaPlayerCardView
import dev.glassworks.engine.vitro.cards.MmpConfig
import dev.glassworks.engine.vitro.cards.MmpPlayer
import dev.glassworks.engine.vitro.cards.MmpSlider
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPopupMenu

/**
 * Native mini-media-player's controls, each checked against the service mini-media-player 1.16.12 calls for it
 * (src/model.ts:245-367, src/components/mediaControls.js, powerstrip.js), and the card tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MiniMediaPlayerCardTest {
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
        // mediaControls.js renderPlayButtons: one play/pause button, `media_play_pause` (model.ts:286-288).
        v.click("Pause").let { assertEquals("media_player.media_play_pause", it.service); assertEquals("media_player.den", it.entity()) }
        assertEquals("media_player.media_next_track", v.click("Next track").service)
        assertEquals("media_player.media_previous_track", v.click("Previous track").service)
        // With play_pause shown, the stop button stops (handleStop).
        assertEquals("media_player.media_stop", v.click("Stop").service)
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
        assertEquals("media_player.media_play_pause", card(store(entity("playing", *playing)), """, "replace_mute": "play_pause", "hide": {"controls": true}""").click("Pause").service)
        assertEquals("media_player.media_stop", card(store(entity("playing", *playing)), """, "replace_mute": "stop", "hide": {"controls": true}""").click("Stop").service)
        assertEquals("media_player.media_next_track", card(store(entity("playing", *playing)), """, "replace_mute": "next", "hide": {"controls": true}""").click("Next track").service)
    }

    @Test
    fun theIdleViewPlaysAPausedPlayer() {
        // powerstrip.js renderIdleView: a paused player in the idle view gets a play button (`media_play_pause`).
        val v = card(store(entity("paused", *playing)), """, "idle_view": {"when_paused": true}""")
        assertEquals("media_player.media_play_pause", v.click("Play").service)
        assertTrue(v.find("Next track") == null)
    }

    @Test
    fun theSourceMenuSelectsAnotherSource() {
        val v = card(store(entity("playing", *playing, "source_list" to listOf("Radio", "Turntable"), "source" to "Radio")))
        val button = v.find("Source: Radio")
        assertNotNull(button)
        button!!.performClick()
        val menu = ShadowPopupMenu.getLatestPopupMenu()
        assertNotNull(menu)
        val listener = org.robolectric.Shadows.shadowOf(menu).onMenuItemClickListener
        // dropdown.js onChange: the selected source sends nothing; another one `select_source` (model.ts:276-278).
        val before = calls.size
        listener.onMenuItemClick(menu.menu.getItem(0))
        assertEquals(before, calls.size)
        listener.onMenuItemClick(menu.menu.getItem(1))
        assertEquals("media_player.select_source", calls.last().service)
        assertEquals("Turntable", calls.last().data.getString("source"))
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
}
