# Shards

**Status: built** for v1.2, in beta (tracking [#940](https://github.com/GlassworksHQ/glassworks/issues/940)). Every step in [How it gets built](#how-it-gets-built) is in: the SDK ([`libs/shard-sdk`](../../../libs/shard-sdk/README.md)), the package format ([`libs/shard-format`](../../../libs/shard-format/README.md)), the Gradle plugin ([`libs/shard-gradle-plugin`](../../../libs/shard-gradle-plugin/README.md)), Core's store, loader and hosts, the Shards pages, and the first shards. The Shard SDK libraries (`0.1.0`) are live on Maven Central. Authors start at [Writing a shard](../../shards-authoring.md).

**Distribution.** The Google Play version of the Android app loads no shard package: Play's policy lets an app run
only code that came with it from Play (#2286). Instead it carries the official shards, Photos, Intercom, Gestures, Now Playing and MCP Server, compiled
in, and they arrive with each Play update (#2483). Its Shards page, on the panel and in Manage, lists them with an On
switch, and nothing is installed, uploaded or removed there. Manage refuses installs before reading the upload. Core
compiles the host that runs a shard (`src/shardHost`) into every build, and the loader, package store, link fetcher and
installer (`src/withShards`) only into debug and release, including the GitHub and Kiln builds. CI checks every DEX in
the Play bundle: no class loader of Android's, none of the loader, store or link classes, and the built-in shards
present (`tools/release/check_shard_dex.py`). It also checks that the GitHub APK still carries the loader's host, and
that every native library in the bundle is 16 KB-aligned (`tools/release/check_play_natives.py`). An app update can bring a shard that uses more than the owner agreed to. It runs without that until the owner allows it on the Shards page or turns it on in the shard's own settings (`BuiltInShardsPage.State`).

A **shard** is an add-on a panel owner installs from the Manage page: code from someone else that runs inside Glassworks and adds a feature Core doesn't have. Examples are a SIP intercom, a photo screensaver, a doorbell overlay, and a pane for a sensor only one person owns.

Panes stay what they are: features in this repo, reviewed by us, held to [What makes a pane](../../../pane-api/src/main/java/dev/glassworks/README.md#what-makes-a-pane). Shards are for everything else.

## The trust model

**A shard runs with the same access as Glassworks itself.** We can't sandbox native code on Android without a second app, and the features people ask for most (an intercom, a camera doorbell) need native code, the microphone and the network. So we don't pretend to sandbox it. This follows the 2026-12-11 decision that replaced the sandbox-only idea in [#154](https://github.com/GlassworksHQ/glassworks/issues/154).

What the trust model means in practice:

- **You install a shard because you trust its publisher**, the same way you'd install an APK. The install screen says so in plain words, and names the publisher and their key.
- **The SDK hands a shard less than it could reach.** It gets no Home Assistant token, no frame agent (root), no `ApiServer`, and no other pane's settings. That keeps honest shards simple and stable. It isn't a security boundary, and the docs never call it one.
- **Updates must come from the same key.** A shard is pinned to the key that signed its first install. A different key means a different shard: remove the old one first.
- **Official shards** are signed with the Glassworks release key, so they're marked as ours.
- **No index we vouch for.** Installs come from the official catalog, a file or a link. The [community list](../../shards/marketplace.md) on glassworks.dev says who published each shard and that nobody reviewed it.

## What a shard can and can't do

| A shard can | A shard can't (through the SDK) |
|---|---|
| Run Kotlin/Java code and ship native `.so` libraries | Read the Home Assistant token or the panel's sign-in |
| Add ESPHome entities, events and actions, namespaced `shard_<id>_` | Use the frame agent or root |
| Show an overlay, and add a settings section on the panel and on Manage | Change another pane's settings or entities |
| Claim the speaker or the microphone through Core, the way voice does | Open the microphone while voice holds it, without claiming it |
| Fill the screen above the dashboard, one shard at a time | Control anything in Home Assistant but the media players it follows |
| Follow Home Assistant's media players over ESPHome, and play, pause, skip and seek them when a person asks | Read any other entity's state, but for its own on other panels |
| Use the network (it declares that it does) | Start at boot when it's turned off |
| Ship its own words in each language | Draw over voice, timers or the setup screens |

Shards still follow the principles that keep a panel a panel. **Nothing gets installed in HA**: HA reaches a shard through the panel's ESPHome device only. **Off by default**: a shard installs turned off, so an installed but disabled shard costs nothing. **Local first**: a shard that talks to the internet says so on its install screen.

## The package

A shard is one `.gwp` file: a zip with a fixed layout, signed.

```
manifest.json          format, id, name, version, publisher, main, apiVersion, minSdk, abis, uses (network, microphone, speaker, camera)
classes.dex            the shard's code (d8 output)
lib/<abi>/*.so         native libraries, one folder per ABI it supports
words/<lang>.json      its words, in the catalog format panes use (docs/i18n.md)
icon.svg               the icon on the Shards list
SIGNATURE              Ed25519 + SLH-DSA over the other files' hashes, the scheme frame bundles use (#1430)
```

- **The manifest** also names `main`, the class that implements `Shard`, and `format`, the layout's version (2; format 1 packages still read, ignoring their retired `minApp`), which a panel that doesn't know it refuses. Its `id` is 2 to 32 lowercase letters and digits, starting with a letter, with no underscores, so two shards' `shard_<id>_` entity namespaces can never overlap.
- **Authors don't build zips by hand.** A Gradle plugin, `dev.glassworks.shard`, turns an Android library module into a `.gwp`: it runs d8, copies the `.so` files and signs.
- **One ABI or many.** The S1 Plus is `armeabi-v7a`; most other frames are `arm64-v8a`. A shard with no native libraries installs on every ABI. A shard that ships native libraries must include the panel's ABI, or install refuses it and the Shards list says why.
- **No Android resources.** Shards build their UI in code or from Core's components, and their words come from `words/`. That avoids loading a second APK's resources, which Android only allows for installed apps.

## Loading

The panel copies the shard into app-private storage. Then it marks the dex file read-only, which Android 14 requires, and loads it with a `DexClassLoader`. The loader's native library path points at the shard's ABI folder. Each shard gets its own class loader, whose parent only sees the SDK.

- **Check the copy, extract the copy.** The downloaded or uploaded `.gwp` is copied into app-private storage first. The panel then opens and verifies that copy, and extracts from the same verified copy, hashing each file again as it's written. It never verifies one file and extracts another, which would leave a time-of-check/time-of-use gap.
- **What the parent loader exposes (decided 2026-12-13):** `dev.glassworks.shard.*`, esphome-api's packages and `kotlin.*`, plus `java.*` and Android's own classes. Nothing else. The SDK, esphome-api and Kotlin's standard library (with `org.jetbrains:annotations`) are the whole contract; the `dev.glassworks.shard` plugin leaves exactly those out of a shard's dex, and compiles its Kotlin at the `apiVersion` of the stdlib the SDK is built against (2.1), since the stdlib only grows. Every other library in the panel stays private to it, Bouncy Castle included, so upgrading one never breaks a shard: a shard that needs one packs its own copy. esphome-api's own use of Bouncy Castle still resolves inside the panel's loader.

**Same process as the panel (decided 2026-12-12).** The other option is a separate `:shards` process that talks to the panel over a binder. That would keep a native crash in a shard from taking down the dashboard. But it costs an extra Android process on every panel with a shard on, roughly 25–40 MB on the S1 Plus. It would also turn the microphone, the speaker and overlays into cross-process APIs. In the same process, a crash is handled by the sentinel below instead.

## Crashes

A shard can crash the panel app. Glassworks watches the first minute of each start with shards on, as it does for [Vitro](../../../core/src/main/java/dev/glassworks/VitroSentinel.kt).

- **When Glassworks pauses all shards**, the next start leaves every shard off. The Shards page, on the panel and on Manage, says the shards were paused and why (the app crashed, crashed in native code, stopped responding, or ended while it started), and each shard's row says it was turned off. Its On switch turns it back on.
- **A Java or Kotlin crash in a shard:** Glassworks' uncaught-exception handler records which shard's class loader the crashing stack runs in, before the app dies. That works on every Android version. On the next start, only that shard turns off, and the others keep running.
- **A native crash:** on Android 12 and later, `ApplicationExitInfo` gives the next start the crash's tombstone. If the crashing frame is in one shard's `.so`, only that shard turns off.
- **When no shard can be named**, two crashes or unexplained exits before the first page draws pause the shards. A reported crash still counts after the page draws. On older Android versions, Glassworks can't distinguish a force-stop from a native crash. An unexplained exit after the page draws counts only toward a second limit of five failed starts in total, including those that ended before the first draw.
- **Setup and sign-in** count as a drawn page because shards run while those screens are up. An unexplained exit then counts toward the limit of five. A reported crash or hang still counts toward both limits.
- **Deliberate app restarts** skip that start without erasing earlier failures. Staying up for a minute, even in setup, clears both counts. So do updates, reboots and known system stops. Runs under a test hold don't count.
- **On upgrade**, Glassworks gives shards previously paused for unexplained exits one more try. If a switch fails to save, its pause notice stays and Glassworks retries that switch at the next start. Shards turned off by hand or because of a reported crash or hang stay off.
- **A shard that throws in a callback** is logged and skipped, like a pane ([`forEachPane`](../../../pane-api/src/main/java/dev/glassworks/pane/Pane.kt)). It never stops the others.

## The SDK

`dev.glassworks:shard-sdk` is a small, MIT-licensed library of interfaces that Core implements. Its `apiVersion` started at 1. Version 2 adds touch gestures (#3919) and room light (#4710).

```kotlin
interface Shard {
    fun start(context: ShardContext)
    fun stop()
    fun entities(): List<ApiEntity> = emptyList()
    fun onEvent(event: PanelEvent) {}
}

interface ShardContext {
    val appContext: Context            // the application context
    val prefs: SharedPreferences       // this shard's own file
    val secrets: SecretStore           // its passwords and keys, sealed with the panel's key, never in prefs
    val words: Words                   // this shard's words, in the panel's language
    val device: DeviceIdentity
    fun entitiesChanged()
    fun publishStates()
    fun sendEvent(entity: EventEntity, type: String)
    fun emit(event: PanelEvent)
    val speaker: Claim                 // the same claim voice and video use
    val screensaver: ScreensaverHost   // register a Screensaver; the panel chooses when and whether to show it
    val microphone: Claim              // new: voice's wake word lets go while a shard holds it
    val theme: ShardTheme              // panel type, colors, dimensions and ready-made views
    val overlays: OverlayHost          // below voice, timers and setup
    val fullScreen: FullScreenHost     // apiVersion 2: over the dashboard and the screensaver, below everything else
    val mediaPlayers: MediaPlayers     // apiVersion 2: what Home Assistant's media players play, and play, pause, skip, seek
    val panel: PanelControls           // panel.roomLight gives the latest lux and its age from apiVersion 2
    val volume: PanelVolume            // the panel's master volume: level, set, stepUp, stepDown (for everyone)
    val settings: SettingsHost         // a SettingsSection on the panel and on Manage
}

interface PanelVolume {                // the Sound page's, Manage's and Home Assistant's speaker volume
    val level: Float                   // 0 to 1, 0 while muted
    fun set(level: Float)              // turning it up unmutes, as the volume keys do
    fun stepUp()                       // a step of Android's media volume, or a tenth where it's fixed
    fun stepDown()
}
// ShardEvent.VolumeGain(gain, level): gain for audio on the media stream, level for audio the master doesn't reach
// (a call on STREAM_VOICE_CALL), sent after start and on every change

interface ShardTheme {
    val regular: Typeface
    val medium: Typeface
    val bold: Typeface
    val textPrimary: Int
    val textSecondary: Int
    val surface: Int
    val accent: Int
    val positive: Int
    val negative: Int
    val cornerRadiusPx: Float
    val buttonHeightPx: Int
    fun title(context: Context, text: String): TextView
    fun body(context: Context, text: String): TextView
    fun button(context: Context, text: String, kind: ButtonKind): TextView
}

enum class ButtonKind { PRIMARY, POSITIVE, NEGATIVE, QUIET }

class OverlayOptions(
    val timeoutMs: Long? = null,
    val urgent: Boolean = false,
    val wakeScreen: Boolean = false,
    val ownDismiss: Boolean = false,
    val onDismissed: () -> Unit = {},
)

interface OverlayHost {
    fun show(view: View, options: OverlayOptions): Overlay
    fun showText(title: String, message: String, options: OverlayOptions): Overlay
}

interface Overlay {
    val isShowing: Boolean
    fun update(view: View, options: OverlayOptions)
    fun dismiss()
}
```

The shard draws its own content, including live video and controls, or asks Core to draw text. Core owns
placement, the shard name, dismissal and timing. A custom view can use the same type and controls as Core
through `theme`. If it has a dismiss button, set `ownDismiss = true` and call `dismiss()` from that button.
Core hides its close control for that view. Back still dismisses the top overlay. On touch panels, text-only
cards always have a ×. Cards also support a right swipe and the screen reader’s Dismiss action.

An urgent custom view takes the whole screen in the home’s colors. Core centers the content in a column up
to 520 dp wide unless its height is `MATCH_PARENT`, which gives it the full space inside the margins and
header. A determinate `ProgressBar` with ID `android.R.id.progress` can [set the light’s level](../../shards-authoring.md#show-an-overlay).
Ordinary overlays and all `showText` messages sit at the top right with 16 dp margins. Cards are at most
360 dp wide (324 dp of content). On screens up to 520 dp in both directions they span the width minus
12 dp per side, with 14 dp of inner padding. They avoid timers and live activities and fit below the
notification column, to its left, or behind it until it clears. Tall content scrolls vertically. Fixed-width Android
children that exceed the available width can scroll sideways. Shards handle overflow inside Compose.
The dashboard beside the card stays usable.

Core admits six overlays per shard per rolling minute, one at a
time. Ordinary overlays need a positive timeout, capped at five minutes. Non-urgent shard overlays wait while
Do not disturb is on (Android's, or the panel's own switch, which Home Assistant can schedule). The timeout
keeps running while they wait. An urgent call can stay up until dismissed.

- **Binary-stable.** The SDK only adds members. A shard declares the `apiVersion` it needs, and a panel with an older one refuses it with a clear message instead of crashing.
  - Interfaces a shard implements (`Shard`) get new members only with a body. The SDK compiles with Kotlin's `-jvm-default=no-compatibility`, so those bodies are real JVM default methods: a shard built against an older SDK never hits `AbstractMethodError`. Not `enable`: its compatibility bridges would put classes Android 10 verifies again at every start on the panel's start path ([art-start-path.md](../../research/art-start-path.md)). The `dev.glassworks.shard` plugin compiles every shard in the same mode, so no shard needs the `DefaultImpls` that mode leaves out (decided 2026-12-13).
  - Interfaces Core implements (`ShardContext` and the hosts) can grow freely, since a shard only calls them.
  - CI keeps the hello shard built against each released SDK and loads every one on the current panel. The SDK's public API is pinned with the binary-compatibility validator, like the libraries.
- **Not the pane API.** Panes keep `PaneContext`, which can change between releases. Shards only see the SDK, so we can keep changing Core without breaking them.
- **Vitro cards are separate.** Third-party Vitro cards (#940 part 2) are data and sandboxed JavaScript that HACS authors ship with their cards. They aren't shards, and a shard doesn't need to be installed for one to work.

## Installing, updating, removing

Manage has a **Shards** page, and the panel's settings have the same page ([parity](../../manage.md)). Both list the installed shards with their publisher, key and what they use, an On switch and Remove. Turning a shard on or off restarts the app, since a shard loads only at start; the question before it says so.

**Install and update are on Manage only (decided 2026-12-13).** They need a live-verified Home Assistant administrator, and the panel's own screen can't tell who is standing at it. Remove on the panel asks only for a confirmation; on Manage it needs a live-verified HA administrator and confirmation, with no on-panel code.

1. **Upload** a `.gwp`, or paste a link to one. That needs a live-verified HA administrator signed in on Manage (not exposed over `/manage/api/`).
2. The panel checks the signature, the `apiVersion` and the ABI. Then it shows what the shard **uses**, who **published** it, and their key, with one plain sentence: "A shard runs with the same access as Glassworks. Only install shards from people you trust."
3. The shard installs **off**. Turning it on starts it, and its entities appear on the panel's ESPHome device.
4. **Updates:** a shard installed from a link checks that link when Manage opens. An update installs only with the same key, and asks again if what it uses grows.
5. **Remove** stops the shard and deletes its files, settings and entities.

**Official shards from the catalog (#2483, decided 2026-12-14).** The app ships the official catalog ([`shards/catalog.json`](../../../shards/catalog.json), [releasing](../../releasing.md#3e-official-shards)). Under **Add a shard**, the Shards page lists each released official shard with what it uses and what this panel can do about it: install it, update it, nothing (it's installed), or why it can't run here (a newer Glassworks or Android, another processor, no microphone or speaker). The panel downloads the package from the shard's GitHub release itself, refuses any bytes but the catalog's (SHA-256 and size), then installs it as any package: signature and publisher key pin. In 1.2 the explicit **Install and enable** action starts a new official shard after the app restarts. An update preserves the existing on/off choice. Kiln offers compatible new official installs over USB during setup. Uploaded packages still install off. On Manage and the fleet API (`/manage/api/shards`), only catalog entries can be installed across panels from All panels; uploads and links stay Manage-UI-only on each panel. On the panel it asks only the question, as turning a shard on does: the pinned SHA-256 and Glassworks' key are the trust, and only catalog entries install this way.

**Updates of official shards (#4415, decided 2026-12-25).** An installed official shard doesn't wait for an app release. The app's own update check already lists the repo's releases, the shards' among them. When one is newer than the installed version and the catalog's, the panel downloads it once, verifies it as an install does (signature, the pinned key, which must be Glassworks', this panel, a newer version) and drops it. It keeps what the catalog would say of it, with the SHA-256 of the copy it checked. The Shards page then offers that version in place of the catalog's, and Home Assistant shows it in the shard's update entity. GitHub's list is only a hint, so someone who could change a release but doesn't have the key can't offer anything.

**Install** in Home Assistant needs no administrator and no code, as for the app's update: anyone who can control the panel's entities can press it. So a version that uses more than the installed one doesn't install that way; someone has to do it on the Shards page. Panels also refresh and cache the official entries (and their card artwork) from `https://www.glassworks.dev/shards/index.json` when checking updates or opening the Shards page, falling back to the catalog they ship offline—so newly published official shards appear without waiting for an app release, while every install still checks Glassworks' pinned key and package signature. Other authors' shards update on Manage as before. The Google Play build has no such entities and never fetches a remote catalog.

## Publishing official shards

Glassworks publishes some shards itself, starting with the [first shards](#the-first-shards). Authors sign with their own key on their own machine; Glassworks' shards are signed in a release workflow instead, the way frame bundles are (#1430):

- **One dedicated shard key**, a hybrid Ed25519 + SLH-DSA-SHA2-128s pair like any shard's. It's a separate key from the APK key and the frame bundle keys, so a leak of one doesn't sign the others' code. It lives only in the maintainer's offline backup and in the `SHARD_SIGNING_KEY` secret of a `shard-signing` GitHub environment. That environment admits only `main` and has a required reviewer ([releasing.md, 3d](../../releasing.md#3d-the-shard-signing-key-once)).
- **The workflow** (`shard-sign.yml`) runs only from its button, never on a pull request, and only for commits on `main`. It builds the shard from the repo with that key and checks that the package names a key panels trust. It publishes nothing: the signed `.gwp` is an artifact for the release. Without the secret it stops at its first step and says why.
- **Panels carry the public half** in [`OfficialShards`](../../../core/src/withShards/java/dev/glassworks/shards/OfficialShards.kt). A shard signed with it reads "From Glassworks" on the install screen and on the Shards page, on the panel and on Manage. It's pinned to that key like any shard, so an update from anyone else is refused.
- **Only the key counts.** A manifest's `publisher` is free text. A shard that names Glassworks without Glassworks' key says "not signed by Glassworks" beside its key, wherever its publisher is shown.
- **Rotating the key:** add the new public half and keep the old one, so shards the old key signed keep their mark. A shard is pinned to the key it was first installed with, so moving an official shard to a new key takes a remove and a reinstall on each panel. Rotate only if the key leaks.

## The first shards

1. **SIP intercom**, on [baresip](https://github.com/baresip/baresip) (BSD-3-Clause). It answers and places calls with a door station or another panel, and shows a call overlay. Video goes both ways with Android's own H.264 codecs ([`shards/intercom`](../../../shards/intercom)), and this panel's camera only when its owner turned it on for calls. It claims the microphone and the speaker from voice while a call is on, and shares the camera while its video goes out. HA starts and ends calls with ESPHome actions. This is the shard that proves the native path: baresip, re and a TLS library are built for both ABIs. We pick codecs with licenses we can ship (no GPL builds of FFmpeg).
2. **Photo screensaver** ([`shards/photos`](../../../shards/photos)), showing a clock over a folder in Home Assistant’s My media or an Immich album. A shard registers a view factory. Core chooses one, places its view below overlays, and calls the shard when it goes away. The screen policy still owns sleep. Core alone handles the panel’s sign-in for read-only photo access.
3. **Gestures** ([`shards/gestures`](../../../shards/gestures)): corner taps, holds and sequences and multi-finger touches that fire an event in Home Assistant, change the view or start Assist (#3919). Core recognizes them and never intercepts a touch.
4. **Now Playing** ([`shards/nowplaying`](../../../shards/nowplaying)), what a Home Assistant media player plays, full screen, while
   music plays. It uses a full screen and media players over the panel's ESPHome connection
   ([how](../../research/ha-esphome-media-players.md)). A dashboard card can show the same song, but can't take over the
   screen when music starts and give it back after, which is why it's a shard.
5. **Hello shard**, the template for authors: one entity, one setting, one overlay, words in two languages.

## How it gets built

| Step | What | Needs | Built |
|---|---|---|---|
| 1 | This page, and the Shards section in [principles.md](../../principles.md) | Maintainer OK | #2128 |
| 2 | `shard-sdk` and the `dev.glassworks.shard` Gradle plugin, plus the hello shard | 1 | #2154 |
| 3 | Core: the store, signature check, loader, entity namespace, sentinel | 2 | #2173, #2182, #2185 |
| 4 | Manage and panel Shards pages, with install, update, remove and the on-panel code | 3 | #2194, #2222 |
| 5 | Overlay and settings hosts; microphone claim in voice | 3 | #2193 |
| 6 | Photo screensaver shard | 4, 5 | #2217, #2218; Immich in #2302 |
| 7 | baresip spike for both ABIs, then the SIP intercom shard; S1 Plus and Shelly runs | 5 | #2191, #2216, #2245 (audio) |

For authors (#941): [Shard Studio](../../shards/studio.md), the [checks](../../shards/checks.md), the command line ([`packages/shard-cli`](../../../packages/shard-cli/README.md)) and the marketplace.

Since then: official shards signed by Glassworks (#2236, #2257), `Setting.Password` (#2279), the Google Play build
without a shard loader (#2314), and the official shards built into it (#2483). Before 1.2: the libraries' first release on Maven Central (#2366).

## The marketplace

Community shards are entries in [`marketplace/shards`](../../../marketplace/README.md), one JSON file each, and nothing else: their code and releases stay in their authors' repositories.

- **The entry repeats the package, and the package wins.** CI downloads each new or changed one, opens it as a panel does, runs [`shard-check`](../../../libs/shard-check/README.md) and compares every field. It runs none of the shard's code, and the job has no secrets.
- **A shard belongs to its key.** An update has to be signed by the key and come from the repository the entry already names. Panels pin the key too, so the list is never the only thing that stands between a panel and someone else's update.
- **The link stays, the version moves.** `glassworks.dev/shards/<id>.gwp` redirects to the release the entry names. A panel that installed from it finds updates with the check it has had since 1.2. That check is of the signature, the pinned key and the version, not the entry's SHA-256. If an author replaces a release's file after it was listed, panels get the new one, and the Monday run is what notices.
- **No new thing to trust.** The link is HTTPS, the package is signed and its key is pinned at install. What someone who broke into the site could do is offer a different new shard, with another key, on the install screen that shows the key. That's what pasting a link always risks.
- **Browsing on Manage (#941).** Manage's Shards page lists the community shards from `https://www.glassworks.dev/shards/index.json` (plus any custom static HTTPS catalogs an administrator adds), with search, category filters, compatibility checks, publisher/key/source/license metadata, and "Not reviewed by Glassworks." Selecting **Review and install** fetches the shard's link, checks that the downloaded package's key matches the catalog entry, and sends it through the same install screen and 6-digit on-panel confirmation code as a pasted link. Custom catalogs can only list community shards, never official shards. The Google Play build has none of this.

## Decided

- **Same process.** Shards run in the panel's process for 1.2 (2026-12-12). We revisit it if crash reports show shards taking panels down.
- **Shard settings as HA entities.** A shard may mark a setting `CONFIG`, under the same rule as panes: disabled by default unless it's worth automating (2026-12-12).
- **A shard's actions answer only the panel's Home Assistant, and don't count toward its entity cap** (2026-12-13). Core marks every action a shard adds auth-only, whatever the shard set: only the Home Assistant that holds the panel's API key, over the encrypted connection, can run one, since a shard's action can make the panel act (place a call). Home Assistant lists actions as actions, not on the device's page, so they don't count toward the five uncategorised entities a shard may add.
- **Secrets are sealed and write-only** (2026-12-13). A shard keeps passwords and keys in `ShardContext.secrets`, sealed with the panel's Keystore key, apart from its prefs, and removed with it (a first install also starts with none). A `Setting.SignIn` takes a user name and a password the way the camera's stream sign-in does: the panel and Manage say only whether one is set, Manage's API can't change it, and it's never an entity, in the diagnostics or in a log.
- **Android 8 and later only.** No shards on the legacy Android 6–7 build for now (2026-12-12). The manifest carries a `minSdk` from day one, so adding the legacy build later doesn't break any shard.
