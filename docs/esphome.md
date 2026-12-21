# ESPHome entities and device reference

Glassworks exposes your entire panel to Home Assistant as **one native ESPHome device** over the ESPHome API (TCP port `6053`). You do not need to install any custom integration, HACS add-on, Wyoming satellite, or MQTT broker—Home Assistant's built-in ESPHome integration discovers the panel automatically and gives you:

- **Screen and sensor controls:** Control the display like a dimmable light, read presence and ambient light levels, adjust idle timeout and zoom, or switch dashboards remotely.

To keep Home Assistant's device page clean and uncluttered, Glassworks only enables everyday entities by default. One-time configuration and troubleshooting entities start disabled—you can enable any of them from the panel's device page anytime, or adjust the same settings on the panel itself or the [Manage page](manage.md).

> [!TIP]
> **Developers:** The pure-JVM ESPHome protocol implementation lives in [`libs/esphome-api`](../libs/esphome-api/README.md) (`dev.glassworks.esphome`) with mDNS discovery in [`libs/esphome-api-android`](../libs/esphome-api-android/README.md). Panel entities are wired in `core/src/main/java/dev/glassworks/device/PanelDevice.kt`, all hosted inside the foreground `KioskService` so they keep running when the screen sleeps. View logs with `adb logcat -s Glassworks.ESPHome Glassworks.Voice`.

## Add it to Home Assistant

1. **Install Glassworks** on your panel ([Getting started](getting-started.md)).
2. **Automatic discovery:** The panel advertises `_esphomelib._tcp` over mDNS using its unique node name (for example, `pixel-tablet-a1b2c3`). Open **Settings → Devices & services** in Home Assistant and click **Add** on the discovered ESPHome device.
3. **Manual setup (across VLANs):** If mDNS does not cross your network segments, click **Add integration → ESPHome**, enter the panel's IP address, and use port `6053`.

### Encryption (automatic)

Glassworks uses standard ESPHome Noise encryption (`Noise_NNpsk0_25519_ChaChaPoly_SHA256`) with dynamic key provisioning:

- **Fresh panel (no key yet):** Accepts plaintext and zero-PSK Noise connections and advertises `api_encryption_supported` and `api_provisioning=zero-psk`. When you add the panel in **Home Assistant 2026.11 or newer**, Home Assistant generates a random encryption key and sends it over a zero-PSK Noise session (`NoiseEncryptionSetKeyRequest`). The panel saves it securely in the Android Keystore, activates encryption 100 ms later, drops older sessions, and reconnects encrypted—you never have to touch a key.
- **Once keyed:** Only encrypted Noise connections using that key are accepted. Logs display only a 4-hex fingerprint, never the key itself.
- **Fail-closed security:** If the Android Keystore is temporarily unavailable ([secrets.md](secrets.md#when-the-key-is-gone)), the panel refuses all connections rather than falling back to plaintext, retrying until the key is readable again.
- **Removing the device:** Deleting the ESPHome integration entry in Home Assistant clears the encryption key only when Home Assistant can reach the panel. If the panel is offline when you delete the entry, the old key remains on the panel and it will refuse automatic re-provisioning until you clear encryption manually (see **Manual key control** below).
- **Manual key control (adb only):** Set a manual key with `--es api_key $(openssl rand -base64 32) --ez api_encryption true`, or clear encryption to start over with `--ez api_encryption false` (only on a trusted network).

See [onboarding.md](onboarding.md#2-adoption--encryption-esphome-dynamic-keys-) for wire-level provisioning details.

### What works without encryption

Until Home Assistant gives the panel its key, anyone on your network can talk to the panel's ESPHome API, not only Home Assistant. That covers a panel you haven't added yet, and one that a Home Assistant older than 2026.11 added without a key. The panel keeps the everyday controls working in that case. Anything that changes which page the panel shows or who it's signed in as waits for an encrypted connection, and so do notifications, the pane switches, the camera's pictures, stream and privacy switch, and every control that changes the radio.

| Works without encryption | Needs an encrypted connection with the panel's key |
|---|---|
| Sensors and diagnostics, the screen light, screen mode, idle timeout, brightness, zoom, **Hide HA header**, the **Dashboard** select (Home Assistant's own dashboards only) | **Dashboard URL** (`dashboard_url`) |
|  | **Sign out** (`sign_out`) |
| **Reload dashboard**, **Restart app** | **Open device settings** (`open_settings`) |

Without a key, the controls in the right column do nothing when Home Assistant uses them, and the entity snaps back to its old state. You can still change every control on the panel itself or on the [Manage page](manage.md).

The key protects the panel from the moment Home Assistant sets it. Until then, any device on your network could set a key of its own first, so add a new panel to Home Assistant from a network you trust.

The dashboard's address matters because the panel gives the microphone and the camera, with no prompt, only to pages on your Home Assistant and on the secure hosts set in the panel's settings. Any other page gets neither, so a link that leads off your dashboard can't listen in.

## Device identity

| Field | Value |
|---|---|
| `name` / `friendly_name` | Device node name with MAC suffix (e.g. `pixel-tablet-a1b2c3`) and friendly display name (`Pixel Tablet`). See [Names](#names). |
| MAC (unique ID in HA) | Persisted in app preferences (`device_mac`). Derived on first start from the first available source: `ro.glassworks.device.mac`, `wlan0` Wi-Fi MAC, SHA-256 of `ro.serialno` (locally administered), `ANDROID_ID`, or a random fallback. |
| Manufacturer / model | Read from Android (`Build.MANUFACTURER` / `<Model> (Glassworks)`). |
| `esphome_version` / `compilation_time` | `2026.10.2` / `Glassworks <app version>` |
| API version | `1.20` (supports `DeviceCapabilitiesRequest`) |
| `voice_assistant_feature_flags` | `61` (`VOICE_ASSISTANT` + `API_AUDIO` + `TIMERS` + `ANNOUNCE` + `START_CONVERSATION`), or `0` while Voice is turned off. Toggling Voice asks Home Assistant to reconnect so capabilities refresh cleanly. |

### Identity across reinstalls

Home Assistant keys each device and all of its entities by the panel's MAC address. Keeping that MAC stable ensures updates and reflashes reconnect to the same device instead of creating duplicates:

<!-- check-status: some frames -->
| Frame | After reinstall or reflash | How identity is preserved |
|---|---|---|
| **Generic Android** | Same device (unless factory reset or signing key changes) | Derived from `ANDROID_ID`, which stays stable for the app's signing key until a factory reset. |

## Entities

Home Assistant displays entities as `<Friendly Name> <Entity Name>` (for example, *Pixel Tablet Screen*). Each entity's internal `object_id` uses ESPHome snake_case with a stable FNV-1a key.

### Names

Every panel automatically appends the last three bytes of its MAC address to its ESPHome node name (matching ESPHome's `name_add_mac_suffix`), so adding multiple panels or tablets never triggers a name conflict in Home Assistant:

| Frame naming mode | Node name (`device_name`, mDNS) | Friendly name (HA device page) |
|---|---|---|
| Generic Android (`namedBy = MODEL`) | `<model>-a1b2c3` (e.g. `pixel-tablet-a1b2c3`) | Device model (e.g. `Pixel Tablet`) |
| Recognized device frame (`namedBy = FRAME`, e.g. lululemon Mirror) | `lululemon-mirror-a1b2c3` | `lululemon Studio Mirror` |

When an existing panel updates to a newer naming scheme, Home Assistant matches it automatically by MAC: your config entry and existing entity IDs remain intact, your device name updates unless you renamed it manually, and any *new* entities added later use Home Assistant's standard naming rules (derived from your device name on Home Assistant 2025.12+, or including area prefix when configured on 2026.8+).

### Categories and defaults

Following [Glassworks Principles](principles.md#entities), entities you use every day start enabled, while one-time setup and deep diagnostic entities start disabled so your Home Assistant device page stays readable.

To enable any disabled entity in Home Assistant: open **Settings → Devices & services → ESPHome → \<Your panel\>**, click **+N entities not shown**, select the entity, and toggle **Enabled** on.

| Entity | `object_id` | Source | Category | Enabled by default | Notes |
|---|---|---|---|---|---|
| Presence | `presence` | Core | None | Yes | Everyday automations |
| Illuminance | `illuminance` | Core | None | Yes | Everyday automations |
| Docked | `docked` | Core | None | Yes | Docking tablets only ([Docked](#docked)) |
| Screen | `screen` | Core | Config | Yes | Config category keeps it out of room "lights off" ([details](#the-screen-is-a-config-light)) |
| Reload dashboard | `reload_dashboard` | Core | None | Yes | Quick refresh action |
| Restart app | `restart_app` | Core | Config | Yes | Quick recovery action |
| Screen mode | `screen_mode` | Core | Config | Yes | Switch between `presence` and `always` |
| Idle timeout | `idle_timeout` | Core | Config | Yes | Used by [Panel night mode](blueprints.md) |
| Max auto brightness | `max_brightness` | Core | Config | Yes | Used by [Panel night mode](blueprints.md) |
| IP address | `ip_address` | Core | Diagnostic | Yes | Quick network lookup |
| Auto brightness | `auto_brightness` | Core | Config | No | Usually configured once |
| Presence range | `presence_range` | Core | Config | No | Only where the device's presence sensor has an adjustable range |
| Screen rotation | `screen_rotation` | Core | Config | No | Usually configured once |
| Zoom | `zoom` | Core | Config | No | Usually configured once |
| Dashboard | `dashboard` | Core | Config | Yes | Pick a Lovelace dashboard from Home Assistant |
| Dashboard URL | `dashboard_url` | Core | Config | No | Custom dashboard URL override |
| Hide HA header | `hide_ha_header` | Core | Config | No | Usually configured once |
| Open device settings | `open_settings` | Core | Config | No | Opens the device's Android settings on screen |
| Sign out | `sign_out` | Core | Config | No | Revokes dashboard sign-in |
| Sendspin, AirPlay | `sendspin`, `airplay` | Music | Config | No | Each source on/off (Sendspin on, AirPlay off by default) |
| `notify` action (`esphome.<panel>_notify`) | `notify` | Notifications | Action | Listed | Always listed when connected (Notifications) |

Home Assistant also creates its own built-in Assist entities automatically (**Assist satellite**, **Assist pipeline**, **Wake word**, and **Finished speaking detection**) using Home Assistant's defaults.

#### The screen is a config light

Most people do not want *"Turn off the bedroom lights"* or an area-wide Good Night script to accidentally shut off their wall panel screen. Because the **Screen** entity uses the `CONFIG` category, Home Assistant excludes it from area, floor, device, and device-label `light.turn_off` calls and hides it from Assist by default—while still letting you control it directly by its `entity_id` on dashboards and in automations.

| Action | Behavior |
|---|---|
| `light.turn_off` targeting an area, floor, or device | Skips the panel screen |
| `light.turn_off` targeting `light.<panel>_screen` directly (or a dashboard card) | Controls screen power and brightness normally |
| Assist voice commands (newly added panels) | Ignored unless you explicitly expose it |
| Assist voice commands (panels added in earlier releases) | If previously exposed, turn off **Expose** once under **Settings → Voice assistants → Expose** |

If you updated an existing panel from an older release where Screen had no category, reload the ESPHome integration entry (**Settings → Devices & services → ESPHome → \<panel\> → ⋮ → Reload**) or restart Home Assistant so the updated category applies.

#### A panel that HA already has

Home Assistant applies `disabled_by_default` only when an entity is registered for the first time. Updating an existing panel preserves your current enabled/disabled choices, entity IDs, names, and area assignments; only entity categories update (for instance, moving *Screen* to Configuration and *Base protection* to Diagnostic). Any brand-new entities added by future features or newly attached hardware use the current defaults.

### What each entity does

| Entity | `object_id` | Behavior |
|---|---|---|
| `light` **Screen** | `screen` | Turns the screen on or off (`ScreenPolicy.wake/sleep`). Setting brightness applies a fixed brightness level and turns **Auto brightness** off. |
| `switch` **Auto brightness** | `auto_brightness` | Adjusts screen brightness automatically using the ambient light sensor (listed only on frames with a light sensor). |
| `binary_sensor` **Presence** (`occupancy`) | `presence` | Reports `on` when someone is within range of the panel's presence/proximity sensor. |
| `sensor` **Illuminance** (`lx`) | `illuminance` | Ambient light reading in lux. |
| `binary_sensor` **Docked** (`plug`) | `docked` | Reports whether a docking tablet is sitting on its charging dock ([Docked](#docked)). |
| `select` **Screen mode** | `screen_mode` | `presence` wakes on approach and sleeps after the idle timeout. Switching to `always` wakes the panel and keeps it awake. Turning the screen off explicitly keeps it off even if someone approaches or Home Assistant sends `always` again. Presence still reports in both modes. |
| `number` **Idle timeout** (`s`) | `idle_timeout` | Seconds of inactivity before turning the screen off (`0` = never). Setting a value above 0 switches **Screen mode** to `presence`. By default, the panel returns to its saved dashboard when the timeout expires. To keep the last view, turn off **Screen → Return to dashboard when idle** on the panel or in Manage. Automated by [Panel night mode](blueprints.md). |
| `number` **Max auto brightness** (`%`, 5–100, step 5) | `max_brightness` | Caps the maximum brightness that **Auto brightness** can reach (default 100%). Manual brightness and high/critical notifications are not capped. |
| `number` **Presence range** (`m`, 0–2.5, step 0.1) | `presence_range` | Adjusts VI5300 detection distance on the S1 Plus (`0` = firmware default; requires `WRITE_SECURE_SETTINGS`). |
| `select` **Screen rotation** | `screen_rotation` | Overrides the frame's orientation live (`Default`, `Landscape`, `Landscape (flipped)`, `Portrait`, `Portrait (flipped)`, plus `Auto` on devices with a working accelerometer). |
| `text` **Dashboard URL** | `dashboard_url` | Loads a specific dashboard URL (`auto` loads your default Home Assistant dashboard). Encrypted connection only ([why](#what-works-without-encryption)). |
| `select` **Dashboard** | `dashboard` | Lists `Default` plus every Lovelace dashboard fetched from Home Assistant (and `Custom` if a custom URL is saved). Selecting an option saves and reloads immediately. |
| `number` **Zoom** (`0` = auto) | `zoom` | Overrides CSS display scale ratio and restarts the app. |
| `button` **Reload dashboard** | `reload_dashboard` | Reloads the active dashboard web page. |
| `button` **Open device settings** | `open_settings` | Opens the device's own Android settings app on screen (encrypted connection only). |
| `button` **Restart app** | `restart_app` | Restarts the Glassworks kiosk process. |
| `switch` **Hide HA header** | `hide_ha_header` | Hides Home Assistant's top header bar and sidebar live. |
| `switch` **Music** | `music` | Enables or disables the Music pane: the Sendspin player and AirPlay (encrypted connection required). |
| `switch` **Sendspin** | `sendspin` | Runs the native synchronized Sendspin player while the Music pane is on (default on; Sendspin guide). It was named **Music Assistant player (Sendspin)** before AirPlay; panels added then show the new name and keep their entity ID (`switch.<device>_music_assistant_player_sendspin`). |
| `switch` **AirPlay** | `airplay` | Runs the AirPlay speaker while the Music pane is on (default off; AirPlay guide). |
| `text_sensor` **IP address** | `ip_address` | Panel's current IP address. |
| `text_sensor` **Home Assistant URL** / **Signed in** / `button` **Sign out** | `home_assistant_url`, `signed_in`, `sign_out` | Active dashboard server URL, QR sign-in state (`yes`/`no`), and remote sign-out (encrypted connection only). |

#### Screen entities by frame

Screen and sensor entities adapt automatically to each device's hardware so Home Assistant only lists entities your panel can actually support:

| Entities | Hardware required | Pixel Tablet | Other Android |
|---|---|---|---|
| `screen`, `screen_mode`, `idle_timeout`, `screen_rotation` | None | Yes | Yes |
| `presence` | Built-in presence/proximity sensor | No | If proximity sensor exists |
| `presence_range` | Adjustable-range presence sensor | No | No |
| `auto_brightness`, `illuminance`, `max_brightness` | Ambient light sensor | Yes | If light sensor exists |
### Docked

On tablets that sit on a charging dock—such as the Google Pixel Tablet—the **Docked** binary sensor (`plug` device class, enabled by default) tells Home Assistant whether the tablet is currently mounted on its dock or lifted off into someone's hands. Use it to switch dashboards, dim the screen, or pause announcements whenever the tablet is undocked.

Glassworks watches Android's `ACTION_BATTERY_CHANGED` (`BATTERY_PLUGGED_DOCK` on Android 13+) and `ACTION_DOCK_EVENT` broadcasts passively with zero polling overhead, and also shows **Docked / Not docked** on the Device page of the panel and Manage page. To avoid cluttering non-docking tablets, the entity only appears when the frame declares `"dock": true`, Google's dock manager package is installed, or Android has reported a dock event at least once.

## Wire protocol notes

- **Keepalive:** Mirrors ESPHome's `api_connection.cpp`—sends `PingRequest` after 60 seconds without client traffic and disconnects only after 150 seconds of silence so streaming-only connections stay alive reliably.
- **Framing & Noise:** Unprovisioned sockets inspect byte 0 (`0x00` plaintext varint framing, `0x01` Noise with zero-PSK hand-off). Provisioned Noise uses `0x01` + 16-bit length, `ClientHello` → `ServerHello` → `NNpsk0` (`NoiseAPIInit\0\0` prologue) via BouncyCastle lightweight API.
- **Protobuf & entities:** Hand-written encoders (`Proto.kt`, `Entities.kt`, `ApiServer.kt`) aligned with `aioesphomeapi` `api.proto`, including event entities (`107`/`108`), update entities (`116`/`117`/`118`), and dynamic entity rebuilds via `DisconnectRequest`.

## Tests (host)

Run the protocol suite against real `aioesphomeapi` and the reference fixtures:

```sh
python3 -m venv /tmp/esphome-venv && /tmp/esphome-venv/bin/pip install aioesphomeapi==46.25.0
ESPHOME_PYTHON=/tmp/esphome-venv/bin/python ./gradlew test
```

The suite includes the ESPHome API tests under `libs/esphome-api` (for example `EspHomeKeepaliveTest`, `NoiseKeysTest`, `ConnectionWriterTest` and `ParityTableTest`) and `OAuthTest` in `core`.
## Licensing

- Glassworks' ESPHome API library is **MIT** licensed.
- **BouncyCastle** is licensed under the MIT-style Bouncy Castle License.

## Limitations / known gaps

- **mDNS hostname target:** mDNS advertises Android's hostname rather than `<node name>.local`; Home Assistant connects via the advertised IP and adopts `DeviceInfoResponse.name` automatically.
- **Privileged controls require encryption:** **Dashboard URL**, **Sign out** and **Open device settings** refuse changes over unencrypted plaintext connections ([What works without encryption](#what-works-without-encryption)).

