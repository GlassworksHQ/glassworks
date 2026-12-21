# Releasing

This page covers Glassworks for generic Android (`dev.glassworks.generic_android`). This branch has no release workflow, only `pr.yml` and `core-emulators.yml` ([CI](ci.md)), so a release is built and signed with Gradle on your own computer.

## The release key

The app has its own release signing key (`CN=Glassworks, O=GlassworksHQ`). Its certificate fingerprint is in [`tools/release/generic-release-cert.sha256`](../tools/release/generic-release-cert.sha256), and [the app's README](../frames/generic-android/README.md#signing) says how the build reads the key. Keep the keystore and its password offline, in a password manager, with a backup copy you have checked byte for byte against the original.

- Never commit it. `.gitignore` ignores `*.jks` and `*.keystore`, but keep it outside the repo anyway.
- If it leaks, someone can sign updates your panels would accept, if they can also get them onto a panel. Rotate: make a new key and reinstall the panels by hand.

## Versions

`-PgenericVersion=1.2.3` (or `GENERIC_VERSION=1.2.3`) sets the version name. The version code is `major*10000 + minor*100 + patch`, so `1.2.3` is 10203. Without it the build is `0.1.0`, version code 1.

## Build a release

Build once per ABI. The ABIs are the `abis` in `frames/generic-android/design/frame.json` (`arm64-v8a` and `armeabi-v7a`), and `-Ps1Abi=<abi>` picks one:

```sh
export GENERIC_KEYSTORE_FILE=/path/to/keystore.p12
export GENERIC_KEYSTORE_PASSWORD=...
export GENERIC_KEY_ALIAS=glassworks
export GENERIC_KEY_PASSWORD=...               # the same as the keystore password, for PKCS12
export GENERIC_REQUIRE_RELEASE_SIGNING=true   # fail instead of building an unsigned APK
./gradlew :generic-android:assembleRelease -PgenericVersion=1.2.3 -Ps1Abi=arm64-v8a
```

The APK lands in `frames/generic-android/android/build/outputs/apk/release/generic-android-release.apk`: copy it to its asset name (below) before you build the next ABI. Check it with `apksigner verify --print-certs` and compare the certificate fingerprint with the file above.

## Names

A release uses the tag `generic-android-v1.2.3` and one file per ABI, `glassworks-generic-android-<abi>-1.2.3.apk`, each with its `.sha256`. `ReleaseLine` in `core/.../update/Releases.kt` knows these names, so they never change. The release notes are the section `## [1.2.3] - <date>` of [`frames/generic-android/CHANGELOG.md`](../frames/generic-android/CHANGELOG.md).

## Raising targetSdk

`targetSdk` is in `frames/aqara-s1-plus/android/build.gradle.kts`, and only there. It opts the app
into newer Android rules on newer devices. It doesn't change which devices can install the app:
`minSdk` (26) decides that.

Raise it once a year, when a new Android version comes out. Generic Android devices on Android 12+
install updates without a tap only if the new APK targets a recent enough API, and each Android
version raises that bar by one level (Android 17 needs 35;
[frames/generic-android](../frames/generic-android/README.md#silent-self-update-android-12)).

1. Read Android's "behaviour changes for apps targeting" page for the new level, and note in the PR
   which items apply to the app and how each is handled.
2. Raise `targetSdk` by one, in its own PR.
3. Check it on the newest device we have (today the Pixel Tablet): the setup screen, the settings,
   the overlays and the dashboard are not under the system bars, the foreground service starts after
   a reboot, and an update from HA installs without a tap. Before/after screenshots go in the PR.
4. `tools/release/check-update-compat.sh` must still pass: the target doesn't touch applicationId,
   signing or versionCode.

| Date | targetSdk | Why | PR |
|---|---|---|---|
| 2026-11-15 | 34 → 35 | Android 17 (the Pixel Tablet) installs updates without a tap | #277 |

## The secret store and downgrades

Since the secret store (2026-11-15, [secrets.md](secrets.md)), the app seals its secrets with a key in
the Android Keystore. An update seals them in place and keeps every one. **A downgrade doesn't**: a
build from before the secret store reads a sealed value as a broken one. The panel then needs setting
up again: the Home Assistant sign-in (QR code), the ESPHome API key, the Sendspin pairing and the
camera password. `main` isn't a release, so this only matters when you install an older test build
over a newer one. Don't add a path that writes plaintext back for older builds.

## Libraries

The libraries in `libs/` go to Maven Central as `dev.glassworks:<name>` (#153): `esphome-api` (a jar),
`esphome-api-android`, `sendspin`, `voice`, `ha-webrtc`, `raop`, `synced-audio` and `urlcast` (AARs). The shard libraries (#940),
`zip-listing` (a jar), `shard-sdk` and `shard-sdk-testing` (AARs), `shard-format` (a jar) and `shard-gradle-plugin` (a jar and the `dev.glassworks.shard` plugin
marker), and the Photos shard's Immich client, `immich` (a jar), are set up the same way but not released yet. Each has its own semver version, in `version=` in
`libs/<name>/gradle.properties`, and its own `libs/<name>/CHANGELOG.md`, apart from the app's. Each
release ships the jar or AAR, a sources jar, a KDoc jar (Dokka), the POM (MIT, the GlassworksHQ org as
developer) and a `.asc` signature for each. The licence is in the jar as `META-INF/LICENSE`. Their
dependencies come from Maven Central with their own licences, except `voice`'s LiteRT, which is on
Google's Maven repository.

Ported code keeps its own licence. `voice`'s `MicroFrontend.kt` is a port of TensorFlow Lite Micro's
audio frontend (Apache-2.0) and kissfft (BSD-3-Clause). A library lists such licences in its
`gradle.properties` as `extraLicenses=<SPDX id>|<upstream copyright line>;…`, and explains the port in
`libs/<name>/NOTICE`. The build then adds each licence to the POM, and ships it in the jar as
`META-INF/dev.glassworks/<name>/LICENSE-<ID>` (from `LICENSES/<id>.txt`, under the copyright line), with the NOTICE
beside it. Each library has a folder of its own there, so an app that uses two libraries with the same licence (`voice`
and `ha-webrtc` both carry BSD-3-Clause) gets both files instead of a duplicate-file error.
`check-lib-artifact.sh` checks both. They're built for Kotlin 2.1 with kotlin-stdlib 2.1, so apps on Kotlin 2.0 or newer can
use them.

`bluetooth-proxy` isn't published yet. It's alpha, and GATT connections will change its API. To publish
a library, apply `id("org.jetbrains.dokka")` and `id("com.vanniktech.maven.publish")` in its build file,
and give it a `gradle.properties` with `version` and `description` and a `CHANGELOG.md`. The rest of
the setup is in the root `build.gradle.kts`.

**A release can't be deleted from Maven Central**, and its version can't be used again.

### The public API

Each library's public API is dumped in `libs/<name>/api/<name>.api`: every public class and member,
as apps compile against it. `./gradlew apiCheck` fails when the code's API differs from the dump. It
is part of `check`, and `libs-publish` in `pr.yml` runs it. When you change the API on purpose,
update the dump with:

```sh
./gradlew apiDump        # or :esphome-api:apiDump for one library
```

Commit the dump with the change. Its diff is the API change a reviewer reads. A removed or changed
line breaks apps built against an older release, so it needs a new minor version while the version
starts with 0, and a new major version from 1.0.

The rest of the API rules, all in the root `build.gradle.kts`:

- **Explicit API mode (strict).** Every public declaration says `public`. Make anything else
  `internal`: once released, a public declaration can't be taken back without breaking someone.
- **KDoc on every public declaration.** The KDoc jar (Dokka) fails to build when one has none.
- **README examples compile.** Each ```` ```kotlin ```` block of a library's README must be in its
  `ReadmeExample*` test, line for line (`readmeSnippets`, which `test` runs). Gradle blocks are skipped.

The dump comes from the binary-compatibility-validator's tasks, wired by hand. Neither Kotlin's own
`abiValidation` nor that plugin finds the classes of an Android library on AGP 9's built-in Kotlin
(KT-78025): both write an empty dump.

### Cut a release

The tag is `libs/<name>/v<MAJOR.MINOR.PATCH>`. It must match `version` in that library's
`gradle.properties`. `release.yml` runs only from its button, never on a tag, and the app's update
check skips any other tag (`Releases.tagVersion`). So a library tag never makes an app release.

1. In a PR: set `version` in `libs/<name>/gradle.properties`, and rename `## [Unreleased]` in
   `libs/<name>/CHANGELOG.md` to `## [<version>] - <date>`. Merge it.
2. Tag the merged commit on `main` and push the tag:

   ```sh
   git fetch origin
   git tag libs/esphome-api/v0.1.0 origin/main
   git push origin libs/esphome-api/v0.1.0
   ```

3. [`libs-release.yml`](../.github/workflows/libs-release.yml) uploads the release (below). While
   `MANUAL_PUBLISH` is `'true'` (it must be exactly `'true'` or `'false'`; the job fails on anything
   else), open [Deployments](https://central.sonatype.com/publishing/deployments)
   on the Central Portal, check the files, and press **Publish**. It's on Maven Central 10 to 30
   minutes later.
4. Once the Portal shows the deployment as **Published**, publish the draft GitHub release that the
   workflow made:
   `gh release edit libs/esphome-api/v0.1.0 --draft=false --latest=false`. If you publish it from
   GitHub's web page instead, **untick "Set as the latest release"**: panels on 0.4.3 read
   `releases/latest`, which must stay the S1 app's release.

Release `esphome-api` before `esphome-api-android`, `sendspin` and `voice`: the workflow refuses a library whose
`dev.glassworks` dependency isn't on Maven Central yet, or isn't the artifact it was built against: a dependency whose
sources, API dump, build file, `gradle.properties` or consumer rules changed since its tag, directly or through another
`dev.glassworks` library it uses (`tools/release/check-lib-deps.py`), means release that one again first.

**The shard libraries, at 1.2** (#2366), go out in this order, each tag after the one before is on Central:

1. `esphome-api`, a new minor version: `shard-sdk` exposes its entities, and it has changed since 0.2.0.
2. `zip-listing`, which `shard-format` reads packages with.
3. `shard-format`.
4. `shard-sdk`, whose public API is then binary-stable for good. Review it first (`libs/shard-sdk/api/shard-sdk.api`).
5. `shard-sdk-testing`, at the same version as `shard-sdk`: its fakes implement every member of that SDK.
6. `shard-gradle-plugin`. Its tag also publishes the `dev.glassworks.shard` plugin marker
   (`dev.glassworks.shard:dev.glassworks.shard.gradle.plugin`), which `check-lib-artifact.sh` checks.

Then drop "nothing is on Maven Central yet" from the shard READMEs and `docs/shards-authoring.md`, and the
`-Pglassworks.mavenLocal` steps there. Once a few releases have gone out cleanly,
set `MANUAL_PUBLISH: 'false'`. The workflow then publishes the deployment itself and makes the
GitHub release public.

### What the workflow does

The job runs in the `maven-central` environment, which deploys only from `libs/*/v*` tags.

1. Reads the library and version from the tag. It stops if the library doesn't apply the publish
   plugin, if the version isn't `version` in its `gradle.properties`, if the commit isn't on `main`,
   or if `CHANGELOG.md` has no section for it.
2. Runs the library's tests (`./gradlew :<name>:test`).
3. Publishes it to mavenLocal unsigned and checks the files with
   `tools/release/check-lib-artifact.sh`: the jar or AAR, sources, KDoc, POM and licence, a Gradle plugin's marker,
   and no class under the old `sh.edm` packages. It also checks that each `dev.glassworks` dependency in the POM is
   released, as the code this library was built against (`tools/release/check-lib-deps.py`), and is on Central.
4. Signs it and uploads it to the Central Portal (`publishToMavenCentral`). It then polls the Portal
   for up to 60 minutes until the deployment is validated, and fails if the Portal refuses it. (The
   plugin validates only deployments it publishes itself.)
5. Makes the GitHub release `<name> <version>`, with the changelog section as notes and
   `--latest=false`, so `releases/latest` stays the S1 app's release.

Every PR that touches `libs/`, the Gradle build or these scripts runs a dry run (`libs-publish` in
`pr.yml`). It needs no secrets, so it runs on forks too:

```sh
./gradlew publishToMavenLocal                        # no key: unsigned
tools/release/check-lib-artifact.sh esphome-api      # and esphome-api-android, improv, sendspin, voice
tools/release/lib-consumer-check.sh                  # fresh apps build against them (below)
```

`lib-consumer-check.sh` builds two minSdk 23 Android apps, at compileSdk 37.2 and at compileSdk 23
(the AARs' `minCompileSdk`), and a JVM app on Kotlin 2.0.21, the oldest Kotlin the READMEs promise. It
needs the android-23 and android-37.2 SDK platforms.

### If the validation wait times out

The bundle is already on the Portal when the 60-minute wait gives up. **Don't re-run the workflow**:
it would upload the same version again, and the Portal rejects a duplicate. Instead:

Open [Deployments](https://central.sonatype.com/publishing/deployments) and look at the deployment.

- **Failed:** drop it there, and make no GitHub release. A version is used up only once it's
  published. Fix the cause, and if that needs a new commit, release it as the next patch version.
- **Validated** (or still validating: wait until it is):
  1. Press **Publish**, and wait until the Portal shows the deployment as **Published**. If it
     shows it as failed instead, follow the failed case above.
  2. Make the GitHub release by hand, as the workflow's last step would (here for esphome-api 0.1.0):

     ```sh
     { printf 'Maven Central: `dev.glassworks:%s:%s`\n\n' esphome-api 0.1.0
       tools/release/changelog-section.sh 0.1.0 libs/esphome-api/CHANGELOG.md; } > /tmp/notes.md
     gh release create libs/esphome-api/v0.1.0 --verify-tag --latest=false \
       --title "esphome-api 0.1.0" --notes-file /tmp/notes.md
     ```

### Rotate the token or the signing key

The secrets are in the `maven-central` environment (Settings → Environments, or
`gh secret set <NAME> --env maven-central`):

| Secret | What |
|---|---|
| `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | A Central Portal user token (not the login) |
| `SIGNING_IN_MEMORY_KEY` | The ASCII-armoured private signing key (`gpg --export-secret-keys --armor <id>`) |
| `SIGNING_IN_MEMORY_KEY_PASSWORD` | Its passphrase |
| `SIGNING_IN_MEMORY_KEY_ID` | The last 8 hex digits of its fingerprint |

- **The token.** On the Portal, open Account → Generate User Token. Set both secrets to the new pair,
  then revoke the old token there.
- **The signing key.** Make a new RSA-4096 key and upload its public key to keys.openpgp.org and
  keyserver.ubuntu.com. The Portal checks signatures against those servers. Set the three
  `SIGNING_*` secrets. Leave the old public key on the servers, so older releases still verify. If
  the old key leaked, publish its revocation certificate too.
- No dry run tests the secrets; the next release tag does. The workflow checks that all five are set
  before it builds.

## npm packages

Four of Kiln's packages go to npm as `@glassworks/<name>`: `fel`, `fastboot`, `ext4` and `improv-serial`
(all in `kiln/packages/`). The rest (`adb`, `app-adb`, `bootpatch`, `setup-channel`, `kiln-core`, `brand`, and
`packages/*`) are Kiln's and the site's own, and aren't published. Like the Maven libraries, each package has
its own semver `version` (in its `package.json`) and its own `CHANGELOG.md`, apart from the apps'.

In the workspace every package stays `"private": true`, and its `exports` point at `src/*.ts`, so Kiln, the
frames and the site build from source. What npm gets is built from that source by
`tools/release/npm-package.mjs`:

- `dist/`: `src/` compiled by the package's `tsconfig.build.json` (which extends its `tsconfig.json`, then the
  root `tsconfig.npm.json`): Node ESM, `.d.ts`, source maps. `src/` ships too, for the maps.
- `package.json`: without `private` and `scripts`. Each `./src/X.ts` export becomes `./dist/X.js` with its
  types. Exports of `./test/*` (the fakes our own tests use, such as `@glassworks/fel/fakes`) are left out. A
  workspace `@glassworks` dependency becomes `^` its version, and must itself be published.
- `README.md`, with its relative links made absolute on GitHub at the release's tag; `LICENSE`, the repo's MIT
  (and, for a fork such as `fastboot`, upstream's licence under it); `CHANGELOG.md`.

A package is published when its folder has a `CHANGELOG.md` and a `tsconfig.build.json`. To add one: give it
those two, a version other than `0.0.0`, a name in the `@glassworks` scope, and a README with a library banner
([docs/branding.md](branding.md#adding-a-library)). Its source names the `.ts` file in relative imports
(`from './felDevice.ts'`): Node ESM needs an extension, the build rewrites it to `.js`
(`rewriteRelativeImportExtensions`; the script does the same in the `.d.ts`), and Vite, Next.js (Turbopack)
and vitest find the file as named. `tsconfig.base.json` allows it (`allowImportingTsExtensions`). A WebUSB package puts `/// <reference types="w3c-web-usb" preserve="true" />` at the top of each
file whose types use WebUSB, and depends on `@types/w3c-web-usb`, so a consumer gets those types without
setting anything up.

### The dry run

Every PR that the `web` job runs for (`pr.yml`) packs every package and checks it as someone else gets it:

```sh
node tools/release/npm-consumer-check.mjs          # or: … fel   (one package)
node tools/release/npm-package.mjs fel --out /tmp/npm   # build and pack one, to look inside
```

The check installs the tarballs into a fresh project (with the network: their dependencies come from npm),
type-checks every entry point from there under `moduleResolution` `nodenext` and `bundler` with `skipLibCheck`
off and `types: []`, and imports each one in Node.

### Cut an npm release

The tag is `npm/<name>/v<MAJOR.MINOR.PATCH>`, where `<name>` is the package's folder. It must match
`version` in that package's `package.json`.

1. In a PR: set `version` in the package's `package.json`, and in every workspace `package.json` that
   depends on it (the pins are exact, or npm stops linking the workspace copy). Rename `## [Unreleased]`
   in its `CHANGELOG.md` to `## [<version>] - <date>`. Merge it.
2. Tag the merged commit on `main` and push the tag:

   ```sh
   git fetch origin
   git tag npm/fel/v0.1.0 origin/main
   git push origin npm/fel/v0.1.0
   ```

3. [`npm-release.yml`](../.github/workflows/npm-release.yml) publishes it: it checks the tag (the package,
   its version, the commit on `main`, its changelog section, the version not on npm yet), runs the
   package's typecheck and tests, runs the consumer check on it alone, then `npm publish --provenance` and
   a GitHub release `@glassworks/<name> <version>` with `--latest=false` (`releases/latest` stays the S1
   app's).

Release `fel` before `fastboot`: the consumer check installs `fastboot`'s `@glassworks/fel` from npm, and
fails while that version isn't there.

**Treat a published version as permanent: its number can never be used again, even after an unpublish.** npm lets
a version be unpublished only while no other package on npm depends on it, and after 72 hours only if it also
had under 300 downloads last week and has one owner ([npm's unpublish policy](https://docs.npmjs.com/policies/unpublish)).
Once `@glassworks/fastboot` is out, `@glassworks/fel` has a dependent.

If the job published the package but failed at the GitHub release, a rerun stops at "Not on npm yet".
Make the release by hand from the same tag, without publishing again (here `fel` 0.1.0):

```sh
{ printf 'npm: [`@glassworks/fel@0.1.0`](https://www.npmjs.com/package/@glassworks/fel/v/0.1.0)\n\n'
  tools/release/changelog-section.sh 0.1.0 kiln/packages/fel/CHANGELOG.md; } > /tmp/notes.md
gh release create npm/fel/v0.1.0 --verify-tag --latest=false --title "@glassworks/fel 0.1.0" --notes-file /tmp/notes.md
```

### Access

The job runs in the `npm` environment (Settings → Environments), which should deploy only from `npm/*/v*`
tags. It publishes with npm's trusted publishing (OIDC): no token, and the provenance shows the workflow
that built the package. npm sets trusted publishing up per package, and only for a package that already
exists, so the first release of each goes out with a token:

1. On npmjs.com, the `glassworks` organization owns the `@glassworks` scope.
2. Make a granular access token that may read and write `@glassworks` packages, with a short expiry and
   **Bypass two-factor authentication** on (a new package asks for 2FA to publish, which a job can't
   give), and set it as `NPM_TOKEN` in the `npm` environment (`gh secret set NPM_TOKEN --env npm`).
3. Push the first tags (`fel` first). Each package is published with the token.
4. For each package, on npmjs.com → the package → Settings → Trusted publishing: GitHub Actions,
   `GlassworksHQ/glassworks`, workflow `npm-release.yml`, environment `npm`. Under "Allowed actions", turn
   on `npm publish`: a new setup allows only `npm stage publish`, and the job publishes directly. Then set
   "Require two-factor authentication and disallow tokens".
5. Delete the `NPM_TOKEN` secret and revoke the token. Without it, the job publishes through OIDC.
6. Publish a release through it within 2 days. npm doesn't check a trusted publishing setup when it's saved:
   the first publish through it does, and a setup nothing has published through in 2 days expires. Delete an
   expired one and set it up again, right before the package's next tag.
