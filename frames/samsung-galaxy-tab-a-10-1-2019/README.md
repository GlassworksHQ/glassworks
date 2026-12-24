<h1 align="center">Samsung Galaxy Tab A 10.1 (2019)</h1>

<p align="center">
  <b>A tested tablet running Glassworks for Generic Android on Samsung's Android 11</b><br>
  Tested by the community. No root or device-specific code required.
</p>

<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-on-dark.svg">
      <img alt="Built on Glassworks" src="https://www.glassworks.dev/brand/badge-on-light.svg" height="30">
    </picture>
  </a>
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
</p>

<p align="center">
  <a href="https://www.glassworks.dev/frames/samsung-galaxy-tab-a-10-1-2019">Frame page on glassworks.dev</a> ·
  <a href="https://kiln.glassworks.dev/android">Install with Kiln</a> ·
  <a href="https://kiln.glassworks.dev/android/tablet">Download APK on device</a>
</p>

The Samsung Galaxy Tab A 10.1 (2019), Wi-Fi model SM-T510, is a **tested device** that runs [Glassworks for Generic Android](../generic-android/README.md) as it is, with no device-specific code. Its catalog profile lives in [`design/frame.json`](design/frame.json) (see [frames/README.md](../README.md)) and is published at [glassworks.dev/frames/samsung-galaxy-tab-a-10-1-2019](https://www.glassworks.dev/frames/samsung-galaxy-tab-a-10-1-2019).

## Status

**Tested by the community on stock Android 11.** Someone in the community installed Glassworks 1.1.8 with Kiln over USB, on Samsung's own Android, then updated to 1.2.0, and nothing has failed so far ([read the report](https://github.com/GlassworksHQ/glassworks/issues/3955)).

| What they tried | Result |
|---|---|
| Dashboard and Home Assistant | Works. The tablet shows up in Home Assistant |
| Voice | Works, with the conversation shown over the dashboard |
| Camera | Presence and the stream work |
| Screen | Turns on when the camera sees someone |
| Bluetooth proxy | Shows up in Home Assistant. Not set up yet, so nobody has tested it in use |

The LTE model, SM-T515, hasn't been tested, and Kiln doesn't treat it as a tested device. If you try it, or set up the Bluetooth proxy, a [device report](https://github.com/GlassworksHQ/glassworks/issues/new?template=device-report.yml) helps the next person.

To install, plug the tablet in over USB and open **[kiln.glassworks.dev/android](https://kiln.glassworks.dev/android)** in Chrome or Edge, or sideload the APK ([Generic Android install guide](../generic-android/README.md#install)). Kiln knows the tablet by its model, SM-T510. If you sideload, pick the 32-bit build (`armeabi-v7a`): Samsung's Android on this tablet runs 32-bit apps only.

Clarity hasn't measured it yet.

## Hardware

From published specifications. Nothing here has been read from a unit by Glassworks yet:

| Specification | Details | Source |
|---|---|---|
| Dimensions | 245.2 × 149.4 × 7.5 mm, 469 g | [Samsung][samsung] |
| Processor | Samsung Exynos 7904, eight cores at up to 1.8 GHz | [Wikipedia][wikipedia], [Samsung][samsung] |
| Memory | 2 GB, or 3 GB in some markets | [Samsung][samsung] |
| Android | 9 at launch (2019), updated by Samsung to 11 | [Wikipedia][wikipedia] |
| Apps | 32-bit only (`armeabi-v7a`) on Samsung's Android 11, though the chip is 64-bit | [Ubuntu Touch port][port] |
| Display | 10.1-inch, 1920 × 1200 | [Samsung][samsung] |
| Root | Not required | |

[samsung]: https://www.samsung.com/ie/business/tablets/galaxy-tab-a/galaxy-taba-t510-sm-t510nzkdbtu/
[wikipedia]: https://en.wikipedia.org/wiki/Samsung_Galaxy_Tab_A_10.1#Galaxy_Tab_A_10.1_(2019)
[port]: https://github.com/zyhazz/ubuntu-touch-sm-t510

## Preview render

The preview image in `design/render.webp` shows the showcase dashboard at the tablet's full 1920 × 1200 resolution, drawn by `tools/showcase/render.mjs`. It is the same file as Generic Android's render, which is drawn at the same size.
