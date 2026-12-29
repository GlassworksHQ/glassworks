---
topic: method
evidence: verified
---

# Bringing up a new device: the end-to-end playbook

How to take a sealed retail wall panel from the box to a complete Glassworks frame — recon, byte-exact
backup, bootloader unlock, Magisk boot patch, early splash and boot animation, systemless RRO branding,
frame agent, hardware panes and sensors, Kiln browser installer, real-silicon verification, and a clean
set of stacked PRs ready to test.

The first part is the device-neutral method. The second part records the concrete platform lessons from
our real bring-ups (Allwinner A133 / FEL / Android 10 and Rockchip RK3566 / RockUSB / ARM64 / Android 11).
The full index of hardware notes is in [README.md](README.md).

Write things down as you go (see [Document everything](#document-everything)). A failed attempt you
recorded is worth more to the next person than a success nobody can repeat.

## Purpose, scope, and safety boundaries

Glassworks is an open-source, local-first Home Assistant wall panel controller. Device bring-up exists
for **owner-authorized right-to-repair and interoperability**: letting people who physically own a wall
panel run open-source local software on their own hardware instead of a cloud-tethered vendor launcher.

Every bring-up in this repository operates within explicit technical and defensive boundaries:

- **Owner hardware on a local bench only.** All probing, backup, and testing is performed locally over
  physical USB or UART on hardware the contributor owns and controls. We never probe, scrape, or attack
  vendor cloud services, accounts, or other users' devices.
- **No exploitation and no defeating cryptographic verification.** Glassworks does not develop exploits,
  bypass locked bootloaders, defeat verified boot, or extract fused keys. If a device enforces signed
  boot (for example, a fused root-of-trust key, enforced AVB, or a FIT image carrying a cryptographic
  `signature/value`), **we explicitly refuse to patch it** and either leave the device on the unrooted
  `generic-android` app or mark it unsupported. Bring-up only uses unlocked, unauthenticated hardware
  interfaces the board already exposes (unlocked fastboot, unauthenticated FEL/RockUSB, open `adb`,
  unsigned images with verification already disabled).
- **Defensive, zero-brick engineering.** Read first, write second; back up and SHA-256-hash every
  partition you might touch outside the repo before any persistent change; verify every write by reading
  it back; never overwrite secondary hardware fallback copies (`Copy B`); keep stock OS partitions
  (`system`, `vendor`, `product`, `super`) untouched; and always keep a tested undo path back to stock.
- **Clean-room code and strict IP/privacy hygiene.** Never commit vendor firmware, vendor binaries,
  extracted APKs, secrets, tokens, MACs, serials, hostnames, or unit-unique security partitions. Dumps
  stay in `dumps/` (gitignored) or an external archive; protocol modules, boot patchers, and installers
  are written clean-room from observed interfaces and documented behavior.
- **Check the USB power budget early.** Large displays (10″+) draw more current than a standard 0.5–1.5 A
  laptop USB port can supply and will silently brown out or boot-loop the moment the backlight turns on.
  Use a 5 V / 3 A-capable powered USB chain before assuming a software or kernel bug.
- **Real silicon before merge.** Any change to boot patching, bootloader unlocks, init scripts, or the
  root agent must run and be verified on a real device before merge.

## The order of work

Each phase builds safely on the last. Don't skip ahead to flashing or writing installer code before you
have a byte-exact backup and verified hardware facts.

### Phase 0 — Pre-hardware viability and public recon (before buying or plugging in)

Before buying a panel or plugging anything into USB, run a fast public reconnaissance pass to estimate
how likely the device is to work with Glassworks and which entry points to test first:

1. **Pull FCC ID filings and teardown photos.** Look up the model's FCC ID (on fccid.io / FCC OET) and
   inspect the **Internal Photos**, **External Photos**, and **Block Diagram** exhibits. From those alone
   you can usually read:
   - Exact **SoC marking** (e.g. Allwinner A133, Rockchip RK3566/PX30, MediaTek MT8167, Qualcomm QCS…)
     and therefore which USB boot/recovery mode exists (FEL, RockUSB/MaskROM, BROM, EDL).
   - **RAM and storage chips** (is there ≥ 1.5–2 GB RAM for GeckoView + HA dashboards, and eMMC vs SPI NAND?).
   - **Wireless & peripheral chips** (Wi-Fi/BT combo, Zigbee/Thread radio, smart amps, relays, sensors).
   - **Service access** — whether there is an external USB-C/micro-USB port, an internal USB header, a
     tactile recovery button on the PCB or bezel, or labeled 3-pin UART pads (`TX`/`RX`/`GND`).
2. **Search open-source repos, community threads, and sibling-model boards.** Even when nobody has built
   a clean, reversible flasher yet, open-source GitHub repositories, Gists, Home Assistant community
   threads, XDA posts, and teardown blogs often already document the underlying Android BSP, OEM/ODM
   reference board (for example, shared Smatek / Tuya / Rockchip wall-panel bases), sysfs nodes, GPIO
   mappings, input devices, and quirks. Search by model number, codename, SoC, and OEM name for:
   - **OS & Android version:** Android 8+ (API 26+) runs standard Glassworks; Android 6–7 needs the
     legacy generic build; bare Linux / ESP32 / RTOS panels are not Android Glassworks frames.
   - **Known hardware & Android details:** partial kiosk launchers, MQTT/HA bridge scripts, root guides,
     button/relay/sensor paths, and vendor daemon names (treat every path as a lead to verify on live
     hardware, never as ground truth).
   - **Known entry points & vendor posture:** open `adb`, developer-mode unlock codes, sideloading
     guides, external button combos for Loader/fastboot, whether the bootloader is unlocked or signed,
     and public OTA URLs or firmware packages (inspecting an official OTA zip offline can reveal
     `build.prop`, `init.*.rc`, and the vendor launcher before you even power on the panel).
3. **Score viability and rank candidate entry points.** Write down a short go / no-go assessment and the
   exact order of probes to run once the panel is on the bench:

| Signal | Likely bring-up path |
|---|---|
| Allwinner / Rockchip / MediaTek Android 8+ panel, ≥ 2 GB RAM, open `adb` or external-button USB loader, no known secure boot | **High (`full` or `device` frame):** strong candidate for no-disassembly Kiln install + root `boot` patch |
| Unlocked/unsigned SoC (FEL / RockUSB / fastboot), but `adb` is closed or button is on the PCB | **Medium (`full` or `device` frame):** likely needs case-open PCB button or UART on first bring-up |
| Android 8+ with locked bootloader / enforced AVB / signed FIT, but sideloading or `adb` works | **`generic-android` (`tested` or `device` frame):** run unrooted Glassworks app; do not attempt bootloader bypass |
| Non-Android OS, < 1 GB RAM, or locked-down Android with no sideloading/ADB and signed boot | **Unlikely / out of scope:** stop early and document why so nobody wastes a purchase |

For an owner-assisted follow-up, use [Gather scripts](../../gather/README.md#scripts-without-a-room).
Ask `gather_script` for the questions and hardware checks that would resolve the remaining uncertainties.
The owner can run the link without a session and return an edited report. Keep public research and
owner observations distinct. Generating a script does not verify the hardware.

### Phase 1 — Bench recon before opening the case

1. **Inspect USB and network behavior first.** Start with a **USB-C to USB-A data cable** — many embedded
   Android panels omit proper USB-C CC/PD negotiation and brown out on USB-C to USB-C cables during
   flashing. Plug the panel in and record its USB vendor/product IDs and product string
   (`ioreg -p IOUSB -l -w 0` on macOS, `lsusb -v` on Linux), whether `adb` answers out of the box, open
   ports (`nmap` / `ss -tln` — check especially for unauthenticated network ADB on TCP port `5555`),
   model number, codename, and stock firmware version.
2. **Try read-only `adb` before touching a screwdriver.** Many Android wall panels ship with
   `ro.adb.secure=0` (or pre-authorized debug keys). When `adb` is reachable and an external button enters
   a USB recovery/loader mode, you can complete the entire bring-up — recon, backup, boot patch, and Kiln
   installer — without ever opening the enclosure.
   - Capture the running system read-only: `id`, `getenforce`, `getprop` (especially `ro.product.*`,
     `ro.build.fingerprint`, `ro.adb.secure`, `service.adb.tcp.port`, `ro.boot.verifiedbootstate`,
     `ro.boot.flash.locked`), `ss -tln` (or `netstat -tln`),
     `ls -l /dev/block/by-name` and `/sys/block/*/mmcblk*p*/{start,size,uevent}`, `mount`, `ps -A`,
     `dumpsys sensorservice`, `dumpsys bluetooth_manager`, `dumpsys device_policy`, `cmd overlay list`,
     and `zcat /proc/config.gz` (if exposed).
   - **Probe hardware nodes directly — never trust vendor app strings alone.** List `/dev/input/event*`
     (`getevent -p`), `/sys/class/*`, `/sys/class/backlight/*`, `/sys/class/thermal/thermal_zone*/type`,
     `/sys/class/gpio/*`, and search `/sys/devices/` by attribute name (`find /sys/devices/ -name '*temp*'
     -o -name '*humidity*'`). Test whether an unprivileged app can read each node directly with
     `run-as <debug-app> cat <path>` instead of assuming root is required.
   - **Query `fastboot` carefully.** Some vendor U-Boots stall outright on `fastboot getvar all`. Query
     individual variables one at a time and check whether `fastboot boot` or read-back exists.
3. **Only open the case for a UART console when USB won't get you there.** Find the 3-pin UART near the
   SoC (TX idling at 3.3 V — never use 5 V, loopback-test TX↔RX first; an ESP32-S3 works via
   [`tools/esp32-uart-bridge`](../../tools/esp32-uart-bridge), clearing DTR/RTS on open). Capture and
   annotate the full stock boot log ([boot-log.md](../../frames/aqara-s1-plus/research/boot-log.md)):
   secure boot / ROTPK fuses, AVB enforcement, bootloader version, DRAM timings, PMIC, eMMC, and partition
   table.

### Phase 2 — User-reachable entry point and byte-exact stock backup

4. **Find the entry point the end user will use.** Prefer a hardware-immutable or external-button USB mode
   that needs no case opening: Allwinner FEL, Rockchip RockUSB Loader / MaskROM, MediaTek BROM, or
   unlocked fastboot. **Rule out every easier path and write down why** (vendor burn modes, warm MaskROM
   commands that wedge USB, `misc` flags, button-free USB) so nobody repeats the dead ends.
5. **Get a full, read-only backup path before any persistent OS write.**
   - Prefer RAM-only bootloaders (e.g. FEL → custom U-Boot → fastboot `upload`) whenever possible.
   - If the vendor USB loader caps reads (for example, filling reads past 32 MiB with `0xCC` while
     returning `status=0`), inspect the SPL and bootloader first. On dual-copy FIT layouts (`Copy A` +
     `Copy B` byte-identical on stock) where the SPL checks only SHA-256 and falls back to `Copy B` on a
     bad magic or hash, a minimal, offline-verified patch to `Copy A` alone can lift the read limit while
     leaving `Copy B` untouched. Keep in mind that `Copy B` fallback only catches corrupt magic or hash
     mismatches — a defective `Copy A` with a valid hash will still execute — so keep the patch minimal
     and verify it offline against the real dump before writing.
   - Dump every firmware and OS partition (`gpt`, bootloader, `vbmeta`, `boot`, `recovery`, `dtbo`,
     `super`, etc.), hash every file with SHA-256, verify critical reads twice, and archive the stock
     backup outside the repo before making any persistent change. Keep unit-unique security/key partitions
     local only.
   - Once you have `boot.img` and `super.img` offline, unpack `boot.img` (header version, kernel arch,
     ramdisk, DTB) and split `super.img` to inspect vendor `init.*.rc` scripts, `ueventd.rc`, `/vendor/overlay`,
     `ServiceWifiResources.apk`, and decompile the vendor launcher (`jadx`) to map every hardware interface
     and vendor daemon that could fight a kiosk.

### Phase 3 — Minimal persistent boot patch and branding

6. **Keep the persistent change to `boot` only.** Leave `system`, `vendor`, `product`, `odm`, and `super`
   untouched so a single flash of stock `boot` (plus restoring stock `vbmeta` if touched) brings the panel
   back to factory state.
7. **Patch `boot` with Magisk (matching the ramdisk ABI).**
   - Verify whether `/init` in the stock ramdisk is 32-bit (`armeabi-v7a`) or 64-bit (`arm64-v8a`) and
     extract Magisk's matching binaries and `libbusybox.so` via `@glassworks/bootpatch`.
   - Copy `${MAGISKTMP}/magisk-busybox` to `/data/adb/magisk/busybox` in `overlay.d/glassworks.rc`
     (`on post-fs-data`) so Magisk loads modules even though Kiln never installs the Magisk app.
   - Test a bare Magisk boot first (`sys.boot_completed=1`, `magiskd` running) before layering scripts,
     animations, and overlays.
8. **Replace the early bootloader splash and Android boot animation.**
   - **Early splash:** check whether the bootloader reads a dedicated `bootlogo` partition or an embedded
     container inside `boot.img` (such as Rockchip's `RSCE` container in the `second` section, where every
     `ENTR` file carries a SHA-1 checked by U-Boot). Check native panel orientation (`logo,mode`) and BMP
     constraints (e.g. 8-bit `BI_RLE8` vs uncompressed 24-bit) in U-Boot and the DTB, then add the target
     to `branding/boot/`.
   - **Boot animation:** generate a native-resolution `bootanimation.zip` (all entries `STORED`) with
     `branding/boot/generate.py`. Check where Android's `libbootanimation.so` actually looks on that OS
     version (Android 11 checks `/product/media`, `/odm/media`, `/system/media` — not `/data/local`) and
     bind-mount `${MAGISKTMP}/glassworks_bootanimation.zip` over the stock file in `on post-fs-data`.
9. **Add systemless RRO branding overlays (Android 11+).**
   - **Boot screen strings:** inspect `/vendor/overlay/framework-res*` with `aapt2 dump resources`. If the
     vendor overrides `android_start_title` / `android_upgrading_title` ("Vendor X is starting…"), build a
     static RRO targeting `android` and mount it under `/product/overlay/` via a Magisk module (`/product`
     outranks `/vendor`).
   - **Setup hotspot name:** inspect `/apex/com.android.wifi/priv-app/ServiceWifiResources/ServiceWifiResources.apk`
     to verify the `<overlayable>` name (e.g. `WifiCustomization`) containing
     `string/wifi_localhotspot_configure_ssid_default`, and build a static RRO setting it to `"Glassworks"`
     (`Glassworks_NNNN` instead of `AndroidShare_NNNN`).
   - **Signing and delivery (Kiln + OTA):** static RROs bind-mounted under `/product/overlay/` via Magisk are
     never installed through `pm install`, so `overlays/build.sh` signs each APK with a fresh throwaway RSA
     key per build (Android only checks internal APK integrity on preinstalled `/product/overlay/` overlays).
     Real trust comes from the two delivery paths built from the same XML sources:
     - **Fresh Kiln installs:** build the RROs with `tools/root/overlays/build.sh`, publish them as a
       `blobs/<frame>-overlays/v*` pre-release, pin their SHA-256s in `kiln/assets.lock.json`, and stage them
       in `kiln/scripts/stage-assets.mjs` (keeping git free of compiled APKs; frames whose offline unit tests
       parse the compiled APK bytes directly, like Mirror, may commit tiny prebuilt APKs instead). Have
       `glassworks_agent.sh` fall back to `${MAGISKTMP}` (`$BOOT`) when no frame bundle is installed yet, so
       Kiln installs stage the Magisk overlay module on first boot and activate both overlays on the **next
       restart (second boot)** without waiting for an OTA frame bundle.
     - **OTA frame updates:** `frame-bundle.sh` rebuilds the RROs from source inside `release.yml`'s
       `sign-bundle` job and ships them inside the hybrid-signed frame bundle (Ed25519 + SLH-DSA-SHA2-128s),
       where the bundle's signature is the trust anchor. Verify both overlays report `STATE_ENABLED` in
       `cmd overlay dump` after the second boot.

### Phase 4 — Frame definition, app, frame agent, sensors, and panes

10. **Choose the frame kind and check every feature against [principles.md](../principles.md).**
    - `tested`: generic Android app as-is, no code, `design/frame.json` only.
    - `device`: generic Android app with runtime config or a Kiln recipe, no app module of its own.
    - `full`: its own Gradle app module (`frames/<id>/android`), frame-specific panes (`frames/<id>/panes/`),
      root side (`frames/<id>/tools/root/`), and Kiln recipe (`frames/<id>/installer/`). See
      [frames/README.md](../../frames/README.md) and [What makes a pane](../../pane-api/src/main/java/dev/glassworks/README.md#what-makes-a-pane).
11. **Create the frame design profile and branding assets.**
    - Measure the physical chassis, bezel, screen offset, and hardware buttons carefully into
      `frames/<id>/design/frame.json` (plus `design/recovery.json` for the button/port entry diagram).
    - Generate the 3D render and site banners (`npm run brand -w site`) and keep `python3 tools/check-status.py`
      and `python3 tools/check-doc-links.py` green.
12. **Wire the frame, sensors, hardware panes, and root agent.**
    - **Frame class:** match the device by `Build.DEVICE` (falling back to `GenericAndroid` elsewhere),
      declare exact `provides` matching `frame.json`, wire `presence`, `light` (`AmbientLight`),
      `orientation`, and `cpuThermalZone` (from `/sys/class/thermal/thermal_zone*/type`).
    - **Read-only on-board sensors** (temperature, humidity, etc.) can live as an always-on pane returned
      by `Frame.panes()` with no `PaneSwitch`, polling conservatively and publishing only on meaningful
      deltas.
    - **Actuators and wall hardware** (relays, wall switch inputs, bezel buttons, radios) belong in a
      dedicated pane module (`:pane-<id>`), off by default via `PaneSwitch` (`CONFIG`), never writing
      outputs on startup/shutdown — Home Assistant is the brain and decides every automation.
    - **Frame agent (`tools/root/`):** reuse the shared `frame-agent/` core (`glassworks_loader.sh`,
      `glassworks_agent_lib.sh`, `glassworks_update.sh`, `glassworks_firstboot.sh`) and provide thin
      frame hooks in `frames/<id>/tools/root/` (`glassworks.rc`, `glassworks_frame.sh` declaring
      `FRAME_ID=<id>` and semver `BOOT_FRAME_VERSION`, and `glassworks_agent.sh`) against
      [docs/frame-agent.md](../frame-agent.md) and `FrameAgentContract`, with fast off-device shell
      tests (`tools/root/test/run.sh`).
    - **Signed OTA frame updates (`frame-bundle`):** wire the entire chain atomically — never ship
      `glassworks_bundle` or `"frame-bundle"` half-wired. CI enforces all layers together
      (`tools/release/test/test_release_plan.py`, `kiln/apps/kiln/test/frame-updates-contract.test.ts`,
      `FrameAgentGateTest`, and `DeviceFrameTest`):
      - **Verifier & keyring:** build or reuse the arch-matching hybrid verifier (`glassworks_verify-pq-<arch>`
        from `frame-agent/verify/build.sh --pq --arch <arch>`), pin it in `kiln/assets.lock.json`
        (`blobs/verify/v*`), and stage both the verifier and `frame-agent/glassworks_bundle.keys` in
        `kiln/scripts/stage-assets.mjs`.
      - **Root loader:** declare `service glassworks_bundle ... glassworks_loader.sh install` in
        `tools/root/glassworks.rc` and `FRAME_ID=<id>` + `BOOT_FRAME_VERSION=0.1.0` (bump when breaking
        boot-image requirements change) in `tools/root/glassworks_frame.sh`.
      - **Release line & packager:** add `release.frame` (`bundle: "signed"`,
        `keyring: "frame-agent/glassworks_bundle.keys"`, executable `tools/root/frame-bundle.sh`, and
        `FRAME-CHANGELOG.md`) to `design/frame.json` alongside `"frame-bundle"` in `agent.capabilities`.
      - **App side:** override `Frame.frameRelease` on the frame class (or `DeviceFrame.release` for a
        `device` frame) so Home Assistant gets the Frame update entity and install guidance. If earlier
        boot images shipped without the verifier, gate OTA eligibility on a minimum `BOOT_FRAME_VERSION`.
      - **Kiln overlay:** request the pinned verifier and `bundle-keys` in `recipe.patchBoot()` (and
        `recipe.fel.installAssets` when prefetching) and pass them to `frameAgentOverlay()`, which
        refuses to assemble a bundle-installing boot image without a hybrid verifier and keyring.
    - **Lock down stock ADB and wire USB computer management.** Never leave vendor debug backdoors open
      after installing Glassworks:
      - Check `/system/system/build.prop` and `/system/system/etc/init/hw/init.rc` (plus `/vendor/etc/init/`)
        for `ro.adb.secure=0` and `service.adb.tcp.port=5555`. Close network ADB immediately in
        `glassworks.rc` (`on property:service.adb.tcp.port=5555` → `setprop service.adb.tcp.port -1; restart adbd`)
        and re-check in `glassworks_agent.sh`.
      - Seed `/data/misc/adb/adb_keys` from Kiln's baked `overlay.d/sbin/glassworks_adb_keys` (`0640`,
        `1000:2000`) and enforce `ro.adb.secure=1` via Magisk `resetprop` in `post-fs-data` before `adbd`
        starts (unless `persist.glassworks.adb_auth=off`). Verify stock `adbd` checks `ro.adb.secure` and
        verify `IAdbManager$Stub.TRANSACTION_allowDebugging` plus `AdbDebuggingManager` log lines against
        the device's own `framework.jar` / `services.jar`.
      - Manage `/data/misc/adb/adb_keys` in `glassworks_agent.sh` (publishing `adb-keys`, `adb-asking`,
        `adb-result`, disabling Android's 7-day key expiry with `adb_allowed_connection_time=0`) and wire
        `AgentAdbComputers` into `AppManage.Own(usb = ...)` so **Manage → Security** lets administrators
        approve and revoke USB computers.
13. **Verify the full stack on real silicon and hunt Android/kernel traps.**
    Boot the real patched `boot.img` + debug APK twice, disable the vendor launcher (`pm disable-user --user 0`,
    never uninstall), set Glassworks as HOME, and check:
    - `logcat` for zero crashes (`FATAL EXCEPTION = 0`) and clean `KioskService` startup. Watch out for
      boards whose external-camera HAL advertises `FEATURE_CAMERA_ANY` despite having no camera (gate
      `FOREGROUND_SERVICE_TYPE_CAMERA` on `Capability.CAMERA in frame.provides`).
    - Every `glassworks` property (`ro.glassworks.frame.id`, `ro.glassworks.frame.version`,
      `sys.glassworks.agent.version`, `sys.glassworks.update.version`,
      `sys.glassworks.hotspot_name.status=glassworks`, `sys.glassworks.portal.status=off`,
      `sys.glassworks.adb.auth=on`, `sys.glassworks.adb.status=ok`), plus `ro.adb.secure=1`,
      `service.adb.tcp.port=-1`, and `ss -tln` showing no listener on port `5555`. Confirm
      `${MAGISKTMP}/glassworks_verify --hybrid` executes on the panel's ABI, and test a full signed
      frame-bundle install (`frame-bundle.sh` → stage → `ctl.start glassworks_bundle` → reboot →
      verify `ro.glassworks.frame.version` updates and bad signatures fail closed).
      Watch out for vendor kernels built without `CONFIG_IP6_NF_NAT` (skip `ip6tables -t nat` when
      `/proc/net/ip6_tables_names` omits `nat`).
    - Exact `HOME` component printed by `cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`
      — it often resolves to an `<activity-alias>` (e.g. `Launcher`) rather than `MainActivity`.
    - **Android 11+ Wi-Fi provisioning (`dpm set-device-owner`):** on Android 10, `SYSTEM_ALERT_WINDOW`
      alone unlocked `WifiManager.addNetwork()`, so `dpm set-active-admin` was enough. On Android 11+,
      only a device owner can call `addNetwork()` directly (otherwise Improv falls back to slow
      `WifiNetworkSuggestion`, which cannot override saved networks). Verify `dpm set-device-owner`
      succeeds (0 accounts, `android.software.device_admin` present), confirm `deviceOwner=true legacyApi=true`
      in `Glassworks.Improv`, and verify `remove_admin` clears device owner cleanly on Undo.
    - Live captive portal when starting the setup hotspot (`setup hotspot portal: on <iface>`), Improv BLE
      advertising + GATT service registration, and live sensor / actuator readings in Home Assistant.

### Phase 5 — Kiln browser installer (frame-as-data)

14. **Plug into Kiln's shared engine without putting frame names in engine code.**
    Read [docs/design/kiln/frames-as-data.md](../design/kiln/frames-as-data.md).
    - Put any new reusable USB transport (such as `@glassworks/rockusb`) in `kiln/packages/` with zero
      frame names, full BOT/transport serialization, nonzero CSW residue rejection, timeout session
      poisoning, and a `Fake*Device` simulator.
    - Keep all device specifics in `frames/<id>/design/{installer,recovery}.json` and `frames/<id>/installer/`:
      exact GPT layout checks, backup-before-write + double-read of `boot`, read-back verification of every
      written sector, Copy-B non-write guarantee, `frameAgentOverlay()` contract matching `tools/root/`
      byte-for-byte (including baking `ctx.adbPublicKey` into `overlay.d/sbin/glassworks_adb_keys`, plus
      the arch-matching hybrid verifier pinned in `kiln/assets.lock.json` and `frame-agent/glassworks_bundle.keys`
      staged in `kiln/scripts/stage-assets.mjs`),
      provisioning (`pm disable-user`, `dpm set-device-owner` on Android 11+, verified `HOME` alias, real
      USB product string in ADB picker prompts, `recoveryNote` for cable/power quirks), and reversible undo.
    - Implement the frame's Kiln contract driver (`kiln/apps/kiln/test/contract/<frame>.ts`) and make all
      10 contract cases pass (clean, auth refused, USB drop, reload in every step, stalled download,
      no-touch) with zero expected failures, alongside `kiln/apps/kiln/test/frame-updates-contract.test.ts`.
15. **Run a full end-to-end browser install and undo on a real panel from factory state.**
    Stage the frame's assets in `kiln/assets.lock.json`, restore the panel to stock, run the browser
    installer end-to-end with no manual commands, verify undo returns the panel to stock, and only then
    promote `status` out of `development`.

## Recommended stacked PR structure

A full frame bring-up touches bootpatch, USB transports, branding, Android app/panes, root scripts, and
Kiln. Reviewing all of it in one mega-PR is painful; slicing it into four focused, stacked PRs keeps each
review small, testable, and independently verifiable:

| Layer | Base | Scope | Verification gate |
|---|---|---|---|
| **PR 1 — Foundation, transport, design & research** | `main` | Reusable transport / bootpatch extensions (e.g. `arm64-v8a`, `@glassworks/rockusb`), `design/frame.json`, 3D frame-card parts & render, site banners, Day-1 hardware research notes, read-only recon scripts | Workspace tests + typecheck + site build + doc/status checks + offline check against real dump |
| **PR 2 — Early splash & boot branding** | PR 1 | Early bootloader splash replacement (e.g. `RSCE` container in `@glassworks/bootpatch`), `branding/boot/` target, splash research note | `bootpatch` tests + `branding/boot/test` + live splash boot verified on panel |
| **PR 3 — App, hardware panes, sensors, frame agent & RROs** | PR 2 | `frames/<id>/android`, `frames/<id>/panes/*`, `Capability` additions, `tools/root/` services + RRO overlays + shell tests, `docs/frame-agent.md` updates (defer `frame-bundle` until PR 4 if the Kiln recipe isn't in PR 3 yet) | Gradle unit tests + `FrameAgentGateTest` + root shell tests + **two-boot live silicon verification** + live screenshot attached |
| **PR 4 — Kiln browser installer & OTA frame updates** | PR 3 | Frame-neutral transport hooks in `@glassworks/kiln-core`, `design/{installer,recovery}.json`, `frames/<id>/installer/`, Kiln contract driver, plus atomic `frame-bundle` wiring (`release.frame`, `frame-bundle.sh`, `FRAME-CHANGELOG.md`, `Frame.frameRelease`, pinned hybrid verifier & keyring in `assets.lock.json` / `stage-assets.mjs`) | Installer unit tests + full Kiln contract suite (10/10) + `frame-updates-contract` + `test_release_plan` + `frame-neutral` + typecheck + Next.js build (+ real-panel browser & signed-bundle run before merge) |

Any shared core UX polish you discover while testing on the new panel (such as onboarding copy or shared
overlay tweaks) should go in its own small PR directly against `main` rather than riding inside the frame
stack.

## Working habits

- **Change one variable at a time, and bisect.** The S1's DRAM bug had six candidate differences.
  Matching all six made it boot. A bisect showed that only one mattered, and that turned a
  six-change patch into one upstream fix.
- **A memory test that passes proves little.** Write-then-read tests from the host passed on RAM
  that corrupted ~300 words per MiB under real code. Test with the access patterns real code uses:
  copies, bursts, and code executing from DRAM.
- **Diff against the vendor's working state.** Most bring-up bugs are "we program it differently from
  the vendor". Read the vendor's registers from its running OS (on Allwinner,
  `/sys/class/sunxi_dump/dump`) and yours over the recovery mode, and compare them.
- **Get a signal out early.** When nothing prints, put raw UART writes at each stage. The TF-A debug
  patch in [`frames/aqara-s1-plus/tools/fel/tfa`](../../frames/aqara-s1-plus/tools/fel/tfa/README.md) does this.
- **Prove a protocol against the vendor's own tool.** For the wall base, we wrote an emulator from the
  disassembly and ran Aqara's `bracket_cli` against it on the panel ([base-protocol.md](../../frames/aqara-s1-plus/research/base-protocol.md)).
  For the radio, we proved the flash path by reflashing the identical stock image first.
- **Vendor binaries:** stripped ARM/ARM64 binaries yield quickly to `strings`, `llvm-objdump -d`, `dtc`,
  `aapt2`, and `jadx`. Record the binary's name, version, and the offsets you read, never the bytes.
- **Name the vendor behavior that fights you.** "The screen turns off at night" turned out to be a
  hidden DND rule in Aqara's system manager ([screen-policy.md](../../frames/aqara-s1-plus/research/screen-policy.md)). "Wi-Fi drops"
  turned out to be a watchdog tied to the cloud daemon ([debloat.md](../../frames/aqara-s1-plus/research/debloat.md)). A floating
  navigation pill and 5-second Home chooser on the Shelly XL came from `cloud.shelly.stargate` and
  `cloud.shelly.placeholder` staying enabled. Find the component before working around the symptom.

## Platform notes: what past frames taught us

### Allwinner A133, FEL, and Android 10 (Aqara S1 Plus)

- **FEL:** hold the PCB button while plugging in USB-C (`1f3a:efe8`, SoC id `0x1855`). Unauthenticated
  because secure boot is off and no ROTPK is fused. Stock U-Boot's `usb burn from boot` is a ~700 ms
  key-burning mode, not a way in.
- **`sunxi-fel` limits:** `sunxi-fel spl` runs DRAM init and returns to FEL; upload U-Boot in **64 KiB
  chunks** and `reset64` into it (`sunxi-fel uboot` times out at the 408 MHz boot-ROM clock). Use
  `SUNXI_NO_PMIC` and `SYS_CLK_FREQ=408000000`, and run U-Boot at EL3 (`NO_BL31=1`).
- **DDR4:** boot0 programs **MR0 = `0x520`**, mainline programmed `0x840`, causing read→write turnaround
  corruption that simple tests missed ([fel.md](../../frames/aqara-s1-plus/research/fel.md#what-had-to-be-fixed)).
  Test DRAM with `cp.q` and `cmp.q` from U-Boot.
- **U-Boot and fastboot:** build U-Boot in an arm64 Linux container; set `ENV_IS_NOWHERE`; patch in
  `upload` (`fastboot get_staged`) + `oem run:` (64-byte command limit, 512 MiB buffer cap, `mmc 1` in
  U-Boot vs `mmc 2` in Linux). Unset `ANDROID_SERIAL` before running `fastboot`.
- **Android 10 quirks:** Aqara's `su` only works from UART (`su 0 <cmd>`, not under `adbd`). Init is
  two-stage, so ramdisk `.rc` files must go through Magisk `overlay.d/*.rc`. `vbmeta` carries flags `3`
  at offset 120 (big-endian u32) while reporting locked. `ro.adb.secure=1` wasn't actually checked by the
  S1's `adbd` ([adb-keys.md](../../frames/aqara-s1-plus/research/adb-keys.md)) — always test with a fresh
  key. SELinux is permissive, so design root services assuming any app can set properties
  ([root.md](../../frames/aqara-s1-plus/research/root.md)). Never change `wm density`. Watch for wrong
  factory time zones (`Africa/Algiers`) and hidden DND schedules.

### Rockchip RK3566, RockUSB, ARM64, and Android 11 (Shelly Wall Display XL)

- **No-disassembly entry:** holding the external top bezel button (SARADC `volumeup-key`) at power-on
  enters RockUSB Loader (`2207:350a`). Stock `adb` is open (`ro.adb.secure=0`, USB product `Blake`,
  `2207:0006`). Warm MaskROM (`rkdeveloptool rd 3`) wedged USB across macOS, Windows, and Chrome WebUSB,
  so don't depend on it.
- **Vendor 32 MiB read wall & dual-copy FIT U-Boot:** RockUSB reads crossing sector `65536` (32 MiB)
  return `0xCC` with `status=0`. `uboot` (4 MiB) holds two identical 2 MiB FIT copies (`Copy A` at LBA
  `16384`, `Copy B` at LBA `20480`); SPL checks SHA-256 only (no signature `value`) and falls back to
  `Copy B` on bad magic or hash. Flipping two AArch64 instructions in `Copy A` (`b.ls #40` → `b #40` to
  lift the read cap, and `b.ne #52` → `nop` on the `0x5242c301` `BOOT_LOADER` check for hands-free
  `autoLoader` re-entry) plus recomputing `/images/uboot/hash/value` unlocks full eMMC reads and
  auto-reboots back into Loader on `reset(0)`. Always restore byte-exact stock `Copy A` (verified against
  untouched `Copy B`) before booting Android.
- **Rockchip `RSCE` early splash:** `boot.img` header v2 carries an `RSCE` container in its `second`
  section (`logo.bmp`, `logo_kernel.bmp`, plus battery bitmaps). Each 268-byte `ENTR` record includes a
  20-byte SHA-1 digest verified by U-Boot (`Invalid DTB hash !`). U-Boot rejects compressed 24-bit BMPs;
  use full-panel 8-bit `BI_RLE8` rotated 90° CW for a native portrait DSI panel (`800×1280` for a
  `1280×800` landscape display) so the background doesn't show as a box on U-Boot's black.
- **ARM64 Magisk & Android 11 branding:** use `abi: 'arm64-v8a'` (`libbusybox.so` must be AArch64 ELF)
  and `preinitDevice: 'cache'`. Bind-mount `glassworks_bootanimation.zip` over `/odm/media/bootanimation.zip`.
  Override Shelly's `/vendor/overlay/framework-res*` boot strings and `com.android.wifi.resources`
  (`WifiCustomization` / `wifi_localhotspot_configure_ssid_default`) via a Magisk `/product/overlay/`
  module; confirm `STATE_ENABLED` on the second boot.
- **RK3566 / Android 11 real-silicon gotchas:**
  - Stock kernel builds `CONFIG_IP_NF_NAT=y` without `CONFIG_IP6_NF_NAT`; skip `ip6tables -t nat` when
    `/proc/net/ip6_tables_names` omits `nat`, or the hotspot portal cleanup loops in error.
  - Rockchip's external-camera HAL makes Android advertise `FEATURE_CAMERA_ANY` on camera-less boards;
    gate `FOREGROUND_SERVICE_TYPE_CAMERA` on `Capability.CAMERA in frame.provides`.
  - Verify `HOME` with `cmd package resolve-activity --brief` — `<activity-alias>` components resolve by
    alias name (`Launcher`), not `MainActivity`.
  - Don't stop at vendor app strings for sensors: Stargate referenced absent `sht3x-user`, while the live
    `CHT8305` temperature and humidity sensor was world-readable (`0664`, `run-as` verified) at
    `/sys/devices/platform/twi.1/i2c-1/1-0040/{temp1_input,humidity1_input}`, and SoC CPU temperature was
    at `/sys/class/thermal/thermal_zone0/temp` (`soc-thermal`).
  - Stock `/system/system/build.prop` sets `ro.adb.secure=0` and `/system/system/etc/init/hw/init.rc`
    unconditionally runs `setprop service.adb.tcp.port 5555` on boot (wide-open unauthenticated LAN ADB).
    Close `tcp:5555` in `glassworks.rc`, seed Kiln's `glassworks_adb_keys` + enforce `ro.adb.secure=1` via
    Magisk `resetprop` in `post-fs-data`, and manage USB keys via `AgentAdbComputers`.
  - On Android 11, `SYSTEM_ALERT_WINDOW` no longer unlocks `WifiManager.addNetwork()` — Kiln must set
    `dpm set-device-owner` so Improv joins Wi-Fi directly (and `ScreenPolicy.removeAdmin` clears device
    owner on Undo). Also recommend a USB-C to USB-A cable in Kiln: USB-C to USB-C cables can brown out the
    panel.

## Document everything

For every session on the hardware, record the following in the frame's `research/` notes (or a new note
from [TEMPLATE.md](TEMPLATE.md)):

- **Date, device, firmware**, and what state the device was left in.
- **Exact commands and their output,** redacted: no serials, MACs, EUI64s, keys, PAN IDs, or tokens.
- **The confidence of each claim:** *verified* (ran it, with the date), *read* (from source or a binary,
  with the file and the line or offset), or *untested*.
- **Dead ends,** with the reason each one failed.
- **The scripts you used.** Make them reusable and put them under `tools/`, with a header saying what
  they touch (RAM only, read-only, writes eMMC). Strip hardcoded serials, IPs, and home paths first.
- **Upstream state:** patches sent, with their Message-ID or PR link, and what to drop once they land.

## Checklist for a new device (frame)

Fill this in as the new frame's `research/hardware.md` before writing frame code. Each blank line is a task.

| Question | Aqara S1 Plus (Allwinner / Android 10) | Shelly Wall Display XL (Rockchip / Android 11) |
|---|---|---|
| SoC, RAM, storage, PMIC | A133 (`0x1855`), 2 GiB DDR4, 8 GB eMMC, AXP806 | RK3566 (`3566`), 2 GiB RAM, 32 GB eMMC, RK805 |
| Recovery mode, and how to enter it | FEL (`1f3a:efe8`), PCB button + USB-C | RockUSB Loader (`2207:350a`), external top bezel button + USB-C |
| Console / case opened? | 3-pin UART, 3.3 V, 115200 8N1 (case opened) | Not needed — open `adb` + external Loader button (case stays sealed) |
| Secure boot / AVB enforced? | Off / no (`vbmeta` flags `3`) | Off / no (`orange`, `flash.locked=0`, `vbmeta` flags `2`) |
| Bootloader quirk / read path | Custom U-Boot over FEL (`upload` + `oem run:`) | 32 MiB `0xCC` read wall; lifted via Copy-A-only FIT patch (`Copy B` untouched) |
| Root method & ABI | Persistent Magisk (`armeabi-v7a`) on `boot` | Persistent Magisk (`arm64-v8a`, `preinitDevice=cache`) on `boot` |
| Android version, `build.type`, SELinux | Android 10, `user` (`test-keys`), Permissive | Android 11, `user` (`release-keys`), Permissive |
| Display size, orientation | 1440×720 landscape, density 1.5 | 1280×800 landscape (native 800×1280 portrait DSI), 160 dpi |
| Early splash & boot animation | `bootlogo` partition; bind-mounted `bootanimation.zip` | `boot.img` `RSCE` `second` section (8-bit RLE8); bind-mount `/odm/media/bootanimation.zip` |
| Branding RROs | Hotspot name RRO | `/product/overlay/` RROs for boot strings (`android`) & hotspot (`WifiCustomization`) |
| Radios (chip, bus) | EFR32MG21 (Zigbee/Thread on SPI) + Wi-Fi/BLE | AIC8800 (SDIO Wi-Fi + `/dev/ttyS1` BLE); no Zigbee/Thread |
| Sensors | VI5300 ToF, MK6212 ambient light | Radar (`gpio_keys`), STK3A5x ambient light, CHT8305 temp & humidity (`twi.1`), `soc-thermal` |
| Vendor daemons that fight a kiosk | `ha_master`, system manager DND rule, Wi-Fi watchdog | `cloud.shelly.stargate` (floating pill & Home chooser), `cloud.shelly.placeholder` |
| Peripherals | Wall base over `/dev/ttyS3` | Latching mains relay (`strelay/relay1`), SW input (`event5`), 4 bezel buttons (`event3`) + LEDs |
| Stock ADB posture & hardening | `ro.adb.secure=1` (`adbd` module + `glassworks_adb_keys` + Manage → Security) | Stock `ro.adb.secure=0` + `tcp:5555`; closed `tcp:5555`, enforced `ro.adb.secure=1` via `resetprop` + `glassworks_adb_keys` + `AgentAdbComputers` |
| OTA frame updates (`frame-bundle`) | Hybrid verifier (`glassworks_verify-pq-armhf`) + `glassworks_bundle.keys` + `glassworks_bundle.pub`, `tools/radio/frame-bundle.sh`, `AqaraS1Plus.frameRelease` | Hybrid verifier (`glassworks_verify-pq-aarch64`) + `glassworks_bundle.keys`, `tools/root/frame-bundle.sh`, `ShellyXlFrame.frameRelease` (OTA gated on `>= 0.2.0`) |
| Undo path | Flash stock `boot` and `vbmeta` from backup | Flash stock `boot` and restore stock `uboot` Copy A from backup; re-enable Stargate |
