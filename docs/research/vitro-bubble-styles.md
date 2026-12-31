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
| `ha-card`, `:host` | the card, and the element around it (`ha-card` is detached on pop-ups) | buttons, separators, media players (`:host` on pop-ups too) |
| `.bubble-button-card-container` | the main container | buttons, pop-up headers |
| `.bubble-container` | the main container (same element as `.bubble-button-card-container` on buttons) | buttons, separators, media players, pop-up headers |
| `.bubble-button-background` | the layer over it, also `.bubble-background` | buttons, pop-up headers |
| `.bubble-icon-container` | the icon's circle | buttons, media players, pop-up headers |
| `.bubble-icon` | the `ha-icon`, also `.bubble-main-icon` on a button | all |
| `.bubble-name` | the name | all |
| `.bubble-state` | the state line | buttons, pop-up headers |
| `.bubble-line` | the line | separators |
| `.bubble-range-fill` | the slider fill bar (`components/slider/styles.css`) | slider buttons, media-player volume sliders |
| `.bubble-sub-button`, `.bubble-sub-button-1`…`-N` | sub-buttons (`components/sub-button/changes.js` 1-based numbering) | all with `sub_button` |
| `.bubble-pop-up` | the pop-up shell (`cards/pop-up/create.js`, `styles.css`) | pop-ups |
| `.bubble-pop-up-background` | the absolute fill layer inside the shell (`z-index: 0`) | pop-ups |
| `.bubble-pop-up-container` | the scrollable content container | pop-ups |
| `.bubble-close-button`, `.bubble-close-icon` | the header close button and its `span.bubble-header-action-icon` | pop-ups with header + close button |
| `.bubble-backdrop` | the scrim (in its own shadow root `backdropHostElement`) | pop-ups without `hide_backdrop` |

## What wins without `!important`

On a **pop-up**, `confineCssToPopupChrome` (`tools/style-processor.js:177`) appends `:not(.bubble-cards-grid-container, .bubble-cards-grid-container *)` to every selector except `:host` / `:root`. That adds `(0,1,0)` specificity, raising every 1-class selector in a pop-up's `styles` to `(0,2,0)` after Bubble's stylesheets.

| Property | Bubble's own | The card's wins without `!important` |
|---|---|---|
| `.bubble-icon` `color` | inline, on every update (`changeIcon`; `inherit` while off) | on a separator only |
| `.bubble-icon` `opacity` | `.is-off .bubble-main-icon` 0.6, `.is-on .bubble-main-icon` 1 `(0,2,0)` | on a separator, where the card has neither class, or on a pop-up header (confined to `(0,2,0)`) |
| `.bubble-icon` `--mdc-icon-size` | `.large .bubble-icon-container` sets 24 px on its parent | yes: a value on the element itself beats an inherited one |
| `.bubble-name`, `.bubble-state` text | `.bubble-name`, `.bubble-state`, `.state-without-name` | yes |
| `.bubble-line` all | `.bubble-line` | yes |
| `.bubble-button-card-container`, `.bubble-container` `background`, `border`, `box-shadow` | `.bubble-container` `(0,1,0)` | yes |
| `.bubble-button-card-container`, `.bubble-container` `border-radius` | `.bubble-container` `(0,1,0)`, and `.large .bubble-container` `(0,2,0)` | in `normal` layout, or on a pop-up header (confined to `(0,2,0)`) |
| `.bubble-icon-container` `background`, `border-radius`, `opacity` | `.bubble-icon-container` | yes |
| `.bubble-button-background` `background` | `.bubble-background` | yes |
| `.bubble-button-background` `opacity` | inline (`applyColorChange`: 1, .7 or .5) on a switch, slider or state button, nothing on a `name` one | on a `name` button only |
| `.bubble-range-fill` `background` | `.slider-use-light-color` / `.slider-use-accent-color` `!important` while on; `.is-light .bubble-range-fill` `(0,2,0)` on lights; `.is-color-slider .bubble-range-fill` `(0,2,0) !important` on hue/saturation/white_temp | only when off on a non-light slider (color sliders never accept 1-class overrides) |
| `.bubble-range-fill` `opacity` | `.slider-use-accent-color` `(0,1,0)`; `.is-light .bubble-range-fill` `(0,2,0)`; `.is-color-slider .bubble-range-fill` `(0,2,0) !important` | on non-light sliders (color sliders never) |
| `.bubble-range-fill` `border-radius` | none | yes |
| `.bubble-sub-button` / `-N` `background` | `.background-on` / `.background-off` `(0,1,0)`; `.bubble-sub-button.is-select.background-on` `(0,3,0)` | everywhere except an active menu (`is-select` + on) |
| `.bubble-sub-button` / `-N` `color`, `opacity`, `border`, `border-radius`, text | `.bubble-sub-button`, `.bright-background`, `.dark-background` `(0,1,0)` | yes |
| `.bubble-pop-up` `background`, `border`, `border-radius`, `box-shadow`, `opacity` | `.bubble-pop-up` `(0,1,0)`, `.is-popup-opened` `(0,1,0)` | yes (confined to `(0,2,0)`); `.bubble-pop-up-background` paints over `.bubble-pop-up` |
| `.bubble-pop-up` `--bubble-pop-up-background-color` | inline on `.bubble-pop-up` (`create.js:356`) | never on `:host`; only with `!important` on `.bubble-pop-up`; without `!important` on `.bubble-pop-up-background` |
| `.bubble-pop-up-background` all | `.bubble-pop-up-background` `(0,1,0)` | yes |
| `.bubble-pop-up-container` `background`, `gap`, `opacity`, `--bubble-pop-up-gap` | `.bubble-pop-up-container` `(0,1,0)` | yes (`gap` spaces legacy stack cards; `--bubble-pop-up-gap` sets standalone top reserve) |
| `.bubble-close-button` `background`, `border`, `border-radius`, `opacity`, `box-shadow` | `.bubble-header-action-button` `(0,1,0)` | yes (`.bubble-close-button { color }` doesn't reach `.bubble-header-action-icon`, which sets its own `color`) |
| `.bubble-close-icon` `color`, `opacity` | `.bubble-header-action-icon` `(0,1,0)` | yes |
| `.bubble-backdrop` `background`, `opacity` | `.bubble-backdrop` `(0,1,0)`, `.bubble-backdrop.is-visible` `(0,2,0)` | yes: `handleCustomStyles` confines `.bubble-backdrop` to `(0,2,0)` after `backdrop.css` |
| `:host` / `.bubble-backdrop` `--bubble-backdrop-background-color` | none inline (`.bubble-backdrop` lives in `backdropHostElement`'s shadow root) | yes on `:host` and `.bubble-backdrop`; `.bubble-pop-up` does not reach it |
| `ha-card` `--bubble-*` | nothing on the card but `--bubble-button-background-color`, inline | yes (not on pop-ups, where `ha-card` is detached) |
| `cursor` (any listed selector) | pointer / resize / default | no-op on touch panels |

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

## Backgrounds, sizes and scrolling

Bubble sets the button's background to 100% of the content box. With a 4 px border inside a 324 × 50 px button,
Gecko measures a 332 × 58 px layer. It starts at x = 0 in LTR and x = −8 in RTL, with y = −4 in both.
Bubble also writes `background: none` and a 16 px radius inline on `ha-card` (`tools/init.js`). A color behind
the button needs `!important` to show in the corners.

The parent still clips the layer. The layer's own radius shapes its fill and border. Its text color has no
visible effect because the text lives in a sibling. The container's color reaches the name and state by inheritance.

A main icon inherits `--mdc-icon-size` from its circle unless the icon sets its own size. The large layout gives
the circle a more specific 24 px rule. A sub-button icon has its own 16 or 20 px rule. Explicit `inherit` on it
leaves HA's 24 px default in the absence of an inherited size. Pictures keep their own geometry.

Sub-button dimensions are border-box sizes. A width in CSS still has a 36 px minimum. A width written inline
by `applyWidthStyles` and the two-row layout's 20 px height both need `!important` to override. An inline slider
replaces the sub-button element and keeps the slider's own geometry.

The marquee compares the text width to the fractional width from `getBoundingClientRect()` with a tolerance of
half a CSS pixel (`tools/text-scrolling.js`). Snapping both edges first could turn a fitting 19.6 px “Fan” into
a scrolling label inside 19 device pixels. The tests cover both sides of the threshold at five densities (#5032).

## Templates

Bubble 3.4.3 detects `{{` or `{%` in a name, icon or state item (`tools/jinja.js`). Vitro asks Home Assistant
to render each distinct template and variable combination once per card. A reference to `entity` or `config`
adds both `entity` and `config.entity`, using the sub-button's own entity when present. Only references to
`user` add the signed-in name. Answers are plain text. An empty templated name stays empty, and a state item
that renders the word `state` displays that word. Pending items still follow Bubble's state-line fallback.

A button can also use Jinja to choose fixed colors on `ha-card`, `.bubble-button-background`, `.bubble-icon`,
`.bubble-name` and `.bubble-state`. Write each `if`, `elif`, `else`, `endif` or assignment with `set` on its own
line. The engine, site and audit script check all branches together against `bubbleButtonColors`. HA renders the
whole stylesheet and the existing controls repaint in place. Vitro checks each answer against the same color rules
and resolves its variables in the current theme. If the answer falls outside those rules or a color resolves to a
gradient, the web card takes over until the view is rebuilt. A theme change builds the card again.
Substitutions that can generate arbitrary properties,
values or selectors still need the web card.

Bubble's JavaScript interpolation in `styles` uses `${…}` and can read HA state, call helpers, update icons and
mutate the DOM (`tools/style-processor.js`). Vitro leaves those cards on the web. A plain name containing a dollar
expression displays it literally (`getName` in `tools/utils.js`). Bubble does not interpret button-card's triple
brackets as its JavaScript syntax.

## What Vitro takes

A selector, property or value outside the style rules in `native-options.json` sends the whole card to a web card. That
includes a state class or a pseudo-class (`.is-on .bubble-icon`, `.bubble-icon:hover`), a combinator, a list with one
selector it doesn't know, an `@` rule, a template outside the subset above, and an escape. A comment is taken out and leaves no space, as Bubble does it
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
