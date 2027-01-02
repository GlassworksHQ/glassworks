# Shard SDK reference

<!-- Written by tools/shards/sdk_reference.py from the KDoc. Change the KDoc, then run it. -->

Everything a shard can call, for SDK `apiVersion` 2. SDK types are in `dev.glassworks.shard`, and entities in `dev.glassworks.esphome`. A panel gives a shard these, Kotlin's standard library, Java and Android, and nothing else.

Later SDKs only add: keep an `else` in every `when` over `ShardEvent`, `Setting` and the enums.

## Your shard

### Shard

A shard: an add-on a panel owner installs, which runs inside Glassworks. Implement it in the class your manifest's
`main` names, with a public no-argument constructor.

The panel makes one instance when the owner turns the shard on, calls `start`, and calls `stop` when they turn it
off, when the panel's device restarts, or before an update or removal. A stopped instance is never started again:
the next start gets a new one. A shard that throws from any of these is logged and skipped; the panel and the other
shards carry on.

**Binary stability.** Glassworks loads shards built against older SDKs. Members added to this interface in later
SDKs always have a body, compiled as a JVM default method, so a shard built today never meets an
`AbstractMethodError`.

```kotlin
interface Shard
```

- `fun start(context: ShardContext)`: Starts the shard with what the panel gives it. Called on the main thread; return quickly and do slow work on a thread of your own. `entities` is read after this returns.
- `fun stop()`: Stops the shard: release the speaker and microphone, dismiss overlays, end threads. Called on the main thread.
- `fun entities(): List<ApiEntity>`: The entities the shard adds to the panel's ESPHome device, which Home Assistant sees. Each object id must start with the shard's prefix, `shard_<id>_` (`ShardContext.objectId` makes one): the panel leaves out any other. Read after `start` and after each `ShardContext.entitiesChanged`. Their getters and setters run on the API's threads, so make them thread-safe.
- `fun onEvent(event: ShardEvent)`: Something happened on the panel (`ShardEvent`). Called on any thread. Ignore events you don't know.

### ShardContext

What the panel gives a running shard. The panel implements it, and `Shard.start` receives it.

It holds less than a shard could reach, on purpose: no Home Assistant token, no root, no other pane's settings. That
keeps shards simple and stable across Glassworks releases. It isn't a security boundary: a shard runs with the same
access as Glassworks itself.

Only the panel and shard-sdk-testing implement it, and later SDKs may add members here, abstract ones included. A shard
only calls them, so that never breaks one built against this SDK; don't implement this interface yourself.

```kotlin
interface ShardContext
```

- `val apiVersion: Int`: The SDK `apiVersion` this panel implements: at least the one in the shard's manifest.
- `val id: String`: The shard's id, from its manifest.
- `val appContext: Context`: The application context. Views a shard shows get an activity context of their own (`OverlayHost`, `Screensaver`).
- `val prefs: SharedPreferences`: The shard's own preferences file. Its settings' values live here too (`SettingsHost`). Removed with the shard.
- `val files: File`: The shard's own folder in the app's private storage, for its files and caches. Removed with the shard.
- `val secrets: SecretStore`: The shard's secrets, sealed with the panel's key and kept out of `prefs`. Removed with the shard.
- `val assets: ShardAssets`: The files the shard ships to read at run time, its package's `assets/` (`ShardAssets`).
- `val words: Words`: The shard's words, in the panel's language now (`ShardEvent.LanguageChanged` says when that changes).
- `val device: DeviceIdentity`: The panel's ESPHome device: its name, model and MAC address, as Home Assistant knows it.
- `val speaker: Claim`: The speaker: claim it to play over the panel's other audio, as voice and video do.
- `val microphone: Claim`: The microphone: claim it before you open it. Voice's wake word lets go while a shard holds it.
- `val camera: ShardCamera`: The camera: claim it, then analyze its frames (`ShardCamera`). Declare `camera` in your manifest's `uses`.
- `val theme: ShardTheme`: Panel type, colours, dimensions and ready-made views. Use on the main thread. The dark fallback is for test hosts. The panel always supplies the real theme.
- `val overlays: OverlayHost`: Overlays over the dashboard. They stay below voice, timers and the setup screens.
- `val fullScreen: FullScreenHost`: The whole screen, above the dashboard and the screensaver (`FullScreenHost`). Since `apiVersion` 2.
- `val mediaPlayers: MediaPlayers`: Home Assistant's media players: what they play, and play, pause and skip (`MediaPlayers`). Since `apiVersion` 2.
- `val volume: PanelVolume`: The panel's master volume. Changing it changes the panel's volume for everyone.
- `val panel: PanelControls`: The panel's own UI: its screen, voice, keys, dashboard and player (`PanelControls.listen`), and a few controls.
- `val peers: PeerDirectory`: This same shard's published `peer` value on the other Glassworks panels in this Home Assistant (`PeerDirectory`). The empty fallback is for test hosts, so a shard built against an older SDK still has a context to fake; the panel always supplies the real directory.
- `val screensaver: ScreensaverHost`: Offer an idle screen. The owner chooses whether to use it.
- `val settings: SettingsHost`: The shard's section in the panel's settings and on the Manage page.
- `val status: ShardStatus`: The shard's one status line on the Shards page, on the panel and on Manage. Cleared when the shard stops.
- `val diagnostics: ShardDiagnostics`: Structured, redacted diagnostics this shard contributes to the Manage API (`ShardDiagnostics`). Since `apiVersion` 2.
- `fun objectId(name: String): String`: An entity object id in this shard's namespace: `shard_<id>_<name>`. `name` is lowercase letters, digits and underscores.
- `fun entitiesChanged()`: The shard's `Shard.entities` changed: the panel reads them again and tells Home Assistant. Any thread.
- `fun publishStates()`: Some entity's state changed: the panel sends the states that did to Home Assistant. Any thread.
- `fun sendEvent(entity: EventEntity, type: String)`: Fires one of the shard's event entities with `type`, one of its event types. Any thread.

### ShardSdk

The SDK itself.

```kotlin
object ShardSdk
```

- `val API_VERSION: Int`: The `apiVersion` of the SDK the panel provides: at run time, the panel's own, not the one a shard was built against. Each SDK release that adds API raises it. A shard's manifest names the one it needs, and a panel whose SDK is older refuses to install it, with a clear message instead of a crash. In a running shard, `ShardContext.apiVersion` says the same. Not a `const`: a constant would be copied into each shard when it's built, and then say the shard's SDK.

## Events

### ShardEvent

Something on the panel a shard may react to, delivered to `Shard.onEvent` on any thread.

These are the SDK's own events, kept stable across Glassworks releases; the panel's internal events can change
without breaking shards. Later SDKs add new kinds, so ignore the ones you don't know.

```kotlin
abstract class ShardEvent
```

#### ShardEvent.ClaimHeld

Something else holds one of the panel's shared devices, or let it go: `held`.

- `Claim.Kind.SPEAKER`: voice, an announcement, a video or another shard holds the speaker. Go quiet while it's
  held, as the panel's own audio does.
- `Claim.Kind.MICROPHONE`: another shard holds the microphone, so your `ShardContext.microphone` claim would be
  refused until it's let go. Voice listening for its wake word doesn't count: it lets go when a shard asks.
- `Claim.Kind.CAMERA`: another shard holds the camera, so yours would be refused until it's let go. For the
  shard that holds it, `held` true means the camera stopped sending frames (another app took it, or it failed)
  while it keeps its claim, and false that they came back.

Your own claims don't raise it, but for the camera's frames stopping and coming back while you hold it.

```kotlin
class ClaimHeld(val claim: Claim.Kind, val held: Boolean) : ShardEvent()
```

- `claim`: Which device.
- `held`: Whether something else holds it now.

#### ShardEvent.VolumeGain

The panel's volume changed. Sent after `Shard.start` and on each change.

`gain` is for audio you play on Android's media stream: 1 while that stream carries the level, the level itself
(0 muted) on a device whose volume is fixed. `level` is the master level itself, for audio on another stream that
the panel's volume doesn't reach, such as a call's: scale it by `level` yourself.

```kotlin
class VolumeGain(val gain: Float, val level: Float) : ShardEvent()
```

- `gain`: The gain, 0 to 1, for audio on the media stream.
- `level`: The panel's master level, 0 to 1 (`PanelVolume.level`). 0 while the panel is muted.

#### ShardEvent.LanguageChanged

The panel's language changed: `ShardContext.words` now speaks `language`. Redraw what shows text.

```kotlin
class LanguageChanged(val language: String) : ShardEvent()
```

- `language`: The new language's tag, like `de` or `pt-BR`.

#### ShardEvent.SettingChanged

The owner, or Home Assistant through a `CONFIG` entity, changed one of your settings: its new value is in
`ShardContext.prefs` under `key`.

```kotlin
class SettingChanged(val key: String) : ShardEvent()
```

- `key`: The setting's key (`Setting.Switch.key` and the others).

#### ShardEvent.ButtonPressed

The owner pressed one of your `Setting.Button`s, on the panel or on the Manage page.

```kotlin
class ButtonPressed(val key: String) : ShardEvent()
```

- `key`: The button's key (`Setting.Button.key`).

#### ShardEvent.HomeAssistantConnected

Home Assistant connected to the panel's ESPHome device. `authenticated`: over the encrypted API with the key Home
Assistant provisioned, which proves it's that Home Assistant.

```kotlin
class HomeAssistantConnected(val authenticated: Boolean) : ShardEvent()
```

- `authenticated`: Whether the connection uses the provisioned API key.

#### ShardEvent.ScreenChanged

The screen turned on or off (`PanelEventKind.SCREEN`). A screen whose light went out to sleep counts as off.

```kotlin
class ScreenChanged(val isOn: Boolean) : ShardEvent()
```

- `isOn`: Whether the screen is on now.

#### ShardEvent.PresenceChanged

Someone came near the panel, or nobody is near any more (`PanelEventKind.PRESENCE`), as its presence sensor
says. Only on a panel that has one.

```kotlin
class PresenceChanged(val near: Boolean) : ShardEvent()
```

- `near`: Whether someone is near now.

#### ShardEvent.VoiceChanged

The panel's voice assistant changed what it's doing (`PanelEventKind.VOICE`).

```kotlin
class VoiceChanged(val state: VoiceState) : ShardEvent()
```

- `state`: What it does now.

#### ShardEvent.KeyPressed

Someone pressed one of the panel's keys (`PanelEventKind.KEYS`). The panel still does what the key does; this
only tells you. Keys are named as their Home Assistant events are: `button_1` to `button_4` and `screen` on the
Shelly Wall Display XL, `base_button_1` and on for an Aqara S1 Plus wall base's keys. Other panels have none.

```kotlin
class KeyPressed(val key: String, val press: KeyPress) : ShardEvent()
```

- `key`: Which key.
- `press`: How it was pressed.

#### ShardEvent.ViewChanged

The dashboard shows another view (`PanelEventKind.VIEW`): someone tapped to it, or something showed it
(`PanelControls.showView`). `path` is the dashboard and the view, such as `/lovelace/kitchen`: no address, no
query. Only dashboards' views; the panel says nothing while other pages show.

```kotlin
class ViewChanged(val path: String) : ShardEvent()
```

- `path`: The view's path.

#### ShardEvent.NowPlaying

What the panel's own player plays changed (`PanelEventKind.NOW_PLAYING`): music the panel plays itself (Music
Assistant, AirPlay) or Home Assistant's media player on the panel. The text is null where the player doesn't
know it.

```kotlin
class NowPlaying(val state: PlaybackState, val title: String?, val artist: String?, val album: String?) : ShardEvent()
```

- `state`: Playing, paused or nothing.
- `title`: The track's title.
- `artist`: Its artist.
- `album`: Its album.

#### ShardEvent.GestureMade

Someone made a deliberate gesture on the touchscreen (`PanelEventKind.GESTURES`). The dashboard got the touches
too; this only tells you. Not sent for the touch that wakes the screen or ends the screensaver, for one on
a shard's card, nor while setup, the settings menu, a pane's card or an urgent shard card is in front.

The first `PanelControls` control you use right after it, within two seconds, answers the person, so it doesn't
count toward that control's limit a minute.

```kotlin
class GestureMade(val gesture: TouchGesture) : ShardEvent()
```

- `gesture`: Which gesture.

### PanelEventKind

A kind of the panel's own events a shard can `PanelControls.listen` for. Later SDKs may add kinds.

```kotlin
enum class PanelEventKind
```

- `SCREEN`: `ShardEvent.ScreenChanged`.
- `PRESENCE`: `ShardEvent.PresenceChanged`, on a panel with a presence sensor.
- `VOICE`: `ShardEvent.VoiceChanged`.
- `KEYS`: `ShardEvent.KeyPressed`, on a panel with keys.
- `VIEW`: `ShardEvent.ViewChanged`.
- `NOW_PLAYING`: `ShardEvent.NowPlaying`.
- `GESTURES`: `ShardEvent.GestureMade`, on a panel with a touchscreen. Since `apiVersion` 2.

### KeyPress

How a key was pressed (`ShardEvent.KeyPressed`). Later SDKs may add kinds.

```kotlin
enum class KeyPress
```

- `SINGLE`: Once.
- `DOUBLE`: Twice in a row.
- `TRIPLE`: Three times in a row.
- `LONG`: Held.
- `RELEASE`: Let go after `LONG`, on keys that say so.

### VoiceState

What the panel's voice assistant is doing (`ShardEvent.VoiceChanged`). Later SDKs may add states.

```kotlin
enum class VoiceState
```

- `IDLE`: Nothing: waiting for its wake word or a tap, off, or after an error.
- `LISTENING`: Hearing the person.
- `THINKING`: Home Assistant works out the answer.
- `SPEAKING`: Saying the answer.

### PlaybackState

What the panel's own player does (`ShardEvent.NowPlaying`).

```kotlin
enum class PlaybackState
```

- `IDLE`: Nothing plays.
- `PLAYING`: Playing.
- `PAUSED`: Paused.

### TouchGesture

A deliberate touch gesture someone made on the panel's screen (`ShardEvent.GestureMade`). The panel recognizes it and
says which one it was, never where else the screen was touched. It only watches: the dashboard gets every touch too,
so what's under the fingers reacts as always.

Later SDKs may add kinds: keep an `else` branch in every `when` over them.

```kotlin
abstract class TouchGesture
```

#### TouchGesture.CornerTaps

Quick taps in one corner, `count` of them, at least two. Sent once the run of taps is over, a short pause after
the last one, so three taps are never two taps first. Never for `ScreenCorner.TOP_LEFT`: taps there open the
panel's settings.

```kotlin
class CornerTaps(val corner: ScreenCorner, val count: Int) : TouchGesture()
```

- `corner`: Which corner.
- `count`: How many taps, 2 or more.

#### TouchGesture.CornerHold

One finger pressed and held in a corner for about a second. Sent while it's still down.

```kotlin
class CornerHold(val corner: ScreenCorner) : TouchGesture()
```

- `corner`: Which corner.

#### TouchGesture.CornerSequence

Different corners tapped one after another. Sent at each tap from the second on, with the corners so far, oldest
first, at most the last eight: compare the last ones with the order you wait for. A tap in the same corner as the
one before, a touch anywhere else or a pause of over a second starts again.

```kotlin
class CornerSequence(val corners: List<ScreenCorner>) : TouchGesture()
```

- `corners`: The corners, oldest first; each differs from the one before it.

#### TouchGesture.FingerHold

Two or three fingers put down together, anywhere, and held still for about a second. Sent while they're down.

```kotlin
class FingerHold(val fingers: Int) : TouchGesture()
```

- `fingers`: How many fingers, 2 or 3.

#### TouchGesture.TwoFingerSwipe

Two fingers swiped quickly the same way, side by side: not a pinch, a turn or a slow drag.

```kotlin
class TwoFingerSwipe(val direction: SwipeDirection) : TouchGesture()
```

- `direction`: Which way the fingers went.

### ScreenCorner

A corner of the panel's screen, as the person sees it (`TouchGesture`). The same in every language.

```kotlin
enum class ScreenCorner
```

- `TOP_LEFT`: Top left. Five taps here open the panel's settings, so it has no `TouchGesture.CornerTaps`.
- `TOP_RIGHT`: Top right.
- `BOTTOM_LEFT`: Bottom left.
- `BOTTOM_RIGHT`: Bottom right.

### SwipeDirection

Which way fingers moved (`TouchGesture.TwoFingerSwipe`).

```kotlin
enum class SwipeDirection
```

- `LEFT`: To the left.
- `RIGHT`: To the right.
- `UP`: Up.
- `DOWN`: Down.

## Settings

### SettingsHost

The shard's section in the panel's settings, which the Manage page shows too. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

A section is data, not views, so a browser can draw it: a list of `Setting`s. The panel draws them, saves each
value in `ShardContext.prefs` under its key (a Boolean, String or Float), and sends `ShardEvent.SettingChanged`. A
setting may also be a `CONFIG` entity in Home Assistant (`SettingEntity`), which the panel makes and keeps in step.

```kotlin
interface SettingsHost
```

- `fun show(items: List<Setting>)`: Sets the section to `items`, in order, replacing what it showed. Any thread.
- `fun progress(key: String, fraction: Float?)`: How far the work a `Setting.Button` started has got, shown on its row until `finished`: `fraction` from 0 to 1, or null when there's no telling ("Working…"). `key` is the button's. Any thread. The panel shows it; a host that doesn't ignores it.
- `fun finished(key: String, result: String, ok: Boolean)`: The work a `Setting.Button` started is done: `result` is one line on its row saying how it went, in the shard's own words, `ok` false when it failed (the row shows it as a problem). It stays until the button is pressed again or the section is shown again without it. Any thread.

### Setting

One item of a shard's settings section (`SettingsHost.show`). Each one with a `key` holds a value in
`ShardContext.prefs` under that key; until the owner sets it, read it with its default.

A key is 1 to 32 lowercase letters, digits and underscores, starting with a letter, and unique in the section.

Each kind's constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end,
in a new constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).

```kotlin
abstract class Setting
```

- `fun list(prefs: SharedPreferences, key: String): List<String>`: The list under `key` in `prefs`, as an `EntityPicker` with `multiple` or a `TextList` saves it: a JSON array of strings. Empty when there's none, or when what's there isn't such an array; it never throws. A `TextList`'s default isn't saved: use it when `prefs` has no `key`.

#### Setting.Switch

An on/off switch. Its value is a Boolean.

```kotlin
class Switch(val key: String, val title: String, val detail: String, val default: Boolean, val entity: SettingEntity) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `default`: Its value until the owner sets it.
- `entity`: Whether it's also a Home Assistant entity.

#### Setting.Text

A line of text. Its value is a String.

```kotlin
class Text(val key: String, val title: String, val detail: String, val default: String, val entity: SettingEntity) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `default`: Its value until the owner sets it.
- `entity`: Whether it's also a Home Assistant entity.

#### Setting.Choice

One of a list of options. Its value is the chosen `Option.value`, a String.

```kotlin
class Choice(val key: String, val title: String, val detail: String, val options: List<Option>, val default: String, val entity: SettingEntity) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `options`: The options, in order; at least two, each value once.
- `default`: The value chosen until the owner chooses, one of `options`.
- `entity`: Whether it's also a Home Assistant entity.

#### Setting.Option

One option of a `Choice`.

```kotlin
class Option(val value: String, val label: String)
```

- `value`: What's saved when it's chosen. Stable: keep it when the label changes.
- `label`: What the owner sees.

#### Setting.Number

A number from `min` to `max` in steps of `step`, shown with `unit`. Its value is a Float.

```kotlin
class Number(val key: String, val title: String, val detail: String, val min: Float, val max: Float, val step: Float, val unit: String, val default: Float, val entity: SettingEntity) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `min`: The lowest value.
- `max`: The highest value.
- `step`: The step between values.
- `unit`: The unit shown after the value, like `s` or `%`, or "".
- `default`: Its value until the owner sets it.
- `entity`: Whether it's also a Home Assistant entity.

#### Setting.SignIn

A sign-in: a user name and a password, saved together (a SIP account's, a server's). The user name is a String in
`ShardContext.prefs` under `key`; the password is in `ShardContext.secrets` under `key`, never in the prefs.

The password is write-only: the panel and the Manage page say only whether one is set, and take a new one to
change it. No surface shows it again, and it's never an entity, in the diagnostics or in a log. Manage's API
can't change it either: only the panel's own settings and its Manage page can. Clearing the sign-in removes both.

```kotlin
class SignIn(val key: String, val title: String) : Setting()
```

- `key`: Its key in `ShardContext.prefs` (the user name) and `ShardContext.secrets` (the password).
- `title`: What it's called.

#### Setting.Password

A secret on its own, with no user name: an API key, a token. It's saved in `ShardContext.secrets` under `key`,
never in the prefs, and is write-only, as `SignIn`'s password is: the panel and the Manage page say only whether
one is set, and take a new one to change it. No surface shows it again, and it's never an entity, in the
diagnostics or in a log. Manage's API can't change it. Clearing it removes it.

```kotlin
class Password(val key: String, val title: String) : Setting()
```

- `key`: Its key in `ShardContext.secrets`.
- `title`: What it's called.

#### Setting.Button

A row with a button: a command, not a value. Pressing it sends `ShardEvent.ButtonPressed` with `key`; nothing
is saved, and it's never an entity. On the Manage page it runs only for a browser signed in with Home Assistant
(administrators), since a button may act on the panel; the panel's own menu doesn't ask.

```kotlin
class Button(val key: String, val title: String, val detail: String, val label: String) : Setting()
```

- `key`: Which button, in `ShardEvent.ButtonPressed`; unique in the section like any key.
- `title`: What the row is.
- `detail`: One line under the title, or "".
- `label`: The button's word, short: "Call", "Remove".

#### Setting.Note

A line of text with no value: an explanation, or a status.

```kotlin
class Note(val text: String) : Setting()
```

- `text`: What it says.

#### Setting.EntityPicker

One or more of Home Assistant's entities, picked from a list the panel reads from Home Assistant. With `multiple`
false its value is one entity id, a String; with `multiple` true it's a list of them, read with `list`. Until the
owner picks, there's none.

```kotlin
class EntityPicker(val key: String, val title: String, val detail: String, val domains: List<String>, val multiple: Boolean) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `domains`: The domains to offer, like `light` or `media_player`; empty for every entity.
- `multiple`: Whether the owner may pick more than one.

#### Setting.TextList

A list of short texts the owner adds to and removes from: names, addresses, words. Its value is a list, read with
`list`; the owner can't add the same text twice, or an empty one.

```kotlin
class TextList(val key: String, val title: String, val detail: String, val default: List<String>, val maxItems: Int) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `default`: The list until the owner changes it.
- `maxItems`: The most it may hold, from 1 to 100.

#### Setting.Color

A color, picked or typed as `#rrggbb`. Its value is an Int, `0xRRGGBB` (no alpha).

```kotlin
class Color(val key: String, val title: String, val detail: String, val default: Int) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `default`: Its value until the owner sets it, `0xRRGGBB`.

#### Setting.TimeOfDay

A time of day, picked in 15-minute steps. Its value is an Int, minutes after midnight, from 0 to 1439.

```kotlin
class TimeOfDay(val key: String, val title: String, val detail: String, val default: Int) : Setting()
```

- `key`: Its key in `ShardContext.prefs`.
- `title`: What it's called.
- `detail`: One line under the title, or "".
- `default`: Its value until the owner sets it, in minutes after midnight.

#### Setting.ShownWhen

`settings`, shown only while the setting under `key` has one of `values`: a `Switch`'s `"true"` or `"false"`, a
`Choice`'s option value, a `Text`'s text. Hidden, they keep their values. They're part of the section, so their keys
are unique in it with the rest; `key` is an earlier setting's.

```kotlin
class ShownWhen(val key: String, val values: List<String>, val settings: List<Setting>) : Setting()
```

- `key`: The key of the setting it follows.
- `values`: The values that show `settings`.
- `settings`: What it shows; no `ShownWhen` among them.

### SettingEntity

Whether a setting is also an entity in Home Assistant, under the device's Configuration, with the object id
`shard_<id>_<key>`. Panes follow the same rule: a setting is an entity disabled by default unless it's worth
automating.

```kotlin
enum class SettingEntity
```

- `NONE`: Only on the settings page.
- `DISABLED_BY_DEFAULT`: Also a `CONFIG` entity, which Home Assistant adds disabled; the owner can enable it.
- `ENABLED`: Also a `CONFIG` entity, enabled: for a setting people will want in automations.

## On the screen

### OverlayHost

Call on the main thread. Supply your own view, or let the panel draw text. The panel owns placement,
the shard name, close control and timing. A new overlay replaces this shard's previous one. A refusal
(rate limit or no screen) returns a dismissed handle.
Ordinary views and all text messages sit at the top right, clear of timers, live activities and
notifications when space allows. Allow 324 dp of content in a 360 dp card, less on narrow screens.
Up to 520 dp in both dimensions the card fills the width with 12 dp margins and 14 dp inner padding.
Prefer a flexible width and wrapping text. Tall content scrolls. A wider fixed-width child
in the Android view hierarchy makes the card scroll sideways. Handle overflow inside Compose
yourself because the host sees only the Compose root. Urgent custom views use the full screen.
The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface OverlayHost
```

- `fun show(view: View, options: OverlayOptions): Overlay`: Shows `view` above the dashboard and below voice, timers and setup.
- `fun showText(title: String, message: String, options: OverlayOptions): Overlay`: Shows a title and message in the panel's style. Always includes a close control on touch panels.

### OverlayOptions

How the panel presents an overlay.

Its constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end, in a new
constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).

```kotlin
class OverlayOptions(val timeoutMs: Long? = null, val urgent: Boolean = false, val wakeScreen: Boolean = false, val ownDismiss: Boolean = false, val onDismissed: () -> Unit = {})
```

- `timeoutMs`: Positive duration in milliseconds, capped at five minutes. Required unless urgent.
- `urgent`: A call or doorbell can interrupt Do not disturb and may omit the timeout.
- `wakeScreen`: Wake the screen when this overlay appears.
- `ownDismiss`: Hide Close on custom views that offer their own `Overlay.dismiss` action. Back still works.
- `onDismissed`: The latest callback runs once on the main thread, including on refusal, replacement and stop.

### Overlay

One overlay. Main thread.

```kotlin
interface Overlay
```

- `val isShowing: Boolean`: Whether the panel is showing it now. False while waiting for Do not disturb to end or for room on the screen.
- `fun update(view: View, options: OverlayOptions)`: Replaces content and options without extending a running deadline. Does nothing after dismissal.
- `fun dismiss()`: Takes it down. Does nothing once it's dismissed.

### ScreensaverHost

Offers an idle screen. The owner chooses one provider on the panel or Manage. The panel and shard-sdk-testing
implement it; later SDKs may add members, abstract ones included.

```kotlin
interface ScreensaverHost
```

- `fun register(screensaver: Screensaver)`: Register `screensaver` once, during `Shard.start`. Core calls it on the main thread only when it's selected and the panel is idle.

### Screensaver

A shard's idle screen (`ScreensaverHost.register`). Core calls it on the main thread. Later SDKs may add members
here, each with a default body, so a screensaver built against this SDK keeps working.

```kotlin
fun interface Screensaver
```

- `fun create(context: Context, media: HomeAssistantMedia): View`: A fresh full-screen view for the idle screen, made with the supplied activity `context`. Read pictures through `media`. Don't wake the display or keep it on. The first touch belongs to Core.
- `fun onHidden()`: The view left the screen, including when the shard stops. Cancel work and drop references to the view and its context here.

### FullScreenHost

The whole screen, for a shard that has something to show for a while (`ShardContext.fullScreen`), such as what's playing.
It covers the dashboard and the screensaver, and takes touches. Everything of the panel's stays above it: voice, timers,
notifications, setup, the settings menu, and shards' overlays.

It isn't a screensaver: it never waits for the panel to be idle, and it doesn't keep the screen awake
(`PanelControls.wakeScreen` does). When it goes, the panel is back where the time since the last touch says it should be:
the dashboard, or the owner's screensaver.

Main thread. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface FullScreenHost
```

- `val isShowing: Boolean`: Whether the shard's screen is up, also while something of the panel's covers it, or while the panel has no activity to show it in yet.
- `fun show(screen: FullScreen): Boolean`: Shows `screen`, in place of this shard's earlier one. False, and nothing changes, when another shard's is up, the shard stopped, or it asked too often: six a minute. Give people a way to close it: a button that calls `close`. Back closes it too.
- `fun close()`: Takes it down. Does nothing when none is up.

### FullScreen

What a shard shows full screen (`FullScreenHost.show`). The panel calls it on the main thread. Later SDKs may add members
here, each with a default body, so one built against this SDK keeps working.

```kotlin
interface FullScreen
```

- `fun create(context: Context): View`: A fresh view that fills the screen, made with the supplied activity `context`. Asked for again if Android makes the panel's activity again while the screen is up, after an `onHidden` for the earlier view.
- `fun onHidden()`: The view left the screen, for any reason. Cancel its work and drop references to it and its context here. Not called when no view was up, as when the shard closes it before the panel's activity is there: ask `FullScreenHost.isShowing`.
- `fun onDismissed()`: A person closed it with Back, after `onHidden`. Don't bring it straight back.

### ShardTheme

The panel's style for a shard's own views. Main thread. Colours are Android ARGB values. The panel and
shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface ShardTheme
```

- `val regular: Typeface`: Body type.
- `val medium: Typeface`: Button type.
- `val bold: Typeface`: Strong emphasis.
- `val textPrimary: Int`: Main text on the panel.
- `val textSecondary: Int`: Supporting text.
- `val surface: Int`: The overlay card's background.
- `val accent: Int`: Highlight for an active control.
- `val positive: Int`: A positive action such as Answer.
- `val negative: Int`: A negative action such as Decline.
- `val cornerRadiusPx: Float`: The overlay card's corner radius in pixels.
- `val buttonHeightPx: Int`: Height of a single-line panel button in pixels at the current font scale.
- `fun title(context: Context, text: String): TextView`: A light heading, like the title in `OverlayHost.showText`.
- `fun body(context: Context, text: String): TextView`: Supporting text, like the message in `OverlayHost.showText`.
- `fun button(context: Context, text: String, kind: ButtonKind): TextView`: A focusable panel button. Attach your own click listener.

### ButtonKind

The role of a `ShardTheme.button`.

```kotlin
enum class ButtonKind
```

- `PRIMARY`: The main action on the card.
- `POSITIVE`: Accept, for example Answer.
- `NEGATIVE`: Refuse or end, for example Decline.
- `QUIET`: A secondary action.

### ShardStatus

One short line about how the shard is doing, under its name on the Shards page, on the panel and on Manage
(`ShardContext.status`): "Connected to 2 panels", "Couldn't reach Immich". The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

Plain text in the shard's own words (`Words`), one line: a newline becomes a space, and a line longer than
`MAX_LENGTH` characters is cut with "…". The panel shows at most one change a second; a burst of changes shows the
last. It clears the line when the shard stops.

```kotlin
interface ShardStatus
```

- `fun show(text: String, state: State)`: Shows `text` as the shard's line, in `state`, in place of the one before. Safe from any thread.
- `fun clear()`: Takes the line away. Safe from any thread.
- `const val MAX_LENGTH: Int`: The longest line shown, in characters; a longer one is cut with "…".

#### ShardStatus.State

How the line reads: fine, busy, or something the owner may need to fix.

```kotlin
enum class State
```

- `OK`: It works: shown plainly.
- `WORKING`: It's busy connecting, loading or retrying: shown as in progress.
- `PROBLEM`: Something's wrong that the owner may fix (a password, an address): shown as a problem.

### ShardDiagnostics

Structured, redacted diagnostics a running shard contributes to the panel's diagnostics and Manage API
(`ShardContext.diagnostics`). The panel and shard-sdk-testing implement it; later SDKs may add members, abstract
ones included.

Keep snapshots small, machine-readable, and free of secrets or private content: never include passwords, tokens,
audio, images, raw SDP, or caller/user credentials. The panel also redacts and bounds every field before exposing
it, and clears the snapshot when the shard stops. Since `apiVersion` 2.

```kotlin
interface ShardDiagnostics
```

- `fun publish(snapshot: Snapshot)`: Replaces the shard's current diagnostic snapshot. Safe from any thread.
- `fun clear()`: Clears the shard's diagnostic snapshot. Safe from any thread.
- `const val MAX_SUMMARY_LENGTH: Int`: Maximum length of `Snapshot.summary`, in characters.
- `const val MAX_FIELDS: Int`: Maximum number of entries in `Snapshot.fields`.
- `const val MAX_KEY_LENGTH: Int`: Maximum length of each key in `Snapshot.fields`, in characters.
- `const val MAX_VALUE_LENGTH: Int`: Maximum length of each value in `Snapshot.fields`, in characters.

#### ShardDiagnostics.Snapshot

A shard's current diagnostic snapshot.

```kotlin
class Snapshot(val schemaVersion: Int, val state: ShardStatus.State, val summary: String, fields: Map<String, String>)
```

- `schemaVersion`: The shard's own schema version for `fields`, 1 or greater.
- `state`: Whether the shard is healthy (`ShardStatus.State.OK`), busy (`ShardStatus.State.WORKING`), or has a problem worth inspecting (`ShardStatus.State.PROBLEM`).
- `summary`: A short machine-readable status code or summary (for example `"registered"` or `"video_no_packets"`), at most `MAX_SUMMARY_LENGTH` characters.
- `fields`: Flat key-value diagnostic fields (at most `MAX_FIELDS` entries). Keys use lowercase letters, digits, underscores, dots, or hyphens; values are short scalar strings.
- `val fields: Map<String, String>`: Immutable copy of the diagnostic fields.

### PanelControls

The panel's own UI, for a shard: what it does (`listen` for the `ShardEvent`s it raises) and a few things a shard
may ask of it (`ShardContext.panel`). The panel implements it.

Controls move only the panel's own screen, never Home Assistant's state. Each returns false, and does nothing, when
the panel says no: the shard asked too often (each control has its own limit a minute), the panel can't do it now,
or something the person or Home Assistant put in front matters more (setup, the settings menu, an urgent card
that isn't yours, a screen Home Assistant turned off). The panel's log names the shard behind each one. Any thread.

A control that answers a person's gesture (`ShardEvent.GestureMade`) doesn't count toward its limit.

```kotlin
interface PanelControls
```

- `val roomLight: PanelLight?`: The panel's latest room light, or null without a light sensor. Reading it starts no listener. Use `context.panel.roomLight?.lux` for a screensaver's first frame. Since `apiVersion` 2.
- `fun listen(kinds: Set<PanelEventKind>)`: Asks for the panel's events of these `kinds`: from now on `Shard.onEvent` hears them, and the current value of each that has one right away (all but `PanelEventKind.KEYS` and `PanelEventKind.GESTURES`). Replaces the kinds asked for before; an empty set stops them. The panel does no work for a kind no shard listens to, so ask only for what you use.
- `fun wakeScreen(): Boolean`: Wakes the screen as a touch would, and keeps it on until `letScreenSleep`, until the shard stops, or for ten minutes, whichever comes first. False when a touch wouldn't wake it now either (Home Assistant turned the screen off), or when the panel says no. At most six a minute.
- `fun letScreenSleep()`: Lets go of `wakeScreen`: the screen sleeps when the panel's own idle timeout says so. It never turns it off.
- `fun showView(path: String): Boolean`: Shows a view of one of the dashboards in the panel's own Home Assistant, in place, like tapping a link to it: `path` is the dashboard and the view, such as `/lovelace/kitchen` or `/dashboard-hall/0`. Only dashboards: anything else (Home Assistant's settings, its developer tools, another site), a query, a fragment, `..` or an escaped character is refused. The panel's dashboard setting doesn't change: a reload shows it again. At most six a minute.
- `fun startVoiceTurn(): Boolean`: Starts a voice turn, as tapping the microphone does: Assist listens and the person sees it. False when voice is off or busy, the microphone is muted or held (by a shard too, this one included), or the panel says no. At most two a minute.

### PanelLight

One snapshot from the current run of the panel's light sensor. Both values are null before its first reading.

```kotlin
class PanelLight(val lux: Float?, val ageMillis: Long?)
```

- `lux`: Ambient light in lux. Zero means darkness.
- `ageMillis`: Milliseconds since the panel received the reading, including time asleep. A sensor that reports only changes can keep the same reading for hours in steady light.

## Sound, microphone and camera

### Claim

A claim on one of the panel's shared devices: the speaker, the microphone or the camera (`ShardContext.speaker`,
`ShardContext.microphone`, `ShardContext.camera`). The panel and shard-sdk-testing implement it; later SDKs may add
members, abstract ones included.

Holding the speaker quiets the panel's other audio, the way voice and video do. Holding the microphone makes voice's
wake word let go of it; open the microphone only while you hold it. Release a claim as soon as you're done, and
always in `Shard.stop`. Any thread.

```kotlin
interface Claim
```

- `val isHeld: Boolean`: Whether this shard holds the claim now.
- `fun take(): Boolean`: True once the shard holds the claim. Taking a claim you hold is a no-op that returns true. Take the microphone off the UI thread. A conversation refuses it immediately. Otherwise Core waits up to two seconds for voice to release its recorder. On false (busy, unavailable or timed out), nothing is queued and the shard must not open its recorder. The speaker isn't refused, even while a call or a conversation uses it. Before you start a sound, know whether something else holds it: `ShardEvent.ClaimHeld` says so, both ways.
- `fun release()`: Lets go of the claim. Releasing one you don't hold does nothing.

#### Claim.Kind

Which of the panel's shared devices a claim is on (`ShardEvent.ClaimHeld`). Later SDKs may add kinds: keep an
`else` branch in a `when` over it.

```kotlin
enum class Kind
```

- `SPEAKER`: The panel's speaker (`ShardContext.speaker`).
- `MICROPHONE`: The panel's microphone (`ShardContext.microphone`).
- `CAMERA`: The panel's camera (`ShardContext.camera`).

### PanelVolume

The panel's master volume (`ShardContext.volume`): the one level for everything the panel plays, the same one the
panel's Sound page, the Manage page and Home Assistant's speaker entity set. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

Changing it changes the panel's volume for everyone, not only your shard's sound: offer it where a person asked
for it (a call's volume buttons), never on your own. `ShardEvent.VolumeGain` tells you each change, from here or
elsewhere. Any thread.

```kotlin
interface PanelVolume
```

- `val level: Float`: The level, 0 to 1. 0 while the panel is muted.
- `fun set(level: Float)`: Sets the level, 0 to 1.
- `fun stepUp()`: One step up, as Home Assistant's volume button: a step of Android's media volume, or a tenth.
- `fun stepDown()`: One step down, as Home Assistant's volume button: a step of Android's media volume, or a tenth.

### ShardCamera

The panel's camera, as a claim (`ShardContext.camera`): take it, `analyze` its frames, and release it. The panel
implements it.

Only a shard whose manifest's `uses` lists `camera` can take it, only on a panel that has a camera, while Android
allows the panel to use it and the camera pane's privacy switch is off (`isAvailable`). One shard holds it at a
time. The panel's own uses of the camera (presence, Home Assistant's stills and stream) never lose it: they share
the same frames, which is why the rate a shard gets may drop while the panel streams to Home Assistant.

Take it off the UI thread: `take` opens the camera and waits for its first frame, up to ten seconds on a camera slow
to start. On false (unavailable, another shard holds it, or no frame came), nothing is queued. If the privacy switch
goes on while you hold it, frames stop at once and `ShardEvent.ClaimHeld` (held true) tells you, as when another app
takes the camera; the indicator goes off. You keep the claim: when privacy goes off, frames come back without another
`take`, and `ClaimHeld` (held false) says so. While a shard analyzes frames, the panel
counts them as frames leaving it: its privacy indicator shows, as for a stream. Nothing is recorded to disk by the
panel. Release it as soon as you're done, and always in `Shard.stop`.

```kotlin
interface ShardCamera : Claim
```

- `val isAvailable: Boolean`: Whether `take` can succeed now: the shard declares the camera, the panel has one and may use it. Any thread.
- `fun analyze(maxFps: Float, analyzer: CameraAnalyzer?)`: Frames to `analyzer`, at most `maxFps` a second, while the shard holds the camera; null stops them. Replaces the analyzer and rate set before. Frames are YUV_420_888 at a size the panel chooses, upright after `CameraFrame.rotationDegrees`, and come on a thread of the panel's own, one at a time: while `analyzer` works on one, newer ones replace each other and only the newest waits. Once you release the camera no new frame reaches `analyzer`, and `release` returns after one it was working on finishes, waiting up to a second (not when called from `analyzer` itself). Any thread.

### CameraAnalyzer

Gets the camera's frames (`ShardCamera.analyze`).

```kotlin
fun interface CameraAnalyzer
```

- `fun analyze(frame: CameraFrame)`: One frame, valid only until this returns: copy what you keep. Called on the panel's camera thread for shards.

### CameraFrame

A YUV_420_888 frame from the panel's camera, valid only during `CameraAnalyzer.analyze`.

```kotlin
interface CameraFrame
```

- `val width: Int`: Its width in pixels.
- `val height: Int`: Its height in pixels.
- `val rotationDegrees: Int`: How far to turn it clockwise to show it upright on the panel: 0, 90, 180 or 270.
- `val timestampNanos: Long`: When the camera took it, on `SystemClock.elapsedRealtimeNanos`'s clock.
- `val planes: List<CameraPlane>`: Its planes: Y, then U, then V.

### CameraPlane

One plane of a `CameraFrame`.

```kotlin
interface CameraPlane
```

- `val buffer: ByteBuffer`: The plane's bytes, read-only, from position 0.
- `val rowStride: Int`: Bytes from one row's start to the next's.
- `val pixelStride: Int`: Bytes from one pixel to the next in a row: 1 for Y, 1 or 2 for U and V.

## Words, files and secrets

### Words

A shard's words in the panel's language, from its `words/<lang>.json` catalogs (the format every Glassworks catalog
uses, docs/i18n.md). The panel implements it, with the same formatter its panes use.

```kotlin
words("hello.waves", "count" to 3)    // "3 waves" in English, "3-mal gewinkt" in German
```

A key the language lacks falls back to English; a key English lacks comes back as the key itself.
The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface Words
```

- `val language: String`: The language the words are in now, like `en` or `pt-BR`.
- `operator fun invoke(key: String, vararg args: Pair<String, Any?>): String`: The message for `key`, with `args` filled in: `{name}`, `{n, number}`, plurals and selects. Any thread.

### ShardAssets

The files a shard ships to read at run time: images, sounds, data (`ShardContext.assets`). They're the package's
`assets/` folder, which the build fills from the module's `src/main/shard/assets`, up to 16 MB in all. The panel and
shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

A path is relative to that folder, like `images/wave.png`: folders and a name of letters, digits, `.`, `_` and `-`,
none starting with `.` or `-`, joined by `/`, at most 8 deep and 200 characters. They're read-only, and the same for
every panel: keep what changes in `ShardContext.files`. Any thread.

```kotlin
interface ShardAssets
```

- `fun list(dir: String): List<String>`: The names of the files and folders directly in folder `dir`, sorted; `""` is the top. Empty when there's no such folder.
- `fun open(path: String): InputStream`: The file at `path`, to read and close. Throws `FileNotFoundException` when there's none, or when `path` isn't one an asset can have.

### SecretStore

The shard's secrets: passwords, tokens and keys, by key (`ShardContext.secrets`). The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

The panel seals each value with its Android Keystore key before it touches storage, so a copy of the panel's files
holds no secret, and it keeps them apart from `ShardContext.prefs`. They're removed with the shard. A
`Setting.SignIn`'s password lives here, under the setting's key.

Never log a secret, never put one in an entity's state, and never show it again once it's typed: a password field
starts empty. Any thread.

```kotlin
interface SecretStore
```

- `fun get(key: String): String?`: The secret under `key`, or null when there's none, or when the panel can't open it now.
- `fun put(key: String, value: String): Boolean`: Stores `value` under `key`, replacing what was there. False when the panel can't seal it now (its key store is out): nothing is stored then, and the old value, if any, stays.
- `fun remove(key: String)`: Removes the secret under `key`. Removing one that isn't there does nothing.

## Home Assistant and other panels

### HomeAssistantMedia

Read-only access to Home Assistant's media, for screensavers. Core authenticates, browses and downloads from Home
Assistant. No sign-in, tokens or download URLs cross into the shard. Requires network in the manifest.
Both calls are for a worker thread while visible. Core allows twelve operations per minute per shard.
The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface HomeAssistantMedia
```

- `fun list(folderId: String): List<HomeAssistantImage>`: Images directly inside `folderId`, a media-source ID such as `media-source://media_source/local/Trips`. Empty selects My media. A new listing replaces the previous one. An unavailable source returns an empty list.
- `fun copy(id: String, destination: OutputStream): Boolean`: Fetch one listed image by its `HomeAssistantImage.id`. The caller owns `destination`. Core caps each image at 20 MiB. On false discard any partial output. Downsample the original to fit the screen before drawing.

### HomeAssistantImage

An image from `HomeAssistantMedia.list`.

```kotlin
class HomeAssistantImage(val id: String, val title: String)
```

- `id`: Opaque handle valid only for the current listing.
- `title`: Display name supplied by Home Assistant or the image file name. Empty when neither is a plain name.

### MediaPlayers

Home Assistant's media players, for a shard (`ShardContext.mediaPlayers`): what one plays, its artwork, and its
play, pause, skip and seek. Nothing else of Home Assistant's. The panel implements it over its ESPHome connection.

Follow only players the owner picked, with a `Setting.EntityPicker` for `media_player`. The panel does no work for one
nobody follows. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

```kotlin
interface MediaPlayers
```

- `fun follow(entityId: String, onChange: (MediaPlayerState) -> Unit): MediaPlayer`: Follows the player `entityId`, such as `media_player.kitchen`, until `MediaPlayer.close` or the shard's stop. `onChange` runs on the main thread with the player's state, once it's known and on every change. A state that only moved on in time isn't a change: read `MediaPlayerState.positionMs` when you draw it. Main thread. @throws IllegalArgumentException when `entityId` isn't a media player's, or the shard follows eight already. @throws IllegalStateException off the main thread, or after the shard stopped.

### MediaPlayer

A media player a shard follows (`MediaPlayers.follow`). The panel and shard-sdk-testing implement it.

```kotlin
interface MediaPlayer : AutoCloseable
```

- `val entityId: String`: Its entity id.
- `val state: MediaPlayerState`: Its state now: `MediaPlayback.UNAVAILABLE` with no text until Home Assistant answers, or while the panel isn't connected to it.
- `fun send(command: MediaCommand, done: (MediaCommandResult) -> Unit)`: Has Home Assistant do `command`. `done` runs once on the main thread with how it went. Send only what a person asked for, by touching something. After `close` it's `MediaCommandResult.NOT_CONNECTED`. Any thread.
- `fun seek(positionMs: Long, done: (MediaCommandResult) -> Unit)`: Plays on from `positionMs`, as `send` does. Only for a player whose `MediaPlayerState.canSeek` is true.
- `fun copyArtwork(artwork: String, destination: OutputStream): Boolean`: Writes the picture named `artwork` (`MediaPlayerState.artwork`) to `destination`, which you own. False when it isn't the player's picture any more, or couldn't be fetched: discard any partial output. The panel fetches it from its own Home Assistant only, caps it at 20 MiB, and allows 20 a minute per shard. Downsample it when you decode. For a worker thread.

### MediaPlayerState

A media player's state. Text is null where the player doesn't say.

Its constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end, in a new
constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).

```kotlin
class MediaPlayerState(val playback: MediaPlayback, val name: String? = null, val title: String? = null, val artist: String? = null, val album: String? = null, val contentType: String? = null, val artwork: String? = null, val durationMs: Long? = null, val positionAtMs: Long? = null, val positionTimeMs: Long = 0, val commands: Set<MediaCommand> = emptySet(), val canSeek: Boolean = false)
```

- `playback`: Playing, paused and so on.
- `name`: What the owner calls the player, such as "Kitchen speaker".
- `title`: The track's title.
- `artist`: Its artist.
- `album`: Its album.
- `contentType`: Home Assistant's word for what it plays, such as `music`, `tvshow` or `movie`.
- `artwork`: Names the picture of what it plays, for `MediaPlayer.copyArtwork`; another name is another picture.
- `durationMs`: How long the track is.
- `positionAtMs`: Where it was in the track at `positionTimeMs`; null when the player doesn't say.
- `positionTimeMs`: When it was at `positionAtMs`, in `SystemClock.elapsedRealtime`'s time.
- `commands`: What the player can do now.
- `canSeek`: Whether `MediaPlayer.seek` works.
- `fun positionMs(now: Long = SystemClock.elapsedRealtime()): Long?`: Where it is in the track at `now`, in `SystemClock.elapsedRealtime`'s time: it moves on by itself while the player plays, and never passes the end. Null when the player doesn't say.

### MediaPlayback

What a media player does (`MediaPlayerState.playback`). Later SDKs may add values.

```kotlin
enum class MediaPlayback
```

- `PLAYING`: Playing.
- `BUFFERING`: Waiting for more of what it plays.
- `PAUSED`: Paused.
- `IDLE`: On, and playing nothing.
- `OFF`: Off, or in standby.
- `UNAVAILABLE`: Unknown: Home Assistant can't reach it, or the panel can't reach Home Assistant.

### MediaCommand

Something a person asks of a media player (`MediaPlayer.send`). Later SDKs may add commands.

```kotlin
enum class MediaCommand
```

- `PLAY`: Play on.
- `PAUSE`: Pause.
- `NEXT`: The next track.
- `PREVIOUS`: The previous track, or the start of this one, as the player decides.

### MediaCommandResult

How a command went (`MediaPlayer.send`). Later SDKs may add values.

```kotlin
enum class MediaCommandResult
```

- `DONE`: Home Assistant did it.
- `FAILED`: Home Assistant tried, and it failed.
- `NO_ANSWER`: Home Assistant didn't answer in time. Usually it doesn't let the panel perform actions: the owner turns on "Allow the device to perform Home Assistant actions" in the panel's options under Settings, Devices & services, ESPHome.
- `NOT_CONNECTED`: The panel isn't connected to Home Assistant.

### PeerDirectory

This same shard's published peer value on the other Glassworks panels in this Home Assistant
(`ShardContext.peers`), and nothing else. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.

Publish yours as an enabled text sensor entity whose state starts with `prefix` (`<your shard id>-peer/`), at most
255 characters (Home Assistant's limit for a state). Each other panel running the same shard does the same, and
`list` gives the current states of the Home Assistant sensors **from ESPHome devices** whose state starts with that
prefix: yours among them, so tell yours apart by what you put in it. Sensors from any other integration never count,
so another integration can't pose as a panel. The panel
reads them through its own Home Assistant sign-in, so they're as trustworthy as that Home Assistant; it never reads
any other state for you, and a panel not signed in to Home Assistant lists none. A panel that's off, or whose shard
stopped, drops out once Home Assistant shows its entity as unavailable. Ask again when you need it fresh (once a
minute, and on `ShardEvent.HomeAssistantConnected`): the panel allows 12 asks a minute. Off the main thread: `list`
asks Home Assistant.

```kotlin
interface PeerDirectory
```

- `val prefix: String`: What a published value must start with: `<your shard id>-peer/`.
- `fun list(): List<Peer>`: The published values, now: each starts with `prefix`. Empty when there are none, or when the panel isn't signed in to Home Assistant at all. @throws java.io.IOException when Home Assistant couldn't be asked just now (no answer, a read that failed, asked too often). Keep what you last read then: a moment's outage isn't "no panels". @throws IllegalStateException on the main thread.

### Peer

One published value (`PeerDirectory.list`).

```kotlin
class Peer(val value: String)
```

- `value`: The state of the panel's peer entity, as that panel published it, starting with `PeerDirectory.prefix`.

## Entities and actions

What `Shard.entities()` returns. Make every object id with `context.objectId("name")`. A panel takes at most five entities without a category; actions don't count.

### DeviceIdentity

Who the device is: what `HelloResponse`, `DeviceInfoResponse` and the mDNS record report. Home
Assistant shows these on its device page.

```kotlin
data class DeviceIdentity(val name: String, val friendlyName: String, val macAddress: String, val esphomeVersion: String, val compilationTime: String, val manufacturer: String, val model: String, val voiceFeatures: Int, val webserverPort: Int = 0, val projectName: String = "", val projectVersion: String = "")
```

- `name`: The ESPHome node name, hostname-style, such as `aqara-s1-plus-a1b2c3`.
- `friendlyName`: The name Home Assistant shows, such as `Aqara S1 Plus`.
- `macAddress`: `AA:BB:CC:DD:EE:FF`. Home Assistant derives the config entry's unique id from it, so keep it stable.
- `esphomeVersion`: The ESPHome version the device claims, such as `2026.10.2`. Home Assistant checks it for features, so claim one it supports.
- `compilationTime`: When the firmware was built, as text.
- `manufacturer`: Shown as the device's manufacturer.
- `model`: Shown as the device's model.
- `voiceFeatures`: `VoiceFeature` flags, or 0 for no voice assistant.
- `webserverPort`: The port of the device's own web page, or 0 for none. Home Assistant then links the device page's "Visit" to `http://<host>:<port>` (`configuration_url`, components/esphome/manager.py).
- `projectName`: The project the device's software belongs to, as `author.project`, or "" for none. Home Assistant then shows the two parts as the manufacturer and the model, instead of `manufacturer` and `model`. See `hasProject`.
- `projectVersion`: The project's version. Home Assistant then shows it as the firmware version, with `esphomeVersion` behind it, instead of `compilationTime`.
- `val macHex: String`: Lowercase hex without separators, as in ESPHome's mDNS `mac` TXT and Noise ServerHello.
- `val hasProject: Boolean`: Whether the project is announced, in `DeviceInfoResponse` and over mDNS: both the name and the version are set, each at most 127 bytes (ESPHome's limit), and the name is `author.project`. Home Assistant takes the name apart at the dot and fails to set up a device whose name has none (components/esphome/manager.py), so any other name is left out.

### ApiEntity

One entity exposed over the native API. Field numbers for each `ListEntities*Response`,
`*StateResponse` and `*CommandRequest` come from aioesphomeapi `api.proto`.

Home Assistant names entities `<device name> <entity name>` (has_entity_name). It makes an entity id
once, when it first sees the entity: up to HA 2025.11 from the node name (`aqara-s1-plus-a1b2c3` +
"Screen" → `light.aqara_s1_plus_a1b2c3_screen`), from 2025.12 from the device's name as HA shows it
("Aqara S1 Plus" + "Screen" → `light.aqara_s1_plus_screen`; 2026.8+ may put the area first). Renaming the device
later never changes it. The unique id is
`<mac>/<device_id>/<domain>/<name>` (aioesphomeapi `build_unique_id` v3); `object_id` is the
ESPHome-style snake_case name, and the key is FNV-1a of `object_id` so it never changes.

Getters/setters run on API connection threads: implementations must be thread-safe.

The library ships the common entity types. For another one, subclass this and write its messages
with `ProtoWriter`, using the field numbers from api.proto.

```kotlin
abstract class ApiEntity(val objectId: String, val name: String, val icon: String = "", val category: EntityCategory = EntityCategory.NONE, val disabledByDefault: Boolean = false)
```

- `objectId`: The snake_case id, unique on the device. Home Assistant's unique id and the `key` come from it, so never change it.
- `name`: The name Home Assistant shows after the device's name, such as `Screen`.
- `icon`: An `mdi:` icon, or "" for the default of the entity's type.
- `category`: Where Home Assistant lists it.
- `disabledByDefault`: Home Assistant adds it disabled; the user can enable it.
- `val key: Int`: The entity's key in the protocol: FNV-1a of `objectId`.
- `var authOnly: Boolean`: Commands only from an authenticated connection (Noise with the provisioned key): for actions that must not come from anyone on the LAN while the panel is unprovisioned (plaintext or zero-PSK API), e.g. flashing the radio.
- `abstract val listType: Int`: The `Msg` id of its `ListEntities*Response`.
- `open val stateType: Int`: The `Msg` id of its `*StateResponse`, or 0 for an entity without state.
- `open val commandType: Int`: The `Msg` id of its `*CommandRequest`, or 0 for an entity Home Assistant can't control.
- `abstract fun info(): ProtoWriter`: Its `ListEntities*Response`: what Home Assistant learns about it once per connection.
- `open fun state(): ProtoWriter?`: Its `*StateResponse` now, or null for none. The server sends it when a client subscribes, and after `ApiServer.publishStates` when it changed.
- `open fun shownState(): String?`: The state as Home Assistant shows it, for a device's own screens: `51.5 °C`, `On`, the text. Null when it has none now (unknown), or when the entity has no state (a button, an event).
- `open fun command(msg: ProtoMessage)`: Handles its `*CommandRequest` from Home Assistant. Ignores it by default.

### EntityCategory

`EntityCategory` (api.proto): where Home Assistant lists an entity on the device page.

```kotlin
enum class EntityCategory(val value: Int)
```

- `value`: The wire value, for an `ApiEntity.info` written by hand.
- `NONE`: A main control or sensor.
- `CONFIG`: A setting of the device, under Configuration.
- `DIAGNOSTIC`: Information about the device, under Diagnostic.

### ButtonEntity

A button (`button`): Home Assistant presses it; it has no state.

The common parameters are `ApiEntity`'s.

```kotlin
class ButtonEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, deviceClass: String = "", press: () -> Unit) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `deviceClass`: Home Assistant's button device class (`restart`, `update`, `identify`), or "".
- `press`: Called on each press.

### SwitchEntity

A switch (`switch`): on or off, set from Home Assistant.

The common parameters are `ApiEntity`'s.

```kotlin
class SwitchEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, deviceClass: String = "", get: () -> Boolean, set: (Boolean) -> Unit) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `deviceClass`: Home Assistant's switch device class (`switch`, `outlet`), or "".
- `get`: The state now.
- `set`: Called when Home Assistant turns it on or off.

### NumberEntity

A number (`number`): a value Home Assistant sets, from `min` to `max` in steps of `step`.

The common parameters are `ApiEntity`'s.

```kotlin
class NumberEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.CONFIG, disabledByDefault: Boolean = false, min: Float, max: Float, step: Float, unit: String = "", mode: Int = 0, deviceClass: String = "", get: () -> Float?, set: (Float) -> Unit) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `min`: The lowest value.
- `max`: The highest value.
- `step`: The step between values; the decimals shown follow it.
- `unit`: The unit Home Assistant shows, or "".
- `mode`: `NumberMode`: 0 auto, 1 box, 2 slider.
- `deviceClass`: Home Assistant's number device class, or "".
- `get`: The value now, or null (or NaN) for unknown.
- `set`: Called with the value Home Assistant set, clamped to `min`..`max`.

### SelectEntity

A select (`select`): one of `options`, chosen in Home Assistant.

The common parameters are `ApiEntity`'s.

```kotlin
class SelectEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.CONFIG, disabledByDefault: Boolean = false, options: List<String>, get: () -> String?, set: (String) -> Unit) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `get`: The option now, or null for unknown. A value outside `options` counts as unknown.
- `set`: Called with the option Home Assistant chose, always one of `options`.

### TextEntity

A text (`text`): a string Home Assistant sets.

The common parameters are `ApiEntity`'s.

```kotlin
class TextEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.CONFIG, disabledByDefault: Boolean = false, minLength: Int = 0, maxLength: Int = 255, pattern: String = "", mode: Int = 0, get: () -> String?, set: (String) -> Unit) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `minLength`: The shortest text Home Assistant may set.
- `maxLength`: The longest text Home Assistant may set.
- `pattern`: A regular expression the text must match, or "" for any.
- `mode`: ESPHome's `TextMode`: 0 text, 1 password (Home Assistant masks the field, and `shownState` shows dots).
- `get`: The text now, or null for unknown.
- `set`: Called with a text that fits the limits; others are dropped.

### SensorEntity

A sensor (`sensor`): a number, read-only.

The common parameters are `ApiEntity`'s.

```kotlin
class SensorEntity(objectId: String, name: String, icon: String = "", unit: String = "", accuracy: Int = 0, deviceClass: String = "", stateClass: Int = 1, category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, get: () -> Float?) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `unit`: The unit Home Assistant shows, such as `°C`, or "".
- `accuracy`: The decimals to show.
- `deviceClass`: Home Assistant's sensor device class, such as `temperature`, or "". With `timestamp`, the value is Unix seconds.
- `stateClass`: `SensorStateClass`: 0 none, 1 measurement, 2 total_increasing, 3 total.
- `get`: The value now, or null (or NaN) for unknown.

### BinarySensorEntity

A binary sensor (`binary_sensor`): on or off, read-only.

The common parameters are `ApiEntity`'s.

```kotlin
class BinarySensorEntity(objectId: String, name: String, icon: String = "", deviceClass: String = "", category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, get: () -> Boolean?) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `deviceClass`: Home Assistant's binary sensor device class, such as `occupancy`, or "".
- `get`: The state now: true is on, null is unknown.

### TextSensorEntity

A text sensor (`sensor` with text): read-only text.

The common parameters are `ApiEntity`'s.

```kotlin
class TextSensorEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, get: () -> String?) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `get`: The text now, or null for unknown.

### EventEntity

An event entity (`ListEntitiesEventResponse` 107 / `EventResponse` 108). Events have no state:
nothing is sent on subscribe; `ApiServer.sendEvent` pushes one `EventResponse` per occurrence and
Home Assistant fires `event_type` (which must be one of `eventTypes`).

The common parameters are `ApiEntity`'s.

```kotlin
class EventEntity(objectId: String, name: String, icon: String = "", category: EntityCategory = EntityCategory.NONE, disabledByDefault: Boolean = false, deviceClass: String = "", val eventTypes: List<String>) : ApiEntity(objectId, name, icon, category, disabledByDefault)
```

- `deviceClass`: Home Assistant's event device class (`button`, `doorbell`, `motion`), or "".
- `eventTypes`: Every event type it can fire.

### ApiAction

A user-defined action (an ESPHome `api: actions:` entry). Home Assistant registers it as
`esphome.<node name, '-' → '_'>_<name>` and calls it with every argument in `args`.

`run` gets each call on the server's action thread, one call at a time, in the order they
arrived. It returns a JSON object as text, which Home Assistant gets back when `supportsResponse`
is `ActionResponse.OPTIONAL` or `ActionResponse.ONLY`, or null for none. To fail the call, throw:
Home Assistant shows the exception's message (for every `supportsResponse` except NONE).

Wire format: `ListEntitiesServicesResponse` (41), `ExecuteServiceRequest` (42) and
`ExecuteServiceResponse` (131) in aioesphomeapi 46.25.0's api.proto. The key is FNV-1a of `name`, like
this library's other entities. ESPHome itself hashes user services with FNV-1; that doesn't matter
because Home Assistant echoes back whatever key the device reports.

```kotlin
class ApiAction(name: String, val args: List<ActionArg> = emptyList(), val supportsResponse: ActionResponse = ActionResponse.NONE, val description: String? = null, run: (ActionCall) -> String?) : ApiEntity(name, name)
```

- `name`: The action's name, lowercase snake_case. It is also the entity's object id.
- `args`: The arguments Home Assistant passes, all required.
- `supportsResponse`: Whether Home Assistant waits for the result, and gets the JSON.
- `description`: What the action does, shown in Home Assistant's action picker. Not sent when null or empty.
- `run`: The handler. Returns JSON text or null; throws to fail the call.
- `fun invoke(call: ActionCall): String?`: Runs the handler on `call`, as a call from Home Assistant would: for a host that publishes its own action in front of this one (Glassworks wraps each shard's, so a shard can't change who may run it). Throws what it throws.

### ActionArg

One argument of an `ApiAction`. Home Assistant makes every argument required.

```kotlin
data class ActionArg(val name: String, val type: ActionArgType, val description: String? = null, val example: String? = null)
```

- `name`: The argument's name in Home Assistant's action call, and in `ActionCall.args`.
- `type`: What the value is.
- `description`: What the argument is for, shown in Home Assistant's action picker. Not sent when null or empty.
- `example`: An example value, shown in Home Assistant's action picker. Not sent when null or empty.

### ActionArgType

`ServiceArgType` (api.proto): the type of one action argument. It decides which `ActionCall` getter
reads the argument: `BOOL` with `ActionCall.bool`, `INT_ARRAY` with `ActionCall.ints`, and so on.

```kotlin
enum class ActionArgType
```

- `BOOL`: `true` or `false`.
- `INT`: A 32-bit integer.
- `FLOAT`: A 32-bit float.
- `STRING`: Text.
- `BOOL_ARRAY`: A list of booleans.
- `INT_ARRAY`: A list of 32-bit integers.
- `FLOAT_ARRAY`: A list of 32-bit floats.
- `STRING_ARRAY`: A list of strings.

### ActionResponse

`SupportsResponseType` (api.proto): whether Home Assistant waits for the action's result.
`NONE` fires and forgets. `STATUS` waits for success or the error. `OPTIONAL` also returns the
action's JSON when the caller asks for it (`response_variable`), and `ONLY` always does.

```kotlin
enum class ActionResponse
```

- `NONE`: Home Assistant doesn't wait: no result, and a failure goes unseen.
- `OPTIONAL`: Home Assistant waits, and returns the handler's JSON only when the caller asks for it.
- `ONLY`: Home Assistant waits and always returns the handler's JSON.
- `STATUS`: Home Assistant waits for success or the error message, without data.

### ActionCall

One call of an `ApiAction`, with the arguments by name. A value is a `Boolean`, `Int`, `Float`,
`String` or a `List` of one of them, as the argument's `ActionArgType` says. The server makes these;
a test can make one to call a handler directly.

The getters throw `IllegalArgumentException` when the action has no argument by that name, or it
has another type.

```kotlin
class ActionCall(val action: ApiAction, val args: Map<String, Any>, val returnResponse: Boolean)
```

- `action`: The action that was called.
- `args`: The arguments, by name.
- `returnResponse`: Home Assistant wants the JSON the handler returns.
- `fun bool(name: String): Boolean`: The `ActionArgType.BOOL` argument `name`.
- `fun int(name: String): Int`: The `ActionArgType.INT` argument `name`.
- `fun float(name: String): Float`: The `ActionArgType.FLOAT` argument `name`.
- `fun string(name: String): String`: The `ActionArgType.STRING` argument `name`.
- `fun bools(name: String): List<Boolean>`: The `ActionArgType.BOOL_ARRAY` argument `name`.
- `fun ints(name: String): List<Int>`: The `ActionArgType.INT_ARRAY` argument `name`.
- `fun floats(name: String): List<Float>`: The `ActionArgType.FLOAT_ARRAY` argument `name`.
- `fun strings(name: String): List<String>`: The `ActionArgType.STRING_ARRAY` argument `name`.
