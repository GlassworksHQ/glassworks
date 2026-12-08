/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.MushroomMediaPlayerCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * `custom:mushroom-media-player-card` as Mushroom 5.3.0 draws it (`src/cards/media-player-card/`): the buttons
 * `computeMediaControls` gives for each state and feature, the services `handleMediaControlClick` and the volume
 * control call, one control at a time with a button for the other, and the name and state lines of `use_media_info`
 * and `show_volume_level`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MushroomMediaPlayerCardTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<Pair<String, JSONObject>>()
    private val store = EntityStore()
    private val theme = ThemeResolver.resolve(ThemeCatalog(), true)

    @Before fun icons() = MdiIcons.init(activity)

    private fun ctx() = VitroCardContext(
        context = activity,
        haBase = FakeHaServer.BASE,
        store = store,
        theme = theme,
        resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += "$domain.$service" to JSONObject(data.toString()) },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private fun put(state: String, features: Int, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState("media_player.den", state, mapOf("friendly_name" to "Den Speaker", "supported_features" to features) + attrs))

    private fun card(options: String): MushroomMediaPlayerCardView = MushroomMediaPlayerCardView(ctx(), LovelaceParser.parseCard(JSONObject(
        """{"type": "custom:mushroom-media-player-card", "entity": "media_player.den"${if (options.isEmpty()) "" else ", $options"}}""")))
        .also { ShadowLooper.idleMainLooper() }

    private fun View.all(): List<View> = listOf(this) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).all() } } ?: emptyList())

    /** [v] and every parent up to the card are VISIBLE (the card isn't attached, so `isShown` can't say). */
    private fun visible(v: View): Boolean = v.visibility == View.VISIBLE && ((v.parent as? View)?.let { visible(it) } ?: true)

    private fun MushroomMediaPlayerCardView.shownButtons(): List<FrameLayout> = all().filterIsInstance<FrameLayout>()
        .filter { b -> visible(b) && b.childCount == 1 && b.getChildAt(0) is MdiIconView && b.contentDescription != null && b !== iconView }

    private fun MushroomMediaPlayerCardView.icons(): List<String> = shownButtons().map { (it.getChildAt(0) as MdiIconView).icon }

    private fun MushroomMediaPlayerCardView.tap(icon: String) {
        shownButtons().single { (it.getChildAt(0) as MdiIconView).icon == icon }.performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun MushroomMediaPlayerCardView.texts(): List<String> =
        all().filterIsInstance<TextView>().filter { visible(it) }.map { it.text.toString() }

    private fun MushroomMediaPlayerCardView.slider(): HaHorizontalSliderView? =
        all().filterIsInstance<HaHorizontalSliderView>().singleOrNull { visible(it) }

    private fun last(): Pair<String, JSONObject> = calls.last()

    // HA's MediaPlayerEntityFeature.
    private val pause = 1
    private val volumeSet = 4
    private val volumeMute = 8
    private val previous = 16
    private val next = 32
    private val turnOn = 128
    private val turnOff = 256
    private val volumeButtons = 1024
    private val stop = 4096
    private val play = 16384
    private val shuffle = 32768
    private val repeat = 262144
    private val all = pause or volumeSet or volumeMute or previous or next or turnOn or turnOff or volumeButtons or stop or play or shuffle or repeat

    private val everyMediaControl = """"media_controls": ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"]"""

    @Test fun theCardDrawsNativelyWithEveryOptionItHas() {
        fun tier(json: String) = CardRouter.tier(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.den"}"""))
        assertEquals(CardTier.NATIVE_HACS, tier("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.den",
            "use_media_info": true, "show_volume_level": true, "collapsible_controls": true, "layout": "horizontal",
            "primary_info": "state", "secondary_info": "last-changed", "icon_type": "entity-picture", "fill_container": true,
            $everyMediaControl, "volume_controls": ["volume_set", "volume_mute", "volume_buttons"], "tap_action": {"action": "toggle"}}"""))
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.den", "not_an_option": 1}"""))
        // Mushroom's config struct takes only its own controls: anything else is an error card in HA.
        assertEquals(CardTier.WEB_ISLAND, tier("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.den", "media_controls": ["seek"]}"""))
    }

    // ---- play, pause, stop (utils.ts computeMediaControls and handleMediaControlClick) ----

    @Test fun playingWithPauseSupportPausesAndPausedPlays() {
        put("playing", all)
        val card = card(""""media_controls": ["play_pause_stop"]""")
        assertEquals(listOf("mdi:pause"), card.icons())
        card.tap("mdi:pause")
        assertEquals("media_player.media_pause", last().first)
        assertEquals("media_player.den", last().second.getString("entity_id"))
        put("paused", all); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:play"), card.icons())
        card.tap("mdi:play")
        assertEquals("media_player.media_play", last().first)
        put("idle", all); ShadowLooper.idleMainLooper()
        card.tap("mdi:play")
        assertEquals("media_player.media_play", last().first)
    }

    @Test fun playingWithoutPauseSupportStops() {
        put("playing", stop)
        val card = card(""""media_controls": ["play_pause_stop"]""")
        card.tap("mdi:stop")
        assertEquals("media_player.media_stop", last().first)
    }

    @Test fun anOnPlayerCallsAServiceTheEntitySupports() {
        // Both PLAY and PAUSE supported: `media_play_pause`.
        put("on", play or pause)
        val card = card(""""media_controls": ["play_pause_stop"]""")
        assertEquals("Play/pause", card.shownButtons().single().contentDescription)
        card.tap("mdi:play-pause")
        assertEquals("media_player.media_play_pause", last().first)
        // PAUSE only: HA's default `async_media_play_pause` falls through to `media_play` when state != "playing",
        // so call `media_pause` directly.
        put("on", pause); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:play-pause"), card.icons())
        assertEquals("Pause", card.shownButtons().single().contentDescription)
        card.tap("mdi:play-pause")
        assertEquals("media_player.media_pause", last().first)
        // PLAY only: call `media_play`.
        put("on", play); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:play-pause"), card.icons())
        assertEquals("Play", card.shownButtons().single().contentDescription)
        card.tap("mdi:play-pause")
        assertEquals("media_player.media_play", last().first)
        // Paused and idle players (which require PLAY) keep calling `media_play`.
        put("paused", play); ShadowLooper.idleMainLooper()
        card.tap("mdi:play")
        assertEquals("media_player.media_play", last().first)
    }

    @Test fun anAssumedStatePlayerGetsPlayPauseAndStopApart() {
        put("playing", play or pause or stop, "assumed_state" to true)
        val card = card(""""media_controls": ["play_pause_stop"]""")
        assertEquals(listOf("mdi:play", "mdi:pause", "mdi:stop"), card.icons())
        card.tap("mdi:play"); card.tap("mdi:pause"); card.tap("mdi:stop")
        assertEquals(listOf("media_player.media_play", "media_player.media_pause", "media_player.media_stop"), calls.map { it.first })
    }

    // ---- previous and next ----

    @Test fun previousAndNextSkipWhilePlayingOrPausedOnly() {
        put("playing", all)
        val card = card(""""media_controls": ["previous", "play_pause_stop", "next"]""")
        assertEquals(listOf("mdi:skip-previous", "mdi:pause", "mdi:skip-next"), card.icons())
        card.tap("mdi:skip-previous"); card.tap("mdi:skip-next")
        assertEquals(listOf("media_player.media_previous_track", "media_player.media_next_track"), calls.map { it.first })
        put("idle", all); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:play"), card.icons())
        // A player that can't skip shows neither.
        put("playing", pause); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:pause"), card.icons())
    }

    // ---- power ----

    @Test fun powerTurnsAnOnPlayerOffAndAnOffPlayerOn() {
        put("playing", all)
        val card = card(everyMediaControl)
        assertEquals(listOf("mdi:power", "mdi:shuffle-disabled", "mdi:skip-previous", "mdi:pause", "mdi:skip-next", "mdi:repeat-off"), card.icons())
        card.tap("mdi:power")
        assertEquals("media_player.turn_off", last().first)
        put("off", all); ShadowLooper.idleMainLooper()
        // Off, the media control is the power button alone.
        assertEquals(listOf("mdi:power"), card.icons())
        card.tap("mdi:power")
        assertEquals("media_player.turn_on", last().first)
        // Without TURN_ON there is no media control at all while off.
        put("off", all and turnOn.inv()); ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), card.icons())
    }

    // ---- shuffle and repeat ----

    @Test fun shuffleTogglesAndRepeatCycles() {
        put("paused", all, "shuffle" to false, "repeat" to "off")
        val card = card(""""media_controls": ["shuffle", "repeat"]""")
        card.tap("mdi:shuffle-disabled")
        assertEquals("media_player.shuffle_set", last().first)
        assertTrue(last().second.getBoolean("shuffle"))
        card.tap("mdi:repeat-off")
        assertEquals("media_player.repeat_set", last().first)
        assertEquals("all", last().second.getString("repeat"))
        put("paused", all, "shuffle" to true, "repeat" to "all"); ShadowLooper.idleMainLooper()
        card.tap("mdi:shuffle")
        assertFalse(last().second.getBoolean("shuffle"))
        card.tap("mdi:repeat")
        assertEquals("one", last().second.getString("repeat"))
        put("paused", all, "repeat" to "one"); ShadowLooper.idleMainLooper()
        card.tap("mdi:repeat-once")
        assertEquals("off", last().second.getString("repeat"))
    }

    // ---- volume (controls/media-player-volume-control.ts) ----

    @Test fun oneControlAtATimeWithAButtonForTheOther() {
        put("playing", all, "volume_level" to 0.31, "is_volume_muted" to false)
        val card = card(""""media_controls": ["play_pause_stop"], "volume_controls": ["volume_mute"]""")
        assertEquals("media_control", card.activeControl)
        assertEquals(listOf("mdi:pause", "mdi:volume-high"), card.icons())
        // The volume button makes the volume control the active one, and the media control's button takes its place.
        card.shownButtons().single { it.contentDescription == "Volume controls" }.performClick(); ShadowLooper.idleMainLooper()
        assertEquals("volume_control", card.activeControl)
        assertEquals(listOf("mdi:volume-high", "mdi:play-pause"), card.icons())
        assertTrue("switching sends nothing", calls.isEmpty())
        // It stays active from one state to the next.
        put("paused", all, "volume_level" to 0.31, "is_volume_muted" to false); ShadowLooper.idleMainLooper()
        assertEquals("volume_control", card.activeControl)
    }

    @Test fun muteVolumeStepsAndTheSliderCallTheirServices() {
        put("playing", all, "volume_level" to 0.31, "is_volume_muted" to false)
        val card = card(""""volume_controls": ["volume_set", "volume_mute", "volume_buttons"]""")
        assertEquals(listOf("mdi:volume-high", "mdi:volume-minus", "mdi:volume-plus"), card.icons())
        card.tap("mdi:volume-high")
        assertEquals("media_player.volume_mute", last().first)
        assertTrue(last().second.getBoolean("is_volume_muted"))
        card.tap("mdi:volume-minus")
        assertEquals("media_player.volume_down", last().first)
        card.tap("mdi:volume-plus")
        assertEquals("media_player.volume_up", last().first)
        put("playing", all, "volume_level" to 0.31, "is_volume_muted" to true); ShadowLooper.idleMainLooper()
        card.tap("mdi:volume-off")
        assertFalse("unmutes", last().second.getBoolean("is_volume_muted"))

        val s = card.slider()!!
        // A press and release at three quarters of the track (mushroom-slider's 0..100, step 1): `volume_set` of 0.75.
        s.layout(0, 0, 400, 40)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(0L, 0L, action, 300f, 20f, 0).also { s.dispatchTouchEvent(it); it.recycle() }
        }
        ShadowLooper.idleMainLooper()
        assertEquals("media_player.volume_set", last().first)
        assertEquals(0.75, last().second.getDouble("volume_level"), 0.011)
    }

    @Test fun theVolumeControlIsDisabledWhileThePlayerIsOff() {
        put("off", all, "volume_level" to 0.5)
        val card = card(""""volume_controls": ["volume_set", "volume_mute", "volume_buttons"]""")
        assertEquals("volume_control", card.activeControl)
        card.shownButtons().forEach { it.performClick() }
        ShadowLooper.idleMainLooper()
        assertTrue("disabled buttons send nothing: ${calls.map { it.first }}", calls.isEmpty())
        assertFalse(card.slider()!!.isEnabled)
        put("playing", all, "volume_level" to 0.5); ShadowLooper.idleMainLooper()
        assertTrue(card.slider()!!.isEnabled)
    }

    @Test fun onlyWhatThePlayerSupportsIsShown() {
        put("playing", volumeMute)
        val card = card(""""volume_controls": ["volume_set", "volume_mute", "volume_buttons"]""")
        assertEquals(listOf("mdi:volume-high"), card.icons())
        assertEquals(null, card.slider())
    }

    // ---- name, state and icon ----

    @Test fun mediaInfoShowsTheTitleAndArtistAndTheVolumeLevel() {
        put("playing", all, "media_title" to "Evening Tide", "media_artist" to "The Placeholder Trio", "media_content_type" to "music",
            "volume_level" to 0.31)
        val card = card(""""use_media_info": true, "show_volume_level": true""")
        assertEquals(listOf("Evening Tide", "The Placeholder Trio ⸱ 31%"), card.texts())
        // Off, neither the title nor the artist: the name and the state, and the volume still.
        put("off", all, "media_title" to "Evening Tide", "volume_level" to 0.31); ShadowLooper.idleMainLooper()
        assertEquals(listOf("Den Speaker", "Off ⸱ 31%"), card.texts())
    }

    @Test fun mediaDescriptionFollowsTheContentType() {
        put("playing", all, "media_title" to "Pilot", "media_content_type" to "tvshow", "media_series_title" to "Made Up", "media_season" to 2,
            "media_episode" to 5)
        assertEquals("Made Up S2E5", card(""""use_media_info": true""").texts()[1])
        put("playing", all, "media_title" to "Mix", "media_content_type" to "playlist", "media_playlist" to "Morning")
        assertEquals("Morning", card(""""use_media_info": true""").texts()[1])
        // Music with no artist falls back on the state.
        put("playing", all, "media_title" to "Mix", "media_content_type" to "music")
        assertEquals("Playing", card(""""use_media_info": true""").texts()[1])
    }

    @Test fun mediaInfoShowsAnAppsIconInsteadOfTheCardsIcon() {
        put("playing", all, "app_name" to "Spotify")
        assertEquals("mdi:spotify", card(""""use_media_info": true, "icon": "mdi:radio"""").shapeIcon())
        // Without use_media_info, the card's icon.
        assertEquals("mdi:radio", card(""""icon": "mdi:radio"""").shapeIcon())
        // An app it doesn't know: the state's icon, not the card's.
        put("playing", all, "app_name" to "Some Radio")
        assertFalse(card(""""use_media_info": true, "icon": "mdi:radio"""").shapeIcon() == "mdi:radio")
    }

    private fun MushroomMediaPlayerCardView.shapeIcon(): String = iconView.all().filterIsInstance<MdiIconView>().first().icon

    @Test fun collapsibleControlsHideWhileThePlayerIsInactive() {
        put("off", all)
        val card = card(""""collapsible_controls": true, "media_controls": ["on_off"]""")
        assertEquals(emptyList<String>(), card.icons())
        put("playing", all); ShadowLooper.idleMainLooper()
        assertEquals(listOf("mdi:power"), card.icons())
        put("standby", all); ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), card.icons())
    }
}
