/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Bitmap
import android.graphics.Color
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.BigPictures
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaDropdown
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.PictureSlot
import dev.glassworks.engine.vitro.ui.SharpPictures
import dev.glassworks.engine.vitro.ui.SizedPicture
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.displayHeightPx
import dev.glassworks.engine.vitro.ui.displayWidthPx
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.i18n.Catalog
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.roundToInt

private val T = Catalog("vitro")

/**
 * Native `custom:mini-media-player`, ported from kalkih's mini-media-player 1.16.12 (src/main.ts, src/style.ts,
 * src/components/mediaControls.js, powerstrip.js, progress.js, src/model.ts): the icon or the art's thumbnail, the name
 * and the media line, the powerstrip (the idle view, the controls when the card is collapsed, the source menu, the
 * power button), the volume and media controls under it, and the progress bar along the bottom, laid out as a browser
 * lays out the card's flex rows ([MmpLayout]). [MmpConfig] reads the config, [MmpPlayer] the entity and the calls.
 */
class MiniMediaPlayerCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx), ExactHeight {
    private val c = MmpConfig(config.raw)
    private val eid = c.entity
    private val look = MmpTheme(ctx.theme)
    private val unit = 40f * (c.scale?.toFloat() ?: look.scale)
    private val fontCss = unit * 0.35f
    private val art = MmpArtView(ctx).apply { mode = c.artwork; visibility = GONE }
    private val iconView = MdiIconView(ctx.context)
    private val thumb = MmpThumbView(ctx).apply { visibility = GONE }
    private val nameView = text(fontCss, cut = true, view = ClippedNameText(ctx.context, ctx.dp)) as ClippedNameText
    private val mediaView = text(fontCss, cut = false)
    private val labelView = text(fontCss, cut = true)
    private val levelView = text(fontCss, cut = false)
    // The times are one line each (no wrap: a box a fraction short would break "-01:33 | " and lose its "| ").
    private val elapsedView = text(fontCss * 0.8f, cut = false).apply { maxLines = 1; setHorizontallyScrolling(true) }
    private val remainingView = text(fontCss * 0.8f, cut = false).apply { alpha = 0.5f; maxLines = 1; setHorizontallyScrolling(true) }
    private val durationView = text(fontCss * 0.8f, cut = false).apply { maxLines = 1; setHorizontallyScrolling(true) }
    private val slider = MmpSlider(ctx) { v -> send(player?.setVolume(v / 100.0)) }
    private val progress = MmpProgressBar(ctx).apply {
        heightCss = look.progressHeight(c.group)
        visibility = GONE
        // progress.js:119-124 handleSeek and 140-143 calcProgress: the position under the finger, kept in 0.1..duration.
        // Only while the bar shows (an active player with progress), as the bar is only on the page then.
        onSeek = { f ->
            player?.takeIf { it.isActive && it.hasProgress }?.let { p ->
                p.mediaDuration.takeIf { it > 0.0 }?.let { d -> send(p.seek(mmpSeekPosition(f, d))) }
            }
        }
        // progress.js:65-75: the times show the position under the finger while seeking (`seekProgress || progress`).
        onPreview = { f -> seekPreview = f; updateProgress() }
    }
    private val buttons = HashMap<Any, MmpIconButton>()
    private val sourceButton = MmpDropdownButton(ctx, unit, fontCss)
    /** The shortcuts, the text field and the speaker list, in a card with one of them. */
    private val more = if (c.shortcuts == null && c.tts == null && !c.hasGroupList) null
        else MmpAddsView(ctx, c, unit, fontCss, now = { player?.let { p -> (eid?.let { ctx.store[it] }?.let { MmpPlayer(it, c) } ?: p).let { it to groupOf(it) } } }) { ctx.callService(it.domain, it.service, it.data, null) }
    private var player: MmpPlayer? = null
    private var last: EntityState? = null
    /** `group_mgmt_entity` as Home Assistant last had it. */
    private var manager: EntityState? = null
    private var bitmap: Bitmap? = null
    private var artUrl: String? = null
    private val compactArt = PictureSlot()
    // Full-card artwork attaches to this card (art starts GONE until the first bitmap arrives, which would stall awaitShown).
    private val sizedArt = if (c.artwork == "default") null else SizedPicture(ctx, this) {
        if (width <= 0 || height <= 0) null
        else PictureBox(width, height, fills = c.artwork != "full-cover-fit", most = max(resources.displayWidthPx, resources.displayHeightPx), maxPixels = BigPictures.MAX_CARD_PIXELS)
    }
    private var input: MmpLayout.Input? = null
    private var result: MmpLayout.Result? = null
    private var ticking = false
    private val tick = object : Runnable {
        override fun run() {
            if (!ticking) return
            // A main-looper callback, outside the card's own guards: a throw shows HA's error card in the card's place
            // (CardSurface.guardedCallback) and the tick stops, rather than ending the app once a second.
            if (runGuarded("tick") { updateProgress() }) ctx.main.postDelayed(this, 1_000L) else ticking = false
        }
    }

    /** Whether the media line holds its parts as one cut run ([MmpSeparatorSpan]) or as text with its " - ". */
    private var shownCut: Boolean? = null

    private fun setMediaText(cut: Boolean) {
        if (shownCut == cut) return
        shownCut = cut
        val parts = shownParts.orEmpty()
        mediaView.text = if (cut) MmpSeparatorSpan.join(parts) else parts.joinToString(" - ")
        // `.entity__info__media`'s lines are HA's 1.6 line height, each with its leading split above and below.
        lineBox(ctx, mediaView, fontCss / ctx.theme.fontScale, 1.6f, cumulative = true, gecko = true)
    }

    /** The media line's parts and cut as last set (its text is made again only when they change). */
    private var shownParts: List<String>? = null
    private var shownShort = false

    /** The surface has an opacity of the theme's ([MmpTheme.surface]). */
    private var surfaceFaded = false

    /** `ha-card.--has-artwork[artwork*='cover']`: the art fills the card; text, icons and accent take the overlay's (#1666). */
    private var onArt = false

    /** The card is narrower than BREAKPOINT (390 px, const.ts:92), as its ResizeObserver last measured it. */
    private var narrow = false

    /** `ha-card.--responsive` (main.ts:225): narrow, or no icon. */
    private val responsive: Boolean get() = narrow || c.hide("icon")

    init {
        if (c.group) dropSurface()
        clipToPadding = false // .mmp__bg and .mmp__container cover ha-card's padding.
        nameView.cssTypeface = VitroFonts.typeface(ctx.context, look.nameWeight, fontCss)
        art.backdropUrl = c.background
        addView(art)
        addView(progress)
        addView(iconView)
        addView(thumb)
        for (v in listOf(nameView, mediaView, labelView, levelView, elapsedView, remainingView, durationView)) addView(v)
        mediaView.cssWrap()
        // Its line boxes start at its top; a short one is cut at half a unit (`max-height`), under its 22.4 px line.
        mediaView.gravity = Gravity.TOP or if (pageRtl(this)) Gravity.RIGHT else Gravity.START
        mediaView.transformationMethod = PageParagraph
        // progress.js:71-73: in RTL, "-01:33 | " takes the page's paragraph direction so it reads " | 01:33-".
        remainingView.transformationMethod = PageParagraph
        addView(slider)
        more?.let(::addView)
        sourceButton.setGuardedClickListener { showSources() }
        addView(sourceButton)
        isClickable = true
        // main.ts:278-281: a tap on the card runs `tap_action` (more-info by default); the controls stop theirs.
        setGuardedClickListener { ctx.performAction(ActionConfig.parse(tapAction()), eid) }
        if (eid != null) observe(eid) { render(it) } else render(null)
        c.groupManager?.let { id -> observe(id) { render(last) } }
    }

    /** The card's tap ([MmpConfig.tapActionJson]). */
    internal fun tapAction(): JSONObject = c.tapActionJson()

    private fun text(sizeCss: Float, cut: Boolean, view: TextView = if (cut) GeckoCutText(ctx.context) else TextView(ctx.context)): TextView = view.apply {
        // The card's own px (`calc(var(--mmp-unit) * 0.35)`), not HA's text scale.
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss)
        cssTypeface = VitroFonts.typeface(ctx.context, 400, sizeCss)
        includeFontPadding = false
        // A one-line text sits in the middle of its CSS line box, as the browser splits the leading.
        gravity = Gravity.CENTER_VERTICAL or if (pageRtl(this@MiniMediaPlayerCardView)) Gravity.RIGHT else Gravity.START
        if (this is GeckoCutText) pageParagraph = true
        if (cut) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    /** An `ha-icon-button` for [key]: 48 px inner button, its icon in the middle, HA's ripple. Made the first time it's needed. */
    private fun button(key: Any, onClick: () -> Unit): MmpIconButton = buttons.getOrPut(key) {
        MmpIconButton(ctx.context, ctx.dp, MmpLayout.buttonTopOffset(unit)).apply {
            isClickable = true
            // `--mdc-icon-size: calc(var(--mmp-unit) * 0.6)`, half a unit for the group button (powerstrip.js:150-152).
            val glyph = if (key == MmpStrip.GROUP) unit * 0.5f else unit * 0.6f
            val icon = px(glyph)
            addView(MdiIconView(ctx.context).apply { glyphPx = glyph * ctx.dp }, FrameLayout.LayoutParams(icon, icon, Gravity.CENTER))
            applyHaRipple(this, 24f * ctx.dp, ctx.theme.dark)
            this@MiniMediaPlayerCardView.addView(this)
        }
    }.also { b -> b.setGuardedClickListener { onClick() } }

    private fun send(calls: List<MmpPlayer.Call>?) {
        calls?.forEach { ctx.callService("media_player", it.service, it.data, null) }
    }

    private fun send(call: MmpPlayer.Call?) = send(call?.let { listOf(it) })

    // ---- colors (style.ts:4-76): the card's own variables over HA's, and white over the art.

    private fun themeColor(name: String): Int? = look.ownColor(name)

    private val accent: Int get() = (if (onArt) themeColor("mini-media-player-overlay-accent-color") else null) ?: themeColor("mini-media-player-accent-color") ?: ctx.theme.accentColor
    private val baseText: Int get() = themeColor("mini-media-player-base-color") ?: ctx.theme.primaryTextColor
    private val sliderTrack: Int get() = themeColor("ha-slider-track-color") ?: ctx.theme.color("disabled-color")

    /** main.ts:56-62: the group of `group_mgmt_entity`, from its last state, or of the card's own player [p]. */
    private fun groupOf(p: MmpPlayer): MmpGroup {
        c.groupManager?.let { id -> ctx.store[id] }?.let { manager = it }
        return c.groupOf(manager?.let { MmpPlayer(it, c) } ?: p)
    }

    private fun render(s: EntityState?) {
        // main.ts:43-53: the card takes a new player only from an entity HA has; one that goes away leaves the card
        // showing its last state.
        if (s == null && player != null) return
        last = s
        val p = s?.let { MmpPlayer(it, c) }
        player = p
        if (p == null) {
            // shouldUpdate (main.ts:115-126): without its entity the card draws nothing.
            for (i in 0 until childCount) getChildAt(i).visibility = GONE
            input = null
            setTicking(false)
            requestLayout()
            return
        }
        loadArt(if (p.hasArtwork) p.picture else null)
        // main.ts:240–254 draws non-default artwork behind the player. Only cover modes recolor its controls.
        val backgroundArt = p.hasArtwork && bitmap != null && c.artwork != "default"
        onArt = backgroundArt && (c.artwork == "cover" || c.artwork.startsWith("full-cover"))
        val text = if (onArt) themeColor("mini-media-player-overlay-base-color") ?: Color.WHITE else baseText
        val iconColor = if (onArt) text else themeColor("mini-media-player-icon-color") ?: themeColor("mini-media-player-base-color") ?: themeColor("paper-item-icon-color") ?: ctx.theme.stateIconColor
        val iconActive = if (onArt) text else themeColor("paper-item-icon-active-color") ?: text

        art.visibility = if (backgroundArt || c.background != null) VISIBLE else GONE
        art.bitmap = if (backgroundArt) bitmap else null
        art.opacity = if (onArt) look.artworkOpacity else look.backgroundOpacity
        val surface = look.surface(onArt)
        if (surface != null || surfaceFaded) fillFromCascade(surface ?: ctx.theme.cardBackgroundColor)
        surfaceFaded = surface != null
        art.setOverlay(themeColor("mini-media-player-overlay-color"), look.text("mini-media-player-overlay-color-stop"))

        // The icon (main.ts:283-311): the art's thumbnail while active with `artwork: default`, else the state's icon.
        val showIcon = !c.hide("icon")
        val showThumb = showIcon && p.isActive && bitmap != null && c.artwork == "default" && p.hasArtwork
        thumb.visibility = if (showThumb) VISIBLE else GONE
        if (!showThumb) thumb.bitmap = null
        if (showThumb) {
            thumb.bitmap = bitmap
            thumb.border = if (c.hide("artwork_border")) null else if (p.isPlaying) accent else ctx.theme.primaryTextColor
        }
        iconView.visibility = if (showIcon && !showThumb) VISIBLE else GONE
        val active = !c.hide("icon_state") && p.isActive
        iconView.setIcon(MdiIcons.resolveIconName(c.icon, s), if (active) iconActive else iconColor)

        // The name and the media line (main.ts:313-347).
        val group = groupOf(p)
        val count = if (c.showGroupCount) group.members.size.let { if (it > 1) " +${it - 1}" else "" } else ""
        nameView.setTextIfChanged((c.name ?: p.name) + count)
        nameView.setTextColor(text)
        nameView.visibility = if (c.hide("name") || c.flow) GONE else VISIBLE
        val inactiveCore = p.idle
        val short = c.info == "short" || !p.isActive
        val parts = p.mediaParts
        if (parts != shownParts || short != shownShort) {
            shownParts = parts
            shownShort = short
            // A short line is cut as one run, and the " - " between its parts is each span's `::before`, which isn't
            // text of the page: the separators are drawn ([MmpSeparatorSpan]), not written, so the line reads (and cuts)
            // as GeckoView's does ("Evening TideThe Placeholder T…"). A wrapping line keeps them as text, where it
            // breaks after the dash as the browser does.
            shownCut = null
            setMediaText(cut = short)
            mediaView.contentDescription = parts.joinToString(" - ")
        }
        mediaView.maxLines = if (short) 1 else Int.MAX_VALUE
        if (!short) { mediaView.ellipsize = null; mediaView.setHorizontallyScrolling(false) } else if (mediaView.ellipsize == null) mediaView.ellipsize = TextUtils.TruncateAt.END
        // `.entity__info__media`: the secondary text at 75 %; dimmed to half in the idle view; white over the art.
        mediaView.setTextColor(when {
            inactiveCore -> text
            // Its fallback isn't a color (`--mmp-text-color` without `var()`), so the line has the card's.
            onArt || c.background != null -> themeColor("mini-media-player-media-cover-info-color") ?: if (onArt) text else ctx.theme.primaryTextColor
            else -> themeColor("secondary-text-color") ?: ctx.theme.secondaryTextColor
        })
        mediaView.alpha = if (inactiveCore) 0.5f else 0.75f
        mediaView.visibility = if (c.hide("info") || c.flow || p.mediaInfo.isEmpty()) GONE else VISIBLE

        // The powerstrip (powerstrip.js:57-111).
        val strip = ArrayList<MmpStrip>()
        val showLabel = !c.hide("state_label")
        var stripControls: MmpLayout.Controls? = null
        if (p.isUnavailable) {
            if (showLabel) strip += MmpStrip.LABEL
            labelView.setTextIfChanged(mmpStateLabel("unavailable"))
        }
        if (!(p.isUnavailable && showLabel)) {
            if (p.idle) {
                if (p.isPaused) strip += MmpStrip.IDLE_PLAY
                else if (showLabel) { strip += MmpStrip.LABEL; labelView.setTextIfChanged(mmpStateLabel("idle")) }
            }
            if (p.isActive && c.hide("controls") != c.hide("volume")) {
                strip += MmpStrip.CONTROLS
                stripControls = controls(p, flow = c.flow)
            }
            if (p.sources.isNotEmpty() && !c.hide("source")) strip += MmpStrip.SOURCE
            if (c.groupEntities.isNotEmpty() && !c.hide("group_button")) strip += MmpStrip.GROUP
            if (!c.hide("power")) strip += MmpStrip.POWER
        }
        labelView.setTextColor(text)
        labelView.visibility = if (MmpStrip.LABEL in strip) VISIBLE else GONE
        val sourceIconOnly = c.sourceMode == "icon" || (p.isActive && c.hide("controls") != c.hide("volume")) || p.idle
        bindStrip(p, group, strip, sourceIconOnly, text)

        // The controls under the header (main.ts:187-193).
        val adds = if (!c.collapse && p.isActive) controls(p, flow = c.flow || responsive) else null
        bindControls(p, stripControls ?: adds, text)
        more?.bind(p, group, MmpColors(text, accent, themeColor("mini-media-player-button-color") ?: Color.argb(0x40, 255, 255, 255), onArt), underControls = adds != null)

        input = MmpLayout.Input(
            width = 0f,
            header = MmpLayout.Header(showIcon, nameView.visibility == VISIBLE, !c.hide("info") && !c.flow, short, inactiveCore),
            stripSpec = MmpLayout.Strip(strip, stripControls, sourceIconOnly, c.sourceMode == "full"),
            adds = adds,
            padding = look.padding(c, p),
            coverRatio = if (onArt && c.artwork.startsWith("full-cover")) {
                if (c.artwork == "full-cover-fit" || p.content == "music") 1f else 0.56f
            } else 0f,
            responsive = responsive,
            flow = c.flow,
            rtl = pageRtl(this),
        )
        updateProgress()
        setTicking(shouldTick())
        requestLayout()
        invalidate()
    }

    /** mediaControls.js:41-67: which controls a `mmp-media-controls` draws for this state. */
    private fun controls(p: MmpPlayer, flow: Boolean): MmpLayout.Controls {
        val volume = ArrayList<MmpControl>()
        if (!c.hide("volume")) {
            if (muteShown(p)) volume += MmpControl.MUTE
            if (c.volumeStateless) { volume += MmpControl.VOL_DOWN; volume += MmpControl.VOL_UP } else volume += MmpControl.SLIDER
            if (!c.hide("volume_level")) volume += MmpControl.LEVEL
        }
        val media = ArrayList<MmpControl>()
        if (!c.hide("controls")) {
            if (!c.hide("prev") && p.supportsPrev) media += MmpControl.PREV
            if (!c.hide("jump") && p.hasProgress) media += MmpControl.REWIND
            if (!c.hide("play_pause")) {
                if (p.assumedState) { media += MmpControl.PLAY; media += MmpControl.PAUSE } else media += MmpControl.PLAY_PAUSE
            }
            if (!c.hide("play_stop")) media += MmpControl.STOP
            if (!c.hide("jump") && p.hasProgress) media += MmpControl.FAST_FORWARD
            if (!c.hide("next") && p.supportsNext) media += MmpControl.NEXT
        }
        return MmpLayout.Controls(
            volume = volume,
            stateless = c.volumeStateless,
            shuffle = !c.hide("shuffle") && p.supportsShuffle,
            repeat = !c.hide("repeat") && p.supportsRepeat,
            media = media,
            flow = flow,
        )
    }

    /** mediaControls.js:164-210 renderMuteButton: `replace_mute`'s button, or mute where the player reports it. */
    private fun muteShown(p: MmpPlayer): Boolean = !c.hide("mute") && when (c.replaceMute) {
        "play", "play_pause", "stop", "play_stop", "next" -> true
        else -> p.supportsMute
    }

    private fun bindControls(p: MmpPlayer, controls: MmpLayout.Controls?, text: Int) {
        val shown = HashSet<Any>()
        fun bind(key: Any, icon: String, label: String, color: Int = text, onClick: () -> Unit) {
            val b = button(key, onClick)
            b.setIcon(icon, color)
            b.contentDescription = label
            b.alpha = 1f
            shown += key
        }
        if (controls != null) {
            for (k in controls.volume + controls.media) when (k) {
                MmpControl.MUTE -> when (c.replaceMute) {
                    "play", "play_pause" -> bind(k, if (p.isPlaying) "mdi:pause" else "mdi:play", playPauseLabel(p)) { send(buttons[k]?.playback(player)) }
                    "stop" -> bind(k, "mdi:stop", stopLabel()) { send(player?.stop()) }
                    "play_stop" -> bind(k, if (p.isPlaying) "mdi:stop" else "mdi:play", if (p.isPlaying) stopLabel() else playLabel()) { send(player?.playStop()) }
                    "next" -> bind(k, "mdi:skip-next", haUi("ui.card.media_player.media_next_track", "Next track")) { send(player?.next()) }
                    else -> bind(k, if (p.muted) "mdi:volume-off" else "mdi:volume-high", if (p.muted) T("vitro.media.unmute") else haUi("ui.card.media_player.volume_mute", "Mute")) { send(player?.toggleMute()) }
                }
                MmpControl.VOL_DOWN -> bind(k, "mdi:volume-minus", haUi("ui.card.media_player.volume_down", "Volume down")) { send(player?.volumeDown()) }
                MmpControl.VOL_UP -> bind(k, "mdi:volume-plus", haUi("ui.card.media_player.volume_up", "Volume up")) { send(player?.volumeUp()) }
                MmpControl.PREV -> bind(k, "mdi:skip-previous", haUi("ui.card.media_player.media_previous_track", "Previous track")) { send(player?.prev()) }
                MmpControl.NEXT -> bind(k, "mdi:skip-next", haUi("ui.card.media_player.media_next_track", "Next track")) { send(player?.next()) }
                MmpControl.REWIND -> bind(k, "mdi:rewind", T("vitro.media.rewind")) { send(player?.jump(-c.jumpAmount, ctx.now())) }
                MmpControl.FAST_FORWARD -> bind(k, "mdi:fast-forward", T("vitro.media.fast_forward")) { send(player?.jump(c.jumpAmount, ctx.now())) }
                MmpControl.PLAY -> bind(k, "mdi:play", playLabel()) { send(player?.play()) }
                MmpControl.PAUSE -> bind(k, "mdi:pause", pauseLabel()) { send(player?.pause()) }
                MmpControl.PLAY_PAUSE -> bind(k, if (p.isPlaying) "mdi:pause" else "mdi:play", playPauseLabel(p)) { send(buttons[k]?.playback(player)) }
                // mediaControls.js:225-232 and 258-260: with play_pause hidden, stop doubles as play.
                MmpControl.STOP -> if (c.hide("play_pause")) {
                    bind(k, if (p.isPlaying) "mdi:stop" else "mdi:play", if (p.isPlaying) stopLabel() else playLabel()) { send(player?.playStop()) }
                } else bind(k, "mdi:stop", stopLabel()) { send(player?.stop()) }
                else -> {}
            }
            if (controls.shuffle) bind(MmpControl.SHUFFLE, "mdi:shuffle", haUi("ui.card.media_player.shuffle", "Shuffle"), if (p.shuffle) accent else text) { send(player?.toggleShuffle()) }
            if (controls.repeat) {
                val icon = when (p.repeat) { "one" -> "mdi:repeat-once"; "all" -> "mdi:repeat"; else -> "mdi:repeat-off" }
                bind(MmpControl.REPEAT, icon, haUi("ui.card.media_player.repeat", "Repeat"), if (p.repeat == "one" || p.repeat == "all") accent else text) { send(player?.toggleRepeat()) }
            }
        }
        val sliderShown = controls?.volume?.contains(MmpControl.SLIDER) == true
        slider.visibility = if (sliderShown) VISIBLE else GONE
        if (sliderShown) {
            slider.track = if (onArt) themeColor("mini-media-player-overlay-color") ?: Color.argb(0xBF, 255, 255, 255) else sliderTrack
            slider.indicator = if (onArt) accent else themeColor("primary-color") ?: ctx.theme.primaryColor
            slider.bind(c.minVolume, c.maxVolume, c.volumeStep?.takeIf { it != 0.0 } ?: 1.0, p.vol * 100.0, p.muted, haUi("ui.card.media_player.volume", "Volume"))
        }
        val levelShown = controls?.volume?.contains(MmpControl.LEVEL) == true
        levelView.visibility = if (levelShown) VISIBLE else GONE
        levelView.setTextIfChanged("${p.volPercent}%")
        levelView.setTextColor(text)
        for ((key, b) in buttons) if (key is MmpControl && key !in shown) b.visibility = GONE else if (key is MmpControl) b.visibility = VISIBLE
    }

    private fun bindStrip(p: MmpPlayer, group: MmpGroup, strip: List<MmpStrip>, sourceIconOnly: Boolean, text: Int) {
        for (s in listOf(MmpStrip.IDLE_PLAY, MmpStrip.GROUP, MmpStrip.POWER)) buttons[s]?.visibility = if (s in strip) VISIBLE else GONE
        if (MmpStrip.IDLE_PLAY in strip) {
            val b = button(MmpStrip.IDLE_PLAY) { send(buttons[MmpStrip.IDLE_PLAY]?.playback(player)) }
            b.setIcon(if (p.isPlaying) "mdi:pause" else "mdi:play", text)
            b.contentDescription = playPauseLabel(p)
            b.visibility = VISIBLE
        }
        if (MmpStrip.GROUP in strip) {
            val b = button(MmpStrip.GROUP) { more?.toggleGroup(); render(last) }
            val open = more?.groupOpen == true
            b.setIcon(c.groupIcon, if (open) accent else text)
            b.contentDescription = T("vitro.media.group")
            // `?inactive=${!this.player.isGrouped}`: half opacity, but not while the list is open (`[color]`).
            b.alpha = if (p.group.size > 1 || open) 1f else 0.5f
            b.visibility = VISIBLE
        }
        if (MmpStrip.POWER in strip) {
            val b = button(MmpStrip.POWER) { send(player?.toggle()) }
            // `?color=${this.powerColor}`: the accent while active, with `hide.power_state: false`.
            b.setIcon("mdi:power", if (p.isActive && !c.hide("power_state")) accent else text)
            b.contentDescription = T("vitro.power")
            b.visibility = VISIBLE
        }
        sourceButton.visibility = if (MmpStrip.SOURCE in strip) VISIBLE else GONE
        if (MmpStrip.SOURCE in strip) {
            sourceButton.show(if (sourceIconOnly) null else p.source, text)
            sourceButton.contentDescription = T("vitro.media.source", "source" to p.source.orEmpty())
        }
    }

    /** sourceMenu.ts / dropdown.js: the player's sources; picking another one selects it. */
    private fun showSources() {
        val p = player ?: return
        val list = p.sources
        if (list.isEmpty()) return
        val options = list.map { it to it.orEmpty() }
        sourceMenu.options(sourceButton, ctx.theme, options, p.source, HaDropdown.Placement.MiniSource(unit)) { pick ->
            if (pick != player?.source) send(player?.setSource(pick))
        }
    }

    private val sourceMenu = HaDropdownPopup()

    private fun clearArt(dropUrl: Boolean) {
        if (dropUrl) {
            compactArt.clear()
            artUrl = null
        }
        bitmap = null
        art.bitmap = null
        thumb.bitmap = null
        sizedArt?.let { SharpPictures.shows(it, null); if (dropUrl) it.clear() }
    }

    private fun loadArt(url: String?) {
        if (url == null) { if (artUrl != null || bitmap != null) clearArt(dropUrl = true); return }
        if (url == artUrl) return
        artUrl = url
        // main.ts:366-376: old art stays until loaded; non-default covers use SizedPicture, default stays compact.
        val sized = sizedArt
        if (sized != null) sized.load(url, keepCover = bitmap != null) { bmp -> artArrived(url, bmp) }
        else ctx.loadImage(url, this, slot = compactArt) { bmp -> artArrived(url, bmp) }
    }

    /** An image load's answer, from the loader's callback: under the card's guard, so a throw shows HA's error card. */
    internal fun artArrived(url: String, bmp: Bitmap?) = runGuarded("art") { onArtLoaded(url, bmp) }

    /**
     * The art for [url] arrived ([bmp]) or failed (null). Only the current track's counts. A failed load drops the
     * previous track's art (main.ts:366-376 sets the new URL either way; the page's background then shows nothing).
     */
    internal fun onArtLoaded(url: String, bmp: Bitmap?) {
        if (artUrl != url || bmp?.isRecycled == true || (bmp == null && bitmap == null)) return
        if (bmp == null) clearArt(dropUrl = false) else bitmap = bmp
        render(last)
    }

    /** The art the card draws now (tests). */
    internal val shownArt: Bitmap? get() = bitmap

    /** The share of the track under the finger while the bar is pressed, null otherwise. */
    private var seekPreview: Float? = null

    private fun playLabel() = haUi("ui.card.media_player.media_play", "Play")
    private fun pauseLabel() = haUi("ui.card.media_player.media_pause", "Pause")
    private fun stopLabel() = haUi("ui.card.media_player.media_stop", "Stop")
    private fun playPauseLabel(p: MmpPlayer) = if (p.isPlaying) pauseLabel() else playLabel()

    private fun updateProgress() {
        val p = player
        val shown = p != null && p.isActive && p.hasProgress
        progress.visibility = if (shown) VISIBLE else GONE
        // The bar gone (the player went off mid-drag), its gesture ends with no seek.
        if (!shown) progress.cancelSeek()
        progress.contentDescription = haUi("ui.card.media_player.track_position", "Track position")
        val runtime = shown && !c.hide("runtime")
        for (v in listOf(elapsedView, remainingView, durationView)) v.visibility = if (runtime) VISIBLE else GONE
        if (!shown || p == null) return
        val pos = p.progress(ctx.now())
        val d = p.mediaDuration
        progress.fraction = if (d > 0.0 && !pos.isNaN()) (pos / d).toFloat() else 0f
        // progress.js:192-194: not playing, the bar is `--disabled-text-color`.
        progress.fill = if (p.isPlaying) accent else ctx.theme.disabledTextColor
        progress.invalidate()
        if (runtime) {
            val text = if (onArt) themeColor("mini-media-player-overlay-base-color") ?: Color.WHITE else baseText // --mmp-text-color (#1841)
            val before = elapsedView.text.length + remainingView.text.length + durationView.text.length
            val at = seekPreview?.let { mmpSeekPosition(it, d) } ?: pos
            elapsedView.setTextIfChanged(MmpPlayer.time(at))
            remainingView.setTextIfChanged("-${MmpPlayer.time(d - at)} | ")
            durationView.setTextIfChanged(MmpPlayer.time(d))
            // A time of another length moves the others: the card places them again.
            if (elapsedView.text.length + remainingView.text.length + durationView.text.length != before) requestLayout()
            for (v in listOf(elapsedView, remainingView, durationView)) v.setTextColor(text)
        }
    }

    // ---- measure and layout: every box from MmpLayout, in CSS px, placed on device px.

    private val measurer = object : MmpLayout.Text {
        private fun w(tv: TextView): Float = tv.paint.measureText(tv.text.toString()) / ctx.dp
        override fun nameWidth() = if (nameView.visibility == VISIBLE) w(nameView) else 0f
        // The line as one run, its separators included (a short line draws them: [MmpSeparatorSpan]).
        // A short line measures as it draws, its separators' spans included, so the box its width makes holds it whole.
        override fun mediaWidth() = if (mediaView.visibility != VISIBLE) 0f
            else if (shownShort) Layout.getDesiredWidth(mediaView.text, mediaView.paint) / ctx.dp
            else mediaView.paint.measureText(shownParts.orEmpty().joinToString(" - ")) / ctx.dp
        override fun mediaHeight(width: Float, short: Boolean): Float {
            if (mediaView.visibility != VISIBLE || mediaView.text.isEmpty()) return 0f
            val line = fontCss * 1.6f
            if (short) return line
            val px = (width * ctx.dp).toInt().coerceAtLeast(1)
            val plain = shownParts.orEmpty().joinToString(" - ")
            breakWordLines(plain, mediaView.paint, width * ctx.dp, ctx.dp)?.let { return it.size * line }
            val l = StaticLayout.Builder.obtain(plain, 0, plain.length, mediaView.paint, px)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setIncludePad(false).build()
            return l.lineCount * line
        }
        override fun labelWidth() = w(labelView)
        override fun levelWidth() = w(levelView)
        // dropdown.js: the name, then the chevron (0.6 unit), inside the button's 8 px slot margins.
        override fun sourceWidth(): Float = w(sourceButton.label) + unit * 0.6f + 16f
        override fun moreHeight(width: Float): Float = more?.takeIf { it.visibility != GONE }?.heightCss(width) ?: 0f
    }

    /** [MmpLayout]'s own height, never rounded, in the cell's exact width: cover art is as tall as the card is wide (#3469). */
    override val exactHeightPx: Float
        get() {
            val css = (ExactOrigin.exactWidthOf(this) ?: return Float.NaN) / ctx.dp
            val i = input ?: return Float.NaN
            // The layout the measure made, when the cell is as wide as its whole px.
            return (result?.takeIf { css == measuredWidth / ctx.dp } ?: playerLayout().layout(i.at(css))).height * ctx.dp
        }

    private fun playerLayout() = MmpLayout(unit, borderCss, c.group, measurer, activeCardMod.paddingInsets)

    override fun measureCard(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wPx = MeasureSpec.getSize(widthMeasureSpec)
        val base = input
        if (base == null || wPx <= 0) {
            setMeasuredDimension(wPx, 0)
            return
        }
        val widthCss = wPx / ctx.dp
        // main.ts:395-403 computeRect: `width + left * 2 < BREAKPOINT`, the host's own left padding being 0.
        if ((widthCss < 390f) != narrow) {
            narrow = widthCss < 390f
            render(last)
        }
        val i = input ?: return setMeasuredDimension(wPx, 0)
        val r = playerLayout().layout(i.at(widthCss))
        result = r
        val hPx = px(r.height)
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            if (v.visibility == GONE) continue
            val b = boxOf(v, r, widthCss) ?: MmpBox(0f, 0f, 0f, 0f)
            // `.entity__info__name` is cut with an ellipsis, but where not one letter fits before the "…" GeckoView
            // draws the name itself, clipped at its box ("Re" in the 12 px info of a 150 px card).
            if (v === nameView) nameView.fitName(b.w)
            if (v === more) more?.placedAt(b.x, b.y)
            // Round media and time widths up so the last glyph stays on the line without an ellipsis.
            val w = if (v === mediaView || v === elapsedView || v === remainingView || v === durationView) Math.ceil((b.w * ctx.dp).toDouble()).toInt() else px(b.w)
            // A short line that fits reads as the page's spans do, each part its own text with the " - " between
            // ("Evening Tide", "The Placeholder Trio"); only a line its box cuts is one run, as Gecko cuts it.
            if (v === mediaView && shownShort) {
                val plain = shownParts.orEmpty().joinToString(" - ")
                setMediaText(cut = Layout.getDesiredWidth(plain, mediaView.paint) > w)
            } else if (v === mediaView) {
                // `word-break: break-word`: a word wider than the box breaks between letters, as Gecko breaks it.
                val plain = shownParts.orEmpty().joinToString(" - ")
                val want = breakWordLines(plain, mediaView.paint, b.w * ctx.dp, ctx.dp)?.joinToString("\n") ?: plain
                if (mediaView.text.toString() != want) {
                    mediaView.text = want
                    lineBox(ctx, mediaView, fontCss / ctx.theme.fontScale, 1.6f, cumulative = true, gecko = true)
                    shownCut = null
                }
            }
            v.measure(MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(b.h).coerceAtLeast(0), MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(wPx, hPx)
    }

    private fun px(css: Float): Int = (css * ctx.dp).roundToInt()

    /**
     * Where `ha-state-icon`, [g] tall at `vertical-align: middle`, starts in its [line] px line (CSS px): its middle half the
     * unrounded x-height over GeckoView's baseline ([CssLineBoxSpan.geckoAbove]), 8.97 px down at 1.5x, not 9.3 (#2656).
     */
    private fun iconTop(line: Float, g: Float): Float {
        val p = nameView.paint
        val fm = p.fontMetrics
        val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, p.textSize, line * ctx.dp)
        return (above - GeckoMiddleIcon.xHeight(p) / 2f) / ctx.dp - g / 2f
    }

    /** Where [v] goes, CSS px from the card's outer edge, or null to leave it out. */
    private fun boxOf(v: View, r: MmpLayout.Result, widthCss: Float): MmpBox? {
        val line = fontCss * 1.6f
        return when {
            v === art || v === progress -> borderCss.let { b -> MmpBox(b, b, widthCss - 2 * b, r.height - 2 * b) }
            // ha-state-icon, inline in a unit-tall line, `vertical-align: middle` ([iconTop]). Its glyph is `--mdc-icon-size:
            // calc(var(--mmp-unit) * 0.6)`: 24 px at scale 1, 30 at 1.25 (HA's page, #1666).
            v === iconView -> r.icon?.let { val g = unit * 0.6f; MmpBox(it.x + (it.w - g) / 2f, it.y + iconTop(it.h, g), g, g) }
            v === thumb -> r.icon
            v === nameView -> r.name
            v === mediaView -> r.media
            v === labelView -> r.strip.firstOrNull { it.first == MmpStrip.LABEL }?.second
            v === sourceButton -> r.strip.firstOrNull { it.first == MmpStrip.SOURCE }?.second
            v === more -> r.more
            v === slider -> r.controls.firstOrNull { it.first == MmpControl.SLIDER }?.second?.let { MmpBox(it.x - 8f, it.y - 14f, it.w + 16f, 32f) }
            v === levelView -> r.controls.firstOrNull { it.first == MmpControl.LEVEL }?.second
            v === elapsedView || v === remainingView || v === durationView -> runtimeBox(v, r, widthCss, line * 0.8f)
            else -> buttons.entries.firstOrNull { it.value === v }?.key?.let { key ->
                when (key) {
                    is MmpControl -> r.controls.firstOrNull { it.first == key }?.second
                    is MmpStrip -> r.strip.firstOrNull { it.first == key }?.second
                    else -> null
                }
            }
        }
    }

    /** progress.js:157-168: the times over the bar, [MmpTheme.timesInset] in from the card's sides and 6 px above the bar. */
    private fun runtimeBox(v: View, r: MmpLayout.Result, widthCss: Float, line: Float): MmpBox {
        val border = borderCss
        val y = r.height - border - look.progressHeight(c.group) - 6f - line
        fun w(tv: TextView) = tv.paint.measureText(tv.text.toString()) / ctx.dp
        val right = widthCss - border - look.timesInset
        val box = when (v) {
            elapsedView -> MmpBox(border + look.timesInset, y, w(elapsedView), line)
            durationView -> MmpBox(right - w(durationView), y, w(durationView), line)
            else -> MmpBox(right - w(durationView) - w(remainingView), y, w(remainingView), line)
        }
        return if (pageRtl(this)) box.copy(x = widthCss - box.x - box.w) else box
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val r = result ?: return
        val widthCss = (right - left) / ctx.dp
        spillIfOutside(r, widthCss)
        val rtl = pageRtl(this)
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            if (v.visibility == GONE) continue
            val b = boxOf(v, r, widthCss) ?: continue
            val x = px(b.x)
            // The name's middle is its line's, to the nearest px; TextView would drop the half of an odd rest.
            val y = if (v === nameView) ((b.y + b.h / 2f) * ctx.dp - nameView.textHeight / 2f).roundToInt() - (v.measuredHeight - nameView.textHeight) / 2 else px(b.y)
            if (v === mediaView) cutLikeGecko(b.w)
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
            (v as? MmpIconButton)?.placedAt((if (rtl) b.right * ctx.dp - v.right else b.x * ctx.dp - x), b.y * ctx.dp - y)
        }
        for (v in arrayOf(art, progress)) v.reachDown(bottom - top - measuredHeight)
        val radius = (if (c.group) 0f else ctx.theme.cardBorderRadiusDp) * ctx.dp
        art.radiusPx = radius
        val border = borderCss
        art.playerPadding = activeCardMod.paddingInsets
        art.playerTop = (r.player.y - border) * ctx.dp
        // The player follows the bottom of the content box (`align-self: flex-end`) if the card gains a pixel.
        art.playerBottom = (r.player.bottom - border) * ctx.dp + (bottom - top - measuredHeight).coerceAtLeast(0)
        progress.radiusPx = radius
    }

    /**
     * A short media line in [boxCss]: cut with an ellipsis after the characters that end before it, as Gecko's
     * TextOverflow cuts; where not even the first one fits before the "…", GeckoView draws no "…" but the line itself,
     * clipped at the box (the 12 px info of a 150 px card shows "Ev").
     */
    private fun cutLikeGecko(boxCss: Float) {
        if (!shownShort) return
        val t = mediaView.text
        if (t.isEmpty()) return
        val clip = noLetterFits(mediaView, boxCss, ctx.dp)
        val want = if (clip) null else TextUtils.TruncateAt.END
        if (mediaView.ellipsize != want) {
            mediaView.ellipsize = want
            mediaView.setHorizontallyScrolling(clip)
            mediaView.measure(MeasureSpec.makeMeasureSpec(mediaView.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(mediaView.measuredHeight, MeasureSpec.EXACTLY))
        }
    }

    /**
     * `ha-card { overflow: visible }` (style.ts:77-88): a card too narrow for its controls (the volume group's 148 px in
     * a 150 px card) or its level lets them run past its edge, where HA's page draws them over the next card. The card
     * stops clipping its children then ([spillContent]), and clips again once they fit.
     */
    private fun spillIfOutside(r: MmpLayout.Result, widthCss: Float) {
        val boxes = r.controls.map { it.second } + r.strip.map { it.second } + listOfNotNull(r.media, r.name)
        val out = boxes.any { it.x < -0.5f || it.right > widthCss + 0.5f || it.bottom > r.height + 0.5f } || more?.let { it.visibility != GONE && it.spills } == true
        if (out) spillContent(this) else unspillContent(this)
    }

    private fun setTicking(on: Boolean) {
        if (on == ticking) return
        ticking = on
        ctx.main.removeCallbacks(tick)
        if (on) ctx.main.postDelayed(tick, 1_000L)
    }

    private fun shouldTick(): Boolean {
        val p = player ?: return false
        return p.isPlaying && p.isActive && p.hasProgress && isAttachedToWindow && isShown && !paused
    }

    /** The card failed (HA's error card shows): its tick ends. */
    override fun onCardFailed() {
        setTicking(false)
        sourceMenu.dismiss()
        more?.dismiss()
    }

    /**
     * The ha-card's border in CSS px as the card draws it: whole device px, as GeckoView snaps it (1 CSS px is 1 device
     * px at density 1.5, so 0.67 CSS px). The rows inside are that much wider than at a full CSS px: the device run's 150
     * px card has a 12.67 px info, where "at" (12.2 px) keeps to one line.
     */
    private val borderCss: Float get() = if (c.group) 0f else drawnBorderPx / ctx.dp

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        setTicking(shouldTick())
    }

    override fun onDetachedFromWindow() {
        setTicking(false)
        sourceMenu.dismiss()
        more?.dismiss()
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
        // A failed card (HA's error card) has nothing to catch up; a healthy one catches up under its guard, and ticks
        // again only if that ran.
        if (failure != null) return
        if (isShown && !paused && !runGuarded("resume") { updateProgress() }) return
        setTicking(shouldTick())
    }
}
