# Vitro parity harness

The harness checks how closely Vitro draws each card compared with Home Assistant. Home Assistant's own render is the spec, and the harness turns "looks off" into a list. It has two halves, and each judges what it can see truly:

| | Host harness (this computer) | Device run (one Android emulator) |
|---|---|---|
| What draws HA's side | HA's frontend in headless desktop Chromium | HA's frontend in GeckoView, the web engine the panels run |
| What draws Vitro | `VitroView` under Robolectric, with the host's font rasterizer | Vitro itself, with Android's HWUI, Skia, Minikin and Roboto |
| At what size | each panel's CSS size and density (`frames.json`) | one canvas, every card at four card widths: 150, 324, 498 and 672 CSS px |
| What it judges | **structure**: card bounds and slot counts, texts Vitro leaves out, font sizes, taps on controls HA disables, accessibility, transitions | **how a card looks**: ink, shape, the visible text exactly (characters, ellipsis, lines), text weight and width, size |
| Known differences | `open.json` (bugs) and `baseline.json` (structural drift) | `device-known.json`: real Vitro bugs only, each check linked to its issue |
| On CI | `app-tests` and `vitro-parity-generated`, three shards | `vitro-parity`, twelve shards |

Why the split: what matters is that a card renders the same in Vitro as in Home Assistant, whatever the device, and only Android can show what Vitro draws on Android. Desktop Chromium against Robolectric can't tell a Vitro bug from how two hosts rasterize text (Robolectric's text came out 7–16% heavier than any device draws it, and Chromium cuts long text by its own rules), so the host no longer judges pixels, colors or text rendering, and nothing is excused as platform drift. Neither half is tied to a panel or an Android version: the device run draws on one emulator image that runs reliably, and its widths come from where card layouts change, not from any frame ([On the device](#on-the-device)).

The host harness renders every case in a corpus twice:

- **Home Assistant:** HA's real frontend, the build the harness pins (HA 2026.12's), served by a fake Home Assistant that answers from the case's own made-up fixture (see [Where Home Assistant comes from](#where-home-assistant-comes-from)), in headless Chromium at the panel's CSS size and density, with card-mod loaded before the dashboard (as `frontend: extra_module_url` does) and the kiosk's header hidden. A panel with a touch screen (`"input": "touch"` in `frames.json`: the S1 and the tablet) gets a touch screen in Chromium too, so HA's page has the coarse pointer it has on the panel; the Mirror has none.
- **Vitro:** `VitroView` under Robolectric's native graphics, at the same size and density, fed the entity states HA's page held when it drew the reference, HA's themes, the templates HA rendered, and the history and statistics HA's graphs got.

It then compares each card's structure: the card's bounds and slot count, and every text HA drew (found in Vitro's views or not, and at what font size). It writes a report with HA, Vitro and a pixel diff side by side, for a person to look at, and fails when a card's structure drifts past its threshold. The pixel diff is shown, never judged.

## Commands

```sh
tools/vitro-parity/run.sh                    # compare with the committed references: no HA, no device (CI runs this)
tools/vitro-parity/run.sh --refresh          # capture new references from the fake HA, then compare (no real HA)
tools/vitro-parity/run.sh --local --refresh  # the real dashboards, from a local corpus that never enters the repo
tools/vitro-parity/run.sh --refresh --ha 2026.11  # the cases that keep HA 2026.11's references ("ha": "2026.11")
```

`run.sh` without `--refresh` is the same test CI already runs in `./gradlew test`:

```sh
./gradlew :engine-vitro:testDebugUnitTest --tests '*VitroParityHarnessTest*'
```

Options: `--frames s1,tablet`, `--cases tile-light,clock`, `--out <dir>`, and `--update-baseline`, which rewrites `baseline.json` with the drift found now. `-PvitroParitySkip=s-*,x-*` leaves cases out (CI's app-tests leaves the generated ones, `s-*,x-*,t-*`, to the `vitro-parity-generated` job, which runs beside it). `-PvitroParityShard=i/n` runs shard `i` of `n` of the selected cases: the cases whose id's CRC-32 is `i` mod `n` (Python's `zlib.crc32(id.encode()) % n`), so every case is in exactly one shard and a new case never moves another. `vitro-parity-generated` runs in three such shards side by side. The Gradle properties behind them are `-PvitroParityFrames`, `-PvitroParityCases`, `-PvitroParityOut`, `-PvitroParityUpdateBaseline=true`, `-PvitroParityLocal=<dir>` and `-PvitroParityCollect=true`.

The capture tool's helpers (options, asset paths, scrubbing, which cards are slots) have their own tests, which need nothing but Node: `npm test --prefix tools/vitro-parity`. The fake HA's parity home, the corpus's fixtures and the state matrix have theirs in Python: `python3 -m unittest discover -s tools/vitro-parity/test`.

The report is `engines/engine-vitro/build/reports/vitro-parity/index.html`, with `report.md` and `report.json` next to it for scripts and issues. When the harness fails in CI, `summary.py` writes the failing cases into the job's summary, each with where its HA | Vitro | diff strip sits in the uploaded report (GitHub's summary doesn't show images it doesn't host). `report_issues.py` files the differences as issues, one per family of cases with one cause ([Filing issues](#filing-issues)). For an issue by hand, attach the strip itself: `gh issue create … --attach "$(python3 tools/vitro-parity/summary.py <report dir> --strip s1/<case>)#HA, Vitro and the diff"`.

## Where Home Assistant comes from

The committed corpus never depends on anyone's real Home Assistant. `capture.mjs` starts Clarity's fake HA (`tools/perf/fakeha.py`) on 127.0.0.1 with this folder's home module, `fakehome.py`, and drives it case by case:

- **HA's frontend** is the harness's own pin, `frontend_pin.py`: the `home-assistant-frontend` wheel of each HA release it keeps (2026.12's 20261125.1 by default, and 2026.11's 20261028.5), fetched and checked by SHA-256 with Clarity's code (`tools/perf/hafrontend.py`) and cached in `~/.cache/glassworks-perf`. It is kept apart from Clarity's pin, which only moves when Clarity's grades may change. `GW_VITRO_PARITY_HA` selects the release; the fake reports its core release (`2026.12.0b2`, `2026.11.0`) and answers with that release's texts, icons and data shapes, and Vitro draws each case for the version its reference records. A case marked `"ha": "2026.11"` keeps an older release's references: `run.sh --refresh --ha 2026.11` captures those cases, and a refresh of the default release leaves them alone. The capture and `locale-data.mjs` refuse `GW_PERF_FRONTEND` (a test's stub), so a reference is never labelled with a frontend it wasn't drawn by. To move the default, add the release to `frontend_pin.py` and `hacore.py`, run `hacore.py` and `locale-data.mjs` for it, set `DEFAULT`, then a full refresh. It ships its own Roboto (`/static/fonts/roboto/`), which the fake serves as HA does and every captured page gets as a font from its first script.
- **Inter** is pinned the same way, for themes that name it (the Vitro Glass theme does): every captured page gets the variable Inter 4.001 that Vitro draws with, the file the app bundles (`core/src/main/res/font/inter.ttf`), checked by SHA-256 before it's used. Without it, the page would take whatever Inter the capture host has installed, and a static Inter collection draws every weight under 400 as Inter Thin.
- **Each case's fixture** (the `fixture` block of `corpus/<case>.json`) is everything HA would know: entity states, the entity, device and area registries, users, history, statistics, to-do items, logbook entries, forecasts and calendar events. Before each case the capture hands it to the fake, and the page loads afresh.
- **The shared inputs** come from `home.json`: the fixed instant every page and Vitro's clock show, the config (time zone, units), the themes and the signed-in user.
- **HA core's words and icons** for states ("Heat/Cool", "Armed away") come from `hacore-2026.12.0b2.json`, which `hacore.py` cuts from the `homeassistant` wheel of the same release (pinned by SHA-256), along with the attributes an unavailable entity keeps (see [Transitions](#transitions)). Run it again for a newer HA, with Python 3.12 or newer.
- **Templates** (Markdown, Mushroom, conditions) are rendered by the fake with jinja2 and the HA helpers the corpus uses (`states`, `is_state`, `state_attr`, `now`, …). A template that needs a helper the fake lacks fails the case's capture.
- **Visibility conditions** (a conditional card or row, a card's `visibility`) are HA core's since 2026.10: the frontend sends each `state` and `numeric_state` condition, the legacy `{entity, state}` form included, to core with `subscribe_condition` and shows the card as core last answered. The fake answers as core's `handle_subscribe_condition` does. It checks the condition on the states it serves now and keeps the subscription open. Each state change (a transition, or a service call that flips a light) checks it again and sends a new answer only when the answer changes. It checks `state`, `numeric_state`, `template`, `and`, `or` and `not`, and answers any other kind with an `error` event, as core does with a condition it can't check.
- **Community cards** are Lovelace resources at `/hacsfiles/`, as HACS serves them: Mushroom, card-mod, stack-in-card, layout-card, auto-entities, mini-graph-card, mini-media-player, Bubble Card, vertical-stack-in-card, bar-card, clock-weather-card and modern-circular-gauge. `cards.json` pins each one's release, its license and the SHA-256 of every file it loads, and `cards.py` downloads them into `~/.cache/glassworks-perf/cards` on first use. They're never committed. A card pinned `on_demand` (Better Thermostat UI, which is AGPL-3.0 and bundles its own Mushroom elements, and battery-state-card, scheduler-card and calendar-card-pro, for the island checks) is served at `/hacsfiles/` too but isn't a Lovelace resource, so no case's page loads it unless a probe adds it.

Templates render in jinja2's sandbox: the fake listens on 127.0.0.1, but anything that reaches its port may send one. The fake logs any WebSocket command it doesn't answer, and the capture lists them at the end: a newer frontend or card that asks for something new can't pass unnoticed.

### Fixtures

A fixture uses HA's own shapes, so a new case is mostly copied from another:

```json
"fixture": {
  "states": { "light.desk_lamp": { "state": "on", "last_changed": "-35m", "attributes": { "brightness": 166, "friendly_name": "Desk Lamp" } } },
  "entities": [{ "ei": "light.desk_lamp", "pl": "zha", "tk": "light", "di": "dev-desk-lamp", "np": "device" }],
  "devices": [{ "id": "dev-desk-lamp", "name": "Desk Lamp" }],
  "history": { "sensor.living_room_temperature": { "wave": { "min": 19.6, "max": 23.4, "period": "24h", "step": "10m", "decimals": 2 } } }
}
```

| Key | What |
|---|---|
| `states` | Entity id → `state`, `attributes`, `last_changed` (and `last_updated`), like HA's state objects |
| `entities`, `devices`, `areas`, `floors`, `users`, `persons` | The registries: `entities` in `list_for_display`'s short form (`ei`, `pl`, `di`, `ai`, `np`, `en`, `ic`, `tk`, `dp`), the rest as HA lists them. `np: "device"` puts the device's name before the entity's own, as HA does for an integration's entities; without it HA shows the entity's own name alone, which Vitro doesn't do yet, so every corpus entry on a device sets it |
| `history` | Entity id → `wave` (`min`, `max`, `period`, `step`, `decimals`, `quantum`, `phase`: a value sampled at each step), or `points`/`steps` (`[[time, state]]` or `[[time, state, attributes]]`). One timeline: the entity's live state, last change, last update (and a series' own attributes) come from the series at now, and statistics are computed from the same series for entities with a state class. After editing a series, run `python3 tools/vitro-parity/fakehome.py sync` so the fixture's `states` say the same (a test checks it) |
| `todo`, `forecast`, `calendar` | Entity id → items; → `{daily: [...]}`; → events (`summary`, `start`, `end`) |
| `logbook` | Entries as HA's `logbook/event_stream` sends them, with `when` as a time |
| `release_notes` | Entity id → an update entity's release notes in Markdown, as `update/release_notes` answers |
| `user_data` | The signed-in user's frontend profile, by key: `{"language": {"language": "de", "number_format": "decimal_comma", "time_format": "24"}}` (HA's `frontend/get_user_data`, which the page subscribes to). The fake answers translations in that language, with English for every key it lacks, as HA core does (German and French are in `hacore-<version>.json`: `LANGUAGES` in `hacore.py`). The reference records the profile as `locale`, and Vitro draws the case with it. Without it the user has no profile: English and HA's defaults |
| `admin` | `false` signs the page in as a user who isn't an administrator (the same user, `is_admin` off), for what HA shows such a user: its error and warning cards' icon alone. The reference records it as `user`, and Vitro draws the case for the same user. Without it the user is the home's owner and an administrator |
| `templates` | Not needed: the fake renders templates itself |

Times are relative to `home.json`'s "now", so a capture is the same on any day: a number is seconds from now, `"-2h30m"` an offset, and a string `"@-2h"`, `"@D+1"` (a local date) or `"@D+1 14:30"` (a local time) is resolved where HA would send a date. A fixture's own pictures (album art, a person's photo) sit in `fixtures/images/`, drawn by `fixture_images.py`.

## What a refresh does

1. Real HA only (a local corpus): `capture.mjs prepare` saves the corpus to one dashboard, `vitro-harness` (admin only, hidden from the sidebar), as one sections view per card. It's the only thing the harness writes to Home Assistant: it never changes an entity or another dashboard. Each save is marked (`glassworks_vitro_harness` in the config), and a `vitro-harness` dashboard the tool didn't make (not hidden and admin-only, or a config without the marker) stops the run instead of being overwritten. One exception: a config saved by an older version of the tool, before the marker, is still taken as the tool's own when it's titled `Vitro harness` and every view path is a corpus case ID. Such a config is replaced.
2. A collect run of the Robolectric test lists the templates Vitro asks Home Assistant to render for each case (Markdown content, Mushroom fields, card-mod sheets). They differ from the frontend's own, so they're rendered separately.
3. `capture.mjs capture` opens each case on each panel, waits until two screenshots in a row are identical, then crops the card plus 8 CSS px around it (a view case keeps the whole page). A view's card slots are its top-level cards: a Sections view's grid cells, and in any other view each card that sits in the view and in no other card (`lib/slots.mjs`). A stack is one slot and its rows aren't slots of their own, as Vitro counts them, so the two sides' cards pair up in order. It records the card's bounds, the text runs and their fonts (`lib/texts.mjs`: a run belongs to the slot where it shows, so a name its card cuts with an ellipsis isn't also filed under the card beside it, and the comparison looks for each run only where Vitro's text shows in the same slot), and the states of the entities the card reads, taken from the page's own `subscribe_entities` stream, so they're exactly what HA drew. It also records the templates Vitro asked for, rendered right then. The images HA drew in the card (an `<img>`, an SVG image or a CSS background inside the card, read from the rendered page) go into `assets/` when HA loaded them from its own `/local/` or `/static/`, so nothing is guessed from configs or Markdown. For the committed corpus, only `/static` is allowed. If Vitro later asks the fixture server for an image the capture didn't save, that case fails as a missing input instead of counting as drift. Along with the states, it saves the display data Vitro reads live from HA for those entities, so Vitro formats values the way HA does (display precision, icons, state labels, device names). That data is the entity registry's display entries, their devices' names, the areas the case's area cards name (name, icon, picture, temperature and humidity sensors), and the icons and English state labels of their domains and integrations. It's cut down to what Vitro reads, and HA's device ids are replaced by `device-1`, `device-2` and so on. Every page gets HA's own Roboto (its `/static` files, kept in memory) and the app's Inter before HA's code runs, as a panel has Roboto as a system font: HA's font face asks for `local("Roboto")` first, and on a capture host without it HA's charts would measure their axis labels in the fallback font while the web font loads. The page's clock is frozen at `home.json`'s instant (a real HA's: the most recent 10:08 in its time zone), and Vitro's clock, its relative times, media progress and graph windows read that same instant (`VitroCardContext.now`). Graphs get the same treatment: the capture records every `history/*` and `recorder/*` call the card's page makes (and the REST history mini-graph-card reads), with what came back (the reference's `ws`), and Vitro's cards get those answers for the same calls at the same instant. A call of Vitro's that matches none of HA's, field for field (its times included), fails the case: Vitro asked for other data than HA drew.
   The capture writes nothing until every selected case has succeeded. Then the references, their images and `refs/shared.json` (HA's version, config and themes) are written together. A refresh of only some cases (`--cases`, `--frames`) stops if HA's shared inputs changed since the last full refresh: the references it leaves alone were drawn with the old ones.
4. The comparison run writes the report.

A local corpus's real HA comes from `~/.t3/glassworks-m1/vitro-parity/ha.json` (`{"origin": …, "token": …}`, or `VITRO_PARITY_HA=<file>`). The token and origin are never printed or written.

## Corpus

| Path | What |
|---|---|
| `engines/engine-vitro/src/test/parity/frames.json` | The panels: S1 960×480 CSS at 1.5, Pixel Tablet 1280×800 at 2, Mirror 720×1280 at 1.5, and whether each has a touch screen |
| `…/corpus/<case>.json` | One card per file: `card`, and optionally `title`, `frames`, `dark` (default true), `theme` (a view theme), `span` (section columns), `threshold`, `masks` (CSS px regions relative to the card, each with a `why`; a negative `x` counts from the card's right edge), `more_info` (an entity whose More Info dialog opens over the card's view: the dialog is what's compared, see below), `resources` (Lovelace resources of type `css` from `fixtures/`, see below), `expect` (`{entity_id: state}`: a refresh writes no reference for the case while an entity is in another state, so a case about a light that is on never quietly becomes one about a light that is off), and `fixture` (what the fake HA serves for it, above). A view layout's case has `view_config` (a whole view: a sidebar view, a masonry view, a layout-card view) instead of `card`: it's saved as it is, and compared card by card and as a page. `ha` (a release `frontend_pin.py` pins) marks a case that keeps that release's references, `route` says where Vitro's compat rule sends the case's card on a panel whose Lovelace resources include every community card's script (see [The route key](#the-route-key)), `before` makes it a state change (see [State changes](#state-changes)), `compare: route` checks only that route (a case Vitro hands off, with no reference), `generated` marks a case a generator writes (`matrix.py`, `sweep.py`, `combos.py`, `transitions.py`), `transition` makes it a captured state change (see [Transitions](#transitions)), and `branches` lists the source branch arms a sweep case covers |
| `…/refs/<frame>/<case>.png` and `.json` | Home Assistant's render and what came with it |
| `…/refs/shared.json` | HA's version, the config fields Vitro reads, and the themes |
| `…/home.json` | The fake HA's shared inputs: the fixed instant, the config, the themes and the signed-in user |
| `…/assets/` | Images the fixture server hands Vitro, standing in for HA's `/static` |
| `…/fixtures/` | A case's own pictures (`images/`), stylesheets and fonts, at `/local/vitro-harness-fixtures/` on HA's origin. The capture answers those requests in the browser and adds each sheet to HA's page the way HA loads a `type: css` resource, so nothing is added to Home Assistant. Vitro gets the same files from the fixture server |
| `…/baseline.json` | Known drift per `frame/case`, with a `reason` |
| `…/branches.json` | Every config field each native target's upstream render path reads, and each branch arm on it, from `branches.mjs` (see [The branch sweep](#the-branch-sweep-cases-from-the-upstream-source)) |
| `…/open.json` | Known mismatches per `frame/case`, each with the `owner` of its fix, the `issue` that tracks it, its measures and a `reason` (see [Open bugs](#open-bugs-openjson)) |
| `…/a11y-open.json` | Controls `VitroA11yCorpusTest` finds TalkBack or a keyboard can't use today, each with the issue that tracks it: the test fails on any other, and on a listed one that's fixed |

A local corpus (`--local [dir]`, default `~/.t3/glassworks-m1/vitro-parity/harness-local`) has the same layout. Its cases name a real dashboard view instead of a card, `{"dashboard": "s1-home-vitro", "view": "home", "frames": ["s1"]}`, and compare the whole view: every card slot in order, plus the full page.

### The state matrix and whole dashboards

Hand-written cases show the state someone was fixing, so `matrix.py` generates the rest of the corpus: every card Vitro draws natively, crossed with the entity states its HA or Mushroom source reads (on and off, unavailable, unknown, brightness, color, color temperature, position, percentage, unit, `entity_picture`, a long name), and never with states the card ignores. It writes two kinds of case, each marked `"generated": "tools/vitro-parity/matrix.py"`:

| Cases | What | Frames |
|---|---|---|
| `m-<card>-<state>` | One card in one entity state, or one group of states for the multi-entity cards (`entities`, `glance`, `toggle-group`) and every Mushroom chip type | The S1 only: states draw the same on every frame, and the S1 is the smallest landscape frame, where a cut or a misplaced control shows first |
| `d-<name>` | A whole view: a sections home, a masonry home, a dense Mushroom view, and Bubble Card buttons and separators in a masonry and a sections view | Every frame, because layout bugs show up between cards |

```sh
python3 tools/vitro-parity/matrix.py           # write the generated cases (and delete the ones it no longer makes)
python3 tools/vitro-parity/matrix.py --check   # exit 1 when the committed cases differ from what it makes
python3 tools/vitro-parity/matrix.py --list    # print the case ids
```

After a change to `matrix.py`, run it, then capture the new or changed cases' references (`run.sh --refresh --cases <ids>`). `test/test_matrix.py` checks that the committed cases are what the generator makes and that each has its references. It never overwrites a hand-written case with a generated case's name. When it retires a case, it names it: remove its `open.json` and `baseline.json` entries (and its refs) before refreshing the rest.

### The branch sweep: cases from the upstream source

The matrix covers entity states. The branch sweep covers the card's own options, taken from the upstream source rather than from anyone's idea of which edge cases matter. Two misses on a real dashboard showed why: a Mushroom template card with no `icon` (Mushroom 5.3.0 draws none, Vitro drew a house), and a card inside another with card_mod. The strict compat rule checks which options a config uses, never what a card does when one is left out.

`branches.mjs` reads the render path of every card, row, tile feature and Mushroom chip that `native-options.json` declares, at the harness's own pins: HA's frontend at the build `frontend_pin.py` pins for the default release (its git tag), and Mushroom, Bubble Card, auto-entities, layout-card and stack-in-card at the releases `cards.json` pins. With TypeScript's parser it finds each field of the card's config type that the render reads, and every branch on it, and writes them to `branches.json` with the file and line each came from:

| In the source | Arms |
|---|---|
| `if (x)`, `!x`, `x ? a : b`, `x && …` | left out, a value, `""` for a string, `false` for a boolean |
| `x ?? "d"`, `x \|\| "d"` | left out, the default |
| `x === "lit"`, `switch (x)`, `["a", "b"].includes(x)` | each literal |
| `x.length` | `[]`, a list |
| passed on (to an element or a helper) | left out, a value, empty |
| a union of literals in the type, an editor schema's select options and `default` | each value |

What it reads, and what it doesn't: the reads of the config object (or a local, or a string-keyed getter) in the files listed for each target, the card's own file and the helpers named for it (Mushroom's shared appearance and base card, the clock's digital and analog children, a row's generic row). A branch inside a helper it isn't given (Mushroom's weather icons behind `getWeatherSvgIcon(icon)`) and the layout fields every card has (`grid_options`, `layout_options`, `card_mod`, which the combinations and the dashboards cover) have no arm. Add a helper's file to the target in `branches.mjs` to follow it.

`sweep.py` turns each arm into a case on the S1, `s-<target>-<field>-<arm>`, from a minimal valid config of the target: the card itself, or an entities card holding the row, a tile holding the feature, a chips card holding the chip. Arms that give the same config share one case, which lists them under `branches`. Fields that only change what a tap does (`*_action`) get no case, and neither does a field with no plain value to try. An object or a list whose shape is the card's own (a gauge's `severity`, a picture card's `state_image`, stack-in-card's `keep`) gets its value from `FIELD_SAMPLES`, and one key of an object (`{"keep": {"margin": "$set"}}`) from `SUB_SAMPLES`, joined to the base config's value: each the smallest config that takes the arm's path in the source, added in the order the island census's community sample uses the fields (`tools/vitro-census`). `sweep.py coverage` and the `no sample value` arms show what is left. Each case's `route` is what the compat rule says. A case HA's frontend draws checks its route only and gets no reference (`"route": "frontend"`; the capture skips a generated one). A case Vitro sends to an island is drawn for real (`"islands": true`, see [Combinations and real-shaped dashboards](#combinations-and-real-shaped-dashboards)), so its island's look in HA's frontend is compared too. (`"compare": "route"` remains for a case whose island the harness can't draw.)

```sh
npm ci --prefix tools/vitro-parity              # the tools' packages, TypeScript's parser among them
node tools/vitro-parity/branches.mjs fetch      # clone the sources at their pins into ~/.cache/glassworks-perf/src (once per pin)
node tools/vitro-parity/branches.mjs            # write branches.json (--check: exit 1 when it differs from the sources)
python3 tools/vitro-parity/sweep.py             # write the s-* cases (--check, --list 's-tile-*')
./gradlew :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityRoutes=/tmp/routes.json
python3 tools/vitro-parity/sweep.py --routes /tmp/routes.json   # stamp each case's route
tools/vitro-parity/run.sh --refresh --cases 's-tile-*'          # capture a subset's references (globs work in --cases)
python3 tools/vitro-parity/sweep.py coverage --report engines/engine-vitro/build/reports/vitro-parity/report.json
```

When a pin moves (HA's frontend to a new release, say), run `fetch`, the extractor and the generator again: new fields and new branches become cases by themselves. `test/test_sweep.py` fails while `branches.json` names another frontend build than `frontend_pin.py` pins, or when `native-options.json` or `cards.json` changed since it was written.

`coverage` prints, per target, the arms found in the source, the drawn ones (without tap behavior), those with a case, those whose case matches HA, those handed off, open and failing, and the share of drawn arms that pass. `--report` also takes folders, and reads every `report.json` under them as one run: CI's `vitro-parity-coverage` job merges the three `vitro-parity-generated` shards' results that way and writes the table to its summary.

### Combinations and real-shaped dashboards

`combos.py` writes two more kinds of case, marked `"generated": "tools/vitro-parity/combos.py"`:

| Cases | What | Frames |
|---|---|---|
| `x-<container>-<child>-<mod>-<theme>` | Every container Vitro handles (vertical-stack, horizontal-stack, grid, conditional, stack-in-card, vertical-stack-in-card, layout-card, and a sections grid with no container) × a native child (a tile) and a child Vitro draws in an island (Mushroom's lock card) × with or without `card_mod` on the child (`ha-card { background: none; border: none; }`) × HA's light and dark theme and a named theme of the home's (Vitro Glass) | The S1 |
| `r-<name>` | Dashboards shaped like real tablet and wall-panel homes: chips, a media cluster in stack-in-card, rooms built from Mushroom template cards, a to-do list, camera tiles with features, a subview. Made-up entities; they're for structure, not content | Every frame |

```sh
python3 tools/vitro-parity/combos.py            # write them (--check, --list, --routes FILE as for sweep.py)
```

The island child is drawn for real. A case with `"islands": true` gets every pinned community card's script as a Lovelace resource, as a panel has, so the compat rule builds its islands; Vitro's own island server and bridge serve each island page, headless Chromium draws it at the island's width and the frame's density (`ParityIslands.kt`, `src/test/js/island-shot.mjs`), and the shot is laid over Vitro's render where the island sits. As in the capture of HA's page, the island page's clock stands still at the reference's `now` (so a relative time such as "35 minutes ago" reads the same) and it has HA's own Roboto, the system font an island draws in on a panel. What's compared is then what the panel shows, inside its container, with its card_mod and its theme. The shot waits until the page has settled its card and sent what the panel lays it out by (`getCardSize`, `getGridOptions`), so the island is drawn at the size and in the slot the panel gives it. An island's card that asks HA for its icon data itself (Bubble Card's `frontend/get_icons`) gets what HA gave the page for the case's domains and integrations (the reference's `display.icons`), as HA answers it on a panel. An island whose card draws with HA's elements the page doesn't have reports it (`needsFrontend`, see `frontend-watch.js`), and on a panel its view then opens in HA's frontend: the shot waits for that report, and such a case is reported as drawn by HA's frontend, with the elements in its note, never compared as the island's page. It needs node, the tools' Chromium and the pinned cards, as the island end to end does: CI's `vitro-parity-generated` job sets `GW_VITRO_ISLAND_E2E=1` (on a desk, so does `-PvitroParityIslands=true`), and without either such a case is reported as not drawn.

### Transitions

A static capture draws a card once. Vitro builds a card once and updates it, so some bugs only show after a change: a Mushroom "?" badge that stays after its entity comes back, a number card whose controls stay live while its entity is unavailable. `transitions.py` writes `t-<target>-<change>` cases for every target the sweep has a minimal config for with an entity (on the S1):

| Change | Cases |
|---|---|
| Availability, both ways | `-unavailable-to-available`, `-available-to-unavailable` |
| The entity disappearing and coming back | `-added-to-removed`, `-removed-to-added` |
| The states of a stateful control, from the state matrix (a light on and off, then dimmer; a cover open and closed; a lock locked and unlocked) | `-state-<a>-to-<b>` |

A case's `fixture` holds the states before and its `transition.states` the change (a state as a fixture writes one, or `null` for an entity removed). An unavailable state keeps what HA core keeps when an entity stops being available while HA runs: its domain's capability attributes (a select's `options`, a climate's `hvac_modes` and temperature range, a light's `supported_color_modes`) and the attributes every entity writes (its name, icon, picture, device class, unit and supported features), without its state attributes (a light's brightness, a climate's current temperature). `hacore.py` reads that table from HA core's source in the pinned wheel into `hacore-<version>.json` (`unavailable`), and `test/test_unavailable.py` pins it; `transition.source` lists where its target's upstream render path checks availability or disables a control (`branches.json`'s `availability`). The capture draws the card, has the fake HA push the change (`POST /vitro-parity/transition`, as HA's subscription sends it, then a new answer to each `subscribe_condition` the change flips) and captures after it; the reference also records the states before (`statesBefore`) and the controls HA's card shows and leaves enabled (`controls`). Vitro draws the states before, applies the change the same way, and draws again. Where HA's card disables every control after the change, the harness taps each of Vitro's controls in the card (not the card itself, which opens More Info) and fails on any service call. A known one is listed in `open.json` with the calls it makes (`taps`), and any other call still fails. A change can hide the card, as a conditional card's does when its condition stops holding. The reference then has no card slot and keeps the crop where the card was, so Vitro passes only when it also leaves that place empty.

```sh
python3 tools/vitro-parity/transitions.py       # write them (--check, --list, --routes FILE as for sweep.py)
```

A comparison with HA mixes two questions: whether Vitro updates the card fully, and whether it draws that state as HA does. `TransitionConsistencyTest` answers the first alone. For every transition case it draws Vitro's card through the change and Vitro's card built straight into the new states, and the two must be the same picture; the same holds backwards, from the states after to the states before. An update path that forgets something a fresh bind sets (a color, a disabled control, a warning) fails it whatever HA draws:

```sh
./gradlew :engine-vitro:testDebugUnitTest --tests '*TransitionConsistencyTest*'   # strips in build/reports/vitro-transition-consistency
```

To tell a Gecko quirk from Vitro's on a transition, `debug/firefox-transition.mjs --case <t-case>` draws HA's card on the fake in a headless desktop Firefox, pushes the change and saves both screenshots with what a probe read (by default each `ha-checkbox`'s `disabled` and opacity); `debug/has-disabled.html` is the minimal page for the `:has()` quirk it found ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#the-shopping-lists-checkboxes-geckos-has-inside-a-shadow-root-2026-12-01)). `debug/state-control-ring.py <strip> <width> [<min> <max> <current>]` measures a thermostat's ring and current-temperature dot on both sides of a device strip and prints where GeckoView's layout puts them ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#the-thermostats-ring-a-rounded-clientheight-and-an-svg-drawn-from-a-rounded-origin-1314-2026-12-02)). `debug/firefox-held-clock.mjs --cases <a,b> | --batch <batch.json>` draws a screen's cases in a headless desktop Firefox with the run's content script and samples, every second, where each playing media bar stands, to tell a card that moved from a held clock that crept ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#mini-media-players-bar-and-the-held-clock-1297-2026-12-02)).
To tell a Gecko quirk from Vitro's on a transition, `debug/firefox-transition.mjs --case <t-case>` draws HA's card on the fake in a headless desktop Firefox, pushes the change and saves both screenshots with what a probe read (by default each `ha-checkbox`'s `disabled` and opacity); `debug/has-disabled.html` is the minimal page for the `:has()` quirk it found ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#the-shopping-lists-checkboxes-geckos-has-inside-a-shadow-root-2026-12-01)). `debug/engine-repro.mjs` runs that page and `debug/resize-host.html` (HA's thermostat dial after its entity appears) in headless Chromium and headless Gecko side by side, to tell HA's own bug from GeckoView's ([Transitions the reference draws wrong](../../docs/research/vitro-device-parity.md#transitions-the-reference-draws-wrong-1401-1403-1425-2026-12-02)).

The device run draws the change too ([On the device](#on-the-device)). A transition's screen holds transitions only, and each engine draws the screen's states before, waits for its cards to hold still, and has the fake push the change (`POST /transition` to the run's control server, which posts the screen's changes, merged, to `/vitro-parity/transition`); the capture is taken once the cards drew it. An entity one case changes is on no other case of its screen. Most transitions change the same few entities (one light, in 134 of them), so on the device each transition after the first of an entity gets its own copy under another id (`light.light_on_dimmed_tr2`), renamed in its card, fixture and change (`aliasTransitions` in `lib/batches.mjs`); both engines draw the renamed entity, and only a text that shows the id itself (HA's "Entity not found") reads the new name. The 301 transitions take 20 screens.

### The route key

Since the strict compat rule, a card Vitro draws claims only the options it draws exactly as HA does, and anything else falls back. A case's `route` says where that rule sends the case's card, as a panel would with every community card's script a Lovelace resource:

| `route` | Means | What the harness compares |
|---|---|---|
| `native` (the default) | Vitro draws the card | Vitro's card with HA's |
| `island` | A custom card that goes to its island on such a panel | The committed corpus loads no community scripts as resources, so Vitro's native card is still compared, and its differences usually sit in `baseline.json` |
| `frontend` | Its view opens in HA's frontend | Nothing: HA draws it on the panel too. The case reports a match with a note saying why |

The harness works out the route itself before it renders a case. A case whose route differs from what it says fails, because that's a change in what Vitro claims to draw. An `open.json` entry on a `frontend` case fails too, since nothing would ever check the bug it names.

### State changes

A case with `before` checks what a card has to undo when its entity changes: a badge that has to go, controls that
come back, a "not found" card that gives way. A static case draws the card straight into one state and can't see that.

```json
"before": { "states": { "light.kitchen_pendant": { "state": "unavailable", "attributes": { "friendly_name": "Kitchen pendant" } }, "sensor.attic": null } }
```

Vitro draws the case with the `before` states first (`null`: the entity doesn't exist yet), then with the reference's
states, as HA's subscription would send them, and the second drawing is compared. HA's reference is the case's own
fixture, captured as usual: HA's cards draw a state the same whatever came before it, so `capture.mjs` ignores the key.
Each card family's [source audit](../../engines/engine-vitro/docs/source-audit/README.md) lists its state changes and
the `*-transition-*` cases that check them.

### More Info cases

A case with `more_info` opens HA's More Info dialog for that entity over the card's view, as a tap on the card would (`hass-more-info`), and compares the dialog instead of the card: its surface is the one slot (HA's `<dialog>`, a centered dialog or a bottom sheet as `ha-adaptive-dialog` picks for the window), its texts are the dialog's own, and its PNG is the window as it shows the dialog (never grown or shot full page, because the sheet's height follows the window). Vitro opens its sheet over the same view and crops its surface. The history and statistics calls the dialog makes are recorded and answered like a graph card's. HA's Settings and menu buttons are admin-only pages Vitro's sheet doesn't offer, so the `more-info-*` cases mask them.

### Where HA places a card

Placement comes from code: the masonry view deals cards into columns by `getCardSize()`, and a sections grid sizes each card by its `getGridOptions()` and places it with CSS grid. `layout-probe.mjs` asks HA's frontend, on the fake HA with every pinned card loaded, what a card answers:

```sh
node tools/vitro-parity/layout-probe.mjs engines/engine-vitro/src/test/parity/corpus/r-wall-panel.json --frame s1   # one case as HA lays it out
node tools/vitro-parity/layout-probe.mjs --all                                                                    # every card config: writes layout.json
```

With one case it opens the case's view and prints every card on it (inside stacks too) with its first `getCardSize()` answer (what the masonry view placed it by), the one it gives once drawn, its grid options and where HA drew it. A first answer can depend on timing: `computeCardSize` gives a card 500 ms, and a custom card whose script hasn't loaded yet weighs 1. `--all` takes that race out: once every script has loaded, it makes a new `hui-card` for each card config in the corpus (in views, sections and containers), with the case's states from its reference, puts it on the page (off screen) until its answer holds, and records its settled answers in the corpus's `layout.json`. Settled, a card inside a container has its state object: a container hands `hass` to its cards only once it's on the page, so HA's very first masonry pass weighs a nested Mushroom light without its controls, and every later pass weighs it with them. Vitro matches the settled layout, which a wall panel reaches with any later pass. `HaLayoutAnswersTest` checks Vitro's ports (`HaCardSize`, `HaGridSize`) against every answer, so a port that drifts fails whichever case shows it. Run `--all` again after a frontend pin, card pin or corpus change. It takes a few seconds.

### Can a custom card draw in an island?

`island-check.mjs` renders one custom card in HA's frontend on the fake HA, with its pinned script from `cards.json`, and lists the custom elements it draws with that an island page lacks: HA's own elements that are neither the card's nor among the island's stand-ins. The island page finds such elements itself when the card draws (`frontend-watch.js` in the engine's resources) and sends `needsFrontend` over its bridge, and Vitro sends the card's view to HA's frontend. This tool shows what HA's side draws with. It writes nothing.

```sh
node tools/vitro-parity/island-check.mjs <case.json> --card better-thermostat-ui-card [--frame tablet] [--shot out.png]
```

`island-probe.mjs` runs the other side: the island page Vitro would serve for the card (written by `IslandPageDumpTest`), with the card's pinned script and the island's bridge answered by the probe, and reports what the card drew, which elements it found undefined, and what it sent over the bridge (a `needsFrontend` when the card draws with HA elements the island lacks). Example cases are in `island-cases/`: Better Thermostat's cards, battery-state-card, scheduler-card and calendar-card-pro (pinned `on_demand`), and made-up cards (`test-*.json`, with their script in `island-cases/cards/`) that need no fake HA. A case with `"grid": {"height": 120}` gets the island page of a sections grid's own card (hui-card's `layout = "grid"` and a slot that many CSS px tall), as `mushroom-lock-grid-card-mod.json` does.

```sh
./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' -PvitroIslandCase=$PWD/tools/vitro-parity/island-cases/better-thermostat-mini-climate.json
node tools/vitro-parity/island-probe.mjs tools/vitro-parity/island-cases/better-thermostat-mini-climate.json [--click x,y] [--shot out.png]
```

`island-probe.mjs` also takes `--eval '<function>'` (called in the page with the card's element) and `--snapshot-delay ms` (the card draws once with no states first). `island-before.sh <commit> <case.json> [-- probe options]` runs the probe on the island page as an older commit served it, in a throwaway worktree it removes after, to reproduce what a card drew before a fix.

`test/island-detect.e2e.test.mjs` runs every made-up case and checks that only the ones that draw an HA element the island lacks send `needsFrontend`. It needs their pages and Chromium, so CI's Node step skips it (the watch's logic runs there in `test/island-frontend.test.mjs`, against a fake DOM):

```sh
./gradlew :engine-vitro:testDebugUnitTest --tests '*IslandPageDumpTest*' -PvitroIslandCase=$(ls $PWD/tools/vitro-parity/island-cases/test-*.json | paste -sd, -)
GW_VITRO_ISLAND_E2E=1 node --test tools/vitro-parity/test/island-detect.e2e.test.mjs
```

`island-probe.mjs` also takes a case's `"in_stack": {"background": false, "border_radius": false}`: the card is one a stack-in-card holds, with those `keep` options, and the probe tells the page so as Vitro does for an island in a native stack-in-card. `island-cases/mushroom-media-card-mod.json` is such a card, with card-mod and Mushroom as its resources: its `ha-card` should come out transparent, square and borderless, as HA draws it. `test/island-cardmod.e2e.test.mjs` checks that, alone and in a stack, behind `GW_VITRO_ISLAND_E2E=1` like the detection test (it needs the page, the fake HA and the pinned cards).

`--timing` adds what the island page costs Chromium: its style, layout and script time, when the card first took room, and how many variables its `:root` holds, with `--cpu-throttle N` to slow the CPU N times (a panel's is several times slower). Run it on the page as two commits wrote it to compare them.

### HA's own variables in an island

An island's page starts its `:root` from every CSS variable Home Assistant's page declares on `<html>` with its default theme, in light and dark mode, and puts the dashboard's theme over them as HA's page does: the theme's values as written, with the `rgb-<name>` HA derives from each `#hex` one. The table holds the declarations, not their computed values, so a name HA derives from another (`--mdc-theme-primary: var(--primary-color)`) follows the theme. The script checks that the table alone computes every name exactly as HA's page does. The table is `engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/theme/ha-root-vars.json`, read from the pinned frontend on the fake HA:

```sh
node tools/vitro-parity/ha-root-vars.mjs           # write the table again (after a frontend update)
node tools/vitro-parity/ha-root-vars.mjs --check   # exit 1 when the committed table differs
```

### Cases with their own stylesheets

Home Assistant is read-only for the harness, apart from its own dashboard, so a case that needs a stylesheet (a web font, say) doesn't add a Lovelace resource. It lists the sheet instead: `"resources": [{"type": "css", "url": "/local/vitro-harness-fixtures/fonts/cardmod.css"}]`, with the file in `fixtures/fonts/cardmod.css`. Only `type: css` under that path is accepted. Such a case gets a page of its own in the capture, and the next case a fresh one, because what a sheet declares stays in the page. The font cases (`font-*`) use fonts under the SIL Open Font License; their licenses sit next to them.

### Adding a case

Write `corpus/<case>.json` with its card and its fixture (copy one from a case with the same domains), then run `tools/vitro-parity/run.sh --refresh --cases <case>`. Make the names up (rooms, lights, people), never take them from a real home. Commit the case, its `refs/*/<case>.*` files, and any new `assets/` or `fixtures/images/`.

### Languages and formats

Vitro writes text, numbers, dates and times the way HA's frontend does for the user's profile (language, `number_format`, `time_format`, `date_format`, first weekday, time zone). Its UI words come from the signed-in HA at run time, as HA's page loads them. It has no browser, so what HA's frontend asks the browser's `Intl` for comes from a bundled table:

```sh
node tools/vitro-parity/locale-data.mjs
```

It asks headless Chromium's `Intl` (the browser the references are captured with) about every language the pinned frontend ships, writing `engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/locale/`. For the tests and this harness only, it also copies HA's English, German and French for the frontend keys Vitro's code names (any `"ui.…"` or `"state.…"` key) into `src/test/resources/…/locale/strings-<lang>.json`. Rerun it after a frontend or Chromium update, or after adding a key to Vitro's code: it fails on a key the frontend doesn't have. The `locale-*` cases draw German and French profiles.

## Thresholds and the baseline

| Check | Default | What it measures |
|---|---|---|
| Bounds | 2 CSS px | The largest offset of any edge of the card's slot |
| Slots | the same count | How many card slots each side shows: a card Vitro adds or drops can sit outside the reference crop |
| Font | 1 CSS px | The largest font size difference among the texts found |
| Texts | 0 missing | HA texts not found in any of Vitro's TextViews. Text Vitro draws straight on a canvas (gauges, the thermostat dial) shows up here as missing, unless Vitro describes it for screen readers. HA text that is visually hidden (a 1×1 or clipped screen-reader label, `.visually-hidden`, `.sr-only`) isn't counted. A text Vitro holds but cuts with an ellipsis counts as found, with a note: where a long text is cut depends on how each engine sets type, which the device run judges |
| Disabled taps | none | A tap on a control HA's card disables that acts in Vitro |

The report also shows each card's pixel diff (the share of the crop that differs at one sample per CSS px, with a 1 px shift tolerated) and its worst 16 px region's color distance, for a person reading it. Neither is judged here: how a card looks is the [device run](#on-the-device)'s to judge, on Android.

A refresh from the fake HA is deterministic: the same fixtures, frontend and cards give the same references, so a refresh with no change to them leaves the scores where they were. After a refresh that changes inputs, run `run.sh --update-baseline` and commit the references and the baseline together (the reasons stay).

> **An update records whatever drifts now, regressions included.** `--update-baseline` rewrites the entry of every case it measures: a real regression becomes "known drift", and the next run stops reporting it. Before you commit `baseline.json`, read its diff: every entry that got worse must be a change you mean to accept, not a Vitro bug. Keep the entry of a case with an open regression as it is (run the update with `--cases` for the others).

The report (`index.html`, `report.md`) lists every case with its status, frame, pixels, region Δ, bounds Δ, font Δ, the texts found, and why it failed or what it's known for.

A case over its threshold is a **known drift** if `baseline.json` lists it and it hasn't got worse, with 1 px bounds and 0.5 px font of slack. A different number of cards than the entry records is worse too. Otherwise it's a **regression** and the test fails. A listed case that comes back within its threshold gets a note to drop it from the baseline. The parity audit works through the baseline until each case either matches or carries a reason.

### Open bugs: `open.json`

Both files hold structure only. The baseline is for structural drift (a community card whose layout Vitro doesn't match yet, listed with its reason); nothing in it is for pixels or for how a host draws text, since the host no longer judges either. A case Vitro draws wrong goes in the corpus's `open.json` instead, even before anyone fixes it, keyed `frame/case` with its `owner` (the PR that fixes it, or `#799` for one filed on the exp/vitro list with no fixer yet) and a `reason` that says what's wrong:

Every entry also names the GitHub `issue` that tracks the bug (`"issue": "#1003"`), so a known difference is never only a note, and records the case's measures when it was written (`bounds`, `font`, `missingText`, `slotDelta`, as `baseline.json` does; an older entry's `pixel` and `region` are kept but not judged): an open case that gets worse than them fails as a regression, so a known bug can't hide a new one in the same card or dashboard. A run fails on an entry without them, and `ParityHarnessSelfTest` checks every committed entry.

- **Over its threshold, listed in `open.json`:** the run reports it as **open**, not as a regression, and doesn't fail on it.
- **Back within its threshold, still listed:** the run **fails** with "matches HA now: drop it from open.json". The fix's PR removes the entry, and from then on the case guards the fix.
- **Listed in both files**, or listed for a frame or case the corpus doesn't run: the run fails. An open bug is never drift, and `--update-baseline` never records an open case.

Some older baseline entries describe cards whose look Vitro doesn't match yet (bar-card, clock-weather-card and the other cards the compat rule sends to an island). Their reasons say so; such an entry moves to `open.json` when someone takes its fix.

An `open.json` entry for a frame or case the corpus doesn't run (a typo, a retired case) fails the run too, whatever frames and cases it selects.

## On the device

The device run is the visual judge. The host harness compares desktop Chromium with Robolectric on this computer, and neither is what a panel shows: Robolectric draws text with the host's font rasterizer, which makes Vitro's text heavier than any device draws it, and Chromium cuts long text with an ellipsis by its own rules, not GeckoView's or Android's. The device run draws both sides on one Android emulator instead: HA's frontend in GeckoView, the web engine the panels run, and Vitro, as Android draws it. What matters is that a card renders the same in Vitro as in Home Assistant whatever the device, so the run is tied to no panel and no Android version. It draws on the image that runs reliably (API 29, a 512 MB app heap) and draws every card at four card widths on one canvas.

```sh
export ADB_USB=0 ADB_MDNS=0 ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=<a port of your own>
ANDROID_SERIAL=<the emulator> tools/vitro-parity/device.sh --cases 'tile-*,mushroom-*' [--shard 0/4] [--update-known | --prune-known]
```

`device.sh` builds engine-vitro's androidTest APK for the emulator's ABI, runs `device.mjs`, and then the comparison (`DeviceParityReportTest`). The report is `engines/engine-vitro/build/reports/vitro-parity-device/index.html`, with the web render, Vitro's and the diff side by side for every card at every width (`w324/tile-light`), and `report.md` and `report.json` next to it. CI runs it in `pr.yml`'s `vitro-parity` job, shards that each build, draw and compare: twelve for the whole corpus on pushes to `main` and `exp/vitro` and nightly, and on a pull request only the cases its change can affect ([On a pull request](#on-a-pull-request)). The job fails on a difference its known list doesn't hold ([The gate](#the-gate-device-knownjson)).

### On a pull request

A pull request draws the cases its change can affect, plus a fixed smoke set, in as few shards as they need. `affected.py` picks them in `pr.yml`'s `vitro-parity-select` job, in about 5 seconds, from the change against the base it merges into:

| What changed | What runs |
|---|---|
| Vitro's Kotlin (`engines/engine-vitro/src/main/java`) | The cases of the card types the change reaches. Each changed line belongs to a top-level declaration (a class, an object, a function); the climb goes from it to every declaration that names it (in its file, its package or by import), up to the card views Vitro's card switch (`when (card.type)` in `VitroView`) builds for each card type. A case is picked when its card or view holds one of those types, nested cards included; `WebIslandCardView` stands for every case Vitro draws in islands. Code only a More Info sheet, a dialog, a toast or Clarity's hooks runs is never on a device screen, so the climb stops there. Code that names a class only as a type (`v is PictureCardView`, `as? X`, a parameter) doesn't carry the climb: a class's code runs on an instance someone built, and the climb goes through whoever builds one (`X(…)`, a subclass, its companion, `X::class`). JavaScript in a Kotlin raw string belongs to the declaration that holds the string |
| Code every card runs | The whole corpus, in 12 shards: VitroView itself, what VitroView uses outside its card switch (`CardSurface`, `HaConfigErrors`, the view layouts), and a declaration nothing in Vitro names (an entry point, such as `VitroEngine`). The job summary names the chain that got there. One exception: `LayoutCardView`, which VitroView also builds as a whole view's layout, picks layout-card's cases and the views of its view types (`custom:grid-layout`, …), as long as every line outside the card switch that names it is in that one arm of the view's layout |
| `native-options.json` | The cases of the card types whose entry changed, or whose entry names a changed def (through the defs that def names); a change to `common`, `view` or a def they name, everything |
| The island page (`resources/…/island`) | Every case drawn in islands |
| Vitro's other resources (`resources/dev/glassworks/engine/vitro`: locale tables, theme variables, …) | The cases the Kotlin that reads it reaches: the declarations whose strings name the file, or a folder holding it, climbed like a change to them. Everything when no Kotlin names it, or when some Vitro code reads a resource by a path with no folder of Vitro's in it |
| The corpus | A changed case or its references; the cases whose `device-known.json` entries changed; the cases that name a changed fixture file (everything, for one no case names). The host harness's own lists (`open.json`, `baseline.json`, `layout.json`, …) draw nothing |
| The device harness, the fake HA, the engines' other code, the core, the build, the workflow, `affected.py` | The whole corpus, in 12 shards |
| The harness's host-only parts (capture, sweep, combinations, the reporter, `summary.py`) | The smoke set alone: it still runs the job's summary and the reporter's dry run |
| Nothing the device draws | No device run: the job is skipped, and the selection's summary says so |

The smoke set (`SMOKE` in `affected.py`) is six cases every selection adds, so the device harness always runs: a tile (a native card), an entities card (rows), a vertical stack (a container), a bar card (an island), `d-sections-home` (a whole Sections view) and `t-tile-available-to-unavailable` (a transition, whose change the run pushes between two draws). The shards follow the case count, about 120 a shard (the full run's share: 1,405 drawn cases over 12), so one shard draws for about as long as a full run's: 1 shard up to 119 cases, 12 at most. Each shard's name says how many there are (`vitro-parity (0 of 2)`).

The climb is by names, so it picks more than it must, never less: a change anywhere in a class reaches everything that names the class, even when that code only reads a constant of it. On the last 60 merges into `exp/vitro` (2026-12-01), 9 would have drawn a selection (5 to 544 cases, 1 to 5 shards), 5 nothing, and 46 the whole corpus, 27 of those for a workflow, harness, core or build change ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#time)). On the last 40 merges and the 23 open pull requests into `exp/vitro` (2026-12-02), 37 of 63 still draw the whole corpus (43 before type-only uses, resources and native-options defs were traced), most of them for the device harness (`VitroDump.kt`, `DeviceParityRun.kt`, `devicepage.mjs`, `content.js`), and the rest for code the Sections grid, the theme or text runs for every card.

Two ways to the whole corpus on a pull request: the `device-full` label (add it, then push or re-run all jobs: the job reads the labels the pull request has when it runs), and any change the table above sends there. If `affected.py` fails, the whole corpus runs. A selection's run is partial, and the rest follows from that:

- Each shard's manifest says so (`partial`: the cases drawn of the corpus's), and its summary line too.
- `DeviceParityReportTest` judges the screens the shards drew and nothing else: a `device-known.json` entry for a case that didn't run is neither checked nor reported as passing. It checks the list's own rules (an issue on every entry, cases and widths that exist) whatever ran.
- `report_issues.py` never closes an issue from a partial run (the manifest's `partial` makes it incomplete), and on a pull request it only ever prints a dry run over the shard's own cards. It files, comments and closes only on pushes to `main` and `exp/vitro` and the nightly, which always draw the whole corpus.
- None of this gates a merge: no required check waits on `vitro-parity` or `vitro-parity-select` (`main` requires `app`, `web`, `scripts`, `root` and `wake-word`; `exp/vitro` none), and a skipped job reports success.

```sh
python3 tools/vitro-parity/affected.py --base origin/exp/vitro --head HEAD   # what a pull request of this branch would draw
gh workflow run pr.yml --ref <branch> -f base=exp/vitro                      # the same on CI, without a pull request
```

### The canvas and the widths

Every screen is the same canvas, 1080 × 5400 CSS px at density 1.5 (`lib/batches.mjs`, `CANVAS`), and every card is drawn at four widths. A Sections view does the sizing, as HA's frontend and Vitro both lay it out: a theme pins its six columns to 150 px with 24 px gaps (`--ha-view-sections-column-min-width` and `-max-width`), each width is a section of its own `column_span`, and the card fills its section (`grid_options.columns: full`; a card that sets its own column count keeps the same share of the section). Six columns and four-column sections are as far as Vitro lays out: its compat rule hands a view with more to HA's frontend. So the widths are a series of one column's step (174 px), and three cases' sections fill five whole rows. The canvas is as tall as the emulator's GPU emulation draws a window: 8100 px drew, 12000 px came out black.

| Width | Span | Why this one |
|---|---|---|
| 150 px | 1 | A half-width tile in HA's narrowest sections column (156 px). Under the 300 px where entity rows (fan, number, input_number) drop their state and the media control card goes narrow, under the energy period selector's 275, the weather forecast's 180 ("very very narrow") and the thermostat dial's 190 (its small size) |
| 324 px | 2 | A full card in HA's narrowest sections column (320): rows show their state, the weather is "narrow" (300–375), the media control card is under its 350 |
| 498 px | 3 | A full card in HA's default 500 px column, the width most cards have: every card's wide layout (past the weather's 375 and the energy selector's 425) |
| 672 px | 4 | A card two columns wide (a `column_span: 2` section). The calendar card's 870 px desktop toolbar stays out of reach, as on every panel but a desktop |

The widths come from where card layouts change: every width breakpoint in HA's frontend (2026.12) and the pinned community cards, read from their source (`offsetWidth`, `clientWidth` and container queries), with each width at least 20 px from every breakpoint so a sub-pixel difference can't flip a layout. Each is also wider than its section's own grid needs: a span-n section has 12n columns with 8 px gaps. A card Vitro draws in an island (a community card it doesn't port, or a native card holding one) is drawn at 150 and 498 only. An island runs the card's own code in a web page, so how its layout follows its width is the card's, not Vitro's, and two widths judge what is Vitro's (the island page's fonts, HA's variables, its size) for a quarter fewer screens. A whole view (`view_config`, the `d-*` and `r-*` dashboards) is drawn as written, on the whole canvas, and keyed `view/<case>`.

### How a run works

| Step | What happens |
|---|---|
| Batches | `lib/batches.mjs` packs the cases into screens: one Sections view per screen on the grid theme, one card per section, each case's four widths as four sections, three cases' at a time filling five whole rows of the six columns (a 672 and a 324 each, two 498s side by side, then the third 498 beside the three 150s). A section never stretches to its neighbours, since HA's grid aligns sections to the top. A case joins a screen only when its fixture agrees with the screen's on everything they share (an entity in the same state, a device with the same name), and when its theme, color scheme, profile and user are the screen's (a case's own theme gets the grid over it). A transition shares its screen with transitions only, and an entity one changes with no other case on it ([Transitions](#transitions)). A whole view (`view_config`) is a screen of its own. Each screen's height is its cases' estimated rows, from the host references, up to the canvas's height, 60 cases and 12 island pages: Vitro draws an island card in its own GeckoView page, once per width, and hands a view with more islands than its budget (12 on a device with 2 GiB or more) to HA's frontend, which would cost a dozen redraws to find the card. A screen whose cards still run past its bottom is drawn again in halves |
| The screen | The canvas (`wm size`, `wm density`: 1620 × 8100 px at 240 dpi), so a batch fits one screenshot. Animations off, automatic time off, font scale 1, the fake's time zone. The AVD needs a panel's Java heap (`vm.heapSize=512`, the runner's `heap-size: 512M`): an AVD made without one gets 16 MB, the test app then runs out of memory on most screens, and the driver warns, also when the emulator sets neither heap property (Android's 16 MB default then). The emulator sets that heap while it boots, and a zygote that started first gives every app the 16 MB default, so the driver starts Android's framework again once before the first screen |
| The fake | The same fake HA the host capture uses, on 127.0.0.1, with every screen as a view of its dashboard. The emulator reaches it through `adb reverse`. Before each engine draws a screen, `device.mjs` points the fake at the screen's merged fixture and sets the emulator's clock to the fake's instant (adbd as root), again every 20 s, so it never leaves the fake's minute, and right before each engine's capture (`POST /clock`), so a clock card, a relative time and a graph's time axis read the same minute on both sides, however long a page took to settle: a card that redraws its time every few seconds can't still show the minute after it (CI read 10:09 on Vitro's clock card after a screen that took over a minute) |
| The draw | `DeviceParityRun` (engine-vitro's `src/androidTest`) asks `device.mjs` for the next screen, opens it in the Gecko engine with a test web extension (`parity-extension`: it signs the page in, picks HA's dark or light theme, hides HA's header as the kiosk does, and has card-mod style a card made before card-mod arrived: card-mod is a Lovelace resource on the fake, which HA loads after the dashboard's config, so a card can be made before card-mod patches `hui-card` and never get its `card_mod` styles on that load, where a panel loads card-mod first (`frontend: extra_module_url`). Once card-mod is in, such a card gets card-mod's own hook, the one it runs for every card made after it loads, starts HA's page in the screen's profile language (`gw_lang`, as `selectedLanguage`, which HA itself stores once it applies a profile's language, so a panel's page starts in it from its second load on): HA formats numbers through formatjs's `Intl.NumberFormat` polyfill (on Gecko, and in Chromium too since formatjs 10.1.0), which knows only the languages loaded into it, and a page that started in English formatted a German profile's first numbers in English and kept those formatters in HA's cache for good ("3.4 °C" among German texts). It also has HA build its number formatters again when they disagree with its own locale), waits until every card is there and two screenshots in a row are the same, and reads the page with `lib/devicepage.mjs`. After 15 s it takes the cards there are, but an empty screen only once the page has loaded (HA has drawn its view, or Vitro says its page is ready) or when the other engine's screen was empty too: a page still loading would otherwise report every card as differing, and one that never loads is reported as not ready ([`ScreenReadiness`](../../engines/engine-vitro/src/deviceParity/java/dev/glassworks/engine/vitro/device/ScreenReadiness.kt)). The page fetches each probe request from `device.mjs`'s control server and posts the answer back over plain HTTP: a native port from a content script never reached the app in the test APK, and an HTTP request shows in the driver's log. A probe goes only to the current screen's page, in its web stage, and each page is closed when its screen is done, so no page left from an earlier screen answers for a later one. On a transition's screen each engine first waits for the states before (the slot count of the transition the other way round, or else its own), holds 2 s, has the control server push the screen's change (`POST /transition`), and then waits for the cards again before the capture. Then it opens the same screen in Vitro, over the same Gecko engine as its fallback, and reads Vitro's views (`VitroDump`). One app start for the whole shard. Every screen opens a new tab on the same origin, so HA's page can start in the color scheme its storage held for the screen before: the extension puts the screen's in place with HA's own `settheme` event, and the web side isn't ready until HA's state says so. Nor while HA's page is still loading: an icon not drawn yet, a Lit update queued, an element whose code hasn't arrived, a chart not drawn, a card whose card-mod styles haven't landed (until then a card card-mod pins with `position: fixed` stands in the flow, and CI once captured it there), number formatters that disagree with HA's own locale (each count must reach zero or hold for 3 s, the page's own then), and never before 5 s; then three captures a second apart must be the same. A page waiting on a lazy chunk holds still for longer than two captures 400 ms apart, which is how CI once compared a half-drawn HA with Vitro. Vitro's islands draw after its page is ready, so it waits until every island slot shows more than a flat fill (up to 40 s). A capture of one flat fill while the page holds cards (GeckoView's surface not composited yet) is taken again for 10 s, and a screen whose capture stays blank is drawn once more; then its cards couldn't be compared |
| A masonry view | HA's masonry view puts each card in the first column under 5 rows, else the shortest, by the card's `getCardSize()`, asked each time it builds its columns. The answer can depend on when HA asks: a size that takes over 500 ms counts as 1 (`computeCardSize`), and a card inside a container answers without a state object until the container is on the page, so a Mushroom light card in a stack-in-card weighs one row less on HA's first pass than on any pass after. Whether HA builds its columns again after its first pass is a race (a custom card defined late fires `card-updated`), and the emulator showed both on one wall panel: its fan card in the first column after one pass, the third after two. So while the web side settles, the probe asks every masonry card for its size again, without the time limit, places the cards by HA's own rule and compares that with HA's columns (`masonrySettle` in `lib/devicepage.mjs`). When they differ, the first card fires HA's own `card-updated`, and HA lays the view out again the way it does when a card changes; the screen waits on that (`masonryPending`) like its other flags, at most three re-layouts a page. The web dump records them (`masonryRelayouts`, and each view's `masonry`: the sizes, the columns HA had built first, and how many times HA built them). Each side's masonry slots carry their `column`, and a view whose columns differ from Vitro's is reported as that ("the masonry columns differ"), not scored card by card, since its slots would pair with other cards; one HA never placed by its settled sizes is reported unsettled |
| A graph footer | `hui-graph-base`, the line under a sensor card, has no ResizeObserver: it reads its size (`clientWidth`, `clientHeight`) only when its points change (the history arriving, and every minute) and draws its svg in a viewBox of that size, so the footer's height, and with it every row of the line (the footer is pinned to the card's bottom), follows the viewBox of its *last* measure. A footer that measured as a fresh mount does (an empty base, then the svg it drew) ends at `round(w)` x `round(w / 5)`; one measured at another moment keeps its own whole px of height, and every later measure keeps it again, so a slow emulator left the web's line 1 or 2 device px above the settled one at 498 and 672 px. While the web side settles, the probe has HA measure such a footer again from the start, by HA's own `_setCoordinates` and render, with the svg hidden for the first measure (`graphSettle` in `lib/devicepage.mjs`), never on a capture's probe, which only reads; a footer whose points were laid out for another width than it has (the last point's x isn't its width: it took them while its card was narrower) first has HA lay them out again (`_computeCoordinates`), since a viewBox measured alone at the card's width leaves the line in a fraction of the card; the screen waits on it (`graphsPending`) like its other flags. The web dump records each footer (`graphs`: its width, the viewBox it had and has, the width its points were laid out for, whether they were laid out again and whether it was measured again). `graph-footer-probe.mjs` reads a footer in real Gecko without an emulator (the fake HA's page at 1.5x in desktop Firefox: `node tools/vitro-parity/graph-footer-probe.mjs sensor-graph-quiet --span 4 [--stale 135]`), and `shard-line-rows.py` measures where each side of a device report's strip draws the line |
| A crash or a hang | A screen that crashes the app or doesn't finish in time is drawn again card by card. A card that does it alone is drawn once more after a fresh app start, since a crash can follow the emulator's state after an earlier screen's crash rather than the card; only a second failure fails it ("couldn't be drawn"), with the last lines of its log in the run's summary and the report, and the rest of the shard goes on. Each app start's log is read and cleared when it ends, Android's crash buffer, `AndroidRuntime`, `libc`, `DEBUG`, `ActivityManager` and lmkd included, so a crash's stack can't scroll out behind later screens: a failed screen keeps its start's log next to it (`crash-logcat-1.txt`, `timeout-logcat-2.txt`), and what `am instrument` said (`crash-instrument-1.txt`: a test that threw has its stack there, and the driver prints it), and the shard's `logcat-*.txt` holds every start's. A stuck screen also leaves its screenshot, logcat and meminfo next to it. When a screen takes Android's system down, the driver waits for it, then tries `adb reboot`, then (with `EMULATOR_CMD`, as CI sets it) starts the emulator again, and sets it up again (root, screen, reverse ports, clock) before the next screen. A reboot starts adbd as the shell user, so the driver restores root after every wait that may have rebooted, including the one after the first framework restart (`lib/emulator.mjs`). If the emulator is lost for good, every card not drawn yet is reported as one that couldn't be drawn |
| A card HA's frontend draws | Vitro's compat rule can hand a whole view to HA's frontend for one card it doesn't draw (on the device it answers HA's own frontend and resources, which can differ from a case's `route`). The test sees no Vitro view within 8 s and says so. The driver reads why from Vitro's log (`Vitro doesn't draw …`) and gives each card it names (a `custom:` type, or a built-in one with a hyphen) a screen of its own at once; when the reason names none, it splits the screen in halves until that card is alone. The rest draw natively. The report lists the card with the ones the device doesn't compare |
| The comparison | `DeviceParityReportTest` pairs each card's slots by section (`batch.json`'s `sections` say which case and width each holds), crops each side at its own card (the cards above it may differ in height), runs `ParityDiff` and the strict gates (`ParityGates`), and judges what fails against `device-known.json` |

What each side reports as text is what the reader sees. The web probe measures every character's box and keeps the ones inside the screen (a card in the canvas's last column can spill past its edge, where Vitro's dump stops too) and every clipping ancestor (a block, flex or grid container whose `overflow` isn't `visible`: an inline element clips nothing, whatever its computed `overflow` says, so a narrow entities row's "Cancel" that Gecko draws past the row's end, out of an inline row element with `overflow: clip`, is read whole), with the ellipsis where `text-overflow: ellipsis` or `-webkit-line-clamp` puts it, as GeckoView draws it. A space that fits before the ellipsis stays, as GeckoView draws "Front Door …", and where not even one character fits before the ellipsis, GeckoView draws no lone "…" but the first letters, clipped at the padding box, and so does the probe. It reads text a shadow root holds with no element around it too (`hui-timestamp-display`'s "In 3 hours"). Vitro's dump reads each layout line by line, with the ellipsis Android draws in place of the characters it cut (and the space before it, where Android keeps one), inside the clip each text is drawn in: a TextView's content box across, so a line cut at its box with no ellipsis (`CutNameText`) shows the letters that fit, and an entities row's name and state their own boxes. On both sides a character counts as shown when its middle is inside the clip, and a text belongs to the card that holds it: the grid cell it sits in on the web side (the place it starts only for a text no cell holds), the card's own views in Vitro. HA's `ha-card` doesn't clip, so a card's text can start outside it: a large clock in a 150 px column centers its digits past both its edges, the first in the gap between sections or in the next card's cell. Both collapse whitespace as HTML does. A run's box, which the weight and width gates measure the ink in, takes in its ellipsis on both sides, and on the web side a negative `letter-spacing` too: each character's range is its advance less the spacing, so the last glyph's right edge fell up to the spacing outside it, and the ink the gates measured lost its last columns.

A card's slot is its grid cell, except where the cell has no height or width while the card still draws (a card that asks for 0 rows, whose 2 px frame HA draws anyway, or one card-mod pins with `position: fixed`): then it's the card's own box, as the host capture reads it, and as Vitro's dump reads its card.

Both dumps also say where each chart draws (`charts`): the web side gives every ECharts canvas's box (CSS px) and its bitmap (`canvas.width` and `height`, device px), and Vitro gives every chart view's box (device px), each with its section. ECharts sizes its canvas from its container's `clientWidth` and `clientHeight`, which round the box to whole CSS px, and GeckoView shows the truncated bitmap over the canvas's box snapped to device pixels. So a chart's lines can sit a device pixel off while its card lines up, and these show why ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#history-graphs-a-canvas-a-device-pixel-wider-1306-2026-12-01)).

The web dump also gives each calendar card's month grid (`calendars`): every week row's box and the bottom of its tallest day top, each day's events box, each event's and each "+N" link's box with its week, and every scrolling box in the grid with its `scrollTop`, `scrollHeight` and `clientHeight` (CSS px). FullCalendar sizes a fixed-height grid's weeks itself, by fractions of a px, and scrolls a grid that doesn't fit at a moment of its own, so neither follows from the card's config. Its own class names are hashed, so the probe finds the parts by the names HA gives them (`ha-fc-day-row`, `ha-fc-day-top`, `ha-fc-day-events`, `ha-fc-event`, `ha-fc-more-link`).

The web probe decides a cut as Gecko's `TextOverflow` does, in app units (1/60 CSS px) with no slack: a line that runs past its box by a single app unit is cut, and a character stays only when it ends at or before the box's edge less the "…", measured in the same font (#1379, `TextOverflow.cpp`). Only the block whose lines hold the text cuts it, so a flex container with `text-overflow: ellipsis` shows no "…". A text drawn twice on one spot is read once on both sides, the copy on top: HA's logbook pins a floating copy of its first day's header over the list, and Vitro draws it the same way.

HA's page gets the Inter Vitro bundles, as the host capture's pages do (`lib/inter.mjs`, the same pinned file): the parity extension adds it as a font face from `device.mjs`. Android has no Inter, so without it GeckoView drew a theme that names Inter (Vitro Glass) in Roboto, and every text of those cases differed by the font alone. The same extension loads HA's own Roboto faces (`src/resources/roboto.ts`) as soon as HA defines them, and once they're in, renders every chart again (ECharts' `resize()` on each `ha-chart-base`). A chart that draws before the faces are loaded takes the system Roboto by name, which GeckoView puts a label's baseline up to a device pixel off from HA's face, and ECharts doesn't draw its labels again when the face arrives. It adds no faces of its own: copies of HA's, added after HA's, had every chart draw its labels by the system Roboto's rule, which HA's own faces don't ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#the-media-controls-join-button-and-the-charts-roboto-1332-1306-2026-12-02)).

### Every card at a whole device pixel

Before each screenshot, the capture moves every card on HA's page to the nearest whole device pixel (`align` in `lib/devicepage.mjs`, which `device.mjs` sends with every capture probe). The offset is less than a device pixel. It's an inline `position: relative` offset on the card's grid cell (HA's `.card`, already relative) or on a masonry view's card. That moves where the card paints and leaves every other box where it was.

Why: GeckoView snaps what it draws to device pixels where it lands on the page. A card whose cell sits at y + 0.6 device px (the canvas is at density 1.5, and the cards above it can be any height) draws its icon or label a pixel off from the same card at a whole pixel. Vitro's views always sit at whole pixels. The comparison crops each side at its card's box, rounded to a whole pixel, so the content that snapped the other way showed up as a difference in Vitro.

The full `exp/vitro` push run of 2026-12-01 (5,110 compared cards) shows it. In 2,016 of them the web card's y was fractional (in steps of 0.025 device px, Gecko's 1/60 CSS px at 1.5). The x was whole in every card, since the widths and gaps are whole on this canvas.

| Cases | At a whole y | At a fractional y |
|---|---|---|
| Mushroom entity chips (`m-mushroom-chip-entity-*`, 88 cards) | 24 cards, ink 0 in every one | 64 cards at y + 0.575, 0.6 or 0.85, ink 2.3–30%; 24 failed ink. Vitro's icon 1 px low and its label 1 px high in every one |
| `s-heading-icon-mdi-lamp` | w498, ink 0 | w150, w324, w672 (y + 0.75, 0.6, 0.6): ink 27% |
| `markdown-cardmod-has` | none | w324, w672 (y + 0.65) failed, ink 25–29%; w150, w498 (y + 0.375, 0.725) matched |
| `ha2611-sensor-graph-quiet` | none | w324, w672 (y + 0.7) failed, ink 27–37%; w150, w498 (y + 0.55, 0.45) matched |

Not every fraction fails. Whether it does depends on where each element inside the card lands, as each one snaps to its own position. But every card that differed only by its position matched at a whole pixel. On an emulator, seven of these cases (28 cards) were drawn twice on one screen. Without the alignment, 8 cards sat at y + 0.2 or 0.8, and `ha2611-sensor-graph-quiet` at w498 failed with 29.7% ink. With it, all 28 sat at whole pixels, the same 8 were the ones moved, and that card drew ink 0. Every card matched. A fair comparison needs both sides at a whole pixel, since where a card lands on a dashboard is arbitrary.

How the offset holds: the probe runs before and after every screenshot, and the run keeps a screenshot only when both probes agree on where the cards are and the screenshot matches the one before it. A card moved by the probe before a screenshot changes that screenshot, so the run waits for the next ones. Each probe takes each card from where it is at that moment, so a layout that changes later (an island growing above) is aligned again. A card pinned out of the flow (card-mod's `position: fixed`) or given an offset by its own styles isn't moved.

The history graph cards (`history-graph-*`, `s-history-graph-*`) aren't this. In the same run, the 34 at a whole y had a median ink of 23.5% (24 over the gate), and the 46 at a fractional y 16% (33 over). Whatever offsets their lines, it isn't the card's position.

### What the capture holds still

A card caught at a different moment in each screenshot never holds still, so the run can't judge it. The run holds both sides still in the same way:

| What moves | On HA's page | In Vitro |
|---|---|---|
| The time a card shows: a clock's digits and seconds, a timer's time left, "5 minutes ago", a graph's time axis, a playing media player's position (`media_position` plus the time since `media_position_updated_at`) | `Date`, `Date.now()` and `new Date()` read the fake's instant from before HA's first script, each read 1 ms after the one before it (to 999 ms past the instant, so its second never changes): a chart that asks for its history from `now - 6 h` and then starts its axis at `now - 6 h` must read two times, as on a live clock, or a step at the window's edge stands on the plot's edge. The parity extension's `holdClock` asks the fake for it (`GET /api/vitro-parity/held`, one synchronous request), and `device.mjs` sets it as each engine's screen begins (`POST /vitro-parity/held`). `new Date(x)`, `Date.parse`, `performance.now()`, timers, animation frames and CSS animations run as usual | Every wall-clock read goes through `VitroClock`, which `DeviceParityRun` holds at the same instant for the screen. An island's page holds its `Date` as HA's page does, at `VitroClock`'s instant, which Vitro writes into the page (`WebIslandCardView.heldClockScript`) rather than having it ask: a synchronous request through the island server held every island page of a screen back behind its card scripts |
| An endless animation, such as Bubble Card's scrolling name | Before each capture, the probe cancels it, so the element stands where it would without the animation, and finishes every other animation (`freeze` in `lib/devicepage.mjs`) | A view that runs one of its own (`HoldsStill`, Bubble Card's name line) goes back to where the animation starts and stays there. An island's page does what HA's page does, before every frame it paints (the parity extension's `content.js`) |

Every screen's clock is held, not only the screens of cards that show the time. Held for clock and timer cases alone, the media control cards and both home views still moved between screenshots on both sides. Held for every case, they held still, and nothing that held still before moved ([vitro-device-parity.md](../../docs/research/vitro-device-parity.md#one-held-clock-and-bubble-names-at-150-px-2026-12-02)). A case can keep the emulator's running clock with `"freeze_clock": false`, and it then gets a screen of its own kind (`holdsClock` in `lib/batches.mjs`). The emulator's clock is still set to the instant before each engine draws, every 20 s and before each capture ([How a run works](#how-a-run-works)), for what Android itself reads. A live camera holds still too: the fake HA serves each camera one still on every path, its snapshot (`/api/camera_proxy`), its MJPEG stream (the same picture again and again) and its HLS stream (a video of that picture, each frame coded alone, so each decodes the same), and both engines draw that picture inside the card. The HLS video needs ffmpeg with libx264 where the fake runs (`fakehome.py`, `camera_video`).

`node --test tools/vitro-parity/test/parity-extension.test.mjs` checks the page's side and `VitroClockTest` checks Vitro's.

An island that shows one flat fill inside after its 40 s wait counts as never drawn, unless HA's card shows that same fill there (a Bubble Card with nothing in it but its empty pill). Then the island drew what HA draws, and the card is judged.

### The strict gates

`ParityGates` holds them, as pure functions the host harness can use too:

| Gate | Default | What it measures |
|---|---|---|
| Ink share | 15% | The share of the ink that differs (after the 1 px shift tolerance): the union of the pixels either side draws on its background, never the blank around the card. Text runs' boxes are left out, since the text gates judge text and the two engines place glyphs at different subpixel offsets by design; the report shows the share with text too. The edges of one icon, rasterized by Gecko from HA's SVG and by Android from its vector path, reach about 15% of a narrow card's ink with nothing else different |
| Region color | Δ 0.10 | The worst 16 CSS px square's mean color, pixelmatch's YIQ distance (0 to 1), with Vitro's square up to 2 CSS px away. A mean over a square ignores antialiasing but not a color: an icon blue where HA's is grey, which the ink share of a large card can't see |
| Visible text | exact | Every web text, as shown, found in a Vitro text as shown: the same characters, the ellipsis in the same place, the same number of lines |
| Weight | ±6% | A text run's ink per column (its stroke weight), Vitro's against the web's, for runs that show the same text. A pixel is ink at 15% or more of its run's strongest contrast, so a faint disabled label is weighed as plain text is and a lighter color doesn't read as lighter strokes (color is the region gate's). With the run's text color (both dumps give it), only pixels between the background and that color count: their difference from the background points the text color's way (cosine 0.85 or more, RGB) and is at most 1.5 times its contrast, and the peak is at most the text color's own contrast. So a label over a picture (picture-elements' "74%") is weighed by its strokes, not by how much of the picture each engine's box holds. A run of one to three glyphs (°C, 74%, a fan's "3") gets ±24%, ±12% or ±8%: where each engine puts its first glyph within a pixel moves a few percent of so short a run's ink across the profile's contrast cutoff, though the two look the same. A run under 6 CSS px of ink (a "°" on its own) isn't weighed or measured at all |
| Width | ±3% | The same runs' ink width, past 1.5 CSS px (one glyph's rounding on a short run such as "On") |
| Shape | SSIM ≥ 0.50 | The worst 16 CSS px square that holds ink outside the text runs, compared by structural similarity with Vitro's square up to 2 CSS px away: a clipped badge or a wrong icon keeps a square's mean color but not its shape. On the full run the squares split in two: another shape scores under 0.2, the same shape antialiased by the two engines 0.6 and up, and few fall between |
| Size | 2 CSS px | The card's width and height |

A card in an island (a `WebIslandCardView`) is drawn by its own web page inside Vitro, so its texts aren't Vitro's views: its text gates are skipped and the report says so.

Weight and width are read in the same box on both sides. A run's box is Gecko's range rect, the font's ascent and descent around the baseline. A one-line run whose `line-height` is at most 0.9 of that (a clock's digits and seconds, the calendar's "+N") is weighed in its line box instead, about the same middle: the web probe cuts its box so, and Vitro's dump gives such a run a `weighBox` (`RunBox`), while its `box` keeps the whole glyphs for the ink and shape gates to leave out. A view placed by its baseline on a CSS line it doesn't lay out itself says how tall that line is (`CssLineHeight`).

### The gate: `device-known.json`

The run fails on two things: a card it couldn't draw or compare (a crash twice alone, a side that never became ready), and a difference its known list doesn't hold. `device-known.json`, next to `open.json` in the corpus, holds the device run's known differences, one line per card at a width, with the GitHub issue behind each failing check:

```json
 "w150/tile-light": {"text-cut": "#1070"},
 "w324/m-tile-fan-unavailable": {"shape": "#1071", "ink": "#1071"},
```

The checks are `cards` (a card one side draws and the other doesn't, or another slot count), `ink`, `shape`, `region`, `weight`, `width`, `size`, and the visible text by kind: `text-missing`, `text-extra`, `text-cut`, `text-chars` and `text` (another number of lines). **A card the list holds is known whatever it fails today**: its issue is its card type's, one for all its checks, and which checks a differing card trips moves from run to run near the gates (a shape at SSIM 0.48 in one run, 0.52 in the next). **A card the list doesn't hold fails the run only past a gate by a clear margin** (1.3 times the gate's distance: ink over 19.5%, SSIM under 0.35, a region over Δ 0.13, weight or width 1.3 times its own, size over 3 px; text is exact): nearer, it's *borderline*, reported and not failed, so a card that sits on a gate can't turn the run red one time in two. A card whose capture is a moment rather than its look is *unsettled*, reported and not judged: it changed between the run's last two screenshots on either side (something the capture doesn't hold still, see [What the capture holds still](#what-the-capture-holds-still)), or an island of it still showed one flat fill after 40 s where HA's card shows more. Everything in it is a real Vitro bug with an issue: nothing is drift, because both engines draw on the same Android, and what the two engines do differently by design is the gates' to absorb (text boxes out of the ink, the shift tolerance, a short run's weight), never this list's. A listed check that passes now is *stale*; a stale check fails the run only on a pull request, for a case its change can affect ([Stale known checks](#stale-known-checks)). `device.sh --update-known` (`-PvitroDeviceKnownUpdate=true`) rewrites the list from a run: it drops what matches, keeps every issue, gives a new failing check the issue its case has for the same check at another width, and leaves the rest without one. The run then fails on those until `backfill_known.py` or `report_issues.py --write-device-known` links each to its family's issue, filed or found ([Filing issues](#filing-issues)). An entry without an issue, for a retired case, a width the run doesn't draw or a check that doesn't exist fails the run too. The list's first build is the one exception: its checks read `"pending"` until the card types' issues exist (CI's reporter files them only from `main` and `exp/vitro`, after a merge), and the tool replaces each with its number; the run counts them in its log.

### Stale known checks

A fix that lands without removing its entries leaves the list claiming differences Vitro no longer has, and a later regression of that card hides behind them. So each run reports the listed checks it passes **by a clear margin**: as far inside the gate as an unlisted card must be past it to fail (the same 1.3: ink at most 11.5%, SSIM at least 0.65, a region under Δ 0.077, weight or width within its gate over 1.3, size under 1.54 px; text exact, so a text check passes when the card shows no text problem of that kind). A check that passes nearer its gate isn't stale: it stays, since the next run can land on the gate's other side. An unsettled card, a card the run couldn't draw, or one it didn't draw says nothing either way. Every card at every width is judged on its own, and every check of it: `w324/<case>` can be stale while `w150/<case>` still fails, and a card that still fails `ink` but passes `shape` clearly has a stale `shape`. Once every check of a card that matches is stale, the whole entry is. A card that still fails a check its entry doesn't name keeps its entry whole even when every check it names passes clearly: dropping them all would leave the card unlisted, and the run would fail on it.

The job summary lists them under **Stale: remove from device-known.json**, each card at its width with the checks to remove, and so do `report.md`, `index.html` (`stale: …` on each card) and `report.json` (each result's `stale`, `staleEntry` and `staleFails`). `device.sh --compare-only --prune-known` (`-PvitroDeviceKnownPrune=true`) drops exactly those from the list, and an entry once none of its checks is left, keeping everything else as it is and adding nothing (unlike `--update-known`).

**When a stale check fails the run:** only on a pull request, and only for a case its change can affect, the cases `affected.py` selects for it (`affected_cases`, passed to the comparison as `-PvitroDeviceAffected=<file>`, or `device.sh --affected <file>`). There the pull request's own change is what can have fixed it, so it removes the entries in the same pull request. The smoke set, a pull request drawn whole (`device-full` or a change every screen depends on), pushes and the nightly only report stale checks: a card there may have been fixed by someone else's change, or be one of the rare checks that passes clearly in one run and not the next, and neither should block an unrelated merge. The evidence for failing at all: of the 3,286 checks the list held on 2026-12-01, the last two full `exp/vitro` runs, re-judged under the current gates, passed 1,911 each by a clear margin, 1,906 of them in both, and only 3 passed clearly in one run and failed in the other (0.2%); against a later run drawn by newer capture code, 1 of the 1,214 checks both drew (0.1%). A clear pass is that repeatable, so a pull request isn't failed by a check that will fail again on the next run.

The gates were calibrated on the full run of the 2026-11-29 corpus, so that what the two engines draw differently by design passes and a real difference doesn't: the thresholds above, and how the run's 6,193 cards fall around them, are in [vitro-device-parity.md](../../docs/research/vitro-device-parity.md).

What the device run found, with numbers, and how it came to judge alone, is in [vitro-device-parity.md](../../docs/research/vitro-device-parity.md).

### What it changes on the emulator

`device.mjs` puts the screen's size and density back at the end (`wm size reset`, `wm density reset`) and removes its
`adb reverse` ports. It leaves the rest as a test emulator wants it; to put those back on an emulator you keep:

| Setting | Undo |
|---|---|
| adbd as root | `adb unroot` |
| The app heap's growth limit raised to the heap (`dalvik.vm.heapgrowthlimit`, on an image that sets one below `dalvik.vm.heapsize`, as the `google_apis` images do: CI's `default` image sets none) | RAM only: the next reboot puts it back |
| Animations off | `adb shell settings put global window_animation_scale 1` (and `transition_animation_scale`, `animator_duration_scale`) |
| Automatic time and time zone off, the clock set to the fake's instant | `adb shell settings put global auto_time 1`, `adb shell settings put global auto_time_zone 1` |
| The fake's time zone (only when the emulator wasn't started with `-timezone`) | `adb shell setprop persist.sys.timezone <yours>` |
| Font scale 1 | `adb shell settings put system font_scale <yours>` |
| Stay awake while plugged in | `adb shell settings put global stay_on_while_plugged_in 0` |
| Android's "Viewing full screen" notice confirmed, so it never covers a screen | `adb shell settings delete secure immersive_mode_confirmations` |
| Android's ANR and crash dialogs hidden, so a slow boot's "System UI isn't responding" never covers a screen | `adb shell settings delete global hide_error_dialogs` |

### What it doesn't draw yet

More Info cases, cases with their own stylesheets and cases HA's frontend draws with Vitro on (`route: frontend`) are listed as not run: until they are, the host checks their structure and nothing judges how they look. The emulator draws with SwiftShader, not a panel's GPU: text is rasterized on the CPU by Skia either way, so the text gates hold, but a GPU's blending can still differ by a level here and there.

## Filing issues

Both runs find more differences than anyone files by hand: the device run's first full pass had 759 differing cards, and one cause shows up in dozens of cases. `report_issues.py` reads the same report folders `summary.py` does, the host harness's and the device run's, groups their differences into families and files one issue per family:

```sh
python3 tools/vitro-parity/report_issues.py engines/engine-vitro/build/reports/vitro-parity       # dry run: what it would do
python3 tools/vitro-parity/report_issues.py <report dirs or downloaded artifacts>... --apply      # files and comments (GH_TOKEN, issues: write)
```

A folder without `report.json` is searched for every `report.json` under it, so a downloaded artifact or the device run's twelve shards go in as they are. Only regressions and open bugs count: known drift, errors, cases without a reference and anything from a local corpus are never filed. The host's findings are structural only (a card count, bounds, font size, texts left out), keyed `<frame>/<case>`; the device run's are what a card looks like, keyed by the card's width (`w324/tile-light`, or `view/<case>` for a whole view).

**A family** is one source (host or device), one route (native or island), one subject, one failing check and one band, never a width or a panel: one cause shows at several widths, and its issue lists each card at each width it fails. **On the device, a family is a card type** (maintainer, 2026-11-30): `device · native · tile` holds every check a tile fails, at every width, in one issue, which says how many of its cards fail each check and at which widths. A device card that fails only on text weight or width stays in its typesetting family (below). The subject is the card's type (a Bubble Card's `card_type` too). Text width and weight (the device run's gates) are the exception: they come from how the two engines set type, its font, weight and letter spacing, not from one card, so each is one family per source and band across every card type (`device · all · all-cards · width · slight`), and its issue lists the card types. An island card's subject is its package (every Mushroom card is "Mushroom"), since an island draws the card with the package's own code and what differs comes from the island page. A transition every card gets (an entity that disappears, comes back, or goes unavailable) is one subject across cards, and a combination (`x-*`) is its container and card_mod. The failing check is a missing card or text when there is one, otherwise the check furthest over its threshold, and the band says how far: **slight** under 2× the threshold, **clear** under 5×, **far** beyond. The key reads like `host · island · package:mushroom · texts · one`.

**Never twice.** Before it files, the reporter looks for the family's issue in this order:

1. An open issue carrying the reporter's hidden marker for the key (`<!-- vitro-parity-family: … -->`, in the body or a comment), or one whose recorded cases include the family's, for a case that moved to another band of the same check.
2. The issue most of its cases link to in their source's own file: `open.json` for a host case, `device-known.json` for a device case (the issue its entry names for the family's check, else for another check the card fails).
3. A hand-filed "Vitro parity" issue from the same run (a device issue says "device parity run") that names at least half of its cases in backticks, with or without the `area: vitro` label. Its hand-written text keeps counting after the reporter comments on it.

**Keys from before the device run dropped its panel.** The device run used to key a card by the S1 (`s1/tile-light`), and the issues the reporter filed then record their cases that way. A device case at any width that an issue recorded under `s1/`, `tablet/` or `mirror/` counts as known there, with no numbers (they were another canvas's): its family stays linked to that issue, and the case is never news for that alone.

A linked family gets a comment only when the run shows something new: a case its issue doesn't know, or a case worse than recorded. Worse means past both its `open.json` entry (read as the harness reads it: an omitted measure is 0, and a card-slot delta other than the recorded one counts) and every measure the reporter recorded for it on that issue, by the harness's own slack, so an unchanged run never repeats a comment. Anything else is left alone. Each issue and comment ends with a hidden state block of the cases and their measures, which the next run reads.

**Each issue** has a short title in plain words ("Vitro parity: Mushroom card in an island leaves out text HA shows"), the run that found it, the family's spread against the threshold, its cases (20 at most, then "and N more") with every failing check against its threshold, and the HA | Vitro | diff strips of its three worst cases (`--strips`). Labels: `area: vitro` and `bug`. A run files at most 10 new issues (`--max-new`) and leaves the rest for the next one.

**The strips** live on `parity-strips`, a branch that holds nothing but images. With `--apply --strips-branch parity-strips`, the reporter pushes the strips this run's issues and comments show (and no others) under `<run id>/<file>.png`, in one commit on the branch's tip, and embeds each one by a raw URL pinned to that commit (`https://raw.githubusercontent.com/<owner>/<repo>/<commit>/<run id>/<file>.png`), so a later push can't change an issue's pictures. It uses plain `git` in a temporary folder and never checks out the branch's older runs. It never creates the branch, which only an admin can, and never force-pushes: when another run pushed first, it fetches the new tip, builds the same commit on it and tries again, four times at most. A strip over 1 MB, or past 60 in one run, isn't pushed (strips measure 10–250 KB, so none is re-encoded).

In CI the push uses the glassworks-reports app's token (`STRIPS_TOKEN`; repository secrets `REPORT_APP_ID` and `REPORT_APP_PRIVATE_KEY`, and the app needs Issues and Contents read and write). The job's own `GITHUB_TOKEN` stays at `contents: read`. `gh issue create --attach` can't do this job: gh checks a *user's* write access to the repository, and neither the job's token nor the app's has a user. Whenever the strips can't go up (no app token, no branch, a refused push), the issue is filed anyway and names each strip by its file in the run's report artifact.

The branch grows with every run that files something and is never rewritten. Pruning old runs' folders is left for later; any pruning has to keep the commits that open issues point at.

**In CI** each parity job (`app`, every `vitro-parity-generated` shard and every `vitro-parity` shard) prints the dry run in its job summary on a pull request. On pushes to `main` and `exp/vitro` (where the harness lives until it reaches `main`; the nightly only runs `main`'s workflow) and the nightly, `vitro-parity-issues` downloads every parity report the run uploaded and runs it with `--apply`. It's the only job with `issues: write`, and it reads all the reports in one pass, so a family whose cases sit in two jobs is filed once. One concurrency group across branches and the nightly keeps two runs from filing at once.

**Card types fold older issues.** Before one issue per card type, the reporter filed a device issue per card type and check (`device · native · tile · shape · slight`). With `--apply`, each such open issue closes as a duplicate of its card type's issue, after a comment that points there; the card type's issue is filed new, so it carries the card type's own key.

**Linking the device run's known list.** A check in `device-known.json` names the issue behind it, never only "pending" (the list's first build) or "" (`device.sh --update-known` leaves a new difference that way). Three things number them, all from the issues' markers, and none writes to GitHub:

- `backfill_known.py` fills every check without an issue from the open "Vitro parity" issues (`--dry-run` counts first; `--reports <device run folders>` adds the band each card's text weight or width fails in). A check's issue is its card type's (the issue with the marker `device · <route> · <card type>`), else an older per-check issue of that card type for that very check; text weight and width are one family across card types, so they take the all-cards issue of their band, or the one that recorded the card. It never adds, drops or changes an entry, never replaces an issue already there, and says why a check stays: its card type's issue is closed (the card passes now, and `device.sh --prune-known` drops the check; the reporter reopens the issue if that family fails again) or no issue was ever filed. `device.sh --update-known` runs it after the comparison.
- `--write-device-known` links first what a run found (the family `--apply` filed, or the one the run linked: a card type's family takes its card's other failing checks but not text weight or width), then does the same as the tool for the rest, so a card that doesn't differ in this run is numbered too. Run it after a full device run whose report the list was updated from.
- CI's `vitro-parity-issues` job does neither: it has no write access to the branch, so a pull request that adds checks runs the tool before it merges.

**Closing and reopening.** A run with `--apply` also closes what it shows fixed, as completed, with a comment that links the run and says what passes now:

- **A device issue the reporter filed** closes once every case it records draws as a match in a complete device run. Complete means every shard's manifest (`run-<i>-of-<n>.json`, which `device.mjs` writes when a shard ends) is there with its report beside it, no manifest lists a card that failed on the device (a crash, a hang or a lost emulator), and no report has a card it couldn't compare. A case that isn't in the run at all, still differs, or was skipped keeps the issue open, and so does a missing shard, so a pull request's dry run of one shard never closes anything.
  A case that is *borderline* (over a gate, by less than a clear margin) or *unsettled* (not judged: a scrolling name, a clock that moves) isn't a match either, so its issue stays open, and the dry run says which case holds it and why (`#1297 stays open: 2 unsettled, not judged (…)`). A host issue `open.json` still points at is listed the same way.
- **A "Vitro parity" issue** closes once `open.json` pointed at it in its git history and no entry does any more, as when its fix drops the entries. A drift in `baseline.json` that names the issue keeps it open. This needs the whole history, so `vitro-parity-issues` checks out with `fetch-depth: 0`; in a shallow checkout no host issue closes.

Nothing closes that a family of this run still links to, that `open.json` points at, or that the reporter wrote on from a newer run (run IDs only grow, so a rerun of an older run can't close an issue a newer one filed). If more than 30 would close (`--max-close`), none does and the run prints a warning: that many fixes at once more likely means a broken run. An issue someone filed by hand is never closed unless `open.json` was what tracked it. That includes the reporter's own text filed from a person's account (the reporter run by hand with `--apply`): its body is the reporter's, but its author isn't the bot, so the run says under "Closing and reopening" that it won't close it and whether every case it records matches, for someone to close it by hand.

When GitHub turns a write away for a moment (its GraphQL "Something went wrong", a secondary rate limit, a 5xx), the reporter waits 15, 45 and then 90 seconds and tries again before it gives up on the run. Before it files an issue again, it looks for an open issue with that exact title, because GitHub sometimes creates the issue and still answers with an error.

An issue labeled `parity-keep-open` is never closed, as fixed or as a duplicate of its card type's issue. It's for an issue a maintainer keeps open by hand because no run checks it yet, such as More Info, which the device run doesn't draw. The dry run lists it as "left open: labeled parity-keep-open".

When a closed issue the reporter filed has a family that fails again, the reporter reopens it with a comment listing the failing cases instead of filing a duplicate. It reads the closed ones with `--state all`; an open issue for the same family wins over a closed one, and one closed as not planned or as a duplicate stays closed and isn't filed again. The dry run prints what it would close and reopen, and why it kept others open, under "Closing and reopening".

**Splitting a catch-all issue.** `--split '#1077'` ignores `open.json`'s links to that issue, so its cases group into their own families: the family with most of them keeps the issue (the reporter adds its marker in a comment that lists where the others went), the others are filed new, and `--write-open-json` points their entries at the new issues, leaving each entry's measures as they are. Run it as a dry run first.

## Privacy

The committed corpus is made up: its fixtures name no real person, room, device or media, and its pictures are drawn by `fixture_images.py`. Committed files hold no tokens, origins, IPs (except RFC 5737), MACs, serials, locations or media lists; for a real HA (a local corpus) `lib/scrub.mjs` drops them before anything is written. Every output is also checked against a local denylist (`~/.t3/glassworks-m1/vitro-parity/deny.txt`, one name per line, never committed), and `ParityHarnessSelfTest` scans the committed JSON in CI. Real dashboards stay in the local corpus.

The screenshot shows what the JSON scrubs, so for the committed corpus the capture also checks the raw text HA drew in the card and the rendered templates (`findPrivate`), and writes neither file when they show an address, a token or a denylisted word.

Some checks stay manual, because no tool reads pixels or image metadata:

- **Look at every new or changed PNG** in `refs/` before you commit it: a picture, a camera still or a chart can show what no text check sees.
- **Inspect every image added to `assets/`**, its pixels and its metadata (`exiftool <file>`), even one from HA's `/static`.
- Keep the committed corpus to synthetic or harmless entities, and leave real cameras and personal media out of it. A camera case uses one of the fake HA's own `clarity_*` cameras, and its still is a picture `fixture_images.py` draws.

## Limits

- Robolectric draws with the host's Skia and font rasterizer, not Android's, and desktop Chromium isn't GeckoView: which is why the host judges structure only and the device run judges how a card looks. A text's size and place still come from both hosts' type, so a host run on macOS and one on CI's Linux can differ by a fraction of a pixel in a text's bounds.
- A live camera shows one still on both sides. The case's still is its `entity_picture` from `fixtures/images/` (else `images/camera.png`), and the fake serves it on every camera path: the `/api/camera_proxy` snapshot, the MJPEG stream and the HLS stream, as a video of that one picture. In the host capture HA shows it as the camera's poster, because headless Chromium doesn't play the fake HA's H.264, and Vitro under Robolectric shows it with no player. On the device both engines play the stream, which shows the same picture. The host capture still masks the video's area; the device run compares the whole card, the picture included. The fake has no WebRTC peer, so a camera that offers WebRTC fails its offer on both sides and plays HLS. The page's `camera/capabilities` answer is recorded, so Vitro picks its stream from what HA offered.
- A reference records whether its page had a touch screen (`viewport.touch`), and Vitro draws that case with the same pointer, so a reference taken before touch capture still compares like for like until it is refreshed. Only HA's chart legend looks different with a coarse pointer (40 px rows) at rest. Playwright's full-page screenshot turns touch emulation off for a page taller than the window, so on a touch panel the capture makes the window as tall as the page instead, lets the page settle again, and takes the screenshot, the card bounds and the texts in that one layout before it puts the window back. A case whose page has lost its coarse pointer stops. A page with a pinned card (`position: fixed`) that is taller than the window is the exception: growing the window would move the card, so it is captured with a fine pointer and its reference says so.
- A page's height leaves out a card's invisible helper hung on `<body>` (absolutely placed, no pointer events), such as bar-card's `action-handler-bar`, which sits half below the page's content and would otherwise make the page taller than any window it grows to.
- Chart labels (ECharts draws them on a canvas) aren't text runs, so the host's text check doesn't see them; the device run's ink and shape do.
- A card that renders taller or lower in Vitro shows up in the bounds check.
