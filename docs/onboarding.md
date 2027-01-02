# Onboarding plan: from "fresh panel" to "showing my dashboard" with minimal config

> **Setting up a panel?** Follow [install.md](../frames/aqara-s1-plus/docs/install.md) (steps 4 and 5). This page is the design and
> research behind those steps: how each piece works and what was verified.

Goal: a user who has just installed Glassworks never types a URL, token, IP or key on the panel.
Everything rides on standard Home Assistant mechanisms (ESPHome discovery, HA OAuth, Improv),
not on a custom integration.

Status: build-order steps 1–6 are ✅ implemented (dynamic key, HA discovery, QR sign-in + external
auth, setup screen, dashboard select, Improv), and released since 0.2.0. Improv over Bluetooth is only
lightly tested end to end. Nothing below is implemented unless marked ✅.

## The flow the user sees

1. **Wi-Fi.** Usually already done: a panel that was set up with the Aqara app keeps its Wi-Fi
   after our install. The web installer sends it from the computer over USB (**Improv Serial**
   through adb, see [From the web installer](#from-the-web-installer-improv-serial--setup-channel-over-adb-)).
   Without it, a fresh or reset panel gets Wi-Fi through **Improv via BLE**, with an on-screen
   picker as fallback.
2. **Sign in with your phone.** The panel shows a QR code. Scan it, sign in to HA on the phone (normal
   HA login, password manager works), done. The panel never shows a login form.
3. **HA finds it.** "New device discovered: Aqara S1 Plus" appears in HA → click **Add**. HA generates
   and pushes the encryption key itself. If HA added it before the sign-in, the panel shows Add it as done.
4. **Choose the panes**: voice, music and the Zigbee / Thread radio. A pane that is on then asks what
   it needs (the radio: its mode, then what to do in HA).
   **Silent updates** follows, only when updates ask for a tap and there's a way to change that: an S1
   whose boot image has no update service (Kiln adds it), or a tablet where Android needs "Install unknown
   apps" allowed or a device owner (#422). Never required: Continue or Not now answers it. A panel that was
   set up before this step existed never sees it.
5. **Pick a dashboard and display mode** after signing in. Kiln, the panel and `/setup` offer Browser (the default) or Vitro (Beta). A small picture shows how each dashboard's opening view is laid out, in your Home Assistant theme's colors. On the panel it has the names of cards and rooms too. Those never go to Kiln, and neither picture has values or images. **Default** shows the dashboard Home Assistant opens for you. Cards that only show to some people, or only sometimes, may be missing. You can choose immediately, even while the pictures are still loading. The Vitro label estimates how the opening view will render. Change either choice later in **Home Assistant & dashboard** in Settings or Manage. Home Assistant's **Dashboard** select still changes the dashboard.
   Kiln over USB also offers compatible official shards when the panel has any available. Pick the ones you want and click **Add**, and they start after setup. Configure each one under **Settings → Shards** or on Manage. You can skip this step.
6. **Optional: night mode.** The panel has no night schedule of its own. To turn the screen off sooner
   and dim it at night, add the [Panel night mode](blueprints.md#panel-night-mode) blueprint from
   **Settings → Screen** and pick your panels. Setup doesn't ask for it.

A first-boot **setup screen** (same visual style as the dashboard) walks through these and moves on
by itself as each step completes ✅ (see [Setup screen](#setup-screen-)).

## Pieces and how they work

### 1. Wi-Fi: Improv via BLE (+ fallback) ✅ (lightly tested end to end over Bluetooth)

- [Improv](https://www.improv-wifi.com/) is the open Wi-Fi provisioning standard ESPHome uses.
  HA's `improv_ble` integration discovers Improv devices over Bluetooth (or through an ESPHome
  Bluetooth proxy), shows a notification, and lets you enter Wi-Fi credentials in the HA UI.
  Phones can use improv-wifi.com (Web Bluetooth) too.
- Fallback: the setup screen offers Android's Wi-Fi panel (`Settings.Panel.ACTION_WIFI`).

#### What's implemented (`frames/aqara-s1-plus/android/…/improv/`; the protocol, session, BLE server, `WifiProvisioner` and `WifiSecurity` are the reusable [Improv library](../libs/improv/README.md))

| File | Role |
|---|---|
| `ImprovProtocol.kt` | UUIDs, enums, RPC encode/parse + checksum, fragment reassembly, scan packing, service data (pure, unit-tested) |
| `ImprovSession.kt` | State machine: authorization + timeout, RPC dispatch, Wi-Fi result handling (pure, unit-tested) |
| `ImprovBleServer.kt` | `BluetoothGattServer` + `AdvertisingSet` (legacy PDU), notification queue, long writes, MTU |
| `WifiProvisioner.kt` / `WifiSecurity.kt` (library) | Join the network (legacy API or suggestion), verify, restore the previous network on failure |
| `ImprovOverlay.kt` | "Allow Wi-Fi setup over Bluetooth?" card (dashboard style), status/countdown/result |
| `ImprovController.kt` | Lifecycle: auto/on-demand start, 10 min window, identify (wake + flash + 3 beeps), device-owner escape hatch |
| `ImprovActivity.kt` | Invisible trampoline for the adb intent extras |

Hooks outside the package: `KioskService` (init/shutdown/intent), two new `KioskPrefs` members,
manifest (permissions + `ImprovActivity`), and one ESPHome button in `PanelDevice`.

**When it runs** (never permanently):
- automatically if the panel has **no network 30 s after `KioskService` starts** (boot), unless
  `improv_auto` is off or Home Assistant answers on the dashboard all the same;
- on demand: `adb shell am start -n sh.edm.s1kiosk/.improv.ImprovActivity --ez improv true`
  (`--ez improv false` stops), or the HA button **"Start Wi-Fi setup (Bluetooth)"**
  (`button.s1_panel_start_wi_fi_setup_bluetooth` on a panel added before #63, `glassworks_panel_…` on
  one added before #260, `aqara_s1_plus_…` on a new S1, [Names](esphome.md#names); config category);
- for **10 minutes** (extended while connecting / after a failure), then advertising and the GATT
  server stop. After PROVISIONED it keeps advertising that state for 10 s, then stops (like ESPHome).
- In auto mode, if a network appears by other means it reports PROVISIONED and stops. On a panel that is already
  set up nothing on screen says so: the dashboard is back at once (`ImprovDone.JoinPath.showsCard`).

**Authorization** (physical action): the overlay's **Allow** button. Allowed for **2 minutes**
(spec suggests ~1 min; 2 gives time to type a password on a phone), restarted after a failed connect.
**Not now** stops Improv. Optional alternative: a proximity far→near approach
(`--ez improv_proximity_auth true`, off by default on a touchscreen because on a desk the VI5300 reads
"near" permanently and only fires on threshold crossings).

**Without a touchscreen** (the frame's `Input.NONE`, the lululemon Mirror; #611) nobody can press Allow.
There Improv starts **authorized for 5 minutes** when it starts with no network, and the setup screen says
"Send the Wi-Fi from a phone" with the countdown. After the 5 minutes it asks for authorization again,
and the setup hotspot opens if it can start (it waits for the window: 30 s + 5 min instead of 3 min). When it
can't (Wi-Fi switched off, or a failed start), the Wi-Fi step says why and how to set the panel up from a
computer. An approach opens the window again: approach authorization is on by default there, and on a
device without a proximity sensor the camera pane's presence is the approach. Both only while the panel has **no network**: an online panel
is never sent new Wi-Fi without a person. Once Wi-Fi joins, Improv ends as above. 5 minutes is the
exposure of an ESPHome device, which asks for no authorization at all.

**Capabilities** = `0x07`: identify, device info, scan Wi-Fi. Hostname (0x05) and device name
(0x06) are answered with error 0x02 *unknown RPC*: Android 10 doesn't let an app set the DHCP
hostname.

#### Verified protocol facts (sources checked 2026-11-09)

- Service `00467768-6228-2272-4663-277478268000`; characteristics `…8001` state (R/N), `…8002`
  error (R/N), `…8003` RPC command (W), `…8004` RPC result (R/N), `…8005` capabilities (R).
  [spec](https://www.improv-wifi.com/ble/), `improv-wifi/sdk-cpp` `src/improv.h`.
- States 1 authorization required, 2 authorized, 3 provisioning, 4 provisioned (0 "stopped" is
  internal to sdk-cpp/ESPHome and must never be advertised). Errors 0 none, 1 invalid RPC,
  2 unknown RPC, 3 unable to connect, 4 not authorized, 5 bad hostname, 0xFF unknown.
- RPC packet `[cmd, len, data…, checksum]`, checksum = sum of the previous bytes & 0xFF; data is
  length-prefixed UTF-8 strings. Wi-Fi settings = `[ssid, password]`; its result's first string is
  the redirect URL (omit for none). Identify has no result. Device info returns firmware name,
  version, chip, device name (spec allows OS name/version after them, but **py-improv-ble-client
  2.0.1 `DeviceInfoRes` rejects anything but exactly 4 strings**, so we send 4). Scan Wi-Fi is ONE
  result with (SSID, RSSI, auth) triples (spec rev 2.2), auth one of WEP/WPA/WPA2/WPA2 EAP/WPA3/WAPI/NO.
  Results are capped at 255 data bytes (sdk-cpp `RPC_RESPONSE_MAX_SIZE` 258) and at the
  notification MTU.
- Writes longer than MTU-3 arrive in pieces; we accumulate until `size-3 == len` (ESPHome
  `improv_ble_component.cpp process_incoming_data_`), drop stale fragments after 2 s, and also
  support prepared (long) writes.
- Advertisement: service UUID **and** service data UUID `0x4677` = `[state, caps, 0, 0, 0, 0]` in the
  same PDU, not in the scan response (spec rev 2.0+). Flags 3 + UUID128 18 + service data 10 =
  exactly 31 bytes, so the name goes into the scan response. HA's bluetooth matcher needs both
  (`improv_ble/manifest.json` at 2026.11.0: `service_uuid` + `service_data_uuid`
  `00004677-0000-1000-8000-00805f9b34fb`); `improv_ble_client.device_filter` and
  `ImprovServiceData.from_bytes` require exactly 6 bytes and a state of 1..4, and HA's config flow
  aborts on PROVISIONING/PROVISIONED (`config_flow.py _abort_if_provisioned`).
- HA's flow (`config_flow.py`): connect → read capabilities → menu (identify / provision) → ask SSID
  + password → if state is 1, show "authorize" and wait for a state notification ≠ 1 → write the
  Wi-Fi settings RPC (write with response) → wait for error ≠ 0 or the RPC result → shows the
  redirect URL, or chains to another integration's discovery flow (e.g. ESPHome) if one registers
  for the BLE MAC within `PROVISIONING_TIMEOUT`.

#### Verified on the panel (2026-11-09)

- Realtek RTL8821CS (BT 4.2): `isMultipleAdvertisementSupported()` = **false**,
  `bluetoothLeAdvertiser` = **present**, extended advertising false. Despite the first value,
  `startAdvertisingSet` (legacy PDU, connectable) **works**, and `setAdvertisingData` updates the
  state in place (seen from the Mac: `010700000000` → `020700000000` after tapping Allow).
- From the Mac (bleak 3.1 + py-improv-ble-client 2.0.1): found as "MagicPad S1 Plus" (the BT
  adapter name, unchanged) with RSSI around -50, `device_filter()` = True (HA would discover it),
  MTU 517, capabilities 7, `need_authorization` True, identify OK (screen wakes, card pulses, 3 beeps),
  device info `Glassworks, 0.1.0, Aqara Panel Hub S1 Plus/sun50iw10p1, Glassworks Panel` (the name is the
  friendly name since #266, "Aqara S1 Plus" on the S1), hostname RPC →
  error 0x02. Scan returned 0 networks because the app doesn't hold the location permission yet
  (see below). After `--ez improv false` nothing advertises the Improv service.
- **At the time not tested on the device**: sending Wi-Fi credentials / joining a network (unit
  tests + review only). The join itself (`WifiProvisioner.connect`) has since been used on panels
  through the web installer's Wi-Fi step, which shares it.

#### Joining the network on Android 10 (API 29) with targetSdk 35

From AOSP `android10-release` `frameworks/opt/net/wifi` `WifiServiceImpl.java`:
`addOrUpdateNetwork`, `enableNetwork`, `removeNetwork`, `reconnect` and `getConfiguredNetworks`
check `isTargetSdkLessThanQOrPrivileged()`, which is true for target < Q, privileged/system apps,
**device/profile owners**, and **apps holding the SYSTEM_ALERT_WINDOW app-op**
(`WifiPermissionsUtil.checkSystemAlertWindowPermission`). The panel already grants our app that
app-op (`frames/aqara-s1-plus/tools/install.sh`), so the "legacy" path works **without device owner** on this Android
version. (That SAW exemption is gone from Android 11; there only device owner works.)
`setWifiEnabled` is not covered: if Wi-Fi is switched off we report "unable to connect". With the switch on but the
client down (a few seconds after the panel's own setup hotspot stops, on a device without STA+AP) the join waits up to
15 s for the client instead, and says "The Wi-Fi radio didn't come back. Try again" if it never does (#197).

Order of attempts in `WifiProvisioner.connect()`:
1. Already connected to the requested SSID → success, config untouched.
2. Legacy (`device owner` or `SAW` on API 29): `addNetwork` (PSK / SAE / OWE / WEP / open, chosen
   from the scan result; transition WPA2/WPA3 → PSK) → `enableNetwork(id, true)` → `reconnect()`.
   Wait up to 30 s (ESPHome's timeout) for supplicant COMPLETED on that network with an IPv4;
   2 authentication errors = wrong password. Before that, up to 15 s for Wi-Fi to come on and 6 s for a first scan:
   about 51 s in the worst case, which the setup screen rounds to "up to a minute".
3. Otherwise `WifiNetworkSuggestion`: Android 10 shows a notification the user must approve, and
   never switches away from a working saved network, so this only helps a panel with no Wi-Fi.
   The overlay tells the user to approve it; waits up to 2 min.

On failure: our new config is removed (or the suggestion withdrawn), the previous network is
re-selected with `enableNetwork(prevId, true)` + `reconnect()` (autojoin otherwise), and the client
gets error 0x03 *unable to connect*; state goes back to authorized. On success the RPC result is
`http://<new-ip>:8099/` (the panel's setup page), then state 4.

**Location:** reading the current SSID/networkId (`getConnectionInfo` redacts them) and scan results
needs `ACCESS_FINE_LOCATION` **and** location mode on (`WifiPermissionsUtil.enforceCanAccessScanResults`).
Location mode is on (`location_mode=3`) on the panel; the permission is not granted. Without it the
app refuses to change networks while already on Wi-Fi (it couldn't tell the new network from the old
one) and the scan RPC returns an empty list. Grant it once with
`adb shell pm grant sh.edm.s1kiosk android.permission.ACCESS_FINE_LOCATION`
(`adb install -g` also grants it), or make the app device owner, which grants it to itself
(`setPermissionGrantState`).

#### Device owner (optional)

Needed on Android 11+, or if SYSTEM_ALERT_WINDOW is ever revoked. `device_admin.xml` needs no extra
policies (device-owner Wi-Fi rights aren't policy-gated); the existing `AdminReceiver` is used.

```sh
# needs: no accounts on the device (verified: 0) and a single user (verified)
adb shell dpm set-device-owner sh.edm.s1kiosk/.AdminReceiver
adb shell dumpsys device_policy | grep -A3 "Device Owner"
# rollback (escape hatch; `dpm remove-active-admin` doesn't work for non-testOnly apps):
adb shell am start -n sh.edm.s1kiosk/.improv.ImprovActivity --ez release_device_owner true
# clearDeviceOwnerApp also removes the active admin: re-enable lockNow screen-off with
adb shell dpm set-active-admin sh.edm.s1kiosk/.AdminReceiver
```

While device owner, the app can't be uninstalled (release first), and Settings shows "managed by your
organization". `adb install -r` updates keep working.

#### Open risks

- The connect path is used on hardware through the web installer's Wi-Fi step; over Bluetooth it is
  only lightly tested (vendor builds can differ from AOSP).
- Android uses a resolvable private address for advertising; it rotates (~15 min), so HA may
  rediscover the panel under a new address during a long provisioning window.
- If a saved (but not connected) network with the same SSID exists, `addNetwork` overwrites its
  password; a failure then removes it.
- The suggestion fallback needs someone to open the notification shade on a kiosk with hidden bars.
- Only one Improv client at a time is tested; notifications go to every subscribed client.

### From the web installer: Improv Serial + setup channel (over adb) ✅

The same setup channel also runs over the network, from the panel's own page at `http://<panel>:8099/setup`,
paired with a code the panel shows: see [Set up over the network](manage.md#set-up-over-the-network) (#34).

After installing the app, the web installer (kiln/, Tango over WebUSB) does the rest of onboarding
from the computer through two byte streams it opens with adb's `localabstract:<name>` service. Both
are abstract Unix sockets in the app, started by `KioskService` (`AdbSocketServer`, in the
[Improv library](../libs/improv/README.md)), and only accept
adb: the peer uid (`LocalSocket.peerCredentials`) must be 2000 (adbd as shell) or 0 (`adb root`)
(`AdbPeer`, `AdbPeerTest`); anything else is closed and logged. The USB connection, authorized with
the installer's adb key, is the physical authorization, so there is no Allow tap. Connections can
come one after another (or side by side, up to 4). The client side is the protocol source of truth:
the [`improv-serial`](../kiln/packages/improv-serial/README.md) package (`kiln/packages/improv-serial/`)
and `kiln/packages/setup-channel/src/channel.ts`.

**Wi-Fi: Improv Serial on `@s1kiosk_improv`** (`ImprovSerial.kt` in the [Improv library](../libs/improv/README.md), pure, `ImprovSerialTest`;
glue `frames/aqara-s1-plus/android/…/improv/ImprovSerialServer.kt`). [Improv Serial](https://www.improv-wifi.com/serial/) framing
(`IMPROV`, version 1, type, length, data, checksum) over the stream instead of a UART.
- State: Ready (authorized) from the start, or Provisioned when the panel is already on Wi-Fi (the
  installer then says so; new Wi-Fi settings are still accepted).
- Wi-Fi settings: state Provisioning, then joins through `ImprovController.connectFromInstaller` on
  the same `WifiProvisioner` as Improv via BLE (it turns Wi-Fi on first). Then state Provisioned +
  an RPC result with `http://<ip>:8099/signin`, or error 0x03 and back to Ready.
- Request state (+ the URL as a result when provisioned), request device info (`Glassworks`, app
  version, the frame's chip (`Allwinner A133` on the S1), and the friendly name as Home Assistant shows
  it, "Aqara S1 Plus" on the S1).
- Scan: a fresh WifiManager scan (Wi-Fi turned on if off; results on `SCAN_RESULTS_AVAILABLE` or after
  15 s at most, cached ones at once if the scan is throttled). Hidden SSIDs are skipped, one entry per
  SSID keeping the strongest, strongest first; one RPC result `[ssid, rssi, YES|NO]` each, then an
  empty result.
- A malformed packet (bad checksum or version, bad lengths, wrong strings) gets error 0x01, an
  unknown command 0x02. Neither passwords nor network names are ever logged, nor how long they are.

While the installer's join runs, the panel's setup screen shows it in its Wi-Fi step like any join
from the computer (`ImprovController.installerWifi`: connecting to <SSID> with WifiProvisioner's
progress, e.g. "Turning Wi-Fi on…" or "Waiting for Wi-Fi…", then connected or failed with the reason).

**Home Assistant and radio: the setup channel on `@s1kiosk_setup`** (`setup/SetupChannel.kt`, pure,
`SetupChannelTest`; glue `setup/SetupChannelServer.kt`). The core answers `state` and the Home
Assistant address; every pane's setup step (`PaneDefinition.setupSteps`, the radio's is in
`radio/RadioDefinition.kt`) adds its part of the state under its id and its own requests as
`<step id>.<op>`. `SetupChannelStepsTest` finishes every step with requests alone and pins the
replies Kiln gets (`kiln/packages/setup-channel/test/aqara-s1-plus-transcript.json`). One JSON object per
line, both ways:
- `{"id":1,"op":"state"}` → `{"id":1,"ok":true,"state":…}`. The state is channel.ts's `SetupState`:
  `ip` (wlan0 IPv4), `ha.discovered` (the HA address the app found itself: `ha_url_source` `mdns` or
  `esphome`, not `manual`), `ha.url` (the address in use, `KioskPrefs.haBase`, "" until known),
  `ha.signedIn`, `ha.added` (Home Assistant has added the panel, `KioskPrefs.haSeen`; false when that was left for later), `ha.signinUrl` (`http://<ip>:8099/signin` once there is an ip and an HA address),
  `ha.dashboards` (selectable dashboard labels once signed in),
  `ha.dashboard` (the current label), `ha.engine` (`browser` or `vitro`), and optional `ha.compatibility` (label to browser card count, -1 for the full frontend, absent for unchecked),
  `shards` (USB only, available official packages with their names, descriptions and required resources),
  `radio.mode` (RadioMode id), `radio.status` (RadioController's status text), `radio.options` (the
  radio's modes: id, label, detail, `experimental` only when true), `radio.helper`
  (root helper installed) and `radio.answered` (the panel's radio step is answered; an app that doesn't
  send `answered` restarts the radio on a same-mode request). Unknown optional fields are left out.
- `ha.set_url` (first name `set_ha`, which still works) with `url` (http/https only): applied on the main thread exactly as the `url` intent extra
  (dashboard URL setting saved, then the dashboard loads, after the reply. The app only restarts for it
  with Vitro on or on the legacy engine, when the dashboard's host or origin changes). The panel's setup screen moves on by itself.
- `ha.set_dashboard` with `dashboard` (a label from `ha.dashboards`): resolves the Lovelace dashboard URL on the panel's existing Home Assistant host, saves it, and reloads the dashboard in place. An optional `engine` changes the display mode. Older clients leave the current mode alone.
- `shards.install` takes an array of official catalog `ids` over USB. The panel verifies each package before installing and enabling it. Engine changes and newly enabled shards share one app restart after the channel closes.
- `panes.change` with `on` and `off` (pane ids, comma-separated): the Panes step's Continue, with only what was changed. Every
  other pane stays as it is. Its first version, `panes.set`, has only `on` and turns every other pane off. Kiln sends that
  to an app that doesn't know `panes.change`, with every pane as it is now and the radio among them unless somebody turned
  it off: `on` asks nothing of the radio. A radio role that waits for its frame's agent shows as on.
- `radio.set_mode` (first name `set_radio`) with `mode`: through `RadioController.request`, like the
  radio card on the panel's Panes step. Only the ids in `radio.options` (the radio step's options, `RadioStep.OPTIONS`)
  are accepted. Any other id, also a `RadioMode` id the step doesn't offer, is `ok:false` with
  "Unknown radio mode '<id>'." and changes nothing. The reply waits for its outcome: success (or still applying after 10 s) marks
  the panel's radio step answered (`setup_radio_done`); a refusal or error is `ok:false` with
  RadioController's reason (e.g. the missing root helper). The mode in effect already, running or on its
  way (`RadioStep.classify` OK or applying), only marks the step answered: no request, no helper
  restart, the same rule as the Panes card.
- `radio.answer`, no arguments: "Not now". Marks the radio step answered, closes what's open of it on the panel, and asks
  nothing of the radio. An older app answers "Unknown request" and is sent nothing more: its own screen asks once more.
  Its "off, not answered" can also be a role still on its way, which `set_radio` with `off` would end.
- `radio.set_allow` (first name `set_radio_allow`) with `allow`: who may reach the radio's TCP
  services, as the `Radio allowed clients` entity ([radio.md](../frames/aqara-s1-plus/docs/radio.md)).
- `radio.thread_join`, no arguments (#166): starts *Join Home Assistant's Thread network*, the same
  join as the button on the panel and in HA (`auth/ThreadJoin`), and answers at once. A join already
  running is left to run. Refused (`ok:false`) when `radio.mode` isn't `thread_router` ("The radio isn't
  a Thread router: …") and when `ha.signedIn` is false ("The panel isn't signed in to Home Assistant:
  …"). Its progress is `radio.threadJoin`, sent only in `thread_router`:
  `phase` is `idle`, `fetching` (getting the dataset with the panel's sign-in), `needs_admin` (the
  panel's HA user isn't an administrator: the panel shows a QR code for `adminUrl`,
  `http://<ip>:8099/thread`), `joining` (the dataset is fetched and handed to the radio), `joined` or
  `failed` (also when the radio reports an error after the hand-off). Until the root helper has taken
  the dataset and reported a new status, the phase stays `joining` and `role` is left out: the status
  before that is the previous network's. A dataset the helper doesn't take within a minute is `failed`
  ("the radio's root helper didn't take …"). `reason` says why for `needs_admin` and `failed`, in plain words. `role` is the radio's
  Thread role once it has a dataset (`detached`, `child`, `router`, `leader`, …). `idle` is also what a
  restart shows, so a panel already on a network reads `idle` with a `role`. After *Leave Thread network*
  (no dataset again) a finished join reads `idle` too. Never the dataset, network
  key or PSKc: `RadioThreadJoinTest` checks every reply and log.
- While connected, `{"event":"state","state":…}` is pushed whenever the serialized state changes
  (checked every 1.5 s, once the client has asked for the state).
- No secrets ever: no tokens, no API key, no passwords.

The intent hand-off this replaces (`--es wifi_ssid/wifi_psk`, results on logcat) is gone.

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

**Once the panel is signed in, it stays with its Home Assistant** (`discovery/HaChoice.kt`). A second one on the
network, such as a test instance, no longer takes the panel over:
- The panel remembers the mDNS `uuid` of the one it uses (`ha_url_id`). It learns it from an announcement that
  gives the address the panel is signed in at, while that address answers.
- It keeps its address for as long as that answers (asked twice, 2 s apart). When it doesn't, and the same `uuid`
  is announced at another address that answers, the panel uses that one and asks to sign in again (below).
- Any other Home Assistant shows as **Another Home Assistant on your network** under **Settings → Home Assistant &
  dashboard**, on the panel and on Manage, and changes nothing until somebody selects **Use it**. If the panel's own
  doesn't answer meanwhile, the *Can't reach Home Assistant* screen mentions it. So does a panel whose own moved
  before its `uuid` was learned: the two can't be told apart.
- A Home Assistant that announces no `uuid` (a very old one, or one behind a relay that drops it) is neither
  followed nor offered. If it moves, type its new address.
- An ESPHome client at another address counts only while the panel's API is encrypted, since that client has the
  panel's key, and only once the panel's own address is silent.

**Another Home Assistant starts afresh** (`discovery/HomeMove.kt`). When somebody chooses another one, in the settings or
on Manage, the question before it says who won't be able to use the panel anymore. The panel then clears its ESPHome key and that it
was added, closes every connection, signs out of the earlier one, ends the browsers and apps that were let in to Manage and the
API, unpairs Music Assistant, clears the timers it started, and forgets the address the radio let in. Setup offers **Add it in Home Assistant** for the new one. Camera passwords are the panel's own
and stay.
- The same Home Assistant (the same `uuid`) at a new address keeps the panel, and so does every update and restart. Manage's
  browsers and API tokens belong to an address, so those sign in again, and so does the dashboard.
- A sign-in made at the new Home Assistant before somebody answers stays, if the panel had heard that one on the network by
  then. Otherwise the panel can't tell the two apart, and asks for the sign-in once more.
- A panel that was Glassworks Pocket in between and comes back with another home asks too (`pocket/HomesMove.kt`). With the same
  home nothing changes, also at a new address.
- **Reset the panel** keeps the key, and remembers who has it. Set up with another Home Assistant afterwards, the panel asks.
- Two installations may give the same address (`homeassistant.local`). Where both are heard, the address says nothing about
  which one is there. Where another one announces itself at the panel's own address, only the settings have the two rows, also after a reset.
- Where the panel doesn't know whether it's another one (a typed address, one it hasn't heard on the network) or nobody
  was asked (setup, Kiln, the `Dashboard URL` entity), nothing ends by itself. Setup asks at Add it, where somebody can tap
  an answer and there's no settings PIN. An address that discovery followed by itself is asked about only after ten minutes:
  the Home Assistant with the panel's key usually connects from there before that, and then it's the same one. Otherwise **Settings → Home Assistant & dashboard** asks, on the panel and on
  Manage: **… can still use this panel** ends it, and **It's the same Home Assistant** keeps it.

A dashboard URL set by hand on a `.local` host (`http://homeassistant.local:8123/…`) loads through
the address discovery stored, on Android 6 to 11, whose resolver can't look up `.local` names (#449).
The setting keeps the name; the engine's secure-context host, the sign-in base and relative media URLs
use the address. A failed load browses for Home Assistant again, in case DHCP moved it, and a new
address is loaded like any new one (below). `https://` URLs keep the name, since the certificate is for it.
Android 12 and later load the URL as set.

Finding Home Assistant doesn't restart the app on GeckoView. Its host has to be on Gecko's list of secure
contexts (the microphone over plain http), and Gecko takes a new list while it runs (`GeckoEngine.readdress`,
`SecureHosts`): `dom.securecontext.allowlist`, on the **default** branch only. A value on the user branch is
saved in Gecko's profile and would count for more than the app's own list at every later start. The same list
goes into the prefs file. The page loads once Gecko has confirmed it, and if it doesn't within 2 seconds the
app restarts as before. How Gecko behaves was tried in a small app of its own around GeckoView 159, not in this
one: [gecko-live-secure-hosts.md](research/gecko-live-secure-hosts.md).

It does restart the app on a panel with Vitro, for now, and on the legacy engine, which holds every page to the
origin it starts with. When the setup screen is up at that restart, the new process puts it up
again at once (`setup_up_at_restart`, read once).

Either way, for the first 20 s the Sign in step says *Connecting to Home Assistant…* until the page shows
whether a sign-in is needed: Home Assistant's login page asks for one, and a session the page already has
goes on. So Home Assistant's page never shows between the Wi-Fi step and the sign-in (a Mirror run,
2026-11-20). On a frame without touch, the screen stays on for as long as the setup screen is up.

### 4. Login without typing on the panel: QR sign-in + external auth ✅

This is the part that removes the login screen. Implemented in `auth/` (`OAuth.kt`,
`SignInServer.kt`, `HaAuth.kt`), the setup screen's Sign-in step (`setup/SetupOverlay.kt`, formerly
`SignInOverlay.kt`), `MainActivity` and
`assets/extension/content.js`. Verified details:

- **IndieAuth** (HA 2026.11.0 `components/auth/indieauth.py`): `verify_redirect_uri` accepts a
  redirect_uri with the same scheme + netloc as the client_id without fetching anything.
  `_parse_client_id` accepts any *local* IP host (192.168.x is fine). `/signin` builds both from
  the `Host` header the phone used: `client_id=http://<panel-ip>:8099/`,
  `redirect_uri=http://<panel-ip>:8099/callback`. HA's authorize page loads for them (GET checked
  against this HA).
- **Login flow → callback** (`login_flow.py`, frontend `src/data/auth.ts` `redirectWithAuthCode`):
  when the flow finishes, the redirect_uri is checked and the browser goes to
  `<redirect_uri>?code=<code>&state=<state>` (plus `&storeToken=true` if ticked).
- **Token endpoint** (`components/auth/__init__.py` `TokenView`): form-encoded.
  `authorization_code` + `code` + `client_id` returns `access_token`, `refresh_token`,
  `expires_in` (1800), `token_type`, `ha_auth_provider`. Codes are single use and expire after 10
  min (`{"error":"invalid_request","error_description":"Invalid code"}`).
  `refresh_token` + `client_id` must use the *same* client_id the token was issued to, otherwise
  `invalid_request`. A revoked token gives `invalid_grant`. `POST /auth/revoke token=…` always
  answers 200.
- The panel keeps `{refresh_token, client_id, ha_base}` in the private `auth` prefs (never
  logged). The access token is cached until 60 s before `expires_in`. `invalid_grant` /
  `access_denied` on refresh deletes the token and shows the sign-in screen.
- **External auth** (frontend 20261028.4, the version HA 2026.11.0 pins). `src/data/external.ts`:
  `isExternal = window.externalAppV2 || window.externalApp || webkit… || ?external_auth=1`,
  evaluated once at startup. `external_auth.ts` throws unless `externalApp` exists, calls
  `externalApp.getExternalAuth(JSON.stringify({callback:"externalAuthSetToken", force?}))` and
  waits for `window.externalAuthSetToken(true, {access_token, expires_in})` (or `(false)`). On
  logout it calls `revokeExternalAuth('{"callback":"externalAuthRevokeToken"}')`, and the app
  answers `window.externalAuthRevokeToken(true)`. If `externalApp.externalBus` exists,
  `createExternalAuth` *awaits* `config/get` over the bus, so the bridge answers it with
  `window.externalBus({id, type:"result", success:true, result:{…}})` (asynchronously, because the
  frontend registers the id after the call). The other answer-expecting messages
  (`entity/add_to/get_actions`, `matter/share_device`, `webrtc/stream/start`) get
  `success:false`. Fire-and-forget messages are ignored. The callback names match the Companion
  app's `FrontendJsBridge.kt` (`EXPECTED_GET_AUTH_CALLBACK` / `EXPECTED_REVOKE_AUTH_CALLBACK`).
- The content script installs `window.externalApp` (`createObjectIn` / `exportFunction`) only on
  pages loaded with `external_auth=1`. The app adds the flag to every top-level page load on the
  signed-in HA origin once a refresh token exists (`onLoadRequest`), so a page on another origin
  (Home Assistant moved, #467) gets no flag although a token exists. Tokens are only given to
  top-level pages on the signed-in HA origin. **Without a refresh token nothing changes**: the
  GeckoView's own cookie/localStorage session works as before.
- The sign-in screen (now the setup screen's Sign-in step) appears when the GeckoView lands on HA's
  `/auth/authorize` (logged out) and there is no refresh token, after a sign-out, or when Home
  Assistant moved (a token is stored, but for another address; see below). It goes away by
  itself when the token arrives. `--ez show_signin true` previews it without touching the session.
- **Home Assistant moves (#467).** The sign-in is for the origin it was issued at (`ha_base`). When the
  dashboard's Home Assistant has another origin (DHCP moved it and discovery found the new address, or https
  was turned on at the same host), the panel asks to sign in again: the Sign-in step shows instead of HA's
  login page, with "Home Assistant moved to a new address. Sign in again." (or, when somebody chose another
  Home Assistant with **Use it**, a line that says so), and its QR code works on a frame
  without touch. On a screen nothing else can wake, the step wakes it and keeps it on. The phone's setup page
  and Manage say the dashboard isn't signed in and offer the sign-in, HA's *Signed in* sensor says `no`, and
  the settings menu drops its Dashboard sign-in row, as with no sign-in.
- **Signing out** is in the panel's settings, under **Home Assistant & dashboard → Dashboard sign-in**, on its Manage page, and as
  Home Assistant's *Sign out* button on the panel's device. All three do the same: the panel has Home Assistant end the sign-in,
  clears the person's messages and asks for a new sign-in. Its key, its place in Home Assistant, the address and the settings
  stay. If Home Assistant doesn't confirm, the panel is signed out all the same, and its settings and Manage page say where to
  remove the sign-in there, until somebody signs in or the app restarts.
  The tap counts at once: the panel's sign-in is gone before Home Assistant is asked. A sign-out is finished after a restart
  too, and until Home Assistant confirms it the settings say what is left to do.
- The token goes to no address other than the one the sign-in is for. While the dashboard is elsewhere it
  goes nowhere: no refresh, no cached token, no revoke. Signing in again stores a new sign-in. The old refresh
  token stays in the old Home Assistant, under your profile, Security, Refresh tokens, where you can delete it.
- The sign-in never follows a move by itself, because discovery can't prove which device answers at the new
  address. HA's mDNS `uuid` is public, and anything on the LAN can advertise it with its own `internal_url`
  and a copy of `/manifest.json`. That's also why the panel looks at a new address only once its own is silent.

The original design notes:

- **QR → phone → HA OAuth.** The panel runs a tiny HTTP server (e.g. `:8099`) and shows a QR code for
  `http://<panel-ip>:8099/signin?<six letters or digits>`. Those are new with every new code (`SetupSignals.code`) and only let the
  panel's screen follow the phone that scanned this one ("Now sign in on your phone"). They protect nothing: without them the
  page signs in just the same. It says what signing in is for (#63: "Sign in this panel.",
  the Home Assistant address, and that the panel never sees the password); its *Continue to Home
  Assistant* (`/signin/continue`) redirects the phone to HA's standard OAuth endpoint:
  `/auth/authorize?client_id=http://<panel-ip>:8099/&redirect_uri=http://<panel-ip>:8099/callback`.
  HA uses IndieAuth: the client is identified by its URL, so nothing has to be registered in HA. The
  user signs in on the phone. HA redirects the phone back to the panel with an auth code, and the panel
  exchanges it for a **refresh token** (`/auth/token`). The phone shows "Panel signed in.". The Thread
  join's QR code (`/thread`) works the same way: a page that asks for an administrator, then
  `/thread/continue`. The panel's setup page starts the same flow in its own tab with
  `/signin/continue?then=setup`; its callback goes back to `/setup` instead (#453). Kiln over USB opens
  `/signin/continue?then=kiln` in a pop-up; its callback closes that window, and Kiln moves on when the
  panel reports the sign-in. The pages are one template in `SignInServer.kt` (system font, inline mark, dark
  or light as the phone is). Once the panel is signed in, `/signin`, `/signin/continue` and `/callback` no
  longer replace that sign-in for anyone on the network: only a browser signed in to the Manage page may,
  and only when that sign-in started from it. After a sign-out, a revoked token or a move of Home
  Assistant the panel isn't signed in, and the pages work for anyone again. Like the Manage page, they answer
  only to the panel's own names (its addresses, `localhost`, its `.local` names), so a page on another site
  can't reach them by DNS rebinding.
- **PKCE.** The callback is plain HTTP on the LAN, so both sign-ins (this one and the Thread join's
  admin sign-in) use PKCE (RFC 7636, S256). Each attempt gets a fresh secret that stays on the panel.
  HA gets its hash at `/auth/authorize` and the secret itself at `/auth/token`, so a code read off the
  phone-to-panel callback can't be redeemed by anyone else. It doesn't protect the panel's own request
  to HA: if HA is on plain `http://`, that request and its tokens can be read on the network as before.
  HA checks PKCE from 2026.10 on (verified against 2026.11.0, 2026-11-11); older versions ignore it and
  sign in as before.
- **External auth bridge.** The HA frontend supports being embedded by an app that owns the tokens.
  This is how the Companion app avoids the login page. Load the dashboard with
  `?external_auth=1` and expose `window.externalApp.getExternalAuth()/revokeExternalAuth()` (our
  built-in web extension can inject it). The frontend then asks the app for an access token, and the
  app mints it from the refresh token. No login page, sessions don't expire, and **revoking** is
  standard: HA → Profile → Security → refresh tokens.
- Recommended: a dedicated non-admin HA user for panels (e.g. "Panel"), so a stolen panel can't
  administer HA. On a wall panel with touch, setup can create one for you right after **Add it**
  when you signed in as an administrator (see step 3b below).

Alternatives, kept as options:
- **Sign in on the panel** (works today). Uses the on-screen keyboard.
- **Paste a long-lived token** into a `text` entity on the panel's ESPHome device page in HA (no
  typing on the panel, but tokens never rotate; HA text entities allow up to 255 chars, enough for a
  JWT).
- **`trusted_networks` auth provider** with `allow_bypass_login`. Truly zero-touch, but needs YAML
  edits, a static panel IP and a security trade-off. Document only.

**Verified end to end on the panel (2026-11-09):** QR flow → HA login (as a non-admin user) →
`/callback` stores the refresh token → the panel reloads HA with `?external_auth=1` and the frontend
connects with app-minted access tokens (no login page). The sign-in survives a full app restart
(fresh refresh), and HA shows `sensor.<panel>_signed_in = yes`. Two GeckoView 159 quirks were found and fixed
on the way:
- Replies to `browser.runtime.sendNativeMessage` never reach the page (the parent logs
  "Invalid event data for callback", and the promise rejects with `undefined`). All app ↔ page
  request/response now goes over the long-lived native port with request ids (`content.js` `request()`,
  `PageMessages.onMessage`).
- `GeckoBundle` has no `Long`; reply fields must be Int, Double, String or Boolean (`expires_in` is sent as Int).

### 5. Which dashboard ✅

- ✅ ESPHome **select** `Dashboard` (`select.s1_panel_dashboard` on a panel added before #63, `glassworks_panel_`
  on one added before #260, `aqara_s1_plus_` on a new S1, [Names](esphome.md#names); object_id `dashboard`) on the
  device page. Options: **Default** (HA's root, i.e. the user's default dashboard), then every
  Lovelace dashboard by title, Overview too if it has a dashboard of its own (duplicates get the `url_path`
  appended), then **Custom** only while
  the saved URL matches none of them. Choosing one saves the dashboard URL and reloads; the URL stays
  on the same HA host, so no restart for the secure-context hosts. Default goes back to `auto` when
  discovery found that same HA, else to `<ha>/`. Code: `dashboard/DashboardOptions.kt` (pure,
  `DashboardOptionsTest`), `PanelDevice`.
- ✅ Current state: `auto` and `<ha>/` → Default; `<ha>/<url_path>[/view][?…]` → that dashboard (`<ha>/lovelace…`:
  Overview); any other path or host → Custom.
- ✅ **Where the list comes from:** the logged-in HA frontend in the GeckoView, so it works with
  today's cookie session as well as with external auth. `content.js` calls the page's own
  `document.querySelector('home-assistant').hass.callWS({type: 'lovelace/dashboards/list'})`
  (through `wrappedJSObject`, callbacks via `exportFunction`) 5 s after an HA page loads (retrying
  every 5 s for 3 min until `hass.connected`), then every 10 min. It sends
  `{type: "dashboards", json: "[{url_path,title}]"}` fire-and-forget on the native port (a JSON
  string, so no GeckoBundle typing issues). `PageMessages.onMessage` only accepts it from the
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

### Setup screen ✅

`setup/SetupOverlay.kt` (UI), `setup/SetupState.kt` (rules, pure, `SetupStateTest`), wired in
`MainActivity`. A native full-screen overlay over the page, drawn in #1878. On one side the stack of plates, on the other
the step's words and choices: a heading, a line, the step's own view, and one white button.

**The stack holds things up** (`setup/SetupStage.kt`). Each empty plate stands up, turns to face you with something to scan
or to look at, and lies down lit once the panel has it: your home, you, your dashboard. In between, a drawn phone
(`setup/PhonePicture.kt`) shows the three taps that add the panel in Home Assistant. Everything turned on lands on your plate
as a small tile. The last plate opens into the real dashboard. The screen only says what there is (`SetupStage.Scene`), and
the stage finds the way there from what was. The same scene again moves nothing.

| File | What it has |
|---|---|
| `setup/StageShape.kt` | Where everything is, in dp: five screens laid out by hand, each once more for letters 1.6 times as large or more. Any other screen is the one it's most like, stretched |
| `setup/StageClock.kt` | One clock for everything that moves on the stage, so a test or a mock-up can stop it at any moment |
| `setup/StagePaint.kt` | How glass looks: clear, lit, its rims, the rings and the beam. Everything soft is made once for a light, nothing blurs |
| `setup/SetupWords.kt`, `setup/SetupColumn.kt` | The words: they come in line by line and go together. What doesn't fit over the buttons scrolls, and the buttons stay |
| `setup/SetupPieces.kt`, `ui/LitGlass.kt` | The button that turns into the wait, lists and tiles |

While the panel looks for something, rings go out from the stack. When something went wrong there's a rose dot before the
words that say what, and the light goes low.

One light is behind all of it (`setup/SetupLamp.kt`, the shared `ui/Uplight.kt`). It comes from a lamp at the foot of the
screen, or under the stack where that stands over the words. How far it reaches is the progress (`SetupStage.LEVELS`), and
where it stands belongs to the step (`StageShape.lamp`). It has the brand's sky and violet until the panel is signed in, and
then the two colors of Home Assistant's default theme, where it has some that glow on night (`ui/SetupLight.kt`,
`HaGatewayClient.greeting`): they spread from the lamp over the glass.

Some moves a small processor may not hold (`setup/SetupMove.kt`), in the order a panel gets them back: a home's colors
spreading, what stands up from the stack, the words line by line, the band of light at the end, and the soft glow. A panel
without one takes the shorter way there: everything is still shown, only at once. A device that Android calls low on memory has
none of them, a 32-bit app process, as on the S1, has `ON_32_BIT`, and all others have all. The welcome picks its level by
what its own frames cost, but that is 3D graphics and says little about these. `tools/perf/setup_moves.py <serial>` counts the
frames of each move, and of those that come together, as a preview. None of it has been measured on a real S1 yet.

Shapes: the stack is beside the words on a screen wider than 1.2 times its height, and over them on a square one or one
that stands upright. On a small square one, what's held up stands beside the words. Nothing draws the whole screen as one
layer. With animations off every scene is its own last picture, and what loops (the rings, the phone, the ring in the
button) holds still.

Before the first step, once, a new panel says **Welcome to Glassworks** (`welcome/`). It goes on from the boot screen's
last picture: `LoadingOverlay.hold` keeps that one, and `WelcomeScene` takes its stack, wordmark and line from where they
are. The stack bursts, its pieces come back as the mark, and only then the words come. A finger drawn over it leans the plates. Everything goes on under it: Wi-Fi, discovery and Improv wait for nothing, and a restart that Home Assistant's
address needs waits until it's over. It leaves with **Get started**. By itself it leaves 3 seconds after its words are there where
nobody can tap, or where Kiln or a phone is setting the panel up already; and after 20 seconds without a touch (a
minute with TalkBack). `WelcomeSeen` remembers it for the whole install: on the generic app it
comes before the question whether this is a panel or a phone, and whichever is picked doesn't show it again. A panel
that was set up before the app had it never sees it, and one that was reset does. While the panel's screen is off it draws
nothing and goes on from there afterwards; its time to leave runs on in the dark.

With a settings PIN on a panel that was set up before, there is no welcome: Wi-Fi setup stays behind the PIN (#4426), and
the welcome is no way around it.

It is drawn with OpenGL ES 3 on a thread of its own (`WelcomeGlass`), from numbers that depend on nothing but the time
(`WelcomeShow`). Before its first picture it draws its most expensive moment out of sight and takes the most a frame has
time for (`WelcomeLevel`); it goes down a level if the panel turns out slower. While the app still starts it already makes
its context and programs (`warmWelcome`). Without OpenGL ES 3, or below 30 frames a second at the lowest level, three
plain screens fold into the mark instead; with animations off it's a still picture. A graphics driver that takes the app
down can't keep a new panel from its setup: the first picture is a try (`GlassTry`), and after one that never ended the
next start shows the plain one. `WelcomeFramesTest` draws its moments on the emulators CI has for main. The log says which one ran and why
(`Glassworks.Welcome`, "ran as"). What it costs on a panel: `tools/perf/welcome.py <serial>`, and how long a boot takes to
the button: `--boot`.

The order is Wi-Fi → Home Assistant (sign in, add it) → Panes (choose, then each pane's own steps while that pane is
on) → the device's own steps → Done (`SetupFlow.ids`): nothing a pane asks needs to come before signing in, and the
radio's Thread router can then join Home Assistant's Thread network from its own step. The arrow at the top left goes back
to the step before, if it's done (in a preview, to any), and within a step to its scene before. A step that is done says so
and leads with **Continue**, with the way to change it second. Two moments are the screen's own and hold no step back:
**There it is**, once, before the panel's first sign-in, and **Hi, <first name>** for two seconds right after it.

Each scene has one white button at the most. Exact names, rare ways and technical reasons are behind **More**
(`setup/SetupMore.kt`). `WifiHere` and `HomeSearch` decide what a step shows and fill the screen's words and buttons through
one small interface (`SetupScene`); how those look is `SetupOverlay`'s. All waiting times are in `SetupTimes`.

1. **Wi-Fi** (`setup/WifiHere.kt`): "Let's get you online".
   - **The panel lists the networks itself** where the app may join one (`WifiProvisioner.legacyApiAllowed`) and read the
     scan (`ImprovController.joinsHere`): three at first, the rest behind "More networks". `NetworksHere` scans while the
     list is up, every 35 s at the most often (Android allows an app four scans in two minutes), and a network that stays
     keeps its place. A tap asks for the password, or joins an open network at once. The password is in its field and
     nowhere else: hidden until the eye is tapped, no autofill, no saved state, and gone once the panel is online or another
     network is picked. What goes wrong with the password comes back to it with the letters still there; a network that
     didn't answer has **Try again**. While somebody picks a network the setup hotspot doesn't open by itself.
   - **Elsewhere Android's own page does it**: "Choose a network" opens `Settings.Panel.ACTION_WIFI` (falls back to
     `Settings.ACTION_WIFI_SETTINGS`), but not where that page forgets the saved networks (`WifiSettingsWay`).
   - **"Use your phone instead"** opens the setup hotspot, after one line about the permission Android asks for.
   - **Bluetooth** (Improv) listens by itself from the moment setup asks for Wi-Fi (`provisioning/ImprovListening.kt`), and
     starts again when its ten minutes are over. The screen says nothing of it until a phone connects: "Get Wi-Fi from your
     phone?", **Allow** or **Not now**. It doesn't interrupt somebody who types. Until then it neither wakes the screen nor
     keeps it on. Without touch `ImprovSelfAuth` has its own rules. While the setup screen is up the separate
     `ImprovOverlay` window is never shown (`ImprovController.InlineHost`).
   - **Wi-Fi from a computer or the setup page** goes through the same join, and says where it came from.
   - Online, the step says "You're online" with the network's name (without the location permission, "Wi-Fi") or "With a
     cable". "Use another network" opens the list, and a join that fails says which network the panel is still on.
   - **"Use as an app instead"** is for whoever tapped "Wall panel" and meant the phone or tablet in their hand: it goes to
     Pocket's setup. It shows only in an app that can be Glassworks Pocket, on a device that isn't a wall panel and that Kiln
     didn't prepare, and only until somebody has signed in, Home Assistant has added the panel or it has a PIN
     (`FirstRun.mayStartOver`, asked at each draw and once more at the tap). An address nobody typed or picked is forgotten,
     as the last thing before the app starts again.
2. **Sign in** (under Home Assistant). First the panel **looks for the home** (`setup/HomeSearch.kt`): "Looking for your
   home", after 6 seconds "Still looking", after 12 "Where's your home?" with **Look again**, **Type its address** and
   **Change Wi-Fi**. It goes on looking all the same (`HaDiscovery.findAgain`), and a home that answers late is taken, unless
   somebody is typing. With more than one it asks "Which one is yours?" (`HaDiscovery.homes`); until somebody picks, the first
   one stays, where the last one to answer used to win. One that was picked stays until somebody picks again, which the code's
   back arrow leads to. A typed address that doesn't work stays in its field, with why under it (`discovery/NoHome.kt`, the
   same words here and in Pocket's setup): the name wasn't found, nothing answered, the connection was refused, something else
   answered, or the certificate isn't trusted, is for another address, has expired or isn't valid yet. For HTTP 502, 503 or
   504, setup suggests waiting a minute before trying again. Home Assistant may still be starting, or a proxy may be
   unavailable. For other unexpected answers, setup suggests checking the port and whether to use HTTP or HTTPS.
   On Android 9 and earlier, a TLS version mismatch points to **Intermediate v6** in Home Assistant's
   [Settings → System → Network → HTTP server → SSL profile](https://www.home-assistant.io/integrations/http/).
   This lets the device use TLS 1.2. If a reverse proxy handles HTTPS, it needs to accept TLS 1.2 there instead.
   Certificate errors take priority. A connection closing during the handshake alone doesn't identify the cause.
   Where an address was tried in several ways, the reason that says most is the one shown. Discovery logs the source,
   protocol, result and elapsed time of each probe without the home's name or address.
   Glassworks Pocket's setup runs the same search, with the same words and times (`pocket/setup/SearchScenes.kt`). Only what
   there is to check is its own: a phone may be out. Without Wi-Fi it says so at once, and "Look again" then looks for 1.8
   seconds (`FIND_NO_USE_MS`), as there's nothing to find.
   The code comes once the pick is saved, so it never leads to another home.
   Then "Scan to sign in", the QR code, and "Sign in on this panel instead". The screen follows the phone
   (`SignInServer.Phone`, `SetupSignals.phone`): "Now sign in on your phone" once it opened the code, "Here's a new code"
   when that ran out, "That didn't work" when Home Assistant said no. It is answered by a refresh
   token, or once the dashboard loads while a later step still waits (a panel signed in with a cookie
   session). "Sign in on this panel instead" is the same sign-in on the panel's screen (#633,
   `auth/PanelSignIn.kt`): the page loads HA's `/auth/authorize` with the client_id `<HA>/glassworks/` and the
   redirect_uri `<HA>/glassworks/callback`, both on HA's own origin, so the legacy engine loads it and HA shows its
   plain login page. The app takes the redirect back before the page loads it, trades the code (with PKCE) and stores
   the refresh token as the QR code's callback does. A session the page already had never counts: the login page
   shows anyway. If the trade fails, the Sign-in step comes back over a new login page. Without touch it shows the setup page's QR code until Home Assistant has added the panel,
   then the sign-in's own. If Home Assistant added the panel first, Add it is green and Sign in current.
3. **Add it** (under Home Assistant): done once an ESPHome client whose Hello says "Home Assistant"
   **subscribes to states**. HA's config flow only probes DeviceInfo during discovery, so a plain
   Hello doesn't count. `ApiServer.onStatesSubscribed` → `PanelDevice` persists `ha_seen` and
   notifies `SetupSignals`. Until then the step shows the three taps in Home Assistant (Settings, Devices & services, Add).
   What to do after a reinstall, and the panel's IP with port 6053 for adding it by hand, are under More. In the first 2 min
   after the app starts, Home Assistant may still connect on its own (an entry it already has), and the waiting line says so
   (#665). Without touch, once signed in, it waits for Home Assistant to add the panel (#484). **Do this later** persists
   `setup_ha_skipped` (for kiosk-only use without the ESPHome device).
3b. **Give this panel its own account?** (`SetupFlow.ACCOUNT`, `auth/PanelAccountWorkflow.kt`, `setup/PanelAccountScene.kt`),
   wall panels with touch only, during first setup only (never on a panel already set up, never in Glassworks Pocket, and
   never over Manage, ESPHome, the setup channel, a shard, or a web page): if the fresh setup sign-in is an administrator
   and Home Assistant exposes the `"homeassistant"` auth provider (`/auth/providers`), setup asks once after **Add it**
   whether to give the panel its own non-administrator account. If the chosen dashboard (or Home Assistant's default
   dashboard) is administrator-only (`require_admin`), the screen says so up front. After a clear tap on **Create an
   account**, Glassworks writes to Home Assistant to create one user exclusively in the fixed `system-users` group
   (`config/auth/create`), creates a login (`config/auth_provider/homeassistant/create`) with a random username suffix
   (`wall_panel_<6 alnum>`) and an ephemeral random password kept only in memory for seconds and never stored, shown, or
   logged, signs in as it over `/auth/login_flow` with PKCE S256 (at most one login flow per tap), verifies
   `auth/current_user` is the created user and not an administrator, waits 5 s and refreshes the new token once more,
   atomically stores the new sign-in while placing the old administrator token in `ending_signins` (an ordinary ending
   sign-in, never restored), then revokes the administrator token, proves `400 invalid_grant`, waits 5 s, proves
   `400 invalid_grant` a second time, and removes the ending entry before showing **The panel has its own account**. If
   either check fails, the screen shows **One thing is left to do** while holding the ending entry for **Try again**; after
   **Continue** or an app restart, `HaAuth.finishSignOuts` retries ending it in the background (requiring two confirmations at least 5 s apart before settling, and slowing down to every 10 minutes after the first 10 tries until Home Assistant answers, rather than forgetting it; when proven, it clears the recovery record and advances the open screen to Done). A non-secret recovery record
   in `setup.xml` (never the password) lets the panel try to clean up any half-made
   user created by this run after a crash or connection drop, and names the user when cleanup cannot be confirmed. On a panel using such an account, the Sign out and Reset
   confirmations note that the user stays in Home Assistant until deleted there. **To undo it**: delete the user in Home
   Assistant under **Settings → People → Users**, then sign in again on the panel.
4. **Panes**: "What should it do?", one tile per pane that offers one (`PaneDefinition.setupChoice`), and one for each of
   our own shards the panel can add (`ShardsInSetup.AMONG_PANES`: Photos and Intercom), two to a row, scrolling above
   Continue when they don't fit. One Continue answers both (`setup/PanesQuestion.kt`). It
   only chooses. The radio has no tile here: its own step asks whether to use it (`PaneChoice.asksItself`). Kiln still
   offers it as a card. **Continue** applies every card off the main
   thread, each within 30 s: voice, music and the wall base set their on/off (`PaneSwitch`), which the
   panel applies at once, with no restart (#67); the radio's switch off sets the mode Off through
   `RadioController`. A refusal, or a card
   that doesn't answer, shows with every problem listed and keeps the step, with **Try again** and **Go on without
   it**; the cards are locked while it applies. Then each pane that is on has its own steps under
   Panes (`PaneDefinition.setupSteps`, each with a `title` for its row and a `screen` for the card).
   A pane with steps but no card is left out, with an error in the `Glassworks` log.
   **Radio**: "Got smart lights or sensors?" has three choices on top of the radio's modes (`radio/ui/RadioAnswers.kt`), the
   same ones as Kiln and in the same words: "Join the network you have" (Zigbee or Thread repeater), "Connect new devices
   here" (Zigbee coordinator or Thread border router) and "Not now". Zigbee or Thread is asked inside the choice that's
   picked (`RadioTechChoice`), with one line that says what it makes of the panel; Continue waits for it. Nothing is
   recommended, and nothing reaches the radio before Continue. A fresh panel opens on "Not now", and one whose radio has a
   role on that role. "Not now" never asks
   anything of the radio: it answers the step and leaves the radio as it is. After a try that failed, **Turn off** stands beside
   **Try again**; a role that stays broken is shown in Settings. A request the radio didn't take in time is given up.
   Joining a Thread network isn't offered where Home Assistant has none; joining a Zigbee network still is. Setup asks for
   that as soon as the panel is signed in (`HaThreadClient.hasPreferred`, which never asks for the network's dataset); an
   account that isn't an administrator can't see it. All four modes' names are under More.
   Continue applies it through the same request as the installer's `radio.set_mode`, within 30 s. Then the mode's follow-up card,
   the one Settings → Radio shows: the ZHA serial path, the QR codes, or the Thread join, which starts by itself after "Join the network you have" with Thread if the radio says it has no network. The
   step stays until its Continue. Answering persists `setup_radio_done` (so does a mode set from the
   web installer over the setup channel). A panel set up before the radio step existed has it marked
   done once at the first start of the new build (`RadioDefinition`'s one-time check: a known HA,
   `ha_seen`, an API key, a skipped HA step or a stored radio mode), so it never sees it.
5. **Shards** (`ShardsStep`, #1878), "Add a little extra?", only on a touch screen, in an app that has shards, while the
   panel can run an official one it doesn't have (`PanelExtensions.offers`) that wasn't asked about with the panes. One that
   isn't ours says who made it. All off to start with. Continue downloads the
   picked ones one after the other and goes on when they're in, or after 12 seconds while they still come. Each
   tile says what its shard uses. One that fails is said in one line and can be picked again; the next Continue goes on.
   What became of each is kept on disk (`extras_outcome`) until it was told: once setup has moved on, on the dashboard
   (`setup/ShardsNote.kt`). A download that the app's restart cuts off starts again once. A new shard starts with the app,
   so setup restarts it once at its very end, as for Vitro below, unless another one still comes: then the note on the
   dashboard has the restart. With none to offer (they need Android 8) there's no such step. Kiln's own shards screen answers this one (`shards.install`, or `panes.set`,
   which comes after it).
6. **This device** (`ThisDeviceStep`, #403), "Make it feel built in", only on a touch screen with no frame of its own that
   lacks the home screen or the device admin Kiln grants: a row each, and one for silent updates where "Install unknown
   apps" is all they need (Android 12+). A tap on a row asks Android for it. Continue answers the step whatever is allowed.
7. **Silent updates** (`SilentUpdatesStep`, #422), only when updates ask for a tap, there's a way to change
   that, This device didn't have the row, and only on a screen that takes a tap: Android 12+ with "Install unknown apps"
   off opens Android's page for it; Android 6 to 11, or a release that targets too low an API, says a device owner skips
   the tap (QR code to Kiln); an S1 whose boot image has no update service says Kiln adds one. Continue or Not now answers
   it (`setup_silent_updates_answered`), and so does `silent_updates.answer` over the setup channel. A panel set up
   before the step existed has it marked answered once, at the first start of the new build.
8. **Dashboard** (`DashboardStep`): "Familiar or faster?" (Browser or Vitro; `RECOMMENDED` says which one setup recommends), then "Which dashboard opens first?", the home's dashboards as a list.
   The stack holds up a picture of the one that's picked (`setup/DashboardSketch.kt`), drawn as Pocket's setup draws it
   (`dashboard/DashboardOutline.kt`, `OutlineArt.kt`): the first view's headings and cards by kind, size, name and what they're about,
   where Home Assistant puts them on this screen, in the home's own colors. It's read from the dashboard's config, never from states, so it
   shows no readings or pictures. Cards that show only to somebody else, or only while something has a certain state, are left out. "Default"
   is drawn as the one Home Assistant opens (`dashboard/HomeDashboards.kt`): the user's default, else the system's, else Home, which
   is drawn by its floors and rooms. Until that's known, and for other dashboards Home Assistant makes up itself, blank cards stand in. Kiln gets the same
   over the setup channel without any names (`setup/DashboardPreviews.kt`). What draws the
   dashboard is the process's from its start, so a change restarts the app once, at setup's very end
   (`Glassworks.restartAfterSetup`): the last plate has landed by then, and the new process goes on from that same picture
   (`SetupPrefs.markOpening`), never with a step.
9. **Done**: "You're all set", and the last plate lands. Once the dashboard behind is drawn, the plate unfolds into a
   picture of it. After 30 s, or when there is no network or no Home Assistant, the screen just fades to what's behind,
   which says how that goes. On a touchscreen, the dashboard then shows a
   one-time hint beside the top-left corner (`settings/CornerHint`): a ring over the corner and "Settings are in
   this corner. Tap it five times, quickly, to open them." with **Got it**. Only Got it takes a tap, so the corner
   still counts taps under it. Got it or the gesture itself ends it for good (`corner_hint_done`). A panel that
   was set up before this build gets it marked done at the first start, so a setup it shows again later (Wi-Fi lost
   for a while) never arms it. It waits while setup, the loading screen or the menu covers the dashboard, and 2.5 s more after setup, so that the dashboard is seen first. A screen
   without touch never shows it.

   Android's own questions (the microphone for Voice, notifications on Android 13 and newer, what other panes and shards need)
   never come up during setup (`setup/StartupPermissions`). After a first one a small card on the dashboard says what each is
   for (`PermissionNote`), once Home Assistant's page is drawn and setup isn't up, also where nobody has added the panel yet.
   It's under everything that may come over the dashboard, and steps aside for the screensaver, a shard's full screen or call,
   a timer that rings, a notification, the voice overlay and a video (`DashboardNotes`; the shards' note too).
   - **Continue** asks Android. A real no lasts (`PermissionAsks`). A newer Android's question (12 and 14 in
     AOSP) also closes with Back or a tap beside it, and comes back as a denial then; that counts as Not now. `shouldShowRequestPermissionRationale` tells them apart.
   - **Not now** closes the card for this run. It comes back once, at a start at least a day later; the second time it lasts.
   - **The way back:** turning the pane off or on forgets the no, and the next start asks. For notifications the Screen page
     in the settings says that they're off and where Android allows them.

   A panel that was set up before is asked as it always was, without the card.

**When it shows** (`SetupState.decide`). Only strong evidence counts, so it never covers a panel
that already works (the desk panel: Wi-Fi, ESPHome connection from HA, a saved URL, a cookie
session without a refresh token):
- offline for 30 s (boot grace; a short Wi-Fi dropout doesn't trigger it), or offline at all on a panel
  that was never set up (no grace there: a fresh panel goes straight to the Wi-Fi step). On a screen
  without touch (the Mirror), no grace either unless Wi-Fi is joining or has a network to join: the
  loading screen's offline text would point at a button nobody can press (#448). On a set-up panel with touch, not while
  Home Assistant still answers on the dashboard's own connection (`Page.homeAnswering`: Vitro's socket, or the
  frontend's in the web engine), since Android doesn't report every network (some Ethernet, a bridge, `adb reverse`);
  the 30 s start once that is lost too;
- online but HA isn't known at all (no saved URL, nothing discovered);
- HA never added the panel: no HA client connected within 2 min of startup *and* no `ha_seen`, no
  API key, not skipped (not after "Sign in on this panel instead" until the page shows Home Assistant: the person
  signs in on HA's own login page first);
- no refresh token *and* the GeckoView actually reached HA's `/auth/authorize` (or the user signed
  out on the panel), unless "Sign in on this panel instead" was chosen;
- online, HA step done, the panes not chosen yet or a chosen pane's step not answered (so it comes back
  after a reboot);
- online, HA step done, every pane's step answered, and the Silent updates step pending: something to offer, on a
  screen that takes a tap, not answered yet (step 5 above). Until the app has read whether updates are silent (a
  moment after it starts), the step shows *Checking updates* and setup waits for that first answer; with nothing to
  offer it then moves on by itself.

The current step is the first one not done (Wi-Fi → Sign in → Add it → Panes → each pane's steps → Silent updates). Once shown, the screen stays
until all steps are done, so it doesn't flicker between steps. It hides for HA's login page after "Sign in on this panel
instead", and comes back as soon as that sign-in ends, also within the 2 min grace (#665). It is re-evaluated on connectivity,
sign-in, HA connection and page changes, and every 2 s. The trigger is logged (`Glassworks`:
"Setup screen: <reasons> (step …)").

Preview without changing state: `--ez show_setup true` (live step), `--es setup_step
welcome|wifi|ha|signin|panes|radio|silent_updates|done` (a given step; a pane's or the device's step id opens that step), `--ez show_setup false` to close.
In preview, Skip, the manual URL and Continue save nothing, and "Preview · Close" is shown. `--ez show_signin true` = the Sign-in step.

## Build order

| # | Piece | Size | Notes |
|---|---|---|---|
| 1 | ✅ Dynamic encryption key (`api_encryption_provisionable` + set-key over zero-PSK Noise) | S | aioesphomeapi test of HA's exact flow |
| 2 | ✅ HA URL discovery (`_home-assistant._tcp` + ESPHome peer) | S | Found HA over mDNS on the panel |
| 3 | ✅ QR sign-in (mini HTTP server + IndieAuth code exchange) + external-auth bridge | M | Verified end to end on the panel |
| 4 | ✅ First-boot setup screen | M | Rules unit-tested (desk panel must not show it); in use on panels since 0.2.0 |
| 5 | ✅ Dashboard select entity | S | List from the HA frontend (cookie session OK); aioesphomeapi test of the option rebuild; no app-side websocket fallback |
| 6 | Improv via BLE ✅ | M | Advertising verified on the RTL8821CS; the join path is used through the installer; Bluetooth end to end lightly tested |

## Open questions

- Dedicated "Panel" HA user, or sign in as yourself?
- Should a panel that can't reach HA's mDNS (separate VLAN) ask for the URL on the setup screen, or
  rely on HA's first ESPHome connection to learn it?
