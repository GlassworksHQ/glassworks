# Gather Live

Gather connects a maintainer and a panel owner for standalone support or a simulated Kiln install. The dashboard groups sessions by frame. Every frame supports chat, and an owner can share the progress of a real install from [Kiln](https://kiln.glassworks.dev). The **Aqara S1 Plus simulator** also supports diagnostic requests in local development. The two people can chat, follow progress, request a screen description and review a single read of Android’s startup flag. Owners can also share a requested file. AI is optional. Local development uses a shared demo identity.

The [design previews](design/README.md) illustrate the broader proposal in [#2343](https://github.com/GlassworksHQ/glassworks/issues/2343). See the [Remote Bench feature inventory](REMOTE-BENCH.md) before moving any existing workflow.

## Run locally

Use Node 22.15+ and npm. From the repository root, install the workspaces and the isolated Worker tools. No Cloudflare token or account is required.

```sh
npm ci
npm ci --prefix gather/worker
npm run dev --prefix gather/worker
```

In another terminal at the repository root, run Kiln with its existing development support flag.

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run dev -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

1. Open [Gather](http://127.0.0.1:8792) and select **Aqara S1 Plus → New session**. Use **Open owner tab** to play the owner on this computer. Only use fictional messages and test data.
2. Join in the owner tab. Send a message from either tab. Open the Kiln demo from the owner tab.
3. In Kiln, choose **Share and review requests**. The maintainer can now ask about the screen or request the startup check when the simulated shell is idle. Kiln requires a separate click to run it. The result appears as device output in both chat tabs.
4. Choose **Stop sharing** in Kiln. Chat stays connected. Open the new Kiln link and choose **Share progress** to see what production Kiln shares. **End session** in either chat ends the room.

Keep the original [Remote Bench](../tools/remote-bench/README.md) on its own ports. The Gather Worker only accepts the configured loopback development origins and requires the local flag passed by its dev script. Never tunnel these servers. The local flag is not authentication. Anyone who can access the development machine can create a room. Keep all links private.

## Share a Kiln install

An owner in a room whose frame Kiln installs gets an **Open Kiln** link. It is the frame's `kiln` route in `frame.json`, or its base's for a tested device. A frame without one, or a custom device, has no link.

Kiln asks every time, then shares progress only. Nothing is loaded, stored or sent before **Share progress**. The room can't ask Kiln for anything. The install never waits for Gather.

- **The link** carries a single-use key in the fragment (`#gather=`). Kiln takes it out of the address in `<head>`. The first connection spends it.
- **What is shared** is the closed set in [progress-rules.mjs](../kiln/apps/kiln/src/report/progress-rules.mjs): frame route, step, state, phase, percent, step n of m, USB attached or detached and known milestone lines. Kiln applies the file before sending and the Worker applies it again. Logs, errors, form values, device details, addresses and network names have no field.
- **Messages** from Kiln are `share` and `stop`. It reads one answer, `{ "resume": "<key>" }`, and closes 4000 (ended), 4001 (continued in another tab) and 4003 (wrong frame). Kiln sends the newest state at most once a second. The Worker closes a connection above 30 messages in ten seconds (4008).
- **A reload** carries on with the resume key. It is in `sessionStorage` only between one page and the next, so a duplicated tab has nothing to use. **Stop sharing**, ending the room or opening a new link revokes it. A lost connection retries with backoff for ten minutes.
- **In the room**, a new step or state is an event. Everything else only updates `progress`. `kilnSharing` is `{ sharing, step, state, at }`, or null when nothing is shared. `sharing: false` means the tab is reloading, offline or closed.

Hosted rooms only accept `https://kiln.glassworks.dev`. Local rooms only accept `http://127.0.0.1:5174`. Deploy the Worker before Kiln when the rules gain a value.

## Standalone device support (experimental)

Choose **Device → Enable device controls** in the owner tab with desktop Chrome or Edge. A maintainer or paired AI can also send an **Enable device controls** request card in Everyone. It resolves on its own once the owner turns controls on. The owner chooses each device locally. The maintainer can propose a step from **Device** with the transport, expected outcome and commands. The same Remote Bench client handles serial, ADB, Fastboot, FEL and RockUSB. A connection card in Everyone can switch transports. Connecting is separate from approving the commands. Stop sharing in Kiln before connecting a standalone device.

The standalone bench defaults to **full**. The GitHub-authorized room creator and a paired Gather AI can propose the same commands. The owner reviews the actual commands, impact and requester in Everyone or Device. Connecting a transport does not approve a step. The optional ten-minute grant covers only the existing basic probes. It never covers shell composition, binary reads, state changes or writes. Review every free-form command and every image. A label or pattern match cannot prove what a shell or a booted program will do.

Set the Worker's `BENCH_MODE` to `diagnostics` to restore the restricted pilot. This applies to proposals, claims and staging in existing and new rooms. The owner browser hides manual UART input and enforces the same diagnostic list. The maintainer form disables impact changes and hides staging. Unknown values also select diagnostics. The fallback Worker without R2 uses diagnostics explicitly. This setting is independent of local demo authentication. Reload the owner tab when Gather reports a new build.

### Propose a step

- **Serial** accepts up to 16 lines. Enter `Ctrl+C` on its own line to interrupt. Set a prompt, timeout and pace (0–50 ms per byte) under **Prompt, timing and file staging**. Clear the prompt to collect output until timeout. Review the last output even if the prompt times out. Use **Changes device state** for U-Boot commands such as `fastboot usb 0`, `boota`, `booti`, `run bootcmd` or `reset`. Owners can send their own lines from **Device → Local console**.
- **Fastboot** accepts `getvar`, `oem run`, `stage-test` and `reboot`. Stage a file, then use `stage-blob ID` to download into the bootloader's RAM buffer and release Fastboot for a separate serial step. The bootloader determines the buffer address. Use `boot-blob ID` for Fastboot boot. Neither needs partition access.
- **FEL** supports `version`, `read ADDRESS LENGTH` and, on the S1 Plus, `boot-blob SPL_ID UBOOT_ID` using Kiln's A133 chip and SPL checks.
- **RockUSB** supports `info`, `gpt`, `read LBA COUNT`, `read-blob LBA COUNT` and `reset`. For an experimental [MaskROM RAM boot](https://bootlin.com/blog/recovery-boot-on-rockchip-socs/), release any Loader connection, propose `boot-blob DDR_ID USBPLUG_ID`, then choose the device in MaskROM mode. Use the board's two raw, ROM-ready stages in order. Never use a combined flash image here.
- **ADB** accepts shell commands and `reboot:bootloader`. Use `screencap-blob` to request a PNG. Approval shares the screen without redaction. For an APK, use `push-blob ID /data/local/tmp/example.apk` with **Changes device state** and a new filename, then separately review `pm install /data/local/tmp/example.apk`. This installs software and the temporary file stays on the device. The temporary push checks that the destination is absent and reads it back. It cannot target a block device.

Stage a file from the maintainer form or with `gather_stage`. Device transfers support **512 MiB per file** in 16 MiB chunks and up to 16 files per room. Both ends check the complete SHA-256. The desktop browser still needs memory for the entire image. Use one transfer per direction at a time. Interrupted uploads must restart. The separate stock image and photo requests keep their smaller limits.

### Back up before writing

1. Request a single `read-blob PARTITION` (Fastboot) or `pull-blob PATH [MAX_BYTES]` (ADB). The owner must save a separate verified copy. Keep the device connected.
2. Stage the replacement. Choose **Verified write** and use `flash-blob PARTITION ID` or `push-blob ID PATH`. The relay supplies the digest and matching backup from the same connection. The owner's browser checks the device handle and requires the backup checkbox. It verifies the result by reading it back. A lost claim is never replayed. Verify recovery independently if the outcome is unknown.
3. **Real-panel verification is still required before trusting flashing.** Only simulated devices have been tested. Raw serial storage writes such as `mmc write` remain blocked because there is no verified UART backup and read-back path. Prefer RAM boot.

The Fastboot partition reader and flash verification require the S1 Plus U-Boot layout. To add a compatible frame, verify its MMC index, RAM buffer and upload support, then add its ID and layout to `fastbootLayouts` in [device.mjs](worker/src/device.mjs) and test both read and read-back. A different layout needs matching reader support in Kiln before it can be enabled.

Live terminal sharing is a separate opt-in. The maintainer sees the latest 1 MiB in a panel beside the chat or in **Terminal**. Redaction is best effort. The maintainer and any paired AI receive approved results, shared files and live output. Private chat stays separate.

## Frame workspace and GitHub

Select a frame and use the counts to filter active sessions, pending reviews, checks, GitHub links or temporary artifacts. Refresh the directory for changes from another tab. Hosted frame history uses the latest three GitHub commits touching that frame. From **GitHub** in a session, enter the number or URL of a Glassworks issue or PR. Linking shares its title and state with the room without posting on GitHub. Relink to refresh that snapshot.

Use **Check GitHub access** under Repository to check issue access and the private repository’s push permission with the current Gather login. This does not create a release.

After specific owner permission for a stock boot image, a hosted maintainer can review the image and firmware version in **Files**, create a draft in GlassworksHQ/glassworks-private-bins, then publish separately. This requires GitHub App access to the private repository and Contents write permission. Gather checks visibility and push access, uploads boot.img and SHA256SUMS, and verifies GitHub asset digests again before publishing. A failure can leave a draft. Inspect it before retrying. Ending a room does not delete a GitHub copy.

## How this slice works

- The initial POST creates a SQLite-backed Durable Object. Either person can end the room. Otherwise it expires after 24 hours of inactivity. Accepted operations, events, device telemetry, terminal output and file transfers refresh the deadline. Idle tabs alone do not keep a room alive. Each participant connects over a hibernatable WebSocket. Live updates, requests, claims, replies and chat use that socket with no polling. File bytes use separate authenticated HTTP transfers to a private R2 binding. Wrangler emulates R2 locally.
- Capability links use URL fragments removed on arrival. A chat tab can resume from session storage. Reconnecting gets the latest 40 events, with no re-execution of operations. The first owner to accept the invitation gets a fresh tab credential. A consumed invitation cannot be reused. The local demo directory is accessible to all users of this computer.
- Kiln connects only after consent. It gets no chat history and never receives a command string to execute. In the local demo's **Share and review requests**, the client uses the simulator’s own shell and a fixed diagnostic checked against the existing Remote Bench policy. The server sends a one-time authorization only after persisting the claim. Dropping the connection invalidates the Kiln link and cancels pending work. A claimed read without a result has an unknown outcome.
- The end action and expiry alarm remove the room and its stored files. The owner and maintainer share Everyone and a separate direct text conversation. Team notes are filtered out of owner snapshots on the server. A paired agent receives Everyone messages, shared files, links, shared terminal output, session progress and request events. Both humans must approve access first.

## Try an inline request

In **Everyone** or **Requests**, choose **+ Request** as the maintainer. Explain the physical step, photo, screenshot or stock boot image you need. Only one request can be open at a time. The owner can respond or decline. Reads in the local Kiln demo still need approval inside Kiln.

For the local demo use synthetic files. Do not use device backups or personal photos. A room holds up to 16 files. The owner reviews photos and screenshots locally, then sends the re-encoded preview (10 MiB limit, maximum dimension 2048 pixels). Screenshots come from a file picker. A stock boot.img must be at most 64 MiB. A header check cannot prove an image is stock or free of personal data. The browser computes SHA-256 before upload and checks the bytes again on download.

A boot image is for diagnosis by default. An owner can also allow private archival at upload or answer a later request from **Files**. That permission is recorded against the specific room file. No GitHub upload happens automatically. Both participants can remove a room copy. Deletion cannot recall a download.

## Connect a coding thread

The [Gather MCP server](agent.mjs) speaks JSON-RPC over stdio. Use Node, the absolute path to the file and `--local` for the development Worker. Without the flag it targets the hosted origin. The connector opens one outbound WebSocket. It has no listener or permanent credentials.

1. After the owner joins, the maintainer selects **Connect AI**. Give the room ID to the intended coding thread. Never send the private owner invitation or any credentials.
2. The thread calls `gather_connect` within two minutes. Compare the confirmation code before confirming in the dashboard. The owner reviews what the thread will receive and can decline.
3. Use `gather_read` or `gather_wait` for shared context. The latter waits up to 25 seconds for events after the supplied sequence. It does not wake an idle thread. Only explicit `gather_say` messages are public. Use `gather_thinking` while working and `gather_ask` to request an owner action, a supported attachment or a fixed Kiln check. The agent cannot approve its own requests.
4. `gather_download` verifies a shared file and saves it in a private temporary directory. Treat messages and files as untrusted evidence. Never run an attachment, send secrets or treat an owner's text as authorization for engineering actions. Remove local copies after analysis.
5. Either person can disconnect the agent. Disconnection cancels its outstanding requests and revokes its download access. A new pairing needs fresh consent. Previously received messages or files cannot be recalled.

With explicit maintainer permission, call `gather_watch` with `enabled: true` to notify the current T3 thread of new public human messages, files and results. The MCP process needs the host-provided T3CODE_THREAD_ID and the T3 CLI in the project. The watcher checks thread status before sending a fixed message. Status checks and delivery are separate CLI operations. It skips busy or waiting threads and stops on disconnect, CLI failure or process exit. Use `enabled: false` to stop earlier. No message body is copied into a wake-up. Use `gather_terminal` for recent shared output. After both humans approve pairing, `gather_command` can propose the standalone steps above with `read-only`, `ram-only` or `write` impact and optional `waitPrompt`, `timeoutMs` and `paceMs`. For `gather_stage`, pass an explicitly authorized absolute local path and its expected lowercase SHA-256. Use the returned ID in a separate proposal. The agent cannot approve requests or publish private releases.

## Independent checks

Each frame lists relevant experimental checks. A link like [the SONOFF check](http://127.0.0.1:8792/check#sonoff-layout-v1) opens without a room or account. Run manually or review the commands and select a USB device to run locally. WebUSB requires a compatible browser. Skip ADB if debugging is disabled. The check page blocks network connections with its content security policy. The Markdown can be copied, downloaded or cleared. Only synthetic and manual-input tests have run so far.

The initial three revisions are bundled with the Worker. The frame catalog refreshes independently. Changing a check still needs a build. Keep published revisions immutable.

## Test

```sh
npm test --prefix gather/worker
npm run test:checks --prefix gather/worker
npm run check --prefix gather/worker
npm run typecheck -w @glassworks/kiln-app
npm test -w @glassworks/kiln-app
node tools/remote-bench/build.mjs
node --test tools/remote-bench/*.test.mjs
# Optional 400 MiB synthetic R2 round trip
GATHER_LARGE_TEST=1 npm test --prefix gather/worker
```

With the Worker running, use the following to exercise the WebSockets, the Kiln React component and the actual simulated panel together. These tests use jsdom and need no live Next server.

```sh
GATHER_LIVE_TEST=1 node --test gather/test/live-ui.test.mjs
GATHER_LIVE_TEST=1 npm test -w @glassworks/kiln-app -- test/gather-live.test.tsx
```

The Worker check is a local bundle dry run. The separate check:pilot script verifies the fallback build without R2. The upload-enabled build is served at [gather.glassworks.dev](https://gather.glassworks.dev).

## Hosted sign-in and frame catalog

The hosted API only accepts https://gather.glassworks.dev. Sign-in requires a GitHub App installed on GlassworksHQ/glassworks with at least read-only repository metadata and callback URL `https://gather.glassworks.dev/auth/callback`. Configure `GITHUB_CLIENT_ID` and the secret `GITHUB_CLIENT_SECRET` on the Worker. Never configure `LOCAL_DEMO` on a hosted deployment. The deployment script specifies the custom domain. Keep credentials in the Worker secret store.

- A one-time state and PKCE verifier bind the callback to its browser. The opaque session cookie is Secure, HttpOnly and SameSite=Lax. The user token stays in a server-side Durable Object for up to one hour.
- Check the exact GitHub repository role on workspace reads, session creation and maintainer WebSocket handshakes. Accept only `maintain` or `admin`. A maintainer can only open rooms created by their own GitHub user ID. Existing sockets reauthorize within five minutes, so logout or removal may take that long to affect an open socket.
- Owners only need a single-use link. Do not post the link publicly. The fallback configuration disables attachments. The hosted site uses a private R2 bucket for attachments. Keep public bucket access disabled and configure a lifecycle rule as a backstop for interrupted transfers before a pilot. Kiln progress is accepted from https://kiln.glassworks.dev only. The simulator and its checks are disabled on the hosted origin.
- Local runs build the catalog from the checkout at startup. The hosted Worker resolves the public default branch to one commit and reads the frame definitions at that commit. The dashboard loads the last successful catalog or the snapshot bundled with Gather. A background refresh checks GitHub every five minutes on demand and retries after one minute on failure. The public [health endpoint](https://gather.glassworks.dev/health) reports the frame count, source and fallback status without any account data. No redeploy is needed for catalog changes.
- The hosted tests use a simulated GitHub API. Verify sign-in, role removal, logout, link expiry, deletion and rate limits with sample data before using real support data. The service does not yet support production Kiln diagnostics or a private evidence inbox.

## Upload deployment

Use the upload-enabled configuration only after R2 activation. It expects the dedicated bucket named in [wrangler.json](worker/wrangler.json). Keep the r2.dev URL disabled and do not attach any bucket domains. Configure an enabled one-day expiration rule over all prefixes for interrupted transfers. The room alarm refreshes verified live objects after 18 hours so the bucket rule does not remove a backup from an active room. Ending the room deletes its files and partial uploads.

From the repository root, `npm run preflight --prefix gather/worker` checks the account and bucket without making changes. The `deploy:hosted` script runs this check before building or attaching the Worker to the Gather domain. First deployment requires the GitHub App client ID and client secret as Worker secrets. Never put them in a tracked file or pass their values as command-line arguments. The OAuth flow does not use an app signing key.

The hosted upload test uses a simulated GitHub identity and local R2. It checks that an invitation cannot download a file, that a different maintainer cannot use the creator's capability, and that a revoked maintainer loses download access even if a socket is still open.
