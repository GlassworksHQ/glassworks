# `picture-elements`, Inline Artwork, and Asset Limits in Vitro

Use this reference when designing illustrated or floorplan dashboards (like the `glassworks-theme/examples/lake-house` pattern) so you don't have to inspect Vitro's Kotlin source to know what Vitro accepts natively.

## Native `picture-elements` support

Vitro draws Home Assistant's `picture-elements` card (`hui-picture-elements-card`) natively with:
- Base image from `image:` (URL, `/local/...`, or `data:image/...`) or `camera_image:`.
- Overlay element types: `state-icon`, `state-label`, `state-badge`, `icon`, `service-button`, `image`, and `conditional` wrapping those elements.
- Positioning via `style:` with `left`, `top`, `width`, `height`, and `transform` (defaulting to HA's `translate(-50%, -50%)`).
- Full action support: `tap_action`, `hold_action`, `double_tap_action` (`toggle`, `more-info`, `navigate`, `perform-action` / `call-service`, `none`), including `confirmation:`.

## Image & `data:` URI limits

Values enforced by Vitro's `DataImageLoader` and `VitroCardContext`:

| Limit | Value | Notes |
|---|---|---|
| `MAX_DATA_IMAGE_CHARS` | **2 MiB** (`2,097,152` chars) | Longest `data:` URI accepted for a single image (raster base64 or inline SVG). Keep each WebP well under 250 KB for fast load and small Lovelace storage JSON. |
| `MAX_IMAGE_DIM` | **720 px** default long edge | Standard card images downsample to 720 px; large hero/floorplan images use `BigPictures` up to the card's viewport box. Author artwork at `1×–1.5×` the panel's `display.width × display.height` (for example `1024×600` or `1536×900` for a 1024×600 panel). |
| Preferred raster format | **WebP** (`data:image/webp;base64,...` or `/local/...`) | Supports transparency cleanly (`cwebp -q 90 -alpha_q 96 -sharp_yuv`) at a fraction of PNG size. |
| Inline SVG (`data:image/svg+xml`) | Supported by Vitro's `MdSvg` | Always include explicit `width`, `height`, and `viewBox` attributes (CSS Images 3 defaults viewBox-only SVGs to 300 px wide). Complex SVG filters/masks/foreignObject can force a fallback—pre-rasterize illustrated scenes from SVG to WebP (`rsvg-convert` → `cwebp`) for crisp, predictable rendering on Android 8–15 panels. |

## Illustrated house / day-night pattern

1. **Base scene + `sun.sun` day/night swap:** Use an `image:` element bound to `entity: sun.sun` with `state_image: { above_horizon: ..., below_horizon: ... }` covering `left: 50%`, `top: 50%`, `width: 100%`.
2. **Per-room lit overlays:** Layer transparent room-glow WebPs (`image` elements bound to each `light.*` / `switch.*` entity with `state_image: { "on": ..., "off": <1x1 transparent>, "unavailable": <muted/grey overlay> }`).
3. **Touch targets:** Place transparent or subtle `state-icon` / `image` / `state-label` hit regions sized generously for wall touch (`≥ 48 dp` on the target panel's `display.density`), with `tap_action: { action: toggle }` and `hold_action: { action: more-info }` for dimmers/climate.
4. **Avoid visual-editor warnings:** Don't add unsupported `aspect_ratio` on `picture-elements` when the base image already matches the panel's exact aspect ratio (`panel.display.width / panel.display.height`); use a `panel: true` view so the illustration fills the wall screen edge-to-edge.
5. **Inline vs `/local/` assets:**
   - **Inline `data:image/webp;base64,...`** makes the dashboard completely self-contained inside Home Assistant storage (zero `/config/www/` file copies, survives HA migrations cleanly). Keep total dashboard JSON comfortably under ~2 MB.
   - **`/local/<slug>/...`** keeps the YAML tiny if you have many high-res overlays—test locally with `vitro_sim.py --local-dir ./www`.
