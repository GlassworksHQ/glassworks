# Remote Bench Relay (`tools/remote-bench`)

Owner-gated, Glassworks-branded browser bench for collaborative remote hardware bring-up across all
Glassworks transports:

| Transport (`--transport`) | Browser API | Underlying package | Supported bench commands |
|---|---|---|---|
| `serial` *(default)* | WebSerial | Native WebSerial | Any paced UART line (U-Boot, Linux console, ESP32 bridge) |
| `adb` | WebUSB | `@glassworks/adb` | Any Android shell command, `push-blob`, `pull-blob`, `reboot:bootloader` |
| `fastboot` | WebUSB | `@glassworks/fastboot` | `getvar <name>`, `oem run <cmd>`, `stage-blob`, `read-blob`, `flash-blob`, `reboot` |
| `fel` | WebUSB | `@glassworks/fel` | `version`, `read <hexAddr> <len <= 65536>` |
| `rockusb` | WebUSB | `@glassworks/rockusb` | `info`, `gpt`, `read <startLba> <sectors <= 128>`, `read-blob <lba> <sectors>`, `reset [subcode]` |

The hardware owner opens a single HTTPS link in desktop Chrome or Edge — **zero local installs**,
**zero blind shell access**, and **browser-side privacy redaction** before output crosses the wire.

## Safety model

1. **Two isolated ports:**
   - **Public owner UI (`127.0.0.1:8788`, safe to tunnel):** serves only the built `build/client.html`
     (with SHA-256 `script-src` CSP) and token-scoped owner endpoints (`/session/<token>/*`). Cannot
     submit command proposals.
   - **Private control API (`127.0.0.1:8789`, never tunneled):** used by the local engineer/agent to
     propose commands and wait for the owner's decision.
2. **Approve-before-send gate:** Nothing ever transmits automatically. Every proposal requires a title,
   a plain-English explanation, a transport, and an impact tag (`read-only`, `ram-only`, or `write`).
3. **Write-escalation guardrail:** Commands matching storage-write or state-mutation patterns (`saveenv`,
   `mmc write`, `dd of=`, `fastboot flash`, `pm disable`, `settings put`, `dpm set`, etc.) are rejected
   unless explicitly tagged `write`, which displays a red **WRITES STORAGE** card and requires the owner
   to check a backup-acknowledgment box before approving.
4. **Edge privacy redaction (on by default):** Strips serials, MAC addresses, GUIDs/PARTUUIDs, and
   `vbmeta.digest` locally in the owner's browser before sending command output back over the tunnel.

## Build & run

```sh
# 1. Build the standalone Glassworks-branded client bundle
node tools/remote-bench/build.mjs

# 2. Start the relay (public owner UI on 8788, private control API on 8789)
node tools/remote-bench/server.mjs

# 3. Tunnel ONLY the public owner port (8788) over HTTPS
cloudflared tunnel --url http://127.0.0.1:8788
# or: ssh -R 80:127.0.0.1:8788 nokey@localhost.run
```

Share `<tunnel-url>/?token=<printed-token>` with the hardware owner.

## Propose commands from the engineer's machine

```sh
# UART Serial example
node tools/remote-bench/propose.mjs \
  --transport serial \
  --title "Inspect U-Boot lock and HAB state" \
  --impact read-only \
  --explain "Queries U-Boot lock_status and hab_status without modifying RAM or storage." \
  --cmd "lock_status" \
  --cmd "hab_status"

# ADB over WebUSB example
node tools/remote-bench/propose.mjs \
  --transport adb \
  --title "Check Android device policy" \
  --impact read-only \
  --explain "Lists active Device Owner / Profile Owner apps so we know which vendor daemon enforces kiosk mode." \
  --cmd "dumpsys device_policy"

# RockUSB example
node tools/remote-bench/propose.mjs \
  --transport rockusb \
  --title "Read Rockchip chip info and GPT" \
  --impact read-only \
  --explain "Queries RockUSB Loader chip ID, flash geometry, and partition table read-only." \
  --cmd "info" \
  --cmd "gpt"
```

## Run a Kiln `Recipe` remotely (`run-recipe.mjs`)

Remote Bench can drive any `frames/<id>/installer` Kiln `Recipe` directly over the owner-approved relay,
with `--until` safety gates (`check`, `backup`, `patch`, `full`):

```sh
# Dry-run through chip check, layout check, verified double-read backup, and @glassworks/bootpatch
# with ZERO flash writes:
node tools/remote-bench/run-recipe.mjs \
  --recipe frames/lululemon-mirror-1.1/installer/src/recipe.ts \
  --export mirror11 \
  --transport uboot-adb \
  --until patch \
  --assets-dir /tmp/mirror11-assets \
  --out /tmp/mirror11-dryrun
```

## Tests

```sh
node tools/remote-bench/build.mjs && node --test tools/remote-bench/remote-bench.test.mjs
```
