# First-boot setup: design notes

> **Setting up a panel?** Follow [Getting started](getting-started.md). This page is the design behind
> that setup: how Home Assistant is found, how the panel is adopted with encryption, and how the dashboard is chosen.

Goal: a user who has just installed Glassworks finishes setup from a phone or laptop, with only the 6-digit code
shown on the panel and one Home Assistant access token. Everything rides on standard Home Assistant mechanisms
(ESPHome discovery and a long-lived access token), not on a custom integration.

Status: the dynamic ESPHome key, Home Assistant discovery, the dashboard select and the Manage sign-in are implemented.
## The flow the user sees

1. **Install** the app over adb or with Obtainium, and open it.
2. **Network.** With no network, the panel says so and offers a button to Android's Wi-Fi settings. Glassworks does not set up Wi-Fi itself.
3. **Manage.** With a network and no dashboard, the panel shows "Set up this panel" and the address of its Manage page (`http://<ip>:8099`). On another device, open it and sign in with the 6-digit code the panel shows.
4. **Home Assistant.** In **Home Assistant & dashboard**, confirm the address the panel found (or type one) and paste a long-lived access token.
5. **Dashboard.** Pick one, if Home Assistant has custom dashboards.
6. **Adoption.** Home Assistant discovers the panel over mDNS; adding it sets up encryption.

## Pieces and how they work

### 2. Adoption + encryption: ESPHome dynamic keys ✅

- ✅ The panel advertises `_esphomelib._tcp` and implements the ESPHome native API with Noise.
- ✅ **Dynamic key** (`NoiseKeys.kt`, `ApiServer` in [`libs/esphome-api`](../libs/esphome-api/README.md)). A panel without a key behaves like an
  ESPHome build with `api: encryption:` and no YAML key; a panel with a key works as before.

  Verified against the sources:
  - HA 2026.11.0 `components/esphome/manager.py`: `on_connect` → `_handle_dynamic_encryption_key`.
    If the entry has no key and `device_info.api_encryption_supported`, HA generates
    `base64.b64encode(secrets.token_bytes(32))` (or reuses its stored key for that MAC). With
    `api_encryption_provisionable` it opens a second client with `noise_psk=ZERO_NOISE_PSK`
    (`_async_provision_key_over_noise`) and calls `noise_encryption_set_key(new_key)`, then stores
    the key and writes it to the entry. "The device drops the keyless session and the reauth flow
    reloads the entry with the stored key" (`_async_register_outgoing_target` docstring). The
    plaintext set-key path is HA's fallback for old firmware only. Removing the entry sends an
    empty key (`__init__.py` `_async_clear_dynamic_encryption_key`).
  - `config_flow.py`: `PROBE_NOISE_PSK` is a deliberately *wrong* key (base64 of 32 ASCII "0"s),
    used only to read the name from the "Handshake MAC failure" reply. It is not the provisioning
    key. Zeroconf only treats TXT `api_encryption` as "key required".
  - aioesphomeapi 46.25.0 (pinned in HA's `esphome/manifest.json`) `api.proto`:
    `DeviceInfoResponse.api_encryption_supported = 19`, `api_encryption_provisionable = 26`,
    `NoiseEncryptionSetKeyRequest` (124, `bytes key = 1`, the base64 *text*),
    `NoiseEncryptionSetKeyResponse` (125, `bool success = 1`). `ZERO_NOISE_PSK` = 32 zero bytes.
  - ESPHome 2026.10.2 (the version we report) device side. `api_frame_helper_plaintext.cpp`: with
    no key, a first byte `0x01` hands the socket to a Noise helper with the all-zeros PSK
    (`upgrade_helper_to_noise_`). `api_connection.cpp`: supported = true, provisionable =
    `!has_psk()`. Set-key decodes base64 to exactly 32 bytes, rejects all zeros, empty = clear,
    and over plaintext it still works but logs a deprecation warning. `api_server.cpp`
    `save_noise_psk`: the same key is a no-op success. The key is persisted first and activated
    **100 ms later**; then a `DisconnectRequest` goes to every client and they are force-closed.
    `mdns_component.cpp`: TXT `api_encryption=Noise_NNpsk0_25519_ChaChaPoly_SHA256` with a key,
    otherwise `api_encryption_supported=<same>` + `api_provisioning=zero-psk`.
  - The panel implements exactly that. The key goes to `KioskPrefs` (`api_key` + `api_encryption`,
    written with `commit()`) and survives restarts. Logs show only "key set (fingerprint xxxx)", the
    first 4 hex digits of SHA-256(key). The old "generate and log a key on first start" is gone.
  - Tested in `EspHomeApiTest` with aioesphomeapi playing HA: keyless connect → zero-PSK client
    `noise_encryption_set_key` → the keyless session is dropped → plaintext is refused
    (`RequiresEncryptionAPIError`), the zero PSK is refused (`InvalidEncryptionKeyAPIError`) →
    reconnecting with the new key works. Also: bad and all-zero keys are refused, the same key is a
    no-op, the key survives a server restart, and an empty key clears it. State machine unit tests
    are in `NoiseKeysTest`.
- Caveat: discovery is mDNS, so it needs HA and the panel on the same L2 network or an mDNS
  reflector. Otherwise it's a one-time "Add ESPHome → panel IP" in HA.

### 3. Finding Home Assistant ✅

The dashboard URL setting now defaults to **`auto`** (`BuildConfig.DEFAULT_URL` is gone). A URL that
is already saved in the prefs is kept as is. In `auto` mode the panel loads `<HA>/`. `HaDiscovery`
learns HA's URL without asking, in order:
1. ✅ HA's own mDNS advertisement `_home-assistant._tcp`, browsed with `NsdManager`. HA 2026.11.0
   `components/zeroconf/__init__.py` publishes TXT `location_name`, `uuid`, `version`,
   `external_url`, `internal_url` and `base_url` (= external or internal, "for backward
   compatibility"). Candidates are tried in order: `internal_url`, `base_url`, then the resolved
   `http://<ip>:<port>` (Android 10 can't resolve `.local` names). Verified: HA here advertises
   `internal_url=http://<HA's LAN address>:8123` (redacted here), and the panel found it over mDNS.
2. ✅ The address of the first ESPHome API client whose Hello `client_info` starts with
   "Home Assistant" (HA's `CLIENT_INFO`), with port 8123.
3. ✅ Manual entry on the sign-in screen when nothing was found.

Every candidate is confirmed with `GET <url>/manifest.json` (the frontend's PWA manifest, `name`
"Home Assistant") before it is stored (`ha_url`, `ha_url_source`). A manual entry is never
overwritten. ESPHome exposes the URL the panel uses as the text_sensor **Home Assistant URL**.

A dashboard URL set by hand on a `.local` host (`http://homeassistant.local:8123/…`) loads through
the address discovery stored, on Android 10 and 11, whose resolver can't look up `.local` names (#449).
The setting keeps the name; the engine's secure-context host, the sign-in base and relative media URLs
use the address. A failed load browses for Home Assistant again, in case DHCP moved it, and a new
address restarts the app onto it. `https://` URLs keep the name, since the certificate is for it.
Android 12 and later load the URL as set.

Finding Home Assistant restarts the app: Gecko reads the Home Assistant host into its secure-context
allowlist only at startup, and the legacy engine holds every page to the origin it starts with. When the
setup screen is up at that restart, the new process puts it up again at once (`setup_up_at_restart`, read
once), and for its first 20 s the Sign in step says *Connecting to Home Assistant…* until the page shows
whether a sign-in is needed: Home Assistant's login page asks for one, and a session the page already has
goes on. So Home Assistant's page never shows between the Wi-Fi step and the sign-in (a Mirror run,
2026-11-20). On a frame without touch, the screen stays on for as long as the setup screen is up.

### 5. Which dashboard ✅

- ✅ ESPHome **select** `Dashboard` (`select.s1_panel_dashboard` on a panel added before #63, `glassworks_panel_`
  on one added before #260, `aqara_s1_plus_` on a new S1, [Names](esphome.md#names); object_id `dashboard`) on the
  device page. Options: **Default** (HA's root, i.e. the user's default dashboard), then every
  Lovelace dashboard by title (duplicates get the `url_path` appended), then **Custom** only while
  the saved URL matches none of them. Choosing one saves the dashboard URL and reloads; the URL stays
  on the same HA host, so no restart for the secure-context hosts. Default goes back to `auto` when
  discovery found that same HA, else to `<ha>/`. Code: `dashboard/DashboardOptions.kt` (pure,
  `DashboardOptionsTest`), `PanelDevice`.
- ✅ Current state: `auto`, `<ha>/` and `<ha>/lovelace…` → Default; `<ha>/<url_path>[/view][?…]` → that
  dashboard; any other path or host → Custom.
- ✅ **Where the list comes from:** the logged-in HA frontend in the GeckoView, so it works with
  today's cookie session as well as with external auth. `content.js` calls the page's own
  `document.querySelector('home-assistant').hass.callWS({type: 'lovelace/dashboards/list'})`
  (through `wrappedJSObject`, callbacks via `exportFunction`) 5 s after an HA page loads (retrying
  every 5 s for 3 min until `hass.connected`), then every 10 min. It sends
  `{type: "dashboards", json: "[{url_path,title}]"}` fire-and-forget on the native port (a JSON
  string, so no GeckoBundle typing issues). `MainActivity.onPortRequest` only accepts it from the
  top-level page on the HA the panel uses. For non-admin users, `require_admin` dashboards are left
  out. HA 2026.11.0 `lovelace/dashboard.py` `DashboardsCollectionWebSocket.ws_list_item` returns
  `dashboard.config` for every dashboard that has one (storage and YAML). The built-in default has
  none, so it is never listed.
- ✅ **App-side WebSocket fetch on sign-in:** `HaGatewayClient.dashboards` connects to Home Assistant's
  `/api/websocket` with the panel's access token right when sign-in completes, checks `auth/current_user`
  (`is_admin`, filtering out `require_admin` dashboards for non-admins just like `content.js`), and calls
  `lovelace/dashboards/list`. That makes the dashboard list available immediately during setup (Kiln and
  `/setup`), in panel settings and Manage, and in Home Assistant before the dashboard frontend finishes
  loading. The frontend path keeps refreshing the list every 10 minutes and covers cookie sessions. The
  last list is persisted in prefs (`dashboards`).
- ✅ **Options are static per entity listing**, so a changed option list rebuilds the entity set and
  drops the API connections (`ApiServer.setEntities`, the same mechanism as the wall base), and HA
  re-lists. It's debounced in `dashboard/StableChange.kt` (`StableChangeTest`): only when the
  options really changed, stayed stable for 10 s, and at most once a minute. A list change that
  keeps the same options only updates the mapping. The key never changes (fixed object_id). The
  list the options were built from is persisted, so a restart doesn't rebuild. Expect **one**
  rebuild (an HA reconnect) the first time the list arrives after updating to this version, and
  one each time "Custom" appears or disappears.
- ✅ The existing `text.s1_panel_dashboard_url` stays for anything custom.

