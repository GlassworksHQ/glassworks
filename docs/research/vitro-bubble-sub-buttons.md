---
topic: display
evidence: verified
---

# Bubble Card's sub-buttons drawn natively: where do they stand, and what color are they?

**Status (2026-12-22): working in tests and on the parity emulator, not yet on a panel.** Vitro draws Bubble Card 3.4.3's plain sub-buttons on buttons, separators and pop-up headers (#3544). A card with one that opens a menu or is a slider still goes to a web card.

Device: none (host measurements in Chromium and Firefox, and the parity emulator's GeckoView 159, all at 1.5x). Tools: Bubble Card 3.4.3, frontend 20261125.5, `tools/vitro-parity`.

## Question

Sub-buttons are on 29% of the Bubble cards in the public dashboards we looked at, and one sent its whole card to a web card. 435 of the 513 such buttons, separators and pop-ups use only the plain kind. What does Vitro need to copy to draw those?

## How we got here

Bubble lays them out with nested flexboxes, and most of the rules are in `components/sub-button/styles.css`. Reading them gave the arithmetic, but not all of it: some widths depend on how the browser sizes a flexbox around its content. So we measured Bubble's own boxes in a browser and checked the arithmetic against those, then compared whole cards on the parity emulator.

## What we tried

1. **Measure 21 sub-button layouts on a 500 and a 300 px card** (2026-12-22, verified in Chromium): one to three buttons, icon positions, own widths and heights, groups in rows and columns, and a bottom row with every alignment. The boxes are in `bubble-sub-buttons.json`, and `BubbleSubLayoutTest` checks all of them.
2. **Measure the same layouts in the desktop Firefox Playwright ships** (2026-12-22, verified, and the wrong model for GeckoView 159). It sizes the box around the buttons with their 36 px minimum and their padding added up, so an icon alone draws 36 px wide but takes 52, and the card's name ends 16 px early. We copied that at first. On the emulator, GeckoView 159 doesn't do it, and neither does Chromium, so Vitro doesn't either.
3. **Read the colors of 24 sub-buttons in both themes** (2026-12-22, verified in Firefox), from the parity case's own dashboard. `BubbleSubButtonTest` compares them.
4. **Measure the two grid layouts** (`large-2-rows` and `large-sub-buttons-grid`) at 0.4 to 3 rows with one to six buttons, on their own and in groups (2026-12-22, verified in Chromium): 113 layouts on both widths, 226 more cases for `BubbleSubLayoutTest`. Desktop Firefox again adds the padding to each column (52 px for an icon alone). GeckoView 159 on the emulator doesn't, as before.

## Result

| Part | What Bubble does |
|---|---|
| Size | 36 px tall, 8 px of padding, at least 36 px wide, 8 px apart and from the card's edges |
| Icon | 20 px alone, 16 px beside text and 4 px from it. A picture is 20 px, or fills the button when alone |
| Text | 12 px: the name, then the state line, joined by " · ". It scrolls when it doesn't fit |
| Off | The icon background color |
| On | The accent color, or a light's own color a step darker (lighter on a light theme). Red when unlocked or in error |
| On, over a card of nearly the same color | One more step away, so it can be told apart |
| Text color | The theme's, unless the other tone has more contrast with the state color |
| A bottom row | Its buttons share the width. The card's icon and name move to the top |
| `large-sub-buttons-grid` | Cells filled column by column, one row of buttons for each row of the card. A part of a row leaves only one row |
| `large-2-rows` | The same with two rows of buttons for each row of the card, 20 px tall, 4 px apart, their content at the start |
| One button alone in either | In the middle of the card's height |
| No entity of its own | The card's |

**What still goes to a web card:** a menu or a slider (the rest of #3544), a template in any option (#3388), an icon over or under its text in `large-2-rows` (20 px is too short for both), and `visibility` conditions on a time, a location or a template. A sub-button on a `select` entity is a menu even when it doesn't say so.

**Not the same on purpose:** Bubble fades color changes over half a second. Vitro changes them at once, as it does on the card itself.

## How to reproduce

Run Bubble Card on the parity tool's fake Home Assistant (`startFake` in `tools/vitro-parity/lib/fake.mjs`), open it in Firefox at a scale of 1.5, and read `getBoundingClientRect` for each `.bubble-sub-button`. Nothing outside the fake server is touched.

## Open questions

- Memory and drawing time on a small panel with many sub-buttons aren't measured.
