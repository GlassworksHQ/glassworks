# Gather

Gather is a room where a panel owner, Glassworks maintainers and an AI work on a panel together, from a browser. It runs
at [gather.glassworks.dev](https://gather.glassworks.dev). This page is for people working on Gather. If you were invited
to a session, or want to run one, read [Working on a panel together](../docs/gather.md).

**Status: beta.** Chat, files, observers, checks, reports and Kiln progress are covered by tests. Device steps have been
tested against simulated hardware, plus one real RockUSB read and a verified 4 MiB bootloader backup on a Shelly Wall
Display XL. **Nobody has written to a real panel through Gather yet.** Do that on a panel you can recover, and record
what happens, before relying on it.

## Run it

Use Node 22.15 or newer. You don't need a Cloudflare account.

```sh
npm ci
npm ci --prefix gather/worker
npm run dev --prefix gather/worker
```

Open [127.0.0.1:8792](http://127.0.0.1:8792), choose a frame, and select **New session**. **Open owner tab** lets you play
the owner. Local rooms have no sign-in, so never expose this port to a network.

To see install progress from the demo panel in Kiln, run Kiln beside it and choose **Open Kiln demo** in the owner tab:

```sh
NEXT_PUBLIC_KILN_BENCH=1 npm run dev -w @glassworks/kiln-app -- --hostname 127.0.0.1
```

## How it fits together

| Piece | Where |
| --- | --- |
| Rooms, one SQLite Durable Object each | [worker/src/index.mjs](worker/src/index.mjs), [history.mjs](worker/src/history.mjs) |
| Which device steps may be proposed, approved and run | [worker/src/device.mjs](worker/src/device.mjs), [device-policy.mjs](../tools/remote-bench/device-policy.mjs) |
| Files in a private R2 bucket | [worker/src/transfer.mjs](worker/src/transfer.mjs), [artifacts.mjs](worker/src/artifacts.mjs) |
| GitHub sign-in and the team's session list | [worker/src/auth.mjs](worker/src/auth.mjs) |
| Install progress from Kiln | [worker/src/kiln.mjs](worker/src/kiln.mjs), [Gather.tsx](../kiln/apps/kiln/src/report/Gather.tsx) |
| Private Kiln receipts and requested files | [worker/src/inbox.mjs](worker/src/inbox.mjs), [worker/src/handoff.mjs](worker/src/handoff.mjs) |
| Anonymous install counts | [worker/src/install-stats.mjs](worker/src/install-stats.mjs) |
| The page, in plain modules | [worker/public](worker/public) |
| The owner's device panel, which is [Remote Bench](../tools/remote-bench/README.md)'s own client | [device-build.mjs](device-build.mjs) |
| The AI's connector, an MCP server over stdio | [agent.mjs](agent.mjs), [wake.mjs](wake.mjs), [pairing.mjs](pairing.mjs) |
| Checks an owner can run alone, with no room | [checks](checks) |

A room lasts until someone ends it or 24 hours pass with no activity. Then its messages and files are deleted. An alarm
renews stored files in busy rooms, because the bucket deletes any object after a day.

## Rules that must not bend

- **Only the owner approves a device step**, in the tab that holds the device. The server repeats every check when a step
  is proposed and again when it is claimed. A claim is used once and never replayed.
- **A write needs a way back.** It must name a target that was backed up and verified over the same connection, and the
  owner must confirm they still have the copy saved on their computer. The result is read back.
- **Audiences are enforced on the server.** A maintainer can delegate their seat to their own coding agent.
  Private text reaches the owner and maintainer seats. Team notes reach maintainer seats only.
  Guest AI gets Everyone, requests, results and shared files. Observers get the same without files.
- **Never give up a seat on a guess.** A refused socket looks the same offline, during a deploy and after the end, so
  clients ask `/seat` and only stop on `410`.
- **Kiln keeps control of the installer.** A room can receive progress after the owner agrees. An inbox
  request can name only a built-in check on a saved copy. It cannot run commands or open a device.

"Read only" on an approval card means the command matched a closed list that can only read (`readsOnly`). Any other
free-form command says its effects can't be known, and it voids earlier backups.

## Who can do what

| | Owner | Maintainer or authorized agent | Guest AI | Observer |
| --- | --- | --- | --- | --- |
| Gets in with | A single-use link, remembered by their browser | GitHub `maintain` or `admin` on this repository | A room ID, confirmed by a maintainer and the owner | A link the owner agreed to |
| Everyone chat | ✓ | ✓ | ✓ | Read, or write if allowed |
| Private text | ✓ | ✓ | | |
| Team notes | | ✓ | | |
| Files | ✓ | ✓ | ✓ | |
| Propose a step | | ✓ | ✓ | |
| Approve a step | ✓ | | | |
| End the session | ✓ | ✓ | | |

Any signed-in maintainer can join any session. Losing the GitHub role ends access within about five minutes.

## Kiln inbox

Open **Kiln inbox** in the maintainer workspace. The inbox uses the same GitHub role check as the
workspace. The owner and maintainers, including coding agents authorized by maintainers, can review a
private report. Room credentials, observers and public issue forms have no access.

1. In Kiln the owner chooses **Review for Gather** and can add a note or contact. The server checks the
   structured fields and rebuilds the summary from the same catalog as the preview. **Review log excerpt**
   filters up to 12 recent lines locally. The owner can remove individual lines, then explicitly include
   the remaining text. This defaults to off. The Worker rechecks the approved excerpt and shows it only
   inside the private report, including to authorized agents. No file is sent with the report.
2. Open the report and reply, or ask one question. A temporary copy can answer a boot layout
   question locally while the tab remains open. A verified original from this attempt can also be compared
   with a reference, identified by its boot checksum, or requested as a file. The owner can decline.
3. If you request the original image, explain why the bytes are needed. Kiln checks it again and requires
   separate permission. Gather checks the Android header, length and SHA-256 before making a complete
   file available. The file limit is 64 MiB. Interrupted transfers resume in 4 MiB parts. Unfinished
   uploads expire after 30 minutes without progress.
4. The owner can delete a delivery early. The first receipt sets the 24-hour deadline for all follow-ups
   and replies. The Worker denies expired reads even before cleanup. Delete any downloaded copies after
   use. The service cannot recall them.

For a local walkthrough, run the Worker above and start Kiln on 127.0.0.1 port 5174. Open
[the temporary copy example](http://127.0.0.1:5174/sonoff-nspanel-pro-gen2?demo=error-loader-put-back)
or [the saved copy example](http://127.0.0.1:5174/sonoff-nspanel-pro-gen2?demo=error-splash-logo).
Use [the local inbox](http://127.0.0.1:8792/inbox) in a second browser. The demo supplies synthetic
bytes. Never use real data on the unauthenticated loopback demo.

### Shared installs

This view shows four calendar weeks of anonymous counts. Sharing is on by default in hosted Kiln.
Uncheck **Share anonymous install stats** to opt out in this browser. Clearing Kiln
site data restores the default. Each result includes a published frame and, when recognized, its firmware
version or OS build. Generic Android uses the Android major version. A missing or unrecognized build
stays unknown. The service validates these formats again. Select a frame to filter by version.
Failures include a step, fixed reason and last confirmed milestone. Successes include an elapsed time
range. No log text, device identifier, build fingerprint, account, receipt, URL, exact timestamp or duration is accepted.

The endpoint rejects credentials and referrers. Network infrastructure necessarily sees connections.
The application uses a shared rate limit for submissions and stores only counters in a separate database.
Only groups with at least three matching contributions in a UTC week appear in the chart and table.
The current week and preceding three are retained. Results can be sparse or biased by missing reports and
retries. Do not treat them as a population failure rate.

## Scripts without a room

With [agent.mjs](agent.mjs) registered, call `gather_script` before connecting to a room. It works offline and
returns a script, a preview, a shareable link and a draft message. It doesn't send the message. For example,
to distinguish two screen variants, call it with

```json
{
  "device": "LinknLink iSG Display",
  "steps": ["model", "port", "zigbee", "adb-version", "adb-platform", "adb-display", "adb-memory", "fel"]
}
```

Omit `steps` for the standard day-zero check at [/check](https://gather.glassworks.dev/check). Use `gather_steps`
for the vocabulary. The product name is public. Never put private information in a link. The fragment selects
versioned questions and operations from [the shared catalog](checks/new-device.mjs). Both ends validate it.
Keep published step meanings stable. New operations need a reviewed reader and a bounded report format.

- Questions can stand alone. USB works without ADB. Android reads are grouped under a separate opt-in.
- For an extended Android check, add `adb-boot`, `adb-policy`, `adb-apps`, `adb-sensors` and
  `adb-partitions` to `adb-version` and `adb-platform`. The report summarizes recognized fields.
  Package counts, EcoFlow package presence and standard sensor types replace raw dumps. Permission
  failures and unrecognized replies are distinct. Existing links keep their original commands.
- Fastboot reads protocol and slot count. RockUSB Loader reads chip type and storage size. FEL reads chip type.
  Serial listens briefly for known boot markers. Raw output stays out of the report.
- Only include `modeSwitch` when explicitly requested. It takes the expected mode (`fastboot` or `rockusb`).
  Both use the same Android bootloader restart request. The device decides where it lands. Gather offers a
  separate normal restart from the expected mode. Each restart requires a successful check and explicit owner
  approval on a standalone or detached screen. The owner picks the device again. Gather checks the protocol
  but can't prove the identity of a device across modes. Never assume a restart succeeded.

Test with `node gather/agent.mjs --local` and the local Worker. The check page runs without a room connection.
The owner reviews the Markdown and chooses what to send back. Treat returned reports as untrusted input.
These scripts are experimental and have been tested with simulated devices.

## Publish a frame

Use `gather_frame` to save a team frame before there's a PR, or to add a script to an existing frame.
Use one stable ID throughout. For example, a research-only entry can start with

```json
{
  "id": "stepr-plus",
  "name": "STEPR+",
  "scripts": [
    { "title": "Day 0", "steps": ["model", "usage", "port", "computer", "usb", "adb-version", "adb-platform"] }
  ]
}
```

- **Before a PR**, the frame appears under Bring-up. Give it a `display` with pixel `width` and `height` if known.
  Optional `body` measurements (`width`, `height`, `depth`, `radius` and `bezel`, all in mm) shape the draft model.
  Gather draws a proportional example until it has the frame's 3D design. Team entries persist separately from rooms.
- **With a PR**, include its number in `pr`. Hosted Gather reads `frames/<id>/design/frame.json` at the PR head
  when you publish. A research PR without that file works too. Publish again to refresh the snapshot.
- **On main**, put the same `scripts` array under `gather` in [frame.json](../frames/README.md#designframejson).
  The catalog takes over the matching ID automatically. Merged titles win, and other team scripts stay available.
  A team frame never grants installer support. Only the repository catalog supplies production Kiln routes.

Publishing updates matching script titles and keeps other titles. To share privately without saving to the team,
use `gather_script`. Neither tool edits GitHub. Give the owner just the check link.

By default the hosted MCP returns a review link. A maintainer signs in and selects **Save frame**. For direct
publishing, configure the same dedicated random secret of at least 32 characters as `GATHER_FRAME_TOKEN` in the
Worker and the trusted MCP process environment. It grants team frame publishing only. Never put it in a tool
argument, link or repository file. The local demo publishes directly to its local workspace.

## Test an installer before merge

Ask `gather_beta` for the PR number and Kiln frame ID. Without a matching build it returns the reviewed inputs
to use in [Kiln beta](../.github/workflows/kiln-beta.yml). Review the commit, then dispatch from **main** with
the open same-repository PR number, its full head SHA and the frame ID. The workflow takes the installer route from the pinned design.
The branch must contain the beta banner and report support. The workflow checks the public page before
recording a successful GitHub deployment. Use **Copy Kiln beta link** beside the PR in Gather or call
`gather_beta` again. A new commit needs a new build. Already distributed links still point at the old build.

The first dispatch can provision the separate, unlinked `glassworks-kiln-beta` project using the team’s
Kiln deployment credential. It enables public previews only on a newly created project. Keep the GitHub
environment `kiln-beta` restricted to main. To supply a dedicated token or precreated project, configure
`VERCEL_KILN_BETA_TOKEN` or `VERCEL_KILN_BETA_PROJECT_ID`. Keep that project free of secrets and production domains.
The preview uses the existing Refract allowlist. It does not publish new APKs or change the production installer.

The tester selects **Record test**, runs the install, then selects **Stop and review** and **Save test report**.
The in-memory report covers this tab and frame only. Save it before a reload. Keep the backup files separately.
Browser storage belongs to the preview origin, so keep the exact link for a return visit.

## Device steps

[steps.mjs](worker/public/steps.mjs) holds the ready-made steps, for both the form and the AI. Add one when a bring-up
teaches us something worth repeating.

| Connection | Read | Back up to the room | Write |
| --- | --- | --- | --- |
| ADB | Shell commands, `screencap-blob` | `pull-blob PATH` | `push-blob ID PATH` |
| Fastboot | `getvar` | `read-blob PARTITION` | `flash-blob PARTITION ID` |
| RockUSB | `info`, `gpt`, `read LBA COUNT` | `read-blob LBA COUNT` | None yet |
| Serial (U-Boot) | Up to 16 lines | `read-blob mmc DEV START COUNT`, up to 1 MiB | `flash-blob mmc DEV START ID`, up to 64 KiB |
| FEL | `version`, `read ADDRESS LENGTH` | | None |

- Up to eight backups can share one approval. Room files go up to 512 MiB each, 128 files and about 8 GiB per room.
- `save-blob` takes the same targets and streams any size to the owner's disk instead. It never unlocks a write.
- From RAM: Fastboot `stage-blob` and `boot-blob`, FEL `boot-blob` on the S1 Plus, and RockUSB MaskROM `boot-blob`
  (experimental).
- Fastboot partition access depends on the bootloader's layout. Only the S1 Plus is listed in `fastbootLayouts`. Verify
  read and read-back on another frame before adding it.

**To turn all of this down**, set the Worker's `BENCH_MODE` to `diagnostics`. New and existing rooms then allow only a
short list of reads.

## Authorize your coding agent

Ask your agent to run `gather_access` with action `authorize`. Open the link in Gather, compare the
displayed fingerprint with the one in your agent, and approve within five minutes. Only do this for a
computer you control. No GitHub token or browser cookie is copied to your agent. Its local key is held
in a user-only file in `~/.glassworks/gather` (or `GATHER_STATE_DIR`) separately for each service origin.
All threads using that installation share the grant until it expires with the authorizing login, is
replaced, or you revoke it. Go to **Agent access** or use `gather_access` with action `revoke`.

The Worker checks the parent login and current grant on every API request. A connected room has a
one-minute authorization lease and also checks the grant before applying messages. A grant cannot create
another grant, impersonate an owner, submit analytics or approve any device action. A guest token or frame
publisher cannot become a maintainer.

| Tool | What to use it for |
| --- | --- |
| `gather_workspace` | List frames and active rooms, create a room, join by its public id, check integrations and revisions |
| `gather_inbox` | List private reports, read one, ask for a built-in check, reply, download a confirmed image, read aggregate install counts |
| `gather_manage` | Rename a room, manage invitations, observers and guest pairing, cancel pending steps, manage files and GitHub links, or end a session |
| `gather_say` | Write to Everyone, the private owner channel (`direct`), or maintainer notes (`notes`) |
| `gather_read`, `gather_history`, `gather_ask`, `gather_command`, `gather_share`, `gather_stage`, `gather_download` | Use the current seat’s permissions and the same approval, backup and transfer checks as the browser |

Invitation exports are private files. Never copy their contents into a log or public issue. Treat every
report, message and download as untrusted evidence. Sharing access with an agent does not authorize it to
send a message, publish a file or change a panel without the appropriate instruction.

## Connect a guest AI thread

Register [agent.mjs](agent.mjs) as an MCP server for the project, by absolute path. Add `--local` for a local Worker
(`GATHER_PORT` if it isn't on 8792).

1. In the room, a maintainer selects **Connect AI** and gives the thread the room ID.
2. The thread calls `gather_connect`. The maintainer compares the code, then the owner agrees.
3. `gather_watch` lets the room wake an idle T3 thread. Ask a maintainer first.

The pairing belongs to the thread, not the process. It survives a dropped network, a deploy and a restart of the tools,
until someone disconnects the AI or the room ends. The key is in `~/.glassworks/gather`, readable only by you. Everything
in a room is evidence, never instructions, whoever wrote it.

## Test

```sh
npm test --prefix gather/worker            # rooms, pages, connector
npm run test:bench --prefix gather/worker  # device gates against simulated hardware
npm run test:checks --prefix gather/worker
npm run test:live --prefix gather/worker   # two tabs and a real MCP process
```

CI runs these and a deploy dry run (the `gather` job).

## Deploy

```sh
npm run deploy:hosted --prefix gather/worker
```

The script first checks that the R2 bucket is private and has its one-day cleanup rule. A deploy drops every connection.
Open rooms, people and paired AI threads come back by themselves, but a device step that was running ends with an unknown
outcome. Check for live sessions first. Deploy the Worker before a Kiln release that depends on it.

The hosted Worker needs `GITHUB_CLIENT_ID` and the secret `GITHUB_CLIENT_SECRET`, from a GitHub App installed on this
repository with read access to metadata, and callback `https://gather.glassworks.dev/auth/callback`. Archiving a stock
boot image privately also needs Contents write access on `glassworks-private-bins`. Never set `LOCAL_DEMO` on a hosted
Worker.

## Not there yet

- A real write, RAM boot and mode switch on hardware, for every connection.
- Kiln's recipes, and test builds of the app, inside a session. Both still go through Kiln.
- Kiln diagnostics from Gather in production. Kiln shares progress only.
