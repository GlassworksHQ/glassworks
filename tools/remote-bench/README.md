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

## Follow a normal Kiln install

The owner uses **Kiln itself**. The picker, recovery instructions, device dialogs, backups,
verification, setup and undo all stay in Kiln. The observer is read-only. There are no bench
command cards in this flow.

From the repository root, build and run the relay in one terminal.

```sh
node tools/remote-bench/build.mjs
node tools/remote-bench/server.mjs --transports serial,fastboot,adb
```

For a local simulation, run Kiln in another terminal.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run dev -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

1. Open [the local observer](http://127.0.0.1:8789/admin). In **Kiln address or frame URL** enter
   `http://127.0.0.1:5174/aqara-s1-plus?demo=run` and click **Copy Kiln link**.
2. Open that private link in desktop Chrome or Edge. Choose **Share progress** and go through
   the normal install with Kiln’s simulated panel. Without consent, Kiln sends nothing.
3. Follow the step, percentage, device prompts and technical milestones in the observer.
   **Export JSON** saves the timestamped history. **Stop sharing** leaves the wizard running.
   Reopen the invitation to share again after a reload.

For a remote test, [stage Kiln's assets](../../kiln/apps/kiln/README.md) for the frame, then build
a dedicated production server. Keep the relay on the same machine. Expose only Kiln over HTTPS
for this flow. Never expose a Next development server. Use the public Kiln address in the observer
and leave off `?demo=run` for hardware. Keep the same HTTPS origin for repeat visits so Kiln
can find the owner's browser backups and ADB key.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run build -w @glassworks/kiln-app
NEXT_PUBLIC_KILN_BENCH=1 npm run start -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

The build flag enables one same-origin rewrite from `/__bench` to the local relay's write-only
`POST /kiln`. Set `PUBLIC_PORT` consistently at build and run time if changing 8788. Ordinary
Kiln builds omit this integration. The Kiln invite uses a separate credential in a URL fragment.
The browser removes it, keeps it in memory and never receives bench command access. Kiln sends
step names, selected diagnostic messages, progress and generic USB attach/detach events. It filters
the technical log against known complete messages before sending. Raw exceptions, network
settings, backup contents, credentials, identifiers and file hashes stay out of that feed.

## Guided hardware checks

Use **Copy bench link** instead when you need to request individual operations. For remote use,
tunnel only the owner port (8788) over HTTPS, then enter that public address in the observer.
**Keep the control API and /admin on 127.0.0.1 (8789).** Treat both invites as private.
The optional `--transports` list controls both the connections shown and the proposals accepted.

The owner sees one step at a time. When a device changes mode, the next step names the needed
connection. Selecting a device and approving a command are separate actions. Detection covers
devices the browser is permitted to see. Optional reconnection only attempts the same selected
device object in this tab. A new USB identity needs a new pick. **Release all** before switching
from the command bench to Kiln.

* Automatic reads start off. For ten minutes the owner can allow selected ADB properties,
  Fastboot product/version/slot/partition-size queries, FEL version and RockUSB info/GPT.
  Both sides check every command. The owner can pause immediately. Shell expressions, serial
  commands, file transfers, physical steps and state changes always require review.
* Storage writes require an explicit backup confirmation. Pattern checks catch common
  mislabeled writes but cannot interpret arbitrary shell programs. Review the actual commands.
  A batch stops at a transport failure or nonzero ADB exit. UART can only detect a missing prompt,
  not whether a command returning to that prompt succeeded.
* The observer receives filtered command output. Review exports before sharing. Never enter
  secrets in commands or replies. Redaction cannot identify all private text. The owner can add
  extra terms under **Session settings**. Raw local console logs, private image files and
  owner-selected photos require particular care. Photo metadata is dropped but pixels remain.
* By default the relay is in memory. To survive restarts set `BENCH_STATE_DIR` to a private
  directory outside the repo and supply the same high-entropy `BENCH_TOKEN` from your secret
  manager. This stores pending steps, results, logs and blobs unencrypted. Remove the directory
  when finished. Interrupted commands are marked failed, never replayed. Verify the actual device
  state before retrying. Automatic approvals and physical connections do not survive a restart.

```sh
node tools/remote-bench/propose.mjs --wait-for browser
node tools/remote-bench/propose.mjs --wait-for adb --wait-ms 120000
node tools/remote-bench/propose.mjs --action --title "Check the display" \
  --explain "Tell me what appears on the screen after the restart."
```

`--wait-for kiln` waits for a consenting Kiln tab. `--status` returns current presence, device
states and the queue. Private `GET /events` streams observer snapshots and `GET /log` returns
the activity history. Repeat `--cmd` to group commands under one approval. Add `--json` for
structured results, including exit status when available and verified blob metadata.
Keep these protocol results private. A wait timeout doesn't cancel the owner's step.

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

For engineering checks, the separate CLI runs compatible recipes through owner-reviewed
commands. Use `--batch-reads` with the Fastboot link for one backup card including both boot reads.
The runner compares them and verifies each blob before patching. The default stop is `patch`.
For the normal end-user experience, use the Kiln invite above. The example below requires a
checkout containing the Mirror 1.1 recipe and its bench link.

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
