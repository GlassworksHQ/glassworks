# Vitro Native Card, Feature, and Theme Migration Reference

Use these lists to choose a replacement, then run the dashboard auditor on the actual configuration. A supported card can still fall back because of an option, a child card or a row. Check the result on the panel, especially for cards that select entities at runtime.

The lists, [options by card](#options-by-card) and [fallback reasons](#why-a-configuration-can-fall-back) come from `engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json`. After editing the rules, run `python3 tools/vitro/generate_skill_map.py` from the repository root. The scripts job checks the generated sections with `--check`.

Two cases need extra care.

- `iframe` keeps its view native for an absolute URL on another origin, but the frame itself runs in a GeckoView island. A relative URL or one on Home Assistant's origin sends the view to HA's frontend. Omit iframes if the dashboard must run without a browser.
- `custom:button-card` has a separate Tier 2 checker, `ButtonCardCompat`, outside the JSON lists. Vitro merges `button_card_templates` before checking the card. Use `state:` rules, plain-text `custom_fields` and supported styles. JavaScript templates (`[[[ ]]]`), nested cards, HTML and `extra_styles` need an island.

<!-- BEGIN native-options support -->

## Tier 1 built-in cards

`alarm-panel`, `alert`, `area`, `button`, `calendar`, `clock`, `conditional`, `date`, `discovered-devices`, `distribution`, `empty-state`, `energy-carbon-consumed-gauge`, `energy-compare`, `energy-date-selection`, `energy-devices-detail-graph`, `energy-devices-graph`, `energy-distribution`, `energy-gas-graph`, `energy-grid-balance`, `energy-grid-neutrality-gauge`, `energy-heat-graph`, `energy-resource-flow-sankey`, `energy-resource-graph`, `energy-resource-sankey`, `energy-sankey`, `energy-self-sufficiency-gauge`, `energy-solar-consumed-gauge`, `energy-solar-graph`, `energy-sources-table`, `energy-usage-graph`, `energy-water-graph`, `entities`, `entity`, `entity-button`, `entity-filter`, `gas-devices-detail-graph`, `gas-devices-graph`, `gas-flow-sankey`, `gas-sankey`, `gauge`, `glance`, `grid`, `heading`, `heat-devices-detail-graph`, `heat-devices-graph`, `heat-sankey`, `history-graph`, `home-summary`, `horizontal-stack`, `humidifier`, `iframe`, `light`, `logbook`, `markdown`, `media-control`, `picture`, `picture-elements`, `picture-entity`, `picture-glance`, `plant-status`, `power-sankey`, `power-sources-graph`, `repairs`, `section`, `sensor`, `shopping-list`, `shortcut`, `starting`, `statistic`, `statistics-graph`, `thermostat`, `tile`, `timer-list`, `todo-list`, `toggle-group`, `updates`, `vertical-stack`, `water-devices-detail-graph`, `water-devices-graph`, `water-flow-sankey`, `water-sankey`, `weather-forecast`

## Tier 2 custom cards with native option rules

`custom:auto-entities`, `custom:bar-card`, `custom:bubble-card`, `custom:clock-weather-card`, `custom:gap-card`, `custom:horizon-card`, `custom:layout-break`, `custom:layout-card`, `custom:mini-graph-card`, `custom:mini-media-player`, `custom:mod-card`, `custom:modern-circular-gauge`, `custom:mushroom-alarm-control-panel-card`, `custom:mushroom-chips-card`, `custom:mushroom-climate-card`, `custom:mushroom-cover-card`, `custom:mushroom-empty-card`, `custom:mushroom-entity-card`, `custom:mushroom-fan-card`, `custom:mushroom-humidifier-card`, `custom:mushroom-light-card`, `custom:mushroom-lock-card`, `custom:mushroom-media-player-card`, `custom:mushroom-number-card`, `custom:mushroom-person-card`, `custom:mushroom-select-card`, `custom:mushroom-template-card`, `custom:mushroom-title-card`, `custom:mushroom-vacuum-card`, `custom:stack-in-card`, `custom:swipe-card`, `custom:vertical-stack-in-card`, `custom:weather-card`

**Mushroom chips** — `action`, `alarm-control-panel`, `back`, `conditional`, `entity`, `light`, `menu`, `quickbar`, `spacer`, `template`, `weather`

## Tile features

**Tile domains** — `alarm_control_panel`, `alert`, `automation`, `binary_sensor`, `button`, `calendar`, `camera`, `climate`, `counter`, `cover`, `date`, `datetime`, `device_tracker`, `event`, `fan`, `group`, `humidifier`, `image`, `input_boolean`, `input_button`, `input_datetime`, `input_number`, `input_select`, `input_text`, `lawn_mower`, `light`, `lock`, `media_player`, `notify`, `number`, `person`, `plant`, `remote`, `scene`, `schedule`, `script`, `select`, `sensor`, `siren`, `sun`, `switch`, `text`, `time`, `timer`, `todo`, `update`, `vacuum`, `valve`, `water_heater`, `weather`, `zone`

**`features_position`** — `bottom`, `inline`

| Feature | Allowed `style` | Other options |
| --- | --- | --- |
| `alarm-modes` | — | `modes` |
| `area-controls` | — | `controls` |
| `bar-gauge` | — | `max`, `min`, `segments`, `severity` |
| `button` | — | `action_name`, `data` |
| `climate-fan-modes` | `dropdown`, `icons` | `fan_modes` |
| `climate-hvac-modes` | `dropdown`, `icons` | `hvac_modes` |
| `climate-preset-modes` | `dropdown`, `icons` | `preset_modes` |
| `climate-swing-horizontal-modes` | `dropdown`, `icons` | `swing_horizontal_modes` |
| `climate-swing-modes` | `dropdown`, `icons` | `swing_modes` |
| `counter-actions` | — | `actions` |
| `cover-open-close` | — | — |
| `cover-position` | — | — |
| `cover-position-favorite` | — | — |
| `cover-tilt` | — | — |
| `cover-tilt-favorite` | — | — |
| `cover-tilt-position` | — | — |
| `date-set` | — | — |
| `fan-direction` | — | — |
| `fan-oscillate` | — | — |
| `fan-preset-modes` | `dropdown`, `icons` | `preset_modes` |
| `fan-speed` | `buttons`, `slider` | — |
| `humidifier-modes` | `dropdown`, `icons` | `modes` |
| `humidifier-toggle` | — | — |
| `lawn-mower-commands` | — | `commands` |
| `light-brightness` | — | — |
| `light-color` | — | `controls` |
| `light-color-favorites` | — | — |
| `light-color-temp` | — | — |
| `light-effect` | — | `effects` |
| `lock-commands` | — | — |
| `lock-open-door` | — | — |
| `media-player-playback` | — | `controls`, `hide_disabled_controls` |
| `media-player-sound-mode` | — | `sound_modes` |
| `media-player-source` | — | `sources` |
| `media-player-volume-buttons` | — | `show_mute_button`, `step` |
| `media-player-volume-slider` | — | `show_mute_button` |
| `numeric-input` | `buttons`, `slider` | — |
| `precipitation-forecast` | — | `color`, `days_to_show`, `forecast_type`, `hours_to_show`, `precipitation_type`, `show_labels` |
| `select-options` | `buttons`, `dropdown` | `options` |
| `target-humidity` | `buttons`, `slider` | — |
| `target-temperature` | `buttons`, `slider` | — |
| `temperature-forecast` | — | `color`, `days_to_show`, `forecast_type`, `hours_to_show`, `show_labels` |
| `time-set` | — | `time_format` |
| `timer-actions` | — | `actions` |
| `timer-presets` | `buttons`, `dropdown` | — |
| `timer-progress` | — | — |
| `toggle` | — | — |
| `trend-graph` | — | `detail`, `hours_to_show` |
| `update-actions` | — | `backup` |
| `vacuum-commands` | — | `commands` |
| `vacuum-fan-speed` | — | `fan_speeds` |
| `valve-open-close` | — | — |
| `valve-position` | — | — |
| `valve-position-favorite` | — | — |
| `water-heater-operation-modes` | `dropdown`, `icons` | `operation_modes` |

## Entities rows and picture elements

**Plain row domains** — any domain

**Explicit row types** — `attribute`, `button`, `buttons`, `call-service`, `cast`, `conditional`, `custom:mini-graph-card`, `custom:multiple-entity-row`, `custom:mushroom-template-card`, `custom:slider-entity-row`, `divider`, `perform-action`, `section`, `simple-entity`, `text`, `toggle-entity`, `weblink`, and the type Home Assistant gives the entity's own domain (`climate-entity` on a climate)

**Entities headers and footers** — `buttons`, `graph`, `picture`

**Picture elements** — `action-button`, `conditional`, `custom:button-card`, `icon`, `image`, `service-button`, `state-badge`, `state-icon`, `state-label`

## Views and conditions

**View types** — `custom:grid-layout`, `custom:horizontal-layout`, `custom:masonry-layout`, `custom:vertical-layout`, `masonry`, `panel`, `sections`, `sidebar`

`max_columns` (whole numbers from 1 to 2,147,483,647)

**Section `column_span` (whole numbers from 1 to 2,147,483,647)**

**Condition types** — `and`, `not`, `numeric_state`, `or`, `screen`, `state`, `time`, `user`, `view_columns`

<!-- END native-options support -->

## Configuration tips

### Built-in cards and views

- Prefer `sections` with `type: grid` sections. Use `subview: true` and `back_path` for detail pages. Check view badges separately from rows. For example, set `show_name` explicitly when supplying a badge `name`.
- For `shortcut`, give a navigation or action button its own `label` and `icon`. An Assist shortcut can open HA's dialog temporarily if the panel can't handle the request.
- For `todo-list` or `shopping-list`, set `item_tap_action: toggle`. HA's default opens an edit dialog. For `entity-filter`, put the title under `card:`. Check each row against the row domains above, even if its domain works on a tile.
- Pick a line chart for `statistics-graph` and keep `area` free of card features. Both digital and analog `clock` cards are native; `date_format` presets (`full`, `long`, `medium`, `short`) and `separator-comma` require HA 2026.12 for both `clock` and `date` cards (older HA versions ignore them).
- These energy cards need Home Assistant 2027.1 or later: `energy-heat-graph`, `energy-resource-graph`, `heat-sankey`, `energy-resource-sankey`, `energy-resource-flow-sankey`, `gas-devices-graph`, `gas-devices-detail-graph`, `water-devices-graph`, `water-devices-detail-graph`, `heat-devices-graph`, `heat-devices-detail-graph`. On an older one their view opens in Home Assistant's frontend, which doesn't have them.
- In `markdown`, use headings, tables, lists, quotes, rules, `<font color>`, `<center>` and inline `<ha-icon>`. HA renders Jinja2 templates via `render_template`. Task lists show read-only checkboxes in Vitro. Embedded audio or video and `<details>` send the view to HA's frontend.
- For `data:` pictures use PNG, JPEG, GIF or WebP up to 2 MB, or a simple SVG with shapes, groups and Roboto text.

### Mushroom and card-mod

The built-in `tile` and the Mushroom entity, light, fan, cover, person, media player, lock, alarm control panel, vacuum, humidifier, number and select cards honor card-level `font-size`. Mushroom 5 sets its own text sizes on `custom:mushroom-template-card`, so changing `font-size` on `ha-card` has no effect there. The template card takes the tile features listed above.

- Keep a chip's own `card_mod` to `--chip-*` variables. Conditional chips wrap a single inner chip.
- Use `show_brightness_control` and `use_light_color` on a Mushroom light. Color and color-temperature controls require an island. A fan can show percentage, but its oscillation and direction controls require an island.
- Choose `display_mode: slider` for a Mushroom number. Keep climate controls in the default or horizontal layout. The person card accepts a `person` or `device_tracker`.

### Other custom cards

- Keep Bubble Card to buttons, separators and pop-ups without a `trigger`. A pop-up with an option or a card Vitro doesn't draw opens in Home Assistant's frontend. Check for Bubble Card modules on the server, which can require an island even for those cards.
- Use `sections: {header: {animated_icons: false}}` on `custom:clock-weather-card` or hide its header. The default animated icons require an island.
- For `custom:auto-entities`, prefer a domain, entity ID, state or attribute filter. The panel checks matched rows at runtime. A filter or row the engine can't draw can send the whole view to HA when the wrapped card is built in, as the default `entities` card is.
- Check the children of custom containers too. An island can't render built-in cards. For `custom:layout-card` grids, put placement in `view_layout.grid-column`. For `custom:mod-card` use `card_mod` on the wrapper and a single `card:` inside it.

## Tier 3 → Native Migration Map

| Tier 3 card (triggers GeckoView) | Vitro-native replacement | Notes |
|---|---|---|
| Full-screen custom JS panel (a `custom:*` card Vitro doesn't draw natively that draws the whole view) | `type: sections` + `clock`, `weather-forecast`, `tile`, `media-control`, `calendar`, `todo-list`, `markdown`, `custom:mushroom-chips-card` + YAML theme | Use `visibility:` conditions for presence-driven layout switching |
| `custom:button-card` with JavaScript templates (`[[[ ]]]`) | The same button-card without JavaScript (drawn natively), or `tile`, `button`, `custom:mushroom-template-card` | Move `[[[ ]]]` logic to `state:` rules, or to `custom:mushroom-template-card` / `markdown` for Jinja2 labels and icons |
| `custom:apexcharts-card` | `custom:mini-graph-card`, `history-graph`, or `statistics-graph` | Line charts only: a `statistics-graph` bar chart sends its view to HA's frontend, and mini-graph-card's bars go to an island |
| card-mod that reaches inside a card (`$` shadow-root selectors, `ha-card .primary`, `::before`) | HA YAML theme + card-level `card-mod` on `ha-card`, or a `custom:mod-card` wrapper (native) | Vitro natively applies backgrounds (colors, linear gradients), solid borders and side borders, `border-radius`, `box-shadow`, `opacity`, `padding`, `margin`, `font-family` and a pinned `position: fixed` on `ha-card`. See [Mushroom and card-mod](#mushroom-and-card-mod) for `font-size` and SKILL.md step 3 for the full list. |
| `map`, the gas and water flow cards (`water-sankey`, `gas-sankey`), and other built-in cards Vitro doesn't draw | `picture-elements`, `picture-entity`, `tile`, `history-graph` or `statistics-graph` | The view holding one opens in Home Assistant's frontend, so replace it to keep the view native |
| `custom:ha-floorplan` | `picture-elements` | Supports `state-icon`, `state-label` and `icon` overlays, and `conditional` elements holding them |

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

<!-- BEGIN native-options reasons -->

## Options by card
The shared keys are `card_mod`, `grid_options`, `layout_options`, `theme`, `type`, `view_layout`, `visibility`. A bare key can have other constraints. Run the auditor to check nested options and combinations. A value in quotes is a string.
- `alarm-panel` — `entity`, `name`, `states`
- `alert` — `alert_color`, `clear_color`, `double_tap_action`, `entity`, `hide_state: true | false | "true" | "" | 0`, `hold_action`, `icon`, `name`, `pulse: true | false`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `area` — `alert_classes`, `area`, `aspect_ratio`, `camera_view`, `color`, `display_type: picture | compact | camera`, `exclude_entities`, `features`, `features_position: bottom | inline`, `image_tap_action`, `name`, `navigation_path`, `sensor_classes`, `show_camera: true | false`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `button` when `show_state: false | true` — `color`, `double_tap_action`, `entity`, `hold_action`, `icon`, `icon_height`, `name`, `show_icon: true | false`, `show_name: true | false`, `state_color: true | false`, `tap_action`
- `calendar` — `add_event_size`, `add_event_style`, `entities`, `initial_view: dayGridMonth | dayGridDay | listWeek | dayGridWeek`, `show_add_event: false`, `title`
- `clock` when `clock_style: analog` — `border: true | false`, `clock_size: small | medium | large`, `date_format`, `face_style: markers | numbers | numbers_upright | roman | roman_upright`, `no_background: true | false`, `seconds_motion: continuous | tick`, `show_seconds: true | false`, `ticks: none | quarter | hour | minute`, `time_format: language | system | "12" | "24"`, `time_zone`, `title`
- `clock` when `clock_style: digital` — `border`, `clock_size: small | medium | large`, `date_format`, `face_style`, `no_background: true | false`, `seconds_motion`, `show_seconds: true | false`, `ticks`, `time_format: language | system | "12" | "24"`, `time_zone`, `title`
- `conditional` — `card`, `conditions`
- `custom:auto-entities` — `card`, `card_param`, `entities`, `filter`, `show_empty: true | false`, `sort`, `unique: true | false`
- `custom:bar-card` — `align`, `animation`, `attribute`, `color`, `columns: 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8`, `complementary`, `decimal`, `direction: right | up | right-reverse | left-reverse | up-reverse | down-reverse`, `double_tap_action`, `entities`, `entity`, `entity_config`, `height`, `hold_action`, `icon`, `limit_value`, `max`, `min`, `name`, `padding`, `positions`, `rounding`, `severity`, `show_icon`, `tap_action`, `title`, `title_position`, `unit_of_measurement`
- `custom:bubble-card` when `card_type: button` and `button_type: name | state | switch` — `attribute`, `auto_close`, `button_action`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `columns` (whole numbers from 1 to 4), `double_tap_action`, `entity`, `force_icon: true | false`, `grid_options`, `hold_action`, `icon`, `modules`, `name`, `read_only_slider`, `rows`, `scrolling_effect: true | false`, `show_attribute: true | false`, `show_icon: true | false`, `show_last_changed: true | false`, `show_last_updated: true | false`, `show_name: true | false`, `show_state: true | false`, `slider_fill_orientation`, `slider_live_update`, `slider_value_position`, `state_color: true | false`, `state_content`, `styles`, `sub_button`, `tap_action`, `use_accent_color: true | false`
- `custom:bubble-card` when `card_type: button` and `button_type: slider` — `allow_light_slider_to_0: true | false`, `attribute`, `auto_close`, `button_action`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `columns` (whole numbers from 1 to 4), `cover_slider_type: position | tilt_position`, `double_tap_action`, `entity`, `force_icon: true | false`, `grid_options`, `hold_action`, `hue_force_saturation: true | false`, `hue_force_saturation_value`, `icon`, `invert_slider_value: true | false`, `light_slider_type: brightness | hue | saturation | white_temp`, `light_transition: true | false`, `light_transition_time`, `max_value`, `max_volume`, `min_value`, `min_volume`, `modules`, `name`, `read_only_slider: true | false`, `relative_slide: true | false`, `rows`, `scrolling_effect: true | false`, `show_attribute: true | false`, `show_icon: true | false`, `show_last_changed: true | false`, `show_last_updated: true | false`, `show_name: true | false`, `show_state: true | false`, `slider_fill_orientation: left | right | top | bottom`, `slider_live_update: true | false`, `slider_value_position: right | left | center | hidden | inline-end | inline-start`, `state_color: true | false`, `state_content`, `step`, `styles`, `sub_button`, `tap_action`, `tap_to_slide: true | false`, `use_accent_color: true | false`
- `custom:bubble-card` when `card_type: media-player` — `attribute`, `button_action`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `columns` (whole numbers from 1 to 4), `cover_background: true | false`, `double_tap_action`, `entity`, `force_icon: true | false`, `grid_options`, `hide`, `hold_action`, `icon`, `max_volume`, `min_volume`, `modules`, `name`, `rows`, `scrolling_effect: true | false`, `show_attribute: true | false`, `show_icon: true | false`, `show_last_changed: true | false`, `show_last_updated: true | false`, `show_name: true | false`, `show_state: true | false`, `slider_live_update: true | false`, `state_color: true | false`, `state_content`, `styles`, `sub_button`, `tap_action`, `use_accent_color: true | false`
- `custom:bubble-card` when `card_type: pop-up` and `button_type: name | state | switch` — `attribute`, `auto_close`, `backdrop_blur`, `background_update: false`, `bg_blur`, `bg_color`, `bg_opacity`, `button_action`, `buttons_position: left | right`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `cards`, `close_action`, `close_by_clicking_outside: true | false`, `close_on_click: false`, `columns` (whole numbers from 1 to 4), `double_tap_action`, `entity`, `force_icon: true | false`, `grid_options`, `hash`, `hide_backdrop: true | false`, `hold_action`, `icon`, `margin`, `margin_top_desktop`, `margin_top_mobile`, `modules`, `name`, `open_action`, `popup_mode: default`, `popup_style: bubble`, `read_only_slider`, `rows`, `scrolling_effect: true | false`, `shadow_opacity: 0 | "0"`, `show_attribute: true | false`, `show_close_button: true | false`, `show_header: true | false`, `show_icon: true | false`, `show_last_changed: true | false`, `show_last_updated: true | false`, `show_name: true | false`, `show_previous_button: false`, `show_state: true | false`, `slide_to_close: true | false | header`, `slider_fill_orientation`, `slider_live_update`, `slider_value_position`, `state_color: true | false`, `state_content`, `styles`, `sub_button`, `tap_action`, `use_accent_color: true | false`, `width_desktop`, `with_bottom_offset: false`
- `custom:bubble-card` when `card_type: pop-up` and `button_type: slider` — `allow_light_slider_to_0: true | false`, `attribute`, `auto_close`, `backdrop_blur`, `background_update: false`, `bg_blur`, `bg_color`, `bg_opacity`, `button_action`, `buttons_position: left | right`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `cards`, `close_action`, `close_by_clicking_outside: true | false`, `close_on_click: false`, `columns` (whole numbers from 1 to 4), `cover_slider_type: position | tilt_position`, `double_tap_action`, `entity`, `force_icon: true | false`, `grid_options`, `hash`, `hide_backdrop: true | false`, `hold_action`, `hue_force_saturation: true | false`, `hue_force_saturation_value`, `icon`, `invert_slider_value: true | false`, `light_slider_type: brightness | hue | saturation | white_temp`, `light_transition: true | false`, `light_transition_time`, `margin`, `margin_top_desktop`, `margin_top_mobile`, `max_value`, `max_volume`, `min_value`, `min_volume`, `modules`, `name`, `open_action`, `popup_mode: default`, `popup_style: bubble`, `read_only_slider: true | false`, `relative_slide: true | false`, `rows`, `scrolling_effect: true | false`, `shadow_opacity: 0 | "0"`, `show_attribute: true | false`, `show_close_button: true | false`, `show_header: true | false`, `show_icon: true | false`, `show_last_changed: true | false`, `show_last_updated: true | false`, `show_name: true | false`, `show_previous_button: false`, `show_state: true | false`, `slide_to_close: true | false | header`, `slider_fill_orientation: left | right | top | bottom`, `slider_live_update: true | false`, `slider_value_position: right | left | center | hidden | inline-end | inline-start`, `state_color: true | false`, `state_content`, `step`, `styles`, `sub_button`, `tap_action`, `tap_to_slide: true | false`, `use_accent_color: true | false`, `width_desktop`, `with_bottom_offset: false`
- `custom:bubble-card` when `card_type: separator` — `button_type: switch | state | name`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `columns` (whole numbers from 1 to 4), `entity`, `grid_options`, `icon`, `modules`, `name`, `rows`, `styles`, `sub_button`
- `custom:bubble-card` when `card_type: sub-buttons` — `button_type`, `card_layout: normal | large | large-2-rows | large-sub-buttons-grid`, `columns` (whole numbers from 1 to 4), `compact_mode: true | false`, `entity`, `footer_bottom_offset`, `footer_full_width`, `footer_mode: false`, `footer_width`, `grid_options`, `hide_button_labels: true | false`, `hide_main_background: true | false`, `labels_below: true | false`, `menu_style: true | false`, `modules`, `name`, `rows`, `scrolling_effect: true | false`, `space_between_buttons: true | false`, `styles`, `sub_button`
- `custom:clock-weather-card` — `date_pattern`, `entity`, `forecast_rows`, `hide_clock`, `hide_date`, `hide_dividers`, `hide_forecast_section`, `hide_today_section`, `hourly_forecast`, `locale`, `round_temperatures: true | false`, `sections`, `show_decimal`, `show_humidity`, `sun_entity`, `tap_action`, `temperature_unit: celsius | fahrenheit`, `time_format`, `time_pattern`, `time_zone`, `title`, `use_browser_time`, `weather_icon_type: fill | flat | line | monochrome`
- `custom:gap-card` — `height`, `size`
- `custom:horizon-card` — `language: bg | ca | cs | da | de | el | en | es | et | fa | fi | fr | gl | he | hr | hu | is | it | ja | ko | lt | lv | ms | nb | nl | nn | pl | pt | pt-BR | ro | rs | ru | sk | sl | sv | tr | uk | ur | zh-Hans | zh-Hant`
- `custom:layout-break` — no additional keys
- `custom:layout-card` when `layout_type: (unset)` — `cards`, `column_width`, `layout`, `layout_options`
- `custom:layout-card` when `layout_type: custom:grid | custom:grid-layout | custom:horizontal | custom:horizontal-layout | custom:masonry | custom:masonry-layout | custom:vertical | custom:vertical-layout | grid | grid-layout | horizontal | horizontal-layout | masonry | masonry-layout | vertical | vertical-layout` — `cards`, `layout`, `layout_options`
- `custom:mini-graph-card` — `aggregate_func: avg | median | max | min | first | last | sum | delta | diff`, `animate: true | false`, `bar_spacing`, `cache`, `color_thresholds`, `color_thresholds_transition: smooth | hard`, `compress`, `decimals: 0 | 1 | 2 | 3 | 4 | 5 | 6`, `entities`, `entity`, `font_size`, `font_size_header`, `group: true | false`, `group_by: interval | date | hour`, `height`, `hour24: true | false`, `hours_to_show`, `icon`, `line_color`, `line_width`, `lower_bound`, `lower_bound_secondary`, `min_bound_range`, `min_bound_range_secondary`, `name`, `points_per_hour`, `show`, `smoothing: true | false`, `state_map`, `tap_action`, `title`, `unit`, `upper_bound`, `upper_bound_secondary`
- `custom:mini-media-player` — `adaptive_color: false`, `artwork: default | none | cover | full-cover | full-cover-fit`, `artwork_border`, `background`, `entity`, `group: true | false`, `hide`, `icon`, `idle_view`, `info: default | short`, `jump_amount`, `max_volume`, `min_volume`, `name`, `replace_mute: play | play_pause | stop | play_stop | next`, `scale`, `shortcuts`, `show_progress`, `show_source`, `sound_mode: default`, `source: default | icon | full`, `speaker_group`, `tap_action`, `toggle_power: true | false`, `tts`, `volume_stateless: true | false`, `volume_step`
- `custom:mod-card` — `card`, `report_size`
- `custom:modern-circular-gauge` — `decimals`, `double_tap_action`, `entity`, `gauge_type: standard | half | full`, `header_position: bottom`, `hold_action`, `icon`, `max`, `min`, `name`, `needle: false`, `rotate_gauge: true | false`, `segments`, `show_header: true | false`, `show_icon: true | false`, `show_seconds: true | false`, `show_state: true | false`, `show_unit: true | false`, `smooth_segments: false`, `start_from_zero: true | false`, `tap_action`, `time_format: digital | compact | minutes`, `unit`
- `custom:mushroom-alarm-control-panel-card` — `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `states`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-chips-card` — `alignment`, `chips`
- `custom:mushroom-climate-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `hvac_modes`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_temperature_control: true | false`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-cover-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_buttons_control: true | false`, `show_position_control: true | false`, `show_tilt_position_control: true | false`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-empty-card` — no additional keys
- `custom:mushroom-entity-card` — `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_color`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-fan-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_animation: true | false`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_direction_control: true | false`, `show_oscillate_control: true | false`, `show_percentage_control: true | false`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-humidifier-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_target_humidity_control: true | false`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-light-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_color`, `icon_type: icon | entity-picture | none`, `layout`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_brightness_control: true | false`, `show_color_control: true | false`, `show_color_temp_control: true | false`, `tap_action`, `use_entity_picture: true | false`, `use_light_color: true | false`, `vertical: true | false`
- `custom:mushroom-lock-card` — `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-media-player-card` — `collapsible_controls: true | false`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `media_controls`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `show_volume_level: true | false`, `tap_action`, `use_entity_picture: true | false`, `use_media_info: true | false`, `vertical: true | false`, `volume_controls`
- `custom:mushroom-number-card` — `display_mode: slider | buttons | ""`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_color`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-person-card` — `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-select-card` — `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_color`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:mushroom-template-card` — `area`, `badge_color`, `badge_icon`, `badge_text`, `color`, `double_tap_action`, `entity`, `entity_id`, `features`, `features_position: bottom | inline`, `fill_container: true | false`, `hold_action`, `icon`, `icon_color`, `icon_double_tap_action`, `icon_hold_action`, `icon_tap_action`, `layout`, `multiline_secondary: true | false`, `picture`, `primary`, `secondary`, `tap_action`, `vertical: true | false`
- `custom:mushroom-title-card` — `alignment: start | end | center | justify`, `entity_id`, `subtitle`, `subtitle_tap_action`, `title`, `title_tap_action`
- `custom:mushroom-vacuum-card` — `commands`, `double_tap_action`, `entity`, `fill_container: true | false`, `hide_icon: true | false`, `hide_name: true | false`, `hide_state: true | false`, `hold_action`, `icon`, `icon_animation: true | false`, `icon_type: icon | entity-picture | none`, `layout: default | horizontal | vertical`, `name`, `primary_info: name | state | last-changed | last-updated | none`, `secondary_info: name | state | last-changed | last-updated | none`, `tap_action`, `use_entity_picture: true | false`, `vertical: true | false`
- `custom:stack-in-card` — `cards`, `keep`, `mode: vertical | horizontal`, `title`
- `custom:swipe-card` — `cards`, `parameters`, `reset_after`, `start_card`
- `custom:vertical-stack-in-card` when `horizontal: false` — `cards`, `title`
- `custom:vertical-stack-in-card` when `horizontal: true` — `cards`, `title` (falls back)
- `custom:weather-card` — `current`, `details`, `entity`, `forecast`, `hide_precipitation`, `hourly_forecast`, `icons`, `name`, `number_of_forecasts`
- `date` — `date_format`, `date_size: small | medium | large`, `no_background: true | false`, `time_zone`, `title`
- `discovered-devices` — `double_tap_action`, `hide_empty: true | false | "true" | "" | 0`, `hold_action`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `distribution` — `entities`, `expand_legend: true | false`, `title`
- `empty-state` — `buttons`, `content`, `content_only: true | false | "true" | "" | 0`, `icon`, `icon_color`, `title`
- `energy-carbon-consumed-gauge` — `collection_key`
- `energy-compare` — `collection_key`
- `energy-date-selection` — `collection_key`, `disable_compare: true | false`, `opening_direction: auto | right | left | center | inline`, `show_combine_sources: true | false`, `vertical_opening_direction: auto | up | down`
- `energy-devices-detail-graph` — `collection_key`, `expand_legend: true | false`, `max_devices`, `resource: electricity | gas | water | heat`, `title`
- `energy-devices-graph` — `collection_key`, `expand_legend: true | false`, `hide_compound_stats: true | false`, `max_devices`, `modes`, `resource: electricity | gas | water | heat`, `title`
- `energy-distribution` — `collection_key`, `link_dashboard: true | false`, `title`
- `energy-gas-graph` — `collection_key`, `combine_sources: true | false`, `resource: gas | water | heat`, `title`
- `energy-grid-balance` — `collection_key`, `title`
- `energy-grid-neutrality-gauge` — `collection_key`
- `energy-heat-graph` — `collection_key`, `combine_sources: true | false`, `resource: gas | water | heat`, `title`
- `energy-resource-flow-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `energy-resource-graph` — `collection_key`, `combine_sources: true | false`, `resource: gas | water | heat`, `title`
- `energy-resource-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `energy-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `energy-self-sufficiency-gauge` — `collection_key`
- `energy-solar-consumed-gauge` — `collection_key`
- `energy-solar-graph` — `collection_key`, `combine_sources: true | false`, `title`
- `energy-sources-table` — `collection_key`, `combine_sources: true | false`, `show_only_totals: true | false`, `title`, `types`
- `energy-usage-graph` — `collection_key`, `combine_sources: true | false`, `expand_legend: true | false`, `show_legend: true | false`, `title`
- `energy-water-graph` — `collection_key`, `combine_sources: true | false`, `resource: gas | water | heat`, `title`
- `entities` — `color`, `entities`, `footer`, `header`, `icon`, `show_header_toggle: true | false`, `state_color: true | false`, `title`
- `entity` — `attribute`, `double_tap_action`, `entity`, `footer`, `hold_action`, `icon`, `name`, `state_color: false`, `tap_action`, `unit`
- `entity-button` when `show_state: false | true` — `color`, `double_tap_action`, `entity`, `hold_action`, `icon`, `icon_height`, `name`, `show_icon: true | false`, `show_name: true | false`, `state_color: true | false`, `tap_action`
- `entity-filter` — `card`, `conditions`, `entities`, `show_empty: true | false`, `state_filter`
- `gas-devices-detail-graph` — `collection_key`, `expand_legend: true | false`, `max_devices`, `resource: electricity | gas | water | heat`, `title`
- `gas-devices-graph` — `collection_key`, `expand_legend: true | false`, `hide_compound_stats: true | false`, `max_devices`, `modes`, `resource: electricity | gas | water | heat`, `title`
- `gas-flow-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `gas-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `gauge` — `attribute`, `double_tap_action`, `entity`, `hold_action`, `max`, `min`, `name`, `needle: true | false`, `segments`, `severity`, `tap_action`, `unit`
- `glance` — `color`, `columns` (whole numbers from 1 to 2,147,483,647), `entities`, `show_icon: true | false`, `show_name: true | false`, `show_state: true | false`, `state_color: true | false`, `title`
- `grid` — `cards`, `columns` (whole numbers from 1 to 2,147,483,647), `square`, `title`
- `heading` — `badges`, `entities`, `heading`, `heading_style: title | subtitle`, `icon`, `tap_action`
- `heat-devices-detail-graph` — `collection_key`, `expand_legend: true | false`, `max_devices`, `resource: electricity | gas | water | heat`, `title`
- `heat-devices-graph` — `collection_key`, `expand_legend: true | false`, `hide_compound_stats: true | false`, `max_devices`, `modes`, `resource: electricity | gas | water | heat`, `title`
- `heat-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `history-graph` — `entities`, `expand_legend: true | false`, `fit_y_data: true | false`, `hours_to_show`, `label_position: side | below`, `logarithmic_scale: false`, `max_y_axis`, `min_y_axis`, `show_names: true | false`, `split_device_classes: false | true`, `title`
- `home-summary` — `alert_entities`, `double_tap_action`, `hidden_entities`, `hide_empty: true | false | "true" | "" | 0`, `hold_action`, `summary: alerts | light | climate | security | media_players | maintenance | energy | persons`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `horizontal-stack` — `cards`, `title`
- `humidifier` — `entity`, `features`, `name`, `show_current_as_primary: true | false`
- `iframe` — `allow`, `allow_open_top_navigation: true | false`, `aspect_ratio`, `disable_sandbox: true | false`, `hide_background: true | false | "true" | "" | 0`, `title`, `url`
- `light` — `double_tap_action`, `entity`, `hold_action`, `icon`, `name`, `tap_action`
- `logbook` — `entities`, `hours_to_show`, `name_detail: auto | none | entity | device | area`, `state_filter`, `target`, `title`
- `markdown` — `card_size`, `content`, `double_tap_action`, `entity_id`, `entity_ids`, `hold_action`, `show_empty: true`, `tap_action`, `text_only: true | false`, `title`
- `media-control` — `entity`, `name`
- `picture` — `alt_text`, `double_tap_action`, `hold_action`, `image`, `image_entity`, `tap_action`
- `picture-elements` — `aspect_ratio`, `elements`, `image`, `title`
- `picture-entity` when `camera_view: auto | live` — `aspect_ratio`, `camera_image`, `double_tap_action`, `entity`, `fit_mode: cover | contain | fill`, `hold_action`, `image`, `name`, `show_entity_picture: false`, `show_name: true | false | "true" | "" | 0`, `show_state: true | false | "true" | "" | 0`, `state_filter`, `state_image`, `tap_action`
- `picture-glance` when `camera_view: auto | live` — `aspect_ratio`, `camera_image`, `double_tap_action`, `entities`, `entity`, `fit_mode: cover | contain | fill`, `force_dialog: true | false | "true" | "" | 0`, `hold_action`, `image`, `show_state: true | false`, `state_filter`, `state_image`, `tap_action`, `title`
- `plant-status` — `entity`, `name`
- `power-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `power-sources-graph` — `collection_key`, `combine_sources: true | false`, `expand_legend: true | false`, `show_legend: true | false`, `title`
- `repairs` — `double_tap_action`, `hide_empty: true | false | "true" | "" | 0`, `hold_action`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `sensor` — `detail: 1 | 2`, `double_tap_action`, `entity`, `graph`, `hold_action`, `hours_to_show`, `icon`, `limits`, `name`, `state_color: false`, `tap_action`, `unit`
- `shopping-list` — `display_order: none | alpha_asc | alpha_desc | duedate_asc | duedate_desc`, `entity`, `hide_completed: true | false`, `hide_create: true | false`, `hide_section_headers: false`, `item_tap_action: edit | toggle`, `title`
- `shortcut` — `color`, `description`, `double_tap_action`, `hold_action`, `icon`, `label`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `starting` — no additional keys
- `statistic` — `collection_key`, `energy_date_selection: true | false`, `entity`, `icon`, `name`, `period`, `stat_type: change | max | mean | min`, `unit`
- `statistics-graph` — `chart_type: line | bar`, `collection_key`, `days_to_show`, `energy_date_selection: true | false`, `entities`, `expand_legend: true | false`, `fit_y_data: true | false`, `hide_legend: true | false`, `logarithmic_scale: false`, `max_y_axis`, `min_y_axis`, `period: 5minute | hour | day | week | month | auto | ""`, `stat_types`, `title`, `unit`
- `thermostat` — `entity`, `features`, `name`, `show_current_as_primary: true | false`
- `tile` — `color`, `double_tap_action`, `entity`, `features`, `features_position: bottom | inline`, `hide_state: true | false`, `hold_action`, `icon`, `icon_double_tap_action`, `icon_hold_action`, `icon_tap_action`, `name`, `primary`, `secondary`, `show_entity_picture: true | false`, `state_content`, `tap_action`, `time_format`, `vertical: true | false`
- `timer-list` — `entity`, `hide_create: true | false`, `title`
- `todo-list` — `display_order: none | alpha_asc | alpha_desc | duedate_asc | duedate_desc`, `entity`, `hide_completed: true | false`, `hide_create: true | false`, `hide_section_headers: false`, `item_tap_action: edit | toggle`, `title`
- `toggle-group` — `color`, `entities`, `title`, `vertical: true | false | "true" | "" | 0`
- `updates` — `double_tap_action`, `hide_empty: true | false | "true" | "" | 0`, `hold_action`, `tap_action`, `vertical: true | false | "true" | "" | 0`
- `vertical-stack` — `cards`, `title`
- `water-devices-detail-graph` — `collection_key`, `expand_legend: true | false`, `max_devices`, `resource: electricity | gas | water | heat`, `title`
- `water-devices-graph` — `collection_key`, `expand_legend: true | false`, `hide_compound_stats: true | false`, `max_devices`, `modes`, `resource: electricity | gas | water | heat`, `title`
- `water-flow-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `water-sankey` — `collection_key`, `combine_sources: true | false`, `group_by_area: true | false`, `group_by_floor: true | false`, `layout: auto | vertical | horizontal`, `max_devices`, `resource: gas | water | heat`, `show_untracked: true | false`, `show_values: true | false`, `title`
- `weather-forecast` when `show_forecast: false` — `double_tap_action`, `entity`, `forecast_slots`, `forecast_type`, `hold_action`, `name`, `round_temperature: true | false`, `secondary_info_attribute`, `show_current`, `tap_action`
- `weather-forecast` when `show_forecast: true` — `double_tap_action`, `entity`, `forecast_slots`, `forecast_type: daily | hourly | twice_daily | legacy | ""`, `hold_action`, `name`, `round_temperature: true | false`, `secondary_info_attribute`, `show_current: true | false`, `tap_action`

## Why a configuration can fall back

Each path points to a rule in `native-options.json`. Look up shared rules under `defs`. A `gap` always falls back. A `why` explains what happens when a value fails its rule.

| Rule | Reason |
| --- | --- |
| `defs.serviceName.why` | a service as `domain.name` |
| `defs.miniMediaShortcuts.list.why` | a shortcut needs its `type` and `id`, a script or service as `domain.name` |
| `defs.miniMediaShortcuts.list.anyOf[0].keys.cover.why` | the card writes it into `url(…)` without quotes: a path or an http address without spaces, quotes or parentheses |
| `defs.miniMediaShortcuts.list.anyOf[1].keys.cover.why` | the card writes it into `url(…)` without quotes: a path or an http address without spaces, quotes or parentheses |
| `defs.navigationPath.why` | Vitro navigates within HA. A URL with an authority or scheme needs the frontend, and so does a relative path with // in it (it can resolve to one), a fragment after a relative path or a query its page acts on (Assist, More Info, the editor) |
| `defs.configString.why` | HA reads it only when it's truthy, so a number or a boolean isn't read as Vitro would read it |
| `defs.energyKey.why` | HA shows an error for an energy collection key that doesn't start with energy_ |
| `defs.action.cases.fire-dom-event.keys.home_panel.keys.type.why` | a `fire-dom-event` goes to whatever listens on HA's page (browser_mod's popups; on the Home panel, its `home_panel` events), and Vitro has no page to fire it at yet: only the Home panel's `add_integration` and `assign_area` are drawn, their taps handing off to HA's integrations page and to its device dialog |
| `defs.action.cases.fire-dom-event.keys.home_panel.why` | a `fire-dom-event` goes to whatever listens on HA's page (browser_mod's popups; on the Home panel, its `home_panel` events), and Vitro has no page to fire it at yet: only the Home panel's `add_integration` and `assign_area` are drawn, their taps handing off to HA's integrations page and to its device dialog |
| `defs.action.cases.fire-dom-event.why` | a `fire-dom-event` goes to whatever listens on HA's page (browser_mod's popups; on the Home panel, its `home_panel` events), and Vitro has no page to fire it at yet: only the Home panel's `add_integration` and `assign_area` are drawn, their taps handing off to HA's integrations page and to its device dialog |
| `defs.namePart.why` | a name part HA's name picker doesn't write |
| `defs.entitylessAction.why` | a card without an entity has nothing to toggle or show More-Info for |
| `defs.miniGraphAction.why` | mini-graph-card runs only more-info, navigate, url and call-service (handleClick.js) |
| `defs.confirmation.anyOf[2].keys.exemptions.why` | the dialog's words are text, and an exemption names a user by its ID |
| `defs.confirmation.anyOf[2].why` | the dialog's words are text, and an exemption names a user by its ID |
| `defs.confirmationText.why` | the dialog's words are text, and an exemption names a user by its ID |
| `defs.mediaQuery.why` | Vitro reads width and height (in px, em or rem, or as ranges), orientation, hover and prefers-color-scheme in a media query |
| `defs.conditionEntityText.why` | an entity named by its registry ID is one only Home Assistant can look up |
| `defs.condition.cases.time.keys.after.why` | a time from an entity isn't read |
| `defs.condition.cases.time.keys.before.why` | a time from an entity isn't read |
| `defs.icon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `defs.timeFormat.why` | a timestamp format Home Assistant doesn't have |
| `defs.rowTimeFormat.why` | a timestamp format Home Assistant doesn't have |
| `defs.rowCardMod.why` | a row's card_mod Vitro doesn't draw |
| `defs.rowConfig.why` | a row type Vitro doesn't draw as HA does (another domain's *-entity type or another custom row) |
| `defs.sliderRow.keys.entity.why` | slider-entity-row takes no other domain |
| `defs.sliderRow.keys.attribute.why` | an attribute slider-entity-row doesn't slide |
| `defs.multiText.why` | a template |
| `defs.multiFormat.why` | a format multiple-entity-row doesn't have |
| `defs.multiStyles.why` | one of multiple-entity-row's `styles` Vitro doesn't draw |
| `defs.multiSwitchTap.why` | a switch that asks before it switches |
| `defs.multiValue.cases.false.keys.name.why` | a name that is a template or picked from its parts |
| `defs.multiValue.cases.false.keys.state_color.why` | a map of colors |
| `defs.multiValue.cases.true.keys.name.why` | a name that is a template or picked from its parts |
| `defs.multiValue.cases.true.keys.state_color.why` | a map of colors |
| `defs.multiRow.cases.true.keys.state_color.why` | a map of colors |
| `defs.multiRow.cases.true.keys.entities.why` | the card throws on entities that aren't a list |
| `defs.multiRowPlain.keys.name.why` | a name that is a template or picked from its parts |
| `defs.multiRowPlain.keys.state_color.why` | a map of colors |
| `defs.multiRowPlain.keys.entities.why` | the card throws on entities that aren't a list |
| `defs.multiInfo.anyOf[1].keys.name.why` | a name that is a template or picked from its parts |
| `defs.multiInfo.why` | a second line that is a template |
| `defs.entitiesHeaderFooter.why` | Vitro draws HA's buttons, graph and picture header and footer (#861), and no other type |
| `defs.entitiesHeaderFooter.cases.buttons.keys.entities.why` | HA's processConfigEntities throws on entities that aren't a list |
| `defs.buttonsHeaderEntry.anyOf[0].why` | HA's processConfigEntities throws on an invalid entity id |
| `defs.buttonsHeaderEntry.anyOf[1].keys.entity.why` | HA's processConfigEntities throws on an invalid entity id |
| `defs.badgeColor.why` | a row's or glance entity's icon takes HA palette names and their color variables, hex and comma rgb()/hsl(), state, none and the empty default |
| `defs.glanceEntityMod.why` | only a style for `ha-card`, which an entry of a glance doesn't have, so it does nothing |
| `defs.buttonColor.why` | HA's computeCssColor: a theme color name, CSS named color, hex, rgb()/hsl()/hwb(), HA color var(), none, or empty |
| `defs.buttonIconHeight.why` | Vitro reads icon_height in px, em, rem, % and 0 |
| `defs.buttonCard.why` | show_state takes true or false |
| `defs.buttonCard.cases.false.keys.icon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `defs.buttonCard.cases.true.keys.icon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `defs.stateContent.why` | an empty state_content entry |
| `defs.humidifierFeature.why` | a card feature Vitro doesn't draw as HA does |
| `defs.humidifierFeature.cases.humidifier-modes.keys.modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.why` | a card feature Vitro doesn't draw as HA does |
| `defs.thermostatFeature.cases.climate-hvac-modes.keys.hvac_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.cases.climate-fan-modes.keys.fan_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.cases.climate-preset-modes.keys.preset_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.cases.climate-swing-modes.keys.swing_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.cases.climate-swing-horizontal-modes.keys.swing_horizontal_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.thermostatFeature.cases.water-heater-operation-modes.keys.operation_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.why` | a tile feature Vitro doesn't draw as HA does |
| `defs.tileFeature.cases.fan-preset-modes.keys.preset_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.select-options.keys.options.why` | HA's filterModes throws on options that aren't a list |
| `defs.tileFeature.cases.climate-hvac-modes.keys.hvac_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.climate-fan-modes.keys.fan_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.climate-preset-modes.keys.preset_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.climate-swing-modes.keys.swing_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.climate-swing-horizontal-modes.keys.swing_horizontal_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.humidifier-modes.keys.modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.water-heater-operation-modes.keys.operation_modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.light-effect.keys.effects.why` | HA's filterModes throws on effects that aren't a list |
| `defs.tileFeature.cases.alarm-modes.keys.modes.why` | HA's filterModes throws on modes that aren't a list |
| `defs.tileFeature.cases.lawn-mower-commands.keys.commands.why` | HA looks each command up and cannot draw one it doesn't know |
| `defs.tileFeature.cases.area-controls.keys.controls.why` | HA maps the controls array and cannot map a single string or object |
| `defs.tileFeature.cases.bar-gauge.keys.segments.why` | HA filters its segments as a list and cannot filter anything else |
| `defs.tileFeature.cases.counter-actions.keys.actions.why` | HA filters its actions as a list and cannot filter anything else |
| `defs.tileFeature.cases.media-player-source.keys.sources.why` | HA's filterModes throws on sources that aren't a list |
| `defs.tileFeature.cases.media-player-sound-mode.keys.sound_modes.why` | HA's filterModes throws on sound_modes that aren't a list |
| `defs.tileFeature.cases.media-player-playback.keys.controls.why` | HA filters controls as a list and throws on anything else |
| `defs.tileFeature.cases.timer-actions.keys.actions.why` | HA filters its actions as a list and cannot filter anything else |
| `defs.tileFeature.cases.vacuum-fan-speed.keys.fan_speeds.why` | HA's filterModes throws on fan_speeds that aren't a list |
| `defs.tileFeature.cases.vacuum-commands.keys.commands.why` | HA filters commands as a list and throws on anything else |
| `defs.filterCondition.why` | only state, numeric_state and logical conditions are drawn in entity-filter |
| `defs.stateFilter.anyOf[1].why` | only HA's evaluateStateFilter operators are drawn |
| `defs.filterCard.why` | entity-filter passes an entities list to its inner card, which Vitro draws only for cards that take entities |
| `defs.headingBadge.why` | a heading badge type Vitro doesn't draw |
| `defs.hexColor.why` | HA's theme2hex: hex, theme color name, CSS named color, or comma integer rgb()/rgba() |
| `defs.cssHexColor.why` | HA's gauge segment color: theme color name, CSS named color, hex, rgb()/hsl()/hwb(), or HA color var() |
| `defs.graphHeaderFooter.keys.entity.why` | HA shows an error for another domain or an invalid entity id |
| `defs.bool.why` | Vitro reads a YAML boolean; HA treats any non-empty string (even "false") as true |
| `defs.cssNamedOpaque.why` | CSS Color 4 named colors |
| `defs.cssColorFunction.why` | Vitro parses CSS colors in hex, comma or space rgb()/hsl(), and hwb() |
| `defs.cssColorMix.why` | Vitro mixes two plain colors in srgb, srgb-linear, oklab, oklch, hsl or hwb |
| `defs.haColorVar.why` | Home Assistant theme and state color variables |
| `defs.cssColor.why` | HA's computeCssColor: a theme color name, CSS named color, hex, rgb()/hsl()/hwb(), color-mix(), or HA color var() |
| `defs.imageUrl.dataImage.otherwise.why` | only URLs resolved by ImageBody.resolve (paths, http(s), protocol-relative //host, leading whitespace) are drawn here; media-source:// images require a card or view with HA's media resolver, and unsupported data: URIs stay on HA's frontend. An SVG by URL is native: AndroidSVG draws it, and one that uses what AndroidSVG doesn't draw as a browser does sends its view to HA's frontend once it has loaded (#1804, #3353) |
| `defs.imageUrl.why` | Vitro draws a data: image that is a png, jpeg, gif or webp up to 2 MB, or an SVG made only of what its SVG renderer draws exactly |
| `defs.mediaImageUrl.why` | Vitro draws URLs, supported data: images, and media-source:// images (string or { media_content_id } object) |
| `defs.aspectRatioText.why` | a ratio HA's parseAspectRatio and Vitro read alike: 16:9, 16x9, 1.78, 50% |
| `defs.aspectRatio.why` | a ratio HA's parseAspectRatio and Vitro read alike: 16:9, 16x9, 1.78, 50% |
| `defs.elementPosition.why` | Vitro places an element by a left/right/top/bottom in %, px, or 0 only, up to six digits before the point |
| `defs.cssPx.why` | Vitro reads a length in px only, up to six digits before the point |
| `defs.elementSize.why` | Vitro sizes a picture-elements element by non-negative px, %, or auto only |
| `defs.cssFilter.why` | Vitro draws grayscale, saturate, sepia, brightness, contrast, invert, opacity and hue-rotate CSS filters only |
| `defs.safeCssFilter.why` | live camera video uses one color matrix without per-step clamping, so Vitro claims only non-clipping filters on camera_view: live |
| `defs.elementTransform.why` | Vitro draws none and non-shearing 2D translate/rotate/scale transforms (px/% lengths, deg/rad/turn/grad angles) only |
| `defs.cssColorLiteral.why` | Vitro parses a CSS color in hex, named color, transparent, comma or space rgb()/hsl(), hwb(), or color-mix() |
| `defs.elementLayer.why` | Vitro draws a z-index of 0 or more: a negative one is behind the card in Home Assistant |
| `defs.elementFilter.why` | Vitro draws an element's opacity() filter only |
| `defs.elementFontSize.why` | Vitro reads an element's font size in px or % only |
| `defs.elementFontFamily.why` | Vitro resolves CSS font-family lists through VitroFonts (bundled Inter, Android system/generic families, dashboard @font-face web fonts, and HA's fallback for unknown names); var() and CSS-wide keywords other than inherit stay on HA's page |
| `defs.elementFontStyle.why` | Vitro draws CSS font-style normal, italic, oblique (without an angle), and inherit only |
| `defs.elementBackgroundColor.why` | Vitro reads a plain CSS color literal or currentcolor for background (images, gradients, and shorthands stay on HA's page) |
| `defs.elementFontSmoothing.why` | Vitro accepts non-standard CSS font-smoothing values that Android GeckoView ignores |
| `defs.elementWebkitFontSmoothing.why` | Vitro accepts -webkit-font-smoothing values that are macOS-only no-ops in Android GeckoView |
| `defs.elementMozFontSmoothing.why` | Vitro accepts -moz-osx-font-smoothing values that are macOS-only no-ops in Android GeckoView |
| `defs.elementTextRendering.why` | Vitro accepts text-rendering auto, optimizeLegibility, and geometricPrecision (verified identical in Android 10 GeckoView); optimizeSpeed stays on HA's page |
| `defs.elementImageRendering.why` | Vitro draws CSS image-rendering auto, smooth, crisp-edges, and pixelated only |
| `defs.elementTextShadow.why` | Vitro draws one text-shadow: two offsets, a blur and a color |
| `defs.elementStyle.why` | Vitro reads only the element's left, right, top, bottom, width, height, opacity, layer, font-family, font-style, plain-color background and 2D transform |
| `defs.stateIconStyle.why` | Vitro reads only a state icon's left, right, top, bottom, width, height, opacity, --mdc-icon-size, plain-color background, transform and (ignored) color/font-family |
| `defs.iconElementStyle.why` | Vitro reads only an icon's left, right, top, bottom, width, height, opacity, --mdc-icon-size, color, plain-color background and 2D transform |
| `defs.elementBorderWidthSide.why` | Vitro reads border widths in px, 0, or thin/medium/thick only |
| `defs.elementBorderWidth.why` | Vitro reads 1 to 4 border widths in px, 0, or thin/medium/thick only |
| `defs.elementBorderStyleSide.why` | Vitro draws solid, none, or hidden borders only |
| `defs.elementBorderStyle.why` | Vitro draws solid, none, or hidden borders only |
| `defs.elementBorderColor.why` | Vitro reads a CSS color literal or currentcolor for border-color |
| `defs.elementBorder.why` | Vitro draws solid, none, or hidden borders in px, 0, or thin/medium/thick only |
| `defs.elementBorderRadius.why` | Vitro reads 1 to 4 border-radius lengths in px, %, or 0 (no elliptical / radii) |
| `defs.elementBoxShadow.why` | Vitro draws outer CSS box-shadow layers in px or 0 only (no inset) |
| `defs.elementPaddingSide.why` | Vitro reads image padding in non-negative px, %, or 0 only |
| `defs.elementPaddingBox.why` | Vitro reads 1 to 4 image padding values in non-negative px, %, or 0 only |
| `defs.imageElementStyle.why` | Vitro reads only an image element's left, right, top, bottom, width, height, padding, plain-color background, image-rendering, opacity, layer and 2D transform |
| `defs.stateLabelStyle.why` | Vitro reads only a state label's position, size, opacity, layer, 2D transform, text styles, plain-color background, solid borders, border-radius, outer box-shadow, text-align, display (block/inline/none) and overflow (visible/hidden/clip) |
| `defs.serviceButton.why` | HA's service button needs an action or a service |
| `defs.serviceButtonAction.why` | HA's service button shows an error for an action without a domain and an action name |
| `defs.buttonElementStyle.anyOf[0].keys.width.why` | Vitro draws a button-card on a picture only when its `style` sets its width (`width`, or both `left` and `right`), and reads only its place, size, opacity, layer, pointer-events and 2D transform there |
| `defs.buttonElementStyle.anyOf[0].why` | Vitro draws a button-card on a picture only when its `style` sets its width (`width`, or both `left` and `right`), and reads only its place, size, opacity, layer, pointer-events and 2D transform there |
| `defs.buttonElementStyle.anyOf[1].why` | Vitro draws a button-card on a picture only when its `style` sets its width (`width`, or both `left` and `right`), and reads only its place, size, opacity, layer, pointer-events and 2D transform there |
| `defs.pictureElement.cases.custom:button-card.why` | Vitro draws a button-card on a picture only when its `style` sets its width (`width`, or both `left` and `right`), and reads only its place, size, opacity, layer, pointer-events and 2D transform there |
| `defs.pictureElement.cases.icon.keys.icon.why` | Home Assistant refuses an icon element without an icon |
| `defs.pictureElement.cases.conditional.keys.conditions.why` | HA's conditional element throws on conditions that aren't a list |
| `defs.pictureElement.cases.conditional.keys.elements.why` | HA's conditional element throws on elements that aren't a list |
| `defs.stateEntity.why` | a domain whose state HA may show differently |
| `defs.badgeStateFilter.list.anyOf[1].why` | only HA's evaluateStateFilter operators are drawn, and a regex only in the card |
| `defs.bubbleText.why` | Bubble handles JavaScript in the web card |
| `defs.bubbleName.why` | Bubble handles JavaScript and HTML names in the web card |
| `defs.bubbleIcon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `defs.bubbleColumns.why` | Bubble uses one to four columns, each three sections grid columns wide |
| `defs.bubbleSeparatorRows.anyOf[0].why` | a row size Vitro doesn't lay out |
| `defs.bubbleRows.anyOf[0].why` | a row size Vitro doesn't lay out |
| `defs.bubbleEntity.why` | a kind of entity Vitro hasn't checked on a Bubble Card |
| `defs.bubbleAttribute.why` | Bubble resolves a nested attribute path with dots, numeric indices or quoted keys without spaces |
| `defs.bubblePopUpLength.why` | Vitro reads px, vh and vw here |
| `defs.bubblePlainSubButton.keys.entity.why` | a kind of entity Vitro hasn't checked on a Bubble Card |
| `defs.bubblePlainSubButton.keys.width.why` | Vitro reads a sub-button's width as a number |
| `defs.bubbleSubAttribute.why` | Bubble resolves a nested attribute path with dots, numeric indices or quoted keys without spaces, and handles a sub-button's `fan_modes` attribute in the web card |
| `defs.bubbleStateContent.why` | Bubble handles unsupported attribute paths and JavaScript templates in the web card |
| `defs.bubbleSubCondition.why` | a visibility condition Vitro doesn't check on a Bubble Card sub-button |
| `defs.bubbleSliderSubButton.keys.width.why` | Vitro reads a sub-button's width as a number |
| `defs.bubbleSliderSubButton.keys.min_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSliderSubButton.keys.max_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSliderSubButton.keys.hue_force_saturation_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSubButton.why` | Vitro draws plain sub-buttons, supported menus and sliders |
| `defs.bubbleSubMenu.gap` | a sub-button's menu of a list this kind of entity doesn't have |
| `defs.bubbleShortStack.gap` | a sub-button with its icon over or under its text in the layout `large-2-rows`, where it's too short for both |
| `defs.bubblePopUpSlider.keys.min_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubblePopUpSlider.keys.max_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubblePopUpSlider.keys.min_volume.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubblePopUpSlider.keys.max_volume.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubblePopUpSlider.keys.hue_force_saturation_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubblePaint.why` | a color Vitro doesn't read in a Bubble Card's styles |
| `defs.bubblePx.why` | Vitro reads these lengths in px, under 100 |
| `defs.bubbleIconPx.why` | Vitro reads an icon's size in px, up to 38: a larger one makes its circle larger |
| `defs.bubbleOpacity.why` | Vitro reads an opacity from 0 to 1 |
| `defs.bubbleStyles.why` | Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles |
| `defs.bubblePopUpStyles.why` | Vitro draws a fixed list of selectors, properties and values in a Bubble Card's styles |
| `defs.bubbleBackground.why` | Vitro draws a plain color as a background in a Bubble Card's styles |
| `defs.bubbleBorder.why` | Vitro draws a solid border in px |
| `defs.bubbleSlider.keys.min_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSlider.keys.max_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSlider.keys.min_volume.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSlider.keys.max_volume.why` | Vitro reads a slider's numbers as numbers |
| `defs.bubbleSlider.keys.hue_force_saturation_value.why` | Vitro reads a slider's numbers as numbers |
| `defs.mushroomRgbColor.why` | Mushroom's computeRgbColor: its color names, #hex, or an R, G, B triplet |
| `defs.mushroomCssColor.why` | the template card (Mushroom 5) uses HA's computeCssColor: a theme color name, R, G, B triplet, or CSS color |
| `defs.mushroomChipInner.why` | a chip type Vitro doesn't draw as Mushroom does (a chip without `type` is an error in Mushroom) |
| `defs.mushroomChipInner.cases.back.why` | back-chip.ts binds its own tap and reads no action from the config |
| `defs.mushroomChipInner.cases.quickbar.why` | quickbar-chip.ts reads only icon and mode, ignores colors and actions, and sends no usable shortcut for an unknown mode |
| `defs.mushroomChipInner.cases.menu.why` | menu-chip.ts binds its own tap and reads no action from the config |
| `defs.mushroomChipCardMod.keys.style.why` | a chip's card_mod draws natively when it only sets `--chip-*` variables on `ha-card` or `:host`: card-mod applies it to the chip's `ha-card`, where Mushroom reads them (`--chip-spacing` and `--mush-chip-*` do nothing there, in HA and in Vitro) |
| `defs.autoEntitiesIncludeEntry.why` | a pass-through row in filter.include Vitro doesn't draw natively |
| `defs.mcgName.anyOf[0].why` | modern-circular-gauge runs a [[[ ]]] name as JavaScript |
| `defs.barCardColor.why` | bar-card sets `--bar-color` to the value as it is: Vitro reads hex, comma or space rgb()/hsl(), hwb(), color-mix(), CSS names and a var() of the theme |
| `defs.barCardHeight.why` | a bar's height as a number or in px |
| `defs.barCardEntity.anyOf[1].keys.severity.why` | bar-card calls severity.forEach: a single range isn't a list |
| `defs.modCardChild.keys.visibility.gap` | mod-card builds its card without hui-card, so HA shows it whatever its visibility says |
| `defs.vsicCard.anyOf[1].keys.visibility.gap` | vertical-stack-in-card builds its cards without hui-card, so HA shows them whatever their visibility says |
| `defs.vsicRowCard.anyOf[0].keys.grid_options.keys.columns.why` | vertical-stack-in-card weighs a card's width by a number of columns |
| `defs.vsicRowCard.anyOf[1].keys.visibility.gap` | vertical-stack-in-card builds its cards without hui-card, so HA shows them whatever their visibility says |
| `defs.vsicRowCard.anyOf[1].keys.grid_options.keys.columns.why` | vertical-stack-in-card weighs a card's width by a number of columns |
| `defs.vsicCardType.why` | vertical-stack-in-card builds and styles this card type in a way Vitro doesn't draw yet |
| `defs.stackInCardKeep.why` | stack-in-card reads each flag of keep as true or false |
| `defs.cssBox.anyOf[0].why` | Vitro reads CSS padding shorthands in px, em, rem, % and 0 |
| `defs.cssMarginBox.anyOf[0].why` | Vitro reads CSS margin shorthands in px, em, rem, % and 0 (including negative lengths) |
| `defs.layoutCardShow.anyOf[1].keys.mediaquery.why` | a screen query of min-width and max-width in px |
| `defs.gridLines.anyOf[0].why` | a line, a span, or one to another, without a line's name |
| `defs.gridLine.anyOf[0].why` | a line or a span, without a line's name |
| `defs.gridArea.anyOf[0].why` | an area's name, or up to four lines or spans without a line's name |
| `defs.gridArea.anyOf[1].why` | an area's name, or up to four lines or spans without a line's name |
| `defs.gridPlaceSelf.why` | stretch, start, center or end, down and across |
| `defs.layoutCardAreas.why` | quoted rows of area names and `.` cells, or `none` |
| `defs.layoutCardRowTracks.why` | row tracks Vitro lays out as CSS grid does: auto, px, em, 0, 0fr, fit-content(100%) and repeat() |
| `defs.layoutCardTracks.why` | tracks Vitro lays out as CSS grid does: fr, px, %, em, 0, auto, minmax() and repeat() |
| `defs.layoutCardGap.anyOf[0].why` | one px or em value, or two (the rows' gap, then the columns') |
| `defs.layoutCardGapOne.anyOf[0].why` | one px or em value |
| `defs.layoutCardQuery.why` | a width or a height in whole px and the orientation, written as the browser writes a media query |
| `defs.layoutCardAutoCard.gap` | an `auto` column with a card whose width Vitro doesn't measure |
| `defs.layoutCardGapValue.gap` | a variable whose value Vitro doesn't read as a length |
| `defs.layoutCardOutsideCard.gap` | a column past the template, as wide as its cards, with a card whose width Vitro doesn't measure |
| `defs.layoutCardPlacedCard.gap` | a place that leaves the card as wide as its content, with a card whose width Vitro doesn't measure |
| `defs.layoutCardUnknownAreaCard.gap` | an unknown `grid-area` with a card whose width Vitro doesn't measure |
| `defs.gridOptionGap.gap` | a grid option Vitro doesn't draw |
| `defs.layoutCardGrid.keys.height.gap` | a grid of a set height, which stretches its rows and scrolls |
| `defs.columnCount.why` | the column count must be a positive whole number |
| `defs.layoutCardColumns.keys.max_cols.why` | a whole number of columns (0 is layout-card's default: 4, or 3 with the sidebar open) |
| `defs.layoutCardColumns.keys.min_height.why` | a whole number of card-size units (0 is layout-card's default, 5) |
| `cards.tile.keys.entity.why` | not compared with HA's tile of this domain yet |
| `cards.sensor.keys.entity.why` | HA shows an error for another domain |
| `cards.thermostat.keys.entity.why` | HA shows an error for another domain |
| `cards.humidifier.keys.entity.why` | HA shows an error for another domain |
| `cards.weather-forecast.cases.true.keys.forecast_type.why` | only HA's forecast types (daily, hourly, twice_daily, legacy, or omitted) are drawn |
| `cards.light.keys.entity.why` | HA shows an error for another domain |
| `cards.alarm-panel.keys.entity.why` | HA shows an error for another domain |
| `cards.media-control.keys.entity.why` | HA shows an error for another domain |
| `cards.clock.cases.digital.keys.time_zone.why` | HA passes the zone to Intl as it is (no local/server) |
| `cards.clock.cases.analog.keys.time_zone.why` | HA passes the zone to Intl as it is (no local/server) |
| `cards.calendar.keys.entities.list.why` | a calendar, by its id or as `entity` |
| `cards.logbook.keys.target.why` | a target Vitro doesn't resolve to entities as Home Assistant does |
| `cards.area.keys.features.list.cases.area-controls.keys.controls.why` | HA maps the controls array and cannot map a single string or object |
| `cards.empty-state.keys.icon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `cards.empty-state.keys.icon_color.why` | HA's computeCssColor: a theme color name or its color variable, hex, comma rgb()/hsl(), or empty for --secondary-text-color |
| `cards.empty-state.keys.buttons.list.keys.icon.why` | an icon is a set and a name, such as `mdi:lamp` |
| `cards.home-summary.keys.hidden_entities.why` | HA makes a set of it |
| `cards.iframe.keys.url.why` | a Home Assistant page needs HA's origin (X-Frame-Options: SAMEORIGIN) |
| `cards.grid.keys.columns.why` | the grid's repeat count must be a positive integer |
| `cards.custom:mushroom-template-card.keys.fill_container.why` | Mushroom 5 drops it (migrateTemplateCardConfig); Vitro ignores it |
| `cards.custom:mushroom-vacuum-card.keys.commands.why` | vacuum-commands-control.ts draws its own list of commands, in its own order |
| `cards.custom:bubble-card.why` | a Bubble Card type Vitro doesn't draw as Bubble Card 3.4.3 does |
| `cards.custom:bubble-card.cases.button.why` | Vitro draws Bubble's switch, slider, state and name buttons |
| `cards.custom:bubble-card.cases.sub-buttons.keys.footer_mode.why` | a fixed Bubble Card footer needs the whole dashboard |
| `cards.custom:bubble-card.cases.media-player.keys.min_volume.why` | Vitro reads a slider's numbers as numbers |
| `cards.custom:bubble-card.cases.media-player.keys.max_volume.why` | Vitro reads a slider's numbers as numbers |
| `cards.custom:bubble-card.cases.pop-up.why` | Vitro draws Bubble's switch, slider, state and name pop-up headers |
| `cards.custom:mini-graph-card.keys.group_by.why` | Vitro groups by interval, date or hour |
| `cards.custom:mini-graph-card.keys.show.keys.graph.why` | Vitro draws a line or bars; `false` leaves the graph out |
| `cards.custom:clock-weather-card.keys.time_zone.why` | an IANA time zone |
| `cards.custom:clock-weather-card.keys.locale.why` | a BCP 47 language tag |
| `cards.custom:modern-circular-gauge.keys.min.why` | a number or a template, not JavaScript |
| `cards.custom:modern-circular-gauge.keys.max.why` | a number or a template, not JavaScript |
| `cards.custom:bar-card.keys.severity.why` | bar-card calls severity.forEach: a single range isn't a list |
| `cards.custom:bar-card.keys.entities.why` | bar-card loops over entities: a single entity there isn't a list |
| `cards.custom:bar-card.keys.columns.why` | a whole number of bars per row |
| `cards.custom:mini-media-player.keys.background.why` | the card writes it into `url(…)` without quotes: a path or an http address without spaces, quotes or parentheses |
| `cards.custom:mini-media-player.keys.speaker_group.why` | speakers to group on sonos, media_player or heos, or only the group's size |
| `cards.custom:mini-media-player.keys.tts.why` | a text field for one of the card's platforms, with a service it can send to |
| `cards.custom:mini-media-player.keys.scale.why` | mini-media-player's `scale` must be a positive number |
| `cards.custom:mini-media-player.keys.tap_action.why` | the card runs its own tap actions (src/utils/handleClick.js) |
| `cards.custom:vertical-stack-in-card.why` | vertical-stack-in-card stacks its cards horizontally only for `horizontal: true` |
| `cards.custom:vertical-stack-in-card.cases.true.keys.title.gap` | a title over a horizontal vertical-stack-in-card spills its row past the card in HA |
| `cards.custom:mod-card.keys.report_size.why` | mod-card returns report_size from getCardSize as a number |
| `cards.custom:layout-card.why` | a layout Vitro doesn't draw |
| `view.keys.background.anyOf[1].why` | only url() layers and linear/radial gradients with standard position, size, repeat, attachment and a trailing color are drawn natively (var(), conic-gradient(), and repeating gradients stay on HA's frontend) |
| `view.keys.background.anyOf[2].keys.size.why` | Vitro sizes a view background with auto, cover, contain or px/% lengths |
| `view.keys.background.anyOf[2].keys.alignment.why` | Vitro aligns a view background with HA's 9 grid positions |
| `view.keys.background.why` | only a single-layer view background (color, gradient, single url() shorthand, or HA's background object) is drawn natively |
| `view.keys.visible.why` | only the tab bar reads it; the view is drawn the same |
| `view.keys.show_icon_and_title.why` | only the tab bar reads it; the view is drawn the same |

<!-- END native-options reasons -->
