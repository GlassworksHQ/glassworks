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
import android.widget.PopupMenu
import android.widget.TextView
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.runGuarded
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Native `custom:mini-media-player`, ported from kalkih's mini-media-player 1.16.12 (src/main.ts, src/style.ts,
 * src/components/mediaControls.js, powerstrip.js, progress.js, src/model.ts): the icon or the art's thumbnail, the name
 * and the media line, the powerstrip (the idle view, the controls when the card is collapsed, the source menu, the
 * power button), the volume and media controls under it, and the progress bar along the bottom, laid out as a browser
 * lays out the card's flex rows ([MmpLayout]). [MmpConfig] reads the config, [MmpPlayer] the entity and the calls.
 */
class MiniMediaPlayerCardView(ctx: VitroCardContext, private val config: CardConfig) : CardSurface(ctx) {
    private val c = MmpConfig(config.raw)
    private val eid = c.entity
    private val unit = 40f * c.scale.toFloat()
    private val fontCss = unit * 0.35f
    private val art = MmpArtView(ctx).apply { mode = c.artwork; visibility = GONE }
    private val iconView = MdiIconView(ctx.context)
    private val thumb = MmpThumbView(ctx).apply { visibility = GONE }
    private val nameView = text(fontCss, cut = true)
    private val mediaView = text(fontCss, cut = false)
    private val labelView = text(fontCss, cut = true)
    private val levelView = text(fontCss, cut = false)
    private val elapsedView = text(fontCss * 0.8f, cut = false)
    private val remainingView = text(fontCss * 0.8f, cut = false).apply { alpha = 0.5f }
    private val durationView = text(fontCss * 0.8f, cut = false)
    private val slider = MmpSlider(ctx) { v -> send(player?.setVolume(v / 100.0)) }
    private val progress = MmpProgressBar(ctx).apply {
        heightCss = if (c.group) 4f else 6f
        visibility = GONE
        // progress.js:119-124 handleSeek and 140-143 calcProgress: the position under the finger, kept in 0.1..duration.
        onSeek = { f -> player?.let { p -> p.mediaDuration.takeIf { it > 0.0 }?.let { d -> send(p.seek((f * d).coerceIn(0.1, d))) } } }
    }
    private val buttons = HashMap<Any, FrameLayout>()
    /** The source menu's button: its name and chevron placed as dropdown.js places them, whenever it's laid out. */
    private val sourceButton = object : FrameLayout(ctx.context) {
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = layoutSource(right - left, bottom - top)
    }
    // `mmp-button { font-weight: 500 }` (button.ts).
    private val sourceLabel = text(fontCss, cut = true).apply { cssTypeface = VitroFonts.typeface(ctx.context, 500, fontCss) }
    private val sourceIcon = MdiIconView(ctx.context)
    private var player: MmpPlayer? = null
    private var last: EntityState? = null
    private var bitmap: Bitmap? = null
    private var artUrl: String? = null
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
        lineBox(ctx, mediaView, fontCss / ctx.theme.fontScale, 1.6f, cumulative = true)
    }

    /** The media line's parts and cut as last set (its text is made again only when they change). */
    private var shownParts: List<String>? = null
    private var shownShort = false

    /** `ha-card.--has-artwork[artwork*='cover']`: the art fills the card and its text is white. */
    private var onArt = false

    /** The card is narrower than BREAKPOINT (390 px, const.ts:92), as its ResizeObserver last measured it. */
    private var narrow = false

    /** `ha-card.--responsive` (main.ts:225): narrow, or no icon. */
    private val responsive: Boolean get() = narrow || c.hide("icon")

    init {
        if (c.group) dropSurface()
        addView(art)
        addView(progress)
        addView(iconView)
        addView(thumb)
        for (v in listOf(nameView, mediaView, labelView, levelView, elapsedView, remainingView, durationView)) addView(v)
        mediaView.cssWrap()
        // Its line boxes start at its top; a short one is cut at half a unit (`max-height`), under its 22.4 px line.
        mediaView.gravity = Gravity.TOP or Gravity.START
        addView(slider)
        sourceButton.isClickable = true
        sourceButton.addView(sourceLabel)
        sourceButton.addView(sourceIcon)
        sourceButton.setGuardedClickListener { showSources() }
        addView(sourceButton)
        isClickable = true
        // main.ts:278-281: a tap on the card runs `tap_action` (more-info by default); the controls stop theirs.
        setGuardedClickListener { ctx.performAction(ActionConfig.parse(tapAction()), eid) }
        if (eid != null) observe(eid) { render(it) } else render(null)
    }

    /** handleClick.js reads a `url` action's `url` where HA's actions read `url_path`. */
    private fun tapAction(): JSONObject {
        val t = c.tapAction
        // config.ts:31-35 puts a supplied `tap_action` in place of its `{action: 'more-info'}` default, and
        // handleClick.js:10 switches on `action`: an object without one does nothing.
        if (!t.has("action")) return JSONObject().put("action", "none")
        if (t.optString("action") != "url" || t.has("url_path")) return t
        return JSONObject(t.toString()).put("url_path", t.optString("url", ""))
    }

    private fun text(sizeCss: Float, cut: Boolean): TextView = (if (cut) GeckoCutText(ctx.context) else TextView(ctx.context)).apply {
        // The card's own px (`calc(var(--mmp-unit) * 0.35)`), not HA's text scale.
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeCss)
        cssTypeface = VitroFonts.typeface(ctx.context, 400, sizeCss)
        includeFontPadding = false
        // A one-line text sits in the middle of its CSS line box, as the browser splits the leading.
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        if (cut) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    /** An `ha-icon-button` for [key]: 48 px, its icon in the middle, HA's ripple. Made the first time it's needed. */
    private fun button(key: Any, onClick: () -> Unit): FrameLayout = buttons.getOrPut(key) {
        MmpIconButton(ctx.context, ctx.dp).apply {
            isClickable = true
            // `--mdc-icon-size: calc(var(--mmp-unit) * 0.6)`, half a unit for the group button (powerstrip.js:150-152).
            val icon = px(if (key == MmpStrip.GROUP) unit * 0.5f else unit * 0.6f)
            addView(MdiIconView(ctx.context), FrameLayout.LayoutParams(icon, icon, Gravity.CENTER))
            applyHaRipple(this, 24f * ctx.dp, ctx.theme.dark)
            this@MiniMediaPlayerCardView.addView(this)
        }
    }.also { b -> b.setGuardedClickListener { onClick() } }

    private fun send(calls: List<MmpPlayer.Call>?) {
        calls?.forEach { ctx.callService("media_player", it.service, it.data, null) }
    }

    private fun send(call: MmpPlayer.Call?) = send(call?.let { listOf(it) })

    // ---- colors (style.ts:4-76): the card's own variables over HA's, and white over the art.

    private fun themeColor(name: String): Int? =
        ThemeResolver.parseColor(ctx.theme.vars[name]?.let { ThemeResolver.resolveValue(it, ctx.theme.vars, 0) })

    private val accent: Int get() = themeColor("mini-media-player-accent-color") ?: ctx.theme.accentColor
    private val baseText: Int get() = themeColor("mini-media-player-base-color") ?: ctx.theme.primaryTextColor
    private val sliderTrack: Int get() = themeColor("ha-slider-track-color") ?: themeColor("disabled-color")
        ?: if (ctx.theme.dark) 0xFF464646.toInt() else 0xFFBDBDBD.toInt()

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
        val fullArt = c.artwork == "cover" || c.artwork.startsWith("full-cover")
        onArt = p.hasArtwork && bitmap != null && fullArt
        val text = if (onArt) Color.WHITE else baseText
        val iconColor = if (onArt) Color.WHITE else themeColor("mini-media-player-icon-color") ?: themeColor("mini-media-player-base-color")
            ?: themeColor("paper-item-icon-color") ?: ctx.theme.stateIconColor
        val iconActive = if (onArt) Color.WHITE else themeColor("paper-item-icon-active-color") ?: text

        art.visibility = if (onArt) VISIBLE else GONE
        art.bitmap = if (onArt) bitmap else null

        // The icon (main.ts:283-311): the art's thumbnail while active with `artwork: default`, else the state's icon.
        val showIcon = !c.hide("icon")
        val showThumb = showIcon && p.isActive && bitmap != null && c.artwork == "default" && p.hasArtwork
        thumb.visibility = if (showThumb) VISIBLE else GONE
        if (showThumb) {
            thumb.bitmap = bitmap
            thumb.border = if (c.hide("artwork_border")) null else if (p.isPlaying) accent else ctx.theme.primaryTextColor
        }
        iconView.visibility = if (showIcon && !showThumb) VISIBLE else GONE
        val active = !c.hide("icon_state") && p.isActive
        iconView.setIcon(MdiIcons.resolveIconName(c.icon, s), if (active) iconActive else iconColor)

        // The name and the media line (main.ts:313-347).
        val count = if (c.showGroupCount) p.group.size.let { if (it > 1) " +${it - 1}" else "" } else ""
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
        mediaView.setTextColor(if (inactiveCore) text else if (onArt) Color.WHITE else themeColor("secondary-text-color") ?: ctx.theme.secondaryTextColor)
        mediaView.alpha = if (inactiveCore) 0.5f else 0.75f
        mediaView.visibility = if (c.hide("info") || c.flow || p.mediaInfo.isEmpty()) GONE else VISIBLE

        // The powerstrip (powerstrip.js:57-111).
        val strip = ArrayList<MmpStrip>()
        val showLabel = !c.hide("state_label")
        var stripControls: MmpLayout.Controls? = null
        if (p.isUnavailable) {
            if (showLabel) strip += MmpStrip.LABEL
            labelView.setTextIfChanged(stateLabel("unavailable"))
        }
        if (!(p.isUnavailable && showLabel)) {
            if (p.idle) {
                if (p.isPaused) strip += MmpStrip.IDLE_PLAY
                else if (showLabel) { strip += MmpStrip.LABEL; labelView.setTextIfChanged(stateLabel("idle")) }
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
        bindStrip(p, strip, sourceIconOnly, text)

        // The controls under the header (main.ts:187-193).
        val adds = if (!c.collapse && p.isActive) controls(p, flow = c.flow || responsive) else null
        bindControls(p, stripControls ?: adds, text)

        input = MmpLayout.Input(
            width = 0f,
            header = MmpLayout.Header(showIcon, nameView.visibility == VISIBLE, !c.hide("info") && !c.flow, short, inactiveCore),
            stripSpec = MmpLayout.Strip(strip, stripControls, sourceIconOnly, c.sourceMode == "full"),
            adds = adds,
            padding = padding(p),
            coverRatio = if (onArt && c.artwork.startsWith("full-cover")) {
                if (c.artwork == "full-cover-fit" || p.content == "music") 1f else 0.56f
            } else 0f,
            responsive = responsive,
            flow = c.flow,
        )
        updateProgress()
        setTicking(shouldTick())
        requestLayout()
        invalidate()
    }

    /** `.mmp-player`'s padding (style.ts:232-441): 16 px, the group's 2 px 0, and more at the bottom for the bar. */
    private fun padding(p: MmpPlayer): FloatArray {
        val runtime = !c.hide("runtime") && p.hasProgress
        if (!p.isActive) return if (c.group) floatArrayOf(2f, 0f, 2f, 0f) else floatArrayOf(16f, 16f, 16f, 16f)
        val bottom = when {
            runtime -> if (c.group) 28f else 32f
            p.hasProgress -> if (c.group) 10f else 16f
            else -> if (c.group) 2f else 16f
        }
        return if (c.group) floatArrayOf(2f, 0f, bottom, 0f) else floatArrayOf(16f, 16f, bottom, 16f)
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
            (b.getChildAt(0) as MdiIconView).setIcon(icon, color)
            b.contentDescription = label
            b.alpha = 1f
            shown += key
        }
        if (controls != null) {
            for (k in controls.volume + controls.media) when (k) {
                MmpControl.MUTE -> when (c.replaceMute) {
                    "play", "play_pause" -> bind(k, if (p.isPlaying) "mdi:pause" else "mdi:play", if (p.isPlaying) "Pause" else "Play") { send(player?.playPause()) }
                    "stop" -> bind(k, "mdi:stop", "Stop") { send(player?.stop()) }
                    "play_stop" -> bind(k, if (p.isPlaying) "mdi:stop" else "mdi:play", if (p.isPlaying) "Stop" else "Play") { send(player?.playStop()) }
                    "next" -> bind(k, "mdi:skip-next", "Next track") { send(player?.next()) }
                    else -> bind(k, if (p.muted) "mdi:volume-off" else "mdi:volume-high", if (p.muted) "Unmute" else "Mute") { send(player?.toggleMute()) }
                }
                MmpControl.VOL_DOWN -> bind(k, "mdi:volume-minus", "Volume down") { send(player?.volumeDown()) }
                MmpControl.VOL_UP -> bind(k, "mdi:volume-plus", "Volume up") { send(player?.volumeUp()) }
                MmpControl.PREV -> bind(k, "mdi:skip-previous", "Previous track") { send(player?.prev()) }
                MmpControl.NEXT -> bind(k, "mdi:skip-next", "Next track") { send(player?.next()) }
                MmpControl.REWIND -> bind(k, "mdi:rewind", "Rewind") { send(player?.jump(-c.jumpAmount, ctx.now())) }
                MmpControl.FAST_FORWARD -> bind(k, "mdi:fast-forward", "Fast forward") { send(player?.jump(c.jumpAmount, ctx.now())) }
                MmpControl.PLAY -> bind(k, "mdi:play", "Play") { send(player?.play()) }
                MmpControl.PAUSE -> bind(k, "mdi:pause", "Pause") { send(player?.pause()) }
                MmpControl.PLAY_PAUSE -> bind(k, if (p.isPlaying) "mdi:pause" else "mdi:play", if (p.isPlaying) "Pause" else "Play") { send(player?.playPause()) }
                // mediaControls.js:225-232 and 258-260: with play_pause hidden, stop doubles as play.
                MmpControl.STOP -> if (c.hide("play_pause")) {
                    bind(k, if (p.isPlaying) "mdi:stop" else "mdi:play", if (p.isPlaying) "Stop" else "Play") { send(player?.playStop()) }
                } else bind(k, "mdi:stop", "Stop") { send(player?.stop()) }
                else -> {}
            }
            if (controls.shuffle) bind(MmpControl.SHUFFLE, "mdi:shuffle", "Shuffle", if (p.shuffle) accent else text) { send(player?.toggleShuffle()) }
            if (controls.repeat) {
                val icon = when (p.repeat) { "one" -> "mdi:repeat-once"; "all" -> "mdi:repeat"; else -> "mdi:repeat-off" }
                bind(MmpControl.REPEAT, icon, "Repeat", if (p.repeat == "one" || p.repeat == "all") accent else text) { send(player?.toggleRepeat()) }
            }
        }
        val sliderShown = controls?.volume?.contains(MmpControl.SLIDER) == true
        slider.visibility = if (sliderShown) VISIBLE else GONE
        if (sliderShown) {
            slider.track = if (onArt) Color.argb(0xBF, 255, 255, 255) else sliderTrack
            slider.indicator = if (onArt) accent else themeColor("primary-color") ?: ctx.theme.primaryColor
            slider.bind(c.minVolume, c.maxVolume, c.volumeStep?.takeIf { it != 0.0 } ?: 1.0, p.volPercent.toDouble(), p.muted, "Volume")
        }
        val levelShown = controls?.volume?.contains(MmpControl.LEVEL) == true
        levelView.visibility = if (levelShown) VISIBLE else GONE
        levelView.setTextIfChanged("${p.volPercent}%")
        levelView.setTextColor(text)
        for ((key, b) in buttons) if (key is MmpControl && key !in shown) b.visibility = GONE else if (key is MmpControl) b.visibility = VISIBLE
    }

    private fun bindStrip(p: MmpPlayer, strip: List<MmpStrip>, sourceIconOnly: Boolean, text: Int) {
        for (s in listOf(MmpStrip.IDLE_PLAY, MmpStrip.GROUP, MmpStrip.POWER)) buttons[s]?.visibility = if (s in strip) VISIBLE else GONE
        if (MmpStrip.IDLE_PLAY in strip) {
            val b = button(MmpStrip.IDLE_PLAY) { send(player?.playPause()) }
            (b.getChildAt(0) as MdiIconView).setIcon(if (p.isPlaying) "mdi:pause" else "mdi:play", text)
            b.contentDescription = if (p.isPlaying) "Pause" else "Play"
            b.visibility = VISIBLE
        }
        if (MmpStrip.GROUP in strip) {
            val b = button(MmpStrip.GROUP) {}
            (b.getChildAt(0) as MdiIconView).setIcon("mdi:speaker-multiple", text)
            b.contentDescription = "Speaker group"
            // `?inactive=${!this.player.isGrouped}`: half opacity.
            b.alpha = if (p.group.size > 1) 1f else 0.5f
            b.visibility = VISIBLE
        }
        if (MmpStrip.POWER in strip) {
            val b = button(MmpStrip.POWER) { send(player?.toggle()) }
            // `?color=${this.powerColor}`: the accent while active, with `hide.power_state: false`.
            (b.getChildAt(0) as MdiIconView).setIcon("mdi:power", if (p.isActive && !c.hide("power_state")) accent else text)
            b.contentDescription = "Power"
            b.visibility = VISIBLE
        }
        sourceButton.visibility = if (MmpStrip.SOURCE in strip) VISIBLE else GONE
        if (MmpStrip.SOURCE in strip) {
            sourceLabel.visibility = if (sourceIconOnly) GONE else VISIBLE
            sourceLabel.setTextIfChanged(p.source)
            sourceLabel.setTextColor(text)
            sourceIcon.setIcon("mdi:chevron-down", text)
            sourceButton.contentDescription = "Source: ${p.source}"
        }
    }

    /** sourceMenu.ts / dropdown.js: the player's sources; picking another one selects it. */
    private fun showSources() {
        val p = player ?: return
        val list = p.sources
        if (list.isEmpty()) return
        runCatching {
            PopupMenu(ctx.context, sourceButton).apply {
                list.forEachIndexed { i, o -> menu.add(0, i, i, o) }
                setOnMenuItemClickListener { item ->
                    val pick = list[item.itemId]
                    // dropdown.js onChange: only another source than the selected one.
                    if (pick != player?.source) send(player?.setSource(pick))
                    true
                }
            }.show()
        }
    }

    /** translations.ts `state.idle` / `state.unavailable` in the user's language, else English. */
    private fun stateLabel(key: String): String {
        val lang = HaLocale.current.language
        val t = MMP_STATE_LABELS[lang] ?: MMP_STATE_LABELS[lang.substringBefore('-')] ?: MMP_STATE_LABELS.getValue("en")
        return if (key == "idle") t.first else t.second
    }

    private fun loadArt(url: String?) {
        if (url == null || url == artUrl) return
        artUrl = url
        // main.ts:366-376: the old art stays until the new one has loaded.
        ctx.loadImage(url, this) { bmp -> artArrived(url, bmp) }
    }

    /** An image load's answer, from the loader's callback: under the card's guard, so a throw shows HA's error card. */
    internal fun artArrived(url: String, bmp: Bitmap?) = runGuarded("art") { onArtLoaded(url, bmp) }

    /**
     * The art for [url] arrived ([bmp]) or failed (null). Only the current track's counts. A failed load drops the
     * previous track's art (main.ts:366-376 sets the new URL either way; the page's background then shows nothing).
     */
    internal fun onArtLoaded(url: String, bmp: Bitmap?) {
        if (artUrl != url) return
        if (bmp == null && bitmap == null) return
        bitmap = bmp
        render(last)
    }

    /** The art the card draws now (tests). */
    internal val shownArt: Bitmap? get() = bitmap

    private fun updateProgress() {
        val p = player
        val shown = p != null && p.isActive && p.hasProgress
        progress.visibility = if (shown) VISIBLE else GONE
        progress.contentDescription = "Track position"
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
            val text = if (onArt) Color.WHITE else baseText
            elapsedView.setTextIfChanged(MmpPlayer.time(pos))
            remainingView.setTextIfChanged("-${MmpPlayer.time(d - pos)} | ")
            durationView.setTextIfChanged(MmpPlayer.time(d))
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
            breakWordLines(plain, mediaView.paint, Math.ceil((width * ctx.dp).toDouble()).toFloat())?.let { return it.size * line }
            val l = StaticLayout.Builder.obtain(plain, 0, plain.length, mediaView.paint, px)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setIncludePad(false).build()
            return l.lineCount * line
        }
        override fun labelWidth() = w(labelView)
        override fun levelWidth() = w(levelView)
        // dropdown.js: the name, then the chevron (0.6 unit), inside the button's 8 px slot margins.
        override fun sourceWidth(): Float = w(sourceLabel) + unit * 0.6f + 16f
    }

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
        val layout = MmpLayout(unit, if (c.group) 0f else 1f, c.group, measurer)
        val r = layout.layout(i.at(widthCss))
        result = r
        val hPx = px(r.height)
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            if (v.visibility == GONE) continue
            val b = boxOf(v, r, widthCss) ?: MmpBox(0f, 0f, 0f, 0f)
            // `.entity__info__name` is cut with an ellipsis, but where not one letter fits before the "…" GeckoView
            // draws the name itself, clipped at its box ("Re" in the 12 px info of a 150 px card).
            if (v === nameView) (v as GeckoCutText).let { tv ->
                val clip = noLetterFits(tv, b.w)
                if (tv.clip != clip) { tv.clip = clip; if (!clip) tv.ellipsize = TextUtils.TruncateAt.END }
            }
            // The media line's box is its text's width when it fits: rounded down, its last glyph would go to an ellipsis.
            val w = if (v === mediaView) Math.ceil((b.w * ctx.dp).toDouble()).toInt() else px(b.w)
            // A short line that fits reads as the page's spans do, each part its own text with the " - " between
            // ("Evening Tide", "The Placeholder Trio"); only a line its box cuts is one run, as Gecko cuts it.
            if (v === mediaView && shownShort) {
                val plain = shownParts.orEmpty().joinToString(" - ")
                setMediaText(cut = Layout.getDesiredWidth(plain, mediaView.paint) > w)
            } else if (v === mediaView) {
                // `word-break: break-word`: a word wider than the box breaks between letters, as Gecko breaks it.
                val plain = shownParts.orEmpty().joinToString(" - ")
                val want = breakWordLines(plain, mediaView.paint, w.toFloat())?.joinToString("\n") ?: plain
                if (mediaView.text.toString() != want) {
                    mediaView.text = want
                    lineBox(ctx, mediaView, fontCss / ctx.theme.fontScale, 1.6f, cumulative = true)
                    shownCut = null
                }
            }
            v.measure(MeasureSpec.makeMeasureSpec(w.coerceAtLeast(0), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px(b.h).coerceAtLeast(0), MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(wPx, hPx)
    }

    private fun px(css: Float): Int = (css * ctx.dp).roundToInt()

    /** Where [v] goes, CSS px from the card's outer edge, or null to leave it out. */
    private fun boxOf(v: View, r: MmpLayout.Result, widthCss: Float): MmpBox? {
        val line = fontCss * 1.6f
        return when {
            v === art || v === progress -> (if (c.group) 0f else 1f).let { b -> MmpBox(b, b, widthCss - 2 * b, r.height - 2 * b) }
            // ha-state-icon is inline in a line a unit tall (`line-height: var(--mmp-unit)`), `vertical-align: middle`:
            // 1.3 px under the middle at 14 px text (HA's page has the 24 px glyph 9.3 px into the 40 px circle).
            v === iconView -> r.icon?.let { MmpBox(it.x + (it.w - 24f) / 2f, it.y + (it.h - 24f) / 2f + 1.3f * unit / 40f, 24f, 24f) }
            v === thumb -> r.icon
            v === nameView -> r.name?.also { nameView.let { tv -> (tv as? GeckoCutText)?.exactBox = it.w * ctx.dp } }
            v === mediaView -> r.media
            v === labelView -> r.strip.firstOrNull { it.first == MmpStrip.LABEL }?.second
            v === sourceButton -> r.strip.firstOrNull { it.first == MmpStrip.SOURCE }?.second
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

    /** progress.js:157-168: the times over the bar, 6 px in from the card's sides and 6 px above the bar. */
    private fun runtimeBox(v: View, r: MmpLayout.Result, widthCss: Float, line: Float): MmpBox {
        val border = if (c.group) 0f else 1f
        val barH = if (c.group) 4f else 6f
        val y = r.height - border - barH - 6f - line
        fun w(tv: TextView) = tv.paint.measureText(tv.text.toString()) / ctx.dp
        val right = widthCss - border - 2f - 6f
        return when (v) {
            elapsedView -> MmpBox(border + 2f + 6f, y, w(elapsedView), line)
            durationView -> MmpBox(right - w(durationView), y, w(durationView), line)
            else -> MmpBox(right - w(durationView) - w(remainingView), y, w(remainingView), line)
        }
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val r = result ?: return
        val widthCss = (right - left) / ctx.dp
        spillIfOutside(r, widthCss)
        for (k in 0 until childCount) {
            val v = getChildAt(k)
            if (v.visibility == GONE) continue
            val b = boxOf(v, r, widthCss) ?: continue
            val x = px(b.x)
            val y = px(b.y)
            if (v === mediaView) cutLikeGecko(b.w)
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        val radius = (if (c.group) 0f else ctx.theme.cardBorderRadiusDp) * ctx.dp
        art.radiusPx = radius
        val border = if (c.group) 0f else 1f
        art.playerTop = (r.player.y - border) * ctx.dp
        art.playerBottom = (r.player.bottom - border) * ctx.dp
        progress.radiusPx = radius
    }

    /**
     * `.entity__info__media { word-break: break-word }` (style.ts:317-324) as GeckoView lays it out in [boxPx]: words go
     * on a line while they fit, and a word wider than the box breaks between letters, as many on each line as fit (at
     * least one). Null when no word is wider than the box, where Android's own breaker already breaks at the spaces as
     * Gecko does. The lines are measured with the paint the line draws with, so each holds as many letters as that paint fits
     * (mini-media-player-long-title w150, where Android's breaker drew "a", "t" and GeckoView "at").
     */
    private fun breakWordLines(text: String, paint: android.graphics.Paint, boxPx: Float): List<String>? {
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (words.none { paint.measureText(it) > boxPx }) return null
        val space = paint.measureText(" ")
        val lines = ArrayList<String>()
        var line = StringBuilder()
        var width = 0f
        for (word in words) {
            val ww = paint.measureText(word)
            if (line.isNotEmpty() && width + space + ww <= boxPx) {
                line.append(' ').append(word); width += space + ww
                continue
            }
            if (line.isNotEmpty()) { lines += line.toString(); line = StringBuilder(); width = 0f }
            var rest = word
            while (paint.measureText(rest) > boxPx) {
                var n = 1
                while (n < rest.length && paint.measureText(rest, 0, n + 1) <= boxPx) n++
                lines += rest.substring(0, n)
                rest = rest.substring(n)
            }
            line.append(rest); width = paint.measureText(rest)
        }
        if (line.isNotEmpty()) lines += line.toString()
        return lines
    }

    /** Gecko's TextOverflow keeps no character of [tv]'s line in [boxCss]: its first one and the "…" are wider. */
    private fun noLetterFits(tv: TextView, boxCss: Float): Boolean {
        val t = tv.text
        if (t.isEmpty()) return false
        val first = Character.charCount(Character.codePointAt(t, 0))
        return (tv.paint.measureText(t, 0, first) + tv.paint.measureText("\u2026")) / ctx.dp > boxCss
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
        val clip = noLetterFits(mediaView, boxCss)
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
        val out = boxes.any { it.x < -0.5f || it.right > widthCss + 0.5f || it.bottom > r.height + 0.5f }
        if (out) spillContent(this) else unspillContent(this)
    }

    private fun layoutSource(w: Int, h: Int) {
        val icon = px(unit * 0.6f)
        sourceIcon.measure(MeasureSpec.makeMeasureSpec(icon, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(icon, MeasureSpec.EXACTLY))
        if (sourceLabel.visibility == VISIBLE) {
            // dropdown.js: the name ellipsized from the slot's 8 px margin, the chevron against the other one.
            val lw = (w - icon - px(16f)).coerceAtLeast(0)
            sourceLabel.measure(MeasureSpec.makeMeasureSpec(lw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
            val ly = (h - sourceLabel.measuredHeight) / 2
            sourceLabel.layout(px(8f), ly, px(8f) + lw, ly + sourceLabel.measuredHeight)
            sourceIcon.layout(w - px(8f) - icon, (h - icon) / 2, w - px(8f), (h - icon) / 2 + icon)
        } else {
            sourceIcon.layout((w - icon) / 2, (h - icon) / 2, (w - icon) / 2 + icon, (h - icon) / 2 + icon)
        }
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
    override fun onCardFailed() = setTicking(false)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        setTicking(shouldTick())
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
        // A failed card (HA's error card) has nothing to catch up; a healthy one catches up under its guard, and ticks
        // again only if that ran.
        if (failure != null) return
        if (isShown && !paused && !runGuarded("resume") { updateProgress() }) return
        setTicking(shouldTick())
    }
}

/** translations.ts's `state.idle` and `state.unavailable` for each language the card ships (mini-media-player 1.16.12). */
private val MMP_STATE_LABELS: Map<String, Pair<String, String>> = mapOf(
    "en" to ("Idle" to "Unavailable"), "de" to ("Pause" to "Nicht verfügbar"), "fi" to ("Tauko" to "Ei käytettävissä"),
    "fr" to ("Inactif" to "Indisponible"), "he" to ("לא פעיל" to "לא זמין"), "hu" to ("Tétlen" to "Nem elérhető"),
    "it" to ("Inattivo" to "Non disponibile"), "is" to ("Aðgerðalaus" to "Ekki tiltækt"), "no" to ("Inaktiv" to "Utilgjengelig"),
    "pl" to ("brak aktywności" to "niedostępny"), "sv" to ("Inaktiv" to "Otillgänglig"), "uk" to ("бездіяльність" to "недоступний"),
    "cz" to ("Nečinný" to "Nedostupný"), "ru" to ("Бездействие" to "Недоступен"), "es" to ("Inactivo" to "No disponible"),
    "zh" to ("空闲" to "不可用"), "sk" to ("Nečinný" to "Nedostupné"), "ca" to ("Inactiu" to "No disponible"),
    "nl" to ("Inactief" to "Niet beschikbaar"), "pt" to ("Ocioso" to "Indisponível"), "cs" to ("Nečinný" to "Nedostupné"),
)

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

/** mini-media-player's getCardSize (main.ts:432-434): 1 collapsed, else 2. */
internal object MiniMediaPlayerCardSpec : CardSpec(
    type = "custom:mini-media-player",
    build = { MiniMediaPlayerCardView(ctx, card) },
    masonry = MasonrySize.Static { if (MmpConfig(raw).collapse) 1 else 2 },
    // config.ts:4-16 validate: the entity, from the media_player domain.
    configError = {
        when {
            raw.opt("entity") == null || raw.opt("entity") == JSONObject.NULL -> "You need to specify the required entity option."
            (raw.opt("entity") as? String)?.substringBefore('.') != "media_player" -> "Specify an entity from within the media_player domain."
            else -> null
        }
    },
    // A slider whose range runs backwards (`min_volume` above `max_volume`) isn't one Vitro draws.
    optionCheck = { MmpConfig(raw).let { c -> if (c.minVolume > c.maxVolume) reasons += "mini-media-player `min_volume` above `max_volume`" } },
)
