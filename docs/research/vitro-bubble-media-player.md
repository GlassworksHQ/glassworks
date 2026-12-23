---
topic: display
evidence: verified
---

# Vitro: Bubble Card's media player, branch by branch

**Status (2026-12-23): drawn natively (`cards/BubbleMediaPlayer.kt`), read from Bubble Card 3.4.3's source, compared with
Home Assistant's page by the `bubble-media-*` cases, and its covers measured on an S1 with made-up songs.** For #3362. Not tried
with a real player on a panel yet, nor on the Shelly XL.

The card has the icon, name and state line every Bubble card has (`components/base-card`, `BubbleCard.kt`). This is what
`cards/media-player` adds. Tests are in `BubbleMediaTest` (the rules) and `BubbleMediaPlayerTest` (the views).

## `helpers.js`

| Branch | Ours | Held by |
|---|---|---|
| `updateEntity`: `volume_set`, two decimals | `BubbleSlider.calls` | `theVolumeGoesOutOnceWhenTheFingerLifts`. Bubble sends the level as text (`"0.75"`), Vitro as a number; Home Assistant takes both |
| `computeMediaDescription`: music, image, playlist, tvshow, channel, the rest, then the artist, then the app | `BubbleMedia.description` | `theSecondLineSaysWhatKindOfThingPlays`, Bubble's own cases among them |
| the same `withApp: false` | `BubbleMedia.showsMedia` | `theTitleShowsOnlyWhenSomethingIsKnownOfWhatPlays` |
| the slider's number is the volume there is, past `min_volume` and `max_volume` too (`formatDisplayValueFromEntity`) | `BubbleSlider.volume` | `theNumberIsTheVolumeThereIs` |
| `getSupportedFeatures`: 0 for anything but a number | `BubbleMedia.features` | `aButtonNeedsItsFeature` |
| `hasMediaControl`: playing, paused, unknown, on | `BubbleMedia.controls` | `eachStateShowsItsButtons` |
| `computePlaybackControl` | `BubbleMedia.play` | `playSendsWhatThePlayerSupports` |

## `create.js`

| Branch | Ours | Held by |
|---|---|---|
| Icon: tap opens more-info, hold and double tap do nothing. Card: nothing, unless `button_action` says so | `BubbleCardView.buildButton` | `theIconOpensMoreInfoAndTheCardDoesNothing` |
| Power: `turn_on` when off or unknown, else `turn_off` | `BubbleMedia.powerService` | `powerAndMuteSendTheOtherWay`, `eachButtonSendsItsCall` |
| Previous, next, play | `BubbleMediaPlayer` | `eachButtonSendsItsCall` |
| Mute: `volume_mute` with the opposite of `is_volume_muted === true`, as a finger comes down | `VolumeSlider.mute`, on a tap | `muteWaitsForTheTap` |
| Volume opens and closes the slider; its cross closes it | `VolumeSlider.open`, `close` | `theSliderClosesOnItsCrossAndOnATouchElsewhere` |
| A click anywhere else closes it | a touch anywhere else (`Attention`) | the same |
| The slider: a press moves it at once, no live update whatever the card says, its number always there | `BubbleSliderFrame(steady)` | `theVolumeGoesOutOnceWhenTheFingerLifts` |
| Only an open slider at the end hides the rest, never the sub-buttons along the bottom | `VolumeSlider.hideRest` | `theOpenSliderStandsWhereBubblePutsIt` |

## `changes.js`

| Branch | Ours | Held by |
|---|---|---|
| `changeBackground`: the cover behind the card with `cover_background` | `BubbleMediaCover.behind` | `bubble-media-cover-*` |
| `changeMediaIcon`: the cover over the icon, in the icon's colors otherwise | `BubbleMediaCover.icon`, `BubbleColors.iconColor` | `bubble-media-cover-*`, `bubble-media-playing-*` |
| `changeMediaInfo`: an empty second line goes, an empty title keeps its margins | `BubbleMediaPlayer.render` | `bubble-media-playing-*` (the radio) |
| `changeDisplayedInfo`: idle, no information, or the source's own name shows the card's name | `BubbleMedia.showsMedia` | `aNewTrackIsOnlyDrawnAgain`, `bubble-media-quiet-*` |
| `changePlayPauseIcon`, `changeMuteIcon` | `BubbleMediaPlayer.render` | `playSendsWhatThePlayerSupports`, `muteWaitsForTheTap` |
| `changePowerIcon`: `--accent-color` while on | the text's color, as on the page (below) | `bubble-media-playing-*` |
| `evaluateCoverState`: kept through a moment without one, gone when off, unavailable, unknown or standby, two seconds after idle, and with a track that has none | `BubbleCover` | `aCoverStaysThroughAMomentWithoutOneAndGoesWithItsTrack`, `aPlayerThatIsOffHasNoCover`, `anIdlePlayersCoverGoesAfterTwoSeconds` |
| `crossfadeTo`: 2 s, the same artwork at another address doesn't fade again | `CoverFade`, `BubbleMediaCover` | `aCoverIsNeverAnotherTracks`, `aPictureThatComesAfterItsTitleIsShown` |
| the name and the sub-buttons share what the buttons leave, as they come and go | `Row` | `theNameAndTheSubButtonsMoveWithTheButtons` |
| `changeStyle`: which button shows, by its feature, the state and `hide` | `BubbleMedia.shows*` | `eachStateShowsItsButtons`, `aButtonNeedsItsFeature`, `hideTakesAButtonAway`, `bubble-media-hide` |

## `styles.css`

| Branch | Ours | Held by |
|---|---|---|
| Buttons of 36 px, 8 px apart; play 42 px in the large layout | `BubbleMediaPlayer.Row` | `bubble-media-normal`, `bubble-media-playing-*` |
| `.bubble-wrapper`: the title gives way first, then the buttons run out of the card, after the sub-buttons | `BubbleMediaPlayer.least`, `Row` | `onANarrowCardTheButtonsStandAfterItsSubButtons`, `bubble-media-sub-buttons` |
| `.fixed-top .bubble-content-container`: with sub-buttons along the bottom even the icon gives way, cut at its end | the same, `clipToPadding` | the same |
| `.bubble-media-info-container`: centered, so lines that wrap are cut at both ends of the card alike | `BubbleMediaPlayer.info` | `linesThatWrapStayInTheMiddle`, `bubble-media-long` |
| `--bubble-media-player-*` colors and corners | `BubbleColors(type)` | `bubble-media-theme` |
| `.bubble-background`: `blur(50px)`, half see-through | `BubbleMediaCover.blurred` | `theBlurredCoverIsAFewPixelsAndFaintAtItsEdges`, `bubble-media-cover-*` |
| `.fixed-top`: 7 px down with sub-buttons along the bottom | `Row`, `VolumeSlider` | `theOpenSliderStandsWhereBubblePutsIt`, `bubble-media-sub-buttons` |
| `@media (max-width: 250px)`, 206 and 160: by the page's width | `BubbleMediaPlayer.render` | read only |

## What the source doesn't say

**Every button's icon is in the text's color.** Bubble gives power `var(--accent-color)` and play a color of its own, but
`.bubble-buttons-container` sets `--icon-primary-color`, and Home Assistant's icons take that first (`ha-svg-icon`:
`fill: var(--icon-primary-color, currentcolor)`). So neither color ever shows, nor does
`--bubble-media-player-play-pause-icon-color`.

**The open slider** was measured on Home Assistant's page (Chromium, 484 px wide, the large layout): mute at 8, 7, 42 by 42
px, the slider at 58, 368 px wide, the cross at 434. A press at its middle moved to three quarters sent one
`media_player.volume_set` with `0.75`, when it was let go.

**The card shows no position.** Nothing in it ticks.

## What a new cover costs

Measured on the Aqara S1 Plus (2026-12-23, verified, at `07501d92b2`): three runs of 20 track changes with 640 px JPEG covers,
medians per change over 3 s.

| | Frames | Median frame | 95th percentile | Worst frame of each run | Main thread | Whole app |
|---|---|---|---|---|---|---|
| No cover | 1 | 6.5 ms | 6.5 ms | 20.9, 13.4 and 21.2 ms | 19 ms | 32 ms CPU |
| Cover in the icon | 123 | 6.8 ms | 12.9 ms | 16.7, 21.1 and 19.9 ms | 217 ms | 887 ms CPU |
| Icon and blurred background | 124 | 7.5 ms | 13.3 ms | 19.6, 19.2 and 20.2 ms | 234 ms | 938 ms CPU |

Nearly all of it is the 2 s fade, which never took 33 ms for a frame. The blur adds about 50 ms of CPU per change. A card on
which nothing changes draws no frames. The app's memory grew by 0.6 to 0.8 MB over the 20 changes with covers, and not at all
without. Not measured: real album art, and PNG covers.

## Different on purpose

- **Mute acts on a tap.** In Bubble it acts as a finger comes down, so a scroll that starts there mutes the player. It's the
  only control of the card that does.
- **Another song's cover never stays.** While the next one loads, the last one shows for 2 s at most, and it goes when the
  load fails. Some integrations name the new song before its picture: Bubble then keeps the old cover for the whole song,
  and Vitro swaps the new one in as it comes, without a fade.
- **A hidden card loads no cover** until it shows.
- **The slider goes back** when Home Assistant refuses a volume or says nothing for 5 s. Bubble leaves it where the finger did.
- **A touch elsewhere closes the slider** (only a finger, nothing else that wakes the page), where Bubble waits for a click, so a scroll closes it too.
- **No fade with Android's animations off,** off screen, or with nobody there for a minute.

## Still a web card

`main_buttons_position`, `main_buttons_full_width` and `main_buttons_alignment`, `state_content`, sub-buttons that are menus
or sliders, `button_type`, styles beyond [the list](vitro-bubble-styles.md), and an entity that isn't a media player.
