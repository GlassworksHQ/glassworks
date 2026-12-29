---
topic: method
evidence: verified
---

# Bringing up a new device: the end-to-end playbook

Start with a working device and a question. Find out which revision is on the bench, what an owner can
do with it, how to recover and what actually worked. A useful outcome may be an app-only install, a
reversible trial, a verified installer or a documented reason to stop.

Use [Gather scripts](../../gather/README.md#local-bring-up-runner) from intake through handback. One
script works in the owner’s browser, in the CLI and in a maintainer’s coding agent. A frame can carry
named checks before or after merge. The [hardware notes](README.md) record the observations behind them.

Write things down as you go (see [Document everything](#document-everything)). A failed attempt you
recorded is worth more to the next person than a success nobody can repeat.

## Purpose, scope, and safety boundaries

Glassworks is an open-source, local-first Home Assistant wall panel controller. Device bring-up exists
for **owner-authorized right-to-repair and interoperability**: letting people who physically own a wall
panel run open-source local software on their own hardware instead of a cloud-tethered vendor launcher.

Every bring-up in this repository operates within explicit technical and defensive boundaries:

- **Use hardware the owner controls.** Run hands-on checks at the owner’s computer. Use a sessionless
  Gather check for asynchronous work or a room when someone needs to guide a physical step. Ask who is
  on site, what depends on the panel and who can restore it. Stop before any interruption to an appliance
  or unattended installation. No scanning other devices, vendor services or accounts.
- **Document trust at each stage.** Record early authentication, bootloader policy, Android verified
  boot, OS restrictions and the supported recovery path separately. Keep signed stages intact. Never
  seek an exploit, defeat cryptographic verification or assume a bootloader accepts an image. Begin
  with the supported app or recovery path. Stop when no authorized, reversible path has evidence.
- **Defensive, zero-brick engineering.** Read first, write second; back up and SHA-256-hash every
  partition you might touch outside the repo before any persistent change; verify every write by reading
  it back; never overwrite secondary hardware fallback copies (`Copy B`); keep stock OS partitions
  (`system`, `vendor`, `product`, `super`) untouched; and always keep a tested undo path back to stock.
- **Clean-room code and strict IP/privacy hygiene.** Never commit vendor firmware, vendor binaries,
  extracted APKs, secrets, tokens, MACs, serials, hostnames, or unit-unique security partitions. Dumps
  stay in `dumps/` (gitignored) or an external archive; protocol modules, boot patchers, and installers
  are written clean-room from observed interfaces and documented behavior.
- **Check power and data separately.** Follow the exact board’s power instructions. A glowing screen
  proves very little about data or stability under load. A charging cable, a host-only port and an
  incorrect mode can all yield an empty chooser. Record what you saw before changing one variable.
- **Real silicon before merge.** Any change to boot patching, bootloader unlocks, init scripts, or the
  root agent must run and be verified on a real device before merge.

## The order of work

Keep a separate evidence file for each pass on each revision. Never mix devices, reuse an earlier
backup as evidence about the current panel or infer a completed step from a request. Use the same
public model name throughout. Leave identifiers, addresses, dumps and private links out of the repo.

| Question | Gather pass | What to keep |
| --- | --- | --- |
| Which unit is here and who can reach it? | `intake` | Model, baseline screen, power, known data cable and owner availability |
| Does Android answer briefly? | `quick` | Five short reads in order, even if some fail |
| What does the stock system expose? | `android`, `hardware` | Recognized OS build or firmware, ABI, policy, normal features and bounded counts |
| Which stages are protected? | `policy` | Separate observations for each stage and the path actually demonstrated |
| Is the expected mode available? | `recovery` | Actual transport, what responded and a tested way back |
| What could we restore? | `backup` | Target coverage, independent reads, read-back and stock startup as distinct results |
| What happened on a particular beta? | `trial` | Pinned PR and revision in the research note, last step and verified milestones |
| Did the panel work? | `installed`, `peripherals` | Startup, launcher, services and observed physical behavior |
| Did Undo and handback work? | `undo`, `handback` | Stock state, settings, removed test apps, original radio mode and owner confirmation |

On the bench, preview a pass before you run it. The CLI works from the checkout (or via
`@glassworks/gather`) without a room or network service. For a panel in your own hand, initialize a
local bench session outside Git (`dumps/`) so checks, mode switches, read-twice backups, RAM trials,
read-back-verified flashes, APK installs and verified Undo all record into one `session.json` that
`research` can turn into a redacted hardware note draft:

```sh
node gather/cli.mjs bench init --session dumps/panel-bench --device "Dahua VTH5341G-W" --frame dahua-vth5341g
node gather/cli.mjs run quick --frame dahua-vth5341g --via adb --wait 10 --session dumps/panel-bench
node gather/cli.mjs bench step rockusb-gpt --session dumps/panel-bench
# Use BOOT_START and BOOT_SECTORS from rockusb-gpt above (never overwrite GPT/idbloader or U-Boot Copy B):
node gather/cli.mjs bench backup --session dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --name boot
node gather/cli.mjs bench flash --session dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --image dumps/boot-patched.img --confirm
node gather/cli.mjs bench restore --session dumps/panel-bench --backup boot-01 --confirm
node gather/cli.mjs research dumps/panel-bench/session.json --out draft.md
```

Read partial results even when the CLI exits with code 2. A missed window remains untested. Ask
`gather_script` for the same profile to send an owner a link. `gather_evidence` reviews the returned
JSON without joining a room. Add a missing probe as a reviewed step and a bounded reducer with
tests. A script must never carry arbitrary shell text, executables, local paths or permissions.

### How to interpret secure boot

The [Studio Mirror 1.1](../../frames/lululemon-mirror-1.1/research/hardware.md) is the counterexample
to a single “secure boot means stop” decision. Its board notes record enabled NXP HAB, a locked
Fastboot interface, a protected stock boot chain and a separately verified RAM-only trial on that
revision. Keep the signed early boot areas untouched. A RAM trial establishes only the tested behavior.
Persistent eligibility, recovery and the state of the owner’s data each require their own evidence.
The [original Mirror](../../frames/lululemon-mirror/README.md) has a different board and recovery
contract. Never transfer either result to the other model.

For each claim, record the source and build. An Android property is a report from the running OS.
A locked loader describes that interface. A signed image tells you something about that image.
None alone settles whether an ordinary app can run or whether a supported recovery method exists.
Keep unknowns explicit. A device with no demonstrated way back stays on the observation or app path.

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
| Public photos, vendor specs or a sibling board only | Candidate. Label inferences `read` or `untested`. Verify the physical revision, firmware and supported ports. |
| Compatible Android with an owner-approved app install | Test the app path first, including on locked systems. Check Home selection, permissions and return to the original app. |
| Signed or locked stages with a documented, independently tested reversible option | Limit trials to that option and revision. Leave protected stages alone. |
| Confirmed supported recovery, compatible storage layout, verified stock backups and tested return | Evaluate a device-specific Kiln recipe. Require independent hardware evidence before promotion. |
| Unknown revision, unsafe power, appliance dependency or no recovery for the proposed change | Stop before any state change. Record what could safely answer the next question. |

For an owner-assisted follow-up, use [Gather scripts](../../gather/README.md#scripts-without-a-room).
Ask `gather_script` for the questions and hardware checks that would resolve the remaining uncertainties.
The owner can run the link without a session and return an edited report. Keep public research and
owner observations distinct. Generating a script does not verify the hardware.

### Phase 1 — Bench recon before opening the case

1. **Establish the baseline.** Record the model, physical revision, maker’s firmware and software
   already installed. Use `intake`. Ask whether it’s operating an appliance, which screen is running
   and how the owner normally uses it. Keep the original account, launcher, settings and radio mode
   private. Only record whether you restored them.
2. **Use an existing, authorized connection.** For a short ADB window run `quick` first. Try the
   longer `android` and `hardware` scripts separately. Android features can be declared without usable
   drivers. A present audio service doesn’t establish working speakers. An ADB interface can enumerate
   while the shell is unavailable. An empty response proves neither absence nor a lock.
3. **Record only the mode you actually observe.** Use `recovery` on an already available connection.
   An optional mode change in the browser requires a separate owner decision and reselecting the
   same panel. Stop on a mismatch. A disconnected reply does not establish a successful restart.
   For a console, confirm the board-specific voltage and adapter from verified documentation before
   any connection. The S1 Plus and Mirror 1.1 use different levels. Prefer an existing receive-only
   capture. Keep raw logs private and record only the relevant markers and confidence.

### Phase 2 — User-reachable entry point and byte-exact stock backup

4. **Identify the supported route a future owner can use.** Match the exact board, firmware,
   partition layout and recovery transport. Record failed or unavailable entry methods. A successful
   USB identification is evidence of a connection only.
5. **Prove the backup before any persistent change.** Use the approved frame-specific backup tool in
   Kiln or an individually reviewed Gather room step. Preserve the originals outside the repo. Hash
   every target locally, read critical targets independently twice and check lengths and coverage.
   Stop for truncated reads, repeated filler, any disagreement, an uncertain source or a missing
   target. Two matching copies can still be two copies of the wrong bytes.
   - Use `backup` to compare each pair locally and record coverage, recovery and the owner's observed
     state separately. The report includes the comparison result only. It never authorizes a write.
   - Require a reliable way back and verify writes by reading back. A successful return status is
     insufficient. The documented stock original-Mirror in-place restore exception is limited to that
     exact procedure. It never generalizes to a new frame.
   - Once you have `boot.img` and `super.img` offline, unpack `boot.img` (header version, kernel arch,
     ramdisk, DTB) and split `super.img` to inspect vendor `init.*.rc` scripts, `ueventd.rc`, `/vendor/overlay`,
     `ServiceWifiResources.apk`, and decompile the vendor launcher (`jadx`) to map every hardware interface
     and vendor daemon that could fight a kiosk.

### Phase 3 — Minimal persistent boot patch and branding

Proceed here only for a frame with an approved persistent installation path. App-only or RAM-only
work can continue with the relevant frame, installer and handback checks. Never patch a protected stage.

6. **Limit changes to the documented targets.** Archive and verify every original. Keep fallback
   copies intact and account for settings, apps and data separately from the partition restore.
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

### Phase 6 — Verify the outcome and hand the panel back

Run `trial` against the matching Kiln beta recording. Record the PR, commit and frame in the research
note. A completed step can precede a later failure. Treat a missing event as unobserved, never as proof
that the operation didn’t happen. Keep recovery instructions ahead of another attempt.

Compare `installed` and `peripherals` with the baseline. After an approved Undo, record both read-back
and visible startup. Finish with `handback` even on a dead end. Remove temporary test apps, restore the
original settings and radio mode, and ask the owner to confirm a usable screen. If a link dies before
you can check, leave the outcome untested and record who can follow up. Don’t automatically restart,
reset or repeat a write. The sessionless passes capture evidence. Kiln or a separately approved Gather
room retains responsibility for changes to a panel.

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

## Recent frame lessons

- The [Shelly X1i](../../frames/shelly-wall-display-x1i/research/hardware.md) and
  [X2i](../../frames/shelly-wall-display-x2i/research/hardware.md) need independent baseline, backup and
  Undo evidence. Similar software does not establish display geometry, rotation or base behavior.
- The [NSPanel Pro Gen 2](../../frames/sonoff-nspanel-pro-gen2/research/hardware.md) changed its splash
  layout between 4.7.0 and 4.10.0. Keep the stock firmware next to the exact check. An image inspected
  offline can support a parser fix while an install on that firmware is still untested.
  The [120](../../frames/sonoff-nspanel-pro-120/research/hardware.md) also illustrates why a recovery
  screen can have consequences for owner data. Never assume a sibling’s recovery behavior.
- The [Dahua intercom](../../frames/dahua-vth5341g/research/hardware.md) separates power, USB enumeration,
  shell availability and working audio. Record those separately. A benchmark interrupted by a lost
  connection stays incomplete even if the app started.
- The [Apolosign calendar](../../frames/apolosign-calendar/research/hardware.md) illustrates the app-first
  route. Keep pre-hardware sources separate from owner observations. Check support on each variant.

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
- **Reproduction.** Pin the Gather script JSON or frame title and revision, selected transport, tool
  versions and any observed mode changes. Start from the CLI research draft, review the redacted rows,
  add the exact safe commands and explain each stop. Keep unreviewed output, images and owner details local.
- **Upstream state:** patches sent, with their Message-ID or PR link, and what to drop once they land.

## Checklist for a new device (frame)

Fill this in as the new frame's `research/hardware.md`. Add the exact revision and firmware, the
Gather passes that produced each result, boot authentication by stage, the backup and read-back
outcomes, tested recovery and the final handback state. Leave unsupported claims untested.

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
