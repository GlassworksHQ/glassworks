/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Native `custom:mini-media-player` (kalkih): `artwork: default` (thumbnail), `cover` / `full-cover` (art behind a
 * dark scrim), `material` (art on the right) or `none`; a header with the icon, name, "title — artist" and power;
 * mute + volume slider (or ± with `volume_stateless`), previous / play-pause / next (and stop with
 * `hide: { stop: false }`), and a ticking progress line. `hide:` turns off `icon`, `name`, `info`, `power`,
 * `volume`, `mute`, `controls`, `prev`, `next`, `play_pause` and `progress`.
 */
class MiniMediaPlayerCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val eid = config.entity
    private val hide = config.raw.optJSONObject("hide") ?: JSONObject()
    private val artworkMode = config.raw.optString("artwork", "default").ifEmpty { "default" }
    private val stateless = config.raw.optBoolean("volume_stateless", false)
    private val backdrop = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = GONE }
    private val scrim = View(ctx.context).apply {
        visibility = GONE
        background = if (artworkMode == "material") {
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(ctx.theme.cardBackgroundColor, CardSurface.withAlpha(ctx.theme.cardBackgroundColor, 0f)))
        } else {
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x66000000, 0xCC000000.toInt()))
        }
    }
    private val iconView = MdiIconView(ctx.context)
    private val thumb = ImageView(ctx.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; visibility = GONE; clipToOutline = true }
    private val iconBox = FrameLayout(ctx.context)
    // mini-media-player's `.entity__info__name`: `overflow: hidden; text-overflow: ellipsis; white-space: nowrap`
    // (v1.16.12 src/style.ts:306-311).
    private val nameView = mushroomLabel(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM, cut = true)
    private val infoView = mushroomLabel(ctx, 12f, ctx.theme.secondaryTextColor)
    private val powerIcon = MdiIconView(ctx.context)
    private val powerBtn = iconButton(powerIcon, "Power")
    private val muteIcon = MdiIconView(ctx.context)
    private val muteBtn = iconButton(muteIcon, "Mute")
    private val prevIcon = MdiIconView(ctx.context)
    private val prevBtn = iconButton(prevIcon, "Previous track")
    private val playIcon = MdiIconView(ctx.context)
    private val playBtn = iconButton(playIcon, "Play")
    private val nextIcon = MdiIconView(ctx.context)
    private val nextBtn = iconButton(nextIcon, "Next track")
    private val stopIcon = MdiIconView(ctx.context)
    private val stopBtn = iconButton(stopIcon, "Stop")
    private val volDownIcon = MdiIconView(ctx.context)
    private val volDownBtn = iconButton(volDownIcon, "Volume down")
    private val volUpIcon = MdiIconView(ctx.context)
    private val volUpBtn = iconButton(volUpIcon, "Volume up")
    private val controlsRow = LinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val progress = MediaProgressView(ctx)
    private var slider: HaHorizontalSliderView? = null
    private var artUrl: String? = null
    private var last: EntityState? = null
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            updateProgress(last)
            ctx.main.postDelayed(this, 1_000L)
        }
    }

    private fun hidden(key: String, default: Boolean = false): Boolean = hide.optBoolean(key, default)

    init {
        if (artworkMode == "full-cover") minimumHeight = ctx.px(160f)
        if (artworkMode == "material") {
            addView(backdrop, LayoutParams(ctx.px(150f), MATCH_PARENT, Gravity.END))
            addView(scrim, LayoutParams(ctx.px(150f), MATCH_PARENT, Gravity.END))
        } else {
            addView(backdrop, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(scrim, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val content = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (artworkMode == "full-cover") Gravity.BOTTOM else Gravity.TOP
            setPadding(ctx.px(14f), ctx.px(12f), ctx.px(10f), ctx.px(10f))
        }
        iconBox.addView(iconView, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        iconBox.addView(thumb, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val texts = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.VERTICAL
            addView(nameView)
            addView(infoView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.px(3f) })
        }
        val header = LinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (!hidden("icon")) addView(iconBox, LinearLayout.LayoutParams(ctx.px(40f), ctx.px(40f)).apply { marginEnd = ctx.px(12f) })
            addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (!hidden("power")) addView(powerBtn, LinearLayout.LayoutParams(ctx.px(36f), ctx.px(36f)))
        }
        if (hidden("name")) nameView.visibility = GONE
        if (hidden("info")) infoView.visibility = GONE
        content.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val btn = ctx.px(36f)
        if (!hidden("volume")) {
            if (!hidden("mute")) controlsRow.addView(muteBtn, LinearLayout.LayoutParams(btn, btn))
            if (stateless) {
                controlsRow.addView(volDownBtn, LinearLayout.LayoutParams(btn, btn))
                controlsRow.addView(volUpBtn, LinearLayout.LayoutParams(btn, btn))
                controlsRow.addView(Space(ctx.context), LinearLayout.LayoutParams(0, 1, 1f))
            } else {
                val s = HaHorizontalSliderView(ctx, ctx.theme.primaryColor) { frac ->
                    call("volume_set") { it.put("volume_level", (frac * 100f).roundToInt() / 100.0) }
                }
                slider = s
                controlsRow.addView(s, LinearLayout.LayoutParams(0, ctx.px(28f), 1f).apply { marginStart = ctx.px(4f); marginEnd = ctx.px(8f) })
            }
        } else {
            controlsRow.addView(Space(ctx.context), LinearLayout.LayoutParams(0, 1, 1f))
        }
        if (!hidden("controls")) {
            if (!hidden("prev")) controlsRow.addView(prevBtn, LinearLayout.LayoutParams(btn, btn))
            if (!hidden("play_pause")) controlsRow.addView(playBtn, LinearLayout.LayoutParams(btn, btn))
            if (!hidden("stop", true)) controlsRow.addView(stopBtn, LinearLayout.LayoutParams(btn, btn))
            if (!hidden("next")) controlsRow.addView(nextBtn, LinearLayout.LayoutParams(btn, btn))
        }
        content.addView(controlsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.px(6f) })
        addView(content, LayoutParams(MATCH_PARENT, if (artworkMode == "full-cover") MATCH_PARENT else WRAP_CONTENT))
        addView(progress, LayoutParams(MATCH_PARENT, ctx.px(3f), Gravity.BOTTOM))

        isClickable = true
        setGuardedClickListener { ctx.performAction(ActionConfig.parse(config.raw.optJSONObject("tap_action")), eid) }
        bindHoldAction(cardHoldAction(config.raw, eid), eid)
        powerBtn.setGuardedClickListener { call(if (last?.state == "off" || last == null) "turn_on" else "turn_off") }
        muteBtn.setGuardedClickListener {
            val muted = last?.attributes?.get("is_volume_muted") == true
            call("volume_mute") { it.put("is_volume_muted", !muted) }
        }
        prevBtn.setGuardedClickListener { call("media_previous_track") }
        playBtn.setGuardedClickListener { call("media_play_pause") }
        nextBtn.setGuardedClickListener { call("media_next_track") }
        stopBtn.setGuardedClickListener { call("media_stop") }
        volDownBtn.setGuardedClickListener { call("volume_down") }
        volUpBtn.setGuardedClickListener { call("volume_up") }
        if (eid != null) observe(eid) { render(it) } else render(null)
    }

    private fun iconButton(icon: MdiIconView, description: String): FrameLayout = FrameLayout(ctx.context).apply {
        isClickable = true
        contentDescription = description
        addView(icon, FrameLayout.LayoutParams(ctx.px(22f), ctx.px(22f), Gravity.CENTER))
    }

    private fun call(service: String, extra: (JSONObject) -> Unit = {}) {
        val id = eid ?: return
        ctx.callService("media_player", service, JSONObject().put("entity_id", id).also(extra), null)
    }

    private fun render(s: EntityState?) {
        last = s
        val attrs = s?.attributes.orEmpty()
        val off = s == null || s.state == "off" || s.isUnavailable
        val playing = s?.state == "playing"
        val picture = if (s == null || off || artworkMode == "none") null else s.entityPicture
        setArtwork(picture)
        val backdropShown = backdrop.visibility == VISIBLE && artworkMode in setOf("cover", "full-cover")
        val fg = if (backdropShown) Color.WHITE else ctx.theme.primaryTextColor
        val fgSoft = if (backdropShown) CardSurface.withAlpha(Color.WHITE, 0.8f) else ctx.theme.secondaryTextColor

        // mini-media-player: `this.config.name || this.player.name`.
        val name = config.name(s)?.ifEmpty { null } ?: s?.friendlyName ?: eid.orEmpty()
        nameView.text = name
        nameView.setTextColor(fg)
        val title = (attrs["media_title"] as? String)?.takeIf { it.isNotBlank() }
        val artist = (attrs["media_artist"] as? String)?.takeIf { it.isNotBlank() }
        infoView.text = when {
            off -> s?.let { titleCase(it.state) } ?: "…"
            title != null && artist != null -> "$title — $artist"
            title != null -> title
            else -> titleCase(s.state)
        }
        infoView.setTextColor(fgSoft)
        iconView.setIcon(config.icon ?: MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:cast", if (playing) ctx.theme.primaryColor else fgSoft)
        powerIcon.setIcon("mdi:power", if (off) fgSoft else fg)
        for (i in listOf(prevIcon to "mdi:skip-previous", nextIcon to "mdi:skip-next", stopIcon to "mdi:stop",
            volDownIcon to "mdi:volume-minus", volUpIcon to "mdi:volume-plus")) {
            i.first.setIcon(i.second, fg)
        }
        playIcon.setIcon(if (playing) "mdi:pause" else "mdi:play", fg)
        playBtn.contentDescription = if (playing) "Pause" else "Play"
        val muted = attrs["is_volume_muted"] == true
        muteIcon.setIcon(if (muted) "mdi:volume-off" else "mdi:volume-high", fg)
        muteBtn.contentDescription = if (muted) "Unmute" else "Mute"
        (attrs["volume_level"] as? Number)?.toFloat()?.let { slider?.setValue(it, active = !muted && it > 0f) }
        controlsRow.visibility = if (off) GONE else VISIBLE
        updateProgress(s)
        setTicking(playing && isAttachedToWindow && isShown && !paused)
    }

    private fun setArtwork(url: String?) {
        if (url == artUrl) return
        artUrl = url
        // The previous track's art goes at once: until (or unless) the new one loads, the icon shows.
        backdrop.setImageDrawable(null); backdrop.visibility = GONE; scrim.visibility = GONE
        thumb.setImageDrawable(null); thumb.visibility = GONE; iconView.visibility = VISIBLE
        iconBox.background = null
        if (url == null) return
        ctx.loadImage(url, this) { bmp ->
            if (artUrl != url) return@loadImage
            if (bmp == null) return@loadImage
            if (artworkMode == "default") {
                thumb.setImageBitmap(bmp)
                thumb.visibility = VISIBLE
                iconView.visibility = GONE
                iconBox.background = GradientDrawable().apply { cornerRadius = ctx.px(6f).toFloat(); setColor(Color.BLACK) }
            } else {
                backdrop.setImageBitmap(bmp)
                backdrop.visibility = VISIBLE
                scrim.visibility = VISIBLE
            }
            render(last)
        }
    }

    private fun updateProgress(s: EntityState?) {
        val f = if (hidden("progress")) null else mediaProgressFraction(s, ctx.now())
        if (f == null) {
            progress.visibility = GONE
            return
        }
        progress.visibility = VISIBLE
        progress.setFraction(f, backdrop.visibility == VISIBLE)
    }

    private fun setTicking(on: Boolean) {
        if (on == ticking) return
        ticking = on
        ctx.main.removeCallbacks(tick)
        if (on) ctx.main.postDelayed(tick, 1_000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        setTicking(last?.state == "playing" && isShown && !paused)
    }

    override fun onDetachedFromWindow() {
        setTicking(false)
        super.onDetachedFromWindow()
    }

    /** A cached view another one hides stays attached: the position stops ticking, and is caught up on return. */
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        followShown()
    }

    /** Waiting (culled, its view hidden, the screen off): the position stops ticking, and is caught up as it resumes. */
    override fun onPausedChanged(paused: Boolean) {
        super.onPausedChanged(paused)
        followShown()
    }

    private fun followShown() {
        if (!isAttachedToWindow) return
        val drawn = isShown && !paused
        if (drawn) updateProgress(last)
        setTicking(last?.state == "playing" && drawn)
    }
}

/** How far through its track a media player is (0..1), advanced live while playing; null without duration. */
internal fun mediaProgressFraction(s: EntityState?, nowMs: Long = VitroClock.now()): Float? {
    if (s == null || s.state == "off" || s.isUnavailable) return null
    val attrs = s.attributes
    val duration = (attrs["media_duration"] as? Number)?.toDouble() ?: return null
    val position = (attrs["media_position"] as? Number)?.toDouble() ?: return null
    if (duration <= 0.0) return null
    var pos = position
    if (s.state == "playing") {
        val updatedAt = (attrs["media_position_updated_at"] as? String)?.let { raw ->
            runCatching { java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
        }
        if (updatedAt != null) pos += (nowMs - updatedAt).coerceAtLeast(0L) / 1000.0
    }
    return (pos / duration).toFloat().coerceIn(0f, 1f)
}

// ---------------------------------------------------------------------------------------------------------------
// custom:auto-entities
// ---------------------------------------------------------------------------------------------------------------

/** The 3 dp playback progress line along the bottom of the media card, filled in the theme's primary color. */
internal class MediaProgressView(private val ctx: VitroCardContext) : View(ctx.context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var fraction = 0f
    private var onArt = false

    fun setFraction(value: Float, overArtwork: Boolean) {
        if (value == fraction && overArtwork == onArt) return
        fraction = value
        onArt = overArtwork
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        track.color = CardSurface.withAlpha(if (onArt) Color.WHITE else ctx.theme.primaryTextColor, 0.18f)
        fill.color = ctx.theme.primaryColor
        canvas.drawRect(0f, 0f, w, h, track)
        canvas.drawRect(0f, 0f, w * fraction, h, fill)
    }
}

internal object MiniMediaPlayerCardSpec : CardSpec(
    type = "custom:mini-media-player",
    build = { MiniMediaPlayerCardView(ctx, card) },
)
