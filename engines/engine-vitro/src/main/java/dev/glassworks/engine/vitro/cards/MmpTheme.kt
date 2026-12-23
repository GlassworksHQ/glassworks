/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface

/** What a theme can set for mini-media-player 1.16.12 (src/style.ts l. 4-36), read off [theme]'s own variables. */
internal class MmpTheme(private val theme: ResolvedTheme) {
    /** [name]'s value with every `var()` in it filled in; null when it has none. */
    fun text(name: String): String? = theme.vars[name]?.let { ThemeResolver.resolveValue(it, theme.vars, 0) }?.trim()?.ifEmpty { null }

    fun ownColor(name: String): Int? = ThemeResolver.parseColor(text(name))

    private fun number(name: String): Float? = text(name)?.toFloatOrNull()?.takeIf { it.isFinite() }

    /** `--mmp-scale`, for a card without a `scale` of its own. */
    val scale: Float = number("mini-media-player-scale")?.takeIf { it > 0f } ?: 1f

    /** `--mmp-name-font-weight`. */
    val nameWeight: Int = when (val v = text("mini-media-player-name-font-weight")) {
        "bold" -> 700
        "normal" -> 400
        else -> v?.toIntOrNull()?.takeIf { it in 1..1000 } ?: 400
    }

    /** `--mini-media-player-progress-height`, CSS px; null when the theme sets none. */
    private val ownProgressHeight: Float? = text("mini-media-player-progress-height")?.takeIf { LENGTH.matches(it) }?.let { ThemeResolver.parseDimensionDp(it, 0f) }

    /** `--mmp-progress-height`: 6 px, 4 in a group. */
    fun progressHeight(group: Boolean): Float = ownProgressHeight ?: if (group) 4f else 6f

    /** `.mmp__bg`'s opacity over the card's plain background or its `background` picture, and over cover art. */
    val backgroundOpacity: Float = opacity("mini-media-player-background-opacity")
    val artworkOpacity: Float = opacity("mini-media-player-artwork-opacity")
    private fun opacity(name: String): Float = (number(name) ?: text(name)?.removeSuffix("%")?.toFloatOrNull()?.div(100f) ?: 1f).coerceIn(0f, 1f)

    /** How far in the track's times start: `calc(var(--ha-card-border-radius, 4px) / 2)` and their 6 px (progress.js l. 157-168). Home Assistant declares no such corners itself. */
    val timesInset: Float = (if ("ha-card-border-radius" in theme.themeDeclared) ThemeResolver.parseDimensionDp(text("ha-card-border-radius"), 4f) else 4f) / 2f + 6f

    /** The card's own background at its opacity; none behind cover art that lets the page through. Null: as the theme has it. */
    fun surface(onArt: Boolean): Int? = when {
        onArt -> if (artworkOpacity < 1f) Color.TRANSPARENT else null
        backgroundOpacity < 1f -> theme.cardBackgroundColor.let { CardSurface.withAlpha(it, Color.alpha(it) / 255f * backgroundOpacity) }
        else -> null
    }

    /** `.mmp-player`'s padding (style.ts l. 232-441), top, right, bottom, left: 16 px, the group's 2 px 0, and more at the bottom for the bar. */
    fun padding(c: MmpConfig, p: MmpPlayer): FloatArray {
        val bottom = when {
            !p.isActive || !p.hasProgress -> if (c.group) 2f else 16f
            !c.hide("runtime") -> (if (c.group) 28f else 32f) + (ownProgressHeight ?: 0f)
            // `calc(16px + calc(var(--mini-media-player-progress-height, 6px) - 6px))`; a padding is never less than nothing.
            else -> ((if (c.group) 10f else 16f) + (ownProgressHeight ?: 6f) - 6f).coerceAtLeast(0f)
        }
        return if (c.group) floatArrayOf(2f, 0f, bottom, 0f) else floatArrayOf(16f, 16f, bottom, 16f)
    }

    private companion object {
        /** A length as `calc()` takes one: a number needs its unit there. */
        val LENGTH = Regex("(\\d+\\.?\\d*|\\.\\d+)(px|rem)|0")
    }
}

/**
 * utils/translation.ts for `state.idle` and `state.unavailable` ([key]) in [lang], the user's language: the card's own words for it,
 * then Home Assistant's, the card's for the plain language ("pt" for "pt-BR"), and the card's English. Home Assistant's
 * frontend has no `state.media_player.idle` any more, so only "unavailable" has a word of its own there.
 */
internal fun mmpStateLabel(key: String, lang: String = dev.glassworks.engine.vitro.data.HaLocale.current.language): String {
    fun own(l: String) = MMP_STATE_LABELS[l]?.let { if (key == "idle") it.first else it.second }
    return own(lang)
        ?: (if (key == "unavailable") HaText.ui("state.default.unavailable").ifEmpty { null } else null)
        ?: own(lang.substringBefore('-'))
        ?: own("en")!!
}
