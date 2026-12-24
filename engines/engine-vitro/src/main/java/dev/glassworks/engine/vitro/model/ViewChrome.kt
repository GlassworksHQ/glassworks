/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONObject

/**
 * A sections view's `sidebar` (`LovelaceViewSidebarConfig`, drawn by `hui-view-sidebar.ts`): its own [sections],
 * stacked in one column beside the view's, shown while its [visibility] conditions hold. HA's Home dashboard puts its
 * summaries there on screens of two columns or more (`view_columns` conditions). With both tabs labelled
 * ([contentLabel], [sidebarLabel]), a single column shows the view's sections and the sidebar one at a time, by a tab
 * switcher ([tabbed]).
 */
data class ViewSidebar(
    val sections: List<SectionConfig>,
    val visibility: List<VisibilityCondition>,
    val contentLabel: String? = null,
    val sidebarLabel: String? = null,
) {
    /** `content_label && sidebar_label`: HA's tab switcher is opt-in, by labelling both tabs. */
    val tabbed: Boolean get() = contentLabel != null && sidebarLabel != null

    companion object {
        /** The view's `sidebar`, or null when it has none (HA tests `this._config?.sidebar`: any object is one). */
        fun parse(raw: JSONObject?, parseSection: (JSONObject) -> SectionConfig): ViewSidebar? {
            raw ?: return null
            val arr = raw.optJSONArray("sections")
            val sections = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(parseSection) }
            return ViewSidebar(sections, visibilityOf(raw), raw.text("content_label"), raw.text("sidebar_label"))
        }
    }
}

/**
 * A sections view's `header` (`LovelaceViewHeaderConfig`, drawn by `hui-view-header.ts`): an optional [card] (HA's
 * own header is a text-only markdown card, "Welcome {{ user }}") with the view's badges, laid out as [layout]
 * (`center`, `start`, or `responsive`: side by side from 768 px wide), the badges under the card or over it
 * ([badgesPosition]), wrapping or scrolling ([badgesWrap]).
 */
data class ViewHeader(
    val card: CardConfig?,
    val layout: String = DEFAULT_LAYOUT,
    val badgesPosition: String = DEFAULT_BADGES_POSITION,
    val badgesWrap: String = DEFAULT_BADGES_WRAP,
) {
    companion object {
        // `hui-view-header.ts`: DEFAULT_VIEW_HEADER_LAYOUT, _BADGES_POSITION and _BADGES_WRAP.
        const val DEFAULT_LAYOUT = "center"
        const val DEFAULT_BADGES_POSITION = "bottom"
        const val DEFAULT_BADGES_WRAP = "wrap"

        val NONE = ViewHeader(null)

        fun parse(raw: JSONObject?, parseCard: (JSONObject) -> CardConfig): ViewHeader {
            raw ?: return NONE
            return ViewHeader(
                card = raw.optJSONObject("card")?.let(parseCard),
                layout = raw.optString("layout", "").ifEmpty { DEFAULT_LAYOUT },
                badgesPosition = raw.optString("badges_position", "").ifEmpty { DEFAULT_BADGES_POSITION },
                badgesWrap = raw.optString("badges_wrap", "").ifEmpty { DEFAULT_BADGES_WRAP },
            )
        }
    }
}

/**
 * A sections view's `footer` (`LovelaceViewFooterConfig`, drawn by `hui-view-footer.ts`): an optional [card] pinned
 * at the bottom of the view (`position: sticky; bottom: var(--row-gap); z-index: 4`), centered up to [maxWidth] CSS
 * px (default 600), with `--ha-card-box-shadow: var(--ha-view-footer-box-shadow, var(--ha-box-shadow-l))` and a
 * `25dvh` height cap.
 */
data class ViewFooter(
    val card: CardConfig?,
    val maxWidth: Double = DEFAULT_MAX_WIDTH,
) {
    companion object {
        /** `hui-view-footer.ts`: `this.config?.max_width || 600`. */
        const val DEFAULT_MAX_WIDTH = 600.0
        val NONE = ViewFooter(null)

        fun parse(raw: JSONObject?, parseCard: (JSONObject) -> CardConfig): ViewFooter {
            raw ?: return NONE
            val mw = raw.optDouble("max_width", Double.NaN).takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_MAX_WIDTH
            return ViewFooter(
                card = raw.optJSONObject("card")?.let(parseCard),
                maxWidth = mw,
            )
        }
    }
}

/** HA's `LovelaceSectionBackgroundConfig` (`data/lovelace/config/section.ts`, #3717). */
data class SectionBackground(
    val color: String? = null,
    val opacity: Double? = null,
) {
    companion object {
        /** HA's `resolveSectionBackground`: `true` -> `{}`, `false`/absent -> null. */
        fun parse(raw: JSONObject): SectionBackground? {
            if (!raw.has("background")) return null
            return when (val bg = raw.opt("background")) {
                true, JSONObject.NULL -> SectionBackground()
                false, null -> null
                is JSONObject -> SectionBackground(
                    color = bg.text("color"),
                    opacity = (bg.opt("opacity") as? Number)?.toDouble(),
                )
                else -> null
            }
        }
    }
}

data class SectionConfig(
    val type: String, // "grid"
    val title: String?,
    val columnSpan: Int,
    val cards: List<CardConfig>,
    val visibility: List<VisibilityCondition>,
    /** Saved as a `strategy:`: HA's frontend generates the cards ([WebFallback]). */
    val strategy: Boolean = false,
    /** Resolved `background` (`true` -> defaults, `{color, opacity}` -> custom, `false`/absent -> null; #3717). */
    val background: SectionBackground? = null,
)
