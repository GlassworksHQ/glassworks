/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/**
 * Which Home Assistant release the panel talks to, so Vitro draws what that release's frontend draws: HA's frontend
 * ships with core, so a user on 2026.11 sees 2026.11's cards. Vitro follows the newest frontend (the parity harness's
 * pin), and keeps an older release's look where a change is cheap to keep (see the engine README's "HA 2026.12" notes).
 *
 * The version is `get_config`'s `version` ("2026.12.0", "2026.12.0b2", "2026.12.0.dev…"), and where that doesn't say
 * (not answered yet, or without one) the last one this server gave, first as the connection signed in ([KnownRelease]). With
 * none at all it counts as the newest release.
 *
 * A gate asks for a row of [HaChange] ([has]), never for a year and month of its own: HaReleaseTableTest fails on a
 * version check anywhere else in the engine.
 */
object HaRelease {
    /** True when [version] is [year].[month] or later, or unknown. A beta of a release counts as that release. */
    fun atLeast(version: String?, year: Int, month: Int): Boolean = atLeast(version, year, month, unknown = true)

    private fun atLeast(version: String?, year: Int, month: Int, unknown: Boolean): Boolean {
        val parts = version.orEmpty().split('.')
        val y = parts.getOrNull(0)?.toIntOrNull() ?: return unknown
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return unknown
        return y > year || (y == year && m >= month)
    }

    /** [atLeast] for HA's config (`get_config`). */
    fun atLeast(haConfig: JSONObject?, year: Int, month: Int): Boolean =
        atLeast(versionOf(haConfig), year, month)

    /** The one place a config's release is read. */
    private fun versionOf(haConfig: JSONObject?): String? =
        if (haConfig is KnownRelease) haConfig.release else haConfig?.optString("version", "")

    /**
     * A `hass.config` that doesn't say its release, with the [release] the server gave otherwise ([HaCoreConfig]). Its keys are
     * [config]'s own: none before `get_config` has answered, as every reader of them has it then.
     */
    internal class KnownRelease(val release: String, config: JSONObject) : JSONObject() {
        init {
            for (key in config.keys()) put(key, config.get(key))
        }
    }

    /** HA 2026.12's frontend (20261125.x) or later: see the engine README's "HA 2026.12" section for what changed. */
    fun is202612(haConfig: JSONObject?): Boolean = atLeast(haConfig, 2026, 12)

    /** A web handoff needs a known server. Before it has said its release, keep the native route. */
    internal fun knownVersion(haConfig: JSONObject?): String? =
        versionOf(haConfig)?.takeIf { it.substringBefore('.').toIntOrNull() != null }

    /**
     * True when the HA is newer than the releases Vitro's lists of HA's card types were made from (2026.12 the newest):
     * a type missing from them may be a card that release added. Never for a config that doesn't say.
     */
    fun isPastLists(haConfig: JSONObject?): Boolean =
        knownVersion(haConfig)?.let { atLeast(it, 2027, 1) } == true

    /** Does the HA at [version] (or an unknown one: the newest) draw [change]? */
    fun has(change: HaChange, version: String?): Boolean = atLeast(version, change.year, change.month)

    /** A command keeps its previous behavior until the server reports a release. */
    internal fun hasReported(change: HaChange, haConfig: JSONObject): Boolean =
        atLeast(versionOf(haConfig), change.year, change.month, unknown = false)

    /**
     * What [haConfig]'s release decides about a view as it's built, for comparing: cards, columns and features ask once, and
     * the view can come before the release is known. When this changes, the view is built again; the newest release changes nothing.
     */
    internal fun drawnBy(haConfig: JSONObject?): List<HaChange> = HaChange.values().filter { has(it, haConfig) }

    /** [drawnBy] for a release by its version. */
    internal fun drawnBy(version: String?): List<HaChange> = HaChange.values().filter { has(it, version) }

    /** [has] for HA's config (`get_config`). */
    fun has(change: HaChange, haConfig: JSONObject?): Boolean = atLeast(haConfig, change.year, change.month)
}

/**
 * Every difference between Home Assistant releases that Vitro draws, one row each, with the release that brought it:
 * the release a row names and later draw the new way, an older one the old way. A new gate gets a row here; the engine
 * README's "Home Assistant releases" table lists each row, what it changes and where it is handled.
 */
enum class HaChange(val year: Int, val month: Int) {
    /** A vertical tile container drops its 10 px side padding to 0 (2026.6–2026.7; 2026.8 restores 8 px with [TILE_FIXED_INFO_HEIGHT]). */
    TILE_VERTICAL_ZERO_SIDE_PADDING(2026, 6),

    /** A vertical tile (and a Mushroom 5 card) straight in a sections grid reserves its info block (`fixedInfoHeight`), and vertical tiles use 8 px side padding. */
    TILE_FIXED_INFO_HEIGHT(2026, 8),

    /** A light group's members get a color slider while its More Info is in color mode; before, no control. */
    LIGHT_GROUP_MEMBER_COLOR(2026, 11),

    /** The `light-color-temp` tile slider desaturates and dims its track while the light is off; before, full strength. */
    LIGHT_COLOR_TEMP_INACTIVE_DIM(2026, 11),

    /** The outlined button takes a dedicated outline variable. Before, its own host sets the Material outline. */
    OUTLINED_ICON_BUTTON_COLOR(2026, 11),

    /** ha-combo-box-item switches from a Material list to a separate headline color. */
    COMBO_BOX_HEADLINE_COLOR(2026, 11),

    /** More Info's dial labels and PendingValueSync for target changes. */
    MORE_INFO_DIAL_SYNC(2026, 11),

    /** ha-assist-chip's label variable moves from the Material name to Home Assistant's own. */
    ASSIST_CHIP_LABEL_COLOR(2026, 11),

    /** hui-entities-card hides the first section's divider via the shadow parts added in November. */
    HIDE_FIRST_SECTION_DIVIDER(2026, 11),

    /** An entity's picture in a `state-badge` has the theme's picture corners (12 px), not a circle's. */
    STATE_BADGE_PICTURE_CORNERS(2026, 11),

    /** The sidebar profile uses a 32 px avatar with the theme's picture corners. */
    SIDEBAR_COMPACT_AVATAR(2026, 11),

    /** Themes on elements inherit list font tokens and set picture radii. */
    ELEMENT_PICTURE_RADII(2026, 11),

    /** The History panel's charts zoom with a bar under them, and one finger no longer moves a zoomed chart; before, a Reset zoom button. */
    HISTORY_ZOOM_BAR(2026, 11),

    /** A finger that goes sideways along a chart takes the box with its values along; before, only a tap moves it. */
    CHART_DRAG_BOX(2026, 11),

    /** A tapped timeline has a line at the time that was tapped, as the line charts have; before, only its box. */
    TIMELINE_TAP_LINE(2026, 11),

    /**
     * `formatEntityName` with no name builds one from the registries: the device and the entity's own name, or the own
     * name alone where the entity has an area of its own. Before, the friendly name.
     */
    DEFAULT_NAME_FROM_REGISTRY(2026, 11),

    /** FullCalendar 7 places bars before dots in the panel's narrow month. */
    CALENDAR_MONTH_ORDER(2026, 11),

    /** A calendar's day and week headers have the day of the month: "Thursday 12", "Thu 12". */
    CALENDAR_HEADER_DATES(2026, 11),

    /** The header's + offers "Add device or integration"; before, "Add device", under a key of its own. */
    ADD_DEVICE_OR_INTEGRATION(2026, 12),

    /** The calendar panel's wide picker uses end checkboxes and a filled create button. */
    CALENDAR_LIST_OPTIONS(2026, 12),

    /** Home rooms leave tile names to the cards and label their area power buttons. */
    HOME_AREA_NAMES(2026, 11),

    /** An empty entry in a list of visibility conditions is left out; before, the page broke on it and never showed the card. */
    CONDITION_LIST_LEFTOVERS(2026, 11),

    /** A camera's More Info menu offers Download snapshot. */
    MORE_INFO_CAMERA_SNAPSHOT(2026, 11),

    /** A section inside a sections view's sidebar draws its `background` (`hui-view-sidebar.ts` uses `renderSectionContainer`). */
    SECTION_SIDEBAR_BACKGROUND(2026, 11),

    /** A distribution card's collapsed legend shows what fits in two rows, or three in a narrow card. Before, its first ten entries, or six on a phone. */
    DISTRIBUTION_LEGEND_ROWS(2026, 11),

    /** Tapping the selected dashboard tab no longer scrolls to the top. */
    KEEP_SELECTED_TAB_SCROLL(2026, 11),

    /** Sankey labels fit the zoomed boxes once, and the second tap zooms on touch-down. */
    SANKEY_ZOOM_LABELS(2026, 11),

    /** `target-temperature` honors `style: slider`; before, it always draws stepper buttons. */
    TARGET_TEMPERATURE_SLIDER(2026, 11),

    /** The `light-color` tile feature is registered; before, HA shows a configuration error card. */
    LIGHT_COLOR_FEATURE(2026, 11),

    /** `icon_hold_action` and `icon_double_tap_action` make a tile icon interactive; before, only `icon_tap_action` does. */
    TILE_ICON_GESTURE_ACTIONS(2026, 11),

    /** A theme applied below the root also sets the content gutter and the new cover color. */
    ELEMENT_CONTENT_GUTTER(2026, 12),

    /** Line charts' down-sampling keeps a frame's last value, and the sensor card's graph holds a quiet stretch flat. */
    GRAPH_DOWN_SAMPLING(2026, 12),

    /** A timeline's run of short states never disappears into the neighbour it touches. */
    TIMELINE_DOWN_SAMPLING(2026, 12),

    /** A timeline state without a state color takes the theme's `--state-<domain>[-<device class>]-<state>-color`. */
    TIMELINE_THEME_COLORS(2026, 12),

    /**
     * Covers without a position keep their open button. Doors and gates get distinct icons, awnings open down,
     * and cover row buttons honor the entity's custom tilt endpoints.
     */
    COVER_BUTTONS(2026, 12),

    /** The `cover-tilt-position` tile slider's slat gradient follows `coverTiltOpenness` and flips in RTL; before, a fixed ramp. */
    COVER_TILT_GRADIENT(2026, 12),

    /** `--state-cover-active-color` is blue; before, purple. */
    COVER_ACTIVE_COLOR(2026, 12),

    /** A cover's More Info is HA's redesigned dialog: the sheet draws it ([MoreInfoCoverView]), and the older one before. */
    COVER_MORE_INFO(2026, 12),

    /** A custom theme that sets `primary-color` and no palette gets its own primary palette. */
    THEME_PRIMARY_PALETTE(2026, 12),

    /** A group's attribute value takes a member's translation and icon. */
    GROUP_ATTRIBUTE_VALUES(2026, 12),

    /** Playback buttons wrap below the volume controls in narrow entities rows. */
    MEDIA_ROW_WRAP(2026, 12),

    /** The media control card shows Stop for a paused player that can't play. */
    MEDIA_CARD_PAUSED_STOP(2026, 12),

    /** A narrow media control card gives Pause and Stop the play button's 50 px (2026.11's selector missed both). */
    MEDIA_CARD_NARROW_PAUSE_STOP(2026, 12),

    /** A media player's More Info has a row of secondary controls with Stop. */
    MEDIA_MORE_INFO_STOP(2026, 12),

    /** A timer's `finishes_at` in `state_content` is a date and time. */
    TIMER_FINISHES_AT(2026, 12),

    /** A media folder of ten or more has a field to filter it by. */
    MEDIA_PAGE_FILTER(2026, 11),

    /** The media page's list rows are 48 px, or 64 with pictures, and its player button gives way to the controls. */
    MEDIA_PAGE_ROWS(2026, 12),

    /** Media grid rows fit the thumbnail and a single line of text at its own size. */
    MEDIA_GRID_HEIGHT(2027, 1),

    /** A speaker group error without a message uses Home Assistant’s translation. */
    MEDIA_JOIN_ERROR(2027, 1),

    /** Follow registry settings for the requested entities and keep a timer’s preset row while they load. */
    REGISTRY_STREAMS(2027, 1),

    /** The media page's first folder can be searched or filtered too, and collections have their own buttons. */
    MEDIA_PAGE_ROOT_SEARCH(2027, 1),

    /** The to-do list's rows are `ha-list-item-option`s: 12 px above and below, a 1.6 line height. */
    TODO_LIST_ROWS(2026, 12),

    /** A fan's speed buttons give way to the slider when they don't fit at 24 px each. */
    FAN_SPEED_FIT(2026, 12),

    /** ha-control-slider announces a missing value as unknown instead of its lower bound. */
    SLIDER_UNKNOWN_VALUE(2026, 12),

    /** A gauge's single level starts at `min`; before, at 0. */
    GAUGE_LEVEL_FROM_MIN(2026, 12),

    /** A gauge segment's color goes through HA's `computeCssColor` (theme color names); before, raw CSS. */
    GAUGE_SEGMENT_THEME_COLOR(2026, 12),

    /** `update/release_notes` takes the user's `language` (an older HA refuses the key). */
    RELEASE_NOTES_LANGUAGE(2026, 12),

    /**
     * `ha-camera-player` (frontend 20261125.1 / 20261125.5): the stream state badge (Live, Connecting, Unavailable,
     * Disconnected), the stream connection details dialog, and picture zoom with its minimap and hint. HA 2026.11
     * (`more-info-camera.ts`, frontend 20261028.4) mounted `<ha-camera-stream controls>` directly with none of those.
     */
    CAMERA_STREAM_STATE(2026, 12),

    /** The timer list card and its domain. Before, Home Assistant shows its error card. */
    TIMER_LIST(2026, 12),

    /** A distribution card starts with its whole legend where `expand_legend` says so. Before, it has no such option. */
    DISTRIBUTION_EXPAND_LEGEND(2026, 12),

    /** The History panel's zoom bar is seen only while the charts are zoomed or it's held; before, always. */
    HISTORY_ZOOM_BAR_HIDES(2026, 12),

    /** An unavailable camera's picture is HA's camera placeholder, and no picture is asked for until it's back. */
    CAMERA_PLACEHOLDER(2026, 12),

    /** A camera's More Info in the bottom sheet fills the sheet with its player, the picture fitted inside. */
    CAMERA_MORE_INFO_FILL(2026, 12),

    /** A visibility condition core answers with an error leaves the card to an `or`'s other branch; before, it hid the card. */
    CONDITION_ERROR_SIBLINGS(2026, 12),

    /** The clock and date cards accept `date_format` presets (`short`, `medium`, `long`, `full`, `iso`) and `separator-comma`. */
    CLOCK_DATE_PRESETS(2026, 12),

    /** The logbook gives the cloud's user a link icon and knows it as "Home Assistant Link"; before, a cloud. */
    LINK_USER_ICON(2026, 12),

    /** Energy keeps the query when selecting the first tab and offers combining sources on detail tabs. */
    ENERGY_PANEL_COMBINE(2026, 12),

    /** `bar-gauge` colors its bar from `segments` or `severity`; before, it uses the inherited feature color. */
    BAR_GAUGE_THRESHOLDS(2026, 12),

    /** Tiles draw primary and secondary content. */
    TILE_CONTENT(2027, 1),

    /** Masonry counts complete grid rows, all history series and the parsed iframe aspect ratio. */
    MASONRY_SIZE_ESTIMATES(2027, 1),

    /** An empty state can be a transparent placeholder with a dashed border. */
    EMPTY_STATE_PLACEHOLDER(2027, 1),

    /** An alert warns for a missing entity, fills a fixed grid cell and pins its vertical info there. */
    ALERT_GRID_AND_WARNING(2027, 1),

    /** ha-alert estimates the direction of its message when there is no title. */
    ALERT_MESSAGE_DIRECTION(2027, 1),

    /** Home and Lights power buttons target the listed lights after applying the panel's hidden list. */
    ROOM_LIGHT_TARGETS(2027, 1),

    /** Home filters each summary, hides empty cards and keeps zero in the room temperature range. Climate, Security and Maintenance leave out the same devices. */
    HOME_SUMMARY_FILTERS(2027, 1),

    /** A timer tile can show the fraction of its duration remaining. */
    TILE_TIMER_PROGRESS(2027, 1),

    /** A tile can set the hour and minute of a time or date and time entity. */
    TILE_TIME_SET(2027, 1),

    /** The sidebar matches nested panel paths and lines up the profile name with the other labels. */
    SIDEBAR_NESTED_PATHS(2027, 1),

    /** A not group requires no matches, and a blank numeric reading no longer counts as zero. */
    CONDITION_NONE_AND_BLANKS(2027, 1),

    /** A tap uses the domain's toggle service where Core registers one. */
    CORE_TOGGLE(2027, 1),

    /** A dim RGB light takes the wheel's full color with the brightness percentage, without another channel adjustment. */
    LIGHT_RGB_WHEEL(2027, 1),

    /** Weather skips the default line when today’s high is already in the first daily slot. Unavailable cards fill the slot. */
    WEATHER_FORECAST_HEADER(2027, 1),

    /** An area image without a usable action falls back to the card action. */
    AREA_IMAGE_ACTION(2027, 1),

    /** An unavailable image gets a placeholder. Picture glance uses the configured fallback and retains disabled icon colors. */
    PICTURE_IMAGE_FALLBACK(2027, 1),

    /** A climate target that moves past the other end of its range pushes that end along. */
    CLIMATE_RANGE_PUSH(2027, 1),

    /** Energy preferences describe sources, devices and fixed charges by resource. */
    ENERGY_RESOURCES(2027, 1),

    /** An open cover that gives no position and can't be stopped is fully open: its open button is off. */
    COVER_OPEN_NO_STOP(2027, 1),

    /** A bar chart zooms to a quarter of its time at most. */
    CHART_BAR_ZOOM(2027, 1),

    /** Text on an event's color is white from a contrast of 4, also where black would contrast more. */
    CALENDAR_WHITE_TEXT(2027, 1),

    /** An activity entry without a state keeps the name it was logged with. */
    LOGBOOK_LOGGED_NAME(2027, 1),

    /** A history graph's link and statistics start exactly its hours ago, not that many hours back on the local clock. */
    HISTORY_EXACT_HOURS(2027, 1),

    /** Readings that differ only by rounding get a flat line's axis. */
    CHART_NOISE_FLAT(2027, 1),

    /** A duration sensor splits whole sub-units before applying the sign. */
    DURATION_SPLIT(2027, 1),

    /** A failed read ends the wait for a state without saying the entity is absent. */
    ENTITY_LOADING(2027, 1),

    /** The calendar's own words come in Armenian, Cyrillic Serbian, Tamil and Chinese too. */
    CALENDAR_LANGUAGES(2027, 1),

    /** A cover's More Info writes its tilt at 0 % while the cover is open. */
    COVER_TILT_ZERO(2027, 1),

    /** After a swipe, a cover's drawing waits up to a second for the new state instead of springing back. */
    COVER_SWIPE_PREVIEW(2027, 1),

    /** Build cards independently while their first states load. */
    CARD_PLACEHOLDERS(2027, 1),

    /** A card takes the room its own first read will fill: a list's rows, a graph's charts, a forecast's or calendar's days, a statistic's number. */
    CARD_READ_SPACE(2027, 1),

    /** A large date card is 12 columns by 3 rows in a section unless its config says otherwise. */
    DATE_LARGE_SIZE(2027, 1),

    /** Lights, Climate and Maintenance have an editor of their own on HA's page, as Security has had since before. */
    SUMMARY_PANEL_EDITORS(2027, 1),

    /** More Info offers Directions on hosts that can open them. Tapping the title no longer enlarges the dialog. */
    MORE_INFO_DIRECTIONS(2027, 1),

    /** Mobile camera controls and the header respect the safe area while the picture fills the sheet. */
    MORE_INFO_CAMERA_EDGES(2027, 1),

    /** The temperature unit takes its own width in the weather dialog. */
    MORE_INFO_WEATHER_UNIT(2027, 1),

    /** A custom registry icon takes precedence over the update picture in More Info. */
    MORE_INFO_UPDATE_ICON(2027, 1),

    /** Explain confirmed missing and restored entities in place of their controls. */
    MORE_INFO_UNAVAILABLE(2027, 1),

    /** A link that adds a to-do item finds a list that takes items, and says which one doesn't or that there's none. */
    TODO_ADD_FINDS_LIST(2027, 1),

    /** Datetime rows read and edit wall time in the profile time zone. Earlier rows use the device zone. */
    DATETIME_PROFILE_ZONE(2027, 1),

    /** Media controls wrap within the More Info sheet and hide empty slots at 250 px and below. Earlier controls use a fixed 320 px row. */
    MEDIA_WRAP_CONTROLS(2027, 1),

    /** Stacked solar forecasts share timestamps and fill missing samples with zero. Earlier series keep their own timestamps. */
    SOLAR_FORECAST_TIMES(2027, 1),

    /** Number rows leave the state all the space beyond the minimum slider width. Earlier rows can shrink the state in narrow cards. */
    NUMBER_ROW_VALUE(2027, 1),

    /** More Info shows a rejected first statistics request and retries after a lost connection. Earlier versions fall back to state history. */
    HISTORY_STATISTICS_ERROR(2027, 1),

    /** Light tiles display the pending hue and saturation together. Earlier tiles display the latest entity state. */
    LIGHT_PENDING_COLOR(2027, 1),

    /** Light color saturation slider and preview flip their gradient right-to-left in RTL. Earlier releases stay left-to-right. */
    LIGHT_COLOR_RTL_GRADIENT(2027, 1),
}
