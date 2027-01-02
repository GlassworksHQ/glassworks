# Try Vitro

Vitro draws supported cards in your Home Assistant dashboard with native Android views. It's meant for low-power panels, where the browser is the heaviest thing running. Your dashboard stays in Home Assistant, written the same way as before, and nothing gets installed there.

> [!NOTE]
> **Feature status:** Vitro is in beta. Most wall panels start with Browser. The Shelly Wall Display X1i and Glassworks Pocket start with Vitro. Some cards look different in Vitro or still need the browser. You can switch between the two without changing your dashboard.

## Where it runs

Vitro comes with every Glassworks app: every dedicated frame app, Glassworks for generic Android (Android 8 and newer), and its legacy build for Android 6 and 7, which the lululemon Studio Mirror runs. It has been tried most on the S1 Plus and on Android tablets. The legacy build has seen the least testing so far, so expect rough edges there.

## Turn it on

During setup, sign in to Home Assistant, choose **Vitro (Beta)** or **Browser**, and select the dashboard to open at startup. Setup sketches each dashboard from its sections and theme once Home Assistant responds. The label describes how Vitro expects to draw the opening view. It can draw every card itself, open some cards in the browser, or use the Home Assistant frontend for the whole view. You can select an unchecked dashboard too.

To change the mode later, follow these steps.

1. Open **Settings → Home Assistant & dashboard** on the panel, or **Home Assistant & dashboard** on its [Manage page](manage.md) in a browser.
2. Turn on **Vitro (Beta)**. A banner says the change takes effect after the app restarts.
3. Tap **Restart now** on the banner. The app restarts, which takes about 5 seconds, and opens your dashboard with
   Vitro.

The app doesn't restart by itself, so until you tap **Restart now**, or the app starts again for another reason, the
dashboard stays as it was. To go back, turn **Vitro (Beta)** off the same way and tap **Restart now**. The app
restarts and shows your dashboard in its browser again.

## If something goes wrong

If the app keeps failing right after it starts with Vitro on, it turns Vitro off by itself. Two failed starts in a row, each within a minute of starting, are enough, and so are three crashes in a row inside Vitro, each within ten minutes of starting. The panel then opens your dashboard in its browser, as it did before you turned Vitro on, and tells you what happened:

- a short message on the panel says Vitro was turned off because the app kept stopping;
- **Settings → Home Assistant & dashboard** says **Vitro was turned off** and why, until you turn Vitro on again;
- the **Engine** tile on the Manage page's Overview turns red, reads **Vitro turned off after crashes**, and opens **Home Assistant & dashboard**.

These count as a failed start:

| What happens | When it counts |
|---|---|
| The app crashes | Within a minute of starting, before or after the dashboard shows |
| The app crashes inside Vitro | Between one and ten minutes after starting, such as a card that fails on its once-a-minute update. These count separately, and it takes three in a row |
| The app stops some other way, such as a crash inside a native library or closing it when Android says it "isn't responding" | Before the dashboard shows. After it shows, only on Android 11 and newer, where Android says it was a crash or that the app wasn't responding |
| The app freezes | When it stops responding for 30 seconds within the first minute. The app then closes itself so it can start again |

These never count: the panel restarting or losing power, an app update, the app restarting itself after a settings change, and a start that shows the setup or sign-in screen instead of a dashboard. Android closing the app to free memory, or someone stopping the app, never counts on Android 11 and newer. On Android 10 and older, Android doesn't say how an app ended, so if either happens before the dashboard first shows, it counts as a failed start. After the dashboard shows, it doesn't count there either. Turning Vitro off or on, or resetting the panel, starts the count over.

A dashboard that misbehaves without the app stopping won't turn Vitro off, so turn it off yourself. When the panel's own settings menu is hard to reach, turn Vitro off from **Home Assistant & dashboard** on the Manage page. Developers with adb can also start the app with the extra `--ez vitro false`, which turns Vitro off and restarts the app.

If Vitro turned itself off, please [report it](#report-a-card-that-looks-wrong) and attach the panel's log: **Download diagnostics** on the Manage page's **Log** saves it.

## What works

With **Full screen** off, Vitro shows the dashboard's title or its view tabs. Swipe the tabs to see more views. On narrow screens, open the three-dot menu for Search, Assist and the actions available to your account. Assist uses the frame's Assist pane when available or opens Home Assistant's voice dialog over the dashboard. Home Assistant opens its own search and editing dialogs. A subview keeps its title and Back arrow even in full screen.

**Zoom** in **Settings → Home Assistant & dashboard** sizes Vitro as it sizes Home Assistant's own page: a larger number makes everything larger, and fewer cards fit beside each other. Leave it empty for the size that suits your screen.

Vitro draws the sidebar in your Home Assistant panel order and leaves hidden panels out. On screens wider than 870 CSS pixels, the menu button switches between panel names and icons alone. On narrower screens, or with the sidebar set to always hide, the menu button opens a drawer. Back closes the drawer. Kiosk settings still apply.

The sidebar opens supported dashboards, Home, History, Activity, To-do lists, Calendar, Lights, Climate, Security and Maintenance in Vitro. It also opens Energy for supported setups. Home Assistant opens other panels, including your profile and Settings, as well as the notification drawer. When you open a panel from a summary tile on Home, its header has a Back button. Settings and its repair and update count appear only for administrators.

Vitro draws 81 of Home Assistant's built-in card types natively (plus the `iframe` card's page in a browser island of its own) and 34 popular HACS cards natively, including most of the Mushroom set, Bubble Card's buttons, separators, media players and pop-ups (pop-ups without Bubble's blur), button-card (see below for its JavaScript), auto-entities, swipe-card, stack-in-card, layout-card with its gap and break cards, mini-graph-card, mini-media-player, modern-circular-gauge, clock-weather-card and bar-card. It reads your themes, your fonts and the card-mod styles it can draw the way Home Assistant does. Tapping an entity opens a native More Info dialog for lights, climate, covers, fans, locks, timers, automations, weather, media players, vacuums, updates, sensors, scenes and light, switch or cover groups (with their members' tiles) and more.

**JavaScript in button-card (Labs).** A button-card with JavaScript (`[[[ ... ]]]`) opens in a small browser view. With **JavaScript in button-card** on, in **Settings → Home Assistant & dashboard**, Vitro runs the scripts itself and draws the card natively when they're in its `name`, `label`, `state_display`, `icon`, a text in `custom_fields`, or a color in `styles`. They can read your states, your user's name and the card's `variables`. They run apart from everything else and can't reach your sign-in, the network or any file. A card whose scripts need a browser, such as one that returns HTML, still gets one. It's off by default, needs Android 8 or newer, and changing it restarts the app. It's still a trial: so far it has only run with a made-up home, not in a real one. After the app starts, the texts from scripts can take some seconds to show, about 7 on an Aqara S1 Plus. Until then each card shows its icon and its entity's name and state.

Icons from other icon sets, such as `phu:playstation-5`, show on Vitro's own cards, set on an entity or named in the dashboard. Vitro reads them out of the set's files on Home Assistant, so the first time they come a little after the rest, and at once from then on. A view that names an icon of a set Vitro can't read opens in Home Assistant instead. After a week Vitro looks for the set again, so the view opens in Vitro once, without that icon if the set still can't be read. **Vitro details** lists sets it can't read.

Vitro follows the theme, light or dark mode and colors you choose in your Home Assistant profile. Pick **Default** for the stock look, even when the server sets a different theme. A custom theme can supply its own primary or accent color. In automatic mode, Vitro follows Android’s light or dark setting.

Vitro follows Home Assistant 2026.12. If your Home Assistant is older, Vitro keeps your version's look wherever the two differ, such as a cover's color or how a sensor's graph draws a quiet stretch, so the panel matches what Home Assistant itself shows you. Vitro draws the redesigned cover dialog on 2026.12 and later. On older releases, it shows your saved lift positions and opens Home Assistant’s own dialog for covers that tilt, so you can use both sets of controls and favorites.

Vitro only draws what it can draw exactly the way Home Assistant does, and anything else still shows:

- **A custom card** that Vitro can't draw, or one with an option it doesn't support, opens in a small browser view of its own, so it looks the way it does in Home Assistant.
- **A view that needs Home Assistant itself** opens the way Home Assistant draws it, in the app's browser. That happens for a view with a built-in card Vitro doesn't have (such as the map), a built-in card with an option Vitro doesn't draw yet (such as an analog clock or a tile feature it lacks), a view Home Assistant generates from a strategy (Vitro generates Home Assistant's original auto-generated Overview, `original-states`, Home's overview, Media players, area views and Other devices, and the supported Lights, Climate, Security, Maintenance and Energy pages), and a view with more custom cards than the panel can run in small browser views at once. Administrators see their rooms in Vitro. Edit area opens Home Assistant's editor. On Other devices, a device's name opens its page in Home Assistant, and **Assign area** opens Home Assistant's own dialog. You're back in Vitro when you close it. On a very large home it also happens for a view that needs every entity (auto-entities, an area card's sensors, a shopping list with no entity), when Home Assistant has more states than Vitro can load at once.
- **The Security summary** on Home opens a native page with favorites, devices, active alerts and activity. Administrators also see a pencil in the header. It opens Home Assistant's own editor for favorites and alerts, and you're back in Vitro when you close it. If Home Assistant can't give Vitro those settings, administrators see its own page instead. On Home Assistant 2027.1, administrators get the same pencil on Lights, Climate and Maintenance, to choose which devices show there. Hidden devices are hidden in Vitro too.
- **The Maintenance summary** opens a native page with battery levels and problem sensors grouped by floor and area. You can see healthy batteries and resolved problems there too. Tap an area name to open it or the back arrow to return to Home.
- On Home Assistant 2026.12, open **Energy** in the sidebar. If you track grid imports, you can also tap **Today's energy** on Home. Vitro shows Summary, Electricity, Gas, Water and Now according to your setup. The first four tabs share a date and comparison. Now shows live readings and battery charge. If you came from Home, tap Back to return there. Home Assistant handles setup and earlier releases.
- **Tap a history or statistics graph** to see its values at that time, on a dashboard, in More Info and in the History panel. Tap somewhere else to close the box. On Home Assistant 2026.11 and later you can also slide a finger sideways along a graph, energy graphs too, and the values follow it (not on the energy card that adds up each device, `energy-devices-graph`, which has no time axis). Tap a name beside a timeline to open that entity.
- **Pinch or double-tap a history graph**, on a dashboard or in More Info, **or an energy or power graph**, to zoom in on part of the time (again not `energy-devices-graph`). Use the slider under it to move that part or change its ends, and the small button beside the slider to show all of it again (on Home Assistant 2026.10, drag the chart sideways, and tap the button at its corner).
- **Home Assistant's History panel** (a history graph's title, More Info's "Show more") is drawn by Vitro: its charts, the date range, and previous and next. Pinch or double-tap a chart to zoom in on part of the time; every chart follows. Use the zoom bar to move that part or show all of it again (on Home Assistant 2026.10, drag the chart sideways and tap **Reset zoom**). On a screen wider than 870 pixels, Vitro also draws the sources pane beside the charts. It lists the picked entities, and you can remove one, clear them all, or close and reopen the pane. Add target opens Home Assistant's picker drawn by Vitro, as a popover or, on a smaller screen, a bottom sheet: it lists and searches your entities, devices, areas and labels the way Home Assistant does, and an entity you pick is added right there. Devices don't show their brand images yet. On wide screens you can search Type by name or device class, expand a type and pick individual classes. In Integrations, search by name or domain to filter by the integration that provides each entity. Vitro saves changes in Home Assistant's browser storage and waits for confirmation. If it can't read or confirm your selection, Home Assistant opens the range. Home Assistant also handles picking sources on a narrower screen, the date picker, menus and targets picked by device, area or label.
- **To-do lists** shows your lists side by side with the selected list when the panel has more than 750 pixels of space. On smaller screens, tap the list name at the top to switch lists. Depending on the list, you can add, check off, edit, reorder and delete items or remove completed tasks. The top menu and **Create list** open the same page in Home Assistant. Tap the action there to continue. Only administrators see **Create list**.
- **Browse media** on a media control card shows that player's folders in Vitro. Tap a folder to open it and the back arrow to go up. On Home Assistant 2026.11 and later, a folder with ten or more items has a field to filter it. The player's first folder has one only from 2027.1. A folder that Home Assistant can search has a search field instead. Tap a song, or **Play** on an album or playlist, to play it on that player. The bar at the bottom controls the player. When you search, pick another player or manage files, Home Assistant opens at the same folder. Tap the action there to continue. The sidebar's Media page also opens in Home Assistant.
- **Calendar** opens in month view on screens wider than 870 pixels and in list view on smaller screens. Switch between month, week, day and list, or tap **Today** to go back to the current date. Choose calendars in the side pane or, when the panel has 750 pixels or less, under **My calendars** at the top. Vitro remembers your choices for this panel. Calendar cards keep their own lists. Tap an event for details. **Add event** and **Open in Home Assistant** in event details take you to Home Assistant’s Calendar page. Choose the date and action there.
- **Activity (Logbook)** shows a list on narrow screens and a timeline with a Sources pane on screens wider than 870 pixels. On wide screens you can add and remove entities and use the same Type and Integrations filters as in History. Under **Triggered by**, select people, automations, scripts, integrations or other causes. Whole-home ranges longer than 24 hours open in Home Assistant. Entity ranges can span any number of days. If the entries would use more than a quarter of the app's heap or half its remaining space, Vitro opens the range in Home Assistant so you can see the whole list. Home Assistant also handles the calendar, menus, the narrow Sources sheet and non-entity targets. Tap an entry to open the same range in Home Assistant, then tap the entry there for details.
- **Scripts** show when they last ran and how many runs are active or waiting. Tap **Cancel all** to stop every run of a queued or parallel script. If a script has input fields or a description, or Vitro can't confirm its action, Home Assistant opens its own dialog.
- **An entity's details** (its ID, state, times and every attribute, also as YAML) are in More Info's ⋮ menu for administrators. An attribute can hold a token, so Glassworks takes no screenshot while they're open.
- **A More Info dialog** Vitro doesn't draw yet, such as a person's or a calendar's, opens Home Assistant's own dialog over the same view.
- **One-way cameras and stills** open Home Assistant's player in More Info. You can zoom, use fullscreen when available, and mute or unmute streams that have sound. Vitro shows a snapshot if available while it waits for the camera's capabilities. It opens Home Assistant's player if the initial request fails. Once Talk is available, Vitro keeps the session open while it retries a failed refresh.
- **Download snapshot** appears in the camera menu for members and admins. In Vitro’s native player, tapping it shows “Not supported on Glassworks”. The panel never requests or saves a snapshot for this action.
- **Two-way cameras** show **Start talking** in More Info when Home Assistant reports two-way audio. The picture adjusts to the stream and leaves room for the button on short screens. Talking requires WebRTC and microphone permission. Assist pauses while you talk. Tap **Stop talking** or close the dialog to give the microphone back. Camera cards stay silent. Builds without a two-way player open Home Assistant's own dialog. The lululemon Studio Mirror build disables WebRTC, so the button stays disabled there.
- **Fullscreen and zoom** are available in the two-way camera player. Double-tap the picture or pinch to zoom, drag to pan, and tap **Reset zoom** to see the whole picture again. Tap **Full screen** to fill the window. Back returns to the dialog. The screen stays awake while the player is visible. If the microphone is connecting or recording, **Stop talking** stays visible in fullscreen so you can release it without leaving the player.
- **Stream connection** shows how your camera is connected. Tap the picture to reveal the badge, then tap the badge to see which protocols the camera supports and which one is in use. If HLS is playing while WebRTC connects, the badge shows both.

When something opens in Home Assistant's frontend, the dashboard stays on screen while Home Assistant's page loads. If that takes more than a moment, a screen in your theme's colors says what is opening, such as "Opening Energy". It fades into Home Assistant's page once that page is ready to use, and the way back fades the dashboard in again. **Back** cancels while you wait, and after two seconds there's a **Cancel** button too, if there's a dashboard to go back to. If someone edits a dashboard Vitro couldn't draw and now it can, Vitro takes it back by itself, but never while an editor, a dialog or a text field is open on the panel. With Android's "Remove animations" on, both ways switch without fading.

Vitro follows the whole dashboard from the moment it opens, starting with the view on screen so that one draws first, so switching views doesn't wait for Home Assistant. If a custom card can't get the panel's data, its place says **Connection lost. Reconnecting…** until it can, instead of showing an empty or wrong card.

To see how your own dashboard will do, paste it into the [Vitro compatibility check](https://www.glassworks.dev/blueprints#vitro-check). It runs in your browser. It says how many cards Vitro draws itself, which ones open in a small browser view and which views open in Home Assistant's own page. Below that, the cards Vitro doesn't draw are grouped by reason, the most frequent first. **Copy result** copies that summary without your names, entities or addresses, so you can share it when you ask for help. It fills in the macros of a `lovelace_gen` dashboard first, and tells you when part of a dashboard is in another file, so it can't check everything. The full list of cards, and what each one leaves out, is in [Vitro's README](../engines/engine-vitro/README.md#what-works).

If you use an AI coding agent, it can do the same audit for you and go further. Tell it to read our guide, <https://www.glassworks.dev/agents/vitro.md>, which checks a dashboard against the same card list and helps rewrite it so its cards draw natively wherever a native card can stand in, keeping your entities, actions and layout. Its scripts work over LAN HTTP with **no `adb` or Android SDK required**: `panel_manage.py` reads the panel's exact `display` dimensions, `git_commit` (to audit against that build's compat manifests), live Vitro per-view verdicts, reloads, and screenshots through the [Manage API](manage-api.md); `ha_snapshot.py` pulls a sanitized read-only entity snapshot from Home Assistant, and can save a YAML or templated dashboard the way Home Assistant finished it; and `vitro_sim.py` previews and tests taps locally at exact panel dimensions before you save anything live. Give your agent that address and your dashboard's YAML, and keep a copy of the original before it changes anything.

## Known issues

- **Browser cards share eight stream slots.** A camera card running in a browser view can show live MJPEG from
  Home Assistant. Media players in those views can seek when Home Assistant supports byte ranges. If all eight
  slots are busy, the next stream gets a 503 response. Close another stream and try again. Card scripts, API
  responses and cameras that Vitro draws natively don't use these slots.

## Show a dashboard view over the screensaver

With a screensaver such as [Photos](../shards/photos/README.md), Vitro can draw one of your dashboard's views on top of it: the weather, the family calendar, what's playing. You choose the cards in Home Assistant, as for any other view.

1. **In Home Assistant, make a view for it.** A dashboard of its own is easiest, since you can then pick it by name on the panel. Two or three cards read best from across the room.
2. **On the panel or its [Manage page](manage.md), open Screen** and choose a screensaver.
3. **Under Dashboard over the screensaver, choose the dashboard.** To use a view other than its first, enter the last part of that view's address under **View**. For `http://homeassistant.local:8123/panels/evening`, that's `evening`. If it's a number, give the view a URL of its own in Home Assistant: a number is only the view's place, so another view takes it over when you reorder them.
4. **Choose where it sits and how wide it is.** Photos keeps its own clock at the bottom left. Pick another place for the view, or turn off **Show clock** in **Shards → Photos** if your view has a clock. Without photos, the large clock is in the middle and always shows, so a small view at the top or bottom fits best.

| Setting | What it does |
|---|---|
| **Position** | One of the corners, the middle of the top or bottom, or the full screen for a view that arranges its cards itself |
| **Width** | Small, Medium or Large. The view is as tall as its cards, and shrinks if they don't fit |
| **Transparent cards** | On by default. Shows the cards without their backgrounds, with one soft shade behind them so the text stays readable on a bright photo |

**On a panel that wakes when someone's near,** walking up opens the dashboard. To keep the photos and your view up until someone touches the panel, set **Screen → When someone walks up** to **Keep the screensaver**. If the screen was off, walking up then lights the screensaver.

**Buttons on the view work with one tap,** and the screensaver stays up: pause the music, switch off a lamp, or run a "Good night" script. Touching anything else closes the screensaver and does nothing more. That includes cards that open details or another page, sliders, and anything that asks for confirmation. Locks, alarms, valves, garage doors, doors, and gates never move from here, so open the dashboard for those. The same goes for a button that moves a group the view doesn't show, a cover it doesn't show or that has no device class, or everything in an area, since the panel can't tell whether a door is among them. One or two buttons with room around them work best: the rest of the screen is there to wake the panel. A script or switch that opens a door looks like any other to the panel, so keep it off this view.

Running timers and [live activity badges](notifications.md#live-activities) stay on top of the view and keep their own touches. The view always uses your theme's dark mode, so its text is light. It moves by a few pixels each minute, so bright text doesn't stay in one place all night. Anyone in the room can read it, calendar included.

An edit you make in Home Assistant shows on the panel right away. If Home Assistant is away for more than 15 seconds, the view goes too, so the panel never shows a door as locked when it can't know. It comes back by itself.

**Which views work:** those where Vitro draws every card itself. If yours can't show, the photos stay up and the Screen page says why:

| What's in the way | What to do |
|---|---|
| A card that needs a browser | Use a view without it |
| A card that finds its entities by itself, such as auto-entities or an area card | Name the entities in a card of their own |
| A dashboard or view Home Assistant puts together by itself | Choose one you made |
| The view was deleted, or only administrators may open the dashboard | Choose another one |

Some things are left out: the view's badges, sidebar, header and footer, and cards pinned with card-mod. In a panel view, only the first card shows, as in Home Assistant. A camera shows a still picture that refreshes every 10 seconds, even if its card is set to live. These settings don't appear while Vitro is off.

### Coming from WallPanel

[WallPanel](https://github.com/j-a-n/lovelace-wallpanel) runs inside Home Assistant's page, so Vitro doesn't load it. To set up the same screen here:

| In WallPanel | On the panel |
|---|---|
| `image_url` with your own media | **Shards → Photos**, with a folder in **My media** or an Immich album |
| `idle_time` | **Screen → Start screensaver** |
| `display_time` | **Shards → Photos → Change photo every** |
| `cards`, `views` | The cards in a dashboard view, chosen under **Dashboard over the screensaver** |
| Styles that place the box or clear the cards | **Position**, **Width** and **Transparent cards** |

The videos of an Immich album play too, with **Play videos** under **Shards → Photos**. Other videos, pictures from the web and websites as the background have no counterpart yet.

## See how Vitro draws your dashboard

While Vitro is on, open **Home Assistant & dashboard → Vitro details** in Settings or on the Manage page to see how it draws your dashboard. The page follows the view on screen, so it changes when you switch views or edit the dashboard.

| What Vitro details shows | What it means |
|---|---|
| **On screen now** | The view on screen and who draws it: Vitro, every card natively; Vitro, with some cards in small browser views of their own; or Home Assistant's frontend, with the reason Vitro left it there |
| A row for each card in a browser view | Where the card sits, such as `home › section 2 › card 3 (custom:apexcharts-card)`, and why Vitro doesn't draw it natively |
| **Each view** | Every view with a tab on the panel: **Native**, how many **browser views** it runs, or **Home Assistant's frontend**. Subviews and views hidden from the panel's user show only while they're on screen |

Each browser view is a small browser of its own, which costs the panel memory, so a view with fewer of them runs lighter. A view you haven't opened yet is judged from its cards. Some things only show once the view is open, such as the rows an auto-entities card matches, so its line can change when you open it.

On the Manage page, the Overview's **Engine** tile says the same for the view on screen in a few words (**All native**, **2 browser views** or **HA's frontend**) and opens **Vitro details**. The page reloads itself every few seconds to keep up; **Pause** stops that.


## Updating Vitro for a new Home Assistant release

Use the [frontend pin runbook](vitro-frontend-pin.md) to see which card sources changed and compare the affected dashboards.

## Report a card that looks wrong

Home Assistant's own look is the goal, so any difference is worth a report. [Open a bug report](https://github.com/GlassworksHQ/glassworks/issues/new?template=bug.yml) with:

- the card's YAML, with entity names and anything private taken out,
- a screenshot of the card in Home Assistant and one on the panel with Vitro on,
- your panel and its Glassworks version.

If the card doesn't show at all, or shows as a small browser view you didn't expect, the compatibility check's reason for that card helps too.
