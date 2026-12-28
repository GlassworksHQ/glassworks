# Voice and timers

Glassworks turns your panel into a native Home Assistant Assist satellite, using the same ESPHome voice model as Home Assistant Voice PE. It listens locally for a wake word on the panel itself, streams your command to Home Assistant, shows a clean full-screen overlay while you talk, plays the spoken reply, and displays Home Assistant voice timers right on your dashboard.

## How Assist works on the panel

When Voice is enabled, the panel continuously runs an on-device **microWakeWord** model on LiteRT (TensorFlow Lite). The panel sends microphone audio to Home Assistant only during an Assist run.

When you say the wake word:

1. The panel plays a soft wake chime (if **Wake sound** is enabled) and wakes the screen.
2. Any music playing on the panel pauses automatically, and Music Assistant (Sendspin) mutes locally while staying synchronized with your speaker group.
3. If **Voice overlay** is enabled, light runs along the edge of the screen and swells with your voice, with a small caption of what you said and the assistant's reply, while your dashboard stays in view. If you prefer a full-screen overlay with a reactive orb, pick **Orb** under **Assist** on the **Appearance** page. Tap anywhere on the screen to cancel the run at any time. The colors come from the theme you pick on the **Appearance** page, in the panel's settings or on the Manage page: five themes, each light or dark, or a Custom theme in your own colors. Turn on **Follow Home Assistant's dark mode** there and the glow or orb switches between light and dark along with your dashboard. Or pick the **Home Assistant** theme, which uses your dashboard's own colors.
4. Your voice streams to your chosen Home Assistant Assist pipeline, and the reply plays through the panel's speaker.
5. If your pipeline asks a follow-up question, the panel keeps listening for your answer without requiring the wake word again.
6. Once the reply finishes, your music resumes automatically.

## Starting Assist from a dashboard

On a Vitro dashboard, a shortcut or button with `action: assist` keeps the dashboard open. With the Voice pane running and connected, tap **Start listening** to use the panel's configured pipeline. Choose **Type instead** to open Home Assistant's text input, or cancel without starting the microphone. Set `start_listening: true` on the action to start listening as soon as you activate it.

The pane handles `last_used`. For `preferred` or a named pipeline, an immediate start uses the pane only if its current selection matches. If you wait to start listening, Home Assistant's own dialog keeps the requested pipeline even if someone changes the panel's selection. Vitro also opens this temporary browser dialog when the pane is unavailable or the pipeline differs. Close the dialog or press Back to return to the same view. Muting the panel microphone closes an open Assist browser session and blocks both routes.

## Setting up voice

You need an Assist pipeline configured in Home Assistant (*Settings → Voice assistants*).

1. **Enable the Voice pane.** Turn Voice on during first-boot setup, in the panel's settings menu (**Settings → Panes → Assist**), on the [Manage page](manage.md), or by enabling and toggling the **Voice** switch on the panel's device page in Home Assistant.
2. **Choose your pipeline and wake word.** Open the panel's ESPHome device page in Home Assistant and pick your **Assist pipeline** and **Wake word**. You can also pick the wake word from the panel's own Assist settings page.
3. **Wait a moment for the first model download.** The first time you select a wake word, the panel downloads the official microWakeWord model from GitHub and verifies its SHA-256 checksum automatically.

### Supported wake words

Glassworks supports the four official ESPHome microWakeWord v2 models:

- **Okay Nabu**
- **Hey Jarvis**
- **Alexa**
- **Hey Mycroft**

One wake word can be active at a time. Panels upgrading from older openWakeWord installs automatically migrate to the matching microWakeWord model; any legacy openWakeWord models already stored on the panel remain selectable with an `(openWakeWord)` label for compatibility.

### Adding your own wake word

You can add one more microWakeWord model of your own, for example a German word or one you trained yourself. It is the same kind of model ESPHome's `micro_wake_word` loads from a URL, so a model you already use on an ESPHome voice satellite works here too.

1. **Host the model.** You need its manifest (a small `.json` file) and the `.tflite` file it names, next to each other on a web server the panel can reach. Home Assistant works: put both in `/config/www/` and use `http://homeassistant.local:8123/local/hey_computer.json`. The manifest has to be a microWakeWord version 2 one (`"version": 2`), with the word under `wake_word`, the file under `model`, and `probability_cutoff` and `sliding_window_size` under `micro`. The panel takes the cutoff and the window from the manifest.
2. **Add it on the Manage page.** Open **Voice**, then **Custom wake word**, and paste the manifest's address under **Manifest address**. The page shows each step as it happens (reading the manifest, downloading the model with a progress bar, checking it) and, once it is on the panel, the word, its cutoff and window, and the model's SHA-256. If something goes wrong it says why, and **Add it again** tries once more. The same field is on the panel under **Settings → Panes → Assist**.
3. **Pick it.** The word now appears in Home Assistant's **Wake word** select next to the four official ones, and under **Wake word** on the Manage page. Home Assistant reads the list again by itself when the panel connects, so give it a few seconds.

Things to know:

- **One custom word at a time.** Adding another address replaces the first, but only after the new model has downloaded and checked out. A failed try leaves the old word as it was.
- **The model is pinned.** The panel takes the SHA-256 of the file when you add it and loads the file only while it still matches. A model that changes later at the same address doesn't replace yours; add the address again to take the new one. Compare the hash on the Manage page with your own copy if you want to be sure it is the file you meant.
- **Plain `http://` addresses work**, so you can keep the model on your own network. Models can be up to 8 MB.
- **Removing it** (the **Remove** button, or clearing the address) deletes the model. If it was the active wake word, the panel goes back to Hey Jarvis.
- **Home Assistant entity:** the disabled-by-default **Custom wake word URL** (`text`) does the same as the address field, for automations. Home Assistant limits a text entity to 255 characters, so add a longer address on the Manage page.
- **Experimental.** Glassworks can't judge how well a model works. If it triggers too often or not at all, tune **Wake word threshold** and **Mic gain**.

### Using your own sounds

The panel plays a chime when it hears the wake word and another when a timer finishes. You can replace either with a sound of your own, for example the one your ESPHome voice satellites already use.

1. **Host the file** on a web server the panel can reach. Home Assistant works: put it in `/config/www/` and use `http://homeassistant.local:8123/local/my_wake_beep.wav`.
2. **Paste the address** on the [Manage page](manage.md) under **Voice**, then **Sounds**: **Your own wake sound** or **Your own timer sound**. The same fields are on the panel under **Settings → Panes → Assist**.

Things to know:

- **WAV, MP3 and FLAC work**, up to 10 seconds and 4 MB. Keep the wake sound well under a second: the panel is already listening while it plays, so a long one can end up in what you say.
- **The panel keeps its own copy.** It downloads the file once and plays it from then on, also when the server is off. If you change the file, save the address again.
- **A failed try changes nothing.** The page says why, and the sound you had keeps playing.
- **Clear the address** to go back to the built-in chime, or turn off **Wake sound** or **Timer sound** for silence.
- **The volume** is the panel's own, as for the built-in chimes, but those are mixed quietly. If your sound is too loud next to the assistant's voice, lower it in the file.
- **To set every panel from Home Assistant**, enable the **Wake sound URL** and **Timer sound URL** (`text`) entities. They hold up to 255 characters.

## Voice timers

Voice timers are managed by Home Assistant and displayed automatically on the panel whenever the Voice pane is active. There is no separate setup required—just ask your assistant to set, pause, cancel, or add time to a timer (for example, *"Set a 10-minute pasta timer"* or *"Pause the pasta timer"*).

Timers use Home Assistant's colors unless you pick another **Theme** (light or dark, including **Custom**) on the **Appearance** page, and take your **Assist** look (**Edge glow** or **Orb**) from there too:

- **Edge glow (default):** Running timers start at the top center of the screen, with a soft countdown beam in your theme's two colors hugging the docked edge and draining toward the center (or corner when docked there), paired with compact theme-tinted glass pills showing each timer's name, remaining time, and progress bar. Paused timers dim their beam and progress bar. When **Edge glow** is active, the dashboard stays in view throughout.
- **Final countdown:** During the last 10 seconds, the edge glow breaks out around all four sides of the screen in amber with a gentle pulse each second, and the countdown switches to larger amber digits.
- **Three or more timers:** Gather into a single theme-tinted glass board that lists up to five timers soonest first (with `+N more` underneath), a row progress bar for each timer, and a **Hide** control on touch screens.
- **Moving and hiding timers:** Drag the timers to any corner or edge center—they snap into place, move the edge beam with them, and remember your spot. Tap a timer and choose **Hide timers** to tuck the pills away, leaving only the quiet countdown beam and a compact edge chip you can tap to expand. Hidden timers reappear automatically for their last 10 seconds or when a new timer starts.
- **Screensaver:** Running timers stay on screen over it, and you can tap or drag them there without closing it. The same goes for the badges of [live activities](notifications.md#live-activities). Touching anywhere else brings the dashboard back, and so does a timer that finishes.
- **When a timer finishes:** The screen wakes up, lights up all four edges in your theme's colors with a floating glass caption showing the timer's name, length, and any timers still running, and plays a chime three times about 3 seconds apart (further apart for [your own sound](#using-your-own-sounds) if it is longer than 2 seconds), unless **Timer sound** is off. Tap anywhere to dismiss and silence remaining chimes, or let it close automatically after 60 seconds. On screens without touch, such as the Mirror, it notes that it closes on its own after a minute.
- **Orb look:** If you pick **Orb** under **Assist** on the **Appearance** page, running timers use circular glass rings (tucking into a half-orb when hidden), the 3+ timer board uses mini rings, and finished timers show the full-screen orb stage. All surfaces still tint from your active theme.

## Announcements across panels

Because every panel with Voice enabled is a Home Assistant Assist satellite, you can broadcast spoken announcements such as *"Dinner is ready"* to one or more panels using Home Assistant's `assist_satellite.announce` action. Each panel plays a pre-announce chime, wakes the screen, displays the message on the voice overlay, speaks the text using its Assist pipeline voice, and resumes any paused music afterward.

For a ready-to-use multi-panel script and dashboard button, see [Announce on every panel](esphome.md#announce-on-every-panel).

## Controls and entities in Home Assistant

Home Assistant creates the standard Assist entities on your panel's device page (**Assist satellite**, **Assist pipeline**, **Wake word**, and **Finished speaking detection**), along with the panel's own voice entities:

| Entity | Enabled by default | What it does |
|---|---|---|
| **Mute microphone** (`switch`) | Yes | Completely releases the microphone for privacy or when using another voice input. |
| **Voice status** (`sensor`) | Yes | Reports `Ready`, `Getting ready`, or a specific error if the wake word cannot start. |
| **Voice** (`switch`) | No | Turns the Voice pane (and timers) on or off. |
| **Wake sound** (`switch`) | No | Plays a soft chime when the wake word triggers (on by default). |
| **Timer sound** (`switch`) | No | Plays a chime when a timer finishes (on by default). |
| **Wake sound URL**, **Timer sound URL** (`text`) | No | The address of [your own sound](#using-your-own-sounds) for each. Setting it downloads the sound; clearing it brings the built-in chime back. |
| **Voice overlay** (`switch`) | No | Shows the full-screen voice overlay while listening, thinking, and speaking (on by default). |
| **Mic gain** (`number`, 0.5–4x) | No | Adjusts microphone gain before wake word detection and speech streaming. |
| **Wake word threshold** (`number`, 0.10–0.99) | No | Sets detection sensitivity for the active wake word. Lower values make the panel more sensitive; switching wake words resets this to the new model's default cutoff. |
| **Custom wake word URL** (`text`) | No | The address of your own [microWakeWord manifest](#adding-your-own-wake-word). Setting it downloads and adds the word; clearing it removes the word. |

To enable any disabled entity, open the panel's device page in Home Assistant, expand the hidden entities list, select the entity, and turn on **Enabled**. All of these settings can also be adjusted directly in **Settings → Panes → Assist** on the panel or on the [Manage page](manage.md).

## Troubleshooting

If the panel is not responding to your wake word, check the **Voice status** sensor in Home Assistant or open **Settings → Panes → Assist** on the panel (or the Manage page). When something goes wrong, the Assist page displays the exact reason along with a **Try again** button for retryable errors.

| Voice status | Likely cause and fix |
|---|---|
| `Getting ready` | The panel is downloading or loading the wake word model. Give it a few seconds on first launch. |
| `Download failed` | The panel could not reach GitHub (`github.com` / `raw.githubusercontent.com`) or verify its HTTPS certificate. Check your internet connection, firewall rules, and the panel's date and time. The panel retries automatically with backoff, or you can tap **Try again**. |
| `Model check failed` | The downloaded file did not match the expected SHA-256 checksum (for example, a captive portal or intercepting proxy returned a web page instead of the model). Fix the network path and tap **Try again**. |
| `Model not saved` | App storage is full or not writable. Free up storage space on the device. |
| `Model missing` | A custom legacy openWakeWord model is selected that cannot be downloaded automatically. Pick one of the four official microWakeWord options. |
| `Engine failed` | LiteRT, the wake word engine, failed to start on the device. Open the [Manage page](manage.md) log (filter by *Voice*) and report the issue. |
| `Microphone not allowed` | Android's Microphone permission is denied. Grant **Microphone** permission to Glassworks in Android's app settings. |
| `Microphone unavailable` | The device has no microphone, another app is holding it, or audio capture failed. Close any app using the microphone; Glassworks retries automatically every 5 seconds. |

### Tuning wake word accuracy

- **Too hard to trigger from across the room:** Increase **Mic gain** slightly or lower **Wake word threshold** in small steps.
- **False triggers from TV or conversation:** Raise **Wake word threshold** slightly toward `0.97` or reduce **Mic gain**.

### Known limits

- **No barge-in or echo cancellation yet:** Wake word detections are ignored while the panel is listening or speaking. Tap the voice overlay to stop a response early.
- **Shared microphone with the dashboard:** If you also trigger Home Assistant's in-browser Assist microphone button inside the dashboard, it competes with the on-device wake word engine for the microphone. Turn on **Mute microphone** if you prefer using in-browser Assist instead of the wake word.

For wire-level ESPHome protocol details and microWakeWord parameters, see [Voice assistant in the ESPHome reference](esphome.md#voice-assistant).
