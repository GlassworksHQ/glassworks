---
topic: perf
evidence: verified
---

# A dashboard view over the screensaver: what does it cost a panel?

**Status (2026-12-23): working.** A view of native cards over the photos adds no CPU we can measure, as long as the dashboard underneath stops drawing. Letting that dashboard draw is what costs: 12% of a core on the S1 and 22% on the XL, in a busy home.

Devices: Aqara Panel Hub S1 Plus (Android 10) and Shelly Wall Display XL. A trial app with Vitro alone, made-up homes, 60 s twice per state.

## Question

People who use WallPanel show dashboard cards over photos while a panel is idle (#3923). Can a wall panel afford a second view on top of its dashboard, or should Photos get small overlays of its own for weather, the calendar and music (#3552)?

## How we got here

Overlays would each have needed settings, a layout and new access to Home Assistant for shards. A view needs none of that, since people already design views in Home Assistant. Three things could have ruled it out:

- **Web cards.** Each is a browser surface of its own, outside the normal order of views. The S1's display hardware puts one such layer on screen by itself. A second one moves the whole screen to the GPU. So only native cards were tried, and views with web cards are refused.
- **Memory.** The dashboard is still there underneath, so this is two views at once. They share one connection, one set of states and one sign-in, which leaves only the cards themselves.
- **CPU while idle.** This is where the surprise was. The view cost little, but the dashboard behind it kept drawing for nobody. That was already so with photos alone, since nothing told it that it was covered (#3942).

## What we tried

**1. The view, with and without the dashboard resting** (2026-12-23, verified). Clarity's typical dashboard with a clock that shows seconds, nothing else changing. The app's CPU, as a share of one core:

| State | S1 Plus | Shelly XL |
|---|---:|---:|
| Dashboard | 0.93 / 0.86% | 4.58 / 4.65% |
| Photos over it | 1.25 / 1.18% | 4.10 / 4.27% |
| Photos, dashboard resting | 0.27 / 0.22% | 0.23 / 0.23% |
| View over the photos | 1.78 / 1.88% | 5.40 / 5.24% |
| **View over the photos, dashboard resting** | **0.27 / 0.23%** | **0.28 / 0.28%** |
| A seconds clock in the view, dashboard resting | 0.98 / 0.91% | 2.97 / 2.97% |

The view showed 48 to 167 ms after it was asked for. It took 3 to 7 MB on the XL. On the S1 it took 17 MB in the first round, 11 of them graphics memory, and about 4 MB in the second.

**2. What the covered dashboard costs** (2026-12-23, verified, Shelly XL). The first table suggested about 4 points on the XL, but nearly all of that was the seconds clock. The same comparison without it:

| Behind the photos | Drawing | Resting |
|---|---:|---:|
| Still home | 0.42 / 0.38% | 0.23 / 0.23% |
| Ten sensors changing a second | 36.0 / 38.0% | 2.1 / 2.4% |

That build is from before sensors' numbers shared a frame ([vitro-numbers-together.md](vitro-numbers-together.md)).

**3. The change itself** (2026-12-23, verified). The same busy home on the code of that day, before and after the covered dashboard rests:

| Ten sensors changing a second, behind the photos | S1 Plus | Shelly XL |
|---|---:|---:|
| Dashboard drawing | 11.8% | 21.5% |
| **Dashboard resting** | **1.0%** | **2.0%** |

The cards catch up before the photos go, so a touch waits for them. After three minutes of missed changes, a heavy page took 50 ms on the XL.

**4. The view as it ships** (2026-12-23, verified). Two rounds each, the dashboard resting:

| Share of one core | S1 Plus | Shelly XL |
|---|---:|---:|
| Still home, photos | 0.10 / 0.02% | 0.12 / 0.02% |
| Still home, weather, agenda and music over them | 0.15 / 0.02% | 0.05 / 0.05% |
| Still home, a camera's still picture over them | 0.42 / 0.22% | 0.72 / 0.70% |
| Ten changes a second, photos | 1.37 / 1.14% | 1.94 / 1.91% |
| Ten changes a second, weather, agenda and music over them | 1.22 / 1.12% | 1.99 / 1.84% |

A photo change costs one frame with the view or without it, 42 ms at most.

**5. Opening and closing it 50 times** (2026-12-23, verified, Shelly XL). The app grew from 107 to 159 MB, and the number of views from 726 to 2,294, where it stopped. That was a bug. The view was closed after its layer had left the screen, and by then Android's `View.removeCallbacks` no longer reaches timers posted while the layer was attached. The timer that moves the view kept each closed copy for up to a minute. The one that asks Home Assistant again could have opened a view nobody would close. Both now run on a `Handler` of their own. Unit tests had missed it, because they closed the view while its layer was still on the screen.

With that fixed, the same 50 rounds, read after a garbage collection:

| From the 1st to the 50th | S1 Plus | Shelly XL |
|---|---:|---:|
| Views held, weather, agenda and music | 725 to 725 | 726 to 726 |
| Memory, weather, agenda and music | +19.8 MB | +3.9 MB |
| Memory, photos alone | +20.0 MB | +1.1 MB |

The S1's 20 MB is graphics memory for the photos: it's the same without the view, and with it the growth stops after ten rounds.

**6. A whole night of it** (2026-12-23 to 24, verified, both panels). Every ten minutes the view opened and closed five times, then memory was read after a garbage collection. The screen was off, so nothing was drawn. From the third reading to 07:20:

| | S1 Plus | Shelly XL |
|---|---:|---:|
| Memory | 92.6 to 94.4 MB | 112.3 to 113.4 MB |
| Its Java part | 17.3 to 18.6 MB | 21.3 to 22.5 MB |
| Views held | 245 to 245 | 224 to 224 |

The Java part grew by about 0.15 MB an hour and never leveled off. The first suspect was the test app, which puts off a small callback each second until the screen draws. Two heap dumps on the XL, 100 openings apart, showed that was the smaller share. Exactly 100 more view configs were held, with their cards and JSON, 3.5 KB an opening. The page remembers for each view whether it needs Home Assistant's frontend, keyed by the config object, and lets go of them only with a new dashboard. The view over the screensaver is read anew each time, so its answers were never found again and never let go. It now takes its answer back out (#4154). At 100 openings a day it would have cost about 0.35 MB a day.

Live Java bytes on the XL, in one process, after four garbage collections each (2026-12-24, verified, before the fix). The test app's own callbacks are part of each change:

| Step | Change | Its callbacks |
|---|---:|---:|
| 100 openings with the view | +349,856 | about 11 KB |
| 100 openings of the photos alone | -22,456 | about 10 KB |
| 30 minutes with the photos up | +39,416 | about 35 KB |

So neither the photos nor time adds anything of ours.

One opening of the S1's 270 wasn't ready within four seconds. The made-up Home Assistant on the PC was probably slow to answer, which isn't proven.

## Result

- Build the view, for native cards only, and let the dashboard rest whenever a screensaver covers it.
- Weather, calendar and music overlays inside Photos aren't needed.

## How to reproduce

The measurements used a trial build that isn't in the repo. In Glassworks itself, choose a screensaver and a view under **Screen**, wait for it to start, and read the process's CPU time over a minute with `adb shell cat /proc/<pid>/stat`. This only reads.

## Open questions

- Whether memory stays level over a whole night with the last fix. Unit tests cover the fix itself.
- Web cards and live cameras on the dashboard under the photos keep running, since a page may be playing sound. What they cost there hasn't been measured.
