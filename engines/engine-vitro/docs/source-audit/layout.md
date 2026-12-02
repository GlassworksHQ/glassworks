# Layout placement: where Home Assistant puts each card

Where a card goes in a view comes from code, not from measured heights: the masonry view deals cards into columns by
their `getCardSize()`, a sections view's grid section sizes each card by its `getGridOptions()` and places it with the
browser's CSS grid, and layout-card's layouts do one or the other. This audit lists each arm of that code at the
versions the parity harness pins, and where Vitro ports it.

## Sources

| Upstream | Pinned | Files |
|---|---|---|
| home-assistant/frontend | `20261125.1`, HA 2026.12 (`tools/vitro-parity/frontend_pin.py`); first audited at `20261028.5` | `src/panels/lovelace/views/hui-masonry-view.ts`, `sections/hui-grid-section.ts`, `common/compute-card-size.ts`, `common/compute-card-grid-size.ts`, `cards/hui-card.ts`, each card's `getCardSize` and `getGridOptions` |
| piitaya/lovelace-mushroom | `v5.3.0` | `src/utils/base-card.ts`, `src/cards/template-card/template-card.ts`, `src/utils/card-styles.ts` |
| custom-cards/stack-in-card | `0.2.0` | `src/stack-in-card.ts` |
| ofekashery/vertical-stack-in-card | `v1.1.4` | `vertical-stack-in-card.js` |
| thomasloven/lovelace-layout-card | `v2.4.7` | `src/layouts/masonry.ts`, `src/layouts/grid.ts` |
| CSS Grid Layout Module Level 1 | W3C | §8.5 (auto-placement), §11.5–11.6 (track sizing) |

HA's own answers for every card config in the corpus are in `src/test/parity/layout.json`, read from its frontend on
the fake HA by `tools/vitro-parity/layout-probe.mjs --all`. `HaLayoutAnswersTest` checks Vitro's `HaCardSize` and
`HaGridSize` against each one, so a card whose port drifts from upstream fails there, whatever case shows it.

## Arms

| Arm | Upstream | Vitro | Before | After | Checked by |
|---|---|---|---|---|---|
| Masonry column count | `hui-masonry-view.ts` `_updateColumns`: one per `(min-width: 300/600/900/1200px)` | `HaMasonry.columns` | match | match | `d-masonry-home`, `r-wall-panel` |
| Masonry placement | `getColumnIndex`: the first column under 5, else the smallest; empty columns removed | `HaMasonry.place` | match | match | `LayoutPlacementTest`, `r-wall-panel` |
| `computeCardSize` | the card's `getCardSize()`, 1 without one or after 500 ms | `HaCardSize.of` (else 1; islands: `IslandCardSizes`) | match | match | `HaLayoutAnswersTest` |
| stack-in-card's size | `stack-in-card.ts` `getCardSize`: its inner `${mode}-stack` card's | `HaCardSize` `custom:stack-in-card` | **1** | match | `LayoutPlacementTest`, `r-wall-panel` (#1046) |
| A nested card's size | `hui-masonry-view.ts` `_createColumns` asks every card again on each pass (a card's `card-updated` starts one). A container hands `hass` to its cards only once connected (`hui-stack-card.ts` `update`; stack-in-card to its inner stack), so on HA's very first pass a card inside one has no state object; on every later pass it has its own, unless a container above it is hidden (`hui-card.ts` `_setElementVisibility`, `hui-conditional-base.ts` `setVisibility`). Vitro matches the settled layout (decided 2026-12-02: a wall panel that runs for days gets a later pass) | `HaCardSize.of(shown)`: a nested card has its state unless a container above it is hidden; then Mushroom's light, cover, climate, vacuum and update cards have no controls | first pass (no state) | match | `LayoutPlacementTest` (`r-wall-panel` on the S1: the room stack weighs 4), `HaLayoutAnswersTest`, the device run's masonry columns |
| Mushroom `hasControls` | Each card's own: light, cover, climate, vacuum, update read the state object; fan, humidifier, media player, alarm read the config; lock, number, select always | `HaGridSize.mushroomCardHasControls` | fan read its speeds | match | `HaLayoutAnswersTest`, `m-mushroom-fan-fan-on-no-speed` (#1022) |
| vertical-stack-in-card's size | `getCardSize`: the sum of its cards' | `HaCardSize` `custom:vertical-stack-in-card` | **1** | match | `LayoutPlacementTest` |
| Mushroom template card's size | `template-card.ts` `getCardSize`: content or inline features, `vertical`, `_featureRows` | `HaCardSize.mushroomTemplateSize` | **1** | match | `LayoutPlacementTest`, `HaLayoutAnswersTest` |
| Mushroom base cards' size | `base-card.ts` `getCardSize`: 1, +1 vertical, +1 controls (not horizontal, not collapsible) | `HaCardSize.mushroomSize` | match | match | `HaLayoutAnswersTest` |
| Mushroom base grid options | `base-card.ts` `getGridOptions`: rows for icon or info and controls (vertical: one each), horizontal 12 x 1, icon only 3 x 1, `min_rows` its rows, collapsible controls only while active | `HaGridSize.mushroomGrid` | partly (no icon-only, no `min_rows`) | match; a collapsible card's slot still follows the card's own height, since Vitro's slot doesn't redraw as the state changes (#1023) | `HaLayoutAnswersTest` |
| Button grid options | `hui-button-card.ts`: 6 x 2 with an icon and a name or state, else 3 x 1 | `HaGridSize.defaults`, `minimums` | **6 x 2** | match | `s-button-show_name-false` (#1045) |
| Entities size | `hui-entities-card.ts` `getCardSize`, `computeShowHeaderToggle` (a set title, even `""`, and two toggleable rows) | `HaCardSize` `entities` | title only | match | `HaLayoutAnswersTest` |
| Entity filter size | `hui-entity-filter-card.ts`: its card made as `{type: entities, entities: [], ...card}`, filled once on the page | `HaCardSize` `entity-filter` | every entity | match | `HaLayoutAnswersTest` |
| Grid options merge | `hui-card.getGridOptions`: the element's, then the config's `grid_options` (or migrated `layout_options`) | `HaGridSize.of` | match | match | `HaLayoutAnswersTest` |
| `computeCardGridSize` | `rows` (else auto) and `columns` (else 12), each clamped by its set bounds | `HaGridSize.of` | match | match | `HaLayoutAnswersTest` |
| Grid section row span | `hui-grid-section.ts` `.card { grid-row: span var(--row-size, 1) }`, `.fit-rows` height | `HaGridLayout.LayoutParams.rowSpan`, `buildSection` | **one row per line** | match | `HaCssGrid` tests, `r-subview-room` (#1047) |
| Grid auto-placement | CSS §8.5, `grid-auto-flow: row` (sparse): from the cursor, the first free area | `HaCssGrid.place` | **row by row** | match | `LayoutPlacementTest`, `r-subview-room` |
| Grid row sizing | `grid-auto-rows: auto`, CSS §11.5: spanning items grow rows with room first | `HaCssGrid.rows` | **tallest card per line** | match | `LayoutPlacementTest`, `r-subview-room` |
| Grid item stretch | `align-self: stretch` (default): an auto-height card fills its area | `HaGridLayout` (`stretch`) | match (one row) | match (spans) | `r-subview-room`, `r-tablet-home` |
| Card `layout` | `hui-card._loadElement`: `element.layout = this.layout` ("grid" in a grid section) | islands: `IslandGrid`, `VITRO_LAYOUT` | **missing** | match | `LayoutPlacementTest`, `x-sections-island-*` (#1042) |
| Mushroom fills its slot | `card-styles.ts` `:host([layout="grid"]) ha-card { height: 100% }`, `.fit-rows` height | island `#mount` as tall as the slot | **missing** (card at its own height, at the top) | match | `x-sections-island-*` (#1042) |
| To-do section header | `hui-todo-list-card.ts` `.header`: a flex row, as tall as its 48 px menu button when it shows one | `TodoListCardView.applyFeatures` | **44.2 px** | match | `r-subview-room`, `r-tablet-home` (#1048) |
| layout-card grid stretch | `grid.ts`: a CSS grid; items `align-self: stretch` | `LayoutCardView.buildGrid` cells `MATCH_PARENT` | **missing** | match | `x-layout-card-island-*` (#1042) |
| Fractional heights | Chrome lays boxes out at fractional CSS px and snaps their edges to device pixels, not each box's size | the edges of a block snapped as one: the Mushroom chip (`content-box`, `--chip-height` + its two borders), the media-control card's `.media-info` (20.16 px marquee, 4 px, the 22.4 px line) | **1 device px short each at 1.5x** (56, 69) | match (57, 70) | `SubpixelHeightsTest`, `r-tablet-home` (#1048) |
| An island's card_mod surface | card-mod puts a plain style in the card's shadow root (`ha-card { background: none; border: none }`); HA draws no other card under it | islands: `cardModFallback` when card-mod isn't a Lovelace resource (`frontend: extra_module_url`), and the native frame under the page takes the same surface (`applyCardMod(surfaceOnly)`) | **the theme's fill and border under the island** | match | `CardModAndOverlayTest`, `x-*-island-cardmod-*` (#1042) |
