# Changelog

What changed in each release of Glassworks for the Aqara S1 Plus, for people running a panel. The
first line of each version is what Home Assistant shows on the update card. Releases are built by the
Release button, [`.github/workflows/release.yml`](.github/workflows/release.yml), which publishes the matching section
below as the release notes. Glassworks for generic Android and its legacy build have their own:
[frames/generic-android/CHANGELOG.md](frames/generic-android/CHANGELOG.md).

## [Unreleased]

### Added
- **Vitro draws generated dashboards itself.** With Vitro on, a dashboard with no saved config shows Home Assistant's
  empty "New section" view natively, and a dashboard or view saved as Home Assistant's original auto-generated
  Overview (`strategy: original-states`) is generated on the panel the way Home Assistant generates it, from the same
  areas, devices and entities, and drawn natively instead of in Home Assistant's frontend. A card in it that Vitro
  doesn't draw yet, such as a scene's buttons or the energy card, still opens that view in Home Assistant's frontend.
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
- **Vitro draws mini-graph-card itself.** With Vitro on, a mini-graph-card no longer opens in its own small web
  page: Vitro draws its smoothed, filled line, its name, icon and state, the legend, the bound labels, the extremes and
  color thresholds the way the card does, for one entity or several. A card that uses an option Vitro doesn't draw yet,
  such as bars or a `card_mod` style, still shows in its web page as before.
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
- **Labs shows how Vitro draws your dashboard.** With Vitro on, *Settings → Labs*, on the panel and on the Manage page,
  says how the view on screen is drawn: all natively, natively with some cards in small browser views of their own, or
  by Home Assistant's frontend. It lists each card that runs in a browser view, with where it sits in the dashboard and
  why, and shows how each view of the dashboard is drawn. It follows the view on screen as it changes, and the Manage
  page's Engine tile says the same in a few words and opens Labs.
- **Vitro, an experimental native dashboard renderer, in a new Labs section.** Turn on *Vitro renderer* under
  *Settings → Labs*, on the panel or the Manage page, and after the app restarts your Home Assistant dashboard is drawn
  with the panel's own views instead of a browser. Vitro draws a card natively only when it can match Home Assistant's
  look: a custom card it can't draw shows in a small browser view, and a view it can't draw, such as one with a map,
  opens as Home Assistant draws it. It's off by default, and while it's off the app shows your dashboard in its browser
  as it always has. If the app keeps crashing or freezing right after it starts with Vitro on, it turns Vitro off by
  itself, and Labs and the Manage page say why.
- **Vitro plays cameras over WebRTC, as Home Assistant does.** With Vitro on, a camera that Home Assistant streams
  over WebRTC (through go2rtc, Nest and other integrations) plays that way, with low delay and hardware decoding.
  Cameras without WebRTC, or where it doesn't connect, play HLS or MJPEG as before, and a camera goes back to WebRTC
  once Home Assistant is back after a restart. Nothing changes in Home Assistant.
- **Vitro handles touches, confirmations and errors the way Home Assistant does.** With Vitro on, a tap just off a
  toggle switch still flips it instead of opening More Info, and More Info's bottom sheet closes when you swipe it
  down. An action that asks for confirmation shows Home Assistant's own dialog in your language, and skips it for users
  the dashboard exempts. When Home Assistant turns an action down, or the connection is lost, a message says so for
  10 seconds, and after a network outage the panel reconnects as soon as the network is back.
- **Vitro dashboards with live cameras scroll more smoothly.** With Vitro on, a live camera that's scrolled out of
  view stops drawing its video until it's back on screen, so cameras you can't see no longer slow down the rest of the
  dashboard.
- **Vitro scrolls long dashboards more smoothly.** With Vitro on, a dashboard with many cards now draws only the
  cards on screen and near it as you scroll, and a card's value that updates often (a power or temperature sensor)
  no longer makes the whole dashboard lay out again. Cards look the same as before.
- **Live cameras on Vitro cost the panel less, and HLS cameras start sooner.** With Vitro on, each video frame
  now redraws only the video, not the whole camera card around it, and the camera's still picture is no longer
  drawn under the video once it plays, so a dashboard with several live cameras leaves the panel more room for
  everything else. A camera that plays over HLS starts once it has half a second of video instead of two and a half.
- **Cards with a double-tap action now work in Vitro.** A card, row, badge or chip with a double-tap action used to
  fall back to Home Assistant's page. Vitro now draws it natively, and times taps and holds the way Home Assistant
  does: with a double-tap action set, a single tap waits a quarter of a second for a second one, and a hold runs when
  you let go after half a second.

### Changed
- **Timers follow your Assist look and theme surfaces.** With **Edge glow** picked on the **Appearance** page (the
  default), running timers now show a single-edge countdown beam alongside compact theme-tinted glass pills, break out
  around all four edges in amber for the last 10 seconds, and finish with a full-perimeter theme glow and floating
  caption that keeps your dashboard in view. Switching **Assist** to **Orb** keeps the circular rings and full-screen
  orb completion stage, now with glass tinted to each theme's background.
- **Timers start at the top center by default.** New panels dock running timers at the top center so the top edge
  belongs to timers and the bottom edge stays clear. If you already dragged your timers somewhere else, they stay
  where you put them.
- **Vitro draws Mushroom's person, lock and humidifier cards itself.** With Vitro on, these three cards are drawn
  natively the way Mushroom draws them, instead of in a small web page inside the dashboard. The person card shows
  Mushroom's home, away and zone badge in its colors, the lock card shows the same buttons as Mushroom for each state
  (lock, unlock, open, and the clock while it locks or unlocks), and the humidifier card shows the current humidity,
  its action badge, a tap that turns it on or off and the target humidity slider.
- **Vitro draws vertical-stack-in-card and modern-circular-gauge itself.** With Vitro on, a vertical-stack-in-card
  shows its cards as one card with no gaps or borders between them, each keeping its own background, as Home
  Assistant does, and a view that holds one with Home Assistant's own cards inside it no longer opens in Home
  Assistant's frontend, as long as the stack uses only what Vitro draws: one with its `styles` option, for example,
  still opens there. modern-circular-gauge's standard gauge fills its slot as it does in Home Assistant, with no
  browser behind it, and counts down to a timestamp sensor's time. A half or full gauge, a needle, a second or third
  entity, a graph or a template still shows in a browser island.
- **Vitro draws seven more tile features itself.** With Vitro on, a tile with the climate mode buttons, the target
  temperature buttons, a cover's position slider, a light's color temperature slider, a media player's volume slider or
  playback buttons, or a vacuum's commands stays in Vitro instead of opening its view in Home Assistant's frontend, and
  looks and acts as Home Assistant's does: the controls appear only for an entity that supports them, and a button that
  can't act right now is grayed out. The climate modes as a dropdown, the target temperature as a slider and a light's
  favorite colors still open in Home Assistant's frontend.
- **Vitro draws an automation's details itself.** With Vitro on, tapping an automation opens Vitro's own details
  instead of waiting for Home Assistant's: its on/off switch, when it last ran, and Run actions.
- **Vitro draws a timer's details itself.** With Vitro on, tapping a timer opens Vitro's own details instead of
  waiting for Home Assistant's: the time left counting down, the hours, minutes and seconds to start it for, Start,
  Pause, Set, Cancel and Finish as the timer allows, and your presets. Editing the presets still opens Home
  Assistant's dialog.
- **Vitro's centered details dialogs cast Home Assistant's shadow.** On a wide screen with Android 9 or later, every
  details dialog Vitro draws itself (lights, covers, timers, updates and the rest) now has the soft shadow Home
  Assistant gives its dialogs, and it fades in and out with the dialog.
- **Vitro starts faster after a restart.** Your theme shows right away and your dashboard appears as soon as its
  states arrive, because Vitro keeps the last layout, theme and custom card list on the device. It never keeps the
  state of your home or your sign-in.
- **A new Music switch covers the whole Music pane.** Home Assistant's **Music Assistant player (Sendspin)** switch
  is now called **Sendspin**, and still turns the Music Assistant player on and off. A new **Music** switch turns the
  whole Music pane on and off, AirPlay included. The status sensor is now called **Sendspin status**. Both keep their
  entity IDs, so automations and dashboards keep working.
- **Vitro opens large sections dashboards faster.** With Vitro on, a sections view shows its first screen right away
  and adds the cards below it a few at a time, as masonry views already did, and it draws only the cards near the
  screen as you scroll. The first screen stays put while the cards below it fill in.
- **Vitro draws a cover's details itself on Home Assistant 2026.12.** With Vitro on, tapping a cover opens Vitro's
  own details again instead of waiting for Home Assistant's, and they look like 2026.12's redesign: the cover drawn as
  what it is (a shade, a blind, a curtain, a garage door, a gate or an awning) at its position, a handle you drag to
  move it, Open, Stop and Close, the position and tilt switch for a blind that tilts, and your favorite positions.
  Editing the favorites still opens Home Assistant's dialog.
- **Vitro's sliders and pickers on the dashboard answer at once.** With Vitro on, a brightness, color temperature,
  fan speed, cover position, volume or number slider stays where you let go of it, and a picked mode or option shows
  right away, everywhere the dashboard shows that device, instead of waiting for the device to report back. If Home
  Assistant turns the change down, or the device never reports the new value within a few seconds, the dashboard goes
  back to what Home Assistant last reported. Buttons, alarms, scenes and scripts still wait for the device.
- **A tile's lock switch waits for the lock.** With Vitro on, a lock's switch on a tile no longer shows "unlocked" (or
  "locked") before the lock reports it, so a jammed lock never looks open.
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
- **Vitro draws your dashboard the way your Home Assistant does, including 2026.12.** With Vitro on and Home
  Assistant 2026.12, covers take 2026.12's blue and its door and gate buttons, a sensor's graph stays flat while the
  sensor reports nothing, a timer can show the time it finishes, today's forecast shows a high or low of 0°, an
  update's details show the release's own notices, a media player's details show its Stop button, and buttons and
  switches follow a theme that sets only its primary color. On an older Home Assistant, Vitro keeps that version's
  look.
- **Vitro dashboards open faster and stay smoother while values change.** With Vitro on, big dashboards build their
  cards with less work, history graphs and sensor graphs read their history in the background, and a value that keeps
  changing, such as a power sensor or a clock with seconds, no longer makes the whole dashboard lay itself out again.
  Nothing looks different.
- **Vitro dashboards with many entities cards are ready sooner after they open.** With Vitro on, each plain row of an
  entities card, a light or switch with its toggle or a sensor with its value, is now built from one view instead of
  four, so a long dashboard spends less time building its cards once its first screen is up. Rows look, read aloud
  and respond to taps exactly as before.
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
- **Vitro cuts a scrolling box in a Markdown card at its edge.** With Vitro on, a box in a Markdown card set to
  `overflow: auto` or `scroll`, such as the one Home Assistant puts around every table, is now cut at its edge, as
  Home Assistant shows it before you scroll it. Vitro used to draw what didn't fit past the box, so a wide table ran
  on to the card's edge. Vitro doesn't scroll the box, so the part that's cut off stays hidden.

### Fixed
- **Calmer setup screens on Android 6 and 7 with animations off.** With **Remove animations** (or the animator scale
  at 0) on, the connecting light, the "Waiting for Home Assistant" pulse and the Improv spinner now hold still. Before,
  they redrew the screen nonstop on these Android versions, which kept the app busy the whole time.
- **Vitro's modern-circular-gauge no longer stays half drawn after its sensor comes back.** With Vitro on, a gauge
  whose sensor went unavailable partway through its ring's sweep, then came back at the same value, kept the ring where
  the sweep stopped. Now the ring shows the value at once when the warning clears, as Home Assistant's card does.
- **Vitro's live cameras no longer sit on a blank HLS stream.** With Vitro on, a camera whose HLS stream still shows
  nothing 30 seconds after its video area is ready on screen moves on to the next stream it can play, WebRTC if it
  hasn't failed yet, else the camera's MJPEG stream, and tries video again later, instead of waiting on a blank picture.
  A camera that plays HLS keeps showing it when it tries WebRTC again, after the screen wakes or Home Assistant's
  connection comes back, instead of dropping to MJPEG while four cameras already play video.
- **Vitro centers a device's controls in a tall details sheet.** With Vitro on, on a portrait screen such as the
  lululemon Mirror, the details of an alarm, a vacuum, a cover, a light, a switch, a fan, a lock or a thermostat put
  their controls in the middle of the sheet, as Home Assistant does, instead of right under the state. A vacuum's fan
  speed and a thermostat's modes sit at the bottom. Landscape panels such as the S1 and tablets look as before.
- **Vitro's details sheet no longer closes Glassworks when something in it goes wrong.** With Vitro on, a control in
  an entity's details (More Info) that hits an error closes the sheet, the way a card that fails shows Home Assistant's
  error card, instead of closing the app. A sheet opened before the entity's state arrived shows its full controls once
  the state comes (a color light's brightness and color, a fan's speed). A lock that can open, and a fan with presets,
  a direction or oscillation, open Home Assistant's own details, which have those controls. A number, a battery level
  or a volume that isn't a real number ("NaN") no longer crashes the sheet.
- **In full screen, a subview keeps its back arrow, so you can always leave it.** With Full screen on (the default),
  Home Assistant's header is hidden, and a subview's back arrow went with it, so a panel that opened a subview could
  get stuck there. A subview now keeps Home Assistant's header with its back arrow and title, in both the web view and
  Vitro. Other views still fill the screen with no header.
- **Back always leaves a subview in Vitro.** With Vitro on, Back (the key, the button or the gesture, where the device
  has one) now leaves a subview the way Home Assistant's back arrow does: to the view's `back_path` if it has one,
  else to the view you came from, else to the dashboard's first view. On the dashboard's first view, Back still does
  nothing.
- **Vitro stays connected when a sign-in refresh fails for a moment.** With Vitro on, a dashboard whose Home Assistant
  sign-in needed refreshing (after Home Assistant restarted, or the clock was corrected) could freeze on its last
  states for good with "Connection lost. Reconnecting…" if that one refresh failed on a network blip or a slow Home
  Assistant. Vitro now waits and tries again, as after any lost connection, and only shows the sign-in when the panel
  really is signed out.
- **Signing the panel in as another user takes effect at once in Vitro.** With Vitro on, signing the panel in again
  from the Manage page, as another Home Assistant user, kept the dashboard connected as the old user until the
  connection next dropped, with the old user's dashboards and admin rights. Vitro now reconnects as the new user right
  away, and the panel tells Home Assistant to forget the sign-in it replaced.
- **A tap with Vitro disconnected says it didn't go through.** With Vitro on, a button or switch tapped while the
  dashboard had no connection at all did nothing and said nothing. It now shows Home Assistant's "Failed to perform the
  action" message.
- **A Vitro card that fails on its own timer shows an error instead of restarting the app.** With Vitro on, a card
  that updates on a timer, such as a button-card showing when its entity last changed or Mushroom chips that hide by
  time or user, now shows Home Assistant's error card if that update fails, where the app used to stop about once a
  minute. If the app still keeps crashing in Vitro a few minutes after each start, Vitro now turns itself off after
  three crashes in a row. Button-card's spinning and blinking animations also stop while the card is out of sight or
  the screen is off, and a cover whose position isn't a number no longer keeps its details animating.
- **Vitro keeps the dashboard up on a very large Home Assistant.** With Vitro on, a view that follows every entity
  (auto-entities, an area card's sensors and alerts, a shopping list with no entity, a custom card that reads every
  state) on a home with many thousands of entities no longer leaves the whole dashboard reconnecting over and over.
  When Home Assistant's states are too large to load at once, that view opens in Home Assistant's own frontend and
  the rest of the dashboard stays native. The same goes for a dashboard whose config is too large: Home Assistant's
  frontend shows it.
- **TalkBack names Vitro's buttons that show no name.** With Vitro on, a button card with its name hidden reads its
  entity's name, as Home Assistant's button does, and a button-card that shows only an icon reads its entity's name or
  the icon's. An area card's picture reads the area, or the camera it opens. An empty button card with nothing to show
  or do is skipped instead of read as an unnamed button.
- **A long state with a unit wraps in a narrow entities row.** With Vitro on, a value such as "27.6 Mbit/s" in a
  narrow column wraps after the slash onto a second line, as in Home Assistant, instead of being cut off.
- **Vitro lays out very narrow cards the way Home Assistant does.** With Vitro on, a card title with a word wider
  than the card, such as a glance card's in a narrow column, keeps the word on one line instead of breaking it. A light
  card beside a taller card in a horizontal stack centers its dial and name, and a long word in a narrow Markdown card
  breaks a letter or two per line, as on the panel's dashboard. In an entities card too narrow for them, a slider and a
  number box keep their size and run off the row's edge, as in Home Assistant, instead of shrinking to fit.
- **Vitro's button-cards are as tall as Home Assistant's.** With Vitro on, a button-card with a name came out two to
  four pixels shorter than Home Assistant draws it on the panel, with its name sitting a little high. Its name now
  gets the same line height as on the panel, and its padding comes out the same at every width.
- **Narrow light cards and Markdown tables keep their words whole in Vitro.** With Vitro on, a light card in a narrow
  column, such as one of two side by side on a phone-width section, now shows its brightness ring at full size, cut
  at the card's edges, and keeps each word of its name whole instead of breaking "Dining" in two. A Markdown table too
  wide for its card keeps each word on one line and is cut at the card's edge, as in Home Assistant, and its columns
  and rows sit where Home Assistant puts them at every width.
- **Vitro draws a card_mod stripe down one side of a card, and extra-bold text, as Home Assistant does.** With Vitro
  on, a built-in card restyled with card_mod's `border-left: 4px solid …` (or any other single side) now shows that
  colored stripe, with the card's other sides keeping their usual thin border, and its content moves in by the
  stripe's width. Vitro used to draw the thin border all round, so text in a narrow card could wrap at another
  letter. Text heavier than bold, such as bold Markdown inside a card_mod `font-weight: bold`, now uses Roboto's
  black weight as in Home Assistant, rather than regular bold.
- **A community card taller than its rows in a Sections view draws over the next row in Vitro, as in Home Assistant.**
  With Vitro on, a community card given fewer rows than it needs, such as a chart with its legend, now shows its bottom
  over the row under it, without pushing that row down. Before, Vitro cut it at the edge of its rows.
- **A button-card's tooltip stays hidden in Vitro.** With Vitro on, a button-card with a `tooltip` showed the
  tooltip's text inside the card, under its name, so the card was taller than in Home Assistant. The tooltip is now
  hidden there too, since it only opens when a mouse hovers over the card.
- **Vitro's auto-entities, Markdown tables and bare picture cards match Home Assistant's.** With Vitro on, an
  auto-entities card lists what its filters match in the same order as Home Assistant, and a `name` filter no longer
  matches an entity that has no name of its own. Rows of a table in a Markdown card are no longer a few pixels taller
  than Home Assistant draws them. A picture entity card with its name and state hidden now has a name for screen
  readers, its entity, as in Home Assistant.
- **Cards that Vitro runs in their own browser view now lay out for the whole screen, as in Home Assistant.** With
  Vitro on, a custom card that changes its layout for narrow screens used to see only its own width, so Bubble Card's
  media player in a narrow column hid its volume, next and previous buttons and showed its name instead. It now shows
  the same buttons as Home Assistant. A Bubble Card name too long for its card also scrolls from the same place as in
  Home Assistant, so it's cut at the same letter.
- **Community cards sized by the screen look as they do in Home Assistant.** With Vitro on, a card that Vitro runs in
  its own browser view and that sizes its text by the screen's width (a card_mod `font-size: 6vw`) now measures the
  whole screen, as Home Assistant does, rather than only its own card, so a big greeting title is no longer drawn
  small.
- **Community cards in their own browser view keep Home Assistant's height when card-mod is installed.** With Vitro
  on and card-mod added as a dashboard resource, a card that Vitro runs in its own browser view could come out taller
  than in Home Assistant: mini-graph-card, for one, got extra space under its min and max. card-mod now attaches to
  those cards as it does on Home Assistant's dashboards, so they're the same height, and their card_mod styles still
  apply.
- **Vitro's thermostat and clock line up with Home Assistant's to the pixel.** With Vitro on, the thermometer next
  to a thermostat's current temperature sits where Home Assistant draws it instead of a pixel up and to the left, and
  the dot for the current temperature on the ring sits in the same spot. The ring is Home Assistant's size and sits
  where Home Assistant draws it, and a small thermostat in a narrow column no longer sits a hair higher than Home
  Assistant's. A clock's hours, minutes and AM/PM keep Home
  Assistant's spacing, so a clock in a narrow column is centered exactly as it is there.
- **A clock with a date sits in the middle of its card in Vitro.** With Vitro on, a clock card that shows the date drew
  its time and date about a line lower than Home Assistant does, with the date close to the card's bottom edge. The time
  and date are now centered together, as Home Assistant centers them, and AM/PM sits on the same line as Home
  Assistant's instead of a pixel above or below it.
- **Vitro text lines up with Home Assistant's in a few more places.** With Vitro on, a long weather condition in a
  narrow card ("Partly cloudy") runs past the card's edge instead of being cut a pixel inside it. A cut name's "…" no
  longer tucks under its last letter ("P…" in a glance card), a heading's badges fade out at their end
  where they don't fit, the entity card cuts a long state ("Unknown") where Home Assistant does, and Markdown text at
  15 px draws at that size.
- **A new entity no longer redraws the whole Vitro view.** With Vitro on, when Home Assistant adds an entity a view
  names (one you just created, or one that comes back), the cards take it in place as Home Assistant's do, instead of
  the whole view being built again from scratch. A Mushroom chip whose entity is missing keeps its spacing in the row,
  so the chips after it sit where Home Assistant puts them.
- **Vitro's glance, logbook and warning cards draw as Home Assistant does after an entity comes or goes.** With Vitro
  on, a glance item too long for its column starts at its left edge with the "…" at the end, as in Home Assistant,
  instead of sitting off-center. A card whose entity is missing keeps its whole warning icon in a narrow grid cell
  instead of half of it. A logbook card that opened before Home Assistant had sent the panel its entities now draws
  its entries again once it has, so an entity Home Assistant doesn't have shows no colored dots, as in Home Assistant.
- **Vitro no longer cuts a narrow alarm panel's keypad and state chip at the card's edge.** With Vitro on, the keypad
  and the state chip of an alarm panel in a narrow column now show past the card's edges, as in Home Assistant,
  instead of stopping at its border. A long state such as "Armed away" ends in "…" once the chip is as wide as the
  card. A big clock in a narrow column isn't cut at the border either, and in a narrow entities card a running
  script's "Cancel 2" button wraps onto two lines instead of running on in one.
- **Vitro's layout-card grid sizes its columns as Home Assistant does.** With Vitro on, a column of a layout-card
  grid such as `1fr 1fr` is never narrower than the card in it needs, as in Home Assistant, so a card that runs in its
  own browser view, such as Mushroom's lock card, keeps its layout in a narrow column instead of being squeezed into
  half of it.
- **Vitro's light, to-do list, alarm panel, entity and area cards match Home Assistant's.** With Vitro on, a light
  card in a narrow column shrinks its brightness ring to fit, as Home Assistant's does, instead of keeping it full size
  and making the card taller. A to-do item with a due date wraps its name and due time onto more lines in a narrow
  card instead of cutting them short. The alarm panel's arm and disarm buttons use Home Assistant's lighter button
  colors, its keypad digits are as soft as Home Assistant's, and its clear key turns red once you enter a code. In a
  narrow column the alarm panel's name wraps, its buttons stack, and its state chip and keypad stay whole past the
  card's edges, as in Home Assistant. An
  unavailable light's icon on an entity card turns grey, and a compact area card's icon sits where Home Assistant puts
  it.
- **Vitro no longer cuts off a big clock or a long weather condition in a narrow card.** With Vitro on, a large clock
  in a narrow column shows all of its digits and its AM or PM, running past the card's edges as Home Assistant's
  does, and a narrow weather card shows the whole condition, such as "Partly cloudy", instead of stopping at the
  card's edge.
- **Vitro draws Home Assistant's own logo icons, and Markdown tables that don't wrap.** With Vitro on, an icon set to
  `mdi:home-assistant` shows Home Assistant's current logo instead of an older house, and `mdi:esphome`,
  `mdi:matter`, `mdi:mqtt` and `mdi:music-assistant` show their logos instead of a plain house, as on Home
  Assistant's own dashboard. A Markdown table whose cells are styled not to wrap keeps each cell on one line in a
  narrow column, and the card cuts it at its edge as Home Assistant does, instead of breaking the words letter by
  letter.
- **Vitro's calendar and logbook cards fit narrow columns as Home Assistant's do.** With Vitro on, a calendar in a
  narrow column shows one-letter weekday names, dots for timed events and short "+2" links, and on the narrowest
  columns its title wraps and the month scrolls to this week, as in Home Assistant. A logbook entry made by someone
  shows their badge instead of the integration's icon, and in a narrow column the entries and day headings wrap
  instead of being cut off.
- **Vitro's history and statistics graphs draw their lines where Home Assistant does.** With Vitro on, a graph's
  grid lines and plotted values used to sit up to a couple of pixels off Home Assistant's, more so toward the right
  and bottom of the chart. Vitro now sizes the chart and scales it as the panel's dashboard does, so the lines and the
  chart's right edge land in the same places.
- **Vitro's Markdown bullets are the size Home Assistant draws.** With Vitro on, a bulleted list in a Markdown card
  shows the same small disc as Home Assistant's dashboard on the panel, in the same place, instead of a slightly
  larger one.
- **Vitro underlines links as Home Assistant does.** With Vitro on, a link in an entities card or a Markdown card
  gets a crisp one-pixel underline that breaks around letters dipping below the line, such as "p" and "g", instead of
  a blurred line drawn straight through them.
- **Vitro's card borders match Home Assistant's.** With Vitro on, the thin outline around every card, badge and
  Mushroom chip was a shade darker than Home Assistant's in dark mode. It now takes your theme's divider color, or
  the card border color your theme sets, and blends over the card the way Home Assistant draws it, in light and dark
  mode.
- **Vitro no longer draws a picture entity card's state over a long name.** With Vitro on, a narrow picture entity
  card whose name doesn't fit next to its state now shows the name cut at the card's edge and leaves the state out
  of view, as Home Assistant does, instead of shortening the name with "…" under the state.
- **Vitro's number boxes and dropdowns in entities cards match Home Assistant's.** With Vitro on, a number shown as a
  box is as wide as Home Assistant makes it, with its unit right after the value. In a narrow card, a dropdown keeps
  its option readable and wraps its label onto two lines, and a card title next to the header switch gets all the
  room up to the switch.
- **Vitro keeps a button card's name whole in a narrow grid.** With Vitro on, a button whose name is one word wider
  than the button, such as three buttons side by side in a small grid card, no longer breaks the word over two lines
  and grows taller than its neighbors. The word stays on one line and is cut at the button's edges, as in Home
  Assistant.
- **Vitro's alert and statistic cards act like Home Assistant's when their entity goes away.** With Vitro on, an
  alert card whose entity doesn't exist in Home Assistant leaves its spot in the section empty, as Home Assistant
  does, instead of closing the gap and moving the cards after it. A statistic card in the same situation shows its
  whole name instead of cutting it short next to an empty icon space.
- **Community cards that Vitro draws in a browser island match Home Assistant's text and icons.** With Vitro on,
  text a card sizes from the page, such as clock-weather-card's clock and date and bar-card's rows, is no longer about
  an eighth too big, and a card's lines are spaced as on Home Assistant's dashboard. An icon now sits on its line as
  it does in Home Assistant, so mini-graph-card's value no longer sits a few pixels low, and icons named the old
  `hass:` way, such as mini-graph-card's thermometer, show up instead of an empty space. modern-circular-gauge shows
  its icon inside the gauge, and a narrow Bubble Card separator keeps its icon at full size.
- **Sliders and round buttons in community cards look like Home Assistant's.** With Vitro on, a community card drawn
  in a browser island, such as mini-media-player, shows Home Assistant's thin slider with a round handle in the
  card's own colors instead of a blue browser slider. Its round buttons are full size, so the player is as tall as
  on Home Assistant's dashboard.
- **Vitro's heading, Markdown, shortcut and clock cards line up with Home Assistant's.** With Vitro on, a heading in
  a narrow column keeps its title and cuts its badges, as Home Assistant does, and its title sits at the same height.
  Markdown headings get the same line spacing as on the panel's dashboard, so the text under them no longer sits a
  few pixels high. A vertical shortcut in a sections view puts its icon where Home Assistant does, and a clock's
  date that's too long for the card starts at its beginning and scrolls, as Home Assistant's does.
- **Vitro's Mushroom cards line up with Home Assistant's.** With Vitro on, an armed alarm card's Disarm button fills
  the row instead of leaving a gap where the arm buttons were. A light card's brightness bar fills as far as
  Mushroom's does (a 5 % light shows a sliver, not a twentieth), and a climate card in a narrow space shows both ends
  of a heat/cool range side by side. Names and states in a narrow card show their first letters instead of a lone
  "…", the icon and controls sit where Home Assistant puts them, and a template card with nothing to show takes no
  room.
- **Vitro's Mushroom icons match Mushroom's size and dimmed look.** With Vitro on, the icon in a Mushroom light, fan,
  cover, climate, vacuum, number, select or alarm card is as large as in Home Assistant. A number, select, lock,
  media player or humidifier card whose entity is off or unavailable dims its icon the way Mushroom does, and the
  arrow on a select menu is as bright as in Home Assistant. Template cards in a grid or a stack are exactly as tall
  as Home Assistant draws them, so the cards under them no longer sit a pixel or two low, and the icon of a padded
  vertical template card sits where Home Assistant puts it.
- **Vitro's dashboard keeps updating after a graphics hiccup.** With Vitro on, if Android's display system stalled for
  half a second or more, the screen could freeze on the last picture while the dashboard behind it kept changing,
  until something like a rotation or a settings change redrew it. Vitro now notices the frozen screen and gets it
  drawing again within a moment.
- **Vitro's cards line up with Home Assistant's to the pixel.** With Vitro on, a card's contents no longer sit one
  pixel lower and further right than in Home Assistant, and cards are no longer a pixel taller on panels that scale
  the screen by 1.5, such as the S1. The "Configuration error" and "Entity not found" cards now tint their text with
  the card's color, as Home Assistant does, so the text no longer looks bolder.
- **Custom cards in Vitro's browser views look as they do in Home Assistant, inside stacks and grids too.** With Vitro
  on, a custom card drawn by its own script no longer shows a second outline around it or sits a pixel lower than in
  Home Assistant. On a dashboard with a gradient or picture background, the card shows that background around it
  instead of a white box, and in a stack-in-card it takes the stack's own background.
- **Vitro's button cards match Home Assistant's.** With Vitro on, a Bubble Card button's icon and name no longer sit a
  pixel off from where Home Assistant draws them. A button card with no entity and no icon is blank, as in Home
  Assistant, instead of showing a house icon, and a short button card with its name hidden draws its small icon as low
  as Home Assistant does, without cutting it off.
- **Vitro draws Home Assistant's button card at its size, with its colors.** With Vitro on, a button card's icon is
  no longer a pixel larger or lower than Home Assistant draws it, and its name and state sit on the same line Home
  Assistant puts them on. A button card with a `color`, `state_color: false` or an `icon_height` in pixels is now
  drawn by Vitro, in the color and at the height Home Assistant gives it, instead of opening its view in Home
  Assistant's frontend.
- **Vitro's plant status and media control cards fit narrow columns as Home Assistant's do.** With Vitro on, a narrow
  plant status card shows all of its readings instead of cutting off the last one, and its unit and name wrap onto a
  second line where Home Assistant wraps them. A media control card's long name wraps instead of being cut, and its
  first button's icon is no longer clipped at the left edge.
- **Vitro's thermostat and humidifier cards fit small spaces as Home Assistant's do.** With Vitro on, the dial in a
  narrow card sits where Home Assistant puts it and is no longer cut off at the sides, and a long name shows as much
  as Home Assistant's does. An unavailable thermostat says "Unavailable", and the ⋮ button, an "Off" thermostat's
  temperature and a water heater's "Currently" line now look like Home Assistant's.
- **Vitro's tile cards line up with Home Assistant's.** With Vitro on, a tile with a feature under it, such as cover
  buttons, a brightness slider or a number's − and + buttons, no longer draws its icon, name and controls a hair higher
  than Home Assistant does. The − and + sit where Home Assistant puts them, and a percentage reads "40%" instead of
  "40 %". In a very narrow tile, the name shows its first letters instead of a lone "…".
- **Mushroom chips in Vitro match Home Assistant's size and border.** With Vitro on, chips are as tall and wide as
  Home Assistant draws them on the panel, their border has the same shade, and a long chip in a narrow column wraps
  its text instead of running past the card.
- **Vitro's weather forecast card fits narrow spaces as Home Assistant's does.** With Vitro on, a weather card narrower
  than 300 px drops its name and the line under the temperature and shows the temperature under the condition, and one
  narrower than 180 px puts the icon above them, centered. The temperature's unit is no longer cut off at the edge.
- **Vitro's history and statistics graphs are laid out like Home Assistant's.** With Vitro on, a graph's legend
  uses the row height Home Assistant picks for your screen, so on a device with a mouse or stylus the card is no
  longer taller than in Home Assistant. In a narrow card, a long title wraps onto a second line instead of being cut,
  each legend entry keeps its value and shortens its name, and up to three legend rows show before **More**. Axis
  labels, tick marks and the statistics graph's unit sit where Home Assistant draws them, and the lines no longer
  drift a pixel toward the right edge.
- **Vitro's entities cards look more like Home Assistant's.** With Vitro on, on/off switches use Home Assistant's
  colors, with a lighter dot on a darker track. In a narrow card, a name with no room left shows its first letters
  instead of a lone "…", and a long state runs to the card's edge instead of being cut short. A button you can't
  press, such as an unavailable lock's, is dimmed.
- **Vitro's glance cards line up more closely with Home Assistant's.** With Vitro on, a glance card's rows of names,
  icons and states no longer creep a pixel lower than Home Assistant's. A long title wraps onto a second line instead
  of being cut short, and in a narrow card a name or state with no room shows its first letters instead of a lone
  "…".
- **Vitro gives custom cards drawn by their own script the size and place Home Assistant gives them.** With Vitro on,
  a custom card in a sections view now takes the room the card asks for, as in Home Assistant: a Bubble Card
  separator or button stack is as tall as there, and a card that rejects its settings shows Home Assistant's error
  card at that card's size. A Bubble Card for an entity that doesn't exist no longer shows a house icon.
- **Mushroom's select and template cards draw natively in Vitro in every layout.** With Vitro on, a view with one of
  these cards no longer opens in Home Assistant's web page. The select card now shows its current option in the
  horizontal layout too, and draws the vertical layout, its other info lines (last changed, last updated, none), the
  entity's picture and its icon color. The template card draws its badge text, Home Assistant's card features under
  it or beside it, and templates that use `user`, `area` or `config`.
- **Vitro always reconnects after Home Assistant drops the connection.** With Vitro on, a dropped connection, from a
  Home Assistant restart or a Wi-Fi blip, could now and then leave the dashboard offline for good, until the app
  restarted. It now reconnects every time.
- **Vitro follows more of each card's options.** With Vitro on, a card whose `name` is set to nothing (`name: ""`)
  shows no name, as Home Assistant does, instead of the entity's, and the rest of the card moves up to fill the space.
  A shortcut card with only a description shows it centered, a tile's toggle shows Home Assistant's own icons (a
  power button, or a bulb for a light) instead of the entity's, a picture glance card shows only its title, an empty
  heading and Mushroom's empty card keep their place in a sections view, and a vertical alert card is only as tall as
  what it shows.
- **Vitro's history and statistics graphs match Home Assistant's more closely.** With Vitro on, a statistics graph
  labels the days around a month change as Home Assistant does, a graph's grid lines sit where Home Assistant puts
  them, and `stat_types: []` asks Home Assistant for the same data its own card does. A history or statistics graph
  with no entities now shows Home Assistant's "Configuration error" card instead of an empty graph.
- **History graphs' steps line up with Home Assistant's.** With Vitro on, the steps of a history graph's lines sit
  where Home Assistant draws them instead of a hair higher and to the right, and the lines and grid of statistics
  graphs move the same way.
- **Vitro sets text the way Home Assistant does on the panel.** With Vitro on, text at sizes that fall between
  pixels on the panel's screen, such as Bubble Card's names and the button card's state, no longer draws heavier
  and narrower than in Home Assistant, and the value in a select dropdown, on a card or in an entity's More Info, is as
  dim as Home Assistant shows it.
- **Vitro disables a control while its device is unavailable.** With Vitro on, a tile's on/off switch, its number
  and option controls, and a to-do list's checkboxes and add field now turn grey and ignore taps while their entity
  is unavailable, as Home Assistant's do. Before, a tap could still send the command.
- **Vitro shows "Entity not found" when an entity goes away.** With Vitro on, a card or an entities row whose entity is
  removed from Home Assistant while the dashboard is open now shows Home Assistant's "Entity not found" warning (or the
  glance, picture elements and Mushroom cards' own way of saying it), and draws itself again when the entity comes
  back. Before, it kept showing the entity's last state.
- **Vitro shows "Entity not found" for an entity that was already missing.** With Vitro on, a card whose entity
  didn't exist in Home Assistant when the dashboard opened was blank on the panel. It now shows Home Assistant's
  warning, as it already did when an entity went away later.
- **Vitro draws a card's change the way Home Assistant does when an entity comes or goes.** With Vitro on, a picture
  glance card shows Home Assistant's warning triangle for an entity that is gone, instead of a bookmark, and a button
  row keeps its icon and name, as Home Assistant's does. A name or state that changes in a card, such as a Mushroom
  card's when its entity comes back, is cut to fit exactly as a freshly opened card cuts it, not a letter off. A
  glance card's warning beside another item has Home Assistant's width and height, and a logbook in a narrow column
  shows its time all the way to the card's edge.
- **Vitro drops a section whose cards are all hidden, as Home Assistant does.** With Vitro on, a Sections view no
  longer keeps an empty cell, and a row gap, for a section whose only card a conditional hides. The sections after it
  move up into its place, and the columns count only the sections that show, again as a card is shown or hidden.
- **Vitro's logbook puts each entry's icon and time where Home Assistant does.** With Vitro on, the cause icon and the
  time of a logbook entry sat a pixel off in a narrow column, and in a card with a two-line title every entry sat a pixel
  high. They now land on the pixel Home Assistant's page puts them.
- **Vitro's date card and Bubble Card names wrap in a narrow card as Home Assistant's do.** With Vitro on, a date card
  too narrow for its words keeps each word whole and ends it with "…" ("Thur…", "Nov…"), instead of breaking
  "Thursday," in two, and its title and date sit a pixel lower, where Home Assistant puts them. A Bubble Card name that
  wraps ends its second line with "…" right after that line's own words ("Guest…"), not after as many letters of the
  next word as fit.
- **Vitro's alert cards and tiles in narrow spots look like Home Assistant's.** With Vitro on, an alert card's
  status line is cut at the same letter as Home Assistant's, so "Unavailable · …" keeps its space before the dots. A
  tile in a narrow grid column shows its icon and its warning badge running past the card's edge, as Home Assistant
  does, instead of cutting them off.
- **Custom cards in Vitro use your theme's Inter font, and sit over a neighbor that runs onto them.** With Vitro on and
  a theme that names Inter (such as Vitro Glass), a custom card draws its text in Inter like the rest of the dashboard,
  instead of Android's own font, so it is as wide as Home Assistant's and the cards beside it line up. When a card next
  to a custom card runs onto it, Home Assistant's order is kept: the custom card's text, icons and buttons stay on top,
  and the card underneath shows through only where the custom card is see-through.
- **A custom card in Vitro shows what runs past its right edge, as Home Assistant does.** Home Assistant doesn't cut a
  card's content at the card's edge, so in a narrow column clock-weather-card's forecast temperatures show past it. In
  Vitro they were cut off at the edge. The card now draws as far as Home Assistant shows it, up to the edge of the
  screen, and a card that fits takes no more room than before.
- **Vitro draws Mushroom cards closer to Mushroom.** With Vitro on, a Mushroom card whose entity is unavailable shows
  Mushroom's orange "?" badge, a card whose entity is missing shows Mushroom's own "Entity not found", and a card
  without an entity leaves an empty space, as Mushroom does. A template card without an icon no longer shows a house,
  reads `color` as well as the older `icon_color`, draws weather icons as pictures, and its badge has Mushroom's
  grey by default. The weather chip and the select, number and climate cards show "Unavailable" as Mushroom does.
- **Vitro lines Mushroom cards up with Mushroom, and cards in browser views look like Home Assistant's.** With Vitro
  on, a horizontal Mushroom light card's brightness slider starts where Mushroom's does, a vacuum card without buttons
  no longer cuts off its state, and a card with collapsible controls in a sections view grows and shrinks with its
  entity as it does in Home Assistant. Cards that Vitro shows in small browser views now use your theme's font
  (Roboto by default, not Inter), the same entity icons Home Assistant picks, and Mushroom's smaller chip icons.
- **Vitro draws more tiles exactly as Home Assistant does.** With Vitro on, a vertical tile in a sections view
  lines its name and state up with Home Assistant's, button, scene and input button tiles show when they were last
  pressed or activated ("5 minutes ago") instead of opening the view in Home Assistant's frontend, a tile without an
  entity shows Home Assistant's error card, and a long press on a tile without a hold action does what a tap does.
  A triggered alarm's or jammed lock's tile icon pulses, and a timer's icon blinks when it finishes.
- **`--es open` takes a path on your Home Assistant.** `adb shell am start … --es open /history` (or `/logbook`,
  `/config/dashboard`, with any query) now opens that page on the Home Assistant your dashboard is on, as a full
  address always did, with Vitro on or off. Before, the app handed the bare path to its browser, which didn't open it
  as a Home Assistant page.
- **Back from a Home Assistant page goes back to your dashboard, and Home does too.** With Vitro on, Back from a
  page Vitro doesn't draw, such as History or Settings, now returns to the last dashboard view you were on, instead
  of stepping through each Home Assistant page in between, where one could leave the panel on Home Assistant's own
  Home page. Pressing Home, when the panel is your home app, goes back to your dashboard from any page.
- **Vitro puts your cards where Home Assistant does.** With Vitro on, a sections view now stacks a smaller card
  beside a taller one, such as a Mushroom light with its brightness bar next to a light and a cover, instead of
  starting a new row under it. A masonry view puts each card in the same column as Home Assistant, a stack-in-card
  room included, and a custom card in a small browser view of its own fills its slot in a sections grid as it does in
  Home Assistant. In layout-card's grid, a card next to a taller one grows to the same height.
- **Vitro shows Home Assistant's "Configuration error" card, and cuts long names where it does.** With Vitro on, a
  card missing something Home Assistant requires, such as a gauge without an entity or a stack without cards, now
  shows Home Assistant's red "Configuration error" card in its place, sized as Home Assistant sizes it, instead of
  an empty or made-up card. An entities row Home Assistant can't show, like a link without an address, shows the same
  error inside the card. Long tile and Mushroom names now end with "…" at the same letter as in Home Assistant, and a
  tile's state line no longer cuts off a part Home Assistant still shows. An unavailable fan, light or switch tile
  keeps its grey round icon background. In an entities card, an unavailable row's icon is grey and its switch is
  dimmed and can't be flipped, and a dimmed light's icon is darker, as in Home Assistant.
- **Vitro keeps long dashboards lined up with Home Assistant, and card-mod reaches cards in browser views.** With
  Vitro on, Mushroom chips and the media control card are now exactly Home Assistant's height on panels with a 1.5x
  screen, such as the S1, so the cards under them no longer creep a few pixels up a long column. A template card's
  `disabled` color is Home Assistant's dim gray in dark mode. A custom card in a small browser view of its own now
  follows its card-mod style, such as `background: none; border: none`, even when card-mod is loaded with
  `extra_module_url` rather than as a dashboard resource, and no card outline shows behind it.
- **Vitro's text, action and divider rows match Home Assistant's height.** With Vitro on, a text, call-service or
  perform-action row without an icon in an entities card is now as short as Home Assistant draws it, with its name
  where Home Assistant puts it, and one missing its name or text shows Home Assistant's "Configuration error". A
  divider no longer adds extra space at the top or bottom of the card. On a dashboard with a picture or gradient
  background, a custom card in a browser view with a see-through card-mod background is no longer drawn darker than
  in Home Assistant.
- **Vitro draws more of Home Assistant's own cards as it does.** With Vitro on, a buttons row in an entities card
  spaces its buttons as Home Assistant does and dims a light's icon with its brightness, and one without entities
  shows "Configuration error". An unavailable alarm panel's state chip is Home Assistant's darker grey. The weather
  card shows its unit as a small superscript and keeps its forecast days at their width, scrolling sideways when they
  don't all fit. An empty title no longer pushes the date or clock card's text down, an entities card with
  `title: ""` keeps Home Assistant's header and its switch, and the logbook and to-do cards place their title where
  Home Assistant does, with the logbook's link to the full log. A sections view's badges sit where Home Assistant
  puts them.
- **Vitro's calendar card speaks your language.** With Vitro on, the calendar's list shows "All-day" and "No events
  to display" in your Home Assistant profile's language, such as "Ganztägig" in German, instead of always in English.
  Languages that Home Assistant's own calendar leaves in English, such as Chinese and Armenian, stay English in Vitro
  too.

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
