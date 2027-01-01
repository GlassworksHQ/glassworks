<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-glassworks-on-dark.svg">
      <img alt="Glassworks: the open core for Home Assistant wall panels" src="https://www.glassworks.dev/brand/banner-glassworks-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Glassworks</h1>

<p align="center">
  <b>The open core for Home Assistant wall panels and Android tablets</b><br>
  Turn any Android 6+ tablet or supported locked wall panel into a local ESPHome device running your real Home Assistant dashboard, voice assistant, music &amp; video player, sensors, and radios.
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-stable-on-dark.svg">
    <img alt="Status: stable" src="https://www.glassworks.dev/brand/badge-status-stable-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://discord.gg/hHpf77fBMj">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="site/public/brand/badge-discord-on-dark.svg">
      <img alt="Community: Discord" src="site/public/brand/badge-discord-on-light.svg" height="30">
    </picture>
  </a>
  <a href="https://app.tolgee.io/projects/37243/community">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="site/public/brand/badge-translate-on-dark.svg">
      <img alt="Translate on Tolgee" src="site/public/brand/badge-translate-on-light.svg" height="30">
    </picture>
  </a>
</p>

<p align="center">
  <a href="https://www.glassworks.dev">Website</a> ·
  <a href="https://kiln.glassworks.dev">Install with Kiln</a> ·
  <a href="frames/generic-android/README.md">Android Tablet Guide &amp; Obtainium</a> ·
  <a href="https://www.glassworks.dev/vitro">Vitro</a> ·
  <a href="https://www.glassworks.dev/blueprints#vitro-check">Vitro YAML Checker</a> ·
  <a href="docs/README.md">Docs</a>
</p>

---

Glassworks turns an Android tablet or dedicated wall panel into a clean, local Home Assistant device. Home Assistant stays the brain (your dashboards, automations, and single source of truth), while Glassworks hands it the screen, microphones, speaker, sensors, and radios as one native ESPHome device. Nothing gets installed in Home Assistant: no custom integration, no companion server, no cloud service, and no Glassworks account. Core is **MPL-2.0**; standalone libraries and frame apps are **MIT**.

New here? Read the **[Getting started guide](docs/getting-started.md)** or browse the full docs at **[glassworks.dev/docs](https://www.glassworks.dev/docs)**.

## Quick start

Pick your hardware:

- **Any Android 6+ tablet (no root, 60 seconds):** Open **[Kiln for Android →](https://kiln.glassworks.dev/android)** to install over USB or download the right APK straight from your browser, use 1-tap Obtainium from **[Glassworks for Generic Android](frames/generic-android/README.md)** (Android 8+ standard build, plus a dedicated Android 6–7 legacy build for older tablets), or on Android 8+ join the **Google Play closed beta** ([testers group](https://groups.google.com/g/glassworks-testers), [opt in](https://play.google.com/apps/testing/dev.glassworks.play), [install](https://play.google.com/store/apps/details?id=dev.glassworks.play)). If Android 8+ asks how you’ll use Glassworks, choose **Wall panel** for ESPHome, voice and sensors or **Pocket** to open your dashboards as an app. Sign in to Home Assistant and choose your starting dashboard. The UI supports English plus eight draft translations (German, French, Spanish, Italian, Brazilian Portuguese, Dutch, Polish, and Swedish).
- **Supported locked wall panels (browser installer, no CLI):** Plug in over USB and open **[Kiln →](https://kiln.glassworks.dev)** in Chrome or Edge. On most panels, Kiln saves the stock firmware first and checks each write by reading it back. What you can restore depends on your model, so read its page before you start. On the original lululemon Studio Mirror, the full image permanently replaces stock software. [Installing on stock software](frames/lululemon-mirror/README.md#keeping-lululemons-system) erases app data before Kiln saves a system restore point. *(This repository began as **S1 Unleashed** on the [Aqara Panel Hub S1 Plus](frames/aqara-s1-plus/README.md); see [Supported frames](#supported-frames) for every panel.)*

Already running Glassworks? New releases appear automatically in Home Assistant under *Settings → Updates*.

Aqara S1 Plus quick links:
<a id="install"></a><a id="what-you-need"></a><a id="the-web-installer-recommended"></a><a id="the-command-line"></a>[Install](frames/aqara-s1-plus/README.md#install) ·
<a id="why"></a><a id="what-you-get"></a>[Features](frames/aqara-s1-plus/README.md#what-you-get) ·
<a id="status"></a>[Status](frames/aqara-s1-plus/README.md#status) ·
<a id="the-radio"></a>[Radio](frames/aqara-s1-plus/README.md#the-radio) ·
<a id="updates"></a>[Updates](frames/aqara-s1-plus/README.md#updates) ·
<a id="known-issues"></a>[Known issues](frames/aqara-s1-plus/README.md#known-issues) ·
<a id="undo-and-safety"></a>[Undo &amp; safety](frames/aqara-s1-plus/README.md#undo-and-safety) ·
<a id="supported-hardware"></a>[Supported hardware](frames/aqara-s1-plus/README.md#supported-hardware) ·
<a id="faq"></a>[FAQ](frames/aqara-s1-plus/README.md#faq)

## Vitro (Beta) for your Home Assistant dashboard

<p align="center">
  <a href="docs/vitro.md">
    <img alt="Vitro headline improvements on the Aqara S1 Plus: Clarity grade D to A+ premium, 17x faster to use (41.9 s to 2.4 s), 2.5x smoother scroll (58 fps page and screen vs. about 23 fps on screen and 3.6 fps page redraws), and 74% less RAM (1,039 MB to 269 MB at idle)" src="site/blog/2026-12-10-vitro/headline-stats.webp" width="760">
  </a>
</p>

**Vitro** (available during setup and in *Settings → Home Assistant & dashboard*) is a native Android rendering engine for the **Home Assistant dashboard you already built**. It connects straight to Home Assistant's WebSocket API in Kotlin and draws your real Lovelace dashboard with Android Views and Canvas. Zero rebuilding, zero second dashboard editor, and if every card on a view draws natively, GeckoView never even starts.

- **Real Lovelace coverage, verified by 4,400+ CI parity cases:** Draws Home Assistant's built-in **Home overview (`/home`)**, **81 built-in HA cards** (plus `iframe` in an island), **15 tile features** (including inline), and **34 popular HACS cards** natively (every Mushroom card but the update card, `custom:button-card`, `bar-card`, `clock-weather-card`, `mini-media-player`, `mini-graph-card`, `modern-circular-gauge`, Bubble Card's separator, buttons & pop-ups, `custom:mod-card`, `weather-card`, `swipe-card`, `auto-entities`, `stack-in-card`, `vertical-stack-in-card`, and `layout-card` with its gap and break cards), alongside native WebRTC/HLS/MJPEG cameras, HA themes, custom fonts, and More-Info dialogs.
- **Automatic fallback when needed:** Unrecognized custom cards run in tiny isolated loopback (`127.0.0.1`) GeckoView islands, and views or custom wrappers that need Home Assistant's full frontend hand off cleanly so nothing breaks.
- **Measured on real hardware ([Clarity](docs/clarity.md)):** On the 32-bit Aqara S1 Plus (120-card, 4-camera WebRTC heavy dashboard), Vitro jumps **D → A+ premium** (`41.9 s → 2.4 s` ready to use, `57.9 fps` scroll page & screen vs. `~23 fps` on screen / `3.6 fps` page redraws, `1,039 MB → 269 MB` typical idle RAM). Google Pixel Tablet jumps **B → A+** (`2.24 s → 0.22 s`), Shelly Wall Display XL jumps **D → A+** (`33.8 s → 1.4 s`), and the 930 MB Android 6 lululemon Studio Mirror jumps **E → B** (`230 MB` peak RAM).
- **On the SONOFF NSPanel Pro 120**, Vitro earned [Clarity C](frames/sonoff-nspanel-pro-120/clarity/vitro/report.md). It works well for lights, switches and sensors. On 1.3.0-beta.2, a single live camera missed about 6% of its frames.
- **Check your dashboard first:** [Vitro overview](https://www.glassworks.dev/vitro) · [Vitro compatibility checker (runs 100% locally in your browser)](https://www.glassworks.dev/blueprints#vitro-check) · [Try Vitro guide](docs/vitro.md) · [Engine README & architecture](engines/engine-vitro/README.md) · [`vitro-native-dashboard` agent skill](.agents/skills/vitro-native-dashboard/SKILL.md).

## How Glassworks is organized

Glassworks is built around four core pieces, guided by our [Principles](docs/principles.md):

- **Frames** describe individual hardware devices: their sensors, screen sizes, and install recipes.
- **Panes** are modular features (like voice, music, video, notifications, or a radio) that run on any frame with the required hardware.
- **Engines** draw your Home Assistant dashboard behind a shared [`Engine` contract](docs/engine-contract.md): wall panels start with **Browser** (GeckoView). Pocket starts with **Vitro** (beta), which draws the dashboard natively on Android.
- **Kiln** is the browser-based WebUSB installer that backs up, installs, and restores locked panels without requiring command-line tools.

## Supported frames

<p align="center">
  <a href="https://www.glassworks.dev/frames">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/frames/catalog-on-dark.svg">
      <img alt="Every Glassworks frame and its status, from glassworks.dev/frames" src="https://www.glassworks.dev/frames/catalog-on-light.svg" width="760">
    </picture>
  </a>
</p>

Each device definition lives in `frames/<id>/design/frame.json` (see [the frame format](frames/README.md)) and is showcased with interactive 3D models at [glassworks.dev/frames](https://www.glassworks.dev/frames).

## Available panes

Panes are optional features that a panel can enable or turn off at any time:

- **Assist:** Home Assistant voice assistant with an on-device wake word (microWakeWord, plus custom model URLs) ([guide](docs/voice-and-timers.md)).
- **Timers:** On-screen countdowns and completion chimes for Home Assistant voice timers ([guide](docs/voice-and-timers.md#voice-timers)).
- **Music (Sendspin & AirPlay):** Native Music Assistant playback in sync with your other Sendspin speakers ([Sendspin guide](docs/sendspin.md)), plus AirPlay 1 audio and an optional What's playing card ([AirPlay guide](docs/airplay.md)).
- **Video:** Play video or audio links from Home Assistant (`play_media` ESPHome actions) or cast from a phone over FCast ([guide](docs/video.md)).
- **Notifications:** Rich Home Assistant alerts over your dashboard with camera snapshots, action buttons, chimes, and full-screen or half-screen views ([guide](docs/notifications.md)).
- **Radio:** Exposes a panel's Zigbee/Thread radio (Aqara S1 Plus, SONOFF NSPanel Pro 120 and Gen 2, with [roles depending on the installed agent](docs/esphome.md#entities)) as a Zigbee coordinator, Thread border router, or network repeater ([S1 Plus guide](frames/aqara-s1-plus/docs/radio-guide.md)).
- **Wall base:** Direct local control of the Aqara S1 Plus mains relay base ([entities](docs/esphome.md#wall-base-entities)).
- **Bluetooth proxy:** Forwards nearby BLE sensors to Home Assistant, with optional active GATT connections ([details](docs/esphome.md#bluetooth-proxy)).
- **Camera:** Lighting-invariant on-device motion presence, Home Assistant snapshots, and an opt-in ONVIF/RTSP stream on panels with a camera ([entities](docs/esphome.md#camera-entities)).
- **Time zone:** Preserves the panel's time zone across reboots as an ESPHome entity.
- **Diagnostics:** Reports CPU, temperature, thermal status, memory, storage, Wi-Fi signal, battery, and uptime to Home Assistant ([details](docs/esphome.md#diagnostics)).

Several features also include ready-made Home Assistant [blueprints](docs/blueprints.md) that you can import directly through Home Assistant's built-in blueprint dialog.

Each frame's README lists which panes it supports. If you want to build a new pane, read the [Pane API](pane-api/src/main/java/dev/glassworks/README.md) and [What makes a pane](pane-api/src/main/java/dev/glassworks/README.md#what-makes-a-pane).

## Shards (beta)

Shards are optional, signed add-ons installed on the panel from the **Shards** page (never in Home Assistant), so features that not everyone wants stay out of Core:

- **Photos:** Shows your pictures from Home Assistant media or an Immich album while the screen is idle, with a clock and, from 1.3, [your own dashboard cards on top](shards/photos/README.md#your-dashboard-over-the-photos).
- **Intercom:** Encrypted panel-to-panel voice and video calling with no server to set up, plus SIP door station support with H.264 video both ways. A panel's camera stays off for calls until you turn it on.

Browse official shards at [glassworks.dev/shards](https://www.glassworks.dev/shards) or build your own with the developer-preview SDK ([writing a shard](docs/shards-authoring.md)).

## Kiln installer

Kiln installs Glassworks straight from Chrome or Edge over WebUSB, backing up original partitions first wherever the device allows it and giving every install a built-in way back. On the lululemon Studio Mirror, whose bootloader can't read lululemon's software back, the Glassworks image's way back is the community Glass Panes image, and the install that keeps lululemon's system saves a restore point that puts it back ([details](docs/updates.md#lululemon-studio-mirror)). Launch it at [kiln.glassworks.dev](https://kiln.glassworks.dev), or browse its code and architecture in [`kiln/`](kiln/apps/kiln/README.md). If you prefer working from a terminal, the Aqara S1 Plus also includes a [command-line installer](frames/aqara-s1-plus/README.md#the-command-line).

## Clarity performance grades

**Clarity** is our standardized performance benchmark for wall panels ([docs/clarity.md](docs/clarity.md), [methodology](docs/perf.md)). It loads real Home Assistant dashboards of increasing complexity on a device and assigns a letter grade from **A+** to **E**, showing the largest dashboard size where taps, scrolling, live updates, dialogs, and cameras still feel responsive.

## Documentation

- **[Getting started](docs/getting-started.md):** Quickstart guide from installation to your first dashboard.
- **[Try Vitro](docs/vitro.md):** How the native Android dashboard renderer works, what draws natively, and how to turn it on.
- **[Full docs index](docs/README.md):** User guides, device instructions, developer references, and research notes.
- **[Glassworks Principles](docs/principles.md):** What Glassworks builds, what it avoids, and the design rules behind it.
- **[How we got here](docs/research/README.md):** Engineering and reverse-engineering notes, from the first UART boot log to the browser installer.
- **[CHANGELOG.md](CHANGELOG.md):** Release history and user-facing changes.

## Community & contributing

<p align="center">
  <a href="https://discord.gg/hHpf77fBMj">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="site/public/brand/card-discord-on-dark.svg">
      <img alt="Join the Glassworks Discord community" src="site/public/brand/card-discord-on-light.svg" width="580">
    </picture>
  </a>
</p>

Read [CONTRIBUTING.md](CONTRIBUTING.md) and [Glassworks Principles](docs/principles.md) before proposing a feature. Chat with the community on [Discord](https://discord.gg/hHpf77fBMj), share questions, ideas, and new device bring-up threads in [Discussions](https://github.com/GlassworksHQ/glassworks/discussions), and file bugs or hardware reports as GitHub issues. Report security vulnerabilities privately following [SECURITY.md](SECURITY.md). For other private inquiries, email [hi@glassworks.dev](mailto:hi@glassworks.dev). Everyone participating in this project follows the [code of conduct](CODE_OF_CONDUCT.md).

## Repository layout

| Path | Description |
|---|---|
| `core/` & [`pane-api/`](pane-api/src/main/java/dev/glassworks/README.md) | Glassworks Core (kiosk shell, Manage UI, ESPHome server, settings) and the Pane API contract |
| [`engines/engine-vitro/`](engines/engine-vitro/README.md) | **Vitro**, the native Android Lovelace dashboard renderer (plus `engine-geckoview` and `engine-webview` legacy) |
| `panes/` | Modular panes (Assist, Timers, Sendspin/AirPlay, Video, Camera, Notifications, Bluetooth proxy, Zigbee/Thread, Diagnostics) |
| `libs/` | Standalone MIT protocol libraries (`esphome-api`, `sendspin`, `improv`, `bluetooth-proxy`, `voice`, `raop`, `synced-audio`, `ha-webrtc`, `avtransport`, `urlcast`) |
| [`kiln/`](kiln/apps/kiln/README.md) | Kiln, the browser-based WebUSB installer |
| [`frame-agent/`](frame-agent/README.md) | Shared POSIX/mksh root-side agent core (bundle loader, silent updater, captive portal, overlays, ADB management) |
| [`frames/`](frames/README.md) | Per-device definitions: README, Kiln recipe (`installer/`), design data (`design/frame.json`), and device research |
| [`packages/`](packages/frame-card/README.md) | Shared React and TypeScript packages used by Kiln and glassworks.dev |
| [`site/`](site/README.md) | [glassworks.dev](https://www.glassworks.dev) website, docs portal, and brand asset generator |
| [`frames/aqara-s1-plus/android`](frames/aqara-s1-plus/android/README.md) | Aqara S1 Plus Android kiosk app built on Glassworks Core (`dev.glassworks`) |
| [`frames/generic-android/android`](frames/generic-android/README.md) | Glassworks for Generic Android (`dev.glassworks.generic_android`) and its Android 6–7 legacy build |
| [`frames/aqara-s1-plus/tools/`](frames/aqara-s1-plus/tools/) | S1 Plus command-line installer, U-Boot/FEL tooling, boot patch scripts, and radio helper |
| `tools/` | Shared Clarity benchmark suite, Vitro parity harness, release scripts, APK size checks, and doc validators |
| [`branding/`](branding/glass-tile/README.md) | Boot splash, boot animation, and social preview assets |
| [`docs/`](docs/README.md) | User guides, developer documentation, and [hardware research](docs/research/README.md) |
| [`CHANGELOG.md`](CHANGELOG.md) | Release notes and change history |

## Credits and licenses

Built by [@aguilaair](https://github.com/aguilaair), standing on the open-source work of [linux-sunxi](https://linux-sunxi.org/) (sunxi-tools, U-Boot), [Magisk](https://github.com/topjohnwu/Magisk), [Home Assistant](https://www.home-assistant.io/), [ESPHome](https://esphome.io/), [Music Assistant](https://music-assistant.io/), [OpenThread](https://openthread.io/), [microWakeWord](https://github.com/kahrendt/microWakeWord), [openWakeWord](https://github.com/dscripka/openWakeWord), and [Tango / ya-webadb](https://github.com/yume-chan/ya-webadb).

Code in this repository is licensed under **MIT** ([LICENSE](LICENSE)), except for Glassworks Core (`core/`, `pane-api/`, `engines/` and `panes/`), which is licensed under **MPL-2.0** ([details](pane-api/src/main/java/dev/glassworks/README.md#licence)). The libraries in `libs/`, such as `dev.glassworks.esphome` and `dev.glassworks.improv`, and the apps built on the core are MIT. Third-party dependencies keep their original licenses; see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for the complete list with versions and sources, or open *Open source licenses* in the panel's hidden settings menu (tap the top-left corner five times).

| Component | License | How it is used |
|---|---|---|
| U-Boot (with Allwinner A133 patches) | GPL-2.0-or-later | Built from source in [`frames/aqara-s1-plus/tools/fel/`](frames/aqara-s1-plus/tools/fel); runs from RAM only |
| Magisk v31.1 | GPL-3.0 | Official release APK pinned by SHA-256 (downloaded by the CLI or served by Kiln); [source](https://github.com/topjohnwu/Magisk/tree/v31.1) |
| ot-br-posix (`otbr-agent`, `ot-ctl`) | BSD-3-Clause | Built by [`frames/aqara-s1-plus/tools/radio/`](frames/aqara-s1-plus/tools/radio) |
| cJSON, cpp-httplib (in `otbr-agent`) | MIT | Bundled by ot-br-posix's REST server |
| Silicon Labs `libcpc` and CPC interface | Silicon Labs MSLA, Zlib | Built from Silicon Labs' public source into `otbr-agent` and the radio bundle |
| GNU C library, GCC runtime | LGPL-2.1-or-later, GPL-3.0 with GCC exception | Unmodified runtime libraries from Ubuntu 22.04 for the radio tools |
| Simple Keyboard | Apache-2.0 | Optional on-screen keyboard |
| GeckoView | MPL-2.0 | Embedded browser engine dependency |
| LiteRT (TensorFlow Lite), Media3 ExoPlayer, ZXing | Apache-2.0 | Wake word inference, audio playback, and QR codes |
| TFLite Micro audio frontend, kissfft | Apache-2.0, BSD-3-Clause | Ported to Kotlin for wake word audio feature extraction |
| microWakeWord models | Apache-2.0 | **Not shipped.** Downloaded on demand by the panel |
| Bouncy Castle | MIT-style | ESPHome API Noise encryption |
| Tango (ya-webadb) | MIT | ADB over WebUSB in Kiln |
| Inter | SIL OFL 1.1 | Boot branding typeface, fetched at build time |
| openWakeWord models (legacy fallback) | **CC BY-NC-SA 4.0** | **Not shipped.** Used only if a legacy wake word is selected; non-commercial |

For scope, trademark, and firmware policies, see [docs/legal.md](docs/legal.md).

**Not affiliated with Aqara, Lumi United, lululemon, or Shelly.** Aqara, lululemon, Shelly, and their product names are trademarks of their respective owners and are used here solely to identify compatible hardware. No vendor software is included in this repository.
