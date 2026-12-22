---
topic: perf
evidence: verified
---

# Vitro: what does a live power flow cost a panel?

**Status (2026-12-22): working.** A `power-sankey` with 25 sensors that change five times a second adds about 3 points
to the Aqara S1 Plus' CPU and 5 to the Shelly Wall Display XL's. Before the two changes below it added 15 and 10. Five
minutes of it showed no memory leak in anything native; reading the code found one small leak in Java memory, now fixed.

Devices: Aqara S1 Plus and Shelly Wall Display XL. Tool: a measurement build of Vitro's test app with made-up data and no
Home Assistant. It lives on a branch that never merges.

## Question

`power-sankey` follows live power sensors. Any sensor changes every node's height, so each change draws the whole flow
again. Can a wall panel afford that all day?

## How we got here

The first version drew the flow at every change. On the S1 a frame took 92 ms, 50 of them in `draw`, but only 5 on the XL.
That pointed at something only the S1 does. Home Assistant's chart is a canvas that GeckoView stretches by a fraction of a
pixel on some widths, and Vitro copies the look by drawing each label into its own bitmap and stretching that. The S1's
canvas was stretched and the XL's wasn't. Labels are kept from one drawing to the next when they don't change, but here
every value, place and size does.

Nothing else in `onDraw` was a quick win: Paths and Shaders are made once per drawing, not per frame, and there's no
software layer. Links can't be kept either, since any sensor moves them all.

## What we tried

1. **Draw at every change** (2026-12-22, verified). The "before" columns below.
2. **At most one drawing every 2 s, with plain labels** (2026-12-22, verified). The first change after a quiet while is
   drawn at once and the last one always is. While sensors drive the drawing, labels skip the bitmap and can sit up to
   half a pixel from GeckoView's. The first drawing is still exact.

| 25 sensors, five changes a second | S1 before | S1 now | XL before | XL now |
|---|---|---|---|---|
| Frame, median | 92 ms | 22–24 ms | 27 ms | 34 ms |
| `draw`, median | 50 ms | 5.5 ms | 5 ms | 8 ms |
| Main thread | 36% | 6% | 18% | 7% |
| Render thread | 21% | 1% | 8% | 1% |
| Whole panel's CPU | 40% | 28% | 25% | 20% |
| Whole panel's CPU, nothing changing | 24.9% | 24.9% | 15.2% | 15.2% |

3. **Five minutes of it, for memory** (2026-12-22, verified). PSS in MB:

| | Start | While running | After a garbage collection | 30 s later |
|---|---|---|---|---|
| S1 | 85 | 89–99 | 90 | 87 |
| XL | 97 | 114–158, up and down | 111 | 111 |

   On the XL, native memory stayed 19 MB above its start (37 against 18). Its low points didn't climb steadily: 32 MB at
   90 s, 31 at 180 s and 40 at 300 s.

4. **What a drawing keeps** (2026-12-22, read). Each drawing replaces the last one's Paths, Shaders, labels and display
   list, and Android frees their native memory with the next collection. No bitmaps are made while sensors drive it. The
   native memory left on the XL is most likely Android's own text caches, which have a size limit: names change size
   with the readings. That part is not measured.

   `ZrText` did keep something: a table of letter widths for each font size, about 0.5 kB, and nearly every drawing
   brings new sizes. That's Java memory, and too little to see in five minutes, but it would grow for as long as the app
   runs. A width follows exactly from one size to any other, so there's now one table.

## Result

At most one drawing every 2 s, and no label bitmaps while it's live. The S1's cost fell from 15 points of CPU to about 3.

## How to reproduce

The measurement app isn't in the repository. The same scene can be built with a dashboard of one `power-sankey`, 25
power sensors that each change every 5 s, and `dumpsys gfxinfo`, `/proc/stat` and `dumpsys meminfo`. It writes nothing
to the panel but the app itself.

## Open questions

- The fix to `ZrText` came after the measurements. Its effect is read from the code and tested, not measured on a panel.
- Where exactly the XL's extra native memory sits. A run of an hour or more would show that it stays put.
