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
verification, setup and undo all stay in Kiln. Choose a progress-only link for observation
or a support link to offer diagnostic requests alongside the same wizard.

From the repository root, build and run the relay in one terminal.

```sh
node tools/remote-bench/build.mjs
node tools/remote-bench/server.mjs
```

For a local simulation, run Kiln in another terminal.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run dev -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

1. Open [the local observer](http://127.0.0.1:8789/admin). In **Kiln address or frame URL** enter
   `http://127.0.0.1:5174/aqara-s1-plus?demo=run` and click **Copy progress-only link**.
2. Open that private link in desktop Chrome or Edge. Choose **Share progress** and go through
   the normal install with Kiln’s simulated panel. Without consent, Kiln sends nothing.
3. Follow the step, percentage, device prompts and technical milestones in the observer.
   **Export JSON** saves the timestamped history. **Stop sharing** leaves the wizard running.
   Sharing survives a reload in the same tab when browser session storage is available.
   Stop sharing or decline a new invite to clear consent.

For a remote test, [stage Kiln's assets](../../kiln/apps/kiln/README.md) for the frame, then build
a dedicated production server. Keep the relay on the same machine. Expose only Kiln over HTTPS
for this flow. Never expose a Next development server. Use the public Kiln address in the observer
and leave off `?demo=run` for hardware. Keep the same HTTPS origin for repeat visits so Kiln
can find the owner's browser backups and ADB key.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run build -w @glassworks/kiln-app
NEXT_PUBLIC_KILN_BENCH=1 npm run start -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

The build flag enables same-origin rewrites for progress (`/__bench` to `POST /kiln`) and
interactive support (`/__bench/support` to `POST /kiln/support`). Set `PUBLIC_PORT` consistently at build and run time if changing 8788. Ordinary
Kiln builds omit this integration. The Kiln invite uses a separate credential in a URL fragment.
The browser removes the fragment and stores the write-only credential in tab session storage
only after approval. This credential grants no access to commands. Kiln sends
step names, selected diagnostic messages, progress and generic USB attach/detach events. It filters
the technical log against known complete messages before sending. Raw exceptions, network
settings, backup contents, credentials, identifiers and file hashes stay out of that feed.

## Request a check from Kiln

1. In the local observer, set the Kiln URL and click **Copy Kiln support link**. To test
   without hardware use `http://127.0.0.1:5174/aqara-s1-plus?demo=app`. That demo has a
   simulated ADB connection. The full `?demo=run` flow gets one during setup.
2. The owner selects **Share and review requests**, **Progress only** or **No thanks**.
   Only the first choice connects the request queue and live terminal. The support credential
   is separate from both the progress and standalone owner credentials.
3. Use **Request from owner** with **Kiln support** selected on the local observer to send a title, explanation and one
   diagnostic per line, or choose **Physical step** to request a reply. The owner opens
   **Review request** when convenient and can approve, decline or come back later.
   Kiln holds device checks while it is busy. Results appear in the live terminal and activity.
4. **Stop sharing** disconnects support. An accepted invitation survives a reload in the
   same tab. The separate, optional **Share UART** picker only listens at 115200 baud.
   Select a dedicated serial adapter. UART capture requires another click after reloading.

An agent can use the same queue on the local control port.

```sh
node tools/remote-bench/propose.mjs --wait-for kiln-requests
node tools/remote-bench/propose.mjs --kiln --title "Check Android startup" \
  --explain "Check whether Android has finished starting." \
  --cmd "getprop sys.boot_completed"
node tools/remote-bench/propose.mjs --kiln --action --title "Check the display" \
  --explain "What appears on the panel now?"
node tools/remote-bench/propose.mjs --terminal --follow
```

`--kiln` selects the Kiln queue and defaults to read-only ADB. Use `--transport fastboot`
for a variable such as `getvar product`. The browser and relay both check the diagnostic
list in [policy.mjs](policy.mjs). Each batch needs a click and can include up to 16 checks.
Typical checks include `uptime`, `getenforce`, `getprop init.svc.zygote` and
`logcat -d -t 100`. Each command returns up to the last 8,192 characters of filtered output.
Review system logs for private information before sharing further. Kiln uses the current
wizard ADB connection when available. Otherwise it asks the owner to select a temporary
device and releases that connection afterward. Demos never select real USB hardware.

The local API accepts `target: "kiln"` on `POST /propose`. One operation runs at a time
across both destinations. A request goes only to the selected destination. Progress-only
links cannot fetch requests. Use the standalone bench for arbitrary shell commands, serial
input, writes and low-level reads. Kiln also supports FEL `version` and RockUSB `info` and `gpt`.
Start the relay without `--transports` to include all five transports. The observer shows
which are outside the session. Serial in Kiln is listen-only.

## Screenshots and artifacts

In **Request from owner**, choose **Standalone Bench** or **Kiln support**, then choose
**Panel screenshot**, **Pull Android file** (an absolute path readable by ADB), or
**Artifact file** (the owner picks a file). Give a title and reason. The owner previews the
panel over ADB or reviews the file and size, then chooses whether to share. ADB pulls use
the sync protocol. The path never runs as a command. Screenshots and files are unredacted.
Check for private data before sharing. Interactive support lists the names and sizes of
partitions saved by this install. **Request** asks the owner for a copy of one image.
Progress-only invitations cannot list saved files, request them or download them.

**Artifacts** shows pending and running dumps, upload progress and downloads. Standalone
Fastboot `read-blob boot`, RockUSB `read-blob 0 34` and ADB `pull-blob` results appear here
too. A recipe can remove its temporary copies after use. Download before cleanup or request
a separate copy. Only the local control port serves new shared files. The relay verifies
SHA-256 before publishing them. Each transfer is limited to 256 MiB and buffered in memory.
The optional state directory retains completed files. Treat it as private.

```sh
node tools/remote-bench/propose.mjs --kiln --screenshot --title "Check display" --explain "Review the current panel screen."
node tools/remote-bench/propose.mjs --kiln --pull /data/local/tmp/example.apk --title "Inspect APK" --explain "Check the installed build."
node tools/remote-bench/propose.mjs --artifact --title "Review dump" --explain "Choose the saved image to inspect."
```

## Guided hardware checks

Use **Copy bench link** instead when you need to request individual operations. For remote use,
tunnel only the owner port (8788) over HTTPS, then enter that public address in the observer.
**Keep the control API and /admin on 127.0.0.1 (8789).** Treat both invites as private.
The optional `--transports` list controls both the connections shown and the proposals accepted.

The owner sees one step at a time. When a device changes mode, the next step names the needed
connection. Selecting a device and approving a command are separate actions. Detection covers
devices the browser is permitted to see. Optional reconnection recognizes an existing handle
or a single USB match with the same vendor, product, nonempty serial and transport. Matching
happens only inside that tab. A different or ambiguous device needs another pick. Reconnecting
pauses automatic reads. Use **Release all** to free any devices Kiln needs.

* Automatic reads start off. For ten minutes the owner can allow selected ADB properties,
  Fastboot product/version/slot/partition-size queries, FEL version and RockUSB info/GPT.
  Both sides check every command. The owner can pause immediately. Shell expressions, serial
  commands, file transfers, physical steps and state changes always require review.
* A storage write requires a matching backup and a separate owner click. The relay checks
  the SHA-256 of the stored bytes when queuing the write and again before sending. Pattern
  checks catch common mislabeled writes but cannot interpret arbitrary shell programs.
  Review the commands and confirm the same physical device is still connected.
  A batch stops at a transport failure or nonzero ADB exit. UART can only detect a missing prompt,
  not whether a command returning to that prompt succeeded.
* The observer receives filtered command output. Review exports before sharing. Never enter
  secrets in commands or replies. Redaction cannot identify all private text. The owner can add
  extra terms under **Session settings**. Raw local console logs, private image files and
  owner-selected photos require particular care. Photo metadata is dropped but pixels remain.
* By default the relay is in memory. To survive restarts set `BENCH_STATE_DIR` to a private
  directory outside the repo and supply the same high-entropy `BENCH_TOKEN` from your secret
  manager. This stores pending steps, results, logs and blobs unencrypted. Remove the directory
  when finished. An interruption pauses the queue. Only the original tab can return a late
  result. If it cannot return, first check the physical device and make sure work has stopped.
  Then send `POST /proposals/<id>/resolve` with `{"deviceChecked":true}` on the control port.
  The outcome stays unknown and the step is never replayed. Restarting the relay drops read grants.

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
Keep these protocol results private. A CLI wait timeout doesn't cancel the owner's step. Check its status before proposing more work.

## Capture a reboot across steps

On the owner page choose **Share live terminal**. **Include recent output** starts with up to
1,048,576 characters from this page's local console. Uncheck it to start with new lines only.
This works before, during and after a command, including when a capture times out. The serial
port must remain connected for the browser to receive output. Leave it connected alongside
Kiln when they use different interfaces. The progress-only Kiln link never shares UART. Use one terminal source at a time.

The private observer shows the feed and can save it. Run these commands on the engineer's machine.

```sh
node tools/remote-bench/propose.mjs --wait-for terminal
node tools/remote-bench/propose.mjs --terminal --follow
# Get just the recent buffer, including after the owner has stopped sharing
node tools/remote-bench/propose.mjs --terminal
```

The browser sends complete redacted lines, including echoed commands. Partial lines wait for
a newline. Oversized lines are omitted. **Stop sharing terminal**, **Release all** or closing
the page ends sharing. The last 1,048,576 characters remain in relay memory for late viewers
until the next stream or restart. The independent terminal feed is excluded from the session
file and JSON history. Approved command results still follow normal logging rules.
The same tail is available at private `GET /terminal` or `GET /terminal?follow=1`.

## Authorize a storage write

Use `--backup <read-proposal-id>` for each prior backup step that covers a target. One batch
can cover several targets. The CLI selects matching blob IDs and SHA-256 values from the
structured results and sends them as `backups`. A new image uploaded by the engineer cannot
serve as backup evidence. The original read must have completed in the same owner tab and its
blob must still be present. A Fastboot `read-blob` covers a named partition, an ADB `pull-blob`
covers the same path or by-name partition, and a RockUSB range covers corresponding sectors.
Commands with unidentified targets are refused. The owner card displays the checked target
and size. Keep a separate private copy for recovery before writing.

Full recipe runs retain temporary read blobs through approval, save and rehash local copies
before writing, and release the relay copies afterward. Use a fresh `--out` directory. If
omitted, the runner prints a private temporary directory to preserve for recovery. A failed
read batch discards even partial uploads. ADB pulls default to 120 seconds, other commands
to 20 seconds. Use `--timeout-ms` to override.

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
node tools/remote-bench/build.mjs && node --test tools/remote-bench/*.test.mjs
```
