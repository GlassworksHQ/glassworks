---
topic: display
evidence: read
---

# Vitro: what a Bubble Card's `styles` has to beat

**Status (2026-12-22): read from the source, not drawn yet.** For #3545: plain CSS in a button's or a separator's
`styles`. Everything here is from Bubble Card 3.4.3's source (`src/`), the version `tools/vitro-parity/cards.json` pins.

## Where the text goes

`handleCustomStyles` (`tools/style-processor.js`) puts the card's `styles` in a `<style id="bubble-styles">`, the last child
of the card's `ha-card`. Bubble's own rules are in a `<style>` inside the card's main container, before it. So with equal
specificity the card's rule wins, and only two things beat it:

- a rule of Bubble's with more classes in its selector, unless the card's has `!important`;
- a value Bubble sets on the element itself (`element.style`), unless the card's has `!important`.

None of the properties below is `!important` in Bubble's rules.

## The elements

| Selector | Element | On |
|---|---|---|
| `ha-card`, `:host` | the card, and the element around it | both |
| `.bubble-button-card-container` | the main container, also `.bubble-container` (added "for backward compatibility", `cards/button/create.js`) | buttons |
| `.bubble-button-background` | the layer over it, also `.bubble-background` | buttons |
| `.bubble-icon-container` | the icon's circle | buttons |
| `.bubble-icon` | the `ha-icon`, also `.bubble-main-icon` on a button | both |
| `.bubble-name` | the name | both |
| `.bubble-state` | the state line | buttons |
| `.bubble-line` | the line | separators |

## What wins without `!important`

| Property | Bubble's own | The card's wins without `!important` |
|---|---|---|
| `.bubble-icon` `color` | inline, on every update (`changeIcon`; `inherit` while off) | on a separator only |
| `.bubble-icon` `opacity` | `.is-off .bubble-main-icon` 0.6, `.is-on .bubble-main-icon` 1 | on a separator, or where the card has neither class (no state, a degree unit) |
| `.bubble-icon` `--mdc-icon-size` | `.large .bubble-icon-container` sets 24 px on its parent | yes: a value on the element itself beats an inherited one |
| `.bubble-name`, `.bubble-state` text | `.bubble-name`, `.bubble-state`, `.state-without-name` | yes |
| `.bubble-line` all | `.bubble-line` | yes |
| `.bubble-button-card-container` `background` | `.bubble-container` | yes |
| `.bubble-button-card-container` `border`, `box-shadow` | `.bubble-container` | yes |
| `.bubble-button-card-container` `border-radius` | `.bubble-container`, and `.large .bubble-container` | in the `normal` layout only |
| `.bubble-icon-container` `background`, `border-radius`, `opacity` | `.bubble-icon-container` | yes |
| `.bubble-button-background` `background` | `.bubble-background` | yes |
| `.bubble-button-background` `opacity` | inline (`applyColorChange`: 1, .7 or .5) | no |
| `ha-card` `--bubble-*` | nothing on the card but `--bubble-button-background-color`, inline | yes |

## What follows from it

- **The container's corners don't move the others.** `.bubble-background` and `.bubble-wrapper` keep their own radius, so a
  container with small corners shows the round ones of an "on" background inside it.
- **`background` resets the color.** `background: none` is a transparent color, and a later `background-color` still wins.
- **A `--bubble-*` on `ha-card` reaches everything below it**, the sub-buttons too. The same name in the theme loses to it.
- **`.bubble-icon` is not a sub-button's icon** (`.bubble-sub-button-icon`), nor is `.bubble-name` its name.

## What Vitro takes

One selector, property or value outside `native-options.json`'s `bubbleStyles` sends the whole card to a web card. That
includes a state class or a pseudo-class (`.is-on .bubble-icon`, `.bubble-icon:hover`), a combinator, a list with one
selector it doesn't know, an `@` rule, a template, and an escape. Comments are dropped, as CSS does.
