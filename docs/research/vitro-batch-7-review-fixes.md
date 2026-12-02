---
topic: method
evidence: verified
---

# Vitro batch 7 review fixes: a leaking column, a right-to-left clock and four smaller holes

**Status (2026-12-02): working.** All seven findings are fixed. Each fix has a Robolectric or Node test,
and those tests fail on batch 7's code except where noted below. No device run yet: these change
layout bookkeeping, not what a left-to-right dashboard draws, and the pinned left-to-right tests
(`ClockGeckoLayoutTest`, `NearClosedDeviceParityTest`, `EntitiesColumnTest`) still pass unchanged.

Device: none (Robolectric, SDK 34, hdpi). Tools: Gradle unit tests, Node 24 `node --test`.

## Question

An independent review of batch 7 (`edu/vitro-batch-7` at d679883c2) found two major problems and
five minor ones. Were they real, and what is the smallest fix for each that keeps the parity numbers
the batch pinned?

## How we got here

The two majors had the same shape. Code that was right in the case the batch measured kept a stale
assumption about a case nobody ran: a column that is emptied in bulk, and a dashboard written right
to left. In both, the first step was to find the call the reviewer named, then check the Android
behavior it relies on.

- **`FractionalColumn` kept its rows after they were gone.** The column remembers, per child, the
  height it set (`assigned`), and it cleaned that up only in `removeView`. `LogbookCardView.render()`
  empties the list with `removeAllViews()`, which never calls `removeView`. Every `ViewGroup` removal
  path does end in `onViewRemoved(child)`, though, so the cleanup moved there. The second part of the
  fix was to stop recording `assigned` for `FractionalHeight` children at all. The first measure loop
  skips them, so the entry was never read, only leaked.
- **The clock's fractional shift took START for LEFT.** `row.gravity and HORIZONTAL_GRAVITY_MASK` keeps
  bits 0–2 and drops `RELATIVE_LAYOUT_DIRECTION` (0x00800000), so START (0x00800003) became LEFT and END
  became RIGHT. `LinearLayout` still resolved START against the layout direction and put the grid on the
  right in RTL, and `ClockParts.place()` then shifted it by the LEFT rule, all the way back across the
  card. The fix keeps the relative bit (`RELATIVE_HORIZONTAL_GRAVITY_MASK`) and resolves it with
  `Gravity.getAbsoluteGravity(justify, parent.layoutDirection)` where the shift is computed.
- **`SlotClip`'s comment against its code.** The comment said an empty outline clips everything, but
  the code returned null, which clips nothing. AOSP sides with the comment (read, hwui
  `RenderNode.h`): `nothingToDraw()` is true when `outline.getShouldClip() && outline.isEmpty()`, so a
  view that clips to an empty outline draws nothing. A view with *no* provider is different:
  `View.rebuildOutline` sets no outline (`None`), which clips nothing. The code now returns an empty
  rect for the first case and null for the second.

## What we tried

1. **The leak, reproduced** (2026-12-02, verified). `EntitiesColumnTest.aColumnEmptiedWithRemoveAllViewsKeepsNothingForTheChildrenItHad`
   empties a column 10 times with `removeAllViews`, refilling it each time with `FractionalHeight`
   rows and plain views given an exact height, then removes children with `removeViewAt` and
   `removeViewInLayout`. It checks that the column tracks no more children than it holds
   (`FractionalColumn.tracked`). On batch 7's code the count grew with every refill.
   `LogbookCardTest.renderingAgainAndAgainKeepsNothingForRowsThatAreGone` checks the same on a real
   logbook across 20 stream events. It passes on batch 7's code too, because the logbook's rows there
   round to the height they measure at, so nothing was recorded in `assigned`. It guards the card
   path; the column test is the one that catches the leak.
2. **The clock in RTL** (2026-12-02, verified). `ClockGeckoLayoutTest.aRightToLeftDashboardPutsAStartClockAtTheRightAndAnEndClockAtTheLeft`
   lays the same card out with `justify-content` set to start, center and end, in both directions. Start
   in RTL must land where end does in LTR, center must match, and end must match LTR's start. On batch
   7's code, RTL start drew at LTR's start. Robolectric only resolves RTL once the application has
   `FLAG_SUPPORTS_RTL`, so the test sets it.
3. **The icon row's "x" path, cached** (2026-12-02, verified). `IconRowLayout` now keeps `haIconParts`
   per typeface, text size and density. `EntitiesColumnTest.anIconRowWorksOutItsIconsLineBoxOnceForItsFont`
   lays three icon rows out six times at two widths and expects one computation each.
4. **A zero-size dial's glow** (2026-12-02, verified). `GeckoDialBox.size` is 0 for a card narrower
   than the dial's 16 px margin, or when its container is under half a CSS px tall (1 device px at
   3x), and `RadialGradient` throws for a radius ≤ 0. `drawGlow` now skips it.
   `ThermostatCurrentLineTest.aHeatingDialWithNoRoomDrawsWithoutItsGlow` gives a heating dial a 0 px
   box in a 40×1 px view and draws it. On batch 7's code that threw `IllegalArgumentException:
   ending radius must be > 0`. A whole card at 12 px doesn't reach the glow, because its dial view
   is 0 px tall and `onDraw` returns first.
5. **The date's x-height from its own font** (2026-12-02, verified; the test is new with the helper,
   so it can't fail on batch 7's code). `GeckoMiddleIcon.xHeight(paint)` reads the "x" glyph's path
   height, which has no overshoot. Roboto reads 1082/2048 of the em, as the old constant did, so the
   clock-date numbers stay. The first version of the test expected Inter's `sxHeight` (1118/2048) at
   24 px and got 1083.6. Inter is a variable font, and its `opsz` axis lowers the x-height:
   ```
   $ python3 -c "...instancer.instantiateVariableFont(inter, {'wght': 400, 'opsz': N})..."   # "x" bounds, OS/2 sxHeight
   14 (65, 0, 1053, 1118) 1118
   24 (45.6, 0, 1028.0, 1083.6) 1084
   32 (30, 0, 1008, 1056) 1056
   ```
   Vitro sets `opsz` from the font size (`Inter.opticalSize`), and GeckoView's FreeType fonts read the
   varied `sxHeight` (MVAR `xhgt`), so reading the glyph of the varied face follows it, where a
   constant for Inter would have been wrong at every size but 14 (**read**: fontTools on
   `core/src/main/res/font/inter.ttf`). `ClockGeckoLayoutTest.theDatesMiddleIsHalfItsOwnFontsXHeight`
   pins Roboto, and Inter at `opsz` 14 and 24.
6. **The content script's Roboto timer** (2026-12-02, verified). It stopped only once it found a face.
   It now stops after 600 empty 50 ms ticks (30 s), and a face defined before then is still loaded.
   The `parity-extension.test.mjs` test fails on batch 7's script.

## What it rules out

- An `onViewRemoved` cleanup covers `removeAllViews`, `removeViewAt`, `removeViews` and
  `removeViewInLayout`. No owner needs to call `removeView` one row at a time to stay leak-free.
- Inside the grid, the clock's parts stay left to right in RTL (the digits, then seconds and AM/PM).
  Whether HA's grid flips them under `direction: rtl` wasn't checked against a right-to-left HA page.
  **Untested.**
