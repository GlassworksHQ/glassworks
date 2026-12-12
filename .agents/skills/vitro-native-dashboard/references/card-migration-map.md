# Vitro Native Card, Feature, and Theme Migration Reference

Vitro draws every card below natively, without GeckoView, when its config stays within the options listed (Vitro is experimental, so check the result on the panel). The exception is `iframe`. With an absolute URL on another origin, its view stays native but the frame's own page runs in a GeckoView island, so leave it out of a dashboard that must run with no browser at all. With a relative or root-relative URL, or an absolute URL on Home Assistant's own origin, the whole view opens in Home Assistant's frontend instead. The engine's own list is `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/VitroSupport.kt`, and its routing rules are in `CardCompat.kt` and `WebFallback.kt` next to it. Which options and values each card draws is `engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json`, which the auditor reads too. This page follows them; the notes below are the options that most often send a card off.

Cards marked *(not yet compared with HA)* draw natively but haven't been checked against Home Assistant's own render in the parity harness. Prefer a compared card when either would do.

## Tier 1: Native Core Lovelace Cards (46, plus `iframe`)

The count is the engine's `VitroSupport.CORE_CARD_TYPES` (47 types with `iframe`). It counts HA's legacy names `entity-button`, `shopping-list` and `section` (HA's error card) on their own.

- **Controls & summaries:** `tile` (features below; a tile of some domains falls back, such as `device_tracker`, `humidifier`, `valve`, `event`, `camera`, `image`, `date`, `datetime`, `time` or `input_datetime`), `entities` (rows below; no `header` or `footer`), `glance` (1 to 6 `columns`), `button` (also as `entity-button`), `toggle-group`, `shortcut` (give it its own `label` and `icon` when it opens a page or runs an action. Assist keeps the view native and opens HA's dialog temporarily if the panel can't handle the request), `alert`, `entity`, `light`, `thermostat` (a heat/cool range shows both targets, as in HA; no `features`), `humidifier` *(not yet compared with HA)*, `alarm-panel`, `media-control`, `todo-list` (also as `shopping-list`; only with `item_tap_action: toggle`, because HA's default opens an edit dialog Vitro doesn't draw), `area` (no `features`, no `show_camera`), `plant-status`
- **Information & media:** `heading`, `clock` (digital only: `clock_style: analog` falls back), `date`, `statistic` (not on the energy date picker), `sensor`, `gauge` (severity, `segments`, `needle`), `weather-forecast` (daily, hourly and twice-daily), `history-graph`, `statistics-graph` (line charts only), `calendar` (the month grid only: `initial_view: dayGridMonth`, no `show_add_event`), `logbook` (no `state_filter`), `markdown` (rendered natively: headings, tables, lists, quotes, rules, `<font color>`, `<center>` and inline `<ha-icon>`, with HA server-side Jinja2 templates via `render_template`; `<ha-alert>`, `<ha-qr-code>`, `<details>`, `<audio>`, `<video>`, `<picture>`, checkboxes and a Jinja comment `{# #}` send the view to HA's frontend)
- **Images & floorplans:** `iframe` (its page in a browser island of its own), `picture`, `picture-entity`, `picture-glance`, `picture-elements` (`state-icon`, `state-label` and `icon` elements; `state-badge`, `service-button`, `image` and `conditional` elements send the view to HA's frontend). A `data:` picture draws natively when it's a png, jpeg, gif or webp up to 2 MB, or an SVG made only of shapes, groups and Roboto text
- **HA's Home dashboard:** `home-summary` (the alerts, lights, climate, security, media players, maintenance, energy and persons summaries), `updates`, `repairs`, `discovered-devices`, `empty-state`, `starting`. HA's Home panel generates these, so you rarely write them by hand
- **Layout & filtering:** `grid` (1 to 6 `columns`), `horizontal-stack`, `vertical-stack`, `conditional`, `entity-filter` (drawn as an `entities` card: put its title under `card:`), plus the Tier 2 containers `custom:stack-in-card`, `custom:vertical-stack-in-card`, `custom:layout-card`, `custom:swipe-card` and `custom:mod-card`, whose children are audited like any stack's
- **Not native:** any other built-in card (`map`, `energy-*`, `recovery-mode`, ...). Its whole view opens in Home Assistant's frontend instead of drawing natively. Replace it to keep the view native.

### Supported `entities` Rows

- **Plain entity rows** of these domains: `alarm_control_panel`, `alert`, `automation`, `binary_sensor`, `button`, `calendar`, `counter`, `device_tracker`, `event`, `fan`, `group`, `input_boolean`, `input_button`, `input_number`, `input_select`, `light`, `lock`, `number`, `person`, `plant`, `remote`, `scene`, `schedule`, `script`, `select`, `sensor`, `siren`, `sun`, `switch`, `timer`, `todo`, `update`, `vacuum`, `zone`.
- **Special rows:** `divider`, `section`, `attribute` (not `attribute: device_class`), `simple-entity`, `toggle-entity`, `button`, `call-service`, `perform-action`, `text`, `weblink`, `buttons` and `conditional`.
- **Falls back:** a row of another domain (`cover`, `valve`, `climate`, `water_heater`, `humidifier`, `media_player`, the date, time and text inputs), a `cast` or custom row, `state_color: false`, and a `weblink` with `new_tab: true`.

### Supported `tile` Features (15, `features_position: bottom | inline`)

- `light-brightness`
- `light-color-temp`
- `fan-speed` (`style: buttons | slider`)
- `cover-open-close`
- `cover-position`
- `climate-hvac-modes` (`style: icons | dropdown`, `hvac_modes`)
- `target-temperature` (`style: buttons | slider`)
- `select-options` (`style: dropdown | buttons`, `options`)
- `alarm-modes` (`modes`)
- `lock-commands`
- `media-player-volume-slider` (`show_mute_button`)
- `toggle`
- `media-player-playback` (`controls`, `hide_disabled_controls`)
- `numeric-input` (`style: slider | buttons`; slider by default)
- `vacuum-commands` (`commands`)

Any other feature, `light-color-favorites` included, opens the tile's view in Home Assistant's frontend. `custom:mushroom-template-card` takes the same features.

### Supported Views & Conditions

- View types: `sections` (recommended), `masonry` (Home Assistant's columns and card placement), `sidebar`, `panel` (only if its card is Tier 1 or Tier 2!), and layout-card's `custom:masonry-layout`, `custom:grid-layout`, `custom:horizontal-layout` and `custom:vertical-layout`. Any other view type opens in Home Assistant's frontend, and so does a view `strategy:` other than `original-states`
- Sections views: `max_columns` 1 to 6, sections of `type: grid` with `column_span` 1 to 4, the view `header` (its card, `layout`, `badges_position`, `badges_wrap`) and the `sidebar`. A view `footer`, `dense_section_placement: true` and `top_margin: true` fall back
- View `badges`: entity badges (`display_type: standard`, the state as their content, no entity picture). A badge of some domains falls back, such as `climate`, `humidifier`, `valve`, `timer`, `update` or `camera`, because HA's badge shows more than the state for the first five. A badge with a `name:` but no `show_name` falls back too: HA hides the name there, and Vitro would show it
- `subview: true` (back-arrow navigation) and `back_path`
- `visibility:` on sections and cards (`state`, `numeric_state`, `screen`, `user`, `time` with fixed `HH:MM` times, `view_columns`, `and`, `or`, `not`)

## Tier 2: Native HACS Fast-Path Cards (31)

The count is the engine's `VitroSupport.HACS_CARD_TYPES`. The Mushroom entity, light, fan, cover, climate, alarm, vacuum and number cards draw Mushroom's default look only: `primary_info: name`, `secondary_info: state`, `icon_type: icon` and no `fill_container`. The person, media player, lock, humidifier and select cards draw every layout, info and icon type.

- `custom:mushroom-entity-card` (no entity picture, `hide_name` or `hide_icon`)
- `custom:mushroom-light-card` (`show_brightness_control`, `use_light_color`, `collapsible_controls`; the color and color-temperature controls go to an island)
- `custom:mushroom-title-card`
- `custom:mushroom-chips-card` (entity, template, weather, action, spacer and conditional chips). A light, menu or back chip, or another chip type, sends the card to an island. A chip's own `card_mod` draws natively when it only sets `--chip-*` variables; the chips card's own `card_mod` isn't applied yet (a note, not a fallback)
- `custom:mushroom-template-card` (templated `icon_color`, `badge_icon`, `badge_text`, `badge_color`, `picture`, `layout`, `multiline_secondary`, and the tile `features` above)
- `custom:mushroom-climate-card` (`show_temperature_control`, `hvac_modes`, `collapsible_controls`; no vertical layout)
- `custom:mushroom-fan-card` (`show_percentage_control`; the oscillate and direction controls and `icon_animation` go to an island)
- `custom:mushroom-cover-card` (`show_buttons_control`, `show_position_control`, `show_tilt_position_control`)
- `custom:mushroom-person-card` (the home, away, zone and unknown badge; a `person` or `device_tracker` entity)
- `custom:bubble-card` with `card_type: button` (`button_type: switch | state | name`, not the slider) or `separator`. Sub-buttons, `styles`, `state_content`, a pop-up and the other card types, and a climate, humidifier, water heater or timer entity go to an island. On a Home Assistant that uses Bubble Card modules, every Bubble card goes to an island. Don't keep one of those expecting it native
- `custom:mini-graph-card` (the line graph with its fill, points, labels, legend, extrema, average, `color_thresholds`, several entities and the bounds; bars and `group_by: date | hour` go to an island)
- `custom:clock-weather-card` (only with still icons: set `sections: {header: {animated_icons: false}}` or hide the header, because animated icons are its default. Custom header rows, `additional_sensors`, time patterns and font sizes go to an island)
- `custom:modern-circular-gauge` (the standard gauge: `min`, `max`, `segments`, `start_from_zero`, `name`, `icon`, `unit`, `decimals`, the `show_*` options; a half or full gauge, `needle`, `smooth_segments`, `secondary`, `tertiary`, `show_graph` and templates go to an island)
- `custom:bar-card` (`entity` or `entities`, `columns`, `min`, `max`, `height`, `color`, `severity: [{from, to, color}]`, `positions: {icon, indicator, name, value}`, `decimal`, `limit_value`, `complementary`; the change animation, `target`, `positions.minmax`, `width`, `stack`, `entity_row` and `direction: up` go to an island)
- `custom:mushroom-media-player-card` (`use_media_info`, `show_volume_level`, `collapsible_controls`, `media_controls`, `volume_controls`: Mushroom's buttons for what the player supports, one control at a time)
- `custom:mushroom-lock-card` (Mushroom's buttons for each state: unlock while locked, lock and open while unlocked, a pending clock)
- `custom:mushroom-alarm-control-panel-card` (`states:` arm pills, disarm)
- `custom:mushroom-vacuum-card` (`commands`: `on_off`, `start_pause`, `stop`, `locate`, `clean_spot`, `return_home`; no `icon_animation`)
- `custom:mushroom-humidifier-card` (`show_target_humidity_control`, `collapsible_controls`; a tap toggles it)
- `custom:mushroom-number-card` (`display_mode: slider` only; buttons go to an island)
- `custom:mushroom-select-card` (dropdown of the entity's options)
- `custom:mini-media-player` (`artwork: default | cover | full-cover | full-cover-fit | none`, `hide:`, `volume_stateless`, `group`, `scale` up to 1.25, live progress; `artwork: material`, `adaptive_color`, `info: scroll`, `background`, `speaker_group`, `shortcuts`, `tts` and the sound menu go to an island)
- `custom:auto-entities` (`filter.include` / `exclude` on `domain`, `entity_id`, `state`, `name`, `attributes`, `group`, `not`/`or`/`and`; globs, `/regex/`, `< > <= >= != ==`; `sort`; `card`, `card_param`, `show_empty`, `unique`). Other filter keys (`area`, `device`, `integration`, `label`, `template`, ...) send it to an island, or its view to HA's frontend when its card is a built-in one (the default `entities` is): list those entities explicitly instead. The rows it matches are only known at run time, so the auditor warns about them and the panel checks them
- `custom:stack-in-card` (`mode: vertical | horizontal`, `title`, `keep: {background, border_radius, margin}`)
- `custom:vertical-stack-in-card` (`title`, `horizontal` with each card's `grid_options.columns`; `styles`, a title over a horizontal one, a child's `visibility`, and conditional, divider or custom-container children fall back)
- `custom:button-card` *(not yet compared with HA)* without JavaScript templates (`[[[ ]]]`): layouts, `state:` rules, `color` / `color_type`, `size`, `aspect_ratio`, `show_*`, labels, `lock`, plain-text `custom_fields`, tap/hold/double-tap actions, and `styles` for card, icon, img_cell, name, state, label, grid and custom fields. `button_card_templates` are merged first. JavaScript, cards or HTML in it, `extra_styles`, the spinner, live streams, protected or icon actions and styles outside the subset send it to an island
- `custom:swipe-card` *(not yet compared with HA)* (`pagination` bullets or fraction, `slidesPerView`, `spaceBetween`, `centeredSlides`, `loop`, `autoplay`, `start_card`, `reset_after`). Other Swiper parameters send it to an island unless a built-in card sits inside it
- `custom:weather-card` *(not yet compared with HA)* (bramkragten's: current conditions and details; needs `entity`)
- `custom:mushroom-empty-card` *(not yet compared with HA)* (a spacer)
- `custom:layout-card` (`custom:masonry-layout`, the default; `custom:grid-layout` with `grid-template-columns`, `grid-gap`, `mediaquery`, `view_layout.grid-column`; `custom:horizontal-layout` with `max_cols` / `width`; `custom:vertical-layout` with `column_break` and `custom:layout-break`). Any other `layout_type` sends it to an island unless a built-in card sits inside it
- `custom:mod-card` (card-mod 4.2.1's wrapper: one `card:` in an unstyled `ha-card`, with the wrapper's own `card_mod` and `report_size`; a legacy top-level `style:`, or a `visibility` on its card, falls back)

## Tier 3 → Native Migration Map

| Tier 3 card (triggers GeckoView) | Vitro-native replacement | Notes |
|---|---|---|
| Full-screen custom JS panel (a `custom:*` card Vitro doesn't draw natively that draws the whole view) | `type: sections` + `clock`, `weather-forecast`, `tile`, `media-control`, `calendar`, `todo-list`, `markdown`, `custom:mushroom-chips-card` + YAML theme | Use `visibility:` conditions for presence-driven layout switching |
| `custom:button-card` with JavaScript templates (`[[[ ]]]`) | The same button-card without JavaScript (drawn natively), or `tile`, `button`, `custom:mushroom-template-card` | Move `[[[ ]]]` logic to `state:` rules, or to `custom:mushroom-template-card` / `markdown` for Jinja2 labels and icons |
| `custom:apexcharts-card` | `custom:mini-graph-card`, `history-graph`, or `statistics-graph` | Line charts only: a `statistics-graph` bar chart sends its view to HA's frontend, and mini-graph-card's bars go to an island |
| card-mod that reaches inside a card (`$` shadow-root selectors, `ha-card .primary`, `::before`) | HA YAML theme + card-level `card-mod` on `ha-card`, or a `custom:mod-card` wrapper (native) | Vitro natively applies backgrounds (colors, linear gradients), solid borders and side borders, `border-radius`, `box-shadow`, `opacity`, `padding`, `margin`, `font-family` and a pinned `position: fixed` on `ha-card`; `font-size` on the tile and most Mushroom cards. SKILL.md step 3 has the full list |
| `map`, `energy-*` and other built-in cards Vitro doesn't draw | `picture-elements`, `picture-entity`, `tile`, `history-graph` or `statistics-graph` | The view holding one opens in Home Assistant's frontend, so replace it to keep the view native |
| `custom:ha-floorplan` | `picture-elements` | Supports `state-icon`, `state-label` and `icon` overlays |

## Supported Theme Variables (Native)

Vitro resolves `modes.light` / `modes.dark` and `var(--...)` chains for:
- `primary-color`, `accent-color`, `primary-background-color`, `secondary-background-color`, `card-background-color`, `ha-card-background`
- `primary-text-color`, `secondary-text-color`, `disabled-text-color`, `divider-color`
- `ha-card-border-color`, `ha-card-border-width`, `ha-card-border-radius`, `ha-card-box-shadow`
- `masonry-view-card-margin`, `ha-view-sections-column-gap`
- `lovelace-background` (solid color, `linear-gradient(...)`, `radial-gradient(...)`, `url(...)`)
- `state-<domain>-active-color`, `state-<domain>-on-color`, `state-active-color`, `state-icon-color`, `state-inactive-color`
- `ha-font-family-body` (or `primary-font-family`) for the body font

## Example: Two-Way Mirror Theme + Presence-Aware Sections Dashboard

A two-way mirror is one example layout. The entity IDs below are placeholders: swap in the user's own entities and keep everything else the same.

### 1. Pure-Black Glass Mirror Theme (`themes/example_mirror.yaml`)

```yaml
Example Mirror:
  primary-background-color: "#000000"
  secondary-background-color: "#000000"
  lovelace-background: "#000000"
  card-background-color: "rgba(255, 255, 255, 0.06)"
  ha-card-background: "rgba(255, 255, 255, 0.06)"
  ha-card-border-color: "rgba(255, 255, 255, 0.14)"
  ha-card-border-width: "1px"
  ha-card-border-radius: "18px"
  ha-card-box-shadow: "none"
  primary-text-color: "#F5F7FA"
  secondary-text-color: "rgba(245, 247, 250, 0.65)"
  divider-color: "rgba(255, 255, 255, 0.12)"
  primary-color: "#38BDF8"
  state-light-active-color: "#FBBF24"
```

### 2. Presence-Aware Portrait View (Every Card Native)

```yaml
views:
  - path: mirror
    title: Mirror
    type: sections
    theme: Example Mirror
    max_columns: 2
    sections:
      # Full dashboard when no one is standing in front of the mirror
      - type: grid
        column_span: 2
        visibility:
          - condition: state
            entity: binary_sensor.example_presence
            state: "off"
        cards:
          - type: clock
            clock_style: digital
            time_format: "24"
            show_seconds: false
          - type: custom:clock-weather-card
            entity: weather.home
            sections:
              header:
                animated_icons: false
          - type: media-control
            entity: media_player.bedroom
          - type: calendar
            entities:
              - calendar.personal
          - type: todo-list
            entity: todo.morning_routine
            item_tap_action: toggle
          - type: entity-filter
            card:
              title: Lights On
            state_filter:
              - "on"
            entities:
              - light.bedroom
              - light.bathroom
              - light.hallway

      # Minimal glanceable strip when someone steps up to the mirror
      - type: grid
        column_span: 2
        visibility:
          - condition: state
            entity: binary_sensor.example_presence
            state: "on"
        cards:
          - type: custom:mushroom-chips-card
            alignment: end
            chips:
              - type: weather
                entity: weather.home
                show_temperature: true
                show_conditions: false
              - type: template
                icon: mdi:lightbulb
                content: "{{ states.light | selectattr('state','eq','on') | list | count }}"
              - type: template
                icon: mdi:clock-outline
                content: "{{ now().strftime('%H:%M') }}"
```
