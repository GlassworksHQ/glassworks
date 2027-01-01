<p align="center">
  <a href="https://www.glassworks.dev">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/banner-core-on-dark.svg">
      <img alt="Glassworks Core" src="https://www.glassworks.dev/brand/banner-core-on-light.svg" width="640">
    </picture>
  </a>
</p>

<h1 align="center">Glassworks frame agent</h1>

<p align="center">
  <b>The shared root-side agent core for Glassworks frames</b><br>
  Portable POSIX and mksh services that implement the FrameAgent contract once, so each device only brings thin configuration and hardware hooks.
</p>

<p align="center">
  <a href="https://www.glassworks.dev/brand#parts">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-core-on-dark.svg">
      <img alt="Glassworks Core" src="https://www.glassworks.dev/brand/badge-core-on-light.svg" height="30">
    </picture>
  </a>
  <a href="#license">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-license-mit-on-dark.svg">
      <img alt="License: MIT" src="https://www.glassworks.dev/brand/badge-license-mit-on-light.svg" height="30">
    </picture>
  </a>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-status-stable-on-dark.svg">
    <img alt="Status: stable" src="https://www.glassworks.dev/brand/badge-status-stable-on-light.svg" height="30">
  </picture>
  <a href="https://github.com/orgs/GlassworksHQ/projects/1">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://www.glassworks.dev/brand/badge-roadmap-on-dark.svg">
      <img alt="Roadmap" src="https://www.glassworks.dev/brand/badge-roadmap-on-light.svg" height="30">
    </picture>
  </a>
</p>

---

Glassworks apps never ask for root. On rooted wall panels, privileged tasks run in a small root-side service that implements the [frame agent contract](../docs/frame-agent.md): silent app updates, signed frame bundles, time zone persistence, Bluetooth MAC publishing, setup hotspot captive portal routing, resource overlays, and USB ADB key management.

This folder holds the shared POSIX and Android `mksh` implementation of those services. Instead of duplicating hundreds of lines of shell logic for every new board, each rooted frame supplies a small configuration file (`glassworks_frame.sh`), its `init` slot file (`glassworks.rc`), and a thin agent entrypoint (`glassworks_agent.sh`) that sources this core and adds any board-specific hooks.

## Layout

| File | Role |
|---|---|
| [`glassworks_loader.sh`](glassworks_loader.sh) | Signed frame-bundle loader and slot runner invoked by `init` (`boot`, `run <slot>`, `install`, `check`). Enforces Ed25519 signatures, monotonic anti-rollback floors, crash-loop fallback to boot copies, boot animation bind-mounting, and optional boot-time `ro.adb.secure=1` hardening. |
| [`glassworks_agent_lib.sh`](glassworks_agent_lib.sh) | Shared shell library sourced by each frame's `glassworks_agent.sh`. Provides contract property helpers, verified app file hand-off (`take_app_file`), time zone enforcement, captive portal `iptables` rules (with automatic IPv6 NAT detection), Magisk RRO module management, Bluetooth MAC publishing, and USB ADB computer management. |
| [`glassworks_update.sh`](glassworks_update.sh) | Silent APK updater (`app-updates`). Validates package ownership, copies the staged APK into a root-only directory, installs it via `pm install -r -S`, verifies that only the frame's configured package bumped its `versionCode`, and survives mid-install framework restarts. After an update it compiles the app's start path ahead of time (`speed-profile`, from the APK's baseline profile written by `profman` on Android 10 and 11 or by ProfileInstaller elsewhere and as the fallback; status in `sys.glassworks.compile.status`, off with `persist.glassworks.compile_after_update=off`), unless the frame's `glassworks_frame.sh` sets `COMPILE_AFTER_UPDATE=0` (no frame does). |
| [`glassworks_firstboot.sh`](glassworks_firstboot.sh) | First-boot provisioning (`glassworks_firstboot` slot). Authorizes the installer's baked ADB public key, enables USB ADB and Wi-Fi on a fresh panel, and optionally invokes a frame hook before enabling ADB. |
| [`make-bundle.py`](make-bundle.py) | Signed frame-bundle packer and Ed25519 signer (OpenSSL 3). Writes `manifest` and `manifest.sig` in the format `glassworks_loader.sh` verifies. With `--pq-key`, it also writes `manifest.pqsig` (see [Hybrid signatures](#hybrid-signatures)). |
| [`verify/`](verify/build.sh) | Static musl C verifier (`glassworks_verify.c`, Monocypher 4.0.3 Ed25519 + TOCTOU-safe `openat(O_NOFOLLOW)` `--copy`/`--move`) and reproducible multi-arch Docker builder (`armhf` and `aarch64`). `--pq` builds the hybrid verifier, which adds slhdsa-c and `--hybrid`. |
| [`test/`](test/run.sh) | Shared off-device POSIX/mksh test suite covering the loader, updater (and which profile its compile after an update reads: `profman` or ProfileInstaller), first-boot provisioning, `GW_DEV` override precedence, time zone, captive portal IPv6 NAT detection, RRO overlays, and `take_app_file`. Bluetooth MAC publishing (`bt_publish`) and USB ADB approval/removal flows are covered by the per-frame root test suites below. |

## Shared capabilities

| Capability | Functions in `glassworks_agent_lib.sh` | Behavior |
|---|---|---|
| Property and contract helpers | `say`, `setp`, `alive`, `sha256`, `ipt`, `gw_prepare_dir`, `gw_announce_agent` | Safe 91-byte `setprop` truncation, root-only state directories, and `sys.glassworks.agent.*` announcements. |
| Verified app file hand-off | `take_app_file` | Copies or moves files from the kiosk app's private directory using `glassworks_verify` (`openat` with `O_NOFOLLOW`, UID, regular-file, link-count, and size checks), with an optional pure-shell fallback on boot images without the binary. |
| Manual optimization | `optimize_request` | Checks the app's fixed request with the boot verifier and starts the update slot. The updater compiles only the installed app. See the [request contract and required panel test](test/optimize-panel.md). |
| `time-zone` | `tz_valid`, `tz_check`, `tz_start`, `tz_stop` | Keeps `persist.glassworks.timezone` applied via `AlarmManager.setTimeZone`, with configurable `(off)` handling and optional adoption of a pre-existing zone. |
| `hotspot-portal` | `portal_has_nat6`, `portal_check`, `portal_start`, `portal_stop` | Redirects setup hotspot DNS (`udp:53`) and HTTP (`tcp:80`) to the app's local portal sockets (`udp:8053`, `tcp:8098`). Automatically detects whether the kernel supports `ip6tables -t nat` via `/proc/net/ip6_tables_names`. |
| `hotspot-name` and RRO overlays | `ov_src`, `ov_apply`, `hn_say` | Stages and mounts static runtime resource overlay APKs through one Magisk module under a configurable overlay partition path (such as `system/product/overlay` or `system/vendor/overlay`), with in-place atomic APK replacement and clean undo. |
| `bluetooth-address` | `bt_valid`, `bt_publish` | Reads the Bluetooth adapter's real MAC address once Android knows it, rejects placeholders, and writes it atomically to `/data/glassworks-pub/bluetooth-address` (`0644`, never logged). |
| USB & Network ADB management | `adb_harden`, `adb_net_apply`, `adb_net_enable`, `adb_net_disable`, `adb_restore`, `adb_list`, `adb_request`, `adb_allow`, `adb_remove`, `adb_start`, `adb_stop`, `adb_dialog_close` | Powers Manage's Security page: watches `AdbDebuggingManager` (Android 10+) or `UsbDebuggingManager` (Android 8.1) logs from `system_server`, handles allow/once/remove and opt-in Network ADB (`port 5556`) requests with monotonic/epoch lease expiry, disables Android 10+'s 7-day key timeout, restores non-revoked installer keys, enforces `ro.adb.secure=1`, and keeps port `5555` permanently closed. |

## Frame configuration (`glassworks_frame.sh`)

Every rooted frame ships a small `glassworks_frame.sh` next to the shared scripts in `overlay.d/sbin/` (and as `services/frame.sh` inside signed frame bundles so existing boot images can update cleanly without reflashing). `glassworks_loader.sh`, `glassworks_update.sh`, and `glassworks_firstboot.sh` source it to configure frame identity and policy:

| Variable / hook | Required | Default | Purpose |
|---|---|---|---|
| `FRAME_ID` | Yes | — | Frame identifier matching `frames/<id>/design/frame.json` and signed bundle manifests. |
| `BOOT_FRAME_VERSION` | Yes | — | Semver version (`M.m.p`) reported in `ro.glassworks.frame.version` when running boot copies. |
| `PKG` | Yes | — | The single Android package ID allowed for silent updates and bundle staging. |
| `ACTIVITY` | Yes (for updates) | — | Launcher activity restarted after a silent app update (`<pkg>/<activity>`). |
| `ANIM_DEFAULT` | No | `/system/media/bootanimation.zip` | Stock boot animation path bind-mounted at `post-fs-data`. |
| `LONG_SLOTS` | No | `agent` | Space-separated long-running service slots supervised with crash-loop fallback. |
| `ONESHOT_SLOTS` | No | `firstboot update` | Space-separated one-shot service slots. |
| `LOADER_ADB_SECURE` | No | `0` | Set to `1` on boards with stock `ro.adb.secure=0` to seed installer keys and enforce `ro.adb.secure=1` via `resetprop` before `adbd` starts. |
| `FIRSTBOOT_OLD_MARK` | No | *(empty)* | Optional legacy first-boot marker path; if present, first-boot provisioning skips cleanly. |
| `FIRSTBOOT_REAUTH_ADB` | No | `0` | Set to `1` to re-authorize ADB keys when the boot image carries a new installer key or the Glassworks app is not installed yet. |
| `FIRSTBOOT_REPLACE_MTP` | No | `0` | Set to `1` to replace plain `mtp` in `persist.sys.usb.config` with `adb`; when `0`, appends `,adb` (`mtp,adb`) to preserve MTP. |
| `FIRSTBOOT_USB_BOUNCE` | No | `0` | Set to `1` to bounce `sys.usb.config` through `none` when `adb` is not active after setting `adb_enabled=1`. |
| `frame_boot()` | No | *(unset)* | Optional shell function invoked during `post-fs-data` at the end of `glassworks_loader.sh boot`, before `system_server` starts (for example, clearing a vendor launcher's Device Owner files so Android does not mark it protected). |
| `frame_firstboot_pre_adb()` | No | *(unset)* | Optional shell function invoked during first-boot provisioning before enabling ADB while the Glassworks app is not yet installed (for example, stopping a vendor launcher that disables USB debugging). |

## Adding a new rooted frame

1. Read [the frame agent contract](../docs/frame-agent.md) and declare your frame's capabilities under `agent.capabilities` in `frames/<id>/design/frame.json`.
2. Create `frames/<id>/tools/root/glassworks_frame.sh` with the frame's `FRAME_ID`, `BOOT_FRAME_VERSION`, `PKG`, `ACTIVITY`, and any optional flags or hooks.
3. Create `frames/<id>/tools/root/glassworks.rc` defining the `init` service slots (`glassworks_agent`, `glassworks_firstboot`, `glassworks_update`, plus `glassworks_bundle` if the frame supports signed frame bundles and any board-specific slots) pointing at `${MAGISKTMP}/glassworks_loader.sh`.
4. Create `frames/<id>/tools/root/glassworks_agent.sh`: set `CONTRACT`, `DIR`, `APP_DATA`, and any capability knobs (`OV_*`, `HN_*`, `TZ_*`), source `glassworks_agent_lib.sh`, start the shared loops you need (`tz_start`, `portal_start`, `ov_apply`, `adb_start`, etc.), and run your main loop with any board-specific hardware hooks.
5. Build your Kiln ramdisk overlay with `frameAgentOverlay()` from `@glassworks/bootpatch` in `frames/<id>/installer/src/overlay.ts`, passing the shared assets from `kiln/scripts/stage-assets.mjs` plus your frame's `glassworks.rc`, `glassworks_frame.sh`, `glassworks_agent.sh`, and any board-specific extras. Frames that support signed frame bundles must also pass `verify` (`glassworks_verify`, built by `frame-agent/verify/build.sh`) and `bundlePub` (`glassworks_bundle.pub`); frames that only run boot-image services can omit both.
6. Add off-device tests under `frames/<id>/tools/root/test/` and verify every boot and service change on real hardware before merging.

See the two existing rooted frames for complete references:

- [Aqara Panel Hub S1 Plus](../frames/aqara-s1-plus/README.md) — full radio agent (Zigbee/Thread, firewall, radio firmware flashing, Aqara egress blocking, and `adbd` key check) built on `frame-agent/`.
- [Shelly Wall Display XL](../frames/shelly-wall-display-xl/README.md) — minimal non-radio agent with `/product` overlays and stock ADB hardening.

## Hybrid signatures

Older boot images trust one Ed25519 key. The hybrid format adds a post-quantum signature next to it, and a boot image that carries the keyring (`overlay.d/sbin/glassworks_bundle.keys`, Kiln's `bundleKeys`) requires both: its loader checks every bundle with `glassworks_verify --hybrid` and refuses one with only an Ed25519 signature. Without a keyring the loader checks `glassworks_bundle.pub` alone, as before.

| File | What it holds | Who reads it |
|---|---|---|
| `manifest.sig` | The Ed25519 signature of `manifest`, 128 hex digits | Every loader |
| `manifest.pqsig` | The SLH-DSA-SHA2-128s signature of `manifest` (FIPS 205, pure, empty context), 15712 hex digits | Only hybrid loaders. The current loader never copies it |
| `glassworks_bundle.keys` | 1 to 4 lines of `<ed25519 key hex> <slh-dsa key hex>`: the release pair, then offline backup pairs | `glassworks_verify --hybrid` |

`glassworks_verify --hybrid <keyring> <manifest> <manifest.sig> <manifest.pqsig>` passes only when one keyring line's two keys check both signatures. A bundle with only an Ed25519 signature fails, and so does one whose two signatures come from different lines. The SLH-DSA half is a separate file because current loaders read `manifest.sig` as exactly 128 hex digits. The hybrid binary still answers the Ed25519-only three-argument form, so a loader that ships it must call `--hybrid` everywhere it checks a signature.

Signing needs OpenSSL 3.5 or later:

```sh
frame-agent/make-bundle.py --frame <id> --frame-version <v> --key ed25519.pem \
  --pq-key slh-dsa.pem --keyring glassworks_bundle.keys --out OUT --file ...
```

Apps from before hybrid signing refuse a bundle zip that holds `manifest.pqsig`, because it isn't one of the files the manifest lists. A frame's release signs both ways once its `frame.json` names a `keyring` (`release.frame.keyring`), so its changelog says which app version it needs.

## Running the tests

All scripts target Android's `/system/bin/sh` (`mksh` with `toybox`) and avoid bash-only syntax. Run the shared off-device test suite under `mksh` or `dash`:

```sh
frame-agent/test/run.sh
```

Run the per-frame root suites as well when changing shared code (the S1 verifier build and radio suite require host `docker`, OpenSSL 3, and `xxd`):

```sh
frames/shelly-wall-display-xl/tools/root/test/run.sh
frames/aqara-s1-plus/tools/root/build-verify.sh && frames/aqara-s1-plus/tools/radio/test/run.sh
frame-agent/verify/build.sh --pq --arch all && frame-agent/test/hybrid-run.sh   # hybrid signing
```

Off-device tests mock Android's `init`, property service, `pm`, `settings`, `iptables`, and `cmd overlay`. Any change to `frame-agent/` or a frame's `tools/root/` still requires verification on real panels before merge.

## License

Code in `frame-agent/` is licensed under the [MIT License](../LICENSE).
