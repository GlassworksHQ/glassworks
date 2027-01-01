/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.i18n.Catalog
import kotlin.math.roundToInt

private val T = Catalog("vitro")

/**
 * Native `custom:mushroom-media-player-card` (Mushroom 5.3.0, `src/cards/media-player-card/`). Every layout, info and
 * icon type is the shared shell's ([MushroomShellCardView]); this draws what the card adds:
 *
 * - The name and state of `utils.ts` (`computeMediaNameDisplay`, `computeMediaStateDisplay`): with `use_media_info`, the
 *   track's title and HA's `computeMediaDescription` (the artist, the playlist, the series with its season and
 *   episode, or the app), and the icon of a few apps (`computeMediaIcon`, which drops the card's `icon`).
 *   `show_volume_level` adds ` ⸱ ` and the volume as HA writes the attribute.
 * - One control at a time (media-player-card.ts:240-284): the media buttons or the volume control, whichever is
 *   active, and beside it a button for the other one, which makes it active.
 * - The media buttons of `computeMediaControls` (utils.ts:114-264) for the state and the features the player has,
 *   each calling `handleMediaControlClick`'s service (utils.ts:302-332).
 * - The volume control (controls/media-player-volume-control.ts): the slider, mute, and volume down and up, each only
 *   if the player supports it, disabled while the player is off or unavailable.
 */
class MushroomMediaPlayerCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    /** `--rgb-state-media-player` (`utils/theme.ts:133-136`), read while the card is built. */
    private val color = mushroomRgb(ctx, listOf("mush-rgb-state-media-player", "mush-rgb-indigo"), MUSH_INDIGO)
    private val useMediaInfo = truthy(config.raw.opt("use_media_info"))
    private val showVolumeLevel = truthy(config.raw.opt("show_volume_level"))
    private val collapsible = truthy(config.raw.opt("collapsible_controls"))
    private val mediaControls = stringList(config.raw, "media_controls")
    private val volumeControls = stringList(config.raw, "volume_controls")
    /** `.fill=${layout !== "horizontal"}` (media-player-card.ts:267, 277). */
    private val fill = !horizontal
    /** `.actions`' `gap: var(--control-spacing)`: `--mush-control-spacing` (12 px), or `--spacing` beside the info or with no content. */
    private val actionsGap = ctx.px(controlGap)
    private val buttonPx = ctx.px(controlHeight)
    private val buttonWidthPx = ctx.px(controlButtonWidth)

    /** media-player-card.ts:111-114 `_onControlTap`'s choice, kept while the state still has it (`updateActiveControl`). */
    internal var activeControl: String? = null
        private set
    private var mediaIcon: String? = null
    private var shown: EntityState? = null

    /**
     * `mushroom-media-player-media-control`'s `mushroom-button-group`. Its buttons shrink (`width: 0; flex-shrink: 1`)
     * and nothing clips their icons: on a narrow card, a button a few px wide still draws its whole icon over its edges
     * (device parity run 47894086359, `w150/mushroom-media-paused-every-control`), so neither the group nor a button clips.
     */
    private val mediaGroup = GapRow(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; gravity = groupGravity(); clipChildren = false; geckoBox = { groupExactBox() } }
    /** `mushroom-media-player-volume-control`'s `mushroom-button-group`, unclipped as [mediaGroup]. */
    private val volumeGroup = GapRow(ctx.context).apply { orientation = LinearLayout.HORIZONTAL; gravity = groupGravity(); clipChildren = false; geckoBox = { groupExactBox() } }
    /** What each group draws now: rebuilt only when it changes. */
    private var mediaKey: List<MediaButton>? = null
    private var volumeKey: List<String>? = null
    private var slider: HaHorizontalSliderView? = null
    private val volumeButtons = HashMap<String, FrameLayout>()

    /** renderOtherControls (media-player-card.ts:240-254): a `mushroom-button` with the other control's icon. */
    private val switchButtons = linkedMapOf(
        MEDIA to mushroomButton("mdi:play-pause", T("vitro.media.controls")) { switchTo(MEDIA) },
        VOLUME to mushroomButton("mdi:volume-high", T("vitro.media.volume_controls")) { switchTo(VOLUME) },
    )

    init {
        if (mediaControls.isNotEmpty() || volumeControls.isNotEmpty()) {
            val row = controlRow() as GapRow
            // `.actions` (utils/card-styles.ts) clips only at its padding box (`overflow-x: auto`): on a narrow card the
            // first button's icon spills into its 12 px padding and the last one's into the gap before the other
            // control's button (device parity run 47904899667, `w150/mushroom-media-paused-every-control`).
            row.clipChildren = false
            controls.clipChildren = false
            controls.clipToPadding = false
            // The active control is `flex: 1` (media-player-card.ts:298-301); a mushroom-button in `.actions` is a
            // `--control-height` square that doesn't shrink (shared/button.ts: `flex: none`), `--control-spacing` apart.
            for (group in listOf(mediaGroup, volumeGroup)) {
                row.addView(group, LinearLayout.LayoutParams(0, buttonPx, 1f))
                row.gapBefore[group] = actionsGap
            }
            for (b in switchButtons.values) {
                row.addView(b, LinearLayout.LayoutParams(buttonWidthPx, buttonPx))
                row.gapBefore[b] = actionsGap
            }
        }
        start()
    }

    /** The fixed switch and the active group share the same fractional end of the actions row. */
    private fun actionsTrackBox(): DoubleArray? {
        val box = actionsExactBox() ?: return null
        val track = (layoutParams as? dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams)?.exactWidthCss?.times(ctx.dp)
        if (track != null && track.isFinite()) box[1] += track - Math.round(track)
        return box
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        if (controls.visibility != VISIBLE) return
        val button = switchButtons.values.firstOrNull { it.visibility == VISIBLE } ?: return
        val row = button.parent as View
        if (pageRtl(row) || row.width < button.width + actionsGap) return
        val box = actionsTrackBox() ?: return
        val end = row.width + box[0] + box[1]
        button.offsetLeftAndRight(end.roundToInt() - button.right)
        button.snapMushroomButtonGlyph(end - controlButtonWidth * ctx.dp / 2, button.left)
    }

    /**
     * The active control's exact box against Vitro's whole px ([GapRow.geckoBox]): the actions' ([actionsTrackBox]),
     * less each other control's button shown beside it and the `--control-spacing` before it, whose exact sizes Vitro
     * rounds (at density 1.75, a 73.5 px button in 73 px). The active control comes first, so its origin is the actions'.
     */
    private fun groupExactBox(): DoubleArray? {
        val box = actionsTrackBox() ?: return null
        val shown = switchButtons.values.count { it.visibility != GONE }
        box[1] += shown * ((buttonWidthPx - controlButtonWidth * ctx.dp) + (actionsGap - controlGap.toDouble() * ctx.dp))
        return box
    }

    /** `mushroom-button-group`'s `.container { justify-content: flex-end }` beside the info; filled, its cells span it. */
    private fun groupGravity() = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END

    private fun switchTo(control: String) {
        activeControl = control
        shown?.let { render(it) }
    }

    override fun nameText(s: EntityState?): String {
        val name = super.nameText(s)
        // utils.ts:38-53: the track's title, while the player is neither unavailable, unknown nor off.
        if (s == null || !useMediaInfo || s.state in NO_MEDIA) return name
        val title = s.attributes["media_title"]
        return if (truthy(title)) jsString(title) else name
    }

    override fun shapeIconName(iconName: String): String = mediaIcon ?: iconName

    override fun render(s: EntityState?) {
        shown = s
        if (s == null) {
            mediaIcon = config.icon
            setShape("mdi:cast", color, false)
            setSecondary("…")
            controls.visibility = GONE
            return
        }
        // utils.ts:76-107 computeMediaIcon: with use_media_info (and media to show), an app's icon or the state's, never
        // the card's `icon`; otherwise the card's `icon`. base-card.ts:263-273 renderIcon: `.disabled=${!isActive}`.
        mediaIcon = if (useMediaInfo && s.state !in NO_MEDIA) APP_ICONS[(s.attributes["app_name"] as? String)?.lowercase()] else config.icon
        val active = mushroomActive(s)
        setShape(MdiIcons.resolveIconName(null, s), color, active)
        setSecondary(stateLine(s))
        renderControls(s, active)
    }

    /** utils.ts:55-68 computeMediaStateDisplay, and media-player-card.ts:185-192's volume. */
    internal fun stateLine(s: EntityState): String {
        val state = s.plainState()
        var line = if (useMediaInfo && s.state !in NO_MEDIA) mediaDescription(s).ifEmpty { state } else state
        // `this.volume != null`: the volume_level attribute as HA's formatEntityAttributeValue writes it ("31%").
        val volume = s.attributes["volume_level"]
        if (showVolumeLevel && volume != null) {
            line += MUSH_SEPARATOR + HaStateDisplay.attributeValue(s, "volume_level", volume, ctx.haConfig())
        }
        return line
    }

    private fun renderControls(s: EntityState, active: Boolean) {
        if (mediaControls.isEmpty() && volumeControls.isEmpty()) return
        val buttons = mediaButtons(s, mediaControls)
        val volume = volumeItems(s, volumeControls)
        // media-player-card.ts:96-109 `_controls` and :147-154 updateActiveControl.
        val available = listOfNotNull(MEDIA.takeIf { buttons.isNotEmpty() }, VOLUME.takeIf { volume.isNotEmpty() })
        if (activeControl !in available) activeControl = available.firstOrNull()
        // media-player-card.ts:196-198: `(!collapsible_controls || isActive(stateObj)) && this._controls.length`.
        val visible = (!collapsible || active) && available.isNotEmpty()
        controls.visibility = if (visible) VISIBLE else GONE
        if (!visible) return
        mediaGroup.visibility = if (activeControl == MEDIA) VISIBLE else GONE
        volumeGroup.visibility = if (activeControl == VOLUME) VISIBLE else GONE
        for ((c, b) in switchButtons) b.visibility = if (c in available && c != activeControl) VISIBLE else GONE
        if (activeControl == MEDIA) renderMedia(buttons) else renderVolume(s, volume, active)
    }

    /** controls/media-player-media-control.ts:58-77: a button for each of [buttons], in a filled group unless horizontal. */
    private fun renderMedia(buttons: List<MediaButton>) {
        if (buttons == mediaKey) return
        mediaKey = buttons
        mediaGroup.removeAllViews()
        for (b in buttons) {
            val button = mushroomButton(b.icon, b.description) { mediaClick(b.action) }
            addGroupCell(mediaGroup, button, grow = fill)
        }
    }

    /** controls/media-player-volume-control.ts:58-114: the slider, mute, volume down and up the player supports. */
    private fun renderVolume(s: EntityState, items: List<String>, active: Boolean) {
        if (items != volumeKey) {
            volumeKey = items
            volumeGroup.removeAllViews()
            volumeButtons.clear()
            slider = null
            // `.fill=${this.fill && !displayVolumeSet}`: beside a slider, the buttons keep their size.
            val grow = fill && "volume_set" !in items
            for (item in items) when (item) {
                "volume_set" -> {
                    val sl = mushroomSlider(color) { frac ->
                        // mushroom-slider (min 0, max 100, step 1): `volume_set` with `value / 100`, kept on release.
                        val vol = (frac * 100f).roundToInt() / 100.0
                        callShowing({ it.copy(attributes = it.attributes + ("volume_level" to vol)) }, "media_player", "volume_set") {
                            it.put("volume_level", vol)
                        }
                    }
                    sl.showWhileSliding({ eid?.let { ctx.store[it] } }, { st, at -> st.with("volume_level", Math.round(at * 100f) / 100.0) }) { setSecondary(stateLine(it)) }
                    slider = sl
                    // `mushroom-slider { flex: 1 }`.
                    volumeGroup.addView(sl, LinearLayout.LayoutParams(0, buttonPx, 1f))
                    volumeGroup.gapBefore[sl] = ctx.px(sizes.spacingDp)
                }
                "volume_mute" -> volumeButtons[item] = mushroomButton("mdi:volume-high", haUi("ui.card.media_player.volume_mute", "Mute")) { mediaClick("volume_mute") }
                    .also { addGroupCell(volumeGroup, it, grow) }
                "volume_down" -> volumeButtons[item] = mushroomButton("mdi:volume-minus", haUi("ui.card.media_player.volume_down", "Volume down")) { mediaClick("volume_down") }
                    .also { addGroupCell(volumeGroup, it, grow) }
                "volume_up" -> volumeButtons[item] = mushroomButton("mdi:volume-plus", haUi("ui.card.media_player.volume_up", "Volume up")) { mediaClick("volume_up") }
                    .also { addGroupCell(volumeGroup, it, grow) }
            }
        }
        // `.disabled=${!isAvailable(this.entity) || isOff(this.entity)}` on the slider and every button.
        val enabled = s.state != "unavailable" && s.state != "off"
        volumeButtons["volume_mute"]?.let { mute ->
            val muted = s.attributes["is_volume_muted"] == true
            (mute.getChildAt(0) as? MdiIconView)?.let { it.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", it.tintColor) }
            mute.contentDescription = if (muted) T("vitro.media.unmute") else haUi("ui.card.media_player.volume_mute", "Mute")
        }
        for (b in volumeButtons.values) setMushroomButtonEnabled(b, enabled)
        slider?.let { sl ->
            // `.value=${getVolumeLevel}` (volume_level * 100 of 0..100), `.inactive=${!isActive}`, `showActive`.
            val level = (s.attributes["volume_level"] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: 0f
            sl.setValue(level.coerceIn(0f, 1f), active = active)
            sl.isEnabled = enabled
        }
    }

    /**
     * A `mushroom-button` in a `mushroom-button-group` (shared/button-group.ts): a `--control-height` basis that shrinks
     * when the group is too narrow, growing to an equal share when the group fills, `--spacing` apart.
     */
    private fun addGroupCell(group: GapRow, button: View, grow: Boolean) {
        (button as? android.view.ViewGroup)?.clipChildren = false
        if (grow) {
            group.addView(button, LinearLayout.LayoutParams(0, buttonPx, 1f))
        } else {
            group.addView(button, LinearLayout.LayoutParams(buttonWidthPx, buttonPx))
            group.flexBasis[button] = buttonWidthPx
        }
        group.gapBefore[button] = ctx.px(sizes.spacingDp)
    }

    /** utils.ts:302-332 handleMediaControlClick: the action's service, with the toggled shuffle, repeat or mute. */
    private fun mediaClick(action: String) {
        val a = eid?.let { ctx.store[it] }?.attributes.orEmpty()
        call("media_player", action) { data ->
            when (action) {
                "shuffle_set" -> data.put("shuffle", !truthy(a["shuffle"]))
                "repeat_set" -> data.put("repeat", when (a["repeat"]) { "all" -> "one"; "off" -> "all"; else -> "off" })
                "volume_mute" -> data.put("is_volume_muted", !truthy(a["is_volume_muted"]))
            }
        }
    }

    internal data class MediaButton(val icon: String, val action: String, val description: String)

    internal companion object {
        const val MEDIA = "media_control"
        const val VOLUME = "volume_control"
        /** `--spacing`: the gap between a button group's buttons. */
        private const val SPACING = 10f
        /** `[UNAVAILABLE, UNKNOWN, OFF]`: the states with no media info (utils.ts:45, 62, 83). */
        private val NO_MEDIA = setOf("unavailable", "unknown", "off")
        /** utils.ts:86-104: the apps `computeMediaIcon` knows, by `app_name` in lower case. */
        private val APP_ICONS = mapOf(
            "spotify" to "mdi:spotify", "google podcasts" to "mdi:google-podcast", "plex" to "mdi:plex",
            "soundcloud" to "mdi:soundcloud", "youtube" to "mdi:youtube", "oto music" to "mdi:music-circle",
            "netflix" to "mdi:netflix",
        )

        // HA's MediaPlayerEntityFeature (Mushroom's ha/data/media-player.ts:44-60).
        private const val PAUSE = 1
        private const val VOLUME_SET = 4
        private const val VOLUME_MUTE = 8
        private const val PREVIOUS_TRACK = 16
        private const val NEXT_TRACK = 32
        private const val TURN_ON = 128
        private const val TURN_OFF = 256
        private const val VOLUME_BUTTONS = 1024
        private const val STOP = 4096
        private const val PLAY = 16384
        private const val SHUFFLE_SET = 32768
        private const val REPEAT_SET = 262144

        private fun supports(s: EntityState, feature: Int): Boolean =
            ((s.attributes["supported_features"] as? Number)?.toLong() ?: 0L) and feature.toLong() != 0L

        /** JavaScript truthiness of a config or attribute value. */
        private fun truthy(v: Any?): Boolean = when (v) {
            null, org.json.JSONObject.NULL, false -> false
            is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
            is String -> v.isNotEmpty()
            else -> true
        }

        /** utils.ts:114-264 computeMediaControls: the buttons for [s]'s state and features among [controls]. */
        internal fun mediaButtons(s: EntityState, controls: List<String>): List<MediaButton> {
            val state = s.state
            if (state == "off") {
                return if (supports(s, TURN_ON) && "on_off" in controls) listOf(MediaButton("mdi:power", "turn_on", T("vitro.power"))) else emptyList()
            }
            val out = ArrayList<MediaButton>()
            if (supports(s, TURN_OFF) && "on_off" in controls) out += MediaButton("mdi:power", "turn_off", T("vitro.power"))
            val assumed = s.attributes["assumed_state"] == true
            val playingOrPaused = state == "playing" || state == "paused" || assumed
            if (playingOrPaused && supports(s, SHUFFLE_SET) && "shuffle" in controls) {
                out += MediaButton(if (s.attributes["shuffle"] == true) "mdi:shuffle" else "mdi:shuffle-disabled", "shuffle_set", haUi("ui.card.media_player.shuffle", "Shuffle"))
            }
            if (playingOrPaused && supports(s, PREVIOUS_TRACK) && "previous" in controls) {
                out += MediaButton("mdi:skip-previous", "media_previous_track", haUi("ui.card.media_player.media_previous_track", "Previous track"))
            }
            val playPause = "play_pause_stop" in controls
            if (!assumed && playPause && (
                    (state == "playing" && (supports(s, PAUSE) || supports(s, STOP))) ||
                        ((state == "paused" || state == "idle") && supports(s, PLAY)) ||
                        (state == "on" && (supports(s, PLAY) || supports(s, PAUSE))))
            ) {
                val (icon, action) = when {
                    // HA's default `async_media_play_pause` delegates to `async_media_play` whenever state != "playing",
                    // which fails for an `on` player that only supports PAUSE. Pick a service the entity supports:
                    // `media_play_pause` when both PLAY and PAUSE are supported, else `media_play` or `media_pause`.
                    state == "on" -> "mdi:play-pause" to when {
                        supports(s, PLAY) && supports(s, PAUSE) -> "media_play_pause"
                        supports(s, PLAY) -> "media_play"
                        else -> "media_pause"
                    }
                    state != "playing" -> "mdi:play" to "media_play"
                    supports(s, PAUSE) -> "mdi:pause" to "media_pause"
                    else -> "mdi:stop" to "media_stop"
                }
                out += MediaButton(icon, action, mainLabel(action))
            }
            if (assumed && supports(s, PLAY) && playPause) out += MediaButton("mdi:play", "media_play", haUi("ui.card.media_player.media_play", "Play"))
            if (assumed && supports(s, PAUSE) && playPause) out += MediaButton("mdi:pause", "media_pause", haUi("ui.card.media_player.media_pause", "Pause"))
            if (assumed && supports(s, STOP) && playPause) out += MediaButton("mdi:stop", "media_stop", haUi("ui.card.media_player.media_stop", "Stop"))
            if (playingOrPaused && supports(s, NEXT_TRACK) && "next" in controls) {
                out += MediaButton("mdi:skip-next", "media_next_track", haUi("ui.card.media_player.media_next_track", "Next track"))
            }
            if (playingOrPaused && supports(s, REPEAT_SET) && "repeat" in controls) {
                val icon = when (s.attributes["repeat"]) { "all" -> "mdi:repeat"; "one" -> "mdi:repeat-once"; else -> "mdi:repeat-off" }
                out += MediaButton(icon, "repeat_set", haUi("ui.card.media_player.repeat", "Repeat"))
            }
            return out
        }

        private fun mainLabel(action: String) = when (action) {
            "media_play" -> haUi("ui.card.media_player.media_play", "Play")
            "media_play_pause" -> haUi("ui.card.media_player.media_play_pause", "Play/pause")
            "media_pause" -> haUi("ui.card.media_player.media_pause", "Pause")
            else -> haUi("ui.card.media_player.media_stop", "Stop")
        }

        /**
         * controls/media-player-volume-control.ts:58-114 (with `isVolumeControlVisible`, :12-21): what the volume
         * control draws, in its order: the slider (`volume_set`), mute, and volume down and up (`volume_buttons`).
         */
        internal fun volumeItems(s: EntityState, controls: List<String>): List<String> = buildList {
            if ("volume_set" in controls && supports(s, VOLUME_SET)) add("volume_set")
            if ("volume_mute" in controls && supports(s, VOLUME_MUTE)) add("volume_mute")
            if ("volume_buttons" in controls && supports(s, VOLUME_BUTTONS)) { add("volume_down"); add("volume_up") }
        }

        /**
         * HA's `computeMediaDescription` (Mushroom's ha/data/media-player.ts:127-155): the artist of music or an image,
         * the playlist, a TV show's series with " S" and its season and "E" and its episode, else the app's name. As in
         * JavaScript, a missing series is "undefined" before its season.
         */
        internal fun mediaDescription(s: EntityState): String {
            val a = s.attributes
            fun str(v: Any?) = if (v == null) "" else jsString(v)
            return when (a["media_content_type"]) {
                "music", "image" -> str(a["media_artist"])
                "playlist" -> str(a["media_playlist"])
                "tvshow" -> {
                    var t = a["media_series_title"]?.let { jsString(it) }
                    if (truthy(a["media_season"])) {
                        t = (t ?: "undefined") + " S" + jsString(a["media_season"])
                        if (truthy(a["media_episode"])) t += "E" + jsString(a["media_episode"])
                    }
                    t.orEmpty()
                }
                else -> a["app_name"]?.takeIf { truthy(it) }?.let { jsString(it) }.orEmpty()
            }
        }
    }
}

internal object MushroomMediaPlayerCardSpec : CardSpec(
    type = "custom:mushroom-media-player-card",
    build = { MushroomMediaPlayerCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
