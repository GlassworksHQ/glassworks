---
name: vitro-native-dashboard
description: >-
  Audit and rewrite a Home Assistant Lovelace dashboard (including full-screen
  custom JS panel cards, HACS cards, and complex card-mod layouts) into a
  Vitro-native YAML dashboard and theme, aiming for no card that needs GeckoView.
  Vitro is in beta, so verify the result on the panel. Use when the user asks to convert, migrate, or rebuild a dashboard to
  be Vitro-native, remove GeckoView triggers, or reduce panel RAM usage while
  keeping the same look and layout.
---

# Rewrite a Home Assistant Dashboard to Be Vitro-Native

Glassworks' **Vitro** engine renders supported built-in Lovelace cards (Tier 1) and HACS cards (Tier 2) in native Android Views. See the [generated support lists](./references/card-migration-map.md) for the card types and the special handling of `iframe` and `custom:button-card`. Any unrecognized `custom:*` card triggers a **Tier 3 GeckoView micro-island**, which starts the full browser engine for that card. So does a HACS card Vitro draws when its config has something Vitro can't draw (a Bubble Card pop-up, an unsupported chip, card-mod that reaches inside the card). A custom card that holds built-in cards is the exception: an option it doesn't draw (a `custom:layout-card` layout Vitro doesn't draw, around a tile) sends the whole view to Home Assistant's frontend, because the island can't draw the built-in cards inside it. Memory savings depend on the panel and dashboard (on Clarity's built-in-card dashboards with no islands, the Aqara S1 Plus dropped from 1,039 MB to 269 MB typical idle PSS), so verify actual RAM on the user's panel rather than promising a fixed number.

A built-in card Vitro draws natively never goes to an island, because the island can't run Home Assistant's own cards. (A built-in card Vitro has no renderer for, such as `map`, doesn't go to an island either: its whole view opens in Home Assistant's frontend.) Vitro follows a strict rule: a card it draws claims a config only when it draws every option and value in it exactly as Home Assistant does. When a built-in card has something Vitro doesn't draw (an unsupported tile feature, a `climate` row, an analog clock, a calendar that opens on its list view), the whole view opens in Home Assistant's frontend instead. Some of Home Assistant's defaults count too: a `todo-list` card without `item_tap_action: toggle` falls back, because HA's default opens an edit dialog Vitro doesn't draw. The auditor reports these as `TIER 3 [HA FRONTEND]` lines. Its card-mod check is different and coarse: a built-in card stays native for its card-mod and gets a `WARN` line, so read the site checker's notes for those too.

**A dashboard HA generates may already be native.** Vitro builds some generated dashboards itself, the way HA's frontend does, and then draws them by the usual rules:

| Dashboard | What Vitro does |
|---|---|
| HA's older auto-generated Overview, saved as `strategy: {type: original-states}` on the dashboard or a view | Generates the same cards HA does and draws them. A card or option Vitro doesn't draw (`map`) sends that view to HA's frontend |
| A dashboard with no saved config | Draws HA's default: one sections view with one section headed "New section". The exception is the default dashboard when HA has no dashboard called `lovelace`: HA's frontend sends that one to its Home panel (`/home`, the route replaced), and so does Vitro, which draws the Home panel as below |
| HA's Home panel (`/home`) | Draws the overview and Media players, plus area views and Other devices for non-admins, when all their cards are native. Admins open areas and Other devices in HA for its Edit area and Assign area dialogs. Recovery mode opens in HA. |
| Any other strategy (Areas, Map, a custom strategy) | Opens in HA's frontend |

So before rewriting a dashboard the user never customized, check it on the panel first (step 5): it may already have no Tier 3 views. The auditor and the site checker can't see generated cards. They refuse a dashboard-level `strategy:`, and they report a view-level `strategy:` as `TIER 3 [HA FRONTEND]`, also for `original-states`, which the engine generates. Only the panel's report is right for these.

Use this workflow to rewrite an existing dashboard into a **Vitro-native** dashboard and theme that keeps the same visual layout, aesthetic, entities, and actions, with the goal of **zero Tier 3 triggers**. Vitro is in beta, and the auditor and the site checker follow its routing rules but can't promise how a given panel draws: a clean audit means the dashboard should stay native, and the panel check in step 5 is what confirms it.

Sometimes those goals conflict. A custom JS panel can do something no native card does (a drawn animation, its own interactions, a layout no grid reproduces). When no supported card can faithfully replace part of it, say so to the user: name what would be lost and let them choose between dropping that behavior and keeping that one card as a Tier 3 island. Don't remove the island silently and don't claim the rewrite is faithful.

## Workflow

### 1. Back up and audit the current dashboard

Never overwrite a user's active dashboard without preserving a backup or writing to a new dashboard slug first (for example, `home-vitro` alongside `home`).

Run the bundled auditor on the dashboard YAML or storage JSON:

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py path/to/dashboard.yaml
```

The auditor routes cards the way the engine does and prints every view with its counts, each `TIER 3 [GECKOVIEW]` card and `TIER 3 [HA FRONTEND]` view with the reason, and a `WARN` line for each card-mod part Vitro leaves out. It exits `0` only when it finds **zero Tier 3 triggers**.

On `custom:mod-card`, the auditor checks the card’s own CSS properties against Vitro’s published lists. It may flag complex selectors and placement that depends on classes or templates. On other cards it checks selectors, sheet paths, at-rules, border images and animations. An unused keyframes definition is fine. For a property-level verdict on other cards, paste the dashboard into the site's checker at <https://www.glassworks.dev/blueprints#vitro-check> (it runs in the browser and uses the engine's full rules), or read the panel's own report. With Vitro on, **Settings → Home Assistant & dashboard → Vitro details** on the panel (or **Vitro details** on its Manage page) shows who draws the view on screen and each view's verdict (**Native**, a count of browser views, or **Home Assistant's frontend**) with the reason, and logcat's `Glassworks.Vitro` tag logs one `Island <where>: <why>` line per fallback.

### 2. Inspect any custom JS cards being replaced

If the dashboard uses a custom JS panel card (for example a `.js` file under `/config/www/` loaded as a Lovelace resource, or an inline `data:` module):

1. Read the JS source to inventory:
   - **Visual style:** background color (often `#000000` on a two-way mirror), card fill (`rgba(...)` glass, solid, or transparent), border color/width/radius, shadows, typography hierarchy, and accent colors.
   - **Dynamic behavior:** presence-triggered fading or hiding, conditional sections, entity counts, formatted templates, and tap/hold actions.
   - **Layout structure:** column counts, full-width vs half-width cards, portrait vs 2:1 landscape fit.
2. Check [references/card-migration-map.md](./references/card-migration-map.md) for the exact Tier 1 and Tier 2 native equivalents.

### 3. Rewrite layout, cards, and theme natively

Follow these rules strictly to keep every card off GeckoView:

- **Use ONLY Tier 1 core cards and Tier 2 native HACS cards, within their native options.** Check the supported types, feature styles and fallback reasons in [references/card-migration-map.md](./references/card-migration-map.md).
- **Replace custom layouts with HA Sections (`type: sections`).** Check the [column limits](./references/card-migration-map.md#views-and-conditions) for `max_columns` and `column_span`. Use `grid_options`, `grid`, `horizontal-stack`, `vertical-stack`, and `heading` instead of full-screen custom panel JS. A sections view's `header` and `sidebar` draw natively; its `footer` doesn't. `custom:layout-card`, `custom:stack-in-card`, `custom:vertical-stack-in-card`, `custom:swipe-card` and `custom:mod-card` render natively too, so an existing one can stay.
- **Replace JS presence/mode switching with native `visibility:` conditions.** Both sections and individual cards support [visibility conditions](./references/card-migration-map.md#views-and-conditions). Use fixed `HH:MM` times for `time`. A `location` condition, or a `time` that reads an entity, sends the view to HA's frontend.
  - For a **presence hold** (for example on a two-way mirror, where a motion or presence sensor clears quickly): back the visibility condition with a Home Assistant `binary_sensor` / `input_boolean` or template helper with a `delay_off` (HA stays the brain, so no custom JS timer is needed).
  - Put the full room-empty layout in sections with `visibility: [{ condition: state, entity: binary_sensor.<presence_helper>, state: "off" }]`, and the slim occupied status strip in a section with `state: "on"`. Use the user's own helper; `binary_sensor.<presence_helper>` is a placeholder.
- **Replace custom HTML/CSS styling with a native HA YAML theme.** Vitro resolves `modes.light`/`modes.dark`, `var(--...)` chains, hex/`rgb()`/`rgba()`/`hsl()`, `linear-gradient(...)`, `radial-gradient(...)`, `url(...)` backgrounds, `ha-card-border-*`, `ha-card-box-shadow` and `--state-<domain>-active-color` in themes. Put a background image in the theme's `lovelace-background`: a view's own `background:` with a `url()` (or in its object form) sends the view to HA's frontend.
- **Keep card-mod on the card itself.** On any card, Vitro draws a `ha-card { }` / `:host { }` rule with backgrounds (colors and linear gradients), solid borders, `border-radius`, `box-shadow`, `opacity`, `padding`, `margin`, `height` (`auto` or `100%`), `box-sizing`, `font-family`, and a card pinned with `position: fixed` or `absolute` (its offsets and width in px, rem or %, centered with `left: 50%` plus `transform: translate(-50%)`, or stretched with `left` and `right` and no width). Such a rule can stand in an `@media` with `min-width`, `max-width`, `min-height` or `max-height` in px, or `orientation`. Built-in cards also draw a solid side border (`border-left: 4px solid ...`), except the tile, toggle-group, shortcut, alert, Home summary and admin tiles, and iframe cards; on a custom card a side border still falls back, except on `custom:mod-card`. The built-in `tile` and the Mushroom entity, light, fan, cover, person, media player, lock, alarm control panel, vacuum, humidifier, number and select cards honor card-level `font-size`. Mushroom 5 sets its own text sizes on `custom:mushroom-template-card`, so `font-size` on `ha-card` has no effect there. A stack's `:host` takes `padding` and `margin`, and `--vertical-stack-card-gap`, `--horizontal-stack-card-gap`, `--stack-card-gap` and `--grid-card-gap` are read on any card. So are Home Assistant's `--ha-card-header-font-family`, `--ha-switch-*` colors, `--ha-slider-thumb-color`, `--ha-heading-card-title-color` and `-font-size`, and a tile's `--ha-tile-info-primary-*` and `--ha-tile-info-secondary-*` (`font-size`, `font-weight`, `line-height`, `letter-spacing`, `color`), from a theme or a card_mod. Inside Markdown cards (`ha-markdown$`) and the clock (`hui-clock-card-digital$`), it runs a real CSS cascade. A Mushroom chip's own `card_mod` draws natively when it only sets `--chip-*` variables. Avoid selectors that reach inside other cards (`ha-card .primary`, `mushroom-shape-icon$`), background images, radial gradients and layered backgrounds on a card, dashed or dotted borders, inset shadows, any other `transform`, `filter`, `animation`, `@media`, `::before`/`::after`, and `color` on cards other than Markdown and the clock. Benign properties (`cursor`, `transition`, `user-select`, `z-index`, `:hover` rules, ...) are ignored and never force a fallback.
- **Fonts carry over.** A theme's `--ha-font-family-body`, a card-mod `font-family` and fonts from a `type: css` Lovelace resource (`@font-face`, Google Fonts) all draw natively. WOFF2-only faces don't: list a WOFF or TTF too.
- **Keep entity IDs, names, and actions intact.** Preserve every `tap_action`, `hold_action`, `navigate`, `call-service`, and `more-info` behavior from the original dashboard.

### 4. Validate zero Tier 3 triggers

Re-run the auditor on the rewritten dashboard:

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py path/to/rewritten-dashboard.yaml
```

Confirm:
1. Exit code is `0` (**0 Tier 3 cards** across every view).
2. No deep `card-mod` warnings remain that would break layout readability.
3. No real secrets, tokens, or personal credentials were written into shared repo files.

### 5. Visually verify

If a device or emulator is available, open the rewritten dashboard in Glassworks with Vitro enabled and check it. Turn Vitro on under `Settings → Home Assistant & dashboard → Vitro (Beta)` (on the panel or on its Manage page) and tap **Restart now**, or start the app with the developer extra `--ez vitro true`, which restarts it at once. Then check:
- Visual parity against the original dashboard at the target frame's real aspect ratio (portrait for mirrors, 2:1 `1440×720` for S1 Plus, 16:10 for docked tablets).
- **Settings → Home Assistant & dashboard → Vitro details** says **Native** for every view (or the Manage page's **Engine** tile says **All native** for the view on screen). Vitro details lists subviews and views hidden from the panel's user only while they're on screen, so open each of those too.
- `adb shell ps -A | grep -E 'sh\.edm\.s1kiosk|dev\.glassworks\.(generic_android|shelly_xl)'` (the S1 app's id, the generic app's, which its legacy build extends with `.legacy`, or the Shelly Wall Display XL app's) shows the app's main process first; then read the rest: **no GeckoView content process (`:sandboxed_tab…`, or `:tab<n>` on the legacy build) and no `:gpu` process** may be running. On Android 6 and 7, use plain `ps`.
