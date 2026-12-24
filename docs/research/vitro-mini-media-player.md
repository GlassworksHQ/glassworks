---
topic: display
evidence: verified
---

# Vitro: can mini-media-player draw natively, exactly as the card does?

**Status (2026-12-07): working for the options most dashboards use.** Vitro draws `custom:mini-media-player` 1.16.12
natively: the icon or the art's thumbnail, the name and media line, the powerstrip (power, the idle view, the source
menu, the controls when the card is collapsed), the volume slider or its buttons and level, the media controls,
shuffle, repeat, jump and stop, the progress bar and its times, the `cover`, `full-cover` and `full-cover-fit` art,
`group`, `scale` and every `hide` flag but `sound_mode`. Since 2026-12-23 also `background`, the card's theme variables, `shortcuts`,
`tts` and `speaker_group`, with its list on `sonos`, `media_player` and `heos`. `artwork: material`, `adaptive_color`,
`info: scroll`, speakers on another platform, the sound menu, `icon_image` and `idle_view.after` still go to the
card's island, option by option. The device run (how it looks on Android) has judged these cases at its four widths
(runs 47921266114, 47935915945 and 47953829703; what each found and fixed is under What we tried). One w150 case is
still open: mini-media-player-long-title, where GeckoView breaks "at" onto one line of the 12 px info and Vitro breaks
it as "a", "t".

Tools: mini-media-player v1.16.12's source (`git clone --depth 1 --branch v1.16.12 https://github.com/kalkih/mini-media-player`)
and its pinned release bundle (`tools/vitro-parity/cards.json`), HA's frontend 20261125.1 on the parity harness's fake
HA, `tools/vitro-parity/debug/mini-media-probe.mjs` (new).

## Question

mini-media-player was gated off whole in `native-options.json` (`"gap"`): Vitro's old renderer drew a filled seek bar
in the middle of the card, no progress line along the bottom, a different volume slider and the cover art about 70 px
off. Can Vitro draw what the card draws, and claim only the options it draws so?

## How we got here

The old renderer was a guess at the card's look. The card is small (about 4,500 lines of source, most of it the editor
and the group list), so the honest route was a port of its stylesheet and its model.

- **Everything is flexbox.** The header (`.mmp-player__core`) is a flex row of the icon, the info and the powerstrip;
  the controls under it are `mmp-media-controls`, a wrapping flex row of the volume group (`flex: 100`), shuffle and
  repeat (`flex: 3; flex-shrink: 200`) and the media group (`flex: 1; margin-left: auto`). Approximating that with
  Android's LinearLayouts would be wrong at every width the probe tried, so Vitro resolves the rows the way CSS does
  (`CssFlexRow`: css-flexbox-1 §9.7, flex base sizes, scaled shrink factors, min/max violations and freezing) and
  places each view at the box it gets (`MmpLayout`).
- **The probe settles what the source leaves open.** HA 2026.12's `ha-icon-button` is 48 px whatever
  `--mdc-icon-button-size` says, so a button is 48 wide with the card's `min-width: var(--mmp-unit)`; `ha-slider` is Web
  Awesome's (a 4 px track, a 16 px thumb that a muted, disabled slider hides). The powerstrip's own `max-width: 100%`
  clamps its automatic minimum, so at 150 px the collapsed volume slider spills to the card's left; the probe showed it,
  and `MmpLayout` does the same.
- **The text.** The media line is the attributes joined by `" - "` (CSS `::before`), not one string with an em dash as
  the old renderer had it; `app_name` shows only first, a movie hides its season and episode. It wraps up to 6em unless
  `short` (collapsed, or the player isn't active).

## What we tried

1. **Probe the real card at each option** (2026-12-07, verified)
   ```
   $ node tools/vitro-parity/debug/mini-media-probe.mjs engines/engine-vitro/src/test/parity/corpus/x-census-mini-media-player-bare.json --width 150
   ```
   Every box of the card's shadow tree, through mmp-*, ha-icon-button and ha-slider, with its font, color and
   background. 25 hand cases and four widths (150, 246, 324, 500, 672); `MiniMediaPlayerLayoutTest` holds `MmpLayout`
   to those numbers (the bare card at 500, 324 and 150 px, collapsed both ways, shuffle and repeat wrapping the media
   group to its own row, stateless buttons and the level, `group`, the runtime padding, unavailable, full-cover).
2. **The parity harness** (2026-12-07, verified): the 25 new `mini-media-player-*` cases, the hand-written
   `mini-media-player` case on its three frames and the three census shapes Vitro now claims, captured from the fake
   HA, match HA's structure (bounds within 0.4 px, every text found at its size). Before the port the old renderer
   failed the hand case by 72 px (`baseline.json`, now dropped).
3. **The branch sweep** (2026-12-07, verified): with mini-media-player in `branches.mjs`'s `CUSTOM`, the extractor
   reads the card's source at v1.16.12 and `sweep.py` makes 52 `s-mini-media-player-*` cases (33 Vitro draws, 19 it
   sends to the island) and `transitions.py` 4 `t-mini-media-player-*` ones (no `removed-to-added`: the card draws
   nothing until its entity exists, main.ts:115-126). All match but `s-mini-media-player-scale-2`: at a unit of 80 px
   HA's `ha-icon-button` grows to 51.3 px with its 48 px icon pinned left, so native claims `scale` from 1 to 1.25 only.
   The island drew that case 6.9 px off (#1637), so the sweep now samples `scale` at 1.25 (`FIELD_SAMPLES`). An entity
   that goes away leaves the card showing its last state (main.ts:43-53), as HA does.
4. **The source menu** (2026-12-07, verified locally, not committed): the harness keeps `source_list` out of
   fixtures (`scrub.mjs`), so a probe with a made-up list measured the menu: an `mmp-button` (weight 500, the name and
   a 0.6-unit chevron inside 8 px margins, at most 120 px) or, collapsed or `source: icon`, the chevron's button, which
   may shrink to nothing (`min-width: 0`).

5. **The first device run** (2026-12-07, run 47921266114, verified): GeckoView differs from the host's Chromium in
   ways the probe couldn't show, and fixed by cause, each with a host test that fails on the first port:
   - A muted (disabled) `ha-slider` keeps its thumb at half opacity in GeckoView; Chromium hides it.
   - A shrunk `ha-icon-button` (the collapsed card's 40 px power button) keeps its 48 px inner button, so its icon
     sits 12 px in, not centered in 40.
   - The " - " between the media line's parts is each span's `::before`: the page's cut line reads "Evening TideThe
     Placeholder T…". Vitro draws the separators (`MmpSeparatorSpan`) on a short line instead of writing them. Where
     not one letter fits before the "…", GeckoView clips the line ("Ev").
   - `ha-card { overflow: visible }`: at 150 px the controls and the level run past the card, over the next one.
     The card stops clipping its children then (`spillContent`).

## Result

| Option | Native |
|---|---|
| `entity`, `name`, `icon`, `tap_action` (more-info, navigate, url, none) | yes |
| `artwork`: `default`, `none`, `cover`, `full-cover`, `full-cover-fit` | yes; `material` falls back (its colors come from the art) |
| `info`: `default`, `short` | yes; `scroll` falls back |
| `group`, `scale` (any above 0, #3371), `volume_stateless`, `volume_step`, `min_volume`, `max_volume`, `replace_mute`, `jump_amount`, `toggle_power`, `source` | yes |
| `hide.*` | every flag, `sound_mode` only `true` |
| `idle_view`: `when_idle`, `when_paused`, `when_standby` | yes; `after` falls back |
| `background` | a path or an `http(s)` address without spaces, quotes or parentheses: the card writes it into `url(…)` without quotes, so a browser drops the others |
| `speaker_group` | without `entities`: `platform` says which attribute holds the group, `show_group_count` whether "+2" follows the name. With `entities` on `sonos`, `media_player` or `heos`: the speaker list (`MmpAddsView.kt`), `expanded`, `sync_volume`, `icon`, `supports_master` and `group_mgmt_entity`. Speakers on another platform fall back: most of what the card sends for those isn't in Home Assistant any more |
| `shortcuts` | the buttons in 1 to 6 columns and the list. One without its `type` or `id`, or a `script` or `service` that isn't `domain.name`, falls back |
| `tts` | every platform, with a service it can send to: `service` without `data.service` and `webos` for several players throw in the original, and fall back |
| `adaptive_color`, `sound_mode`, `icon_image` | fall back |
| a theme's `--mini-media-player-scale`, `-name-font-weight`, `-progress-height`, `-background-opacity`, `-artwork-opacity` and its colors | yes (`MmpTheme.kt`) |

A theme's `--mini-media-player-progress-height` also moves the padding under the player, in two different ways
(`style.ts` l. 424-435): with the bar alone it's `16px + (height - 6px)`, in a group `10px + (height - 6px)`, although a
group's own bar is 4 px. With the times it's `32px + height`, in a group `28px + height`, and `+ 0px` when the theme sets none.

Service calls follow `src/model.ts:245-367` (`MiniMediaPlayerCardTest`): power is `toggle` unless `toggle_power: false`,
mute sends the opposite of `is_volume_muted`, the slider `volume_set` in its steps, stateless buttons `volume_up` /
`volume_down` or, with `volume_step`, a `volume_set` that far, repeat goes off, all, one, jump seeks within the track.

What the shortcuts, the speaker list and the text field send (`MmpCommands.kt`) is held to the card's own code:
`tools/vitro-parity/test/mini-media-oracle.mjs` runs `model.ts`, `shortcuts.js`, `groupList.ts` and `tts.js` on 83 setups and writes down
their 248 calls, which `MmpCommandsOracleTest` compares. It was checked against that code only, not on real speakers
(`read`, not `verified`).

Three things the source doesn't show at a glance:

- `.mmp-player__adds > *:nth-child(2)` has no top margin. That's the text field's 8 px in a card without controls over it.
- The list button's `margin: 2px 0` and the field's 8 px collapse, so a field under a list starts 2 px higher.
- The speaker list's switches are `ha-switch`'s own 48 x 24, not the 38 x 20 an entity's toggle has.

## How to reproduce

`tools/vitro-parity/run.sh --refresh --cases 'mini-media-player*,s-mini-media-player*,t-mini-media-player*,x-census-mini-media-player-*'` (fake HA, read-only, writes the corpus's refs), then
`./gradlew :engine-vitro:testDebugUnitTest --tests '*MiniMediaPlayer*' --tests '*Mmp*'`. The calls:
`node tools/vitro-parity/test/mini-media-oracle.mjs --check`.

## Open questions

- w150/mini-media-player-long-title: GeckoView keeps "at" on one line of the 12 px info where Android's measure says it
  doesn't fit; the media line breaks an over-wide word itself (`breakWordLines`), as Android's breaker already did.
- `material` needs node-vibrant's colors from the art (`colorGenerator.js`).
