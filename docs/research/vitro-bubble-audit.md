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

1. **Read each file with ours beside it** (2026-12-23, read): `cards/button`, `cards/separator`, `components/base-card`, `components/slider`, `components/sub-button` (without menus and sliders), `tools/tap-actions.js`, `tools/icon.js`, `tools/state-content.js`, `tools/text-scrolling.js`, and of `cards/pop-up` `create.js`, `changes.js`, `backdrop.js` and `slide-to-close.js`. The rest is in [the second reading](#the-second-reading).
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

## The second reading

The pop-up's `helpers.js`, `style.js`, `styles.css`, `backdrop.css` and `view-popups.js`, `src/index.js` and `tools/validate-condition.js` (2026-12-23, read; each difference verified on Home Assistant's page in Chromium, by touch where it's one).

| Branch | What Vitro did | Held by |
|---|---|---|
| `helpers.js`, `clickOutside`: a browser sends no click after a drag, so only a tap beside a pop-up closes it (#3856) | Closed it after a drag too | `aDragOutsideItLeavesItOpen` |
| `styles.css`, `.large .bubble-header-action-button`: the close button is one row square whatever `rows` says, also without a header (#3857) | Made it as tall as the header, and 50 px without one | `BubblePopUpShapeTest`, `PopUpHostTest` |
| `base-card/styles.css`: `--bubble-<type>-border`, `--bubble-<type>-box-shadow` and the ones without a type; `pop-up/styles.css`: `--bubble-pop-up-border`, `--bubble-pop-up-close-button-border` (#3858) | Ignored them | `BubbleFrameTest`, `bubble-card-theme-border` |
| `index.js`, `setConfig`: `grid_options.rows` replaces the card's own `rows` (#3859) | The card's own came first | `bubble-card-rows-twice`, `bubble-card-grid-rows` |
| `index.js`, `getGridOptions`: a card's own `rows` asks the section's grid for as many (#3860) | Took one, so a card beside it landed in another place | `bubble-card-grid-rows` |
| `validate-condition.js`: a missing entity is "unavailable", `not` hides when any of its conditions holds, `view_columns` always holds, a rule that says nothing hides nothing (#3861) | Followed Home Assistant's own rules | `bubble-card-sub-button-conditions` |
| `content-inset.js`: from 768 px a pop-up is centered over the page beside a docked sidebar (#3871) | Centered it over the whole window | `PopUpHostTest` |

**A border or shadow Vitro doesn't draw makes the card a web card:** a dashed border, an `inset` shadow, a color that isn't one. A pop-up opens in Home Assistant's page then.

**The rest only saves time:** `index.js` of the pop-up, `hass-gate.js`, `legacy.js`, `render-gate.js`, `deferred-card-updates.js` and the like skip updates or put them off.

## Different on purpose

- **A slider goes back** to what the entity has when Home Assistant refuses the change, or 5 s after it with nothing new. Bubble leaves it where the finger did. Never while a finger or a key moves it.
- **A name or a state from Home Assistant stays plain text.** Bubble writes them as HTML too, so a device's name could format the page.
- **A climate that can't be turned on gets no temperature.** Bubble sends it anyway. So does one that takes longer than a minute to answer: nobody expects it any more by then.

## Open questions

- A section along the bottom that holds only an empty group pins the row to the top in Bubble and not in Vitro (#3800). No difference showed in the one case drawn.
- None of this has run on a panel.
