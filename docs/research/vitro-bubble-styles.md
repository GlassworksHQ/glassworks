---
topic: display
evidence: read
---

# Vitro: what a Bubble Card's `styles` has to beat

**Status (2026-12-22): read from the source and drawn (`cards/BubbleStyles.kt`), compared with Home Assistant's page by the
`bubble-styles-*` cases.** For #3545: plain CSS in a button's or a separator's `styles`. Everything here is from Bubble Card 3.4.3's source (`src/`), the version `tools/vitro-parity/cards.json` pins.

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
| `.bubble-button-background` `opacity` | inline (`applyColorChange`: 1, .7 or .5) on a switch, slider or state button, nothing on a `name` one | on a `name` button only |
| `ha-card` `--bubble-*` | nothing on the card but `--bubble-button-background-color`, inline | yes |

## Between two rules of the card's own

| Two declarations | What wins | Checked by |
|---|---|---|
| The same property of one element, in one rule or two | the later one | `inOneTextTheLaterRuleWinsAndImportantFirst` |
| One of them `!important` | that one, before or after the other | the same |
| Both `!important` | the later one | the same |
| `background` and `background-color` | as if they were one property: both are the color here | `backgroundAndBackgroundColorAreOneColor` |
| One `--bubble-*` on `ha-card` and on `:host` | `ha-card`'s, even against an `!important` on `:host` | `haCardsVariableBeatsHostsWhateverIsImportant`, `bubble-styles-card-variables-*` |

The last one isn't a contest: `:host` is the element around `ha-card`. `ha-card` inherits a variable from it only while it
declares none itself. For the same reason a `var()` in a `:host` rule can't see what `ha-card` sets.

Each selector on Vitro's list names one element by one class, so a rule's weight never decides between two of the card's own.

## What Bubble's scripts read

A stylesheet reads a `--bubble-*` where the element is, so the card's own counts. `resolveCssVariable` (`tools/utils.js`)
reads it from the page's `<body>`, so there the card's own doesn't:

- **a light's "on" background**, worked out from the page's `--bubble-light-color`. Its icon follows the card's, being a `var()`.
- **whether the icon's circle is light**, which dims a light's color by a fifth.
- **whether a sub-button's color is nearly the one behind it.** One that needs no step keeps its `var()`, so then the card's
  accent color shows.

Bubble sets two variables of its own that a card can name: `--bubble-default-color` on the page, which Vitro works out as
Bubble does, and `--bubble-button-background-color` on the card, from the entity's state. A card that names the second one is a
web card.

## What follows from it

- **The container's corners don't move the others.** `.bubble-background` and `.bubble-wrapper` keep their own radius, so a
  container with small corners shows the round ones of an "on" background inside it.
- **`background` resets the color.** `background: none` is a transparent color, and a later `background-color` still wins.
- **A `--bubble-*` on `ha-card` reaches everything below it**, the sub-buttons too. The same name in the theme loses to it.
- **`.bubble-icon` is not a sub-button's icon** (`.bubble-sub-button-icon`), nor is `.bubble-name` its name.

## What Vitro takes

One selector, property or value outside `native-options.json`'s `bubbleStyles` sends the whole card to a web card. That
includes a state class or a pseudo-class (`.is-on .bubble-icon`, `.bubble-icon:hover`), a combinator, a list with one
selector it doesn't know, an `@` rule, a template, and an escape. A comment is taken out and leaves no space, as Bubble does it
(`cleanCSS`, `tools/clean-css.js`): `.bubble-/**/icon` is `.bubble-icon`.

The limits: 4,000 characters, 200 declarations (one in a rule with three selectors counts three times), 200 characters in a
value, five `var()` inside each other, and 38 px for an icon: a larger one makes its circle larger, and moves the text.

### A theme that says something else

`var(--my-panel)` is a color in one theme and a gradient in the next, so the config alone can't say whether Vitro can draw
the card. It's decided as the view is built, which a theme change does again:

- **A value Vitro reads as a color** is drawn.
- **A variable that isn't there** leaves the property unset, as in CSS: no background, the inherited text color. The rule
  before it doesn't come back. One the theme defines in a circle isn't there either, and a `var()` of it takes its fallback.
- **Anything else** (a gradient, a picture, `color-mix()`, an empty value) makes the card a web card, and Vitro's again once
  there's a color. Only a color the card draws counts: a separator doesn't mind a gradient behind a button's background.

The theme's variables are worked out on the page, before the card sets any: `--my-text: var(--bubble-accent-color)` in a theme
is the page's accent color, whatever the card sets on itself. Those the cards around it set with card-mod count as well.

Such web cards count toward the pages a view may open. Without Bubble Card's script among the dashboard's resources, the view
opens in Home Assistant's frontend. If the theme then has a color again, the view comes back to Vitro at the next visit to the
dashboard, not while Home Assistant's page is showing.

A card without `styles` stays native. Under a theme with a gradient behind one of Bubble's own colors, that part has no
background, as on Home Assistant's page: `background-color` takes no gradient, and the next color in Bubble's list is only for a
name without a value. A pop-up's close button has `background`, which does draw it, so such a pop-up opens in Home Assistant's
frontend.
