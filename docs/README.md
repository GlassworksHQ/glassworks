# Glassworks documentation

New to Glassworks? Start with **[Getting started](getting-started.md)** to install Glassworks on your panel and connect it to Home Assistant.

## User guide

Guides for setting up and using Glassworks every day on any supported panel.

| Guide | What it covers |
|---|---|
| [Getting started](getting-started.md) | What Glassworks is, supported devices, installing with Kiln, first boot, and picking your dashboard |
| [The Manage page](manage.md) | Managing your panel from a browser at `http://<panel>:8099/`: settings, logs, diagnostics, network setup, and managing multiple panels |
| [Voice and timers](voice-and-timers.md) | Using Home Assistant Assist, on-device wake words, on-screen voice timers, announcements, and troubleshooting |
| [Music Assistant (Sendspin)](sendspin.md) | Setting up the native synchronized Music Assistant player |
| [AirPlay](airplay.md) | Using the panel as an AirPlay 1 audio speaker with the optional What's playing card |
| [Notifications](notifications.md) | Sending alerts from Home Assistant with camera pictures, action buttons, sounds, Do not disturb, and full-screen or half-screen views |
| [Video](video.md) | Playing a video or audio link from Home Assistant on the panel, with full-screen video or a compact audio card, and casting to it from a phone |
| [ESPHome entities](esphome.md) | Complete reference for every sensor, switch, control, and action your panel exposes to Home Assistant |
| [Blueprints](blueprints.md) | Ready-made Home Assistant automations for night mode, doorbells, interactive questions, and motion-triggered lights |
| [Updates and restoring stock software](updates.md) | Updating Glassworks from Home Assistant, silent updates, beta channels, and returning to stock firmware |
| [Restore a Rockchip panel by hand](restore-rockusb.md) | Command-line `rkdeveloptool` restore steps, partition addresses, and verification checks when Kiln cannot run |
| [Restore a Mirror 1.1 by hand](restore-mirror-1.1.md) | Untested Linux steps to bring back a lululemon Studio Mirror 1.1 over serial and USB when Kiln cannot run |
| [Clarity performance grades](clarity.md) | What Clarity A+ to E grades mean, what gets tested, and how to read a device's grade |
| [Try Vitro](vitro.md) | Choose Vitro (Beta) during setup, check compatibility and report a card that looks wrong |

## Devices

Device-specific setup instructions, hardware details, and supported features live in each device's folder under [`frames/`](../frames/README.md), and each guide is linked from its device on [glassworks.dev/frames](https://www.glassworks.dev/frames).

<p align="center">
  <a href="https://www.glassworks.dev/frames">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/frames/catalog-on-dark.svg">
      <img alt="Every Glassworks frame and its status, from glassworks.dev/frames" src="https://www.glassworks.dev/frames/catalog-on-light.svg" width="760">
    </picture>
  </a>
</p>

## Developers and hardware makers

Architecture, design philosophy, pane and frame development, standalone libraries, security, and project operations.

| Guide | What it covers |
|---|---|
| [Glassworks Principles](principles.md) | Design philosophy, core rules, and what Glassworks deliberately does not build |
| [Pane API & what makes a pane](../pane-api/src/main/java/dev/glassworks/README.md) | Writing a pane plugin and the criteria for new features |
| [Writing a shard](shards-authoring.md) | Developer-preview SDK for optional, signed add-ons installed on the panel (such as Photos and Intercom) |
| [Shard Studio](shards/studio.md) | A panel in your browser that runs the shard you're writing |
| [Shard checks](shards/checks.md) | What `checkShard` and the marketplace look for |
| [Publishing a shard](shards/marketplace.md) | The community list, and how to get on it |
| [Writing a frame](../frames/README.md) | Defining a new device (`frame.json`, 3D models, recovery animations, and Kiln recipes) |
| [The frame agent](frame-agent.md) | Contract between Glassworks Core and a rooted frame's privileged helper service |
| [S1 Plus radio technical reference](../frames/aqara-s1-plus/docs/radio.md) | Deep-dive technical reference for radio modes, firmware, firewall rules, and the root helper |
| [Local Manage API](manage-api.md) | For scripts and AI agents: asking the owner for a token, reading health and logs, changing settings, and installing updates |
| [MCP Server](mcp.md) | Connecting an MCP client to the panel |
| [Clarity benchmark spec](perf.md) | Full Clarity benchmark specification, scoring rubric, and `tools/perf/run.sh` runner reference |
| [Where Vitro differs on purpose](vitro-differences.md) | The places where Vitro deliberately doesn't do what Home Assistant's page does, and why |
| [Kiln web installer](../kiln/apps/kiln/README.md) | Architecture and development guide for the WebUSB installer |
| [Kiln design prototypes](design/kiln/README.md) | Screen prototypes and data-driven recovery-mode animations |
| [Adding a community image to Kiln](kiln-images.md) | Recipe format, safety steps, review process, and `?image=` links |
| [Panel secrets and security](secrets.md) | How credentials and keys are sealed with the Android Keystore, and threat-model boundaries |
| [Languages (i18n)](i18n.md) | Where the language comes from, the catalog format, what is and isn't translated, and how translations get made |
| [APK size budgets](size.md) | Per-frame and per-pane APK size tracking and CI budgets |
| [CI workflows](ci.md) | Which CI jobs run for each change, required checks, and adding new jobs |
| [Releasing](releasing.md) | Maintainer guide for signing keys, GitHub secrets, tagging releases, and bundles |
| [Branding](branding.md) | Official Glassworks logos, badges, banners, and usage rules |
| [Legal notes](legal.md) | Scope, trademarks, licensing, and [third-party notices](../THIRD-PARTY-NOTICES.md) |
| [Changelog](../CHANGELOG.md) | User-visible changes in each release |

The Android app internals are documented in [frames/aqara-s1-plus/android/README.md](../frames/aqara-s1-plus/android/README.md), and the boot splash and animation generator live in [branding/glass-tile/README.md](../branding/glass-tile/README.md).

## Hardware research

Reverse-engineering notes, hardware bring-up logs, protocol captures, and design studies—including dead ends and dated measurements.

- **[How we got here](research/README.md)** — The full engineering index, covering hardware teardowns, boot logs, FEL recovery and DRAM fixes, Magisk root, de-bloating, wall base UART protocols, and bring-up playbooks.
- **[Onboarding design notes](onboarding.md)** — Technical design and protocol notes for first-boot Wi-Fi (Improv), automatic ESPHome encryption, QR sign-in, and the dashboard picker.

## Images

`img/` stores the screenshots and diagrams used across these guides, including `fel-button.jpg` (also referenced by Kiln—keep its path stable), `kiln/` (web installer screens), and `panel/` (on-device screens).
