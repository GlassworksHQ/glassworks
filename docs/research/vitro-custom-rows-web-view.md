---
topic: display
evidence: verified
---

# Can custom rows of an entities card share one web view?

**Status (2026-12-25): it works, not built.** One transparent page behind the card can draw all of its custom rows, and costs about
the same for three rows as for one. We leave it for now: it would take 6 of 289 sample views out of Home Assistant's page.

Device: Android 10 emulator (x86-64, no graphics chip), and headless Chromium for the first question. Tools: GeckoView as in the
app, rgb-light-card 1.14.0, button-card 7.1.1, Mushroom 5.3.0, mini-media-player 1.16.12.

## Question

An `entities` card with a custom row (`type: custom:rgb-light-card`) opens its whole view in Home Assistant's page, and so does
`picture-elements` with a custom element. Could only the row be a web view? Do these rows draw without Home Assistant's own
elements, and what do several of them in one card cost?

## How we got here

A web view for each row was the simple idea, and the one to rule out: every page costs memory and time. So the other way was
tried beside it, one page as large as the card, behind the native rows, with each custom row at its row's height.

## What we tried

1. **Do they draw in Vitro's page for web cards?** (2026-12-25, verified with `tools/vitro-parity/island-probe.mjs`)

   | Draws | Doesn't |
   |---|---|
   | `rgb-light-card`, `button-card`, `mini-media-player`, `mushroom-entity-card`, `text-element`, `state-attribute-element`, `username-element` | `timer-bar-card` (needs `state-badge`), `fan-mode-button-row` (looks for Home Assistant's page), `secondaryinfo-entity-row` (needs card-tools) |

2. **One shared page or one for each row** (2026-12-25, verified). An instrumented test put `rgb-light-card` rows between native
   rows. Four card scripts were loaded, as on a typical dashboard. The middle of 3 runs:

   | | Until drawn | Memory added |
   |---|---|---|
   | First web view of the app, 1 row | 4.9 s | about 420 MB, 5 more processes |
   | Browser running: 1 page, 1 row | 3.8 s | about 6 MB |
   | Browser running: 3 pages, 1 row each | 4.6 s (the last) | about 42 MB |
   | Browser running: 1 shared page, 3 rows | 3.8 s | about 9 MB |

   Single memory runs differ by up to 40 MB, and the times are an emulator's: compare them only with each other.

## Result

| Question | Answer |
|---|---|
| Can only the row be a web view? | Yes, for 7 of the 10 tried |
| One page for several rows? | Yes. The native rows draw over it, and all six rows showed |
| Worth it now? | No. 6 views of 3 people for an estimated 600 to 900 lines |

## How to reproduce

The throwaway test isn't in the repo. It adds one `WebIslandCardView` to a `FrameLayout`, with a made-up card that places the
rows absolutely, and native rows as later children. Memory is the sum of `dumpsys meminfo` over the app's processes, 10 s after
the last row drew.

## Open questions

- **Touch:** the card would have to pass a finger to the page only over the custom rows. Not tried.
- **A real panel:** nothing ran on one. These views open in Home Assistant's page today, which starts the browser too; how the two
  compare isn't known.
- A row that changes its height, and rows that come and go (`conditional`). Not tried.
- `valetudo-map-card` as an element wasn't tried.
