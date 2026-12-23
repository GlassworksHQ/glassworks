---
topic: display
evidence: verified
---

# Bubble Card's pop-ups drawn natively: what does a pop-up look like, and when is it open?

**Status (2026-12-22): working in tests, and opened on an S1 and an XL with made-up data; not yet tried there with a real dashboard.** Vitro opens and closes Bubble Card 3.4.3's pop-ups itself, in both config formats, when it can draw everything in them. The others still open in Home Assistant's frontend (#3456).

Device: none (host measurements in Chromium at 1.5x). Tools: Bubble Card 3.4.3, frontend 20261125.5, `tools/vitro-parity`.

## Question

Pop-ups are the most used part of Bubble Card, and one on a view sent the whole view, or each opening, to Home Assistant's frontend. What does Vitro need to copy to draw one itself?

## How we got here

A pop-up is a card on the view that draws nothing there. Its link changes the address (`#kitchen`), and Bubble shows the pop-up whose `hash` is the same text. There are two formats:

- **Since 3.2.0**, the pop-up holds its content in its own `cards`, laid out as a sections grid.
- **Before that**, the pop-up is one card of a stack, and the stack's other cards are its content (`isStandalonePopUpConfig`, `cards/pop-up/migration.js`; `prepareStructure`, `cards/pop-up/create.js`). Bubble takes the whole stack off the page while it's closed.

So a closed pop-up can cost Vitro nothing: no view, no web card, no place in the layout. What's in it only matters once it opens, and that is also when Vitro decides whether it can draw it.

## What we tried

1. **Measure 13 pop-ups in four window sizes, dark, and one light** (2026-12-22, verified): both formats, short and long content, no header, no close button, close button on the left, own width and margins, own color. The boxes, colors and masks are in `bubble-pop-up.json`, which `BubblePopUpShapeTest` checks the arithmetic against.
2. **Compare each card type under the two line heights** (2026-12-22, verified in Chromium): the newer format's content sets `line-height: normal`, where Home Assistant's pages use 1.6. Of the types Vitro draws, only those whose text sets no line height of its own change: Markdown (a one-line card is 50 px, not 56.4), glance (98, not 107), and by 3 px the empty dashboard card, the logbook's "No activity found" line and the "Entity not found" warning. Vitro follows it for Markdown and glance. The other three stay 3 px off in a pop-up.
3. **Read Bubble 3.4.3's source for the rest** (2026-12-22, read): how the address opens one, what closes it, and the 0.3 s slide.

## Result

| Part | What Bubble does |
|---|---|
| Size | Starts 56 px from the top. From 600 px wide it's 540 px and centered, else the window's width |
| Surface | The theme's card background, 2% lighter, 88% opaque, with 42 px top corners |
| Behind it | The card background at 60% of its lightness, 80% opaque |
| Header | The pop-up's own button (50 px, or 56 px in the large layout) and a round close button |
| Content, new format | Sections grid. Its ends fade (24 px at the top, 16 px at the bottom) only when it scrolls |
| Content, old format | One card under another, 14 px apart. Its ends always fade (24 and 40 px) |
| Opening and closing | A 0.3 s slide from the bottom |
| Closes on | The close button, a tap outside, a swipe down, the same link again, another view |

**On purpose, not the same as Bubble:**

- **No blur.** Bubble blurs what's behind the pop-up. Vitro doesn't: on a wall panel that's an expensive effect for a surface that's 88% opaque.
- **One Back press.** In Home Assistant, opening a pop-up adds a step to the browser's history, so after closing it Back first goes to the same view. In Vitro, Back closes an open pop-up, and the next press goes to the view before.

**What still opens in Home Assistant's frontend, for that visit only:** a pop-up with an option Vitro doesn't draw yet (`popup_mode`, `popup_style`, `auto_close`, open and close actions, sub-buttons that aren't plain or stand along the bottom, `styles`), one with a card in it Vitro can't draw, one on a Home Assistant with Bubble Card modules, and one whose web cards, with the view's own, are more than the device runs at once. The view under it stays native.

**What still sends the whole view there:** a pop-up with a `trigger`, since only Bubble's own script opens it by itself.

## How long it takes to open

Measured on 2026-12-22 (verified) in a debug build with made-up data: a pop-up with six tiles and an entities card, 15 openings per version on each panel. The time is from the finger lifting to the first frame with the pop-up in it.

| Panel | Every card made first | Cards after the slide (#3596) |
|---|---|---|
| S1 | 429 ms, 600 to 665 the first time | 140 ms, 179 to 225 the first time |
| XL | 456 ms, 600 to 641 the first time | 158 ms, 175 to 221 the first time |

One card takes 20 to 68 ms on these panels, so the slide can't wait for even a few. The sheet slides in with its header alone, and the cards appear one by one from about 0.43 s to 0.76 s (S1) or 0.86 s (XL). Two costs weren't visible in the code: the theme was worked out again for each opening (40 to 75 ms), and the first opening also loaded the sheet's code and icons (about 150 ms). What's left is mostly the sheet and its header, 30 to 90 ms.

## How to reproduce

```
./gradlew :engine-vitro:testDebugUnitTest --tests '*BubblePopUp*' --tests '*PopUpHostTest' --tests '*PopUpLinkHandoffTest'
```

## Next steps

- Draw them on the parity emulator against Home Assistant, now that a case can open one (`popup`, #3543).
- Memory with a pop-up open, on a panel.
