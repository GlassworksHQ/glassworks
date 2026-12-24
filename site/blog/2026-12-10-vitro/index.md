---
title: "Introducing Vitro: Your Home Assistant dashboard, minus the browser"
date: 2026-12-10
author: "Eduardo"
summary: "On an Android tablet or wall panel, Vitro draws your existing Home Assistant dashboards natively instead of in a browser, so they load and scroll much faster."
cover_alt: "The Vitro glass prism icon glowing sky to violet on a dark obsidian tile above the title Introducing Vitro and the line Drop the browser. Keep your dashboard., set over a tilted dark-mode mosaic of Home Assistant dashboard cards."
draft: false
---

<!--
Comparisons are like for like (same compiled build, 2026-12-06/07): official compiled Clarity runs
from app `1.0.1-33a683a` (`33a683af8`, and `1.0.0-33a683a` on Mirror), Clarity 1, protocol 1,
rubric 2, the same four reference dashboards, cameras over WebRTC, 3 runs each, committed in
`frames/{aqara-s1-plus,shelly-wall-display-xl,google-pixel-tablet,lululemon-mirror}/clarity/{web,vitro}/`.
The earlier draft used s1cam3 (an older protocol, HLS cameras, a different "open" metric): don't go
back to it. Tap isn't timed the same way on both sides (Event Timing to the next paint on the web,
the end of the first frame drawn after the handlers on Vitro), and "shown" counts decoded frames on
the web and drawn pictures on Vitro. On-screen scroll is SurfaceFlinger presents per heavy swipe,
median of runs: web 22.9, Vitro 58.9 fps (S1 Plus). Still unmeasured: island-heavy RAM on the S1
(Clarity's dashboards have no custom cards).
Note: maintainer still deciding whether to publish the Shelly XL's web grade D, so don't feature it.
cover.webp, headline-stats.webp, performance-comparison.webp, and architecture.webp are editorial
WebP renders (the HTML reference specs remain in src/ if you need to re-render programmatically).
parity-cases.webp is rendered with `python3 src/build-parity-mosaic.py`.
-->

> **In short:** Vitro is in Glassworks 1.1, under **Settings → Labs**. It's for Android tablets and wall panels, and doesn't change Home Assistant in a desktop or phone browser.
>
> [Install Glassworks](https://www.glassworks.dev/frames/generic-android) · [Check your dashboard](https://www.glassworks.dev/vitro#vitro-check) · [Code and docs on GitHub](https://github.com/GlassworksHQ/glassworks)

Last week, we launched [Clarity](https://www.glassworks.dev/blog/clarity) to grade Home Assistant wall panels honestly, and put the off-the-shelf Aqara Panel Hub S1 Plus on the chopping block first.

It scored a **D**. Keeping a desktop web browser alive on a 2 GB light switch ate over a gigabyte of RAM at idle, left our heavy dashboard blocked for 36 seconds before it was usable, and left the page underneath redrawing just 3.6 times a second during a scroll. (The 930 MB lululemon Studio Mirror ran out of memory completely and scored an **E**.)

At that point you only have two choices: tell everyone to buy a $500 tablet, or ask why a wall panel is running a desktop web browser in the first place.

**So we deleted the browser.**

In **[Glassworks 1.1](https://github.com/GlassworksHQ/glassworks/releases)**, we're introducing **[Vitro](https://www.glassworks.dev/vitro)** under **Settings → Labs**: a native Android rendering engine for the Home Assistant dashboard you already have. No browser process for the cards it draws natively (anything else gets its own small browser view), no custom HACS integration, and no rebuilding your rooms in a separate editor. It works on **any Android 6+ tablet** (Fire Tablets, Pixel Tablets, Galaxy Tabs, Lenovo tabs, NSPanel Pro, and more) with zero root, right alongside our unlocked wall panels.

We ran Clarity again on the exact same Aqara S1 Plus and the same 120-card, four-camera WebRTC dashboard. It jumped from **D** to **A+ premium**:

![Headline Vitro improvements on the Aqara S1 Plus: Clarity grade D to A+ premium, 17× faster to use (41.9 s to 2.4 s), 2.5× smoother scroll (58 fps page and screen vs. about 23 fps on screen and 3.6 fps page redraws), 74% less RAM (1,039 MB to 269 MB at idle), 24× faster live updates, 5.6× faster restart, and 46 built-in plus 31 HACS cards native across 2,500+ CI parity cases](./headline-stats.webp)

Before getting into how it works, try a quick game. These are real screenshots captured on Android, side by side, one drawn by Home Assistant in GeckoView and one drawn natively by Vitro. See if you can tell which is which:

## Your dashboard, minus the browser

Putting Home Assistant on a wall usually forces an ugly trade-off:

1. **Run a WebView kiosk app** and accept a 500–1,000+ MB browser process grinding away on modest hardware, slow restarts, and aging system WebViews.
2. **Switch to a "native" panel app or ESP32 screen** and throw away the Home Assistant dashboards you already spent weekends perfecting.

Vitro skips that trade-off. It connects straight to Home Assistant's WebSocket API in Kotlin, reads your existing Lovelace dashboard (including Home Assistant's built-in default Home dashboard, custom layouts, themes, custom fonts, Jinja templates, history, all of it), and draws it directly with native Android views and Canvas. Your dashboard stays in Home Assistant, and nothing gets installed there ([our principles](../../../docs/principles.md)).

The first time Clarity came back on the Aqara S1 Plus showing **58 fps** and a heavy dashboard usable in 2.4 seconds instead of 42, I couldn't stop smiling for hours.

## "Okay, but what about my custom cards?"

Almost nobody runs a 100% stock dashboard. Real setups mix built-in cards, Mushroom, Bubble Card, Button Card, and at least one custom card you installed from HACS at midnight two years ago. So Vitro routes cards across three automatic tiers with zero configuration:

![Diagram: five cards from a Lovelace dashboard pass through Vitro's Kotlin data plane (one dashboard-wide subscribe_entities, O(changed) EntityStore, themes and fonts, tier routing) to Tier 1 native core (tile, camera), Tier 2 native HACS (Mushroom, button-card) or a Tier 3 GeckoView micro-island (apexcharts-card)](./architecture.webp)

| Tier | What lives here | How Vitro draws it |
|---|---|---|
| **Tier 1: Native core** | `sections`, `masonry`, `panel`, `grid`, stacks, `visibility`, Home Assistant's built-in **Home overview** (`/home`), **46 built-in HA cards** (plus `iframe`, whose page runs in a GeckoView island), native More-Info dialogs, native **WebRTC / HLS / MJPEG** cameras, **15 tile features** (including inline), themes, custom fonts, and all **7,447 MDI icons** | Native Android views and Canvas (zero JS, zero browser) |
| **Tier 2: Native HACS** | **31 popular HACS cards** drawing natively: every Mushroom card but the update card, `bar-card`, `clock-weather-card` (with still icons), `mini-media-player`, `mini-graph-card`, `modern-circular-gauge`, standard `custom:button-card`, Bubble Card's separator and buttons, `custom:mod-card`, `weather-card`, `swipe-card`, `auto-entities`, `stack-in-card`, `vertical-stack-in-card`, and `layout-card` | Native Kotlin renderers, backed by HA's `render_template` subscriptions for Jinja2 |
| **Tier 3: Micro-Islands** | Any other `custom:*` card, JS templates, or CSS Vitro can't match faithfully (and if an island card wraps built-in HA cards, its view hands off cleanly to HA's web frontend instead of showing a broken stub) | One tiny, isolated GeckoView island on `127.0.0.1` with a `hass` proxy and your resolved theme variables |

If every card on your view draws natively, **GeckoView never even starts**. If you do have one exotic chart card in the corner, only that card spins up an island while the rest of the screen stays native. Vitro never touches Android's outdated system WebView.

## If it looks 85% right, it feels broken

Drawing a toggle switch in Kotlin is the easy part. Making your dashboard look so faithful that you forget a browser isn't running is the hard part. So we made one stubborn rule: **Home Assistant's own browser render is the spec.** If Vitro can't match a card accurately, it hands that card to an island instead of guessing.

Every pull request runs `tools/vitro-parity` across **more than 2,500 card, layout, and transition cases**, combining host structural checks (Chromium vs. Robolectric) with **12 Android CI shards** that render real Home Assistant in GeckoView next to real Vitro at four card widths (`150` to `672 px`) and diff pixels, shapes, text cuts, and weights.

![Animated scrolling mosaic of real Home Assistant cards tested by Vitro's parity suite of more than 2,500 cases across four widths and twelve Android CI shards](./parity-cases.webp)

### When Home Assistant breaks, Vitro breaks the same way

Following that rule led to some of the funniest debugging sessions I've ever had. More than once, Vitro drew something *cleaner* than the browser and CI failed us until we faithfully reproduced the bug:

- **The dead `text-overflow: ellipsis` on `picture-entity` cards.** Home Assistant set `text-overflow: ellipsis` on a flex container where it does nothing, clipping long names right off the edge and pushing `"Off"` out of view. Vitro originally drew a tidy ellipsized name with `"Off"` beside it; CI rejected it, so we broke it to match.
- **Making our graphs *less* crisp to match ECharts.** At 1.5× display density, ECharts truncates its bitmap by half a pixel and GeckoView stretches it back, slightly smearing lines and spilling the right border 1 px past the box. Vitro's lines were too sharp, so we matched the stretch, the 1 px overhang, and even ECharts measuring the Chinese character `国` to size its 12 px labels.

### And then we fixed them upstream

Auditing every copied quirk across Home Assistant frontend, Mushroom, Bubble Card, ECharts, formatjs, and Gecko turned up **122 upstream quirks** (**37** of them real user-facing bugs, plus 16 from our own harness and a few Vitro bugs). Instead of quietly working around them, we started upstreaming fixes. **Five PRs are already merged:**

- Properly truncating long names in `picture-entity` footers ([home-assistant/frontend#56344](https://github.com/home-assistant/frontend/pull/56344))
- Stopping durations from losing a minute or second to floating-point rounding ([home-assistant/frontend#56343](https://github.com/home-assistant/frontend/pull/56343))
- Stopping `formatNumber` from caching formatters before locale data loads ([home-assistant/frontend#56342](https://github.com/home-assistant/frontend/pull/56342))
- Fixing thermostat and humidifier dial sizing when an entity appears after load ([home-assistant/frontend#56260](https://github.com/home-assistant/frontend/pull/56260))
- Fixing the Mushroom select card when an entity has no options ([piitaya/lovelace-mushroom#1974](https://github.com/piitaya/lovelace-mushroom/pull/1974))

Vitro already avoids three of the five (locale formatting, late-loading dials, and empty Mushroom select options), and intentionally keeps copying the other two (`picture-entity` clipping and island duration rounding) until those fixes ship in a Home Assistant release.

## What deleting the browser actually buys you

Dropping GeckoView killed the giant RAM footprint and JS stalls immediately. Holding **57.9 fps (p95 16.7 ms)** across 120 cards and four live cameras on a 1.5 GHz quad-core Cortex-A53 also came down to four pipeline rules:

- **One scoped subscription, local redraws:** Vitro subscribes once to your dashboard's entities (view by view above 2,000 entities, or all entities while an `auto-entities` view is on screen) and only redraws the specific card that changed.
- **Instant tab switches:** Visited views stay alive in memory instead of rebuilding from scratch when you switch rooms.
- **Skip off-screen work:** On a 17-screen dashboard, off-screen cards skip Android's `RenderThread` draw pass while keeping their heights and camera surfaces intact.
- **Cheap corners and text updates:** Rounded cards skip hardware outline clipping when content doesn't touch the corners, and live text ticks avoid full-dashboard relayouts.

<video controls playsinline preload="metadata" width="1280" height="720" poster="/blog/vitro/vitro-blog-poster.webp" aria-label="Side-by-side 60 fps comparison of GeckoView versus Vitro on the Aqara S1 Plus: flicking through 120 cards and 4 live WebRTC cameras, cold start, and light and More-Info taps">
  <source src="/blog/vitro/vitro-blog.mp4" type="video/mp4" />
</video>

On the heavy dashboard, GeckoView keeps the picture moving at about 23 fps, but the page underneath only redraws 3.6 times a second, so values and newly revealed cards lag behind. Vitro draws every frame: 58 fps, page and screen alike. Typical idle RAM drops from **1,039 MB** to **269 MB** (**74% less RAM**), and an app restart drops from **15.5 seconds** to **2.8 seconds**.

It isn't just a one-panel trick, either, and not every panel hits A+ on the first try:

- **Google Pixel Tablet (Clarity B → A+):** Even on a fast tablet where both engines already scroll near 59 fps, Vitro drops heavy-dashboard ready-to-use time from **2.24 seconds** to **0.22 seconds** (10× faster) and cuts typical idle RAM nearly in half (**838 MB → 441 MB**).
- **Shelly Wall Display XL (Clarity A on Vitro):** Heavy-dashboard ready-to-use time drops from **32.4 seconds** to **2.6 seconds**, live updates from **506 ms** to **65 ms**, and idle RAM from **726 MB** to **298 MB**. It stops just short of A+ only because the more-info dialog's open animation drops a few refreshes (even though the dialog itself settles in 176 ms).
- **lululemon Studio Mirror (Clarity E → B):** The 930 MB Android 6 mirror that previously ran out of memory completely on the web engine now opens a typical 50-card dashboard with a live camera in **0.50 seconds** (usable in **1.6 s**, first camera frame **1.4 s** with **99.6%** shown and **0 ms** stalls) while peaking at **230 MB** of RAM.

![Clarity performance comparison on the Aqara S1 Plus: Web engine (GeckoView, grade D) versus Vitro (Labs, grade A+ premium) on the heavy dashboard: ready to use, scrolling, tap latency, live state change, first camera frame, and idle memory on the typical dashboard](./performance-comparison.webp)

<details>
<summary>Full Aqara S1 Plus numbers and measurement notes</summary>

Both engines ran the same compiled build and version of Clarity on the same four dashboards and the same Aqara S1 Plus (3 runs each), with every camera playing over WebRTC.

| Metric (Aqara S1 Plus) | Web engine (GeckoView) | Vitro (Labs) | Improvement |
|---|---|---|---|
| **Clarity grade** | **D** *(light dashboards)* | **A+ premium** *(all four tiers)* | **Top possible grade** |
| **Heavy: view drawn** | 1.42 s | **0.29 s** | **4.9× faster** |
| **Heavy: blocked frames after it's drawn** *(each frame's time past 50 ms, added up)* | 36.2 s | **0.28 s** | **128× less** |
| **Heavy: usable** | 41.9 s | **2.4 s** | **17× faster** |
| **Heavy: scrolling** *(page redraws vs. screen, see below)* | 3.6 fps page *(p95 483 ms)* | **57.9 fps** *(p95 16.7 ms)* | **~2.5× smoother on screen** |
| **Heavy: tap latency** *(timed differently, see below)* | 472 ms | **56 ms** | **8.4× faster** |
| **Heavy: live state change** *(p95)* | 1,221 ms | **50 ms** | **24× faster** |
| **Heavy: first camera frame** | 6.5 s | **1.3 s** | **4.9× faster** |
| **Heavy: camera frames shown** *(counted differently, see below)* | 100% | **98.0%** | **Not directly comparable** |
| **Typical: view drawn** | 1.17 s | **0.20 s** | **5.9× faster** |
| **Typical: usable** | 6.0 s | **0.56 s** | **11× faster** |
| **Typical: scrolling** | 23.6 fps | **59.7 fps** | **2.5× higher fps** |
| **App restart** *(process start to usable)* | 15.5 s | **2.8 s** | **5.6× faster** |
| **Typical idle memory** *(PSS, all processes)* | 1,039 MB | **269 MB** | **74% less RAM** |

- **Why the scroll ratio is ~2.5× and not 16×:** GeckoView scrolls on a separate compositor thread even while the heavy view's main thread stays blocked for 36.2 seconds after draw, so on screen the motion slides at about 23 fps while what is inside the cards stalls at 3.6 redraws a second and a long fling can reach cards that haven't painted yet. Clarity grades the worse of the two numbers on purpose because a page that can't redraw isn't smooth, and any scroll ratio we quote uses the on-screen rate (about 2.5×), not the page-redraw rate.
- **Metrics timed or counted differently across engines:** Tap latency on the web engine is the browser's Event Timing up to the next paint; on Vitro it ends with the first frame drawn after the tap's handlers run. Camera frames shown counts decoded frames on the web engine and drawn pictures on Vitro.
- **Earlier 5.7 fps preview:** If you saw an earlier preview showing **5.7 fps** on the web engine, that run used Clarity's older HLS camera path while Vitro used WebRTC. To keep this comparison strictly like for like, we re-ran both engines under the same Clarity protocol with all four cameras playing over WebRTC (WebRTC puts a heavier load on GeckoView on the S1 Plus, bringing its heavy page-redraw scroll rate to 3.6 fps).
- **Custom-card memory:** Clarity's dashboards use only Home Assistant's built-in cards, so no browser island ran. Each custom card that needs a browser island adds a small browser page of its own, and we haven't measured island-heavy dashboards on the S1 or the Mirror yet.

</details>

Even where Vitro hits **A+ premium**, Clarity still shows real work left on the S1 Plus: 283 ms of blocked frames after draw, 2.4 seconds to become usable on 120 cards, a 2.8-second restart, and 825 ms of total camera stalls over a 30-second window.

## What's coming next

To prioritize cards using real data, we ran a census across **60 community Home Assistant dashboards** ([read the island census](https://github.com/GlassworksHQ/glassworks/blob/main/docs/research/vitro-island-census.md)): roughly **77% of cards** were already native before our latest wave of HACS renderers, and adding `custom:button-card`, `entity-button`, `mushroom-empty-card`, `weather-card`, and `swipe-card` cut the island share from 22.9% to 14.9% (about a third fewer island cards).

Next up:

- **Third-party Vitro cards in Glassworks 1.2:** Let HACS card authors ship native Vitro support inside their own cards without needing Android Studio ([follow the design](https://github.com/GlassworksHQ/glassworks/issues/940)).
- **Lighter islands for web-only cards:** Because Vitro sits behind Glassworks' [`Engine` contract](../../../docs/engine-contract.md), we can swap in a lighter island engine down the road for `map`, `iframe`, and `energy-*` without touching native cards.

## Also in Glassworks 1.1

Shipping alongside Vitro in 1.1:

- **AirPlay audio** (AirPlay 1) in the Music pane alongside Sendspin, plus an opt-in **What's playing** audio halo with track progress and controls, backed by standalone MIT `raop` and `synced-audio` libraries.
- **New Video pane (alpha)** for playing video or audio links from Home Assistant via native **ESPHome** actions or casting from a phone over **FCast**, backed by our standalone MIT `urlcast` library.
- **Post-quantum hybrid frame updates** dual-signed with **Ed25519 + SLH-DSA** for new Kiln installs.
- **Live screen rotation, manual brightness, battery sensors, and thermal status** right from the panel, Manage, or Home Assistant.
- **S1 Plus radio modes out of beta:** Zigbee/Thread repeaters and Zigbee2MQTT (`EZSP 18`) graduate from experimental.
- **Sharper camera presence and Mirror polish:** Lighting-invariant camera presence now rejects auto-exposure shifts and localized light changes, and lululemon Studio Mirror installs grant microphone, camera, and location permissions automatically on first boot.
- **Kiln upgrades and 1-tap Obtainium:** Redesigned 3D device picker with Clarity grades and search, a factory reset right inside Undo on the frames that support one (not the Shelly XL, whose Undo keeps your data), and 1-tap Obtainium updates for Android 8+ tablets.

## Give it a spin

You don't need a special wall switch or root access to try Vitro today:

1. **Check your dashboard in the browser.** Paste your Lovelace YAML or JSON into the **[Vitro compatibility checker](https://www.glassworks.dev/blueprints#vitro-check)** (runs 100% locally in your browser) to see card by card what draws natively and what opens in an island. If a stubborn custom JS card or heavy `card_mod` rule is keeping the browser process alive and you want to go 100% native, the repo also includes a **[`vitro-native-dashboard` agent skill](https://github.com/GlassworksHQ/glassworks/blob/main/.agents/skills/vitro-native-dashboard/SKILL.md)** and Python audit script that pinpoints the blockers and helps convert them while keeping your entities, actions, and layout.
2. **Install on any Android 6+ tablet (no root), or update your panel.** Grab [Glassworks for Generic Android](../../../frames/generic-android/README.md) for any tablet or wall screen you already have, or update an existing Glassworks 1.0 panel from **Settings → Updates** in Home Assistant.
3. **Flip the switch in Labs.** Open **Settings → Labs** on your panel (or in Manage) and turn on **Vitro renderer**. It's off by default, has an automatic crash guard that drops back to GeckoView if startup fails repeatedly, and toggles right back anytime without touching Home Assistant.

This is just the beginning. We know Vitro isn't perfect yet, and there is still a lot of work ahead of us. Even so, watching a 2 GB light switch and older Android tablets suddenly feel this fast makes me genuinely believe this can be a fresh start for Android devices in Home Assistant.

Throw your weirdest dashboard at it, tell us when a card looks even a pixel off, and share what you find in [GitHub Discussions](https://github.com/GlassworksHQ/glassworks/discussions) or [Discord](https://discord.gg/hHpf77fBMj). Thank you to everyone running test builds and filing bug reports.

Enjoy 1.1!

Eduardo
