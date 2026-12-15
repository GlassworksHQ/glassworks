# Changelog: Glassworks for Shelly Wall Display XL

What changed in each release of Glassworks for the Shelly Wall Display XL (`dev.glassworks.shelly_xl`), for people
running one. The S1 app's changes live in the repo's [CHANGELOG.md](../../CHANGELOG.md), and the generic Android app's
changes live in [frames/generic-android/CHANGELOG.md](../generic-android/CHANGELOG.md).

A version's section is the release notes of `shelly-wall-display-xl-v<version>`. The first line of each version is what
Home Assistant shows on the update card.

## [Unreleased]

### Changed
- **The relay page follows the panel's language (draft German so far).** Home Assistant's entity names and the
  *Button N mode* options stay English, so automations keep working.
- **Kiln's Undo now uses a single restore flow on the Shelly Wall Display XL** instead of showing a second *recovery only* radio option that doesn't wipe `/data`; if Android won't start, *Panel won't start? Restore boot only* is available directly on the *Remove Glassworks* step.

### Fixed
- **The settings menu closes when a timer rings or Assist appears.** If you reopen the menu, it stays open as the timer or Assist updates.
- **Home Assistant's volume up and down move the panel's volume by a noticeable step,** about 7%, instead of 1% per press (#2462).
- **Switching Screen mode to Always in Home Assistant wakes the panel and keeps it awake.** You can still turn the screen off explicitly.
- **Kiln's Undo (*Keep your settings*) on the Shelly Wall Display XL no longer leaves Shelly's apps disabled or stuck
  in a reboot loop on Shelly 2.8.5 and 2.8.6.** Kiln no longer starts Shelly's launcher while Glassworks' boot image is
  still flashed (which could trigger a reboot back into Glassworks' first-boot provisioning and re-disable Shelly's
  apps), and now restores Stargate's Device Owner over ADB before restoring the stock boot image (#2346).
- **Kiln no longer stops after the loader stage (or loses Device Owner on reboot) on newer Wall Display XL units
  running Shelly 2.8.6 (`vBlake.7d50f31`).** Newer Blake firmware copies Stargate's device-owner templates from
  `/system/etc/stargate/` into `/data/system/` on every boot after Glassworks' `post-fs-data` hook, and leaves
  `user_setup_complete=0` so Stargate can also re-claim ownership via `dpm`. The Glassworks boot image (frame 0.2.1)
  now masks Stargate's templates in `/system/etc/stargate` for the boot (preserving Glassworks' Device Owner across
  reboots too), clears every owner and policy file Android reads, pins empty placeholders read-only on pre-install
  boots, sweeps again before `zygote` starts, and refuses `dpm` calls naming Stargate. On first installs (no active
  frame bundle) and with an updated frame bundle, first-boot provisioning also stops and restarts Android's
  framework once if Stargate is still protected, logging diagnostics to `dmesg`. Run Kiln again to get the new
  boot image.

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
