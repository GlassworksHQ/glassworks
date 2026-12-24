# Boot generator

Builds the Glassworks boot animation, and the bootloader splash where a frame has one, for any
frame. It needs two things from the frame: its name and its screen size. The design is the
Glassworks stack from #63; the S1's output and what was measured on the S1 are in
[`branding/glass-tile`](../glass-tile/README.md).

| File | What |
|---|---|
| `generate.py` | The command line |
| `target.py` | What a frame gives the generator, and the layout it derives from that. Standard library only |
| `stack.py` | The design: the stack, the wordmark and the device line, ported from the reference page |
| `formats.py` | The output formats (`bootanimation.zip`, the Allwinner and Rockchip splash BMPs, a preview) and their checks |
| `app_icon.py` | The generic app's launcher, themed and notification icons, from the brand's `app-icon.svg`, `mark-on-dark.svg` and `mark-mono.svg` (`--png` also renders the Android 6-7 PNGs with `rsvg-convert`). Standard library only |
| `pocket_icon.py` | Glassworks Pocket's launcher and themed icons and its launch splash: a plate standing in a pocket (`--png` also renders its PNGs with `rsvg-convert`). Standard library only |
| `test/` | Tests for `target.py`; CI runs them |

## Adding a frame

Give the frame a `display` in its `frames/<id>/design/frame.json`, in pixels, upright, as people
see the screen. If the panel stands turned and Android's boot animation plays in the panel's own
framebuffer (the Mirror: 1080x1920 upright, a 1920x1080 panel), add `"boot": { "rotate": 90 }` (or
270) rather than giving the panel's size:

```json
"display": { "width": 1280, "height": 800 }
```

Then build:

```sh
python3 -m venv /tmp/s1venv
/tmp/s1venv/bin/pip install pillow==13.0.0 numpy==2.4.6 uharfbuzz==0.57.0 pyoxipng==9.1.1
/tmp/s1venv/bin/python branding/boot/generate.py --frame <id> --out <dir>
```

Without a `frame.json`, give the same values on the command line:
`--name "Some Panel" --width 1280 --height 800 --out <dir>`.

The output, in `<dir>`:

| File | What |
|---|---|
| `bootanimation.zip` | Android's boot animation: the screen's size, 30 fps, every entry STORED |
| `splash-landscape.png` | Frame 0, which is also the splash |
| `bootanimation-compact.zip` | Only with a `compactBudget` (below): a small boot animation that replaces a stock one in place |
| `bootlogo.bmp` | Only with a `splash` format (below). The build adds its SHA-256 to [`branding/bootlogos.json`](../bootlogos.json), so undo knows it as ours (#106): commit the list with the BMP |
| `preview.webp` | For docs: half size, at most 720 px on the longest side |
| `outputs.json` | What the build used and wrote: the target, and the SHA-256 of the generator, the font and each file above |

`--stills <dir>` writes stills at fixed times instead, which takes seconds instead of minutes.

### Optional: `boot`

The defaults play on any Android from 6.0 on (read from source, not tried on a device). A frame narrows them when it knows more:

```json
"boot": { "androidApi": 29, "splash": "allwinner-boot-resource", "zipBudget": 9000000 }
```

| Field | Default | What it changes |
|---|---|---|
| `androidApi` | unknown | From 25 (Android 7.1) each frame is trimmed to the pixels that aren't background (`trim.txt`): a smaller zip and a cheaper decode per frame. Older players don't read `trim.txt`, so without it every frame is full screen |
| `splash` | none | `allwinner-boot-resource`: the Allwinner bootloader's `BOOTLOGO.BMP`, the landscape picture rotated 90° clockwise, 24-bit, swapped into the stock file's place. Needs a height that is a multiple of 4. `rockchip-rsce`: Rockchip U-Boot's `logo.bmp` and `logo_kernel.bmp` in the boot image's resource container, the landscape picture rotated 90° clockwise to fill the portrait panel, as an 8-bit RLE8 BMP. `rockchip-rsce-rgb8` keeps the screen upright and writes an uncompressed 8-bit indexed BMP with four-byte row alignment. |
| `scaleFloor` | none | Minimum screen pixels per CSS pixel, shared with the app’s connecting screen. The NSPanel Pro 120 uses 1.5 at its stock 240 dpi. |
| `zipBudget` | no limit | The build fails when the zip is bigger, e.g. when it rides in a boot image |
| `rotate` | none | `90` or `270`: the boot animation plays in the panel's own framebuffer, not in the turned screen Android's UI uses. `display` stays the screen as people see it; each frame is drawn upright, then turned this many degrees counter-clockwise, and `desc.txt` gets the panel's size. The preview and `splash-landscape.png` stay upright. The Mirror needs it (below) |
| `compactBudget` | none | Also build `bootanimation-compact.zip` within this many bytes: the size of the stock `bootanimation.zip` an install writes over in place. See [The compact animation](#the-compact-animation) |

## The compact animation

A frame whose install keeps the stock system writes our boot animation over the stock file in its own
blocks, so it can't be larger. `compact.py` builds one that fits in about 10 KB: a single
full-screen frame, the full animation's resting frame (the stack, the wordmark and the device line)
without its grain, held until Android has booted. It covers the whole screen like a stock boot
animation, so there is no box for the player to clear around it, and its palette is as large as the
budget allows (256 colors fits), with the background color in it exactly.

It is drawn upright, not turned with `rotate`, because the stock player turns the picture itself. The
build fails if it's over budget, if an entry isn't STORED, or if a frame's corners aren't the
background color.

## Layout

The design's reference page lays the screen out at 960x480 CSS px. One CSS px becomes
`min(width / 960, height / 480)` screen px unless the frame sets a larger `scaleFloor`. The stack and wordmark
stay centred, and the device line stays 30 CSS px from the bottom. On a landscape 2:1 screen this is
the reference page scaled up; the S1 gets exactly 1.5, and its output is byte for byte what it was
before the generator took parameters (checked 2026-11-12). On a portrait screen without a floor the stack keeps the
same share of the width and gets more room above and below.

The build fails when the device line doesn't fit the screen's width.

## Formats

Read from AOSP's `BootAnimation.cpp` (`android-6.0.1_r81`, `7.0.0_r1`, `7.1.1_r1`,
`android-10.0.0_r41`); details in `formats.py`:

| | Android 6.0–7.0 | Android 7.1 and later |
|---|---|---|
| Surface | RGB 565, no dithering | Same |
| `c` and `p` parts | Yes | Yes |
| Looping part (`count != 1`) | Keeps every frame as a GPU texture | Same |
| `trim.txt` | Not read | Read |

Because a looping part keeps all its frames in GPU memory, the loop is a count-1 part named 25
times, then a part that holds its first frame.

The background is the brand's night, `#0a0b0f`. The S1's player composites in 32-bit, so it shows
exactly there (measured 2026-11-12). A frame whose player really draws on AOSP's RGB 565 surface
would show it a step off from the splash; the
[research note](../../frames/aqara-s1-plus/research/boot-animation.md) has what such a frame needs. Check it on
each new frame's first boot.

## Frames

| Frame | Screen (upright) | Panel (`desc.txt`) | Android | Splash | Zip | Measured |
|---|---|---|---|---|---|---|
| `aqara-s1-plus` | 1440x720 | 1440x720 | 10 (API 29) | Allwinner | 8.69 MB, trimmed (9 MB budget) | On the panel, 2026-11-12 ([glass-tile](../glass-tile/README.md#what-the-panel-allows)) |
| `lululemon-mirror` | 1080x1920 | 1920x1080, frames turned 90° (`rotate`) | 6.0.1 (API 23) | None | 11.44 MB, full frames ([lululemon-mirror](../lululemon-mirror/README.md), rebuilt 2026-11-16) | The panel is 1920x1080, natural landscape, turned portrait. Nothing on its image turns the boot animation: the earlier 1080x1920 version rendered sideways on the unit (2026-11-16). (`ro.sf.hwrotation=270` turns nothing there, the UI included; Kiln's first boot sets `user_rotation=3`, 2026-11-17). The turned frames run upright on the glass (2026-11-16, the maintainer's photo) |
| `shelly-wall-display-xl` | 1280x800 | 1280x800 | 11 (API 30) | Rockchip (800x1280 RLE8, turned 90°) | Not built yet | Splash format read from the stock boot image and U-Boot, 2026-11-30 ([rsce-splash](../../frames/shelly-wall-display-xl/research/rsce-splash.md)); not yet shown on a unit |

## What the build checks

- The loop is seamless: the frame after its last one equals its first.
- Frame 0 of the zip is the splash, pixel for pixel, and the held part equals the loop's first frame.
- With `trim.txt`: every rect matches its frame and stays on screen. Without it: no `trim.txt` at all.
- The zip is built one frame at a time and only replaces the old one once the loop is seamless. A
  build without a splash removes an earlier build's `bootlogo.bmp` from the output.
- Every zip entry is STORED, the CRCs check out, `desc.txt` is as built, and the zip is within `zipBudget`.
- The splash BMP: its size, its header, and that it rotates back to `splash-landscape.png`. A
  `rockchip-rsce` splash is also checked for the RLE8 subset the stock file uses (runs, an end of line
  per row, one end of bitmap), and decoded by Pillow, exactly equal when the picture has 256 colors or fewer.
- The compact zip: within `compactBudget`, every entry STORED, `desc.txt` as built, one frame at the
  screen's size with background-color corners.

Inter (SIL OFL 1.1) is fetched from a pinned google/fonts commit, each file checked by SHA-256, and
the build refuses it unless the licence file is the OFL. pyoxipng is required: every PNG goes through
it, which keeps the output the same on every platform. With the versions above, a rebuild of the S1's
files is byte-identical on macOS arm64 and on Linux amd64 (`python:3.11-slim`), checked 2026-11-13.
