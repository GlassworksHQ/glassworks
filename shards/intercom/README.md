<p align="center">
  <a href="https://www.glassworks.dev/shards/intercom">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-shard-intercom-on-dark.svg">
      <img alt="Intercom, a Glassworks shard" src="https://www.glassworks.dev/brand/banner-shard-intercom-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Intercom</h1>

<p align="center">
  <b>Voice and video calls between panels and SIP door stations</b>
</p>

<p align="center">
  <a href="https://www.glassworks.dev/shards">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-shard-on-dark.svg">
      <img alt="Glassworks Shard" src="https://www.glassworks.dev/brand/badge-shard-on-light.svg" height="30">
    </picture>
  </a>
  <a href="../../LICENSE">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

**Beta.** The Intercom shard turns your Glassworks panel into an intercom. Panels call each other out of the box, with
no server to set up, and with a SIP account a panel also rings when your door station calls. You answer on the
panel's screen. Home Assistant can place calls too, and sees who rang.
On a video call you see each other: the other panel, or who's at the door. Your panel's camera stays off until you turn
it on for calls. Official builds are signed with
Glassworks' shard key and read **From Glassworks**; the builds this repo makes for testing are signed with each
developer's own key.

It's a shard, an add-on for the panel ([shards](../../docs/design/shards/README.md)). Open **Shards**
in the panel's settings or in Manage, and choose **Install and enable** for Intercom. Glassworks restarts to run it. In
the Google Play version it's already in the app: just turn it on. Nothing is installed in Home Assistant: it reaches the intercom through
the panel's ESPHome device.

## What it does

- **Rings and answers.** An incoming call wakes the screen and shows who's calling with **Answer** and **Decline**, even
  with Do not disturb on. It rings like a phone's ringtone, so Do not disturb can silence the ring but not the card. You
  choose [the ringtone and how loud it is](#the-ringtone-and-its-volume). An
  unanswered call stops ringing after 2 minutes, or sooner if the caller hangs up. During a call you get a timer, the
  volume (**−** and **+**, the panel's own volume), **Mute mic** and **Hang up**. Closing the card declines or hangs up.
- **Shows video both ways.** You see the other side as soon as they send video, on any panel. For them to see you, the
  panel needs a camera and **Camera on calls** turned on in **Settings › Intercom** (it's off by default). Then the card
  says "They'll see you when the call starts", your own picture sits in the corner during the call, and
  **Stop video** and **Start video** turn the camera off and on.
  - The camera opens only while its video goes out, and the panel's camera indicator shows for as long as it does. It
    closes when you stop the video, when the call ends, and when camera privacy goes on.
  - If Home Assistant answers the call, the camera stays off until someone taps **Start video** on the panel. A call
    Home Assistant places does show the camera once the other side answers, if **Camera on calls** is on.
  - Only someone at the panel or on its Manage page can turn on **Camera on calls**. It isn't a Home Assistant entity.
- **Shares the microphone with voice.** While a call is on, the panel's wake word pauses and the call has the
  microphone; it comes back when you hang up. If you're talking to Assist when someone calls, the call is declined,
  and Home Assistant still hears that it rang.
- **Works with Home Assistant**, on the panel's device:
  - **Call**: `idle`, `ringing`, `calling` or `in_call`.
  - **Last caller**: the name or SIP user of whoever called last.
  - **Ring**: an event each time someone calls, for automations (turn on the porch light, send a notification).
  - **Call action**: an optional event when someone taps the extra button on a door call.
  - **Intercom peer** (a diagnostic): how other panels find this one through Home Assistant. Leave it on.
  - Actions `esphome.<panel>_shard_intercom_call` (with `target`: another panel's name like `Kitchen`, an extension
    like `101`, or a SIP address like `sip:door@192.0.2.20`), `esphome.<panel>_shard_intercom_answer` and
    `esphome.<panel>_shard_intercom_hang_up`. Only the Home Assistant that holds the panel's API key can run them.
  - The server and the name on calls are settings entities too, under Configuration, off until you enable them.

## Setting it up

### With other panels

There's nothing to set up. Turn the shard on on each panel, and **Settings › Intercom** lists the other panels it found,
each with a **Call** button. The list's first line is this panel, with the address other panels reach it at.

Panels find each other two ways, on their own:

- **On the same network**, they see each other directly.
- **Through Home Assistant**, they find each other across networks (say, a garage panel on its own VLAN). Each panel
  publishes an **Intercom peer** entity, and the others read it from Home Assistant once a minute. Only entities that
  belong to ESPHome devices count.

If neither works (Home Assistant isn't reachable, or the panels are on networks that can't see each other's
announcements), **add a panel by hand**: type the other panel's address, from the first line of its Intercom settings,
under **Add a panel** (`192.0.2.20`, or `192.0.2.20:5060`). Both panels show the same six-digit code; check that they
match, then tap **Confirm** on the other panel. If nothing answers within ten seconds, the settings say so, and **Cancel**
stops it sooner. A paired panel stays in the list, with **Remove** (which asks first), and keeps working when
its address changes as long as either way above can see it.

There are two ways to call another panel: its **Call** button in **Settings › Intercom**, or Home Assistant's
`call` action with the panel's name as the `target`. On a dashboard, a button does it:

```yaml
type: button
name: Call the kitchen
icon: mdi:phone
tap_action:
  action: perform-action
  perform_action: esphome.hallway_panel_shard_intercom_call
  data:
    target: Kitchen
```

Use your own panel's device name in place of `hallway_panel`, and the other panel's name as Home Assistant shows it.
In an automation, the action is the same:

```yaml
actions:
  - action: esphome.hallway_panel_shard_intercom_call
    data:
      target: Kitchen
```

### With a door station or phone system

The panel signs in to a SIP server as one account, the way a desk phone does. Calls with other panels keep working
beside it. Under **Settings › Intercom** (or on the panel's Manage page):

1. **SIP server**: the address of your door station or phone system, like `192.0.2.10`, or `pbx.example.com:5062`
   for another port.
2. **SIP account**: the user name and password the server gave this panel. The password is stored sealed on the
   panel and never shown again: to change it, type a new one.
3. **Name on calls** (optional): what the other side sees when the panel calls.

The status line above these settings says when the panel is connected and ready for calls.

#### With a door station

Most SIP door stations (2N, Akuvox, DoorBird and others) either register to a phone system or call a SIP address
directly. Give the panel its own account on the phone system the door station uses, and set the door station's call
button to call that account. If your door station has its own SIP server for indoor stations, use it as the panel's
server.

#### Add an action to a door call

You can put a button such as **Open door** on the call card. Choose what the button does in Home Assistant.

1. In **Settings › Intercom › Home Assistant button**, enter the **SIP caller**. Use the door station’s SIP
   username or extension, for example `8001`. The panel signs in with its own, different account. Clear the
   caller to remove the button.
2. Set **Button label** to the words you want on the call card. It defaults to **Open door**. Under **Show button**,
   choose whether to show it while ringing, after answering, or both.
3. In Home Assistant, choose the panel’s **Call action** event entity and the
   [Event received](https://www.home-assistant.io/triggers/event.received/) trigger with event type `press`.
   Choose what to do, for example **Button: Press** on the door release. For a first test, use a harmless
   action such as switching on a light.

The button appears only on incoming SIP calls from that extension. Other panels and outgoing calls never show it.
**One tap sends the event immediately.** The button pauses for two seconds to catch double taps. Pressing it
doesn’t answer or hang up. **Action requested** means you asked Home Assistant to act. It can’t tell you the lock moved.

Use the **Call action** event for this, never **Ring**. A ring happens before anyone taps the screen. The caller filter
controls where the button appears. SIP caller ID can be spoofed, so verify who’s there. The panel sends
no unlock code and keeps no pending request for Home Assistant to replay when it reconnects.

For example, these are the trigger and actions for a panel named Hallway. Replace the three entity IDs with
the ones on your devices. The checks run inside the actions so a manual **Run actions** cannot open the door.
They also skip old events and a restored state when the panel reconnects.

```yaml
triggers:
  - trigger: event.received
    target:
      entity_id: event.hallway_call_action
    options:
      event_type: [press]
actions:
  - condition: template
    value_template: >-
      {{ trigger is defined and trigger.entity_id is defined
         and trigger.from_state is defined and trigger.from_state is not none
         and trigger.from_state.state != 'unavailable'
         and trigger.to_state is defined and trigger.to_state is not none
         and trigger.to_state.attributes.get('event_type') == 'press'
         and is_state(trigger.entity_id, trigger.to_state.state)
         and 0 <= as_timestamp(now()) - as_timestamp(trigger.to_state.state, 0) < 3 }}
  - condition: state
    entity_id: sensor.hallway_call
    state: [ringing, in_call]
  - action: button.press
    target:
      entity_id: button.front_door_release
```

#### With Asterisk or FreePBX

Add an extension for the panel (in FreePBX, a PJSIP extension) and use its number and secret as the panel's SIP
account, with the PBX's address as the server. Allow the `opus`, `ulaw` and `alaw` codecs for it. If the panel and the
PBX are on different networks, turn on NAT support for the extension (in Asterisk: `rtp_symmetric`, `force_rport` and
`rewrite_contact`).

### The ringtone and its volume

Under **Settings › Intercom** (or on the panel's Manage page):

- **Ring volume**: how loud calls ring. It's separate from the panel's volume, so a panel with its music down can still
  ring loudly. Until you set it, the ring is as loud as Android has it. It's also a Home Assistant entity, off until you
  enable it: use it to ring more quietly at night.
- **Ringtone**: the panel's own ringtone, any other ringtone that's on the panel, or **Your own sound**.
- **Try the ring**: plays it for a few seconds.

For **Your own sound**, type the address of an MP3, OGG, WAV or FLAC file, up to 10 MB. The panel downloads it once and
keeps it, so it rings without the network too. To serve one from Home Assistant, put it in the `www` folder of your
configuration: `www/ring.mp3` is then at `http://192.0.2.10:8123/local/ring.mp3`, with Home Assistant's own IP address
(panels before Android 12 can't use `homeassistant.local` here). Anyone on your network can open files
in that folder.

Android's Do not disturb, silent mode and vibrate mode still silence the ring, at any volume.

## Good to know

- Audio codecs: Opus and G.711 (µ-law and A-law). Every door station speaks G.711. G.722 isn't supported yet.
- For video, set the door station to H.264 Baseline or Constrained Baseline, packetization mode 1 or 0.
  The panel offers level 3.1 (up to 720p at 30 fps) and uses Android's decoder. The door station picks the rate.
  Some stations, including the [Dahua VTO2211G-P](../../docs/research/intercom-door-video.md), send fragmented
  video without announcing any H.264 format parameters. The panel accepts those fragments too.
  A call without a compatible video offer has sound only.
- The panel sends its camera at up to 720p and 15 fps (about 1.4 Mbit/s), or no more than 640×480 to a door station that
  asks for less, with Android's encoder. A door station without a screen says it takes no video, and then there's no
  **Start video** button.
- Video between panels needs Intercom 1.1 on both. With a panel on 1.0 the call has sound only.
- While Intercom is on, Android asks to let Glassworks use the camera, on a panel that has one. You can say no: calls
  then work without your video.
- The panel listens for SIP on UDP port 5060 and uses UDP ports 10000 to 10100 for call audio and video. If a firewall
  sits between your panels (separate VLANs, say), allow both, both ways, between them. A call the firewall blocks says
  so on the card: the panel couldn't reach the other one.
- With a server, the panel registers every minute, so a router between them keeps the way in open for calls.
- If the panel can't reach the server (it started before its Wi-Fi, or the network dropped), the Intercom settings
  say **Couldn't connect** and it tries again on its own: as soon as the network is back, then every few seconds
  to every 5 minutes. A wrong password or a server that refuses the panel isn't retried; fix it in the settings.
- Calls between panels are encrypted, sound and video (DTLS-SRTP), and each panel proves who it is on every call, both ways, with a key
  it keeps in Android's keystore. A panel rings only for a panel it knows, on your local network. Home Assistant is
  the one to trust: if it and the network disagree about a panel's key or address, Home Assistant wins. A panel found
  only on the network is trusted on the key it announces there, so anything on your network can claim to be a panel
  that way; pairing by hand, or Home Assistant, rules that out. The panels' clocks must agree within a minute (they
  set themselves from the network), or the call stops and says the clocks disagree.
- Calls through a SIP server are unencrypted SIP and RTP for now; keep them on your own network.
- One call at a time: a second caller while you're on a call gets a busy signal.
- It runs on Android 8 and later, on armeabi-v7a and arm64-v8a panels.

## Changes

- **1.2.0:** Choose the ringtone, a sound of your own included, and how loud it rings. **Hang up**, **Open door**, **Answer**
  and **Decline** stay on the screen with any text size. When a call ends, the panel says why, in its own language. **Add a
  panel** says what went wrong right under the address, has **Cancel**, and gives up after seconds when nobody answers.
  **Remove** asks first. Only a person ends or declines a call: when the panel needs its screen for something else, or can't
  show the card yet, the call keeps ringing and its card comes back.
- **1.1.0:** Video both ways, and a Home Assistant button on door calls.

## Building it

The native libraries come first: `native/build.sh` downloads baresip, re, OpenSSL and Opus at pinned versions (each
checked against its SHA-256), builds them with the Android NDK r27c and writes `native/build/api26/<abi>/`:

```sh
ANDROID_NDK_HOME=~/android-sdk/ndk/27.2.12479018 shards/intercom/native/build.sh
```

Then the shard, against the SDK, the package format and the plugin in Maven local (`./gradlew publishToMavenLocal` at
the repo's root):

```sh
./gradlew -p shards/intercom -Pglassworks.mavenLocal assemble testDebugUnitTest
```

That writes `build/outputs/shard/intercom-<version>.gwp`. Point `-Pintercom.native=<dir>` at another `build.sh` output
if you built elsewhere. The libraries' licences are in [THIRD-PARTY-NOTICES.md](../../THIRD-PARTY-NOTICES.md#intercom),
and how the build was chosen and tested is in [the research note](../../docs/research/sip-intercom-baresip.md).
