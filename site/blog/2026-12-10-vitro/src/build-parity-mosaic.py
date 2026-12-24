#!/usr/bin/env python3
"""
Renders the Vitro blog post's animated parity mosaic:
  ../parity-cases.webp (960x540, seamless 10s WebP loop)

What it touches: reads curated reference PNGs from git (`engines/engine-vitro/src/test/parity/refs/s1/`
on `--ref`, defaulting to `origin/exp/vitro` or `HEAD` once Vitro is on main) and writes
`../parity-cases.webp` (plus an optional `--preview` PNG). Read-only against git; no network.

Requires Pillow (`pip install pillow`).

Usage:
  python3 site/blog/2026-12-10-vitro/src/build-parity-mosaic.py
  python3 site/blog/2026-12-10-vitro/src/build-parity-mosaic.py --ref HEAD --label "2,500+ parity cases  ·  4 widths  ·  12 Android CI shards"
"""

import argparse
import io
import os
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
DEFAULT_OUT = HERE.parent / "parity-cases.webp"
DEFAULT_LABEL = "2,500+ parity cases  ·  4 widths  ·  12 Android CI shards"
PARITY_REFS_DIR = "engines/engine-vitro/src/test/parity/refs/s1/"

# Curated, visually diverse set of real parity cases from the Vitro parity suite.
PREFERRED = [
    "thermostat-heat-cool.png",
    "mushroom-climate.png",
    "weather-forecast.png",
    "history-graph-climate.png",
    "media-control-playing.png",
    "gauge-needle.png",
    "modern-circular-gauge.png",
    "clock-weather-card.png",
    "mushroom-light-on.png",
    "bubble-card-button.png",
    "calendar-month-bars.png",
    "alarm-panel.png",
    "mini-graph-card.png",
    "mini-media-player.png",
    "light-on.png",
    "humidifier.png",
    "picture-entity.png",
    "picture-glance.png",
    "picture-elements.png",
    "markdown-table.png",
    "markdown-cardmod.png",
    "bar-card.png",
    "tile-color-brightness.png",
    "tile-climate.png",
    "tile-cover.png",
    "tile-fan-speeds.png",
    "tile-light-off-light-theme.png",
    "tile-person-zone-picture.png",
    "tile-timer.png",
    "tile-water-heater.png",
    "tile-update-installing.png",
    "mushroom-media-playing.png",
    "mushroom-chips.png",
    "mushroom-chips-cardmod.png",
    "mushroom-fan.png",
    "mushroom-cover.png",
    "mushroom-cover-tilt.png",
    "mushroom-alarm-armed-home.png",
    "mushroom-humidifier.png",
    "mushroom-lock.png",
    "mushroom-number.png",
    "mushroom-person.png",
    "mushroom-select.png",
    "mushroom-template-color.png",
    "mushroom-template-picture.png",
    "mushroom-template-weather-icon.png",
    "mushroom-vacuum.png",
    "entities-controls.png",
    "entities-controls-light.png",
    "entities-buttons.png",
    "entities-special-rows-theme-primary.png",
    "glance.png",
    "area.png",
    "clock-date.png",
    "date-large-title.png",
    "todo-list.png",
    "history-graph-timeline.png",
    "history-graph-two.png",
    "statistics-graph.png",
    "sensor-graph.png",
    "calendar-day.png",
    "calendar-list.png",
    "locale-de-weather-forecast.png",
    "locale-fr-clock.png",
    "locale-de-entities.png",
    "thermostat.png",
    "thermostat-water-heater.png",
    "gauge.png",
    "weather-current.png",
    "weather-forecast-freezing.png",
    "logbook.png",
    "plant-status.png",
    "shortcut-area.png",
    "heading-badges.png",
    "island-cardmod-translucent-gradient.png",
    "stack-in-card.png",
    "toggle-group.png",
    "button.png",
    "entity-light-on.png",
    "statistic-change.png",
    "alarm-panel-armed-away.png",
    "bubble-card-separator.png",
    "font-cardmod.png",
    "font-theme-web.png",
    "more-info-sensor-history.png",
    "more-info-sensor-statistics.png",
    "more-info-alarm-disarmed.png",
    "more-info-vacuum-cleaning.png",
    "more-info-update-notes.png",
    "more-info-number-slider.png",
    "d-sections-home.png",
    "d-mushroom-dense.png",
    "d-bubble-sections.png",
    "d-masonry-home.png",
    "r-wall-panel.png",
]

W, H = 960, 540
COLS = 5
PAD_X = 10
GAP = 10
COL_W = (W - PAD_X * 2 - GAP * (COLS - 1)) // COLS  # 180px per column
BG = (17, 17, 17)  # Home Assistant dark background #111111
NUM_FRAMES = 140
FPS = 14
DURATION_MS = round(1000 / FPS)


def load_font(size: int, bold: bool = False) -> ImageFont.ImageFont:
    candidates = [
        "/System/Library/Fonts/SFNS.ttf",
        "/System/Library/Fonts/Supplemental/Arial Bold.ttf"
        if bold
        else "/System/Library/Fonts/Supplemental/Arial.ttf",
        "/System/Library/Fonts/Helvetica.ttc",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
        if bold
        else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size)
            except Exception:
                pass
    return ImageFont.load_default()


def resolve_ref(requested: str | None) -> str:
    if requested:
        return requested
    for ref in ("HEAD", "origin/exp/vitro"):
        out = subprocess.check_output(
            ["git", "ls-tree", "-r", "--full-tree", "--name-only", ref, PARITY_REFS_DIR],
            text=True,
        ).strip()
        if out:
            return ref
    raise SystemExit(
        f"Could not find {PARITY_REFS_DIR} in HEAD or origin/exp/vitro; pass --ref <git-ref>."
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="Build parity-cases.webp for the Vitro blog post.")
    parser.add_argument("--ref", default=None, help="Git ref containing parity refs/s1 PNGs.")
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT, help="Output animated WebP path.")
    parser.add_argument("--label", default=DEFAULT_LABEL, help="Bottom pill caption text.")
    parser.add_argument("--preview", type=Path, default=None, help="Optional frame-0 PNG preview path.")
    args = parser.parse_args()

    ref = resolve_ref(args.ref)
    all_s1 = {
        p.split("/")[-1]
        for p in subprocess.check_output(
            ["git", "ls-tree", "-r", "--full-tree", "--name-only", ref, PARITY_REFS_DIR],
            text=True,
        ).splitlines()
        if p.endswith(".png")
    }
    selected = [name for name in PREFERRED if name in all_s1]
    print(f"Found {len(selected)}/{len(PREFERRED)} curated cases on {ref}")

    cards = []
    for name in selected:
        raw = subprocess.check_output(["git", "show", f"{ref}:{PARITY_REFS_DIR}{name}"])
        im = Image.open(io.BytesIO(raw)).convert("RGB")
        iw, ih = im.size
        ratio = ih / max(iw, 1)
        if ratio > 1.85 or ratio < 0.18:
            continue
        nh = max(32, round(ih * (COL_W / iw)))
        if nh > 260:
            continue
        px0 = im.getpixel((0, 0))
        if sum(px0) > 650:
            im = im.crop((4, 4, max(5, iw - 4), max(5, ih - 4)))
            iw, ih = im.size
            nh = max(32, round(ih * (COL_W / iw)))
        resized = im.resize((COL_W, nh), Image.Resampling.LANCZOS)
        mask = Image.new("L", (COL_W, nh), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, COL_W - 1, nh - 1], radius=8, fill=255)
        rounded = Image.new("RGB", (COL_W, nh), BG)
        rounded.paste(resized, (0, 0), mask)
        cards.append((name, rounded))

    print(f"Kept {len(cards)} well-proportioned cards (col_w={COL_W})")
    if not cards:
        raise SystemExit(
            f"No parity cards survived filtering on {ref} "
            f"(matched {len(selected)}/{len(PREFERRED)} curated names in {PARITY_REFS_DIR})."
        )

    col_items: list[list[tuple[str, Image.Image]]] = [[] for _ in range(COLS)]
    col_heights = [0] * COLS
    for name, im in cards:
        c = min(range(COLS), key=lambda i: col_heights[i])
        col_items[c].append((name, im))
        col_heights[c] += im.size[1] + GAP

    trimmed = []
    for c in range(COLS):
        items = []
        h = 0
        for _, im in col_items[c]:
            if h + im.size[1] + GAP <= 1120:
                items.append(im)
                h += im.size[1] + GAP
        trimmed.append(items)

    final_loop_h = max(sum(im.size[1] for im in items) + len(items) * GAP for items in trimmed)
    if final_loop_h < H or any(not items for items in trimmed):
        raise SystemExit(
            f"Ref {ref} produced strips shorter than the {H}px viewport "
            f"(final_loop_h={final_loop_h}, counts={[len(x) for x in trimmed]})."
        )
    print(
        f"FINAL_LOOP_H = {final_loop_h}, counts per col = {[len(x) for x in trimmed]}, "
        f"total cards = {sum(len(x) for x in trimmed)}"
    )

    col_strips = []
    for items in trimmed:
        strip = Image.new("RGB", (COL_W, final_loop_h), BG)
        total_card_h = sum(im.size[1] for im in items)
        slack = final_loop_h - total_card_h
        n = len(items)
        y = 0
        for i, im in enumerate(items):
            gap_i = (slack * (i + 1)) // n - (slack * i) // n
            strip.paste(im, (0, y))
            y += im.size[1] + gap_i
        col_strips.append(strip)

    vignette = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    vdraw = ImageDraw.Draw(vignette)
    fade_h = 56
    for y in range(fade_h):
        a = int(200 * ((1 - y / fade_h) ** 1.7))
        vdraw.line([(0, y), (W, y)], fill=(10, 11, 15, a))
    for y in range(fade_h + 18):
        a = int(235 * ((1 - y / (fade_h + 18)) ** 1.5))
        vdraw.line([(0, H - 1 - y), (W, H - 1 - y)], fill=(10, 11, 15, a))

    font_pill = load_font(15, bold=True)
    tb = vdraw.textbbox((0, 0), args.label, font=font_pill)
    tw, th = tb[2] - tb[0], tb[3] - tb[1]
    pw, ph = tw + 46, th + 18
    px = (W - pw) // 2
    py = H - ph - 16
    vdraw.rounded_rectangle(
        [px, py, px + pw, py + ph],
        radius=ph // 2,
        fill=(14, 17, 24, 232),
        outline=(125, 180, 255, 120),
        width=1,
    )
    dot_x = px + 16
    dot_y = py + ph // 2
    vdraw.ellipse([dot_x - 3.5, dot_y - 3.5, dot_x + 3.5, dot_y + 3.5], fill=(56, 189, 248, 255))
    vdraw.text((px + 28, py + (ph - th) // 2 - tb[1]), args.label, font=font_pill, fill=(241, 245, 249, 255))

    col_offsets = [
        0,
        final_loop_h // 5,
        (final_loop_h * 2) // 5,
        (final_loop_h * 3) // 5,
        (final_loop_h * 4) // 5,
    ]

    frames = []
    for f in range(NUM_FRAMES):
        canvas = Image.new("RGB", (W, H), BG)
        scroll = int(round((f / NUM_FRAMES) * final_loop_h))
        for c in range(COLS):
            x = PAD_X + c * (COL_W + GAP)
            direction = 1 if c % 2 == 0 else -1
            off = (direction * scroll + col_offsets[c]) % final_loop_h
            strip = col_strips[c]
            first_h = min(H, final_loop_h - off)
            canvas.paste(strip.crop((0, off, COL_W, off + first_h)), (x, 0))
            if first_h < H:
                canvas.paste(strip.crop((0, 0, COL_W, H - first_h)), (x, first_h))
        frames.append(Image.alpha_composite(canvas.convert("RGBA"), vignette).convert("RGB"))

    if args.preview:
        frames[0].save(args.preview)
    frames[0].save(
        args.out,
        format="WEBP",
        save_all=True,
        append_images=frames[1:],
        duration=DURATION_MS,
        loop=0,
        quality=68,
        method=4,
    )
    size_kb = args.out.stat().st_size / 1024
    print(f"Saved {args.out} ({size_kb:.1f} KB, {NUM_FRAMES} frames @ {FPS} fps, {W}x{H})")


if __name__ == "__main__":
    main()
