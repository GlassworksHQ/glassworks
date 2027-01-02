# `@glassworks/brand`

Shared design tokens, Uplight lamp styles, and mark geometry for Kiln, the panel setup page, and [glassworks.dev/brand](https://www.glassworks.dev/brand).

## Exports

| Entry | What it provides |
|---|---|
| `@glassworks/brand` | `markPlates`, `kilnPlates`, `platePath`, `MARK_SPEC` |
| `@glassworks/brand/tokens.css` | Color, type, and shape CSS custom properties (daylight and dark) |
| `@glassworks/brand/uplight.css` | `.gw-lamp` (night glow + daylight 2 px line) and `.gw-dot` status dots |
| `@glassworks/brand/favicon-kiln.svg` | Small-cut Kiln favicon |
| `@glassworks/brand/app-icon-kiln.svg` | 512 × 512 Kiln app icon |
| `@glassworks/brand/lockup-on-dark.svg` | Glassworks lockup on night (pair with `site/public/brand/lockup-on-light.svg` on light surfaces) |

## Surfaces: when to use each, and when not

**Uplight is the material, the glass stack is its signature. Light always comes from somewhere: a thin line on an edge that says this is on, and how much.**

| Surface | Use it for | Don't use it for |
|---|---|---|
| **Open screen + Uplight lamp** (`#0a0b0f` on panels; `--bg` on web) | Screens you glance at: setup, offline clock and relays, Manage overview, settings headers | Wrapping in a box, squeezing the glow into a narrow column, or cutting the lamp off mid-page |
| **Boxed glass** (`.glass`, 1 px `--edge`, no drop shadows) | Controls you tap or set: switches, rows, pickers, frame cards | Glance-only displays, alerts without actions, or stacked shadows |
| **3-pane glass stack** (`markPlates` / `kilnPlates`) | First-run setup, boot, and Kiln install and undo screens | Everyday navigation or repeated screen changes |

## The Uplight lamp

Import `@glassworks/brand/tokens.css` and `@glassworks/brand/uplight.css`, then place `.gw-lamp` on the bottom edge of a clipped container (or on a thin line across its column):

```html
<div class="stage">
  <div class="gw-lamp" style="--h: 0.72" aria-hidden="true"></div>
</div>
```

- **Meaning:** The lamp always says **this is on, and how much** (`--h` from `0` to `1`): setup progress, offline relay or clock, screen brightness, sound volume, network signal, pane on/off, theme preview, or Manage online state.
- **Count:** One lamp per page. The only exception is a row of equal on/off items (offline relays, Appearance themes).
- **Colors:** Sky to violet by default. Add `.gw-lamp-ember` only in Kiln. Home colors appear only in setup and sign-in. **Never amber, rose, or green.** When something is wrong, drop the lamp to low or `.gw-lamp-off` and put status on a 6 to 8 px `.gw-dot` beside the words.
- **Dark vs. light:** On night (`.gw-lamp-night` or dark theme), the lamp casts a wide, soft glow with no sharp edge from a bright line. In daylight (`.gw-lamp-day` or light theme), there is **no glow**: a 2 px colored line whose length follows `--h` and a 4 to 6% tint do its job.
- **Motion & buttons:** Calm single settles (`240 to 280 ms` in, `160 to 200 ms` out, `400 to 550 ms` lamp; `950 ms` when a relay lights up), all off under `prefers-reduced-motion`. Only the status dot pulses. At most one white main button per screen (ember in Kiln).

On Android panels, use `dev.glassworks.ui.Uplight` instead of re-implementing the lamp.

## Syncing from `glassworks.dev`

`tokens.css`, `mark.ts`, and the SVGs are generated from `site/` by `sync.mjs`:

```bash
npm run sync -w @glassworks/brand
npm run check -w @glassworks/brand
```
