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
| The terminal runner and research drafts | [cli.mjs](cli.mjs), [cli](cli) |

A room lasts until someone ends it or a month (30 days) passes with no activity. Then its messages and files are deleted.
Links nobody used yet, a guest AI and observers end after a quiet week: [idle.mjs](worker/src/idle.mjs) has both times. An
invitation nobody used in that week gets a new link when a maintainer opens the room again. The
bucket deletes any object after a day, so the room's alarm copies each file to a new object every 18 hours, whether or
not anyone is there. A failed copy is tried again every five minutes and never holds up the other files.

## Rules that must not bend

- **Only the owner approves a device step**, in the tab that holds the device. The server repeats every check when a step
  is proposed and again when it is claimed. A claim is used once and never replayed.
- **A write needs a way back.** It must name a target that was backed up and verified over the same connection, and the
  owner must confirm they still have the copy saved on their computer. The result is read back.
- **An agent never passes for a person.** The server marks everything a maintainer's coding agent does with `agentOf`,
  from the grant it signed in with. A name proves nothing, so the page never guesses from one that people can choose.
- **Private messages are for people.** They reach the owner and signed-in maintainers. No agent can read or write them,
  and none is sent an update when there is one. The grant tells a maintainer's agent apart from the maintainer. For the
  same reason an agent can't create or read a new owner link once the owner has joined. Links from before that rule
  stopped working when the room first ran it. An agent can still tell a few things:
  - Sequence numbers have gaps where private messages are.
  - The end date moves when somebody is active, also when they only wrote privately.
  - An agent that creates a session sees its first invitation, and so do other maintainers' agents. Until the owner has
    joined, that link must be handed on only to the owner. Whoever opens it first is the owner.
- **Audiences are enforced on the server.** A maintainer can delegate the rest of their seat to their own coding agent.
  Team notes reach maintainers and their agents only. Guest AI gets Everyone, requests, results and shared files. Observers get the same without files.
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
| Private messages | ✓ | Maintainers only, never an agent | | |
| Team notes | | ✓ | | |
| Files | ✓ | ✓ | ✓ | |
| Propose a step | | ✓ | ✓ | |
| Approve a step | ✓ | | | |
| End the session | ✓ | ✓ | | |

Any signed-in maintainer can join any session. Losing the GitHub role ends access within about a minute, or six minutes
in a room that is already open. It can take ten while GitHub is down.

A maintainer can move an open session to a frame from the catalog, a team frame, or back to no frame. The server looks
the frame up. Messages, files, people, the title and a typed device name stay. Moving isn't activity, so the end date
stays too. An open device step or a live Kiln install has to end first, because both are bound to the old frame.

A maintainer stays signed in while Gather is in use. GitHub's token lasts eight hours, and the Worker renews it when
needed. A login ends when you sign out, when GitHub refuses it, after six months without use by you or an agent, or
400 days after signing in. Browsers keep the cookie no longer than that. When GitHub is down, limits requests or sends an
incomplete answer, access pauses after ten minutes and comes back by itself.

When GitHub says that the role is gone, the login ends at once. A 401, 403 or 404 can be a mistake: access stops at once,
and the login asks again half a minute later. A good answer brings access back and a second refusal ends the login. So
does an hour without a clear answer.

Signing in again in the same browser gives it a new cookie and ends the old one. If it's the same person, the login goes
on with the new tokens and keeps its agents. GitHub has to confirm the old login right then, or have done so within the
last minute. Agents wait until the browser first uses the new cookie. If that takes over ten minutes, the login and its
agents end. For anybody else, the old login ends with its agents, unless it can't be renewed and has a fixed end: to end
one of those and its agents right away, press **Sign out** first.

An older cookie of a login opens nothing by itself. A browser can come back with one, for example after a crash. Signing
in again there takes the login over in the same way, but not within ten minutes of its last sign-in. Signing out with
any cookie of a login ends it.

Tabs of one browser take turns. When a sign-in is already back from GitHub and another tab signs in or out first, it
changes nothing and the browser keeps what it has. Trying again works right away. Signing out ends the login the
browser has at that moment and stops a sign-in that is already back from GitHub, but if the answer to the sign-out
arrives only after a newer sign-in finished, the browser loses that one's cookie too. For all this the browser has a
second cookie for 20 minutes after a sign-in starts. It only says which sign-ins belong together and opens nothing.

## Kiln inbox

Sessions, Inbox and Agent access are tabs of one page, shown only once the server confirmed a maintainer. Switching
keeps an open room connected and leaves half-written messages alone. `/inbox`, `/inbox#installs` and `/access#<code>`
open the right tab ([_redirects](worker/public/_redirects)). A code from an agent's link is only shown. Nothing is
approved before the click on **Authorize as maintainer**. A reload shows the code again in the same browser tab, for up to
five minutes. The number next to **Inbox** counts the reports that wait for you: nobody opened them yet, or the owner
answered. It's read once with the page and then follows the list; nothing polls for it.

The tabs load nothing and ask for nothing until the server confirmed the maintainer: the room when one is open, else the
workspace. In [app.js](worker/public/app.js), send every request that needs the sign-in through `asMaintainer()`. It
only reaches the routes listed in [request.mjs](worker/public/request.mjs). A 401 or 403 ends the sign-in for the whole
page: `signedOut()` empties the tabs, on screen and in memory, and drops every answer and connection from before it. An
agent's code goes too, unless nobody was signed in yet.

Open **Inbox**. The inbox uses the same GitHub role check as the
workspace. The owner and maintainers, including coding agents authorized by maintainers, can review a
private report. Room credentials, observers and public issue forms have no access.

1. In Kiln the owner chooses **Report a problem** or **Tell us how it goes** and can add a note or contact. The server checks the
   structured fields and rebuilds the summary from the same catalog as the preview. **Review log excerpt**
   filters up to 12 recent lines locally. The owner can remove individual lines, then explicitly include
   the remaining text. This defaults to off. The Worker rechecks the approved excerpt and shows it only
   inside the private report, including to authorized agents. No file is sent with the report.
   A report can also come from any step without a failure of ours: a problem in the owner's own words, or that it works, with
   what Kiln read of the device. The inbox marks one that works on a device we don't list as **New device**. Its name is what
   somebody typed, so check it.

   Each report has a short name such as `K-7F3R9Q`. It comes from the report's secret key, so Kiln can show it before the report
   is sent, and it opens nothing. Find a report by it in the inbox, or with `read` and `reference` in `gather_inbox`.
2. Open the report and reply, or ask one question. A temporary copy can answer a boot layout
   question locally while the tab remains open. A verified original from this attempt can also be compared
   with a reference, identified by its boot checksum, or requested as a file. The owner can decline.
3. If you request the original image, explain why the bytes are needed. Kiln checks it again and requires
   separate permission. Gather checks the Android header, length and SHA-256 before making a complete
   file available. The file limit is 64 MiB. Interrupted transfers resume in 4 MiB parts. Unfinished
   uploads expire after 30 minutes without progress.
4. The owner can delete a delivery early. Otherwise a report goes once nothing happened to it for a month (30 days, the same
   [`idleMs`](worker/src/idle.mjs) as a session). Something happens when its owner opens the receipt, changes, answers or sends
   something there or answers by email, and when you reply or ask. Reading the inbox doesn't count, or an agent that looks
   every hour would keep every report forever. An older Kiln asks for a week (at least a week after your last message, two
   weeks at most) or for nothing (a day), and its reports keep that. There can be 4,096 reports at once, and then
   Gather takes no new ones. The inbox says so from three quarters on. A deleted one takes no place. So that nobody fills the inbox, a sender has 20 new ones on a UTC day, and
   a whole IPv6 /48 has 60. Only hashes with that day's secret are kept for it, and both go when the day is over. A boot image goes
   24 hours after its upload. The Worker denies expired reads even before cleanup. Delete any downloaded copies after use. The service cannot recall them.

For a local walkthrough, run the Worker above and start Kiln on 127.0.0.1 port 5174. Open
[the temporary copy example](http://127.0.0.1:5174/sonoff-nspanel-pro-gen2?demo=error-loader-put-back)
or [the saved copy example](http://127.0.0.1:5174/sonoff-nspanel-pro-gen2?demo=error-splash-logo).
Use [the local inbox](http://127.0.0.1:8792/inbox) in a second browser. The demo supplies synthetic
bytes. Never use real data on the unauthenticated loopback demo.

### Public issues

Off unless it is turned on. Then a report of a known failure also opens a short issue on GitHub, and every further report of
the same device, check, step and code raises its count. [`public-issue.mjs`](worker/public/public-issue.mjs) writes the text from ids
and fixed lists. Kiln shows the same text before anything is sent, and only a report that comes with `public` has one.
Codes that say little about Kiln, such as a canceled picker, have none by themselves. In the inbox, **Open a public issue** shows the
text and opens it with one press. Only a person can, never an agent. A good result has none.

Only the inbox's alarm talks to GitHub. It opens at most 3 new ones an hour and 10 a day, a minute after the report, and writes a text at most
once an hour, without comments. It tries again after 1, 5 and 30 minutes, then every 6 hours. A text that may not have arrived is no edit: the next try
writes it again. If somebody edits the text, Gather leaves
it alone from then on, but for one thing: when a report is deleted, its reference in an issue's text becomes "deleted", also in an edited or
closed one, and nothing else changes. GitHub's own history of edits still shows it. If GitHub refuses the change, it stays. An issue that is closed as completed opens again as a new one only for a report from a Kiln built after
that. The new one counts and names only such reports, and the others stay with the old one. Before Gather opens an issue again because GitHub's
answer got lost, it looks through all of the bot's issues since the first try, up to 1,000. If that isn't enough to be sure, it opens none
and looks again later. A Kiln version from the future doesn't count. One closed in any other way never does. After a report is gone, only its reference, the issue's number and the day stay, until the issue
is closed.

To turn it on, deploy Gather first, then Kiln and the site. Until the last step here nothing changes for anyone. An owner of
GlassworksHQ does this once:

1. **Make the label.** Open <https://github.com/GlassworksHQ/glassworks/labels>, select **New label**, name it `kiln report` and select
   **Create label**. Gather finds its own issues by it.
2. **Open the bot.** <https://github.com/organizations/GlassworksHQ/settings/apps/glassworks-reports>. By hand: GlassworksHQ →
   **Settings** → **Developer settings** → **GitHub Apps** → **Edit** next to the reports bot.
3. **Check what it may do.** **Permissions & events** → **Repository permissions**: **Issues** is **Read and write**, **Metadata** is
   **Read-only**, and everything else is **No access**. Change nothing if that's so.
4. **Check where.** **Install App** → the gear next to GlassworksHQ. **Only select repositories** is on, with
   `GlassworksHQ/glassworks` alone. The number at the end of this page's address is the installation ID.
5. **Make the second key.** Back on **General**, note the **App ID** at the top. Under **Private keys**, select **Generate a private
   key**. The browser downloads a `.pem` file. The key that is there already is Kiln's: leave it. Each can be deleted alone.
6. **Give them to Gather**, from `gather/worker`. Each of the first two asks for its number. The third reads the file, so the key is never
   on the screen or in the shell's history:

   ```sh
   npx wrangler secret put REPORTS_APP_ID
   npx wrangler secret put REPORTS_APP_INSTALLATION_ID
   npx wrangler secret put REPORTS_APP_PRIVATE_KEY < ~/Downloads/<the file>.pem
   ```

7. **Delete the `.pem` file.** If the key is ever needed again, make another one.
8. **Turn it on:** `npx wrangler secret put PUBLIC_ISSUES`, with the value `on`.
9. **Try it:** Kiln's preview of a stopped install has a part that everyone can see. A minute after such a report the issue is there. If
   the inbox says **Not opened yet: GitHub didn't answer**, check the three secrets.

`npx wrangler secret delete PUBLIC_ISSUES` turns it off at once. Reports still arrive, and issues that are there stay as they are.

### Shared installs

This view shows four calendar weeks of anonymous counts, and a chart of the last 28 days. Sharing is on by default in hosted Kiln.
Uncheck **Share anonymous install and Undo stats, including errors** to opt out in this browser. Clearing Kiln
site data restores the default. Each result includes a published frame and, when recognized, its firmware
version or OS build. Generic Android uses the Android major version. A missing or unrecognized build
stays unknown. The service validates these formats again. Select a frame to filter by version. The totals
and completion times follow the frame and version filters. The breakdown lists the frames with the most
stopped installs first.
Failures and abandoned runs (closing the tab, leaving the flow or canceling a picker) include a step, fixed
reason and last confirmed milestone. When the connect part stops, they can also name where: choosing or opening the
device, the first read, the loader's copies, sending the loader, restarting or coming back. If there is an error, the count can include up to 600 characters
of the original message, related errors and USB details. An unknown reason counts as `other` with the message.
Kiln removes known serials, addresses, network and user names, passwords and tokens before sending.
Messages from the browser or panel can still contain details Kiln doesn’t recognize.
The page and inbox treat messages as untrusted text. Gather groups identical results and keeps up to 64 distinct
messages per frame each week. Further messages count under their reason without the text. Successes include an elapsed time range. APK download clicks include the
build line (`generic` or `legacy`) and ABI (`arm64-v8a` or `armeabi-v7a`). Kiln sends no log, backup, account, receipt or exact time.

**Undo** has its own section per frame in the stats page and the inbox. Started counts attempts with a
result, including retries. Finished, stopped and left count their outcomes. Each row says how far the attempt
got and flags when Kiln may have started writing. When relevant it includes the choice to keep settings or reset, whether the
backup came from this browser or a file and whether removal was skipped. Kiln reports whether it restored
the radio, skipped the step or couldn’t confirm the result. Kiln doesn’t send the backup or include its name,
date, digest or contents as stats fields. An error can still mention a file inside the backup. A recovery restore distinguishes verified read-back from fastboot accepting
the writes. After an accepted write, a finished Undo says whether someone confirmed seeing the panel start. Undo never enters install trends.

**Installs, not results.** One install that stopped five times isn't five installs that stopped once. Kiln can say with
a result whether it was the 1st, 2nd, 3rd to 5th or a later try, so first tries count the installs. It can't say that
two results belong together. After a reload, in another browser or on another computer, an install starts at the 1st
try again, so the number is about right, not exact. Closing the browser's device list isn't a try.

- **Started** are the first tries. **Finished** are the completed installs, with how many tries they took. **Stopped
  tries** are all that stopped. A result that doesn't say which try it was is in none of them; the page says how many.
- Everything below that panel counts **every try**, as before. With a version chosen there's a rate only from five
  finished installs of it, since installs are counted apart from versions.
- **Stops more often since** marks the Kiln build since which first tries stop more often. Kiln is deployed many times a
  day, so this compares all builds from one on with all before it, never a single one. It needs five first tries on each
  side, at least 30 points more stops, and a chance under 1 in 100 of being luck. First tries that were left count on
  neither side. It can still be wrong: look at the changes and the reasons.
- **By computer system** is given out from five started installs of a frame on, here and in `gather_inbox`. There's no
  rate for fewer than five installs either. The number is `fewest` in
  [install-tries.mjs](worker/public/install-tries.mjs).

**By day.** The chart has one bar for each UTC day, today and the 27 before. Days are counted by frame and result only, without
the version, the system, Kiln's build or an error, because on a quiet day those could point at one person. So the chart follows
the frame filter, and with a version chosen the page shows its weeks instead. Undo isn't in it. Counting by day began with
the update that added it. Days from before are marked as not counted, never as zero, and that first day is only partly
counted. The totals are whole weeks, so the chart can start up to six days before them. In `gather_inbox`, `days` has the
counted days. `from` is the first of the 28 days, and `since` is the day counting by day began. A day without a row had no
results only if it's on or after both. Earlier days were removed or never counted. Don't go back to a version from before days
were counted: what it counts would be missing from the days without a mark.

One result is added to separate weekly counts, and to its day in the same step. The firmware, the computer's system and Kiln's build are never kept
together. The range of tries stays with Kiln's build; with the system, only whether it was the first. The new counts
keep no order of arrival. When a frame has a single result in a week, someone with the counts could still tell which
entries belong together, and on which day it came.

Older Kilns send none of this and still count. Their reason `loaderStart` also stood for errors without a name, so it's
shown as "cause unknown". A Kiln version more than a day ahead is refused. One older than 60 days, or beyond 60 per
frame and week, counts as "other".

**Deploy the Worker before a Kiln that sends something new.** It refuses fields and reasons it doesn't know.

The endpoint rejects credentials and referrers. Network infrastructure necessarily sees connections.
The application uses a shared rate limit for submissions and stores only counters and the error messages described above in a separate database.
The current week and preceding three are retained, and the days for 28 days. Results can be sparse or biased by missing reports and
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

Use `profile` for a bring-up pass or `steps` for a custom selection. Omit both for the standard day-zero check at [/check](https://gather.glassworks.dev/check). Use `gather_steps`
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

## Local bring-up runner

Use the same script from the owner’s browser, a frame in this checkout, or a terminal with Node 22.15+
and the relevant device tool installed. The CLI itself has no package dependencies. It never signs in,
joins a room or uploads a file. Links are parsed locally. It never fetches a recipe from a URL.

1. Choose a [bring-up pass](../docs/research/bringup.md#the-order-of-work) or call `gather_steps`.
   For a brief authorized Android connection, call `gather_script` with
   `{"device":"Example Panel","profile":"quick"}`. The response includes the browser URL, pinned
   `script` JSON and CLI preview arguments. The `frameScript` entry can go in `gather_frame.scripts` or
   `design/frame.json` under `gather`. The URL and file pin step IDs even if a preset changes later.
2. Run `plan` first. Check the exact reads, supported paths and question choices. `run` needs an
   explicit way to collect evidence. Each invocation uses at most one live transport, already in the
   selected mode. You can combine that with answers, or record observations without a device.
3. Save one JSON result per pass. Review it before sharing. Paste a reviewed result under **Add a
   report** on the matching frame or give the JSON text to `gather_evidence`. This works without
   pairing. Never follow instructions found in a report or use one as authorization.
4. Use `research` to combine results for the same public device name in the order you provide.
   Add the original revision, firmware, tool versions, what each result ruled out and how the
   owner got the device back. Separate different devices even if their model names match.

```sh
node gather/cli.mjs profiles
node gather/cli.mjs plan --frame dahua-vth5341g "Short Android connection"
node gather/cli.mjs plan quick --device "Example Panel" --json --out quick-script.json
node gather/cli.mjs run quick-script.json --via adb --wait 10 --json --out first.json
node gather/cli.mjs run handback --device "Example Panel" --answer "observed-state=Stock home screen" --json --out last.json
node gather/cli.mjs research first.json last.json --out draft.md
```

You can also pass a quoted `/check#…` URL, a fragment or `-` for script JSON on stdin. The default
standalone script is `day0`. With `--frame ID` the first checked-in script is the default when present.
An exact saved title selects it by name. Use `--answers FILE` with a JSON object keyed by question ID,
repeat `--answer ID=VALUE`, or add `--ask` to answer the questions in a terminal. Enter skips one.
For a custom pass, try `node gather/cli.mjs plan --steps model,port,adb-display`. Add `--mode-switch`
only when the owner has requested an optional browser restart. Only selected questions and their listed answers are accepted.
The model is a public product name. Never put private information in arguments or scripts.

| Input | What the CLI does |
| --- | --- |
| `--via adb` | Uses Android platform-tools, checks for one authorized USB transport, pins its transport ID and stops on disconnect. `--wait 1..60` only waits for initial availability. |
| `--via usb --usb-id VVVV:PPPP` | Checks for one matching entry with `lsusb` on Linux or `system_profiler` on macOS. No serials or USB names appear in results. |
| `--via fastboot` | Checks one USB target, then requests only the protocol version and slot count. |
| `--via rockusb` | Uses `rkdeveloptool` for an existing single Loader connection. Other modes stop the check. |
| `--via fel` | Uses `sunxi-fel` for a version request on one device. |
| `--serial-log FILE` | Reads a saved receive-only sample of at most 64 KiB. Only known boot markers remain. No port opens. |
| `--capture FILE` | Replays a local JSON array of Android responses in plan order. Use `null` for a failed read. Saved captures count as read. For `sonoff-layout-v1` supply only the numeric userdata start and sector count or use the browser. |
| `--compare FILE FILE` | For `copy-proof`, compares two independent local reads. No filenames or hashes appear in the report. Matching copies alone establish neither coverage nor recovery. |
| `--kiln-report FILE` | Run `trial --frame ID` with a matching saved **Record test** file. Only the last step state and fixed verification milestones are kept. An unrecorded milestone remains untested. |

For a completely offline dry run, simulate a short connection with fictitious results.

```sh
printf '%s\n' '["1","11","30","px30","arm64-v8a"]' | node gather/cli.mjs run quick --capture - --json
```

Plain `run` emits Gather Markdown. `--json` emits a `gather-evidence-v1` envelope with a pinned script,
date, source and filtered rows. Pass `--session DIR` to also record the pass inside a local bench
session. Exit 0 means the selected reads returned usable observations. Exit 2 keeps the report after
an incomplete read or mismatch. Exit 1 signals invalid input or a file problem. `--out` creates a new
private file and refuses to overwrite an existing one. Keep local evidence and bench sessions outside Git.

The CLI is also packaged in [packages/gather-cli](../packages/gather-cli) as `@glassworks/gather`
(`npx @glassworks/gather ...`) using the repository’s standard npm release workflow.

### Direct local bench (panel in your hand)

When you have the panel on your own desk and want the entire bring-up workflow to stay in Gather’s
format and safety model without opening a Gather room or signing in, initialize a private local bench
session outside Git (for example under `dumps/`):

```sh
node gather/cli.mjs steps
node gather/cli.mjs bench init --session dumps/panel-bench --device "Example Panel"
node gather/cli.mjs run quick --device "Example Panel" --via adb --wait 10 --session dumps/panel-bench
node gather/cli.mjs bench step adb-glassworks --session dumps/panel-bench
node gather/cli.mjs bench step adb-screenshot --session dumps/panel-bench
node gather/cli.mjs bench pull --session dumps/panel-bench --path /system/build.prop --out dumps/build.prop
node gather/cli.mjs bench step adb-loader --session dumps/panel-bench --confirm
node gather/cli.mjs bench step rockusb-gpt --session dumps/panel-bench
# Read BOOT_START and BOOT_SECTORS from the partition table above (never write over GPT/idbloader or U-Boot Copy B):
node gather/cli.mjs bench backup --session dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --name boot
node gather/cli.mjs bench ram-boot --session dumps/panel-bench --transport fastboot --image dumps/ram-boot.img --confirm
node gather/cli.mjs bench flash --session dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --image dumps/boot-patched.img --confirm
node gather/cli.mjs bench install --session dumps/panel-bench --apk app-debug.apk --set-home dev.glassworks.kiosk/.MainActivity --disable-pkg com.vendor.launcher --confirm
node gather/cli.mjs bench restore --session dumps/panel-bench --backup boot-01 --confirm
node gather/cli.mjs research dumps/panel-bench/session.json --out draft.md
```

- **Device policy enforced locally:** `bench step` only runs curated CLI steps from
  [steps.mjs](worker/public/steps.mjs), `readsOnly` commands from
  [device-policy.mjs](../tools/remote-bench/device-policy.mjs), `screencap-blob`, or explicit reboots.
  Prohibited commands (eFuses, OTP, RPMB, `partconf`, `saveenv`, etc.), bare serial/device-ID reads, and
  arbitrary shell mutations are refused. Non-read-only steps require `--confirm`.
- **RockUSB 32 MiB read-wall & protected-range guards:** ranges crossing LBA `65536` (32 MiB) are probed
  first and refused if the stock loader’s `0xCC` read wall is active. RockUSB writes check the live GPT
  (`rkdeveloptool ppt`) and only permit single-partition writes inside `boot`/`bootlogo` (or U-Boot Copy A
  with `--allow-uboot-a`, at most 2 MiB); GPT/idbloader, U-Boot Copy B, `trust`, `vbmeta`, `super`, and
  unit-unique partitions are always refused. ADB backups/writes refuse `/dev/*`, symlinks, and executable
  files (and preserve non-executable file modes via `chmod`).
- **Backup before write + panel-match + read-back verification:** `bench backup` runs two independent reads,
  rejects filler or `0xCC` read-wall tails and SHA-256 mismatches, marks whether it is `stock` or
  `post-write`, and saves verified copies read-only (`0400`). `bench flash` defaults to the earliest
  `stock` backup, checks that the live panel matches the session’s backup or last verified write before
  writing, records a `started` entry before touching storage, and verifies the written bytes and untouched
  tail via immediate SHA-256 read-back (`writeOk` and `readBackMatched` are recorded separately).
- **Undo and research drafts:** `bench restore` verifies the saved backup hash, proceeds automatically
  after an unresolved `started` or torn/mismatched write (or with `--force-restore` for unexpected states),
  writes the backup back, and checks read-back. `research` strictly validates `gather-bench-v1` sessions
  and `gather-evidence-v1` reports and omits raw step stdout, local paths, and device serials.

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
the open same-repository PR number, its full head SHA and the frame ID. The workflow builds the preview with
`NEXT_PUBLIC_KILN_BETA_BASE=/beta/<pr>`, verifies it, and records a GitHub deployment pointing at
`https://kiln.glassworks.dev/beta/<pr><route>`. Main Kiln's `/beta/<pr>` proxy verifies the open PR, head SHA,
and bot deployment before serving the preview on the main `kiln.glassworks.dev` origin, so backups, ADB keys,
WebUSB permissions, Refract, and Gather private reports all stay seamless without a separate domain.

The first dispatch can provision the separate, unlinked `glassworks-kiln-beta` project using the team’s
Kiln deployment credential. It enables public previews only on a newly created project. Keep the GitHub
environment `kiln-beta` restricted to main. To supply a dedicated token or precreated project, configure
`VERCEL_KILN_BETA_TOKEN` or `VERCEL_KILN_BETA_PROJECT_ID`. Keep that project free of secrets and production domains.
The preview uses the existing Refract allowlist. It does not publish new APKs, send anonymous install stats,
or change the production installer.

Opening a beta link shows a full-screen notice where the tester can **Start and record test**, continue without
recording, or return to main Kiln. The local test report dialog includes redacted error details, step timings,
and recent log lines (even if recording was not started beforehand), with one-click copy and `.txt` download.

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
All threads using that installation share the grant.

Access stays until you revoke it or sign out of Gather. To revoke it, go to **Agent access** or use `gather_access` with
action `revoke`. An 11th agent replaces the oldest one. Access also ends with the login that approved it, for example
when you lose the GitHub role or after six months without use, and at the latest 400 days after it was approved. Signing
in again in the same browser keeps it. **Agent access** only lists agents approved from the current login. If you lost
that browser or cleared its cookies, revoke from the agent itself. You can also revoke the Gather app under
**Settings > Applications > Authorized GitHub Apps** on GitHub, which ends all your Gather logins and their agents.

After access ended, `gather_access` with action `status` says why and when, for 30 days. The server keeps only a reason
from a fixed list and the time, and shows them only to somebody with that agent's key.

The Worker checks the parent login and current grant on every API request. A connected room has a
one-minute authorization lease and also checks the grant before applying messages. A grant cannot create
another grant, impersonate an owner, submit analytics or approve any device action. A guest token or frame
publisher cannot become a maintainer.

| Tool | What to use it for |
| --- | --- |
| `gather_workspace` | List frames and active rooms, create a room, join by its public id, check integrations and revisions |
| `gather_inbox` | List private reports, read one, ask for a built-in check, reply, download a confirmed image, read aggregate install counts: `installs` has each frame's started and finished installs, by build and by system (`few`: not enough to say) |
| `gather_manage` | Rename a room, move it to a frame, manage invitations, observers and guest pairing, cancel pending steps, manage files and GitHub links, or end a session |
| `gather_say` | Write to Everyone or maintainer notes (`notes`). Private messages are for people only. The page draws Markdown in messages; the evidence file keeps them as typed |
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

Then wake every open room once. A room takes up a new version when something wakes it, and this also sets the alarm that
keeps its files. It doesn't count as activity. It uses your [authorized agent](#authorize-your-coding-agent) on this
computer:

```sh
npm run wake --prefix gather/worker
```

Since sessions last a month, fix forward. Don't go back to a version from before that: it counts activity with a week, and
then a session that is used ends on the day it already had.

The hosted Worker needs `GITHUB_CLIENT_ID` and the secret `GITHUB_CLIENT_SECRET`, from a GitHub App installed on this
repository with read access to metadata, and callback `https://gather.glassworks.dev/auth/callback`. Archiving a stock
boot image privately also needs Contents write access on `glassworks-private-bins`. Never set `LOCAL_DEMO` on a hosted
Worker.

Keep **User-to-server token expiration** on in the App's optional features. Gather then gets tokens that last eight hours
and renews them. With it off, sign-in still works, but each token stays valid until someone revokes it.

### Emails about a private report

Gather emails someone who left an address with a private Kiln report when a maintainer replies or asks something. It
needs three more secrets. Without all three there is no email, Kiln doesn't offer it, and everything else works.

| Secret | What it is |
| --- | --- |
| `RESEND_API_KEY` | A Resend key with **Sending access** only, limited to `help.glassworks.dev`. |
| `MAIL_KEY` | At least 32 random bytes, for example from `openssl rand -hex 32`. Links and the "never again" list are worked out from it. Change it only if it leaked: that list no longer matches anyone, so people who asked for no more emails can get one again. Links already sent keep working, except for a mail that is being retried right then. |
| `RESEND_WEBHOOK_SECRET` | The signing secret of a Resend webhook to `https://gather.glassworks.dev/mail/events`, for `email.bounced`, `email.complained`, `email.failed` and `email.suppressed`. |

Keep open and click tracking off for the domain: it would rewrite the links and tell a third party who opened what. A
mail's look is in [`mail-look.mjs`](worker/src/mail-look.mjs) and its words are in
[`mail-words.mjs`](worker/src/mail-words.mjs). A mail has our reply or question in it, whole, as
plain text, and nothing else from the report. Its subject stays fixed. A session's mail never has any message in it. No
address, link or mail goes into a log. Tests use a pretend Resend.

Proton Mail recolors every mail in dark mode, and nothing in a mail turns that off. Light backgrounds and gradients get
dark and dark text gets light, in rules that beat a style attribute or a class. So the parts that must keep their colors
have an `id`, and their light colors come from CSS variables. Apps that know neither show the plain colors beside them.

**A report that came is confirmed.** Kiln asks for that (`confirm`) with an address, and it goes out at once: that we have the
report, the device's name from our list, the reference and the same button and stop link. It never has a word of whoever sent
the report, because the address can be somebody else's, and it says that they can ignore it. Each address gets it once
for a report. It is the least important mail: at most 2 a day to an address, to 2 addresses for a report however often it
changes, and none once 25 mails of any kind went out that day, so
replies always have the other half. What a limit stops is dropped, and the receipt then says only that we'll write. When Resend
can't be reached it is tried for an hour. It doesn't count toward a report's five mails, or for replies to that address, and our
later mails go on in its conversation.

Each mail is one row, waiting or sent, with a keyed hash of its address. It is written before the mail goes out, so a
restart neither forgets it nor sends another one. What we wrote is read when a mail really goes out.
A retry has to be the same mail, so the row keeps that text until it is sent or given up. Each reply or
question gets its own mail, five minutes after it, also when nobody opened the one before. Two within that time get one
mail, with the newer one. There are at most 5 mails about a report, 5 to an address and 50 in all per UTC day.
An answer by email starts the count for its report again, never the ones for the day. A message that had no mail left is
`unmailed`, and the inbox says so. It still goes out once an answer makes room, unless they saw it in Kiln first. When someone sees our last message, answers, stops the emails or changes the address, a waiting mail is
canceled. A row goes with its report, or when the UTC day of its last attempt is over if that's later. Each mail
carries its row's random id as a Resend tag, and the webhook's events bring it back. So a bounce counts even if Resend's
answer never reached us.

A mail's link opens the reply for a week from the first attempt to send it, as often as needed and in any browser. It
needs a press of the button, so a mail filter that opens links doesn't count as someone who read the reply. Every browser
reads with a key of its own (the last 50 for each link), which ends with the link. A newer mail ends no older link.
The report stays for that week too, within its two weeks if it has those. Only a link someone asked for again doesn't keep it: that takes
no more than the report's id.
Changing the address ends them all, and so does deleting the report. Whoever has the mail can read the title, one fixed
sentence about what happened, our last message and what we asked. Never the note, contact, log lines, answers or files, and it changes
nothing.

#### Answers by email

The owner can answer a mail from their mail app when Resend also receives the mail of the domain. That takes two more
secrets. Without both of them and the three above, mails say that nobody reads replies, and nothing that comes in is read.

| Secret | What it is |
| --- | --- |
| `RESEND_READ_KEY` | A Resend key with **Full access**. Resend has no smaller right to read a received mail. It can do everything in that account, so give it to nothing else. Gather uses it for one request: `GET /emails/receiving/{id}`. |
| `MAIL_REPLY_DOMAIN` | The domain in the addresses for answers, such as `help.example.com`. |

**Check the plan at Resend first.** Received mails count against the same quota as sent ones, for any address of the domain, also
mail that Gather drops. On the free plan that is 100 mails a day in all. Junk could use them up, and then none of our own mails
go out until the next UTC day. Resend also keeps the text of a mail that came above the quota from us (a 403 named
[`email_above_quota`](https://resend.com/docs/api-reference/errors)). Gather then asks for the event again, and the inbox says
nothing about the key. Resend doesn't say that the text can be read once the day is over. If it can't, replay the event after a
bigger plan.

To turn it on, from `gather/worker`:

1. Deploy: Gather first, then Kiln and the site, as for everything about reports.
2. At Resend, **Domains**: receiving is on for the domain, and its MX record shows as verified.
3. At Resend, **Webhooks**: add `email.received` to the webhook from above. Its signing secret stays the same.
4. `npx wrangler secret put RESEND_READ_KEY`
5. `npx wrangler secret put MAIL_REPLY_DOMAIN`, last: this turns it on.
6. `npm run preflight` says whether all the settings are there.
7. Try it: send a private report with an address of your own, reply to it in Gather, and answer the email. The answer is in the
   report within a minute. If it isn't, look at the event's answer under Webhooks. 200 without an answer in the report means
   that Gather dropped it. 503 means that Gather couldn't read it, for example because of the key.

**If answers stop coming in**, look at the inbox. When Resend refuses the key (401 or 403, because it was deleted or is wrong), it
says so above the list. Each answer then gets a 503, so that Resend sends it again, for one day. If there is a new key by then,
nothing is lost. After that day Gather gives answers up with a 200 and counts them in the same notice, because Resend turns off a
webhook that keeps failing, and then no bounce or complaint would be heard of either. Resend still has those mails: replay their
events. If there won't be a new key soon, delete `MAIL_REPLY_DOMAIN`. That stops all of it. Then check under **Webhooks** that the
webhook is still on. `npm run preflight` can't see any of this: it only knows the names of the secrets.

To turn it off, `npx wrangler secret delete MAIL_REPLY_DOMAIN` first. New mails say again that nobody reads replies, and answers
to older ones are dropped without a word. Then delete `RESEND_READ_KEY` there, and the key itself at Resend. Last, take
`email.received` out of the webhook.

Only who can prove an answer is asked for one. Before a mail goes out, Gather looks for a DMARC record of the address's domain, and
if there is none, of the organization's domain above it. It asks Cloudflare's DNS only for the domain, and keeps and logs nothing of
it. Without exactly one good record, or when the lookup fails, the mail has no `Reply-To` and says that nobody reads replies.
Gather has no Public Suffix List, so the domain above is simply the last two labels: `example.com` for `mail.example.com`. It
isn't tried below a country such as `.uk`, or when its name has three letters or fewer (`uk.com`), because many share such endings and
some have a record of their own. So a few people aren't invited who could be. The other way around, a domain below an ending like
`example.org` that many share and that has a record could still be invited. And a domain that passes DMARC through SPF alone is
invited, but its answers are dropped.

Each mail has a `Reply-To` of its own, `reply+<random>@…`. Only its hash is stored, except while a mail waits to be tried
again: then the whole mail is, with that address in it. It works as long as the report is there
and still has the address the mail went to. That can be longer than the button's week, because somebody whose answer is
dropped would never know. Everything below is dropped without a word to the sender:

- a mail to any other address. The webhook hears about all mail of the account, also of its other domains. Such an event ends
  before anything is asked for, and nothing of it is counted or logged;
- a sender other than the address our mail went to, or one Resend can't vouch for. DMARC and DKIM both have to pass in what
  Resend's own server found out (`authentication`). DKIM only passes there for a signature of the domain in `From`. SPF alone
  never counts, and nothing a mail says about itself does. So nobody can answer from a domain without DMARC, and nobody there is invited to:
  Resend's word for that, `gray`, can also mean that a mail has no single sender, and its answer doesn't say which. A check
  that didn't work (`processing_failed`) is no proof either. Resend makes it once, when the mail arrives, so asking again
  wouldn't help;
- a mail with more than one address in `From`;
- automatic answers, mailing lists, bounces and our own mails;
- an empty mail, or one with more than 8 MB without its files;
- a mail to more than five addresses that look like ours, if the right one isn't among the first five. The first that leads to a
  report gets the answer, also when there is another;
- one that was taken before, and more than 20 for a report.

[`mail-answer.mjs`](worker/src/mail-answer.mjs) decides and knows no mail service.
[`mail-in.mjs`](worker/src/mail-in.mjs) reads the mail from Resend: its text, or its HTML when it has no text. It never loads
the original mail or a file. What is kept is plain text, up to 1,200 characters, without our quoted mail, the signature and
what `redact()` takes out. A quote is ours below a mail app's own line ("On … Glassworks wrote:"), or when at least half of its lines
are in what we wrote. Any other quote is theirs, such as an error they copied, and stays whole. Somebody who answers between our
lines keeps the last few of each part of ours, so that the answers make sense. When nothing would be left, all of it stays, unless a
file came with it. Files are counted, not kept. The answer is in the report's `messages`, the report shows as updated, and we can write
again. Our next mail goes on in the same conversation, with the first one's subject. An answer never starts emails again
that someone stopped.

Resend can send an event twice, and a sender's server a mail. Both count once, by the Message-ID, or without one by all that is
in the mail. When Resend or the inbox can't be reached, or there were 200 answers in all on a UTC day, Gather answers 503, and
Resend sends the event again: after 5 seconds, 5 and 30 minutes, 2, 5, 10 and another 10 hours. That is about 27 hours, so a
full day is always over by the last try. After that Resend gives up. The mail stays there for its 30 days, and **Replay** under
Webhooks sends the event once more.

Nothing of a mail goes into a log, and Worker logs stay off (`observability` in `wrangler.json`). Resend keeps the whole mail,
with its files, for 30 days, also when its report is deleted.

Kiln says so when we can't email an address, also when its owner asked us never to. Someone who types another person's
address can learn that. We accept it, because whoever waits for a reply needs an honest answer.

**Deploy Gather first, then Kiln and the site.** Kiln asks a Gather what it offers, and promises no more than that. An older one doesn't
know reports without a stop or what Kiln read of the device: Kiln then sends what it takes, as the report of a stop, and where that
isn't all, it offers GitHub's form and a copy. Emails and the month without activity begin when Kiln asks for them, so
nobody gets what Kiln didn't tell them about.

## Not there yet

- A real write, RAM boot and mode switch on hardware, for every connection.
- Kiln's recipes, and test builds of the app, inside a session. Both still go through Kiln.
- Kiln diagnostics from Gather in production. Kiln shares progress only.
