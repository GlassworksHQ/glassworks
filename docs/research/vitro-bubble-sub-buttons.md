---
topic: display
evidence: verified
---

# Bubble Card's sub-buttons drawn natively: where do they stand, and what color are they?

**Status (2026-12-28).** Vitro draws Bubble Card 3.4.3’s plain sub-buttons, always-visible sliders and supported menus on buttons, separators, standalone rows and pop-up headers. We used synthetic entities in tests and on the parity emulator. We have not tried this on a physical panel.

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
5. **Measure the menus,** closed and open, in both themes (2026-12-23, verified in Chromium 141 at 1.5x, with the parity cases' own dashboard, `bubble-card-menus-dark` and `-light`).
6. **Run Bubble's own `helpers.js` and `lists.js` in Node** over every list and kind of entity it knows (2026-12-23, verified). The answers are in `bubble-menus.json`, and `BubbleMenuModelTest` compares Vitro's options, commands, names and icons with them.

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

### Menus

| Part | What Bubble does |
|---|---|
| Which ones | A `select` or `input_select` entity, a `select_attribute`, or `sub_button_type: select`. An explicit type wins |
| Arrow | A 24 px chevron after the text, in a box 24 px wide (16 with nothing else in the button, none with `show_arrow: false`). It turns over in 0.2 s while the menu is open |
| Icon | Its own, else the chosen option's, else the entity's |
| Background | The off color, whatever the state |
| Too narrow | The text and the arrow's box shrink alike. The text counts as wide as it is while it scrolls: twice itself and its separators |
| While open | A 2 px accent border |
| The menu | Right under the button's middle, at least 200 px wide, 32 px corners, 8 px over and under the rows. It opens upward where there's more room |
| A row | 48 px tall, 8 px from the sides, 24 px corners. The chosen one has the accent color, medium weight and the theme's text color |
| A tap | Opens the menu. `tap_action` is ignored. With a `double_tap_action` it waits for a second tap |
| A pick | One command. The option it already has sends nothing |

**Not the same on purpose:**

- A tap outside only closes the menu. In a browser it can also press what's under it.
- Back closes the menu instead of leaving the view.
- When the list changes while it's open, the menu closes. Bubble puts other options under your finger.
- When the device goes or is unavailable, the menu closes and nothing is sent. Bubble keeps it open.
- The menu doesn't open with nothing in it.
- A row picked with a keyboard shows a focus ring, which Bubble hides.
- The menu opens and closes at once, without Home Assistant's fade.

**Stacked menus.** With `content_layout: icon-top` or `icon-bottom`, the icon keeps its height. The name and the dropdown share the remaining space in proportion to their heights. In GeckoView a 36 px button with a 16 px icon leaves 20 px for a 19.2 px label and a 36 px dropdown. Only the first 7 px of the label fit. Hiding the arrow removes its width but leaves the dropdown in the stack. A taller button leaves more room for the label.

**Alarm modes.** An `alarm_control_panel` sub-button with `select_attribute: alarm_modes` lists the modes its features allow, plus Disarmed. The menu follows `components/dropdown/alarm.js`, `create.js` and `keypad.js`. Arming asks for a code when the panel requires one. Disarming asks whenever the panel has a code format. Text codes open More Info. For numeric codes, Home Assistant can supply its own saved default. If it has none or the lookup takes longer than 1.5 seconds, the menu shows a keypad. A late answer cannot submit the code.

The keypad keeps up to 16 digits for this opening. Only the count is announced. Losing the connection, dismissing the menu or losing the panel clears the entry. A state change cancels an arming choice. Disarm stays available through the change from pending to triggered so someone can finish typing. A refused call needs a new entry. If the outcome is unknown, the menu closes without retrying.

**What still goes to a web card:** unsupported slider options (#3544), a template in any option (#3388), an icon over or under its text in `large-2-rows` (20 px is too short for both), and `visibility` conditions on a time, a location or a template.

**Not the same on purpose:** Bubble fades color changes over half a second. Vitro changes them at once, as it does on the card itself.

## How to reproduce

Run Bubble Card on the parity tool's fake Home Assistant (`startFake` in `tools/vitro-parity/lib/fake.mjs`), open it in Firefox at a scale of 1.5, and read `getBoundingClientRect` for each `.bubble-sub-button`. Nothing outside the fake server is touched.

## Open questions

- Memory and drawing time on a small panel with many sub-buttons aren't measured.
