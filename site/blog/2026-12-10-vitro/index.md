---
title: "Introducing Vitro: Your Home Assistant dashboard, minus the browser"
date: 2026-12-10
author: "Eduardo"
summary: "Running Home Assistant's web frontend on modest wall panels eats a gigabyte of RAM and stalls on heavy views. Vitro replaces the browser with a native Android renderer for the dashboard you already built."
cover_alt: "The Vitro app icon glowing sky to violet above the title Introducing Vitro and the line Drop the browser. Keep your dashboard., set over a dimmed dark mosaic of real Home Assistant dashboard cards."
draft: true
---

<!--
Draft. Goes out with Glassworks 1.1, the release Vitro lands in (not 1.0), once #799 and #980 are
on main (which also adds the `/blueprints#vitro-check` compatibility checker referenced below).
Comparisons are like for like (same compiled build, 2026-12-06): official compiled Clarity runs
from app `1.0.1-33a683a` (`33a683af8`), Clarity 1, protocol 1, rubric 2, the same four reference
dashboards, cameras over WebRTC, 3 runs each, committed in
`frames/{aqara-s1-plus,shelly-wall-display-xl,google-pixel-tablet}/clarity/{web,vitro}/` on
`exp/vitro`. The earlier draft used s1cam3 (an older protocol, HLS cameras, a different "open"
metric): don't go back to it. Tap isn't timed the same way on both sides (Event Timing to the next
paint on the web, the end of the first frame drawn after the handlers on Vitro), and "shown" counts
decoded frames on the web and drawn pictures on Vitro. On-screen scroll is SurfaceFlinger presents
per heavy swipe, median of runs: web 22.9, Vitro 58.9 fps (S1 Plus). Owed before publishing: island
memory on the S1 (Clarity's dashboards have no custom cards). The Mirror's Vitro grade comes later.
Note: maintainer still deciding whether to publish the Shelly XL's web grade D, so don't feature it.
headline-stats.webp, performance-comparison.webp, and architecture.webp are rendered from the HTML
in src/ with `node src/render.mjs` (how to run it is in its header). Change the numbers or the text
there and render again, never edit the images by hand.
parity-cases.webp is rendered with `python3 src/build-parity-mosaic.py`.
Text in [brackets] waits on release day. Once `exp/vitro` merges to `main`, update the GitHub links
to relative repo links (`../../../engines/engine-vitro/README.md`, `../../../docs/vitro.md`,
`../../../docs/engine-contract.md`, `../../../docs/research/vitro-island-census.md`).
-->

Last week, we launched [Clarity](https://www.glassworks.dev/blog/clarity) to grade Home Assistant wall panels honestly, and we put the Aqara Panel Hub S1 Plus (the off-the-shelf light switch Glassworks started on) on the chopping block first.

It scored a **D**.

Watching our primary test switch draw a heavy dashboard and then spend **36 seconds** with its main thread blocked before it was usable, while the page underneath only redraws at **3.6 frames per second** during a scroll, is humbling. Keeping Home Assistant's web frontend alive on the Aqara Panel Hub S1 Plus (a 32-bit quad-core Cortex-A53 with 2 GB of RAM) ate **1,039 MB of RAM** just sitting there. And the lululemon Studio Mirror, with 930 MB of RAM on Android 6, ran out of memory completely and took home an **E**.

At that point, you really only have two choices: tell everyone to go buy a $500 tablet, or ask why a light switch is trying to run a desktop web browser in the first place.

**So we deleted the browser.**

In **Glassworks 1.1** [link to the release], we are introducing **Vitro** under **Settings → Labs**. Vitro is a native Android rendering engine for the Home Assistant dashboard you already have. No browser process, no custom HACS integration, and no rebuilding your rooms in somebody else's editor. And you don't need an Aqara S1 Plus or a USB cable to run it: Vitro works on **any Android 6+ tablet** (Fire Tablets, Pixel Tablets, Galaxy Tabs, Lenovo tabs, NSPanel Pro, and more) with zero root, right alongside our unlocked wall panels.

We ran Clarity again on the exact same Aqara S1 Plus and the exact same 120-card, four-camera heavy dashboard. It drew the view in **0.29 seconds**, cut blocked frames after draw from 36.2 seconds down to **0.28 seconds**, and became ready to use in **2.4 seconds** instead of **41.9 seconds** (17× faster). Scrolling held **57.9 fps**, with both the page and the screen drawing every frame. Both engines played all four cameras live over WebRTC the whole time. It didn't just move up a letter grade. It hit **A+ premium** and maxed out our own grading scale.

Before I get into how any of this works, try a quick game. These are real screenshots captured on Android, side by side, one drawn by Home Assistant in GeckoView and one drawn natively by Vitro. See if you can tell which is which:

## Your dashboard, minus the browser

If you've ever tried putting Home Assistant on a wall, you know the two frustrating choices you usually get stuck with:

1. **Run a WebView kiosk app.** You get full Lovelace compatibility, along with a 500–1,000+ MB browser engine grinding away on modest wall hardware, slow restarts, stuttery scrolls, and aging system WebViews.
2. **Switch to a "native" panel app or ESP32 screen.** Fast and light, sure, right up until you realize you have to throw away your Home Assistant dashboards and rebuild every single room in a separate app or custom YAML.

Neither of those ever felt right to me. You already spent weekends getting your Home Assistant dashboards looking the way you want. You shouldn't have to give them up just to get 60 fps on a light switch.

Vitro connects straight to Home Assistant's WebSocket API in Kotlin, reads the Lovelace dashboard you already built (layouts, themes, custom fonts, Jinja templates, history, all of it), and draws it directly with native Android views and Canvas. Your dashboard stays in Home Assistant, and nothing gets installed there ([our principles](../../../docs/principles.md)). The only thing that disappears is the browser sitting in the middle.

When the first Clarity run came back on the Aqara S1 Plus and I saw **58 fps** with a heavy dashboard ready to use in under two and a half seconds instead of 42, I genuinely couldn't stop smiling for the next two or three hours.

## "Okay, but what about my custom cards?"

That's always the first question, and honestly, it's the right one. Almost nobody runs a 100% stock dashboard. Real Home Assistant setups mix built-in cards, Mushroom, Bubble Card, Button Card, mini-graph-card, and at least one weird custom card you installed from HACS at midnight two years ago.

So Vitro handles cards in three automatic tiers without asking you to configure anything:

![Diagram: five cards from a Lovelace dashboard pass through Vitro's Kotlin data plane (one dashboard-wide subscribe_entities, O(changed) EntityStore, themes and fonts, tier routing) to Tier 1 native core (tile, camera), Tier 2 native HACS (Mushroom, button-card) or a Tier 3 GeckoView micro-island (apexcharts-card)](./architecture.webp)

| Tier | What lives here | How Vitro draws it |
|---|---|---|
| **Tier 1: Native core** | `sections`, `masonry`, `panel`, `grid`, stacks, `visibility`, **40 built-in HA cards** (and the `iframe` card, whose page runs in a GeckoView island), native More-Info dialogs, native **WebRTC / HLS / MJPEG** cameras, 6 tile features, themes, custom `@font-face` / Google Fonts, and all **7,447 MDI icons** | Native Android views and Canvas (zero JavaScript, zero browser) |
| **Tier 2: Native HACS** | **30 popular HACS cards** have native renderers (including Mushroom, `custom:button-card` standard configs, Bubble Card's separator and buttons, `weather-card`, `swipe-card`, `auto-entities`, `stack-in-card`, and `layout-card`). **20 draw natively today**, and **10 still fall back** while we finish matching them | Native Kotlin renderers, backed by Home Assistant's `render_template` subscriptions for Jinja2 |
| **Tier 3: Micro-Islands** | Any other `custom:*` card, the 10 HACS cards that don't match yet, JS templates, or CSS Vitro can't match faithfully | One tiny, isolated GeckoView island on `127.0.0.1` with a `hass` proxy and your resolved theme variables |

<details>
<summary>Which 10 HACS cards still fall back today?</summary>

These 10 cards already have native renderers in progress, and fall back automatically until their visual parity matches Home Assistant's frontend: Mushroom's person, lock, media player, and humidifier cards, `mini-graph-card`, `mini-media-player`, `clock-weather-card`, `modern-circular-gauge`, `bar-card`, and `vertical-stack-in-card`. When `vertical-stack-in-card` wraps a built-in Home Assistant card, its whole view opens in Home Assistant's frontend because a micro-island can't draw built-in cards.

</details>

If every card on your view draws natively, **GeckoView never even starts**. Not a single browser process boots. And if you do have one exotic chart card in the corner, only that single card spins up an island while the rest of your screen stays native. Vitro never falls back to Android's outdated system WebView.

## If it looks 85% right, it feels broken

Drawing a toggle switch in Kotlin is the easy part. Making your real dashboard look so faithful that you genuinely forget a browser isn't running is the hard part. The moment padding drifts, a badge sits two pixels low, or a Markdown table wraps differently than it does on your phone, the illusion breaks and you stop trusting it.

So we made one stubborn rule early on: **Home Assistant's own browser render is the spec.** If Home Assistant strips inline `style=` in Markdown, Vitro strips it too. If Vitro can't match a card accurately, it hands that card to an island instead of guessing.

Every pull request runs `tools/vitro-parity` across **more than 2,000 card, layout, and live-transition cases**:

- **Host structural checks** compare headless Chromium against Robolectric for bounds, slot counts, font sizes, disabled states, accessibility, and live entity updates.
- **On-device Android visual parity** splits across 12 CI shards, rendering real Home Assistant in GeckoView right next to real Vitro at four card widths (`150`, `324`, `498`, and `672 px`) and diffing ink, shapes, visible text, ellipsis cuts, weight, and size.

![Animated scrolling mosaic of real Home Assistant cards tested by Vitro's parity suite of more than 2,000 cases across four widths and twelve Android CI shards](./parity-cases.webp)

### When Home Assistant breaks, Vitro breaks the same way

Following that rule literally led to some of the funniest debugging sessions I've ever had. More than once, Vitro drew something *cleaner* than the browser and CI failed us for it, so we had to go back and faithfully reproduce the browser's exact quirk:

- **The dead `text-overflow: ellipsis` on picture-entity cards.** Home Assistant set `text-overflow: ellipsis` on `.footer.both`, a flex container where `text-overflow` doesn't actually do anything. On narrow cards, the browser clipped `"Bedroom Strip Acc"` right off the edge and pushed `"Off"` completely out of view. Vitro originally drew a tidy ellipsized name with `"Off"` right beside it. CI rejected it, so we broke it to match.
- **Two-pixel ghost borders on empty Mushroom template cards.** Empty template cards return zero rows, squashing the grid cell to `0 px` while the card's top and bottom borders still poke 2 px into the gap. Vitro draws that exact two-pixel sliver.
- **Making our graphs *less* crisp to match ECharts.** At 1.5× display density, ECharts truncates its bitmap (`958.5 × 478.5` down to `958 × 478`) and GeckoView stretches it across `959 × 479`, smearing lines slightly and spilling the right border 1 px past the box. Vitro's lines were too sharp, so we matched the stretch, the 1 px overhang, and even ECharts measuring the Chinese character `国` to compute its 12 px label height.
- **Narrow cards refusing to show `"…"` alone.** When not even one letter fits before an ellipsis on squeezed glance or Mushroom cards, GeckoView drops the `"…"` and slices raw opening letters (`"Liv"`, `"21"`, `"Ec"`), clips `−`/`+` buttons at narrow climate card edges, and lets `white-space: nowrap` Markdown tables run past the card. Vitro matches every cut.

### And then we fixed them upstream

Going through every single copied behavior across Home Assistant frontend, Mushroom, Bubble Card, ECharts, formatjs, and Gecko turned up **122 quirks** copied from upstream, **37** of them real user-facing bugs. Another 16 came from our own test harness, and a few were Vitro's own mistakes, like missing localized strings on FullCalendar cards.

Instead of quietly working around them, we started sending fixes back upstream. **Five PRs from Vitro's parity audit are already merged:**

- **Properly truncating long names in `picture-entity` footers** ([home-assistant/frontend#56344](https://github.com/home-assistant/frontend/pull/56344)), the exact flex-clipping bug from above
- **Stopping durations from losing a minute or second to floating-point rounding** ([home-assistant/frontend#56343](https://github.com/home-assistant/frontend/pull/56343))
- **Stopping `formatNumber` from caching formatters before locale data loads** ([home-assistant/frontend#56342](https://github.com/home-assistant/frontend/pull/56342)), which could leave non-English dashboards stuck in English number formatting
- **Fixing thermostat and humidifier dial sizing when an entity appears after load** ([home-assistant/frontend#56260](https://github.com/home-assistant/frontend/pull/56260))
- **Fixing the Mushroom select card when an entity has no options** ([piitaya/lovelace-mushroom#1974](https://github.com/piitaya/lovelace-mushroom/pull/1974))

As those land in Home Assistant and Mushroom releases, every user benefits. Vitro already avoids three of the five bugs: it formats numbers in your profile's language from the start, sizes the thermostat and humidifier dials once the entity appears, and handles a select entity with no options. The other two it still copies on purpose, because Home Assistant's own render is the spec: a long name in a picture-entity footer is cut with no "…", and a duration shown in a browser island can read a minute short ("1h 8m" for 1.15 h). Vitro keeps copying those two until the fixes ship in a Home Assistant release.

## What deleting the browser actually buys you

Dropping GeckoView got rid of the huge memory footprint and JavaScript stalls right away. Getting a 1.5 GHz quad-core Cortex-A53 to hold **57.9 fps (p95 16.7 ms, one 60 Hz frame)** across 120 cards and four live cameras took tightening everything else in the pipeline too:

- **One subscription, and only the cards that changed.** Like Home Assistant's own frontend, Vitro subscribes once, but only to the entities your dashboard uses, so switching rooms usually asks Home Assistant for nothing. When a sensor ticks, only the cards showing it update. A dashboard that references more than 2,000 entities subscribes view by view instead, and a view that lists entities as they come (an auto-entities card, for example) follows every entity while it's on screen.
- **Instant tab switches.** Visited views stay alive in memory, so jumping between rooms flips visibility instead of rebuilding cards from scratch.
- **Skip what isn't on screen.** On a 17-screen dashboard, off-screen cards don't even touch Android's `RenderThread` draw pass while their layout heights and camera surfaces stay intact.
- **Cheap corners and local updates.** Rounded cards skip expensive hardware outline clipping when their content never reaches the corners, and live text changes don't trigger a full-dashboard relayout.

![Headline Vitro improvements on the Aqara S1 Plus: Clarity grade D to A+ premium, 17× faster to use (41.9 s to 2.4 s), 2.5× smoother scroll (58 fps page and screen vs. about 23 fps on screen and 3.6 fps page redraws), and 74% less RAM (1,039 MB to 269 MB at idle)](./headline-stats.webp)

<!--
[Embed the S1 side-by-side video here once video support lands in site/src/lib/docs/render.ts
(currently sanitized out) and the final 1.1 cut is refreshed from
C:\Users\Eduardo\scratch\vitro-video\compose\vitro-vs-web-cut-1280.mp4 (76 s, 5.1 MB, on METIS).]
-->

On the heavy dashboard, GeckoView keeps the picture moving at about 23 fps, but the page underneath only redraws 3.6 times a second, so values and newly revealed cards lag behind. Vitro draws every frame: 58 fps, page and screen alike.

Memory is where dropping the browser shows most. At idle on our typical dashboard, the app sat at **269 MB** with Vitro against **1,039 MB** with the web engine (**74% less RAM**), and an app restart dropped from **15.5 seconds** to **2.8 seconds**.

It isn't just a one-panel trick, either, and not every panel hits A+ on the first try:

- **Google Pixel Tablet (Clarity B → A+):** Even on a much faster tablet where both engines already scroll near 59 fps, Vitro cuts heavy-dashboard ready-to-use time from **2.24 seconds** down to **0.22 seconds** (10× faster) and cuts typical idle RAM nearly in half (**838 MB → 441 MB**).
- **Shelly Wall Display XL (Clarity A on Vitro):** On the same 120-card, four-camera heavy view, Vitro drops ready-to-use time from **32.4 seconds** to **2.6 seconds**, cuts live-update latency from **506 ms** to **65 ms**, and drops idle RAM from **726 MB** to **298 MB**. It stops just short of A+ only because the more-info dialog's open animation drops a few refreshes (even though the dialog itself settles in 176 ms).

*(The lululemon Studio Mirror's Vitro grade comes later.)*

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

Even where Vitro hits **A+ premium**, we aren't pretending everything is finished. That's the whole point of Clarity publishing raw numbers next to the letter grade: on the 120-card heavy view on the S1 Plus, blocked frames still add up to **283 ms** after the view is drawn, the view takes **2.4 seconds** to become fully usable, an app restart takes **2.8 seconds** (down from 15.5 s on GeckoView), and the four cameras still stall for **825 ms** in total over Clarity's 30-second window. Those are real bottlenecks we can still squeeze down.

## What's coming next

To avoid guessing which cards to build next, we ran a census across **60 real community Home Assistant dashboards** ([read the island census](https://github.com/GlassworksHQ/glassworks/blob/main/docs/research/vitro-island-census.md)). Roughly **77% of cards** were already native before our latest wave of HACS renderers, and adding `custom:button-card`, `entity-button`, `mushroom-empty-card`, `weather-card`, and `swipe-card` cut the island share from 22.9% to 14.9% of the sample's cards, about a third fewer island cards.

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
