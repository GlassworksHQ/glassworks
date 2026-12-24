# Where Vitro differs from Home Assistant on purpose

Vitro draws a dashboard the way Home Assistant's own page does, and a difference is normally a bug. This page lists the ones we chose, so nobody "fixes" them and a comparison can skip them.

**Adding one:** write what happens in Home Assistant, what Vitro does instead and why, with the issue and the test that holds it. If you only read Home Assistant's source and didn't try it, say so.

What Vitro doesn't draw yet isn't listed here: the [compatibility checker](https://www.glassworks.dev/vitro#vitro-check) says that for your dashboard. Home Assistant quirks that Vitro copies are in [vitro-upstream-bugs.md](research/vitro-upstream-bugs.md).

## Questions before an action

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A fast double tap on something that asks first | The dialog takes taps while it fades in, so the second tap can press OK (read in the source, not tried) | OK, and Submit for a code, ignore a touch that begins less than 250 ms after the dialog opens. Cancel, keys and TalkBack work at once | A confirmation or a code protects something | #3928, `HaConfirmDialogTest`, `HaCodeDialogTest` |
| A question still open when the panel signs in again or moves to another Home Assistant | Not compared | The confirmation or code dialog closes, and nothing runs | Its OK would act on the new Home Assistant, on a lock too | #3886, `VitroSignInTest` |
| A lock's or an alarm's code lookup that answers after such a change | Not compared | The answer is dropped: nothing is sent or asked | The same | #3886, #3934, `RowConfirmationTest`, `MushroomAlarmCardTest` |
| A confirmation with `exemptions` before the signed-in user is known | The page always knows its user | Vitro asks | A question too many is better than one skipped | #3885, `HaConfirmDialogTest` |
| A fast double tap on "Open door" | The second tap opens the door (read in the source, not tried) | The second tap counts once "Really open?" has been there for half a second. An earlier one does nothing, and the question stays | Nobody can have read it yet | #3641, `TileMachineFeaturesTest`, `MoreInfoLockTest` |
| "Done" after "Open door", on a lock that asks for a code | It says "Done" at once, also when the code is then cancelled (read in the source, not tried) | It says "Done" once the call went out. After a cancel it's "Open door" again | "Done" should mean the door was told to open | #3641, `TileMachineFeaturesTest`, `MoreInfoLockTest` |
| "Done" after "Open door", without a connection to Home Assistant | It says "Done" at once (read in the source, not tried) | It doesn't say "Done" | Nothing was sent, so the door stays shut | #3641, `TilePressTest` |
| "Really open?" on a tile that goes off screen | It stays until its five seconds are over (read in the source, not tried) | The tile asks again | Whoever comes back to it hasn't been asked | #3641, `TileMachineFeaturesTest` |

## The dashboard's size

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| Conditions and `vh` sizes while Android's bars show for a moment | The page's height jumps: at 800 px it went to 728 and then 848, with 800 on the screen (seen on GeckoView, Android 10) | The height stays at what's on the screen | A swipe from the edge shouldn't hide a card | #4159, `HostViewportTest` |
| Conditions and `vh` sizes while the keyboard is open | Not compared: no keyboard came up on the emulator | The height stays as it was before the keyboard opened | A card shouldn't come or go while someone types | #4159, `HostViewportTest` |

## Pictures

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A picture in an entities row that can't be loaded | An empty space (seen on its page) | The entity's icon | A row stays easy to recognize | #3930, `EntityRowViewTest` |

## Text

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| Where a line of Thai breaks in a narrow entities row | GeckoView finds Thai words with a language model, which can split one: "พฤศจิกายน" (November) loses its last letter to the next line at 150 px (seen on its page) | The word stays whole, as Android's dictionary has it | Matching it would mean shipping GeckoView's model, to break inside a word. Most text breaks the same in both | #4092, no test |

## Cards

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A tap on a task checkbox (`- [ ]` / `- [x]`) in a to-do item's description | The disabled `<input type="checkbox">` swallows the click, while clicking next to it opens the item editor (tried on its page, 2026.12) | Opens the item editor like the rest of the description | A dead spot inside a tappable row feels broken | #3773, `TodoDescriptionTest` |
| A single-line GitHub alert (`> [!NOTE] Hello`) in a to-do item's description | Drops the whole paragraph and shows an empty alert box (read in `ha-markdown-element.ts`'s `_gitHubMarkdownAlerts`) | Keeps `"Hello"` as the alert's text | Dropping the user's words into an empty alert loses content | #3774, `TodoDescriptionTest` |

## Styles (card_mod) and layout-card

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A horizontal or vertical stack pinned with `position: fixed` and no `height` | The stack is as tall as the window and lies over the whole page, because its own `:host` has `height: 100%` (seen on its page) | A bar as tall as its cards | Whoever pins a stack wants a bar, and nobody can use the page under the other one | #4016, `HostViewportTest` |
| A pinned card over other cards | A card that comes later in the YAML can lie over it (seen on its page) | The pinned card is always on top | That's what pinning is for | #3883, no test |
| `@supports`, an `@media` other than `min-` and `max-` `width` and `height` in px and `orientation`, and any `@media` in a theme's own `card-mod-card` | It applies the styles when the query holds: `(hover: none)`, `(min-width: 40em)` and `(width >= 600px)` too (seen on its page; a theme's read in card_mod's source, not tried) | The styles are left out | Vitro only applies styles when it knows that the query holds | #4016, `CompatCheckerTest` |
| A layout-card inside another layout-card, or a layout-card with a vertical `layout.margin` in a masonry or sidebar view | Its margins merge with the ones around it, and inside a layout-card it has no top margin unless it's the first card, and no bottom margin unless it's the last (seen on its page) | The margins are added up, so it sits a few pixels lower | We know of no dashboard with it | #3761, no test |

## Tile features

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| `temperature-forecast` and `precipitation-forecast` in right-to-left languages | The day and hour labels run right to left (CSS flex/grid), while the SVG bars and hourly line stay left to right, so every bar or point sits above the wrong day or hour (seen on its page in Hebrew and confirmed in `dev`) | Mirrors the bars and the hourly temperature line right to left to match their labels (today / earliest hour on the right) | A chart whose bars sit over the wrong day or hour misleads the user | #4078, `TileForecastFeaturesTest` |
| A tile while it says "Done" after opening a door | It grows by 10 px for two seconds (read in the source, not tried) | It keeps its size | The cards under it don't jump | #3641, `TileMachineFeaturesTest` |
| A script's `button` feature that needs a field its `data` doesn't fill | More Info opens with `data` filled in (read in the source, not tried) | More Info opens without it | Vitro hands that dialog over to Home Assistant's page, which it can't give the data | #3641, `TileActionFeaturesTest` |
| A lawn mower's start button for a screen reader | It has no name: the text it asks for doesn't exist (read in the source) | "Start mowing" | A button needs a name | #3641, `TileMachineFeaturesTest` |
| A light's own default colors, for a light that's missing when the page opens | The row stays empty until its registry entry changes (read in the source, not tried) | The colors come with the light | An empty row looks broken | #3641, `TileLightFeaturesTest` |
| The eyedropper on a light's color wheel | The browser's own color chooser (`<input type="color">`), another one in each browser | A color wheel and a field for the color's hex code; nothing is sent until OK | The chooser belongs to the browser, and the dialog stays Vitro's own | #2238, `MoreInfoLightTest` |

## Custom cards

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A tap on a disabled "Leave" or "Group all" in mini-media-player | It goes through to the card and opens More Info (read in the source, not tried) | Nothing happens | A disabled button shouldn't open something else | `MmpAddsTest` |
| "Send" in mini-media-player with an empty text | It sends an empty message (read in the source, not tried) | Nothing is sent | A speaker has nothing to say then | `MmpAddsTest` |
| swipe-card with `loop`, swiped back from the first card | The number says "3 / 3", but the card is empty until the next touch (filmed on its page, swipe-card 5.0.0) | The last card shows | The empty card is a fault of the original: it shows a copy that was never filled in | #3898, `SwipeCardTest` |
| A `card_mod` style written for Mushroom 4 (`mushroom-shape-icon` or `.primary` on a template card) | Works with Mushroom 4. With Mushroom 5 it does nothing: those parts are gone (tried on its page, Mushroom 5.3.0) | Does nothing, whichever version Home Assistant has | Vitro draws Mushroom's cards as version 5 does. The checker says "has no effect in Mushroom 5" | #4011, `NativeOptionsTest` |
| The number over the slider in slider-entity-row | It shows at the first touch (read in the source, not tried) | It shows once the finger slides 4 px along it | Until then the finger may be about to scroll the page | #3881, `ThumbLabelTest` |
