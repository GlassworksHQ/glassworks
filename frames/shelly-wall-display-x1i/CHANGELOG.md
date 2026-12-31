# Changelog: Glassworks for Shelly Wall Display X1i

What changed in each release of Glassworks for the Shelly Wall Display X1i (`dev.glassworks.shelly_x1i`).

A version's section is the release notes of `shelly-wall-display-x1i-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and more of Home Assistant drawn by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-x1i-v1.3.0-beta.1...shelly-wall-display-x1i-v1.3.0-beta.2)
is on GitHub.

### Added

- **Sleep mode.** When nobody's there, the screen can turn off, dim to a brightness you choose, or stay on.
- **Timers in every room.** With the new Home Assistant blueprint, a voice timer shows on your other panels, and stopping
  it once stops it everywhere.
- **Two wake words, each with its own assistant.** Some slower panels stay at one for now.
- **Fewer false wake-ups.** With Next-generation voice on in Home Assistant's Labs, Home Assistant double-checks the wake
  word. The panel then also sends it the 1.5 seconds up to the wake word.
- **Hear the assistant's replies on any speaker** in Home Assistant.
- **More of Home Assistant in Vitro.** Calendar, To-do lists, Security and a player's media library open right on the
  panel.
- **Setup shows what each dashboard looks like** before you pick one.
- **Manage says why the screen came on or went off,** for the latest 10 times.

### Changed

- **A panel set to Default opens the dashboard you picked as default in Home Assistant.** With Vitro it always opened
  Overview before, so some panels show another dashboard after this update. You can pick a fixed one in the settings.
- **Pages open faster.** The panel prepares subviews and neighboring tabs while it rests.
- **Sliders, charts, More Info and the sidebar move more smoothly.**
- **The wake word stops a finished timer.**
- **Android's USB debugging prompt no longer covers the dashboard.** Approve a computer in Manage → Security.

### Fixed

- **Ready for Home Assistant 2027.1.** Vitro draws its new Energy charts with heat and fixed charges, timer bars and
  time pickers, and shows ready cards without waiting for the slow ones.
- **Open pages stay as they are while Home Assistant restarts,** and custom cards come back by themselves after a power
  cut.
- **Many cards look more like they do in Home Assistant,** above all button-card, Mushroom, Bubble Card, and dashboards
  in right-to-left languages.

## [1.3.0-beta.1] - 2026-12-29

**Control lights over your photos, zoom into your energy use, manage several panels from one browser, and see more cards drawn right by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights. [Every change since
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-x1i-v1.2.0...shelly-wall-display-x1i-v1.3.0-beta.1)
is on GitHub.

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

**Still an alpha: install the Photos and Intercom shards (beta), use both relays on the 2-output base, start with Vitro (beta) on new installs, and no more restarts from running out of memory.**

Everything since 0.1.0 in one release, the 1.2.0 betas included. 0.1.0 already had the draft translations, custom wake
words and faster Vitro that 1.2.0 brings to the other panels. The version number jumps from 0.1.0 to 1.2.0 to match
them.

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
- **Both relays work on the optional 2-output power base.** They show up in Home Assistant and on the Relay settings
  page. (#3527)
- **Switch the panel's relays on screen while Home Assistant is unreachable.** A tab appears on the right edge when Home
  Assistant stops answering. Pull it out, or tap it, for a switch per relay. It goes away when Home Assistant is back.
  The relay settings now have working switches too. (#3532)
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

### Changed

- **New installs start with Vitro (beta).** It needs much less memory than the browser on this 1 GB panel. An engine
  you picked yourself stays as it is. (#3329)
- **Moving between Vitro and Home Assistant's own pages is one smooth step.** A screen in your theme's colors says
  what's opening, and you can cancel. The dashboard comes back to Vitro by itself once Vitro can draw it, never while
  you're editing, and it opens with the cards you just changed. The keyboard closes when you leave the page. (#3466,
  #3491, #3536)
- **Vitro's calendar matches Home Assistant's.** The day and list views look the same, tapping an event shows its
  details, and each calendar has its own color. In the month view, tap a day to open it, or "+N more" to see all of
  that day's events. Events that last several days share rows as in Home Assistant. The card moves to the new day at
  midnight and says when a calendar can't be read. (#3495, #3562)

### Fixed

- **The first Home Assistant page after an app update no longer says "Unable to connect".** The app loads that page again
  once its updated helper is ready. (#3572)
- **The dashboard starts faster on a newly installed panel.** The panel now prepares the app for speed in the background,
  a minute or two after Kiln installs it. Before, that only happened with the first update. (#3560)
- **The panel no longer runs out of memory and restarts in a loop.** When you use the browser engine, it now runs in
  fewer processes. The setup steps no longer snap back while you swipe. (#3329)
- **Cards line up with Home Assistant in many more places.** Titles, icons, labels and buttons were often a pixel or
  two off, and so were cards further down a dashboard. This covers tiles, stacks, Bubble Card, button-card, Markdown,
  graphs and media players. (#3235, #3298, #3309, #3319, #3321, #3326, #3408, #3437, #3501, #3535)
- **Cards under a row or a grid card line up, and older Bubble Card pop-ups no longer spill onto the dashboard.** A view with
  such a pop-up opens in Home Assistant's frontend. (#3542)
- **More of Hebrew and Arabic dashboards mirrors as in Home Assistant:** More Info rows and menus, number controls,
  timer buttons, and History and Activity's dates and filters. (#3270, #3273, #3274, #3275, #3279, #3282, #3284,
  #3293, #3294, #3382)
- **Taps do what they do in Home Assistant.** Mushroom cards and chips toggle or open More Info, a partly open cover
  or valve closes, and dragging a list in a calendar or logbook card scrolls the list. (#3505, #3495)
- **Vitro's alert card shows short times in every language,** and valves that can only open or only close react to a tap.
  (#3541)
- **Card styles look right in more places.** Area cards use Home Assistant's color names, see-through cards show their
  `box-shadow`, Markdown tables show whole lists, cards in stacks aren't cut off at the edge, and tiles resize with
  their card-mod template. (#3307, #3382, #3498, #3538)
- **Conditional cards, rows and Mushroom chips follow the window's width,** and Mushroom templates can use `user` and
  `config`. (#3429, #3433, #3453)
- **Area cameras play live, and stalled snapshots recover.** Area cards refresh their picture every 10 seconds, play
  live video if you choose it, and pause off screen. (#3330, #3428)
- **The sidebar stays shown after a restart when Full screen is off,** and relative links open in Vitro. (#3398,
  #3453)
- **Swipe cards stay on the page you picked with `reset_after: 0`,** headings show template braces as you typed them,
  and opening a menu no longer highlights its first action. (#3406, #3416, #3312)

## [1.2.0-beta.2] - 2026-12-21

**Low-RAM stability fixes for the Shelly Wall Display X1i: Vitro on by default, single-process GeckoView, and smoother setup navigation.**

### Changed
- **Default to Vitro on fresh X1i installs.** Keeps the 1 GB panel to a single process out of the box (~196 MiB PSS); explicit engine choices and the Vitro crash guard are still respected.
- **Low-RAM GeckoView limits on ≤ 1.5 GiB panels.** Caps GeckoView to one content process without process prelaunch, Fission, or a separate GPU process, cutting web-engine memory usage by more than half.

### Fixed
- **Setup step strip no longer snaps back while swiping.** Periodic setup refreshes keep the horizontal step bar's scroll position and views intact unless the active step changes.

## [1.2.0-beta.1] - 2026-12-21

**Beta of Glassworks 1.2: official Photos and Intercom shards, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added
- **Shards (beta) with official Photos and Intercom.** Install add-ons from the panel's Shards page or Manage, including the official Photos screensaver (`1.1.0`) and Intercom (`1.0.0`, beta).
- **Draft translations and custom microWakeWord manifest URLs on Manage.**

### Changed
- **Faster Vitro with RTL layout support and shared 1.2 fixes.** See the [repo changelog](../../CHANGELOG.md) for the full shared 1.2 beta notes. Frame updates stay on their own release track.

## [0.1.0] - 2026-12-20

**First alpha release of Glassworks for the Shelly Wall Display X1i.**

Turn the Shelly Wall Display X1i (`Cally`) into an open Home Assistant wall panel over USB without opening the
case—with local hardware control, Assist voice, Sendspin/AirPlay audio, browser Kiln installation, and one-click Undo
back to stock Shelly software.

### Added
- **Initial alpha support for the Shelly Wall Display X1i (`Cally`).** Full-screen Home Assistant dashboard (GeckoView
  and beta Vitro), ESPHome native API with Improv BLE setup, Assist voice, Sendspin/AirPlay audio, Bluetooth proxy,
  notifications, active-high mains relay pane with wired SW input, STK3A5x proximity wake and ambient light
  auto-brightness, hardened USB ADB, upright 720×720 boot branding, compact square setup UI, and browser Kiln install
  with Undo.
