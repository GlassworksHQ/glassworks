/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.Context
import android.graphics.Typeface
import android.widget.TextView

/**
 * The panel's style for a shard's own views. Main thread. Colours are Android ARGB values. The panel and
 * shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface ShardTheme {
    /** Body type. */
    public val regular: Typeface
    /** Button type. */
    public val medium: Typeface
    /** Strong emphasis. */
    public val bold: Typeface
    /** Main text on the panel. */
    public val textPrimary: Int
    /** Supporting text. */
    public val textSecondary: Int
    /** The overlay card's background. */
    public val surface: Int
    /** Highlight for an active control. */
    public val accent: Int
    /** A positive action such as Answer. */
    public val positive: Int
    /** A negative action such as Decline. */
    public val negative: Int
    /** The overlay card's corner radius in pixels. */
    public val cornerRadiusPx: Float
    /** Height of a single-line panel button in pixels at the current font scale. */
    public val buttonHeightPx: Int

    /** A light heading, like the title in [OverlayHost.showText]. */
    public fun title(context: Context, text: String): TextView

    /** Supporting text, like the message in [OverlayHost.showText]. */
    public fun body(context: Context, text: String): TextView

    /** A focusable panel button. Attach your own click listener. */
    public fun button(context: Context, text: String, kind: ButtonKind): TextView
}

/** The role of a [ShardTheme.button]. */
public enum class ButtonKind {
    /** The main action on the card. */
    PRIMARY,
    /** Accept, for example Answer. */
    POSITIVE,
    /** Refuse or end, for example Decline. */
    NEGATIVE,
    /** A secondary action. */
    QUIET,
}
