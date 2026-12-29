# Changelog

What changed in each release of Glassworks for the Aqara S1 Plus, for people running a panel. The
first line of each version is what Home Assistant shows on the update card. Releases are built by the
Release button, [`.github/workflows/release.yml`](.github/workflows/release.yml), which publishes the matching section
below as the release notes. Glassworks for generic Android and its legacy build have their own:
[frames/generic-android/CHANGELOG.md](frames/generic-android/CHANGELOG.md).

## [Unreleased]

### Added

- **Vitro opens Bubble Card's pop-ups itself.** A dashboard with pop-ups now stays in Vitro, and a tap on their link
  slides them up over the view. A centered pop-up, or one with something Vitro can't draw, still opens in Home
  Assistant's frontend. (#3594)
- **Vitro draws the thermostat and humidifier cards' features natively.** Mode buttons, dropdowns and target controls
  under the dial no longer send the view to Home Assistant's frontend. (#3497)
- **Vitro draws mini-graph-card's bar graphs, and graphs grouped by day or hour.** These cards no longer need a web
  view. (#3588)
- **Vitro draws more of layout-card's options.** A layout-card without a `layout_type` shows its cards in columns, and
  grids with separate row and column gaps no longer need a web view. (#3588)
- **Vitro draws more badges.** Badges show a thermostat's temperature, a valve's position, a timer's countdown and an
  update's status, take any color, and headings can show them by time, weekday or user. (#3563)
- **Glance cards show pictures and dates in Vitro.** People, media players, cameras and updates show their picture,
  and buttons can show a scene's or a doorbell's last time. (#3563)
- **Calendar month grids work with a keyboard in Vitro.** Tab and the arrow keys reach days, "+N more" links and
  events with a visible focus ring, and Enter opens them. (#3581)
- **Markdown and picture cards handle tap, hold and double tap in Vitro.** Links in Markdown and actions on picture
  cards no longer need Home Assistant's frontend. (#3581)
- **Picture cards in Vitro load pictures from media sources.** This works on the picture, picture-entity,
  picture-glance and picture-elements cards. (#3581)
- **Picture-glance cards show state text in Vitro.** `show_state` works on the card and on each of its entities.
  (#3581)
- **Picture-entity and picture-glance cards follow `fit_mode` in Vitro.** Cover, contain and fill size the picture as
  Home Assistant does. (#3581)
- **Statistics graphs can show months in Vitro.** A graph with `period: month` groups its data by month. (#3581)
- **Entity-filter cards do more in Vitro.** They support `show_empty`, comparison operators, conditions on other
  entities, and glance or other cards inside. (#3581)
- **Vitro draws Home Assistant's energy distribution, energy gauges, date picker and comparison cards.** Dashboards
  with these cards no longer open in Home Assistant's frontend. (#3593)
- **Vitro draws Bubble Card's sub-buttons.** Buttons, separators and pop-up headers with plain sub-buttons stay in
  Vitro, instead of opening as web cards. (#3602)
- **Clock Weather Card's icons move.** The header's weather icon is animated, and so are the forecast's icons with
  `animated_icons: true`. They rest when nobody has touched the panel for a minute, and panels with 2 GB of memory or
  less only move the header's icon. (#3609)
- **Vitro draws Bubble Card's slider button.** A Bubble button with `button_type: slider` stays in Vitro for lights,
  covers, media players, fans, numbers and sensors, instead of opening as a web card. (#3613)
- **Vitro handles relative and negative CSS lengths in buttons and layouts.** Button icon heights and layout-card boxes
  now support em, rem, percentage, and negative CSS margins. (#3611)
- **Vitro parses CSS Color 4, theme colors in gauges, and Mushroom RGB values.** Cards using space-separated rgb/hsl,
  hex alpha, theme2hex, or CSS var() colors now draw natively. (#3611)
- **Vitro supports device, parent device, and floor names in state content.** Tile and other cards showing device_name,
  parent_device_name, or floor_name in state_content now stay native. (#3611)
- **Vitro supports bar-card min/max bounds, upward direction, and change animations.** Bar cards with custom min/max,
  direction: up, or animated updates now draw natively. (#3611)
- **Vitro supports wider mini-media-player scales and custom tap actions.** Mini media players scaled outside 1.0–1.25
  or using their own tap_action now draw natively. (#3611)
- **Vitro sorts to-do lists by display order and opens a native item edit dialog.** To-do list cards now support
  display_order, tapping items to edit their summary, description, due date, and time, and confirming before clearing
  completed items. (#3611)
- **Vitro draws two more Bubble Card layouts.** Buttons, sliders and separators with `large-2-rows` or
  `large-sub-buttons-grid` stay in Vitro instead of opening as web cards. (#3622)
- **Vitro draws Bubble Card buttons for climates, humidifiers, water heaters and timers.** A climate's icon has the
  color of what it's doing, and a running timer counts down on the card. (#3622)
- **Vitro now renders `custom:auto-entities` translated states, `ago` time rules, indexed attributes, `$$` stringify,
  and pass-through dividers/sections natively.** Auto-entities filters and sorts match the real card across more
  dashboards without falling back to the web card, and refreshes stay smooth on large entity stores. (#3627)
- **Vitro draws slider-entity-row's rows in entities cards.** A dashboard with these sliders for lights, covers, fans,
  media players and more no longer opens in Home Assistant's own page because of them. (#3632)
- **Vitro draws an entities card with an icon before its title.** The card's `icon` no longer sends its view to Home
  Assistant's own page. (#3632)
- **Vitro renders sections view footers natively.** Sticky footer cards stay pinned above the bottom of the screen with
  custom max width, drop shadow, safe-area padding, dynamic visibility, Mushroom collapsible controls, and D-pad/focus
  support. (#3634)
- **Vitro draws Home Assistant's energy usage, solar, gas and water charts.** Dashboards with them no longer open in
  Home Assistant's frontend, and a tap says what each source gave. (#3625)
- **Vitro draws Home Assistant's energy devices charts.** Bars, donut and the hour-by-hour chart draw natively, and a
  tap on a device's name opens it. (#3625)
- **Vitro draws Home Assistant's power sources chart.** It follows your power sensors as they change. (#3625)
- **Statistics graphs follow the energy date picker in Vitro.** Cards with `energy_date_selection` show the period you
  pick. (#3625)
- **Vitro draws Bubble Card buttons and separators that have simple `styles`.** Colors, backgrounds, borders, corners,
  text and icon sizes no longer turn the card into a web card. Styles with templates or layout changes still do, and so
  does a card whose `styles` take a color from the theme that isn't a plain color, such as a gradient. (#3671)
- **Vitro draws Home Assistant's energy sources table.** Every source, its cost and the totals draw natively. (#3715)
- **Vitro draws Home Assistant's energy grid balance.** You see what came from the grid against what went back. (#3715)
- **Vitro draws Home Assistant's energy and power flows.** `energy-sankey` and `power-sankey` draw natively, and a tap
  on a device opens it. A live power flow updates at most every 2 seconds. (#3715)
- **Thermostat and humidifier cards can show the current reading as the big number in Vitro.** Cards with "Show current
  temperature as primary information" on draw natively, and the target is below it. (#3763)
- **Vitro draws humidifier and water heater features on tiles.** You can turn a humidifier on, pick its mode and set
  its humidity, and pick a water heater's mode, right on the tile. (#3763)
- **Vitro draws Home Assistant's water and gas flows.** `water-sankey` and `gas-sankey` show where the period's water
  and gas went, and a tap on a device opens it. (#3823)
- **Vitro draws Home Assistant's live water and gas flows.** `water-flow-sankey` and `gas-flow-sankey` follow your flow
  sensors, updating at most every 2 seconds. (#3823)
- **Vitro draws Bubble Card's media player.** The card with its cover, the scrolling title and artist, the playback
  buttons and the volume slider is drawn without a web card, and so are its sub-buttons and simple `styles`. (#3876)
- **Logbook cards can show an area, a device, a floor or a label.** Vitro finds the entities itself, follows changes in
  Home Assistant, and says when a device is gone. `state_filter` and `name_detail` work too, so these cards no longer
  need a web page. (#3884)
- **More Info shows what was missing next to Home Assistant's.** Groups list every member, with an arrow back to the
  group. The dialog says when an entity is gone or disabled, shows its picture, and tells you when it last changed and
  updated. (#3897)
- **Vitro draws Home Assistant's energy badges.** `power-total`, `gas-total` and `water-total` show what your home uses
  right now, and a view with one no longer opens in Home Assistant's frontend. (#3888)
- **modern-circular-gauge's half and full gauges and its countdowns draw natively in Vitro.** Timers, buttons and
  scenes work too, and so do templates in the name, minimum and maximum. They no longer need a web view. (#3888)
- **Vitro draws mini-media-player's `background`, a speaker group's size and the theme's settings for the card.** Cards
  that set a background picture, or a `speaker_group` without a list of speakers, no longer need a web view. (#3927)
- **Use your own wake and timer sounds.** Paste the address of a WAV, MP3 or FLAC file on the Manage page under Voice,
  or set it from Home Assistant, and the panel plays it instead of its built-in chime. Timer sound can now be turned
  off too. (#3924)
- **Tap a mini-graph-card to see a value.** Touching a bar or a point shows its value and when it was, and the card
  goes back to the current state after a touch elsewhere or a minute. Graphs of states such as a door's or a mode's
  (`state_map`), and lowest and highest values over several days, no longer need a web page. (#3718)
- **Confirmations on entities rows.** A script, scene, button or lock row with a `confirmation` asks before it runs, as
  in Home Assistant, and its dashboard no longer opens in the web view. (#3941)
- **Covers and valves get tilt, position, and favorite controls on tiles.** Tile cards now draw cover tilt, cover tilt
  position, valve open/close, valve position, and favorite position buttons natively. (#3959)
- **Fan direction, oscillate, and preset mode tile features render natively.** Tile cards for fans can now control
  direction, oscillation, and preset modes natively in Vitro without falling back to the browser. (#3988)
- **More dashboards are drawn natively.** Entities rows for cameras, images and lawn mowers, a title on stack-in-card,
  and a picture for each state on picture cards no longer open the whole view in the web view. (#3991)
- **More mini-graph-cards are drawn natively.** Cards that show several entities' states, or take their colors from
  your theme, no longer need a web page. A tap on a state opens that entity. (#3987)
- **Statistics graphs draw bars.** A `statistics-graph` card with `chart_type: bar` no longer opens its whole view in
  the web view. (#4030)
- **Bubble Card's sub-buttons open their menus in Vitro.** A sub-button for a select, a thermostat's modes, a fan's
  presets or a media source opens its list natively, and the card no longer needs a web view. (#3978)
- **Vitro draws the analog clock card natively.** Dashboards with `clock_style: analog` now render natively with all
  sizes, tick styles, numeral/Roman face styles, borders, date overlays, `card_mod` face/hand variables, and smooth or
  stepped second-hand motion. (#3733)
- **Clock and date cards support HA 2026.12 date presets and comma separators.** Preset strings (`short`, `medium`,
  `long`, `full`, `iso`) and `separator-comma` render natively on HA 2026.12+ using locale-matched formatting, while
  older HA versions keep their existing behavior. (#3733)
- **Floor plans can style their labels.** Size in %, bold, fonts, shadows, backgrounds, right-to-left text and layers
  on a `picture-elements` card no longer open the whole view in the web view. (#4047)
- **Native media-player tile features for source, sound mode, and volume buttons.** Tile cards with
  `media-player-source`, `media-player-sound-mode`, or `media-player-volume-buttons` now render natively instead of
  falling back to Home Assistant's web view, with rapid volume presses accumulating cleanly and disabled/unavailable
  states guarded. (#4046)
- **Vitro draws mini-media-player's `shortcuts`, speaker groups and text to speech.** You can start a playlist or a
  script, group Sonos, HEOS and other speakers, and send a text from the card, without a web view. (#4032)
- **Vitro follows more of your theme: card title fonts, switch and slider thumbs, heading titles and tile text.**
  Themes that set these Home Assistant variables look the same on native cards, and so do cards that set them with
  card_mod. (#4026)
- **More of Home Assistant's own cards are native.** Dense section placement, a glance entity's own image, and rows for
  any integration's entities no longer open the whole view in the web view. (#4065)
- **Zoom in on Home Assistant's History panel when Vitro draws it.** Pinch or double-tap a chart to see part of the
  time closer, and every chart follows. A bar at the bottom moves that part or shows all of it again, as in Home
  Assistant. (#4036)
- **Weather rows in entities cards are native.** A weather entity shows its picture, temperature and today's high and
  low, and no longer opens the whole view in the web view. (#4075)
- **Native forecast tile features for temperature and precipitation.** Tile cards with `temperature-forecast` or
  `precipitation-forecast` (daily, twice-daily, and hourly) now render natively with Home Assistant's temperature color
  palette, precipitation bars/dots, and weekday/hour labels instead of falling back to Home Assistant's web view.
  (#4073)
- **Vitro draws button-cards with a picture behind them.** A button-card with one background image no longer opens in
  the web view. (#4087)
- **Sections views draw section backgrounds and align neighboring sections natively.** Sections with `background: true`
  or `{color, opacity}` (including sidebar sections on HA 2026.11+) now render their rounded tinted backgrounds
  natively and keep sibling headings lined up across rows. (#4083)
- **Mushroom template cards work as rows of an entities card.** An entities card that uses
  `custom:mushroom-template-card` as a row no longer opens the whole view in the web view. The same goes for an entity
  card's `attribute`, and for a row whose `card_mod` hides its state. (#4101)
- **Tap a history or statistics graph to see its values.** A box shows each line's value at that time, or a timeline's
  state and how long it lasted, on dashboards, in More Info and in the History panel. Tap a name beside a timeline to
  open that entity. (#4094)
- **Tiles can show a light's favorite colors and its effects.** `light-color-favorites` and `light-effect` are drawn
  natively, with the colors saved in Home Assistant. (#4095)
- **Live activities: a wash cycle, a delivery or a charging car as a badge that keeps itself up to date.** Send a
  notification with `live_update: true` and a `tag`, with the same keys as the Companion app, and the panel shows a
  small badge over the dashboard and the screensaver. Tap it for the details, hold it for More Info, swipe it away to
  hide it. (#3969)
- **Tiles can show ten more of Home Assistant's features.** Timer actions and presets, counter, button, date, update,
  lawn mower, vacuum fan speed, open door and bar gauge are drawn natively. Opening a door asks first, and for the code
  if the lock has one. (#4133)
- **Sliders in rows show their number while you drag.** The number stands over the thumb in entities cards, for
  numbers, fans, volume and slider-entity-row. (#4151)
- **Mushroom cards can have a card_mod border on one side.** A colored stripe on a Mushroom card no longer opens it in
  the web view. On any card, a side whose border color names a variable that doesn't exist now has no border, as in
  Home Assistant, so you may see such a border disappear. (#4129)
- **Show a dashboard view over the screensaver.** Your weather, calendar or music cards show over the photos: pick the
  dashboard under Screen, then where the view sits, how wide it is and whether its cards keep their backgrounds. Needs
  Vitro, and a view where Vitro draws every card itself. If yours has a card that needs a browser or picks its own
  entities, the Screen page says so. (#4017)
- **Dashboard cards inside a notification.** Send a view's address with `"size": "card"` and its cards show in the
  notification, live and ready to use, while the dashboard stays on screen. Needs Vitro; elsewhere the view opens as
  half the screen. (#4134)
- **Gather, a place to work on a panel together.** A maintainer can help you over chat, photos and USB from your
  browser, and nothing touches your panel until you approve it. (#2345)
- **Vitro renders Markdown reference links, email autolinks, task checkboxes, and to-do GitHub alerts natively.**
  Markdown cards and to-do item descriptions now show reference links/images, clickable `mailto:` addresses, task list
  checkboxes, and styled `[!NOTE]`–`[!CAUTION]` alert boxes without falling back to the web view. (#4174)
- **The Photos screensaver can be just a clock.** Choose "No photos, just a clock" as the photo source for a large
  clock on a black screen. The clock now also moves a little each minute, so bright digits don't stay in one place all
  night. Comes with Photos 1.2.0. (#4186)
- **A night mode for the Photos screensaver.** Dims the photos and gives the clock warm, dim digits. It's also a switch
  in Home Assistant, "Screensaver night mode", so an automation can turn it on at night. Comes with Photos 1.2.0.
  (#4187)
- **Intercom calls can have video both ways.** Turn on **Camera on calls** and door stations and other panels can see
  you too. You can start or stop your video during a call, and it's off until you turn it on. (#4208)
- **The Photos screensaver's night mode can turn on by itself in a dark room.** Turn on "Turn on in a dark room" in
  Photos' settings, on panels with a light sensor. Comes with Photos 1.2.0. (#4209)
- **The Photos screensaver can play the videos of an Immich album.** Turn on "Play videos" in Photos' settings. Videos
  play without sound, up to 30 seconds of each. Comes with Photos 1.2.0. (#4213)
- **Tile icons and card features take your theme's corners.** Themes and `card_mod` styles that set
  `--ha-tile-icon-border-radius` or `--ha-card-features-border-radius` now look the same in Vitro as in Home Assistant.
  (#4180)
- **A Now Playing shard for your music.** When a Home Assistant media player you choose starts playing, the panel shows
  its artwork and playback controls full screen, with synchronized lyrics if you turn them on. It goes back to the
  dashboard or the screensaver when the music stops. (#4218)
- **Switches and sliders in rows take your theme's sizes, shadows and colors.** Themes and `card_mod` styles that set a
  switch's size or thumb shadow, or a slider's track or color, now look the same in Vitro as in Home Assistant. (#4245)
- **Shards can react to touch gestures.** The new Gestures shard tells Home Assistant when you swipe with two fingers,
  hold two or three fingers, or tap or hold a corner. It can also change the view or start Assist. (#4185)
- **Headings and picture cards take more of your theme.** Themes and `card_mod` styles can set the weight and line
  height of heading titles, everything about subtitles, and the colors of the bar and icons on picture cards. (#4249)
- **Zoom a history graph.** Pinch or double-tap a history graph, on a dashboard or in More Info, to see a part of its
  time. A slider under it moves that part, and the button beside it shows everything again. (#4131)
- **Mute a two-way camera.** Its More Info has a mute button when the camera sends sound, and the sound stops when the
  dialog closes or the screen goes off. (#4177)
- **Zoom a statistics graph.** Pinch or double-tap a statistics graph card to see a part of its time. Closer in, it
  shows bars and highs and lows it had no room for. (#4275)
- **Slide a finger along a graph to read its values.** On Home Assistant 2026.11 and later, the box with the values
  follows your finger on history, statistics and energy graphs. (#4276)
- **Vitro's energy and power charts zoom.** Pinch a chart, double tap it or slide the bar under it to look at part of
  the day, week, month or year. (#4278)
- **Hide a line in a history or statistics graph.** Tap the circle beside its name in the legend, or hold it to see
  only that line. (#4295)
- **Change the panel's Wi-Fi after setup, with a way back.** A new *Network* page, on the panel and in Manage, moves
  the panel to another network. If the new one doesn't work, or Home Assistant doesn't answer there, the panel is back
  on its old network within 2 minutes. It works on the S1 Plus as Kiln sets it up, on Android 6–9, or with Glassworks
  as the device owner, and needs location access; elsewhere the page says to change Wi-Fi in Android's settings. (#778)
- **An optional PIN for a panel's settings.** Set 4 to 8 digits under *Security*, and the settings menu and signing in
  to Manage with the panel's code ask for it. The dashboard stays open to everyone, and a Home Assistant administrator
  can reset a forgotten PIN. (#4271)
- **Change a setting or install a shard on all your panels at once.** *All panels* in Manage has a *Settings* tab that
  applies each change to the panels you choose, with undo, and a *Shards* tab for official shards. (#4266)
- **See and use a panel's screen from your browser.** Manage has a new *Remote* page for Home Assistant administrators.
  Using the screen has to be allowed at the panel first, and the panel shows who is in control the whole time. (#4265)
- **See how every panel is doing, and look after several at once.** *All panels* in Manage shows each panel's health
  and its screen on request, makes a panel show its name, and reloads, restarts, updates or backs up the ones you pick.
  Diagnostics no longer include the Wi-Fi network's name. (#4256)
- **Back up a panel's settings to a file, and restore them after a review.** Manage has a new *Backup* page. A restore
  lists every change first, and passwords, sign-ins and Wi-Fi are never in the file. (#4253)
- **More Info has its settings and menu for administrators.** With Home Assistant's sidebar in view, open an entity's
  settings, device, related items or automation from its dialog. (#4318)
- **Styles in card_mod can depend on the dashboard's size.** `@media` with a width, a height or the orientation works,
  and a card pinned between left and right stretches. (#4324)
- **Icons from other icon sets on native cards.** An icon such as `phu:playstation-5` or `hue:bulb-group-ceiling-round`
  set on an entity now shows, a little after the dashboard first opens and at once from then on. (#4327)
- **Vitro now draws `layout-card` `grid-template-areas`, `grid-area`, `grid-template-rows`, and `auto` columns
  natively.** Grid layouts using named areas, explicit row tracks, and `auto` columns no longer fall back to the
  browser. (#4333)
- **Forget a saved Wi-Fi network.** The Network page, on the panel and on Manage, lists the panel's other saved
  networks, each with Forget. Networks saved outside Glassworks stay, and the page says why. (#4336)
- **You can put to-do items in another order right on the card.** Choose Reorder items in the list's menu and drag an
  item by its handle. Vitro no longer opens Home Assistant's own page for it. (#4338)
- **Alpha support for the Shelly Wall Display X2i.** Installs over USB without opening the glued case, exposes both
  active-high relays, wired wall switch input, light, inverted proximity, accelerometer auto-rotate, and supports
  reversible Undo back to stock Shelly. (#4341)
- **Update cards set to ask first now ask about a backup on the panel itself.** With `backup: ask`, Install asks
  whether to create a backup first, and the dashboard no longer opens in Home Assistant's own page for it. (#4368)
- **Vitro shows an entity's details, also as YAML.** Administrators find "Details" in More Info's ⋮ menu, also on a
  panel that hides Home Assistant's sidebar: the entity's ID to copy, its state, times and every attribute. Glassworks
  takes no screenshot while they're open, as an attribute can hold a token. (#4382)
- **Walking up to the panel can keep the screensaver.** Under Screen, set When someone walks up to Keep the
  screensaver, and the photos stay until you touch the panel. (#4322)
- **Buttons on the dashboard over the screensaver work with one tap.** Pause the music or switch off a lamp without
  leaving the photos. Touching anything else still closes the screensaver, and locks, alarms and garage doors never
  move from there. (#4323)
- **Mushroom fan oscillate/direction buttons and Mushroom light color-temperature and color sliders now render natively
  in Vitro.** Cards using `show_oscillate_control`, `show_direction_control`, `show_color_temp_control`, or
  `show_color_control` no longer fall back to a web view. (#4402)
- **Glass themes look like glass.** With a theme such as Frosted Glass or visionOS, Vitro blurs the dashboard's
  background behind each card, as Home Assistant does. (#4430)
- **Shards from Glassworks update from Home Assistant.** Each shard you've installed, such as Photos, has its own
  update entity with the release notes and an Install button, so new versions no longer wait for an app release.
  (#4419)
- **Views that use icons from other icon sets stay native.** An icon such as `phu:playstation-5` named in a card no
  longer opens the whole view in Home Assistant. It shows shortly after the view opens the first time, and at once from
  then on. If Vitro can't read the set, as with Font Awesome, the view opens in Home Assistant, now also when only a
  custom card such as mini-media-player uses it. (#4359)
- **Vitro draws multiple-entity-row natively.** Entities cards with this custom row no longer send their dashboard view
  to Home Assistant's page, unless the row uses an option Vitro doesn't draw yet, such as a template. (#4401)
- **Picture-elements cards now draw `right`/`bottom` positioning, unfinished `conditional` error cards, `state-label`
  borders/shadows/alignment/overflow/display, and `image` padding natively in Vitro.** Floorplan cards using these CSS
  properties no longer fall back to a web view. (#4495)
- **Picture-elements cards now draw titles, crisp/pixelated images, custom fonts, italic text, and plain-color
  backgrounds natively.** Floorplan cards using `title`, `image-rendering`, `font-family`, `font-style`, or plain-color
  `background` styles stay in Vitro instead of falling back to Home Assistant's web view. (#4543)
- **See the panel's screen on Manage's Overview.** With Remote control allowed, "Show it live" shows it for up to two
  minutes at a time, and the panel says who is watching. (#4562)
- **Setup begins with Welcome to Glassworks.** A new panel says hello once, going on from the boot screen, before it
  asks for Wi-Fi. (#4414)
- **Setup offers the official shards.** Pick Photos or Intercom while you set up a panel, and they're there when the
  dashboard opens. (#4414)
- **Vitro opens Electricity from Home for homes with one grid import meter.** On Home Assistant 2026.12, tap Today's
  energy to see usage and pick a date in Vitro if you track just that meter without export or live power. (#4724)
- **Administrators can add a panel to Home Assistant from the phone they used to sign in.** Tap **Add this panel** to
  see its sensors and controls, or follow the three steps on the panel later. (#4702)
- **Vitro opens Home rooms natively for administrators.** Open room controls, scenes, devices and automations directly,
  and edit the room in Home Assistant. (#4798)
- **Intercom can show a one-tap Home Assistant button on door calls.** Choose the caller, label and when the button
  appears. Dahua door stations that send fragmented H.264 without format parameters now show video after answering.
  (#4811)
- **Beta support for the Dahua VTH5341G-W.** Install Glassworks in Chrome or Edge over Micro-USB via PX30 MaskROM
  without modifying U-Boot or `/system`, with reversible in-RAM debloat of stock Dahua apps, native PoE Ethernet
  support, Network ADB, performance/ART heap tuning, and wired I/O entities (2 outputs, 8 alarm inputs, tamper sensor).
  (#4707)
- **Now Playing and Gestures cards show hero artwork on the Shards page.** Both official shards now have 480×204 card
  artwork on the panel and on Manage, matching Photos and Intercom. (#4860)
- **Now Playing 1.0.0 and Gestures 1.0.0 are ready to install from the Shards page.** Both official shards now have
  signed releases pinned in the catalog. (#4871)
- **Extended local Manage API for authorized local clients.** Local tools can inspect panel capabilities and redacted
  diagnostics (including SIP Intercom video pipeline diagnostics), preview and apply allowed settings with idempotent
  retries, and use scoped per-panel client tokens managed on Manage → Security. (#4845)
- **Panels fetch the hosted official shard catalog and artwork.** Newly published official shards and releases now
  appear under Shards without waiting for an app update, while falling back to the bundled catalog offline. (#4873)
- **Optional local MCP Server shard for scoped panel diagnostics and management.** Panels can run an on-device
  Streamable HTTP MCP server backed by Core's Manage API for read-only troubleshooting and scoped settings changes.
  (#4855)
- **MCP Server shard 1.0.0 is now available in the official shard catalog.** Panels can install the signed MCP Server
  shard directly from Shards or Manage. (#4890)
- **Browse community shards and add custom catalogs on the Manage page.** Administrators can search and filter
  community shards, check panel compatibility, add custom HTTPS shard catalogs, and install through the existing review
  screen and on-panel confirmation code. (#4874)
- **Manage API diagnostics include structured Vitro view and browser-island state.** Local API and MCP clients can
  inspect which views render natively, which cards use browser islands, and why any view falls back to Home Assistant's
  frontend. (#4892)
- **Manage API reports each panel's build Git commit and screen dimensions.** Local tools and MCP clients can match the
  panel's exact Vitro engine version and viewport size without ADB. (#4898)
- **Vitro's Electricity page now shows solar, export, batteries and individual devices.** On Home Assistant 2026.12,
  tap Today's energy on Home to see these alongside grid import when Electricity is your only visible tab. (#4783)
- **The Horizon Card is drawn by Vitro.** The sun and moon card from HACS opens and scrolls faster with its default
  options; with custom options it's still shown as a web card. (#4831)
- **Vitro draws humidifier and water heater More Info dialogs natively and fixes dial glow and edit safety across
  climate dialogs and thermostat cards.** Humidifiers and water heaters now open directly in Vitro's native sheet;
  choosing Off drops waiting steps instead of sending them after Off while other menu picks send waiting steps first,
  drags stop when an entity disappears or becomes unavailable, arrow keys step without rounding to the grid, climate
  and water heater dialogs without temperature limits hand off to Home Assistant, and dial glows fade in a smooth
  dithered circle without a square cut. (#4839)
- **Vitro draws more Bubble Card styles natively.** Supported slider fills, sub-button borders and pop-up colors now
  appear directly on the dashboard. (#4980)
- **Vitro draws standalone Bubble Card sub-buttons directly on the dashboard.** Supported rows of buttons and select
  menus now load without a separate web view. (#4989)
- **Vitro draws Bubble buttons whose background controls another entity natively.** You can tap, hold or double tap the
  background to control a second device while the icon and slider keep working with the displayed device. (#5049)
- **More of Glassworks speaks your language.** Manage, panel settings, Assist, Vitro and Kiln now show more prompts and
  warnings in all eight supported translations. (#5128)
- **Vitro shows Summary and Now on Home Assistant’s Energy panel.** With a compatible electricity setup on Home
  Assistant 2026.12, you can check live power and return to the date you picked on Summary or Electricity. (#5137)
- **Vitro draws the Gas and Water tabs on Home Assistant’s Energy panel.** On Home Assistant 2026.12, you can see
  consumption and live flow rates even if you don’t track grid imports. (#5170)
- **A guide to restoring Rockchip panels by hand.** If Kiln can't run on your computer, the restore guide link now
  opens step-by-step instructions for your Shelly, NSPanel Pro or Dahua panel. (#5184)
- **Vitro draws always-visible Bubble Card sub-button sliders and stacked select menus.** You can adjust supported
  devices or pick an option directly in the dashboard. (#5024)
- **Kiln can install a new device's first beta.** Until a device has a finished release, Kiln offers its newest beta
  and tells you so. (#5178)
- **Vitro opens Bubble Card alarm menus on the dashboard.** You can choose an alarm mode and enter a numeric code
  without opening a web card. (#5216)
- **Gather can check a device without a live session.** Owners can run selected checks, review a private report, and
  try a specific Kiln preview before a fix ships. (#5204)
- **Kiln shows small dashboard previews during setup.** You can recognize dashboards by their opening layout and choose
  one immediately, even while previews load. (#5219)
- **Vitro lets you zoom in on energy, power, water and gas flows.** Double-tap or pinch a diagram, drag to follow a
  connection, then tap Reset zoom to see the whole flow again. (#5234)

### Changed

- **Relays fill the screen when Home Assistant is unreachable.** Panels with their own relays show one large card each,
  with no tab to pull out first, and each relay can be named on the panel or from Home Assistant. (#3607)
- **Sections can span more than 4 columns.** Wide sections with `column_span` above 4 now fill the available columns up
  to `max_columns` instead of falling back or clamping to 4. (#3634)
- **More Info controls work like Home Assistant's.** RGBW and RGBWW lights get color brightness and white sliders, the
  color temperature follows your finger, sliders show their value as you drag, and a vacuum that refuses to start
  cleaning says why. (#3719)
- **Holding a row or card does what tapping it does, as in Home Assistant.** Holding an entities row, or a picture,
  gauge, weather, entity or sensor card, used to open More Info. It now does the same as a tap, unless you set its own
  `hold_action`. (#3713)
- **Dials on thermostat, humidifier and light cards turn only by their thumb in Vitro.** Hold the thumb for a moment,
  then drag. Touching the ring anywhere else no longer changes anything, so scrolling past a dial is safe. In More Info
  you can still tap anywhere on the ring. (#3763)
- **Holding a thermostat or humidifier card no longer does anything in Vitro, as in Home Assistant.** The ⋮ button
  still opens More Info. (#3763)
- **More dashboards stay fast when they hold old or unused options.** Options Home Assistant ignores, such as a
  leftover `style:` or an old `title:`, no longer send a view to the slower web view. (#3776)
- **Long logbooks scroll more smoothly.** A row that comes into view takes less work, in the logbook card and the
  Activity panel. (#3884)
- **Holding a modern-circular-gauge card opens nothing in Vitro unless you set a `hold_action`, as in the original
  card.** A tap still opens More Info. (#3888)
- **Panels do less work while sensors report.** Sensor values that arrive close together are drawn together, at most a
  quarter of a second later. Lights, locks, alarms and everything else that switches still show at once. (#3887)
- **mini-media-player follows your theme's `--mini-media-player-…` variables.** A theme's scale, name weight, progress
  bar height and opacity now show, and the track's times move in with the theme's rounded corners. Cards that were
  drawn natively before can look different if your theme sets these. (#3927)
- **The panel's settings show what's only on the Manage page, and Log is a real log.** Options like Network ADB are
  listed grayed out, with a QR code to open the Manage page. The radio, voice and dashboard settings have clearer
  names, and the radio page warns when an old root helper leaves the radio without a firewall. (#3920)
- **A theme's card-mod style needs `card-mod-theme`, as in card-mod.** A theme with `card-mod-card` but no
  `card-mod-theme` line loses that styling in Vitro. Add `card-mod-theme: <the theme's name>` to the theme to bring it
  back. (#3909)
- **The photo screensaver uses less power with Vitro.** The dashboard behind it no longer keeps drawing while nobody
  can see it, which matters most in homes with many sensors. (#3956)
- **A card with a "not" condition on an entity that no longer exists is hidden, as in Home Assistant.** It used to
  show. If a card disappears, check its visibility conditions for a removed or renamed entity, and use the new name or
  remove the condition. With Home Assistant 2026.10 and 2026.11 this can also hide a card with an "or" condition where
  something else holds. (#3995)
- **A state in a visibility condition needs quotes in YAML, as in Home Assistant.** Write `state: "5"` or `state:
  "on"`, not `state: 5` or `state: on`. A card with a number or true/false there used to show, and is hidden now, also
  inside "or" and "not" conditions. (#3995)
- **More Mushroom cards with card_mod styles are drawn by Vitro.** Styles on the title card's texts now show, and a
  template card with styles for an older Mushroom no longer opens in the web view. (#4062)
- **Vitro uses less memory on panels left alone.** Views nobody has opened for a while give their memory back, and open
  again where you left them. (#4076)
- **Forecast tile bars and hourly temperature lines mirror in right-to-left languages.** In Hebrew and other
  right-to-left languages, forecast bars now stand over their own day or hour (Home Assistant draws them over the wrong
  one). (#4100)
- **Notifications follow the theme.** Cards, the list and the critical alert use the theme you pick on the Appearance
  page, light or dark. They were always dark before. (#3969)
- **Running timers stay on screen over the screensaver.** They used to keep it from starting. A timer that finishes
  still brings the dashboard back. (#3969)
- **Tapping a logbook entry shows what led to it, without leaving the dashboard.** The details open right away in
  Vitro: what changed, when, and the steps that caused it, such as a motion sensor and the automation it set off.
  (#4138)
- **Opening a door from More Info needs a tap you meant.** A fast double tap on "Open door" no longer opens it, and
  "Done" shows only once the lock was told to open. (#4133)
- **Cards hidden by their conditions no longer load data.** A dashboard with many hidden cards opens with fewer
  requests and puts less load on Home Assistant. (#4142)
- **The logbook shows which integration changed something, by its picture.** You see it in the logbook, in an entry's
  details and in More Info, which now stays in Vitro for these entries. (#4163)
- **The Panel night mode blueprint can switch the screensaver's night mode.** Its idle timeout is now optional, for a
  bedside clock that stays on all night. Import the blueprint again to get both. (#4188)
- **Fewer dashboards open in Home Assistant's own page.** Options that Home Assistant itself ignores no longer send a
  view there, and tiles of cameras are drawn natively. (#4225)
- **Mushroom climate cards that fill their slot, and chips with an icon color, are drawn natively.**
  `custom:mushroom-climate-card` with `fill_container: true` and `custom:mushroom-chips-card` entity chips with
  `icon_color` (or template chips with an unused `badge` key) no longer spin up a browser card. (#4228)
- **A card in a panel view fills the whole view, as in Home Assistant.** The view's background no longer shows under a
  short card, and weather, thermostats and tiles sit where Home Assistant puts them. (#4182)
- **A pressed card shows its own color.** Tiles, buttons, button-card, Mushroom's template card and badges light up in
  the card's color, as in Home Assistant, instead of the same grey. (#4241)
- **Auto-entities cards that filter by integration are drawn natively.** A filter with `integration: esphome`, or a
  plain word as its `sort`, no longer opens the whole view in Home Assistant's own page. (#4279)
- **Vitro draws more mini-media-player and Mushroom template cards natively.** Cards with a primitive `idle_view` value
  or an `ha-card { font-weight }` card-mod rule on a featureless template card no longer fall back to the browser.
  (#4298)
- **Conditions and sizes that depend on the screen's height now use the dashboard's own height.** They also follow a
  split screen, and columns do too, as on Home Assistant's page. (#4201)
- **A cast row no longer opens the whole view in Home Assistant's own page.** Vitro shows the row itself, with Home
  Assistant's note that a panel can't cast. (#4324)
- **Zoom now sizes Vitro too.** The Zoom setting makes a native dashboard larger or smaller, as it does Home
  Assistant's own page. If you had set it, your dashboard changes size with this update; clear it to go back to the
  automatic size. (#4348)
- **Dashboards with many dimmers scroll more smoothly on slower panels with Android 8.1 or older.** Sliders, bars and
  small graphs take far less of the graphics chip's time there, and their round corners are smoother. (#4334)
- **Charts follow two fingers more smoothly.** Zooming a history, statistics, energy or power chart is quicker on a
  slower panel, most of all with a week of data. (#4366)
- **A screensaver's settings lead to the Screen page.** The page of a screensaver such as Photos now starts with a
  Screensaver row. It says whether that screensaver is in use, and opens the Screen settings, where you choose it and
  when it starts. (#4377)
- **Finding Home Assistant no longer restarts the app.** A new address opens in place, in setup and when Home Assistant
  moves. With Vitro on, the app still restarts for it. (#4411)
- **Manage uses the same typeface as the panel.** The Manage page and the pages behind the panel's QR codes are now in
  Inter on every computer and phone. (#4457)
- **Offline Wi-Fi setup stays behind the settings PIN.** On touch panels with a settings PIN, losing Wi-Fi no longer
  opens the setup screen, setup hotspot, or Bluetooth setup on its own; open **Settings → Network → Set up Wi-Fi**
  after entering the PIN to recover Wi-Fi without a network. (#4440)
- **Group speakers right from Vitro.** The speakers button in More Info and on the media card opens the "Media players"
  dialog at once, instead of Home Assistant's own page. (#4454)
- **Offline mode has a new look.** While Home Assistant is out of reach, each of the panel's relays is a lamp you tap,
  in your theme's colors. Panels without relays show the time after a minute, and the dashboard comes back by itself.
  (#4452)
- **The Manage page has a new look.** Its Overview shows at a glance whether everything works, puts what needs fixing
  first, and has a switch for every pane. (#4533)
- **Vitro searches large entity lists faster.** Picker results update sooner as you type, including when you search for
  several words. (#4549)
- **Vitro does less work when Home Assistant reconnects.** Panels with large theme collections use less memory while
  refreshing the warm dashboard cache. (#4552)
- **Vitro reuses area membership across card updates.** Dashboards with several area cards spend less time finding
  entities when they refresh. (#4557)
- **Vitro draws more layout-card grid views itself.** A gap from the theme, a margin or gap of 0, and areas that only
  another screen width leaves out no longer open the whole view in Home Assistant's page. A `theme:` on a stack or a
  layout-card is ignored, as in Home Assistant. (#4535)
- **The panel's settings open on a new Overview.** It shows at a glance whether everything works, puts what needs
  fixing first, and has a switch for every pane. (#4542)
- **Vitro draws more views with filtered badges, single-card filters and calendars.** These views stay in Vitro, and
  scrolling badge rows fade at the edge where more badges are available. (#4587)
- **The panel's settings pages have a new look.** Brightness and volume are large numbers over a light that rises with
  them, each pane's page is lit while the pane is on, and settings stand two side by side on wide screens. (#4579)
- **Kiln describes the Aqara S1 Plus by its hardware.** The device picker and website now list the 6.9-inch
  touchscreen, Zigbee/Thread radio, and wall base relays. (#4626)
- **The Appearance and Network pages have a new look.** Each theme is a lamp in its own colors, light or dark is one
  tap away, and the Network page says how strong the Wi-Fi is. (#4614)
- **The settings PIN page and the settings' dialogs have a new look.** A lamp climbs as you type the PIN, and choices
  are a list you confirm with Save. (#4633)
- **Appearance and All panels on the Manage page have a new look.** Each theme is a lamp in its own colors, and All
  panels says at a glance which panel needs a look, also when one has lost Home Assistant. (#4645)
- **The settings PIN page has more room on square screens.** Only the title and the dots stand over the keys while you
  type, and how to get back in shows when you have to wait. A screen reader also hears the option you mark in a
  settings dialog right away. (#4646)
- **The settings pages on the Manage page have a new look.** Each pane has a lamp that shows how it's doing, and you
  set brightness and volume with − and +, or on a computer with a click on the light. (#4677)
- **Setting up a panel has a new look.** A stack of plates grows with every step and becomes your dashboard at the end.
  Panels that are already set up don't change. (#4254)
- **Set up a panel from its welcome screen to the dashboard.** Pick Wi-Fi, sign in with your phone and choose what the
  panel does. The panel finds Home Assistant and guides you through each step. (#4484)
- **The rest of the Manage page has the new look.** Choices open as a clear list with Save, the Log marks warnings and
  errors with a dot and a word, and Remote, Security, Backup and Shards match the other pages. (#4688)
- **Kiln keeps Connect shorter and shows step-by-step Windows Zadig and Android "No command" help when Connect fails.**
  The Windows/Linux driver banner moves off Connect onto the error screen, links Setup guide to per-panel driver and
  troubleshooting docs, and surfaces detailed recovery and Zadig instructions only if the panel isn't found or won't
  open. (#4704)
- **The six glass pieces circling the stack take less work to draw.** Android 8 panels avoid uploading new masks for
  them while you choose tiles in setup. (#4771)
- **Setup takes less work to draw on older panels.** The glass stack can change size and the rings can spread without
  uploading new outlines on every frame. (#4782)
- **Settings builds on first opening instead of at launch.** Panels no longer construct the hidden settings view
  hierarchy during startup before someone opens the menu. (#4806)
- **Smaller app downloads.** Removed 1.23 MB of unused Bouncy Castle cipher tables from every Android app and the
  Google Play bundle. (#4819)
- **Smaller app downloads.** Saved about 218 kB with lossless WebP shard artwork, legacy-only launcher icons, resource
  shrinking on Google Play, and stripped build metadata. (#4836)
- **Page background photos are sharp.** View and theme background images now decode at the screen size in full color
  instead of stretching a smaller copy. (#4828)
- **Home Assistant admins no longer need a 6-digit panel code on Manage.** Sensitive Manage actions now re-verify
  administrator status directly with Home Assistant instead of asking for an on-panel code, and All panels adds reboot
  and frame update actions. (#4877)
- **Shelly Wall Display X2i is now stable (frame 1.0.0).** The X2i graduates from alpha after end-to-end hardware
  verification of cold-boot resistor recovery, Kiln install, 4-orientation boot splashes, auto-rotate persistence, and
  Undo. (#4863)
- **Kiln and setup speak in plain, friendlier wording across all nine languages.** Every screen in Kiln, the LAN setup
  page, the frame guides, and panel onboarding now uses everyday phrasing, while keeping all safety and backup facts
  exact, and the Set up step shows "Look up at your panel" while the panel displays its welcome screen. (#4885)
- **Overlays over your dashboard match your Home Assistant theme by default.** Unless you pick another theme in
  Appearance, timers, notifications, Assist, video, music, shard cards, and on-panel notes follow your dashboard's
  colors while Glassworks' own setup, settings, offline, and Manage screens keep Glassworks' look. (#4912)
- **Assist and finished timers have a new full-screen look in your home's colors.** Assist and finished timers fade in
  over your dashboard with a soft light along the bottom edge (or a thin colored line on light themes), running timers
  stay quiet cards without amber or edge glow in the last ten seconds, and the Orb / Edge glow setting for Assist is
  gone. (#4921)
- **Critical alerts put the message front and center.** Large text and a small pulsing rose dot appear above a light
  that matches your home. Long alerts scroll so you can read the whole message. (#4945)
- **Vitro requests the open view's states first.** On dashboards with several views, Vitro asks Home Assistant for the
  other views once the first one finishes drawing. (#4951)
- **Intercom calls fill the screen in your home's colors.** The caller's name and green Answer button are easier to
  see, and wide panels show video beside the call controls. (#4944)
- **Dialog shadows are cached and More Info exit animations use a hardware layer.** Opening, moving, and closing
  dialogs no longer re-blur their shadow on every frame. (#4919)
- **Music controls take up less of the dashboard.** A small pill shows each track, then leaves a handle you can tap for
  controls. For Music Assistant and AirPlay, you can also swipe the handle away. (#4955)
- **Pages with several cameras show live video sooner.** Vitro asks Android for its list of video decoders once instead
  of for every camera. (#4972)
- **Vitro displays sharper card pictures and media covers.** Picture headers and footers, Markdown images, plant
  banners and large media covers use full color at the size shown when memory allows. (#4878)
- **Notifications take up less of your dashboard.** One card appears at the top right, the list opens without dimming
  your home, and live activities expand below their badges. (#4956)
- **Shard cards leave more of the dashboard in view.** Guest Wi-Fi, greetings and other messages appear at the top
  right and move out of the way of notifications. (#4981)
- **Short messages and the Assist question follow your home’s colors.** Messages sit above music and timers, and Assist
  opens in a centered card with Start listening highlighted. (#4982)
- **Panel codes, Identify, remote access and the loading bar follow your dashboard colors.** Long names wrap so you can
  still see Stop, and the dashboard stays visible around the sign-in code. (#5010)
- **Vitro does less work when opening and scrolling long dashboards.** Nearby cards stay ready for a swipe while cards
  far below the screen wait to be drawn. (#5023)
- **Vitro skips unnecessary shadow checks on dashboards.** Cards without shadows take less work to draw, including when
  a live style turns a shadow off. (#5022)
- **Thread join, Bluetooth Wi-Fi setup and licenses match the rest of Glassworks.** If the administrator sign-in
  couldn’t be removed, the warning stays until you close it on a touchscreen or for 30 seconds on a panel without
  touch. (#5036)
- **Vitro details also lists dashboard subviews.** Before opening a subview, you can see whether Vitro draws it
  natively, uses browser views or hands it to Home Assistant’s frontend. (#5275)
- **Setup tells you why it can't reach Home Assistant.** If an address you type doesn't work, you now see whether the
  name wasn't found, nothing answered, or there's a problem with the certificate, and what to try next. (#5238)
- **Setup finishes sooner with animations turned off.** When setup ends with a restart, it now comes after about half a
  second instead of two. With TalkBack on, the wait stays the same. (#5306)

### Fixed

- **Tapping a text or time field in Vitro no longer sends its old value back.** If Home Assistant changed the value
  while the field was open, leaving it without typing overwrote the change. A number, text or time you had just typed
  could also be lost, and is now sent. (#3497)
- **Vitro no longer sends a half-typed number.** Leaving the page while typing in a number row used to send what was
  there. (#3563)
- **Pages that reload themselves while opening stay covered until they're ready.** Dashboards made mostly of invisible
  helper cards also open without a 5 second wait. (#3575)
- **A custom card's Assist action opens Assist.** In Vitro, a tap, hold or double tap set to `assist` did nothing on
  custom cards that run as web cards. (#3575)
- **Vitro's sliders and text fields handle more edge cases like Home Assistant.** Arrow keys step evenly from any
  value, a value you're choosing survives a change of limits, and text that breaks a field's pattern stays marked in
  red. (#3588)
- **Cards on narrow screens keep their side margins in Vitro.** In masonry and sidebar views on screens up to 500 px
  wide, cards were 8 px too wide. (#3588)
- **Vitro's tile feature icons and units sit where Home Assistant puts them.** This includes units in right-to-left
  languages, and number sliders now read their value to TalkBack. (#3497)
- **Entities rows line up with Home Assistant in narrow cards.** A long name next to a time field shows its "…" again,
  and a media player's buttons are no longer a few pixels off. (#3563)
- **Pictures in Vitro's entities rows look as they do in Home Assistant.** Album covers have the right corners, wide
  pictures show their left side, and update icons use their dark version on a dark theme. (#3563)
- **An icon name that doesn't exist no longer shows a house.** Vitro leaves the space empty, as Home Assistant does.
  (#3599)
- **Two rare Vitro cases with graphs and sliders.** Hourly mini-graph-card graphs end at the right time on the night
  the clocks go back, and sliders with a huge number of steps move one step at a time. (#3609)
- **Bubble Card pop-ups slide in right after the tap.** On wall panels a pop-up took about half a second to start
  moving, and longer the first time. Now it takes about a third of that. (#3613)
- **Entity-filter cards keep row masks with card-mod margins and handle unsafe regexes safely.** Entity-filter cards
  wrapped in card-mod margins hide non-matching rows in place, nested auto-entities subscribe to all entities,
  repeated-alternation regexes hand off to Home Assistant, and picture cards retry failed media loads. (#3611)
- **Long Bubble Card names and states scroll only when they don't fit.** A text that just fits its card no longer
  scrolls. (#3622)
- **Vitro to-do editor now sends only changed fields and respects list due-date capabilities.** Renaming or editing an
  item no longer overwrites concurrent changes made elsewhere, and saving or clearing due dates works on lists that
  only support date-and-time dues. (#3624)
- **Vitro to-do "Clear completed" now removes only the confirmed items.** Clearing completed items deletes the exact
  items counted in the confirmation dialog rather than any item checked off while the dialog was open. (#3624)
- **Upright `bar-card` bars at the default height keep their values inside the bar.** Value labels no longer spill
  below a 40 px `direction: up` bar. (#3624)
- **Weather icons with animations off show all their parts in Vitro.** Hail no longer misses a stone. (#3626)
- **The buttons of Android's dialogs can be read on the Aqara S1 Plus.** "Allow" and "Deny" were white on white,
  because Aqara's firmware makes Android's accent color white. (#3617)
- **Computers you approve for ADB in Manage stay approved.** On panels set up before 1.1.5, Android's key folder could
  have the wrong permissions, so an approval could be lost after a restart. The fix comes with the next S1 frame
  update, not with the app. (#2336)
- **Frontend links and `?edit=1` sessions no longer drop edits or misroute Assist.** Links whose More Info stays on
  HA's frontend open cleanly, Assist waits for script More Info routing, and `?edit=1` stays on HA's page when no
  helper is connected. (#3634)
- **A tile's toggle control no longer locks or unlocks a door, or opens a cover or valve.** Home Assistant draws
  nothing there for those devices. Use the tile's lock commands or cover controls instead. (#3679)
- **A visibility condition without an entity uses its card's or badge's own.** The card used to stay hidden for good.
  (#3679)
- **A single visibility condition works without being in a list.** The card used to show whatever the condition said.
  (#3679)
- **Scrolling the page from a slider no longer changes the device.** Sliders on tiles and Mushroom cards now let the
  page scroll, and button-card respects a blank tap action and the card's confirmation. Fan sliders move in the fan's
  own speeds, with TalkBack and the arrow keys too. (#3688)
- **The Mushroom climate card shows °F in homes that use it.** It said °C before, and − and + now move by one degree
  there unless the thermostat sets its own step. (#3683)
- **TalkBack names Bubble sub-buttons that only have an icon.** One without a name or an entity is now called what a
  tap on it does. (#3671)
- **A Bubble separator's line ends where it does in Home Assistant.** With sub-buttons along the bottom it was 8 px too
  long. (#3671)
- **Picture cards show the picture Home Assistant shows.** They use the right camera, show an image entity's own
  picture, and no longer skip blur and shadow filters. (#3713)
- **Blank "show" options hide things on glance and button cards.** An empty `show_name`, `show_state` or `show_icon`
  now hides that part, as in Home Assistant. (#3713)
- **button-card shows its own names and states.** Durations read as a clock, updates show their version, money follows
  your format, number names and name-picker names work, and a blank `show_icon` hides the icon. (#3725)
- **The logbook card and the Activity panel read as Home Assistant's do.** Runs say "Triggered" or "Ran", messages show
  an entity's name, and the dots have Home Assistant's colors. The card shows a spinner while it loads and says when
  loading failed. It lets go of old rows, stays put while you scroll, and keeps up to 2,000 rows with "Show more" for
  the rest. (#3775)
- **Long words in titles stay whole on right-to-left dashboards.** They used to break in the middle. (#3734)
- **Titles over stacks and grids follow the theme's alignment.** A theme that centers them, or puts them at the end,
  now works. (#3734)
- **Cards under a grid or a row of buttons line up with Home Assistant's.** They could sit up to 2 pixels off. (#3734)
- **Markdown text in narrow cards no longer wraps a word early.** A line that just fits stays on one line. (#3734)
- **Picture elements follow their screen condition when the screen turns.** They used to keep their first answer until
  something else changed. (#3734)
- **Entities with an unknown or assumed state have separate off and on buttons in entities cards.** One tap on a switch
  could send the wrong command, or open a valve. (#3767)
- **Toggling a device whose state is unknown turns it off, as in Home Assistant.** It used to turn it on. (#3767)
- **A second tap on a valve's switch closes it again.** Both taps used to open it. (#3767)
- **The switch at the top of an entities card works for valves.** It also no longer sends commands to devices that are
  already on or off. (#3767)
- **Cards inside a conditional card that should be hidden no longer show.** A card in a conditional now follows its own
  visibility too, not only the conditional's conditions. (#3818)
- **Quick − and + presses on a dial are one command in Vitro.** Your thermostat gets the final target a second after
  the last press, not every step on the way, and a target such as 20.5 keeps its decimals. (#3763)
- **− and + on the Mushroom climate card wait and round as in Mushroom.** Quick presses become one command two seconds
  after the last one, and a target such as 20.3 goes up by exactly one step. (#3763)
- **A thermostat's low and high target stay readable on a card two rows high in Vitro.** Both numbers are whole and
  inside the small dial, where the ring used to run through them. (#3763)
- **A blank `tap_action` no longer switches a light.** A light card, button or picture card icon with an empty
  `tap_action:` now opens More Info. (#3776)
- **A Bubble card with an empty name keeps its state line in the middle.** The empty line no longer takes up room, and
  a sub-button whose text wraps sits where it does in Home Assistant. (#3876)
- **layout-card and card_mod styles follow their own rules.** layout-card shows and hides cards by `view_layout.show`,
  also when you turn the screen, and `card_mod` templates can read `config`, `user`, `hash` and `panel`. A `card_mod`
  template that used `entity` needs `config.entity` now, as in card-mod. A closed Mushroom cover keeps its controls.
  (#3877)
- **Vitro writes money as Home Assistant does, and core cards take the same taps and codes.** Prices read "$12.50" in
  your language's format, the alarm panel accepts long codes and skips the keypad when Home Assistant has a default
  code, and taps on a floorplan go to the nearest element. (#3721)
- **Swiping a lock's switch now always moves in the direction you swipe.** Swiping up on a locked door no longer
  unlocks it, swiping down in the bottom sheet unlocks instead of dragging the sheet, and slow, diagonal, or sideways
  drags do nothing. (#3851)
- **A tile's toggle switch now supports directional swipes, full-width taps, and explicit Off/On buttons for assumed or
  unknown states.** Tapping anywhere on the switch toggles it, swiping right turns it on (left in right-to-left
  languages), and scrolling the page over it no longer triggers a toggle. (#3851)
- **Picture cards fill their space in grids, stacks and sections.** A picture card next to a taller card, or in a
  section with a set number of rows, is now as tall as in Home Assistant. (#3907)
- **Energy flows turn with the window in Vitro.** After you rotate a tablet or split the screen, a flow with the
  automatic layout runs in the right direction. (#3888)
- **modern-circular-gauge shows no icon on a counter, a timer, or a number or button helper in Vitro unless you set
  one, as in the original card.** Set it on the card or on the entity. (#3888)
- **A Bubble card two or more rows tall takes that room in a section, and a pop-up stands beside the sidebar.** Cards
  next to a Bubble card with its own `rows` can move, to where Home Assistant puts them; `rows` in the grid options
  wins over the card's own. With the sidebar docked, a pop-up is centered over the dashboard, not over the whole
  screen. (#3911)
- **Bubble Card's pop-ups close only when you mean it.** A swipe that starts sideways, or a drag beside the pop-up, no
  longer closes it. Its close button keeps its size whatever the header's height. (#3911)
- **A Bubble slider goes back when Home Assistant refuses a change.** It also goes back after 5 seconds without news. A
  climate that is off is turned on first and then gets its temperature. (#3911)
- **Bubble cards follow more of what you set.** A theme's border and shadow, options left blank, a sub-button's
  visibility rules, characters such as `&amp;` in a name, and cards with sub-buttons along the bottom now look and act
  as in Home Assistant. (#3911)
- **mini-media-player's progress bar no longer grows while you drag it, and "Unavailable" uses Home Assistant's word in
  more languages.** (#3927)
- **A horizontal Mushroom climate card has its controls at the right size.** The buttons and the target temperature are
  36 px high, and the target no longer fills half the card. (#3927)
- **slider-entity-row's toggle works as in Home Assistant.** With `toggle: true`, an entity whose state is assumed or
  unknown gets an off and an on button, and the switch of a climate or a water heater moves as soon as you tap it.
  (#3929)
- **Text on Mushroom cards follows the slider while you drag.** Mushroom cards also take your theme's colors, template
  cards have the right spacing and text, button-card animations stop when they should, and a gap-card no longer opens a
  web page. (#3909)
- **Morning times on a 24-hour clock have their zero.** In German, French, British English and about 40 other
  languages, every time before 10:00 that Vitro shows on a 24-hour clock, in charts, forecasts, calendars and cards,
  now reads 09:07, as Home Assistant's web view shows it on the panel, not 9:07. (#3718)
- **Nest doorbells and cameras play on Vitro dashboards.** Vitro now asks for a camera's sound before its video, as
  Home Assistant does, because Google refuses the connection without it. Dashboard cameras stay silent. (#3953)
- **Charts mark the same times as Home Assistant's.** A history graph over more than two days names each day once
  instead of up to four times, a four-hour graph no longer switches to half-hour marks, and the hours are right on the
  day the clocks change. (#3937)
- **The screen no longer wakes too bright.** A dimmed panel could light up at Android's own brightness and stay there,
  and very low brightness settings could make some screens brighter instead of darker. (#3952)
- **Vitro shows the current state right away when the screen comes back on.** Lights and other values that changed
  meanwhile no longer fade from their old color, and an Aqara S1 no longer has to rebuild its picture on some wakes.
  (#3961)
- **A fast double tap no longer confirms an action by accident.** When a card asks before it acts, the second tap of a
  double tap can't press OK or Submit as the dialog opens. (#3962)
- **A tap on a disabled tile feature no longer triggers the tile.** Disabled controls and gaps in tile and area feature
  rows absorb touches, sliding inside cover/valve/favorite buttons or changing state mid-press no longer sends
  unintended commands, and disabled lock rows no longer fall through to the row. (#3959)
- **To-do lists, charts, Markdown, area cards and gauges match Home Assistant's in more cases.** Lists show items
  without a status, delete buttons, live due times and formatted descriptions. Chart lines are named in your language,
  `***bold italic***` text shows without stray asterisks, rows with the old `format` option stay native, and a card for
  a deleted area says "Area not found" instead of showing an id. (#3835)
- **Views and the History panel follow Home Assistant in four more places.** A panel view with more than one card says
  so, a subview without a title no longer makes one up, external statistics no longer hide the other entities' history,
  and a chart without numbers has no made-up scale. (#3966)
- **History lines look as they do in Home Assistant when their steps are very small.** In a graph over many days, the
  line runs from value to value instead of in tiny steps. (#3966)
- **swipe-card feels as it does in Home Assistant.** A short, quick swipe turns the page, the next card slides in from
  the right side, a tap no longer stops autoplay, and the last card shows whole when you show part of a card.
  auto-entities counts its matches as the original does, and bar-card bars that go up fill the card. (#4009)
- **Statistics graphs over part of a day start at the right time.** `days_to_show` no longer drops part of an hour.
  (#4030)
- **Statistics graphs draw a meter's change and sum as Home Assistant does.** Next to its state, those lines are half
  see-through, and they're hidden when the legend is. (#4030)
- **An open menu no longer stays on the screen when its dashboard goes away.** It closes when another view opens, the
  screen turns off or the screensaver starts. (#3978)
- **Scrolling text on Bubble cards repeats at the right distance.** The gap between the end of a long name and its
  repeat was about 6 px wider than in Home Assistant. (#3978)
- **Courier looks as it does in Home Assistant.** Cards that ask for Courier or Courier New draw in Roboto, because
  Android has neither. (#4047)
- **Letters like "g" and "y" are no longer cut off at the bottom.** This was visible in some buttons, on the clock
  weather card and in the weather forecast. (#4042)
- **Cover art on mini-media-player has smooth corners.** They looked slightly jagged. (#4032)
- **The area card and headings follow your dashboard's font scale.** If your theme makes text larger or smaller, their
  text and row heights now change with it, as in Home Assistant. (#4026)
- **Sizes in `rem` in Markdown cards match Home Assistant.** They were drawn about 14% too large. (#4026)
- **Screen conditions work for several sizes and for the orientation.** Cards with such a condition never showed.
  (#3995)
- **Time conditions follow the time zone in your Home Assistant profile.** They used the panel's own. (#3995)
- **A number tile's plus and minus buttons step as Home Assistant's do.** They also stop at the limits, and work while
  the value is unknown. (#3995)
- **Fans that only have speeds show a speed slider in entities cards.** They had a switch that did nothing. (#3995)
- **Long states beside a slider wrap in entities cards.** They used to squeeze the entity's name away. A state that
  fits, such as "Unavailable", still shows whole. A slider without a value can now be set to its lowest. (#3995)
- **Heading badges show names picked from the entity, device or area.** They showed the raw setting. (#3995)
- **The energy period you picked last stays, in Vitro or in Home Assistant's own page.** Vitro's used to win even when
  it was older. (#3995)
- **The numbers on thermostats and humidifiers are centered as in Home Assistant.** They could sit up to a pixel to the
  side. (#4053)
- **Buttons in very narrow Mushroom cards keep their icons.** In a horizontal card about 150 px wide, the icons were
  cut to thin lines. (#4053)
- **The energy dashboard's power chart no longer makes a panel stall.** With a week or more selected, opening it or
  tapping its legend held up touches for up to a third of a second. (#4064)
- **The History panel shows its history sooner.** The charts no longer wait for the long-term statistics, and a lost
  connection no longer makes a statistic read "Entity not found". (#4036)
- **card_mod styles can use Home Assistant's own variables.** A line like `--ha-heading-card-title-font-size:
  var(--ha-font-size-xl)` now works on native cards. (#4067)
- **Dates, numbers and durations are written as on Home Assistant's page in 26 languages where some weren't.** For
  example "a las" in Spanish dates, "1234,5" in Italian and "2h, 30 Min." in German. (#4051)
- **Pasted line breaks no longer end up in one-line texts.** This goes for text entities, to-do items and codes for
  alarms and locks. (#4074)
- **Entity filters show rows that have a type.** A row such as `type: simple-entity` in an `entity-filter` card appears
  when its entity passes the filter. (#4075)
- **Media-player source and sound-mode tile dropdowns match Home Assistant's two-line spacing.** The small label and
  selected value now use Home Assistant's `1.4` line-height and center cleanly inside the tile feature row. (#4073)
- **Text sits where Home Assistant puts it on more cards.** Mushroom cards, the weather card, dropdowns, picture cards
  and some More Info pages had text a pixel or two too high or too low. (#4077)
- **Bubble cards leave out a background your theme writes as a gradient, as in Home Assistant.** If your theme has a
  gradient or a picture in `card-background-color` or in one of Bubble's own colors, the circles behind Bubble icons
  and similar parts lose a color they never had in Home Assistant. (#4084)
- **Bubble sliders and sub-buttons on a number follow the theme's icon color.** Without one, a slider takes the theme's
  button accent color. (#4084)
- **Narrow entities cards cut and wrap text as Home Assistant does.** A short name no longer runs under the time next
  to it, and long dates wrap at the same word. (#4090)
- **A history graph's unit no longer sits too close to the lowest number when `max_y_axis` is below the data.** It
  stands where Home Assistant puts it. (#4096)
- **An hourly statistics graph's bars line up with its time labels.** They stood half an hour late when the card has no
  `period`. (#4094)
- **Long Chinese, Japanese, Korean and Thai texts wrap in narrow entities cards.** A date or state without spaces no
  longer runs off the card, and a hyphenated word wraps after its hyphen. (#4112)
- **Controls beside a tile in a stack have the right width.** They were a bit too wide, which cut the tile's name
  short. (#4095)
- **Colors your theme mixes with `color-mix()` look as they do in Home Assistant.** Card backgrounds, borders, dividers
  and text used to get another color. A tile, glance, entities row, button, gauge, bar-card or Mushroom title with such
  a color of its own no longer needs a web view. (#4111)
- **Media player tile dropdown values keep their line height at larger system font scales.** Value text now uses the
  same scale as its line box so larger Android font settings no longer clip the bottom edge. (#4100)
- **Cards show and hide by their conditions as in Home Assistant, also when a condition is unfinished or oddly
  written.** A card can appear that was hidden before, for example with an entity in capitals or a `not` around an
  empty condition. A few cards that used to show now hide, as in Home Assistant: look for a weekday in capitals (`Wed`
  instead of `wed`), a `condition:` with nothing after it, or `entity` next to `entity_id`. **A dashboard that names no
  entity no longer loads the states of the whole home.** (#4127)
- **The header's buttons work right after you finish editing a dashboard.** Until Vitro had read it again, a tap on the
  pencil did nothing. (#4137)
- **Light More Info's color temperature slider and button match Home Assistant.** The color temperature slider now
  marks the current temperature with a full-width white band and centered handle inside the pill, and the color
  temperature mode button uses Home Assistant's amber, white, and light-blue gradient. (#4139)
- **Error and shortcut cards now show Home Assistant's translated titles and default labels.** Error cards,
  missing-entity warnings, and shortcut defaults (Assist and `/config/…` routes) follow the user's language instead of
  staying in English. (#4135)
- **Alert cards show plain states and date cards keep Home Assistant's date pattern with custom time zones.** Alert
  cards no longer append cover percentages or brightness to the state, and date cards with a `time_zone` use Home
  Assistant's locale pattern rather than Android's. (#4135)
- **Entities row On buttons light up for two seconds when pressed in an unknown state.** Pressing On on an unknown or
  assumed-state row now shows immediate active feedback matching Home Assistant, reverting after two seconds if no
  state update arrives. (#4135)
- **card_mod styles can set a card's look through Home Assistant's own variables.** `--ha-card-background`,
  `--ha-card-border-radius`, `--ha-card-border-width`, `--ha-card-border-color` and `--ha-card-box-shadow` now work on
  native cards and on stacks around them. (#4130)
- **A counter has its own icon on tiles.** It was a bookmark. (#4133)
- **Tile buttons that don't fit are whole again.** On a narrow tile, a long row of buttons runs past the tile's edge as
  in Home Assistant, instead of being cut. On a very narrow tile, the buttons beside the name are where Home Assistant
  has them, no longer pushed toward the next card. (#4133)
- **Long states and web addresses wrap in entities cards as in Home Assistant.** Addresses break after a question mark,
  units like "L/100km" stay together, and event texts that barely don't fit go to a second line. (#4147)
- **Hebrew text and grids of pictures line up with Home Assistant again.** The weather card's state and an automation's
  last run no longer sit too high in Hebrew, and cards at the bottom of a grid, or under an alert or shortcut card in a
  stack, no longer end up a pixel or two too low. (#4132)
- **A conditional card with an unfinished condition shows an error card instead of nothing.** Also, a statistics graph
  with an empty period shows its hourly data, and a card whose condition names an entity by its registry ID is no
  longer hidden. (#4146)
- **Tiles with a feature their entity doesn't have are as tall as in Home Assistant.** They were 12 px too short for
  each one. (#4151)
- **A busy month in a narrow calendar card shows the same events as Home Assistant.** An event over several days moves
  up on the days that have room for it, and a full day keeps the dots that fit. Events at the same time are in
  alphabetical order, whatever the language. (#4152)
- **Light and camera details look closer to Home Assistant's.** The color wheel's marker grows above your finger, and a
  two-way camera's buttons fade and zoom smoothly. (#4156)
- **Borders in card_mod follow Home Assistant in more cases.** A border whose color names a variable that doesn't exist
  is no longer drawn, and on Mushroom cards with a wide border on one side, the features and icons sit in the right
  place. (#4171)
- **The screen stays on while you use a dialog or menu.** A touch that wakes a dark panel no longer presses anything in
  one. (#4163)
- **History graphs no longer make a panel stutter every minute.** Vitro now prepares a history graph's lines in the
  background, so scrolling and taps stay smooth while a chart updates. (#4181)
- **You can see the code you type on low screens.** The field in a lock's or alarm's code dialog stays in full view
  above the on-screen keyboard. (#4191)
- **Tiles with a thick border keep their content in place.** A tile, area or shortcut card with a wide border set by
  card_mod no longer draws its icon and text too high. (#4158)
- **Pictures come back after Home Assistant was away.** A person's photo, album art or another card picture that
  couldn't load during a restart or a Wi-Fi drop now appears once the connection is back, without reopening the
  dashboard. (#4193)
- **Cards in very narrow columns stay readable.** Glance, picture-glance, plant and history graph cards no longer
  overlap, cut off or break up their content when they're only a few letters wide. (#4165)
- **Charts in panel views scroll smoothly.** A panel view with a stack of cards and a chart full of values no longer
  stutters while it scrolls. (#4176)
- **Vitro no longer puts cards in the wrong place on layout-card grid views.** Views that use grid areas, or other
  layout-card options Vitro can't read yet, now open in Home Assistant's own page instead of being drawn natively, so
  they can take a little longer to appear. (#4203)
- **The to-do editor keeps what you type in sight.** With a tall on-screen keyboard, its title makes room for the
  field. (#4205)
- **Mushroom cards keep their name and state sizes under `card_mod` `font-size`, and relative `font-size` units use
  Home Assistant's 14 px base.** Setting `ha-card { font-size: ... }` no longer blows up Mushroom card titles and
  states, number/climate steppers inherit it at 14 px bold by default, and `rem`, `em`, and `%` sizes resolve against
  14 px instead of 16 px or being dropped. (#4215)
- **More of a dashboard in a right-to-left language runs from the right.** Alert, statistic, plant, picture and media
  cards, button and link rows, Bubble buttons and several dialogs are laid out as in Home Assistant. (#4207)
- **Vitro's energy cards no longer all wait an hour when Home Assistant refuses one request.** Only the cards that need
  the missing part say "Failed to load data", and Vitro asks for it again after 30 seconds. An energy period picked in
  Home Assistant's page or in Vitro now lasts until you pick another. (#4200)
- **Photos taken with a phone show the right way up.** A photo that a phone stored turned no longer lies on its side or
  upside down in a card. (#4219)
- **Mushroom's template card keeps its round icon when a theme rounds only Mushroom's other cards.**
  `--mush-icon-border-radius` no longer changes it, as in Mushroom itself. (#4180)
- **Activity shows names, not entity ids, for things that aren't on your dashboard.** That goes for the sources in the
  Activity panel and for what set an automation off in More Info. (#4230)
- **Toasts look like Home Assistant's.** The lines of a long message no longer stand too close together, and the shadow
  is as dark. (#4241)
- **A color name in a theme's switch, slider, heading or tile variable is the right shade.** `red` is now the browser's
  red, as in Home Assistant. (#4249)
- **A low picture glance card shows its state line again.** On a card lower than its bar, the state under an icon was
  missing. (#4249)
- **A border on one side is drawn on tiles too.** A colored stripe set with card_mod now shows on Home Assistant's
  tile, alert, shortcut and similar cards. A toggle group stands exactly where Home Assistant has it, and ignores a
  card_mod background as it does there. (#4231)
- **Small texts line up better.** Labels under a tile's forecast, the energy legend and a few others moved by a pixel
  or two, to where Home Assistant has them. (#4244)
- **Scrolling over a card that's shown in a web view no longer counts as a tap on it.** A quick swipe that started on
  such a card could switch a light, open a dialog or start a script. (#4255)
- **A theme that names a color gets the right shade.** `red` is now the browser's red, as in Home Assistant, and names
  like `crimson` work. (#4251)
- **Vitro follows your tablet when it switches between light and dark.** The dashboard used to keep its old look until
  the app started again. (#4223)
- **Error cards fill their space, and Hebrew titles sit where they should.** A card that can't be shown is red from top
  to bottom, as in Home Assistant, and Hebrew titles on tiles and cards like them no longer sit too low. (#4263)
- **Cards in a section keep the smallest and largest size Home Assistant gives them, and the webpage card fills a wide
  section.** A logbook, calendar, statistic, gauge, clock or date card that a dashboard makes too small or too tall
  gets the size it has in Home Assistant, a gauge with a set number of rows has its name at the bottom, and a glance
  card that's too low no longer cuts off its icons. (#4264)
- **Boxes in a Markdown card's SVG are drawn where they belong on Android 11 and older.** A box placed between whole
  numbers in a small drawing was moved or missing on panels such as the Aqara S1 Plus. (#4264)
- **What you type in a card no longer disappears.** When a dashboard was built again while you were typing, for example
  as the theme changed, your text was gone. Now it stays, and so does the keyboard. (#4261)
- **An old confirmation or code entry can't act any more once its dashboard is out of sight.** Dialogs, menus and
  tooltips now close when another view opens, the screensaver starts or the panel sleeps. A date, a color or a to-do
  you're editing on the home view is still there after the panel sleeps. On any other view it closes when **Return to
  dashboard when idle** takes the panel home. (#4055)
- **A view scrolls to the end of its last card.** A card in a web view that's taller than the rows it was given could
  be cut off at the bottom of a dashboard, with no way to scroll to the rest. (#4267)
- **A tap on a long history chart answers right away.** It no longer stops the panel for a moment, and it now shows the
  same time as Home Assistant's chart. (#4222)
- **Calendars keep their own colors in themes with custom graph colors.** Events no longer all take a theme's graph
  color, as in Home Assistant. (#4268)
- **You can reach every row of a low entities card.** Rows that don't fit now scroll inside the card, as in Home
  Assistant. They were cut off before. (#4277)
- **Clock Weather Card keeps its own height in a section.** With a fixed number of rows it was cut off or stretched.
  Now it's as high as its content, as in Home Assistant. (#4283)
- **The History panel no longer stops a panel while a long range loads or updates.** Vitro reads long ranges in the
  background now. (#4275)
- **Stacks styled with card_mod look as they do in Home Assistant.** In a panel view, cards in a vertical stack with a
  set height are no longer cut off. Styles you set for `ha-card` on a stack or grid card no longer show in Vitro, as
  they never did in Home Assistant: write `:host` instead of `ha-card`. (#4292)
- **Web cards show whole when you swipe or scroll to them.** The lower part of a card that had grown off screen could
  stay black, most of all in a swipe-card after the first swipe. (#4296)
- **Vitro draws more `card_mod` styles as Home Assistant does.** A background that uses a variable your theme doesn't
  have is see-through, and a colored ring or glow around a card shows in its color. (#4301)
- **A card's color name means the same as in Home Assistant.** A theme that defines its own color under a name like
  `crimson` no longer changes cards that use that name. (#4300)
- **Muted mini-media-player volume knobs no longer show the track through them, and long energy flow labels wrap where
  Home Assistant wraps them.** The muted slider fades as a single layer and sankey labels match GeckoView's canvas
  character rounding. (#4299)
- **Custom cards in a web view show icons from other icon sets.** An icon such as `phu:playstation-5` stayed empty
  there when its set is one of the dashboard's resources. (#4303)
- **Long titles and chips in a layout-card are no longer cut off when another card comes or goes.** They ran past a
  narrow card's edge as in Home Assistant, but only until then. (#4304)
- **The on-screen keyboard no longer hides what you type on Home Assistant's own pages.** Fields and dialogs there move
  up above it. (#4243)
- **No more house in place of icons from other sets.** An icon such as `phu:playstation-5` set on an entity showed as a
  house on native cards. Until Vitro can draw it, its place stays empty. (#4309)
- **Vitro no longer cuts a name that just fits.** In glance, tile and Mushroom cards a name could end in "…" though
  Home Assistant shows it whole. (#4310)
- **Menus and chart tooltips are solid in themes with see-through cards.** In "glass" themes the dashboard showed
  through them, and their text was hard to read. Calendars in those themes now look as in Home Assistant too. (#4311)
- **Typing keeps the panel awake, and the on-screen keyboard closes when it goes to sleep.** The time until the photos,
  the dark screen and the return to the start page now starts over with each thing you type, as it does with a touch.
  An open keyboard nobody types on doesn't keep the panel awake. When the photos or the black screen come, the keyboard
  closes instead of staying lit over them. (#4312)
- **A slider under your finger no longer changes anything when the photos or the dark screen come.** It goes back to
  its real value, and a hold or a drag on a chart ends too. TalkBack no longer finds the dashboard behind them, and the
  first press on a remote only brings it back. (#4312)
- **Changing Wi-Fi gives safer advice.** An Aqara S1 Plus is no longer sent to Aqara's own WLAN page, which makes the
  panel forget its saved networks. The Network page says when a password may be wrong, and how to allow what's missing.
  (#4314)
- **Cards in a layout-card grid with three or more columns are spaced evenly.** From the third column on, they sat a
  few pixels too far left. (#4201)
- **A light card's ring follows the theme.** The part of the ring over the brightness has the color the theme sets for
  it, as in Home Assistant. (#4321)
- **Mushroom cards keep their own height beside a taller card.** In horizontal stacks and grids, Mushroom cards now
  keep their natural height like Home Assistant unless `fill_container: true` is set, and the remaining seven Mushroom
  cards draw `fill_container: true` natively. (#4247)
- **The audio tab no longer covers what a Vitro dashboard has at the bottom.** While music plays, pinned cards, a
  view's footer and the History page's zoom bar move up over the tab, and a page scrolls a little further so its last
  row stays in reach. (#4317)
- **A panel is back on the right Wi-Fi sooner after a restart, and changing Wi-Fi is easier on small screens.** It
  waits 45 seconds instead of 3 minutes for Home Assistant on the other network. The keyboard no longer hides the
  password and Join. With a settings PIN, the menu locks when the screen turns off. (#4326)
- **A card pinned to the screen is no longer there twice after you turn the panel and turn it back.** Pinned cards that
  show only on some screen sizes now come, go and stay in place as on Home Assistant's page. (#4324)
- **Longer texts in Vitro with "fi" or "fl" in them break their lines where Home Assistant does.** A to-do item or a
  name such as "Office" no longer takes a line less than on Home Assistant's page. (#4332)
- **Vitro shows a theme's gradient on cards and badges.** Themes that give cards a gradient drew them in one flat
  color. (#4329)
- **Mushroom cards now follow theme size, typography, and corner variables.** Custom `--mush-*` spacing, icon, badge,
  control, and label styles from themes and `card_mod` are applied instead of staying at default sizes. (#4330)
- **Mushroom title cards sized in `vw` or `vh` now resize with the window.** Changing window size (split screen or
  rotation) updates `card_mod` viewport-relative font size, line height, letter spacing, and padding without reloading
  the view. (#4345)
- **Vitro cards are as tall as Home Assistant's on more screens.** On many phones, and on panels with an uneven screen
  scale, tiles with several features, the alarm panel, the energy cards and the clock weather card came out a few
  pixels short, with their rows a little too high. (#4337)
- **Dialogs follow the theme as Home Assistant's do.** A theme that makes dialogs squarer or rounder now does so for
  More Info, questions, codes, dates and events too. On a view or card with a theme of its own, dialogs have the page's
  theme, as in Home Assistant. (#4354)
- **Badges on a sections view use the row's full width.** A row of badges that fits in Home Assistant no longer spills
  onto a second line, and badges at the start or end line up with the cards. (#4363)
- **A second Home Assistant on your network no longer takes over a panel.** A signed-in panel stays with its own Home
  Assistant and follows it to a new address. Another one shows under Home Assistant & dashboard, where you can choose
  to switch to it. (#4358)
- **Badges follow the theme's corners and border.** A theme with square badges, or with no border on cards, now looks
  the same on a view's badges as in Home Assistant. (#4367)
- **Cards with a mistake in their setup now take the same space as in Home Assistant.** Misconfigured `iframe`,
  `statistic`, and other core cards now weigh as error cards in masonry and sections layouts instead of as working
  cards, and a `mushroom-template` card with `primary: null` reports its 0-unit size. (#4364)
- **Dragging a to-do item is smoother.** Letting go of an item in a long list no longer makes the panel stop for a
  moment. (#4369)
- **Wide buttons in a stack have the right icon size.** In a section or a panel view, the icon of a wide button card in
  a vertical or horizontal stack was larger than in Home Assistant, and its name sat a little too low. (#4370)
- **Sidebar views with an empty side column no longer stretch button and tile cards across the full screen.** Button
  and tile cards now report their content width during sidebar column sizing, leaving the empty side column its flex
  share just as in Home Assistant. (#4380)
- **Changing a light's hue and saturation quickly keeps both.** The tile no longer goes back to the old saturation or
  hue in between. Cards whose theme or button-card style names a variable that doesn't exist now look as in Home
  Assistant. (#4383)
- **A camera that isn't really there no longer shows up in Home Assistant.** Some panels list cameras that were never
  fitted. The Camera pane now notices, and its page says why. A camera that has worked once always stays. Also, a
  snapshot asked for just as Camera privacy goes on no longer opens the camera. (#4372)
- **A long link is underlined on every line in right-to-left languages.** The first lines had none. (#4382)
- **Vitro: a swipe-card no longer draws its other pages over the section next to it.** In a sections view, the next
  page could lie over the cards beside it, mostly on panels with little memory. (#4392)
- **Vitro applies a theme's card_mod rules only to the cards they're for.** Themes such as visionOS, Frosted Glass and
  NERV MAGI keep their card color, border and opacity. (#4395)
- **Glassworks no longer crashes when it stops looking for Home Assistant.** An answer that arrived just after the
  search ended could close the app. (#4291)
- **The target picker says when a search finds nothing.** In History and Activity, "Add target" showed an empty list.
  (#4410)
- **The slider of a light or fan that's off is as pale as Home Assistant's.** It was darker in More Info. (#4410)
- **Pages full of tiles scroll more smoothly on panels with Android 9 or older.** On a SONOFF NSPanel Pro 120,
  scrolling a page of tiles skips about half as many screen refreshes. (#4413)
- **Vitro's stacks and entities cards keep their size with card_mod.** A stack's border with a missing variable takes
  no room, an entities card keeps its rows' padding, weather-card no longer says "undefined", and graphs of sensors
  without a unit start where Home Assistant's do. (#4422)
- **Entity and sensor cards are exactly as tall as Home Assistant's, and a missing picture says so.** Stacked entity
  cards no longer creep up by a few pixels, and picture cards show the gray box with a broken picture when there's no
  such picture. (#4417)
- **Vitro draws several texts in Home Assistant's color.** Long states on Bubble Cards were too faint, and button
  labels in More Info, missing entities in a glance and heading badges missed a tint or a color of their own. (#4435)
- **Vitro leaves no empty room for hidden cards and blank names.** A hidden card in stack-in-card no longer leaves its
  gap, error cards there are as tall as in Home Assistant, and a name or a title that's just a space no longer keeps an
  empty line. (#4428)
- **Manage's status dots are the right size again.** The dots beside "Running", "On" and "Off" were twice as big as
  they should be and pushed the word away. (#4451)
- **Themes with several background gradients show all of them.** Opal, Cyber and others no longer have a plain,
  one-color page. (#4445)
- **Dashboards with large, soft card shadows scroll faster.** Themes such as Frosted Glass Dark no longer blur every
  card's shadow again in each frame. (#4434)
- **Vitro's longer history graphs start at their left edge.** A graph that goes back further than Home Assistant's
  recorder keeps no longer misses its first step, and a touch beside the edge shows that value too. (#4453)
- **A to-do item's description has Home Assistant's line height on the Aqara S1.** The lines were a little too far
  apart there, as in a few other texts of several lines. (#4442)
- **Live cameras you've scrolled past no longer keep the panel busy.** A camera out of sight for half a minute closes
  its stream, and is live again as you scroll back to it. (#4463)
- **An error card says what's wrong again when the card has card_mod styles.** A card Home Assistant refuses showed
  only an icon, in the card's own colors, if its card_mod set a padding or a background. (#4468)
- **Manage's logo is lit on phones again, and long names in its menu are no longer cut off.** The logo's top plate was
  missing in the header and on the Overview. (#4460)
- **Auto brightness no longer stops partway.** The screen now goes all the way to the level for the room, also with a
  light sensor that goes quiet once the light is steady, as on the Shelly Wall Display XL. In a dark room that is 10 %,
  which can be brighter than before if the screen had got stuck below that. (#4475)
- **The favorite positions of a cover are as bright as Home Assistant's, and an area card without its camera has no
  bluish band.** (#4481)
- **Stacks, entities cards and dropdowns sit where Home Assistant has them on more screens.** On many phones, and on
  panels with an uneven screen scale, cards in a stack slid up by a pixel or more each. The label and value in a tile's
  dropdown, such as a light's effect or a player's source, were also a pixel apart too far. (#4469)
- **Vitro puts small texts at Home Assistant's height.** Decimals on a humidifier, the unit on a circular gauge and on
  a state badge, "Unavailable" on a water heater and the forecast's temperatures sat 1 to 3 pixels too high or too low.
  (#4489)
- **Thermostats and dropdowns use your theme's colors.** The ring of a thermostat, humidifier or water heater and the
  label over a dropdown no longer keep Vitro's own colors. (#4493)
- **Vitro pages with live history graphs scroll smoothly.** Graphs wait with new values while you scroll and catch up
  as soon as the page is still, and graphs out of sight no longer keep the panel busy. (#4465)
- **Cards in a masonry view stay on Home Assistant's place all the way down.** Under buttons, gauges and pictures the
  cards were off by a few pixels at the end of a long column. (#4496)
- **Cyberpunk 2077's cards are readable.** A theme that paints its cards with a layer behind their content gets that
  color, not the one under it. (#4497)
- **Tapped charts and cut-off text rows look like Home Assistant's.** The line or bar you tap stands out the same way,
  and a text that's cut off in a narrow row sits in the same place. (#4505)
- **Mushroom cards line up with Home Assistant's on phones.** Stacks of Mushroom template, entity and title cards no
  longer end a few pixels short, and a vertical template card with only an icon no longer has an empty gap under it.
  (#4511)
- **Links in Home Assistant's own dialogs work in Vitro.** With the sidebar in view, a device or automation opened from
  such a dialog now shows its page. With the sidebar hidden, the panel stays on the dashboard. (#4335)
- **A media player's tile keeps its previous and next buttons.** They now go only when the tile is really narrow, and
  come back when it gets wider. (#4362)
- **Large pictures are sharp.** Photos in picture, picture-elements and area cards show at the size of the card, not as
  a small copy stretched over it. (#4404)
- **Long values in an entity's details wrap as in Home Assistant.** In More Info > Details, a line could end early.
  (#4479)
- **Layout Card columns stand where Home Assistant has them on every screen.** On some panels each column sat a little
  further left than the one before, and a layout could lose its last column. (#4508)
- **A hidden card leaves no hole in a Layout Card grid.** When a conditional card is off, the cards after it move up,
  as in Home Assistant. (#4508)
- **A slow tap on a graph shows its values in Vitro.** A finger that stayed down for a little under half a second got
  no answer. (#4526)
- **The high and low in the weather details sit at the right height.** They stood a pixel or two too low under the
  temperature. (#4524)
- **Names in entities and to-do lists line up with Home Assistant on every screen.** On some panels they stood a few
  pixels too far left. (#4536)
- **Icons on picture-elements cards have Home Assistant's colors.** A battery's icon shows its level, a dimmed light's
  icon is darker, and the icon in the alarm panel's badge isn't too high any more. (#4540)
- **Card titles follow your theme's size and color.** What's under a title moves with it, and an off thermostat's
  handle takes the theme's color for "off". (#4518)
- **Themes that make colors from other colors look right.** Switches, sliders and Bubble Card's accent take the theme's
  color in Bubble Theme 2026, Graphite, Material You and similar themes. (#4521)
- **A picture card's photos for each state are sharp.** Large photos in `state_image` are no longer blurry on a wide
  card. (#4523)
- **Button chips, keypad keys and area controls line up with Home Assistant on every screen.** On some panels they
  drifted a few pixels to one side along the row. (#4527)
- **Photos in Vitro have no color bands.** Skies and other soft gradients showed stripes. Pages with many small
  pictures, such as people and logos, also take much less memory. (#4537)
- **Headings aren't cut when there's room.** Names like "Guest room" no longer end in "…" on a heading card with space
  left. (#4531)
- **A blinking button-card no longer stays faded or disappears when its blink ends early.** It's back at its normal
  strength at once. (#4572)
- **Large inline SVGs load many times faster in card settings and Markdown.** On an Android 10 emulator, a Markdown
  floor plan took 198 ms to appear instead of 837 ms, and checking a larger plan in card settings took 0.53 seconds
  instead of 12.8 seconds. (#4581)
- **Card shadows look as in Home Assistant, and dashboards with them scroll much more smoothly.** Themes such as
  Frosted Glass show soft shadows all around each card. (#4498)
- **Floor plans and other SVG pictures are sharp.** They're drawn at the size they're shown at, their labels sit in the
  right place, and picture cards are no longer a pixel too tall. A plain picture card ignores `aspect_ratio`, as in
  Home Assistant. (#4564)
- **Names and values follow a theme's text size and weight.** Tiles, buttons, headings, dials and rows look as they do
  in Home Assistant with Bubble Theme 2026, Graphite, Frosted Glass and similar themes. (#4578)
- **The blurred glass behind cards keeps up in fast scrolls.** In glass themes, strips of the sharp background no
  longer run across cards. (#4606)
- **Vitro falls back when it can't read a CSS calculation.** Unsupported units in dashboard styles no longer turn into
  pixel sizes. Nested calculations still work. (#4603)
- **Casting ignores out-of-range playlist commands.** An invalid item number can no longer wrap around and select
  another item. (#4611)
- **Vitro applies card themes where Home Assistant does.** Tiles keep the surrounding style, and cards that select
  their own theme get its colors and corners. (#4588)
- **Icons from other sets keep loading after a dashboard view was shown over Photos or in a notification.** New ones
  could stay empty until the app started again. (#4615)
- **Kiln checks more of an image before writing it.** An unsupported ext4 replacement preserves the original file, and
  a missing restart confirmation after verification no longer suggests rewriting the panel. (#4609)
- **Vitro handles very long attribute lists in inline SVGs.** A malformed inline image no longer interrupts the
  dashboard check when its tag has thousands of attributes. (#4619)
- **Vitro keeps heading badges and background images current.** Returning to a view shows the latest visibility state,
  a slow image can’t replace a newer one, and fractional clip lengths display whole seconds. (#4617)
- **Vitro reuses sharp photos when you scroll back quickly.** Photo-heavy dashboards use less memory when you reverse
  direction, and visible pictures can still load while earlier ones shrink. (#4586)
- **Vitro follows theme colors on alarm panels and Mushroom climate cards.** The alarm badge and code field now use
  your theme, as do climate icons, badges and temperature controls. (#4574)
- **Picture-elements cards now draw entity pictures on state icons, sharp sized image overlays, entity-backed icon
  elements, full rounded-corner borders, and touches over card titles.** Floorplan overlays match Home Assistant more
  closely and keep more dashboards native in Vitro. (#4585)
- **Picture-elements cards use the exact column width.** Floor plans keep their original shape, and their overlays no
  longer extend a pixel too far down when a column falls between pixels. (#4618)
- **Mushroom cards with controls line up with Home Assistant's on phones.** Stacks of Mushroom light, cover, climate
  and other cards with controls no longer end a few pixels short, and their name and state sit where Home Assistant
  puts them. With a card_mod `padding`, a horizontal one keeps its own spacing and a vertical one its icon in the
  middle. (#4582)
- **Large inline SVGs no longer block the panel while they draw.** Vitro paints them in the background so the dashboard
  can respond to taps and scrolling. (#4642)
- **Vitro draws each card corner at its own size.** Button-card and card-mod styles can round the top and bottom
  differently. Even corners now follow Home Assistant's CSS units, including the 14-pixel root font size. (#4634)
- **Tile names and states line up with Home Assistant in fixed-height rows.** On displays such as the NSPanel Pro 120,
  the state under a vertical tile’s name no longer sits several pixels too high. (#4638)
- **Markdown alerts keep dashboard views native.** Vitro draws Home Assistant and GitHub alerts and drops unsafe links
  such as `javascript:` and `data:text/html`. Markdown images with bare filenames or `media-source://` need a supported
  path such as `/local/image.png`. (#4643)
- **Floor plan labels line up with Home Assistant.** State labels with transforms turned off keep their borders and
  text in place when a floor plan’s height falls between pixels. (#4640)
- **Conflicting installer options stop before installation.** Mirror update results now refer to the requested update,
  and French password and update prompts display their text again. (#4630)
- **Voice announcements keep their text and media addresses out of logs.** Playback also retains pending audio when the
  output buffer fills up. (#4632)
- **Vitro scrolls more smoothly past graphs.** History and statistics charts prepare their axis labels ahead of time so
  drawing them no longer holds up scrolling. (#4657)
- **The Vitro compatibility checker flags dashboards with no valid views.** It also counts generated cards once and
  preserves multiline dashboard text when checking YAML. (#4674)
- **Vitro's Home page does less work on homes with many entities.** Summary and area cards update only when something
  they show changes, and area cards wait while they're off screen. (#4681)
- **Shard Studio releases the camera when preview stops.** Late permission and playback errors can no longer keep a
  camera preview running. (#4672)
- **Codes and the Thread key show as dots while you type.** The alarm card's text code and a pasted Thread dataset
  could be read on the screen. (#4686)
- **Headings stay whole when there’s room.** On the NSPanel Pro 120, the Frosted Glass Dark theme no longer shortens
  “Custom” to “Custo…” in an otherwise empty row. (#4659)
- **Tiles and Mushroom template cards follow the theme’s text settings.** Names and states use the theme’s sizes,
  weights and line spacing, and taller text gets room on cards that size themselves to fit. (#4664)
- **Vitro keeps rows aligned in entities cards.** Text fields, dates, numbers and media controls no longer push later
  rows out of place, and a shorter state frees the space it used. (#4692)
- **Vitro keeps Mushroom labels and controls aligned.** Labels in stacks and controls in padded cards no longer shift
  by a pixel at some display scales. (#4692)
- **Read-only sliders announce their state correctly.** Accessibility clients can tell which controls can be changed in
  Vitro browser cards. (#4685)
- **Vitro releases old themes when you switch views.** Dashboards with card-mod styles use less memory after repeated
  visits to different views. (#4695)
- **Vitro can open Home while energy settings are slow.** The rest of Home appears first, and a late energy summary
  waits until you lift your finger. (#4699)
- **The app does less work at startup.** Panels skip unused voice, timer and critical alert pictures and prepare wake
  and timer chimes only when Assist starts. (#4701)
- **Kiln rejects mismatched data when resuming a download through Refract.** A server response for the wrong part of
  the file is stopped before it reaches the installer. (#4691)
- **Vitro gives More Info labels room at larger text sizes.** Names and times fit above History, and the header,
  controls and Activity line up more closely with Home Assistant on screens with fractional scaling. (#4679)
- **Cards show the light line inside their edge that some themes give them.** Themes such as Frosted Glass, Lumina or
  Win95 look as they do in Home Assistant. (#4676)
- **Setup wakes at the right size and keeps your place after the radio step.** If the screen sleeps right as the
  welcome starts, it wakes with Get started ready. Going back to the radio leads to the next unanswered question.
  (#4713)
- **The last setup screen stays in place when you choose Faster.** The panel keeps showing the dashboard’s name while
  the app restarts and opens it. (#4720)
- **Vitro centers More Info menus in the touch layout.** Menus that fit sit under the controls in both reading
  directions. Longer rows still scroll sideways. (#4706)
- **Vitro shows when a dialog has more to scroll to.** A soft shadow at the top or bottom of the dialog points to
  controls out of sight. (#4706)
- **Vitro does less work when scrolling dense dashboards.** Cards keep the same appearance and drawing margin as you
  scroll through long views. (#4711)
- **Links open native Bubble pop-ups by name.** A link in a card or to-do description opens the matching native pop-up
  on that view, including when the name contains spaces or accented letters. (#4669)
- **Home opens sooner after a restart.** Once Home Assistant confirms your access, cards in the saved layout appear as
  their live states arrive. (#4732)
- **The light appears sooner in settings and setup.** Returning to a settings page reuses its light, and the glass
  stack in setup looks smoother on Android 8. (#4715)
- **The keyboard stays open while you type in Settings over setup.** You can keep typing as the panel checks for Wi-Fi
  or looks for Home Assistant. (#4733)
- **Vitro lines up dialog buttons more closely with Home Assistant at fractional zoom.** Confirmation buttons, keypad
  rows and speaker lists keep their spacing when a gap ends between screen pixels. (#4730)
- **A deleted alarm code can’t be brought back with Undo after you hide the card or submit it.** On a shared panel,
  Vitro also keeps the last digit masked when you switch between the keypad and text entry. (#4731)
- **Vitro follows card-mod text and icon colors inside stacks.** Tiles, headings, entity rows and picture elements
  update when a template changes or clears a color. (#4725)
- **Vitro reuses switch borders on older Android panels.** Long lists of switches need less drawing work as cards
  scroll into view. (#4742)
- **Setup reuses the outlines of its glass plates and tiles.** Slow Android 8 panels do less work as the stack moves,
  fades or changes color. (#4749)
- **Mushroom template cards keep their lines aligned with larger theme text.** The second line sits closer to the
  first, and tiles above it no longer push it down the page. (#4745)
- **Home Assistant’s page releases its drawing surface when you return to Vitro.** After you go back to the native
  dashboard, the hidden Home Assistant page no longer keeps a second drawing surface active. (#4747)
- **Vitro shows floor plans in full color when there’s room.** On panels with less memory, opaque plans can keep their
  detail by using fewer colors. (#4694)
- **Vitro keeps a web card’s background visible while it loads.** The card keeps its corners and border until the
  browser paints, and taps on the loading card no longer reach hidden controls. (#4781)
- **Dashboard text no longer shows through dialogs in blur themes.** Vitro uses a solid surface behind the controls so
  they stay readable even on panels without blur. (#4786)
- **Rings around rounded cards look smoother.** The inside edge of a sharp shadow follows the curve of the card.
  (#4790)
- **Glassworks no longer crashes on Android 11 builds without a system autofill service.** Returning from Home
  Assistant's frontend or toggling views, dialogs, and overlays now excludes window roots from autofill only on Android
  11 builds that lack a working autofill service, while keeping autofill everywhere it is supported. (#4808)
- **The rooted Shelly XL and Aqara S1 Plus restart a few seconds faster.** Glassworks now lets go of the panel's
  storage when it shuts down. On the Shelly XL, Android no longer has to repair that storage at the next start. Thanks
  to @Sopsy for finding it. (#4805)
- **Vitro keeps sidebar labels aligned across display densities.** Dashboard names, Settings and profile initials stay
  centered as you change the zoom. (#4759)
- **The welcome screen picks its 3D level from real playback and falls back cleanly.** Some slower panels showed a flat
  gray version although they can play the 3D one; they now start in 3D. Devices that can't keep up get a calm version
  that goes on from the startup screen, with the light centered. (#4809)
- **Climate dialog keeps up with quick changes.** A quick undo of a mode or target is sent right away, an old dialog
  can't overwrite a newer one or send a stale value after limits change, dials and menus fit narrow phones and larger
  text, and code dialogs hide revealed digits before clearing them so they aren't read out. (#4826)
- **Vitro aligns Mushroom template badge text and icons without clipping.** Badge digits now sit centered at 4/3 zoom,
  match icon badges vertically, and stay unclipped at larger text sizes. (#4827)
- **Activity details and Media players dialogs line up cleanly across display densities and larger text.** Rows, icons,
  switches, and labels now share one screen origin without rounding drift or clipped letters. (#4830)
- **Vitro covers web cards and iframes when returning from Home Assistant and during late-script growth.** Returning
  from Home Assistant pages or resizing after a late custom-card script no longer flashes black or bleeds the previous
  page through web cards. (#4822)
- **Manage overview page loads instead of returning HTTP 500.** Renamed the overview HTML template so Android's APK
  packager no longer strips it as a Javadoc file. (#4846)
- **Vitro clears old card_mod template styles when a template fails or is refused.** Cards no longer keep outdated
  styles after a template subscription error. (#4842)
- **Avoided a deadlock between dashboard compatibility checks and sign-out or home switches.** Signing out or switching
  homes while checking dashboards can no longer freeze the app. (#4838)
- **Shelly Wall Display XL auto-brightness starts without waiting for room light to change.** After a reboot or restart
  in a dark or steady room, the XL now reads the light sensor's current value once so Room light and auto-brightness
  start right away. Thanks to @Sopsy for finding it. (#4841)
- **Vitro keeps your profile colors when a view has its own theme.** Cards inside a stack now follow the colors their
  own theme sets in Home Assistant. (#4807)
- **Android's navigation bar no longer appears when a dialog or menu opens.** Confirmation dialogs, alerts, and popups
  keep the panel's hidden-bar mode instead of bringing the system bar up. (#4853)
- **Shards check SDK compatibility instead of app version.** New frames starting at 0.1.0 can now install shards
  without being rejected for an older app version. (#4792)
- **Vitro stops a web card from another view showing over the one you opened on Android 9 and older.** Switching views
  on Android 9 and older (including the NSPanel) no longer lets a hidden cached view's web card draw on top of the
  active view. (#4858)
- **Setup's colors spread smoothly on slower panels.** When the light changes color, it no longer stutters on its way
  across the screen. (#4833)
- **Smoother scrolling on dashboards with picture cards below the fold.** Off-screen picture and snapshot camera cards
  are now skipped until they scroll near the viewport, while live camera streams stay attached. (#4866)
- **Vitro updates cards and icons reliably when a stack or heading uses a card_mod template.** Unanswered template
  conditions no longer leak variables before Home Assistant answers, nested stacks and other wrappers forward live
  variables to their children, heading templates apply `ha-card` rules, and named icon colors update live. (#4872)
- **Signing out or switching accounts clears Vitro sessions cleanly.** Stale dashboards, dialogs, toasts, and in-flight
  requests from an earlier sign-in no longer linger or interfere with a replacement account, and panels no longer
  strand on a persistent Keystore outage. (#4879)
- **Dashboards open with less work for the panel.** Vitro finds theme colors, checks card options and sorts rows faster
  while it builds a dashboard. Thanks to @Sopsy for finding it. (#4893)
- **GeckoView no longer draws black tile strips on panels whose ROM disables HWUI partial updates.** WebRender partial
  presentation is turned off when `debug.hwui.use_partial_updates=false` (such as Shelly Wall Display X2i's Mali-G31
  driver), keeping full hardware WebRender active. (#4904)
- **Switching dashboards or toggling the docked sidebar no longer rebuilds its rows from scratch.** Vitro now moves the
  highlight and toggles the sidebar layout in place instead of recreating every row, reducing main-thread work on
  switches and toggles. Thanks to @Sopsy for reporting it. (#4906)
- **Vitro resolves uppercase and mixed-case CSS `var()` calls.** Properties using `VAR(...)` or `Var(...)` now resolve
  theme and card variables while leaving quoted strings, comments, and `url()` untouched. (#4886)
- **Custom cards registered via `extra_module_url` or `add_extra_js_url` now load in Vitro.** Integrations and users
  who register Lovelace card scripts through Home Assistant's frontend extra modules instead of `lovelace/resources`
  now get those cards rendered in Vitro's islands. Thanks to @Sopsy for reporting it. (#4899)
- **Vitro covers iframe cards with their own background while they load.** Iframe cards no longer flash solid black and
  then white on a cold open, and transparent iframe pages render over the card's background instead of a white box.
  (#4907)
- **Vitro updates web card spill overlays when a neighboring card starts or stops overflowing after layout.** Content
  that overflows a narrow card onto an adjacent custom card is no longer clipped off or left behind after layout
  changes. (#4916)
- **Vitro no longer falls back to the web engine on empty `icon: ""` fields.** Tile, heading, entity, sensor,
  statistic, light, and entities cards and rows keep drawing natively when an icon field is cleared in Home Assistant's
  editor. (#4909)
- **Temporary key store outages, proxy errors, and disabled accounts no longer wipe the saved sign-in.** Only a
  confirmed revoked refresh token clears the account; auth errors back off to avoid tripping Home Assistant's IP ban,
  while network drops and proxy errors reconnect promptly. (#4911)
- **Vitro skips off-screen live camera streams at open and pauses camera drawing behind overlays.** Camera cards below
  the fold now prefetch a snapshot until scrolled near view, and dashboard cameras behind More Info sheets, pop-ups, or
  dialogs hold their last frame without redrawing. (#4914)
- **Sections keep exact column widths at fractional display scales.** Cards in wider sections no longer lose 3 to 4
  pixels of width at 4/3× zoom, sidebar and tabbed sections stay aligned, and RTL charts repaint when their horizontal
  sub-pixel alignment changes. (#4795)
- **A panel or phone says so when Home Assistant doesn't allow its account.** Instead of staying on "Connecting…", it
  shows "Not allowed" with Home Assistant's reason, and you can try again or sign in with another account. (#4930)
- **Vitro respects `card_mod` text color on entities rows and picture labels, keeps unanswered template fonts from
  leaking, and updates `button-card` from live stack templates.** Cards styled with `ha-card { color }` or enclosing
  `card_mod` templates now match Home Assistant. (#4933)
- **Web cards no longer flash black when the theme, fonts or dashboard change.** Vitro covers a web card in its own
  background color while the view is built again. (#4932)
- **Setup's picture of your dashboard keeps its shape when the panel turns.** It used to look squashed after turning
  between landscape and portrait. (#4943)
- **Tile icons and labels stay aligned when text grows past a one-row tile or uses tall descenders.** Labels now clip
  to Home Assistant's info box instead of cutting descenders early, and overflowing one-row tile text centers together
  with its icon. (#4910)
- **Vitro draws layered picture-and-gradient page backgrounds and scrolls non-fixed gradients.** Views and themes that
  combine photos with gradients now show every layer in order, and non-fixed page gradients scroll with tall views
  instead of staying pinned to the screen. (#4903)
- **Swipe Card pauses hidden slides and keeps neighboring shadows visible.** Timers and animations stop when a slide
  leaves the pager, and cards keep receiving updates so the dashboard stays in place when you swipe back. (#4915)
- **You can set up Wi-Fi while using mobile data.** If your tablet loses Wi-Fi, open Settings → Network → Set up Wi-Fi
  without turning off mobile data. (#4960)
- **Translucent floor-plan badges show late pictures promptly.** A picture that arrives after the first frame can
  appear without waiting for the rest of the floor plan to redraw. (#4961)
- **Markdown keeps valid spacing when a later length is invalid.** Cards and themes also recognize mixed-case CSS
  functions such as `CALC()`, `REPEAT()` and `URL()`. (#4962)
- **Vitro keeps More Info up to date as entity states arrive.** Controls can open without rebuilding, an open dialog
  switches to Home Assistant’s custom control when one appears, and History shows Activity even when the first state
  arrives late. (#4966)
- **Vitro reuses dashboard cards when the sidebar changes width.** Expanding or collapsing the sidebar takes less work
  on sections dashboards, especially long ones. (#4965)
- **The button-card lock icon and tap ripple follow live colors.** When a card_mod template changes the text colors,
  the lock and the next tap update without a dashboard reload. (#4968)
- **Energy totals and More Info activity labels line up more closely with Home Assistant.** The headings, values and
  times keep their spacing at fractional display scales. (#4963)
- **Buttons and graphs under Entity and Statistic cards show their real icons and states.** They stayed gray when no
  other card on the dashboard used the same entity. Clock Weather Card also shows its night icons and sunrise times
  when you haven't set a sun entity. (#4973)
- **Floor-plan pictures and switches for nested groups no longer go missing.** Vitro now asks Home Assistant for the
  camera or image behind a floor-plan picture and for groups inside groups, and More Info opens with its state right
  away from more kinds of taps. (#4976)
- **History's Sources list names every entity you picked.** One that a filter left out of the charts showed its ID
  instead of its name and icon. (#4978)
- **Vitro shows the same hours as Home Assistant on narrow Energy charts.** Light card labels and History picker rows
  also line up on low-density panels. (#4979)
- **Vitro shows the full title above a to-do checklist.** The tops of letters stay visible when a task description ends
  with a Markdown list. (#4991)
- **Vitro now opens supported panels directly from the sidebar.** Lights, Climate, Maintenance, Security for non-admins
  and supported Energy pages open without starting a separate browser page. (#4983)
- **Kiln no longer says it wrote to your panel after putting everything back.** When an install stops before writing
  the new software on a Rockchip panel, the error screen now says the panel is just as it was, and doesn't offer Undo.
  (#4986)
- **Bubble Card names scroll at the same speed as in Home Assistant.** Long names and song titles no longer lag behind.
  (#5006)
- **Vitro keeps Home Assistant’s page visible during reconnects.** A panel Home Assistant handles no longer flashes
  back to Vitro while the new panel list loads. (#5009)
- **Changing a setting over adb no longer leaves the panel blank for seconds.** The app reopens at once after a restart
  that adb, Kiln or Clarity asked for. (#5011)
- **Vitro lines up Markdown task checkboxes with their labels.** To-do descriptions no longer show low checkboxes, and
  native Markdown cards no longer draw an extra bullet beside each task. (#5008)
- **Vitro follows theme fonts in open More Info dialogs.** The time label uses the theme’s size, variable fonts use the
  requested weight and optical size, and labels update when their web font arrives. (#4994)
- **Vitro keeps more dashboards native.** An unmatched auto-entities icon color no longer opens the whole dashboard in
  Home Assistant. When only a custom card needs an unreadable icon set, that card can use its own web view. (#5007)
- **Live cameras in swipe-card stacks start playing when you swipe to them.** A camera on a later slide no longer stays
  on its still picture after it comes into view. (#5004)
- **Kiln installs on NSPanel Pro (Gen 2) panels running SONOFF 4.10.0.** Kiln no longer stops with "data after its last
  block" on 4.10.0's boot image, and puts the Glassworks splash in even though 4.10.0 ships one boot logo instead of
  two. (#4984)
- **More Info waits until the sheet is open to show history charts.** A quick history response no longer makes the
  sheet change height mid-animation. (#5028)
- **The connecting screen's words are readable on small and very sharp screens.** The words under the logo no longer
  shrink with it, the countdown stays put while the seconds tick, and buttons keep clear space around them. (#5014)
- **Markdown task lists can stay in Vitro.** A checklist no longer sends the whole dashboard to Home Assistant's web
  page, and ordinary bullets remain visible inside checklist items. (#5029)
- **Theme styles follow each card's variables.** A card's background and corners now follow local overrides and changes
  from a stack template. (#5026)
- **Vitro adjusts pinned cards and button rows when you resize the dashboard.** Pinned tiles follow the new window
  size, and buttons wrap or scroll as they would after a fresh load. (#5027)
- **Vitro spaces Markdown list numbers using the item's font.** Numbered lists keep a single space between each number
  and its text when you change the font or zoom. (#5039)
- **Vitro stops camera Talk when the controls are covered.** When you return from the screensaver, sleep, or Home
  Assistant’s Assist dialog, tap Start talking to send audio again. (#5042)
- **Vitro fits Energy device names and pie totals more accurately.** Long names keep the same letters as in Home
  Assistant, and the total stays clear of nearby labels. (#5040)
- **Kiln checks the backup model and Android frame before Undo.** Kiln rejects a different model’s backup ZIP and
  directs you to the right frame before removing its home app. (#5061)
- **Built-in cards follow local text and icon colors.** Vitro updates labels, buttons and climate controls when a card
  or stack changes colors and restores them when a template removes its override. (#5051)
- **Panels with a settings PIN can sleep after restarting offline.** Once the network grace period ends, a configured
  panel follows its idle timeout while it waits to reconnect. (#5068)
- **Vitro follows theme text sizes in Entities, Logbook and To-do.** Enlarging the main text keeps secondary labels and
  timestamps at their own sizes. (#5025)
- **Pocket keeps each home's sign-in and dashboard data together.** Switching to a wall panel preserves the selected
  home's saved choices, and backups and logs omit private address details. (#5072)
- **Large button-card pictures look sharper in Vitro.** Backgrounds and entity pictures now load for the size they
  occupy on the dashboard. (#5077)
- **Vitro changes the minute on time and keeps both repeated hours in History and Activity.** You can open Calendar
  from event details to make changes, and new to-do items keep the spaces you enter. (#5079)
- **Live cameras can use a backup stream while Android audio starts.** Vitro switches back to WebRTC when setup
  finishes. (#5088)
- **Vitro shows shared dashboard backgrounds.** Views without their own background now show the dashboard’s color or
  wallpaper. (#5099)
- **Vitro keeps compact views intact and handles large grid coordinates safely.** Headers and footers appear on views
  without a card list, numeric links open the expected tab, and oversized grid areas no longer exhaust memory during
  placement. (#5099)
- **Alarm More Info keeps the reported mode checked.** A delayed Disarm no longer overrides Arm Home, and you can
  finish disarming even if the alarm triggers while you type. (#5095)
- **Entities controls follow their card’s colors.** Buttons, links, chips and dividers now update when a template
  changes or removes a color. (#5105)
- **Photos opens in night mode when the panel already knows the room is dark.** With automatic night mode on, the clock
  and photos dim immediately even if the light stays steady. (#5114)
- **Webpage cards keep loading when you change themes.** Cards no longer stay blank during a rebuild, and a late
  message from the previous page no longer reveals Home Assistant partway through a reload. (#5116)
- **Vitro prevents late Unlock commands from overriding a newer Lock.** Web cards also toggle the right entity and run
  custom button actions, and blank tile icon taps no longer send a command. (#5100)
- **Vitro fetches only the latest picture when a hidden card returns.** Thumbnails, portraits and album covers no
  longer wait behind requests for old pictures. (#5106)
- **Critical alerts stay visible and audible through Wi-Fi loss, Identify and overlapping alerts.** You can dismiss a
  ringing alert while offline, and the panel returns to its normal volume and sleep schedule afterward. (#5115)
- **More Info opens wider on large displays.** Tap the heading to expand or restore the dialog, or tap a weather
  reading’s age to see when it last updated. (#5122)
- **Vitro shows tables and pictures in to-do descriptions.** Items now leave room for the whole table or picture,
  including pictures that load after the list appears. (#5117)
- **More Info keeps History and Activity in sync with Home Assistant.** When an entity disappears, its Activity list
  closes while its history and any open entry stay visible. (#5124)
- **Wall panels can reconnect after Home Assistant lifts an IP ban.** If a proxy keeps refusing sign-in, you can use
  Try again on the panel or Reload dashboard in Manage. (#5130)
- **The logo no longer jumps at startup on the NSPanel Pro 120.** Glassworks' screens on Android 8 and 9 now use the
  same font as everywhere else. On small panels, "Can't reach Home Assistant" shows the whole address instead of
  cutting it off, and the PIN page has more room above the dots. (#5082)
- **Vitro respects card-mod padding on more cards.** Picture captions and media progress bars reach the edges, charts
  fit the available width, and calendar, weather, date and tile-style cards keep their inner spacing. (#5126)
- **Vitro keeps button-card entity pictures at their requested size.** Padding now adds space around the image without
  shrinking it. (#5132)
- **Vitro tile sliders show the value while you drag.** Brightness now uses the right percentage for TalkBack and
  keyboard input, and fan and light sliders clear old readings when Home Assistant stops reporting them. (#5134)
- **Vitro keeps “Completed” on one line in narrow to-do cards.** On 1× displays, Home summary text, card icons, tilt
  slider stripes and media player borders line up more closely with Home Assistant. (#5125)
- **Vitro uses the configured entity and setpoint on native custom cards.** Generated tiles control the intended
  device, Mushroom sliders send the previewed value, and mini-graphs catch up after rapid changes and warn about
  missing sensors. (#5140)
- **The screen stays on during an Intercom call.** Mute and Hang up stay in reach, and a screen-off from Home Assistant
  waits until the call ends. (#5153)
- **TalkBack identifies dialog buttons and skips inactive backgrounds.** The History and Activity target picker starts
  on Search, and keyboard focus stays off the sidebar while More Info is open. (#5139)
- **Vitro keeps concurrent to-do edits, rolls back refused tile toggles and text edits, and preserves date/time edits
  across rapid changes.** Saving a to-do item no longer restores an older title, refused toggles and text inputs return
  to their live values instead of sticking, and changing date and time back-to-back keeps both edits. (#5173)
- **Vitro respects theme text sizes in History, Activity and More Info.** Enlarging body text keeps headings and
  timestamps at their own theme sizes, and the date filter stays aligned when you change days. (#5123)
- **Vitro updates the colors of switches, sliders and input fields.** Controls follow colors set on their card or
  stack, and restore the original colors when a template removes an override. (#5148)
- **Statistics graphs follow live sensor changes.** The legend keeps separate controls when only one statistic has
  data, and tapping an external statistic shows or hides it. (#5181)
- **Live cameras in web cards no longer block the card's scripts.** You can watch the feed as it arrives and skip ahead
  or back in recordings when Home Assistant supports seeking. (#5074)
- **Vitro pauses hidden card animations and avoids repeated downloads during reconnects.** (#5164)
- **Small square screens show full settings names.** The Network title stays clear of the Wi-Fi reading, and the Home
  Assistant & dashboard tile shows its whole name. (#5142)
- **Vitro clears unfinished alarm codes when the keypad changes or Home Assistant reconnects.** The panel reports
  blocked actions and keeps your entry through ordinary refreshes. (#5177)
- **Vitro shows button-card toasts and handles Mushroom Menu and Back chips in web islands.** Toast buttons run their
  actions, Menu opens the panel drawer, and Back returns to the previous page. (#5185)
- **Vitro ignores actions on missing badges and follows relative links from the current page.** Badge actions work
  again when the entity returns, and relative URL and Back targets open the intended dashboard view. (#5188)
- **Vitro no longer flashes the previous dashboard when it takes over from Home Assistant's page.** Home Assistant's
  page stays on screen until Vitro has the dashboard ready. (#5175)
- **Kiln's Undo starts with your newest backup and lets you choose another.** You see each saved backup's date and
  firmware version, and damaged backups are marked before anything on the panel changes. (#5183)
- **Vitro keeps Activity timestamps and History sources aligned on fractional-density displays.** The Sources hint
  wraps at the same word as Home Assistant and rows stay in line down the panel. (#5190)
- **Kiln's Undo gives an Apolosign calendar its own screensaver settings back.** Installing over USB now saves them
  first, and Undo restores them, keeps anything you changed since, and tells you if it couldn't. (#5201)
- **Vitro uses less memory over long sessions by releasing closed dashboards, old media links and empty
  subscriptions.** (#5196)
- **Some Vitro labels now look smaller if you enlarged text in Android.** They follow Home Assistant’s text sizes, and
  you can increase Zoom in Glassworks to enlarge the whole dashboard. (#5186)
- **More Info waits for Home Assistant before showing a lock as locked.** A clock appears while the request is pending.
  Speaker groups use the selection you made when you tapped Apply. (#5166)
- **Vitro shows the correct hours under narrow statistics bar charts.** Time labels match Home Assistant on 1× displays
  such as the square NSPanel Pro. (#5199)
- **Vitro opens the selected player's library from Browse media.** Entities buttons show pictures, themed row gaps and
  empty square grids keep their spacing, and TalkBack gives clearer names for switches, playback controls, lights and
  Picture Glance buttons. (#5145)
- **More Info keeps long sensor messages readable.** The text wraps beside the name, offline numbers show Unavailable,
  and automations respect hidden switches. (#5207)
- **Vitro wraps warnings correctly in narrow to-do lists.** Items below a long Markdown warning now line up with Home
  Assistant. (#5200)
- **Vitro updates tile and climate controls when theme colors change.** Buttons, sliders and mode selectors follow live
  color changes and return to their original colors when an override is removed. (#5194)
- **Kiln flags skipped radio recovery after a boot-only restore.** Owners can see how to restore the original Zigbee
  firmware once Android starts. (#5223)
- **Kiln reports Gen 2 app removal and home screen activation separately.** You can see when Glassworks is still
  installed and whether Android enabled eWeLink. (#5223)
- **Kiln tells you when the Google Play version remains after Undo.** The result explains how to uninstall it in
  Android Settings. (#5223)
- **Vitro opens dashboard tabs and subviews at the top on a fresh visit.** Back returns you to where you were, and a
  view with an unsent to-do item keeps its place. (#5215)
- **Vitro and shard controls follow the panel language.** Missing-entity warnings, icon explanations and more shard
  prompts now appear in the selected language. (#5226)
- **Kiln keeps concurrent saves to a Mirror restore point.** Saving a copy in another tab no longer makes the bundle or
  restore point disappear. (#5246)
- **The NSPanel Pro 120 recovery instructions now include the final step in all eight languages.** If the boot logo
  stays on screen for more than two minutes after Undo, the instructions explain when to unplug and reconnect the
  micro-USB cable. (#5239)
- **Vitro skips incomplete readings in area totals and waits for History before loading graphs.** Numeric filters treat
  negative zero as zero, October dashboards keep their first section divider, and Picture Elements state icons expose
  action labels to TalkBack. (#5232)
- **Activity stays in place while you read older events.** Scroll back to the top to see new activity. (#5218)
- **Vitro accounts for meter corrections in Energy charts.** Device graphs now show corrected consumption and follow
  Home Assistant’s device limits. Comparisons with no matching meter show a no-data message. (#5237)
- **Vitro opens native prompts for Mushroom alarms and protected button-card actions in web islands.** The panel now
  asks for input when the card requires it and waits for Home Assistant before reporting a successful service call.
  (#5231)
- **Kiln waits for you to confirm the original start screen after a Mirror restore.** You can tell when the device
  accepted the restore but its restart is still unconfirmed. (#5252)
- **Kiln no longer erases an S1 when you chose to keep your settings.** If an earlier factory reset is still waiting on
  the panel, Kiln stops before it changes anything and helps you finish the reset or get help. (#5288)
- **The pairing screen points to the right settings.** When pairing is off, the browser shows where to turn it back on
  under Security. (#5242)
- **Panels without local relays send fewer requests during long Home Assistant outages.** They keep checking frequently
  through ordinary restarts and check again when the dashboard reconnects. (#5272)
- **Kiln checks one saved backup at a time during Undo.** When you switch between backups quickly, Kiln checks your
  last choice next and skips the ones in between. (#5286)
- **More Info opens the controls you tapped.** Browse media, siren controls and vacuum mapping open directly, and Back
  returns from a member to its scene or group on Android 8 and later. (#5233)
- **Home Assistant tiles show complete IPv6 addresses.** Native WebSocket connections now send a valid Host header when
  the server address is an IPv6 literal. (#5282)
- **Climate tiles keep temperature changes made on another panel.** Adjusting one end of a range no longer overwrites a
  recent change to the other end. (#5285)
- **Vitro rejects scalar tile feature filters, ignores empty select options, and matches older Home Assistant releases
  on tile features.** Misconfigured scalar filters no longer expose every button, tapping an empty option sends no
  command, and Home Assistant 2026.10–2026.11 panels see the tile features and colors their release supports. (#5197)
- **Vitro keeps custom tile text and placeholder styling on Home Assistant 2027.1.** Home Assistant opens views that
  use these new options so hidden lines stay hidden and custom labels remain visible. (#5295)
- **More Vitro controls and captions follow card-mod colors.** A surrounding card can update player and alarm controls,
  picture captions and calendar labels without reopening the dashboard. (#5287)
- **Markdown, digital clocks and to-do lists follow card-mod colors in Vitro.** Text and links update when a
  surrounding card sets or removes a color. The add field’s hint and light-mode plus now match Home Assistant. (#5292)
- **Fitted JPEG photos look sharper in Vitro.** Fine details stay clearer when a picture or picture-elements card
  follows the photo’s natural proportions. (#5244)

## [1.3.0-beta.1] - 2026-12-29

**Control lights over your photos, zoom into your energy use, manage several panels from one browser, and see more cards drawn right by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights. [The full
list](https://github.com/GlassworksHQ/glassworks/blob/aqara-s1-plus-v1.3.0-beta.1/CHANGELOG.md#unreleased) has every
change.

### Added

- **Put a dashboard over your photos.** Tap a light or pause music without leaving the screensaver. Locks, alarms and
  garage doors stay off limits there. Photos 1.2.0 adds a night mode and a clock-only screen.
- **Explore your energy use.** Vitro draws more of Home Assistant's Home and Energy pages. Tap a graph to read it, or
  pinch to zoom in.
- **More cards in Vitro**, including Bubble Card pop-ups, sliders and music controls, more Mushroom cards and
  interactive floor plans.
- **Manage several panels from your browser.** See and control a panel's screen with permission, back up its settings,
  or change several panels at once.
- **See what's playing.** A small handle keeps music controls close. Install the Now Playing shard for full-screen
  artwork and optional lyrics.
- **Follow a wash cycle or a delivery** with a badge that updates in place.
- **Answer the door.** Intercom 1.1.0 adds optional two-way video and a button you can connect to a Home Assistant
  automation.
- **Move a panel to another Wi-Fi network** where the device allows it, and protect settings with a PIN.

### Changed

- **Assist, calls, timers and alerts fill the screen in your home's colors.** The old Orb / Edge glow choice is gone.
- **Zoom now applies to Vitro too.** If you set a size for Home Assistant's own page, check it after updating. Clear it
  to go back to automatic sizing.
- **A long press can run the tap action** on ordinary Entities rows and on picture, gauge, weather, entity and sensor
  cards, as in Home Assistant. Set a `hold_action` if you want something else.

### Fixed

- **Setup and connections explain themselves.** Setup says why it can't reach Home Assistant, and the dashboard returns
  by itself after an outage.
- **Ready for Home Assistant 2027.1.** A view that uses its new card options opens in Home Assistant's own page until
  Vitro can draw them.

## [1.2.0] - 2026-12-22

**Install the Photos and Intercom shards (beta), use the panel in eight more languages (drafts), pick Vitro (beta) during setup, add your own wake word, and open Vitro dashboards faster.**

Everything since 1.1.8 in one release, the 1.2.0 beta included. The small Vitro fixes are grouped here. 1.2.0-beta.1
below lists its own one by one.

### Added

- **Shards (beta): add-ons for the panel, starting with Photos and Intercom.** Install them from the **Shards** page,
  on the panel or in Manage. Installing one turns it on and restarts the app.
  - **Photos** shows a clock over your pictures while the screen is idle, from Home Assistant's media or an Immich
    album.
  - **Intercom** lets panels call each other, encrypted, with no server to set up. It also rings, answers and places
    calls with a SIP door station or phone system, and shows the door's H.264 video. The panel sends audio only. Home
    Assistant sees who rang, and can call, answer and hang up.
  - A Home Assistant administrator can also install a shard from someone they trust, in Manage, with a file or a link.
    That one starts turned off. Manage shows who published it and what it uses first. Developers can [write their
    own](https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md) (developer preview).
- **Eight more languages, as draft translations.** Kiln, setup, Settings, the Manage page and the panel's own screens
  can show German, French, Spanish, Italian, Brazilian Portuguese, Dutch, Polish or Swedish. They follow your Home
  Assistant profile's language, or Android's. What Home Assistant sees stays English, so automations keep working.
  Corrections are welcome.
- **Choose Vitro (beta) during setup.** Vitro draws your dashboard with Android views instead of a browser. Setup asks
  for the engine and the dashboard to open, and says how much of its first view Vitro can draw. Vitro moved out of
  Labs, to **Settings → Home Assistant & dashboard**. Browser stays the default.
- **Add your own wake word.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The word then
  shows up in Home Assistant next to the four built-in ones. (#3217)
- **Two new panels, both in alpha.** The Shelly Wall Display X1i and the SONOFF NSPanel Pro (Gen 2) install and undo
  in Kiln over USB. Home Assistant can use the Gen 2's two relays and all five Zigbee and Thread radio roles, and both
  relays on the X1i's optional 2-output base. (#3259, #3402, #3450, #3527)
- **Undo in Kiln also puts the S1 Plus's original radio firmware back,** before it hands the panel back to Aqara's
  app. The NSPanel Pro 120 and NSPanel Pro (Gen 2) get this too. (#3450)
- **Switch the wall base's relays on screen while Home Assistant is unreachable.** A tab appears on the right edge when Home
  Assistant stops answering. Pull it out, or tap it, for a switch per relay. It goes away when Home Assistant is back.
  (#3532)
- **Links to Bubble Card pop-ups, Assist, More Info and Home Assistant's editor work from Vitro's cards.** The pop-up
  and the editor open in Home Assistant's frontend. When you're done editing, you're back in Vitro. (#3546)
- **Vitro draws more of your dashboard itself,** so fewer views open in Home Assistant's frontend.
  - **Glance, tiles and entities rows:** last-changed times and hidden states on glance cards, valves, device trackers and
    events as tiles, and rows for thermostats, water heaters, humidifiers, valves, media players, text, dates and times,
    with Home Assistant's own controls. (#3541)
  - **Floorplans** made with picture-elements cards: images, state badges, service buttons and conditional elements,
    with their sizes, colors and transforms. (#3401, #3414, #3492)
  - **View backgrounds:** pictures from your media library, `/local/`, the web or an `image` entity, with Home Assistant's
    size, alignment and scrolling options. They also load once the connection is back. (#3548)
  - **Tiles and areas:** climate fan, preset and swing modes on tiles, and light, fan, cover and switch controls on
    area cards. (#3400, #3382)
  - **Stacks:** `stack-in-card` and `vertical-stack-in-card` with dividers, conditional or filtered cards, fixed rows,
    and more `keep` combinations. (#3494, #3538)
  - **Other cards:** empty-state buttons, grids and glance cards with more than six columns, and more cards with less
    common settings. (#3498, #3453, #3302, #3405, #3407, #3412, #3413, #3415, #3419)
  - **Sidebar:** hold the Home Assistant title or the menu button to open Home Assistant's sidebar editor. (#2833)

### Changed

- **Vitro dashboards open faster on slower panels.** The app compiles Vitro's code ahead of time, and Vitro does less
  layout work. On an NSPanel Pro 120, a heavy test dashboard went from 12.5 to 7.3 seconds. (#3057, #3077, #3081,
  #3202, #3204)
- **Moving between Vitro and Home Assistant's own pages is one smooth step.** A screen in your theme's colors says
  what's opening, and you can cancel. The dashboard comes back to Vitro by itself once Vitro can draw it, never while
  you're editing, and it opens with the cards you just changed. The keyboard closes when you leave the page. (#3466,
  #3491, #3536)
- **Vitro's calendar matches Home Assistant's.** The day and list views look the same, tapping an event shows its
  details, and each calendar has its own color. In the month view, tap a day to open it, or "+N more" to see all of
  that day's events. Events that last several days share rows as in Home Assistant. The card moves to the new day at
  midnight and says when a calendar can't be read. Month views use each language's own formats. (#3495, #3197, #3238,
  #3562)
- **The panel returns to its saved dashboard when the screen times out.** To keep another page on screen, turn off
  **Return to dashboard when idle** in Screen settings. (#3145)
- **Kiln's device pages no longer show the “How complete” rating.** What works on each panel, how to install it and
  reports from other people are still there.

### Fixed

- **The first Home Assistant page after an app update no longer says "Unable to connect".** The app loads that page again
  once its updated helper is ready. (#3572)
- **The dashboard starts faster on a newly installed panel.** The panel now prepares the app for speed in the background,
  a minute or two after Kiln installs it. Before, that only happened with the first update. (#3560)
- **Cards line up with Home Assistant in many more places.** Titles, icons, labels, switches and buttons were often a
  pixel or two off, and so were cards further down a dashboard. This covers tiles, stacks, Mushroom, Bubble Card,
  button-card, Markdown, graphs, media players, weather and the alarm panel. (#2751, #2765, #2841, #3066, #3178,
  #3235, #3298, #3309, #3321, #3326, #3408, #3437, #3501, #3535)
- **Cards under a row or a grid card line up, and older Bubble Card pop-ups no longer spill onto the dashboard.** A view with
  such a pop-up opens in Home Assistant's frontend. (#3542)
- **Hebrew and Arabic dashboards mirror as in Home Assistant.** Cards, More Info, menus, History and Activity run from
  the right, and names, numbers and punctuation stay on the correct side. (#3035, #3056, #3085, #3095, #3110, #3152,
  #3270, #3293, #3294, #3382)
- **More Info, dialogs, History and Activity look and work more like Home Assistant's.** That includes lock and alarm
  code prompts, light, cover and camera controls, target filters, and history that starts at the first recorded state.
  (#2728, #2755, #3015, #3022, #3067, #3069, #3270)
- **Taps do what they do in Home Assistant.** Mushroom cards and chips toggle or open More Info, a partly open cover
  or valve closes, and dragging a list in a calendar or logbook card scrolls the list. (#3505, #3495)
- **Vitro's alert card shows short times in every language,** and valves that can only open or only close react to a tap.
  (#3541)
- **Themes, fonts and card-mod styles look right in more places.** Colors, web fonts, Markdown code and lists, card
  shadows and borders follow Home Assistant, cards in stacks aren't cut off at the edge, and tiles resize with their
  card-mod template. (#2639, #2725, #2732, #3192, #3209, #3307, #3382, #3498, #3538)
- **Cards with blank options or conditions behave.** Blank YAML options keep Home Assistant's defaults, auto-entities
  keeps the rows you set, and conditional cards follow the window's width. Mushroom templates can use `user` and
  `config`. (#2690, #2691, #2703, #3429, #3433, #3453)
- **Area cameras play live, and stalled snapshots recover.** Area cards refresh their picture every 10 seconds, play
  live video if you choose it, and pause off screen. (#3330, #3428)
- **The sidebar, tabs and links work as in Home Assistant.** The sidebar slides open, and it stays shown after a
  restart when Full screen is off. Tabs scroll into view on narrow screens, and relative links open in Vitro. (#2754,
  #2784, #2893, #3398, #3453)
- **Swipe cards stay on the page you picked with `reset_after: 0`,** headings show template braces as you typed them,
  and opening a menu no longer highlights its first action. (#3406, #3416, #3312)
- **A dashboard that stops redrawing after a resize recovers within a few seconds,** on Android 10 and later. (#2954)
- **The Radio page closes outdated backup questions and shows switch errors right away.** Zigbee and Thread role names
  also show in full on narrow screens. (#2769)
- **Copying settings between panels no longer switches the wall base's relays.** (#3532)
- **The settings menu closes when a timer rings or Assist appears.** If you open it again, it stays open.
- **Setup and Settings fit small screens better.** Pages use the full width, long names and values stay whole, the
  first-boot Wi-Fi card scrolls, and the setup steps no longer snap back while you swipe. (#3329)

## [1.2.0-beta.1] - 2026-12-21

**Shards (beta) with official Photos and Intercom, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added

- **Shards (beta): install add-ons from people you trust on the Manage page.** The Photos shard can show a clock over pictures from Home Assistant or an Immich album while the screen is idle. Upload a `.gwp` or paste a link, check who published it, their key and what it uses, then type the code the panel shows. Shards install turned off; the panel's settings and Manage both have a Shards page to turn each on or off or remove it, and a shard installed from a link offers its updates there. Installing needs a Home Assistant administrator signed in on Manage. Shards Glassworks publishes itself show **From Glassworks**, checked against its signing key; one that only claims to be from Glassworks is marked as not signed by it. The first official shard is the **Intercom (beta)**: panels call each other out of the box, encrypted, with no server to set up (they find each other on the network or through Home Assistant, or you pair two by hand), and the panel rings, answers and places SIP calls with a door station or phone system too, with the call's volume on the panel's own volume and − / + on the call, and Home Assistant sees the call, who rang and a ring event, and can call another panel by its name or an extension, answer and hang up through the panel's ESPHome device ([its README](shards/intercom/README.md)).
- **See who's at the door during an Intercom call.** The panel can receive H.264 video from a compatible SIP door station. It sends audio only.
- **Each shard says how it's doing under its name on the Shards page, on the panel and in Manage.** Photos says where its photos come from or why Immich can't be used; Intercom whether it's connected to your SIP server or ready for calls between panels.
- **Install the official Photos and Intercom shards from the Shards page, on the panel or in Manage.** Under Add a shard, Glassworks downloads each one from GitHub, checks it's exactly the copy this version expects, and installs it turned off. A shard your panel can't run says why.
- **Shard SDK (developer preview): developers can build and sign shards.** See [Writing a shard](docs/shards-authoring.md).
- **Shards can use the panel's camera, on panels that have one.** A shard that declares the camera can analyze its frames while it holds it; the camera pane's presence, stills and stream keep working and share the same frames. It's off while the camera's privacy switch is on, and the privacy indicator shows while a shard uses it.
- **Shard settings can pick Home Assistant entities, hold lists, colors and times of day, and show some settings only when another says so (developer preview).** On the panel and in Manage; a shard's button can also say how its work is going on its row (#2491).
- **Shards can follow the panel's screen, presence, voice, keys, dashboard view and player, and wake the screen, show a dashboard view or start a voice turn.** Only the panel's own screen moves, never Home Assistant's state: a shard can't wake a screen Home Assistant turned off, or act while setup, the settings menu or a card is in front.
- **Shards can ship their own images, sounds and data, up to 16 MB (developer preview).** Put them in `src/main/shard/assets` and read them with `ShardContext.assets`; the panel checks every path before it installs one (#2490).
- **The panel, Kiln and the setup page now have draft translations in French, Spanish, Italian and Brazilian Portuguese.**
- **Camera, Zigbee and Thread, Notifications, Assist, Video, Bluetooth proxy, Diagnostics and Music now follow the panel's language, with a draft German translation.**
- **Panel settings and the Manage page now follow your Home Assistant language, with a draft German translation.**
- **Dutch, Polish and Swedish drafts for the panel, Kiln and the /setup page.** Draft translations, reviewed once; corrections are welcome.
- **The panel's own screens can show German (a draft translation): setup, the sign-in and Thread pages, the Device page, updates and overlays, in the Home Assistant profile's language or Android's. What it sends to Home Assistant stays English.**
- **Every panel’s Screen, Camera and Notifications pages offer their Home Assistant blueprints,** not just the Aqara S1’s. (#2832)
- **Holding the Home Assistant title or menu button in Vitro’s sidebar opens Home Assistant’s sidebar editor,** as it does in Home Assistant. Closing the editor returns you to the same page. (#2833)
- **Add your own wake word from a microWakeWord manifest URL.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The panel downloads the model, shows its progress, and offers the word in Home Assistant’s wake word select next to the four built-in ones. (#3217)
- **Alpha support for the Shelly Wall Display X1i, and compact setup screens for square panels.** The 4-inch 720×720 Shelly Wall Display X1i installs and undoes in Kiln over USB without opening the case. Square touch panels use a compact setup layout with a full, scannable QR code. (#3259)

### Changed

- **Choose Vitro (Beta) and a dashboard during setup.** Kiln and the panel show how the opening view should render, Vitro moves out of Labs into Home Assistant & dashboard, and compatible official shards can be installed and enabled in one step.
- **With the next S1 Plus frame bundle, Frame loader progress, errors and recovery steps follow your panel’s language in Settings and Manage.**
- **The Frame loader row on the S1 Plus Device page now follows your panel’s language, including in Manage.**
- **The latest Kiln and setup instructions, the screen wake warning and the GitHub link in About now follow your language.**
- **Kiln now shows translated recovery steps, USB instructions, timing and undo options for each device.**
- **Kiln now uses German device names with the right grammatical case throughout setup.**
- **More of the panel follows your language, with draft German: pane states and messages, the S1's Device page, time zone picker and wall base, and the Manage page's Log sources.** What Home Assistant sees stays English.
- **Device pages no longer show the “How complete” rating or checklist.** Feature support, installation details and Clarity reports remain available.
- **Vitro dashboards open faster on slower panels.** The app compiles the libraries that Vitro’s cards and cameras use ahead of time, and the video player no longer keeps a hidden video surface when nothing plays. On an NSPanel Pro 120, the heavy reference dashboard’s median open went from 12.5 s to 7.3 s. (#3057, #3077)
- **Vitro draws one-line text a little faster.** Names, labels and states no longer measure their text twice; they look the same. (#3081)
- **Panels return to the saved dashboard when the screen times out.** To keep a subview or a page opened by Home Assistant on screen, turn off **Return to dashboard when idle** in Screen settings. (#3145)
- **Vitro does less layout work on slower panels.** When a dashboard keeps missing its frame budget, Vitro groups more cards together, so large dashboards finish building in fewer layout passes. Closing a video or browser surface no longer makes Vitro recheck every card for transparency. (#3202, #3204)

### Fixed

- **The settings menu closes when a timer rings or Assist appears.** If you reopen the menu, it stays open as the timer or Assist updates.
- **On a small screen, the first-boot Wi-Fi card scrolls instead of squeezing its buttons.** A longer translation or a bigger font size no longer shrinks Allow to a thin bar or cuts off the hint under the card.
- **Settings sliders keep their names whole on a narrow screen.** When a name and its value don't fit on one row, the value moves under the name instead of breaking a word (German's "Erfassungsbereich").
- **The Radio page closes outdated backup questions and shows switch errors right away.** After a restart, Cancel leaves the switch waiting so you can pick a role.
- **Vitro’s Shortcut cards keep their default label and icon when you leave those options blank.** An empty description no longer shows “null”.
- **Vitro’s Clock and Date cards use your Home Assistant preferences when you leave the time zone or clock format blank.** A blank Date title also keeps the same spacing as in Home Assistant.
- **Settings gives each page the full width on narrow screens.** Long values leave room for their labels, and Back and Done are easier to tap.
- **Vitro’s code prompts have more room.** Lock and alarm dialogs now match Home Assistant’s header height, Code label size and keypad spacing.
- **Vitro aligns keypad digits, the Code label and button text with Home Assistant in code prompts.**
- **Vitro shows a fade when more keypad rows are available by scrolling in a code prompt.**
- **Vitro’s open menus look closer to Home Assistant.** The focus outline follows the item corners, and the menu button has the same tint in light and dark themes.
- **Vitro aligns icons with wrapped text in Entities cards.** Icons beside timestamps that span three lines no longer sit a pixel too high.
- **Vitro keeps confirmation dialogs centered and highlights the focused button.** The title has more room, and opening a confirmation keeps the panel in full screen.
- **Vitro aligns the search text, magnifier and clear button in the History and Activity filters with Home Assistant.**
- **Vitro centers the brightness slider and its white handle in a light’s More Info view.** The timestamp also stays centered when the window changes size.
- **Vitro centers the Cancel and OK labels in confirmation dialogs.** On screens at 1.5× density, the last letter of OK is no longer clipped.
- **Vitro aligns dashboard menu labels with Home Assistant on screens with fractional scaling.**
- **Vitro now draws Home Assistant’s subtle shadow along the top edge of More Info bottom sheets.**
- **Vitro lines up script status, queue counts and button icons with Home Assistant in More Info.**
- **Vitro centers the switches and On and Off buttons in More Info more precisely on high-density screens.**
- **Vitro centers dashboard sections and aligns tile state labels with Home Assistant on screens with fractional scaling.**
- **Vitro opens Assist even if the panel’s voice settings don’t arrive.** If Assist is already busy, you can type instead of starting a second microphone session.
- **Vitro keeps Picture Glance images in color when the camera setting is blank.**
- **Radio setup and Settings show full Zigbee and Thread role names on narrow screens.** Roles move to separate rows when a label needs more room. (#2769)
- **Vitro uses Home Assistant’s default entity names.** A tile labeled “Thermostat” in Home Assistant no longer gains a “Living Room” prefix unless the entity’s name includes its device. (#2734)
- **Vitro’s sidebar now slides open and closed.** The dock labels fade in as the sidebar expands, and the sidebar opens and closes immediately when you turn off animations. (#2784)
- **Dashboard tabs match Home Assistant on narrow screens.** The selected tab scrolls into view when a dashboard opens, the arrows at either end of the tab bar are larger, and on 1.5× screens labels and selection bars no longer drift to the right. (#2754, #2759, #2761)
- **Vitro handles blank YAML options on more dashboard cards.** Statistic keeps the sensor’s unit, Webpage keeps its default height and permissions, Auto-Entities shows matching rows, Area, Gauge and cover tiles keep their default colors, and Mini Media Player shows album art behind its controls when `artwork:` is blank. (#2690, #2691)
- **Vitro keeps the rows or cards you set inside Auto-Entities.** Filter results no longer replace an explicit list in the inner card. (#2703)
- **Layout-card grids with a fixed `minmax()` maximum share the width as in Home Assistant.** Columns such as `minmax(100px, 300px)` no longer always take the maximum and overflow the card. (#2813)
- **Vitro keeps late-loading content visible in fixed-height dashboard cards.** Chart legends can appear after the card loads without getting clipped. (#2692)
- **Markdown and card-mod styles follow Home Assistant more closely.** Rules marked `!important` take priority, named colors such as `green` and `rebeccapurple` show the same colors, card-mod styles reach only the cards they match, and widths that mix percentages and fixed lengths in `calc()` adjust when the card resizes. (#2639, #2716, #2725, #2729, #2732)
- **Vitro uses more of your theme’s fonts.** On Android 10 and later, a font that comes in separate files for different scripts can use the matching file for each script. Cached dashboard fonts are shown while Vitro checks the server for a newer version. (#2630, #2635)
- **History and Activity filters match Home Assistant’s colors.** In the Add target picker, light icons reflect their brightness and color, the Search hint is easier to tell from typed text, the menu outline follows the theme on wide screens, and “Change sources” is easier to read in dark mode. (#2728, #2731, #2755)
- **More Info lines up with Home Assistant in more places.** Timer fields and buttons sit at the right height on smaller screens, number helper names sit closer to their timestamp, media artwork has its soft shadow again, and “Unavailable” shows in full on small media covers. (#2700, #2713, #2718, #2776)
- **Mushroom cards line up with Home Assistant on 1.5× screens.** Symbols and badges on vertical cards, media player buttons and icons, and the select card’s value, arrow and fill now sit where Home Assistant puts them. (#2765, #2770, #2788, #2791, #2793, #2803)
- **More cards line up with Home Assistant when a column ends between pixels.** This covers Clock Weather forecasts and today’s temperature ring, Statistics graph labels, tile labels and brightness handles, centered button-card icons, heading arrows, area pictures, Entity card icons, Entities card switches and the vertical Discovered devices, Repairs and Updates tiles. (#2694, #2748, #2751, #2752, #2756, #2762, #2771, #2799, #2801, #2807)
- **Turning off Hide sidebar brings the sidebar back,** also on panels that hid it before this update. A sidebar you hid yourself in Home Assistant stays hidden. (#2893)
- **Vitro’s sidebar marks the selected page with the same tint as Home Assistant.** (#2850)
- **Vitro draws a card title in Hebrew or Arabic on an English dashboard from the card’s left edge,** as Home Assistant does, instead of against the right edge. (#2838)
- **Cards in a horizontal stack and Glance cards line up with Home Assistant.** Stacked cards no longer sit a pixel off at some widths, Glance icons are no longer clipped in narrow columns, and Glance names and states start and are cut off where Home Assistant puts them. (#2841, #2950)
- **A vacuum’s “No areas mapped” view in Vitro is laid out like Home Assistant’s.** (#2916)
- **Vitro’s To-do list on Home Assistant before 2026.12 cuts long items and due times at the card edge,** as Home Assistant does, instead of adding “…” or wrapping. (#2942)
- **Vitro keeps a button’s width when it switches between an icon and a spinner,** such as a camera’s Talk button while it connects. (#2930)
- **Vitro gets its window drawing again when Android 10 or later stops showing it after a resize.** A dashboard that froze on its last picture redraws within a few seconds. (#2954)
- **On edge-to-edge screens, Vitro’s sidebar, dashboard header and cards, and History and Logbook panels stay clear of the status bar, display cutouts and the navigation bar,** as Home Assistant’s do. (#2960, #2973, #2975)
- **Vitro’s tile names and states start where Home Assistant draws them on 1.5× screens.** (#2965)
- **Vitro’s weather card shows a 0° high or low on Home Assistant 2026.11 and later.** A forecast whose high or low is exactly 0° keeps it, as Home Assistant shows it. (#2966)
- **On a slow panel, the first More Info opened from a web-drawn card no longer fills a large screen as a bottom sheet.** It opens as Home Assistant’s centered dialog, at the window’s size. (#2970)
- **Vitro draws Home Assistant 2026.12.2’s updated cover, camera and media details.** That covers the cover dialog’s handle and arrows, a camera’s More Info filling the phone sheet with its picture, the camera placeholder and Live badge, and the narrow media card’s Pause button at full size. (#3015)
- **Vitro’s Activity panel matches Home Assistant more closely.** On the wide layout, event times and later days’ rows no longer sit a pixel above or below Home Assistant’s, and the arrow between a name and its state is dimmed instead of as dark as the text. (#3022, #3048)
- **Vitro draws the alarm panel’s state chip at Home Assistant’s width.** In narrow cards the chip no longer runs a pixel further past the card. (#3054)
- **Vitro mirrors the dashboard, More Info and more cards in right-to-left languages, as Home Assistant does.** In Hebrew and Arabic, sections start on the right, tiles show their icon on the right, and entity rows put the toggle on the left. Rows with sliders, dropdowns and buttons, tile features, and the weather, to-do, glance, alarm panel and bar cards run from the right. More Info’s header buttons, thermostat ± controls, cover buttons and select menus, and the weather and light dialogs, follow the right-to-left order too. (#3056, #3085, #3095, #3110)
- **A Hebrew or Arabic name in an English dashboard starts at the left, as in Home Assistant.** Tile, entities, Mushroom and other names no longer sit against the right edge, card titles in a Hebrew dashboard sit at the right again, and a long Hebrew name cut short keeps its end. (#3035)
- **Hebrew and Arabic titles sit where Home Assistant draws them.** A Hebrew More Info title no longer sits a few pixels low with its last letter cut, an entities card with a Hebrew title keeps Home Assistant’s header height, and an Arabic glance card title no longer draws a few pixels high. (#3076, #3094, #3123)
- **Menu values with a modifier letter read as in Home Assistant in right-to-left languages.** A select value such as “Autoˆ” puts the modifier letter where Home Assistant does in Hebrew and Arabic. (#3131)
- **Vitro’s alarm panel card and alarm More Info match Home Assistant.** The chip shows Home Assistant’s shield icon while the alarm arms or disarms, and the arm buttons are Home Assistant’s width. The title, chip label, code label and keypad digits sit on Home Assistant’s rows, the code field’s line is one pixel thick, and the More Info mode labels no longer sit high in their buttons. (#3066, #3067, #3080, #3129)
- **Vitro’s History and Activity panels line up with Home Assistant.** Two-line rows on the wide Activity panel, and narrow rows and later days’ headers, no longer sit a pixel low. The “No results found” heading and “Change sources” button sit on Home Assistant’s rows. (#3069, #3114, #3125, #3146)
- **Vitro draws the letters of one-line labels at Home Assistant’s subpixel positions,** so labels like “Add target” no longer have letters shifted by a fraction of a pixel. (#3034)
- **Vitro draws a few theme colors as Home Assistant does.** The calendar’s Today button and the entities card’s Run button use Home Assistant’s blue in light mode, a loading tile’s placeholder bar is Home Assistant’s grey, and the camera’s “enhanced by cloud” tag follows a theme that sets only a primary color. (#3084, #3130)
- **A scene’s Activate button and an event entity’s row line up with Home Assistant’s.** The Activate label and the event’s time and type no longer sit a few pixels low. (#3120, #3126)
- **More cards mirror in right-to-left languages, as in Home Assistant.** In Hebrew and Arabic, Mushroom chips and the Mushroom select, media player and climate cards now run from the right. So do mini-media-player, clock-weather-card, heading badges and the calendar card’s month view. History graphs put the value axis and timeline names on the right and graph legends start on the right, while time still runs left to right. More Info’s timer actions and presets start on the right. A shortened English name or number keeps its rightmost characters beside the ellipsis. Mushroom climate’s horizontal mode buttons sit at the end edge in either direction. (#3152, #3158, #3161, #3167, #3174, #3176, #3180, #3194, #3196, #3206, #3222, #3224, #3279)
- **Hebrew and Arabic text matches Home Assistant more closely.** Hebrew to-do items wrap like Home Assistant’s, and relative times such as two-week due dates use its Hebrew wording. Arabic names use the same font as the web dashboard, and a smaller unit after an Arabic name no longer adds height to the line. (#3151, #3155, #3168, #3237)
- **Calendar cards use each language’s own formats.** The month view’s “+N more” links follow each language’s format in all 35 FullCalendar locales that format them, such as German `+ weitere 2`, Japanese `他 2 件` and Russian `+ ещё 2`. Persian calendars show Solar Hijri day numbers. (#3197, #3238)
- **Activity and glance cards follow the dashboard’s text size and line up with Home Assistant.** With a larger theme text size, Activity rows, day headers, More Info’s Activity times and the empty logbook message grow with the rest of the dashboard. Glance cards scale too. They keep names, icons and values aligned when a heading wraps or several cards stack, and their titles sit at Home Assistant’s height. (#3148, #3177, #3181, #3210)
- **History and Activity line up with Home Assistant.** Two-line sources and missing entities sit at the right height. Battery sensors in the sources list show their level instead of a question mark. Logbook times and arrows stay level when entries wrap. (#3159, #3163, #3193)
- **More of Vitro’s controls sit exactly where Home Assistant draws them.** The °C beside climate More Info’s big number, the open, stop and close buttons on cover tiles, centered one-line labels on vertical Mushroom and climate cards, and mini-media-player’s icon and wrapped track title no longer sit a pixel off. Light tile color controls keep the selected hue bright with the saturation marker on its track, and More Info’s timer presets use Home Assistant’s softer label color. (#3137, #3178, #3241, #3258, #3278, #3281)
- **Panel views and wide dashboards keep Home Assistant’s layout.** A card-mod card on a panel view keeps its spacing and text colors. Mushroom cards inside a panel’s mod-card wrapper stay square and borderless. Short headings no longer stretch cards across an empty sidebar. (#3231, #3262, #3265)
- **Markdown cards show inline code on a padded, rounded background.** On narrow cards, the code and its punctuation wrap together as they do in Home Assistant. (#3192)
- **Vitro handles an invalid primary text color in a theme as Home Assistant does.** A circular reference uses the page’s fallback color. A value such as `banana` makes text black, including on dark cards. (#3154)
- **An Entities card shows the right controls for each cover.** Blinds, curtains and doors show the controls they support, including tilt. Auto-entities views that list covers stay in Vitro. (#3208)
- **Web fonts respect CSS `unicode-range` on Android 10 and later, even when a font file has extra glyphs.** A font declared for one script no longer replaces characters outside its range. Android 6–9 panels keep the single-face fallback. (#3209)
- **A shard using the camera no longer gets frames from a replaced stream.** Frames and status events from the camera’s previous rate no longer reach the shard’s analyzer or switch the privacy indicator. (#3250)

## [1.1.8] - 2026-12-15

**Vitro can talk through two-way cameras, cancel running scripts and filter Activity by what triggered it.**

### Added
- **Vitro can talk through a two-way camera from More Info,** on cameras that stream over WebRTC. *Start talking*
  shows under the picture and needs microphone access. A level meter moves while you speak, and talking stops when the
  panel is muted or you close the sheet. On short screens the picture fits above the button.
- **Camera More Info opens Home Assistant's player for one-way cameras and stills,** with zoom, fullscreen and sound
  controls where the camera has them. A badge shows the stream that is playing: tap it for the connection details,
  and swipe down to close them.
- **Scripts can be run and cancelled from Vitro's More Info,** which shows how many runs are active or queued.
- **On wide screens, History and Activity in Vitro filter by integration,** and Activity also by the person,
  automation or script that triggered an event.
- **Kiln can download this browser's ADB key** (`adbkey.pub` and the private `adbkey`) for adb on a computer, without
  showing the private key on screen.

### Changed
- **Vitro pauses browser cards scrolled out of view** and resumes them as they come back, with the latest Home
  Assistant state.
- **On Home Assistant before 2026.12, Vitro shows saved cover positions** and opens Home Assistant's own controls for
  blinds that tilt.
- **Kiln has one Undo on panels without a factory reset** (Shelly Wall Display XL, SONOFF NSPanel Pro 120 and
  lululemon Studio Mirror 1.1). If the panel won't start, *Restore boot only* is on the *Remove Glassworks* step.
- **Kiln offers the backup download as soon as it saves the partitions,** and checks for a different panel before
  Setup changes anything, offering that panel's setup instead.
- **Kiln's reports ask "How can we reach you?" instead of for a GitHub username:** an email, a Discord name or
  nothing. The report says how to follow it, and you can email it to hi@glassworks.dev to stay anonymous.

### Fixed
- **Switching Screen mode to Always in Home Assistant wakes the panel and keeps it awake.** You can still turn the
  screen off yourself.
- **More Info in Vitro no longer drops back to the dashboard** while Home Assistant is still opening the dialog.
- **Vitro keeps More Info and its controls on screen** when you rotate the device or resize the window.
- **Vitro keeps the light’s brightness slider, power button and timestamp aligned with Home Assistant when the window changes size.**
- **Vitro dims the dashboard like Home Assistant when you open More Info.** The backdrop follows your theme and fades smoothly when you close the sheet or dialog.
- **Vitro aligns the vacuum’s Clean areas dialog with Home Assistant.** The area cards and Start cleaning button now fit the same height at 1.5× density.
- **Vitro shows the camera menu in More Info.** Choosing Download snapshot explains that Glassworks can't save
  snapshots.
- **Vitro keeps the camera menu clear of the screen edge.** The menu button and focused action are highlighted while the menu is open.
- **Changing the color of a very dim RGB light keeps it on** at the same brightness.
- **Mushroom title and chip cards skip blank fields:** no empty title lines, no placeholder chips before their state
  arrives, and an empty label leaves the icon on its own.
- **Screen readers hear Turn on and Turn off in More Info as buttons,** and no longer call the active one selected.
- **In right-to-left languages, climate menus keep the right end of a cut-off label,** with the ellipsis on the left.
- **The History tab in Vitro's More Info has a back arrow,** as in Home Assistant, and Back returns to the controls.
- **Vitro matches Home Assistant in smaller details:** heating and cooling shading in climate history and statistics
  graphs, shopping and to-do list checkmarks, the dashboard toolbar buttons and menu icon spacing, the light group hue
  track and color wheel, the headers, date range and Sources search in History and Activity, the camera stream badge
  (its border, and keyboard focus without a gray box) and connection details, and the vacuum's buttons on tall sheets.
- **Kiln patches boot images whose ramdisk ends in 1 to 3 padding bytes,** on Install and Undo. If it can't read a
  boot image, the Stopped screen offers a private diagnostic ZIP.

## [1.1.5] - 2026-12-13

**Vitro follows your Home Assistant theme and draws the sidebar, dashboard title, tabs and menus natively.**

### Added
- **Network ADB, off unless you turn it on.** On a rooted panel, Manage → Security can open ADB over the network
  on port 5556 for 30 minutes, an hour, 8 hours, a day or until you turn it off. Only a Home Assistant admin can
  turn it on, it needs an approved computer key, and it shows the time left and a Disable button. It also lets you
  approve computers that connect over the network. It comes with frame update 1.1.5, released alongside; until
  the panel has it, the card says *Update needed*.
- **Vitro follows your Home Assistant profile's theme:** light or dark mode, and the primary and accent colors you
  picked.
- **Vitro draws Home Assistant's sidebar** in your panel order: as icons on medium screens, and as a drawer on narrow
  ones.
- **Vitro shows the dashboard's title, scrolling view tabs, actions and overflow menu** when Full screen is off, and
  opens Assist from the toolbar.
- **Light tiles in Vitro can change hue and saturation,** and a group's color dialog lets you adjust each light in
  it. Picking a color keeps a dim light dim, and on RGB lights black or dim values you type stay as typed.
- **History and Activity in Vitro use the sources and filters you saved in Home Assistant** and save your changes back
  to it. On wide screens you can filter them by entity type and device class.

### Changed
- **Vitro's More Info matches Home Assistant's for more devices:** separate On and Off buttons for lights and fans in
  an unknown state, the climate dialog's supported temperature controls and long menu labels, fan speeds and timers on
  short and tall panels, and Start cleaning next to the vacuum's area list.
- **Switching dashboards in Vitro keeps the current one in view** under the loading bar.
- **Assist shortcuts and buttons keep Vitro dashboards native** and use the panel's voice assistant when there is one.
- **Kiln warns before it connects to an S1 Plus from batch 2023-W16** (marked 1623 on the board), which it may not
  be able to flash.
- **Kiln reconnects if USB ADB restarts on the Settings screen,** and app setup can no longer hang on *Installing
  Glassworks*.
- **Kiln can install more devices, as alpha:** the SONOFF NSPanel Pro 120 and the lululemon Studio Mirror 1.1, with
  wiring and pad-bridge drawings. Owners can share screenshots, files and diagnostics with an engineer through Remote
  Bench.

### Fixed
- **Vitro's area cards include sensors and alerts from child devices** that take their parent's area.
- **In Vitro's cover dialog, a late error from an earlier command no longer clears the position you just asked for.**
- **Vitro keeps Activity on the current connection after Home Assistant reconnects.**
- **Vitro's sidebar menu button keeps keyboard focus** when the sidebar's rows refresh.
- **Vitro matches Home Assistant in smaller details:** the Add target picker (integration icons, names for unnamed
  devices, tree branches, right-to-left indents, sheet spacing), the Sources pane in History and Activity (checkboxes,
  entity groups, search field and filters), their titles on wide screens, and control sizes in compact More Info.

## [1.1.4] - 2026-12-12

**Vitro draws History, Activity and more of the Home panel natively, and matches Home Assistant's More Info for locks, fans, media players and switches.**

### Added
- **Vitro draws History and Activity natively:** History's charts, date range, sources pane and Add target
  picker, and Activity as a timeline or a list.
- **More of the Home panel opens natively in Vitro:** the Climate, Security and Maintenance pages, and the Media
  players, Other devices and area views. Admins still get Home Assistant's Edit area and Assign area dialogs.
- **Vitro's More Info matches Home Assistant's for more devices:** locks (code prompt and Open door confirmation),
  fans, media players (artwork, progress, volume, source and sound mode), switches, input booleans and sirens.
- **Sections views with sidebar tabs open natively in Vitro.**
- **About asks, once and quietly, for a star on GitHub.**

### Fixed
- **Home Assistant remembers skipped frame updates when Glassworks restarts.**
- **Custom camera cards that reach their add-on through Home Assistant's ingress** (like scrypted-camera-card) load in
  Vitro and keep a live connection.
- **Vitro matches Home Assistant in smaller details:** parent device names, right-to-left separators, the vacuum's
  Clean areas spacing, and empty states in panel views.

### Changed
- **Kiln and glassworks.dev were redesigned:** direct APK downloads, guided setup, backup recovery, and a way to report
  a problem from any step.

## [1.1.3] - 2026-12-11

**Vitro draws climate and light More Info as Home Assistant's own dialogs, and opening a page in Home Assistant no longer looks like a restart.**

### Fixed
- **Opening a page in Home Assistant's frontend no longer looks like the app restarting.** With Vitro on, the dashboard
  stays on screen and says "Opening in Home Assistant" until the page is ready, then fades into it, and back again.
- **With Vitro on, a notification's view that Home Assistant's frontend draws keeps your dashboard on screen** while it
  loads, instead of "Connecting to Home Assistant".
- **A camera with two-way audio opens Home Assistant's own More Info dialog,** so its microphone button is there.

### Added
- **Vitro draws a climate's More Info as Home Assistant's own dialog:** the fan, swing and preset menus, target
  humidity, and Home Assistant's sizes and words in your language.
- **Vitro draws a light's More Info as Home Assistant's own dialog:** the brightness slider, color and color
  temperature, favorite colors and the effect menu.
- **With Vitro on, a robot vacuum that cleans by area opens Vitro's own More Info,** with Home Assistant's "Clean areas"
  view to pick rooms and start cleaning them.
- **Vitro draws Home Assistant's Lights page natively** when you open it from the Home panel's Lights summary.
- **Vitro draws the tile card's trend graph feature natively.**
- **With Vitro on, a custom camera card's talk button can use the panel's microphone,** as it can on Home Assistant's
  own page.

## [1.1.2] - 2026-12-10

**Fixes the dashboard stuck on "Unable to connect to Home Assistant", and Vitro's Home summaries open again.**

### Fixed
- **The dashboard no longer gets stuck on "Unable to connect to Home Assistant" after signing in.** If GeckoView kept
  the app's helper installed but never started it (#1890, seen on a Galaxy Tab S6), the dashboard never got the
  panel's sign-in. The app now notices, starts the helper again and reloads the page. The cause was the app
  restarting itself during setup, right after it installed the helper, before GeckoView had saved it; the restart
  now waits a moment for that.
- **Vitro: the Home panel's summaries no longer open an empty "New section" page.** In 1.1.1, tapping Lights, Climate,
  Security or Maintenance on the Home panel Vitro draws opened an empty "New section" page with no way back. They now
  open Home Assistant's own page, and Back or Home Assistant's back arrow returns to the Home panel.
- **Vitro entities rows with an option left empty.** A button row with an empty `action_name` shows "Run" instead of
  "null", and a weblink row with an empty `name` or `icon` shows no name or no icon, as Home Assistant does.
- **Vitro: scenes and light, switch or cover groups open Vitro's own More Info.** Their members show as tiles under
  the controls, as in Home Assistant's dialog, instead of the dialog opening in Home Assistant's page. A group with a
  light in color mode still opens Home Assistant's dialog, until Vitro draws the color control.

### Added
- **Vitro draws more history graphs natively.** A history graph with `label_position: below` or
  `split_device_classes: true` is drawn natively now, the way Home Assistant's History panel draws its charts.

## [1.1.1] - 2026-12-10

**Vitro fixes: Home Assistant's Home panel draws natively on a new install and at `/home`, plus picture, island card and calendar fixes.**

### Fixed
- **Vitro draws Home Assistant's Home panel on a new install and at `/home`.** When Overview has no saved config, or
  the panel is set to open `/home`, Vitro now draws the Home panel itself instead of handing it to Home Assistant's
  frontend. On a new Home Assistant with nothing set up, it draws the welcome too, and its Add new device button opens
  Home Assistant's integrations page, where Add integration finishes the job.
- **Vitro pictures.** A picture that redirects through another site back to Home Assistant no longer gets the panel's
  token. Big pictures waiting their turn no longer get stuck behind other loading pictures. A Mushroom template card's
  picture that failed to load is asked for again a minute later, instead of staying an icon until the card is rebuilt.
- **Vitro island cards.** Reload dashboard tries a crashing island card once more. If it keeps crashing, its view stays
  on Home Assistant's frontend until the app restarts, so a scheduled reload can't keep crashing it.
- **Vitro calendar.** On a calendar card 870 px or wider, Vitro draws Home Assistant's desktop month: the toolbar on one
  row, each timed event with its time and title, and multi-day events as one bar.
- **Vitro mini-media-player.** A theme's negative overlay stop now fades as the browser draws it.

## [1.1.0] - 2026-12-10

**Introducing Vitro (experimental native Home Assistant dashboard renderer in Settings → Labs), AirPlay audio, Video & FCast casting, post-quantum frame updates, and faster startups.**

Everything since 1.0.0 — including the 1.0.9 beta pre-release and every Vitro improvement since — in one release.

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Draws your existing Home Assistant
  dashboards directly with Android views instead of a browser — off by default, with an automatic crash guard back to
  GeckoView. See [Try Vitro](docs/vitro.md) and the [Vitro compatibility check](https://www.glassworks.dev/blueprints#vitro-check).
  - **Built-in Home dashboard (`/home`):** draws the starting screen and Home overview (areas, favorites, summaries
    with today's energy, shortcuts and administrator tiles) natively; an empty home's welcome with the Add new device
    button, and the panel's other views, still open in Home Assistant's frontend.
  - **46 built-in HA cards, 15 tile features and 31 popular HACS cards natively:** every Mushroom card but the update
    card, `mini-media-player`, `bar-card`, `clock-weather-card` (when `sections.header.animated_icons` is `false` or
    the header is hidden), `custom:mod-card`, `custom:button-card`, Bubble Card's buttons and separators,
    `mini-graph-card`, `modern-circular-gauge`, `weather-card`, `swipe-card`, `auto-entities`, `stack-in-card`,
    `vertical-stack-in-card` and `layout-card`, plus sections headers/sidebars, column-count visibility, entities card
    buttons/graph/picture headers and footers, weather More Info and hourly/twice-daily forecasts, `data:` pictures,
    native SVG pictures by URL, heading button badges, themes, custom fonts and native WebRTC/HLS/MJPEG cameras.
  - **Automatic fallback:** unrecognized custom cards run in small isolated loopback browser islands, and unsupported
    views (such as maps) open in Home Assistant's frontend. **Settings → Labs** and Manage show how each view draws.
- **AirPlay audio and What's playing audio halo.** Turn on **AirPlay** (AirPlay 1) under **Settings → Panes → Music**
  to stream from iPhones, iPads and Macs alongside Sendspin, and turn on **Show what's playing** for a pull-up
  bottom-edge audio halo with track progress, artwork, volume and remote controls ([AirPlay guide](docs/airplay.md)).
- **Video pane (alpha) and FCast casting.** Turn on **Settings → Panes → Video** to play video or audio links from
  Home Assistant (`play_media` action) full screen or in the audio halo, or turn on **FCast** to cast from phones
  using Grayjay or FCast senders ([Video guide](docs/video.md)).
- **Live screen rotation, manual brightness slider, and Thermal status.** Rotate the display live under
  **Screen → Rotation** (or via Home Assistant's **Screen rotation** select), adjust fixed brightness under **Screen**
  when Auto brightness is off, and enable the **Thermal status** diagnostic entity in Home Assistant.

### Changed
- **The Beta channel takes SemVer betas like `1.1.0-beta.1`.** 1.0.9 and earlier skip them.
- **Ready for post-quantum hybrid frame updates.** The app installs dual-signed (Ed25519 + SLH-DSA) frame updates, and
  fresh Kiln installs require both signatures.
- **Faster startup and smoother page switches.** Opening another dashboard keeps the current view visible under a thin
  loading bar, background panes wait until the first draw, Android verifies updates once at install with AOT start
  profiles, and the S1 compiles the app's start path in the background after each update (with the frame bundle).
- **Timers follow your Assist look and theme surfaces,** with a single-edge countdown beam (or tinted Orb) docked at
  the top center by default.
- **Music pane switches reorganized:** Home Assistant's Sendspin switch is now **Sendspin**, a new **Music** switch
  toggles the whole Music pane (AirPlay included), and the status sensor is **Sendspin status** (same entity IDs).
- **S1 radio repeater modes and Zigbee2MQTT are out of beta.** Zigbee/Thread repeaters drop their β tag and the
  Silicon Labs select option is now *Silicon Labs 8.2.2 (EZSP 18, Zigbee2MQTT)*.
- **Kiln Undo factory-reset and settings polish:** Kiln Undo offers **Reset to Aqara factory settings**, and Aqara's
  settings shortcut moved to **S1 Plus**.
- **More dashboards stay native and leaner in Vitro:** generated dashboards sort names with ICU numeric collation as
  Home Assistant does, ignored YAML keys no longer force a web fallback, section titles / entity-filter conditions /
  logbook targets draw natively, image caches trim under memory pressure, and Reload resets crash-fallback views.

### Fixed
- **Vitro parity and rendering fixes:** duration sensors, thermostat current temperature (`19 °C`), locale-aware
  percent spacing, non-breaking units, RTL sliders and wrapped text, empty YAML options no longer showing `"null"`,
  More Info state words / returning-from-unavailable controls / Activity sections, sections window-resize reflow,
  picture-entity / shortcut / alert / toggle-group / compact area sizing, late island backgrounds/icons and width
  stability, `mini-media-player` overlay color variables and null source menu, looping `button-card` templates, graph
  error alerts, and large-install Home updates tile counts.
- **Pictures in Vitro:** SVG pictures by URL draw natively (falling back cleanly if unsupported), images over 12 MB
  and URLs with whitespace / `//host/…` / `https:/host/…` / leading-space `data:` load as in Home Assistant, very
  large pictures no longer block others, and failing pictures retry at most once a minute.
- **Full-screen subviews keep their back arrow,** in both the web view and Vitro, so panels can always leave a subview.
- **`--es open` accepts Home Assistant paths** (such as `/history` or `/logbook`) with Vitro on or off.
- **Calmer setup screens on Android 6 and 7 with animations off.**

## [1.0.9] - 2026-12-07

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Vitro draws your Home Assistant
  dashboards with the panel's own views instead of a browser. It's meant for low-power panels, where the browser is
  the heaviest thing running. It's off by default. Whatever it can't draw the way Home Assistant does falls back to
  the web engine, and if the app keeps crashing with Vitro on, it turns Vitro off by itself and says why. See
  [Try Vitro](docs/vitro.md).
  - It draws 40 of Home Assistant's built-in card types and many popular HACS cards natively, including most of
    Mushroom, Bubble Card's buttons and separators, button-card, mini-graph-card, auto-entities, swipe-card,
    stack-in-card, vertical-stack-in-card and layout-card, with your themes, fonts and the card-mod styles it can draw.
  - A custom card it can't draw shows in a small browser view of its own, and a view it can't draw, such as one with
    a map, opens in Home Assistant's frontend.
  - Tapping an entity opens a native More Info dialog for lights, climate, covers, fans, locks, timers, automations,
    media players, vacuums, updates, sensors and more.
  - Live cameras play over WebRTC, as Home Assistant does, with HLS and MJPEG when WebRTC isn't there.
  - It follows Home Assistant 2026.12, and keeps an older Home Assistant's look where the two differ.
  - **Settings → Labs** and the Manage page's Engine tile show how each view is drawn: all natively, with some cards
    in browser views, or by Home Assistant's frontend.
  - Paste a dashboard into the [Vitro compatibility check](https://www.glassworks.dev/blueprints#vitro-check) to see
    which cards it draws natively.
- **What's playing can show on the dashboard.** Turn on **Show what's playing** under **Settings → Panes → Music**
  (or its new switch in Home Assistant), and the bottom edge of the screen glows softly in your theme's colors while
  Music Assistant or AirPlay plays. When a track starts, a small card rises above the glow for a few seconds with the
  title, the artist and the cover; drag the tab in the middle of the glow up to see the track, its progress and the
  volume (Music Assistant's own for the panel while it plays, so it matches Music Assistant), with Play, Pause, Previous and Next for Music Assistant (and for AirPlay when the device playing
  offers its remote control). The dashboard stays usable everywhere else,
  Close hides it until the next track, and it leaves a few seconds after the music stops. It's off by default, so music playing through the whole house doesn't change your
  dashboard unless you ask.
- **The panel can play a video or audio link from Home Assistant.** Turn on the new **Video** pane under
  **Settings → Panes → Video**, then call the panel's `play_media` action from a script or automation. A video plays
  full screen with touch controls in the colors of your theme, and a link with no picture plays as a soft glow
  along the bottom edge that you can pull up for its controls. Close stops it, and a **Video** sensor tells Home Assistant whether it's playing, paused or idle. It's off by
  default and in alpha; see the [Video guide](docs/video.md).
- **Phones can cast videos and music to the panel.** Turn on **FCast** under **Settings → Panes → Video**, or with the
  new **FCast** switch in Home Assistant (enable the entity first), and Grayjay and FCast's sender apps list the panel.
  What you cast plays in the Video player, and your phone keeps control of pause, seeking, speed and its own volume.
  It's off by default, and while it's on anyone on your network can cast; see [Cast from a phone](docs/video.md#cast-from-a-phone-fcast).
- **The panel can be an AirPlay speaker.** Turn on **AirPlay** under **Settings → Panes → Music**, or with the new
  **AirPlay** switch in Home Assistant (enable the entity first), and iPhones, iPads and Macs list the panel in their AirPlay menu. It's off by
  default. Whichever starts playing last has the speaker: while AirPlay plays, the Music Assistant player goes quiet
  and stays in sync with its group, and the other way round. AirPlay 1 for now; see the [AirPlay guide](docs/airplay.md).
- **Configurable screen rotation.** Pick **Default**, **Landscape**, **Landscape (flipped)**, **Portrait**, or
  **Portrait (flipped)** under **Screen → Rotation** on the panel or the Manage page to rotate the display live without
  restarting. A matching **Screen rotation** select entity is also available in Home Assistant (disabled by default).
- **Manual brightness slider.** Turning **Auto brightness** off under **Screen** now reveals a **Brightness** slider
  right on the panel and the Manage page so you can set a fixed brightness without using Home Assistant.
- **Thermal status in Home Assistant.** A new diagnostic entity, **Thermal status**, says when Android slows the panel
  down to cool it (`none`, `light`, `moderate`, up to `shutdown`). It's off until you turn it on in the device page.

### Changed
- **Timers follow your Assist look and theme surfaces.** With **Edge glow** picked on the **Appearance** page (the
  default), running timers now show a single-edge countdown beam alongside compact theme-tinted glass pills, break out
  around all four edges in amber for the last 10 seconds, and finish with a full-perimeter theme glow and floating
  caption that keeps your dashboard in view. Switching **Assist** to **Orb** keeps the circular rings and full-screen
  orb completion stage, now with glass tinted to each theme's background.
- **Timers start at the top center by default.** New panels dock running timers at the top center so the top edge
  belongs to timers and the bottom edge stays clear. If you already dragged your timers somewhere else, they stay
  where you put them.
- **A new Music switch covers the whole Music pane.** Home Assistant's **Music Assistant player (Sendspin)** switch
  is now called **Sendspin**, and still turns the Music Assistant player on and off. A new **Music** switch turns the
  whole Music pane on and off, AirPlay included. The status sensor is now called **Sendspin status**. Both keep their
  entity IDs, so automations and dashboards keep working.
- **New installs take only frame updates with both signatures.** A panel installed with Kiln from now on checks
  every frame update for the current signature and a post-quantum one, and refuses an update that has only the
  first. Comes with Kiln.
- **Ready for post-quantum frame updates.** The app installs frame updates that carry a post-quantum signature
  alongside the current one. Frame updates from now on need this version of the app.
- **Undo can factory-reset the panel for you.** Kiln's Undo now starts on **Keep your settings**, which brings back
  Aqara's apps with your Wi-Fi and settings. **Reset to Aqara factory settings** first brings back Aqara's apps and removes
  Glassworks when Android is running, then restores the original software and has the panel erase itself on its next
  start, so it comes back to Aqara's setup with nothing to do on the screen. It still works if Android no longer starts. Comes with Kiln; the panel needs no update.
- **Aqara settings moved to the S1 Plus page.** The shortcut to Aqara's own settings app now lives under **S1 Plus** instead of **Screen**.
- **The radio's repeater modes and Zigbee2MQTT are no longer experimental.** The Zigbee and Thread repeaters lose their
  β tag on the panel and in Kiln, and the Silicon Labs choice of the **Zigbee stack** select is now named
  *Silicon Labs 8.2.2 (EZSP 18, Zigbee2MQTT)*. If an automation picks it by its old name, change it to the new one.
- **Changing pages keeps the current page on screen.** Opening another dashboard or page now leaves the one you're
  on in place, with a thin loading bar along the top edge until the new one is ready, the way a browser does, instead
  of the startup screen. A page that's ready right away, such as another view of the same dashboard, shows no bar at
  all. The startup screen still covers the panel for the first load, signing in, and when Home Assistant can't be
  reached.
- **The dashboard shows sooner after the panel starts.** The panel now waits to start its voice assistant, music
  player, wall base and ESPHome device until the dashboard starts to show, or the setup screen does, so they no
  longer slow down the first draw. If neither shows within 10 seconds, for example when Home Assistant can't be
  reached, they start anyway. Once started, they work as before. With Vitro on, the dashboard also asks Home
  Assistant for its states as soon as it gets the layout.
- **The app starts faster after a restart.** Android now checks the app's code once, when it installs an update,
  instead of again every time the app starts, which took about a quarter of a second of each start on the panel. The
  app also tells Android which of its code runs at start, so Android can prepare that code ahead of time the next time
  it optimizes its apps.
- **The S1 prepares the app's code after each update.** About a minute after an update installs, the panel compiles
  the code the app runs at start, in the background and at low priority, so the update itself isn't slower. After
  that, the dashboard comes up sooner on every start: on the panel, a big dashboard drew in about 1.8 s instead of
  about 2.5 s. The compile is listed on the Manage page's diagnostics. Comes with the frame bundle.

### Fixed
- **Calmer setup screens on Android 6 and 7 with animations off.** With **Remove animations** (or the animator scale
  at 0) on, the connecting light, the "Waiting for Home Assistant" pulse and the Improv spinner now hold still. Before,
  they redrew the screen nonstop on these Android versions, which kept the app busy the whole time.
- **In full screen, a subview keeps its back arrow, so you can always leave it.** With Full screen on (the default),
  Home Assistant's header is hidden, and a subview's back arrow went with it, so a panel that opened a subview could
  get stuck there. A subview now keeps Home Assistant's header with its back arrow and title, in both the web view and
  Vitro. Other views still fill the screen with no header.
- **`--es open` takes a path on your Home Assistant.** `adb shell am start … --es open /history` (or `/logbook`,
  `/config/dashboard`, with any query) now opens that page on the Home Assistant your dashboard is on, as a full
  address always did, with Vitro on or off. Before, the app handed the bare path to its browser, which didn't open it
  as a Home Assistant page.

## [1.0.0] - 2026-12-01

**Glassworks 1.0 is here — the first stable release for the Aqara S1 Plus. Requires Home Assistant 2026.11 or newer for notifications and radio controls.**

Glassworks 1.0 brings everything from 0.9.0 together into our first stable release: your own Home Assistant dashboard full screen, one native ESPHome device, local Assist voice, Sendspin multi-room audio, Zigbee and Thread radio modes, rich notifications, Bluetooth proxy, browser Manage page, and over-the-air frame updates.

**Upgrading from 0.4.x**

1. Check the panel's *Radio helper* sensor in Home Assistant. If it says the boot image needs refreshing, run a full
   Kiln install once more in place of step 3, and still do steps 2 and 4 ([the frame's
   notes](https://github.com/GlassworksHQ/glassworks/blob/main/frames/aqara-s1-plus/FRAME-CHANGELOG.md) explain why).
2. Update Home Assistant to 2026.11 or newer so it can set the panel's encryption key.
3. Install 1.0.0 from the panel's update card. A panel on 0.4.1 to 0.4.3 gets 0.4.4 first, then 1.0.0. A panel on
   0.4.0 or older updates once with Kiln's [Finish setting up](https://kiln.glassworks.dev/aqara-s1-plus/set-up), and
   Home Assistant takes over from there.
4. Follow the two steps from [0.9.0](https://github.com/GlassworksHQ/glassworks/blob/main/CHANGELOG.md#090---2026-11-24):
   reload the ESPHome integration and turn off Expose for the panel's *Screen* light, and import the Panel night mode
   blueprint if you used the built-in night window.

The panel keeps its Home Assistant device, entity IDs, and settings.

### Added
- **Pick your dashboard anywhere.** Glassworks fetches your Home Assistant dashboards right after sign-in—choose one
  during setup, switch anytime from Settings or Manage without restarting, or use the **Dashboard** select entity in
  Home Assistant.
- **One volume for everything the panel plays.** A new **Sound** page (and Home Assistant's *Speaker* volume and mute)
  controls voice replies, timers, notifications, Music Assistant, and dashboard sound together. **Critical alerts**
  still play at full volume even when the panel is turned down or muted.
- **Nothing on the S1 reaches Aqara.** With **Block Aqara cloud** on (the default), all Aqara software and analytics
  stay off the internet (comes with the 1.0.0 frame update).
- **Approve USB computers from Manage.** USB debugging now checks each computer's key; approve or remove computers from
  the Manage page's **Security** tab with a Home Assistant admin account (comes with the 1.0.0 frame update).
- **First-run settings hint.** A short one-time hint after setup shows where the 5-tap settings corner lives.

### Changed
- **Stronger local security by default.** Sensitive Home Assistant controls (notifications, radio controls,
  **Dashboard URL**, **Sign out**, **Start Wi-Fi setup**, and **Open device settings**) now require an encrypted
  ESPHome connection (set automatically by Home Assistant 2026.11+). Only your Home Assistant and configured secure
  hosts get microphone and camera access, and another device on your network can no longer replace sign-in.
- **Softer chimes, Energy-ready wall base, and smoother Kiln.** Voice wake and timers play gentler chimes, the wall
  base's *Base energy* sensor now reports in `Wh` for Home Assistant's Energy dashboard, and Kiln has cleaner
  navigation, resume support, and always installs the newest release.
- **Warmer, clearer first-boot onboarding.** Rewrote the setup screens across Wi-Fi, Home Assistant sign-in and
  adoption, pane selection, radio setup, automatic updates, and the first-run settings hint with friendlier wording,
  concrete Home Assistant steps, a live countdown while Bluetooth Wi-Fi setup is allowed, and a clear restart prompt
  when Bluetooth setup times out.

### Fixed
- **First-try sign-in and simpler addresses.** Bare addresses (`192.0.2.10`, `homeassistant.local`) and standard
  `:80`/`:443` origins sign in cleanly on the first try without `.local` lookup failures, expired links, or auth error
  loops.
- **Screen wake, memory, and reliability.** Turning off screen sleep wakes a sleeping panel right away, Manage pairing
  codes keep the screen awake, hidden dashboards stop drawing behind other apps, the panel never advertises a hotspot
  address, and missing update permissions or voice mic stops are handled cleanly.

## [0.9.0] - 2026-11-24

**S1 Kiosk is now Glassworks, in its last release before 1.0: a browser Manage page for every panel, themes and an edge glow for Assist, notifications and Bluetooth proxy panes, and frame updates from Home Assistant.**

### Added
- **Frame updates install from Home Assistant.** On a panel with the frame loader, Install on the Frame update card
  (or an automation's `update.install`) downloads the S1's signed frame bundle, checks it, and restarts the panel
  once to load it. The card shows the download's progress, and says why when it stops: a download that doesn't match,
  a bundle the panel refuses, no network, or an app update in progress. The Device page and the Manage page have the
  same Install button; from the Manage page it asks for the code the panel shows, as Reboot does.
- **Browser Manage page & multi-panel control.** Click *Visit* from Home Assistant (or open `http://<panel>:8099/`) to inspect health, edit every setting live (including radio roles, wall base relays, Bluetooth proxy, and time zone), view rolling 7-day logs, download redacted diagnostics, send test notifications, and reset the panel or toggle network setup from a new **Security** page. Under **All panels**, Home Assistant administrators can manage every panel from one sign-in and copy settings between them.
- **Appearance themes, Assist edge glow, and timer board.** A new **Appearance** page offers five light/dark themes, a **Custom** color picker, and a **Home Assistant** theme that mirrors your dashboard's colors and dark mode (plus a toggle to follow Home Assistant's dark mode with any theme). Themes apply to both Assist and timers. Assist now shows as an **edge glow** by default, keeping your dashboard visible (the orb is still a pick under *Assist* on the *Appearance* page): the whole border swells and brightens with your voice, light trails around the edges while Assist thinks, and it rests in the corners while the reply plays. Three or more active timers group into one **timer board** card.
- **Notifications pane.** Show rich Home Assistant notifications with `esphome.<panel>_notify`, including camera snapshots, up to three action buttons, sounds, *Do not disturb*, and full-screen or half-screen (`"size": "half"`) dashboard views that queue cleanly ([docs/notifications.md](docs/notifications.md)). On by default.
- **Bluetooth proxy pane.** Relay nearby BLE sensors—and optionally connect to up to 3 active BLE devices (locks, SwitchBots, encrypted sensors) with *Listen and connect*—over the panel's encrypted Home Assistant connection. Off by default.
- **Diagnostics pane.** Exposes panel health (CPU, temperature, RAM, storage, Wi-Fi signal, and uptime) in Home Assistant and on the panel/Manage pages with 1-hour history lines.
- **Toggle any pane live without restarting.** Turn Voice, Music, Notifications, Bluetooth proxy, Wall base, Time zone, and Diagnostics on or off from the panel, Manage page, or Home Assistant (encrypted connection required for HA switches).
- **One-click Home Assistant blueprints.** Import ready-made blueprints—including doorbell, interactive notifications, and **Panel night mode**—straight from Settings or Manage ([docs/blueprints.md](docs/blueprints.md)).
- **Over-the-air frame loader & frame versions.** The S1 Plus now tracks its **Frame version** (*Frame update* entity in Home Assistant) and installs the boot-side frame loader automatically through the signed radio bundle (backing up and verifying before rebooting) so future frame updates arrive over the air.
- **Network setup (`:8099/setup`) and automatic setup Wi-Fi.** Set up a panel from a laptop or phone over Wi-Fi; if no Wi-Fi works after 3 minutes, the panel opens its own `Glassworks_XXXX` setup hotspot with a captive portal and QR code (hotspot name and captive portal come with the radio bundle).
- **One-tap Thread join & Zigbee client visibility.** Join Home Assistant's preferred Thread network without copying a raw dataset (via one-time admin QR sign-in if needed), and see who is connected to the Zigbee coordinator (*Radio connected client* sensor; comes with the radio bundle).
- **Update channels (Stable / Beta) & Silent updates status.** Pick Stable or Beta releases from the device page, and check the *Silent updates* sensor in Home Assistant to see whether updates install hands-free.
- **Android tablets & lululemon Studio Mirror in Kiln.** [kiln.glassworks.dev](https://kiln.glassworks.dev) now installs Glassworks in beta on the lululemon Studio Mirror (including community Glass Panes Wi-Fi setup and recovery) and on Android tablets (including a direct tablet download page and a legacy Android 6–7 build), alongside the stable Aqara S1 Plus installer.
- **Dashboard JS API (`window.glassworks`).** Dashboards can read presence, ambient light, and screen state via `window.glassworks` and `glassworks-state` events (`window.s1kiosk` stays supported).

### Changed
- **Calmer, clearer wording across Glassworks and Kiln.** Rewrote onboarding steps, settings descriptions, Manage dialogs, sign-in pages, and Kiln install/recovery screens in plainer, more explanatory American English—removing leftover "kiosk" and protocol jargon, explaining why steps are needed, and clarifying what stays safe while waiting or recovering.
- **S1 Kiosk is now Glassworks.** The app, icon, boot logo/animation (on next Kiln install), connecting screen, setup flow, and settings menu now use the Glassworks brand and unified layout. Existing Home Assistant devices, entity IDs, and settings carry over on update.
- **Switched wake-word engine to microWakeWord (~9× lower CPU).** Drops S1 microphone-thread CPU from ~37% to ~4% and adds **Okay Nabu**. Models download automatically; custom openWakeWord thresholds reset to per-word defaults (old openWakeWord models remain selectable for this release).
- **Room "lights off" no longer turns off the panel screen.** The *Screen* light entity is now categorized under Configuration in Home Assistant so area, floor, and Assist "turn off all lights" actions skip it (reload the ESPHome integration after updating; on existing panels, turn off Expose once in *Settings → Voice assistants → Expose*).
- **Night mode moved to a Home Assistant blueprint.** The built-in *At night* window and night brightness cap were removed from the panel; import the **Panel night mode** blueprint from **Settings → Screen** ([docs/blueprints.md#panel-night-mode](docs/blueprints.md#panel-night-mode)) to automate day/night timeouts and brightness from Home Assistant.
- **Screen stays on by default until you pick a timeout.** Panels without a saved screen mode now default to always on; existing saved preferences stay unchanged.
- **Shorter default entity list in Home Assistant.** New panels enable 15 core entities by default (down from 55), keeping advanced controls and diagnostic sensors disabled until enabled. Existing panels keep their current entities.
- **On-device secrets encrypted with Android Keystore.** Home Assistant tokens, ESPHome API keys, and Sendspin pairings are now sealed at rest (existing logins carry over automatically).
- **Live-applying settings & cleaner menus.** Changes apply immediately without *Save & restart* (only dashboard URL, zoom, and secure hosts prompt to restart), turned-off panes fold under *Off*, and Music Assistant / Improv now advertise the device's real model name.
- **Moved to `GlassworksHQ/glassworks` & streamlined Kiln.** Updates check [GlassworksHQ/glassworks](https://github.com/GlassworksHQ/glassworks) directly, and Kiln shows concise steps with live panel progress and upstream community credits.

### Fixed
- **A rejected frame bundle is reported.** When the panel refuses its installed frame bundle at startup, the Frame
  update card in Home Assistant, the Device page and the Manage page now say it was rejected and why, instead of
  looking like a panel with no bundle. The *Radio helper* sensor says the same. Install still offers the release.
- **Automatic recovery from Android 10 framework hangs on the S1.** Detects Android 10's multi-restart ActivityManager stall within 30 seconds and recovers automatically (comes with next Kiln install).
- **More reliable S1 Zigbee/Thread radio & Thread routing.** Protects Zigbee router backups and Thread datasets against partial writes, caps runaway Thread join retries, and updates Thread border router routes when Wi-Fi reconnects (comes with the radio/frame bundle).
- **Screen wake timeout & startup brightness.** Non-touch wakes (Home Assistant, voice, timers) now respect the full idle timeout instead of dimming after 20 seconds, and manual brightness applies immediately on boot.
- **Sign-in reliability over IPv4/IPv6 and on-panel login.** Fixes sign-in hangs when `.local` resolves an unreachable IPv6 address, ensures on-panel sign-in stores credentials properly, and re-prompts cleanly if Home Assistant changes address.
- **Settings persistence, Sendspin stability, and Kiln backup safety.** Prevents rapid changes before restart from being lost, prevents duplicate Sendspin connections or pairing while disabled, fixes Magisk busybox loading for modules (comes with next Kiln boot image), and hardens Kiln download timeouts, Undo backup validation, and dev-to-release credential hand-off.
- **The screen stays on while Assist answers.** The screen no longer turns off in the middle of a voice run when the idle timeout hits, whether Assist is listening, thinking or reading a long answer, with the orb or the edge glow. The idle countdown starts again once the run is over.

### Security
- **PKCE for Thread-join admin sign-in.** Matches the dashboard QR sign-in's PKCE protection (requires Home Assistant 2026.10 or newer).

## [0.4.4] - 2026-11-19

**Each panel now has its own name in Home Assistant, so you can add a second panel without a name conflict.**

### Fixed
- **Each panel has its own name in Home Assistant, so a second one can be added.** Every panel used
  to call itself `s1-panel`, and adding a second one made Home Assistant offer to replace the first.
  Now the panel announces itself as "Aqara S1 Plus", with a node name such as `aqara-s1-plus-a1b2c3`
  that ends in part of its MAC. A panel you already added stays in place with its device and all its
  entity ids. Home Assistant shows "Aqara S1 Plus" after the update, unless you renamed it.
- **Updates are found among the repo's other releases.** The panel now picks its own newest release
  (tag `v1.2.3` or `aqara-s1-plus-v1.2.3`) instead of whatever release is newest in the repo, so
  releases of other devices and libraries can't hide an update.
- **Updates come from the project's new address.** The panel checks GlassworksHQ/glassworks
  directly instead of going through GitHub's redirect from the old name.
- **One stuck connection no longer freezes the panel's entities in Home Assistant.** If a client
  stopped reading (a Home Assistant that hangs, or a connection that is half gone), states, replies
  and keepalive pings for every other client waited behind it. Now only that client waits, until the
  panel drops it.
- **Wi-Fi reconnects while the screen is off.** If Wi-Fi dropped at night (a router restart, an
  outage), the panel stayed offline until someone woke the screen. The app now asks for a scan 10 s
  after Wi-Fi drops, then after 40 s, 60 s and every 120 s, while Wi-Fi is not connected and the
  screen is off. It needs the location permission, which the installers grant, and location turned
  on. The app's always-on service now also runs as a location service, because Android 10 only lets
  an app use location with the screen off that way. The app reads no location.

### Security
- **Other apps can no longer change the panel's settings.** Until now any app on the panel could
  open S1 Kiosk in a way that changed its settings, such as the dashboard's address, the API key or
  remote debugging. Now only adb (Kiln, the command line), the boot image's root side and the panel
  itself can. The launcher icon still opens the app, and the panel still starts it as its home screen.
- **Sign-in: someone on your network who reads the sign-in code can no longer use it.** The
  dashboard's QR-code sign-in now uses PKCE, so Home Assistant only hands out the panel's token to the
  panel itself. Needs Home Assistant 2026.10 or later to take effect; older versions sign in as before.

## [0.4.3] - 2026-11-11

**Pick the radio's role on the panel with role tiles and QR codes, voice timers you can move or hide, and a new typeface.**

### Added
- **Radio in the panel's settings menu.** A row of role tiles (*Off*, *Zigbee coordinator*, *Zigbee
  router (repeater)*, *Thread border router*, *Thread router (repeater)*), each with its icon in the
  technology's colour (Zigbee blue, Thread violet) and, on the active one, a status dot. Under them, a
  panel for the active role: its status, what to do next, and the same buttons as in Home Assistant
  (*Zigbee stack*, *Join / Leave Zigbee network* with the router's live status, *Leave Thread
  network*). Tapping another tile previews that role with *Turn on*; switching, changing the Zigbee
  stack and leaving a network ask first. In Home Assistant these only work over the panel's encrypted
  connection; on the panel, being there is what allows them, as for the *who may connect* field.
- **QR codes for the Thread roles**, as the Zigbee coordinator already had. On the setup screen and in
  the settings menu: *Thread border router* shows the URL to enter and a code that opens Home
  Assistant's *Add OpenThread Border Router*; *Thread router (repeater)* shows a code that opens Home
  Assistant's Thread page, with the steps to copy the dataset. No code while the panel doesn't know
  Home Assistant's address; the text is there anyway.
- **The Thread router says whether it has joined**, on the panel and in *Radio status*: the Thread
  role (child, router, leader, or still looking) and the network's name, never its key. It keeps
  updating, so *joined as a router* shows up when the network promotes the panel. This comes
  with the app's radio package: no new boot software is needed.
- *Leave Thread network* is offered on the panel whenever a Thread network is still stored, also after
  switching to another mode, so it can be cleaned up.
- The Thread dataset can also be pasted on the panel (settings menu, Thread router, *Advanced*),
  including datasets longer than Home Assistant's 255-character limit for text fields.
- The web installer's next steps for the Thread roles link straight to the right pages in Home
  Assistant.
- **New look for voice timers**, to match the voice assistant: each timer is a small glass orb whose
  amber ring runs down, with its name underneath, at the bottom right. Its last 10 seconds glow and
  count down in large digits; a paused timer shows a pause sign and a grey ring. A timer you set by
  voice comes out of the assistant's orb as it closes.
- **Move or hide the timers** if they cover something: drag them to any corner or edge (they snap
  into place and stay there for later timers), or tap one and choose *Hide timers*. Hidden timers
  become a small half-orb at the screen edge that still shows the time left; tap it to bring them
  back. They come back by themselves for their last 10 seconds, and when you set a new one.
- **Timer done** is now a full-screen moment like the voice assistant: the orb glows amber with each
  chime, and it shows the timer's name and length (or "2 timers done" when several finish together)
  and which timers are still running. Tap anywhere to dismiss it, which also stops the remaining
  chimes.

### Changed
- **New typeface: Inter**, bundled with the app (SIL Open Font License), on the voice assistant, the
  timers, the settings menu and the setup and loading screens, matching the boot animation.
- The repeater roles are now called *Zigbee router (repeater)* and *Thread router (repeater)*
  everywhere, so they aren't mixed up with the Thread border router. The border router's card says
  it runs its own Thread network, and that joining yours is the *Thread router (repeater)* role.
- The setup screen's radio step shows each role's icon in its technology's colour, with shorter
  descriptions so *Apply* and *Skip* always fit.

### Fixed
- A blank strip about 85 px tall could cover the bottom of the dashboard. The kiosk hides Home
  Assistant's header, but cards that subtract the header's height from the screen height still
  subtracted it; they now get the full screen.
- Pasting the Thread dataset works even when the copy includes spaces or line breaks.
- Small capital labels, such as the voice assistant's *LISTENING*, showed in lower case.

### Note
- The repeater roles are now called *Zigbee router (repeater)* and *Thread router (repeater)* in the
  Radio mode select; automations that set the old names need updating.

## [0.4.2] - 2026-11-10

**A new settings menu, and the panel looks like S1 Kiosk from the boot animation on, with no Aqara screen in between.**

### Added
- **Kiosk settings menu.** The hidden settings (tap the top-left corner five times) are now a full-screen
  menu in the setup screen's look, in sections: Home Assistant & dashboard, Radio: who may connect,
  Panel, About (version and open source licences). Every setting from the old dialog is still there,
  and *Save & restart* works as before. Under Panel, *Panel settings (Aqara)* opens Aqara's own settings
  app (Wi-Fi, sound, display, updates, factory reset).
- **Tapping S1 Kiosk's notification opens the menu**, as a second way in besides the five taps. Its
  *Panel settings* button opens Aqara's settings app. Anyone at the panel can pull the notification
  shade down, so the menu is exactly as hidden as the corner gesture.

### Fixed
- **No Aqara screen at boot any more.** For about 4 seconds after the boot animation, Android showed
  Aqara's fallback home screen while it finished starting up. S1 Kiosk's loading screen now shows
  instead, straight through to the dashboard. It is turned on the first time the new version starts,
  so you see it from the reboot after that. On panels where Aqara's launcher or factory app is still
  enabled (no de-bloat), it stays off so the choice of home app isn't disturbed.
- After a reboot the screen said *No network yet* and how to set up Wi-Fi, while the panel was just
  rejoining its saved network. It now says *Connecting to Wi-Fi…* and *Home Assistant loads as soon
  as it's connected*, and loads the dashboard as soon as Wi-Fi is up. The Wi-Fi setup hint appears
  only when Wi-Fi is off, no network is saved, or the panel hasn't connected within 30 seconds.
- The loading screen's background no longer looks banded right after a reboot. It was drawn as
  plain gradients until the smooth version was ready, which took seconds while the panel was still
  starting up. The smooth version is now prepared straight away and much faster.
- **Every new Zigbee2MQTT or ZHA connection to the panel's radio starts clean.** Messages left over
  from the previous client no longer greet the next one with a *CRC error* and an ack-timeout error
  (Zigbee2MQTT recovered, but it was untidy). This fix comes with the app's radio package: no new
  boot software is needed.
- Flashing the radio firmware shows real progress (or the seconds so far) instead of
  *flashing stock: %*. Also part of the app's radio package.
- The web installer offers *Zigbee router* and *Thread router* as experimental choices, as the panel
  does, instead of listing them as *coming soon*.
- `tools/install.sh --dry-run` no longer states that the panel's app is signed with a different key
  when it may not be; it says what happens *if* the keys differ.
- `tools/debloat/debloat.sh` no longer says the launcher was not disabled and then disables it.

## [0.4.1] - 2026-11-10

**Updates from Home Assistant install again: earlier versions always said "the APK is not signed".**

### Fixed
- Installing an update from Home Assistant failed with *the APK is not signed*, although the release
  is signed: on this Android version the app couldn't read a downloaded APK's certificate the way it
  asked for it. It now reads it the way Android 10 supports.

### Note
- Panels on 0.4.0 or older can't install this update from Home Assistant (the bug is in the version
  doing the installing). Update once with the web installer (*Already installed? Finish setting it
  up*) or `adb install -r`; from 0.4.1 on, updates from Home Assistant work.

## [0.4.0] - 2026-11-10

**Zigbee2MQTT on the panel's radio, and the panel's root side now updates with the app.**

### Added
- **Zigbee2MQTT support (experimental).** A new *Zigbee stack* select in Home Assistant switches the
  Zigbee coordinator from Aqara's stack (ZHA only) to Silicon Labs' newer one, which Zigbee2MQTT's
  `ember` adapter needs. The panel downloads it straight from Silicon Labs (it can't be bundled for
  licence reasons) and checks it. Then use `adapter: ember`, `port: tcp://<panel IP>:6638`; *Radio
  status* shows the values. No radio firmware change is needed. ZHA works with either stack.
- **Updates for the root side through the app.** After one more update of the panel's boot software
  with the web installer, fixes to the radio helper, new radio stacks and radio firmware arrive with
  normal app updates, as a package signed by the project that the panel checks before installing. If
  anything is wrong with it, the panel keeps using the version built into its boot software. The new
  *Radio helper* sensor says which one runs and whether the boot software needs updating.
- **Radio firmware updates**, never automatic: choose an image in *Radio firmware image*, then press
  *Flash radio firmware* within two minutes. The panel stops the radio, flashes it with Aqara's own
  tool, checks the version, and goes back to Aqara's original firmware if anything fails. *Radio
  firmware* shows progress. No new firmware is offered yet; Aqara's original can always be put back.
- **Leave Thread network** button: the panel forgets the Thread network it was given (the dataset with
  the network key, and the router's settings), in any radio mode. Needs the new boot software.
- *Radio allowed clients* can also be changed on the panel: in the hidden settings (tap the top-left
  corner five times), under *Radio: who may connect*. It's the same setting as in Home Assistant, and the
  dialog shows who is allowed right now.
- **Open source licences** in the hidden settings list the open-source software the app and the
  panel's radio package include, with each licence's full text.

### Fixed
- **Moving a panel from a development build to a release no longer leaves it off Wi-Fi.** The
  installers explain the switch and ask first. Where adb has root they carry the Wi-Fi and the app's
  settings over by themselves; otherwise the settings are reset and the installer asks for the Wi-Fi
  password again.
- Undoing an install over adb (`install.sh --undo`, or *Keep the panel's settings* in the web
  installer) no longer makes the panel forget its Wi-Fi: S1 Kiosk is turned off instead of removed
  when it saved the network.
- **The time zone no longer resets to Antarctica/Casey (UTC+8) at every boot.** Aqara's system software
  set it back on each start. The panel now keeps the zone you chose in the installer, and a new *Time zone*
  setting in Home Assistant changes it later (*Time zone status* shows whether it is kept). Needs the new
  boot software; panels set up earlier keep the zone they have at their first boot with it, or set *Time
  zone* once.
- Home Assistant no longer loses the panel's connection every 90 seconds. The panel now checks on a
  quiet Home Assistant the way ESPHome devices do, instead of hanging up on it.
- The app update card no longer shows an update with a blank version when the panel started without
  Wi-Fi. It shows "up to date" until the first real check, and checks again as soon as Wi-Fi is back
  instead of 15 minutes later.

### Changed
- The app no longer includes Google's Play services libraries, which came with the built-in browser
  but could never run on the panel.
- The Zigbee coordinator now waits until the radio's start-up message is cleared before letting a
  client in, which avoids a failed first start in Zigbee2MQTT (ZHA was not affected).
- Old hand-made copies of the radio helper on the panel are no longer used automatically (they would
  have hidden updates).
- Radio firmware, Zigbee stack and Thread leave controls only work from Home Assistant's encrypted
  connection, not from an unencrypted one on a panel that was never paired.
- After *Leave Zigbee network*, the panel no longer briefly says the network is rejoining.

### Note
- The new features need the panel's boot software from the web installer once more (one press of the
  button on the back). Panels that skip it keep working as before; Home Assistant says what needs it.

## [0.3.1] - 2026-11-10

**Only Home Assistant can reach the radio now, and update notes no longer get cut off.**

### Changed
- **The radio's network ports only accept Home Assistant.** The Zigbee coordinator (port 6638) and the
  Thread border router's REST API (port 8081, which can hand out the Thread network key) used to accept
  anyone on the network. The panel now learns Home Assistant's address from its encrypted ESPHome
  connection and lets only that address in. *Radio status* says who is allowed. To allow other
  computers, set *Radio allowed clients* in Home Assistant (addresses or ranges, or `any`). This needs the
  new root helper from the web installer; panels with the older helper keep working as before, and
  *Radio status* says so.
- The web installer reminds you to add the panel to Home Assistant first when you pick a radio role.

### Fixed
- The update card in Home Assistant showed release notes cut off mid-sentence. It now shows whole
  sections, and no longer shows a "Last update" line.
- Long radio status messages could leave *Radio status* stuck on "applying".

## [0.3.0] - 2026-11-10

**Zigbee and Thread: the panel's built-in radio can now work for Home Assistant.**

### Added
- **Radio modes**, chosen in the panel's setup or with the *Radio mode* select in Home Assistant:
  - **Zigbee coordinator** for ZHA: radio type EZSP, serial path `socket://<panel IP>:6638`.
  - **Thread border router** (experimental): add *OpenThread Border Router* in Home Assistant with
    `http://<panel IP>:8081`.
  - **Zigbee router** and **Thread router** (experimental): the panel joins your existing network as a
    repeater. New *Join Zigbee network* / *Leave Zigbee network* buttons, and a write-only
    *Thread dataset* field for handing over your Thread network.
- The panel's radio step shows the ZHA serial path and a QR code that opens Zigbee pairing in Home
  Assistant on your phone.
- The web installer explains, for the mode you pick, what to do next in Home Assistant.

### Changed
- The radio helper waits until the Zigbee stack is really ready before reporting the mode as on, and
  keeps the Zigbee connection alive so a vanished client can't block it.
- The installer ships a border-router build of OpenThread (REST API, border routing, SRP).

### Known issues
- In ZHA, **creating a new network** or **restoring a backup** onto the panel hangs, because of a bug in
  ZHA's radio library (fix submitted: [zigpy/bellows#774](https://github.com/zigpy/bellows/pull/774)).
  Choose *keep the radio's network settings* instead.
- Zigbee2MQTT doesn't work with this radio yet (it needs a newer Zigbee stack, EZSP 13+).

## [0.2.0] - 2026-11-10

**First signed release: from now on, updates come through Home Assistant.**

### Added
- **App updates in Home Assistant**: the panel shows an update under Settings → Updates and installs it
  when you press Install, with no prompt on the panel. Each update is checked against its checksum and
  signing key before it's installed.
- **New voice assistant overlay** ("Ambient Stage"): a full-screen glass orb that listens, thinks and
  speaks, shows what it heard and the answer, and can be cancelled with a tap.
- **Setup without touching the panel**: the web installer can send Wi-Fi, the Home Assistant address,
  sign-in and the radio mode over USB. On the panel, Wi-Fi over Bluetooth (Improv) now lives inside the
  setup screen, and there's a radio step.
- Language, time zone and 12/24-hour clock can be set from the installer.
- Wake-word models are downloaded by the panel itself.

### Fixed
- Wi-Fi over Bluetooth on a factory-reset panel (Bluetooth was off, and the Allow prompt went missing).
- A black screen while the app starts, and a "Waiting for a network" screen on a new panel's first
  boot: it now goes straight to setup.
- Joining Wi-Fi could restart the app halfway and lose the result.
- Visible banding in the setup and loading backgrounds.

### Note
- Panels running a development build need a one-time reinstall to switch to release builds (Android
  won't update an app across signing keys). That resets the app's settings.

[Unreleased]: https://github.com/GlassworksHQ/glassworks/compare/v0.4.3...HEAD
[0.4.3]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.4.3
[0.4.2]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.4.2
[0.4.1]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.4.1
[0.4.0]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.4.0
[0.3.1]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.3.1
[0.3.0]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.3.0
[0.2.0]: https://github.com/GlassworksHQ/glassworks/releases/tag/v0.2.0
