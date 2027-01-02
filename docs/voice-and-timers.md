# Voice and timers

Glassworks turns your panel into a native Home Assistant Assist satellite, using the same ESPHome voice model as Home Assistant Voice PE. It listens locally for a wake word on the panel itself, streams your command to Home Assistant, shows a clean full-screen overlay while you talk, plays the spoken reply, and displays Home Assistant voice timers right on your dashboard.

## How Assist works on the panel

When Voice is enabled, the panel continuously runs an on-device **microWakeWord** model on LiteRT (TensorFlow Lite). The panel sends microphone audio to Home Assistant only after it hears the wake word itself, or when you start Assist or answer a follow-up question.

When you say the wake word:

1. The panel plays a soft wake chime (if **Wake sound** is enabled) and wakes the screen.
2. Any music playing on the panel pauses automatically, and Music Assistant (Sendspin) mutes locally while staying synchronized with your speaker group.
3. If **Voice overlay** is enabled, Assist fades in over your dashboard with a light along the bottom edge that moves with your voice (or a thin accent line on light themes), showing what you said and the assistant's reply. Tap anywhere on the screen to cancel or close at any time. Overlays use your Home Assistant dashboard's colors by default (keeping any accent color you chose in Home Assistant, or pairing your primary color with a nearby shade when the stock accent was left untouched); you can pick another theme (light or dark, or a Custom theme in your own colors) on the **Appearance** page, in the panel's settings or on the Manage page. Turn on **Follow Home Assistant's dark mode** there and a picked theme switches between light and dark along with your dashboard.
4. Your voice streams to your chosen Home Assistant Assist pipeline, and the reply plays through the panel's speaker, or [another one](#hearing-replies-on-another-speaker).
5. If your pipeline asks a follow-up question, the panel keeps listening for your answer without requiring the wake word again.
6. Once the reply finishes, your music resumes automatically.

## Starting Assist from a dashboard

On a Vitro dashboard, a shortcut or button with `action: assist` keeps the dashboard open. With the Voice pane running and connected, tap **Start listening** to use the panel's configured pipeline. Choose **Type instead** to open Home Assistant's text input, or cancel without starting the microphone. Set `start_listening: true` on the action to start listening as soon as you activate it.

The pane handles `last_used`. For `preferred` or a named pipeline, an immediate start uses the pane only if its current selection matches. If you wait to start listening, Home Assistant's own dialog keeps the requested pipeline even if someone changes the panel's selection. Vitro also opens this temporary browser dialog when the pane is unavailable or the pipeline differs. Close the dialog or press Back to return to the same view. Muting the panel microphone closes an open Assist browser session and blocks both routes.

## Setting up voice

You need an Assist pipeline configured in Home Assistant (*Settings → Voice assistants*).

1. **Enable the Voice pane.** Turn Voice on during first-boot setup, in the panel's settings menu (**Settings → Panes → Voice**), on the [Manage page](manage.md), or by enabling and toggling the **Voice** switch on the panel's device page in Home Assistant.
2. **Choose your pipeline and wake word.** Open the panel's ESPHome device page in Home Assistant and pick your **Assist pipeline** and **Wake word**. You can also pick the wake word from the panel's own Voice settings page.
3. **Wait a moment for the first model download.** The first time you select a wake word, the panel downloads the official microWakeWord model from GitHub and verifies its SHA-256 checksum automatically.

### Supported wake words

Glassworks supports the four official ESPHome microWakeWord v2 models:

- **Okay Nabu**
- **Hey Jarvis**
- **Alexa**
- **Hey Mycroft**

Panels upgrading from older openWakeWord installs automatically migrate to the matching microWakeWord model; any legacy openWakeWord models already stored on the panel remain selectable with an `(openWakeWord)` label for compatibility.

### Two wake words, each with its own assistant

You can use two wake words at once, for example "Okay Nabu" for quick local commands and "Hey Jarvis" for a conversation, or one for each language.

1. Open the panel's device page in Home Assistant.
2. Pick your second word under **Wake word 2** and its assistant under **Assistant 2**.

The panel answers each word with its own assistant, and a follow-up question stays with the assistant that asked it. The panel's Voice page and the Manage page show both words.

- **You pick the second word in Home Assistant,** and the first one there too while you use two. Home Assistant doesn't take a second word from the panel, so a pick on the panel would get the wrong assistant.
- **Tapping to talk uses the first assistant.**
- **Your own wake word can be either of the two.** If you remove it or replace it with another phrase while it is the second one, the panel goes on with the first, and you pick a second again in Home Assistant.
- **Wake word threshold is for the first word.** The second uses its model's own. If you use only one word and picked it under **Wake word 2**, the panel can't always tell, and then the threshold is for that word. The Voice page says so when the slider has no effect.
- **Removed the panel from Home Assistant and added it again?** If the wake word selects then say **No wake word** while the panel still listens, pick your words there again, **Wake word** first. If you start with **Wake word 2**, the same word can show up under **Wake word** too, and the first assistant answers it. Change **Wake word**, and it's right again.
- **The second check of wake words (below), if you use it, needs both words to be ones Home Assistant can check.** With your own word as one of them, it is off for both.
- **Some panels listen for one word for now:** the Aqara S1 Plus, SONOFF NSPanel Pro 120 and NSPanel Pro (Gen 2), Dahua VTH5341G-W, and Shelly Wall Display X1i and X2i. We want to [measure what a second one costs](research/two-wake-words.md) on them first. Home Assistant shows the second select there too, but it goes back to **No wake word** while **Wake word** is set.
- **Two panels in earshot of each other:** Home Assistant lets only one of them answer. That doesn't work if one uses a word marked `(openWakeWord)` and the other the same word without it, so pick the same one on both.

### Fewer false wake-ups (Home Assistant 2026.12)

Home Assistant can check a wake word a second time before the panel reacts, so a TV or a similar-sounding word wakes it less often. This is a preview in Home Assistant's Labs, and support for it on the panel is new too.

1. In Home Assistant, open **Settings → System → Labs** and turn on **Next-generation voice**. On Home Assistant OS this installs the **Voice Support** app, which does the checking. If your Home Assistant can't install apps (Container, for example), run its [standalone container](https://github.com/OHF-Voice/app-voice-support) and add the **Voice Support** integration with that container's address.
2. That's all. The panel follows within a moment, also when you turn it off again. There is nothing to set on the panel.

What changes while it's on:

- **The panel waits for the answer.** The screen stays as it is, and music keeps playing, until Home Assistant says it heard the wake word too, usually well under a second. You can keep talking without a pause: your command is already on its way. If Home Assistant says no, or doesn't answer within 6 seconds, nothing happens at all. If your wake word seems to do nothing while the preview is on, tap **Start listening** once: that shows you if something is wrong with the pipeline. The tap works at once, and an intercom call rings as usual, also while Home Assistant is still checking.
- **No wake sound.** The chime would end up in what you say, so the panel skips it for these wake-ups.
- **Home Assistant also hears the wake word.** After the panel hears the wake word, it sends the 1.5 seconds of sound up to that moment, then your command. To have them ready, the panel keeps the last 1.5 seconds in memory. They are never stored or logged, are overwritten all the time, and are erased when you mute the microphone, turn Voice off, or turn the preview off in Home Assistant. Without the preview the panel keeps nothing and sends only your command.
- **Only official wake words are checked,** and only those the Voice Support app has a model for. In December 2026 those are Okay Nabu, Hey Jarvis and Hey Mycroft. Alexa works as before. [Your own wake word](#adding-your-own-wake-word) and the older `(openWakeWord)` ones skip the check and work as before. With [two wake words](#two-wake-words-each-with-its-own-assistant), Home Assistant checks them only if it can check both.

To find out what woke the panel, open **Settings → Apps → Voice Support → Open Web UI → Debug** and turn on **Keep wake word audio**. Home Assistant then keeps those clips, so you can play them and see their scores.

### Adding your own wake word

You can add one more microWakeWord model of your own, for example a German word or one you trained yourself. It is the same kind of model ESPHome's `micro_wake_word` loads from a URL, so a model you already use on an ESPHome voice satellite works here too.

1. **Host the model.** You need its manifest (a small `.json` file) and the `.tflite` file it names, next to each other on a web server the panel can reach. Home Assistant works: put both in `/config/www/` and use `http://homeassistant.local:8123/local/hey_computer.json`. The manifest has to be a microWakeWord version 2 one (`"version": 2`), with the word under `wake_word`, the file under `model`, and `probability_cutoff` and `sliding_window_size` under `micro`. The panel takes the cutoff and the window from the manifest.
2. **Add it on the Manage page.** Open **Voice**, then **Custom wake word**, and paste the manifest's address under **Manifest address**. The page shows each step as it happens (reading the manifest, downloading the model with a progress bar, checking it) and, once it is on the panel, the word, its cutoff and window, and the model's SHA-256. If something goes wrong it says why, and **Add it again** tries once more. The same field is on the panel under **Settings → Panes → Voice**.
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
2. **Paste the address** on the [Manage page](manage.md) under **Voice**, then **Sounds**: **Your own wake sound** or **Your own timer sound**. The same fields are on the panel under **Settings → Panes → Voice**.

Things to know:

- **WAV, MP3 and FLAC work**, up to 10 seconds and 4 MB. Keep the wake sound well under a second: the panel is already listening while it plays, so a long one can end up in what you say.
- **The panel keeps its own copy.** It downloads the file once and plays it from then on, also when the server is off. If you change the file, save the address again.
- **A failed try changes nothing.** The page says why, and the sound you had keeps playing.
- **Clear the address** to go back to the built-in chime, or turn off **Wake sound** or **Timer sound** for silence.
- **The volume** is the panel's own, as for the built-in chimes, but those are mixed quietly. If your sound is too loud next to the assistant's voice, lower it in the file.
- **To set every panel from Home Assistant**, enable the **Wake sound URL** and **Timer sound URL** (`text`) entities. They hold up to 255 characters.

### Hearing replies on another speaker

You can ask the panel and hear the answer from any speaker in Home Assistant: a Sonos, a HomePod, a player in Music Assistant, or another Glassworks panel. The difference comes after a question. With another Glassworks panel, this one can listen for your answer by itself. With any other speaker, you tap the panel or say the wake word, or [set it to listen by itself](#answering-hands-free).

1. **Let the panel use the speaker.** In Home Assistant, open **Settings → Devices & services → ESPHome**, choose the panel's options, and turn on **Allow the device to perform Home Assistant actions**. This covers every action, not only speakers.
2. **Tap Find** on the panel under **Settings → Panes → Voice**, or on the [Manage page](manage.md) under **Voice**. It's next to **Find speakers**.
3. **Pick the speaker** under **Play replies on**. **This panel** goes back.

Things to know:

- **Only the assistant's replies move.** The wake sound, timers and announcements stay on the panel you talk to.
- **A reply starts a little later,** as the panel first gets all of it to know how long it is.
- **When the assistant asks you something,** the question stays on the screen for 30 seconds. **Tap to answer,** or say the same wake word again, which is how it works on screens without touch, such as the Mirror. If music was playing on the speaker, you always answer this way.
- **If music is playing there,** speakers that can play a message over it do, such as Sonos and Music Assistant. With one that can't, such as Google Cast or a HomePod, the panel says the reply itself, as the music wouldn't come back.
- **If the speaker doesn't play it,** the panel says the reply itself after a few seconds, and after a question it waits for a tap or the wake word. After three in a row, replies stay on the panel until the speaker's state in Home Assistant changes.
- **If you hear nothing at all,** the speaker said yes and stayed silent, which the panel can't notice. The answer is on the screen. Pick another speaker.
- **The panel leaves itself out of the list,** and groups it plays in. Home Assistant can't always tell who is in a group, so if replies go missing, pick a single speaker.
- **Everyone in that room hears the answer.**
- **To set it from Home Assistant**, enable the **Play replies on** (`text`) entity. It takes the media player's entity ID.

#### Answering hands-free

With a speaker that isn't a Glassworks panel, you choose what happens under **After a question**, below **Play replies on**:

| Choice | When the panel listens | Usually fits |
|---|---|---|
| **Tap to answer** (default) | When you tap it or say the wake word | Any speaker |
| **When it's done** | When Home Assistant shows that the speaker is done | HomePod, Music Assistant |
| **After its length** | When the reply's length is over | Sonos, which doesn't show when it's done |

**This is based on how Home Assistant works with these speakers. It hasn't been tested on real ones yet.**

1. **Pick a choice and ask something that ends in a question,** such as "Turn on the light" where the assistant has to ask which one.
2. **Set the extra wait.** If it's too short, the panel may hear the speaker and take that for your answer. Start long, then lower it until answering feels right. **Last reply** shows how long the reply was and when the panel listened.
3. **If the panel never listens** with **When it's done**, try **After its length**.

During the extra wait you can already tap the panel or say the wake word. Muting, stopping, a timer that goes off or music on the speaker cancel it, and the question then waits for a tap. After three answers in a row without a tap or the wake word, the next question waits for a tap too, and so does one after the panel seems to have heard the speaker. The panel only listens by itself while Glassworks is on the screen.

Each speaker needs its own setting, so another pick starts with **Tap to answer** again.

## Voice timers

Voice timers are managed by Home Assistant and displayed automatically on the panel whenever the Voice pane is active. There is no separate setup required—just ask your assistant to set, pause, cancel, or add time to a timer (for example, *"Set a 10-minute pasta timer"* or *"Pause the pasta timer"*).

Once the panel has seen a running timer, it keeps counting down even if it loses the connection or Home Assistant restarts. It rings as soon as Home Assistant reports the finish. If that message never arrives, the panel rings two seconds after reaching zero.

Home Assistant doesn't resend changes made while the panel was offline. A timer you canceled or paused elsewhere while disconnected can still ring here. The panel follows any changes it receives.

Home Assistant also forgets a paused timer when it restarts. The panel removes a paused timer after a day without changes. To remove it sooner, tap it and choose **Remove from panel**. This doesn't cancel it in Home Assistant: if it's still there and you resume it, it comes back.

If the app or panel was off when a timer ended, the usual finish screen shows which timer ended and how long ago. A timer more than an hour late chimes once. If the app restarts before the first chime, the panel tries again. With **Timer sound** off, showing the finish screen is enough.

On an unplugged Android tablet, Android's Doze mode can delay the alarm until the tablet wakes.

Timers use Home Assistant's colors unless you pick another **Theme** (light or dark, including **Custom**) on the **Appearance** page:

- **Running and paused timers:** Running timers appear at the top center of the screen as quiet tinted glass pills showing each timer's name, remaining time, and a thin progress line in your home's colors. Paused timers dim their digits and progress line. The dashboard stays in view throughout.
- **Final countdown:** During the last 10 seconds, the pill enlarges with bigger digits in the same calm colors so the countdown is easy to read from across the room without flashing the screen edges.
- **Three or more timers:** Gather into a single quiet tinted glass board that lists up to five timers soonest first, fewer on a short screen (with `+N more` underneath), a thin progress line for each timer, and a **Hide** control on touch screens.
- **Moving and hiding timers:** Drag the timers to any corner or edge center—they snap into place and remember your spot. Tap a timer and choose **Hide timers** to tuck the pills away into a compact edge chip you can tap to expand. Hidden timers reappear automatically for their last 10 seconds or when a new timer starts.
- **Screensaver:** Running timers stay on screen over it, and you can tap or drag them there without closing it. The same goes for the badges of [live activities](notifications.md#live-activities). Touching anywhere else brings the dashboard back, and so does a timer that finishes.
- **When a timer finishes:** The screen wakes up and fades in over your dashboard with a soft light along the bottom edge (or a thin accent line on light themes), showing the timer's name, length, any timers still running, and a **Stop** button, while playing a chime three times about 3 seconds apart (further apart for [your own sound](#using-your-own-sounds) if it is longer than 2 seconds), unless **Timer sound** is off. Tap **Stop** (or anywhere on the screen), press Back, or say the wake word, to dismiss and silence remaining chimes, or let it close automatically after 60 seconds. That wake word only stops the timer and the panel doesn't listen for a command. Say it again a few seconds later to talk to Assist. On screens without touch, such as the Mirror, it notes that it closes on its own after a minute.
- **During a call:** An [Intercom](../shards/intercom/README.md) call, or a notification that opens a dashboard view, comes before a finished timer. In a call the timer makes no sound and waits with the other timers at 0:00. Three or more timers wait in the small chip at the edge, so they don't cover the call. Tap it to see them. When the call ends, it takes the screen again and rings from the start. A timer that had finished its chimes before the call comes back without them. Behind a notification's view it chimes as usual, and its screen comes back for a whole minute once the view closes. Next to a half-screen view, all timers move to the top center of the part that still shows your dashboard.

## Timers in every room

Start a pasta timer in the kitchen, walk into the living room, and it's there too. The **Timers in every room** [blueprint](blueprints.md) does this in Home Assistant 2026.12 or newer. Without it, every timer stays on the panel you started it on.

> [!NOTE]
> **Feature status:** Experimental. It has run in a test Home Assistant with simulated panels, but not on real ones yet.

1. Open **Settings → Panes → Voice** on a panel or the [Manage page](manage.md) and add **Timers in every room** from **Blueprints for Home Assistant**.
2. Create one automation from it. Pick your panels, and add each panel's full notify action, like `esphome.aqara_s1_plus_a1b2c3_notify`. You'll find it in the panel's settings under **Panes → Notifications → Action**. The order doesn't matter. If one is missing or doesn't fit any of the panels, Home Assistant shows a notification that says which. An action with a typo in the panel's name shows up under **Settings → Repairs** instead.
3. Add your presence sensors, if you have any. A sensor counts for the panel it belongs to and for every panel in the same area. Occupancy and presence sensors work best: a motion sensor adds a room that rings, but never quiets one, because someone sitting still looks like nobody to it.
4. Pick the language for the few words the automation shows.

What happens then:

- **While it runs,** the other panels show it as a [live activity](notifications.md#live-activities) with its name, the room and the countdown, such as *Pasta · Kitchen*. Tap it to add 5 minutes or cancel it. Pausing or adding time by voice shows everywhere too. A paused timer says so, as *Paused · Pasta*, and names the room when you tap it. A panel that was off or restarting catches up within a minute, and a timer nobody updates anymore disappears after two and a half.
- **When it ends,** it rings on every panel where someone is. If nobody is at the panel you started it on, that one goes quiet once another panel can really be heard, but keeps the timer on screen. With nobody around, only the panel you started it on rings.
- **A timer never ends in silence if any panel can ring.** Panels tell Home Assistant when their chime can be heard. If nobody hears one within 5 seconds, because a panel is offline, muted, at volume 0 or has its **Timer sound** off, all the other panels ring. If that doesn't help either, the quiet ones ring too.
- **When you stop it** on one panel, by touch or with the wake word, it ends on all of them. Otherwise each panel stops by itself after a minute, as always.

Good to know:

- **Quiet panels:** A panel doesn't ring for other rooms while its **Do not disturb** is on. If someone is there, it gets a silent notification instead. It still rings for its own timers, and for others when no other panel can be heard.
- **Panels without sound:** A panel that is muted, at volume 0 or has its **Timer sound** off can't ring, not even for its own timers. It shows them, and the other panels ring in its place. They also ring when its volume is below 10%, which is too quiet to count on. Home Assistant only sees **Timer sound** if you've enabled that switch there, but the panel's own report covers it either way.
- **Panels without a presence sensor** show the timers of other rooms but only ring for their own, or when nobody hears another panel.
- **More than eleven panels:** Home Assistant tells ten panels at a time. If one of them has just lost its connection, a panel that shares its turn can be up to 30 seconds late.
- **Older panels:** Panels before Glassworks 1.3.0 ring, but don't show running timers from other rooms and don't stop with the others. They also can't say whether they were heard or that you pressed Stop there, so other panels ring as well and may go on after a Stop on an older one.
- **Your own automations:** To ring in another room, Home Assistant adds a finished timer to that panel's timer list for a moment. An automation of yours that starts when a timer finishes there will see it. To skip those, add this template condition. The name of such a timer has a no-break space before the dot: `{{ '\u00a0· ' not in (trigger.timer.name or '') }}`.
- **If you edit the automation while a timer runs,** the timer stays, and the other panels show it again right away. If it's just done and no panel has been heard yet, more panels go on to ring. Turning the automation off and on is different: running timers don't stay on the other panels after that, but they still ring at the end.
- **If Home Assistant restarts,** it forgets running timers. The panel that received the countdown still rings, but the blueprint can no longer ring it in other rooms.

## Announcements across panels

Because every panel with Voice enabled is a Home Assistant Assist satellite, you can broadcast spoken announcements such as *"Dinner is ready"* to one or more panels using Home Assistant's `assist_satellite.announce` action. Each panel plays a pre-announce chime, wakes the screen, displays the message on the voice overlay, speaks the text using its Assist pipeline voice, and resumes any paused music afterward.

For a ready-to-use multi-panel script and dashboard button, see [Announce on every panel](esphome.md#announce-on-every-panel).

## Controls and entities in Home Assistant

Home Assistant creates the standard Assist entities on your panel's device page (**Assist satellite**, **Assist pipeline**, **Wake word**, and **Finished speaking detection**), along with the panel's own voice entities:

| Entity | Enabled by default | What it does |
|---|---|---|
| **Mute microphone** (`switch`) | Yes | Stops Assist and blocks Vitro’s Assist dialog and camera talk. Intercom calls and trusted pages in Browser can still use the microphone. |
| **Voice status** (`sensor`) | Yes | Reports `Ready`, `Getting ready`, or a specific error if the wake word cannot start. |
| **Voice** (`switch`) | No | Turns the Voice pane (and timers) on or off. |
| **Wake sound** (`switch`) | No | Plays a soft chime when the wake word triggers (on by default), except when Home Assistant [checks the wake word](#fewer-false-wake-ups-home-assistant-202612). |
| **Timer sound** (`switch`) | No | Plays a chime when a timer finishes (on by default). |
| **Wake sound URL**, **Timer sound URL** (`text`) | No | The address of [your own sound](#using-your-own-sounds) for each. Setting it downloads the sound; clearing it brings the built-in chime back. |
| **Play replies on** (`text`) | No | The entity ID of the media player that says the assistant's [replies](#hearing-replies-on-another-speaker), or empty for this panel. |
| **After a question** (`select`) | No | What the panel does after a question on that speaker: tap to answer, listen when the speaker is done, or listen after the reply's length. See [Answering hands-free](#answering-hands-free). |
| **Extra wait after a reply** (`number`, 0–5 s) | No | How long the panel waits after that before it listens by itself. |
| **Voice overlay** (`switch`) | No | Shows the full-screen voice overlay while listening, thinking, and speaking (on by default). |
| **Mic gain** (`number`, 0.5–4x) | No | Adjusts microphone gain before wake word detection and speech streaming. |
| **Wake word threshold** (`number`, 0.10–0.99) | No | Sets detection sensitivity for the active wake word, or the first of two. [A word picked only under **Wake word 2**](#two-wake-words-each-with-its-own-assistant) may use its model's own threshold instead. Lower values make the panel more sensitive; switching wake words resets this to the new model's default cutoff. |
| **Custom wake word URL** (`text`) | No | The address of your own [microWakeWord manifest](#adding-your-own-wake-word). Setting it downloads and adds the word; clearing it removes the word. |

To enable any disabled entity, open the panel's device page in Home Assistant, expand the hidden entities list, select the entity, and turn on **Enabled**. All of these settings can also be adjusted directly in **Settings → Panes → Voice** on the panel or on the [Manage page](manage.md).

## Troubleshooting

If the panel is not responding to your wake word, check the **Voice status** sensor in Home Assistant or open **Settings → Panes → Voice** on the panel (or the Manage page). When something goes wrong, the Assist page displays the exact reason along with a **Try again** button for retryable errors.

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
- **False triggers from TV or conversation:** Raise **Wake word threshold** slightly toward `0.97` or reduce **Mic gain**. With Home Assistant 2026.12 or newer, you can also let it [check the wake word a second time](#fewer-false-wake-ups-home-assistant-202612).

### Known limits

- **No barge-in or echo cancellation yet:** Wake word detections are ignored while the panel is listening or speaking. Tap the voice overlay to stop a response early.
- **Shared microphone with the dashboard:** If you also trigger Home Assistant's in-browser Assist microphone button inside the dashboard, it competes with the on-device wake word engine for the microphone. Turn on **Mute microphone** if you prefer using in-browser Assist instead of the wake word.

For wire-level ESPHome protocol details and microWakeWord parameters, see [Voice assistant in the ESPHome reference](esphome.md#voice-assistant).
