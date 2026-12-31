# Changelog: Glassworks for SONOFF NSPanel Pro 120

What changed in each release of Glassworks for the SONOFF NSPanel Pro 120 (`dev.glassworks.nspanel_pro_120`), for
people running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android
app's changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `sonoff-nspanel-pro-120-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and more of Home Assistant drawn by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/sonoff-nspanel-pro-120-v1.3.0-beta.1...sonoff-nspanel-pro-120-v1.3.0-beta.2)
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
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/sonoff-nspanel-pro-120-v1.2.0...sonoff-nspanel-pro-120-v1.3.0-beta.1)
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

**Install the Photos and Intercom shards (beta), use the panel in eight more languages (drafts), pick Vitro (beta) during setup, add your own wake word, and open Vitro dashboards faster.**

Everything since 0.5.1 in one release, the 1.2.0 beta included. The [Aqara S1 Plus
changelog](https://github.com/GlassworksHQ/glassworks/blob/main/CHANGELOG.md) lists the small Vitro fixes one by one,
under 1.2.0-beta.1. The version number jumps from 0.5.1 to 1.2.0 to match the other Glassworks apps.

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
- **Eight more languages, as draft translations.** Setup, Settings, the Manage page and the panel's own screens can
  show German, French, Spanish, Italian, Brazilian Portuguese, Dutch, Polish or Swedish. They follow your Home
  Assistant profile's language, or Android's. What Home Assistant sees stays English, so automations keep working.
  Corrections are welcome.
- **Choose Vitro (beta) during setup.** Vitro draws your dashboard with Android views instead of a browser. Setup asks
  for the engine and the dashboard to open, and says how much of its first view Vitro can draw. Vitro moved out of
  Labs, to **Settings → Home Assistant & dashboard**. Browser stays the default.
- **Add your own wake word.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The word then
  shows up in Home Assistant next to the four built-in ones. (#3217)
- **Undo in Kiln also puts the panel's original radio firmware back,** before it hands the panel back to the vendor's
  app. (#3450)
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
  layout work. On this panel, a heavy test dashboard went from 12.5 to 7.3 seconds. (#3057, #3077, #3081, #3202,
  #3204)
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

### Fixed

- **The first Home Assistant page after an app update no longer says "Unable to connect".** The app loads that page again
  once its updated helper is ready. (#3572)
- **The dashboard starts faster on a newly installed panel.** The panel now prepares the app for speed in the background,
  a minute or two after Kiln installs it. Before, that only happened with the first update. (#3560)
- **Cards line up with Home Assistant in many more places.** Titles, icons, labels, switches and buttons were often a
  pixel or two off, and so were cards further down a dashboard. This covers tiles, stacks, Mushroom, Bubble Card,
  button-card, Markdown, graphs, media players, weather and the alarm panel. (#3066, #3178, #3235, #3298, #3309,
  #3321, #3326, #3408, #3437, #3501, #3535)
- **Cards under a row or a grid card line up, and older Bubble Card pop-ups no longer spill onto the dashboard.** A view with
  such a pop-up opens in Home Assistant's frontend. (#3542)
- **Hebrew and Arabic dashboards mirror as in Home Assistant.** Cards, More Info, menus, History and Activity run from
  the right, and names, numbers and punctuation stay on the correct side. (#3035, #3056, #3085, #3095, #3110, #3152,
  #3270, #3293, #3294, #3382)
- **More Info, dialogs, History and Activity look and work more like Home Assistant's.** That includes lock and alarm
  code prompts, light, cover and camera controls, target filters, and history that starts at the first recorded state.
  (#3015, #3022, #3067, #3069, #3270)
- **Taps do what they do in Home Assistant.** Mushroom cards and chips toggle or open More Info, a partly open cover
  or valve closes, and dragging a list in a calendar or logbook card scrolls the list. (#3505, #3495)
- **Vitro's alert card shows short times in every language,** and valves that can only open or only close react to a tap.
  (#3541)
- **Themes, fonts and card-mod styles look right in more places.** Colors, Markdown code and lists, card shadows and
  borders follow Home Assistant, cards in stacks aren't cut off at the edge, and tiles resize with their card-mod
  template. (#3192, #3307, #3382, #3498, #3538)
- **Conditional cards, rows and Mushroom chips follow the window's width,** and Mushroom templates can use `user` and
  `config`. (#3429, #3433, #3453)
- **Area cameras play live, and stalled snapshots recover.** Area cards refresh their picture every 10 seconds, play
  live video if you choose it, and pause off screen. (#3330, #3428)
- **The sidebar stays shown after a restart when Full screen is off,** and it comes back when you turn off Hide
  sidebar. Relative links open in Vitro. (#2893, #3398, #3453)
- **Swipe cards stay on the page you picked with `reset_after: 0`,** headings show template braces as you typed them,
  and opening a menu no longer highlights its first action. (#3406, #3416, #3312)
- **The settings menu closes when a timer rings or Assist appears.** If you open it again, it stays open.
- **The setup steps no longer snap back while you swipe.** (#3329)

## [1.2.0-beta.1] - 2026-12-21

**Beta of Glassworks 1.2: official Photos and Intercom shards, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added
- **Shards (beta) with official Photos and Intercom.** Install add-ons from the panel's Shards page or Manage, including the official Photos screensaver (`1.1.0`) and Intercom (`1.0.0`, beta).
- **Draft translations, Vitro (Beta) setup choice, and custom microWakeWord manifest URLs on Manage.**

### Changed
- **Faster Vitro with RTL layout support and shared 1.2 fixes.** See the [repo changelog](../../CHANGELOG.md) for the full shared 1.2 beta notes. Frame updates stay on their own release track.

## [0.5.1] - 2026-12-16

**Radio role switches finish, the Thread join link opens, and Settings and setup fit the portrait screen.**

### Fixed
- **Fresh Kiln installs include frame 0.5.0 and skip the extra frame update.** On stock 4.x with SONOFF’s rollback firmware, you can try the Zigbee and Thread roles right away.
- **Glassworks is the home screen again after a crash,** and no longer fails to start when Android 8.1 is slow to start its service. (#2767)
- **Switching radio roles no longer stalls,** UART checks are faster, and SONOFF’s competing Zigbee services pause while Glassworks is the home screen. (#2772)
- **Radio setup and Settings show full Zigbee and Thread role names on narrow screens.** Roles move to separate rows when a label needs more room. (#2769)
- **The Thread join link opens on the panel and fits the portrait screen.** All five radio roles appear as soon as the frame agent starts, and Setup keeps Off even before it’s ready. (#2829)
- **The Radio page asks for your Zigbee backup only when a switch needs it,** shows a switch as starting until it really starts, and keeps the role you tapped selected while it asks. (#2830)
- **Settings questions are centered, and setup, Settings, radio instructions and notification buttons fit the portrait screen.** Radio cards stack their buttons when they don’t fit in one row. (#2829, #2830, #2844)

## [0.5.0] - 2026-12-15

**Choose experimental Zigbee or Thread roles in Settings or Home Assistant, plus a larger connecting screen and roomier Settings.**

### Added
- **Choose Zigbee or Thread in Settings or Home Assistant.** The new frame bundle on stock 4.x with SONOFF’s rollback GBL adds experimental Zigbee repeater, Thread border router and Thread repeater roles.

### Changed
- **The connecting screen has a larger logo and status line.** Settings opens one page at a time so labels and values have more room.
- **Switching Screen mode to Always in Home Assistant wakes the panel and keeps it awake.** You can still turn the screen off explicitly.

### Fixed
- **Kiln Setup asks the frame agent to save your time zone on Android 8.1.** The setup log warns you if the panel rejects the request. Fresh installs report frame 0.3.0 so they skip the redundant update.

## [0.4.0] - 2026-12-15

**Fixes idle screen-off and approach wake, plus full stock 4.5.3 install support in Kiln.**

### Fixed
- **Idle screen-off and approach wake:** Inverted the STK3A5x proximity sensor polarity (`0.0` = far, `1.0` = near) so
  resting readings no longer keep the screen awake or wake it when walking away.
- **Stock 4.5.3 installs and Undo in Kiln:** Accepted 1–3 trailing zero alignment bytes on v0 boot ramdisks, staged
  `glassworks_radio.sh` and `glassworks_serial_bridge` directly in the Kiln boot image so Zigbee coordinator mode works
  out of the box, and resolved eWeLink's HOME activity dynamically (`com.eWeLinkControlPanel`) across both `3.7.0` and
  `4.5.3`.

### Changed
- **Vitro camera More Info:** Matches Home Assistant's camera stream details sheet, supports two-way audio talk, and
  preserves fullscreen mode.

## [0.3.0] - 2026-12-14

**USB and Network ADB can be managed from Manage → Security.**

### Added
- **Approve or remove ADB computers from Manage → Security,** over USB or, once you turn it on, over the network on
  port 5556 (off by default, for a time you choose or until you turn it off; Home Assistant admins only). It needs
  frame 0.3.0, which is out; until the panel has it, the card says *Update needed*.
- **Manage's diagnostics include the frame agent's ADB and radio state,** and Manage's Log names Radio and Time zone
  entries.

### Changed
- **Vitro gets the improvements from Glassworks 1.1.5:** it follows your Home Assistant theme, and draws the sidebar,
  the dashboard title, tabs and menus, and more of History, Activity and More Info natively.

## [0.2.0] - 2026-12-12

First alpha release for the SONOFF NSPanel Pro 120, adding Zigbee coordinator mode over TCP and fixing idle screen-off.

### Added
- **Zigbee coordinator mode (TCP):** Exposes the NSPanel Pro 120's on-board EFR32MG21 radio to Home Assistant ZHA (`socket://<panel-ip>:6638`) behind the agent's radio firewall, automatically backing up SONOFF's Zigbee network over loopback before opening beyond localhost.

### Fixed
- **Idle screen-off:** Lowered the STK3A5x proximity threshold to `0.5 cm` so its binary `0.0` / `1.0` readings no longer keep the screen awake indefinitely.
