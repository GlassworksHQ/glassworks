# Branding

This page lists the brand assets each part of the repository uses. For the latest rules and downloads,
see the [Glassworks brand guide](https://www.glassworks.dev/brand).

## Where to find it

| What | Where |
|---|---|
| Mark, colour, type, motion, and all downloads | [glassworks.dev/brand](https://www.glassworks.dev/brand) |
| Uplight surfaces, the lamp, and when to use each | [glassworks.dev/brand#uplight](https://www.glassworks.dev/brand#uplight) |
| Shared web tokens and Uplight CSS (`@glassworks/brand`) | [`kiln/packages/brand/README.md`](../kiln/packages/brand/README.md) |
| Built on Glassworks badge and its rules | [glassworks.dev/brand#badge](https://www.glassworks.dev/brand#badge) |
| Renders natively with Vitro badge for dashboard READMEs | [glassworks.dev/brand#vitro-native](https://www.glassworks.dev/brand#vitro-native) |
| Core, pane and Kiln badges | [glassworks.dev/brand#parts](https://www.glassworks.dev/brand#parts) |
| Licence, status and roadmap badges (instead of shields.io) | [glassworks.dev/brand#info](https://www.glassworks.dev/brand#info) |
| README banners (core, Kiln, libraries, frames) | [glassworks.dev/brand#banners](https://www.glassworks.dev/brand#banners) |
| What you may and may not do with the names | [glassworks.dev/trademarks](https://www.glassworks.dev/trademarks) |
| Source of the assets, and the generator | [`site/`](../site/README.md), the site's app in this repo: `public/brand/`, `scripts/brand/` |

Every badge and banner comes as `-on-dark.svg` and `-on-light.svg`. Text is outlined, so they need
no fonts. Each section on /brand has a README snippet you can copy. It uses `<picture>`, so the
image follows GitHub's theme.

## What each part of this repo uses

| Part | Badge or banner | Where it goes |
|---|---|---|
| The repository's front page | **Glassworks banner** (`banner-glassworks-on-*.svg`), then the status and roadmap badges | Top of [README.md](../README.md). /brand gives this banner to the org profile and the main README. It has no licence badge, because the repository is mixed: MIT, with the core under MPL-2.0. Its frame list is the frame catalog card, `/frames/catalog-on-*.svg`, which the site draws from every `frame.json` at each deploy, so nobody edits it by hand |
| The S1 app, the app on the core | **Built on Glassworks** (`badge-on-*.svg`) | Top of [frames/aqara-s1-plus/android/README.md](../frames/aqara-s1-plus/android/README.md). The badge rules also ask for it on the app's About screen |
| A library in `libs/` | **Library banner** (`banner-library-<name>-on-*.svg`), then the MIT licence, status and roadmap badges | Top of that library's README. Copy the header of [improv's README](../libs/improv/README.md) |
| Libraries in a list or table, where a banner doesn't fit | **Library badge** (`badge-library-on-*.svg`) | E.g. the Libraries section of [principles.md](principles.md) |
| [Glassworks Principles](principles.md) | **Principles banner** (`banner-principles-on-*.svg`), then a part badge under each part's heading | `docs/principles.md` |
| The Glassworks core (`dev.glassworks.*`), including the pane API | **Core banner** (`banner-core-on-*.svg`) as the header, and the **core badge** (`badge-core-on-*.svg`) | `pane-api/src/main/java/dev/glassworks/README.md` |
| A pane | **Pane badge** (`badge-pane-on-*.svg`) | The pane's README |
| An official shard (`shards/<id>/`) | **Shard banner** (`banner-shard-<id>-on-*.svg`), then the **shard badge** (`badge-shard-on-*.svg`) and the MIT licence and status badges | Top of `shards/<id>/README.md`. glassworks.dev draws it from `shards/catalog.json`, the shard's `icon.svg`, and `site/src/lib/shard-banners.json` (see [Adding a shard banner](#adding-a-shard-banner)). Generic shard docs use `banner-shard-on-*.svg` |
| [Clarity](perf.md), the perf test and grade every frame follows | **Core badge** (`badge-core-on-*.svg`) alone, under the title. No banner | `docs/perf.md`. Its tools in `tools/perf` stay plain, like every dev tool |
| Vitro, the native dashboard renderer (`engines/engine-vitro`) | **Vitro banner** (`banner-vitro-on-*.svg`), then the **Vitro badge** (`badge-vitro-on-*.svg`) and the MPL-2.0 licence, status and roadmap badges | Top of [engines/engine-vitro/README.md](../engines/engine-vitro/README.md) |
| The installer (`kiln/`, `frames/aqara-s1-plus/tools/install.sh`) | **Kiln badge** (`badge-kiln-on-*.svg`) | Kiln's README. The S1 installer is still S1-branded until it moves into Kiln |
| A frame (`frames/<id>/`) | **Frame banner** (`banner-frame-<id>-on-*.svg`), then the Built on Glassworks badge, the Kiln badge if Kiln installs it, and the status, roadmap and Clarity badges | Top of `frames/<id>/README.md`. glassworks.dev draws it from the frame's `frame.json` (see [Adding a frame banner](#adding-a-frame-banner)) |

Device-specific code lives in the frame, so it doesn't get a badge of its own.

## Licence, status and roadmap

Use the Glassworks info badges, not shields.io: a licence badge, `badge-roadmap`, and one status
badge for the stage the data gives (a frame's `frame.json`, a pane's `pane.json`, a library's `status` in
`site/src/lib/libraries.json`, or the project's, the core's and Kiln's in `site/src/lib/parts.json`;
`tools/check-status.py` fails on a badge that disagrees or has nothing behind it): `badge-status-planned`, `badge-status-under-development`,
`badge-status-alpha`, `badge-status-beta` or `badge-status-stable`. Each comes as `-on-dark.svg` and `-on-light.svg`. They're on [/brand#info](https://www.glassworks.dev/brand#info), with a README snippet.
The licence badge is `badge-license` (MPL-2.0) for the Glassworks core and `badge-license-mit` (MIT)
for the libraries in `libs/`, which are MIT like the rest of this repo.
They sit on the same field as the part badges, so a header reads as one set. If you need one that
isn't there, add it to the generator. Only a live value, such as the latest release version, still
needs shields.io or a release link.

## Adding a library

All libraries share one banner drawing, so only its name and one-line description change:

1. Add the library to `site/src/lib/libraries.json`: its `name`, which is the folder name (e.g.
   `esphome-api`), a one-line `description`, and its `status` (the stage its README's badge shows).
2. Run `npm run brand -w site` and commit the new SVGs in `site/public/brand/`.
3. Put the banner snippet from [/brand#banners](https://www.glassworks.dev/brand#banners) at the
   top of the library's README, with the file name swapped for `banner-library-<name>`. The SVGs
   and the README link can land together in one PR.

CI checks step 3: `tools/check-brand-images.py` (in the scripts job) fails while a README points at
a banner or badge that glassworks.dev doesn't serve yet. On a pull request, an image whose file in
`site/public/brand/` is added or updated in the same PR is treated as pending deployment, and one
that's missing already is only a warning; `main` and nightly runs still fail until the site deploys it.

Don't draw a banner or badge by hand, and don't recolour one. If one is missing, add it to the
generator.

## Adding a frame banner

Every frame gets its own banner, drawn from its `frames/<id>/design/frame.json`: the device from
`model`, the name with `brand` set light, `frames/<id>`, and `tagline` (at most 50 characters). It
has no hue of its own: a frame is hardware, the bottom plate of the stack.

1. Give the frame's `frame.json` a `brand` (the maker's part of `name`, if any) and a `tagline`.
2. Run `npm run brand -w site` and commit the new SVGs in `site/public/brand/` in the same PR. The
   site's build fails if a frame's banner isn't the one its `frame.json` gives.
3. Put the banner at the top of the frame's README in the same PR, with the file name
   `banner-frame-<id>`.

The frame's README also carries its Clarity badge, `https://www.glassworks.dev/frames/<id>/clarity-on-dark.svg`
and `-on-light.svg`. The site draws it at build time from the frame's published summary,
`clarity/clarity.json` (beside its report, [docs/perf.md](perf.md#published-results); until a frame has one, it
reads "not measured"), and `tools/check-brand-images.py` doesn't check it: that tool covers `/brand/` images only.

## Adding a shard banner

Every official shard in `shards/catalog.json` gets its own banner, drawn from `shards/catalog.json`,
its `src/main/shard/icon.svg`, and a short tagline (at most 50 characters) in
`site/src/lib/shard-banners.json`. It carries the panes' sky-to-violet light.

1. Add the shard's tagline to `site/src/lib/shard-banners.json`.
2. Run `npm run brand -w site` and commit the new SVGs in `site/public/brand/`. The site's build
   fails if an official shard's banner isn't what its catalog entry and icon draw.
3. Put the banner at the top of `shards/<id>/README.md` in the same PR, with the file name
   `banner-shard-<id>`.

## Credit for the work a frame stands on

Our brand never goes on someone else's work. When a frame relies on another project (the Mirror runs
[Lemon Glass Panes](https://github.com/git-nimrod/glass-panes)' Android image), that project keeps its own
name and its author's, and we say so where people meet it: "This image is built by git-nimrod as part
of Lemon Glass Panes." Don't put the Glassworks mark, a banner or a badge on their image, their releases or
their screens, and don't rename what they made. The data is the frame's `credits`
([frames/README.md](../frames/README.md#credits)); the site, Kiln and the frame's README show it, and
Kiln's tests fail if a recipe uses outside work without a credit.

## Colour, in short

The full palette is on [/brand#colour](https://www.glassworks.dev/brand#colour). These four rules
matter most when you build UI here:

- **Sky to violet** means "on" or "lit".
- **Ember** (orange to rose) belongs to Kiln and the installer only.
- **Green, amber and rose** mean status (ready, working, problem), and nothing else.
- The panel's own screens are always night (`#0a0b0f`), even when the OS is in light mode.

## S1's own branding

The boot splash and boot animation show the Glassworks stack and wordmark, drawn in #63, with the
frame's name under them. The social preview still shows S1's older Glass Tile mark. Both live in
[`branding/`](../branding/glass-tile/README.md) and use the same colours and type (Inter).
