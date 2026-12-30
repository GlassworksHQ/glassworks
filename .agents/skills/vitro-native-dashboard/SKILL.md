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
| HA's Home panel (`/home`) | Draws the overview, Media players, area views and Other devices when all their cards are native. Edit area and Assign area open HA's own dialogs. Recovery mode opens in HA. |
| Any other strategy (Areas, Map, a custom strategy) | Opens in HA's frontend |

So before rewriting a dashboard the user never customized, check it on the panel first (step 5): it may already have no Tier 3 views. The auditor and the site checker can't see generated cards. They refuse a dashboard-level `strategy:`, and they report a view-level `strategy:` as `TIER 3 [HA FRONTEND]`, also for `original-states`, which the engine generates. Only the panel's report is right for these.

Use this workflow to rewrite an existing dashboard into a **Vitro-native** dashboard and theme that keeps the same visual layout, aesthetic, entities, and actions, with the goal of **zero Tier 3 triggers**. Vitro is in beta, and the auditor and the site checker follow its routing rules but can't promise how a given panel draws: a clean audit means the dashboard should stay native, and the panel check in step 5 is what confirms it.

Sometimes those goals conflict. A custom JS panel can do something no native card does (a drawn animation, its own interactions, a layout no grid reproduces). When no supported card can faithfully replace part of it, say so to the user: name what would be lost and let them choose between dropping that behavior and keeping that one card as a Tier 3 island. Don't remove the island silently and don't claim the rewrite is faithful.

For anything else on a panel (its health, logs, settings and updates), read <https://www.glassworks.dev/agents/panel.md>.

## Quick check, without a panel or any tools

Glassworks' website can check a dashboard and answer in JSON: the verdict, each view, and every card that needs a browser view, with the reason.

**This sends the dashboard to Glassworks' server.** It's checked and forgotten, not stored or logged. Ask the user first, and take out passwords, tokens and private addresses. If they'd rather not send it, use the auditor below, which checks it on this computer.

```sh
curl -sS --data-binary @dashboard.yaml https://www.glassworks.dev/api/vitro/check
```

`verdict` is `native`, `not_native`, `check_on_panel` or `incomplete`. Read each view's `mode_by_limit` for the panel at hand: `"12"` for more than 2 GB of memory, `"6"` for 2 GB, `"4"` below about 1.5 GB. `curl https://www.glassworks.dev/api/vitro/check` explains the rest. It uses Vitro's newest rules, so if there's a panel, trust the panel's own report (step 5). It doesn't fill in template code such as `lovelace_gen`'s: export the finished dashboard first (step 1).

## Bundled Zero-ADB Tools (`scripts/`)

Everything needed to inspect a house, audit against the panel's exact Vitro commit, preview/test interactions safely in a browser at exact panel dimensions, and verify live on the wall panel over LAN HTTP is bundled inside this skill's `scripts/` folder—**no `adb`, no Android SDK, no Gradle, and no Android emulator required**:

- `scripts/panel_manage.py` — talks to the panel's local Manage HTTP API (`http://<panel-ip>:8099/manage/api/`): reads `display` (`width × height`), `git_commit`, and structured Vitro `engine` per-view verdicts (`info`), audits against the panel's exact `git_commit` by fetching only that commit's static JSON compat manifests and running the local trusted auditor (`audit`), reloads the panel (`reload`), captures live JPEG screenshots (`screen`), and enrolls a scoped `gwc_...` client token (`enroll`). *(If the panel runs Glassworks' MCP Server shard, `panel_capabilities`, `panel_diagnostics`, and `panel_health` expose the exact same `git_commit`, `display`, and `engine` payloads directly.)*
- `scripts/ha_snapshot.py` — read-only Home Assistant inspector (supports both HA MCP HTTP webhooks and HA REST API): exports a sanitized `states.json` snapshot (tokens scrubbed) and a Markdown inventory of rooms, lights, offline entities, and recent usage. With `--dashboard`, it also saves one dashboard's config as Home Assistant finished it.
- `scripts/audit_vitro_dashboard.py` — static Vitro compatibility auditor (Vitro draws everything = exit `0`, some cards open in browser views or in Home Assistant's own page = `1`, can't be verified = `2`).
- `scripts/vitro_sim.py` — local `127.0.0.1` Home Assistant Lovelace sandbox that serves any custom `--dashboard` + `--states` + `--theme` + `--local-dir` through HA's real pinned Lovelace frontend, with `/sim/status`, `/sim/calls`, `/sim/state`, and `/sim/reset` endpoints so you can visually preview and test taps/day-night/offline states in a browser without ever touching real devices.

## Workflow

### 0. Check the target panel over LAN HTTP (zero `adb`)

If a Glassworks panel is reachable on the LAN, inspect it first via Manage API (or via the MCP shard's `panel_capabilities` / `panel_diagnostics` tools):

```sh
# Optional one-time scoped client enrollment (approve in Manage -> Security):
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py enroll \
  --panel http://192.0.2.40:8099 --scopes diagnostics --token-out ~/.config/glassworks/panel.token

# Read exact screen pixels, build git_commit, and current Vitro engine state:
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py info \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token
```

`enroll` prints a code and then waits up to 5 minutes. Run it in the background, and right away give the user the code and the address it prints. They approve it there as a Home Assistant administrator. `diagnostics` is enough for `info` and `audit`. Ask the user before you add `screen` (for `screen`, live screenshots) or `actions` (for `reload`) in step 5: the script asks for all three unless you pass `--scopes`.

Note the panel's `display` (`width × height` and `density`) so you design and preview at its exact aspect ratio, and its `git_commit` so step 4 audits against the exact Vitro rules running on that panel (not just `main`).

### 1. Back up, snapshot the house, and audit the current dashboard

Never overwrite a user's active dashboard without preserving a backup or writing to a new dashboard slug first (for example, `home-vitro` alongside `home`, and switching only the panel's `select.*_dashboard` entity).

Pull a read-only sanitized entity snapshot (via HA MCP webhook or HA REST) so you can design from real entities and simulate offline safely:

```sh
# Via HA MCP webhook (store URL in a secret file):
python3 .agents/skills/vitro-native-dashboard/scripts/ha_snapshot.py \
  --mcp-url-file /path/to/ha-mcp-url.txt --out states.json --summary entities.md

# Or via HA REST API:
python3 .agents/skills/vitro-native-dashboard/scripts/ha_snapshot.py \
  --ha-url http://homeassistant.local:8123 --token-file /path/to/ha.token \
  --out states.json --summary entities.md
```

**If the dashboard is a YAML file or has template code in it** (`# lovelace_gen`, `{% macro %}`, `!include`), the config Home Assistant finished is the most exact source. Save it, then audit and preview that copy (read-only; `--dashboard` is the first part of the dashboard's path, `lovelace` for the default one):

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/ha_snapshot.py \
  --ha-url http://homeassistant.local:8123 --token-file /path/to/ha.token \
  --dashboard home --dashboard-out finished.json
```

- Can't get it? Audit the file itself. The auditor follows `!include` inside the dashboard's own folder and names what it can't know, such as `!secret` and files elsewhere. It doesn't fill in templates. For a template, or when a part is missing, it exits `2`. That isn't a pass: tell the user what wasn't checked. The user can also paste a `lovelace_gen` dashboard into the [site's checker](https://www.glassworks.dev/vitro#vitro-check), which fills in its macros in the browser. `vitro_sim.py` always needs the finished config.
- That copy is only for checking. The template stays the source: tell the user which macro or line to change, and never replace their template with the filled-in version unless they ask for it.
- Home Assistant fills in `!secret` values too. The script redacts the ones it can recognize, so treat `finished.json` as private: don't commit it or quote it.
- With a panel, `panel_manage.py info` already gives the true answer for each view, because the panel gets the finished config.

Run the auditor on the existing dashboard YAML or storage JSON (using `panel_manage.py audit` when you have the panel's `git_commit` so it uses that exact commit's rules):

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py audit \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token path/to/dashboard.yaml
# Or offline with the bundled auditor (or --commit <sha>):
python3 .agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py path/to/dashboard.yaml
```

The auditor routes cards the way the engine does and prints every view with its cards and who draws them, each `BROWSER VIEW` card (it opens in a small browser view of its own) and each `HA PAGE` card (its whole view opens in Home Assistant's own page) with the reason, and a `WARN` line for each card-mod part Vitro leaves out. Those cards still work, and use more memory. A view with more than 12 `BROWSER VIEW` cards opens in Home Assistant's own page as a whole (more than 6 on a 2 GB panel, 4 below about 1.5 GB). The auditor exits `0` only when Vitro draws **every card itself**.

On `custom:mod-card`, the auditor checks the card’s own CSS properties against Vitro’s published lists. It may flag complex selectors and placement that depends on classes or templates. On other cards it checks selectors, sheet paths, at-rules, border images and animations. An unused keyframes definition is fine. For a property-level verdict on other cards, paste the dashboard into the site's checker at <https://www.glassworks.dev/blueprints#vitro-check> (it runs in the browser and uses the engine's full rules), or read the panel's own report (`panel_manage.py info`, MCP `panel_diagnostics`, or **Vitro details** on Manage / panel settings).

### 2. Inspect any custom JS cards being replaced

If the dashboard uses a custom JS panel card (for example a `.js` file under `/config/www/` loaded as a Lovelace resource, or an inline `data:` module):

1. Read the JS source to inventory:
   - **Visual style:** background color (often `#000000` on a two-way mirror), card fill (`rgba(...)` glass, solid, or transparent), border color/width/radius, shadows, typography hierarchy, and accent colors.
   - **Dynamic behavior:** presence-triggered fading or hiding, conditional sections, entity counts, formatted templates, and tap/hold actions.
   - **Layout structure:** column counts, full-width vs half-width cards, portrait vs 2:1 landscape fit.
2. Check [references/card-migration-map.md](./references/card-migration-map.md) for the exact Tier 1 and Tier 2 native equivalents, and [references/picture-elements-and-assets.md](./references/picture-elements-and-assets.md) if building an illustrated `picture-elements` floorplan/house view.

### 3. Rewrite layout, cards, and theme natively

Follow these rules strictly to keep every card off GeckoView:

- **Use ONLY Tier 1 core cards and Tier 2 native HACS cards, within their native options.** Check the supported types, feature styles and fallback reasons in [references/card-migration-map.md](./references/card-migration-map.md).
- **Replace custom layouts with HA Sections (`type: sections`).** Check the [column limits](./references/card-migration-map.md#views-and-conditions) for `max_columns` and `column_span`. Use `grid_options`, `grid`, `horizontal-stack`, `vertical-stack`, and `heading` instead of full-screen custom panel JS. A sections view's `header` and `sidebar` draw natively; its `footer` doesn't. `custom:layout-card`, `custom:stack-in-card`, `custom:vertical-stack-in-card`, `custom:swipe-card` and `custom:mod-card` render natively too, so an existing one can stay.
- **Replace JS presence/mode switching with native `visibility:` conditions.** Both sections and individual cards support [visibility conditions](./references/card-migration-map.md#views-and-conditions). Use fixed `HH:MM` times for `time`. A `location` condition, or a `time` that reads an entity, sends the view to HA's frontend.
  - For a **presence hold** (for example on a two-way mirror, where a motion or presence sensor clears quickly): back the visibility condition with a Home Assistant `binary_sensor` / `input_boolean` or template helper with a `delay_off` (HA stays the brain, so no custom JS timer is needed).
  - Put the full room-empty layout in sections with `visibility: [{ condition: state, entity: binary_sensor.<presence_helper>, state: "off" }]`, and the slim occupied status strip in a section with `state: "on"`. Use the user's own helper; `binary_sensor.<presence_helper>` is a placeholder.
- **Replace custom HTML/CSS styling with a native HA YAML theme.** Vitro resolves `modes.light`/`modes.dark`, `var(--...)` chains, hex/`rgb()`/`rgba()`/`hsl()`, `linear-gradient(...)`, `radial-gradient(...)`, `url(...)` backgrounds, `ha-card-border-*`, `ha-card-box-shadow` and `--state-<domain>-active-color` in themes. Put a background image in the theme's `lovelace-background`: a view's own `background:` with a `url()` (or in its object form) sends the view to HA's frontend.
- **Keep card-mod on the card itself.** On any card, Vitro draws a `ha-card { }` / `:host { }` rule with backgrounds (colors and linear gradients), solid borders, `border-radius`, `box-shadow`, `opacity`, `padding`, `margin`, `height` (`auto` or `100%`), `box-sizing`, `font-family`, and a card pinned with `position: fixed` or `absolute` (its offsets and width in px, rem or %, centered with `left: 50%` plus `transform: translate(-50%)`, or stretched with `left` and `right` and no width). Such a rule can stand in an `@media` with `min-width`, `max-width`, `min-height` or `max-height` in px, or `orientation`. Built-in cards also draw a solid side border (`border-left: 4px solid ...`), except the iframe card, and so do Mushroom's cards and `custom:mod-card`; on any other custom card a side border still falls back. The built-in `tile` and the Mushroom entity, light, fan, cover, person, media player, lock, alarm control panel, vacuum, humidifier, number and select cards honor card-level `font-size`. Mushroom 5 sets its own text sizes on `custom:mushroom-template-card`, so `font-size` on `ha-card` has no effect there. A stack's `:host` takes `padding` and `margin`, and `--vertical-stack-card-gap`, `--horizontal-stack-card-gap`, `--stack-card-gap` and `--grid-card-gap` are read on any card. So are Home Assistant's `--ha-card-header-font-family`, `--ha-switch-*` colors, `--ha-slider-thumb-color`, `--ha-heading-card-title-color` and `-font-size`, and a tile's `--ha-tile-info-primary-*` and `--ha-tile-info-secondary-*` (`font-size`, `font-weight`, `line-height`, `letter-spacing`, `color`), from a theme or a card_mod. Inside Markdown cards (`ha-markdown$`) and the clock (`hui-clock-card-digital$`), it runs a real CSS cascade. On the clock's date (`.date-container`, `.date`, `.date-line`) it draws fonts, colors, `opacity`, `text-align` and the container's `margin-top`; `text-transform`, padding, borders and a background there aren't drawn, and the audit names them. A Mushroom chip's own `card_mod` draws natively when it only sets `--chip-*` variables. Avoid selectors that reach inside other cards (`ha-card .primary`, `mushroom-shape-icon$`), background images, radial gradients and layered backgrounds on a card, dashed or dotted borders, any other `transform`, `filter`, `animation`, `@media`, `::before`/`::after`, and `color` on cards other than Markdown and the clock. Benign properties (`cursor`, `transition`, `user-select`, `z-index`, `:hover` rules, ...) are ignored and never force a fallback.
- **Fonts carry over.** A theme's `--ha-font-family-body`, a card-mod `font-family` and fonts from a `type: css` Lovelace resource (`@font-face`, Google Fonts) all draw natively. WOFF2-only faces don't: list a WOFF or TTF too.
- **Keep entity IDs, names, and actions intact.** Preserve every `tap_action`, `hold_action`, `navigate`, `call-service`, and `more-info` behavior from the original dashboard.

### 4. Audit against the panel's commit & simulate safely in a browser

Re-run the auditor against the panel's exact `git_commit` (or the bundled auditor offline), then launch the local `127.0.0.1` sandbox with your sanitized `states.json`:

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py audit \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token path/to/rewritten-dashboard.yaml

python3 .agents/skills/vitro-native-dashboard/scripts/vitro_sim.py \
  --dashboard path/to/rewritten-dashboard.yaml --states states.json --audit --port 8091
```

Confirm:
1. Audit exit code is `0` (**0 Tier 3 cards** across every view) and no deep `card-mod` warnings remain.
2. Open `http://127.0.0.1:8091/<slug>/<view>` in a browser sized to the panel's exact `display.width × display.height` (`1024×600`, `1440×720`, etc.) to verify layout, typography, and touch targets.
3. Test dynamic states and sensitive controls (lights, locks, gates, dimmers) safely in memory without touching real devices:
   - Flip day/night or offline entities via `POST http://127.0.0.1:8091/sim/state` (e.g. `{"entity_id": "sun.sun", "state": "below_horizon"}` or `{"entity_id": "light.living", "state": "unavailable"}`).
   - Tap controls in the browser and verify recorded calls via `GET http://127.0.0.1:8091/sim/calls` and `GET http://127.0.0.1:8091/sim/status`.
   - Reset anytime with `POST http://127.0.0.1:8091/sim/reset`.
4. No real secrets, tokens, or personal credentials were written into shared repo files.

### 5. Verify live on the panel over LAN HTTP (zero `adb`)

Save the new dashboard under its own slug in Home Assistant, make sure Vitro is turned on (**Settings → Home Assistant & dashboard → Vitro (Beta)**), reload the panel, and verify directly through the Manage API (or MCP `panel_diagnostics` + `panel_screen`):

```sh
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py reload \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token

# Fails with exit code 2 if any view has a GeckoView island or HA frontend fallback:
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py info --require-native \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token

# Capture a live JPEG screenshot from the panel over LAN HTTP:
python3 .agents/skills/vitro-native-dashboard/scripts/panel_manage.py screen \
  --panel http://192.0.2.40:8099 --token-file ~/.config/glassworks/panel.token --out live-panel.jpg
```

Open every view (including subviews) and confirm `engine.views` reports `mode: "native"` and `island_count: 0` on all of them. *(For Glassworks engine developers testing unreleased local builds on an Android emulator or USB device, `adb logcat -d Glassworks.Vitro:I` and `adb shell ps -A` remain available as an optional developer fallback, confirming no `:sandboxed_tab…` / `:gpu` GeckoView process starts.)*
