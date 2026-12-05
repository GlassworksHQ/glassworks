---
title: "We broke our benchmark… Introducing Vitro"
date: 2026-12-10
author: "Eduardo"
summary: "We built Clarity to grade wall panels honestly, and the off-the-shelf Aqara S1 Plus light switch we started Glassworks on scored a D. Then we deleted the browser and maxed out our own benchmark on the exact same hardware."
cover_alt: "The Vitro app icon glowing sky to violet above the title Introducing Vitro and the line Drop the browser. Keep your dashboard., set over a dimmed dark mosaic of real Home Assistant dashboard cards."
draft: true
---

<!--
Draft. Goes out with Glassworks 1.1, the release Vitro lands in (not 1.0), once #799 and #980 are
on main (which also adds the `/blueprints#vitro-check` compatibility checker referenced below) and
the official post-#980 S1, Pixel Tablet, and Mirror (#796) Vitro Clarity runs finish.
Current S1 Vitro numbers below come from run 19 on the #980 test build (WebRTC cameras) compared
against the committed s1cam3 GeckoView run (HLS cameras); swap in the official same-branch S1
re-grade + RAM numbers (and Mirror/tablet numbers) and regenerate performance-comparison.webp if
any digit shifts before publishing.
Text in [brackets] waits on release day. Once `exp/vitro` merges to `main`, update the GitHub links
to relative repo links (`../../../engines/engine-vitro/README.md`, `../../../docs/vitro.md`,
`../../../docs/engine-contract.md`, `../../../docs/research/vitro-island-census.md`).
-->

Last week, we launched [Clarity](https://www.glassworks.dev/blog/clarity) to grade Home Assistant wall panels honestly, and we put the Aqara Panel Hub S1 Plus (the off-the-shelf light switch Glassworks started on) on the chopping block first.

It scored a **D**.

Watching Glassworks take **35.7 seconds** on our primary test switch to open a heavy dashboard and scroll at **5.7 frames per second** is humbling. Keeping Home Assistant's web frontend alive on the Aqara Panel Hub S1 Plus (a 32-bit quad-core Cortex-A53 with 2 GB of RAM) ate **954 MB of RAM** just sitting there. And the lululemon Studio Mirror, with 930 MB of RAM on Android 6, ran out of memory completely and took home an **E**.

At that point, you really only have two choices: tell everyone to go buy a $500 tablet, or ask why a light switch is trying to run a desktop web browser in the first place.

**So we deleted the browser.**

In **Glassworks 1.1** [link to the release], we are introducing **Vitro** under **Settings → Labs**. Vitro is a native Android rendering engine for the Home Assistant dashboard you already have. No browser process, no custom HACS integration, and no rebuilding your rooms in somebody else's editor. And you don't need an Aqara S1 Plus or a USB cable to run it: Vitro works on **any Android 6+ tablet** (Fire Tablets, Pixel Tablets, Galaxy Tabs, Lenovo tabs, NSPanel Pro, and more) with zero root, right alongside our unlocked wall panels.

We ran Clarity again on the exact same Aqara S1 Plus and the exact same 120-card, four-camera heavy dashboard. Instead of 35.7 seconds, it opened in **0.36 seconds**. Instead of 5.7 fps, it scrolled at **57.8 fps** with all four live WebRTC cameras running. It didn't just move up a letter grade. It hit **A+ premium** and maxed out our own grading scale.

Before I get into how any of this works, try a quick game. These are real screenshots captured on Android, side by side, one drawn by Home Assistant in GeckoView and one drawn natively by Vitro. See if you can tell which is which:

## Your dashboard, minus the browser

If you've ever tried putting Home Assistant on a wall, you know the two frustrating choices you usually get stuck with:

1. **Run a WebView kiosk app.** You get full Lovelace compatibility, along with a 500–950 MB browser engine grinding away on modest wall hardware, slow restarts, stuttery scrolls, and aging system WebViews.
2. **Switch to a "native" panel app or ESP32 screen.** Fast and light, sure, right up until you realize you have to throw away your Home Assistant dashboards and rebuild every single room in a separate app or custom YAML.

Neither of those ever felt right to me. You already spent weekends getting your Home Assistant dashboards looking the way you want. You shouldn't have to give them up just to get 60 fps on a light switch.

Vitro connects straight to Home Assistant's WebSocket API in Kotlin, reads the Lovelace dashboard you already built (layouts, themes, custom fonts, Jinja templates, history, all of it), and draws it directly with native Android views and Canvas. Your dashboard stays in Home Assistant, and nothing gets installed there ([our principles](../../../docs/principles.md)). The only thing that disappears is the browser sitting in the middle.

When the first Clarity run came back on the Aqara S1 Plus and I saw **57.8 fps** next to the old **5.7 fps** and a view opening **100× faster**, I genuinely couldn't stop smiling for the next two or three hours.

## "Okay, but what about my custom cards?"

That's always the first question, and honestly, it's the right one. Almost nobody runs a 100% stock dashboard. Real Home Assistant setups mix built-in cards, Mushroom, Bubble Card, Button Card, mini-graph-card, and at least one weird custom card you installed from HACS at midnight two years ago.

So Vitro handles cards in three automatic tiers without asking you to configure anything:

![Diagram: five cards from a Lovelace dashboard pass through Vitro's Kotlin data plane (view-scoped subscribe_entities, O(changed) EntityStore, themes and fonts, tier routing) to Tier 1 native core (tile, camera), Tier 2 native HACS (Mushroom, button-card) or a Tier 3 GeckoView micro-island (apexcharts-card)](./architecture.webp)

| Tier | What lives here | How Vitro draws it |
|---|---|---|
| **Tier 1: Native core** | `sections`, `masonry`, `panel`, `grid`, stacks, `visibility`, **32 built-in HA cards**, native More-Info dialogs, native **WebRTC / HLS / MJPEG** cameras, 14 tile features, themes, custom `@font-face` / Google Fonts, and all **7,447 MDI icons** | Native Android views and Canvas (zero JavaScript, zero browser) |
| **Tier 2: Native HACS** | **30 popular HACS cards**: all 16 Mushroom cards, `custom:button-card` (standard configs), Bubble Card, `mini-graph-card`, `mini-media-player`, `clock-weather-card`, `modern-circular-gauge`, `bar-card`, `weather-card`, `swipe-card`, `auto-entities`, `stack-in-card`, `vertical-stack-in-card`, and `layout-card` | Native Kotlin renderers, backed by Home Assistant's `render_template` subscriptions for Jinja2 |
| **Tier 3: Micro-Islands** | Any other `custom:*` card, JS templates, or CSS Vitro can't match faithfully | One tiny, isolated GeckoView island on `127.0.0.1` with a `hass` proxy and your resolved theme variables |

If your view stays in Tier 1 and Tier 2, **GeckoView never even starts**. Not a single browser process boots. And if you do have one exotic chart card in the corner, only that single card spins up an island while the rest of your screen stays native. Vitro never falls back to Android's outdated system WebView.

## If it looks 85% right, it feels broken

Drawing a toggle switch in Kotlin is the easy part. Making your real dashboard look so faithful that you genuinely forget a browser isn't running is the hard part. The moment padding drifts, a badge sits two pixels low, or a Markdown table wraps differently than it does on your phone, the illusion breaks and you stop trusting it.

So we made one stubborn rule early on: **Home Assistant's own browser render is the spec.** If Home Assistant strips inline `style=` in Markdown, Vitro strips it too. If Vitro can't match a card accurately, it hands that card to an island instead of guessing.

Every pull request runs `tools/vitro-parity` across **more than 2,000 card, layout, and live-transition cases**:

- **Host structural checks** compare headless Chromium against Robolectric for bounds, slot counts, font sizes, disabled states, accessibility, and live entity updates.
- **On-device Android visual parity** splits across 12 CI shards, rendering real Home Assistant in GeckoView right next to real Vitro at four card widths (`150`, `324`, `498`, and `672 px`) and diffing ink, shapes, visible text, ellipsis cuts, weight, and size.

![Animated scrolling mosaic of real Home Assistant cards tested by Vitro's 2,004-case parity suite across four widths and twelve Android CI shards](./parity-cases.webp)

### When Home Assistant breaks, Vitro breaks the same way

Following that rule literally led to some of the funniest debugging sessions I've ever had. More than once, Vitro drew something *cleaner* than the browser and CI failed us for it, so we had to go back and faithfully reproduce the browser's exact quirk:

- **The dead `text-overflow: ellipsis` on picture-entity cards.** Home Assistant set `text-overflow: ellipsis` on `.footer.both`, a flex container where `text-overflow` doesn't actually do anything. On narrow cards, the browser clipped `"Bedroom Strip Acc"` right off the edge and pushed `"Off"` completely out of view. Vitro originally drew a tidy ellipsized name with `"Off"` right beside it. CI rejected it, so we broke it to match.
- **Two-pixel ghost borders on empty Mushroom template cards.** Empty template cards return zero rows, squashing the grid cell to `0 px` while the card's top and bottom borders still poke 2 px into the gap. Vitro draws that exact two-pixel sliver.
- **Making our graphs *less* crisp to match ECharts.** At 1.5× display density, ECharts truncates its bitmap (`958.5 × 478.5` down to `958 × 478`) and GeckoView stretches it across `959 × 479`, smearing lines slightly and spilling the right border 1 px past the box. Vitro's lines were too sharp, so we matched the stretch, the 1 px overhang, and even ECharts measuring the Chinese character `国` to compute its 12 px label height.
- **Narrow cards refusing to show `"…"` alone.** When not even one letter fits before an ellipsis on squeezed glance or Mushroom cards, GeckoView drops the `"…"` and slices raw opening letters (`"Liv"`, `"21"`, `"Ec"`), clips `−`/`+` buttons at narrow climate card edges, and lets `white-space: nowrap` Markdown tables run past the card. Vitro matches every cut.

### And then we fixed them upstream

Going through every single copied behavior across Home Assistant frontend, Mushroom, Bubble Card, ECharts, formatjs, and Gecko turned up **138 quirks** and **37 real user-facing bugs** (plus a few of our own, like missing localized strings on FullCalendar cards).

Instead of quietly working around them, we started sending fixes back upstream. **Five PRs from Vitro's parity audit are already merged:**

- **Properly truncating long names in `picture-entity` footers** ([home-assistant/frontend#56344](https://github.com/home-assistant/frontend/pull/56344)), the exact flex-clipping bug from above
- **Stopping durations from losing a minute or second to floating-point rounding** ([home-assistant/frontend#56343](https://github.com/home-assistant/frontend/pull/56343))
- **Stopping `formatNumber` from caching formatters before locale data loads** ([home-assistant/frontend#56342](https://github.com/home-assistant/frontend/pull/56342)), which could leave non-English dashboards stuck in English number formatting
- **Fixing thermostat and humidifier dial sizing when an entity appears after load** ([home-assistant/frontend#56260](https://github.com/home-assistant/frontend/pull/56260))
- **Fixing the Mushroom select card when an entity has no options** ([piitaya/lovelace-mushroom#1974](https://github.com/piitaya/lovelace-mushroom/pull/1974))

As those land in Home Assistant and Mushroom releases, every user benefits, and Vitro already ships the fixes today without making you wait.

## D to A+ on the exact same light switch

Dropping GeckoView got rid of the huge memory footprint and JavaScript stalls right away. Getting a 1.5 GHz quad-core Cortex-A53 to hold **57.8 fps (p95 16.7 ms, one 60 Hz frame)** across 120 cards and four live cameras took tightening everything else in the pipeline too:

- **Only listen to the room you're looking at.** Vitro subscribes only to entities on the active view, and when a sensor ticks, only that single card updates.
- **Instant tab switches.** Visited views stay alive in memory, so jumping between rooms flips visibility instead of rebuilding cards from scratch.
- **Skip what isn't on screen.** On a 17-screen dashboard, off-screen cards don't even touch Android's `RenderThread` draw pass while their layout heights and camera surfaces stay intact.
- **Cheap corners and local updates.** Rounded cards skip expensive hardware outline clipping when their content never reaches the corners, and live text changes don't trigger a full-dashboard relayout.

<!--
[Embed the S1 side-by-side video here once video support lands in site/src/lib/docs/render.ts
(currently sanitized out) and the final 1.1 cut is refreshed from
C:\Users\Eduardo\scratch\vitro-video\compose\vitro-vs-web-cut-1280.mp4 (76 s, 5.1 MB, on METIS).]
-->

![Clarity performance comparison on the Aqara S1 Plus: Web engine (GeckoView, grade D) versus Vitro (Labs, grade A+ premium) across heavy view open, scrolling, tap latency, live updates, camera stalls, and camera frames shown](./performance-comparison.webp)

| Metric (Aqara S1 Plus) | Web engine (GeckoView) | Vitro (Labs) | Improvement |
|---|---|---|---|
| **Clarity grade** | **D** *(light dashboards)* | **A+ premium** *(all four tiers)* | **Top possible grade** |
| **Heavy: open the view** | 35.7 s | **0.36 s** | **~100× faster** |
| **Heavy: scrolling** | 5.7 fps *(p95 350 ms)* | **57.8 fps** *(p95 16.7 ms)* | **~10× smoother** |
| **Heavy: tap latency** | 288 ms | **72 ms** | **4× faster** |
| **Heavy: live state change** | 739 ms | **62 ms** *(p95)* | **12× faster** |
| **Heavy: camera frames shown** | 35% | **98.4%** | **Near-complete playback** |
| **Heavy: camera stalls** | 26.6 s | **0.67 s** | **40× less stall time** |
| **Heavy: first camera frame** | 3.7 s | **1.4 s** | **2.6× faster** |
| **Typical: open the view** | 6.6 s | **0.24 s** | **27× faster** |
| **Typical: scrolling** | 25.0 fps | **59.3 fps** | **2.4× smoother** |

*Note: the GeckoView baseline uses HLS cameras (the web engine's graded camera path), while Vitro uses native WebRTC cameras, so the camera rows reflect both the native renderer and the WebRTC transport. App memory drops roughly 4× compared to GeckoView's 954 MB footprint.*

*[Add final official post-merge S1 RAM/restart numbers, Pixel Tablet comparison, and lululemon Mirror before/after numbers once the official re-grades finish.]*

Hitting **A+ premium** doesn't mean we're pretending everything is perfect, either. That's the whole point of Clarity publishing raw numbers next to the letter grade: on the 120-card heavy view, the main thread is still busy for **332 ms** right after open, a cold restart takes **3.9 seconds** (down from 14.0 s on GeckoView), and one of the four simultaneous cameras took 4.2 s to draw its first frame. Those are real bottlenecks we can still squeeze down.

## What's coming next

To avoid guessing which cards to build next, we ran a census across **60 real community Home Assistant dashboards** ([read the island census](https://github.com/GlassworksHQ/glassworks/blob/main/docs/research/vitro-island-census.md)). Roughly **77% of cards** were already native before our latest wave of HACS renderers, and adding `custom:button-card`, `entity-button`, `mushroom-empty-card`, `weather-card`, and `swipe-card` cut the remaining island share roughly in half.

Here is where we're taking it from here:

- **Third-party Vitro cards in Glassworks 1.2.** We're designing a way for HACS card authors to ship native Vitro support right inside their own cards, without needing Android Studio or native tooling ([follow the design](https://github.com/GlassworksHQ/glassworks/issues/940)).
- **Lighter islands for truly web-only cards.** Because Vitro sits behind Glassworks' [`Engine` contract](https://github.com/GlassworksHQ/glassworks/blob/main/docs/engine-contract.md), we can swap in a lighter island engine down the road for things like `map`, `iframe`, and `energy-*` without touching any native cards.

## Also in Glassworks 1.1

<!-- Confirm the AirPlay audio and Video pane bullets below land on main before publishing 1.1. -->

Vitro is the headline of 1.1, and quite a few other upgrades are shipping alongside it:

- **AirPlay audio in the Music pane:** Stream straight to your wall panel over AirPlay alongside Sendspin, backed by our new standalone MIT `raop` and `synced-audio` libraries.
- **New Video pane:** Cast video directly to your panel via **DLNA**, **FCast**, **AirPlay 2** (on supported frames), and native **ESPHome** play actions.
- **Post-quantum hybrid frame updates:** Over-the-air frame bundles are now dual-signed with **Ed25519 + SLH-DSA** so new Kiln installs verify both signatures automatically.
- **Screen rotation, manual brightness, and thermal status:** Rotate the display live from **Screen → Rotation**, the Manage page, or Home Assistant (no restart needed), dial in fixed brightness right on the panel when auto brightness is off, and track Android thermal throttling from a new **Thermal status** entity.
- **Radio modes graduated on the S1 Plus:** Zigbee/Thread repeater modes and Zigbee2MQTT (`EZSP 18`) leave experimental status.
- **Kiln upgrades:** A redesigned 3D device picker with Clarity grades and search, plus a factory-reset option right inside Undo.

## Give it a spin

You don't need a special wall switch, root access, or even a panel on your desk to try Vitro today:

1. **Check your dashboard in the browser.** Paste your Lovelace YAML or JSON into the **[Vitro compatibility checker](https://www.glassworks.dev/blueprints#vitro-check)**. It runs 100% locally in your browser (nothing gets uploaded) and shows you card by card what draws natively and what opens in an island.
2. **Install on any Android 6+ tablet (no root), or update your panel.** Grab [Glassworks for Generic Android](../../../frames/generic-android/README.md) on any Android tablet or wall screen you already have (zero root required), or update an existing Glassworks 1.0 panel straight from **Settings → Updates** in Home Assistant.
3. **Flip the switch in Labs.** On any Glassworks 1.1 panel (or from its Manage page), open **Settings → Labs** and turn on **Vitro renderer**. It's off by default, comes with an automatic crash guard that drops you safely back to GeckoView if startup fails repeatedly, and toggles right back anytime without touching a single thing in Home Assistant.

Throw your weirdest dashboard at it, tell us when a card looks even a pixel off, and come share what you find in [GitHub Discussions](https://github.com/GlassworksHQ/glassworks/discussions) or [Discord](https://discord.gg/hHpf77fBMj). Thank you to everyone who has been running test builds, filing bug reports, and pushing us to make wall panels feel the way they always should have.

Enjoy 1.1!

Eduardo
