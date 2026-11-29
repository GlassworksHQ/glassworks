---
files:
  - "*.kt"
  - "*.java"
  - "*.ts"
  - "*.tsx"
  - "*.js"
  - "*.mjs"
  - "*.py"
  - "*.sh"
  - "*.c"
  - "*.h"
  - "*.S"
  - "*.rs"
  - "*.css"
  - "libs/*/gradle.properties"
  - "libs/*/NOTICE"
  - "THIRD-PARTY-NOTICES.md"
  - "!**/src/test/resources/**"
  - "!engines/engine-vitro/src/test/parity/refs/**"
  - "!engines/engine-vitro/src/test/parity/corpus/**"
---

# Ported code keeps its own licence, and says where it came from

Glassworks ports code from other projects all the time: TensorFlow Lite Micro and kissfft in `libs/voice`,
android-ip-camera in `panes/camera`, libwebrtc's frame drawer, Home Assistant's frontend and Mushroom's
cards. Ported code (translated to Kotlin or TypeScript, rewritten from upstream's source branch by
branch, or copied) stays under its upstream licence (`docs/releasing.md`, "Libraries"). It isn't
MIT just because it now lives here.

A pull request breaks this when it adds or grows code that it describes, in the PR, a comment, a
commit or a doc, as "ported from", "a port of", "taken from", "translated from", "follows upstream's
X line by line" or "from source", and doesn't record the licence. The general review won't catch it:
the code compiles and the tests pass, but the published APK, AAR or Kiln page then ships someone
else's code without the notice its licence requires.

## What the ported code needs

1. **A header in the ported file**: an SPDX line naming the upstream licence (`MIT AND Apache-2.0`
   when the file mixes our code with ported code), the upstream project, the exact tag or commit it was
   ported from, the upstream copyright line, and what changed. See `MicroFrontend.kt` and
   `MotionDetectorCore.kt`.
2. **An entry in `THIRD-PARTY-NOTICES.md`** under "Code ported into the app" (or the section of the
   artifact it ships in: Kiln, glassworks.dev), with the licence, copyright, upstream URL, commit and
   the files it lives in. The licence text must exist in `LICENSES/<SPDX id>.txt`.
3. **In a library under `libs/`**, also `extraLicenses=<SPDX id>|<upstream copyright line>` in
   `libs/<name>/gradle.properties`, and a `libs/<name>/NOTICE` that names the ported file and its
   source, so the POM and the jar's `META-INF/` carry it (as `libs/voice` does).
4. **No GPL, LGPL or other copyleft code ported into an APK, a library or Kiln** (hard rule 4 in
   `AGENTS.md`). The only decided exception is `desugar_jdk_libs` in the legacy APKs. Kiln had to be
   rewritten in a clean room when GPL-derived code from sunxi-tools and Magisk was found in it
   (`docs/research/kiln-gpl-code.md`). Flag any port from a copyleft source as needing the
   maintainer's call. Reading GPL code to describe behaviour in a research note is fine; translating it
   into shipped code is not.

Behaviour reproduced from a spec, a protocol document or black-box observation isn't a port and
needs none of this. Only flag it when the PR or the code says it follows upstream's source.

## Example

Incorrect: a new Vitro card whose KDoc says it is "ported from Mushroom 5.3.0's template card", with
only our header:

```kotlin
// SPDX-License-Identifier: MIT

/** Mushroom's template card, ported from its source (v5.3.0), branch by branch. */
internal fun buildMushroomTemplate(...)
```

Correct: the header names the upstream licence, source and changes, and `THIRD-PARTY-NOTICES.md`
gains a matching entry:

```kotlin
/* SPDX-License-Identifier: MIT AND Apache-2.0
 *
 * buildMushroomTemplate is ported from lovelace-mushroom v5.3.0
 * (src/cards/template-card/template-card.ts), <upstream copyright line>, Apache-2.0.
 * Changes: drawn with Android views instead of Lit; ... The licence text is in
 * THIRD-PARTY-NOTICES.md and LICENSES/. */
```

The same applies in a library: #989 ported libwebrtc's `VideoFrameDrawer` into `libs/ha-webrtc`, and
the review asked for the SPDX header, `extraLicenses`, a `NOTICE` and the `THIRD-PARTY-NOTICES.md`
entry before merge.
