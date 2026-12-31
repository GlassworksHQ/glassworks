# Changelog: Glassworks for generic Android

What changed in each release of Glassworks for generic Android (`dev.glassworks.generic_android`, Android 8 and
newer) and its legacy build (`dev.glassworks.generic_android.legacy`, Android 6 and 7, the lululemon Mirror
included), for people running one. The S1 app's changes are in the repo's [CHANGELOG.md](../../CHANGELOG.md).

Both builds share this file and one version sequence. A version's section is the release notes of
`generic-android-v<version>` and of `generic-android-legacy-v<version>`, whichever of the two is released
([docs/releasing.md](../../docs/releasing.md#glassworks-for-generic-android-and-its-legacy-build)). The first
line of each version is what Home Assistant shows on the update card. A change only one build gets says which.

## [Unreleased]

## [1.3.0-beta.2] - 2026-12-31

**Timers in every room, a second wake word, replies on any speaker, a screen that dims instead of turning off, and an easier start for Glassworks Pocket.**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights since 1.3.0-beta.1. [Every
change](https://github.com/GlassworksHQ/glassworks/compare/generic-android-v1.3.0-beta.1...generic-android-v1.3.0-beta.2)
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
- **Switch a wall panel to Glassworks Pocket** in its settings, and keep your dashboard and your sign-in. After this
  update, Glassworks also asks how you want to use it if it hasn't been set up yet.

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
- **Glassworks Pocket finds your Home Assistant more easily.** It says when it's still looking, and what to check if it
  finds nothing.
- **Android 6 and 7.0 stay connected** to a Home Assistant with a Let's Encrypt certificate.

## [1.3.0-beta.1] - 2026-12-29

**Control lights over your photos, zoom into your energy use, manage several panels from one browser, and try Glassworks Pocket, your dashboards as an app on a phone.**

A beta for panels on the **Beta** update channel. A panel that installs it stays on it until 1.3.0 comes out. It can't
go back to 1.2.0. Vitro is still a beta too. These are the highlights. [Every change since
1.2.0](https://github.com/GlassworksHQ/glassworks/compare/generic-android-v1.2.0...generic-android-v1.3.0-beta.1) is on
GitHub.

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
- **Glassworks Pocket** is new for phones and tablets on Android 8 and later. Choose it at first setup to use your
  dashboards like an ordinary app, with a separate sign-in for each home.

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

**Use Glassworks in eight more languages (drafts), pick Vitro (beta) during setup, open Vitro dashboards faster and add your own wake word. Android 8 and later also get the Photos and Intercom shards (beta).**

Everything since 1.1.8 in one release, the 1.2.0 beta included. The small Vitro fixes are grouped here. 1.2.0-beta.1
below lists its own one by one. Both builds get every change unless a line says otherwise.

### Added

- **Shards (beta), on Android 8 and later: add-ons, starting with Photos and Intercom.** The legacy build for Android
  6 and 7, which the lululemon Mirror runs, doesn't have them.
  - **Photos** shows a clock over your pictures while the screen is idle, from Home Assistant's media or an Immich
    album.
  - **Intercom** lets panels call each other, encrypted, with no server to set up. It also rings, answers and places
    calls with a SIP door station or phone system, and shows the door's H.264 video. The panel sends audio only. Home
    Assistant sees who rang, and can call, answer and hang up.
  - **In the version from GitHub,** you install them from the **Shards** page, on the device or in Manage.
    Installing one turns it on and restarts the app. A Home Assistant administrator can also install one from someone they trust, in Manage, with a
    file or a link. That one starts turned off. Developers can [write their
    own](https://github.com/GlassworksHQ/glassworks/blob/main/docs/shards-authoring.md) (developer preview).
  - **In the Google Play version,** Photos and Intercom are built in and update with the app. It can't install others.
- **Eight more languages, as draft translations.** Setup, Settings, the Manage page and the app's own screens can show
  German, French, Spanish, Italian, Brazilian Portuguese, Dutch, Polish or Swedish. They follow your Home Assistant
  profile's language, or Android's. What Home Assistant sees stays English, so automations keep working. Corrections
  are welcome.
- **Choose Vitro (beta) during setup.** Vitro draws your dashboard with Android views instead of a browser. Setup asks
  for the engine and the dashboard to open, and says how much of its first view Vitro can draw. Vitro moved out of
  Labs, to **Settings → Home Assistant & dashboard**. Browser stays the default.
- **Add your own wake word.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The word then
  shows up in Home Assistant next to the four built-in ones. (#3217)
- **The Screen, Camera and Notifications pages offer their Home Assistant blueprints,** as on the Aqara S1 Plus.
  (#2832)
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

- **Vitro dashboards open faster on slower devices.** The app compiles Vitro's code ahead of time, and Vitro does less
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
- **The device returns to its saved dashboard when the screen times out.** To keep another page on screen, turn off
  **Return to dashboard when idle** in Screen settings. (#3145)
- **Kiln points tablets that only run 32-bit apps to the 32-bit build.** (#3074)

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
- **On edge-to-edge screens, Vitro stays clear of the status bar, cutouts and the navigation bar.** (#2960, #2973,
  #2975)
- **Devices with 1 GB of memory no longer run out of it and restart in a loop.** The browser engine runs in fewer
  processes there. The setup steps no longer snap back while you swipe. (#3329)
- **Glassworks starts on Android 8 and 9 when the system is slow to start its service.** (#2767)
- **Home Assistant's volume up and down move the same share of the range on every device,** about a fifteenth. (#2462)
- **The settings menu closes when a timer rings or Assist appears.** If you open it again, it stays open.

## [1.2.0-beta.1] - 2026-12-21

**Shards (beta) with official Photos and Intercom, draft translations, faster Vitro with RTL support, and custom wake words.**

### Added

- **Shard settings can pick Home Assistant entities, hold lists, colors and times of day, and show some settings only when another says so (developer preview).** On the panel and in Manage (#2491).
- **Install the official Photos and Intercom shards from the Shards page, on the panel or in Manage (GitHub version).** Under Add a shard, Glassworks downloads each one from GitHub, checks it's exactly the copy this version expects, and installs it turned off. A shard your device can't run says why.
- **Each shard says how it's doing under its name on the Shards page, on the panel and in Manage.** Photos says where its photos come from or why Immich can't be used; Intercom whether it's connected to your SIP server or ready for calls between panels.
- **The Google Play version comes with the official Photos and Intercom shards built in.** Turn each one on or off under Shards, on the panel or in Manage; they update with the app. It can't install other shards: that's the GitHub version.
- **Install shards (beta) on Android 8 and later, in the GitHub version.** Sign in to Manage as a Home Assistant administrator to install add-ons from people you trust. Upload a `.gwp` or paste a link, check who published it, their key and what it uses, then type the code the panel shows. Turn it on under Shards on the panel or in Manage. The Photos shard can show a clock over pictures from the panel or Home Assistant while the screen is idle.
- **Camera, Notifications, Assist, Video, Bluetooth proxy, Diagnostics and Music now follow the panel's language, with a draft German translation.**
- **Panel settings and the Manage page now follow your Home Assistant language, with a draft German translation.**
- **Every panel’s Screen, Camera and Notifications pages offer their Home Assistant blueprints,** not just the Aqara S1’s. (#2832)
- **Holding the Home Assistant title or menu button in Vitro’s sidebar opens Home Assistant’s sidebar editor,** as it does in Home Assistant. Closing the editor returns you to the same page. (#2833)
- **Add your own wake word from a microWakeWord manifest URL.** On Manage, paste the address of an ESPHome `micro_wake_word` manifest. The panel downloads the model, shows its progress, and offers the word in Home Assistant’s wake word select next to the four built-in ones. (#3217)
- **Alpha support for the Shelly Wall Display X1i, and compact setup screens for square panels.** The 4-inch 720×720 Shelly Wall Display X1i installs and undoes in Kiln over USB without opening the case. Square touch panels use a compact setup layout with a full, scannable QR code. (#3259)

### Changed

- **Choose Vitro (Beta) and a dashboard during setup.** The panel and Manage show how the opening view should render, Vitro moves out of Labs into Home Assistant & dashboard, and compatible official shards have illustrated cards and install enabled after confirmation.
- **The latest Kiln and setup instructions, the screen wake warning and the GitHub link in About now follow your language.**
- **Vitro dashboards open faster on slower panels.** The app compiles the libraries that Vitro’s cards and cameras use ahead of time, and the video player no longer keeps a hidden video surface when nothing plays. On an NSPanel Pro 120, the heavy reference dashboard’s median open went from 12.5 s to 7.3 s. (#3057, #3077)
- **Vitro draws one-line text a little faster.** Names, labels and states no longer measure their text twice; they look the same. (#3081)
- **Panels return to the saved dashboard when the screen times out.** To keep a subview or a page opened by Home Assistant on screen, turn off **Return to dashboard when idle** in Screen settings. (#3145)
- **Kiln points tablets that only run 32-bit apps to the 32-bit build.** When the browser can’t tell which build fits, the download page shows a clear “Get the 32-bit build” option for when Android says “App not installed”. (#3074)
- **Vitro does less layout work on slower panels.** When a dashboard keeps missing its frame budget, Vitro groups more cards together, so large dashboards finish building in fewer layout passes. Closing a video or browser surface no longer makes Vitro recheck every card for transparency. (#3202, #3204)

### Fixed

- **The settings menu closes when a timer rings or Assist appears.** If you reopen the menu, it stays open as the timer or Assist updates.
- **Home Assistant's volume up and down move the same share of the range on every device,** about a fifteenth, instead of one step of Android's media volume (1% on some tablets) or a tenth where the volume is fixed (#2462).
- **Vitro’s Shortcut cards keep their default label and icon when you leave those options blank.** An empty description no longer shows “null”.
- **Vitro’s Clock and Date cards use your Home Assistant preferences when you leave the time zone or clock format blank.** A blank Date title also keeps the same spacing as in Home Assistant.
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
- **Glassworks no longer fails to start on Android 8 and 9 when the system is slow to start its service.** (#2767)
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

### Changed
- **Vitro pauses browser cards scrolled out of view** and resumes them as they come back, with the latest Home
  Assistant state.
- **On Home Assistant before 2026.12, Vitro shows saved cover positions** and opens Home Assistant's own controls for
  blinds that tilt.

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
- **Fresh Kiln installs on the lululemon Studio Mirror 1.1 no longer offer frame 1.1.7 as an update.** The boot image
  Kiln writes carries the same files as that bundle, so it now reports frame 1.1.7.
- **Vitro matches Home Assistant in smaller details:** heating and cooling shading in climate history and statistics
  graphs, shopping and to-do list checkmarks, the dashboard toolbar buttons and menu icon spacing, the light group hue
  track and color wheel, the headers, date range and Sources search in History and Activity, the camera stream badge
  (its border, and keyboard focus without a gray box) and connection details, and the vacuum's buttons on tall sheets.

## [1.1.6] - 2026-12-13

**Lets lululemon Studio Mirror 1.1 panels on frame 0.1.0 install signed frame updates from Home Assistant.**

### Fixed
- **Mirror 1.1 frame updates on boot image 0.1.0:** falls back to the loader's root-verified properties when `/data/glassworks-pub/frame-bundle` is owned by root but blocked from opening by SELinux Enforcing, so existing Mirror 1.1 panels can install frame update 1.1.6 over Wi-Fi without reflashing.

## [1.1.5] - 2026-12-13

**Vitro follows your Home Assistant theme and draws the sidebar, dashboard title, tabs and menus natively.**

### Added
- **Network ADB, off unless you turn it on.** On the lululemon Studio Mirror 1.1 (direct builds, not Google Play), Manage → Security can open ADB over the network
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
- **Glassworks recognizes the lululemon Studio Mirror 1.1** as its own portrait, wall-mounted frame (alpha). On a
  rooted Mirror 1.1, direct builds (not Google Play) get the root frame agent: silent app and frame-bundle updates from
  Home Assistant, time zone sync, and approving or revoking USB debugging computers from the Manage page.

### Changed
- **Vitro's More Info matches Home Assistant's for more devices:** separate On and Off buttons for lights and fans in
  an unknown state, the climate dialog's supported temperature controls and long menu labels, fan speeds and timers on
  short and tall panels, and Start cleaning next to the vacuum's area list.
- **Switching dashboards in Vitro keeps the current one in view** under the loading bar.
- **Assist shortcuts and buttons keep Vitro dashboards native** and use the panel's voice assistant when there is one.

### Fixed
- **The Bluetooth proxy page fits narrow screens:** on phones its tiles go two to a row instead of being cut off.
- **Vitro's area cards include sensors and alerts from child devices** that take their parent's area.
- **In Vitro's cover dialog, a late error from an earlier command no longer clears the position you just asked for.**
- **Vitro keeps Activity on the current connection after Home Assistant reconnects.**
- **Vitro's sidebar menu button keeps keyboard focus** when the sidebar's rows refresh.
- **Vitro matches Home Assistant in smaller details:** the Add target picker (integration icons, names for unnamed
  devices, tree branches, right-to-left indents, sheet spacing), the Sources pane in History and Activity (checkboxes,
  entity groups, search field and filters), their titles on wide screens, and control sizes in compact More Info.

## [1.1.4] - 2026-12-12

**Auto brightness stays on with Android's Adaptive brightness, and the Camera pane wakes phones whose proximity sensor reads "near".**

### Fixed
- **Auto brightness stays on when you turn it on,** also with Android's own Adaptive brightness on (#1962).
- **The Camera pane wakes the screen again on phones whose proximity sensor reads "near" while the screen is off**
  (#1922).
- **Home Assistant remembers skipped frame updates when Glassworks restarts.**
- **Custom camera cards that reach their add-on through Home Assistant's ingress** (like scrypted-camera-card) load in
  Vitro and keep a live connection.
- **Vitro matches Home Assistant in smaller details:** parent device names, right-to-left separators, the vacuum's
  Clean areas spacing, and empty states in panel views.

### Added
- **Vitro draws History and Activity natively:** History's charts, date range, sources pane and Add target
  picker, and Activity as a timeline or a list.
- **More of the Home panel opens natively in Vitro:** the Climate, Security and Maintenance pages, and the Media
  players, Other devices and area views. Admins still get Home Assistant's Edit area and Assign area dialogs.
- **Vitro's More Info matches Home Assistant's for more devices:** locks (code prompt and Open door confirmation),
  fans, media players (artwork, progress, volume, source and sound mode), switches, input booleans and sirens.
- **Sections views with sidebar tabs open natively in Vitro.**
- **About asks, once and quietly, for a star on GitHub.**

## [1.1.3] - 2026-12-11

**Setup no longer closes the app, and Samsung screens wake by themselves again; Vitro draws climate and light More Info natively.**

### Fixed
- **Setting Home Assistant's address during setup no longer closes the app.** Before Glassworks was your Home app, the
  app closed when it restarted to load your Home Assistant, and you had to open it again. Android blocked the restart's
  reopening, because the app wasn't on screen by then. It now reopens itself while it's still on screen, so setup goes
  on by itself. The menu's Restart app and switching engines had the same problem and are fixed too (#1926).
- **On a phone, the Camera pane wakes the screen when someone walks up.** A phone's proximity sensor only sees a hand
  a few centimetres away, but the Camera pane treated it as the panel's own presence sensor and kept the camera closed
  (#1922). The camera now watches for people alongside it, and a hand over the proximity sensor still wakes the screen.
- **On Samsung phones and tablets with Android 13 or newer, the screen wakes by itself again.** The app never asked for
  permission to show notifications, so Android kept them off, and Samsung's One UI won't let an app whose notifications
  are off turn the screen on: not when someone came near, nor for Home Assistant, voice, or notifications (#1930). The
  app now asks during setup on Android 13 and newer, and Kiln allows them when it installs the app. If they stay off on
  a Samsung, Screen settings and the Manage page say the screen can't wake itself and how to allow them.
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
- **The dashboard no longer gets stuck on "Unable to connect to Home Assistant" after signing in.** On some tablets
  (a Galaxy Tab S6 in #1890), GeckoView kept the app's helper installed but never started it, so the dashboard never
  got the panel's sign-in. The app now notices, starts the helper again and reloads the page. The legacy build's
  lockdown gets the same fix. The cause was the app restarting itself during setup, right after it installed the
  helper, before GeckoView had saved it; the restart now waits a moment for that.
- **Vitro: the Home panel's summaries no longer open an empty "New section" page.** In 1.1.1, tapping Lights, Climate,
  Security or Maintenance on the Home panel Vitro draws opened an empty "New section" page with no way back. They now
  open Home Assistant's own page, and Back or Home Assistant's back arrow returns to the Home panel.
- **Vitro entities rows with an option left empty.** A button row with an empty `action_name` shows "Run" instead of
  "null", and a weblink row with an empty `name` or `icon` shows no name or no icon, as Home Assistant does.
- **Vitro: scenes and light, switch or cover groups open Vitro's own More Info.** Their members show as tiles under
  the controls, as in Home Assistant's dialog, instead of the dialog opening in Home Assistant's page. A group with a
  light in color mode still opens Home Assistant's dialog, until Vitro draws the color control.

### Added
- **A Google Play build, ready for its first upload.** `dev.glassworks.play` is the Android 8+ app as Google Play
  installs and updates it: it never downloads an update itself. When Play serves a newer version, Home Assistant's
  update card says so, and Install opens Google Play on the panel, where someone taps Update. It isn't on Play yet.
- **Download the APK, no USB cable needed.** The generic Android page on glassworks.dev has a **Download APK** button,
  and Kiln's Android page links the same download when you have no cable or your browser can't use USB. It opens
  Kiln's download page on the tablet, which picks the build that fits: 64 or 32-bit, or the legacy build for
  Android 6 and 7.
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

**Introducing Vitro (experimental native Home Assistant dashboard renderer in Settings → Labs), AirPlay audio, Video & FCast casting, 1-tap Obtainium, battery & thermal sensors, and sharper camera presence.**

Everything since 1.0.0 — including the 1.0.9 beta pre-release and every Vitro improvement since — in one release for both Android 8+ and the Android 6–7 legacy build.

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Draws your existing Home Assistant
  dashboards directly with Android views instead of a browser — off by default, with an automatic crash guard back to
  the web engine (both builds; the Android 6–7 legacy build has seen less testing so far). See
  [Try Vitro](../../docs/vitro.md) and the [Vitro compatibility check](https://www.glassworks.dev/blueprints#vitro-check).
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
- **1-tap Obtainium install for Android 8+ devices.** Added a pre-configured [Obtainium](https://obtainium.imranr.dev/)
  install link on `glassworks.dev/frames/generic-android` and in `frames/generic-android/README.md` that tracks
  `generic-android-v*` releases and auto-selects `arm64-v8a` or `armeabi-v7a`.
- **AirPlay audio and What's playing audio halo.** Turn on **AirPlay** (AirPlay 1) under **Settings → Panes → Music**
  to stream from iPhones, iPads and Macs alongside Sendspin, and turn on **Show what's playing** for a pull-up
  bottom-edge audio halo with track progress, artwork, volume and remote controls ([AirPlay guide](../../docs/airplay.md)).
- **Video pane (alpha) and FCast casting.** Turn on **Settings → Panes → Video** to play video or audio links from
  Home Assistant (`play_media` action) full screen or in the audio halo, or turn on **FCast** to cast from phones
  using Grayjay or FCast senders ([Video guide](../../docs/video.md)).
- **Battery level, charging, and Thermal status in Home Assistant.** Tablets with a battery report **Battery level**
  and **Charging** (plus opt-in **Battery temperature**, **Charger type** and **Battery health**), and Android 10+
  devices add an opt-in **Thermal status** diagnostic entity.
- **Live screen rotation and manual brightness slider.** Pick **Default**, **Landscape**, **Landscape (flipped)**,
  **Portrait**, **Portrait (flipped)** or **Auto** under **Screen → Rotation** (or via Home Assistant's **Screen
  rotation** select), and adjust fixed brightness under **Screen** when Auto brightness is off or on devices without a
  light sensor.
- **Mirror's Manage page names Lemon Glass Panes `v1.0.1226`** (legacy build).

### Changed
- **The Beta channel takes SemVer betas like `1.1.0-beta.1`.** 1.0.9 and earlier skip them.
- **Faster startup and smoother page switches.** Opening another dashboard keeps the current view visible under a thin
  loading bar, background panes wait until the first draw, and Android AOT start profiles speed up launches.
- **Timers follow your Assist look and theme surfaces,** with a single-edge countdown beam (or tinted Orb) docked at
  the top center by default.
- **Music pane switches reorganized:** Home Assistant's Sendspin switch is now **Sendspin**, a new **Music** switch
  toggles the whole Music pane (AirPlay included), and the status sensor is **Sendspin status** (same entity IDs).
- **Android settings shortcut moved to the device page.**
- **More dashboards stay native and leaner in Vitro:** generated dashboards sort names with ICU numeric collation as
  Home Assistant does, ignored YAML keys no longer force a web fallback, section titles / entity-filter conditions /
  logbook targets draw natively, image caches trim under memory pressure, and Reload resets crash-fallback views.

### Fixed
- **Camera presence no longer triggers on lighting changes.** Switching lights on or off, smart dimmers fading, passing
  clouds, camera auto-exposure settling, and localized lamps or hallway lights no longer wake the panel or report false
  presence, while people walking up still trigger as before.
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
- **`--es open` accepts Home Assistant paths** (such as `/history` or `/logbook`) with Vitro on or off, including on
  the legacy build.
- **Calmer setup screens on Android 6 and 7 with animations off.**

## [1.0.9] - 2026-12-07

### Added
- **Vitro: an experimental native dashboard renderer, in Settings → Labs.** Vitro draws your Home Assistant
  dashboards with the device's own views instead of a browser. It's meant for low-power panels, where the browser is
  the heaviest thing running. It's off by default. Whatever it can't draw the way Home Assistant does falls back to
  the web engine, and if the app keeps crashing with Vitro on, it turns Vitro off by itself and says why. See
  [Try Vitro](../../docs/vitro.md).
  - It draws 40 of Home Assistant's built-in card types and many popular HACS cards natively, including most of
    Mushroom, Bubble Card's buttons and separators, button-card, mini-graph-card, auto-entities, swipe-card,
    stack-in-card, vertical-stack-in-card and layout-card, with your themes, fonts and the card-mod styles it can draw.
  - **Mushroom's media player card is drawn natively too,** as Mushroom draws it: the track and artist, its play,
    skip, shuffle, repeat and power buttons for what the player can do, and the volume slider, mute and volume
    buttons one control at a time, with a button to switch between them.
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
  - Both builds have it. The legacy build for Android 6 and 7, which the lululemon Mirror runs, has seen the least
    testing so far, so expect rough edges there.
- **What's playing can show on the dashboard.** Turn on **Show what's playing** under **Settings → Panes → Music**
  (or its new switch in Home Assistant), and the bottom edge of the screen glows softly in your theme's colors while
  Music Assistant or AirPlay plays. When a track starts, a small card rises above the glow for a few seconds with the
  title, the artist and the cover; drag the tab in the middle of the glow up to see the track, its progress and the
  panel's volume, with Play, Pause, Previous and Next for Music Assistant (and for AirPlay when the device playing
  offers its remote control). The dashboard stays usable everywhere else,
  Close hides it until the next track, and it leaves a few seconds after the music stops. It's off by default, so music playing through the whole house doesn't change your
  dashboard unless you ask.
- **The panel can play a video or audio link from Home Assistant.** Turn on the new **Video** pane under
  **Settings → Panes → Video**, then call the panel's `play_media` action from a script or automation. A video plays
  full screen with touch controls in the colors of your theme, and a link with no picture plays as a soft glow
  along the bottom edge that you can pull up for its controls. Close stops it, and a **Video** sensor tells Home Assistant whether it's playing, paused or idle. It's off by
  default and in alpha; see the [Video guide](../../docs/video.md).
- **Phones can cast videos and music to the panel.** Turn on **FCast** under **Settings → Panes → Video**, or with the
  new **FCast** switch in Home Assistant (enable the entity first), and Grayjay and FCast's sender apps list the panel.
  What you cast plays in the Video player, and your phone keeps control of pause, seeking, speed and its own volume.
  It's off by default, and while it's on anyone on your network can cast; see [Cast from a phone](../../docs/video.md#cast-from-a-phone-fcast).
- **The panel can be an AirPlay speaker.** Turn on **AirPlay** under **Settings → Panes → Music**, or with the new
  **AirPlay** switch in Home Assistant (enable the entity first), and iPhones, iPads and Macs list the panel in their AirPlay menu. It's off by
  default. Whichever starts playing last has the speaker: while AirPlay plays, the Music Assistant player goes quiet
  and stays in sync with its group, and the other way round. AirPlay 1 for now; see the [AirPlay guide](../../docs/airplay.md).
- **The Mirror's Manage page names Glass Panes' newest image.** A Mirror flashed with the lemon glass panes 2AO
  v1.0.1226 release outside Kiln shows that image by name, as it does images 1 to 3. Comes with the legacy build.
- **Configurable screen rotation.** Pick **Default**, **Landscape**, **Landscape (flipped)**, **Portrait**,
  **Portrait (flipped)**, or **Auto** (on devices with a working orientation sensor) under **Screen → Rotation** on the
  device or the Manage page to override the default orientation live without restarting. A matching **Screen rotation**
  select entity is also available in Home Assistant (disabled by default).
- **Manual brightness slider.** Turning **Auto brightness** off under **Screen** (or on devices without a light sensor,
  such as the lululemon Studio Mirror) now shows a **Brightness** slider on the device and the Manage page.
- **Battery level and charging in Home Assistant.** A tablet with a battery now reports **Battery level** and
  **Charging** on its ESPHome device, so an automation can switch a smart plug on at a low level and off at a high
  one. **Battery temperature**, **Charger type** and **Battery health** are there too, off until you turn them on.
  Devices without a battery, the lululemon Mirror included, don't get them.
- **Thermal status in Home Assistant.** A new diagnostic entity, **Thermal status**, says when Android slows the device
  down to cool it (`none`, `light`, `moderate`, up to `shutdown`). It's off until you turn it on in the device page, and
  needs Android 10 or newer, so the legacy build doesn't have it.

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
- **Android settings moved to the device page.** The shortcut to Android's settings app now lives on the device's own
  settings page instead of **Screen**.
- **Changing pages keeps the current page on screen.** Opening another dashboard or page now leaves the one you're
  on in place, with a thin loading bar along the top edge until the new one is ready, the way a browser does, instead
  of the startup screen. A page that's ready right away, such as another view of the same dashboard, shows no bar at
  all. The startup screen still covers the panel for the first load, signing in, and when Home Assistant can't be
  reached.
- **The dashboard shows sooner after the app starts.** The app now waits to start its voice assistant, music player
  and ESPHome device until the dashboard starts to show, or the setup screen does, so they no longer slow down the
  first draw. If neither shows within 10 seconds, for example when Home Assistant can't be reached, they start
  anyway. Once started, they work as before.
- **The app starts faster.** The app now tells Android which of its code runs at start, so Android prepares that code
  ahead of time the next time it optimizes its apps, and Android 10 and older check less of the app's code at every start.

### Fixed
- **In full screen, a subview keeps its back arrow, so you can always leave it.** With Full screen on (the default),
  Home Assistant's header is hidden, and a subview's back arrow went with it, so a panel that opened a subview could
  get stuck there. A subview now keeps Home Assistant's header with its back arrow and title, in both the web view and
  Vitro. Other views still fill the screen with no header.
- **`--es open` takes a path on your Home Assistant.** `adb shell am start … --es open /history` (or `/logbook`,
  `/config/dashboard`, with any query) now opens that page on the Home Assistant your dashboard is on, as a full
  address always did, with Vitro on or off. Before, the app handed the bare path to its browser, which didn't open it
  as a Home Assistant page: on the legacy build the screen said the address wasn't
  your Home Assistant's.

## [1.0.0] - 2026-12-01

**Glassworks 1.0 is here — the first stable release for Android tablets and the lululemon Studio Mirror. Requires Home Assistant 2026.11 or newer for notifications.**

Glassworks 1.0 brings everything from 0.9.0–0.9.2 together into our first stable release for both Android 8+ devices and the Android 6–7 legacy build (including the lululemon Studio Mirror): your own Home Assistant dashboard full screen, one native ESPHome device, local Assist voice, Sendspin audio, lighting-invariant camera presence, rich notifications, Bluetooth proxy, and browser Manage.

**Upgrading**

1. Update Home Assistant to 2026.11 or newer so it can set the device's encryption key (older versions can't send
   `notify` messages).
2. Install 1.0.0 from the update card. Both builds update in place from 0.2.0 or newer and keep their sign-in and
   settings.
3. On the Mirror, the app and the Mirror frame update separately. The frame changes only when Kiln flashes the Mirror
   again.

### Added
- **Pick your dashboard anywhere.** Glassworks fetches your Home Assistant dashboards right after sign-in—choose one
  during setup, switch anytime from Settings or Manage without restarting, or use the **Dashboard** select entity in
  Home Assistant.
- **One volume for everything the panel plays.** A new **Sound** page, your device's volume buttons, and Home
  Assistant's *Speaker* volume and mute control voice, timers, notifications, Music Assistant, and dashboard sound
  together (on fixed-volume devices such as some TV boxes, it sets everything except the dashboard's own sound).
  **Critical alerts** still play at full volume even when muted.
- **First-run settings hint.** Touchscreens show a short one-time hint after setup pointing to the 5-tap settings
  corner.

### Changed
- **Stronger local security by default.** Sensitive Home Assistant controls (notifications, **Dashboard URL**,
  **Sign out**, **Start Wi-Fi setup**, and **Open device settings**) now require an encrypted ESPHome connection (set
  automatically by Home Assistant 2026.11+). Only your Home Assistant and configured secure hosts get microphone and
  camera access, and another device on your network can no longer replace sign-in.
- **Softer chimes and cleaner Kiln setup.** Voice wake and timers play gentler chimes, and Kiln asks for Chrome or
  Edge up front, verifies app downloads against GitHub's published SHA-256, and explains USB driver or permission
  errors clearly.
- **Warmer, clearer first-boot onboarding.** Rewrote the setup screens across Wi-Fi, Home Assistant sign-in and
  adoption, pane selection, camera and device setup, automatic updates, and the first-run settings hint with friendlier
  wording, concrete Home Assistant steps, a live countdown while Bluetooth Wi-Fi setup is allowed, and a clear restart
  prompt when Bluetooth setup times out.

### Fixed
- **Android 15+ (16 KB memory pages) and voice stability.** Switched the wake-word engine to LiteRT so 16 KB
  memory-page devices run cleanly, and fixed an edge case where turning voice off as the microphone opened left it
  active.
- **lululemon Studio Mirror polish (legacy build).** Smooth upright camera streaming at full speed, clean backlight
  sleep and wake without lines, reliable Wi-Fi and Bluetooth setup across restarts, and full Android 6 Bluetooth
  proxy (*Listen and connect*) support.
- **First-try sign-in and screen wake.** Bare addresses, `:80`/`:443` origins, and `.local` hosts sign in cleanly on
  the first try; Manage pairing codes keep the screen awake; and setting the screen to stay on wakes a sleeping
  display right away.

## [0.9.2] - 2026-11-28

**Bluetooth devices Home Assistant connects to now work through the Mirror, with steadier sign-in, simpler addresses and softer chimes.**

### Changed
- **Softer voice chimes.** The wake word and finished timers now play a soft, rounded chime that swells in and
  rings out, instead of electronic beeps. The timer chime is the wake chime followed by a higher one, so it still
  stands out as an alert.

### Fixed
- **Listen and connect works on Android 6, the Mirror included.** In *Listen and connect*, Home Assistant could
  connect to a Bluetooth device through the panel but then saw only one of its services, so a lock, a heart-rate
  strap or anything else it has to connect to never worked. It now sees every service the device has. Legacy
  build only.
- **Home Assistant on standard HTTP (port 80) or HTTPS (port 443) now signs in and loads cleanly.** Discovering or
  saving an address with an explicit `:80` or `:443` used to mismatch the browser's normalized page origin, causing
  the panel to refuse dashboard authentication tokens, dashboard lists, theme updates, and permissions. Default ports
  are now stripped from origins and omitted for port 80 discovery.
- **Home Assistant addresses entered without `http://` or a port now work.** Typing a bare address such as
  `192.0.2.10` or `homeassistant.local` in Settings or manual setup now fills in `http://` and port `8123`
  automatically, while explicit `http://` and `https://` addresses keep their scheme and port. Invalid addresses
  are rejected with an inline error instead of being saved.
- **Sign-in errors and loading timeouts no longer trap the panel on the connecting screen or leave a blank dark screen.**
  If Home Assistant rejects authentication without revoking the panel's token (for example during a temporary error or
  IP ban), the panel now stops bouncing between the dashboard and the login page, hides the connecting screen right
  away, and reveals Home Assistant's launch screen on auth failure or fallback timeout so any error is visible.
- **Changing Screen settings to stay on wakes a sleeping panel right away.** Setting *Turn off when idle* to *Never*
  or turning *Wake when someone's near* off from Manage or Settings now wakes a sleeping or blacked-out display
  immediately instead of leaving it dark until restart.
- **Lockdown messages are no longer hidden behind the connecting screen.** When the legacy browser engine blocks a
  page or waits on its lockdown, the connecting screen now steps aside so you can read the message. In the legacy
  build.
- **Manage sign-in clarifies how to show a panel code and keeps the screen awake while it is displayed.** On the
  Manage sign-in page, the fallback link now reads *Show a code on the panel* so it is clear you need to click it to
  display a code, and the panel keeps its screen awake for the full 5 minutes while a code is on screen instead of
  dimming on its idle timeout.
- **Manage's Log page now captures app logs on Android 6.** Older Android builds do not support `logcat -v epoch`,
  which left Manage's Log showing only Manage events; Glassworks now falls back to `threadtime` format on Android 6
  so app, sign-in, and screen logs appear as expected. In the legacy build.

## [0.9.1] - 2026-11-27

**One volume for everything the panel plays, and a round of fixes for the lululemon Mirror: a real camera picture, Wi-Fi that stays on, and a screen that wakes without lines.**

### Added
- **One volume for everything the panel plays.** The new **Sound** page in the panel's settings and on the Manage
  page sets the volume of voice replies, timers, notifications, Music Assistant, and the dashboard's own sound,
  with a mute switch. It is Android's media volume, so the device's volume buttons move it too. Home Assistant's
  *Speaker* volume and mute now control the same thing, so turning the panel down in Home Assistant quiets all of
  it, not only announcements. The Music page's slider is now called
  **Music volume** and sets Music Assistant's level under it. On the few devices whose volume Android keeps fixed,
  such as some TV boxes, it still sets everything but the dashboard's own sound.
- **Critical alerts play at full volume.** A critical notification's alert tone now plays at full volume, even
  when the panel is turned down or muted, and the volume goes back to where it was after each tone.

### Fixed
- **Kiln recovers from a brief USB hiccup during the Mirror's first start.** On Windows and slow first boots,
  a brief `getprop` stall or busy USB handle while reconnecting used to stop the install instead of retrying.
  Kiln now waits for the dropped connection to close, retries transient busy errors, and allows more time per
  first-start read. Comes with Kiln, not the app.
- **Setup wakes a sleeping Mirror instead of staying dark.** When a no-touch Mirror enters setup while its
  screen is blacked out (for example, after losing Wi-Fi), it now turns the backlight back on and keeps the
  screen awake until setup finishes.
- **Kiln explains a USB connection this computer won't open.** When Windows or Linux won't let the browser open
  the Mirror or the panel, or another program such as adb already holds it, Kiln now says which it is and what to do,
  instead of saying it disconnected. The Mirror's fastboot screen also shows the one-time USB setup for Windows
  (WinUSB via Zadig) and Linux (a udev rule), with a link to the steps. Comes with Kiln, not the app.
- **Kiln checks the Mirror's and Android's app against GitHub's own checksum.** The app Kiln downloads from a release
  is now checked only against the SHA-256 GitHub publishes for it, as the S1's already was, never against the
  checksum file that comes from the same download server as the app. Comes with Kiln, not the app.
- **The Mirror's Done screen no longer says its stock software can't come back.** After an install on the stock
  software, Done offered to restore the original system and then said, right under it, that the install couldn't go
  back to lululemon's software. It now only offers the restore. *Install Glassworks instead* on a community image
  also opens the recommended install, on the stock software, as the first screen does. Comes with Kiln, not the app.
- **Another device on your network can no longer replace the panel's Home Assistant sign-in.** Once the panel is
  signed in, its sign-in page only lets you sign in again from a browser signed in to the panel's Manage page. To use
  another account, sign the panel out first. The panel's web pages also answer only to the panel's own address now,
  which blocks pages on other sites from reaching them.
- **Changing the language from Kiln no longer leaves the old dashboard running.** When Kiln sets the panel's
  language, or the system font size changes, the panel now closes the old dashboard page before it opens the new
  one, so the two don't both hold memory.
- **Glassworks no longer crashes on devices with 16 KB memory pages.** The wake word engine's native library was
  built for 4 KB pages. On a device that uses 16 KB pages, the app crashed as soon as the wake word started and
  kept crashing each time Android restarted it. Debug builds on Android 15 and newer also showed an "Android App
  Compatibility" warning at start. The engine is now LiteRT, TensorFlow Lite under its new name, whose library
  is built for both page sizes, so the wake word works there too.
- **Setup over Bluetooth stays findable on the Mirror.** On Android 6 and 7, a hiccup while the panel updated what
  it broadcasts could leave it invisible to the phone or browser setting it up, with nothing trying again. It now
  tries again a few times, and if Bluetooth still refuses, setup stops and says why. Legacy build only.
- **The Mirror's camera shows a real picture.** Home Assistant used to show the Mirror's camera as mostly solid
  green with a streaky band, in stills and in the video stream alike. The panel asked the camera for a slower frame
  rate than it runs well at; it now asks every camera for its normal rate. If a camera still sends empty frames, the
  panel never passes them on and restarts the camera.
- **The Mirror's camera stands upright.** Its snapshots used to come out upside down and its video stream on its
  side, because the Mirror's camera reports the wrong mounting. Both now stand as you see the room, and the stream is
  portrait on the Mirror. Every camera's stream now turns the same way its snapshots do.
- **The panel waits its turn when another app has the camera.** It used to try for the camera every few seconds,
  several times at once, which on Android 6 could crash the system's camera and audio service. It now waits a
  little longer after each try, up to a minute, and takes the camera as soon as the other app lets it go.
- **The Mirror's camera stream runs at full speed.** With the video stream on, the Mirror's camera slowed to about
  7 frames a second, because it copied every frame for motion detection too. Motion detection now looks at a few
  frames a second while the stream gets all of them.
- **The Mirror keeps its Wi-Fi on after a restart.** On the Mirror's stock software, a quick restart could find
  the Wi-Fi chip not ready yet, and Android then switched Wi-Fi off and kept it off, so the panel stayed offline
  until someone turned Wi-Fi back on. Glassworks now turns Wi-Fi back on by itself when that happens, trying for a
  couple of minutes. A Wi-Fi you switch off on purpose stays off. Kiln's in-place install also sets Wi-Fi's switch
  back on when it finds it off. And when the setup hotspot finds Wi-Fi switched off, it turns Wi-Fi on and gives
  your saved network a few minutes to join before it opens, so it no longer takes the panel offline for 15 minutes.
- **The Mirror's screen never stays dark while it's awake.** On the Mirror, brightness 0 turns the backlight off, so
  a panel whose system brightness was at 0 came up awake but black, and waking it from Home Assistant didn't help.
  Glassworks now keeps the Mirror's screen at a visible level whenever it's awake, whatever the system or manual
  brightness says. Sleep still turns the backlight off. In the legacy build.
- **App updates fail fast when "Install unknown apps" is turned off.** On Android 8 and newer (unless Glassworks is a system app or device owner), starting a Home Assistant update without "Install unknown apps" allowed used to download the APK, open Android's refusal dialog, and wait 10 minutes before reporting a timeout. Glassworks now stops right away and tells you to enable "Install unknown apps" in Android's settings.
- **Wi-Fi setup over Bluetooth finishes on the Mirror.** When Home Assistant or its phone app sent the Wi-Fi
  details over Bluetooth, the Mirror joined the network, but the phone or Home Assistant kept saying it was
  connecting because the Mirror dropped the Bluetooth connection before it could report back. It now stays
  connected and reports the join, so the setup finishes. In the legacy build.
- **The Mirror's screen wakes without lines across it.** When the Mirror went idle or Home Assistant turned its screen off, it used to come back with lines across the picture until it was unplugged. Now it avoids Android's display-off path and sleeps the way lululemon's own software did — dropping the backlight to zero under a black screen so waking brings the picture straight back. In the legacy build.
- **A Wi-Fi network you give Glassworks stays saved after a restart on Android 6 and 7.** The legacy build joined
  the network from Kiln or your phone, but Android forgot it at the next restart, so a lululemon Mirror on its stock
  system asked you to send Wi-Fi from a phone every time it started. It now keeps the network, as Android 8 and newer
  always did.
- **The first Home Assistant sign-in after an install works on the first try.** Entering Home Assistant's address
  restarts the app once, and a sign-in started just then, like Kiln's, was forgotten by the time Home Assistant sent
  you back, so the panel said "This link has expired" until you signed in again. The panel now remembers a sign-in
  in progress across the restart.
- **The first sign-in no longer fails with "Can't reach Home Assistant" when you enter a `.local` address.**
  Android 11 and older can't look up names like `homeassistant.local`, so the panel reaches Home Assistant through
  the address it finds on your network. A sign-in started before the panel had found that address kept the name and
  failed, and it only worked when you tried again. The panel now finishes the sign-in through the address it has
  found by then, waiting a few seconds for it if needed.
- **The dashboard no longer keeps drawing behind another app after Android closes it.** When Android closed the
  dashboard's page to free memory while another app was in front, the page the panel opened in its place kept
  running as if it were on screen until you came back to the panel. It now waits in the background, as the page did
  before Android closed it.
- **Kiln asks for Chrome or Edge before it starts.** In a browser that can't talk to USB devices, such as Firefox or
  Safari, Kiln's Mirror and Android pages now say so on their first screen, as the S1 page does. Before, the Mirror
  page let you download and build its whole system image first, then stopped at the first USB step. Comes with Kiln,
  not the app.
- **The Mirror's setup screen no longer points at its own hotspot's address.** On a Mirror still running its stock setup mode with no Wi-Fi, the Wi-Fi step said to open `http://192.168.43.1:8099/setup` on a computer, an address no computer on your network can reach. It now waits for Wi-Fi and says why the setup Wi-Fi isn't up. On every device, the address Glassworks shows and hands to Home Assistant (setup page, sign-in code, Thread join, camera, *IP address*) comes only from the Wi-Fi or Ethernet network Android is connected to, never from a hotspot or tethering.
- **Only Home Assistant gets the microphone and the camera.** The panel used to hand the microphone, the camera and
  every other page permission to any page it showed, without asking. Now only pages on your Home Assistant and on the
  secure hosts in the panel's settings get them. A link that leads off your dashboard, or another site framed inside it,
  is refused, and the panel's log says so. An `allow` attribute on the frame doesn't change that: a site framed in
  your dashboard needs to be one of the secure hosts too. Permissions an older version saved for other sites, including
  framed ones, are forgotten when the app starts.
- **Some Home Assistant controls need the encryption key.** Until Home Assistant gives the panel its key, anyone on
  your network can reach the panel's ESPHome connection. **Dashboard URL**, **Sign out**, **Start Wi-Fi setup
  (Bluetooth)** and **Open device settings** now work only over the encrypted connection, so once Home Assistant has
  set the key, no other device can point the panel at its own page. Home Assistant 2026.11 or newer sets the key by
  itself when you add the panel; do that from a network you trust. On an older Home Assistant, change these on the
  panel or on the Manage page. The speaker, reload, restart and the other everyday controls work as before.
  Notifications sent with the `notify` action need the key too, so a stranger on your network can't put an alert on
  the screen. On an older Home Assistant, `notify` calls fail until you update it.

## [0.9.0] - 2026-11-24

**The last release before 1.0. For Android 8 and newer it's the first release since 0.2.0, and brings everything in 0.3.0; the legacy build moves up from 0.3.0.**

What 0.3.0 added (themes and the Assist edge glow, the notifications and Bluetooth proxy panes, setup with no touch on the lululemon Mirror) is in [its notes](https://github.com/GlassworksHQ/glassworks/blob/main/frames/generic-android/CHANGELOG.md#030---2026-11-23).

### Fixed
- **Setup and settings fit a phone's screen.** On a phone, setup used to cut off its headings and hide what each step asks, and settings squeezed each page into a sliver beside its list. Now setup shows its steps across the top when the phone is upright, keeps every heading, QR code and button on screen, and scrolls a long step. Settings opens on its list of pages and shows each page across the whole screen, with **‹ Settings** to go back. Tablets and wall panels look the same as before.
- **Kiln installs Glassworks on the Mirror again.** Since Kiln moved to Glass Panes image 3, building the Mirror's system stopped with "no room for … libxul.so". Kiln now clears out the image's own kiosk app and the apps a Mirror never uses before it adds Glassworks, so the app fits with room to spare.

## [0.3.0] - 2026-11-23

**Themes and an edge glow for Assist, notifications and Bluetooth proxy panes, and setup with no touch on the lululemon Mirror.**

### Added
- **Appearance themes, Assist edge glow, and timer board.** A new *Appearance* page (on the panel and in Manage) adds five light/dark themes, a Custom color picker, and a **Home Assistant** theme that mirrors your dashboard's colors and dark mode (plus a toggle to follow Home Assistant's dark mode with any theme). Themes apply to both Assist and timers. Assist now shows as an **edge glow** by default, keeping your dashboard visible (the orb is still a pick under *Assist* on the *Appearance* page): the whole border swells and brightens with your voice, light trails around the edges while Assist thinks, and it rests in the corners while the reply plays. Three or more active timers group into a single **timer board** card.
- **Notifications and Bluetooth proxy panes (both builds).** Show rich Home Assistant notifications on screen (on by default; non-touch displays auto-dismiss untagged high/critical alerts after 2 minutes) and relay nearby BLE sensors to Home Assistant over an encrypted connection (off by default).
- **Security page for reset and network setup.** Reset app and pane settings while keeping Wi-Fi, logs, and Home Assistant pairing intact—or open/close 30-minute network setup—from *Settings → Security* or Manage (with on-panel code confirmation).
- **ONVIF push motion events.** Local network video recorders and Home Assistant's ONVIF integration now receive motion alerts immediately over authenticated subscriptions.
- **Public beta in Kiln & pane selection during setup.** `kiln.glassworks.dev/android` and `kiln.glassworks.dev/lululemon-mirror` now install the latest release directly (no test links needed) and let you choose which panes to enable during setup.
- **Update channels (Stable / Beta).** Choose between Stable and Beta releases from the device page in Settings or Manage.
- **The Samsung Galaxy Tab A 10.1 (2016) is a tested device.** The community ran Glassworks on an SM-T580 with LineageOS (64-bit), so it now has its own page on glassworks.dev, Kiln recognizes it by its model, and the app keeps it in landscape. Tested devices also say who tested them and on which Android, and a new *Device report* form on GitHub makes it easy to tell us how your own device did.
- **Send a device report from Kiln, no GitHub account needed.** After installing with Kiln, *Tell us how it goes* opens a short form with what Kiln read about your device already filled in (model, Android version, ABI, how you installed it). Add what worked and what didn't, see exactly what will be posted publicly, and Kiln opens the report on GitHub for you. Nothing is sent until you press Send, and you can always open it on GitHub yourself instead. Comes with Kiln, not the app.
- **Kiln installs Glass Panes' newest Mirror image, and lets only your browser in.** Both Mirror options in Kiln now use Glass Panes image 3. That image has one computer's USB key built in that isn't published, so Kiln puts your browser's key in its place, whether you install Glassworks or plain Glass Panes. Glassworks also leaves out the image's own kiosk app, so it doesn't run alongside. On the Mirror, Manage names the new image and shows a computer the image lets in as such. Comes with Kiln; the Manage part comes with the legacy build.

### Changed
- **Calmer, clearer wording across Glassworks and Kiln.** Rewrote onboarding steps, settings descriptions, Manage dialogs, sign-in pages, and Kiln install/recovery screens in plainer, more explanatory American English—removing leftover "kiosk" and protocol jargon, explaining why steps are needed, and clarifying what stays safe while waiting or recovering.

### Fixed
- **Kiln installs on tablets that run 32-bit Android.** Some tablets have a 64-bit chip but run only 32-bit apps, such as Samsung's own Android 8.1 on the Galaxy Tab A 10.1. Kiln now reads which one the tablet runs and installs the 32-bit build there. From the tablet's own browser it does the same wherever the browser says which one it runs, and otherwise offers the other build if the first doesn't install.
- **lululemon Studio Mirror & legacy Android 6–7 stability.** Keeps the Mirror locked upright in portrait across updates, reduces camera streaming RAM with 720p hardware encoding, prevents premature camera restarts during startup, re-notifies the legacy web engine during sustained low memory so dashboards reload less often, and restores device Wi-Fi and hotspot settings reliably after an interrupted setup hotspot.
- **Touchless setup & notification polish.** Keeps non-touch screens awake during setup, removes tap-only buttons and persistent notification pills on non-touch displays, fits the timer done screen cleanly on portrait screens, and enables automatic Bluetooth and hotspot Wi-Fi setup on the Mirror without touch input.
- **Setup flow, camera, and sensors.** Keeps the setup screen visible across the post-Wi-Fi restart and immediately after on-panel sign-in, reports the camera entity available as soon as ESPHome connects, returns accurate ONVIF snapshot sizes, formats *Screen and sensors* in plain English, updates Home Assistant's *Silent updates* sensor immediately after permission changes, and stops prompting for system log access on Android 10 and newer.
- **The screen stays on while Assist answers.** The screen no longer turns off in the middle of a voice run when the idle timeout hits, whether Assist is listening, thinking or reading a long answer, with the orb or the edge glow. The idle countdown starts again once the run is over.
- **Kiln's app download picks up where it stopped.** When the connection drops while Kiln downloads Glassworks for your tablet or Mirror, it carries on from where it was instead of failing, and when the download server is busy it waits a moment and tries again. The download still has to match the hash published with the release before Kiln uses it.

## [0.2.0] - 2026-11-19

**The first release of Glassworks for Android tablets and panels, with Assist, Sendspin and the camera pane.**

Experimental: run on a lululemon Mirror and a Pixel Tablet so far, not yet on other devices.

### Added
- **Allow a new computer over USB on a panel with no touchscreen.** On the lululemon Mirror (the legacy build), the Manage
  page's **Security** section shows a computer that asks for USB debugging, with its fingerprint, and
  **Allow this computer**. Allowed computers are listed with **Remove**, and the panel lets each one in
  every time it connects. Only a Home Assistant administrator can allow or remove one, and the Log
  records each, with the fingerprint. Android's own "Allow USB debugging?" no longer stays over the dashboard on
  a screen without touch: the Security page is where you answer it. Needs a fresh flash with Kiln: an update
  over an older install doesn't get the two permissions it needs.
- **The lululemon Mirror shows its frame version.** Its device page in the settings and on the Manage page has a
  *Frame version* row: the version of the Mirror's image, the Glass Panes release plus what Kiln adds. A Mirror flashed
  before Kiln wrote it shows *Before 1.0.0* and its Glass Panes image. A *Frame update* entity in Home Assistant
  says when a newer one is out; you install it by flashing the Mirror again with Kiln. Tablets and other devices
  show neither, as Google or their maker updates them.
- **Glassworks as an app for any Android device.** It shows your Home Assistant dashboard full screen, and
  adds the device to Home Assistant over ESPHome with its screen, its sensors and the panes its hardware allows:
  Assist with timers on a device with a microphone, Sendspin on one with a speaker, the camera pane on one with a
  camera. It names itself after the device. Android 8 and newer.
- **A legacy build for Android 6 and 7.** The same app on an older browser engine (GeckoView 144), which opens
  only your Home Assistant. It is its own app with its own updates, and the build the lululemon Mirror runs.
- **Know when a tablet is on its dock.** A Pixel Tablet has a *Docked* sensor in Home Assistant, on while it
  sits on its dock and off when you lift it off, and its page in the settings and on the Manage page says
  *Docked* or *Not docked*. Another tablet gets both once it has been on a dock; ordinary tablets have neither.
- **Setup makes a downloaded app the panel on its own.** Installed from the device's own browser, the app shows
  a *This device* step after Panes with the two things Kiln would set: make it the home screen, and let it turn the
  screen off when idle. Each is one button that opens Android's own page or dialog. Turning the screen off makes
  Glassworks a device admin, so turn that off in Android's settings before you uninstall it. Kiln sets both, and
  setup skips the step when both are on already. Once it shows, it stays until you tap Continue or Not now. The
  Device page shows both as rows. In Kiln's `/android`, the grant that was called "Screen on and off" is now
  *Secure settings*, and "Lock the screen" is *Turn the screen off*, which is what each does.
- **Setup offers silent updates when it can.** On a new setup, a *Silent updates* step follows Panes when
  updates would ask for a tap and something can change that. On Android 12 or newer it opens Android's "Install
  unknown apps" page for Glassworks. On Android 6 to 11, and on newer Android while this release targets an older
  API than Android wants for silent updates, it says a device owner skips the tap, with a QR code to Kiln. It's
  never required: Continue or Not now moves on. A device already set up doesn't see it, and one whose updates
  already install by themselves (the Mirror, a device owner) skips it.
- **Updates from Home Assistant.** Each build offers only its own releases on its update entity. On Android 12
  and newer with "Install unknown apps" allowed, as device owner, or as a system app (the Mirror), an update
  installs without a tap. The *Silent updates* sensor says which applies.
- **The screen stays on, and says when a screen lock gets in the way.** The screen stays on until someone picks
  a time in **Settings → Screen → Turn off when idle**. On a device with a PIN, pattern or password, the Screen
  settings and the Manage page say in amber that someone has to unlock it after the screen turns off, and how to
  avoid that: turn the lock off in Android's settings, or keep the screen on.

### Fixed
- **The camera recovers by itself when it stops sending frames.** If the camera opens but sends no picture for
  5 seconds, the camera pane now closes it and opens it again, at once the first time and then less and less often
  while it stays silent. Before, presence and the stream stayed dead until something else reopened the camera, such
  as turning *Camera privacy* on and off. This was seen on the lululemon Mirror's first open after a flash.
- **With Screen mode set to always, walking up no longer turns on a screen you turned off.** If you turn the screen
  off from Home Assistant, it stays off when someone comes close, whether the panel senses them with its own sensor
  or with the camera pane. *Presence* in Home Assistant still turns on. In the presence mode, walking up still wakes
  the screen, as before.
- **A wrong Wi-Fi password on the lululemon Mirror no longer needs a reflash.** Send the right password with Improv,
  over USB from a computer or over Bluetooth, and the Mirror replaces the network Kiln saved and joins. Before, Android
  refused, and only a second flash fixed it. Comes with the next flash: the copy Kiln writes into the Mirror's image must
  have it. Legacy build only.
- **The Mirror uses less memory, and its drawing no longer dies when the screen turns off.** The legacy build
  draws in the app's own process instead of a separate GPU process, which Android killed whenever the screen went
  off or a system dialog came up. It also no longer runs GeckoView's crash helper, which did nothing for the app
  and was restarted about once a minute. Legacy build only. Not yet run on a real Mirror.
- **No crash when the app may not use the microphone.** Without the Microphone permission, voice no longer tries to
  open the microphone, which on Android 6 could crash the app. The Assist page on the device and on the Manage page
  says *Voice isn't allowed to use the microphone*, and Home Assistant's *Voice status* reads *Microphone not
  allowed*. Once the permission is given, voice starts listening within a few seconds. Both builds.
