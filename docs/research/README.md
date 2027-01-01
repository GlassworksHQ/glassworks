# How we got here

This is the engineering story behind Glassworks (which began as S1 Unleashed): how a sealed Aqara wall panel became an open
Home Assistant device that installs from a browser. The front page says *what* it does. These
notes say *how* it works and *how we found out*, with the evidence.

You don't need any of this to use the project. It's here for people who want to check the
work, extend it, or port it to another panel.

<p align="center">
  <img src="../img/fel-button.jpg" alt="The S1 Plus board with the back cover removed; the FEL button is circled." width="80%">
</p>

**Contents**

1. [A panel that was more open than it looked](#1-a-panel-that-was-more-open-than-it-looked)
2. [Finding the way in: FEL](#2-finding-the-way-in-fel)
3. [Mainline U-Boot, and the DRAM bug](#3-mainline-u-boot-and-the-dram-bug)
4. [Persistent root with Magisk](#4-persistent-root-with-magisk)
5. [The installer, moved into the browser](#5-the-installer-moved-into-the-browser)
6. [Making it a good wall panel](#6-making-it-a-good-wall-panel)
7. [The radio](#7-the-radio)
8. [The wall base](#8-the-wall-base)
9. [The research notes](#the-research-notes)

---

## 1. A panel that was more open than it looked

The S1 Plus is an Allwinner A133 board running Android 10, with an Aqara launcher on top. The
first step was the panel's 3-pin debug UART: 3.3 V, 115200 8N1, reached through flat pads that
need a firm or soldered contact. An ESP32-S3 served as the USB-to-UART bridge
([`tools/esp32-uart-bridge`](../../tools/esp32-uart-bridge)).

The stock boot log, captured over that console, showed how little was locked down:

```
secure enable bit: 0                                  ← secure boot off
tool did not set rotpk burn flag, skip rotpk burn     ← no root-of-trust key fused
magic = AVB0 ... release tool = avbtool 1.1.0         ← verified boot present, not enforced
```

A root shell confirmed the rest: SELinux was permissive, an AOSP `su` shipped in
`/system/xbin`, and the build was `test-keys`. The chip would boot unsigned code. The
remaining question was how to reach it without a serial cable.

→ [hardware.md](../../frames/aqara-s1-plus/research/hardware.md) · [boot-log.md](../../frames/aqara-s1-plus/research/boot-log.md) · [findings.md](../../frames/aqara-s1-plus/research/findings.md)

## 2. Finding the way in: FEL

Every Allwinner SoC has **FEL**, a USB recovery mode in mask ROM. It can't be erased, and on
this panel it isn't authenticated. That makes the panel very hard to brick for good: you can
always get back into FEL.

Before settling on FEL, which needs a button on the board, we looked hard for a way in with no
button. The stock U-Boot opens a USB gadget on every boot (`usb burn from boot`). Reading the
BSP source showed it is a **key-burning** mode: it has a ~700 ms window, vendor SCSI opcodes,
and no way to flash partitions. Every other route (`efex` via `misc`, the RTC FEL flag,
`auto_fel`) needs root on the panel first. So the PCB button became the one physical step:
open the back cover, hold the button, plug in USB-C.

→ [findings.md: Bootloader USB entry points](../../frames/aqara-s1-plus/research/findings.md#bootloader-usb-entry-points-stock-u-boot-201805-read-from-the-binary)

## 3. Mainline U-Boot, and the DRAM bug

To flash anything over USB, we needed our own bootloader running from RAM. That meant mainline
U-Boot with a board config for the panel, using the real DRAM parameters read from the stock
BOOT0 header (DDR4, 792 MHz, 1200 mV, AXP806 PMIC).

It "worked": 2 GiB came up and passed every write-then-read test. Then real code crashed at
random. TF-A hit undefined instructions on valid opcodes, `memcpy` hung, and crash dumps came
out garbled. A copy loop (load from one address, store to another) found the pattern: about
**300 corrupted 64-bit words per MiB**, all on read→write bus turnarounds.

To find the cause, we diffed the DRAM controller registers two ways: as our SPL programmed
them (read over FEL), and as stock boot0 programmed them (read from Android through
`/sys/class/sunxi_dump`). Six differences stood out:

| Register | Mainline | Stock | Why it mattered |
|---|---|---|---|
| MR0 (`INIT3` + MRS) | `0x840` | `0x520` | The RAM ran a different CAS latency than the controller assumed |
| `MSTR` bit 0 | geardown on | off | The DRAM's own MR3 has geardown off |
| `INIT7` (MR6) | `0x826` | `0x862` | A typo |
| `DRAMTMG6` | `0x00000005` | `0x02020005` | `0x20 << 16` truncated to 0 |
| `ADDRMAP1`/`ADDRMAP8` | `0x1f` | `0x3f` | "Disabled" in 6-bit fields |
| `SCHED[3:0]` | `0x1` | `0x5` | |

With all six matched to stock, everything booted. A bisect then showed that **MR0 alone is
the fix**: without it, U-Boot hangs even with the other five changes; with only MR0, a copy test
of 16 MiB passes 12 times out of 12. The other five just match boot0. This likely affects every
A133 board with DDR4, so the MR0 fix goes upstream as a single patch. Three smaller fixes
followed:

- **CPU clock.** The CPU is pinned to 408 MHz, because there is no SPL driver for the AXP806.
- **USB uploads.** These go in 64 KiB chunks, because the boot ROM's USB is slow at that clock.
- **No TF-A.** U-Boot runs straight at EL3 for now.

Then came fastboot over USB-C, plus a small `upload` extension to **read** partitions back
at about 20 MB/s.

→ [fel.md](../../frames/aqara-s1-plus/research/fel.md) · patches in [`frames/aqara-s1-plus/tools/fel/uboot/patches`](../../frames/aqara-s1-plus/tools/fel/uboot/patches)

## 4. Persistent root with Magisk

The radio modes need a root service, and the stock image makes that awkward:

- adbd drops the capabilities that Aqara's `su` needs.
- The boot ramdisk is first-stage only.
- Changing `system` would mean rebuilding `super`.

Magisk changes only `boot`, and its `overlay.d` injects an init service into second-stage
init. That is exactly what the S1 root helper needs. The app never gets `su`; it only sets
properties, and the init service does the root work.

- **AVB.** It turned out not to matter. The panel already boots a `vbmeta` with verification
  disabled, even while it reports `locked`, so a patched `boot` just boots.
- **First boot.** A one-shot service authorises the installing computer's adb key, which is
  baked into the image, so adb comes up with no taps on the screen.
- **Factory simulation.** We wiped the reference panel back to factory state: adb off, keys
  cleared, stock `boot`, factory `vbmeta`. One command then installed and verified everything,
  and adb was back 21 s after reboot. Re-running on a patched panel produces the identical
  image.

→ [root.md](../../frames/aqara-s1-plus/research/root.md)

## 5. The installer, moved into the browser

The CLI chains `sunxi-fel`, `fastboot`, Docker and `adb`. The web installer does the same in
one page, over WebUSB:

```mermaid
flowchart LR
  A[FEL<br/>1f3a:efe8] -->|SPL + U-Boot to RAM| B[fastboot<br/>1f3a:1010]
  B -->|read partitions| C[Backup<br/>browser + .zip]
  C --> D[Patch boot<br/>in the browser]
  D -->|flash + read back| B
  B -->|reboot| E[adb<br/>Tango]
  E --> F[Glassworks, Wi-Fi,<br/>HA, radio]
```

- **FEL over WebUSB.** A TypeScript port of the subset of `sunxi-fel` we use: `ver`, `spl` and
  `reset64`, uploading in chunks.
- **fastboot.** Our gadget, plus the partition-read extension.
- **A byte-exact Magisk patch.** This was the hard part. magiskboot compresses with specific
  Rust crates (`zlib-rs` at level 9, `lzma-rust2` with an ARM Thumb BCJ filter), and neither
  the browser's gzip nor liblzma produces the same bytes. So those exact pinned crates are
  compiled to WebAssembly. The browser's output matches the CLI's Docker patch byte for byte,
  and the tests check it against golden images from the CLI.
- **adb over WebUSB.** Tango (ya-webadb) installs the app and configures the panel. Wi-Fi
  credentials go over Improv Serial through adb.

The UI went through five mockups before *option E*, the one that shipped.

<p align="center">
  <img src="../img/installer/welcome.webp" alt="The web installer's first screen: the step rail on the left and the browser checks on the right." width="80%">
</p>

→ [web-installer.md](../../frames/aqara-s1-plus/research/web-installer.md) (the design spec, written before the build) · [`kiln/`](../../kiln/src/README.md)

## 6. Making it a good wall panel

- **A browser that can run Home Assistant.** The system WebView is Chromium 74. GeckoView ships
  its own current engine, so Glassworks is built on it.
- **The screen that turned itself off.** At night the panel kept going dark, and it looked like a
  kiosk bug. It was Aqara's system manager: a hidden Do Not Disturb rule from 22:00 to 07:00
  forces the screen off 15 s after every wake. The panel had also shipped in the
  `Africa/Algiers` time zone. The installer now turns that rule off through Aqara's own binder API,
  and the kiosk runs its own night mode, using the panel's time-of-flight and light sensors.
  → [screen-policy.md](../../frames/aqara-s1-plus/research/screen-policy.md) · [../sensors.md](../../frames/aqara-s1-plus/docs/sensors.md)
- **Aqara's cloud.** Disabling Aqara's apps didn't stop it phoning home. A native daemon,
  `ha_master`, kept the cloud link up. A watchdog in Aqara's system manager also forced a Wi-Fi
  reassociation whenever that link dropped. The kiosk stops the daemon at start, and the panel
  then holds no internet connections. Later, Aqara's settings app turned out to queue analytics for Aqara too, so the
  frame agent now keeps all of Aqara's software off the internet and refuses Aqara's domains to everyone.
  → [debloat.md](../../frames/aqara-s1-plus/research/debloat.md) · [aqara-egress.md](../../frames/aqara-s1-plus/research/aqara-egress.md)
- **Voice.** microWakeWord runs on the panel with LiteRT (TensorFlow Lite). The ESPHome native API makes the panel an
  Assist satellite, and the *Ambient Stage* overlay shows the conversation.

<p align="center">
</p>

## 7. The radio

The panel's 802.15.4 radio is a Silicon Labs EFR32. It sits on SPI and runs **multi-PAN RCP**
firmware over CPC. Aqara's stack is
`cpcd → zigbeed (spinel IID 1) → EZSP → Z3Gateway → MQTT`.

- **Zigbee coordinator.** Keep Aqara's `cpcd` and `zigbeed`, and bridge EZSP to TCP so that
  ZHA on Home Assistant drives the radio over the network.
- **Thread.** OpenThread's `otbr-agent`, cross-built for the panel, talks to the same RCP on the
  free spinel IID 2, and runs a full Thread border router for Home Assistant.
- **Routers.** Zigbee router and Thread router modes shipped in 0.3.0 and joined a real home network on 2026-11-10 (experimental).
- **Deliberately not offered:** Zigbee and Thread at the same time on one radio. They would share
  a channel, and Home Assistant deprecated the same multiprotocol design on its own hardware.

The radio's firmware flash path was proven by reflashing the identical stock RCP image.

→ [../radio.md](../../frames/aqara-s1-plus/docs/radio.md)

## 8. The wall base

The mains relay base talks to the panel over `/dev/ttyS3`. Its protocol was reverse-engineered
from Aqara's `bracket_cli` and `libha_bracket.so`, which are 32-bit ARM, stripped, and read with
`llvm-objdump` and radare2.

To check the result, we wrote an emulator from that reading and ran **Aqara's own `bracket_cli`
against it on the panel**. Aqara's tool accepted it. The kiosk's native driver passes the same
test, but it has **not yet met a real base**.

→ [bases.md](../../frames/aqara-s1-plus/research/bases.md) · [base-protocol.md](../../frames/aqara-s1-plus/research/base-protocol.md)

---

## The research notes

This page is the index of every note. Notes about one device live with its frame, in
`frames/<id>/research/`; notes that apply to every frame live here, in `docs/research/`.

### General (`docs/research/`)

| File | What's in it |
|---|---|
| [bringup.md](bringup.md) | The end-to-end generic bring-up playbook: recon, backup, boot patch, branding/RROs, app/agent/panes, Kiln recipe, stacked PRs, and Allwinner/Rockchip platform lessons |
| [TEMPLATE.md](TEMPLATE.md) | Start a new note from this |
| [microwakeword.md](microwakeword.md) | Replacing openWakeWord with microWakeWord: the Kotlin port of TFLite Micro's audio frontend, the models, test speech, and what is left for the panel |
| [two-wake-words.md](two-wake-words.md) | Two wake words, each with its own assistant: how Home Assistant tells them apart, run with its own code, and how to measure the second model on the slowest panels |
| [replies-on-a-speaker.md](replies-on-a-speaker.md) | The assistant's replies on another Glassworks panel: when it says it's quiet, measured between two emulated panels, how to repeat it on real ones, and what other kinds of players do |
| [vitro-custom-rows-web-view.md](vitro-custom-rows-web-view.md) | Custom rows of an `entities` card in one shared web view behind it: which draw, what it costs against a page for each, and why it isn't built |
| [vitro-bubble-audit.md](vitro-bubble-audit.md) | Bubble Card 3.4.3's merged parts read again branch by branch: eight differences pictures had missed (blank options, a swipe, refused and ordered commands, narrow and wrapped cards), and what differs on purpose |
| [vitro-bubble-pop-up.md](vitro-bubble-pop-up.md) | Bubble Card 3.4.3's pop-ups drawn natively: both config formats, their measured sizes and colors, what opens and closes one, what Vitro leaves out (blur, the extra Back press), and which still open in HA's frontend |
| [vitro-bubble-slider.md](vitro-bubble-slider.md) | Bubble Card 3.4.3's slider button drawn natively: its values and service calls against Bubble's own code, the color sliders, and when a press is a slide, a scroll or a tap |
| [vitro-bubble-media-player.md](vitro-bubble-media-player.md) | Bubble Card 3.4.3's media player drawn natively: each branch of its source with ours and the test that holds it, what its page shows that the source doesn't say, and what Vitro does differently on purpose |
| [vitro-bubble-styles.md](vitro-bubble-styles.md) | Which of Bubble Card 3.4.3's own rules and inline values win over a card's plain CSS, for each selector and property Vitro takes. |
| [vitro-bubble-sub-buttons.md](vitro-bubble-sub-buttons.md) | Bubble Card 3.4.3's sub-buttons drawn natively: 268 measured layouts with the two grids, their colors in both themes, and what still goes to a web card |
| [vitro-bubble-climate-timer.md](vitro-bubble-climate-timer.md) | Bubble Card 3.4.3's buttons for climates, humidifiers, water heaters, timers and moments: their colors, the countdown, and what Home Assistant's page makes of a fan-only climate |
| [vitro-what-costs-what.md](vitro-what-costs-what.md) | Where Vitro's time, CPU and memory go on an S1 Plus and a Shelly XL on 2026-12-23: opening, scrolling, live values, one frame, stalls and kept views, and why the whole dashboard as one picture isn't worth building. |
| [vitro-numbers-together.md](vitro-numbers-together.md) | Why live values cost a panel power: the number of frames, not what changes in them. Sensors' new numbers wait up to 250 ms for each other and share a frame, 36 to 39% less CPU on the S1 and the Shelly XL; what waits, what never does, and how late a number can be |
| [vitro-view-over-screensaver.md](vitro-view-over-screensaver.md) | What a dashboard view over the photo screensaver costs the S1 and the Shelly XL: nothing measurable once the dashboard underneath rests, which takes a busy home from 12 to 1% of a core on the S1 and from 22 to 2% on the XL |
| [vitro-mini-graph.md](vitro-mini-graph.md) | mini-graph-card 0.13.0 drawn natively: its graph is a 500-wide SVG whose "smoothing" is a quadratic through midpoints, its fill a flat 15%, its points and labels shown while it's touched, its header's height set by the icon's line box; what a touched bar or point shows, states that aren't numbers, several states, a theme's colors, right-to-left pages; which options Vitro claims, from the census sample, and what still falls back |
| [vitro-power-sankey-cost.md](vitro-power-sankey-cost.md) | What a live `power-sankey` costs an S1 and an XL: 15 and 10 points of CPU when every sensor change drew it, about 3 and 5 with one drawing every 2 s and no label bitmaps, and what it keeps in memory |
| [vitro-mini-media-player.md](vitro-mini-media-player.md) | mini-media-player 1.16.12 drawn natively: its flex rows resolved as CSS resolves them, HA 2026.12's 48 px icon buttons and Web Awesome slider, the media line joined by " - ", each control's service call; which options Vitro claims and what still falls back |
| [vitro-device-parity.md](vitro-device-parity.md) | Vitro parity on an emulator, GeckoView against Vitro: why the host's text and pixels can't be trusted, and the device run as the visual judge, every card at 150/324/498/672 px with gates calibrated on the full run and a known list of real bugs |
| [vitro-batch-7-review-fixes.md](vitro-batch-7-review-fixes.md) | Batch 7's review fixes: the logbook column that kept every render's rows, the clock's START taken for LEFT in a right-to-left dashboard, an empty outline that clips everything (hwui's `nothingToDraw`), and four smaller holes |
| [vitro-device-typesetting.md](vitro-device-typesetting.md) | Why Vitro's text drew up to 13% wider and 24% heavier than HA's on Android 10: hinted text at the S1's in-between sizes, the select feature's fill under its value, two harness asymmetries (the ellipsis, Inter), and Roboto's "ffi" ligature, which Minikin keeps under a small letter spacing where Gecko drops it |
| [vitro-device-line-boxes.md](vitro-device-line-boxes.md) | Where GeckoView puts HA's headings, titles and list bullets on Android 10: `line-height: normal` from Roboto's 1.32 em OS/2 typo line, an unrounded leading split, and Gecko's disc in place of the font's "•" |
| [vitro-gecko-text-advances.md](vitro-gecko-text-advances.md) | Why GeckoView on the emulator cut text desktop Firefox didn't: not wider text (Gecko's advances are unhinted and rounded to app units, a rule that predicts its widths to 0.025 px) but `text-overflow` with no slack, against the device run's probe that allows half a pixel |
| [vitro-gecko-text-cut.md](vitro-gecko-text-cut.md) | Why HA's one-line texts kept one more letter than Vitro's on the device run, case by case (the "…" Android rounds up to a px, a narrower box, missing letter spacing), and Gecko's `text-overflow` cut, letter spacing included, ported to Vitro's one-line texts wherever HA's element cuts with an ellipsis; Mushroom's info box and the "ffi" ligature GeckoView draws apart |
| [vitro-island-census.md](vitro-island-census.md) | Which dashboard cards still need a web island in Vitro: counts from our dashboards and a sample of 60 community ones, the top cards left, and whether to add native paths or spike a JS island engine (#798) |
| [vitro-island-better-thermostat.md](vitro-island-better-thermostat.md) | Why Better Thermostat's card drew blank islands on the tablet: an old card type HA shows as an error, an island `hass.states` that never changed for cards comparing states, HA's `action-handler` missing, and the climate card's dial that only HA's frontend has (#885) |
| [vitro-island-fit-probe.md](vitro-island-fit-probe.md) | Why a viewport-fit custom card's clock digits were cut in a Vitro panel-view island on the Mirror: a synthetic card on API 29 (GeckoView 159) and API 23 (GeckoView 144) drew whole, the four island suspects ruled out, the colon that says the Mirror drew Roboto, and the legacy engine's Inter at one weight (dead end on emulators; the Mirror's own screencap is next) |
| [vitro-recorder-storage.md](vitro-recorder-storage.md) | Reading HA’s saved History and Activity filters from GeckoView before the dashboard opens, origin isolation, latency and what survives a forced exit |
| [vitro-ha-2026-12.md](vitro-ha-2026-12.md) | What HA 2026.12's frontend changed in the cards, rows, graphs and dialogs Vitro draws natively, what Vitro follows (for the HA release the panel talks to), what it routes to HA's frontend, and the parity harness's move to the 2026.12 frontend |
| [vitro-card-registry-plan.md](vitro-card-registry-plan.md) | How to split Vitro's phase-named card files into one file per card and replace the seven per-type tables with one `CardSpec` registry, as a short move-only window (#1417): every place that knows a card type, the move map, the order of commits, and the tools that prove each step changes nothing (`tools/vitro-refactor/`) |
| [vitro-upstream-bugs.md](vitro-upstream-bugs.md) | Every upstream bug or quirk Vitro copies (HA frontend, Mushroom, Bubble and other cards, ECharts, formatjs, Gecko), sorted into bugs worth filing, intended behavior, engine details and our own harness, each checked against upstream's current source and tracker, with draft issues for the 29 nobody has reported |
| [vitro-quickjs.md](vitro-quickjs.md) | Whether QuickJS could run button-card's `[[[ … ]]]` JavaScript in Vitro: size on each ABI, time on the S1 Plus, limits, what a template can reach, and how few sample views it would free |
| [vitro-map-web-view.md](vitro-map-web-view.md) | Whether a small web view could draw only the map card inside a native Vitro view: why Home Assistant's own files can't do it, what a page of ours would take, touch, dark mode, the token, and the S1 measurement that decides it |
| [android-ca-roots.md](android-ca-roots.md) | Which CA roots Android 6 and 7.0 lack for GitHub's download hosts (ISRG Root X1), checked against AOSP's stores, and the bundled root that fixes the wake word download and updates there (#456) |
| [intercom-door-video.md](intercom-door-video.md) | Why a Dahua VTO2211G-P rang with sound but no picture, and how to receive fragmented H.264 from a station that omits its format parameters |
| [intercom-panel-calls.md](intercom-panel-calls.md) | Calls between panels with no SIP server (#2289): what baresip 4.14.0 allows for custom headers and SDP, the two pinned patches (headers on the 200 OK, a `call_sdp()` getter) and the host test that proves them, DTLS fingerprint enforcement, and how panels find and trust each other (Home Assistant's ESPHome entities, DNS-SD, pairing by hand) |
| [sip-intercom-baresip.md](sip-intercom-baresip.md) | The SIP intercom shard's spike (#940): baresip and re built with the NDK for armeabi-v7a, arm64-v8a and x86_64 from hash-pinned sources, with OpenSSL 3.5 and Opus and no GPL or LGPL; stripped sizes; one API 26 build with AAudio's API 28 calls linked weak; registration and calls both ways through Asterisk, Opus and G.711, over AAudio on an API 34 emulator and OpenSL ES on API 26; why baresip must be told when the network changes; what door stations send (H.264), Android's own codecs instead of FFmpeg for video both ways, and three pinned fixes to how baresip starts, stops and hears a stream; and what the shard needs from Core's microphone claim |
| [gecko-turn.md](gecko-turn.md) | Gecko won't use a TURN server at a loopback IP or a relayed candidate on loopback (Chrome does): why the S1 never connected to Clarity's WebRTC camera, and the fix (#202) |
| [ha-esphome-media-players.md](ha-esphome-media-players.md) | How a panel follows and controls any media player over ESPHome alone, why an attribute that goes away needs asking about before Home Assistant 2026.12, and how old a position really is |
| [ha-esphome-actions-events.md](ha-esphome-actions-events.md) | What a notification can carry over ESPHome each way: why `notify` takes one JSON `data` argument, and why a tapped button goes to HA as a bus event, not an event entity (#118) |
| [ha-esphome-camera-availability.md](ha-esphome-camera-availability.md) | Why HA showed the panel's ESPHome camera as unavailable after a restart (an entity comes back only with its own state, and a camera's state is an image), and the empty image on subscribe that fixes it |
| [camera-presence.md](camera-presence.md) | Which detector wakes the screen from a camera: ML Kit and a person model weighed, then the maintainer's lighting-insensitive motion detector chosen (#117) |
| [onvif-rtsp.md](onvif-rtsp.md) | What HA's ONVIF integration and UniFi Protect need from a camera, the libraries weighed, the maintainer's tested RTSP and ONVIF server that Glassworks ports, and HA's pull loop on a refused sign-in, with a lab to rerun it (#117) |
| [kiln-gpl-code.md](kiln-gpl-code.md) | Which code in Kiln's MIT page comes from GPL projects: sunxi-tools in `kiln/packages/fel`, Magisk in `kiln/packages/bootpatch`, checked word by word and against the live site, with the options (open, a maintainer decision) |
| [kiln-cleanroom/](kiln-cleanroom/README.md) | The clean-room rewrite of Kiln's GPL-derived FEL and boot patch code (#355): the rules, a behaviour spec for each package, and the black-box test vectors |
| [pane-blueprints.md](pane-blueprints.md) | How a pane's blueprints reach Home Assistant without the panel writing to it: HA's admin-only blueprint API, the import and list links, the name an import gets, and HA's own check of the four blueprints, with a script to rerun it |
| [legacy-engine.md](legacy-engine.md) | The frozen GeckoView 144 on Android 6–7 (API 23–25): what runs, the API diff against 159, APK size per ABI, and the lockdown to the panel's Home Assistant, verified on emulators and the Mirror; the legacy build of the app starts on the Mirror and loads the dashboard (2026-11-17) (#198) |
| [setup-hotspot-portal-and-name.md](setup-hotspot-portal-and-name.md) | The setup hotspot (#197): what a captive portal and a `Glassworks` network name would take on the S1 (root), generic Android and the Mirror. Read from AOSP and Android's reference, and the S1 run of 2026-11-16 |
| [magisk-modules.md](magisk-modules.md) | Why Magisk loaded no module on our panels (no busybox in `/data/adb/magisk`, which the Magisk app puts there), read from Magisk v31.1 and AOSP's init, and the fix in the S1's boot image: init copies Magisk's own busybox at `post-fs-data`, before Magisk checks |
| [frame-agent-shutdown.md](frame-agent-shutdown.md) | Releasing Glassworks `/data` bind mounts and stopping confirmed `magiskd` daemons in the shared frame agent on `SIGTERM` (#4546 A1): AOSP 8.1/10/11 shutdown timing, Magisk v31.1 blocked-`SIGTERM` finding, XL 5/5 + final-commit verification (shutdown 6.79 s → 2.51 s, total ready 42.1 s → 37.4 s, 0 ext4 recoveries), S1 3-restart verification (handler ran once, request to new kernel 10.9 s vs. 13.5 / 13.4 s, `/cache` and `/data` unmount/recovery not visible on the S1), NSPanel Pro 120 Magisk-path lookup, `ov_apply` replaced/`//deleted` overlays, and S1 `glassworks_adbd_auth` / radio notes |
| [s1-boot-writer.md](s1-boot-writer.md) | Putting the frame loader into a 0.4.3 S1's own boot image over the air (#139 route 2): one copy of the FEL patch on host and panel (byte-identical, verified), why Magisk's `boot_patch.sh` runs with `BOOTMODE=true` on a live panel, the guards, the restore, and what the off-device tests cover |
| [ci-emulator-api34.md](ci-emulator-api34.md) | Why `conformance (API 34)` died mid-test: qemu segfaults under `swiftshader_indirect`, and the permission dialog paused MainActivity. Core dumps, the dead ends (memory, rotation) and the pass rates before and after |
| [lineageos-frame-updates.md](lineageos-frame-updates.md) | A frame on official LineageOS: finding its OS updates from LineageOS's own server, showing and installing them from Home Assistant (device owner), and keeping our boot animation through `addon.d`. Read from LineageOS 22.2 source, untested |
| [art-start-path.md](art-start-path.md) | Why the S1 interpreted the app and verified 136 of its classes again at every cold start: Kotlin's interface-default bridges and newer APIs that Android 10's verifier soft-fails, the baseline profile of the start path, and how each install path gets it compiled (ProfileInstaller, a `.dm`, root), verified on an API 29 emulator and the S1; the root update service compiles after every update, verified on the S1 through the service (the off switch through it and a voice reply during a compile untested) |
| [gecko-live-secure-hosts.md](gecko-live-secure-hosts.md) | Gecko takes a new `dom.securecontext.allowlist` while it runs, for pages loaded after it: no restart for a new Home Assistant address. On the user branch it stays in the profile and outranks the prefs file at every later start; on the default branch nothing stays (GeckoView 159, emulator, #1878) |
| [gecko-hidden-tab-memory.md](gecko-hidden-tab-memory.md) | Why the S1's page process grew to 1.4 GB behind another app: GeckoView hides a backgrounded page itself, but a page reopened in the background stayed shown (fixed); the page still grows while hidden, and the panel plan to find where (read from the S1's log, GeckoView 159/144 and HA's frontend, #829) |
| [airplay2.md](airplay2.md) | AirPlay 2 audio without FairPlay code or GPL: the receiver's steps, the licence map, why `/fp-setup` still needs replies from a real FairPlay server, our attempt to record them from receivers on the LAN (blocked so far: every one needs a one-time pairing or has no fp-setup), PTP on UDP 319/320, and the build plan |
| [airplay-dacp.md](airplay-dacp.md) | Pausing and skipping an AirPlay 1 sender from the panel (DACP): the `DACP-ID` and `Active-Remote` headers (verified against pyatv), the `_dacp._tcp` lookup and the `/ctrl-int/1/` commands (verified with an iPhone on the Shelly XL), why the token goes only to the sender's own address (as in shairport-sync), why `pause` and `play` by name beat the toggle |
| [sonoff-nspanel-pro-86-bringup.md](sonoff-nspanel-pro-86-bringup.md) | Phase 0 pre-hardware recon for the SONOFF NSPanel Pro 86 (`NSPanel86PW`/`NSPanel86PB`, FCC `2APN5NSPANELPRO`): PX30, 2 GB RAM, Android 8.1 `userdebug`, 480×480, EFR32MG21 Zigbee, no relays, differences vs. our beta NSPanel Pro 120, and Day-1 runbook (read, untested) |
| [sonoff-nspanel-pro-gen2-bringup.md](sonoff-nspanel-pro-gen2-bringup.md) | Phase 0 pre-hardware recon for the SONOFF NSPanel Pro Gen2 (`NSPanel86PB-Relay`/`NSPanel86PW-Relay`): PX30-S (`rk3326`), 2 GB RAM, 32 GB eMMC, Android 11 `userdebug` (unlocked/permissive/`su`), 480×480, dual 5 A relays (`/sys/class/st_relay`), EFR32MG24 radio, `ps_stk3acx` ranged proximity, brightness flicker quirk, and Day-1 runbook (read, untested) |

### Aqara S1 Plus ([`frames/aqara-s1-plus/`](../../frames/aqara-s1-plus/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/aqara-s1-plus/research/hardware.md) | Board, SoC, FEL button, the 3-pin UART console and an ESP32-S3 as the adapter |
| [boot-log.md](../../frames/aqara-s1-plus/research/boot-log.md) | Annotated stock boot log: BOOT0 DRAM bring-up, secure-boot state, partitions |
| [findings.md](../../frames/aqara-s1-plus/research/findings.md) | Root, SELinux, AVB, partitions, USB/adb defaults; why there is no button-free USB entry |
| [fel.md](../../frames/aqara-s1-plus/research/fel.md) | Mainline U-Boot from FEL: the A133 DDR4 fix, CPU clock, chunked uploads, fastboot |
| [root.md](../../frames/aqara-s1-plus/research/root.md) | Persistent root with Magisk, the root helper, first-boot adb provisioning, `fel-install.sh` |
| [adb-keys.md](../../frames/aqara-s1-plus/research/adb-keys.md) | Why the S1 never asks for an adb key: its adbd lets in any key, despite `ro.adb.secure=1` (verified on a panel, 2026-11-28). Also Android 10's 7-day key timeout, which deletes `adb_keys` (read from AOSP `android10-release`), and the frame agent's answer to "Allow USB debugging?" |
| [web-installer.md](../../frames/aqara-s1-plus/research/web-installer.md) | The WebUSB installer's design spec: FEL port, fastboot, byte-exact boot patch, per-OS setup |
| [screen-policy.md](../../frames/aqara-s1-plus/research/screen-policy.md) | Why the panel turned its screen off (Aqara's DND night rule) and what replaced it |
| [system-dialogs.md](../../frames/aqara-s1-plus/research/system-dialogs.md) | Why the buttons of Android's dialogs were white on white (Aqara's accent color overlay) and the setting that makes them readable |
| [debloat.md](../../frames/aqara-s1-plus/research/debloat.md) | Aqara's packages, the reversible de-bloat, and the cloud daemon and its Wi-Fi watchdog |
| [aqara-egress.md](../../frames/aqara-s1-plus/research/aqara-egress.md) | Everything on the S1 that sends data to Aqara (SensorsData in LumiSettings, the gateway daemons), and the frame agent's block |
| [bases.md](../../frames/aqara-s1-plus/research/bases.md) | Which wall bases exist, how the panel talks to them, the kiosk's driver |
| [base-protocol.md](../../frames/aqara-s1-plus/research/base-protocol.md) | The wall base UART protocol, with the emulator proof against Aqara's own tool |
| [zigbee2mqtt.md](../../frames/aqara-s1-plus/research/zigbee2mqtt.md) | Zigbee2MQTT on the stock radio: Silicon Labs' zigbeed 8.2.2 on Aqara's RCP, panel tests, licences |
| [rcp-firmware.md](../../frames/aqara-s1-plus/research/rcp-firmware.md) | Could a newer multiprotocol RCP be built for this MG21? CPC protocol, tooling, board config |
| [framework-restart.md](../../frames/aqara-s1-plus/research/framework-restart.md) | Android 10's ActivityManager breaking during fast kiosk restarts, and `system_server` restarting; the likely (untested) cause of the panel "dropping off USB" |
| [boot-animation.md](../../frames/aqara-s1-plus/research/boot-animation.md) | What Android 10's boot animation and the 32 MiB boot image allow: texture caching, trim, the size budget, and what was cut from the #63 design |
| [wlan-page.md](../../frames/aqara-s1-plus/research/wlan-page.md) | Aqara's WLAN page forgets every saved Wi-Fi network but the connected one as it opens |
| [idle-cpu.md](../../frames/aqara-s1-plus/research/idle-cpu.md) | Why the kiosk uses ~40% of a core at idle: the wake word's embedding model, per-thread numbers, and the options (#105) |
| [webrtc-camera.md](../../frames/aqara-s1-plus/research/webrtc-camera.md) | A real camera over WebRTC in GeckoView on the S1: it plays, very likely with software decoding (Gecko's FFmpeg) where HLS gets the hardware decoder (#202) |
| [bluetooth.md](../../frames/aqara-s1-plus/research/bluetooth.md) | The panel's Bluetooth (RTL8821CS, shared with Wi-Fi), Android 10's scan rules from AOSP, and what HA needs from an ESPHome Bluetooth proxy (#121) |
| [view-open.md](../../frames/aqara-s1-plus/research/view-open.md) | Where typical's 4.7 s view open goes: HA's JavaScript on one Gecko thread at 1.5 GHz; the app candidates tried on the panel (none helped), and what's left upstream (#244) |
| [install-crash-loop.md](../../frames/aqara-s1-plus/research/install-crash-loop.md) | Why the kiosk crash-looped after installs: Android 10's ActivityManager LRU bug (one step per kiosk force-stop), not dex2oat; the netwatch check that restarts the framework (#248) |
| [frame-loader.md](../../frames/aqara-s1-plus/research/frame-loader.md) | Frame updates on the S1 (#139, #528): `/data` at `post-fs-data`, fixed service slots, the frame bundle and its names, and a Kiln update without opening the panel through the stock U-Boot's fastboot (read, panel tests pending) |
| [loader-keys-upgrade.md](../../frames/aqara-s1-plus/research/loader-keys-upgrade.md) | Moving a loader S1's boot image to hybrid Ed25519 + SLH-DSA signatures over the air (#1430 step 4): the boot writer's keys mode, carrying the loaded bundle's SLH-DSA signature, and the `magiskboot cpio` swap against a fresh patch (off-device; panel run pending) |

### lululemon Studio Mirror ([`frames/lululemon-mirror/`](../../frames/lululemon-mirror/README.md#research-notes))

| File | What's in it |
|---|---|
| [mirror-android.md](../../frames/lululemon-mirror/research/mirror-android.md) | Can the lululemon Mirror run Android 8+ for the current GeckoView? The signed boot image blocks it; the kexec idea, the paths, blobs and read-only probes (desk research, #39) |
| [revisions.md](../../frames/lululemon-mirror/research/revisions.md) | Why the original installer requires Qualcomm MSM8916 and screen size alone can't identify the board |
| [mirror-abis.md](../../frames/lululemon-mirror/research/mirror-abis.md) | Which ABIs the Mirror's userspace runs: 64-bit in the community image, stock untested (#98) |
| [home-app.md](../../frames/lululemon-mirror/research/home-app.md) | How adb without root makes S1 Kiosk the Mirror's home screen on Android 6: no `cmd`, so Android's chooser and an Always tap (read-only probes, 2026-11-15) |
| [image-patch.md](../../frames/lululemon-mirror/research/image-patch.md) | What Kiln changes in the community system image (the app as a priv-app with its libraries: the S1 Kiosk probe in the 2026-11-16 flash, now the legacy build of Glassworks, which runs on the Mirror since 2026-11-17; the boot animation; `ro.sf.hwrotation` until 2026-11-17, which nothing on the image reads, so the first boot sets `user_rotation=3` instead) and what a fresh userdata needs for Kiln's own adb key; first flashed on a real Mirror on 2026-11-16: boots, takes the adb key; the boot animation rendered sideways (hwrotation doesn't turn it) and the test APK has no home screen (#40) |
| [first-boot.md](../../frames/lululemon-mirror/research/first-boot.md) | How a fresh userdata comes up with nothing to tap: Wi-Fi on with the network saved (wpa_supplicant.conf, PSK only), no screen timeout, no lock screen (`ro.lockscreen.disable.default`), no auto-rotate, through a SettingsProvider overlay in /vendor/overlay; read from AOSP 6.0.1 and the image, verified on the unit 2026-11-16 (#29). A framework overlay (`config_screenBrightnessSettingMinimum` 0, the floor PowerManagerService clamps to; `config_screenBrightnessDark` alone leaves 10/255) so the backlight-off sleep reaches 0: verified on an Android 6 emulator 2026-11-26, untested on the unit |
| [community-image-terms.md](../../frames/lululemon-mirror/research/community-image-terms.md) | May Kiln download and modify the community system image? No licence for its vendor binaries, no CORS; open for the maintainer (#40) |
| [mirror-root.md](../../frames/lululemon-mirror/research/mirror-root.md) | Can we root the Mirror dev unit cheaply and safely? The AOSP `su` route is a dead end (user boot image, enforcing, no `su` domain); a platform test-key app gives uid system / `system_app` with no flash; three `system`-only leads stay open (a custom `.ko`, re-enabling `flash_recovery`, hooking `post_boot.sh`). Nothing flashed (#40) |
| [privileged-app.md](../../frames/lululemon-mirror/research/privileged-app.md) | Does an app in `/system/priv-app` get Android 6's privileged permissions (`INSTALL_PACKAGES`, `REBOOT`, `WRITE_SECURE_SETTINGS`) whatever its key, and keep them after it updates itself? Yes: read from AOSP 6.0.1's `PackageManagerService`, verified on the unit with a probe app (`tools/mirror/probe-app`, 2026-11-16). Whether it can approve a computer's adb key (`MANAGE_USB`, `allowUsbDebugging`): read; `MANAGE_USB` and the `usb` service verified on the unit (read-only); a one-time approval verified on the unit (2026-11-16), and approval on each connection with a shell loop (2026-11-17, #435). The app's own approval (#435) is untested on the unit. Why the setup hotspot needs `WRITE_SETTINGS` on Android 6, which an update can add, and how the Wi-Fi client comes back after it (read 2026-11-19) |
| [adbd-keys.md](../../frames/lululemon-mirror/research/adbd-keys.md) | Why doesn't adbd accept a key from `/data/misc/adb/adb_keys`? The stock lululemon boot's adbd most likely doesn't verify a connection against that file (it defers to the framework, which the Glass Panes image rebuilt to auto-approve one fingerprint). The AOSP 6.0.1 key-loading timing is ruled out and SELinux is ruled out by the policy (every path component is allowed); a malformed key file is narrowed, not ruled out, since the file's bytes weren't read. So the `services.jar` rewrite (#426) is the only lever Kiln has without the boot partition, which it never writes (read/inferred from AOSP source and the pulled policy and log, 2026-11-16, #29) |
| [mirror-memory.md](../../frames/lululemon-mirror/research/mirror-memory.md) | Why Glassworks "crashes" on the Mirror: the lowmemorykiller at memory status critical, not a crash. The memory budget from the Mirror's own logs, why GeckoView 144's GPU process dies when the app leaves the front, and what the app and the image cut, measured on an Android 6 emulator (2026-11-18) |
| [option-c.md](../../frames/lululemon-mirror/research/option-c.md) | Option C: our own Mirror system image from AOSP 6 + CAF, with vendor files taken off the person's Mirror. About 140 vendor files (17 MB) without the camera; adb's shell reads all but 13 daemons; no way is known to read them off a stock Mirror (its adb is untested), so for now it's an upgrade from option A; the build needs a larger runner, and any AOSP image ships GPL programs (rule 4). Read off-device from the image and the unit's policy, 2026-11-18 (#334) |
| [community-root-and-network-adb.md](../../frames/lululemon-mirror/research/community-root-and-network-adb.md) | Two community Mirror projects read for #573. `shihanqu/lululemon-mirror-root` is the `.ko` root from mirror-root.md §4, built: full unconfined root (permissive SELinux) by filling the free `adsprpc.ko` init slot — borrow the method (answers §4, module_layout CRC already matches ours), don't ship the GPL module (rule 4). `jstriblet/lululemon-mirror-network-adb` plants a key + TCP port in a fresh userdata for network adb on a **stock** Mirror (one unit, 1.16.0) — a data point for option-c.md's "can a stock Mirror give adb?" and a cross-check for adbd-keys.md; skip adopting. How each bears on #334/#435/#486/#574/#577 and hard rules 1/4/5. Read, off-device, 2026-11-18 (#573) |
| [stock-firmware-probe.md](../../frames/lululemon-mirror/research/stock-firmware-probe.md) | Live probe of an untouched stock `1.24.0` Mirror using `userdata`-only code execution (`tools/mirror/stock-probe.ts`, `dev.glassworks.stockprobe` over stock's `mirror-<serial>` SoftAP at `192.168.43.1:18765`, zero ADB and zero touch). Explains the `packages.xml` + SoftAP + `FIEMAP` breakthrough; confirms `adbd` rejects `adb_keys`, `/system` has no active `dm-verity`, `FS_IOC_FIEMAP` returns single contiguous physical extents (`init.qcom.post_boot.sh` block 22517 × 20, `build.prop` block 21093 × 2), 443/462 Option C vendor files including camera are readable without root (same 14 `*_exec` daemons denied), and `1.24.0`'s kernel (`3.10.49-perf-g4869d64961b`) shares `pronto_wlan.ko` ABI CRCs (`module_layout=0xa5b7f7dd`) with the dev unit (verified 2026-11-22) |
| [stock-softap.md](../../frames/lululemon-mirror/research/stock-softap.md) | Why stock 1.24.0 keeps opening its `mirror-<serial>` onboarding hotspot with Glassworks in place: `MirrorApService` in system_server drives the `mapd` init service, out of reach of `pm hide` and `ctl.stop`. The in-place patch empties `MirrorApService.systemReady()` (one `return-void`); checked off-device against the real stock `services.jar` with jadx and dexdump, and a reboot with no network keeps the hotspot off on a Mirror (verified 2026-11-25) |
| [second-install-undo.md](../../frames/lululemon-mirror/research/second-install-undo.md) | After installing in place twice, which restore point holds lululemon's own system, how Kiln recognizes what another computer's install wrote, and a test on a real Mirror for anyone who has one (2026-12-31). The maintainer confirmed on 2026-12-31 that this was tested and worked. |
| [stock-inplace-parity.md](../../frames/lululemon-mirror/research/stock-inplace-parity.md) | What Stock-in-place can give that the Glassworks image does, within its limit of changing files only at their size in their own blocks: USB debugging through a one-operand `services.jar` change (`allowUsbDebugging` checks `WRITE_SECURE_SETTINGS`, which adb grants), Glassworks' boot animation as a one-frame still padded to stock's 22,901-byte file, the image's Home Assistant id as a global setting, and the overlay's display defaults over adb. Stock's `bootanimation` reads no `/data/local` path. Checked off-device against the real stock jar (2026-11-25), Mirror run pending |
| [display-sleep-lines.md](../../frames/lululemon-mirror/research/display-sleep-lines.md) | Why the Mirror's screen comes back from Android's display off with lines across it (the TC358775 DSI-to-LVDS bridge loses its rails, `8916_l17`/`l2`, but never gets a reset pulse on unblank), what lululemon's own `com.mirror.services` does instead (backlight 0, display on), and the backlight-only sleep Glassworks uses now; `screen_brightness=0` → `lcd-backlight` 0, black with no lines, 3 of 3 cycles (verified 2026-11-25) |
| [camera-stock.md](../../frames/lululemon-mirror/research/camera-stock.md) | Why Home Assistant got mostly solid green stills and stream from the Mirror's stock Android 6 camera: the pane's fixed 15–15 fps request, which the camera lists but runs broken, plus about a third of sessions starting with no frames; the frame reader in every request slowing a LEGACY stream to 7 fps; bursts of connects crashing `mediaserver`; and the camera reporting its sensor at 0 degrees while it sits at 180 (upside-down stills, a stream on its side). What the camera pane does about each, from the top-rate request to the GPU-turned 720×1280 stream (spike app 2026-11-25, verified on the Mirror 2026-11-26) |
| [stock-wifi-boot.md](../../frames/lululemon-mirror/research/stock-wifi-boot.md) | Why the stock Mirror's Wi-Fi switches itself off for good after a fast boot (Android loads the WCNSS driver before stock's scripts start the Pronto firmware, then writes `wifi_on=0`), why `svc wifi enable` is killed on stock (shell lacks `CHANGE_WIFI_STATE`), and the fix: the app switches Wi-Fi back on after the driver failure, Kiln sets `wifi_on` for the next start (cause and the app's recovery verified 2026-11-25, three reboots; Kiln's `keepWifiOn`, the 0.1 brightness floor and the hotspot wait untested on a Mirror) |
| [improv-ble-disconnect.md](../../frames/lululemon-mirror/research/improv-ble-disconnect.md) | Why Improv over Bluetooth on the Mirror (Android 6) never finished in Home Assistant: the legacy advertisement's restart on each state change dropped the connected client ~270 ms after PROVISIONING, so the Wi-Fi result never arrived. Reproduced from a Mac with HA's own `py-improv-ble-client`; holding the restart while a client is connected delivers the result in 5.7 s (`libs/improv` 0.2.1, verified 2026-11-25) |
| [gatt-handles-android6.md](../../frames/lululemon-mirror/research/gatt-handles-android6.md) | Why Home Assistant saw one service with one characteristic through the Mirror's *Listen and connect*: on Android 6 a GATT instance id is 0 for nearly every attribute, not its handle, so they all collided. The library numbers them itself below Android 7 (#987); the fix is unit-tested only |

### lululemon Studio Mirror 1.1 ([`frames/lululemon-mirror-1.1/`](../../frames/lululemon-mirror-1.1/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/lululemon-mirror-1.1/research/hardware.md) | Verified `A53_UART` (1.8 V) stock U-Boot entry, full eMMC/`boot0`/`boot1` backups, locked WebUSB fastboot RAM staging, and live RAM-only Magisk v31.1 (`arm64-v8a`, `u:r:magisk:s0`) + stock `vendor.keymaster-3-0-software` + authorized WebUSB ADB boot (`sys.boot_completed=1`, SELinux Enforcing, `/dev/block/ram0` `/data` leaving `mmcblk2p9` untouched) plus full live hardware recon (verified, 2026-12-12) |
| [stock-android.md](../../frames/lululemon-mirror-1.1/research/stock-android.md) | Offline `super.img` recon: slot parity (`product_b` missing `AVBf` footer), `co.mirror.elevator` + `com.mirror.services` (`KioskController`) kiosk enforcer, unmodified AOSP `adbd`/`AdbDebuggingManager`, and `/product/media/bootanimation.zip` + `framework-res` RRO branding targets (read, 2026-12-12) |
| [undo.md](../../frames/lululemon-mirror-1.1/research/undo.md) | Why Undo has to erase the start of `userdata` before it restores the U-Boot environment and `boot_b`, what a stop at each step leaves, and how to clear a waiting recovery request in `misc` (Undo worked on a real Mirror, 2026-12-30; single steps and power cuts only on a simulated one) |

### Amazon Fire Tablet ([`frames/amazon-fire-tablet/`](../../frames/amazon-fire-tablet/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/amazon-fire-tablet/research/hardware.md) | Phase 0 hardware and Fire OS ADB research for Amazon Fire HD 8 (10th/12th gen: `KFONWI`, `KFRAWI`, `KFRAPWI`, `KFRASWI`) and Fire HD 10 (9th/11th/13th gen: `KFMAWI`, `KFTRWI`, `KFTRPWI`, `KFTUWI`): Fire OS 7/8 model matrix, 32-bit vs 64-bit userspace ABI split, Fire OS 7.3.2.2+ and 8.3.1.9+ protected package lockouts (`com.amazon.firelauncher`, `com.amazon.kindle.kso`, OTA updaters), reversible ADB tweak & Undo safety design, USB `0x1949` driver notes, and real-hardware verification checklist (read, untested) |

### Apolosign Digital Calendar ([`frames/apolosign-calendar/`](../../frames/apolosign-calendar/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/apolosign-calendar/research/hardware.md) | Phase 0 hardware research for the Apolosign 15.6", 21.5", and 27" Digital Calendar family (`FA1569T`/`FA158AT`/`WF1589T`, `FA2169T`/`WF2189T`, `FA2769T`/`FA2769T4K`): RK3576, 4 GB RAM, 64 GB storage, Google EDLA-certified Android 15–16, zero-collision Play Console device codenames, live 21.5" owner logs (no camera, no battery, ambient light sensor, RK3576 mic HAL noise gate, `com.elclcd.screensaver` overlay), and Day-1 verification checklist (read, untested) |

### Meta Portal ([`frames/meta-portal/`](../../frames/meta-portal/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/meta-portal/research/hardware.md) | Phase 0 hardware research for Meta Portal models (corded 8" Mini `atlas`, 10" 2nd gen `omni` WD50JM & 1st gen `aloha`, Portal+ 14" `cipher` & 15.6" `ohana`, and battery-powered Portal Go `terry` / `TN49KC`): stock Android 9–10 ADB Enabled quirks (USB-C rubber cover on Portal Go, identical on/off toggle, resets on reboot, locked Qualcomm AVB), Portal+ `com.millennium` mic hold & tilting arm, Portal Go battery/dock behavior, reversible Home-saving USB install, and real-device verification checklist (untested) |

### Dahua VTH5341G-W ([`frames/dahua-vth5341g/`](../../frames/dahua-vth5341g/README.md))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/dahua-vth5341g/research/hardware.md) | Full Day-1 hardware bring-up on the PX30-based Dahua `DHI-VTH5341G-W` (`V4.400.0000003.0.R`, 1024×600 PoE + Wi-Fi Android 8.1): `TP1`↔`TP2` MaskROM entry (`2207:330d`), unmodified `rkbin` `px30_ddr_333MHz_v2.12.bin` + `px30_usbplug_v1.42.bin` `ResetDevice(6)` RAM handoff into stock U-Boot RockUSB Loader (no 32 MiB read wall, U-Boot never modified), verified stock backups, Magisk v31.1 + reversible `.replace` debloat of all 22 stock Dahua APKs and 8 native daemons, `rmmod lamydriver` + standard `/sys/class/gpio` wired I/O (outputs `gpio13`/`17`, 8 alarm inputs `gpio99`–`111`, SARADC CH1 tamper), and software `adb reboot loader` Undo (verified, 2026-12-26) |

### Generic Android ([`frames/generic-android/`](../../frames/generic-android/README.md))

| Note | Question |
|---|---|
| [device-admin-undo.md](../../frames/generic-android/research/device-admin-undo.md) | Why Undo couldn't uninstall the app while its device admin was on, and who can turn it off: the app itself when it's asked twice, or someone in Settings; adb's `dpm` can't (verified on Android 6.0 and 8.0 emulators, 2027-01-01; read in AOSP for 6 to 16) |
| [kiln-install.md](../../frames/generic-android/research/kiln-install.md) | Which adb commands install Glassworks, grant it what it needs and set the home screen on Android 6, 7 and 8+, and what tells Kiln a device's brand before USB debugging is on (read, untested on a device, #403) |
| [screen-lock.md](../../frames/generic-android/research/screen-lock.md) | Which adb command tells Kiln, without root, that a device has a PIN, pattern or password: `dumpsys lock_settings` (verified on Android 8.0, 11 and 15 emulators, 2026-11-18, #522) |

### Google Pixel Tablet ([`frames/google-pixel-tablet/`](../../frames/google-pixel-tablet/README.md#research-notes))

| Note | Question |
|---|---|
| [window-layers.md](../../frames/google-pixel-tablet/research/window-layers.md) | Which SurfaceFlinger layer holds an app window's frames on Android 17: the ViewRootImpl's `VRI-<package>/<activity>#n`, not the window's own layer, and how Clarity reads Vitro's frames there (verified on the Pixel Tablet, 2026-11-26) |

### SONOFF NSPanel Pro 120 ([`frames/sonoff-nspanel-pro-120/`](../../frames/sonoff-nspanel-pro-120/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/sonoff-nspanel-pro-120/research/hardware.md) | What the NSPanel Pro 120 is (RK3326-S, Android 8.1 `userdebug`, internal micro-USB only, `UBOOT`/`RST` pads, no relays fitted), the entry points ranked to keep Sonoff's updates, and the bench log: Loader through the `UBOOT` pad, the 32 MiB read wall, the legacy `LOADER` U-Boot read offline (unsigned, SHA-256 + Rockchip CRC-32), and the Copy-A-only patch that lifts the wall, verified on the unit |
| [firmware-4x.md](../../frames/sonoff-nspanel-pro-120/research/firmware-4x.md) | Stock 4.5.3 and the 4.10.0 update: SONOFF's app downloads updates by itself, the update stops at its `boot` check over a Kiln install, 4.10.0's U-Boot patches like 4.5.3's, Zigbee now runs inside SONOFF's app (EZSP v14 / EmberZNet 8.0.2), the radio firmware and its UART pins, and SONOFF's unprompted root daemon |
| [thread-rcp.md](../../frames/sonoff-nspanel-pro-120/research/thread-rcp.md) | Can the SM-044 run Thread and return to Zigbee? Stock pinout, two offline OpenThread RCP builds, Android OTBR and an untested recovery plan for 4.5.3 |
| [transparent-region-walks.md](../../frames/sonoff-nspanel-pro-120/research/transparent-region-walks.md) | Why every layout walked the whole view tree while the heavy dashboard opened (#2800): the video overlay's hidden SurfaceView, which Android never forgets once attached. The view-tree and SurfaceFlinger dumps, the framework lines, and base-against-fix profiles: the walk was 52% of `performTraversals`, and the fix blocks the main thread about 15% less |

### Shelly Wall Display X1i ([`frames/shelly-wall-display-x1i/`](../../frames/shelly-wall-display-x1i/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/shelly-wall-display-x1i/research/hardware.md) | Day-1 bench bring-up on the RK3326-based Shelly Wall Display X1i (`SAWD-6A1XX10EU0`, codename `Cally`): rear pinhole RockUSB Loader (`2207:330d`), unsigned dual-copy legacy `LOADER` U-Boot with 32 MiB read wall lifted by `@glassworks/rockusb`, verified full stock backup + restore, Stargate 2.7.1 Device Owner guard, and hardware interface inventory (active-high `/sys/class/strelay/relay1..2`, inverted proximity, `event5` `KEY_F11`/`KEY_F12`, `/dev/ttyS5`, upright 720×720 RSCE splash, FBE `/data`) (verified, 2026-12-20) |

### Shelly Wall Display X2i ([`frames/shelly-wall-display-x2i/`](../../frames/shelly-wall-display-x2i/README.md#research-notes))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/shelly-wall-display-x2i/research/hardware.md) | Day-1 bench bring-up on the RK3326-S Shelly Wall Display X2i (`SAWD-5A1XX10EU0`, codename `Jenna`): bottom pinhole `G` = hardware `nRESET` dead end, `adb reboot loader` entry (while `adb reboot bootloader` enters locked U-Boot Fastboot), unsigned dual-copy legacy `LOADER` U-Boot with 32 MiB read wall lifted by `@glassworks/rockusb` + `autoLoader`, verified stock backup + U-Boot restore, cold-boot `DOWN` pin (`SARADC CH1`, 1420–1520 mV → `rockusb 0 mmc 0`) Loader path verified with a 220 kΩ resistor and full Kiln WebUSB install (2026-12-27), 4-orientation `RSCE` boot logos, `Jenna-Security` `/odm` OTA audit, and hardware inventory (2 GB RAM + 1 GB zram, 1440×720 + `gs_msa311` accelerometer, active-high dual relays, inverted STK3A5x proximity) (verified, 2026-12-25 / 2026-12-27) |

### Shelly Wall Display XL ([`frames/shelly-wall-display-xl/`](../../frames/shelly-wall-display-xl/))

| File | What's in it |
|---|---|
| [hardware.md](../../frames/shelly-wall-display-xl/research/hardware.md) | Day-1 bring-up on the RK3566-based Wall Display XL: identity, display, storage and exposed Android nodes over adb; a cold, button-only entry into Rockchip's RockUSB Loader; the 32 MiB read wall Shelly's own U-Boot adds on top of stock RockUSB; and the dual-copy FIT image that makes a one-instruction, non-bricking patch to one copy remove it, proven and then reversed on a real panel |
| [hardware-interfaces.md](../../frames/shelly-wall-display-xl/research/hardware-interfaces.md) | Which nodes drive the Wall Display XL's latching mains relay (inverted: `0` is on), backlight, bezel buttons, radar, light and temperature sensors, speakers, microphones and radio, read from the stock firmware's init scripts, Shelly's launcher and the kernel device tree; why `/dev/ttyS5` is ruled out on this model; and a boot image with no dm-verity, no file encryption and `vbmeta` verification already disabled (read, with live `adb` cross-checks, 2026-11-30) |
| [room-light.md](../../frames/shelly-wall-display-xl/research/room-light.md) | Why the XL can wait for a light change at startup and how to check its current reading |
| [rsce-splash.md](../../frames/shelly-wall-display-xl/research/rsce-splash.md) | Where the Wall Display XL's power-on logo lives: `logo.bmp` and `logo_kernel.bmp` in Rockchip's `RSCE` resource container in `boot.img`'s `second` section, each file SHA-1-digested and checked by U-Boot; the stock 720×720 8-bit RLE8 format, the 800×1280 portrait panel, and a byte-identical offline rebuild with Glassworks logos (read, 2026-11-30, untested on a panel) |

User-facing guides stay one level up, in [docs/](../README.md).

### Ground rules for these notes

- No device-unique values: no serials, MACs, EUI64s, keys or PAN IDs. They are redacted wherever
  a log contained them.
- No Aqara binaries or firmware in the repository. Backups and dumps stay off-repo.
- Every claim is something we ran or read. Where something is untested, the note says so.
