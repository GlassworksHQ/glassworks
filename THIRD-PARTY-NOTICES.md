# Third-party notices

Glassworks' own code is MIT ([LICENSE](LICENSE)), except the Glassworks core, which is MPL-2.0
([its README](pane-api/src/main/java/dev/glassworks/README.md#licence)). This file lists the third-party code that the
project distributes: in the S1 app's APK (with the signed radio bundle that release APKs carry), in
the official shards (`.gwp` add-ons, [section 5](#5-official-shards)), and in the files Kiln, the web installer at
https://kiln.glassworks.dev, serves. For each part it gives the version, the licence
(as an SPDX identifier), where it comes from and where its source is. The libraries published to Maven
Central (`dev.glassworks:*`, [docs/releasing.md](docs/releasing.md#libraries)) contain only this
project's MIT code and the ported files named under [Code ported into the app](#code-ported-into-the-app); their
dependencies come from Maven Central under their own licences.

The full licence texts are in [`LICENSES/`](LICENSES), named by SPDX identifier. Those files are the
standard texts. The copyright holders are named under each component below. The app shows this file
and those texts under **Open source licences** in its hidden settings: tap the top-left corner five
times.

**Frames credit the work they stand on.** This file covers code we distribute. Some frames also rely
on other people's work: another project's Android image, an exploit, a tool or research. Each frame
names those people in its `frame.json` `credits`, and glassworks.dev, Kiln and the frame's README
show them where that work is used ([frames/README.md](frames/README.md#credits)). A new frame that
uses someone else's work adds a credit, whether or not it is listed here.

Checked against the code on 2026-11-10. `checkThirdPartyNotices` in
`frames/aqara-s1-plus/android/build.gradle.kts` fails a release build if a library in the APK is
missing from section 1.

## Contents

1. [The S1 app APK](#1-the-s1-app-apk)
2. [Radio bundle (inside release APKs)](#2-radio-bundle-inside-release-apks)
3. [Web installer downloads](#3-web-installer-downloads)
4. [The web installer page itself](#4-the-web-installer-page-itself)
   - [Kiln, the Next.js installer](#kiln-the-nextjs-installer)
   - [glassworks.dev, the project site](#glassworksdev-the-project-site)
5. [Official shards](#5-official-shards)
   - [Intercom](#intercom)
   - [Scanner and Guest Wi-Fi](#scanner-and-guest-wi-fi)
6. [Not distributed by this project](#6-not-distributed-by-this-project)
7. [Corresponding source for GPL, LGPL and MPL parts](#7-corresponding-source-for-gpl-lgpl-and-mpl-parts)

---

## 1. The S1 app APK

`sh.edm.s1kiosk`, built from [`frames/aqara-s1-plus/android`](frames/aqara-s1-plus/android) by
`.github/workflows/release.yml`. These are the libraries in the APK: the release runtime classpath
of `:kiosk`, including transitive dependencies. The versions are the ones Gradle resolves.

### GeckoView (browser engine)

- Module: `org.mozilla.geckoview:geckoview-armeabi-v7a:159.0.20261102144711` (the armeabi-v7a APK),
  `org.mozilla.geckoview:geckoview-arm64-v8a:159.0.20261102144711` (the arm64-v8a APK),
  `org.mozilla.geckoview:geckoview:159.0.20261102144711` (the Google Play app bundle, with every ABI)
- Licence: MPL-2.0. Some engine libraries are LGPL-2.1-or-later: `liblgpllibs.so`, and
  `libmozavcodec.so`/`libmozavutil.so` (parts of FFmpeg). Other parts are under other free licences.
- Copyright: Mozilla Foundation and contributors
- Upstream: https://geckoview.dev
- Source: mozilla-release revision `7b34a03a910d0385299f4a9f27aa585a786862d8`,
  https://hg.mozilla.org/releases/mozilla-release/rev/7b34a03a910d0385299f4a9f27aa585a786862d8
- GeckoView's own list of the third-party code it contains, with every licence text, is inside the
  APK (`about:license`, in `assets/omni.ja`). It is also at
  https://hg.mozilla.org/releases/mozilla-release/file/7b34a03a910d0385299f4a9f27aa585a786862d8/toolkit/content/license.html

### The legacy build of Glassworks for generic Android (#198)

`dev.glassworks.generic_android.legacy`, for Android 6 and 7: the `legacy` build type of
[`frames/generic-android/android`](frames/generic-android/android). Its libraries are the generic app's (all
listed in this section), with these differences. `checkLegacyThirdPartyNotices` in that build file fails a legacy
build if one is missing here.

- **GeckoView 144** in place of 159: `org.mozilla.geckoview:geckoview-arm64-v8a:144.0.20251027123126` (the
  arm64-v8a APK), `org.mozilla.geckoview:geckoview-armeabi-v7a:144.0.20251027123126` (the armeabi-v7a APK), and
  `org.mozilla.geckoview:geckoview-exoplayer2:144.0.20251027123126`. Licence, copyright, upstream and `about:license`
  as for GeckoView 159 above. Source: mozilla-release revision `5f480a9ab713ba79e5a14face39aacb038c36f30`,
  https://hg.mozilla.org/releases/mozilla-release/rev/5f480a9ab713ba79e5a14face39aacb038c36f30
- **desugar_jdk_libs** 2.1.5 (`com.android.tools:desugar_jdk_libs:2.1.5`): OpenJDK's `java.time`, `java.util`
  and other classes for Android versions that lack them (core library desugaring). The build compiles the ones the
  app calls into the APK's code. Licence: GPL-2.0-only WITH Classpath-exception-2.0 (`LICENSES/GPL-2.0.txt`,
  `LICENSES/Classpath-exception-2.0.txt`): the exception lets the app link it and keep its own licence.
  Copyright: Oracle and/or its affiliates, and Google LLC. Upstream and source: https://github.com/google/desugar_jdk_libs
  (release 2.1.5). Allowed by the maintainer on 2026-11-16 as the one exception to the repo's no-GPL rule
  (`AGENTS.md`, rule 4), in two apps: this legacy APK, and the legacy engine's debug test app
  (`dev.glassworks.s1.legacy`, never released; test builds on branches named `legacy` upload it). Extended by the
  maintainer on 2026-11-25 to a third: Vitro's debug test app (`dev.glassworks.vitro.test`,
  `engines/engine-vitro/test-app`, minSdk 23, debug only and never released; CI builds it for the emulator jobs).
  Only those three ship its classes. The current generic builds (minSdk 26) set desugaring up too, because AGP turns it on per
  module, but none of its classes go into their APKs. The S1 app doesn't use it.
- **AndroidX and kotlinx.coroutines at GeckoView 144's versions**, which it resolves to in place of the current
  build's (all Apache-2.0; copyright, upstream and source as for the current versions under Kotlin and AndroidX):
  - `androidx.annotation:annotation-experimental:1.5.1`
  - `androidx.annotation:annotation-jvm:1.9.1`
  - `androidx.annotation:annotation:1.9.1`
  - `androidx.collection:collection-jvm:1.5.0`
  - `androidx.collection:collection:1.5.0`
  - `androidx.concurrent:concurrent-futures:1.1.0`
  - `androidx.core:core:1.17.0`
  - `androidx.lifecycle:lifecycle-common-jvm:2.9.3`
  - `androidx.lifecycle:lifecycle-common:2.9.3`
  - `androidx.lifecycle:lifecycle-process:2.9.3`
  - `androidx.lifecycle:lifecycle-runtime-android:2.9.3`
  - `androidx.lifecycle:lifecycle-runtime:2.9.3`
  - `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1`
  - `org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.8.1`
  - `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.8.1`
  - `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1`

### The Google Play build of Glassworks for generic Android (#1499)

`dev.glassworks.play`: the `play` build type of [`frames/generic-android/android`](frames/generic-android/android),
one app bundle for every ABI the frame runs, which Google Play splits per device. Its libraries are the generic app's
(all listed in this section), with one difference: GeckoView 159's multi-ABI AAR
(`org.mozilla.geckoview:geckoview:159.0.20261102144711`, listed under GeckoView above) in place of the per-ABI ones.
`checkPlayThirdPartyNotices` in that build file fails a Play build if one is missing here. Like every build, it has no
Google Play services client libraries.

### libwebrtc (Vitro's WebRTC camera streams)

With Vitro on, the S1 app, Glassworks for generic Android and the Shelly Wall Display XL's app play Home Assistant
cameras over WebRTC with the [`ha-webrtc`](libs/ha-webrtc/README.md) library, which runs on libwebrtc. All three APKs
carry it.

- **WebRTC Android SDK** 150.7871.04, prefixed: `io.github.webrtc-sdk:android-prefixed:150.7871.04`, the
  webrtc-sdk project's build of Chromium's WebRTC M150 (branch-heads/7871) with its Java package renamed to
  `livekit.org.webrtc`. Its Java classes and native library (`liblkjingle_peerconnection_so.so`, one per ABI).
  Licence: BSD-3-Clause, Copyright (c) 2011, The WebRTC project authors, with WebRTC's additional IP rights grant
  (`PATENTS`, in `LICENSES/LicenseRef-libwebrtc-notices.txt`).
  Upstream: https://github.com/webrtc-sdk/android and https://webrtc.googlesource.com/src (branch-heads/7871).
- **Third-party code inside the native library.** The libraries WebRTC's own licence generator
  (`tools_webrtc/libs/generate_licenses.py`) lists for its Android build, at the revisions branch-heads/7871's
  `DEPS` pins:
  - **BoringSSL** (`f91f1447397c6719f9774dfb8e67329378e1f3d3`): Apache-2.0, The BoringSSL Authors; its fiat-crypto
    code Apache-2.0 (or MIT), Copyright 2015-2020 the fiat-crypto authors. https://boringssl.googlesource.com/boringssl
  - **libvpx** (`31af37b1bd2774d11a932c1cd9a3849328375f64`, v1.16.0): BSD-3-Clause, Copyright (c) 2010, The WebM
    Project authors. https://chromium.googlesource.com/webm/libvpx
  - **libaom** (`c213343c8d32bcae729fe09fcba16e1f371cb23b`): BSD-2-Clause, Copyright (c) 2016, Alliance for Open
    Media, with the Alliance for Open Media Patent License 1.0 (`PATENTS`, in
    `LICENSES/LicenseRef-libwebrtc-notices.txt`). https://aomedia.googlesource.com/aom
  - **dav1d** (`1718ff9aded99f0a89f5c7940d6afb8948301e33`): BSD-2-Clause, Copyright © 2018-2025, VideoLAN and dav1d
    authors. https://code.videolan.org/videolan/dav1d
  - **libyuv** (`de63bd90f4396313f864ad58b65279e7894451a9`): BSD-3-Clause, Copyright 2011 The LibYuv Project
    Authors. https://chromium.googlesource.com/libyuv/libyuv
  - **Opus** (Chromium's `third_party/opus`, `55513e81`): BSD-3-Clause, Copyright 2001-2023 Xiph.Org, Skype Limited,
    Octasic, Jean-Marc Valin, Timothy B. Terriberry, CSIRO, Gregory Maxwell, Mark Borgerding, Erik de Castro Lopo,
    Mozilla, Amazon. https://opus-codec.org
  - **libsrtp** (`cd5d177bf1fde755ddb4c7f0d9ff7693f8b49e5e`): BSD-3-Clause, Copyright (c) 2001-2017 Cisco Systems,
    Inc. https://chromium.googlesource.com/chromium/deps/libsrtp
  - **crc32c** (`d3d60ac6e0f16780bcfcc825385e1d338801a558`): BSD-3-Clause, Copyright 2017, The CRC32C Authors.
    https://github.com/google/crc32c
  - **Abseil**, **jni_zero**, **rnnoise**, **pffft**, **zlib** and **protobuf** (Chromium's `third_party` at
    `7c92732938de0ef7e28f5da231994723f938f407`): Abseil Apache-2.0 (The Abseil Authors); jni_zero BSD-3-Clause
    (Copyright 2023 The Chromium Authors); rnnoise BSD-3-Clause (Copyright (c) 2017, Mozilla; 2007-2017, Jean-Marc
    Valin; 2005-2017, Xiph.Org Foundation); pffft under its FFTPACK licence (Copyright (c) 2013 Julien Pommier;
    2004 UCAR), text in `LICENSES/LicenseRef-libwebrtc-notices.txt`; zlib Zlib (Jean-loup Gailly and Mark Adler);
    protobuf BSD-3-Clause (Copyright 2008 Google Inc.). https://chromium.googlesource.com/chromium/src/third_party
  - **libc++, libc++abi and libunwind** (LLVM; `5abc7f839700f0f17338434e1c1c6a8c87c00c11`,
    `8f11bb1d4438d0239d0dfc1bd9456a9f31629dda`, `d6c7a21e978f0adaa43accaad53bc64f0b64f6ec`):
    Apache-2.0 WITH LLVM-exception (`LICENSES/LLVM-exception.txt`), the LLVM Project contributors.
    https://github.com/llvm/llvm-project
  - **WebRTC's own bundled code**: G.711 and G.722 (SpanDSP, Steve Underwood, public domain), fft (Copyright 1995,97
    Mark Olesen), Ooura FFT (Copyright Takuya Ooura, 1996-2001), spl_sqrt_floor (Wilco Dijkstra, public domain).
    Their notices, verbatim, are in `LICENSES/LicenseRef-libwebrtc-notices.txt`.

### QuickJS (scripts in dashboards)

[`engines/engine-vitro-scripts`](engines/engine-vitro-scripts/README.md) runs the JavaScript in people's dashboards. Its native
library, `libscripts.so` (one per ABI), is QuickJS with a thin layer of our own.

- **quickjs-ng** 0.19.0: `quickjs.c`, `libregexp.c`, `libunicode.c` and `dtoa.c`, compiled unchanged from
  https://github.com/quickjs-ng/quickjs (tag `v0.19.0`), which `native/build.sh` downloads by hash. MIT,
  Copyright (c) 2017-2026 Fabrice Bellard, Copyright (c) 2017-2024 Charlie Gordon, Copyright (c) 2023-2026 Ben Noordhuis,
  Copyright (c) 2023-2026 Saúl Ibarra Corretgé.
- **Unicode data** in `libunicode.c`: tables made from the Unicode Character Database. Unicode-3.0, Copyright © 1991-2025 Unicode, Inc.

### Libraries the app uses directly

- **LiteRT** (formerly TensorFlow Lite) 1.4.1: `com.google.ai.edge.litert:litert:1.4.1`,
  `com.google.ai.edge.litert:litert-api:1.4.1`. Apache-2.0, Copyright The TensorFlow Authors.
  https://github.com/google-ai-edge/LiteRT (tag `v1.4.1`). Its native library `libtensorflowlite_jni.so`
  also contains TensorFlow's bundled third-party code, for example ruy (Apache-2.0) and cpuinfo
  (BSD-2-Clause). Those are listed in the source tree's `third_party/`.
- **Bouncy Castle** (provider) 1.80: `org.bouncycastle:bcprov-jdk18on:1.80`. MIT (the "Bouncy Castle
  Licence" is the MIT text). Copyright (c) 2000-2023 The Legion of the Bouncy Castle Inc.
  (https://www.bouncycastle.org). Source: https://github.com/bcgit/bc-java (tag `r1rv80`).
- **AndroidX Media3** 1.11.1 (ExoPlayer): Apache-2.0, Copyright The Android Open Source Project.
  https://github.com/androidx/media (tag `1.11.1`). Modules: `androidx.media3:media3-exoplayer:1.11.1`,
  `androidx.media3:media3-common:1.11.1`, `androidx.media3:media3-container:1.11.1`,
  `androidx.media3:media3-database:1.11.1`, `androidx.media3:media3-datasource:1.11.1`,
  `androidx.media3:media3-decoder:1.11.1`, `androidx.media3:media3-extractor:1.11.1`,
  `androidx.media3:media3-exoplayer-hls:1.11.1`.
- **ZXing** core 3.5.3: `com.google.zxing:core:3.5.3`. Apache-2.0, Copyright ZXing authors.
  https://github.com/zxing/zxing (tag `zxing-3.5.3`).
- **AndroidSVG** 1.4: `com.caverock:androidsvg-aar:1.4`. Apache-2.0, Copyright 2013 Paul LeBeau, Cave Rock Software
  Ltd. https://github.com/BigBadaboom/androidsvg (tag `v1.4`). Vitro draws SVG pictures by URL with it (#1804).
- **XZ for Java** 1.10: `org.tukaani:xz:1.10`. 0BSD. https://github.com/tukaani-project/xz-java
  (tag `v1.10`).

### Code ported into the app

- **TensorFlow Lite Micro audio microfrontend** (`tensorflow/lite/experimental/microfrontend/lib`:
  window, fft, filterbank, noise reduction, PCAN gain control, log scale). Apache-2.0, Copyright 2018
  The TensorFlow Authors. Ported to Kotlin in
  `libs/voice/src/main/java/dev/glassworks/voice/MicroFrontend.kt`, which stays under Apache-2.0 and
  says what changed. Ported from the copy in https://github.com/rhasspy/pymicro-features (tag
  `v2.0.2`, commit `96bd69cfad79aa67697e176570d3dd87052c3def`), the same code as
  https://github.com/tensorflow/tflite-micro.
- **kissfft** (the 16-bit fixed-point `kiss_fft` and `kiss_fftr` the microfrontend uses).
  BSD-3-Clause, Copyright (c) 2003-2010 Mark Borgerding. Ported in the same file, from the same copy.
  https://github.com/mborgerding/kissfft
- **android-ip-camera** (the motion detector, the RTSP server and the ONVIF server with
  WS-Discovery). MIT, Copyright (c) 2025 DigitallyRefined and contributors. Ported from the
  maintainer's fork, https://github.com/aguilaair/android-ip-camera (branch `onvif-rtsp-motion`,
  commit `7b5e6f28b7cbcb0f06716365d995e3a5d5cf1050`; `H264Bitstream.kt` as upstream had it at
  `90f9f80f0237832b1251f511592296e5ac5a630a`), itself a fork of
  https://github.com/DigitallyRefined/android-ip-camera. In
  `panes/camera/src/main/java/dev/glassworks/camera/MotionDetectorCore.kt` and
  `panes/camera/src/main/java/dev/glassworks/camera/onvif/`. Those files stay under MIT, and each says
  what changed. `OnvifServer.kt` also includes upstream `ca0085d12591465db309f571ac12f48d8a9f47dc` (a HEAD answer's
  Content-Length) and `c58342b20009b4d0900cad082c35efb2eae26dff` (WS-BaseNotification push subscriptions), synced
  2026-11-20.
- **button-card** (the card's config merging, its `state:` matching, its color rules and its stylesheet's grid
  layouts, for Vitro's native `custom:button-card`, plus its CSS named color table shared across the app). MIT, Copyright (c) 2018, Alexandre Garcia. Ported from
  https://github.com/custom-cards/button-card at tag `v7.1.1` (`src/button-card.ts`, `src/helpers.ts`,
  `src/styles.ts`, `src/common/state_color.ts`, `src/common/compute_state_display.ts` and what it formats with) to Kotlin in
  `pane-api/src/main/java/dev/glassworks/theme/CssColors.kt` and
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/ButtonCardModel.kt`, `CustomButtonCard.kt`,
  `ButtonCardCss.kt`, `ButtonCardGrid.kt`, `ButtonCardLock.kt`, `ButtonCardPlaces.kt` and `ButtonCardText.kt`, to JavaScript (how it runs its templates) in
  `engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/scripts/button-card.js`, and to TypeScript in `site/src/lib/vitroButtonCard.ts`. Those files stay under MIT.
- **clock-weather-card** (its config resolution, forecast rows, temperature bars, number and temperature formatting
  and layout, and its own words in `locales/*.json`, for Vitro's native `custom:clock-weather-card`). MIT, Copyright
  (c) 2026 Patrick Kissling. Ported from https://github.com/pkissling/clock-weather-card at tag `v3.1.0` to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/ClockWeatherCard.kt`,
  `ClockWeatherCardParts.kt`, `ClockWeatherListGrid.kt` and `ClockWeatherCardModel.kt`, which stay under MIT; its
  translations, flattened, in
  `dev/glassworks/engine/vitro/cwc/locales.json` (Java resources).
- **Horizon Card** (the default sun and moon graph, layout, labels and time handling in Vitro's `Horizon*.kt`
  and `dev/glassworks/engine/vitro/horizon/labels.json`). Adapted in Kotlin from
  [v1.5.3](https://github.com/rejuvenate/lovelace-horizon-card/tree/v1.5.3/src), including its SunCalc3 date handling.
  MIT, Copyright (c) 2021 AitorDB and (c) 2023 rejuvenate/lovelace-horizon-card. See `LICENSES/MIT-horizon-card.txt`.
- **SunCalc3** (the solar events and solar and lunar positions in Vitro's `HorizonSky.kt`). Adapted from
  [2.0.5](https://registry.npmjs.org/suncalc3/-/suncalc3-2.0.5.tgz), `suncalc.js`. BSD-2-Clause,
  Copyright (c) 2014, Vladimir Agafonkin. The source also credits Vladimir Agafonkin (2011–2015) and
  Robert Gester (2022). See `LICENSES/BSD-2-Clause-suncalc3.txt`.
- **mini-media-player** (its config, state and commands, its stylesheets' layout, and its own words in `src/translations.ts`,
  for Vitro's native `custom:mini-media-player`). MIT, Copyright (c) 2018-2019 Karl Kihlström. Ported from
  https://github.com/kalkih/mini-media-player at tag `v1.16.12` to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/MiniMediaPlayer*.kt` and `Mmp*.kt`; its words for the
  text field and the speaker list are in `dev/glassworks/engine/vitro/mini-media/words.json` (Java resources).
- **culori** (the OKLCH, OKLab and linear-sRGB conversions, `formatHex` and WCAG luminance, for the primary palette
  HA 2026.12 generates for a custom theme). MIT, Copyright (c) 2018 Dan Burzo. Ported from culori 4.0.2 (the version
  Home Assistant's frontend 20261125.1 bundles; `src/oklab/`, `src/lrgb/`, `src/lch/`, `src/formatter.js`,
  `src/wcag.js`), https://github.com/Evercoder/culori, to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/theme/HaPalette.kt`, with the Lab conversion and
  `labBrighten`/`labDarken` HA's `convert-color.ts` takes from **chroma.js** (BSD-3-Clause, Copyright (c) 2011-2019,
  Gregor Aisch, https://github.com/gka/chroma.js). That file's culori and chroma.js parts stay under their licenses.
- **libwebrtc's frame drawer** (`VideoFrameDrawer`'s `drawFrame`, `calculateTransformedRenderSize` and
  `drawTexture`, and `RendererCommon.convertMatrixFromAndroidGraphicsMatrix`, for drawing camera frames with nothing
  allocated per frame). BSD-3-Clause, Copyright (c) 2011, The WebRTC project authors, with WebRTC's additional IP
  rights grant (`LICENSES/LicenseRef-libwebrtc-notices.txt`). Reproduced from libwebrtc M150
  (https://webrtc.googlesource.com/src, branch-heads/7871, `sdk/android/api/org/webrtc`) in Kotlin in
  `libs/ha-webrtc/src/main/java/dev/glassworks/hawebrtc/TextureFrameDrawer.kt`, which keeps those steps under
  BSD-3-Clause and says what changed (`libs/ha-webrtc/NOTICE`).
- **weather-card** (its layout, units and icon names, for Vitro's native `custom:weather-card`). MIT, Copyright (c)
  2019 Bram Kragten. Ported from https://github.com/bramkragten/weather-card at tag `v1.5.0` in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/LegacyWeatherCard.kt`. The card's icons are
  not in the app: Vitro loads them from the address the card names, as the browser does.
- **slider-entity-row** (what it reads and sends for each kind of entity, for Vitro's native
  `custom:slider-entity-row`). MIT, Copyright (c) 2019 Thomas Lovén. Ported from
  https://github.com/thomasloven/lovelace-slider-entity-row at tag `v17.5.0` in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/SliderRowModel.kt`, which stays under MIT.
- **multiple-entity-row** (what each of its values, headers and formats says, for Vitro's native
  `custom:multiple-entity-row`). MIT, Copyright (c) 2019 Ben Tomlin. Ported from
  https://github.com/benct/lovelace-multiple-entity-row at tag `v4.13.1` in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/MultiEntityRowModel.kt`, which stays under MIT.
- **swipe-card** and the **Swiper** pagination it shows (the pager's sizing and its bullets, for Vitro's native
  `custom:swipe-card`). swipe-card: MIT (its `package.json`), Bram Kragten, https://github.com/bramkragten/swipe-card at
  tag `v5.0.0`. Swiper 6: MIT, Copyright (c) Vladimir Kharlampidi, https://github.com/nolimits4web/swiper. Ported in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/SwipeCard.kt`, which stays under MIT.
- **Fuse.js** (its index of weighted keys and field-length norms, its bitap fuzzy match, its diacritics stripping,
  its scoring and its `$and`/`$or` logical search, for the pickers of Vitro's native pages: HA's History panel's
  add-target picker). Apache-2.0 (`LICENSES/Apache-2.0.txt`), Copyright (c) 2026 Kiro Risk (http://kiro.me). Ported
  from Fuse.js 7.5.0 (https://github.com/krisk/Fuse, the version Home Assistant's frontend 20261125.1 pins), with Home
  Assistant's own search on top of it (`src/resources/fuseMultiTerm.ts`, Apache-2.0, Home Assistant contributors,
  https://github.com/home-assistant/frontend tag `20261125.1`), to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/panels/search/FuseSearch.kt`, which stays under
  Apache-2.0 and says what it leaves out (extended and token search, string lists, match indices). Fuse.js ships no
  NOTICE file. `tools/vitro-parity/fuse-oracle.mjs` runs the original on the real Fuse.js to check the port; Fuse.js is
  a development dependency of that tool, not in the APK.
- **js-yaml** (how it writes YAML: which strings it quotes, how it folds long ones, numbers, lists and maps, for an entity's
  details in More Info). MIT (`LICENSES/MIT.txt`), Copyright (C) 2011-2015 by Vitaly Puzrin. Ported from js-yaml 5.5.0
  (https://github.com/nodeca/js-yaml, the version Home Assistant's frontend 20261028.8 and 20261125.5 pin; 5.4.2 in
  20260930.5 writes the same) to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/data/HaYaml.kt`, which stays under MIT and leaves out
  what JSON can't hold (tags, anchors, flow style). js-yaml itself isn't in the app: `tools/vitro-parity/yaml-cases.mjs`
  runs the original to write the texts the port is tested against.
- **Apache ECharts** (how the charts of Vitro's native history, statistics and energy cards are laid out: their axes and
  ticks, the labels that make way for others, step and smooth lines, bars, a donut and its labels, clipping and
  sampling). Apache-2.0 (`LICENSES/Apache-2.0.txt`). Ported from https://github.com/apache/echarts tag `6.1.0`, the
  version Home Assistant's frontend 20261125.5 pins, to Kotlin in `HaChart.kt`, `TimeAxis.kt`, `TimeLabels.kt`, `HistoryCharts.kt`,
  `StatisticsChartData.kt`, `EnergyChart.kt` and `EnergyDevicesChart.kt` of
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/`, whose ported parts stay under Apache-2.0; each
  file says which sources it follows. ECharts itself isn't in the app. Its time axis' levels (`src/scale/Time.ts`) were
  copied from **d3.js**: BSD-3-Clause, Copyright 2010-2016 Mike Bostock (`LICENSES/BSD-3-Clause.txt`),
  https://github.com/d3/d3. ECharts' NOTICE file:

  > Apache ECharts
  > Copyright 2017-2026 The Apache Software Foundation
  >
  > This product includes software developed at
  > The Apache Software Foundation (https://www.apache.org/).
- **zrender** (the canvas library ECharts draws with: where thin lines meet whole pixels, how large its canvas is, which
  steps of a line are too short to draw, a slice's round corners and where a text may wrap, for the same charts). BSD-3-Clause, Copyright (c) 2017, Baidu Inc.
  (`LICENSES/BSD-3-Clause.txt`). Ported from https://github.com/ecomfe/zrender tag `6.1.0`, the version Home
  Assistant's frontend 20261125.5 pins, to Kotlin in `HaChart.kt`, `ChartPen.kt`, `EnergyDevicesChart.kt` and `ZrText.kt` of
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/`, whose ported parts stay under BSD-3-Clause.
  zrender itself isn't in the app.
- **Home Assistant's flow diagrams** (what an energy, power, water or gas flow is made of, where its nodes and links go, and how large
  its names are, for Vitro's native `energy-sankey`, `power-sankey`, `water-sankey`, `water-flow-sankey`, `gas-sankey` and
  `gas-flow-sankey` cards). Apache-2.0 (`LICENSES/Apache-2.0.txt`), Home Assistant contributors.
  Ported from https://github.com/home-assistant/frontend tag `20261125.5`
  (`src/resources/echarts/components/sankey/sankey-layout.ts`, `src/components/chart/ha-sankey-chart.ts`) to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/energy/SankeyLayout.kt`; the cards
  (`src/panels/lovelace/cards/energy/hui-energy-sankey-card.ts`, `hui-power-sankey-card.ts`, `common/sankey.ts`, and
  `cards/water-gas/hui-water-gas-sankey-card.ts`, `hui-water-gas-flow-sankey-card.ts`) in
  `EnergySankey.kt` beside it; and `src/components/chart/fit-label-font-size.ts` in `ZrText.fit` (`cards/ZrText.kt`). They
  stay under Apache-2.0, and each file says what changed. `tools/vitro-parity/energy-oracle.mjs` runs the original to check the port.
- **rrule.js** (its `RRule.toText`, a recurrence rule in words, for the event details of Vitro's calendar card).
  BSD-3-Clause, Copyright 2010, Jakub Roztocil <jakub@roztocil.name> and Lars Schöning
  (`LICENSES/BSD-3-Clause.txt`). Ported from rrule.js 2.8.1 (https://github.com/jkbrzt/rrule, the version
  Home Assistant's frontend bundles; `src/nlp/totext.ts`), with the words Home Assistant gives it
  (`src/panels/calendar/recurrence.ts`), to Kotlin in
  `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/CalendarRecurrence.kt`, which stays under
  BSD-3-Clause and says so. rrule.js itself isn't in the app.
- **Apple's ALAC decoder** (`codec/ALACDecoder.cpp`, `ag_dec.c`, `dp_dec.c`, `matrix_dec.c`,
  `ALACBitUtilities.c`). Apache-2.0, Copyright (c) 2011 Apple Inc. Ported to Kotlin for 16-bit output in
  `libs/raop/src/main/java/dev/glassworks/raop/Alac.kt`, which stays under Apache-2.0 and says what changed.
  From https://github.com/macosforge/alac (commit `c38887c5c5e64a4b31108733bd79ca9b2496d987`).
- **The AirPort Express RSA key** that AirPlay 1 senders check a receiver with, in
  `libs/raop/src/main/java/dev/glassworks/raop/RaopCrypto.kt`. It's a key, not code: extracted from Apple's
  AirPort Express and public since James Laird's ShairPort (2011). This is the copy in shairport-sync's
  `common.c` (https://github.com/mikebrady/shairport-sync, commit `7ce90d89529dd760488f20592a7cbff626672f6c`).
  No shairport-sync code is used.

### Kotlin and AndroidX

Apache-2.0. Kotlin is Copyright JetBrains s.r.o. and Kotlin Programming Language contributors
(https://github.com/JetBrains/kotlin, https://github.com/Kotlin/kotlinx.coroutines). AndroidX is
Copyright The Android Open Source Project (https://cs.android.com/androidx/platform/frameworks/support,
https://developer.android.com/jetpack/androidx). Most of them come in through GeckoView and Media3.

- `org.jetbrains.kotlin:kotlin-stdlib:2.4.20`
- `org.jetbrains.kotlin:kotlin-stdlib-jdk7:1.9.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-bom:1.9.0` (version list only, no code)
- `org.jetbrains:annotations:23.0.0` (https://github.com/JetBrains/java-annotations)
- `androidx.activity:activity:1.0.0`
- `androidx.annotation:annotation:1.11.0`
- `androidx.annotation:annotation-jvm:1.11.0`
- `androidx.annotation:annotation-experimental:1.6.0`
- `androidx.arch.core:core-common:2.2.0`
- `androidx.arch.core:core-runtime:2.2.0`
- `androidx.collection:collection:1.6.0`
- `androidx.collection:collection-jvm:1.6.0`
- `androidx.concurrent:concurrent-futures:1.2.0`
- `androidx.core:core:1.19.1`
- `androidx.core:core-viewtree:1.0.0`
- `androidx.customview:customview:1.0.0`
- `androidx.exifinterface:exifinterface:1.3.6`
- `androidx.fragment:fragment:1.1.0`
- `androidx.interpolator:interpolator:1.0.0`
- `androidx.lifecycle:lifecycle-common:2.11.0`
- `androidx.lifecycle:lifecycle-common-jvm:2.11.0`
- `androidx.lifecycle:lifecycle-livedata:2.11.0`
- `androidx.lifecycle:lifecycle-livedata-core:2.11.0`
- `androidx.lifecycle:lifecycle-livedata-core-ktx:2.11.0`
- `androidx.lifecycle:lifecycle-process:2.11.0`
- `androidx.lifecycle:lifecycle-runtime:2.11.0`
- `androidx.lifecycle:lifecycle-runtime-android:2.11.0`
- `androidx.lifecycle:lifecycle-viewmodel:2.11.0`
- `androidx.lifecycle:lifecycle-viewmodel-android:2.11.0`
- `androidx.loader:loader:1.0.0`
- `androidx.profileinstaller:profileinstaller:1.4.0`
- `androidx.savedstate:savedstate:1.0.0`
- `androidx.startup:startup-runtime:1.1.1`
- `androidx.tracing:tracing:1.2.0`
- `androidx.versionedparcelable:versionedparcelable:1.1.1`
- `androidx.viewpager:viewpager:1.0.0`

### Other open-source libraries pulled in by GeckoView or Media3

All Apache-2.0.

- **Guava** (Copyright The Guava Authors, https://github.com/google/guava):
  `com.google.guava:guava:33.3.1-android`, `com.google.guava:failureaccess:1.0.2`,
  `com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava` (an empty placeholder).
- **SnakeYAML** 2.2: `org.yaml:snakeyaml:2.2`. Copyright (c) 2008, SnakeYAML.
  https://bitbucket.org/snakeyaml/snakeyaml
- **JSpecify** 1.0.0: `org.jspecify:jspecify:1.0.0`. Copyright The JSpecify Authors.
  https://github.com/jspecify/jspecify

### Not included: Google Play services client libraries

GeckoView depends on Google's proprietary Play services client libraries (`play-services-fido`,
`-base`, `-basement`, `-tasks`) for WebAuthn/passkeys. The app's build excludes them
(`engines/engine-gecko/build.gradle.kts`), as Firefox's F-Droid builds do: the panel has no Google Play services,
so they could never run. Passkey sign-in is therefore not available in the kiosk's browser.

### Assets in the APK

- `assets/extension/` (the built-in kiosk web extension): this project, MIT.
- `assets/licenses/`: this file and `LICENSES/`, copied at build time.
- `res/font/inter.ttf`: **Inter** 4.001, the variable font (weight and optical-size axes), unmodified.
  - Licence: OFL-1.1 (SIL Open Font License 1.1)
  - Copyright: 2020 The Inter Project Authors
  - Upstream: https://github.com/rsms/inter
  - Source: google/fonts, `ofl/inter/Inter[opsz,wght].ttf` at commit
    `e1d6480102fed30739fead0faee463101f892c8f` (SHA-256
    `29160a80ff49ddcab2c97711247e08b1fab27a484a329ce8b813d820dc559031`)
  - Used by the app's own screens: voice overlay, timers, settings menu, setup and loading screens.
- `assets/manage/inter.woff2`: a subset of the same **Inter** (Latin letters, figures and signs; both axes; no hinting), made
  from `res/font/inter.ttf` by `tools/branding/subset-inter.py`. The panel's Manage page and QR-code pages load it. OFL-1.1,
  the same copyright, which stays in the file.
- `assets/setup/`: the setup page the panel serves at `/setup` (#34), a build of Kiln's setup steps
  (`kiln/apps/kiln/lan/`). This project's code is MIT. It bundles:
  - **React** and **React DOM** 19.3.0, **scheduler** 0.28.0: MIT, "Copyright (c) Meta Platforms, Inc.
    and affiliates." https://github.com/facebook/react. Their `@license` headers stay in `setup.js`.
  - **Radix Primitives** `@radix-ui/react-radio-group` 1.5.1 and `@radix-ui/react-collapsible` 1.2.1,
    with the `@radix-ui/*` packages they use (a subset of those listed under Kiln in section 4): MIT,
    "Copyright (c) 2022 WorkOS". https://github.com/radix-ui/primitives
  - The licence text: `LICENSES/MIT.txt`.
- `assets/vitro-mdi.tsv.gz` (in APKs that carry the Vitro engine, `engines/engine-vitro`): **Material Design
  Icons**, `@mdi/svg` 7.4.47, all 7,447 icons. Only the `d` path data of each SVG, unmodified, stored as a
  gzipped `name<TAB>pathData` table that `tools/vitro/update_mdi_icons.py` regenerates from the npm tarball.
  - Licence: Apache-2.0 (`LICENSES/Apache-2.0.txt`)
  - Copyright: Pictogrammers (Austin Andrews and contributors)
  - Upstream: https://pictogrammers.com/library/mdi/
  - Source: https://github.com/Templarian/MaterialDesign-SVG (npm `@mdi/svg` 7.4.47)
  - Used by Vitro to draw the same icons Home Assistant shows.
- `dev/glassworks/engine/vitro/meteocons.txt` (a Java resource, in APKs that carry the Vitro engine): **Meteocons**,
  `@meteocons/svg-static` 3.0.0-next.10 (the version clock-weather-card 3.1.0 bundles), the 22 weather icons
  clock-weather-card shows in each of its four styles (`fill`, `flat`, `line`, `monochrome`), 88 SVG files in one file
  (each after a `#meteocon <style>/<name>` line). Modified: the ids nothing references are dropped and the
  coordinates rounded to 2 decimals (a 128-unit canvas), to keep the APK small. The animations of the same icons in
  `@meteocons/svg` 3.0.0-next.10 (`animate` and `animateTransform` elements) are added to them, without the attributes
  every one shares.
  - Licence: MIT (`LICENSES/MIT.txt`)
  - Copyright: (c) 2020-present Bas Milius
  - Upstream: https://github.com/basmilius/meteocons (npm `@meteocons/svg-static`, `@meteocons/svg`)
  - Used by Vitro to draw clock-weather-card's icons as the card does.
- `dev/glassworks/engine/vitro/locale/*.json` (Java resources, in APKs that carry the Vitro engine): Vitro's
  **locale tables**, the number marks, plural rules, relative-time patterns, narrow unit amounts and lists, month,
  weekday and day-period names and week data it formats numbers, dates, times and durations with. They are **Unicode CLDR** data, captured by
  `tools/vitro-parity/locale-data.mjs` from the `Intl` of Firefox 159.0, the major version of our GeckoView pin, as
  `languages.json` records.
  - Licence: Unicode-3.0 (`LICENSES/Unicode-3.0.txt`)
  - Copyright: © 1991-2025 Unicode, Inc.
  - Upstream: https://cldr.unicode.org
  - Source: https://github.com/unicode-org/cldr (through ICU, https://github.com/unicode-org/icu)
- `dev/glassworks/engine/vitro/calendar/fullcalendar-locales.json` (a Java resource, in APKs that carry the Vitro
  engine) and `engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards/CalendarWeekPacking.kt`:
  **FullCalendar**'s locale strings for "All-day" (`allDayText`), "No events to display"
  (`noEventsText`), and overflow links (`moreLinkText`, including function-valued `pre + count + post` formatters
  recorded as `{n}` templates), plus its day-grid pixel-limited week-row event packing and slicing algorithm, from
  FullCalendar 7.1.5 as Home Assistant frontend 20261125.5 bundles it (locales recorded by
  `tools/vitro-parity/fullcalendar-locales.mjs`). Vitro's calendar card shows those words in the profile's
  language and packs wide month rows as Home Assistant's does.
  - Licence: MIT (`LICENSES/MIT.txt`)
  - Copyright: Copyright (c) 2026 Adam Shaw
  - Upstream: https://fullcalendar.io
  - Source: https://github.com/fullcalendar/fullcalendar (npm `fullcalendar` 7.1.5)
- `dev/glassworks/engine/vitro/theme/ha-root-vars.json` (a Java resource, in APKs that carry the Vitro engine): the
  **Home Assistant frontend**'s default CSS variables, the names and values its page defines on `:root` with its
  default theme in light and dark mode, as Home Assistant frontend 20261125.1 (HA 2026.12) declares them, recorded by
  `tools/vitro-parity/ha-root-vars.mjs`. Vitro's islands start their page from them, as a card in Home Assistant's
  page inherits them.
  - Licence: Apache-2.0 (`LICENSES/Apache-2.0.txt`)
  - Copyright: Home Assistant contributors
  - Upstream: https://github.com/home-assistant/frontend (tag `20261125.1`)
- `dev/glassworks/engine/vitro/theme/ha-element-vars.json` (a Java resource in APKs with Vitro) records the
  **Home Assistant frontend** CSS variables that a theme sets on a view or card in light and dark mode.
  `tools/vitro-parity/ha-element-vars.mjs` records the declarations for each supported frontend.
  - Licence: Apache-2.0 (`LICENSES/Apache-2.0.txt`)
  - Copyright: Home Assistant contributors
  - Upstream: https://github.com/home-assistant/frontend (tags `20260930.5`, `20261028.8`, `20261125.5`)
- `dev/glassworks/engine/vitro/ui/HaBrandIcons.kt` (in APKs that carry the Vitro engine): the **Home Assistant
  frontend**'s five icon paths that its `ha-icon` draws in place of Material Design Icons' (`home-assistant`,
  `music-assistant`, `esphome`, `matter`, `mqtt`), the path data of `src/resources/*-logo-svg.ts` at frontend
  20261125.1 (HA 2026.12), unmodified. Those paths stay under Apache-2.0.
  - Licence: Apache-2.0 (`LICENSES/Apache-2.0.txt`)
  - Copyright: Home Assistant contributors
  - Upstream: https://github.com/home-assistant/frontend (tag `20261125.1`)
- `dev.glassworks.platform.HttpsTrust` (in the code, as text): **ISRG Root X1**, Let's Encrypt's root CA
  certificate, unmodified, from https://letsencrypt.org/certs/isrgrootx1.pem (SHA-256
  `96bcec06264976f37460779acf28c5a7cfe8a3c0aae11a8ffcee05c0bddf08c6`, the same file as AOSP's
  `system/ca-certificates/files/6187b673.0`). A public certificate published for anyone to trust; its
  publisher attaches no licence terms, and every OS and browser CA store ships it. The app trusts it next to
  the system store on Android 6 and 7.0 only, which lack it (#456,
  [android-ca-roots.md](docs/research/android-ca-roots.md)).
- No machine-learning models are bundled by the app. The wake word models are downloaded by the
  panel at runtime (section 5). GeckoView's `omni.ja` has its own assets, such as the Liberation fonts
  used by its PDF viewer (SIL OFL 1.1). Those are listed in `about:license`.
- Release APKs also carry the radio bundle in `assets/radio-bundle/` (section 2).

### Not in the APK

- Vitro’s reference capture downloads **Noto Sans Thai** 1.04 Regular and Bold from
  [Android 10](https://android.googlesource.com/platform/external/noto-fonts/+/refs/tags/android-10.0.0_r47/other/).
  Copyright 2011 Google Inc. All Rights Reserved. SIL Open Font License 1.1 (`LICENSES/OFL-1.1.txt`).
  The capture uses both files unmodified.

- JUnit 4.13.2 (EPL-1.0) and org.json 20250517 (Public Domain) are used by the unit tests. `libs/shard-studio` (#941) depends
  on JUnit too, which Robolectric's runner needs, and gets it from Maven Central in the shard author's own build. No app and
  no shard contains either.
- **The Kotlin compiler** (`org.jetbrains.kotlin:kotlin-compiler-embeddable`, Apache-2.0, Copyright JetBrains s.r.o. and
  Kotlin Programming Language contributors): `shardStudio` (#941) runs the version the author's build uses, from Maven Central,
  to reload a shard. Nothing we publish contains it.
- Bouncy Castle `bcpkix-jdk18on` 1.80 (Bouncy Castle Licence, MIT-style) makes made-up certificates in
  `HttpsTrustTest` and `NoHomeTest`, unit tests only. `pane-api/src/test/resources/dev/glassworks/platform/githubusercontent-chain-2026-11-16.pem`
  is the public certificate chain `raw.githubusercontent.com` served on 2026-11-16, a test fixture.
- `panes/assist/src/test/resources/mww_clip.wav` (a unit test fixture, not in the APK): speech
  synthesised with Piper's `en_US-kristin-medium` voice (https://huggingface.co/rhasspy/piper-voices,
  MIT; trained from scratch on public-domain LibriVox recordings) by `tools/voice/mww_reference.py`.
  No recording of a person.
- `engines/engine-vitro/src/test/ha-frontend/hass-types.ts` (Vitro's island contract test, not in the APK): the
  `HomeAssistant` interfaces of home-assistant/frontend's `src/types.ts` (commit
  `421f8b19861cacc162da79a0459f522db2c1ec30`) and the public members of home-assistant-js-websocket's `Connection`
  (commit `afcb55a4f76fa9855de52ea8fdb9717c314da267`), trimmed. Apache-2.0 (`LICENSES/Apache-2.0.txt`), Copyright
  Home Assistant contributors and Paulus Schoutsen and contributors.
- `engines/engine-vitro/src/test/parity/fixtures/fonts/` (Vitro's web-font tests and parity cases, not in the APK):
  three fonts from google/fonts at commit `83c62e30d87daa70216dab6b984d00d20d96d585`, subset to Latin with
  fontTools `pyftsubset` and saved as TTF, WOFF and WOFF2. None has a Reserved Font Name. Licence: OFL-1.1
  (`LICENSES/OFL-1.1.txt`; each font's own `OFL.txt` sits next to it).
  - **Bitter** (`ofl/bitter/Bitter[wght].ttf`, SHA-256 `ef2b9a711fb02f1e5823b34da1b7450e0fc76793b7d733a8b41006e24916d4a7`):
    Copyright 2011 The Bitter Project Authors.
  - **Pacifico** (`ofl/pacifico/Pacifico-Regular.ttf`, SHA-256 `5b6c0d5334a7bf77dea52b975c5a0c408878c0f7115ed5b6fb151f634b7bf701`):
    Copyright 2018 The Pacifico Project Authors.
  - **Comic Neue** (`ofl/comicneue/ComicNeue-Regular.ttf` and `-Bold.ttf`, SHA-256
    `a0ee5a37c8b27c4db0700137d928598b1e23b0089e1546a8961909176b779360` and
    `3e7e5fccfd7e0788f317b43312151c1bd5cf058c9697a8d83eac3939050bd61e`): Copyright 2014 The Comic Neue Project Authors.
- **D8** (`com.android.tools:r8` 9.3.28, BSD-3-Clause, Copyright (c) 2016, the R8 project authors;
  https://r8.googlesource.com/r8): the shard Gradle plugin (`libs/shard-gradle-plugin`, #940) runs it at build time to
  make a shard's `classes.dex`, from Google's Maven repository in the shard author's own build. Neither the plugin nor a
  shard contains it.
- **Inter** (the font in [Assets in the APK](#assets-in-the-apk)), OFL-1.1: `libs/shard-studio` (#941) carries it with its
  licence, so a shard's text on the simulated panel looks as it does on a real one. No app and no shard contains it.
- **Robolectric** 4.17, MIT, https://github.com/robolectric/robolectric: `libs/shard-studio` runs on it, in the shard
  author's own build. It isn't in a shard or an app.
- `libs/shard-format/src/test/resources/dev/glassworks/shard/format/slh-dsa-sha2-128s-acvp.json` (a unit test
  fixture): one FIPS 205 SLH-DSA test case from NIST's ACVP-Server repository
  (https://github.com/usnistgov/ACVP-Server), a U.S. government work not subject to copyright.

---

## 2. Radio bundle (inside release APKs)

`assets/radio-bundle/`, made and signed by `frames/aqara-s1-plus/tools/radio/make-bundle.py` in the release workflow. The
panel installs it into its root side. Contents:

### `s1kiosk_radio.sh`

The radio helper, this project, MIT ([`frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh`](frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh)).

### `otbr-agent`, `ot-ctl`

OpenThread Border Router, the same binaries as the installer's (section 3). They are statically
linked, so they contain the following:

| Part | Version | Licence | Copyright | Source |
|---|---|---|---|---|
| ot-br-posix | `v2026.11.0` (`76fb21d666a41050b43f8eaabc30e71d9d75d9fd`) | BSD-3-Clause | (c) 2017, The OpenThread Authors | https://github.com/openthread/ot-br-posix |
| OpenThread | `ecd308b4a00f76d643b352f8f5c4ffc287bb33a2` | BSD-3-Clause | (c) 2016, The OpenThread Authors | https://github.com/openthread/openthread |
| Mbed TLS | `v3.6.5` (`e185d7fd85499c8ce5ca2a54f5cf8fe7dbe3f8df`) | Apache-2.0 (dual-licensed with GPL-2.0-or-later; used under Apache-2.0) | The Mbed TLS Contributors | https://github.com/Mbed-TLS/mbedtls |
| cJSON | `cf97c6f066d81fdbba4ef722cfd327bbbba2365c` | MIT | (c) 2009-2017 Dave Gamble and cJSON contributors | https://github.com/DaveGamble/cJSON |
| cpp-httplib | `03cf43ebaa55f27a2778bed870ea3549f7e84e2c` | MIT | (c) 2017 yhirose | https://github.com/yhirose/cpp-httplib |
| Silicon Labs CPC vendor interface (`cpc_interface.cpp`) | Simplicity SDK `v2025.6.3` (`b41bec3ff2485199c1a5a9995b3e649e118c1b8d`) | Zlib | Copyright 2024 Silicon Laboratories Inc. | https://github.com/SiliconLabs/simplicity_sdk |
| Silicon Labs libcpc (`otbr-agent` only) | cpc-daemon `v4.3.3` (`684595db6be6534f856cfc7455551e71567298ee`) | LicenseRef-Silabs-MSLA (source-code sections) | Copyright 2018 Silicon Laboratories Inc. | https://github.com/SiliconLabs/cpc-daemon |
| GNU C Library (static) | 2.35, Ubuntu 22.04 `libc6-dev-armhf-cross` 2.35-0ubuntu1cross3 | LGPL-2.1-or-later | Free Software Foundation, Inc. and others | section 6 |
| GCC runtime, libstdc++ (static) | GCC 11.4.0, Ubuntu `11.4.0-1ubuntu1~22.04.3` | GPL-3.0-or-later WITH GCC-exception-3.1 | Free Software Foundation, Inc. | section 6 |

The build and all its pins are in [`frames/aqara-s1-plus/tools/radio/build-otbr.sh`](frames/aqara-s1-plus/tools/radio/build-otbr.sh) (`PROFILE=br`).
The libcpc in `otbr-agent` has one build-time change: it reads the socket directory from
`$CPC_SOCKET_DIR`.

### `sisdk/` (runtime for the Silicon Labs Zigbee stack)

Built by [`frames/aqara-s1-plus/tools/radio/build-sisdk-runtime.sh`](frames/aqara-s1-plus/tools/radio/build-sisdk-runtime.sh). It must match the
committed [`frames/aqara-s1-plus/tools/radio/sisdk-runtime.sha256`](frames/aqara-s1-plus/tools/radio/sisdk-runtime.sha256). It has its own
`NOTICE.txt` and `licenses/`, which go into the bundle with it.

- `sisdk/zigbeed.sh`: this project, MIT.
- `sisdk/lib/libcpc.so.3`: Silicon Labs cpc-daemon `v4.3.3` (`684595db6be6534f856cfc7455551e71567298ee`),
  compiled unmodified. LicenseRef-Silabs-MSLA (source-code sections), Copyright 2018 Silicon
  Laboratories Inc., https://github.com/SiliconLabs/cpc-daemon. It is provided only for use with the
  Silicon Labs radio inside the panel, as part of this bundle. See `sisdk/NOTICE.txt` and
  https://www.silabs.com/about-us/legal/master-software-license-agreement.
- `sisdk/lib/ld-linux-armhf.so.3`, `libc.so.6`, `libm.so.6`: GNU C Library 2.35, unmodified, from Ubuntu
  22.04 `libc6-armhf-cross`. LGPL-2.1-or-later. Source: section 6.
- `sisdk/lib/libstdc++.so.6`, `libgcc_s.so.1`: GCC 12 runtime, unmodified, from Ubuntu 22.04
  `libstdc++6-armhf-cross` / `libgcc-s1-armhf-cross`. GPL-3.0-or-later WITH GCC-exception-3.1.
  Source: section 6.
- **Not included:** Silicon Labs' `zigbeed` (section 5).

The bundle carries no radio firmware.

---

## 3. Web installer downloads

The files Kiln (https://kiln.glassworks.dev) serves and writes to the panel. Pinned by SHA-256 in
[`kiln/assets.lock.json`](kiln/assets.lock.json) and in `kiln/scripts/stage-assets.mjs`.

### U-Boot SPL and U-Boot (`u-boot-sunxi-with-spl.bin`, `u-boot.bin`)

- Licence: GPL-2.0-or-later. Copyright Wolfgang Denk and the U-Boot contributors.
- Version: U-Boot `2027.01-rc1`, built 2026-11-10 04:34 UTC.
- Release files: GitHub release `installer-files-2`. sha256 `b2e6820a…1ffa` (`u-boot-sunxi-with-spl.bin`)
  and `ea0050fd…b98e` (`u-boot.bin`).
- Corresponding source: upstream U-Boot `main` at commit `934995f642a21ca7f35fa9aed5f061394fcba243`
  (https://github.com/u-boot/u-boot/commit/934995f642a21ca7f35fa9aed5f061394fcba243). Add this
  repository's [`tools/fel/uboot/`](https://github.com/GlassworksHQ/glassworks/tree/8b2bf488fed3c7ba8343a32c67c9651066479128/tools/fel/uboot) at commit `8b2bf488fed3c7ba8343a32c67c9651066479128`
  (now [`frames/aqara-s1-plus/tools/fel/uboot/`](frames/aqara-s1-plus/tools/fel/uboot)):
  - `patches/0001-sunxi-a133-ddr4-match-boot0-controller-setup.patch`
  - `patches/0002-fastboot-add-upload-command.patch`
  - `aqara-s1-plus_defconfig`
  - `sun50i-a133-aqara-s1-plus.dts`

  Build with [`frames/aqara-s1-plus/tools/fel/build-uboot.sh`](frames/aqara-s1-plus/tools/fel/build-uboot.sh) (arm64 `ubuntu:22.04`, gcc
  `11.4.0-1ubuntu1~22.04.3`). A rebuild is not byte-identical, because U-Boot embeds the build time.
- `u-boot-sunxi-with-spl.bin` also contains a TF-A BL31 (below). The installer starts U-Boot without
  it.

### Trusted Firmware-A BL31 (inside `u-boot-sunxi-with-spl.bin`)

- Licence: BSD-3-Clause. Copyright (c) Arm Limited and Contributors. https://www.trustedfirmware.org/projects/tf-a/
- Version: `v2.15.0` debug build for `sun50i_a133`, from upstream commit
  `a413e1d7d38ed42dcdffc690d52a0cceb142a0e7` (https://github.com/ARM-software/arm-trusted-firmware),
  with local debugging changes, kept as a patch in [`frames/aqara-s1-plus/tools/fel/tfa/`](frames/aqara-s1-plus/tools/fel/tfa/). The installer never
  runs it.

### `otbr-agent`, `ot-ctl`

The OpenThread Border Router build described in section 2. Release `installer-files-2`.

### `s1kiosk_verify`

The bundle signature checker in the S1's boot image. It is the hybrid build below (release
`blobs/verify/v2.0.0`, `glassworks_verify-pq-armhf`, sha256 `3f94b6aa…3ce1`). Earlier images carry the Ed25519-only
build from release `installer-files-3` (sha256 `6aa0dd83…9f80`), which has the same notices minus slhdsa-c.

- `frames/aqara-s1-plus/tools/root/verify/s1kiosk_verify.c`: this project, MIT.
- **Monocypher 4.0.3**: BSD-2-Clause (dual-licensed with CC0-1.0; used under BSD-2-Clause).
  Copyright (c) 2017-2023, Loup Vaillant; Copyright (c) 2017-2019, Michael Savage; Copyright (c)
  2017-2023, Fabio Scotoni. https://monocypher.org (`monocypher-4.0.3.tar.gz`, sha256
  `8cc9bc341a66249016db9bd70e9142d8d0aef9945973744b1ac05dbc55d8ee66`).
- **musl libc** (static), Alpine 3.20: MIT. Copyright © 2005-2020 Rich Felker, et al.
  https://musl.libc.org
- Reproducible build: [`frames/aqara-s1-plus/tools/root/build-verify.sh`](frames/aqara-s1-plus/tools/root/build-verify.sh).

### `glassworks_verify` hybrid build

The Ed25519 + SLH-DSA checker that `frame-agent/verify/build.sh --pq` builds, published as release
`blobs/verify/v2.0.0` (`glassworks_verify-pq-armhf`, `glassworks_verify-pq-aarch64`).

- Everything listed for `s1kiosk_verify` above.
- **slhdsa-c** (FIPS 205 SLH-DSA): Apache-2.0 OR ISC OR MIT, used under MIT. Copyright (c) The
  slhdsa-c project authors. https://github.com/pq-code-package/slhdsa-c, commit
  `dbfe42e6b0268ba31d568166550ee5bffa3be67d` (archive sha256
  `94c4c971c3669ff931e14421c9841d1b6f753e77d492741ba94b1f59085d2115`).

### `glassworks_serial_bridge` (NSPanel Pro 120)

The serial-to-TCP bridge for the NSPanel Pro 120's Zigbee coordinator mode, built by
[`frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh`](frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh)
and shipped in its signed frame bundle (`bin/glassworks_serial_bridge`).

### Rockchip `rkbin` PX30 MaskROM RAM helpers (`px30_ddr_333MHz_v2.12.bin`, `px30_usbplug_v1.42.bin`)

- Licence: Rockchip Electronics binary licence (`LicenseRef-Rockchip-rkbin`, Copyright © 2017-2023,
  Rockchip Electronics Co., Ltd.; permits use, copying, and unmodified distribution).
- Source: https://github.com/rockchip-linux/rkbin at commit
  `3e288fe814e059dd06833495f845cab04ac20a5c`:
  - `bin/rk33/px30_ddr_333MHz_v2.12.bin` (sha256 `285a87e7…cb7e`)
  - `bin/rk33/px30_usbplug_v1.42.bin` (sha256 `3886c155…b362`)
- Pinned by SHA-256 in [`kiln/assets.lock.json`](kiln/assets.lock.json) for the Dahua VTH5341G-W
  MaskROM RAM handoff into stock U-Boot Loader; neither binary is vendored in this repository or
  written to device flash.

- `frames/sonoff-nspanel-pro-120/tools/serial-bridge/glassworks_serial_bridge.c`: this project, MIT.
- **musl libc** (static), Alpine 3.20: MIT. Copyright © 2005-2020 Rich Felker, et al.
  https://musl.libc.org

### NSPanel Pro 120 radio hosts and application images

The [radio build](frames/sonoff-nspanel-pro-120/tools/radio/build.sh) produces the following for the signed frame bundle and Kiln’s boot image.

- `radio-tool` is this project's MIT code. Like `otbr-agent` and `ot-ctl`, it uses static musl (MIT, Rich Felker and contributors). The arm64 hosts use LLVM 20.1.8 compiler-rt, and the C++ hosts use libc++, libc++abi and libunwind (LLVM contributors, [Apache-2.0](LICENSES/Apache-2.0.txt) with the [LLVM exception](LICENSES/LLVM-exception.txt)).
- The [OpenThread build](frames/sonoff-nspanel-pro-120/tools/radio/build-otbr.sh) uses the same ot-br-posix, OpenThread, Mbed TLS, cJSON and cpp-httplib revisions and notices as the S1 table above ([BSD-3-Clause](LICENSES/BSD-3-Clause.txt), Apache-2.0 and [MIT](LICENSES/MIT.txt)). No CPC components are linked.
- `rcp.gbl` and `router.gbl` are application builds for Silicon Labs EFR32MG21. [Nabu Casa silabs-firmware-builder](https://github.com/NabuCasa/silabs-firmware-builder/tree/dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7) is Apache-2.0. The projects use Silicon Labs Simplicity SDK 2026.6.1, including OpenThread (BSD-3-Clause), Silicon Labs platform code ([Zlib](LICENSES/Zlib.txt)), RAIL and EmberZNet ([Silicon Labs MSLA notice](LICENSES/LicenseRef-Silabs-MSLA.txt)). See the [firmware notices](LICENSES/NSPanel-radio.txt). No SONOFF application or bootloader is included.

### NSPanel Pro (Gen 2) radio application images

The [Gen 2 radio build](frames/sonoff-nspanel-pro-gen2/tools/radio/build.sh) produces `ncp.gbl`, `rcp.gbl`, and `router.gbl` for the on-board Silicon Labs EFR32MG24A420F1536IM48 radio (reusing the arm64 `radio-tool`, `otbr-agent`, and `ot-ctl` host binaries above).

- `rcp.gbl` and `router.gbl` are built with [Nabu Casa silabs-firmware-builder](https://github.com/NabuCasa/silabs-firmware-builder/tree/dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7) (Apache-2.0) and Silicon Labs Simplicity SDK 2026.6.1, including OpenThread (BSD-3-Clause), Silicon Labs platform code ([Zlib](LICENSES/Zlib.txt)), RAIL, and EmberZNet ([Silicon Labs MSLA notice](LICENSES/LicenseRef-Silabs-MSLA.txt)).
- `ncp.gbl` (EmberZNet 8.0.2.0 / EZSP v14 Zigbee NCP rollback and coordinator image) is built with Silicon Labs Simplicity SDK 2024.6.2 (Zlib platform code, RAIL, and EmberZNet under [Silicon Labs MSLA notice](LICENSES/LicenseRef-Silabs-MSLA.txt)). See the [firmware notices](LICENSES/NSPanel-radio.txt). No SONOFF application or bootloader is included.

### Magisk v31.1

- Licence: GPL-3.0-only. Copyright John Wu (topjohnwu) and contributors.
- The official release APK, unmodified (sha256 `89cefac0…c6e7`), served by the installer. The
  installer also writes four libraries from it into the panel's boot image: `libmagiskinit.so`,
  `libmagisk.so`, `libinit-ld.so` and `libbusybox.so` (BusyBox 1.36.1, GPL-2.0-only, Magisk's build of
  https://github.com/topjohnwu/ndk-busybox, branch `android-ndk-1.36.1`). At boot the panel copies BusyBox to
  `/data/adb/magisk`, where Magisk needs it.
- Corresponding source: tag `v31.1` of https://github.com/topjohnwu/Magisk
  (https://github.com/topjohnwu/Magisk/releases/tag/v31.1).

### Simple Keyboard

- `rkr.simplekeyboard.inputmethod`, F-Droid build 149, unmodified. Apache-2.0. Copyright the Simple
  Keyboard authors. https://github.com/rkkr/simple-keyboard

### Lemon Glass Panes system images (lululemon Studio Mirror)

- By git-nimrod, https://github.com/git-nimrod/glass-panes. The project's own code is MIT. The Android and
  kernel sources in the images keep their own licences, and the vendor binaries in them (Qualcomm,
  Quectel) belong to their owners; the image's release grants no licence for those.
- Kiln fetches the release files from Lemon Glass Panes' own GitHub release through Refract
  ([`kiln/workers/refract`](kiln/workers/refract)), our pass-through proxy at `refract.glassworks.dev`. Refract
  streams the files with CORS headers, stores nothing, serves only the files in its allowlist (pinned by
  size and SHA-256 in [`kiln/workers/refract/allowlist.json`](kiln/workers/refract/allowlist.json)) and
  credits Lemon Glass Panes on every answer. Kiln checks each file's SHA-256 and changes its copy in the browser
  before writing it to the Mirror. Why, and the terms we read:
  [community-image-terms.md](frames/lululemon-mirror/research/community-image-terms.md).

### The Mirror's backup kernel module (`selinux_permissive.ko`, `tools/mirror` only)

- Licence: GPL-2.0-only. Glassworks' own build, published with its Corresponding Source in the separate
  [GlassworksHQ/glassworks-device-bins](https://github.com/GlassworksHQ/glassworks-device-bins) repository
  (`frames/lululemon-mirror/selinux-permissive`, release `lululemon-mirror-selinux-permissive-v1`).
- Kiln's web installer doesn't use it. Only the optional `--backup` step of the Mirror's command-line tool
  ([`tools/mirror`](tools/mirror)) does: the tool fetches it through Refract, checks its size and SHA-256
  against [`tools/mirror/device-bins.json`](tools/mirror/device-bins.json) (held to Refract's allowlist by
  `tools/check-device-bins.py`), and embeds it in a one-boot patch on the Mirror. It isn't in this
  repository or in any APK. `--backup-module` takes a module you built yourself instead.

### This project's files

All MIT, from this repository:
- The frame loader, the root helpers and their init file: `frames/aqara-s1-plus/tools/root/glassworks_*.sh`,
  `frames/aqara-s1-plus/tools/root/glassworks.rc`, `frames/aqara-s1-plus/tools/radio/glassworks_agent.sh`, and for one
  release the old radio bundle's `frames/aqara-s1-plus/tools/radio/s1kiosk_radio.sh` and
  `frames/aqara-s1-plus/tools/root/s1kiosk_bundle.sh`.
- `frames/aqara-s1-plus/tools/root/glassworks_bundle.pub`.
- The boot branding in `branding/glass-tile/` (`bootanimation.zip`, `bootlogo.bmp`). It shows text set
  in Inter (SIL OFL 1.1, fetched at build time). These downloads carry only images made with the font;
  the font itself ships in the S1 app's APK (section 1, "Assets in the APK").
- The S1 app's APK (sections 1 and 2), except the Glassworks core inside it, which is MPL-2.0
  ([its README](pane-api/src/main/java/dev/glassworks/README.md#licence)).
- The Mirror's settings and framework overlays, `frames/lululemon-mirror/overlay/GlassworksSettings.apk`
  and `GlassworksFramework.apk` (resource values only, built by its `build.sh`). Each is signed with AOSP's public test key
  (`build/target/product/security/testkey`, android-6.0.1_r81, Apache-2.0, Copyright The Android Open
  Source Project), so each signature block carries that public certificate. The private key is
  downloaded at build time and never committed.

---

## 4. The web installer page itself

The page's JavaScript and WebAssembly ([`kiln/`](kiln)):

- **Tango / ya-webadb**: MIT, Copyright (c) 2020-2025 Simon Chan. https://github.com/yume-chan/ya-webadb.
  `@yume-chan/adb` 2.6.4, `@yume-chan/adb-daemon-webusb` 2.3.2, `@yume-chan/stream-extra` 2.6.1, and
  their `@yume-chan/*` dependencies.
- **fastboot.js**: MIT, "Copyright (c) 2021 Danny Lin <danny@kdrag0n.dev>".
  https://github.com/kdrag0n/fastboot.js, commit `5b613332aa9d66cca5bebb49f147cd084a76c464`.
  [`kiln/packages/fastboot`](kiln/packages/fastboot) is a fork of its `fastboot.ts`, `sparse.ts` and
  `common.ts`, changed by this project. Its licence is in `kiln/packages/fastboot/LICENSE`, and what we
  changed is in that package's README.
- **`bootpatch.wasm`**: this project's `kiln/packages/bootpatch/src/wasm` (MIT), statically linked with these
  crates:
  - flate2 1.1.10 (MIT OR Apache-2.0)
  - zlib-rs 0.6.8 (Zlib)
  - lzma-rust2 0.21.0 (Apache-2.0)
  - sha2 0.11.1, digest 0.11.3, block-buffer 0.12.1, crypto-common 0.2.2, const-oid 0.10.2,
    hybrid-array 0.4.15, typenum 1.20.1 and cfg-if 1.0.5 (MIT OR Apache-2.0)
  - the Rust standard library (MIT OR Apache-2.0)

  The list is in `kiln/packages/bootpatch/src/wasm/THIRD_PARTY.txt`.
- **Kiln's boot patcher** ([`kiln/packages/bootpatch`](kiln/packages/bootpatch)): MIT, this project's
  own code. It was rewritten in a clean room in 2026 from
  [docs/research/kiln-cleanroom/bootpatch-spec.md](docs/research/kiln-cleanroom/bootpatch-spec.md)
  ([#355](https://github.com/GlassworksHQ/glassworks/issues/355)) and holds no Magisk code. It writes
  Magisk's own binaries into the boot image. They come from the official Magisk v31.1 APK, fetched
  from Magisk's release and pinned by SHA-256 in `kiln/assets.lock.json` (section 3).
- **The fel-to-spl thunk from sunxi-tools** (https://github.com/linux-sunxi/sunxi-tools, commit
  `34dfa20f8284273085666436e4cac09af19646c8`, `thunks/fel-to-spl-thunk.S`): 69 ARM words in
  [`kiln/packages/fel/src/thunk.ts`](kiln/packages/fel/src/thunk.ts), with its licence. MIT,
  "Copyright © 2015 Siarhei Siamashka". This file alone was always MIT, unlike the rest of sunxi-tools.
  The FEL client in `kiln/packages/fel` was rewritten clean-room from
  [docs/research/kiln-cleanroom/fel-spec.md](docs/research/kiln-cleanroom/fel-spec.md) (#355).
  `src/a133.ts` is kept: it holds chip facts (addresses and ids), not code. They were first taken
  from sunxi-tools' `soc_info.c`, and the spec lists their public sources.

### Kiln, the Next.js installer

[`kiln/apps/kiln`](kiln/apps/kiln) serves the same installer code (above) through Next.js, at
https://kiln.glassworks.dev (the old address, s1.edm.sh, redirects there). Checked against its lockfile, each package's own licence file and a production
build on 2026-11-12. The copyright lines are copied from those files. Where a package has no licence
file, its `package.json` licence and author are given. What it adds:

- **Next.js** 16.4.6 (`next`): MIT, "Copyright (c) 2025 Vercel, Inc." https://github.com/vercel/next.js
  (tag `v16.4.6`). Next ships third-party code it has compiled in under `next/dist/compiled/`, each
  with its licence file there. That includes the copies of React and React DOM it serves App Router
  pages with.
- **React** and **React DOM** 19.3.0, **scheduler** 0.28.0: MIT, "Copyright (c) Meta Platforms, Inc. and
  affiliates." https://github.com/facebook/react
- **styled-jsx** 5.1.6: MIT, "Copyright (c) 2016-present Vercel, Inc." **client-only** 0.0.1: MIT (no
  licence file in the package). Both are part of Next's server runtime.
- **@swc/helpers** 0.5.23: Apache-2.0 (the licence file has no copyright line; `package.json` names
  강동윤 as author). https://github.com/swc-project/swc
- **Radix Primitives**: MIT, "Copyright (c) 2022 WorkOS" (the same line in each package).
  https://github.com/radix-ui/primitives. `@radix-ui/react-dialog` 1.3.1, `@radix-ui/react-radio-group`
  1.5.1, `@radix-ui/react-collapsible` 1.2.1, and the `@radix-ui/*` packages they use: `primitive`
  1.2.0, `react-collection` 1.2.0, `react-compose-refs` 1.1.5, `react-context` 1.3.0, `react-direction`
  1.2.0, `react-dismissable-layer` 1.2.1, `react-focus-guards` 1.2.0, `react-focus-scope` 1.3.1,
  `react-id` 1.1.4, `react-portal` 1.2.0, `react-presence` 1.1.11, `react-primitive` 2.2.0,
  `react-roving-focus` 1.2.1, `react-slot` 1.5.0, `react-use-callback-ref` 1.1.5,
  `react-use-controllable-state` 1.3.0, `react-use-effect-event` 0.0.5, `react-use-is-hydrated` 0.1.3,
  `react-use-layout-effect` 1.1.4, `react-use-size` 1.1.5.
- What Radix's dialog uses, all MIT (https://github.com/theKashey):
  - "Copyright (c) 2017 Anton Korzunov": **react-remove-scroll** 2.7.2, **react-style-singleton**
    2.2.3, **use-callback-ref** 1.3.3, **use-sidecar** 1.1.3, **aria-hidden** 1.2.6.
  - "Copyright (c) 2020 Anton Korzunov": **get-nonce** 1.0.1.
  - **react-remove-scroll-bar** 2.3.8: no licence file in the package; `package.json` names Anton
    Korzunov as author.
  - **detect-node-es** 1.1.0: "Copyright (c) 2017 Ilya Kantor".
  - **tslib** 2.9.1: 0BSD, "Copyright (c) Microsoft Corporation."
- **Inter** and **JetBrains Mono** (the font files, served by `next/font`): OFL-1.1. "Copyright (c) 2016
  The Inter Project Authors (https://github.com/rsms/inter)"; "Copyright 2020 The JetBrains Mono Project
  Authors (https://github.com/JetBrains/JetBrainsMono)". Fetched from Google Fonts at build time.
- The Glassworks tokens, mark, and Kiln's favicon and app icon (`kiln/packages/brand`) are Glassworks' own, from
  the site's brand source in [`site/`](site) (until 2026-11-15 its own repo, GlassworksHQ/glassworks.dev).
- **The device renders** (`frames/<id>/design/render.webp`, on the frame cards): screenshots of the
  **Home Assistant frontend** 20261028.5 (Apache-2.0, Copyright Home Assistant contributors,
  https://github.com/home-assistant/frontend) drawing a made-up dashboard, made by
  `tools/showcase/render.mjs`. The TV still and the album art in them are drawn by
  `tools/showcase/home.py` (this project's, MIT). The two camera stills are photos from Wikimedia
  Commons, both **CC0 1.0** (public domain), cropped, graded to dusk, resized and, for the first, a sign post blurred
  (`tools/showcase/photos/`, with `make.py` and a README):
  - `front-garden.jpg`: "Aigantighe Art Gallery - 06 - House and driveway", David Nind, 2019,
    https://commons.wikimedia.org/wiki/File:Aigantighe_Art_Gallery_-_06_-_House_and_driveway.jpg
  - `driveway.jpg`: "Driveway - 30 May 2026", Aethonatic,
    https://commons.wikimedia.org/wiki/File:Driveway_-_30_May_2026.jpg

  The images show the frontend's own look, with the **Material Design Icons** it bundles (`@mdi/js`, Apache-2.0, Copyright Pictogrammers, https://github.com/Templarian/MaterialDesign)
  and text in the **Roboto** font it serves (Google). Only rendered pixels are kept: no code, icon file
  or font file from the frontend is in the images or in Kiln. The frontend's licence was read from its
  wheel's `METADATA` (`License-Expression: Apache-2.0`) on 2026-11-13. [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt).

Not shipped, by the build's traces:

- Next's build tools: `@next/env`, `@next/swc-*`, postcss, caniuse-lite, baseline-browser-mapping, and
  their dependencies.
- **sharp**, its LGPL libvips (`@img/*`), and `detect-libc`, `semver` and `@emnapi/runtime`. These appear
  only in the trace of the full `next start` server (`.next/next-server.js.nft.json`), with or without
  `images.unoptimized`. The minimal server's trace (`.next/next-minimal-server.js.nft.json`) lists only
  `next`, `react`, `client-only` and `styled-jsx`. Each route's trace lists only `next` and
  `@swc/helpers`.

Check which server a deployment runs on the deployed function's files whenever Kiln's Next.js version or
its deployment changes. If sharp, `@img/*`, `detect-libc`, `semver` or `@emnapi/runtime` are there, they need entries
here, and `semver` (ISC) needs `LICENSES/ISC.txt`.

### glassworks.dev, the project site

[`site/`](site) is the static site at https://www.glassworks.dev (MIT, this project's). Checked
against the lockfile on 2026-11-15. What it ships, beyond this project's own code and the frame
renders above:

- **Loft** adapts the dashboard and artwork from [Rudy Mens's Home Assistant
  Dashboard](https://github.com/ruudmens/home-assistant-dashboard/tree/deb1e15946e09ca3d997a47e31c109319e23336a).
  Copyright (c) 2026 Rudy Mens - LazyAdmin.nl. [MIT](LICENSES/MIT-home-assistant-dashboard.txt).
  Rudy credits [Handj](https://dribbble.com/shots/20757344-Smart-Home-Concept-Design-originality)
  for the original wall design. The [notice](site/public/dashboards/examples/loft/www/loft/LICENSE.txt)
  travels with the gallery artwork.
- **Next.js** 16.4.6, **React** and **React DOM** 19.3.0, **scheduler** 0.28.0, **styled-jsx** 5.1.6
  and **@swc/helpers** 0.5.23: the same packages and licences as Kiln's, above.
- **Inter** and **JetBrains Mono**: OFL-1.1, the same lines as Kiln's, above. The pages get the font
  files from `next/font`. The badges, banners and icons in `site/public/brand/` hold their text as
  outlines of these fonts' glyphs, drawn at build time from **@fontsource/inter** and
  **@fontsource/jetbrains-mono** 5.3.0 (OFL-1.1) with **opentype.js** 2.0.0 (MIT, "Copyright (c) 2020
  Frederik De Bleser", https://github.com/opentypejs/opentype.js). opentype.js only runs at build
  time and isn't shipped.
- **sharp** 0.35.5 (Apache-2.0, Copyright Lovell Fuller and contributors, https://sharp.pixelplumbing.com/)
  converts blog covers to PNG at build time. The site serves only the resulting images.
  [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt).
- **Pagefind** 1.6.0 (MIT, "Copyright (c) Pagefind", https://github.com/Pagefind/pagefind): the docs'
  search. It builds the index after `next build`, and its browser script, WebAssembly and index are
  served under `/_next/static/pagefind/`.
- **MiniJinja for JavaScript** (`minijinja-js`) 3.1.0 (Apache-2.0, Armin Ronacher,
  https://github.com/mitsuhiko/minijinja, [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt), no NOTICE file):
  fills in the templates of a dashboard pasted into the Vitro checker, in a worker in the visitor's browser. Its
  script and WebAssembly file are served from the site, and only load for a dashboard with templates. The worker gives
  the module a memory limit before it runs. The package doesn't
  list the crates in the WebAssembly file. From its `Cargo.lock` and the names in the file, they are:
  - MiniJinja and minijinja-contrib 3.1.0 (Apache-2.0)
  - serde 1.0.228, serde_json 1.0.140, itoa 1.0.18, percent-encoding 2.3.1, indexmap 2.9.0, hashbrown 0.15.3, equivalent
    1.0.2, unicase 2.8.1, v_htmlescape 0.15.8, js-sys 0.3.106, wasm-bindgen 0.2.129, console_error_panic_hook 0.1.7 and
    cfg-if 1.0.0 (MIT OR Apache-2.0)
  - zmij 1.0.23, textwrap 0.16.2 and smawk 0.3.2 (MIT)
  - unicode-ident 1.0.18 ((MIT OR Apache-2.0) AND Unicode-3.0, [`LICENSES/Unicode-3.0.txt`](LICENSES/Unicode-3.0.txt))
  - the Rust standard library with its dlmalloc 0.2.14 and hashbrown 0.17.1 (MIT OR Apache-2.0)
- The docs are rendered from the repo's Markdown at build time with **unified** 11.0.5,
  **remark-parse** 11.0.0, **remark-gfm** 4.0.1, **remark-rehype** 11.1.2, **rehype-raw** 7.0.0,
  **rehype-sanitize** 6.0.0, **rehype-slug** 6.0.0, **rehype-stringify** 10.0.1,
  **unist-util-visit** 5.2.0, **hast-util-to-string** 3.0.1 and **hast-util-to-html** 9.0.6 (all
  MIT, "Copyright (c) Titus Wormer", https://github.com/unifiedjs), **github-slugger** 2.0.0 (ISC, `LICENSES/ISC.txt`,
  "Copyright (c) 2015, Dan Flettre"), **@shikijs/rehype** 4.6.0 and **Shiki** (MIT, "Copyright (c)
  2021 Pine Wu" and "Copyright (c) 2023 Anthony Fu", https://github.com/shikijs/shiki), with its
  GitHub Light and GitHub Dark themes from **@shikijs/themes** (MIT), and **image-size**
  2.1.0 (MIT, "Copyright © 2013-Present Aditya Yadav", https://github.com/image-size/image-size).
  They only run at build time and aren't shipped; the pages carry the HTML they produce and
  Shiki's colours.

---

## 5. Official shards

Shards are add-ons a panel owner installs, each a signed `.gwp` file ([docs/design/shards](docs/design/shards/README.md)).
Their own code is this project's MIT code. What else an official shard carries is listed here. The Google Play build
(`dev.glassworks.play`) carries the official Photos and Intercom shards compiled into the app instead (#2483), with
the same libraries: what's listed here ships in that app too, and its Open source licences screen shows this file.

### Intercom

The SIP intercom shard (`shards/intercom`, #940) carries three native libraries per ABI (armeabi-v7a, arm64-v8a),
built from pinned, hash-checked sources by `shards/intercom/native/build.sh` with the Android NDK r27c
([docs/research/sip-intercom-baresip.md](docs/research/sip-intercom-baresip.md)). Nothing GPL or LGPL is compiled in.

- **baresip** 4.14.0 (tag commit `96a5de241db5f6a57fab30e8b73f9f54bdf9be53`), in `libbaresip.so`, with these of its
  modules only: account, contact, menu, cons, stdio, debug_cmd, g711, opus, aaudio, opensles, ausine, aufile, auconv,
  auresamp, ice, stun, turn, srtp, dtls_srtp, in_band_dtmf, rtcpsummary, vumeter. Licence: BSD-3-Clause, Copyright (C)
  2020 - 2026, Baresip Foundation; Copyright (c) 2010 - 2024, Alfred E. Heggestad; Copyright (c) 2010 - 2021, Richard
  Aas; Copyright (c) 2010 - 2021, Creytiv.com. https://github.com/baresip/baresip
  **Modified:** Glassworks carries six patches to it, `shards/intercom/native/patches/` (custom headers on a call's
  2xx answer both ways, a `call_sdp()` getter, three fixes to how a stream starts, stops and hears RTCP, and a way to
  name the DTLS peer a call must have), each with its upstream function and reason in its header.
- **re (libre)** 4.14.0 (tag commit `7e18b65d09696a1b0418888d82be2e44e2917af6`), `libre.so`: BSD-3-Clause, Copyright
  (C) 2020 - 2026, Baresip Foundation; Copyright (c) 2010 - 2024, Alfred E. Heggestad; Copyright (c) 2010 - 2020,
  Richard Aas; Copyright (c) 2010 - 2020, Creytiv.com. https://github.com/baresip/re
- **OpenSSL** 3.5.10, linked statically into `libre.so`: Apache-2.0, Copyright 1995-2026 The OpenSSL Project
  Authors. https://www.openssl.org
- **Opus** 1.5.2, linked into `libbaresip.so`: BSD-3-Clause, Copyright 2001-2023 Xiph.Org, Skype Limited, Octasic,
  Jean-Marc Valin, Timothy B. Terriberry, CSIRO, Gregory Maxwell, Mark Borgerding, Erik de Castro Lopo, Mozilla,
  Amazon. Opus is subject to the royalty-free patent licences in its `COPYING` (IETF IPR disclosures 1524, 1914 and
  1526). https://opus-codec.org
- **LLVM's compiler runtime and libunwind**, which the NDK links into every native library: Apache-2.0 WITH
  LLVM-exception (`LICENSES/LLVM-exception.txt`), the LLVM Project contributors. https://github.com/llvm/llvm-project
- `libintercom.so`, the shard's bridge to baresip (`shards/intercom/native/jni/`), is this project's MIT code.

Android's own `libz`, `libaaudio`, `libOpenSLES`, `liblog` and `libc` are linked from the system, not shipped.

### Scanner and Guest Wi-Fi

The Scanner and Guest Wi-Fi shards (`shards/scanner`, `shards/guestwifi`, #941) each carry one library in their dex:

- **ZXing core** 3.5.3 (`com.google.zxing:core`), Apache-2.0, "Copyright 2007 ZXing authors",
  https://github.com/zxing/zxing: reads and draws barcodes and QR codes. From its `NOTICE`: "Barcode4J. Copyright 2002-2010
  Jeremias Märki. Copyright 2005-2006 Dietmar Bürkle. Portions of this software were contributed under section 5 of the
  Apache License. Contributors are listed under: http://barcode4j.sourceforge.net/contributors.html"

These two are examples for shard authors, and aren't in the app or in a release yet.

## 6. Not distributed by this project

- **Silicon Labs `zigbeed`** (EmberZNet 8.2.2). This is Silicon Labs object code under the Silicon Labs
  MSLA. The project neither ships nor hosts it. The panel downloads it from Silicon Labs' own release
  (`SiliconLabs/simplicity_sdk` `v2025.6.3`, `debian-bookworm.zip`) only when the Silicon Labs Zigbee
  stack is chosen, and checks its SHA-256. `frames/aqara-s1-plus/tools/radio/make-bundle.py` refuses to package it, and the
  release workflow fails if an APK contains it.
- **microWakeWord models** (Apache-2.0, Copyright Kevin Ahrendt): `okay_nabu`, `hey_jarvis`,
  `alexa`, `hey_mycroft` from https://github.com/esphome/micro-wake-word-models (`models/v2` at commit
  `40ff33f57f8fc6ad71a75ef085abbf742495b225`). The panel downloads them itself and checks their
  SHA-256.
- **openWakeWord models** (CC-BY-NC-SA-4.0), the legacy wake word engine kept for one release. The
  panel downloads them from the official v0.5.1 release (https://github.com/dscripka/openWakeWord)
  and checks their SHA-256. 0.4 and earlier fetched them; a new panel doesn't, unless a legacy word
  is picked.
- **Home Assistant frontend** (`home-assistant-frontend` 20261028.5, the build HA 2026.11 serves):
  Apache-2.0 ([`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)), Copyright Home Assistant
  contributors, https://github.com/home-assistant/frontend (tag `20261028.5`). Clarity, the perf test
  in `tools/perf`, downloads the wheel from PyPI on the computer that runs the test, checks its
  SHA-256 (`df2af7a4…4258730`, `tools/perf/hafrontend.py`), and serves it to the panel under test,
  from that computer. Its files are served as they are, except its `index.html` template, which is
  filled in with the test's harness script added first (`tools/perf/fakeha.py`). The project neither
  ships nor hosts it. `tools/showcase/render.mjs` serves the same build the same way to a headless
  Chrome on that computer, to make the device renders (section 4); only those screenshots are kept.
  Vitro's parity harness pins its own build the same way: `home-assistant-frontend` 20261125.1, the build HA
  2026.12 serves (tag `20261125.1`, SHA-256 `56292fc5…72429df89`, `tools/vitro-parity/frontend_pin.py`), fetched
  and checked on the computer that captures the references and served there to a headless Chromium.
- **Vitro's parity references** (`engines/engine-vitro/src/test/parity/refs/*/*.png`, test data in the repo,
  #793): screenshots of the Home Assistant frontend (the build HA 2026.12 serves, 20261125.1, and for the `ha2611-*` cases HA 2026.11's 20261028.5; Apache-2.0, as above)
  drawing single cards, made by `tools/vitro-parity/capture.mjs` in a headless Chromium, with the Material
  Design Icons and Roboto it serves. One frontend file is kept as it is, for a card that shows it:
  `engines/engine-vitro/src/test/parity/assets/static/icons/favicon-192x192.png`, the frontend's app icon
  (Apache-2.0, Copyright Home Assistant contributors, [`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)).
  Unlike the rest of this section, both **are distributed, in the source tree**, under Apache-2.0 with this
  notice. Neither is in an APK, the bundle or a web page.
  Since the references come from the parity harness's fake Home Assistant (`tools/vitro-parity/fakehome.py`),
  they draw made-up fixtures: the album art and person picture they show
  (`engines/engine-vitro/src/test/parity/fixtures/images/`) are drawn by `tools/vitro-parity/fixture_images.py`
  (this project's, MIT).
- **Home Assistant core's entity texts and icons** (`tools/vitro-parity/hacore-2026.12.4.json`, and for the cases
  that keep HA 2026.11's references `hacore-2026.11.3.json`, test data in the repo): the `entity_component`, `entity`
  and `title` parts of each integration's `translations/en.json`, and of its German, French, Hebrew, Persian, Russian and
  Spanish translations, and the `entity_component`/`entity` parts of its `icons.json`, unmodified, cut by
  `tools/vitro-parity/hacore.py` from the `homeassistant` 2026.12.4 wheel on PyPI (SHA-256 `6ae7df2b…4eaff586`) and
  the 2026.11.3 wheel (SHA-256 `1812e29d…fd97348d`).
  Apache-2.0 ([`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)), Copyright Home Assistant contributors,
  https://github.com/home-assistant/core (tags `2026.12.4` and `2026.11.3`). **Distributed in the source tree** under
  Apache-2.0 with this notice; not in an APK, the bundle or a web page. The parity harness's fake HA answers the
  frontend's `frontend/get_translations` and `frontend/get_icons` with it.
- **Home Assistant frontend's English, German, French and Russian UI strings**
  (`engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/locale/strings-{en,de,fr,ru}.json`, test data
  in the repo): the values, unmodified, of the frontend keys Vitro's code names, copied from the pinned frontend
  20261125.1's `static/translations` by `tools/vitro-parity/locale-data.mjs`. Apache-2.0
  ([`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)), Copyright Home Assistant contributors,
  https://github.com/home-assistant/frontend (tag `20261125.1`). **Distributed in the source tree** under
  Apache-2.0 with this notice; not in an APK, the bundle or a web page. Vitro's tests read them; on a panel, Vitro
  reads HA's strings from the signed-in Home Assistant.
- **Community Lovelace cards** (host only, test inputs of the parity harness): `tools/vitro-parity/cards.py`
  downloads each from its GitHub release (or its repo at the tag, as HACS does), pinned by release and by the
  SHA-256 of every file in `tools/vitro-parity/cards.json`, into a cache on the computer that captures the
  references, and the fake Home Assistant serves them to a headless Chromium there. None is in the repo, an APK
  or a web page; only the screenshots of what they draw are kept (with the references). Licences, read from each
  repository on 2026-11-24: Mushroom v5.3.0 (Apache-2.0, Paul Bottein), card-mod v4.2.1,
  layout-card v2.4.7 and auto-entities v1.16.1 (MIT, Copyright Thomas Lovén), stack-in-card 0.2.0 and
  bar-card 3.2.0 (MIT, Copyright Custom cards for Home Assistant), mini-graph-card v0.13.0 and mini-media-player v1.16.12 (MIT, Copyright
  Karl Kihlström), Bubble Card v3.4.3 (MIT, Copyright Cloos), vertical-stack-in-card v1.1.4 (MIT, Copyright
  Ofek Ashery), clock-weather-card v3.1.0 (MIT, Copyright Patrick Kissling; its weather icons are Meteocons,
  MIT, Copyright Bas Milius) modern-circular-gauge v0.15.0 (MIT, Copyright Stanisław Krzeptowski), and, for the island checks only, battery-state-card v4.3.0
  (MIT, Copyright Max Chodorowski), scheduler-card v4.0.20 (Apache-2.0, Niels Faber) and calendar-card-pro v6.0.0 (MIT, Copyright Alex Pfau), read 2026-11-25;
  button-card v7.1.1 (MIT, Copyright Alexandre Garcia; its bundled dependencies are MIT, BSD-3-Clause, ISC and
  Apache-2.0), read 2026-12-02; apexcharts-card v2.2.3 (MIT, Copyright Jérôme Wiedemann), read 2026-12-02. Its
  bundle includes ApexCharts 5.3.3, which is not MIT: ApexCharts 5 is dual-licensed, under a free community licence
  for organizations with less than 2 million USD of annual revenue (the tier this project uses) or a paid commercial
  licence. It is used only to draw test references, in CI and on developers' machines, and is never redistributed:
  not committed, not in an APK, the bundle or a web page.
- **Jinja2** (BSD-3-Clause, Copyright Pallets, host only): the parity harness's fake HA renders templates with
  the jinja2 already installed on the computer that captures the references. `tools/test` compares
  the site's filled-in templates with it. Nothing of it is in the repo.
- **PyYAML** (MIT, Copyright Kirill Simonov, Ingy döt Net, host only): the dashboard skill's scripts and their tests read
  YAML with the PyYAML installed on the computer that runs them. Nothing of it is in the repo.
- **Home Assistant core's icon data** (the `icons.json` of the integrations Clarity's fake Home
  Assistant loads, from `home-assistant/core` 2026.11.0, commit `74cf5a49…`): Apache-2.0
  ([`LICENSES/Apache-2.0.txt`](LICENSES/Apache-2.0.txt)), Copyright Home Assistant contributors,
  https://github.com/home-assistant/core. Kept as data in `tools/perf/haicons.json`, with each file's
  SHA-256, written and checked against that commit by `tools/perf/haicons.py`. The fake serves it to
  the panel under test as HA core's `frontend/get_icons` answer. It names icons only; no code, and
  nothing from anyone's install. Nothing from it ships in an app.
- **FFmpeg with libx264** (GPL-2.0-or-later as built with libx264). Clarity's camera streams
  (`tools/perf/camera.py`) run the ffmpeg already on the computer that runs the test, to encode its
  built-in test pattern into the test's HLS segments. Those segments are test data, served to the panel
  under test from that computer. Nothing from ffmpeg or libx264, and none of the segments, ships in
  the app, the bundle or the repo.
- **aiortc and the Python packages it needs** (host only, #202). Clarity's fake Home Assistant answers
  the frontend's WebRTC offers with aiortc (`tools/perf/webrtc.py`), in a venv that
  `tools/perf/webrtcenv.py` makes on the computer that runs the test, from PyPI wheels pinned and
  hash-checked in `tools/perf/webrtc-requirements.txt`. Versions and licences (from each package's
  metadata, 2026-11-13): aiortc 1.16.0, aioice 0.13.0, PyAV (`av`) 18.1.0, pylibsrtp 1.0.0 and
  pycparser 3.12 (BSD-3-Clause); cryptography 50.0.2 (Apache-2.0 OR BSD-3-Clause); pyOpenSSL 26.4.0
  and google-crc32c 1.9.0 (Apache-2.0); pyee 13.0.1 and ifaddr 0.2.0 (MIT); cffi 2.1.1 (MIT-0);
  dnspython 2.9.2 (ISC); typing-extensions 4.16.0 (PSF-2.0). PyAV's wheel bundles FFmpeg built with libx264 and libx265
  (GPL-2.0-or-later), so that FFmpeg is effectively GPL-2.0-or-later, though its build metadata says
  LGPL-3.0-or-later. It is downloaded to the tester's computer only, into a venv of about 93 MB; the
  peer only packs the H.264 that ffmpeg made, and decodes nothing. None of these ships in the app, the bundle or the repo,
  and the project doesn't host them.
- **node-usb and tsx** (host only, #40). `tools/mirror/flash-node.ts`, the Mirror install run from a
  computer, reaches fastboot through `usb` 3.2.1 (MIT, Copyright Rob Moran, https://github.com/node-usb/node-usb,
  with its prebuilt `@node-usb/usb-<platform>` binary, MIT) and runs under `tsx` 4.23.15 (MIT, Copyright
  Hiroki Osame, https://github.com/privatenumber/tsx). npm installs `usb` on that computer from the
  lockfile, and npx fetches the pinned `tsx` there. Neither ships in the app, the installer page or the repo.
- **Aqara/Lumi firmware.** None is included. The installer's partition backup stays with the owner. On
  the panel, the radio helper uses Aqara's own `cpcd` and stock radio firmware where they already are.

---

## 7. Corresponding source for GPL, LGPL and MPL parts

| Component | Licence | Where it ships | Corresponding source |
|---|---|---|---|
| U-Boot | GPL-2.0-or-later | installer | Upstream `934995f642a21ca7f35fa9aed5f061394fcba243` plus [`tools/fel/uboot/`](https://github.com/GlassworksHQ/glassworks/tree/8b2bf488fed3c7ba8343a32c67c9651066479128/tools/fel/uboot) at `8b2bf488fed3c7ba8343a32c67c9651066479128` (section 3) |
| Magisk | GPL-3.0-only | installer, panel boot image | https://github.com/topjohnwu/Magisk/tree/v31.1 |
| BusyBox 1.36.1, inside the Magisk APK | GPL-2.0-only | installer, panel boot image | https://github.com/topjohnwu/ndk-busybox/tree/android-ndk-1.36.1 (built by Magisk's build as `busybox-1.36.1.1.zip`) |
| GeckoView | MPL-2.0 (some parts LGPL-2.1-or-later) | APK | https://hg.mozilla.org/releases/mozilla-release/rev/7b34a03a910d0385299f4a9f27aa585a786862d8 |
| GeckoView 144 | MPL-2.0 (some parts LGPL-2.1-or-later) | the generic app's legacy APK (#198) | https://hg.mozilla.org/releases/mozilla-release/rev/5f480a9ab713ba79e5a14face39aacb038c36f30 |
| desugar_jdk_libs 2.1.5 | GPL-2.0-only WITH Classpath-exception-2.0 | the generic app's legacy APK (#198), the legacy engine's debug test APK, Vitro's debug test APK | https://github.com/google/desugar_jdk_libs (release 2.1.5) |
| `selinux_permissive.ko` (the Mirror's backup module) | GPL-2.0-only | fetched by `tools/mirror --backup` (section 3), not in this repository | https://github.com/GlassworksHQ/glassworks-device-bins (`frames/lululemon-mirror/selinux-permissive`) |
| GNU C Library, static in `otbr-agent`/`ot-ctl` | LGPL-2.1-or-later | installer, radio bundle | Ubuntu 22.04 source package `cross-toolchain-base` 59ubuntu3, which built `libc6-dev-armhf-cross` 2.35-0ubuntu1cross3 from Ubuntu's `glibc` 2.35 source: https://launchpad.net/ubuntu/+source/cross-toolchain-base/59ubuntu3. To relink `otbr-agent`/`ot-ctl` with a modified C library, rebuild them from source with [`frames/aqara-s1-plus/tools/radio/build-otbr.sh`](frames/aqara-s1-plus/tools/radio/build-otbr.sh). |
| GNU C Library, `sisdk/lib/` | LGPL-2.1-or-later | radio bundle | The Ubuntu source packages named in `sisdk/NOTICE.txt` (Ubuntu snapshot `20261101T000000Z`, see `frames/aqara-s1-plus/tools/radio/build-sisdk-runtime.sh`). The libraries can be replaced: the bundle loads them from that directory. |
| libstdc++, libgcc_s | GPL-3.0-or-later WITH GCC-exception-3.1 | installer, radio bundle | The Ubuntu GCC cross source packages: `gcc-11-cross` for the static copies in `otbr-agent`/`ot-ctl`, and those named in `sisdk/NOTICE.txt` for `sisdk/lib/`. All are on https://launchpad.net/ubuntu |

Questions about source: open an issue at https://github.com/GlassworksHQ/glassworks/issues.

## Gather

Gather uses the same bundled Inter subset as Manage (Copyright 2020 The Inter Project Authors,
[SIL Open Font License 1.1](LICENSES/OFL-1.1.txt)).

The frame catalog uses React and React DOM 19.3.0 and scheduler 0.28.0 (MIT, Copyright (c)
Meta Platforms, Inc. and affiliates). See [React](https://github.com/facebook/react) and the
[MIT license](LICENSES/MIT.txt).

Gather's Worker reads emails with **postal-mime** 4.3.1: MIT-0, "Copyright (c) 2021-2025 Andris Reinman".
https://github.com/postalsys/postal-mime. MIT-0 asks for no notice; this one is a courtesy.

## Gather development tools

Gather uses [Miniflare 4.20260730.0](https://www.npmjs.com/package/miniflare/v/4.20260730.0)
(MIT) and [Wrangler 4.116.0](https://www.npmjs.com/package/wrangler/v/4.116.0)
(MIT OR Apache-2.0) from the [Cloudflare Workers SDK](https://github.com/cloudflare/workers-sdk).
These local development dependencies are not shipped to owners. See
[MIT](LICENSES/MIT.txt) and [Apache-2.0](LICENSES/Apache-2.0.txt).
