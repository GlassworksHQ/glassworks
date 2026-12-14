# Intercom

**Beta.** The Intercom shard turns your Glassworks panel into a SIP intercom: it rings when your door station or
another panel calls, and you answer on the panel's screen. Home Assistant can place calls too, and sees who rang.
Audio only for now; video from door stations is coming in a later version. Official builds are signed with
Glassworks' shard key and read **From Glassworks**; the builds this repo makes for testing are signed with each
developer's own key.

It's a shard, an add-on for the panel ([shards](../../docs/design/shards/README.md)). Install it on the panel's Manage
page (upload the `.gwp` or paste its link; a Home Assistant administrator has to be signed in), then turn it on under
**Shards** in the panel's settings or on Manage. Nothing is installed in Home Assistant: it reaches the intercom through
the panel's ESPHome device.

## What it does

- **Rings and answers.** An incoming call wakes the screen and shows who's calling with **Answer** and **Decline**, even
  with Do not disturb on. It rings like a phone's ringtone, so Do not disturb can silence the ring but not the card. An
  unanswered call stops ringing after 2 minutes, or sooner if the caller hangs up. During a call you get a timer, the
  volume (**−** and **+**, the panel's own volume), **Mute mic** and **Hang up**. Closing the card declines or hangs up.
- **Shares the microphone with voice.** While a call is on, the panel's wake word pauses and the call has the
  microphone; it comes back when you hang up. If you're talking to Assist when someone calls, the call is declined,
  and Home Assistant still hears that it rang.
- **Works with Home Assistant**, on the panel's device:
  - **Call**: `idle`, `ringing`, `calling` or `in_call`.
  - **Last caller**: the name or SIP user of whoever called last.
  - **Ring**: an event each time someone calls, for automations (turn on the porch light, send a notification).
  - Actions `esphome.<panel>_shard_intercom_call` (with `target`: an extension like `101`, or a SIP address like
    `sip:door@192.0.2.20`), `esphome.<panel>_shard_intercom_answer` and `esphome.<panel>_shard_intercom_hang_up`.
    Only the Home Assistant that holds the panel's API key can run them.
  - The server and the name on calls are settings entities too, under Configuration, off until you enable them.

## Setting it up

The panel signs in to a SIP server as one account, the way a desk phone does. Under **Settings › Intercom** (or on the
panel's Manage page):

1. **SIP server**: the address of your door station or phone system, like `192.0.2.10`, or `pbx.example.com:5062`
   for another port.
2. **SIP account**: the user name and password the server gave this panel. The password is stored sealed on the
   panel and never shown again: to change it, type a new one.
3. **Name on calls** (optional): what the other side sees when the panel calls.

The status line at the top says when the panel is connected and ready for calls.

### With a door station

Most SIP door stations (2N, Akuvox, DoorBird and others) either register to a phone system or call a SIP address
directly. Give the panel its own account on the phone system the door station uses, and set the door station's call
button to call that account. If your door station has its own SIP server for indoor stations, use it as the panel's
server.

### With Asterisk or FreePBX

Add an extension for the panel (in FreePBX, a PJSIP extension) and use its number and secret as the panel's SIP
account, with the PBX's address as the server. Allow the `opus`, `ulaw` and `alaw` codecs for it. If the panel and the
PBX are on different networks, turn on NAT support for the extension (in Asterisk: `rtp_symmetric`, `force_rport` and
`rewrite_contact`).

## Good to know

- Audio codecs: Opus and G.711 (µ-law and A-law). Every door station speaks G.711. G.722 isn't supported yet.
- The panel listens for SIP on port 5060, and registers with the server every minute, so a router between them
  keeps the way in open for calls.
- If the panel can't reach the server (it started before its Wi-Fi, or the network dropped), the Intercom settings
  say **Couldn't connect** and it tries again on its own: as soon as the network is back, then every few seconds
  to every 5 minutes. A wrong password or a server that refuses the panel isn't retried; fix it in the settings.
- Calls are unencrypted SIP and RTP for now; keep them on your own network.
- One call at a time: a second caller while you're on a call gets a busy signal.
- It runs on Android 8 and later, on armeabi-v7a and arm64-v8a panels.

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
