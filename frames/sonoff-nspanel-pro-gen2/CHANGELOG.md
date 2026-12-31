# Changelog: Glassworks for SONOFF NSPanel Pro (Gen 2)

What changed in each release of Glassworks for the SONOFF NSPanel Pro (Gen 2) (`dev.glassworks.nspanel_pro_gen2`).

A version's section is the release notes of `sonoff-nspanel-pro-gen2-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and more of Home Assistant drawn by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/sonoff-nspanel-pro-gen2-v1.3.0-beta.1...sonoff-nspanel-pro-gen2-v1.3.0-beta.2)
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
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/sonoff-nspanel-pro-gen2-v1.2.0...sonoff-nspanel-pro-gen2-v1.3.0-beta.1)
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

**Still an alpha: install the Photos and Intercom shards (beta), move between Vitro and Home Assistant's pages in one smooth step, and get a calendar, Mushroom cards and floorplans that match Home Assistant.**

What's new since 1.1.10. That release already had the draft translations, custom wake words and faster Vitro that
1.2.0 brings to the other panels.

### Added

- **Shards (beta): add-ons for the panel, starting with Photos and Intercom.** Install them from the **Shards** page,
  on the panel or in Manage. Installing one turns it on and restarts the app. The official ones need 1.2.0 or later.
  - **Photos** shows a clock over your pictures while the screen is idle, from Home Assistant's media or an Immich
    album.
  - **Intercom** lets panels call each other, encrypted, with no server to set up. It also rings, answers and places
    calls with a SIP door station or phone system, and shows the door's H.264 video. The panel sends audio only. Home
    Assistant sees who rang, and can call, answer and hang up.
  - A Home Assistant administrator can also install a shard from someone they trust, in Manage, with a file or a link.
    That one starts turned off. Manage shows who published it and what it uses first. Developers can [write their
    own](https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md) (developer preview).
- **Switch the panel's relays on screen while Home Assistant is unreachable.** A tab appears on the right edge when Home
  Assistant stops answering. Pull it out, or tap it, for a switch per relay. It goes away when Home Assistant is back.
  The relay settings now have working switches too. (#3532)
- **Links to Bubble Card pop-ups, Assist, More Info and Home Assistant's editor work from Vitro's cards.** The pop-up
  and the editor open in Home Assistant's frontend. When you're done editing, you're back in Vitro. (#3546)
- **Vitro draws more of your dashboard itself,** so fewer views open in Home Assistant's frontend.
  - **Glance, tiles and entities rows:** last-changed times and hidden states on glance cards, valves, device trackers and
    events as tiles, and rows for thermostats, water heaters, humidifiers, valves, media players, text, dates and times,
    with Home Assistant's own controls. (#3541)
  - **Floorplans** made with picture-elements cards: images, including per-state, dark mode and camera ones, with
    their sizes and transforms, and `state-icon` colors. (#3492)
  - **View backgrounds:** pictures from your media library, `/local/`, the web or an `image` entity, with Home Assistant's
    size, alignment and scrolling options. They also load once the connection is back. (#3548)
  - **Stacks:** `stack-in-card` and `vertical-stack-in-card` with dividers, conditional or filtered cards, fixed rows,
    and more `keep` combinations. (#3494, #3538)

### Changed

- **Moving between Vitro and Home Assistant's own pages is one smooth step.** A screen in your theme's colors says
  what's opening, and you can cancel. The dashboard comes back to Vitro by itself once Vitro can draw it, never while
  you're editing, and it opens with the cards you just changed. The keyboard closes when you leave the page. (#3491,
  #3536)
- **Vitro's calendar matches Home Assistant's.** The day and list views look the same, tapping an event shows its
  details, and each calendar has its own color. In the month view, tap a day to open it, or "+N more" to see all of
  that day's events. Events that last several days share rows as in Home Assistant. The card moves to the new day at
  midnight and says when a calendar can't be read. (#3495, #3562)

### Fixed

- **The first Home Assistant page after an app update no longer says "Unable to connect".** The app loads that page again
  once its updated helper is ready. (#3572)
- **The dashboard starts faster on a newly installed panel.** The panel now prepares the app for speed in the background,
  a minute or two after Kiln installs it. Before, that only happened with the first update. (#3560)
- **Cards line up with Home Assistant in more places.** Card titles, chart legends, vertical tiles and button-cards
  were often a pixel off, and so were cards under pictures, media players, graphs and gauges. (#3501, #3535)
- **Cards under a row or a grid card line up, and older Bubble Card pop-ups no longer spill onto the dashboard.** A view with
  such a pop-up opens in Home Assistant's frontend. (#3542)
- **Taps do what they do in Home Assistant.** Mushroom cards and chips toggle or open More Info, a partly open cover
  or valve closes, and dragging a list in a calendar or logbook card scrolls the list. (#3505, #3495)
- **Vitro's alert card shows short times in every language,** and valves that can only open or only close react to a tap.
  (#3541)
- **Cards keep their shadows and borders.** See-through cards show their `box-shadow`, and Gauge and Markdown cards
  keep their border in a vertical-stack-in-card. (#3538)

## [1.1.10] - 2026-12-22

**First alpha release of Glassworks for the SONOFF NSPanel Pro (Gen 2).**

Turn the SONOFF NSPanel Pro (Gen 2) (`ns_relay_4.7.0`, Android 11) into an open Home Assistant wall panel over USB
with dual built-in mains relays, an on-board EFR32MG24 Zigbee and Thread radio, Assist voice, Sendspin/AirPlay audio,
browser Kiln installation, and one-click Undo back to eWeLink.

### Added
- **Initial alpha support for the SONOFF NSPanel Pro (Gen 2).** Full-screen Home Assistant dashboard (GeckoView and
  beta Vitro), ESPHome native API with Improv BLE setup, Assist voice, Sendspin/AirPlay audio, Bluetooth proxy,
  notifications, two built-in mains relays (`/sys/class/st_relay/relay1..2`), EFR32MG24 Zigbee coordinator over TCP
  (port 6638) with per-IP firewall, Zigbee router, Thread border router and Thread router modes, STK3A5x proximity
  wake and ambient light auto-brightness, hardened USB ADB, upright 480×480 boot branding, compact square setup UI,
  and browser Kiln install with Undo.
