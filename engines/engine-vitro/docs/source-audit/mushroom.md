# Mushroom cards: source audit

Mushroom 5.3.0 (`piitaya/lovelace-mushroom`, the release `tools/vitro-parity/cards.json` pins), read card by card.
Vitro draws the template card and the entity, person, and control-less light, fan and cover cards with the tile's parts
(`TileCardView` in `cards/TileCard.kt`), the cards with a row of controls on `MushroomShellCardView`
(`cards/MushroomShellCard.kt`), and the chips in `MushroomChipsCardView`.

This first pass covers what every Mushroom card shares (`utils/base-card.ts`), the template card in full, the entity
card, and the arms behind the open parity bugs of the other cards. The light, fan, cover, climate, media player, lock,
alarm, vacuum, humidifier, number, title and chips cards each need a full table of their own (the select card has
[its own](#select-card-and-the-template-cards-routed-arms-cardsselect-card-utilsappearancets-utilsinfots)). They're listed
under [Not audited yet](#not-audited-yet) with what's already known.

How to read the tables: see [the index](README.md#how-to-read-a-table). Before: `exp/vitro` at 6911a7004. After: this
branch.

## Sources

| File (Mushroom `src/`) | What it holds |
|---|---|
| `utils/base-card.ts` | `setConfig` defaults, `getCardSize`, `getGridOptions`, `renderNotFound`, `renderIcon`, `renderBadge`, `renderStateInfo` |
| `utils/info.ts` | `computeInfoDisplay`: name, state (a relative time for timestamps, buttons and scenes), last changed or updated |
| `utils/theme.ts`, `utils/colors.ts`, `utils/card-styles.ts` | `--rgb-warning`, `--rgb-danger`, the badge's size and the `.unavailable` / `.not-found` colors |
| `cards/template-card/template-card.ts`, `template-card-config.ts` | The template card on HA's tile parts, and its config migration |
| `cards/entity-card/entity-card.ts` | The entity card |
| `cards/chips-card/chips/weather-chip.ts`, `utils/weather.ts` | The weather chip |

## Shared by every card (`utils/base-card.ts`)

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| M1 | No `entity` (every entity card's `render`) | `nothing`: an empty slot | `VitroView.buildCard`: an empty slot for a spec with `emptyWithoutEntity` (`CardSpec`) | missing (drew a card named after the config) | match | `mushroom-entity-no-entity` |
| M2 | `renderNotFound`: the entity doesn't exist | Its card, a disabled `mdi:help` shape, `mdi:exclamation-thick` on `--rgb-danger`, the id over "Entity not found"; `mushroom-state-item disabled`: no tap, hold or icon action | `TileCardView.renderMushroomNotFound`, `setMushroomActions(false)` for the cards drawn with the tile's parts | missing (HA's "Entity not found" warning, and its actions live) | match in English; Mushroom's other languages aren't bundled | `mushroom-entity-not-found`, `MushroomTemplateSourceTest.aMissingEntityHasNoActionsUntilItAppears` |
| M3 | `renderNotFound` on a card with controls | Same, without the controls | `MushroomShellCardView.renderNotFound` | missing | match | `t-mushroom-number-added-to-removed`, `t-mushroom-select-added-to-removed` |
| M4 | `renderBadge`: unavailable | `mdi:help` on `--rgb-warning` (`--mush-rgb-warning`, `--mush-rgb-orange`, 255, 152, 0), 16 px, 3 px past the shape; each render draws the badge afresh, so it goes when the entity comes back | `TileCardView.renderTileBadge` (not a tile), `MushroomShellCardView.renderShell` (badge cleared before each render); the shell's header and state item don't clip the 3 px overflow | missing (HA's `!` on the tile path, nothing on the shell; once drawn, the shell cut its top 3 px flat) | match | `m-mushroom-*-unavailable` (8 cases), `mushroom-light-transition-unavailable-to-on`, `MushroomTemplateSourceTest.theUnavailableBadgeGoesWhenTheEntityComesBack*`, `BadgeClipTest` (no ancestor clips the badge, on every card and layout) |
| M5 | `renderIcon` | `mushroom-shape-icon`, disabled while inactive | `updateBadge`, `setShape`, `setShapeDisabled` | match | match | the `m-mushroom-*` state matrix |
| M6 | `renderStateInfo`: `formatEntityState` | "Unavailable", an option's label | `formattedState()`; the select card used the raw state, the climate card a lowercase "unavailable" | partial | match | `m-mushroom-select-*`, `m-mushroom-climate-*` |
| M9 | The number card's controls while unavailable | Drawn, `.disabled=${!isAvailable}` (only `unavailable`: an `unknown` number stays settable): no value, no touch, no write | `MushroomNumberCardView.render`, `step`, `setValue` | hidden | match | `m-mushroom-number-number-unavailable`, `mushroom-number-transition-to-unavailable`, `MushroomTemplateSourceTest.theNumberCardsControlsAreDisabledWhileUnavailable` |
| M7 | `setConfig`: `tap_action` and `hold_action` default to `more-info` | | `holdActionFor` | match | match | `HacsParityWaveTest` |
| M8 | `getGridOptions`, `getCardSize` | Rows for the icon, the info and the controls; `min_rows` = `rows` | `HaGridSize.defaults` | not audited arm by arm | not audited | `d-mushroom-dense` |

## Template card (`cards/template-card/template-card.ts`)

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| T1 | `migrateTemplateCardConfig`: `icon_color` → `color` (`color` wins) | | `buildMushroomTemplate`: reads `color`, else `icon_color` | missing (`color` not read; `native-options.json` sent it to an island) | match | `mushroom-template-color` |
| T2 | `layout` → `vertical` only when `vertical` isn't set; `fill_container` dropped | `layout: vertical` with `vertical: false` is horizontal | `buildMushroomTemplate`, `HaGridSize.defaults` | wrong (`layout` won over `vertical: false`) | match | `mushroom-template-vertical-grid`, `MushroomTemplateSourceTest.colorWinsOverIconColorAndLayoutYieldsToVertical` |
| T3 | `setConfig` with an `entity`: `tap_action` more-info, `icon_tap_action` toggle for `DOMAINS_TOGGLE`, `button`, `input_button`, `scene` | | `mushroomIconDefault` | match | match | `mushroom-template` |
| T4 | No `hold_action` by default | A long press is the tap | `ActionConfig.parse(hold_action, "none")` | missing (More Info) | match | `MushroomTemplateSourceTest` |
| T5 | `_hasCardAction` false | No button role, no ripple | `cardAction` | missing | match | `MushroomTemplateSourceTest` |
| T6 | `icon` or `picture` empty | No `ha-tile-icon` at all | `refreshAvatar`: the icon box is gone | missing (an `mdi:home` shape) | match | `mushroom-template-no-icon` |
| T7 | `primary` and `secondary` empty | No `ha-tile-info`; on a vertical card in a fixed info height, no 6 px pull into an icon box that isn't there | Both lines gone, `refreshContent`; a clickable card with no text is named after its entity (or its tap) for TalkBack | match | match | `mushroom-template-icon-only`, `MushroomTemplateSourceTest.anIconOnlyCardIsNamedAndACardWithNothingDrawsNoRow`, `VitroA11yCorpusTest` |
| T7b | No icon, picture or text | No row at all | `refreshContent`: the row is gone | missing | match | `MushroomTemplateSourceTest.anIconOnlyCardIsNamedAndACardWithNothingDrawsNoRow` |
| T8 | `picture` | `ha-tile-icon` image, round, or in the corners `--ha-tile-icon-border-radius` gives it | `RoundedCoverDrawable` | match | match | `mushroom-template-picture` |
| T9 | `getWeatherSvgIcon`: icon `weather-<condition>`, one of the 14 `weatherSVGs` | Mushroom's weather picture at 36 px, no shape | `HaWeatherSvg.forCondition` in the icon | missing (an MDI glyph; a literal one went to the island) | match, literal or templated | `mushroom-template-weather-icon`, `native-options-cases.json` |
| T9b | `weather-<name>` outside the 14 | `ha-state-icon` with a bare name: no glyph | — | routed (literal); a template that renders one draws a stand-in glyph | routed (literal); templated still differs | `native-options-cases.json` |
| T10 | `badge_icon` | `ha-tile-badge` on `--badge-color`, else `--secondary-text-color` | `refreshBadge` | wrong (`--primary-color`) | match | `mushroom-template-badge-default` |
| T11 | `badge_text` | Bold 0.8rem text in the badge | — | routed | routed | `native-options.json` |
| T12 | `multiline_secondary` | `pre-wrap`, 10 px top and bottom padding | `buildMushroomTemplate` | match | match | — |
| T13 | `fixedInfoHeight` (HA 2026.8+, a grid cell, rows not `auto`) | 2 px gaps, 16 px primary line in a 32 px box | `fixedInfo` | match | match | `mushroom-template-vertical-grid` |
| T14 | `features`, `features_position`, `area`, `entity_id` | | — | routed | routed | `native-options.json` |
| T14b | `double_tap_action` (part of `_hasCardAction`), and the icon's `icon_double_tap_action` (part of `_hasIconAction`) | HA's action handler: a tap waits 250 ms for a second | `bindDoubleTapAction` on the card and the avatar (`ActionGestures`) | routed (only `none`) | match | `ActionGesturesTest`, `MushroomSelectTemplateNativeTest.aDoubleTapKeepsBothCardsNative` |
| T16 | `getGridOptions`: rows 0 without content; `vertical` adds a row only for `primary`, or `secondary` without `icon`; `multiline_secondary` returns no `rows` | | `HaGridSize.defaults` | partial (`vertical` always added a row, and `layout` won over `vertical`) | match, except rows 0, which Vitro leaves to the content | — |
| T17 | `getCardSize`: content or inline features, + vertical, + feature rows | | `HaCardSize` (the card's own height) | not checked | not checked | — |
| T18 | `_tryConnectKey`'s catch: a template that fails `strict` rendering shows its raw text | | `ctx.subscribeTemplate` gets no result: the field stays empty | differs | differs (needs the render error passed through) | — |
| T19 | An icon template that renders `""` while a `picture` loads | No icon in the shape | `refreshAvatar` hides the glyph | wrong (the last glyph stayed) | match | — |
| T15 | Templates with `user`, `config` or `area` | Mushroom's variables | — | routed | routed | `native-options.json` |

## Entity card (`cards/entity-card/entity-card.ts`)

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| E1 | No entity, entity not found, and found again | M1, M2; the card comes back whole, actions included | | missing | match | M1, M2, `mushroom-entity-transition-missing-to-found` |
| E6 | `renderNotFound` with `icon_type: none`, or both infos `none` | The state item drops those slots | `MushroomShellCardView.renderNotFound` | routed | match | A1 |
| E2 | `computeEntityPicture` with `icon_type: entity-picture` | The picture | `TileCardView.renderPicture`; the person, lock, humidifier and media player cards `MushroomShellCardView.setShapePicture` | match | match | `s-mushroom-entity-icon_type-entity-picture`, `mushroom-person` (picture) |
| E3 | `renderIcon` with `icon_color` | `--icon-color` and a 20% shape | `mushroomIconOption` | routed | match | A4 |
| E4 | `renderBadge` | M4 | | missing | match | `m-mushroom-entity-sensor-unavailable` |
| E5 | `computeInfoDisplay` | name, state (relative for timestamps, `button`, `input_button`, `scene`), last changed or updated, none | `mushroomStateLine`, `TimestampText.MUSHROOM` | match | match | `m-mushroom-entity-*` |

## Chips (`cards/chips-card/chips/weather-chip.ts`)

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| C1 | `getWeatherStateSVG(state)` for a state with no picture | An empty 17 × 17 `<svg>` that keeps its box | The icon box kept, drawn empty | wrong (a cloud glyph) | match | `m-mushroom-chip-weather-unavailable` |
| C2 | `show_temperature` without a `temperature` attribute | `formatEntityAttributeValue`: "Unknown" | `weatherChipLabel` | missing (no text) | match | same |

## Select card, and the template card's routed arms (`cards/select-card/`, `utils/appearance.ts`, `utils/info.ts`)

Both cards draw with HA's own elements (`ha-control-select-menu`; `ha-tile-icon`, `ha-tile-info`, `hui-card-features`),
which an island page doesn't have, so an island sent the whole view to HA's frontend. This pass ports every arm the
sweep found in their source, so both stay native. Before: `exp/vitro` at 75a5e23e8. After: this branch.

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| S1 | `layout: horizontal`: the select is `flex: 1` beside the info | The dropdown takes the row's other half | `MushroomSelectCardView` adds the dropdown as a filling cell (`addCell(fill = true)`) | wrong (a 36 px square: the option didn't show, #1054) | match | `s-mushroom-select-layout-horizontal`, `MushroomSelectTemplateNativeTest.horizontalDropdownTakesTheRowsOtherHalf` |
| S2 | `layout: vertical` (or `vertical: true`): `.container.vertical` | The shape over the info, centered, `--spacing` apart | `MushroomShellCardView` (`MushroomAppearance`) | routed | match | `s-mushroom-select-layout-vertical`, `verticalStacksTheIconOverCenteredInfo` |
| S3 | `computeAppearance`: `primary_info`, `secondary_info` (`name`, `state`, `last-changed`, `last-updated`, `none`) | `computeInfoDisplay`; a relative time capitalized and kept current; an empty primary takes no line, a secondary shows only with text | `MushroomShellCardView.applyInfos` (`TimestampText` ticks the relative times) | routed (name over state only) | match | `s-mushroom-select-primary_info-*`, `s-mushroom-select-secondary_info-*`, `infosShowWhatTheConfigAsksFor` |
| S4 | `icon_type: none`, and `no-info` / `no-content` (`shared/card.ts`) | No icon box; no info box; with neither, the actions alone, `--spacing` all round at 36 px | `MushroomShellCardView` init | routed | match | `s-mushroom-select-icon_type-none`, `noIconAndNoInfoLeavesTheSelectAlone` |
| S5 | `icon_type: entity-picture` | `entity_picture_local`, else `entity_picture`, in a round avatar; the icon without one | `MushroomSelectCardView.render` (`setShapePicture`) | routed | match | `s-mushroom-select-icon_type-entity-picture` |
| S6 | `icon_color` (`computeRgbColor`) | A Mushroom color name (a theme's `--mush-rgb-*` first), `#hex` or three channels; anything else is invalid CSS: the icon in the text color, no disc | `mushroomRgbColor`, `setShapeColor` | routed | match | `s-mushroom-select-icon_color-*`, `iconColorTintsTheShape`, `rgbColorsReadAsComputeRgbColor` |
| S7 | `fill_container` | `ha-card { height: 100% }`: fills a slot taller than the card | Vitro's grid and stack cells already fill | routed | match | `s-mushroom-select-fill_container-true` |
| S8 | `name` as HA's name picker writes it (`[]`, parts) | `formatEntityName` | `HaEntityName` | routed | match | `s-mushroom-select-name-empty-list` |
| S9 | The option's label (`formatEntityState(entity, option)`) | Translated in the box and the menu | `optionLabel` | wrong (the raw option) | match | `m-mushroom-select-*` |
| M1b | No `entity`, or `entity: ""` | `nothing` in a slot the grid still sizes | `EmptyCardView`, which the grid keeps (a bare `View` is where a pinned card was) | wrong (no slot, #1035) | match | `s-mushroom-*-entity-unset`, `s-mushroom-*-entity-empty` |
| T9b | `weather-<name>` outside the 14 | `ha-icon` with no `prefix:` draws nothing | `refreshAvatar` hides the glyph for a name with no prefix | routed | match | `native-options-cases.json`, `aBareIconNameDrawsNothing` |
| T11 | `badge_text` | Bold 0.8rem text in the badge, in the icon's place; no badge without `ha-tile-icon` | `refreshBadge` | routed | match | `s-mushroom-template-badge_text-*`, `badgeTextTakesTheBadgesPlace` |
| T14 | `features`, `features_position` | HA's `hui-card-features` under the content (the content takes the height they leave), or the first beside it; `--feature-color` is the card's color, else `--state-inactive-color`; grid rows as `getGridOptions` | `TileCardView.buildFeatures` / `bindFeatures`, shared with the tile; `featureColor`; `HaGridSize.defaults` | routed | match for the tile's claimed features (`@tileFeature`); any other feature type still falls back | `s-mushroom-template-features*`, `featuresSitUnderTheContentInTheCardsColor` |
| T14c | `area`, `entity_id` | Template variables and the features' context; `entity_id` only adds listeners | `withTemplateCardVariables` | routed | match | `s-mushroom-template-area-*` |
| T15 | Templates with `user`, `config` or `area` | Mushroom's variables | `{% set %}` lines before the template, only for the names it uses (`config` through `from_json`, migrated as `migrateTemplateCardConfig` and `setConfig` leave it) | routed | match; an `area` the card doesn't set stays undefined (T18's strict error isn't passed through) | `templatesGetMushroomsVariables` |
| T20 | `icon_hold_action` | Part of `_hasIconAction` | `avatar.bindHoldAction` | routed (only `none`) | match | `native-options.json` |

Still routed: a template card feature outside the tile's claimed set. A double tap on either card is native
(`ActionGestures`, timed as HA's action handler times it).

## The shared options on every card (`utils/appearance.ts`, `utils/info.ts`, each card's `renderIcon`; #5510)

The entity, light, fan, cover, climate, alarm, vacuum and number cards. Before: `main` at a4cf0858b9. After: this branch.

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| A1 | `computeAppearance`: `layout`, then `vertical`; `primary_info`, `secondary_info`, `icon_type` over `hide_*` and `use_entity_picture` | One rule for every card | `MushroomAppearance`. `mushroomOnTile`: the tile's parts draw a card with its icon and its name first; `MushroomShellCardView` every other look | routed | match | `MushroomLookTest`, `mushroom-look-*`, `s-mushroom-*` |
| A2 | `computeInfoDisplay` | Name, state (relative for timestamps, buttons and scenes), last changed or updated, none | `applyInfos`; on the tile `bindMushroomSecondary` | routed | match | `theInfosShowWhatTheConfigAsksFor` |
| A3 | `computeEntityPicture`, `mushroom-shape-avatar` | `entity_picture_local`, else `entity_picture`, with no fill behind it; the icon without one | `pictureOf`, `showPicture` | routed | match, but a picture that isn't square is cropped | `mushroom-look-pictures`, `thePictureStandsWithoutTheIconsDiscAndTheAlarmDoesNotPulseIt` |
| A4 | `icon_color` on the entity and light cards | The icon and its disc while active; the light's brightness slider too; the light's own color goes first with `use_light_color` | `mushroomIconOption`, `mushroomLightTint` | routed | match for Mushroom's names, `#hex` and three channels; anything else routed | `iconColorTintsTheEntityAndLightCards`, `mushroom-look-icon-color` |
| A5 | `computeEntityName` with a part or a list | `formatEntityName` | `HaEntityName` | routed | match | `mushroom-look-names`, `s-*-name-empty-list` |
| A6 | The cover card with no control the cover supports | No actions block | `showActive` | an empty row | match | `aCoverWithNoControlLeftHasNoActionsBlock` |
| A7 | The vacuum card's `icon_animation` | `.cleaning` takes the `returning` keyframes, `.returning` none | `MushroomSpin` with each state's own keyframes | routed | differs on purpose ([differences](../../../../docs/vitro-differences.md)) | `theVacuumMovesOnlyWhileSomeoneSeesIt`, `theCleaningKeyframesAreMushrooms` |
| A8 | Chips: the entity chip's `use_entity_picture`, the template chip's `picture` (`shared/chip.ts` `.avatar`) | A round picture at the start in the icon's place; alone, no content box | `ChipAvatar` | routed | match | `aChipsPictureTakesTheIconsPlace`, `mushroom-chips-pictures` |
| A9 | `entity_id` on the title card and the template chip | `entity_ids` of the `render_template` subscription | `subscribeMushroomField` | routed | match | `entityIdGoesAlongAsMoreEntitiesToListenTo` |
| A10 | `no-content` (`shared/card.ts`): no icon and no infos | No state item, nor its action handler; the actions alone, in `layout: horizontal` too | `MushroomShellCardView`: nothing bound to the card | the card took taps, and horizontal kept an empty half | match | `aCardWithNoContentTakesNoTapBesideItsSlider`, `mushroom-look-no-content-horizontal` |
| A11 | `_controls` and `getGridOptions` as the entity's features change | Asked again with each state | A configured control is always the shell's; `followMushroomSize` | the tile never got its control; the slot kept its columns | match | `aControlComesAndGoesWithWhatTheEntitySupports`, `aSectionSlotTakesTheColumnsOfItsControls`, `mushroom-section-collapsible-grows` |
| A12 | The badge of a vertical card, right to left (`shared/state-item.ts`) | `left: -3px` | `snapMushroomIcon` | upper right | match | `theBadgeIsOnTheUpperLeftOfAVerticalIconInHebrew`, `rtl-he-mushroom-look-vertical-badge` |
| A13 | The cover card's `renderIcon`, closed or closing | `--rgb-state-cover-closed`; disabled only while unavailable | `mushroomIconColor` | the disabled color, whatever a theme says | match | `aClosedCoverTakesTheThemesColor` |
| A14 | `getGridOptions` of a card whose entity is gone: `_controls` is empty without a state object (light, cover, climate, vacuum) | One row; the fan, alarm, number, select and lock cards keep two | `HaGridSize.of`'s `missing` | two rows for all | match | `aRemovedEntitysSlotKeepsTheRowOnlyOfACardThatAlwaysHasControls`, `mushroom-section-entity-removed` |
| A15 | An alarm's `pulse` (card and chip) as Android's animations go off and on | — | `MushroomSpin`, as every other motion | it stood still for good, and its card wasn't marked as moving | match | `aMovingMushroomIconFollowsAndroidsAnimationsAndItsStackEveryIconInIt` |

## Cards with controls: where the parts sit (`shared/card.ts`, `shared/state-item.ts`, `utils/base-card.ts`)

The arms behind the parity bugs of the light, fan, vacuum and climate cards. Before: `exp/vitro` at 651256853.

| # | Arm | Mushroom | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|---|
| L1 | `layout: horizontal`: `.container.horizontal > *` are `flex: 1`, and the actions keep `padding-right: var(--control-spacing)` (10 px, border box) | The halves split what that padding leaves: the state item is (width - 10) / 2 wide, the slider runs from there to 10 px before the end | `MushroomShellCardView`: the actions' end padding is a margin the weights share out after; the state item's container keeps its 10 px on both sides inside its half | wrong (even halves: the slider started 5 px late) | match | `mushroom-light-horizontal`, `m-mushroom-light-horizontal-*`, `MushroomShellLayoutTest.theHorizontalSliderStartsWhereMushroomsHalvesSplitTheRow` |
| L2 | Vacuum `isCommandsControlVisible`: no `commands`, no `.actions` | One row, the state item filling it | `MushroomVacuumCardView.render` | wrong (an empty actions block took 12 px and cut "Docked" at the card's edge) | match | `s-mushroom-vacuum-*`, `t-mushroom-vacuum-*`, `MushroomShellLayoutTest.aVacuumWithoutCommandsKeepsItsStateLineInsideItsOneRow` |
| L3 | `getGridOptions` with `collapsible_controls`: the controls' row counts only while `isActive` | HA's grid sizes the slot again on every state: 2 rows while on, 1 while off | `VitroView.followMushroomRows`; an island in the slot still takes its own height | wrong (the card's own height: 10 px short and its info 8 px high) | match | `m-mushroom-light-collapsible-light-on-dimmed`, `MushroomShellLayoutTest.aCollapsibleCardsGridSlotFollowsItsEntitysState` |
| L4 | Fan `hasControls`: any of its three options, whatever the fan supports | A fan without speeds keeps the controls' row in its grid size | `HaGridSize.mushroomCardHasControls` | match (fixed before this pass) | match | `m-mushroom-fan-fan-on-no-speed` |
| L5 | Climate `renderActionBadge` | `mushroom-badge-icon` on the shape's top right, `--main-color` the action's | `MushroomClimateCardView.render` | match (fixed before this pass) | match | `s-mushroom-climate-*` (`name-empty` waits on the empty name, #1036) |

## Cards in an island

A Mushroom card Vitro sends to an island is drawn by Mushroom itself, on the island page's stand-ins for HA's elements.
What differed was the page's, not Mushroom's.

| # | What | HA's page | Island page | Before | After | Checked by |
|---|---|---|---|---|---|---|
| I1 | The body font | `--ha-font-family-body` (`Roboto, Noto, sans-serif`), smoothed by `--ha-font-smoothing` | `WebIslandCardView`'s page style: the theme's body font, as Vitro's own cards (`VitroFonts`) | wrong (Inter: every text wider and the cards' texts off) | match | the `s-mushroom-*` island cases |
| I2 | `ha-state-icon` with no icon of its own | HA's icon data for the state (registry, integration, device class: a number's `mdi:ray-vertex`, an on switch's `mdi:toggle-switch-variant`) | The panel's own resolution (`MdiIcons.resolveIconName`) sent beside each state (`icons` in snapshot and patch) | wrong (a domain table: `mdi:bookmark`, `mdi:flash`) | match | `s-mushroom-number-*`, `s-mushroom-chips-*`, `VitroEngineTest.anIslandGetsTheIconHaGivesEachStateBesideIt` |
| I3 | `ha-icon` size | `--mdc-icon-size` where the icon sits (a chip's `0.5em` of 36 px) | The stand-in's width and height are `var(--mdc-icon-size, 24px)` | wrong (read once, often before the chip slotted it: 24 px) | match | `s-chip-*` |
| I4 | Relative times ("35 minutes ago") | The capture freezes the page's clock at the reference's `now` | The harness's island shot freezes the island page's clock there too (`island-shot.mjs`); on a panel both run on the real clock | harness gap | match | the `*-last-changed`, `*-last-updated` island cases |

## Not audited yet

| Card | Known before this audit | Open parity bugs left |
|---|---|---|
| Light, fan | Their layout arms are L1 to L4 above | — |
| Person, lock, media player, humidifier | Routed to their island when Mushroom is a resource (`baseline.json` says how they differ) | — |
| Cover, climate, alarm, vacuum, number, title, chips (other than the weather chip), empty | Match the state matrix; the vacuum's and climate's layout arms are L2 and L5 above | — |

## Totals for what this pass audited

| | Arms | Matching before | Matching after | Routed | Still different |
|---|---:|---:|---:|---:|---:|
| Shared | 9 | 2 | 7 | 0 | 2 (M3, M8 not audited) |
| Template | 22 | 5 | 14 | 5 (T9b, T11, T14, T14b, T15) | 3 (T16's rows 0, T17 not checked, T18) |
| Entity | 6 | 3 | 5 | 1 (E6) | 0 |
| Weather chip | 2 | 0 | 2 | 0 | 0 |
| **All** | **39** | **10** | **28** | **6** | **5** |

## State changes

A static capture only shows a card drawn straight into one state. What a card has to undo when its entity changes (a
badge, disabled controls, a not-found card) only shows when it draws one state and then another, so each family has
transition cases: the parity case's `before` states are drawn first, then the case's own
([the harness's state changes](../../../../tools/vitro-parity/README.md#state-changes)), and unit tests for what acts.

| Change | Mushroom | Checked by |
|---|---|---|
| Unavailable → on (a card with controls) | The `?` badge goes, the controls come back | `mushroom-light-transition-unavailable-to-on`, `MushroomTemplateSourceTest.theUnavailableBadgeGoesWhenTheEntityComesBackOnACardWithControls` |
| Unavailable → on (drawn with the tile's parts) | The `?` badge goes | `MushroomTemplateSourceTest.theUnavailableBadgeGoesWhenTheEntityComesBackOnACardDrawnWithTheTilesParts` |
| Missing → found | The not-found card gives way to the entity, actions included | `mushroom-entity-transition-missing-to-found`, `MushroomTemplateSourceTest.aMissingEntityHasNoActionsUntilItAppears` |
| A number → unavailable | The slider loses its value and is disabled; no write | `mushroom-number-transition-to-unavailable`, `MushroomTemplateSourceTest.theNumberCardsControlsAreDisabledWhileUnavailable` |

## What changes in 2026.12

Mushroom isn't part of HA's frontend. It draws the template card with HA's `ha-tile-*` parts, so the tile's 2026.12
changes ([tile.md](tile.md#what-changes-in-202612-202611251)) reach it the same way: `ha-tile-icon` binds its action
handler differently, which changes nothing on screen.
