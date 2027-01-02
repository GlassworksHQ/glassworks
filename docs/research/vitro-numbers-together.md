---
topic: perf
evidence: verified
---

# Vitro's live numbers: can they share a frame, and what does that save?

**Status (2026-12-23): working.** A sensor's new number waits up to 200 ms for others and they are drawn in one frame. With
ten changes a second, 250 ms took 36 to 39% off the app's CPU on two panels. Whatever switches still shows at once.

**200 ms instead of 250 ms (2027-01-01).** A sensor that reports five times a second sends its next number after 200 ms. With
250 ms each of those came too early and had to wait; with 200 ms it's drawn as it comes. On a Shelly Wall Display XL, 95% of
Clarity's numbers then showed within 73 to 88 ms instead of 183 to 299 ms (Sopsy, #5727, three dashboards, three runs each).
The cost is up to five of these frames a second instead of four. The CPU tables below are from the 250 ms version; 200 ms
hasn't been measured that way.

Device: Aqara S1 Plus (Android 10) and Shelly Wall Display XL (Android 11). Tools: `simpleperf`, `dumpsys meminfo`,
`/proc/stat`, Android's frame metrics, Clarity's fake Home Assistant.

## Question

A panel shows live values all day. With about ten sensor changes a second on Clarity's typical dashboard, Vitro used 16 to 20%
of a core on the S1 and 37 to 41% on the XL. Most of it was the render thread. Where does it go, and how much is needed?

## How we got here

The render thread's profile showed no blur, shadow, `saveLayer` or clipping, so no single drawing was to blame. A second of
the clock card cost about as much per frame as a changed tile. That pointed at the number of frames instead of what is in
them.

## What we tried

All runs: a build compiled as the shipped app is, a dim window, the panel's own app untouched, 25 s each. App CPU is a share
of one core.

1. **The same changes, coming differently** (2026-12-23, verified, three runs each)

   | Ten changes a second | Frames in 25 s, S1 / XL | App CPU time, S1 / XL |
   |---|---|---|
   | One by one | 276 / 275 | 4.1 s / 9.3 s |
   | Ten at once, each second | 76 / 66 | 1.7 s / 3.0 s |
   | An attribute no card shows | 25 / 25 | 1.1 s / 2.6 s |
   | Cards below the screen | 25 / 25 | 0.5 s / 1.5 s |
   | Entities on no card | 25 / 25 | 0.5 s / 1.4 s |

   The 25 frames are the clock's seconds. So frames cost, not changes, and a change nobody can see draws none.

2. **Is it the whole window being redrawn on the XL?** (2026-12-23, verified, three runs each: mostly not) Its firmware sets
   `debug.hwui.use_partial_updates=false`, so each frame redraws everything. With `true` for one session, the render thread
   used 24% less and the app 12% less, and the whole panel 0.5 points less. We left the maker's setting alone. The XL's
   higher share is partly its clock speed: about 1.05 of 1.8 GHz in these runs.

3. **Numbers wait for each other** (2026-12-23, verified, three runs each)

   | | S1 today | S1, 250 ms | XL today | XL, 250 ms |
   |---|---|---|---|---|
   | Ten a second, at random moments | 15.3% | 9.3% | 31.6% | 20.2% |
   | Ten a second, evenly spaced | 16.1% | 9.3% | 37.5% | 20.6% |
   | Twenty at once, every 2 s | 4.3% | 4.3% | 9.0% | 9.5% |
   | One every 5 s | 1.8% | 1.7% | 5.5% | 5.6% |

   100 ms saved 11% and 7% at random moments, and 500 ms saved 59% and 61%, but half a second is easy to see.

4. **How late is a number, and does it hold up a switch?** (2026-12-23, verified, three runs each) Ten changes a second at
   random moments, one in ten a switch. Time from the change to its card's update; the frame that shows it comes on top.

   | | Numbers, 95% within | Numbers, longest | Switches, 95% within | Switches, longest |
   |---|---|---|---|---|
   | S1, today | 14 ms | 23 ms | 12 ms | 20 ms |
   | S1, 250 ms | 211 ms | 235 ms | 14 ms | 24 ms |
   | XL, today | 16 ms | 41 ms | 5 ms | 10 ms |
   | XL, 250 ms | 209 ms | 244 ms | 16 ms | 21 ms |

   The app used 18% less on the S1 (21.6 to 17.7% of a core) and 21% less on the XL (36.5 to 28.9%). Each switch fades its
   icon over many frames, which waiting numbers can't save.

## Result

`StateDraws` (`engines/engine-vitro`, `ui/`) is the one place that decides, and its comment is the full list.

| Waits, at most 200 ms after it came | Never waits |
|---|---|
| A sensor's new number on a tile, an entities row, a glance cell, or an entity or sensor card | Any other state: a light, a lock, an alarm, a door, a text |
| The same sensor's attributes, with the number unchanged | `unavailable` and `unknown`, in either direction |
| | A duration, a point in time or a battery's number, and a number without a unit (a countdown, attempts left) |
| | A card with `card_mod`, and rows an `entity-filter` may hide |
| | Every other card: gauge, bar-card, mini-graph, button-card, Mushroom, Bubble |
| | Conditions, `visibility`, templates, history and More Info, which hear every state from the store |
| | Anything for 5 s after a touch, a key or a service call, or while a finger is down |
| | Anything while More Info or a pop-up is open, and a card's first draw |
| | The first number after a quiet 200 ms, and those within 50 ms of it |

**A number that decides an icon or a color** on one of the cards that wait is drawn in the same render as that icon and
color, so neither is ever ahead of the other. Where a number decides more than that (a gauge's severity, a condition), the
card doesn't wait at all.

**As More Info comes in**, numbers do wait for it, at most 500 ms: each draw would paint the whole page behind it again.
Whatever switches still shows at once.

**What a person sees:** when many sensors report at once, a number can show up to about a quarter of a second later than
before. Everything that switches still shows at once.

Clarity holds a sensor's number to a bar of its own ([docs/perf.md](../perf.md#the-grade)).

## How to reproduce

Clarity does it: `tools/perf/run.sh --engine vitro` times numbers and switches apart, and its idle sample gives the CPU. The
rates and windows above came from a measuring app and scripts that aren't in this repo yet. They ran Vitro alone over
`tools/perf/fakeha.py`, with the changes sent at the times described. RAM and app data only; nothing on the panel changes.

## Open questions

- An attribute no card shows still costs about 2 ms of main thread per change on the S1 and 4 ms on the XL.
- A panel with Android 6 to 8 wasn't measured.
