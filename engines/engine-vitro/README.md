<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-vitro-on-dark.svg">
      <img alt="Glassworks Vitro" src="https://www.glassworks.dev/brand/banner-vitro-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Vitro</h1>

<p align="center">
  <b>Your Home Assistant dashboard, drawn natively on the panel.</b><br>
  A beta renderer for Glassworks. Nothing to install in Home Assistant.
</p>

<p align="center">
  <a href="https://www.glassworks.dev/brand#parts">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-vitro-on-dark.svg">
      <img alt="Glassworks Vitro" src="https://www.glassworks.dev/brand/badge-vitro-on-light.svg" height="30">
    </picture>
  </a>
  <a href="../../LICENSES/MPL-2.0.txt">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-on-dark.svg">
      <img alt="License: MPL-2.0" src="https://www.glassworks.dev/brand/badge-license-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-alpha-on-dark.svg">
    <img alt="Status: alpha" src="https://www.glassworks.dev/brand/badge-status-alpha-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

Vitro is a beta renderer for Home Assistant dashboards. Instead of loading the dashboard in a browser, it reads the
dashboard you already have from Home Assistant and draws it with native Android views. It's built for low-power panels, such
as the Aqara Panel Hub S1 Plus (32-bit Android 10) and the lululemon Studio Mirror (Android 6 with under 1 GB of RAM), where
a full browser is the heaviest thing on the device. Dashboards are written in Home Assistant the same way as before, and
nothing gets installed there.

> **Beta, off by default.** Turn it on under **Settings → Home Assistant & dashboard → Vitro (Beta)**, on the panel or on its
> Manage page. The change takes effect after the app restarts. With Vitro off, the app runs on GeckoView alone, exactly as
> it did before Vitro existed. Developers can also use `adb shell am start ... --ez vitro true` (or `false`), which
> restarts the app.
>
> What's been measured: on an Aqara S1 Plus, at idle on Clarity's typical reference dashboard, the app sat at about
> 264 MB with Vitro and restarted in about 2.6 seconds ([Vitro report](../../frames/aqara-s1-plus/clarity/vitro/report.md),
> 2026-12-04). GeckoView's newest run (2026-12-03, build 46587b0, not yet committed) sat at 956 MB and restarted in
> about 15 seconds; the committed [web report](../../frames/aqara-s1-plus/clarity/web/report.md) (2026-11-17) has
> 954 MB and 14.0 seconds. Clarity's dashboards use only built-in cards, so no browser island ran. Each island is a browser page of its own (about 24 MB for a blank one on a tablet, more with
> what its scripts load), and island-heavy dashboards haven't been measured on the S1 or the Mirror yet.

## When a card fails

A card that Vitro can't build shows Home Assistant's own error card in its place: the card tinted with the error color,
its icon, and "Configuration error" for an administrator. The other cards keep working, and the log gets one line for
each kind of failure rather than one per update.

The same goes for a card that throws while it measures, lays out, draws or handles a touch, whatever kind of card it is
and wherever it sits: in a sections, masonry or sidebar view, inside a stack, a layout-card or a swipe-card, or among
the cards auto-entities builds. Most cards are drawn on Vitro's card surface, which also catches a card that throws
while it updates. The few that draw without it (a heading, Mushroom's chips and title, and the stack, layout-card,
auto-entities and swipe-card containers) each sit inside a small guard that catches those failures and shows the error
card in their place. When one of those throws while it updates, the update is logged and skipped.

If something still gets past the cards and the app stops twice in a row within a minute of starting, or crashes in
Vitro's own code three times in a row within ten minutes of starting, the app turns Vitro off for the next start, which runs on the browser engine. The panel says so once when it starts, Home Assistant & dashboard
explains why on the panel and on its Manage page, and the Manage overview's Engine tile points there. Turning Vitro on
again in Settings gives it a fresh start. A single crash, or a restart, never turns it off.

## Administrators and everyone else

Vitro shows each Home Assistant user what Home Assistant's own frontend shows them. Before it draws anything, it asks
Home Assistant who the panel's user is and which dashboards that user may open. It asks again whenever an
administrator changes the dashboards, so a dashboard made admin only leaves a non-admin's panel right away. A dashboard
kept on the panel for a faster restart (see [Key optimizations](#key-optimizations)) waits for the same answer: it's
never drawn before Home Assistant has said this user may open it, and one Home Assistant refuses is removed from the
panel.

| | An administrator | Anyone else |
|---|---|---|
| A dashboard marked **Admin only**, in its settings or in the sidebar's | Drawn | Not drawn. Home Assistant's frontend takes the link and opens the user's default dashboard instead, which Vitro draws again if it can |
| The panel's list of dashboards | Every dashboard | The ones the user may open |
| A card that can't be built, or a card whose config Home Assistant rejects | The error card, titled "Configuration error" | The error card's icon alone |
| A card or entities row whose entity Home Assistant doesn't have, or removes while the dashboard is open | The warning card, titled "Entity not found" | The warning card's icon alone |

## How it works

Vitro moves the Home Assistant data plane out of the browser into Kotlin (`HaDashboardClient`, on its WebSocket transport `HaWsTransport` over `WsHaSocket`, with `HaBootstrapMetadata` for what Home Assistant tells it once per connection and `HaEntitySync` for the entity states) and splits every card across three automatic tiers:

| Tier | What it handles | How it renders |
|---|---|---|
| **Tier 1: Native core** | Views (`sections`, `masonry`, `sidebar`, `panel`, and layout-card's `custom:masonry-layout`, `custom:grid-layout`, `custom:horizontal-layout` and `custom:vertical-layout`), layouts (`grid`, stacks, `visibility`) and 81 built-in Home Assistant cards, from `tile`, `entities`, `glance` and `button` (and `entity-button`, its old name) to `thermostat`, `humidifier`, `calendar`, `logbook`, `picture-elements`, `history-graph`, `media-control`, `statistic`, `date`, `plant-status`, `distribution`, `timer-list`, `toggle-group`, `shortcut` and `alert`, the energy dashboard's `energy-distribution`, its four gauges, its date picker (`energy-date-selection`, `energy-compare`) and its seven charts (`energy-usage-graph` to `power-sources-graph`), the Home dashboard's `home-summary`, `updates`, `repairs`, `discovered-devices`, `empty-state` and `starting`, and the legacy `shopping-list` and `section` names. The `iframe` card has a native frame, but its page runs in a browser island of its own, or opens the view in Home Assistant's frontend when it shows one of Home Assistant's own pages (see [Built-in cards](#built-in-cards)) | Native Android views and Canvas drawing: no JavaScript and no browser process |
| **Tier 2: Native HACS fast-paths** | 34 popular HACS cards: button-card (without JavaScript templates, unless [Vitro runs them](#javascript-in-cards)), every Mushroom card but the update card (entity, light, fan, cover, climate, person, template, title, chips, media player, lock, alarm, vacuum, humidifier, number, select and the empty spacer), Bubble Card's separator and its switch, state and name buttons, mini-graph-card, mini-media-player, clock-weather-card, horizon-card, weather-card, modern-circular-gauge, bar-card, auto-entities, and the mod-card, swipe-card, stack-in-card, vertical-stack-in-card and layout-card containers, with layout-card's gap-card and layout-break. | Native Kotlin renderers, with Home Assistant `render_template` subscriptions for Jinja2 templates |
| **Tier 3: Micro-Islands** | Any other `custom:*` card, and any custom card that uses something Vitro can't draw faithfully (see [What Vitro draws natively](#what-vitro-draws-natively)), including full-screen `type: panel` cards and wrapper cards that build their inner cards with `loadCardHelpers` | A small inline Lovelace shim (`hass.callWS`, `hass.callService`, `hass.callApi`, `hass.localize`, `hass.formatEntityState`, `hass.config`, `<ha-icon>`, HA's entity, device, area and floor registries, and a `hass.states` proxy that tracks which entities a card reads) with the resolved theme variables, in GeckoView only |

An island's `hass` has what HA's frontend gives a card, but it only costs what the card reads. The registries (`hass.entities`, `hass.devices`, `hass.areas`, `hass.floors`) are fetched when a card first reads one. Every island shares that one feed, which follows HA's registry updates and stops when the last island goes. An island starts with the states of its own card's entities. Those are the ones its config names, including any a template names in quotes or after `states.` (a button-card JavaScript template's `states['sensor.x']`, an ApexCharts `data_generator`, a Jinja `states('sensor.x')` or `states.sensor.x`), plus the members of a group it names. The dashboard's subscription follows all of them from the start. When a card looks up another entity, that lookup comes back empty on the first render, the entity joins the subscription, and the card draws again as soon as the state arrives a moment later. A card that walks `hass.states` (`Object.values`, `for…in`), as a to-do summary or an auto-entities-style filter does, gets every state in Home Assistant's order and makes its view follow every entity. Later pages of that card start with every state. A card that only looks entities up by id keeps the view's own short list. An island also sees a header height of 0, as HA's kiosk view does with its header hidden, so a panel card sized to `calc(100vh - var(--header-height))` fills the screen. Like HA's, every state change gives the card a new `hass.states` (an entity that didn't change keeps its object), so a card that compares the old and new state of its entity before drawing again sees the change. The island also has HA's `action-handler`, which many cards bind their tap, hold and double tap to, and `ha-svg-icon`. A card that draws with one of Home Assistant's own elements the island doesn't have sends its view to Home Assistant's frontend, as described below. A card whose script doesn't define its element (an old card type a newer release dropped, such as `custom:better-thermostat-ui-card`), or whose `setConfig` throws, shows Home Assistant's error card, as HA does, instead of an empty island.

Tier 3 never uses `android.webkit.WebView`. Each island is served from `VitroIslandServer`, a tiny HTTP server bound to IPv4 loopback (`127.0.0.1`), and loaded into GeckoView, so the Android system WebView, which is missing or too old on some of these panels, is not a dependency. A dashboard whose cards all draw natively never starts GeckoView at all.

Each island card gets one GeckoView page, which stays open only while the card is on the dashboard. A reconnect, a dashboard edit to other cards and a theme change all keep the page, and a new theme restyles it in place. When the card's own config changes or the card is removed, its page closes. Islands on a view that isn't on screen, or under one of Home Assistant's own pages, stop drawing until their view comes back.

Islands are kept to what the panel can run, and an island that can't draw says so instead of showing an empty card:

| Situation | What happens |
|---|---|
| A view would open more island pages than the device runs at once: 4 below about 1.5 GB of RAM (the Mirror), 6 on a 2 GB panel such as the S1, 12 from 2 GiB (a tablet). These are rough limits, set with a blank island's size on a tablet in mind, and haven't been measured on the S1 or the Mirror yet. Cards inside stacks, grids, swipe and layout cards count, and so do iframe cards | The view opens in Home Assistant's frontend, which draws all of it with one browser session |
| A card's script is slow to load | Home Assistant's error card shows while the page keeps waiting, as Home Assistant's own page does, and the card appears once its script defines it. After 2 minutes the page gives up |
| The panel's entity states don't reach the island within 8 seconds | The card's place shows "Connection lost. Reconnecting…" in Home Assistant's own words, and the card draws once the states arrive. A card is never drawn with no states |
| An island's page dies twice within 5 minutes | Vitro gives up on that card, and its views open in Home Assistant's frontend instead of reopening it again and again |
| A card keeps failing on the same missing part of `hass` in three updates in a row, or throws and draws nothing | Its view opens in Home Assistant's frontend |
| A card draws nothing at all | Its place collapses, as in Home Assistant. A very long card grows to at most three screens (and at least 1,200 CSS px) |
| A link or a `url` action in an island | Opens in the panel's page, with Back to return, instead of replacing the card |

An island stays connected to the app for as long as its card is on the dashboard, also while its view is hidden. The app pings it every 30 seconds, and the browser answers on its own, so a quiet card keeps its one connection and isn't sent the whole state again.

Many cards keep small things in the browser's `localStorage`, such as a snoozed row, a collapsed section or the selected tab. Every island shares one address on the panel, which stays the same from one app start to the next, so what a card stores there is still there after a restart. An island also starts from what Home Assistant's own web page keeps on this panel: whenever that page runs, the app keeps a copy of its storage (never sign-in tokens or anything else named like a credential), and each island takes it in before its card loads. A value Home Assistant's page changed since wins, and a value only the card changed in the island stays. It goes one way: what a card changes in an island doesn't reach Home Assistant's web page. Another app holding that address at start moves the islands to a new one, where their storage starts again from Home Assistant's copy.

Non-dashboard pages, such as `/auth/authorize` for panel sign-in, history, settings or the Blueprint import dialog, are handed to the wrapped fallback `Engine`, which loads them from Home Assistant itself. Their WebSocket and sign-in work as they do with Vitro off.

The way back from such a page always leads to the native dashboard:

| On a Home Assistant page | What happens |
|---|---|
| Back | Goes back within that page first, for example from `/config/energy` to `/energy`. After that, it returns to the dashboard view you came from |
| Reload dashboard (the panel menu, the Manage page or Home Assistant's button) | Returns to the dashboard view the panel last showed, or to the dashboard it's set to |
| A tap in Home Assistant's sidebar or a link to a dashboard | Vitro draws that dashboard natively, a dashboard with no saved config too (see [Dashboards Home Assistant generates](#dashboards-home-assistant-generates)). The default dashboard with no config, when Home Assistant has no `lovelace` dashboard, is Home Assistant's Home panel, which Vitro draws too. Home Assistant's frontend going to the Home panel itself (its sidebar, or its router replacing a page you can't open) stays in its frontend: Back, Reload dashboard and Home return to Vitro |

Each page Vitro opens this way starts with no history of its own, and Home Assistant's frontend stops once the panel is back on the native view. While a page is open, the dashboard's islands stay hidden behind it.

Some dashboards and views go to that fallback too, so the panel shows them as Home Assistant draws them instead of an empty page:

- **Dashboards, views and sections made from a strategy**, such as the Areas or Map dashboards, or a custom strategy, except `original-states`, the Home panel's overview, Media players, area, Other devices and starting views, and the Lights, Climate, Security and Maintenance panels' views, which Vitro generates itself (below). Home Assistant's frontend builds their cards in JavaScript, and Home Assistant has no API that returns what it builds, so Vitro has no cards to draw. A strategy on the dashboard sends the whole dashboard; a strategy on a view or a section sends only that view.
- **Views with a built-in card Vitro doesn't draw yet**, such as `map`. Islands can't draw Home Assistant's built-in cards, so the view opens in Home Assistant's frontend, which draws all of it with one browser session. So does a view with a `shortcut` card that has no `label` or `icon` of its own and opens a dashboard, a view or a panel, or runs an action: Home Assistant names it after that page or action, which only its frontend knows. So does a view with a custom card that follows Home Assistant's energy date picker, such as `custom:sankey-chart` with `energy_date_selection: true`: an island has no energy collection to follow.
- **Views with a built-in card whose config has something Vitro doesn't draw exactly as Home Assistant does**, such as an `entities` card's `cast` row or most custom rows, a tile feature Vitro doesn't have or an analog clock. The same goes for a custom container Vitro draws (mod-card, stack-in-card, vertical-stack-in-card, layout-card) when an option it doesn't draw sits around a built-in card, and for the view's own header, footer, badges and sections. The rule is described under [What Vitro draws natively](#what-vitro-draws-natively).
- **Views with more islands than the device runs at once**, and views whose island card was given up on (see the table above).
- **Views with a custom card that draws with Home Assistant's own elements.** A few custom cards build their main control from elements of Home Assistant's frontend instead of shipping them, such as Better Thermostat's climate card, whose dial is Home Assistant's thermostat dial. An island has no Home Assistant frontend, so the card would show without them. The island notices this itself: once the card has drawn, it looks through everything the card drew, inside every shadow root and nested card, for elements named like Home Assistant's (`ha-…`, `hui-…`, `state-…`, `more-info-…`) that nothing on the page defines. When one is still undefined a few seconds later, the view opens in Home Assistant's frontend, and every view with that card type does the same for the rest of the session, until the dashboard's scripts change. No card is named in Vitro: Better Thermostat's mini card, which ships its own pieces, stays an island. The log line for the view names the card and the elements it missed.
- **Views with a layout Vitro doesn't draw**: any view `type` other than the ones in Tier 1, such as another custom layout. Vitro never guesses masonry for one.

The other views of the dashboard stay native. A view never goes back and forth: once it opens in Home Assistant's frontend for a card like that, Vitro doesn't take it back to draw the card again. The way back from one of these pages works as from any other Home Assistant page: Back, Reload dashboard and a tap on a dashboard return to the native view.

The island server only serves islands. Its proxy forwards what a card loads (`/api/`, `/local/`, `/hacsfiles/`, Home Assistant's static files and media, and the folders of the dashboard's own Lovelace resources), and only to an island page, whose address holds a random key, so other apps on the device can't use it. On the legacy engine, which loads only the dashboard's origin, the island server's loopback address is the one other origin it allows, and each page stays on its own origin: Home Assistant's pages never reach the island server, and islands never reach Home Assistant except through it.

### Dashboards Home Assistant generates

Three kinds of dashboard have no cards saved in Home Assistant. Its frontend makes them up as it opens them, and Vitro makes them up the same way, then draws them like any other dashboard:

| Dashboard | What Vitro draws |
|---|---|
| A dashboard with no saved config | Home Assistant's default for it: one sections view, its one section headed "New section" in your language. The default dashboard (`/lovelace`) with no config, when Home Assistant has no dashboard called `lovelace`, goes to Home Assistant's Home panel (`/home`) instead, as in Home Assistant, drawn as below |
| Home Assistant's Home panel (`/home`, `strategy: {type: home}`) | The `starting` view while Home Assistant starts, then the overview (`home-overview`) and Media players (`home-media-players`). Media players groups controls by floor and room, with unassigned players last. Each area (`home-area`) shows its controls, scenes, devices and automations. Cameras show stills. Administrators can open Home Assistant's area editor and settings from the room. Other devices (`home-other-devices`) groups unassigned entities by device. For an administrator, each device's heading opens its page in Home Assistant, and its Assign area button opens Home Assistant's own dialog and comes back when that closes. Recovery mode and any view with an unsupported card also open in Home Assistant. |
| Home Assistant's Lights panel (`/light`, the `light` view strategy) | Its one view, under the panel's header ("Lights"), whether opened from the sidebar (`/light`, with the menu button or none beside a docked sidebar) or from Home with `?historyBack` (with a back arrow), whenever Home Assistant lists the panel for the user. Generated again when a registry, Home Assistant's config or its panels change, as Home Assistant's. |
| Home Assistant's Climate panel (`/climate`, the `climate` view strategy) | The same as the Lights panel: its one view, under its header ("Climate"), from the sidebar or with `?historyBack` from Home. Each area's temperature and humidity sensors get a trend graph, and each device the tile feature Home Assistant picks for it (a thermostat's target temperature, a fan's speed, a cover's open and close). |
| Home Assistant's Security panel (`/security`, the `security` view strategy) | The same as the Lights panel, from the sidebar or with `?historyBack`: its favorites, each area's cameras, locks, alarm panels, doors, windows and safety sensors, and, in its sidebar ("Activity" on a single column), the active alerts and the activity log, from the panel's alerts and favorites in Home Assistant. It follows those settings while it's open. On Home Assistant 2027.1 it leaves out the devices hidden there from the areas and the activity, as the Climate and Maintenance panels do from theirs. An administrator's header has Home Assistant's pencil, which opens its own editor on its page and comes back when that closes. When the settings can't be read, an administrator gets Home Assistant's page. From 2027.1 Lights, Climate and Maintenance have the same pencil and do the same. |
| Home Assistant's Maintenance panel (`/maintenance`, the `maintenance` view strategy) | From the sidebar or from Home with `?historyBack`. Shows battery and problem sensors by floor and area, including healthy batteries and resolved problems. Area headings link to Home’s area pages when Home is available. |
| Home Assistant's Energy panel (`/energy`) | On Home Assistant 2026.12, **Energy** in the sidebar opens the native Energy panel. Home also offers **Today's energy** if you track grid imports. The Summary, Electricity, Gas, Water and Now tabs match your sources and device meters. Summary, Electricity, Gas and Water share a date and comparison. Now starts a new day at midnight and shows live rate badges, battery charge and flow diagrams without a date picker. Electricity, Gas and Water offer Combine for multiple meters of the same kind. The native page follows the panel's hidden cards, shows distribution and gauges beside the charts on a wide screen, and opens the current tab's settings when you tap Edit. Home Assistant handles earlier releases, initial setup and homes over the live sensor limit. |
| A dashboard or view saved as `strategy: {type: original-states}` (Home Assistant's old auto-generated Overview) | The cards Home Assistant generates: a card for each area, then legacy groups, the energy card, people, one card per domain (helpers together) and one per device without an area, with the same order, titles and hidden entities. It's ported from Home Assistant's own `generate-lovelace-config.ts` (2026.12), and `OriginalStatesStrategyTest` checks it against what Home Assistant's code generates for the same home (`tools/vitro-parity/original-states-oracle.mjs`). It's generated again whenever an entity, device or area changes in Home Assistant's registries, as Home Assistant's view is |

What the generated view holds is drawn by the usual rules: a card or option Vitro doesn't draw yet, such as the map, opens that view in Home Assistant's frontend. A person without a picture gets Home Assistant's initials picture, drawn natively, in Home Assistant's default theme colors rather than your theme's.

## What works

"Compared with HA" means the [parity harness](#the-parity-harness) draws the card in Home Assistant's own frontend and in Vitro, at the size and density of the S1, a tablet and the Mirror, and checks they match. Cards marked "not yet" draw natively but haven't been checked that way, usually because the reference Home Assistant has no entity or no copy of the card to compare against.

### Built-in cards

| Card | Compared with HA | What to know |
|---|---|---|
| `tile` | Yes | Fifteen tile features draw natively under or beside (`features_position: inline`) the tile (listed under [What Vitro draws natively](#what-vitro-draws-natively)). Any other feature opens the view in Home Assistant's frontend. The climate, person, timer and update tiles show their badge, countdown or install status as Home Assistant does, and button, scene and input button tiles when they were last pressed or activated. How each of the tile's options is drawn, checked against Home Assistant's source, is in its [source audit](docs/source-audit/tile.md) |
| `entities`, `entity-filter` | Yes | Entity rows of the domains Vitro draws with Home Assistant's own controls (toggles, `number` and `select` rows, script, scene, button, lock, `cover`, `valve`, `climate`, `water_heater`, `humidifier`, `media_player` and `weather` rows, the text, date and time rows with their fields, and the plain state of sensors and the like), the `divider`, `section`, `attribute`, `simple-entity`, `toggle-entity`, `button`, `call-service`, `perform-action`, `text`, `weblink`, `buttons` and `conditional` rows, a `custom:mushroom-template-card` or `custom:mini-graph-card` as a row, and an entities card's `buttons`, `graph` or `picture` header and footer (an `entity` card's footer too). An explicit type that's the one Home Assistant gives the entity's domain (`climate-entity` on a climate) is the same row. Another domain's `*-entity` type, a `cast` row or another custom row opens the view in Home Assistant's frontend |
| `button`, `entity`, `glance`, `heading`, `light`, `alarm-panel` | Yes | |
| `area` | Yes | Summaries use the entity’s own area, then its device’s area, then the immediate parent device’s area. Hidden, diagnostic and configuration entities stay out. |
| `entity-button` | Yes | Home Assistant's old name for `button`, drawn by the same card. Without an `entity`, it shows Home Assistant's error card, as Home Assistant does |
| `updates`, `repairs`, `discovered-devices` (Home Assistant's administrator tiles), `empty-state`, `starting` | Yes | The tiles count what Home Assistant's do and show only to an administrator, as Home Assistant's; with no `tap_action` the discovered-devices tile opens the integrations page (Home Assistant opens its add-integration dialog there). An administrator's empty home's Add new device (a `fire-dom-event` Home Assistant's Home panel answers with its add-integration dialog, which no URL opens) opens the integrations page, whose Add integration opens that dialog. An `empty-state` button with any other `fire-dom-event` action, and `recovery-mode` (Home Assistant's error log), open their view in Home Assistant's frontend |
| `statistic`, `date`, `plant-status`, `toggle-group`, `shortcut`, `alert` | Yes | A `shortcut` named after the page or action it opens opens its view in Home Assistant's frontend. A `statistic` can follow the energy date picker (`energy_date_selection`), and so can a `statistics-graph` |
| `distribution` | Yes | A tap on the bar opens More Info, one on the legend takes an entity out of the bar. Values in kW and W count on one scale |
| `timer-list` | Yes | Live, with the buttons its entity takes and the Add timer dialog. It counts once a second, and only while you can see it. More Info of a `timer_list` entity opens in Home Assistant's frontend |
| `home-summary` (Home Assistant's Home dashboard) | Yes | The alerts, lights, climate, security, media, maintenance, presence and `energy` summaries, counted from your states, Home Assistant's registries and today's energy statistics as its frontend counts them |
| `shopping-list`, `section` | Yes | Home Assistant's older names: the to-do list card on the shopping list, and its error card |
| `iframe` | No | Its page in a browser island of its own, sized and sandboxed as Home Assistant does. An iframe of one of Home Assistant's own pages opens the view in Home Assistant's frontend |
| `thermostat` | Yes | A heat/cool range shows both targets, as Home Assistant does. With `show_current_as_primary`, the current temperature is the big number and the target is under it. Its `features` are drawn for every type that shows something on a climate or a water heater: `climate-hvac-modes`, `climate-preset-modes`, `climate-fan-modes`, `climate-swing-modes`, `climate-swing-horizontal-modes`, `water-heater-operation-modes`, `target-temperature` and `target-humidity`. Any other feature opens its view in Home Assistant's frontend |
| `humidifier` | Yes | `show_current_as_primary` too. With its `features`: `humidifier-toggle` (on every humidifier card Home Assistant's card picker makes), `humidifier-modes` and `target-humidity`. Any other feature opens its view in Home Assistant's frontend |
| `gauge` | Yes | Severity colors, `segments` and `needle: true` |
| `sensor`, `history-graph`, `statistics-graph` | Yes | See [Graphs](#rendering-like-home-assistant-does) |
| `weather-forecast` | Yes | Current conditions and daily, hourly, twice-daily or legacy forecasts (`forecast_slots >= 1`) |
| `clock`, `markdown` | Yes | The digital clock; the analog one opens the view in Home Assistant's frontend. A few Markdown tags draw nothing (see [What Vitro draws natively](#what-vitro-draws-natively)) |
| `picture`, `picture-entity`, `picture-glance` | Yes | With `camera_view: live`, a camera plays the way Home Assistant's player picks its stream: WebRTC, then HLS, then MJPEG, moving down the list when one fails, and showing stills when none plays. A camera on MJPEG because its video failed tries the video again while you can see it, after 15 seconds at first and up to 5 minutes later on (always 5 minutes for one that can talk or may be a doorbell), and keeps the MJPEG picture until the video draws. See [WebRTC cameras](#webrtc-cameras). Up to four cameras play video at once; any others play MJPEG until one stops. The cards' frame is compared with HA, the video itself isn't. A `data:` picture is drawn too: a png, jpeg, gif (its first frame) or webp up to 2 MB, or an SVG made only of shapes, groups and Roboto text that Vitro's SVG renderer draws as a browser does. Any other `data:` picture opens the view in Home Assistant's frontend. A picture by URL that is an SVG file (a path ending `.svg` or `.svgz`) opens the view in Home Assistant's frontend too: Vitro's picture loader decodes bitmaps only |
| `picture-elements` | Yes | `state-icon`, `state-label`, `state-badge`, `icon`, `service-button` (`action-button`), `image`, and `conditional` elements holding them (shown while their conditions pass) are drawn natively, with `left`/`top`, `width`/`height`, `opacity`, `--mdc-icon-size`, `font-size`, literal `color`, and non-shearing 2D `transform` styles. A `custom:button-card` element is drawn as Vitro's own button-card when its `style` sets its width (`width`, or both `left` and `right`) and Vitro draws that button. Any other one opens the view in Home Assistant's page, as a browser view can't show the picture behind it. An `image` element whose `tap_action`, `hold_action`, and `double_tap_action` are all `none` lets taps pass through to elements underneath (unlike HA). Custom elements or unsupported styles open the view in Home Assistant's frontend |
| `media-control` | Yes | **Browse media** opens the player's media in Vitro, folder by folder. Playing is native too (`media_player.play_media`, once for each tap). Searching, picking another player and managing files open Home Assistant's page at the same folder |
| `todo-list`, `calendar`, `logbook` | Yes | Read live from Home Assistant. The calendar shows month, day and list views. Tap any event to read its details in Vitro. For calendars that support editing or deleting events, **Edit in Home Assistant** opens the Calendar page. Find the event on the calendar named in the dialog. Home Assistant checks your permissions when you make changes. |
| `grid`, `horizontal-stack`, `vertical-stack`, `conditional` | Yes | |
| `energy-distribution` and the `energy-grid-neutrality-gauge`, `energy-self-sufficiency-gauge`, `energy-solar-consumed-gauge` and `energy-carbon-consumed-gauge` cards | Yes | Today's energy from Home Assistant's own statistics, one shared set of requests for every energy card on the dashboard. If Home Assistant refuses one of them, only the cards that need it say so, and Vitro asks for it again after 30 seconds, 2 minutes, then every 10. The dots move only while the card is on screen and the panel's animations are on |
| `energy-date-selection` and `energy-compare` | Yes | The period every energy card with the same `collection_key` shows, and what it's compared with. A preset is remembered on the panel; Home Assistant's own energy dashboard doesn't see it. Of a preset picked here and one picked in Home Assistant's page on this panel, the later one counts. "Download data" isn't possible on a panel and says so |
| `energy-usage-graph`, `energy-solar-graph`, `energy-gas-graph`, `energy-water-graph`, `energy-heat-graph`, `energy-resource-graph`, `energy-devices-graph`, `energy-devices-detail-graph`, the same two for gas, water and heat (`gas-devices-graph`) and `power-sources-graph` | Yes | A tap says what a period used, and the legend hides a series (a long press hides the others). Two taps or a pinch zoom in on part of the time, as on a history graph; the devices chart has no zoom, in Home Assistant either. The devices a chart hides, and whether `energy-devices-graph` is bars or a donut, are remembered on the panel |
| `energy-sources-table`, `energy-grid-balance`, `energy-sankey`, `power-sankey`, `water-sankey`, `water-flow-sankey`, `gas-sankey`, `gas-flow-sankey`, `heat-sankey`, `energy-resource-sankey` and `energy-resource-flow-sankey` | Yes | Tap a flow to see how much it carries, or tap a device to open it. Double-tap or pinch to zoom, then drag to pan |
| Any other built-in card, such as `map` | No | Its view opens in Home Assistant's frontend |

An `image` in `picture-elements` can play an animated WebP on Android 9 or later. For example, use
`state_image` to show turning blades while a fan is on and a still picture when it stops. Keep each
file at or below 256 KiB and its canvas at or below 65,536 pixels. Vitro plays up to eight visible
animations at once. It shows the first frame on older devices, when Android animations are disabled,
or when an image exceeds these limits. Turning off Android animations during playback returns the image
to its first frame. An animation that finishes its last loop keeps the final frame on screen until the
element is hidden or its image changes. Hidden elements release their decoders.

### HACS cards

| Card | Compared with HA | What to know |
|---|---|---|
| Mushroom entity, light, fan, cover, climate, person, lock, media player, alarm, number, select, vacuum, humidifier, template and title cards | Yes | How the shared parts, the template card and the entity card are drawn, checked against Mushroom's source, is in their [source audit](docs/source-audit/mushroom.md) |
| Mushroom chips card | Yes | Entity, template, weather, action, spacer and conditional chips (a `light`, `menu` or `back` chip sends the whole chips card to an island). The card's own card-mod styles aren't all applied yet, and a chip's own card-mod sets that chip's `--chip-*` variables |
| Bubble Card | Yes | The separator and the switch, slider, state and name buttons, drawn from Bubble Card 3.4.3's own styles, with their plain sub-buttons (icon, name, state, actions, visibility, groups, a bottom row and the two grid layouts), the [media player](../../docs/research/vitro-bubble-media-player.md) with its cover, buttons and volume slider, nested attributes and forecast texts, and a card's `styles` while they're plain CSS from [a fixed list](../../docs/research/vitro-bubble-styles.md). A sub-button that is a menu or a slider, other `styles` (templates, state classes, layout), a card's own `state_content`, a media player's `main_buttons_*`, a card under 0.8 rows, unsupported attribute paths and other card types go to an island, and so does every Bubble card on a Home Assistant that uses Bubble Card modules |
| mini-graph-card | Yes | Drawn from mini-graph-card 0.13.0's own source: the smoothed, filled line (or `fill: fade`) or bars, by interval, day or hour, its points, the name, icon and states, the legend, the bound labels on both axes, the extrema and average, `color_thresholds`, several entities, `aggregate_func` and the bounds options. `state_map`, `logarithmic`, an attribute's history, the alignments, more than one secondary state, extrema over more than a day and a `card_mod` or `style` sheet still go to an island ([how it's drawn](../../docs/research/vitro-mini-graph.md)) |
| mini-media-player | Yes | Drawn from mini-media-player 1.16.12's own source: the icon or the art's thumbnail, the name and media line, the power button, the volume slider (or its buttons and level), the media controls, shuffle, repeat, jump and stop, the progress bar and its times, the `cover`, `full-cover` and `full-cover-fit` art, `group`, `scale`, the idle view, the source menu, a `background` picture, `shortcuts`, the `tts` text field, `speaker_group` (its size behind the name, and its list on `sonos`, `media_player` and `heos`), the card's theme variables and every `hide` flag but `sound_mode`. `artwork: material`, `adaptive_color`, `info: scroll`, speakers on another platform, the sound menu, `icon_image` and `idle_view.after` still go to an island ([how it's drawn](../../docs/research/vitro-mini-media-player.md)) |
| modern-circular-gauge | Yes | The standard, half and full rings (`gauge_type`, `rotate_gauge`), drawn from modern-circular-gauge 0.15.0's source and filling their slot as the card does: `min`, `max`, `segments`, `start_from_zero`, the state with its unit and `decimals`, the name, the icon, the card's own warning for a missing, unavailable or non-numeric entity, its countdowns (a timestamp sensor, a timer, a button or a scene, with `show_seconds` and `time_format`), and Jinja templates in `name`, `min` and `max`. The needle, smoothed segments, a secondary or tertiary entity, the graph, a templated entity or icon, JavaScript templates and the style options go to an island |
| horizon-card | Yes | Horizon Card 1.5.3 with its default graph, moon and five solar events, including `language`. Vitro uses Home Assistant’s location, elevation, time zone and clock preferences. Without a valid location or with other options, the whole card stays in a web island. |
| clock-weather-card | Yes | Drawn from clock-weather-card 3.1.0's source: the header's default rows (the weather icon, the temperature and condition, the clock and the date, in the card's locale and the profile's 12 or 24 hours), the forecast strip (hourly with "Now", sunrise and sunset and the chance of rain, or daily with each day's low) and the forecast list's temperature bars on its gradient with today's dot, in °C or °F, in any of its four icon styles, still or animated. Animated icons move about 15 times a second and rest a minute after the last touch. On a panel with 2 GB of memory or less only the header's icon moves. The clock ticks on the minute. Custom header rows and segments, `additional_sensors`, the strip's other attributes, time patterns and font sizes, and the list's row height and bar thickness go to an island |
| bar-card | Yes | Drawn from bar-card 3.2.0's source: the title, the bars in rows of `columns`, each with its icon, change indicator, name and value inside, outside or off, `height` (a number or a length in `px`), `min` and `max`, `severity` (the last matching range's color, icon or `hide`), `decimal`, `limit_value`, `complementary`, `attribute` and the reversed directions. Values show as bar-card shows them: the state's own digits and a space before the unit ("21.37 °C", "30 %"), and a state that isn't a number fills the bar, except `unavailable`, whose bar is empty, in `--bar-card-disabled-color` (with `limit_value: true` bar-card clamps it to a number first, NaN, so it too fills the bar in its usual color). The change animation, `target`, `positions.minmax` shown `inside` or `outside` (`off` is drawn), `width`, `stack`, `entity_row` and upright bars go to an island |
| vertical-stack-in-card | Yes | Its cards as one card with no gap, each without its border and shadow but with its own fill and corners, as vertical-stack-in-card 1.1.4 does. A stack of Home Assistant's, lazy-loaded built-in cards (such as `gauge`, `markdown`, `conditional` and `entity-filter`, matching a fresh page load), `auto-entities` or `layout-card` inside it keep their borders, and `divider` draws a 1 px line, as in Home Assistant. `horizontal: true` sets them in a row, each as wide as its `grid_options.columns` asks. Its `styles`, a title over a row, a card's `visibility` (which it ignores), and `custom:swipe-card` inside it go to an island, or open the view in Home Assistant's frontend when a built-in card sits inside |
| auto-entities | Yes | Filters by domain, entity id, name, state, attributes and group, with `not`, `or`, `and` and `sort`. Another filter key, such as `area` or `template`, sends the card to an island. The rows it matches are checked as they're found: one Vitro doesn't draw natively opens the view in Home Assistant's frontend |
| mod-card (card-mod) | Yes | Wraps a single `card:` in card-mod 4.2.1's unstyled `ha-card` (`background: none; box-shadow: none; border: none; transition: none`), applies `mod-card`'s own `card_mod` to the wrapper, keeps the child's own `card_mod`, and honors `report_size` for `getCardSize`. Legacy top-level `style:` and child `visibility:` (which mod-card ignores) fall back |
| stack-in-card, layout-card | Yes | layout-card's masonry, horizontal, vertical and grid layouts, and without a `layout_type` Home Assistant's own masonry columns, which Home Assistant itself has drawn blank since 2026.11. A grid puts each card where its `view_layout` says, as the browser does: `grid-area`, `grid-column` and `grid-row` with lines and spans, `place-self`, and cards that lie over each other or past the grid's columns. As in layout-card, a grid's gaps are `grid-gap`, `grid-row-gap` and `grid-column-gap`; it never reads `gap`, `column-gap` or `row-gap`. Any other layout goes to an island, or opens the view in Home Assistant's frontend when a built-in card sits inside it |
| button-card | Not yet | Drawn natively without JavaScript templates (`[[[ … ]]]`): its layouts, `state:` rules, colors, styles, actions and lock, with the dashboard's `button_card_templates` merged in. A config with JavaScript, a card or HTML in it, a timer's countdown, or a style outside the subset goes to an island (see [What Vitro draws natively](#what-vitro-draws-natively)) |
| swipe-card | Not yet | Its cards as swipeable pages with bullets or `1 / 3` pagination. Swiper effects, arrows and the scrollbar go to an island, unless a built-in card sits inside it |
| weather-card (bramkragten) | Not yet | The current conditions and the details. Its forecast reads an attribute Home Assistant no longer sets, so there's none, as in Home Assistant |
| Mushroom empty card | Not yet | Draws nothing and keeps its place in the grid |
| Any other custom card | — | Goes to an island, drawn by its own script |

To check a dashboard before you turn Vitro on, paste it into the [compatibility check on glassworks.dev](https://www.glassworks.dev/blueprints#vitro-check). It routes every card with the same rules as the panel.

## More-Info dialogs

Opening More-Info (a tap or hold on a tile, a button, an entity row or a Mushroom card) shows a native dialog styled after Home Assistant 2026, with no web view involved.
Like Home Assistant's, it's a centered dialog 580 px wide when the screen is wider than 870 px and taller than 500 px
(the Pixel Tablet), and a bottom sheet as wide as the screen otherwise (the S1 Plus, the Mirror). It draws on the
dialog color of your own theme, never on the view's theme, so a view with see-through cards still gets a solid dialog.
Its title names the entity on two lines, as Home Assistant does: the area and device over the entity's own name.
Like Home Assistant's bottom sheet, the sheet follows a finger that drags it down. A quick swipe down closes it, and a
slower drag closes it once it's past half its height, or else it settles back. A drag that starts on a slider, the
color wheel, the thermostat dial, a chart or a row of options, or in content that's scrolled down, moves that instead.

| Entity | Dialog |
|---|---|
| Light | Brightness dimmer, an HSV color wheel, a Kelvin color-temperature picker, and color swatches |
| Climate | A circular thermostat dial with mode buttons, and two thumbs for a heat/cool range |
| Cover | A top-down position slider |
| Media player | Cover art, track details and position, transport, repeat, shuffle, volume and power follow the player’s state and capabilities. Source and Sound mode have searchable lists above four options. Browse media and Join open Home Assistant’s More Info dialog, where you choose the action again. |
| Fan, lock, script and scene | Their controls as in Home Assistant's dialog. A script that asks for fields opens Home Assistant's own dialog |
| Automation | Its on/off switch, when it last ran ("Never" if it hasn't), and Run actions, which skips its conditions |
| Timer | The time left counting down (a red pulse when it finishes), Home Assistant's hours, minutes and seconds field, Start, Pause, Set, Cancel and Finish as its state allows, and the presets from its settings. Editing the presets opens Home Assistant's own dialog |
| Weather | The condition's picture, the temperature with today's high and low, the pressure, humidity, wind (with its compass point) and visibility it reports, the forecast (a tab for each kind it offers; hourly and twice-daily entries under their day), and its attribution |
| Vacuum | Its status and battery, Home Assistant's robot posed for its state, the commands it supports and the fan speed. Cleaning by area too: the areas mapped to its segments by floor, picked in order, and "Start cleaning". Mapping segments to areas opens Home Assistant's own dialog |
| Update | The installed and latest versions, the release notes, the progress while it installs, and Skip, Clear skipped and Update. An update with the backup option, a Supervisor update and one that installs itself open Home Assistant's own dialog |
| Sensor, binary sensor and the like | Its icon, name, last change and state, then the last 24 hours: Home Assistant's 5-minute statistics for a sensor with a state class ("5-minute aggregated"), its state history otherwise, and "Show more", which opens the history page in Home Assistant's frontend (Back returns to the dashboard). Under it, the Activity section lists the entity's recent changes and what caused them, as Home Assistant's does |
| Number and input number | Its slider or box, then the history and the Activity section |
| Camera | A live stream, chosen as on the picture cards (WebRTC, then HLS and MJPEG) |
| Water heater | Current temperature, a target dial or a read-only ring, and menus for operation and away modes when supported. Unknown controls or invalid temperature limits open Home Assistant’s own dialog. |
| Humidifier | Current humidity when reported, a target dial with minus and plus buttons, and menus for power and any supported modes. A dehumidifier fills the dial from the other end. Unknown controls open Home Assistant’s own dialog. |
| Switch, input boolean and siren | A vertical switch, or separate Turn on and Turn off buttons for unknown or assumed states. A siren’s More controls button opens Home Assistant for tones, volume and duration. |
| Alarm panel | Its modes in a vertical selector, or while it's triggered, arming or pending, its pulsing status and Disarm. A mode that needs a code opens Home Assistant's code dialog: a keypad for a number code, a field for a text one |
| Select, input select | The options menu next to the entity's icon, then the history and the Activity section |
| Button, input button | Its icon, name and last press, a Press button, then the history and the Activity section |
| Alert | Its icon, name and last change, a toggle while the alert is active (turning it off acknowledges it), then the history and the Activity section |
| Event | Its icon and name, the time of the last event over its type, then the history and the Activity section |

Tapping an entry of a logbook card, of the Activity page or of More Info's Activity section opens Home Assistant's "Activity details": what changed and when, and under "What happened" what led to it, step by step (`cards/LogbookDetailDialog.kt`). The facts show at once and the steps when Home Assistant answers. After 10 seconds without an answer, Home Assistant's warning takes the spinner's place, and steps that come later still show. Only administrators get a run's "View trace" link, which opens in Home Assistant's own page.

An entity whose dialog Vitro doesn't draw as Home Assistant does opens Home Assistant's own dialog over the same view, in its frontend: person, valve, text and the other domains with a dialog of their own, a group with members, and an entity with a custom More-Info element. Closing it, or Back, returns to the native view where it was.

Tiles can also carry fifty-three of the features Home Assistant adds under or beside (`features_position: inline`) the card: `light-brightness`, `light-color` (hue by default, saturation, or both with one expanded at a time), `light-color-temp`, `light-color-favorites` (the ones saved in the light's settings, or Home Assistant's own), `light-effect` (with `effects`), `toggle`, `cover-open-close`, `cover-position`, `cover-tilt`, `cover-tilt-position`, `cover-position-favorite`, `cover-tilt-favorite`, `valve-open-close`, `valve-position`, `valve-position-favorite`, `fan-speed` (buttons or slider), `fan-direction`, `fan-oscillate`, `fan-preset-modes` (dropdown or icons, with `preset_modes`), `select-options` (dropdown or buttons, with `options`), `numeric-input` (slider or buttons), `climate-hvac-modes` (icons or dropdown), `climate-fan-modes`, `climate-preset-modes`, `climate-swing-modes` and `climate-swing-horizontal-modes` (dropdown or icons, with the modes each lists), `target-temperature` (buttons or slider), `target-humidity` (slider or buttons), `humidifier-toggle`, `humidifier-modes` and `water-heater-operation-modes` (dropdown or icons, with the modes each lists), `alarm-modes` (with `modes`), `lock-commands`, `media-player-source`, `media-player-sound-mode`, `media-player-volume-buttons`, `media-player-volume-slider`, `media-player-playback`, `temperature-forecast`, `precipitation-forecast`, `button` (with `action_name` and `data`), `counter-actions` and `timer-actions` (with the `actions` each lists), `timer-presets` (buttons or dropdown), `date-set`, on Home Assistant 2027.1 `timer-progress` and `time-set` (with `time_format`), `update-actions` (with `backup`; `ask` asks in Home Assistant's own words), `vacuum-commands`, `vacuum-fan-speed` (with `fan_speeds`), `lawn-mower-commands` (with `commands`), `lock-open-door` (it asks before it opens, and for the code when the lock has one) and `bar-gauge` (with `min`, `max`, `severity` and `segments`) (`area-controls` is also recognized on an entity tile and draws nothing, as in Home Assistant). A tile with any other feature or option, such as a custom feature, opens its view in Home Assistant's frontend.

A thermostat in `heat_cool` or `auto` with a low and a high target shows both, as Home Assistant does: on the
thermostat card and in More-Info, the dial gets two thumbs, and the − and + move whichever target you pick in the
middle of the dial. As in Home Assistant, that takes an entity that supports a target range (its
`TARGET_TEMPERATURE_RANGE` feature) and reports no single `temperature`; one that reports a single target too gets the
single control. Mushroom's climate card shows a pair of steppers
instead. The low target can't go above the high one.

## Accessibility

Vitro's controls work with TalkBack and with a keyboard or D-pad, the way Home Assistant's page works with a screen
reader:

- Controls are named after what they act on, and have the role Home Assistant gives them: a button, a switch (entity
  toggles), a check box (to-do items), a choice (HVAC modes, the tile's toggle), or a pressed button (the light's
  modes, the calendar's views).
- The thermostat dial and More-Info's brightness, speed, color temperature and position sliders read their value, and
  TalkBack's swipe up and down change it.
- With a keyboard or D-pad, Tab and the arrows move between controls and Enter presses them. On those dials and
  sliders, the left and right arrows change the value instead (page keys by a tenth, Home and End to the ends), and
  Enter switches between the two ends of a heat/cool range. Back or Escape closes More-Info, and focus stays in it
  while it's open.

## Themes

Vitro reads the themes Home Assistant already has, so a dashboard looks the same as it does in the browser:

- `frontend/get_themes` and `frontend/get_user_data` give the active theme, including the light and dark modes and a user's own theme choice.
- `var(--...)` chains resolve recursively, including `rgb-*` triples.
- Multi-stop linear and radial gradients, wallpapers and `box-shadow` elevation are drawn natively.
- Entity state colors follow the domain and the device class, such as amber for a light that is on.
- A view or a single card can set its own `theme:`, and `card_mod` styles apply on the container. So do Home Assistant's own card variables set there (`--ha-card-background`, `--ha-card-border-radius`, `--ha-card-border-width`, `--ha-card-border-color`, `--ha-card-box-shadow`), on the card or on a stack around it; a property such as `background` wins over its variable.
- A `card_mod` template gets card-mod's own variables: the card's `config`, the signed-in `user`'s name, the address's `hash` and `panel` (the dashboard and view). A custom card whose style names `browser` is drawn in an island, because only card-mod's script has that ID.

The resolved variables are also exported to Tier 3 islands, so native and custom cards match. An island starts from every variable Home Assistant's own page declares for the light or dark mode (its color, spacing and font tokens), puts the theme over them as Home Assistant applies it (with the `rgb-` triple of each hex color), and then the custom properties that the cards around it set in their `card_mod`. Home Assistant's variables that follow the theme, such as `--mdc-theme-primary`, follow it in islands too. A theme value that names one of Home Assistant's variables (`var(--ha-color-surface-default)`) resolves to Home Assistant's value, natively and in islands.

In an island, card-mod styles the card's `ha-card` as it does in Home Assistant, when card-mod is one of the dashboard's Lovelace resources. When it isn't (card-mod loaded through `frontend: extra_module_url`, as its own docs suggest), the island applies the card's plain `card_mod` style itself, where card-mod would put it. A templated style needs card-mod in the island. Either way, the native frame under the island takes the same background, border and corners, so `background: none; border: none` leaves no card behind it. A custom card in an island inside a `stack-in-card` gets stack-in-card's look too: no background, shadow or rounded corners of its own, unless the stack's `keep` options say otherwise.

An island's page draws the card's whole `ha-card`, border included, and fills the card's slot from its outer edge, as the card fills its slot in Home Assistant. In a sections view, the card in the page is as wide as Home Assistant's grid cell to a fraction of a pixel, so a card that sizes itself from its box, such as a chart, comes out at Home Assistant's size. The page also paints what lies under the card, since GeckoView gives a page an opaque canvas and the native views under it can't show through. On a view of one color it paints that color, or the stack's own fill for a card inside a `stack-in-card`. On a view with a gradient or a picture behind it, it paints the view's own background, placed where the island sits on the screen and kept in place as the view scrolls. Where an earlier card spills onto an island whose card lets it through (`card_mod: background: none`, a translucent fill such as the Glass theme's), the island draws that card over its page again, as much as its card lets through, since the page's own surface would otherwise hide it. The replayed card paints its content and its border but not its fill, so the island's own text stays readable under the card that spilled onto it, as in Home Assistant.

Vitro applies card-mod natively wherever it can draw the result the way Home Assistant does: the card's own surface (backgrounds, borders, corners, shadows, padding, a pinned position, fonts) and the inside of Markdown and clock cards. The details are under [Rendering like Home Assistant does](#rendering-like-home-assistant-does) and [What Vitro draws natively](#what-vitro-draws-natively).

## Fonts

Text draws in the font Home Assistant's page would use. Vitro reads a `font-family` list the way a browser does and uses the first family it can draw:

| Family | Where Vitro gets it |
|---|---|
| A font a Lovelace resource of type `css` declares with `@font-face` (also through `@import`, such as a Google Fonts stylesheet) | Downloaded from the same address the browser would use, then kept on the panel |
| Inter | Bundled with the app |
| Roboto, Noto, `sans-serif`, `system-ui` and the usual system names | Android's own sans-serif, which is Roboto |
| `serif`, `monospace`, `cursive` | Android's own serif, monospace and cursive fonts. Other generic names, such as `fantasy`, use its sans-serif |
| Anything else | Skipped, so the next family in the list is used, just as a browser skips a font it can't load |

The list comes from the theme's `--ha-font-family-body` (or `--primary-font-family`), from a card's own `theme:`, or from a card-mod `font-family` on the card (`ha-card { font-family: Lora, serif; }`), which every text in the card and in the cards stacked inside it inherits. Markdown follows its sheets' `font-family` element by element.

Text is set the way the panel's browser sets it: glyphs at their exact size and position, without hinting, so a size that falls between two pixels on the panel's screen draws as wide and as heavy as in Home Assistant.

A name or label too long for its line is cut where Home Assistant's page cuts it on the panel: the same letters stay before the "…", and where not even one letter fits before it, the text is clipped at its edge with no "…", as the browser draws it.

A few details keep this light on a small panel:

- **Nothing is downloaded until it's needed.** A dashboard with no `type: css` resources makes no request at all. Otherwise Vitro reads the stylesheets the first time it draws text, as the browser loads them with the dashboard, but fetches a font only once some text uses it.
- **Text never waits for a font.** While a font downloads, the text draws in the next family of the list, then draws again once the font arrives, as a browser does with `font-display: swap`. After a restart, fonts load from the panel's storage before the first view is drawn. If a font's server supplied an ETag or Last-Modified date at its original URL, Vitro checks for updates in the background on first use. If the network fails, Vitro keeps the cached face and retries on a later use. The wait starts at 30 seconds and doubles up to five minutes.
- **There are limits.** Vitro reads up to 8 stylesheets of 512 KB and loads up to 12 font files of 4 MB each, and keeps 24 MB on the panel. A font past a limit draws in its fallback, like a font that failed to load.
- **Formats:** TrueType, OpenType and WOFF. WOFF2 isn't decoded, so a face that offers only WOFF2 is skipped. Most stylesheets list a WOFF or TTF file next to it, and Google Fonts sends TrueType to Vitro.
- **Weights** are matched the way CSS matches them, and a missing bold or italic is synthesized, as a browser does. A variable font is drawn at the exact weight on Android 8 and later. On older versions, Vitro uses the family's nearest static face if the stylesheet has one, and otherwise the variable font's default weight.
- **Fonts split by script.** On Android 10 and later, Vitro combines `unicode-range` files for the same weight and style. Android looks for each character in the files in reverse CSS order, then uses the system fallback. This works for files containing just their declared characters. Extra glyphs in a file can still win outside its declared range ([#2628](https://github.com/GlassworksHQ/glassworks/issues/2628)). On older versions, or if the whole set can't load within the limits above, Vitro favors the Latin file and uses Android fonts for missing characters.

## Rendering like Home Assistant does

Vitro follows Home Assistant's own rules, so a dashboard never looks right only in Vitro:

| Part | What Vitro does |
|---|---|
| Markdown | Markdown follows HA's sanitizer: inline `style` and `class` attributes are dropped, and tags outside HA's whitelist show as text. Style the rendered Markdown through card-mod sheets instead. Content goes through the same steps as in the browser (`marked` with line breaks, then the sanitizer), and every element gets its style from the browser defaults, HA's markdown styles and the card's sheets. |
| card-mod | `card_mod.style` is a string or a selector map. The `"."` sheet styles the card (`ha-card { … }`, `:host { … }`) and `ha-markdown`; `"ha-markdown$"` styles the rendered Markdown and `"hui-clock-card-digital$"` the clock's digits. Declarations outside a rule are ignored, as they are in the browser. HA's own styles win specificity ties, so write `ha-markdown-element h2 { … }` to beat HA's `h2`. Custom properties set on the card, such as `--card-text-align`, `--mdc-icon-size` or `--vertical-stack-card-gap`, reach everything inside it. A theme's `card-mod-card` or `card-mod-card-yaml` applies as in card-mod: from the theme its `card-mod-theme` names, and not at all without that line. Only the card's own sheet is drawn (`.` in the YAML form): the ones under other selectors, and its other styles (`card-mod-row`, `card-mod-view` and so on), aren't ([#3812](https://github.com/GlassworksHQ/glassworks/issues/3812)). |
| Markdown sheets | Selectors by element, descendant and child, `:first-child`, `:last-child`, `:nth-child()`, `:first-of-type`, `:last-of-type`, `:nth-of-type()` (including `2n+1` forms), `:not()` and attribute selectors such as `td[width="0%"]`. Properties for typography, color and opacity, margins (they collapse like CSS), padding, width and height, backgrounds, border-radius and borders. Lines that don't wrap (`white-space: nowrap`), `text-overflow: ellipsis` on a box with `overflow: hidden`, which ends each line that doesn't fit in "…", and `-webkit-line-clamp` on a `display: -webkit-box` with `-webkit-box-orient: vertical`, on a paragraph or on a block that holds one (a clamp across several paragraphs isn't drawn yet). The unprefixed `line-clamp` does nothing, as in the browsers HA runs in. |
| HTML tables | `<table role="presentation">` rows and proportional bars: `<td width="N%" align valign>`, `border-spacing`, `table-layout: fixed`, cell backgrounds, and a rounded `overflow: hidden` table. |
| Images | `<img width height>`, block images (`display: block`, `width: 100%`), and `data:image/svg+xml` images built with Jinja, drawn natively from a small SVG subset. |
| Sections | HA's grid: the `--ha-view-sections-*` gaps and column widths, 12 columns per section with `--ha-section-grid-*` gaps, and each card's `grid_options` (or the size its type reports, such as a large clock's 6 x 2). Hidden cards and sections leave no gap. |
| Graphs | The sensor card, the history graph and the statistics graph ask Home Assistant for the same history and statistics its frontend does and draw them its way: the sensor card's hourly averages as a smooth line along the bottom, and full charts for the other two, with time and value axes, gridlines, a legend, timeline bars for entities without a unit, and the statistics' min-to-max band. A thermostat, water heater or humidifier draws its current and target temperature or humidity, shaded while it heats, cools, dries or humidifies. A legend longer than two rows ends in HA's "More" chip, which expands it (or starts expanded with `expand_legend`). On a touch screen the legend has the taller rows HA gives a finger; on a panel without one, such as the Mirror, it keeps the compact ones. The history graph's `label_position: below` puts each timeline row's name under its bar, and `split_device_classes` gives each device class of a unit its own chart, as HA's History panel draws its charts. In a fixed `grid_options.rows` slot the chart shrinks so the chart and its legend fill it, as in HA. A long statistics window (`period: 5minute` over weeks) is thinned out the way HA's chart thins it, off the main thread, keeping its gaps and the band's edges. The paths are built when the data or the size changes, never while drawing. |
| Language and formats | Text, numbers, dates and times follow the signed-in user's profile in Home Assistant, the same way HA's frontend reads it: the language, the number format (including "none" and the system's), 12 or 24 hours, the date order, the first day of the week and the time zone (the panel's or the server's). Words HA's frontend shows ("Unavailable", "Today", "Add item") come from the signed-in Home Assistant's own translation files, kept per HA version and language so a panel that can't reach HA still has them, and state names come from the backend in the same language, with English for anything a language is missing. Numbers, dates, plurals and relative times ("5 minutes ago") follow the rules HA's page gets from the browser, from a copy bundled with Vitro so every language matches. Changing the profile in HA redraws the dashboard right away. "System" means the panel's Android locale, which is what HA's own page sees on the panel. Two known gaps: Persian dates use the Gregorian calendar, and the calendar list's week title follows Chromium's wording, which differs from the panel browser's in a few languages (Japanese "2026/11/12～2026/11/18" instead of "2026年11月12日～18日"). |
| Home Assistant versions | Vitro follows the frontend of Home Assistant 2026.12 and reads which version the panel's Home Assistant runs. Where 2026.12 changed a look that is cheap to keep, an older Home Assistant gets its own: a cover's active color and its open button, how graphs thin out and hold a quiet sensor's value, a timer's finish time, the to-do list's rows, the weather card's high and low, and the primary palette a custom theme gets from its `primary-color` (switches, filled buttons and links follow the theme from 2026.12). A cover's More Info, which 2026.12 redesigned, is drawn in that release's design there and the older one before; a media player's, which gained a secondary Stop, stays native and draws it. [Home Assistant releases](#home-assistant-releases) lists every look that follows the release and where Vitro handles it, and [the research note](../../docs/research/vitro-ha-2026-12.md) lists every change 2026.12 made. |
| Cards | The clock reads `clock_size`, `time_format`, `time_zone`, `no_background` and the `--ha-clock-card-digital-font-size-*` variables. Mushroom chips honor `conditional` chips and ignore a chip's own `visibility`, like Mushroom does. A chip's own `card_mod` sets the `--chip-*` variables of that chip alone (`--chip-height`, `--chip-icon-size`, `--chip-background`, …), as card-mod does in HA. `--chip-spacing`, the `--mush-chip-*` variables and colors such as `--primary-text-color` only work on the chips card itself. A chip too wide for its row shrinks and its label wraps, as in Mushroom, which doesn't end it in "…". Lines that don't fit the chip run past it, above and below. stack-in-card follows version 0.2.0, vertical-stack-in-card 1.1.4 and modern-circular-gauge 0.15.0. A card's `margin` insets it in its slot. |

### Taps, holds and double taps

Every card, row, badge, chip and picture element Vitro draws runs its `tap_action`, `hold_action` and `double_tap_action` through one handler, [`ui/ActionGestures.kt`](src/main/java/dev/glassworks/engine/vitro/ui/ActionGestures.kt), which follows Home Assistant's `action-handler` (the one every HA card binds, and Mushroom's cards with it):

| Gesture | What happens |
|---|---|
| Tap, with no double tap | Runs when the finger lifts, at once |
| Tap, with a double tap | Waits 250 ms for a second tap on the same card. A second tap inside that window runs the double tap and no tap; otherwise the tap runs when the window ends. A tap on another card opens its own window, and the first card's tap still runs |
| Hold | A press held 500 ms is a hold. It runs when the finger lifts, never with a tap or a double tap. The long-press haptic marks the moment the press becomes a hold, where HA draws its hold circle |
| A finger that moves more than 10 px, a second finger, or a scroll that takes the touch | Nothing runs |

A `confirmation` asks with Home Assistant's own dialog: "Are you sure?" and "Are you sure you want to run action
'Toggle'?" in the user's language (an action that runs a service is named by its integration and service, such as
"Light: Turn on"), with Cancel and OK, or the `text`, `title`, `dismiss_text` and `confirm_text` the action sets. Only
its buttons close it, and a user listed in its `exemptions` isn't asked. A confirmation asks first on a double tap or
a hold as it does on a tap.

A toggle switch takes a tap anywhere in the 40 × 40 px square around it, as Home Assistant's does, so a tap just off
the switch flips it rather than opening More Info. An action Home Assistant turns down, or one that can't reach it,
shows Home Assistant's message for 10 seconds ("Failed to perform the action light/turn_on." and the reason, or the
integration's own words for the error). TalkBack's tap and long press run the tap and the hold at once. The tile's and the Mushroom template card's icons have their own hold and double tap: on a tile, an icon with only those leaves its tap to the card's `tap_action`, as HA does. The light card's button and Bubble Card time theirs too: Bubble Card with its own handler's numbers (a 200 ms double tap counted from the card's last release, a tap cancelled past 5 px and a hold past 15 px). custom:button-card's tap, hold and double tap use the shared handler too.

### Home Assistant releases

Home Assistant's frontend ships with core, so a panel on an older Home Assistant should draw that release's cards. Vitro reads the version the panel's Home Assistant reports (`get_config`'s `version`, and for themes the version it reports when Vitro signs in) and keeps every difference between releases in one table: the `HaChange` rows in [`data/HaRelease.kt`](src/main/java/dev/glassworks/engine/vitro/data/HaRelease.kt). A gate asks for its row with `HaRelease.has(HaChange.…, …)`. The release a row names and every later one draw the new way, and so does a Home Assistant whose version Vitro hasn't read yet, since it counts as the newest.

| Row (`HaChange`) | From | What changes | Where Vitro handles it |
|---|---|---|---|
| `TILE_VERTICAL_ZERO_SIDE_PADDING` | 2026.6 | A vertical compact area card drops its 10 px side padding to 0 (`10px 0`) until 2026.8 restores 8 px | `cards/AreaCard.kt` |
| `TILE_FIXED_INFO_HEIGHT` | 2026.8 | A vertical tile, compact area card, or Mushroom card drawn as one, sitting straight in a sections grid keeps a fixed-height info block so sibling tiles line up, and vertical compact area cards use 8 px side padding (`10px var(--ha-space-2)`) | `cards/TileCard.kt`, `cards/AreaCard.kt`, `cards/MushroomTileLayout.kt` |
| `COMBO_BOX_HEADLINE_COLOR` | 2026.11 | A select field reads `--ha-combo-box-item-headline-color`. Earlier releases use the Material list item’s primary text color | `cards/HaInputField.kt` |
| `OUTLINED_ICON_BUTTON_COLOR` | 2026.11 | Thermostat and humidifier steppers take `--ha-outlined-icon-button-outline-color` when no active range end sets the outline | `cards/ThermostatCard.kt` |
| `MORE_INFO_DIAL_SYNC` | 2026.11 | Humidifier and water heater dials in More Info name the slider and keep a pending target while Home Assistant answers. Earlier releases follow incoming readings immediately. | `cards/MoreInfoDialColumn.kt` |
| `LIGHT_GROUP_MEMBER_COLOR` | 2026.11 | A light group's members have a color slider while the group's More Info is in color mode; before, no control | `cards/MoreInfoMembers.kt` |
| `LIGHT_COLOR_TEMP_INACTIVE_DIM` | 2026.11 | The `light-color-temp` tile slider desaturates and dims its track while the light is off; before, full saturation and opacity | `cards/TileCardFeatures.kt`, `cards/HaSlider.kt` |
| `ELEMENT_PICTURE_RADII` | 2026.11 | A local theme sets picture radii and inherits list item font declarations | `theme/ElementThemes.kt` |
| `MEDIA_PAGE_FILTER` | 2026.11 | A folder of ten or more items on the media page has a field to filter it by. The first folder has none before 2027.1 (`MEDIA_PAGE_ROOT_SEARCH`), and a folder Home Assistant can search has the search field instead | `panels/MediaPanelView.kt` |
| `HIDE_FIRST_SECTION_DIVIDER` | 2026.11 | An Entities card without a header hides its first section divider and the space above its label | `cards/EntityRowSupport.kt` |
| `ASSIST_CHIP_LABEL_COLOR` | 2026.11 | An Entities button chip reads `--ha-assist-chip-label-text-color`. Earlier releases use `--md-assist-chip-label-text-color` | `cards/SpecialRows.kt` |
| `STATE_BADGE_PICTURE_CORNERS` | 2026.11 | An entity's picture in a More Info row has the theme's picture corners (12 px); before, it's a circle | `cards/MoreInfoBadge.kt` |
| `SIDEBAR_COMPACT_AVATAR` | 2026.11 | The sidebar profile changes from a 40 px circle to a 32 px avatar with the theme's picture corners | `ui/SidebarRows.kt` |
| `HISTORY_ZOOM_BAR` | 2026.11 | The History panel's charts zoom with a bar under them, and one finger scrolls the page even while they are zoomed; before, a Reset zoom button shows while they are zoomed and one finger moves them along their time. A history graph and a statistics graph card's charts, and More Info's, have a slider each while they are zoomed; before, a button at their corner | `panels/HistoryZoom.kt`, `panels/ChartZoomBar.kt`, `cards/ZoomableChart.kt` |
| `CHART_DRAG_BOX` | 2026.11 | A finger that goes sideways along a chart takes the box with its values along, zoomed or not; before, only a tap moves the box | `cards/ChartDrag.kt` |
| `TIMELINE_TAP_LINE` | 2026.11 | A tapped timeline has a dashed line at the time that was tapped, as line charts have; before, only the box with its values | `cards/ChartTapWords.kt` |
| `DEFAULT_NAME_FROM_REGISTRY` | 2026.11 | A button-card without a `name` is named from the device and entity registries, so an entity with an area of its own drops its device's name (before, its friendly name), and a buttons row keeps an explicit empty `name: ""` blank instead of expanding to the entity's name | `cards/ButtonCardText.kt`, `cards/SpecialRows.kt` |
| `HOME_AREA_NAMES` | 2026.11 | Home's area strategy lets the tile choose its name and labels the area power buttons. October strips the room name from tile names and omits the labels. | `model/HomeAreaStrategy.kt` |
| `CONDITION_LIST_LEFTOVERS` | 2026.11 | An empty entry in a list of visibility conditions (a `-` with nothing after it) is left out; before, the card never showed | `ui/ConditionsNow.kt`, `model/VisibilityCondition.kt` |
| `MORE_INFO_CAMERA_SNAPSHOT` | 2026.11 | The camera menu offers Download snapshot. Native panels show an unsupported notice and do not save an image. | `cards/MoreInfoActions.kt` |
| `SECTION_SIDEBAR_BACKGROUND` | 2026.11 | A section in a sections view's sidebar draws its `background` | `ui/SectionsViewChrome.kt` |
| `DISTRIBUTION_LEGEND_ROWS` | 2026.11 | A distribution card's collapsed legend shows what fits in two rows, or three under 450 px. Before, its first ten entries, or six on a phone | `cards/DistributionCard.kt`, `cards/DistributionLegend.kt` |
| `KEEP_SELECTED_TAB_SCROLL` | 2026.11 | Tapping the selected tab leaves the scroll position alone. October scrolls to the top. | `ui/VitroView.kt` |
| `SANKEY_ZOOM_LABELS` | 2026.11 | Flow labels fit the zoomed node once and account for wrapped lines. The second tap zooms on touch-down and the reset button sits farther from the edge | `cards/SankeyChart.kt`, `cards/ChartZoom.kt`, `cards/EnergySankeyCard.kt` |
| `TARGET_TEMPERATURE_SLIDER` | 2026.11 | `target-temperature` honors `style: slider`; before, it always draws buttons | `cards/TileCardNumericFeatures.kt` |
| `LIGHT_COLOR_FEATURE` | 2026.11 | The `light-color` tile feature is registered; before, HA draws an error card for the unknown type | `cards/TileCardFeatures.kt` |
| `TILE_ICON_GESTURE_ACTIONS` | 2026.11 | `icon_hold_action` and `icon_double_tap_action` make a tile icon interactive; before, only `icon_tap_action` does | `cards/TileCard.kt` |
| `ELEMENT_CONTENT_GUTTER` | 2026.12 | A local theme sets the content gutter and uses the new active cover color | `theme/ElementThemes.kt` |
| `GRAPH_DOWN_SAMPLING` | 2026.12 | A line chart keeps a frame's last value when the next point is more than a frame away, and the sensor card's graph holds a quiet stretch flat | `cards/HistoryLineSpec.kt`, `cards/StatisticsGraphCard.kt`, `cards/MoreInfoHistory.kt`, `cards/GraphFooterView.kt` (through `HaGraph`) |
| `TIMELINE_DOWN_SAMPLING` | 2026.12 | A run of short states on a timeline never disappears into the state next to it | `cards/TimelineBars.kt` |
| `TIMELINE_THEME_COLORS` | 2026.12 | A timeline state without a state color takes the theme's `--state-<domain>[-<device class>]-<state>-color` (before, only a zone did) | `cards/HistoryCharts.kt` |
| `COVER_BUTTONS` | 2026.12 | A cover without a position keeps its open button enabled, doors and gates show door and gate icons, an awning opens down, and cover rows honor custom tilt endpoints | `cards/TileCardFeatures.kt`, `cards/CoverRowButtons.kt`, `cards/TileCoverTiltFeature.kt` |
| `COVER_TILT_GRADIENT` | 2026.12 | The `cover-tilt-position` tile slider draws slats from `coverTiltOpenness` (`to left`, flipped in RTL); before, a fixed `to right` ramp | `cards/TileCoverTiltPositionFeature.kt` |
| `COVER_ACTIVE_COLOR` | 2026.12 | `--state-cover-active-color` is blue; before, purple | `theme/ThemeResolver.kt` |
| `COVER_MORE_INFO` | 2026.12 | A cover's More Info is the redesigned dialog: the cover's drawing, its handle, the position and tilt toggle and its favorite positions. Earlier versions use the older lift controls and saved positions, with tilt left to HA | `cards/MoreInfoCover.kt` (`MoreInfoCoverPresenter`), `cards/MoreInfoRoute.kt` and `cards/MoreInfoSheet.kt` |
| `THEME_PRIMARY_PALETTE` | 2026.12 | A custom theme that sets `primary-color` and no palette gets its own primary palette, so switches, filled buttons and links follow it | `theme/ThemeResolver.kt` (through `HaPalette`) |
| `GROUP_ATTRIBUTE_VALUES` | 2026.12 | A group's attribute value, such as a light group's effect, takes a member's translation and icon | `cards/TileCard.kt`, `cards/HaStateDisplay.kt` (through `HaDisplay`) |
| `MEDIA_ROW_WRAP` | 2026.12 | In an entities card, playback buttons wrap below the volume controls when they no longer fit beside them | `cards/MediaPlayerRow.kt` |
| `MEDIA_CARD_PAUSED_STOP` | 2026.12 | The media control card shows Stop for a paused player that can't play | `cards/MediaControlCard.kt` |
| `MEDIA_CARD_NARROW_PAUSE_STOP` | 2026.12 | A narrow media control card gives Pause and Stop the play button's 50 px | `cards/MediaControlCard.kt` |
| `MEDIA_MORE_INFO_STOP` | 2026.12 | A media player's More Info has a row of secondary controls with Stop | `cards/MoreInfoMedia.kt` |
| `TIMER_FINISHES_AT` | 2026.12 | A timer's `finishes_at` in `state_content` shows as a date and time | `cards/HaStateDisplay.kt` |
| `MEDIA_PAGE_ROWS` | 2026.12 | The media page's list rows are 48 px high, or 64 with pictures, and start 16 px in; before, 48 or 72 and 20 | `panels/MediaList.kt`, `panels/MediaPlayerBar.kt` |
| `CALENDAR_MONTH_ORDER` | 2026.11 | A narrow Calendar panel puts bars before dots in its month grid | `cards/CalendarCard.kt` |
| `CALENDAR_HEADER_DATES` | 2026.11 | A calendar's day and week headers read "Thursday 12" and "Thu 12". Before, "Thursday" and "Thu 11/12" | `cards/CalendarDates.kt` |
| `ADD_DEVICE_OR_INTEGRATION` | 2026.12 | The header's + menu offers "Add device or integration" instead of "Add device" | `ui/HeaderActions.kt` |
| `CALENDAR_LIST_OPTIONS` | 2026.12 | The wide Calendar panel puts checkboxes at the end and uses a filled create button | `panels/CalendarPanelView.kt` |
| `TODO_LIST_ROWS` | 2026.12 | The to-do list's rows are taller (12 px above and below, a 1.6 line height) and the list loses its 8 px padding | `cards/TodoListCard.kt` |
| `FAN_SPEED_FIT` | 2026.12 | A fan's speed buttons give way to the slider when they don't fit at 24 px each | `cards/TileCardFeatures.kt` |
| `SLIDER_UNKNOWN_VALUE` | 2026.12 | The brightness slider announces an unknown level when the light supplies none | `cards/TileCardFeatures.kt` |
| `GAUGE_LEVEL_FROM_MIN` | 2026.12 | A gauge's single level starts at `min`; before, at 0 | `cards/GaugeCard.kt` |
| `GAUGE_SEGMENT_THEME_COLOR` | 2026.12 | A gauge segment's color goes through HA's `computeCssColor` (theme color names); before, raw CSS | `cards/GaugeCard.kt` |
| `RELEASE_NOTES_LANGUAGE` | 2026.12 | `update/release_notes` takes the user's `language`. An older Home Assistant refuses the key, so it goes only to one known to be 2026.12 or later | `cards/MoreInfoUpdate.kt` |
| `CAMERA_STREAM_STATE` | 2026.12 | `ha-camera-player`: the stream state badge (Live, Connecting, Unavailable, Disconnected), the stream connection details dialog, and zoom/pan with its minimap and hint. Before, HA 2026.11 mounts `<ha-camera-stream controls>` with mute and fullscreen only | `cards/CameraStreamBadge.kt`, `cards/CameraPlayerOverlay.kt`, `cards/CameraStreamInfo.kt`, `cards/LiveCameraFeed.kt` |
| `TIMER_LIST` | 2026.12 | The `timer-list` card and its `timer_list` domain. An older Home Assistant shows its error card, so its page keeps the view | `cards/TimerListCard.kt`, `compat/NewerCards.kt` |
| `DISTRIBUTION_EXPAND_LEGEND` | 2026.12 | A distribution card starts with its whole legend where `expand_legend` says so. Before, it has no such option | `cards/DistributionCard.kt` |
| `HISTORY_ZOOM_BAR_HIDES` | 2026.12 | The History panel's zoom bar shows only while the charts are zoomed or its slider has a finger or the focus. TalkBack and a keyboard still reach it. Before, it always shows | `panels/HistoryZoom.kt` |
| `CAMERA_PLACEHOLDER` | 2026.12 | An unavailable camera's picture card shows HA's camera placeholder and asks for no picture until the camera is back | `cards/PictureCard.kt` |
| `CAMERA_MORE_INFO_FILL` | 2026.12 | A camera's More Info in the bottom sheet fills the sheet with its player; before, the picture's ratio sizes the player there too | `cards/MoreInfoCamera.kt` |
| `CONDITION_ERROR_SIBLINGS` | 2026.12 | A visibility condition that Home Assistant answers with an error (its entity is gone) leaves the card to the other branch of an `or`; before, it hid the card | `ui/ConditionsNow.kt`, `model/VisibilityCondition.kt` |
| `CLOCK_DATE_PRESETS` | 2026.12 | The clock and date cards accept `date_format` preset strings (`short`, `medium`, `long`, `full`, `iso`) and `separator-comma`; before, only a list of parts without `separator-comma` | `cards/ClockDate.kt`, `cards/ClockCard.kt`, `cards/AnalogClockCard.kt`, `cards/DateCard.kt` |
| `LINK_USER_ICON` | 2026.12 | The logbook shows a link icon for what the "Home Assistant Link" user (the cloud's, once "Home Assistant Cloud") did; before, a cloud icon, and only by the old name | `cards/HaLogbook.kt` |
| `ENERGY_PANEL_COMBINE` | 2026.12 | Energy keeps the query on first selection and offers combining repeated sources. Earlier panels open in Home Assistant and `energy-date-selection` hides the Combine sources menu item | `model/StrategyPanels.kt`, `cards/EnergyDateSelectionCard.kt` |
| `BAR_GAUGE_THRESHOLDS` | 2026.12 | `bar-gauge` colors its bar from `segments` or `severity`; before, it uses the feature color | `cards/TileBarGaugeFeature.kt` |
| `TILE_CONTENT` | 2027.1 | Tiles and entity rows read composed text, names, states and attributes. A tile’s `primary` and `secondary` and a row’s `secondary` override the old options | `cards/EntityContent.kt`, `cards/ContentLine.kt` |
| `MASONRY_SIZE_ESTIMATES` | 2027.1 | Square grids count the final partial row, titled history graphs add the series and iframes use the parsed aspect ratio | `cards/CardStates.kt`, `StackCards.kt`, `HistoryGraphCard.kt`, `IframeCard.kt` |
| `EMPTY_STATE_PLACEHOLDER` | 2027.1 | An empty state can show a dashed outline and less vertical padding | `cards/HomePlaceholderCards.kt` |
| `ALERT_MESSAGE_DIRECTION` | 2027.1 | Untitled alerts use the message to decide which side gets the icon | `cards/HaAlert.kt` |
| `ALERT_GRID_AND_WARNING` | 2027.1 | Alerts warn for a missing entity and fill fixed grid rows with a consistent vertical layout | `cards/AlertCard.kt` |
| `ROOM_LIGHT_TARGETS` | 2027.1 | Home and Lights switch only the listed lights in a room. Older versions target the area. | `model/RoomLights.kt` |
| `HOME_SUMMARY_FILTERS` | 2027.1 | Home honors hidden lists and empty summaries, includes zero in temperature ranges, separates warnings and filters batteries. | `model/HomeSummaries.kt`, `model/HomeOverviewStrategy.kt`, `cards/HomeSummaryCard.kt`, `data/SummaryPanelRead.kt` |
| `TILE_TIMER_PROGRESS` | 2027.1 | A timer tile can show the fraction of its duration remaining. | `cards/TileTimerProgress.kt` |
| `TILE_TIME_SET` | 2027.1 | A tile can set the hour and minute of a time or date and time entity. | `cards/TileTimeSet.kt` |
| `SIDEBAR_NESTED_PATHS` | 2027.1 | The sidebar selects the longest visible panel path, where earlier versions select its first segment, and aligns the profile name with the other labels | `ui/DashboardSidebar.kt`, `ui/SidebarRows.kt` |
| `CONDITION_NONE_AND_BLANKS` | 2027.1 | A `not` group passes only when every child is false. Blank numeric readings no longer count as zero | `ui/ConditionsNow.kt`, `model/VisibilityCondition.kt` |
| `CORE_TOGGLE` | 2027.1 | A toggle uses the built-in domain's toggle service where Core registers one. Before the version is known the tap keeps its earlier command | `cards/ToggleCommands.kt`, `ui/VitroCardContext.kt` |
| `LIGHT_RGB_WHEEL` | 2027.1 | On dim RGB lights the color wheel sends the full color with a brightness percentage. Earlier versions also scale the individual channels. | `cards/MoreInfoLight.kt` |
| `WEATHER_FORECAST_HEADER` | 2027.1 | Weather measures the unit inline and skips the default line when the first daily slot shows today’s temperature. Unavailable cards fill the slot. | `cards/WeatherCard.kt` |
| `AREA_IMAGE_ACTION` | 2027.1 | An area image without a usable action falls back to the card action. | `cards/AreaCard.kt` |
| `PICTURE_IMAGE_FALLBACK` | 2027.1 | An unavailable image gets a placeholder. Picture glance uses the configured fallback and retains disabled icon colors. | `cards/PictureCard.kt` |
| `CLIMATE_RANGE_PUSH` | 2027.1 | Moving one temperature past the other moves both to the new value on a thermostat, in More Info and on a tile. Earlier controls stop at the other end | `ThermostatDial.kt`, `TileCardNumericFeatures.kt`, `ClimateTargets.kt` |
| `ENERGY_RESOURCES` | 2027.1 | Read resource settings once, including fixed charges in source tables and totals. The gas and water charts and flows take a `resource`; the charts say what it cost and follow their meters' decimals, and heat has a chart, flows and rows in the source table. Gas, water and heat have device charts, each with its own remembered legend. The bars of every device chart have their names beside them as a legend that hides and shows them. Live power readings in BTU/h are converted to watts. What a device leaves in a flow is named after it, stands right behind it, and `show_untracked: false` hides it. Before, Home Assistant's page says it has no such card. The Energy panel has a Heat tab, device charts on each utility tab and a badge for each live meter; it opens in Home Assistant only for settings Vitro does not know. | `energy/EnergyResources.kt`, `energy/EnergyMeterGraph.kt`, `energy/EnergyPowerGraph.kt`, `cards/EnergyGraphCard.kt`, `cards/EnergySankeyCard.kt`, `energy/EnergySankey.kt`, `energy/EnergyDeviceGraphs.kt`, `cards/EnergyDevicesGraphCard.kt`, `compat/NewerCards.kt` |
| `COVER_OPEN_NO_STOP` | 2027.1 | The open button is off for an open cover that gives no position and has no stop, on tiles, entity rows and in More Info. Tilt and valves keep their rules | `cards/TileFeatures.kt`, `cards/MoreInfoCoverDrawing.kt` |
| `CHART_BAR_ZOOM` | 2027.1 | A statistics or Energy bar chart shows at least a quarter of its time, pinched or by the bar under it. Lines and timelines zoom on as before | `cards/ZoomableChart.kt`, `cards/ChartZoom.kt` |
| `CALENDAR_WHITE_TEXT` | 2027.1 | Text on an event is white from a contrast of 4, also on mid-tone colors where black would contrast more | `cards/CalendarLabels.kt` |
| `LOGBOOK_LOGGED_NAME` | 2027.1 | An activity entry without a state, such as one from `logbook.log`, keeps the name it was logged with. A run has its automation's or script's | `cards/HaLogbook.kt` |
| `HISTORY_EXACT_HOURS` | 2027.1 | A history graph's title link and statistics start exactly its hours ago. Earlier they go back on the local clock: an hour more or less over a clock change, and a fraction is cut off | `cards/HistoryGraphCard.kt`, `cards/HaGraph.kt` |
| `CHART_NOISE_FLAT` | 2027.1 | Readings that differ only by rounding get a flat line's axis. Earlier the axis zooms in on the rounding and writes one number on every tick | `cards/HaChart.kt`, `cards/HistoryCharts.kt` |
| `DURATION_SPLIT` | 2027.1 | Duration sensors count whole sub-units before splitting the value. Negative fractions keep one sign. | `data/HaDuration.kt`, `island/format-duration.js` |
| `CARD_PLACEHOLDERS` | 2027.1 | Keep a waiting card in its own slot. After 500 ms show a static outline where its size is known | `ui/LoadingSlots.kt`, `ui/CardSurface.kt` |
| `CARD_READ_SPACE` | 2027.1 | A to-do list, history graph, forecast or statistic takes the room its first answer will fill, so the cards below it stay put. A calendar shows the grid of the days it's loading instead of a spinner. The rest of the card shows and works at once. After 500 ms gray shapes stand in that room. A list with no answer yet no longer says it's empty | `ui/WaitingRoom.kt`, `cards/TodoFirstRead.kt`, `cards/HistoryGraphCard.kt`, `cards/WeatherCard.kt`, `cards/StatisticCard.kt`, `cards/CalendarFirstRead.kt` |
| `DATE_LARGE_SIZE` | 2027.1 | A large date card takes 12 columns and 3 rows in a section unless its config says otherwise. Earlier it takes 6 by 2 | `cards/DateCard.kt` |
| `ENTITY_LOADING` | 2027.1 | A refused dashboard state read or a state too large to read ends the loading wait without reporting a missing entity | `data/HaEntitySync.kt`, `data/EntityAnswers.kt`, `ui/BuildScheduler.kt` |
| `MEDIA_GRID_HEIGHT` | 2027.1 | Media grid rows fit the thumbnail and a single line of text at its own size. | `panels/MediaList.kt` |
| `MEDIA_JOIN_ERROR` | 2027.1 | A speaker group error without a message uses Home Assistant’s translation. | `cards/GroupSpeakersDialog.kt` |
| `REGISTRY_STREAMS` | 2027.1 | Follow registry settings for the requested entities. Keep room for favorites and timer presets while they load | `ui/RegistryStreams.kt`, `cards/TileButtonFeatures.kt`, `cards/TileNumericFavoriteFeature.kt`, `cards/AlarmDefaultCode.kt`, `cards/CalendarFeed.kt` |
| `MEDIA_PAGE_ROOT_SEARCH` | 2027.1 | The media page's first folder has the search or filter field too, a disabled Search button is no longer faded twice, and collections open in Home Assistant for administrators | `panels/MediaPanelView.kt`, `panels/MediaHeader.kt` |
| `CALENDAR_LANGUAGES` | 2027.1 | "All-day", an empty list and "+2 more" are in Armenian, Tamil, Chinese and Cyrillic Serbian. Earlier versions use English, or Latin Serbian | `cards/FullCalendarLocale.kt` |
| `COVER_TILT_ZERO` | 2027.1 | An open cover's More Info shows a tilt of 0% after its state. Earlier versions leave 0% out | `cards/MoreInfoCover.kt` |
| `COVER_SWIPE_PREVIEW` | 2027.1 | After a swipe, the cover drawing waits up to a second for the new state. Earlier versions spring back at once | `cards/MoreInfoCover.kt` |
| `SUMMARY_PANEL_EDITORS` | 2027.1 | Lights, Climate and Maintenance have a pencil for administrators, which opens Home Assistant's own editor on its page. Security has one on every release | `ui/HeaderActions.kt` |
| `MORE_INFO_DIRECTIONS` | 2027.1 | More Info offers Directions for a location in Pocket. A title tap keeps the dialog at its current width. | `cards/MoreInfoActions.kt`, `cards/MoreInfoSheet.kt` |
| `MORE_INFO_CAMERA_EDGES` | 2027.1 | Mobile camera controls and the header respect the safe area while the picture fills the sheet. | `cards/MoreInfoCamera.kt` |
| `MORE_INFO_WEATHER_UNIT` | 2027.1 | The temperature unit takes its own width in the weather dialog. | `cards/MoreInfoWeather.kt` |
| `MORE_INFO_UPDATE_ICON` | 2027.1 | A custom registry icon takes precedence over the update picture in More Info. | `cards/MoreInfoBadge.kt` |
| `MORE_INFO_UNAVAILABLE` | 2027.1 | More Info explains why an entity is missing or restored and shows its last known state when available. | `cards/MoreInfoUnavailable.kt` |
| `TODO_ADD_FINDS_LIST` | 2027.1 | A link that adds a to-do item to a list that takes none, or with no list at all, opens Home Assistant's page. It picks a list that takes items and names the one that doesn't, or says there's none. Before, no editor opens | `panels/TodoPanelView.kt` |
| `DATETIME_PROFILE_ZONE` | 2027.1 | Datetime rows read and edit wall time in the profile time zone. Earlier rows use the device zone | `cards/InputRows.kt` |
| `MEDIA_WRAP_CONTROLS` | 2027.1 | Media controls wrap within the More Info sheet and hide empty slots at 250 px and below. Earlier controls use a fixed 320 px row | `cards/MoreInfoMedia.kt` |
| `SOLAR_FORECAST_TIMES` | 2027.1 | Stacked solar forecasts share timestamps and fill missing samples with zero. Earlier series keep their own timestamps | `energy/EnergyMeterGraph.kt` |
| `NUMBER_ROW_VALUE` | 2027.1 | Number rows leave the state all the space beyond the minimum slider width. Earlier rows can shrink the state in narrow cards | `cards/SliderAndState.kt` |
| `HISTORY_STATISTICS_ERROR` | 2027.1 | More Info shows a rejected first statistics request and retries after a lost connection. Earlier versions fall back to state history | `cards/MoreInfoHistory.kt` |
| `LIGHT_PENDING_COLOR` | 2027.1 | Light tiles display pending hue and saturation together. Earlier tiles display the latest entity state | `cards/TileLightColor.kt` |
| `LIGHT_COLOR_RTL_GRADIENT` | 2027.1 | Light color saturation slider and preview flip their gradient right-to-left in RTL. Earlier releases keep left-to-right | `cards/TileLightColor.kt` |

Some changes need no gate, because an older Home Assistant never sends what they read: the new release-notes answer, and the `timer_list` domain's colors and dialog.

To add a difference, give it a row with the release that brought it, gate on `HaRelease.has`, and add it to this table. `HaReleaseTableTest` fails on a version check anywhere else in the engine (a year and month, `HaRelease.atLeast` or `is202612` outside the table) and on a new place that reads Home Assistant's version, and it pins each row's release. The files that still read the version or gate the old way are listed in the test, each with its reason.

## What Vitro draws natively

Home Assistant's own render is the spec. Vitro follows a strict rule: a card it draws claims a config only when it draws every option and value in it exactly as Home Assistant (or the custom card) does. Anything else falls back on purpose, so the card looks the way HA draws it. A custom card goes to a web island, so only that card pays for a web engine. A built-in card can't, because the island can't draw HA's own cards, so its whole view opens in Home Assistant's frontend instead. The same goes for a custom container Vitro draws (mod-card, stack-in-card, vertical-stack-in-card, layout-card) with a built-in card inside, and for the view's own header, footer, badges and sections. card-mod is the one exception: a built-in card keeps drawing natively with the card-mod parts Vitro can't draw left out, and the checker lists them as notes. Vitro makes the choice once for each card when it reads the dashboard, never while drawing.

The options and values each card supports live in one file, [`native-options.json`](src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json), which [`compat/NativeOptions.kt`](src/main/java/dev/glassworks/engine/vitro/compat/NativeOptions.kt) checks every card's config against, with no code per card. card-mod's supported CSS lives in [`compat/VitroSupport.kt`](src/main/java/dev/glassworks/engine/vitro/compat/VitroSupport.kt), and button-card's subset in `ButtonCardCompat`. [`compat/CardCompat.kt`](src/main/java/dev/glassworks/engine/vitro/compat/CardCompat.kt) sends a custom card to its island, and `WebFallback` sends a view to Home Assistant's frontend.

| Part | Native | Falls back (an island for a custom card, Home Assistant's frontend for a built-in one) |
|---|---|---|
| Card types | The built-in and HACS cards in the tier table above | Any other `custom:` card. Built-in cards Vitro doesn't have yet (such as `map`) send their view to Home Assistant's frontend instead |
| Views | Masonry views with Home Assistant's columns (one per 300, 600, 900 and 1200 px of screen, each card in the first column under 5 `getCardSize` units, else the shortest), laid out exactly as Home Assistant lays them out. Sections views place their cards as the browser's CSS grid places Home Assistant's: a card with a fixed number of rows spans them, and the next cards fill the rows beside it. A custom card in an island weighs what it answered the last time the panel showed it, so its view is placed once, and again only if the card answers differently. In a sections view, an island's slot takes the size its card asks for (`getGridOptions`), as Home Assistant's grid does: a fraction of a row, a row per feature, or Home Assistant's error card's size when the card refuses its config. A large masonry or sections view builds the cards of its first screen before its first draw, along with any live camera further down so its video starts at once, then builds the rest a few cards at a time between frames, which keeps the dashboard responsive. In a sections view, a card that isn't built yet holds its place in the grid, and a row of cards arrives together, so the first screen stays put as the rest arrives. A sections view draws its header as Home Assistant's `hui-view-header` does (its card, such as a text-only Markdown "Welcome", and the badges, in the `center`, `start` or `responsive` layout, the badges under or over the card) and its `sidebar` in a column of its own after the sections (under them on a single column), and `view_columns` conditions read the view's column count. A view's own `badges` can be `entity` badges and Home Assistant's energy badges (`power-total`, `gas-total` and `water-total`). Any other kind opens the view in Home Assistant's frontend. On a single column, a sidebar that labels both tabs (`content_label` and `sidebar_label`) shows the sections and the sidebar one at a time, by Home Assistant's tab switcher floating over the bottom of the screen, and the view remembers the tab chosen when it's drawn again. Masonry, sidebar and sections views draw only the cards near the screen as you scroll. Sidebar and panel views build all their cards at once. sidebar views with `view_layout.position`, sections and panel views, and layout-card's four view layouts with their `layout:` and each card's `view_layout` | Any other view `type` opens in Home Assistant's frontend |
| Card options | Tile features (under or beside the tile with `features_position: inline`): `light-brightness`, `light-color` (hue by default, saturation, or both with one expanded at a time), `light-color-temp`, `light-color-favorites`, `light-effect`, `toggle`, `cover-open-close`, `cover-position`, `cover-tilt`, `cover-tilt-position`, `cover-position-favorite`, `cover-tilt-favorite`, `valve-open-close`, `valve-position`, `valve-position-favorite`, `fan-speed`, `fan-direction`, `fan-oscillate`, `fan-preset-modes`, `select-options`, `numeric-input`, `climate-hvac-modes`, `climate-fan-modes`, `climate-preset-modes`, `climate-swing-modes`, `climate-swing-horizontal-modes`, `target-temperature`, `target-humidity`, `humidifier-toggle`, `humidifier-modes`, `water-heater-operation-modes`, `alarm-modes`, `lock-commands`, `media-player-source`, `media-player-sound-mode`, `media-player-volume-buttons`, `media-player-volume-slider`, `media-player-playback`, `temperature-forecast`, `precipitation-forecast`, `button`, `counter-actions`, `timer-actions`, `timer-presets`, `timer-progress` and `time-set` (both on 2027.1), `date-set`, `update-actions`, `vacuum-commands`, `vacuum-fan-speed`, `lawn-mower-commands`, `lock-open-door`, `bar-gauge` and `area-controls`. Entity rows of the domains Vitro draws with HA's controls, the special rows `divider`, `section`, `attribute`, `simple-entity`, `toggle-entity`, `button`, `call-service`, `perform-action`, `text`, `weblink`, `buttons` and `conditional` (with Home Assistant's visibility conditions), and an entities card's `buttons`, `graph` or `picture` header and footer. `picture-elements` state icons, state labels and plain icons. Mushroom chips: entity, template, weather, action, spacer and conditional. Bubble Card's separator and its switch, state and name buttons. layout-card's masonry, horizontal, vertical and grid layouts. Tap, hold and double-tap actions, the tile's and the Mushroom template card's icon actions included, timed as Home Assistant's action handler times them (see [Taps, holds and double taps](#taps-holds-and-double-taps)) | Any other tile feature, an entity row of another domain, `cast`, other explicit `*-entity` and custom rows, any other `picture-elements` element, chip, Bubble Card type or layout. `native-options.json` gives the reason for each |
| card-mod sheets | `"."` (or a plain string) on every card, `"ha-markdown$"` on Markdown cards and `"hui-clock-card-digital$"` on the clock | Any other path, such as `"mushroom-shape-icon$"`, and nested selector maps |
| The card's own rule | `ha-card { }`, `:host { }`, `:host ha-card { }` with backgrounds (colors and linear gradients), solid borders, `border-radius`, `box-shadow`, `opacity`, `padding`, `margin`, `height: 100%`, the opacity `transition`, a pinned card (`position: fixed` with offsets, `width`, and a `translate(-50%)` that centers it at `left: 50%` or `top: 50%`), `font-family` on every card (see [Fonts](#fonts)), and `font-size` on the tile and every Mushroom card but the template card (Mushroom 5 sets its own sizes there, so Home Assistant ignores it too). A stack's `:host { }` with `padding`, `margin` and its gap variables | Background images, radial gradients, dashed borders, other transforms, filters, animations, fixed heights, `color` on cards other than Markdown and the clock |
| Selectors | Inside Markdown and the clock, the selectors listed under "Markdown sheets" in the table above, matched against the elements Vitro rebuilds | Selectors that reach inside a card Vitro doesn't rebuild (`ha-card .primary`), `::before` and `::after`, `:has()`, `:host()`, and `@media` or `@supports` rules |
| button-card | Its layouts, `state:` rules, `color` and `color_type`, `size`, `aspect_ratio`, `show_*` options, labels, `lock`, `hidden`, plain-text `custom_fields`, its tap, hold and double-tap actions (toggle, more-info, navigate, url and service calls), and `styles` for the card, the icon and its cell, the name, state and label, the grid and the custom fields, with the dashboard's `button_card_templates` merged in first | JavaScript templates (`[[[ … ]]]`) anywhere in the config, cards or HTML in it, `extra_styles`, the spinner, the live stream, protected actions, actions on the icon, background images and other styles outside the subset (`ButtonCardCompat` gives the exact one) |
| swipe-card | Its cards as pages with Swiper's bullets or `1 / 3` pagination, `slidesPerView`, `spaceBetween`, `centeredSlides`, `loop`, `autoplay`, `start_card` and `reset_after` | Other Swiper parameters (effects, navigation arrows, a scrollbar, vertical pages), `spaceBetween` as text other than a share (`"10%"`), `hideOnClick`, `pauseOnMouseEnter` and `card_width` |
| Markdown | Read-only task lists and other Markdown that HA's sanitizer keeps, except the tags in the next column | `<ha-qr-code>`, `<ha-svg-icon>`, `<details>`, `<audio>`, `<video>`, `<picture>` and image maps |

The same rules are published at [glassworks.dev/vitro-compat.json](https://www.glassworks.dev/vitro-compat.json), `native-options.json` included, and the [site's compatibility check](https://www.glassworks.dev/blueprints#vitro-check) routes cards with them. A test keeps both equal to the engine's.

Some things never send a card to an island:

- **What Home Assistant drops itself.** Declarations outside a rule and tags outside HA's sanitizer are dropped by HA too, so dropping them is what matching HA means.
- **Keys Home Assistant never reads.** A key in a built-in card's own config (or a view's) that HA's code never reads, such as an `id`, a history graph's `refresh_interval` or an iframe card's `name`, changes nothing in HA, so Vitro ignores it too: the parser drops it from the card's config, so no native card can draw it (a heading's `title`, a tile's `layout`, an entities card's own `state_filter`, and the to-do list's old `max_items`, which only Vitro read, are dropped the same way). [`ha-reads.json`](src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json), next to `native-options.json`, lists every key HA reads for each built-in card and for a view. `tools/vitro-parity/branches.mjs` writes it from HA's source at the parity harness's pin (and syncs `site/public/vitro-compat.json`'s `haReads` copy), never by hand. A key HA reads that Vitro doesn't claim still falls back, and so does every unclaimed key on a custom card, on a card whose config HA hands somewhere the extractor can't follow (`picture-elements`, `markdown`), and in a feature, a row, a section or a badge. Legacy card-mod's `style:` counts as read, so it still falls back.
- **`!important`**, which card-mod keeps and HA honors. Vitro honors `!important` on `ha-card` (including over shorthands, optional-surface modes like `text_only`/`no_background`, and `stack-in-card`/`vertical-stack-in-card` inline resets) and inside Markdown and clock shadow sheets, as the browser does.
- **Things that don't change the look on a touch panel**, such as `cursor`, `transition`, `user-select`, `pointer-events: auto`, `will-change`, `-webkit-tap-highlight-color`, `outline: none`, and `:hover`, `:focus` and `:active` rules. Each one is listed with its reason in `VitroSupport`.
- **Known gaps** that Vitro still draws natively, because an island wouldn't do better or the native work is underway: `backdrop-filter` (an island can't blur the native view behind it either), `text-overflow` and `white-space: nowrap` outside Markdown (they only show when text doesn't fit), small `position: relative` nudges, the Mushroom chips card's own card-mod, and card variables a native card doesn't read. The checker lists these as notes.

A card goes to the island only when the island can draw it. The island runs the card's own code with a small stand-in for Home Assistant's frontend, and loads that code from the dashboard's Lovelace resources. That has three consequences:

- **Built-in cards never go to an island.** The island doesn't include Home Assistant's built-in cards, so a built-in card Vitro draws (a `tile`, say) with an option outside the supported set opens its view in Home Assistant's frontend instead. The same goes for a custom container Vitro draws, such as mod-card, stack-in-card or layout-card, when a built-in card sits anywhere inside it. A custom wrapper Vitro doesn't know that builds a built-in card through `loadCardHelpers` reports it through the island's frontend handoff and opens the view in Home Assistant's frontend.
- **A custom card Vitro also draws natively** (Mushroom, Bubble Card, mini-graph-card and the rest of the HACS list) goes to the island only when a Lovelace resource provides its script, matched by file name (`mushroom.js`, `bubble-card.js`, ...). For a fallback caused by card-mod styles alone, card-mod has to be a resource too. Otherwise the card stays native, and the checker notes what it would have fallen back for and that the island has no script for it.
- **A custom card with no native renderer** goes to the island regardless, since that's its only chance to draw. The checker notes it when no resource seems to provide its script. Built-in cards Vitro has no renderer for, such as `map`, never go to an island: their view opens in Home Assistant's frontend.

### JavaScript in cards

With `EngineSettings.cardScripts` on and an app that registers [`VitroScripts`](../engine-vitro-scripts/README.md), a button-card whose `[[[ ]]]` templates are all in places `cards/ButtonCardPlaces.kt` lists is native. Its scripts run in an isolated process with QuickJS.

- `cards/ButtonCardScripts.kt` is one card's side: which scripts this render uses, and what their values make of the card's config. The card is drawn with the answer and the state it was worked out for, together. The main thread never waits.
- `resources/…/scripts/button-card.js` runs there. It's button-card 7.1.1's own way of working templates and `variables` out.
- `scripts/ScriptStates.kt` decides what a script may see of a state. What opens something is withheld where its name or its text shows that, and reading it sends the card to its web card.
- `scripts/ScriptCards.kt` remembers the cards that turned out to need a browser. `buildAgainAround` then builds the view again with the web card in that place.

`ButtonCardAnswersTest` holds the answers to button-card's own in Chromium. `src/test/js/button-card-answers.mjs` in the scripts module makes its file again. Another card type would bring a space and a list of places of its own. The process and its messages stay as they are.

### The compatibility checker

The checker reports every card Vitro builds in a view, whether it renders natively or in an island, and the exact reason for each island:

- **Logcat:** each time Vitro builds a view, it logs one `Island <number>: <type>` line per fallback under the `Glassworks.Vitro` tag. The view and its islands are numbered from one. Unrecognized types appear as `custom:other` or `unknown`. The full paths and reasons stay in the checker report.
- To check unopened views, enable debug logging with `adb shell setprop log.tag.Glassworks.Vitro DEBUG`, then reload the dashboard.
  In `adb logcat -s Glassworks.Vitro:D`, look for `Config view`. Each line uses the view's one-based index in the
  dashboard, including hidden views and subviews. For example, `Config view 3 frontend rule=unsupported-card section 2 › card 2 type=unknown`
  identifies the first blocker inside the second card. Only built-in and custom types in Vitro’s native card sets appear
  by name. Other types appear as `custom:other` or `unknown`. This is the plan after the resource wait. Live entity matches and
  island failures can still change the route. Restore the default with `adb shell setprop log.tag.Glassworks.Vitro INFO`.
- **The test app:** tap the HUD to expand it. It lists the islands in the current view.
- **From code or a test:** `CompatChecker.check(dashboard, IslandScripts.of(resources)).format()` gives the same report as text, starting with a line such as `116 cards: 116 native, 0 island (fully native)`. Pass the dashboard's Lovelace resources so the report knows which scripts the islands can load. Without them, it assumes every card's script and card-mod are there.

To check your own dashboards without a panel, save each Lovelace config (`lovelace/config` over the WebSocket API) as a `*-new.json` file in one folder and run:

```sh
VITRO_PARITY_DIR=/path/to/folder ./gradlew :engine-vitro:testDebugUnitTest --tests '*CompatCheckerLocal*' -i
```

The report covers the cards in the dashboard config, auto-entities' own `card:` included. The cards `auto-entities` builds at runtime for each matched entity aren't in it, so an island one of them opens doesn't show in the counts or the log. Its notes say a view with auto-entities is native only if the rows it matches are: on the panel, Vitro checks those rows when it finds them, and a row it doesn't draw natively sends the view to Home Assistant's frontend. This check reads only the exported configs, not the resource list, so it assumes every card's script and card-mod are Lovelace resources the islands can load. On the panel, a card that Vitro draws natively stays native when its script or card-mod isn't a resource, even though the check lists it as an island. A custom card Vitro has no native renderer for still goes to an island, and without its script that island has nothing to draw: a missing resource is never a native fallback for it.

## Key optimizations

- **One subscription per dashboard:** Vitro deep-scans every view of the dashboard (including nested custom-card configs) and subscribes once to the entities they reference, asking for the view on screen first and the rest after it, so the first view draws as soon as its own states arrive and a view switch asks Home Assistant for nothing. A dashboard edit adds only the new entities. A dashboard that references more than 2,000 entities subscribes view by view instead, and a view that follows every entity (auto-entities, an island that walks `hass.states`, an area card) does so only while it's on screen.
- **O(changed) selective reactivity:** `EntityStore` updates only the cards bound to each changed entity instead of cloning `hass.states` across the whole tree.
- **Keep-alive view cache:** Switching views toggles the visibility of pre-built native trees instead of tearing down and recreating cards. The cards of a hidden view stop drawing live changes and catch up from the store when the view shows again.
- **First screen first:** A masonry or sections view builds the cards of its first screen before its first draw and the rest a few at a time between frames, each into the slot held for it. A sections view plans its grid from the config to find that screen, and brings the cards of a grid row in together. Sidebar and panel views build all their cards at once.
- **Viewport culling:** Masonry and sidebar columns and a sections view's grid sections leave cards far from the screen out of their drawing, so the render thread walks only the cards near it. A card with a camera, an island or a surface of its own is always drawn.
- **Nothing renders unseen:** With the screen off (the activity stopped) or Home Assistant's own page in front of the dashboard, no native card draws a live change or runs a timer of its own: clocks, relative times, media progress, pulses, button-card's blinks and spins, the graphs' minute redraws, the statistic card's reads, the date card's midnight, the chips' and the dashboard's `time` checks, a swipe card's autoplay and an open More Info. Each card brings itself up to date as the dashboard shows again, before its first frame, and an animation picks up in phase, where it would be had it never stopped. A card scrolled far off screen waits the same way, and a timer that didn't come due meanwhile runs nothing extra when it's drawn again.
- **One fetch per picture:** Cards that ask for the same picture at once (an avatar, an area image, a `/local/` file, a weather icon) share one request and one decode, and the picture is cached after that. Live camera stills are always fetched fresh.
- **Startup warm-up:** As soon as the dashboard is parsed, a background thread decides each card's route (`CompatWarmup`), starting with the view that opens first, so the view being built finds the answers ready.
- **Warm start:** After a restart, Vitro doesn't wait for Home Assistant to send the dashboard's config, its Lovelace resources and its themes one after another. `WarmDashboardCache` keeps the last answers to those (with the user's theme choice) for each Home Assistant and sign-in, and writes every live answer through. When the app starts again, a background thread reads them as soon as the token is there: the user's theme paints an early frame, before Home Assistant has answered anything, the kept resources mean the first build doesn't wait for Home Assistant's (up to 6 seconds while Bubble Card's modules are checked), and the kept config picks the entities to follow, so their states are asked for as soon as the connection is up. The config goes on screen once Home Assistant has said who the user is and which dashboards they may open, and the view still waits for its live states, so no card is ever drawn with old ones. Home Assistant's own answers then go through the usual comparisons: the same config, resources and themes build nothing again, and a changed dashboard builds once, as an edit does.

  | Start, against the test suite's made-up Home Assistant (`WarmStartMeasureTest`) | First themed frame | First view built |
  |---|---|---|
  | A local network, a large dashboard | 279 ms without, 3 ms with | 376 ms without, 122 ms with |
  | The same, with the resources late (a Bubble Card modules check) | 2,037 ms without, 2 ms with | 2,037 ms without, 113 ms with |

  These are JVM times over a simulated network, each start reading the kept files from disk, so they show how the steps line up rather than how long a panel takes. What the warm start keeps on the panel is under [Security: what Vitro keeps on the panel](#security-what-vitro-keeps-on-the-panel).

## Android's fast paths

Vitro is fast because it lets Android do what Android is fast at. A parity fix that copies a browser detail by working against Android's text and layout fast paths can cost more than it gains: on 2026-12-03 the S1's heavy view went from 282 to 914 ms of blocking on fixes like that, mostly one setting that took every label out of Android's text cache. Keep to these when you change a card or the text code:

- **Font features stay off ordinary text.** On Android 10, minikin keeps no shaped text in its cache for a paint with any font feature settings, so every measure and draw shapes the label again, about 8 to 15 times slower. Set `fontFeatureSettings` only for a real CSS feature the card asks for (`tnum`), and turn optional ligatures off only where a text has a pair its face joins: `setCssLetterSpacing` and `cssNoOptionalLigatures` do that for the text views that pick by their text (`GeckoCutText`, `CssBlockText`).
- **A card measures once per layout pass.** Don't measure, look at the result, change something and measure again. A chunk of cards placed below the first screen measures and lays out those cards only.
- **Nothing is allocated in `onDraw`.** No `Paint`, `Path`, `FontMetrics` or arrays per frame: keep them, and keep anything worked out from the layout until the layout changes.
- **A plain `TextView` by default.** Use `GeckoCutText` or `GeckoWrapText` only where Android's own text would visibly cut or wrap a label differently from Home Assistant's page.

`HeavyViewGuardrailsTest` checks the first three on Clarity's heavy dashboard in every CI run, by structure rather than by time, so they hold on any runner. It also holds the same cards in a sections view, Home Assistant's default view type, to its own count of measures and views, and runs the chunk check on its build too: a chunk that adds cards to a grid section measures and lays out only those cards. When you change shared text, layout or `CardSurface` code, also run `tools/perf/profile.sh --view heavy` on a panel ([docs/perf.md](../../docs/perf.md)).

### Parity or a browser quirk

The parity gates compare Vitro with GeckoView to the pixel, and GeckoView has quirks Android doesn't share: where an ellipsis falls, sub-pixel rounding, how a kerned pair or a ligature shapes. Before working around one, ask: would someone looking at Vitro on the wall, with no GeckoView beside it, see something wrong? If so, fix the card. If not, give the gate the slack (as it allows a cut a couple of characters off) or note the difference, rather than work against Android.

- **Exact:** the columns and card order, the line count and card height, alignment, padding, colors, borders and radii, icons, the formatted state and units, and any text that's missing, extra, clipped or spilling out.
- **Slack:** where the ellipsis cuts a label, a pixel of rounding, and kerning or shaping that changes no line and clips nothing.

## The legacy build (Android 6)

The legacy build runs on Android 6 panels such as the lululemon Studio Mirror, with an older GeckoView that is locked to the dashboard's Home Assistant. Vitro draws dashboards there the same way, and islands load in that GeckoView.

With Vitro on, that GeckoView allows exactly two origins: your Home Assistant, and the app's own island server on `127.0.0.1`. Each page stays on its own origin. Home Assistant's pages, such as sign-in, history, the logbook and settings, load straight from Home Assistant, as they do with Vitro off, and never reach the island server. Islands reach Home Assistant only through the island server.

## Security: the island server

Islands load from a small web server inside the app, `VitroIslandServer`. It is built so that nothing outside the island can use it:

- **It never listens on the network.** The server is bound to `127.0.0.1`, so only apps on the panel itself can reach it, never another device on your network.
- **Other apps on the panel can't use it.** Every app on a device can reach `127.0.0.1`, so the server answers only requests that come from an island page. Each island page lives under a random key in its address, new every time the app starts, and so does everything the page loads from the server. When a card asks for one of Home Assistant's addresses directly, such as an entity picture, the browser names the island page as the request's referrer, which carries the key, and the server moves that request under the key. The browser never names an island page to another site or another app's port, so the key stays between the islands and the server. The key isn't a cookie, because the browser sends a cookie set on `127.0.0.1` to every app listening there, whatever its port. Each island's address is random as well. A request also has to name the server itself as its host, which stops a web page from reaching it through a look-alike address (DNS rebinding).
- **It only serves islands.** Home Assistant's own pages, such as sign-in and settings, load from Home Assistant itself, so their WebSocket and sign-in never pass through it.
- **Your token goes only to your Home Assistant.** The server forwards an island's requests to the one Home Assistant the panel is signed in to and adds the panel's token there. It forwards only the paths cards load (the API, `/local`, `/hacsfiles`, Home Assistant's static files and media, and the folders of the dashboard's own Lovelace resources), refuses paths that try to climb out of those folders, and follows redirects only within Home Assistant.
- **Answers made with the token aren't cached,** so they can't be served again after a sign-in change, and the memory proxied answers can use is capped.
- **Its logs leave out tokens, queries and the key,** and the compatibility checker's reasons leave out addresses.

## Security: what Vitro keeps on the panel

The warm start keeps a few of Home Assistant's answers in the app's cache folder, so a restart can draw before Home
Assistant answers:

| Kept | Never kept |
|---|---|
| The themes (`frontend/get_themes`) and the Home Assistant version they came with | Entity states and attributes: a wall panel never shows a lock as locked, or a door as closed, from before the restart |
| The user's theme and dark mode choice | Tokens, and who the user is (`auth/current_user`) |
| The Lovelace resources (the custom card scripts' addresses), and whether Bubble Card modules apply | The panels and whether the user is an administrator: Home Assistant is asked every time |
| The configs of the 4 dashboards opened last, 2 MB at most, as Home Assistant sent them | The entity, device, area and floor registries |

- **Each Home Assistant and sign-in has its own.** The files are named by a digest of Home Assistant's address and the
  sign-in the token belongs to, so another account on the same Home Assistant never starts from this one's dashboard,
  and the names give away neither. Without a token from Home Assistant, nothing is kept.
- **A file is used only whole.** Each one is written beside the old one and then renamed over it, and a dashboard's
  config carries a digest of itself: a file cut short or changed is ignored and removed.
- **It goes with the factory reset, a sign-out, and a sign-in that replaces another,** so no other account's dashboards
  stay on the panel. A write a page still had queued for that sign-in is dropped rather than putting the files back. A
  dashboard Home Assistant refuses the user, has no config for, or draws from a strategy is removed when Home Assistant
  says so.
- **A kept dashboard is drawn only if it's still there.** Besides the user being allowed to open it, it has to be one
  of the dashboards Home Assistant lists for them right now, so one deleted or renamed since isn't drawn, even for an
  administrator.

## Known limits

- **Vitro is in beta.** Turn it off under **Settings → Home Assistant & dashboard** whenever something looks wrong; the app goes back to GeckoView alone.
- **Islands need GeckoView.** The standalone `:vitro-test` app has no GeckoView, so it shows a placeholder for every island.
- **A built-in card Vitro draws can't fall back to an island.** When its config has something Vitro doesn't draw, its whole view opens in Home Assistant's frontend, which costs a browser session for that view. Only card-mod parts are left out instead, and the compatibility checker lists each one as a note.
- **Cards not yet compared with Home Assistant** (listed under [What works](#what-works)) may differ from Home Assistant's look.
- **Big homes cost more.** A registry change (an entity, device, area or floor renamed or added) makes Vitro fetch that whole registry again, as Home Assistant's frontend does. On top of that, an island whose card walks every state or picks its entities with a filter (auto-entities) holds its own copy of every entity state the panel has, which Home Assistant's single page doesn't pay. Other islands hold only their own card's states. Both costs grow with the size of the home.
- **Small differences remain on 1.5x screens,** such as the S1 and the Mirror: some text and chart labels sit a fraction of a pixel off.

## The `Engine` seam

Vitro sits behind the same `Engine` interface as the GeckoView engine, and hands anything it can't draw to the engine it wraps. Today that fallback is GeckoView. The seam is deliberate: when a lighter web-component engine such as Servo or a purpose-built VitroView is ready, it can replace GeckoView for Tier 3 and for the fallback without touching the native tiers or the panes.

## WebRTC cameras

Cameras play over WebRTC the way Home Assistant's own `ha-web-rtc-player` does, through HA's `camera/webrtc`
WebSocket API, with candidates trickled both ways and libwebrtc decoding the picture (hardware H.264 where the
device has it). The player is the [ha-webrtc](../../libs/ha-webrtc/README.md) library. Its Vitro side lives in its
own module, `engines/engine-vitro-webrtc`, which registers the `WEB_RTC` player with Vitro's camera seam
(`camera/CameraStream.kt`) when an app calls `VitroWebRtc.register()`.

It's a module of its own because libwebrtc is big, adding about 4.6 MB to an `armeabi-v7a` APK and 6.3 MB to an
`arm64-v8a` one, so an app chooses to carry it. The S1 app, Glassworks for generic Android and the Shelly Wall Display XL
app do.

On Vitro, the player is muted, letterboxed in a view the card sizes to the picture, and closes its connection as
soon as it's paused (a hidden view, or HA's page in front), as the HLS player does. It reconnects when a connection
that was playing drops, and gives up after 20 seconds without video, so the stream choice falls back to HLS. The HLS
player gives up too when it shows no first picture within 30 seconds of its video area being ready on screen, a wait
Home Assistant's own player doesn't have, so the stream choice moves on. A camera that already shows HLS keeps it while
WebRTC loads beside it, which happens only when a video slot is free, and lets HLS go once WebRTC shows its picture.

## Modules & testing

```sh
./gradlew :engine-vitro:testDebugUnitTest
./gradlew :engine-vitro-webrtc:testDebugUnitTest :ha-webrtc:testDebugUnitTest   # WebRTC cameras
./gradlew :vitro-test:assembleDebug
./gradlew test :kiosk:assembleDebug :generic-android:assembleDebug
python3 -m unittest tools/vitro/test_showcase_ha.py   # the parity showcase server
tools/vitro-parity/run.sh                             # the parity harness: Vitro vs Home Assistant, card by card
```

### Guard tests

A few cheap tests keep the engine's seams where they are. Each one says how to fix what it catches, and each allowlist entry carries its reason:

| Test | What it holds |
|---|---|
| `VitroLayerBoundariesTest` | data/, model/, compat/ and theme/ never touch Android's views, and reach cards/ and ui/ only for the card registry and the parsers beside their cards. cards/ and ui/ reach Home Assistant through `VitroSession`, never the client, its WebSocket parts or `VitroEngine`. Only `BuildScheduler` and Clarity use `Choreographer`, and cards/ never reaches Clarity |
| `VitroGodFileRatchetTest` | No file passes 800 lines, or its ceiling for the larger files of today. A class in ui/ or cards/ takes at most 12 constructor parameters. `VitroView` exposes no mutable collections of its own |
| `VitroThreadsTest` | `ViewCache`, `LayerPool`, `BuildScheduler` and `IslandCoordinator` change on the main thread only (`VitroThreads`, on in the tests that build views) |
| `LockOrderTest` | The data layer's locks are taken in the order `HaBootstrapMetadata` documents (`OrderedLock`, checked in the client's tests), and no transport lock is held while a callback runs |

### Adding a card

Every card type Vitro knows has one `CardSpec`, declared next to its view: `cards/TileCard.kt` ends with `TileCardSpec`. The spec says what Vitro builds for the type, its masonry size (HA's `getCardSize`), its size in a sections grid (`getGridOptions`), the configs its `setConfig` refuses, whether a pinned card fills its slot's height, whether it starts a build chunk of its own, and any checks of its options beyond `native-options.json`. VitroView, the layouts and the compatibility checker all look the type up in `CardSpecs`, so nothing else needs to learn about a new card. To add one:

1. Write its view in `cards/<Name>Card.kt`, and below it an `internal object <Name>CardSpec : CardSpec(…)`. Leave out what HA's defaults already cover (a masonry size of 1, the full width in a grid). Make it an object rather than a top-level `val`, so looking it up never runs the rest of the file's top-level code.
2. Add the spec to the list in `cards/CardSpecs.kt`.
3. Add the type to `VitroSupport`'s `CORE_CARD_TYPES` or `HACS_CARD_TYPES`, which the site publishes, and its options to `native-options.json`. `CardSpecsTest` fails until the specs and those lists agree.
4. Add parity cases for it to `src/test/parity/corpus`.

### Adding a More Info dialog

The native More Info sheet (`cards/MoreInfoSheet.kt`) draws a domain's dialog through its `MoreInfoPresenter` (`cards/MoreInfoPresenter.kt`). The presenter names its domains, the sheet's padding around it, whether the header has a History button, when the dialog goes to Home Assistant's frontend instead (`handOff`), and what it adds to the sheet's body (`mount`, through the narrow `MoreInfoHost`). `MoreInfoRoute` and the sheet both read the presenters, so a domain's facts live in one place. A domain without a presenter gets HA's default dialog (the state row, the history and the Activity section), or HA's own dialog when HA has one the sheet doesn't draw. To add one:

1. Write the dialog's view and an `internal object <Name>MoreInfoPresenter : MoreInfoPresenter` in a file of its own, as `cards/MoreInfoVacuum.kt` does. An overridden `handOff` checks `MoreInfoRoute.customUi` too (or calls `MoreInfoRoute.entityGap`, which the default uses), first unless a check has always come before it: the cover's HA 2026.12 gate does.
2. Add the presenter to the list in `cards/MoreInfoPresenters.kt`, and take its domain out of `MoreInfoRoute`'s `HA_DIALOGS` if it was there. `MoreInfoPresentersTest` fails while a domain has two presenters or is in both.
3. If HA's dialog has a `.controls` (`flex: 1`, from `more-info-control-style.ts`), put a `MoreInfoFlex` gap over the controls and one under them, and mount the dialog with `MoreInfoFlex.mount` (or call `fillHeight`). On a tall bottom sheet, such as the Mirror's, the controls then sit in the middle of what the header and the rows under them leave, as in HA. `MoreInfoTallSheetTest` checks this at the Mirror's, the S1's and the tablet's sizes.

### The parity harness

The harness renders a corpus of cards in Home Assistant's real frontend and in Vitro at each panel's size and density, compares them (pixels, card bounds, text sizes), and writes a side-by-side report to `build/reports/vitro-parity/index.html`. Its committed references let it run in CI with no device and no Home Assistant. Besides the hand-written cases, a state matrix crosses every card Vitro draws natively with the entity states that change its drawing, and whole-dashboard cases check how the cards sit together. A case that drifts further than `src/test/parity/baseline.json` allows fails the build, and a known mismatch someone is fixing sits in `src/test/parity/open.json` until the fix lands. Run `tools/vitro-parity/run.sh --refresh` to capture new references from the harness's own made-up Home Assistant. Details are in [tools/vitro-parity](../../tools/vitro-parity/README.md).

## Try it: the parity showcase

`tools/vitro/showcase_ha.py` is a made-up Home Assistant that serves one dashboard, `vitro-parity`, to Vitro and to Home Assistant's real frontend, so the two render side by side. It runs on `127.0.0.1` only and keeps everything in memory.

```sh
python3 tools/vitro/showcase_ha.py --port 8091
open http://127.0.0.1:8091/vitro-parity/sections    # Home Assistant's own Lovelace
```

The dashboard has seven views:

| View | What it shows |
|---|---|
| `sections` | Core cards: tiles with features, thermostat, weather, gauge, media control, conditional cards, markdown, alarm panel and a to-do list |
| `room-detail` | A subview with entities, glance, history, cameras and a button stack |
| `themed` | A glass theme with a 4-hop `var()` chain, a per-card `theme:` and `card_mod` |
| `hacs` | The Tier 2 cards |
| `panel-custom` | A full-screen custom card in a Tier 3 island |
| `mixed-island` | Native cards next to a custom card served from `/local` |
| `advanced` | A floorplan with `picture-elements`, five tiles with features under them (`climate-hvac-modes`, `target-temperature`, `fan-speed`, `cover-position`, `light-color-temp`, `media-player-volume-slider`), a humidifier, a calendar, a logbook, and a HACS-style wrapper card. Vitro draws the floorplan natively, its `state-badge` element included, and all six tile features |

The `hacs` view names Mushroom, Bubble Card, mini-graph-card and clock-weather-card, but the showcase doesn't ship their scripts. Without them Home Assistant's frontend can't draw those cards, so the side-by-side has nothing to compare there. To compare them, download each card's release bundle (the `.js` file from its GitHub release or your HACS folder) into one folder, then serve that folder and register each bundle as a resource:

```sh
python3 tools/vitro/showcase_ha.py --port 8091 --local-dir ~/hacs-bundles \
  --resource /local/mushroom.js --resource /local/bubble-card.js \
  --resource /local/mini-graph-card-bundle.js --resource /local/clock-weather-card.js
```

Use the file names the folder actually has. A `.css` resource is loaded as a stylesheet, and anything else as a module.

The standalone `:vitro-test` debug APK is Vitro on its own, with no GeckoView linked, so it draws Tier 1 and Tier 2 cards only. Point it at the showcase through `adb reverse`, so the device's loopback reaches this computer:

```sh
adb reverse tcp:8091 tcp:8091
adb shell am start -n dev.glassworks.vitro.test/.VitroTestActivity \
  --es url http://127.0.0.1:8091/vitro-parity/sections \
  --ez dark true --ez hud true
```

`--ez dark true` forces the dark theme (use `false` for light; the choice sticks until you pass it again or clear the app's data), and `--ez hud false` hides the metrics overlay, which is on by default. The same activity also runs against Clarity's `fakeha.py` or a real Home Assistant, by changing the URL.
