# Changelog: esphome-api

What changed in each release of `dev.glassworks:esphome-api` on Maven Central. Versions follow
[semver](https://semver.org); while they start with 0, a minor version may change the API. Releases are
cut from `libs/esphome-api/v<version>` tags ([docs/releasing.md](../../docs/releasing.md#libraries)), which
publish the matching section below as the release notes.

## [Unreleased]

### Added
- **Wake word verification over the voice API.** `VoiceSubscriptionHandler` offers the subscription flags and a sender tied to the client that requested the audio. Existing voice handlers continue to receive the same callbacks.
- **An action can return something.** `HomeAssistantAction.responseTemplate` is a Home Assistant template over what the action returns, and `HomeAssistantActionResult.response` has the result as JSON.
- **A host can end every connection.** `ApiServer.closeConnections` disconnects the clients connected now, with or without a key.

### Fixed
- **A number command that is no number is left out.** `NumberEntity` no longer calls `set` with NaN, and ignores infinity.

## [0.3.0] - 2026-12-27

### Added
- **Home Assistant's states on the device.** `ApiServer.followHomeAssistantStates` follows any entity's state and attributes, as ESPHome's `homeassistant` sensors do. Values arrive at `onHomeAssistantState`, `requestHomeAssistantStates` asks for them again, and `onHomeAssistantStates` says when a connection starts and stops sending them. Only a client that holds the device's key is asked.
- **Home Assistant's actions from the device.** `ApiServer.callHomeAssistant(HomeAssistantAction)` runs one and reports Home Assistant's answer. The owner has to allow the device to perform actions in its ESPHome options first.
- **A host can run an action's handler itself.** `ApiAction.invoke(call)` runs it as a call from Home Assistant would, so a host can publish its own action in front of another's (Glassworks does, to keep every shard's action auth-only). Additive: a minor version when it's next released.
- **Date entities.** `DateEntity` is a calendar date Home Assistant reads and sets, such as a vacation start. Return a `DateData` with named year, month, and day fields, or null for unknown.
- **Time entities.** `TimeEntity` is a time of day Home Assistant reads and sets, such as an alarm. Return a `TimeData` with named hour, minute, and second fields, or null for unknown.
- **Date and time entities.** `DateTimeEntity` is a moment Home Assistant reads and sets, in epoch seconds (UTC), or null for unknown.
- **A project name and version.** Set `DeviceIdentity.projectName` (`author.project`) and `projectVersion`, and Home Assistant shows them on the device page, in place of the manufacturer, the model and the compilation time. Nothing is sent unless both are set and the name has its dot.
- **Action and argument descriptions and examples.** `ApiAction.description` and `ActionArg.description` / `ActionArg.example` are sent in the action list (ESPHome's fields 5, 3 and 4), so Home Assistant's action picker shows them. ESPHome has no action-level example field, so none is sent.
- **Text sensors can report a device class.** `TextSensorEntity(deviceClass = "timestamp")` or `"date"` tells Home Assistant to read the text as that value (ESPHome's `device_class`, list field 8).

### Changed
- **Update entities can wait for the first version check.** Return null from the getter to withhold the state. Callers of `UpdateEntity.state()` now need to handle null.
- **Apps built against 0.2.0 need a recompile to use user-defined actions.** `ApiAction` takes `description` before `run`, and `ActionArg` takes `description` and `example`. The 0.2.0 JVM constructors and `ActionArg.copy(name, type)` are gone, so code compiled against 0.2.0 fails at runtime with `NoSuchMethodError`.
- **Apps built against 0.2.0 need a recompile if they make or copy a `DeviceIdentity`.** Its constructor and `copy` take the project name and version now. Source code stays as it is.

## [0.2.0] - 2026-11-22

### Added
- **Active Bluetooth connections (GATT).** Set `ApiServer.bluetoothConnections` to a
  `BluetoothConnectionHandler` next to `ApiServer.bluetooth`, and Home Assistant can connect to BLE
  devices through the proxy: connect and disconnect, services, reads, writes, descriptors,
  notifications and the free-slot count. Requests arrive as `GattRequest`; answer with
  `sendBluetoothEvent(GattEvent…)`; `removeBluetoothConnections` takes it out again. The flags then add `ACTIVE_CONNECTIONS` and `REMOTE_CACHING`
  (aioesphomeapi 46.25.0 connects only through a proxy with both). Only the client that holds the
  advertisement subscription may ask, so requests follow `BluetoothProxyHandler.authOnly`. Pairing
  and cache clearing are answered "failed" at once (#246).
- **The Bluetooth adapter's own MAC.** Set `ApiServer.bluetoothMacAddress` and the proxy sends it as
  `bluetooth_mac_address` (DeviceInfo field 18) and in the capabilities, as an ESPHome proxy does; Home
  Assistant then keys the scanner on it. Unset, nothing changes: HA keys it on the device MAC.
- **`ApiServer.isHomeAssistant(clientInfo)`** tells Home Assistant's `HelloRequest.client_info` from
  any other client's.

### Changed
- **`BluetoothProxyHandler.onRefused` now gets the refused client's `client_info`.** A device can then
  say "Home Assistant needs the key" only when it was Home Assistant, not a keyless script on the LAN.
  Implementations of `onRefused()` need the new parameter, so the next release is 0.2.0 (#246).
- **`BrightnessLightEntity` takes `category` and `disabledByDefault`,** as the other entity types do,
  and sends them in the list response (fields 15 and 13). A light with a category stays out of Home
  Assistant's area, floor and device targets (and labels on a device or area, not on the light itself) and out
  of Assist. The two parameters come after `icon`, so a
  call that passes `get` and `set` by position needs them named (#591).

### Fixed
- **Home Assistant shows a camera as available after a reconnect.** HA's ESPHome integration marks an
  entity available again only when a state for it arrives, and a camera's state is an image, so a
  `CameraEntity` stayed unavailable until something asked for one. Each client now gets one empty image
  per camera (no bytes, `done`) right after it subscribes to states. The frame function isn't called,
  so no picture leaves the device unasked (#117).
- **Home Assistant finds the Bluetooth proxy's flags where API 1.15 and later put them.** With
  `ApiServer.bluetooth` set, `DeviceCapabilitiesResponse` now carries the `bluetooth_proxy` block with
  the feature flags. HA still reads them from DeviceInfo too, so nothing changes today; this keeps the
  proxy working once HA reads only the capabilities. With
  `ApiServer.bluetoothMacAddress` set, the block carries it as `mac_address` too (#246).
- **The time zone still arrives when Home Assistant sends only `parsed_timezone`.** ESPHome 2026.9
  deprecated the `timezone` string in `GetTimeResponse`. While HA sends the string, `onTimeZone` gets it
  as before. An answer without it now gives the same POSIX rule rebuilt from the parsed zone, with
  numeric names (`<+01>-1<+02>-2,M3.5.0/2,M10.5.0/3`).

## [0.1.1] - 2026-11-15

Additions and fixes only: a store, server or app built against 0.1.0 works unchanged.

### Added
- **A stored key that can't be read now locks the server.** A store that implements the new
  `ReadableNoiseKeyStore` can say its key is stored but unreadable, in the same read that would give
  the key (`read()`: `StoredKey.Present`, `Absent` or `Unreadable`). The server then lets nobody in and
  isn't provisionable, and reads the key again on each connection and every minute. A device with a
  key never falls back to plaintext because its storage is down. `NoiseKeyStore` is unchanged; a plain
  one is read with `load()` as before.
- **`ApiServer.keyed`**: the device has a key, active or unreadable now. Advertise it as
  `api_encryption`, so a client tries Noise while the key can't be read.

### Fixed
- **A client that is slow to read still gets the DisconnectRequest.** When the entities or the key
  change, the server waits for its request to be written before the 2 s (or 500 ms) for the answer
  start, so the socket no longer closes with the request unsent. A client that doesn't take it within
  10 s is dropped anyway. `setEntities` and `replaceKey` still return at once.
- **Many entity changes in a row send one DisconnectRequest per client.** Before, each
  `setEntities` call sent another request and started another thread, so a burst of changes against
  a client that wasn't reading piled up threads.
- **An `Error` while writing to a client closes that connection**, even if the log sink fails too.
  Before, a caller waiting for a write (the camera, the answers to Disconnect and to a new key)
  waited until the keepalive dropped the client, up to 150 s.

## [0.1.0] - 2026-11-15

### Added
- **First release on Maven Central.** The device side of the ESPHome native API in Kotlin: the
  server, Noise encryption with key provisioning from Home Assistant, entities, actions, events on
  HA's bus, the camera, voice assistant messages and the passive Bluetooth proxy messages. Runs on
  any JVM and on Android 6 (API 23) and newer.
- **The API.** `ApiServer` and `DeviceIdentity`; the entities (binary sensor, sensor, text sensor,
  switch, number, select, text, button, event, update, light, media player, camera) and `ApiAction`;
  `NoiseKeys` with your own `NoiseKeyStore`; the voice, Bluetooth proxy and Sendspin hooks; and, to
  write an entity type of your own, `ApiEntity`, `ProtoWriter`, `ProtoMessage` and the `Msg` ids.
  Every public declaration has KDoc, in the KDoc jar.
