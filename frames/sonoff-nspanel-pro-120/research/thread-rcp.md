---
topic: radio
evidence: verified
---

# Can the NSPanel Pro 120 run a Thread radio and return to Zigbee?

**Status (2026-12-15): functional flash-and-return cycle passed on one panel (no flash read-back); Thread traffic untested in this note.** Thread roles and forwarding have been tested on a panel since: see [radio.md](../docs/radio.md).
- **The RCP runs:** our 115200 no-flow OpenThread RCP boots on the radio, answers Spinel and reboots into Gecko 2.5.2 on request (step 6).
- **Rollback works:** SONOFF's EZSP 8.0.2 reinstalled from that menu.
- **The other bench's RCP too:** its image did the same at 115200 RTS/CTS.
- **Not covered:** we had no SWD, so there was no flash read-back, and nothing exercised an actual Thread network.
- **Still the gate:** without SWD, a silent image can only be recovered through PD02, which is unproven here. This unit's maintainer chose not to use SWD, so the rule here is narrower than step 2: only images that have already passed this functional cycle go on a panel. That is a smoke test, not a verified recovery. A unit with a probe should still follow step 2's backup and read-back.

Device under study (read): SONOFF NSPanel Pro 120, SM-044 / EFR32MG21 on RK3326 UART5, Android 8.1, stock 4.5.3.
Tools (verified offline): radare2 6.2.2, Python, Docker 29.4.0 on Apple silicon, universal-silabs-flasher (USF) 1.3.0.
Steps 1–3 used no panel, debugger, ADB or serial connection. Step 4 is a no-write rehearsal on one panel over ADB. “Read” includes other people's bench results. “Verified offline” applies only to local files and builds.

## Question

Can we give the [radio pane](../../aqara-s1-plus/docs/radio.md) exclusive use of this radio for Thread, then give the original coordinator back to SONOFF? The hard case is a valid image that boots but never answers.

## How we got here

**Read.** The [3.7.0 probe](hardware.md#radio-probe-read-only-for-the-bench) found EZSP v8, XON/XOFF and a supervised `zgateway`. The [4.5.3 probe, steps 4–7](https://github.com/GlassworksHQ/glassworks/blob/c0d551a91ba98728dc2e9d0a595fb4a845e9bcf6/frames/sonoff-nspanel-pro-120/research/firmware-4x.md) found the eWeLink app owning Zigbee, EZSP v14, EmberZNet 8.0.2 build 397, standalone bootloader version word `0x2502`, and a matching upgrade file. This plan covers **only that 4.5.3 baseline**. The 8.0.2 file would upgrade a 3.7.0 radio.

**Read / recommendation.** Use plain OpenThread RCP over Spinel/HDLC. Android can run OTBR directly. Simultaneous Zigbee would add radio scheduling, CPC, cpcd, zigbeed and host/firmware version coupling. [Home Assistant recommends dedicated firmware](https://www.home-assistant.io/connectzbt1/). Be precise about deprecation. [Silicon Labs deprecated the old application note](https://www.silabs.com/documents/public/application-notes/an1333-concurrent-protocols-with-802-15-4-rcp.pdf) and [announced the container's retirement](https://www.silabs.com/documents/public/release-notes/emberznet-release-notes-8.1.1.0.pdf). [Its 9.1 release notes](https://docs.silabs.com/sisdk-release-notes/2026.6.0/sisdk-zigbee-release-notes/sisdk-zigbee-sdk-release-notes) still discuss zigbeed. We found no basis for calling every CPC or multi-PAN configuration deprecated. Switching back to Zigbee here requires restoring firmware.

## What we tried

### 1. Check the rollback file (2026-12-15, verified offline)

Run outside Glassworks. This downloads a private release asset and extracts **only** its application locally.

```sh
gh release download nspanel-pro-120-stock-4.5.3 -R GlassworksHQ/glassworks-private-bins -p 'ncp-uart-hw_*.gbl'
stock=ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl
shasum -a 256 "$stock"
# 0ee98695d91a824e36a68d29153fe592fffa081af9c7177a6f30a7bb8d00388e
python3 - "$stock" <<'PY'
from pathlib import Path
import struct, sys, zlib
d = Path(sys.argv[1]).read_bytes()
assert len(d) == 242064 and zlib.crc32(d) == 0x2144df1c
assert struct.unpack_from('<III', d, 52) == (0xfd0303fd, 241992, 0x4000)
Path('stock.bin').write_bytes(d[64:-12])
PY
r2 -q -a arm -b 16 -m 0x4000 -e scr.color=0 -c 'pd 41 @ 0x4d3c; px 16 @ 0x4db0; px 28 @ 0x3a374; pd 122 @ 0x7e14' stock.bin
```

**Verified offline.** The extracted stock application hashes to `b246888c8dff4a2c9b6f99afc20476f0515ec71a3ac3c48608677c95cfd860f1` (`shasum -a 256 stock.bin`). Header v3 flags zero, application info, one program tag, end CRC. No bootloader, SE upgrade, signature or encryption tag. Program bytes span `[0x4000,0x3f144)`, reset vector `0x4e9d`. USF's `dump-gbl-metadata --firmware "$stock"` returns `null` because there's no Nabu Casa metadata. This file cannot restore the first 16 KiB, Zigbee network state or manufacturing data.

### 2. Decode the board setup (2026-12-15, read)

**Read.** Same pins as the earlier probe, with two corrections to how to reproduce them. At `0x4d56..0x4d64` the caller assembles these bytes on the stack (little endian).

```text
00 80 05 50 | 21 | 03 01 | 03 00 | 02 03 | 02 04
USART0       clk   TX PD1  RX PD0  CTS PC3 RTS PC4
```

The clock selector occupies **one byte** here. The last 04 comes from `movs r3,4` at `0x4d60`. The 28-byte async template at `0x3a374` has 115200 at +8 and **zero** at +25. After the copy, `0x4d4c/0x4d52` write 3 to `sp+0x4d` (template base `sp+0x34`). The callee at `0x7e14` reads byte +25 at `0x7ece`. Follow the GPIO mode calls to `0x64b0` at `0x7e84/90` (TX/RX), `0x7f20` (CTS) and `0x7eea` (RTS). Both flow pins are configured in the NCP. A successful exchange with host `-crtscts` proves neither direction of backpressure.

**Read.** To repeat the other checks use the same r2 command with `-c 'pd 36 @ 0x78d8; pd 11 @ 0x313c6; pd 10 @ 0x6c00; pd 12 @ 0x319d0; pd 44 @ 0x121a0; pd 26 @ 0x5404'`. Also scanned Thumb BL/B.W targets for direct calls to `0x64b0`.

| Evidence in stock application | Interpretation (read) |
|---|---|
| `0x313d4 → 0x319d0 → 0x34ada → 0x121a0` | Antenna config starts zeroed, byte 2 set to **1**, both external pin enables zero. Internal RF path 1. No external antenna switching in this call. |
| `0x313d0 → 0x6c00 → 0x34c80 → 0x13164` | PTI config zeroed except 1,600,000 at +4. Mode 0, no active trace pins. `0x5404` drives PA03 and sets up CoreSight trace (SWO), separate from PTI. |
| `0x4cfa → 0x78d8` | 38,400,000 Hz. Depending on DEVINFO +0x14c bit 19, use the low byte at +0x150 or the halfword at `0x0fe00100` (erased → 140). One capacitor gets a signed adjustment and saturation at `0x790e..18`. Preserve factory data. |
| `0x313c8 → 0x6be8 → 0x69ec`, table `0x3a408` | PA conversion tables with three level ranges. These are insufficient to infer actual dBm requested by the host. No dedicated FEM enable, LNA, RF switch or LED evident among direct GPIO calls. Indirect calls or register writes remain possible. |

### 3. Adapt and build the RCP (2026-12-15, verified offline)

**Read.** The pinned [Nabu Casa tree](https://github.com/NabuCasa/silabs-firmware-builder/tree/dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7/manifests/nabucasa) has no ZBDongle-E manifest. SkyConnect (ZBT-1) targets EFR32MG21A020F512IM32 but uses PA6/PA5/PB1/PB0 in TX/RX/CTS/RTS order. Yellow uses an MGM210 module with PA5/PA6/PD2/PC1. Neither is a drop-in image. We kept SkyConnect's **assumed** 512 KiB / 64 KiB target. The part suffix and PA supply are unverified. If they differ, stop and reassess the build.

**Verified offline.** The first no-flow build linked `nvm3_open` at startup and a bootloader fault handler capable of writing a cache. Its default NVM3 range was `[0x74000,0x7e000)`. An application-only GBL says nothing about what the application writes after reset. Discarded that build. Defining the fault switch on the compiler command line then failed with `redefined [-Werror]`. Set it in SLC configuration instead and return unsupported from the default NVM3 initializer in this bench build. The Thread dataset lives on Android.

**Untested trade-off.** The application loses the SDK's NVM-backed peripheral fault recovery. A bootloader that needs it could fault at startup. Check the saved bootloader's peripheral list and UART against the SDK's automatic setup (`btl_interface.c`, `bootloader_ppusatdnSaveReconfigureState`) before writing. Keep physical recovery available. Neither change modifies the installed bootloader.

#### Rebuild outside Glassworks (verified offline)

Docker on Linux arm64, Simplicity SDK 2026.6.1, GNU Arm 14.2.1.20241119, watchdog extension 1.0.0. Use a fresh directory. On this Mac, the pull used the OrbStack socket, an empty Docker auth config and a PATH containing only a docker symlink, /usr/bin and /bin to avoid a credential-helper stall. This is the equivalent manifest recipe, including the one local SDK patch. Retain the three upstream patches, watchdog, 4096-byte NCP TX buffer and 64-child setting. Drop the SkyConnect product ID and PTI. Files stay local.

```sh
git clone https://github.com/NabuCasa/silabs-firmware-builder
cd silabs-firmware-builder
git checkout --detach dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7
image=ghcr.io/nabucasa/silabs-firmware-builder@sha256:aaeedf3cceb95dc15a9d3333093e76957ef20d06f94d3f7b23d5bd88d337a85d
python3 - <<'PY'
from pathlib import Path
base = Path('manifests/nabucasa/skyconnect/skyconnect_openthread_rcp.yaml').read_text()
for mode, rate, flow in [('none', 115200, 'None'), ('hw', 460800, 'CtsAndRts')]:
    s = base.split('  SL_IOSTREAM_USART_VCOM_PERIPHERAL:')[0]
    s = s.replace('SkyConnect', 'NSPanel Pro 120 '+mode).replace('460800', str(rate))
    s = s.replace('  fw_type:', '  max_app_end: 0x40000\n  fw_type:')
    s = s.replace('sdk_patches:', 'sdk_patches:\n  - ns120_no_nvm.patch')
    s = s.replace('c_defines:', f'''remove_components:
- id: rail_util_pti

slcp_defines:
  OPENTHREAD_CONFIG_DEFAULT_TRANSMIT_POWER: 0

configuration:
  BOOTLOADER_DISABLE_NVM3_FAULT_HANDLING: 1
  SL_IOSTREAM_USART_VCOM_RX_BUFFER_SIZE: 512
  SL_RAIL_UTIL_PA_POWER_DECI_DBM: 0
  SL_IOSTREAM_USART_VCOM_FLOW_CONTROL_TYPE: usartHwFlowControl{flow}
  SL_IOSTREAM_USART_VCOM_BAUDRATE: {rate}

c_defines:''')
    s += '  SL_IOSTREAM_USART_VCOM_PERIPHERAL: USART0\n  SL_IOSTREAM_USART_VCOM_PERIPHERAL_NO: 0\n'
    pins = [('TX','D',1), ('RX','D',0)]
    if mode == 'hw':
        pins += [('CTS','C',3), ('RTS','C',4)]
    for line, port, pin in pins:
        s += f'  SL_IOSTREAM_USART_VCOM_{line}_PORT: SL_GPIO_PORT_{port}\n'
        s += f'  SL_IOSTREAM_USART_VCOM_{line}_PIN: {pin}\n'
    Path(f'ns120_{mode}.yaml').write_text(s)
PY
sed 's/^$/ /' >src/openthread_rcp/sdk_patches/ns120_no_nvm.patch <<'PATCH'
diff --git a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
--- a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
+++ b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
@@ -91,7 +91,8 @@

 sl_status_t nvm3_initDefault(void)
 {
-  return nvm3_open(nvm3_defaultHandle, nvm3_defaultInit);
+  // NSPanel Pro 120 bench RCP: leave the coordinator's flash store closed.
+  return SL_STATUS_NOT_SUPPORTED;
 }

 sl_status_t nvm3_deinitDefault(void)
PATCH
for mode in none hw; do
  docker run --rm --platform linux/arm64 -v "$PWD:/repo" "$image" \
    --manifest "ns120_$mode.yaml" --build-dir "work_$mode" --no-clean-build-dir \
    --build-timestamp 20261215000000 --output gbl --output out --output-dir artifacts || exit 1
done
shasum -a 256 artifacts/*.gbl
```

### 4. Rehearse the stock software round trip on a panel (2026-12-15, verified, no flash writes)

**Verified on one 120, stock 4.5.3, Glassworks 0.4.0 installed via Kiln, radio pane Off.** With the maintainer's OK we ran bench step 3, item 2 only, so no strap and no SWD. Nothing was uploaded, and the radio's flash wasn't written.

Preconditions on the panel, as root: radio mode `off`, `sys.glassworks.radio.status` = `ok off`, `com.eWeLinkControlPanel` force-stopped, no process holding `/dev/ttyS5` (checked through `/proc/*/fd`). Transport: the frame's installed bridge at `/dev/glassworks_boot/glassworks_serial_bridge --device /dev/ttyS5 --baud 115200 --flow none --port 16638 --bind 127.0.0.1`, plus `adb forward --no-rebind tcp:16638 tcp:16638`. On the Mac: `bench.py` from step 3 with USF 1.3.0.

```text
$ python bench.py ezsp 115200
ApplicationType.EZSP '8.0.2.0 build 397' (8.0.2.0.397)
$ python bench.py ezsp 115200 enter
Gecko detected 115200
$ python bench.py menu
Gecko '2.5.2' run requested False
$ python bench.py run
Gecko '2.5.2' run requested True
$ python bench.py ezsp 115200
ApplicationType.EZSP '8.0.2.0 build 397' (8.0.2.0.397)
```

- **Repeatability:** we repeated the enter → run → EZSP cycle twice more with the same output, three round trips in all.
- **Line settings:** stock EZSP answered over `--flow none`, even though the 3.7.0 host used XON/XOFF.
- **Bootloader:** the standalone Gecko Bootloader is **2.5.2**, matching version word `0x2502`. It answers at 115200 8N1 with no flow control. This is the transport an RCP upload and a SONOFF rollback would both use.
- **Tokens and network:** with bellows we read manufacturing tokens `MFG_STRING`, `MFG_BOARD_NAME`, `MFG_MANUF_ID`, `MFG_PHY_CONFIG`, `MFG_CUSTOM_VERSION` and `MFG_ASH_CONFIG`. All were erased (`0xFF`), so they don't identify the part suffix, flash size or PA supply. `networkState` was `NO_NETWORK`.
- **Teardown:** we stopped the bridge and removed the forward. Afterwards the tty had no owner, the app was still stopped and the radio pane was still `ok off`.

**What this proves:** the stock-side entry into the bootloader and the exit back to the app both work over the panel's own UART path. **What it doesn't:**
- The PD02 strap.
- That an RCP would answer Spinel RESET 3. A silent RCP can't be reached this way.
- The chip variant.
- Whether Gecko 2.5.2's GPIO activation is enabled. The bootloader lives in the first 16 KiB, which the GBL doesn't contain.

The maintainer has no SWD probe and doesn't plan to get one, so step 2's read-back gate can't be met on this unit. Any write would rest on the RCP booting and answering on the first try. A silent result would take the radio down, though not Android.

### 5. Compare against the other bench's images (2026-12-15, verified offline)

**Verified offline.** The [120 report](https://robolegion.com/sonoff-nspanel-pro-120-zigbee-radio/) links a firmware pack: `nspanel-pro-120-zigbee-firmware.zip`, SHA-256 `9ea089c9a023564d75b738da522259d9fd7daabbb19aff6c540d4e39dcae2081`. It contains six GBLs and a `SHA256SUMS` file; every file passed `shasum -a 256 -c SHA256SUMS`. Its `sonoff-ncp-fw4.4.0.gbl` is byte-identical to SONOFF's `/oem` GBL (`0ee98695…`).

- **Their RCP:** `ot-rcp-2026.6.2.gbl`, SHA-256 `8552a835865d77116af474b5bf8b59350286d5e58d0456d1694d0be8aec08545`. Its metadata reads `{"fw_type":"openthread_rcp","baudrate":115200,"sdk_version":"2026.6.2","board":"nspanel-pro-120"}`. Their README gives 115200 8N1 RTS/CTS on the same four pads and RF path 1.
- **Crystal:** we searched the program records of their RCP, our two RCPs and SONOFF's NCP for the little-endian HFXO frequencies. All four carry 38.4 MHz in the same places (the SystemInit literal and RAIL's 38.4/40 MHz table). None carries 39 MHz.
- **Power:** the MG21 has no DC-DC converter, so a DC-DC mismatch can't happen.
- **Part:** the pack doesn't publish the build settings or the part suffix.

### 6. Flash both RCPs and return to SONOFF (2026-12-15, functional smoke test on one panel, no read-back)

**Verified on the same panel, with the maintainer's explicit approval and no SWD.** The preconditions from step 4 held, and the three GBL hashes were checked just before use. Every upload went through USF from the Gecko menu at 115200, no flow. The bridge was restarted with `--flow rtscts` only for their RCP.

| # | Action | Result |
|---|---|---|
| 1 | EZSP → `enter` → `menu` | Gecko 2.5.2 |
| 2 | Upload their `ot-rcp-2026.6.2.gbl`, `menu`, `run` | XMODEM complete in 18 s, menu returned |
| 3 | Bridge `rtscts`, `spinel 115200` | `SL-OPENTHREAD/3.1.2.0_GitHub-fb274efe6` |
| 4 | `spinel 115200 enter` | USF reported `FailedToEnterBootloaderError`, because it probes Gecko over the RTS/CTS bridge and Gecko doesn't use flow control. After restarting the bridge with `none`, `menu` returned Gecko 2.5.2. The RCP had rebooted into the bootloader. |
| 5 | Upload our `ns120_none_…gbl`, `menu`, `run` | menu returned |
| 6 | `spinel 115200` (flow none) | `SL-OPENTHREAD/3.1.1.1_GitHub-fb274efe6` |
| 7 | `spinel 115200 enter`, `menu` | `Gecko detected 115200`, Gecko 2.5.2 |
| 8 | Upload SONOFF's `ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl`, `menu`, `run` | menu returned |
| 9 | `ezsp 115200` | `8.0.2.0 build 397` |
| 10 | EZSP `enter` → `run`, bellows `networkState` | Gecko detected, back to EZSP, `NO_NETWORK` |

Teardown was the same as step 4: bridge stopped, forward removed, tty unowned, app stopped, pane `ok off`.

**What this proves on this unit:**
- Both RCPs boot and answer Spinel.
- Spinel RESET 3 reaches Gecko from both.
- Our no-flow build needs only TX/RX.
- SONOFF's NCP reinstalls from the same menu and still enters the bootloader afterwards.

**What it doesn't:**
- No SWD read-back. Integrity rests on Gecko's GBL checks and on each image answering afterwards.
- Thread itself: no OTBR, no dataset, no RX/TX traffic.
- 460800 RTS/CTS for our `hw` build.
- PD02.

A Zigbee coordinator's state isn't restored by this; there was none to restore here.

## Result

**Verified offline.** A fresh checkout using the recipe above produced identical manifests, SDK patch and GBLs (`cmp` passed for both builds). Both USF metadata reads report `openthread_rcp`, `SL-OPENTHREAD/3.1.1.1_GitHub-fb274efe6`. Both GBL3 files have valid end CRCs, a Thread application tag (type 2, version 1, zero product ID), two uncompressed program records, metadata and no other payload. Neither targets Gecko, SE or USERDATA. The initial SP is `0x20001008`, reset vector `0x5f07`. The first record covers `[0x4000,0x4134)`, the second starts at `0x4138`. End addresses are exclusive.

| Manifest | UART 8N1 | GBL bytes | End | SHA-256 of GBL |
|---|---|---:|---|---|
| `ns120_none.yaml` | 115200, no flow | 97,388 | `0x1bb5c` | `366863af322badb52d5735638491d940aa07b6859eaba57031cadbe561cf94fe` |
| `ns120_hw.yaml` | 460800, RTS/CTS | 97,452 | `0x1bb9c` | `b5caf79078d74e33f92f34fa6b82a9e916ee2dd5f62828975b553328c554ec13` |

**Verified offline.** With a mocked upload and synthetic 512 KiB flash, the comparison below accepted both round trips to stock and rejected changes to the bootloader, application, gap and high flash. No UART protocol or physical erase behavior was simulated.

**Verified offline.** Generated `config/sl_iostream_usart_vcom_config.h` matches the pins above (CTS/RTS omitted for none). `sl_rail_util_rf_path_config.h` selects antenna 1. `sl_clock_manager_oscillator_config.h` and `sl_clock_manager_init_hal_s2.c:166–205` select 38.4 MHz, DEVINFO/manufacturing CTUNE and 140 fallback. Initial PA and OpenThread defaults are 0 dBm, adjustable by the host. No LED or FEM component was added. GCC warned about potentially uninitialized DMA `count` and enhanced ACK `mChannel` in SDK code. Exercise sustained RX and ACK traffic before relying on these images.

**Verified offline.** With the container's `/opt/toolchains/gcc-arm-none-eabi/bin` on PATH, `arm-none-eabi-nm -C` on each `.out` shows the NVM reservation but no linked `nvm3_open`, `nvm3_writeData`, `MSC_WriteWord` or `MSC_ErasePage`. This cannot prove runtime preservation. USF's parser reserialized stock and both candidates byte-for-byte. Also converted just the two program ranges into local S3 records plus an S7 terminator and compared both ranges after `arm-none-eabi-objcopy -I srec -O binary`. Use only GBL over UART.

**Read, software return path present.** In the generated SDK, `ncp_base.cpp:1338–1345` handles Spinel RESET reason 3 when `OPENTHREAD_CONFIG_PLATFORM_BOOTLOADER_MODE_ENABLE` is set. `openthread-core-efr32-config.h:142` enables it via the Gecko interface. `misc.c:96` calls `bootloader_rebootAndInstall`. The weak empty stub alone would be useless. The linked code contains the real implementation (`btl_interface.c:257`). With `arm-none-eabi-objdump -dC`, look in `NcpHdlc::HandleFrame` at `0xaf44` (none) / `0xaf9c` (hw). It compares against 3 and checks loader capabilities. The normal branch stores the bootload reason/signature at `0x20000000` then calls `CORE_ResetSystem` at `0xaff0` / `0xb048`. There is also an EM4 retention branch. [USF's Spinel path](https://github.com/NabuCasa/universal-silabs-flasher/blob/aa6a13393306c9a640e4e56c82715fe326e91f17/universal_silabs_flasher/flasher.py#L407-L410) uses aiospinel's `enter_bootloader()`, which sends reason 3.

**Untested recommendation.** Start with **115200/no flow** so the first exchange depends only on TX/RX and keeps the default Gecko speed. Disable XON/XOFF. At 8N1 the ceiling is 11,520 bytes/s before framing, and the 512-byte receive buffer cannot guarantee lossless bursts. Prefer 460800 RTS/CTS for sustained traffic only after validating both lines, including backpressure. The [120 report](https://robolegion.com/sonoff-nspanel-pro-120-zigbee-radio/) observed host CTS, which supports only one direction. Neither a watchdog nor a responding Spinel command can rescue a permanently silent UART.

## How to reproduce on the bench (all steps untested)

**Maintainer and coordinator only.** Get explicit approval before touching hardware. Use a spare, unjoined 4.5.3 unit under stable isolated bench power, disconnected from mains. Stop if any precondition fails. Do not unlock the chip, mass erase it, change lock bits, overwrite Gecko or flash a combined image. Keep all backups and hashes of device data private and offline. Never paste device output into an issue.

### 1. Identify the unit and exclude other writers (untested, temporary host state)

Record the installed frame version, active mode and app state privately. Check the on-device stock hash against the rollback file. Once the port is free, independently verify the radio baseline from the [4.x probe](https://github.com/GlassworksHQ/glassworks/blob/c0d551a91ba98728dc2e9d0a595fb4a845e9bcf6/frames/sonoff-nspanel-pro-120/research/firmware-4x.md). If joined or in service, stop. An Android backup or a GBL alone cannot restore a coordinator. Put the pane in Off, disconnect ZHA and stop any test host. In an authorized root shell on the **panel** run the following.

```sh
getprop persist.glassworks.radio_mode
getprop sys.glassworks.radio.status
busybox sha256sum /oem/firmware/ncp-uart-hw_nspanelpro86-120_v8.0.2.0.gbl
am force-stop com.eWeLinkControlPanel
busybox fuser /dev/ttyS5
```

Expect Off and no UART owner. If `fuser` is unavailable, inspect `/proc/[0-9]*/fd` for links to the tty. Repeat after a delay and before each takeover. Stop on respawn. No Android reboot during the experiment. Undo by restoring the previously running app and pane mode **only with Zigbee back**.

### 2. Prove a recovery path first (untested, read-only flash)

[The SM-044 map](https://gist.github.com/koreapyj/55e7bfdb87f82d60a496ef245161add9) and [the 120 report](https://robolegion.com/sonoff-nspanel-pro-120-zigbee-radio/) suggest module pins 14 PD02 (boot strap), 15 RESETn, 18 PA01 SWCLK, 19 PA02 SWDIO. [Silicon Labs documents the SWD signals](https://docs.silabs.com/btmesh/10.3.0/efr32-dci-swd-programming/06-series-2-dci-swd-programming-examples). Confirm orientation, ground, continuity, voltage and absence of conflicting drivers on **this** board. Use a target-referenced probe. Do not feed power from it. The RK3326's Loader and console pads are unrelated.

**Read.** [Our GPIO notes](hardware.md#radio-probe-read-only-for-the-bench) show gpio100 held low as “zigbee en” and a string naming gpio58. The 120 report describes inverted reset and no working SoC boot strap. It also describes a silent combo image that required SWD. Neither GPIO is a proven bootloader control. Don't sweep GPIOs. A reset alone can keep starting the same bad app.

On the **Mac** use one known SWD target. Check part, flash size, debug access and boot policy privately (`commander device info`, `commander security status`, filter identifiers). Require EFR32MG21A020F512IM32 with 8 KiB erase pages, an unlocked debug path and no signature or downgrade policy that could block either image. Verify the complete application against stock and save [two reads](https://docs.silabs.com/simplicity-commander/latest/simplicity-commander-commands/memory-read-commands) in a new, private directory on encrypted storage. Copy the extracted `stock.bin` here first. Here and below stop on any error or mismatch. Run Python without optimization.

```sh
umask 077
for region in mainflash userdata; do
  commander readmem --region "@$region" --outfile "$region.a.bin" &&
  commander readmem --region "@$region" --outfile "$region.b.bin" &&
  cmp "$region.a.bin" "$region.b.bin" &&
  shasum -a 256 "$region.a.bin" > "$region.sha256" || exit 1
done
python3 -c 'from pathlib import Path as P; assert P("mainflash.a.bin").read_bytes()[0x4000:0x3f144] == P("stock.bin").read_bytes()'
```

Inspect the saved bootloader's actual GPIO and UART configuration offline. After setting up the transport in step 3, test the confirmed strap on stock **without asking the NCP**. Hold PD02 low through an isolated radio RESETn pulse, then release the strap. Require a repeatable Gecko menu at 115200 8N1, no flow, and option 2 back to EZSP. If the strap or read-back fails, stop before writing. Leave SWD available.

### 3. Set up a private transport and rehearse both entries (untested, RAM only on radio)

Use the frame's [serial bridge](../tools/serial-bridge/glassworks_serial_bridge.c) from a verified local build. Run it manually in the foreground on the panel with the absolute path in `BRIDGE`. The production Zigbee mode's XON/XOFF setting can consume XMODEM bytes. Don't expose the bootloader to the LAN.

```sh
"$BRIDGE" --bind 127.0.0.1 --port 16638 --device /dev/ttyS5 --baud 115200 --flow none
```

On the Mac use `adb forward --no-rebind tcp:16638 tcp:16638` on a single authorized USB connection. Require the bridge to report 115200, flow none. Local TCP does **not** change the physical baud or flow control. Keep all other clients out. Stop and remove the forward if the unit is no longer isolated. Save this as `bench.py` outside the repo in a Python 3.13 environment with `universal-silabs-flasher==1.3.0` and `aiospinel==1.3.0`. It splits USF's usual flash-and-run into individually requested steps.

```python
import asyncio, hashlib, sys
from pathlib import Path
from pygbl import parse_firmware_image
from universal_silabs_flasher.flasher import Flasher
from universal_silabs_flasher.const import ApplicationType as App

async def main(action, *args):
    f = Flasher(device='socket://127.0.0.1:16638')
    if action in ('ezsp', 'spinel'):
        f = Flasher(device='socket://127.0.0.1:16638',
                    probe_methods=[(App(action), int(args[0]))])
        await f.probe_app_type()
        print(f.app_type, f.app_version)
        if args[1:] == ('enter',):
            await f.enter_bootloader()
            print('Gecko detected', f.bootloader_baudrate)
    elif action in ('menu', 'run'):
        r = await f.probe_gecko_bootloader(baudrate=115200, run_firmware=action == 'run')
        print('Gecko', r.version, 'run requested', r.continue_probing)
    elif action == 'upload':
        data = Path(args[0]).read_bytes()
        if hashlib.sha256(data).hexdigest() != args[1]:
            raise ValueError('wrong image')
        await f.probe_gecko_bootloader(baudrate=115200, run_firmware=False)
        await f.flash_firmware(parse_firmware_image(data), run_firmware=False)
        print('Upload complete. Read back before run.')
    else:
        raise ValueError(action)

if __name__ == '__main__':
    asyncio.run(main(*sys.argv[1:]))
```

1. During the strap test use `python bench.py menu`, then `python bench.py run`, then `python bench.py ezsp 115200`. Expect a Gecko version, then EZSP 8.0.2. A run request alone doesn't prove startup.
2. On stock use `python bench.py ezsp 115200 enter`. [USF](https://github.com/NabuCasa/universal-silabs-flasher/blob/aa6a13393306c9a640e4e56c82715fe326e91f17/universal_silabs_flasher/flasher.py#L387-L470) sends `launchStandaloneBootloader(mode=1)` and probes Gecko. Require `python bench.py menu` to succeed. Rehearse run and EZSP again. [115200/no flow is a configurable default](https://docs.silabs.com/mcu-bootloader/3.1.1/using-gecko-bootloader-with-connect/02-using-the-gecko-standalone-bootloaders), so a timeout is a stop, never permission to upload.
3. Re-enter from EZSP only after both dry runs pass. If cancelling without a write, use option 2 (`python bench.py run`) and check EZSP.

### 4. Upload, verify, then run (untested, radio application flash)

With explicit approval, set `IMAGE` to the no-flow GBL and `EXPECTED` to its independently recorded SHA-256 in the result table. Use the same steps for rollback with the stock file and stock hash. Check the pending hash against the result table or the stock digest before invoking the uploader. Never use a wildcard to select firmware.

```sh
set -eu
run=$(date +%Y%m%d%H%M%S)   # fresh names for every pass: a failed read never leaves an older file to compare
python bench.py menu
python bench.py upload "$IMAGE" "$EXPECTED"
python bench.py menu
commander readmem --region @mainflash --outfile "after.$run.bin"
commander readmem --region @userdata --outfile "user-after.$run.bin"
test -s "after.$run.bin" && test -s "user-after.$run.bin"
cmp userdata.a.bin "user-after.$run.bin"
```

Require XMODEM completion (`Serial upload complete` parsed by USF), the menu again and independent byte comparison. For these exact hashed GBLs, compare every program record and every untouched byte. Confirm 8 KiB erase pages and the main flash size first (SONOFF's NVM3 at 0xb6000 points to the 768 KiB part). Stop on any failure; the `set -eu` and per-pass names above make a failed read stop the run instead of comparing a stale file. Save as `readback.py`.

```python
from pathlib import Path
import struct, sys
if not __debug__:
    raise RuntimeError('Assertions required')
before, after, image = (Path(x).read_bytes() for x in sys.argv[1:])
assert len(before) == len(after) == 0x80000
assert before[:0x4000] == after[:0x4000]
i = 0
expected = bytearray(before)
pages = set()
while i+8 <= len(image):
    tag, size = struct.unpack_from('<II', image, i)
    p = image[i+8:i+8+size]
    i += size+8
    if tag == 0xfd0303fd:
        start, = struct.unpack_from('<I', p)
        end = start+size-4
        assert 0x4000 <= start < end <= 0x40000
        for page in range(start//8192, (end-1)//8192+1):
            if page not in pages:
                expected[page*8192:(page+1)*8192] = b'\xff'*8192
                pages.add(page)
        expected[start:end] = p[4:]
    elif tag == 0xfc0404fc:
        break
    else:
        assert tag in (0x03a617eb, 0xf40a0af4, 0xf60808f6)
assert pages and expected == after
```

Run `python readback.py mainflash.a.bin after.bin "$IMAGE"` without Python optimization. Expect silence and exit 0. The comparison assumes Gecko erases each touched page once. A different erase pattern merits investigation before running. Keep the last read for the next comparison.

Only after a match, use `python bench.py run` and `python bench.py spinel 115200`. Expect the RCP version above. Stop the bridge before OTBR. Test only `--radio-version` on the first pass. Recheck the full flash and USERDATA after running. Restore stock **before** network or load testing.

### 5. Return to SONOFF (untested, radio application flash)

- Stop OTBR, confirm exclusive access, restart the private bridge. For a responsive 115200 RCP, `python bench.py spinel 115200 enter` should reach Gecko over the same UART. Confirm with `python bench.py menu`. No physical reset should be needed on this path.
- For the later 460800 RTS/CTS test, start the bridge with `--baud 460800 --flow rtscts` for `python bench.py spinel 460800` and `python bench.py spinel 460800 enter`. The latter's automatic menu check will likely time out because the bridge stays at 460800. Stop the bridge, restart at 115200/none, then require `python bench.py menu`. Never send XMODEM at the application rate by assumption.
- If silent, check bridge ownership and settings once. Try the menu at 115200/none in case Gecko is already waiting after an interrupted transfer. Otherwise use the proven PD02/reset path. If that fails, keep the board isolated for SWD recovery. With the original bootloader still intact and the exact preflight stock application matched, a last resort under separate approval is [Commander](https://docs.silabs.com/simplicity-commander/1.23.0/simplicity-commander-commands/device-flashing-commands) `commander flash stock.bin --address 0x4000 --halt` using the raw stock application after rechecking its SHA-256 against step 1, **never the GBL container**. Require read-back before `commander device reset`. If debug access or the bootloader changed, stop.
- At the confirmed Gecko menu repeat step 4 with SONOFF's GBL, substituting the most recent pre-restore SWD read for the first input to `readback.py`. Compare the result with the original backup too (`cmp mainflash.a.bin restored.bin`, likewise USERDATA). Stop on unexplained changes, particularly outside the application. Do not replay stale network counters or erase tokens. Run option 2, verify EZSP v14 / 8.0.2 build 397 and the original bootloader version. Stop the bridge, `adb forward --remove tcp:16638`, disconnect the probe safely, restore the original app and radio mode, and check the original UART owner and service after restart.

## Host integration (read on S1, untested on the 120)

The [S1 radio notes](../../aqara-s1-plus/docs/radio.md), [builder](../../aqara-s1-plus/tools/radio/build-otbr.sh#L360-L440) and [frame agent](../../aqara-s1-plus/tools/radio/glassworks_agent.sh#L350-L390) provide the starting point. The [120 agent](../tools/root/glassworks_radio.sh) currently has only Off and Zigbee TCP. This note adds no mode.

- **Read.** S1 pins ot-br-posix v2026.11.0 and builds static armhf binaries. HDLC is already enabled, along with vendor CPC and multi-PAN. Its `PROFILE=br` enables REST, SRP, border agent, routing and OpenThread mDNS.
- **Untested.** Rebuild `otbr-agent` and `ot-ctl` for aarch64 Linux with 120 model strings, private runtime/settings paths, Android's TUN path and `OT_POSIX_RCP_HDLC_BUS=ON`. Remove CPC interface, vendor dependencies and S1 config, disable multi-PAN. Omit IID parameters. Keep compatibility checks enabled. In the existing root agent, enforce exclusive ownership against the 4.x app, TCP bridge and other local apps (the 4.x tty was world-writable). Pair the actual firmware with its host mode across reboots. Off cannot just start SONOFF on a Spinel radio.
- **Untested.** First command below reads RCP version only after stopping the bridge. Later, in a separate approved test using a private, empty data directory, try loopback REST. Run status checks in another shell. Never log `dataset`, `/node` or addresses.

```sh
url='spinel+hdlc+uart:///dev/ttyS5?uart-baudrate=115200'
# For hw only use 'spinel+hdlc+uart:///dev/ttyS5?uart-baudrate=460800&uart-flow-control'
otbr-agent -s --radio-version "$url"
otbr-agent -s -I wpan0 -B wlan0 --auto-attach=0 --data-path "$PRIVATE_DIR" \
  --rest-listen-address 127.0.0.1 --rest-listen-port 8081 "$url"
ot-ctl state
curl -fsS http://127.0.0.1:8081/node/state
```

**Untested.** Expect the matching version, then a detached or disabled state before joining. Check Android 8.1 kernel TUN, IPv6 and firewall support, forwarding, RA acceptance on Wi-Fi, and netd's actual interface tables before adapting S1's two forwarding rules. Recompute both on reconnect. Test both directions and restore original forwarding, RA, rules and tty permissions on exit. Keep secrets in root-only storage. Stop the agent and remove only test data on rollback.

**Read / untested here.** For Home Assistant, keep the panel and HA on the same IPv6-capable LAN with multicast. OpenThread publishes `_meshcop._udp` and advertises SRP services over mDNS. Discovery does not grant REST access. Before listening beyond loopback, apply the S1 deny-by-default firewall for TCP 8081, including IPv6, and allow only HA. Test rejection from a second host. Use HA's [built-in OpenThread Border Router integration](https://www.home-assistant.io/integrations/otbr/) with the panel's REST URL (example `http://192.0.2.20:8081`) and built-in Thread integration. No HA add-on, custom integration or second OTBR. Keep mode/status on ESPHome and reuse the pane's read-only preferred-network flow.

## Open questions (untested)

1. Does the chip match the assumed suffix, page size and 3.3 V PA configuration? Does this loader honor PD02 and accept both application types? Verify independently before the first write.
2. Do CTS and RTS actually throttle both ends? Check transitions at both ends and compare frame loss, timeouts and resets under load before settling on 460800. Validate RF output and sensitivity separately.
3. Can the 120 handle signed frame updates, Wi-Fi reconnects and reboots with the right UART owner and intact Zigbee state after rollback? Real-panel verification is required before merging radio changes.
