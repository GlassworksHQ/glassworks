---
topic: android
evidence: read
---

# Stock Android 10 on the Mirror 1.1: kiosk stack, ADB, and branding

**Status (2026-12-12): read from the unit's own `super.img.gz` and `boot_a.img`, untested on live hardware.**

The Mirror 1.1 ships a standard ARM64 Android 10 (`user/release-keys`, SELinux Enforcing) build with unmodified AOSP `adbd` and `AdbDebuggingManager`, and **no** user-accessible Settings or maintenance hook in the Mirror UI. Its kiosk lock is enforced by a three-app vendor chain (`co.mirror.elevator` → `com.mirror.services` + `com.mirror.watchdog`), not just `com.mirror.launcher`.

## `super.img` layout and slot parity

**Verified offline** from the owner-supplied `super.img.gz` (gzip CRC passed; 7,516,192,768 bytes raw LP v10.0 image; both geometry copies and all primary/backup metadata checksums passed). `/system/build.prop` matches [hardware.md](hardware.md) on `mirror_v1_1`, Android 10 (API 29, `QQ3A.200805.001`, patch `2020-08-05`), `vendor.mirror.version=5.1.0`, and `arm64-v8a` first.

| Partition | Slot A start (bytes) | Slot B start (bytes) | Size per slot (bytes) | APKs per slot | AVB footer (`AVBf`) |
|---|---:|---:|---:|---:|---|
| `system` | 1,048,576 | 845,152,256 | 843,694,080 | 47 | Present on both (`alg=0`, hashtree + FEC) |
| `vendor` | 1,689,255,936 | 2,037,383,168 | 347,512,832 | 7 | Present on both (`alg=0`, hashtree + FEC) |
| `product` | 2,385,510,400 | 2,654,994,432 | 268,910,592 | 14 | Present on `product_a`; **absent** (last 64 B zeroed) on `product_b` |

`system` and `vendor` matched byte-for-byte across slots; `product` differed only in those trailing 64 bytes (all 14 product APKs matched). APK counts cover `app/` and `priv-app/` excluding overlays and APEX packages.

## First-run provisioning and standard AOSP components

**Read from APKs.** Standard Android Settings, Package Installer, Permission Controller (`HomeSettingsActivity`), and Managed Provisioning all ship, but **there is no interactive Setup Wizard**:

| Component | Manifest / DEX evidence | Behavior |
|---|---|---|
| `product` · `com.android.provision` | `DefaultActivity` (`classes.dex` offset `0x204`) | Only `SETUP_WIZARD` app. Immediately sets `DEVICE_PROVISIONED=1` and `USER_SETUP_COMPLETE=1`, disables itself, and exits with no UI. A factory reset will **not** reveal an enrollment screen. |
| `product` · `com.android.settings` | `SettingsHomepageActivity`, Developer Options disabled in manifest | Ships, but unreachable from the Mirror launcher. |
| `system` · `ManagedProvisioning` | `PreProvisioningActivity` | Present, no first-run trigger. |
| `system` · `PackageInstaller` | `InstallStart` | Standard AOSP installer. |
| `system` · `PermissionController` | `HomeSettingsActivity` | Standard Android 10 Home chooser. |

## Vendor APK suite and the real kiosk enforcer

**Read via `aapt2` and `jadx` decompilation.** Eight Mirror-specific APKs ship across `vendor` and `product`:

| Path | Package | Priv / Persistent | What it actually does |
|---|---|---|---|
| `vendor/priv-app/co.mirror.elevator/` | `co.mirror.elevator` | priv-app, **`persistent=true`** | Starts at boot and binds (`BIND_AUTO_CREATE \| BIND_IMPORTANT`, flags `65`) to every Mirror app declaring `co.mirror.elevator.Service` (`watchdog`, `services`, `mirrorAp`, `mirrorupdater`, `datacap`) to prevent OOM kills and rebind on death. |
| `vendor/priv-app/com.mirror.services/` | `com.mirror.services` | priv-app, elevated + watched | **Real kiosk enforcer** (`KioskController` + `ServiceDeviceAdminReceiver`), plus BLE GATT, local HTTP/WS, brightness/blackout overlay (`Mirror` + `BrightnessObserver`), NTP/timezone, and OTA coordination. |
| `vendor/priv-app/com.mirror.watchdog/` | `com.mirror.watchdog` | priv-app, elevated | Binds (`flags=65`) to `WatchedService` in `launcher`, `services`, `mirrorupdater`, and `datacap`. On binder death, rebinds (restarting the background process) and triggers `co.mirror.datacap` crash upload. Does **not** enforce LockTask or touch USB/ADB. |
| `vendor/priv-app/com.mirror.launcher/` | `com.mirror.launcher` | priv-app, watched | Kiosk Home UI (`SplashActivity` → `DashboardActivity`, `OutOfBoxActivity`, workouts, Camera2, BT A2DP). **Zero** references to `com.android.settings`, `ACTION_SETTINGS`, `KeyEvent`/`onKeyDown`, ADB, or USB. |
| `vendor/priv-app/co.mirror.mirrorAp/` | `co.mirror.mirrorAp` | priv-app, elevated | Brings up open `mirror-<serial>` SoftAP on `ACTION_START_HOST_APD`. |
| `vendor/priv-app/com.mirror.mirrorupdater/` | `com.mirror.mirrorupdater` | priv-app, elevated + watched | Self-updater for Mirror APKs (`INSTALL_PACKAGES`) and OTA trigger. |
| `vendor/app/co.mirror.datacap/` | `co.mirror.datacap` | normal app, elevated + watched | Captures `dmesg`/`dumpsys`/`logcat` diagnostics and uploads to AWS S3. |
| `product/priv-app/co.mirror.otaupdater/` | `co.mirror.otaupdater` | priv-app | System A/B OTA package verifier/installer (`/data/ota_package`). |

Also present: `product/app/ethernet` (`com.fsl.ethernet`, NXP Ethernet settings) and `system/app/m11_pkg_remover` (empty build-time override stub).

### Why disabling `com.mirror.launcher` alone is not enough

In `com.mirror.services`, `ServicesApp.onCreate()` calls `kioskController.externalStartLockTask()` on `mirror-v1.1`. When `com.mirror.services` holds Device Owner / Profile Owner:

1. `KioskController` disables the status bar and keyguard and calls **`enableSystemApp(admin, "com.mirror.launcher")`** (plus `com.mirror.services` and `co.mirror.mirrorAp`).
2. `startKioskMode()` sets `no_safe_boot`, `no_add_user`, and `no_physical_media`, whitelists `com.mirror.launcher` for LockTask, and launches it directly into LockTask mode.
3. `co.mirror.elevator` (`persistent=true`) and `com.mirror.watchdog` keep these processes alive and rebind them on crash.

On live hardware, check `dumpsys device_policy` first. A clean Glassworks bring-up needs to disable or clear Device Owner on `com.mirror.services` and disable the entire Mirror suite (`co.mirror.elevator`, `com.mirror.services`, `com.mirror.watchdog`, `com.mirror.launcher`, `com.mirror.mirrorupdater`, `co.mirror.datacap`, `co.mirror.mirrorAp`, `co.mirror.otaupdater`) rather than only hiding `com.mirror.launcher`.

### `co.mirror.elevator` persistent crash-loop under `pm disable-user` (verified live, 2026-12-14)

Verified on a live Mirror 1.1 panel running Android 10 (`mirror_v1_1`, Glassworks frame 1.1.6):

- Because `co.mirror.elevator` (`/vendor/priv-app/co.mirror.elevator/`) sets `android:persistent="true"`, `ActivityManager` still starts it at boot even when `pm disable-user --user 0 co.mirror.elevator` sets `enabled=3` (`DISABLED_USER`).
- `PackageManager` withholds `ContentProvider`s (including `FirebaseInitProvider`) for disabled packages, so `co.mirror.elevator` crashes immediately in `onCreate()` with `java.lang.IllegalStateException: Default FirebaseApp is not initialized in this process co.mirror.elevator`, and `ActivityManager` logs `Re-adding persistent process` roughly 13–14 times per second indefinitely (driving `logd` to ~87–92% of one CPU core).
- **Fix:** `glassworks_agent.sh` stages a Magisk systemless whiteout module (`glassworks_mirror11_debloat`) with a 0-byte `system/vendor/priv-app/co.mirror.elevator/.replace` sentinel. At `post-fs-data`, Magisk masks `/vendor/priv-app/co.mirror.elevator/` before `PackageManagerService` scans `/vendor/priv-app/`, keeping `vendor` and `dm-verity` byte-identical stock and leaving Undo 100% reversible (stock `boot` has no Magisk). Set `persist.glassworks.mirror_elevator=keep` and reboot to remove the whiteout without undoing Glassworks.

## ADB posture and `adb_keys`

**Read via disassembly of `/system/bin/adbd` + `/system/lib64/libadbd.so` and `jadx` of `services.jar` / `framework.jar`:**

- **USB ADB is on by default:** `device/mirror/mirror_v1_1/system.prop` sets `persist.sys.usb.config=adb` and `ro.sys.usb.default.config=adb` (`# Enable adb on USB so we can in-field service the Mirror`). `service.adb.tcp.port` is **not** set anywhere (no stock LAN ADB backdoor).
- **Standard AOSP auth:** `adbd_main` (`0x2050`) and `is_device_unlocked` (`0x2d10`) match unmodified AOSP Android 10:
  - `is_device_unlocked()` checks `ro.boot.verifiedbootstate == "orange"`.
  - Only when `orange` does `adbd` consult `ro.adb.secure`; otherwise `auth_required` stays `1`.
  - Both `boot_a` ramdisk and `system_a` ship a single pre-baked vendor key in `/adb_keys`.
- **Standard framework ADB manager:** `AdbService` and `AdbDebuggingManager` read `/data/misc/adb/adb_keys`, honor `Settings.Global.adb_allowed_connection_time`, and expose `IAdbManager$Stub` transactions `1` (`allowDebugging`), `2` (`denyDebugging`), and `3` (`clearDebuggingKeys`) — matching Glassworks' `AgentAdbComputers` contract directly.

### Computers approved in Manage are refused: this adbd doesn't know the file (2026-12-30)

- **Seen on two Mirrors** (frame 1.1.7, and 1.1.8 with the key folder repair of #2336): Manage answers `ok allowed` and
  lists the computer, so its key is in `/data/misc/adb/adb_keys`. After `adb disconnect` and `adb connect`, or a restart,
  adbd refuses it. The installer's key keeps working. It is in that file too, but also in the file `frame_boot` mounts
  over `/adb_keys`.
- **Read in AOSP (`android-10.0.0_r47`):** adbd opens `/adb_keys` and then `/data/misc/adb/adb_keys` again at every
  connection. Its policy may read `adb_keys_file` in both places, and Android's own writes keep the group and mode adbd
  needs. So stock code doesn't explain it.
- **The original Mirror does the same** ([adbd-keys.md](../../lululemon-mirror/research/adbd-keys.md)): keys in that file never
  let a computer in twice, its policy allows the read, and lululemon's own `adbd` is the main suspect. The disassembly
  above compared this Mirror's `adbd_main` and `is_device_unlocked` with AOSP. It doesn't mention the key check.
- **`libadbd.so` only knows `/adb_keys` (`verified`, string search on a real Mirror 1.1, frame 1.1.8):** `grep -c` on
  `/system/lib64/libadbd.so` counts 0 for `/data/misc/adb/adb_keys` and 1 for `/adb_keys`. AOSP's `adbd_auth_verify` names
  both there. `/system/bin/adbd` isn't readable for the adb shell, so it wasn't searched. Computers approved in Manage are
  only in the file on `/data`, so this `adbd` most likely never sees them.
- **The label doesn't matter for `/adb_keys`.** On that Mirror our mounted file is `system_file`, not the `adb_keys_file`
  that `frame_boot` gives it, and the installer's key works from it under Enforcing (`verified`). `chcon` doesn't fail:
  Magisk v31.1's daemon gives every file in its temporary folder `system_file` when it starts (`restore_tmpcon` in
  `native/src/core/selinux.rs`), and that is after our boot step (`read`). The agent writes in place, which keeps the label.
- **What the frame does:** the agent keeps the mounted file (in RAM) equal to the installer's key plus the approved
  computers, minus the removed ones. **Untested on a panel.**
- **Mirror's own key never counts while adbd checks keys and the agent runs.** The stock `/adb_keys` holds it, so the file
  in RAM stays mounted over it even when it's empty. `persist.glassworks.adb_auth=off` leaves the stock file in place.
- **What's left:**
  - On boot images up to frame 1.1.8, once the installer's key was removed on Manage, the stock file shows from the start
    of adbd until the agent runs. The agent then restarts adbd, which ends any connection made with Mirror's key. A new
    boot image from Kiln closes the gap.
  - If the bundle's agent keeps crashing and the boot image's older agent takes over, that one doesn't know the file in
    RAM. A computer it removes stays in there until the next start, and once the installer's key was removed it uncovers
    the stock file. What the newer agent removed stays removed: it's out of Android's list as well.
  - Removing an approved computer doesn't end a connection it already has. Removing the installer's key does.

## Branding, overlays, and boot animation

**Read from `super.img`:**

- **Boot animation:** `/product/media/bootanimation.zip` (39,839 B, `Stored`, `1080 1920 10`, single frame). `libbootanimation.so` checks `/product/media/bootanimation.zip` before `/system/media/bootanimation.zip`, so a Magisk bind-mount over `/product/media/bootanimation.zip` replaces it cleanly without modifying `super`.
- **System overlays:** No `/vendor/overlay` directory exists, and `/product/overlay/` holds only stock AOSP accent/icon/nav overlays.
- **Boot strings and hotspot SSID:** Both are baked into `/system/framework/framework-res.apk`:
  - `string/android_start_title` = `"Mirror is starting…"`
  - `string/android_upgrading_title` = `"Mirror is updating…"`
  - `string/wifi_localhotspot_configure_ssid_default` = `"AndroidShare"` (Android 10 keeps this in `framework-res.apk`, not a Wi-Fi APEX)
  - A single static RRO targeting `android` mounted via Magisk under `/product/overlay/` can override both boot strings and the setup hotspot SSID.

## Hardware services and permissions in `vendor`

- **Init scripts:** `/vendor/etc/init/hw/init.freescale.rc` loads `compat.ko`, `cfg80211.ko`, `brcmutil.ko`, `brcmfmac.ko` (`early.init.cfg`) and brings up `wlan1`, starts `storageproxyd` (when `ro.boot.keystore=trusty`) and `watchdogd`, and symlinks `/dev/snd/pcmC1D1c` to `/dev/snd/pcmC1D0c`. No Mirror-specific native daemons exist.
- **Advertised features (`/vendor/etc/permissions/`):** `audio.output`, `microphone`, `camera`, `camera.front`, `bluetooth_le`, `wifi`, `wifi.direct`, `wifi.passpoint`, `ethernet`, `screen.portrait`, `usb.accessory`, `device_admin`, `verified_boot`. No `android.hardware.sensors` HAL is declared in VINTF.
- **Priv-app enforcement:** `ro.control_privapp_permissions=enforce`, with Mirror permissions whitelisted in `vendor:/etc/permissions/privapp-permissions-mirror_v1_1.xml` and `product:/etc/permissions/privapp-permissions-mirror_v1_1.xml`.

## Reproduce the checks

Read-only on the private local `super.img.gz`, using Python 3.11+, `debugfs`, Android SDK Build Tools (`aapt2`, `dexdump`), and `jadx` in an empty `umask 077` temporary directory outside the repository (deleted after inspection).

```sh
umask 077
debugfs -R 'dump /priv-app/Provision/Provision.apk Provision.apk' product_a.img
aapt2 dump xmltree --file AndroidManifest.xml Provision.apk
dexdump -d Provision.apk | sed -n '/DefaultActivity.onCreate:/,/return-void/p'

# Inspect vendor kiosk chain and framework strings
debugfs -R 'dump /priv-app/com.mirror.services/com.mirror.services.apk services.apk' vendor_a.img
debugfs -R 'dump /priv-app/co.mirror.elevator/co.mirror.elevator.apk elevator.apk' vendor_a.img
debugfs -R 'dump /system/framework/framework-res.apk framework-res.apk' system_a.img
aapt2 dump resources framework-res.apk | rg 'android_start_title|android_upgrading_title|wifi_localhotspot_configure_ssid_default'
```

Keep firmware images, extracted APKs, and raw logs outside the repository.
