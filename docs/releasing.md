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

`targetSdk` is in `frames/generic-android/android/build.gradle.kts`, and only there. It opts the app
into newer Android rules on newer devices. It doesn't change which devices can install the app:
`minSdk` (29) decides that.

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
`esphome-api-android`, `sendspin` and `synced-audio` (AARs). `zip-listing` (a jar) is set up the same way but not released yet. Each has its own semver version, in `version=` in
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
   `releases/latest`, which must stay the app's release.

Release `esphome-api` before `esphome-api-android`, `sendspin` and `voice`: the workflow refuses a library whose
`dev.glassworks` dependency isn't on Maven Central yet, or isn't the artifact it was built against: a dependency whose
sources, API dump, build file, `gradle.properties` or consumer rules changed since its tag, directly or through another
`dev.glassworks` library it uses (`tools/release/check-lib-deps.py`), means release that one again first.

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
   `--latest=false`, so `releases/latest` stays the app's release.

Every PR that touches `libs/`, the Gradle build or these scripts runs a dry run (`libs-publish` in
`pr.yml`). It needs no secrets, so it runs on forks too:

```sh
./gradlew publishToMavenLocal                        # no key: unsigned
tools/release/check-lib-artifact.sh esphome-api      # and esphome-api-android, sendspin, synced-audio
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

