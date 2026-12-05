/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/**
 * Native `custom:mushroom-media-player-card`: the player icon (or the album art with `use_media_info`), the title
 * and artist, `media_controls` (`on_off`, `shuffle`, `previous`, `play_pause_stop`, `next`, `repeat`) and
 * `volume_controls` (`volume_mute`, `volume_set`, `volume_buttons`); `show_volume_level` adds the level.
 */
class MushroomMediaPlayerCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val useMediaInfo = config.raw.optBoolean("use_media_info", false)
    private val showVolumeLevel = config.raw.optBoolean("show_volume_level", false)
    // Each control once: its button owns a single icon view, and a repeated entry would attach that view twice.
    private val mediaControls = stringList(config.raw, "media_controls").distinct()
    private val volumeControls = stringList(config.raw, "volume_controls").distinct()
    private val mediaRow = if (mediaControls.isNotEmpty()) controlRow() else null
    private val volumeRow = if (volumeControls.isNotEmpty()) controlRow() else null
    private val playIcon = MdiIconView(ctx.context)
    private val muteIcon = MdiIconView(ctx.context)
    private var slider: HaHorizontalSliderView? = null
    private var playButton: View? = null

    init {
        mediaRow?.let { row ->
            for (c in mediaControls) when (c) {
                "on_off" -> addCell(row, mushroomButton("mdi:power", "Power") {
                    call("media_player", if (current()?.state == "off") "turn_on" else "turn_off")
                })
                "shuffle" -> addCell(row, mushroomButton("mdi:shuffle", "Shuffle") {
                    val on = current()?.attributes?.get("shuffle") == true
                    call("media_player", "shuffle_set") { it.put("shuffle", !on) }
                })
                "previous" -> addCell(row, mushroomButton("mdi:skip-previous", "Previous track") { call("media_player", "media_previous_track") })
                "play_pause_stop" -> addCell(row, mushroomButton("mdi:play", "Play") { call("media_player", "media_play_pause") }.also { b ->
                    b.removeAllViews()
                    b.addView(playIcon, FrameLayout.LayoutParams(controlIconPx, controlIconPx, Gravity.CENTER))
                    playButton = b
                })
                "next" -> addCell(row, mushroomButton("mdi:skip-next", "Next track") { call("media_player", "media_next_track") })
                "repeat" -> addCell(row, mushroomButton("mdi:repeat", "Repeat") {
                    val next = when (current()?.attributes?.get("repeat")) { "off" -> "all"; "all" -> "one"; else -> "off" }
                    call("media_player", "repeat_set") { it.put("repeat", next) }
                })
            }
        }
        volumeRow?.let { row ->
            for (c in volumeControls) when (c) {
                "volume_mute" -> addCell(row, mushroomButton("mdi:volume-high", "Mute") {
                    val muted = current()?.attributes?.get("is_volume_muted") == true
                    call("media_player", "volume_mute") { it.put("is_volume_muted", !muted) }
                }.also { b ->
                    b.removeAllViews()
                    b.addView(muteIcon, FrameLayout.LayoutParams(controlIconPx, controlIconPx, Gravity.CENTER))
                })
                "volume_set" -> {
                    val s = HaHorizontalSliderView(ctx, ctx.theme.activeColor("media_player")) { frac ->
                        // media-player-volume-control.ts: mushroom-slider keeps the dropped volume (callShowing).
                        val vol = (frac * 100f).roundToInt() / 100.0
                        callShowing({ it.copy(attributes = it.attributes + ("volume_level" to vol)) }, "media_player", "volume_set") {
                            it.put("volume_level", vol)
                        }
                    }
                    slider = s
                    addCell(row, s, 3f, fill = true)
                }
                "volume_buttons" -> {
                    addCell(row, mushroomButton("mdi:volume-minus", "Volume down") { call("media_player", "volume_down") })
                    addCell(row, mushroomButton("mdi:volume-plus", "Volume up") { call("media_player", "volume_up") })
                }
            }
        }
        start()
    }

    private fun current(): EntityState? = eid?.let { ctx.store[it] }

    override fun render(s: EntityState?) {
        val attrs = s?.attributes.orEmpty()
        val off = s == null || s.state == "off" || s.isUnavailable
        val playing = s?.state == "playing"
        val color = ctx.theme.activeColor("media_player")
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:speaker", color, !off)
        setShapePicture(if (useMediaInfo && s != null && !off) s.entityPicture else null)
        val title = (attrs["media_title"] as? String)?.takeIf { it.isNotBlank() }
        val artist = (attrs["media_artist"] as? String)?.takeIf { it.isNotBlank() }
        if (useMediaInfo && title != null) {
            primary.text = title
        }
        val vol = (attrs["volume_level"] as? Number)?.toDouble()
        val base = if (useMediaInfo && title != null) artist ?: s?.friendlyName.orEmpty() else s?.formattedState() ?: "…"
        setSecondary(if (showVolumeLevel && vol != null && !off) "$base · ${(vol * 100).roundToInt()}%" else base)
        playIcon.setIcon(if (playing) "mdi:pause" else "mdi:play", ctx.theme.primaryTextColor)
        playButton?.contentDescription = if (playing) "Pause" else "Play"
        val muted = attrs["is_volume_muted"] == true
        muteIcon.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", ctx.theme.primaryTextColor)
        if (vol != null) slider?.setValue(vol.toFloat(), active = !muted && vol > 0)
        // media-player-volume-control.ts: `.disabled=${!isAvailable(entity) || isOff(entity)}`.
        slider?.isEnabled = !off
        volumeRow?.visibility = if (off) GONE else VISIBLE
        collapseWhen(off)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-lock-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomMediaPlayerCardSpec : CardSpec(
    type = "custom:mushroom-media-player-card",
    build = { MushroomMediaPlayerCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
