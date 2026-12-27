# Where Vitro differs from Home Assistant on purpose

Vitro draws a dashboard the way Home Assistant's own page does, and a difference is normally a bug. This page lists the ones we chose, so nobody "fixes" them and a comparison can skip them.

**Adding one:** write what happens in Home Assistant, what Vitro does instead and why, with the issue and the test that holds it. If you only read Home Assistant's source and didn't try it, say so.

What Vitro doesn't draw yet isn't listed here: the [compatibility checker](https://www.glassworks.dev/vitro#vitro-check) says that for your dashboard. Home Assistant quirks that Vitro copies are in [vitro-upstream-bugs.md](research/vitro-upstream-bugs.md).

## Home areas

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| Edit area in a room's header | HA 2026.10 through 2026.12 offer it to members too (read in `ha-panel-home.ts`, not tried) | Only an administrator sees Edit area. HA opens its own editor. | A member cannot save the change. | #1893, `WebFallbackTest.aMemberStartingInAnAreaGetsItsDeviceHeadingFromTheRegistry`, `WarmStartTest.adminBecomesMemberOnReconnect` |
| Mixed-case names after the room prefix in October | In HA 2026.10, `strip_prefix_from_entity_name.ts` checks an empty substring for a single word and turns “Lounge iPhone” into “IPhone” (read, not tried). | Vitro keeps “iPhone”. | Preserve the capitalization the user chose. | #1893, `HaDashboardClientTest.octoberRoomStripsTheAreaPrefixAndHasNoPowerBadgeLabels` |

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

## More Info dials and codes

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| Undoing a menu choice before the device replies | Compares with the reported mode (read in the source) | Compares with the choice on screen and checks the latest list of modes | You can change your mind immediately. A removed mode cannot be sent from an old menu | #1906, `MoreInfoClimateTest` |
| Closing a dialog after pressing + or − | The timer can run after the dialog closes (read in the source) | Sends a valid press when closing starts. Drops edits when the entity disappears, the unit changes or the new limits exclude the chosen value | An old dialog must never overwrite a newer command or send a value you didn’t choose | #1906, `DialStepsTest`, `MoreInfoClimateTest` |
| Touching the dial while holding an arrow key | No Android D-pad comparison | Touch takes over and the dial ignores keys until the finger lifts | One gesture sends one command | #1906, `DialStepsTest` |
| Small screens and large text | A 320 px dial and 48 px menu controls (read in the source) | The dial can shrink to the available width. Menus grow with their two lines | Both the dial and labels should fit | #1906, `MoreInfoClimateTest` |
| Clearing a revealed code | No Android comparison | Masks the field before clearing it. Disables autofill and saved view state and asks the keyboard to skip personalized learning | Clearing a code must not expose it to accessibility services or leave it in Undo | #3886, `HaCodeDialogTest` |

The humidifier and water heater follow fresh readings immediately on Home Assistant 2026.10. Starting in 2026.11 they can keep an edit while a service call is pending (read in the source). Vitro lets you undo a change with the arrow keys on either version. It discards pending changes on reconnect, even when the device reports exactly the same state. Otherwise a value from the old connection could stay on screen. See #1893, `MoreInfoHumidifierTest` and `MoreInfoWaterHeaterTest`.

## The dashboard's size

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| Conditions and `vh` sizes while Android's bars show for a moment | The page's height jumps: at 800 px it went to 728 and then 848, with 800 on the screen (seen on GeckoView, Android 10) | The height stays at what's on the screen | A swipe from the edge shouldn't hide a card | #4159, `HostViewportTest` |
| Conditions and `vh` sizes while the keyboard is open | Not compared: no keyboard came up on the emulator | The height stays as it was before the keyboard opened | A card shouldn't come or go while someone types | #4159, `HostViewportTest` |

## Typing in a card

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A text helper changes somewhere else while somebody types in its row | The new value takes the place of what was typed (read in the source, not tried) | What was typed stays, and goes out as the field is left | Nobody should lose what they're writing | #4061, `TypedFieldsTest` |
| Somebody saves the dashboard while somebody else types in one of its cards | Every card is made new, and the text is gone (read in the source, not tried) | The text stays if its card hasn't changed. Of two identical cards nobody can tell which it was, so there it goes too. So does a pop-up's | The same | #4061, `TypedFieldsTest` |

## Pictures

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A picture in an entities row that can't be loaded | An empty space (seen on its page) | The entity's icon | A row stays easy to recognize | #3930, `EntityRowViewTest` |
| A live camera that's been scrolled out of sight for half a minute | Its stream goes on (read in the source, not tried) | It closes, and opens again as its card comes within a screen of being seen; a still picture shows until it's live. One that takes long to start (over 3 s, 6 s with HLS) stays open | Four cameras nobody sees kept 90 % of a processor core busy on an Aqara S1 Plus | #1549, `LiveCameraFeedTest` |

## Themes

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A size, shadow or color no browser can read, such as `--ha-entity-toggle-switch-size: banana`, on switches, sliders, headings or a tile's text | A switch shrinks to a line, a slider loses its track or its color, and a shadow is gone (measured on its page) | What Home Assistant draws without the variable. The log names an unreadable size or shadow once | A typo in a theme shouldn't make a switch hard to use | #3878, `ThemeSwitchesTest` |
| A see-through card whose theme or card_mod gives it a wide, soft shadow, or a sharp ring, on Android 8.1 and older | The shadow or ring shows around the card | It isn't there | Android can't draw such a blur itself there, and what a ready-made one costs on these slow panels hasn't been measured yet | #4418, `BoxShadowsTest` |
| A theme's blur behind its cards (`--ha-card-backdrop-filter`), as in Frosted Glass and visionOS | Each card blurs whatever is behind it, on every frame | The page's background is blurred once, and each card shows its piece of it. A card on another card, on a section with a color, or pinned over the page shows its color without a blur | Blurring on every frame is too much for a wall panel | #4227, `CardGlassTest` |
| A translucent dialog or bottom sheet with a theme blur | Home Assistant blurs the dashboard behind the surface | Vitro blends the surface with the page color to make it solid. Images and gradients use the theme's primary background color | Dashboard text could show through the controls. Recording the page on the S1 delayed the first draw by a median of 30.5 ms across 11 warm pairs | #4648, `DialogThemeTest` |
| A soft shadow of the card before, on a card with a theme's blur | The browser blurs it once more, which spreads it into the card | It lies on the glass as it is. Just inside the edge the card is up to 13 of 255 levels darker than Home Assistant's, and level with it about 12 px further in: an even gradient, measured on the emulator with a wide, dark shadow | Blurring the shadows again would be work for each card and every change | #4386, `CardShadowsTest` |
| The edge of a blurred card | The card's own piece is mirrored at its edges (read in GeckoView's source) | A little of what's just outside the card shows in it, for a few pixels | Another picture for each place a card can have would be work on every frame of a scroll | #4227, `GlassPictureTest` |
| A card's own blur (`backdrop-filter` in its card_mod) | It blurs what's behind that card | The card shows its color without a blur | Only the theme's blur is one picture for all cards | #4227 |

## Text

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A media duration with fractional seconds | Supported releases can reject fractions | Rounds down to whole seconds as in [Home Assistant frontend #56704](https://github.com/home-assistant/frontend/pull/56704) | A 59.9-second clip reads `00:59` | `HaMoneyTest` |
| A label that asks for 128 device px and gets exactly that much, though its letters span 128.03 px | Cuts the label and adds an ellipsis | Shows the whole label | Keeping the last letters avoids shortening a name over a fraction of a pixel | #4530, `TextOwnBoxTest` |
| Where a long name ends on one line | On a tile using the Pacifico font, GeckoView ends the name with “Ceiling R…” | Android rounds widths differently and can keep a letter or two more or fewer. The same name ends with “Ceiling …” | On an Aqara S1 Plus, applying GeckoView's rule to overflowing labels took 7.8 ms for 50 cards and 11.4 ms for 120 cards on first opening (median of three starts). Only two labels changed across the two sample pages | #4670, `NativeCutTest` |
| Where a line of Thai breaks in a narrow entities row | GeckoView finds Thai words with a language model, which can split one: "พฤศจิกายน" (November) loses its last letter to the next line at 150 px (seen on its page) | The word stays whole, as Android's dictionary has it | Matching it would mean shipping GeckoView's model, to break inside a word. Most text breaks the same in both | #4092, no test |
| "fi" and "fl" in a one-line label, such as "Office" | GeckoView draws the letters apart (measured on its page, 14 px at 1.5x: "Office" is 1.75 device px wider) | Android joins them, so the label is a little narrower. Where it's too long, its "…" can stand a letter or two elsewhere, or it just fits. A text that wraps breaks where GeckoView's does | Setting them apart keeps such a label out of Android 10's text cache, so it's measured again each time. Of the 4,422 names and texts in our sample dashboards, 114 have such a pair | #3509, #2809, `OptionalLigaturesTest` |

## Cards

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| The palette sub-button on a Bubble Card slider | Gecko reports no fill color on the first render, so Bubble Card adjusts the contrast on the first state update | Uses the settled color immediately | The button keeps its color through the first update | #4590, `bubble-card-sliders-light` |
| A tap on a task checkbox (`- [ ]` / `- [x]`) in a to-do item's description | The disabled `<input type="checkbox">` swallows the click, while clicking next to it opens the item editor (tried on its page, 2026.12) | Opens the item editor like the rest of the description | A dead spot inside a tappable row feels broken | #3773, `TodoDescriptionTest` |
| Reordering a to-do list, once nobody looks at it any more | The mode never ends by itself (read in `hui-todo-list-card.ts`) | It ends when another view, the screensaver or Home Assistant's own page takes its place, or the screen goes dark | On a wall panel the next person would find drag handles there | #3587, `TodoReorderTest` |
| A new place for a to-do item that Home Assistant refuses | The item stays where it was dropped until the list's next update, and nothing is said (read in the source, not tried) | It goes back, and a message says why | Nobody should think it worked | #3587, `TodoReorderTest` |
| Dragging a to-do item | With a finger, only an outline jumps from place to place, and the small clock beside a due date starts a drag too (read in `ha-sortable.ts` and the card, not tried). There's no way to do it with a screen reader | The row follows the finger, and only its handle drags. The handle has "Move up" and "Move down" for TalkBack, and Alt with an arrow key does the same | It's easier to see where it goes, and a touch on the date still opens the item | #3587, `TodoReorderTest` |
| A GitHub alert in a Markdown card | Can discard words on the marker line or later text that repeats it | Removes only the first marker and keeps the words | An alert should never hide the message its author wrote | #4571, `MarkdownActionsTest` |
| A link to a Bubble Card pop-up named `#küche` | Bubble Card 3.4.3 compares the browser's `#k%C3%BCche` to the configured name verbatim (read in the source) | A native pop-up opens with either spelling | A dashboard author can use the same name in the link and the pop-up | #4662, `PopUpLinkHandoffTest` |
| A single-line GitHub alert (`> [!NOTE] Hello`) in a to-do item's description | Drops the whole paragraph and shows an empty alert box (read in `ha-markdown-element.ts`'s `_gitHubMarkdownAlerts`) | Keeps `"Hello"` as the alert's text | Dropping the user's words into an empty alert loses content | #3774, `TodoDescriptionTest` |
| A tap just above or below a name in a chart's legend, on its value, or between two entries | Nothing: the name is a button only as high as its letters (read in the source, not tried) | The name's own tap, usually More Info, over the whole height of the row. The space between two entries is split between them | A finger needs more room than a mouse: the letters are 2 mm high on a small panel | #4220, `ChartLegendTest` |
| A long history or statistics graph that gets wider, or whose data came before its page was laid out | Its lines keep only the points there was room for before, until new data comes; zoomed, they look coarse (read in the source, and seen on its page in a CI run) | They're sampled again for each new width | The points are there | #3784, `cardtap.test.mjs` for how the comparison handles it |
| An alert card with a thick border from card_mod (`border: 4px solid`) | The whole card grows by the border: 92 device px tall at 1.5x (seen on its page) | The card stays in its slot, 84 device px tall | Rare: none of the 80 sample dashboards has an alert card | #4136, no test |
| A see-through border on a menu, a picker or a camera's controls | The box's own color goes under its border | A line of 1 to 2 device px between them shows what's behind the box, about 10 of 255 steps lighter or darker | Nobody can see it at a normal size | #4120, no test |
| A stack or a grid card in a section with a card_mod height on `:host` | It gets that height, and what doesn't fit scrolls or runs over the cards under it (tried on its page, 2026.12) | It's as tall as its cards | Nothing is lost, and none of 318 sample views has one | #4282, `EntitiesScrollTest` |
| A calendar card whose `entities` are maps (`- entity: calendar.meals`) | It asks for a calendar with no such name and shows an error (read in `hui-calendar-card.ts` and `data/calendar.ts`) | The calendar named in `entity` | The dashboard's author meant that one, and other cards take the same form | #861, `LovelaceModelTest` |
| A calendar card with a title, in a stack | It's cut off at the bottom by the height of the title, 45 px (seen on its page in a comparison, 2026.12) | All of it shows, and the card is as high | The last rows of the month would be missing | #4403, `CalendarDayListTest` |
| A swipe that reaches the end of the rows in a low entities card | It stops there. Only the next swipe moves the page (tried on its page, 2026.12) | The page moves on in the same swipe | It feels smoother, and the calendar's list does the same | #4194, `EntitiesScrollTest` |
| An entities card in a vertical stack or a grid card with a set number of rows that's too low for it | It runs on past its place, over the cards under it (tried on its page, 2026.12) | It ends where its place does, and its rows scroll in it | Cards over each other can't be read or tapped | #4194, `EntitiesScrollTest` |
| A gauge given one row in a section, on Home Assistant 2026.10 | It squeezes the gauge into one row; from 2026.11 on it gives it two (read in the source, not tried) | Two rows on every release | A gauge can't be read in one row | #4236, `CoreCardGridSizesTest` |
| The dot at the end of a small light card's arc, at full brightness | Missing in Firefox and on a panel (seen on its page at 150 px). The dot is a dash of no length, half a unit before the arc's end, and the browser leaves it out. Chromium draws it | The dot is there | It's what Home Assistant asks the browser for, and it shows where to take the slider | No test at full brightness: the parity case `m-light-light-on-full` is at 98 %, where a panel draws the dot too |
| Every size on a phone whose screen density GeckoView can't draw, such as 2.625x | The page, and cards shown in a web view, are drawn at 2.609x, 0.6% smaller (measured on its page) | Its own cards use the phone's real density | GeckoView can only draw densities where a device pixel is a whole number of 60ths of a CSS pixel | #3493, no test |
| An administrator's gear and ⋮ menu in More Info, on a panel that hides Home Assistant's sidebar (the default) | They're always there (seen on its page) | They're left out, but for "Details" and a camera's snapshot. With the sidebar in view they're all there | Each of the others ends in Home Assistant's settings, or a tap or two from them. Whoever hid the sidebar may not want those within reach of everybody at the panel | #2473, `MoreInfoRowsTest` |
| "Reset favorites" and "Copy favorites" in that menu | They change the favorites right there (read in the source, not tried) | They're not there; "Edit favorites" opens Home Assistant's dialog | Home Assistant has no address that leads to them | #2473, `MoreInfoRowsTest` |
| "Edit person" in that menu, for a person written in YAML | It's there, though the page can't change such a person: the check compares `false` with the word "false" (read in the source, not tried) | It's not there | A row that leads nowhere helps nobody | #2473, `MoreInfoRowsTest` |
| An entity's details as YAML in More Info | A code editor that only reads: it can search, undo, fold, fill the screen and mark a line (seen on its page) | The same text with its colors, line numbers and copy button, but none of those. A line longer than 1,000 characters goes on in the next one | Nobody edits there, and a panel rarely has a keyboard | #2473, `MoreInfoDetailsTest` |
| The bottom shadow when More Info changes height | Home Assistant checks on opening, scroll and resize. On a short screen it can miss the fan menus below the edge or keep a shadow after text fits. | Vitro checks the current content height when drawing, so the shadow appears above partially visible fan menus. | The shadow tells you when there's more to scroll to | #4636, `MoreInfoScrollFadeTest.bottomFadeTracksContentHeightWithoutAScrollOrWindowResize` |
| A very long attribute in an entity's details | All of it at once, its name beside the middle (seen on its page) | 100 lines at a time as you scroll, its name at the top | A forecast can have thousands of lines, and a small panel would stand still | #2473, `MoreInfoDetailsTest` |
| A picture of the screen while an entity's details are open | Not applicable | Glassworks takes none: not for Manage, not behind a notification, and on Android 13 and later not for the recent apps | An attribute can hold a token | #2473, `MoreInfoDetailsTest`, `PagePictureGuardTest` |

## Under the audio tab

While music plays, the panel's own [audio tab](sendspin.md#show-whats-playing) sits on the middle of the screen's bottom edge and takes the touches there. Home Assistant has nothing like it.

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| The end of a page while the tab shows | No tab | The page scrolls up to 56 px further, so its last row can stand clear of the tab. A picture that scrolls with the page doesn't reach into that strip | A tap on the last row would open the music's controls | #3996, `BottomCoverTest` |
| A pinned card, a view's footer, a sidebar's tabs or the History page's zoom bar under the tab | No tab | It moves up over the tab, and back once the tab is gone. One beside the tab stays. Pinned cards right above it move up by as much, and if one of those has no room, none of them moves | The same | #3996, `BottomCoverTest`, `HistoryZoomTest` |
| A panel view whose card fills the screen, a pinned card as tall as the screen, a web card that fills the view, and Home Assistant's own pages | No tab | They stay as they are, and the tab covers their bottom middle | They'd have to shrink each time a song starts | #3996, `BottomCoverTest` |

## Styles (card_mod) and layout-card

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A horizontal or vertical stack pinned with `position: fixed` and no `height` | The stack is as tall as the window and lies over the whole page, because its own `:host` has `height: 100%` (seen on its page) | A bar as tall as its cards | Whoever pins a stack wants a bar, and nobody can use the page under the other one | #4016, `HostViewportTest` |
| A pinned card over other cards | A card that comes later in the YAML can lie over it (seen on its page) | The pinned card is always on top | That's what pinning is for | #3883, no test |
| `@supports`, an `@media` other than `min-` and `max-` `width` and `height` in px and `orientation`, and any `@media` in a theme's own `card-mod-card` | It applies the styles when the query holds: `(hover: none)`, `(min-width: 40em)` and `(width >= 600px)` too (seen on its page; a theme's read in card_mod's source, not tried) | The styles are left out | Vitro only applies styles when it knows that the query holds | #4016, `CompatCheckerTest` |
| A layout-card inside another layout-card, or a layout-card with a vertical `layout.margin` in a masonry or sidebar view | Its margins merge with the ones around it, and inside a layout-card it has no top margin unless it's the first card, and no bottom margin unless it's the last (seen on its page) | The margins are added up, so it sits a few pixels lower | We know of no dashboard with it | #3761, no test |
| A horizontal or vertical stack, a grid card, a thermostat or a weather card in a layout-card's columns, in any of its column layouts (vertical, horizontal and masonry). By its source, a humidifier and an empty state too | Each is as tall as its whole column, with empty room in or under it: 320 px between two entities cards in our test view (seen on its page) | As tall as its content, with the next card right under it | Nobody wants the gap. It comes from `height: 100%` on those cards, meant for other places | #4173, `LayoutCardPutBackTest` |
| A card whose own padding is wider than its place (`padding-left: 400px` on a card 324 px wide) | The card grows past its place (seen on its page) | It stays inside its place | No card we know of has it: the widest side padding in our sample dashboards is 22 px | #4093, no test |
| Rules for one kind of card by a class on `ha-card` (`ha-card.type-entity`) | card_mod 3.4 puts that class on `ha-card` and reads them. card_mod 4 puts it on the card's host for a normal dashboard card, so only `:host(.type-entity)` matches (read in the source of 3.4.6 and 4.2.1, not tried) | They aren't read; `:host(.type-entity)` is | Vitro goes by the newest card_mod, 4.x. A theme's rules can't be right for both | #4506, no test |

## Tile features

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| `temperature-forecast` and `precipitation-forecast` in right-to-left languages | The day and hour labels run right to left (CSS flex/grid), while the SVG bars and hourly line stay left to right, so every bar or point sits above the wrong day or hour (seen on its page in Hebrew and confirmed in `dev`) | Mirrors the bars and the hourly temperature line right to left to match their labels (today / earliest hour on the right) | A chart whose bars sit over the wrong day or hour misleads the user | #4078, `TileForecastFeaturesTest` |
| A tile while it says "Done" after opening a door | It grows by 10 px for two seconds (read in the source, not tried) | It keeps its size | The cards under it don't jump | #3641, `TileMachineFeaturesTest` |
| A script's `button` feature that needs a field its `data` doesn't fill | More Info opens with `data` filled in (read in the source, not tried) | More Info opens without it | Vitro hands that dialog over to Home Assistant's page, which it can't give the data | #3641, `TileActionFeaturesTest` |
| A lawn mower's start button for a screen reader | It has no name: the text it asks for doesn't exist (read in the source) | "Start mowing" | A button needs a name | #3641, `TileMachineFeaturesTest` |
| A light's own default colors, for a light that's missing when the page opens | The row stays empty until its registry entry changes (read in the source, not tried) | The colors come with the light | An empty row looks broken | #3641, `TileLightFeaturesTest` |
| The eyedropper on a light's color wheel | The browser's own color chooser (`<input type="color">`), another one in each browser | A color wheel and a field for the color's hex code; nothing is sent until OK | The chooser belongs to the browser, and the dialog stays Vitro's own | #2238, `MoreInfoLightTest` |
| The playback buttons of a media player's tile | Previous and next go when the row is under 200 px wide, but the width is read once, before the dashboard has its columns. So when it loads on a panel, a wide tile has lost them too | They go by the row's real width, whenever it changes | Nobody should lose two buttons to a wrong measurement | #4287, `CoreParityTest` |
| A light's hue and then its saturation (or the other way round), changed quickly in a tile | The second command takes the other value from what the light last reported, so a color picked a moment ago can come back (its handlers sent it in a test) | The color sent last counts until Home Assistant reports it or another one, or refuses it, and for five seconds after its answer at most. Only a late report of an earlier edit is left out. A lamp that reports another color than it was sent, because it can't show that one, can still bring the old value back | What was just picked shouldn't be undone | #2263, `TileLightColorTest` |

## Energy

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A hidden energy comparison card in a grid section | Until the first state update, HA leaves an 8 px gap above the next card | Vitro leaves no gap from the start | The page stays still when the first update arrives. Choosing a comparison shows the card and dismissing it removes it. | #4661, `EnergyDateSelectionTest` |
| Energy opened from Home in Full screen | The toolbar includes actions such as Search and Assist | Vitro keeps the title and Back arrow and hides the actions | You can still return to Home with the dashboard menus hidden | #4661, `VitroFallbackReturnTest` |
| One of the energy cards' reads is refused, such as the comparison, the power or the CO₂ share | Every energy card stays as it was, or empty, until the next hour (read in the source, not tried) | The cards that don't need it have their energy. One that does keeps what it has for that period, or says "Failed to load data". That read is asked again after 30 seconds, 2 minutes, then every 10 | Nobody reloads the page on a wall panel | #3635, `EnergyCollectionTest`, `EnergyChartsTest` |
| The energy summary of the Home dashboard, beside a card with its `collection_key` (`energy_home_dashboard`) | It shares that collection, so a period picked there is shown as today's energy (read in the source, not tried) | It has a collection of its own, always today's | The summary means today | #4057, `HomeSummaryCardTest` |
| The power graph with its solar, battery or grid sources drawn as one, in a theme that names their color with a word (`energy-solar-color: red`) | The line has that color, but the area under it has none it can draw (read in the source, not tried) | The area has the line's color | An area without its color looks broken | #4217, `EnergyChartsTest` |

## Custom cards

| What | Home Assistant | Vitro | Why | Issue and test |
|---|---|---|---|---|
| A tap on a disabled "Leave" or "Group all" in mini-media-player | It goes through to the card and opens More Info (read in the source, not tried) | Nothing happens | A disabled button shouldn't open something else | `MmpAddsTest` |
| "Send" in mini-media-player with an empty text | It sends an empty message (read in the source, not tried) | Nothing is sent | A speaker has nothing to say then | `MmpAddsTest` |
| swipe-card with `loop`, swiped back from the first card | The number says "3 / 3", but the card is empty until the next touch (filmed on its page, swipe-card 5.0.0) | The last card shows | The empty card is a fault of the original: it shows a copy that was never filled in | #3898, `SwipeCardTest` |
| A finger that goes sideways along a chart in a swipe-card, on Home Assistant 2026.11 and later | The card slides, and the box with the chart's values goes along (read in the source, not tried) | The card slides, without a box | The finger is for one of them: a chart that took it would leave no way past a card that's all chart | #4045, `ZoomableChartTest` |
| The value axis while two fingers zoom a chart | It fits what shows in every frame, so its numbers and the lines' height keep changing | It stays until something would leave it or the fingers rest for a tenth of a second, and is right once they're gone | The lines or bars are moved as a picture meanwhile, which made a week of four sensors 56 frames a second instead of 38 on an S1 Plus | #4221, `ChartPinches` |
| The round handle on a tapped chart's time axis, on Home Assistant 2026.10 | Dragging it moves the box with the values (read in the source, not tried) | There's no handle. Tap another time instead | 2026.11 replaced it with dragging along the chart itself, which Vitro has from that release on | #4045 |
| A tap on a chart with filled areas and more than one line | The touched line's area gets brighter and comes over the lines drawn before it (read in the source, not tried) | The area gets brighter and stays under all the lines | A line under a filled area is harder to read | #4482, `ChartTapsTest` |
| A `card_mod` style written for Mushroom 4 (`mushroom-shape-icon` or `.primary` on a template card) | Works with Mushroom 4. With Mushroom 5 it does nothing: those parts are gone (tried on its page, Mushroom 5.3.0) | Does nothing, whichever version Home Assistant has | Vitro draws Mushroom's cards as version 5 does. The checker says "has no effect in Mushroom 5" | #4011, `NativeOptionsTest` |
| weather-card in a home set to °F, while the weather entity has no temperature | It says "NaN" (read in the source, not tried) | Nothing stands there | "NaN" says nothing to anyone. Any other missing value is left out by the card too | `CustomCardDetailsTest` |
| The number over the slider in slider-entity-row | It shows at the first touch (read in the source, not tried) | It shows once the finger slides 4 px along it | Until then the finger may be about to scroll the page | #3881, `ThumbLabelTest` |
| The second line of a multiple-entity-row whose entity is gone | A red circle with an exclamation mark after the name (read in the source, not tried) | "Entity not found" after the name | The line is text, and the words say what the mark means. A value in the row does get the mark | `MultiEntityRowModelTest` |
| Pressing a Mushroom card other than the template card, or a text button of mini-media-player | Nothing shows (read in Mushroom 5.3.0 and mini-media-player 1.16.12) | A faint grey wave | On a wall panel you want to see that your touch arrived | #3872, no test |
| mini-media-player's color and its border | The color stops inside the border (seen on its page) | The color goes under the border too | With a 1 px border it's about 8 of 255 steps in that line. 3 of the 318 sample views set a border on it, all 1 px | #4128, no test |
| A Mushroom climate card squeezed to ~71 CSS px wide (a 2-column row at 150 px) with both temperature controls and `hvac_modes` | The 42 px mode-switch button leaves a 12 px sliver of the temperature pill showing a cut fragment such as `"2."` (seen on its page, Mushroom 5.3.0) | Drops the 0-px temperature pill and shows the mode-switch button alone | A cut fragment of a number helps nobody | #3682, `MushroomClimateAndChipsNativeTest` |
| clock-weather-card in a section slot that's too short, with the next card lying over it | The dot that marks the temperature in today's bar shines through the card on top (seen on its page) | The card on top covers the dot too | The dot has nothing to say on another card | #4233, no test |
| An icon of another set (`hue:`) in a card shown in a web view, when the set's script loads after the card | It stays empty until the card is made again (seen on its page with hass-hue-icons 1.2.53) | It's drawn once the script is there | An icon that's only missing because of its timing helps nobody | #3350, `island-detect.e2e.test.mjs` |
| TalkBack names on Mushroom fan oscillate/direction buttons and Mushroom light control-switch buttons | Renders `<mushroom-button>` with only an icon and no `title` or `aria-label` (read in Mushroom 5.3.0's source, not tried) | Uses Home Assistant's localized names (`ui.card.fan.oscillate`, fan `direction`, `ui.card.light.brightness`, `ui.dialogs.more_info_control.light.color_temp`, `ui.dialogs.more_info_control.light.color`) | Icon-only buttons need a name for screen readers | #4027, `MushroomFanAndLightControlsTest` |
