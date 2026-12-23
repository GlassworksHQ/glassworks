---
topic: display
evidence: verified
---

# Bubble Card's merged parts, read again branch by branch: what did the pictures miss?

**Status (2026-12-23): working in tests, not yet on a panel.** Vitro's Bubble Card buttons, separators, sliders, sub-buttons and pop-ups had been checked with pictures and measurements. Reading Bubble Card 3.4.3's source next to ours, one branch at a time, found eight more differences. They're fixed, and what differs on purpose is listed below.

Device: none (Home Assistant's page in Chromium at 1.5x, Robolectric). Tools: Bubble Card 3.4.3, frontend 20261125.5, `tools/vitro-parity`.

## Question

A picture shows one state of one configuration. It says nothing of a blank option, a swipe, a refused command or the order of two calls. Does Vitro do in each branch of Bubble's code what Bubble does?

## What we tried

1. **Read each file with ours beside it** (2026-12-23, read): `cards/button`, `cards/separator`, `components/base-card`, `components/slider`, `components/sub-button` (without menus and sliders), `tools/tap-actions.js`, `tools/icon.js`, `tools/state-content.js`, `tools/text-scrolling.js`, and of `cards/pop-up` `create.js`, `changes.js`, `backdrop.js` and `slide-to-close.js`. Not read again: the pop-up's `helpers.js` and `styles.css`, measured in [vitro-bubble-pop-up.md](vitro-bubble-pop-up.md).
2. **Drew each suspect on Home Assistant's page** (2026-12-23, verified in Chromium), or wrote a test where a picture can't show it.

## Result

| Branch | What Vitro did | Held by |
|---|---|---|
| `slide-to-close.js`, `handleTouchMove`: a touch whose first move is sideways or up never closes a pop-up (#3797) | Only counted how far down the finger went: 260 px across and 52 down closed it | `aTouchThatStartsSidewaysOrUpNeverMovesIt` |
| `state-content.js`, `config.show_state ?? stateButton`: a blank option is not set (#3793) | Read it as `false`, and hid the state. A blank `button_type` made a button that did nothing | `aBlankOptionIsNotSet`, `bubble-card-blank-options` |
| `utils.js`, `setLayout`: sub-buttons along the bottom turn `normal` and an unset masonry layout into `large` (#3795) | Kept the normal one, 50 px for 56 | `subButtonsAlongTheBottomMakeACardLarge`, `bubble-card-bottom-large` |
| `styles.css`, `.fixed-top .bubble-content-container { overflow: hidden }`: the icon gives way on a narrow card (#3791) | Kept the icon and pushed a sub-button out | `onANarrowCardWithSubButtonsAlongTheBottomTheIconGivesWay`, `bubble-card-narrow-bottom` |
| `styles.css`, `.bubble-name-container { justify-content: center }`: wrapped lines are cut at both ends (#3792) | Started them at the card's top edge | `aNameAndAStateThatWrapStayInTheMiddle`, `bubble-card-wraps` |
| `icon.js`, `getIcon`: nothing without an entity or an icon (#3794) | Drew a bookmark | `aNameButtonWithoutAnIconHasAnEmptyCircle`, `bubble-card-name-only` |
| `text-scrolling.js`, `setHtml`: a name is HTML (#3796) | Showed the tags. Now a card whose own name has one is a web card, and `&amp;` and its like show as their character | `aNameSaysWhatItsCharactersStandFor`, `native-options-cases.json` |
| `slider/changes.js`, `updateEntity`: a climate that is off gets its temperature once `turn_on` is answered (#3799) | Sent both at once | `aClimateThatIsOffIsTurnedOnFirst` |

**Nothing Bubble does on touch-down sends anything,** but its media player's mute ([vitro-bubble-media-player.md](vitro-bubble-media-player.md)) and a slider that sends as it moves (`slider_live_update`).

## Different on purpose

- **A slider goes back** to what the entity has when Home Assistant refuses the change, or 5 s after it with nothing new. Bubble leaves it where the finger did. Never while a finger or a key moves it.
- **A name or a state from Home Assistant stays plain text.** Bubble writes them as HTML too, so a device's name could format the page.
- **A climate that can't be turned on gets no temperature.** Bubble sends it anyway. So does one that takes longer than a minute to answer: nobody expects it any more by then.

## Open questions

- A section along the bottom that holds only an empty group pins the row to the top in Bubble and not in Vitro (#3800). No difference showed in the one case drawn.
- None of this has run on a panel.
