# Changelog: Glassworks for Shelly Wall Display XL

What changed in each release of Glassworks for the Shelly Wall Display XL (`dev.glassworks.shelly_xl`), for people
running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android app's
changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `shelly-wall-display-xl-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and more of Home Assistant drawn by Vitro (beta).**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-xl-v1.3.0-beta.1...shelly-wall-display-xl-v1.3.0-beta.2)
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
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/shelly-wall-display-xl-v1.2.0...shelly-wall-display-xl-v1.3.0-beta.1)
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
- **Automatic brightness picks up the room's light after a restart,** even when the light hasn't changed.

## [1.2.0] - 2026-12-22

**Install the Photos and Intercom shards (beta), use the panel in eight more languages (drafts), pick Vitro (beta) during setup, add your own wake word, and open Vitro dashboards faster.**

Everything since 1.1.8 in one release, the 1.2.0 beta included. The [Aqara S1 Plus
changelog](https://github.com/GlassworksHQ/glassworks/blob/main/CHANGELOG.md) lists the small Vitro fixes one by one,
under 1.2.0-beta.1.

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
- **Eight more languages, as draft translations.** Setup, Settings, the Manage page and the panel's own screens, the
  relay page included, can show German, French, Spanish, Italian, Brazilian Portuguese, Dutch, Polish or Swedish. They
  follow your Home Assistant profile's language, or Android's. What Home Assistant sees stays English, so automations
  keep working. Corrections are welcome.
- **Choose Vitro (beta) during setup.** Vitro draws your dashboard with Android views instead of a browser. Setup asks
  for the engine and the dashboard to open, and says how much of its first view Vitro can draw. Vitro moved out of
  Labs, to **Settings → Home Assistant & dashboard**. Browser stays the default.
- **Add your own wake word.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The word then
  shows up in Home Assistant next to the four built-in ones. (#3217)
- **Kiln helps more when you install.** It says what to do when a USB port is too weak to power the panel, and names
  other apps that may open over Glassworks. (#3561)
- **The Screen, Camera and Notifications pages offer their Home Assistant blueprints,** as on the Aqara S1 Plus.
  (#2832)
- **Switch the panel's relay on screen while Home Assistant is unreachable.** A tab appears on the right edge when Home
  Assistant stops answering. Pull it out, or tap it, for a switch per relay. It goes away when Home Assistant is back.
  The relay settings now have working switches too. (#3532)
- **The top button switches the relay while Home Assistant is unreachable.** Its LED shows whether the relay is on. When
  Home Assistant is back, the button and its LED go back to their own job. It stays out of the way if another button is
  in Relay mode, or if the wall switch isn't linked to the relay. (#3554)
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
- **The panel no longer shows up in Home Assistant as `localhost`.** If Shelly never gave it a name, it now uses its
  Glassworks name. You may have to restart the panel to see it. (#3561)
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
- **Home Assistant's volume up and down move the panel's volume by a noticeable step,** about 7%, instead of 1%.
  (#2462)
- **The settings menu closes when a timer rings or Assist appears.** If you open it again, it stays open.
- **The setup steps no longer snap back while you swipe.** (#3329)

## [1.2.0-beta.1] - 2026-12-21

**Beta of Glassworks 1.2: official Photos and Intercom shards, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added
- **Shards (beta) with official Photos and Intercom.** Install add-ons from the panel's Shards page or Manage, including the official Photos screensaver (`1.1.0`) and Intercom (`1.0.0`, beta).
- **Draft translations and custom microWakeWord manifest URLs on Manage.**
- **Faster Vitro with RTL layout support.** Ahead-of-time compilation, fewer layout passes, and right-to-left mirroring across dashboards and More Info. See the [repo changelog](../../CHANGELOG.md) for the full shared 1.2 beta notes.

### Changed
- **The relay page follows the panel's language (draft German so far).** Home Assistant's entity names and the
  *Button N mode* options stay English, so automations keep working.

### Fixed
- **The settings menu closes when a timer rings or Assist appears.** If you reopen the menu, it stays open as the timer or Assist updates.
- **Home Assistant's volume up and down move the panel's volume by a noticeable step,** about 7%, instead of 1% per press (#2462).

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

### Changed
- **Vitro pauses browser cards scrolled out of view** and resumes them as they come back, with the latest Home
  Assistant state.
- **On Home Assistant before 2026.12, Vitro shows saved cover positions** and opens Home Assistant's own controls for
  blinds that tilt.
- **Kiln's Undo is one restore flow on the Shelly Wall Display XL.** If the panel won't start, *Restore boot only* is
  on the *Remove Glassworks* step.
- **Kiln offers the backup download as soon as it saves the partitions,** checks for a different panel before Setup
  changes anything, and asks "How can we reach you?" on reports instead of for a GitHub username.

### Fixed
- **Kiln installs no longer stop after the loader, or lose the device owner on reboot, on newer panels with Shelly
  2.8.6.** Kiln's new boot image keeps Shelly's Stargate app from taking the device owner back at boot, so run Kiln
  again to get it. Frame update 1.1.8, released alongside, only helps the agent take the device owner back
  after Stargate has taken it.
- **Kiln's Undo with *Keep your settings* no longer leaves Shelly's apps off or the panel in a reboot loop** on Shelly
  2.8.5 and 2.8.6. Kiln gives the device owner back to Stargate before it restores the stock boot image.
- **Fresh Kiln installs on the Shelly Wall Display XL no longer offer frame 1.1.5 as an update.** The boot image
  Kiln writes already carries newer files than that bundle, so it reports the newest frame. Installing the offer
  would have swapped in the older bundle.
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

### Fixed
- **Kiln's Undo on the Shelly Wall Display XL no longer sticks on *Removing Glassworks*.** Shelly's launcher turns
  USB debugging off as soon as it starts, so Kiln now removes Glassworks first and turns Shelly's apps back on last.
- **Vitro's area cards include sensors and alerts from child devices** that take their parent's area.
- **In Vitro's cover dialog, a late error from an earlier command no longer clears the position you just asked for.**
- **Vitro keeps Activity on the current connection after Home Assistant reconnects.**
- **Vitro's sidebar menu button keeps keyboard focus** when the sidebar's rows refresh.
- **Vitro matches Home Assistant in smaller details:** the Add target picker (integration icons, names for unnamed
  devices, tree branches, right-to-left indents, sheet spacing), the Sources pane in History and Activity (checkboxes,
  entity groups, search field and filters), their titles on wide screens, and control sizes in compact More Info.

## [1.1.4] - 2026-12-12

**A short press of the side button turns the screen off or on, and Vitro draws History, Activity and more of the Home panel natively.**

### Added
- **A short press of the side button turns the screen off or back on,** even with the relay pane disabled.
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

**Introducing Vitro (experimental native Home Assistant dashboard renderer in Settings → Labs), AirPlay audio, Video & FCast casting, and Shelly 2.8.5 install & upgrade fixes.**

Everything since 0.2.0 — including the 1.0.9 beta pre-release and every Vitro improvement since — in one release.

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Draws your existing Home Assistant
  dashboards directly with Android views instead of a browser — off by default, with an automatic crash guard back to
  GeckoView. Includes HA's built-in Home overview (`/home`), 46 built-in cards, 15 tile features, 31 popular HACS cards
  (every Mushroom card but the update card, `mini-media-player`, `bar-card`, `clock-weather-card` when
  `sections.header.animated_icons` is `false` or the header is hidden, `custom:mod-card`, `custom:button-card`, Bubble
  Card's buttons/separators, `mini-graph-card`, and more), native SVG pictures by URL, themes, custom fonts, native
  WebRTC/HLS/MJPEG cameras, and isolated loopback browser islands for any other custom card. See
  [Try Vitro](../../docs/vitro.md) and the [Vitro compatibility check](https://www.glassworks.dev/blueprints#vitro-check).
- **AirPlay audio and What's playing audio halo.** Turn on **AirPlay** (AirPlay 1) under **Settings → Panes → Music**
  to stream from iPhones, iPads and Macs alongside Sendspin, and turn on **Show what's playing** for a pull-up
  bottom-edge audio halo with track progress, artwork, volume and remote controls ([AirPlay guide](../../docs/airplay.md)).
- **Video pane (alpha) and FCast casting.** Turn on **Settings → Panes → Video** to play video or audio links from
  Home Assistant (`play_media` action) full screen or in the audio halo, or turn on **FCast** to cast from phones
  using Grayjay or FCast senders ([Video guide](../../docs/video.md)).
- **Manual brightness slider and Thermal status.** Adjust fixed brightness under **Screen** when Auto brightness is
  off, and enable the **Thermal status** diagnostic entity in Home Assistant.

### Changed
- **The Beta channel takes SemVer betas like `1.1.0-beta.1`.** 1.0.9 and earlier skip them.
- **Faster startup and smoother page switches.** Opening another dashboard keeps the current view visible under a thin
  loading bar, background panes wait until the first draw, and Android AOT start profiles speed up launches.
- **Timers follow your Assist look and theme surfaces,** with a single-edge countdown beam (or tinted Orb) docked at
  the top center by default.
- **Music pane switches reorganized:** Home Assistant's Sendspin switch is now **Sendspin**, a new **Music** switch
  toggles the whole Music pane (AirPlay included), and the status sensor is **Sendspin status** (same entity IDs).
- **More dashboards stay native and leaner in Vitro:** generated dashboards sort names with ICU numeric collation,
  ignored YAML keys no longer force a web fallback, image caches trim under memory pressure, and Reload resets
  crash-fallback views.

### Fixed
- **The panel's Device page now has Update channel, Silent updates, and the Frame version and Frame update rows.**
  The Shelly Wall Display XL's page only linked to Android's settings. It now has the same rows as every other
  frame, on the panel and on the Manage page, so you can switch to Beta and install a frame update from here.
- **Shelly firmware `2.8.5` Device Owner install and upgrade recovery.** Kiln's boot patch clears Shelly Stargate's
  Device Owner files at `post-fs-data` on fresh installs, and upgraded panels finish clearing leftover owner
  placeholders so Glassworks recovers Device Owner and active admin automatically (comes with Kiln and the 1.1.0 frame
  update).
- **Kiln Undo preserves Shelly's cloud key and installs from the latest release.** Undo no longer wipes `/data` via
  `misc` (avoiding `ShellyProvisioning` errors), and **Set up → App** resolves the latest XL APK cleanly (comes with
  Kiln).
- **Vitro parity, pictures, and layout fixes:** duration sensors, thermostat current temperature (`19 °C`), locale-aware
  percent spacing, RTL sliders, empty YAML options no longer showing `"null"`, More Info state words and returning
  controls, sections window-resize reflow, island sizing/backgrounds/icons, `mini-media-player` overlay variables,
  native SVG pictures by URL, and large-install Home updates tile counts.
- **Full-screen subviews keep their back arrow,** in both the web view and Vitro, and **`--es open`** accepts Home
  Assistant paths.

## [1.0.9] - 2026-12-07

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Vitro draws your Home Assistant
  dashboards with the panel's own views instead of a browser, as in the S1 and generic Android apps. It's off by
  default. Whatever it can't draw the way Home Assistant does falls back to the web engine, and if the app keeps
  crashing with Vitro on, it turns Vitro off by itself and says why. See [Try Vitro](../../docs/vitro.md).
- **The panel can be an AirPlay speaker.** Turn on **AirPlay** under **Settings → Panes → Music**, or with the new
  **AirPlay** switch in Home Assistant (enable the entity first), and iPhones, iPads and Macs list the panel in their AirPlay menu. It's off by
  default. Whichever starts playing last has the speaker: while AirPlay plays, the Music Assistant player goes quiet
  and stays in sync with its group, and the other way round. AirPlay 1 for now; see the [AirPlay guide](../../docs/airplay.md).

### Changed
- **A new Music switch covers the whole Music pane.** Home Assistant's **Music Assistant player (Sendspin)** switch
  is now called **Sendspin**, and still turns the Music Assistant player on and off. A new **Music** switch turns the
  whole Music pane on and off, AirPlay included. The status sensor is now called **Sendspin status**. Both keep their
  entity IDs, so automations and dashboards keep working.

### Fixed
- **Kiln now installs cleanly on Shelly Wall Display XL panels running Shelly firmware `2.8.5` (`20261108-215335`) and newer.** Shelly `2.8.5` writes `/data/system/device_owner_2.xml` to claim Android Device Owner for `cloud.shelly.stargate`, which caused Android to protect Stargate from `pm disable-user`, leaving Stargate running and turning USB ADB off mid-install. Glassworks' boot loader now clears Shelly's Device Owner files at `post-fs-data` (never touching Glassworks' own owner) so first-boot disables Stargate cleanly and Glassworks claims Device Owner without manual steps. Comes with Kiln's boot patch.
- **Kiln Undo no longer wipes `/data` via `misc` on the Shelly Wall Display XL.** Real-panel testing showed that
  Android's `recovery --wipe_data` deletes Shelly's `shellyCloudDeviceKey` in `/data`, leaving Shelly's launcher stuck
  on a `ShellyProvisioning` error. Kiln now restores stock `boot` and U-Boot without touching `misc`, leaving Shelly's
  own in-app Factory reset to clear user settings safely. Comes with Kiln; the panel needs no update.
- **Kiln now installs Glassworks on the Shelly Wall Display XL from the latest GitHub release.** Before, clicking **Install Glassworks** at **Set up → App** failed with `installer file xl-apk is not in the manifest`. Comes with Kiln; the panel needs no update.

## [0.2.0] - 2026-12-03

**Over-the-air frame updates with post-quantum hybrid signing, first-install overlays in Kiln, and factory-reset Undo.**

### Added
- **Over-the-air frame updates.** Kiln now installs the hybrid bundle verifier and keyring in the boot image, and the
  app installs signed frame updates from Home Assistant's **Frame update** card without re-running Kiln. Panels
  installed before this release need one fresh Kiln boot patch to pick up the verifier.
- **System overlays staged in Kiln.** Fresh Kiln installs now bake the `hotspot-name` and `boot-strings` resource
  overlays into the boot image so they activate automatically on the next restart without waiting for a frame bundle.
- **Configurable screen rotation.** Manage now lets you choose the display orientation when mounting the panel in a
  non-default orientation.

### Changed
- **Undo can factory-reset the panel for you.** Kiln's Undo now starts on **Keep your settings**, which brings back
  Shelly's launcher with your Wi-Fi and settings. **Reset to Shelly factory settings** first brings back Shelly's
  launcher and removes Glassworks when Android is running, then restores the original software and has the panel erase
  itself on its next start, so it comes back to Shelly's first-run setup with nothing to do on the screen. Before, it
  asked you to reset from Shelly's settings, which the install had turned off. Comes with Kiln; the panel needs no
  update.
- **Device settings link moved to the Device tab.** Android's system settings shortcut now lives on the Device tab in
  Manage alongside other device controls.

## [0.1.0] - 2026-12-01

**First beta release of Glassworks for the Shelly Wall Display XL.**

Turn the Shelly Wall Display XL into an open Home Assistant wall panel over USB without opening the case—with full
local hardware control, Assist voice, Sendspin audio, browser Kiln installation, and one-click Undo back to stock
Shelly software.

### Added
- **Full-screen Home Assistant dashboard and native ESPHome device.** Runs your Home Assistant dashboard on GeckoView
  with Noise-encrypted ESPHome entities, radar presence wake, ambient light sensing, and browser Manage.
- **Relay, wall switch, and bezel button pane (on by default).** Controls the latching mains relay, reports the wired
  wall switch input with an optional local link toggle, and exposes all four physical bezel buttons and their LEDs—each
  button configurable as a Home Assistant event button, a stateful switch, or a local relay toggle.
- **On-board climate and hardware sensors.** Exposes the built-in CHT8305 room temperature and humidity sensors alongside
  RK3566 SoC temperature diagnostics.
- **Hardened USB ADB and silent updates.** Closes stock firmware's unauthenticated network ADB (port 5555), enforces
  RSA key authentication (`ro.adb.secure=1`), lets you manage approved USB computers in Manage → Security, and installs
  app updates silently from Home Assistant.
- **Glassworks boot splash and animation.** Replaces the Rockchip RSCE bootloader splash and binds a 1280 × 800
  Glassworks boot animation without touching `/system` or `/odm`.
