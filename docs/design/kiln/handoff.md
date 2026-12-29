# What would help with a stopped install?

**Design proposal.** Open the [interactive prototype](handoff.html) locally. All examples use fictional data.
The page never contacts a server, opens USB, reads a backup or sends a report. [The installer work](https://github.com/GlassworksHQ/glassworks/pull/5299)
covers local diagnosis and copying a short report. The private inbox and follow-up checks here are proposed.

Kiln should tell the owner what it can prove, what to do next, and why a particular detail would help.
Ask for something only if the answer changes the next step. The owner decides whether to share it.
They should never need to know which partition, checksum or log a maintainer might find useful.

## Try it

1. Start with **Unexpected boot data**. Choose **Review check details**. Kiln shows the exact text that
   would go to signed-in maintainers. The owner can add a note, go back, or choose **Send privately**.
2. Switch to **Maintainer in Gather**, open the report and choose **Ask for the block check**.
   Switch to **Owner in Kiln** and choose **Compare on this computer**. Inspect the result, send it or
   decline. The maintainer receives no file. No one opens a live session.
3. Try **Verified backup available**. After sending the report, open it in Gather and expand **Other questions**.
   A maintainer can ask for one local comparison, the boot checksum, or the original boot image. Each request
   explains what it would settle. Each has a separate owner decision.
4. Try **Android startup unclear**. Choosing the home screen gives different advice than choosing the startup
   logo. Tap the answer again to remove it. **Resume setup** stays available without an answer.
5. The examples menu also covers a missing copy, an inconclusive check, interruption, a reply and expiry.

## What changes the next step

| Evidence from this attempt | What the owner sees | What would help |
| --- | --- | --- |
| The loader restoration is unconfirmed | The model’s recovery options come first | No support request interrupts recovery |
| Two boot reads differ | Check the cable and connection | Neither copy is reliable enough to investigate the layout |
| A download returned HTTP 503 | Wait and retry the download | If it persists, the published asset name and HTTP status |
| Android never confirmed startup | One optional question about the panel’s screen | The answer distinguishes a running panel from a stalled or blank screen |
| The parser would discard data | Review the failed check, layout and recovery outcome | Start with the short report. Compare blocks locally if their contents would change the investigation |
| A startup resource is missing | Identify the expected entry | A single yes, no or unknown result can settle whether the second logo is present |

## What Kiln actually knows

The [NSPanel Pro Gen 2 investigation](../../../frames/sonoff-nspanel-pro-gen2/research/hardware.md) eventually
identified remnants from an older image and a missing second logo. The first refusal alone didn’t establish
either finding. The maker’s firmware version may also be unavailable until Android starts. The mockup leaves
it unknown and keeps the later analysis separate from Kiln’s observations.

The [install flow](../../../kiln/packages/kiln-core/src/flow.ts) compares two boot reads before it inspects
the image for a prior patch. Inspection can fail before Kiln saves and checks a full browser backup. A temporary
diagnostic ZIP from that point may contain private data. It cannot be used for Undo. The owner can save a local
copy before leaving. A loader checkpoint or an earlier backup is also insufficient for a file request.

In the second example, a later check fails after Kiln has saved and verified an original backup for this
attempt. Only this example allows a request for the original boot image. The [wizard’s recovery assessment](../../../kiln/apps/kiln/src/wizard/truth.ts)
still decides whether recovery, Undo or a retry is appropriate. A report never starts any of them.

## When a report leaves a question open

A maintainer can reply immediately or request **one** additional item with a reason. The owner can decline.
The first suggestion for extra boot data compares the unexplained region with blocks from the same image.
An artwork question checks whether the expected logo entry exists. A comparison against a known build can
return a match without disclosing its checksum. These are separate questions. Skip any that won’t help.

A deployed version would offer only checks implemented and reviewed in Kiln for that frame and parser.
Gather would send a check identifier, never executable code, a command, a byte range or an arbitrary path.
Kiln would operate only on the already captured bytes for that attempt. It would preview the bounded answer
before sending. A parser that cannot establish a fact returns **unknown**. If the copy is gone, leave it out.
Never ask someone to repeat an install to answer a support question.

If maintainers need to group reports across builds, the owner can approve the checksum of just `boot.img`.
It can link two reports to the same image. If reproducing the bug requires the actual bytes, request the
image directly and explain why. Check the original file against the current attempt’s verified metadata
again before sending. If it changed or came from a different run, stop. A binary cannot be redacted. Keep
the rest of the backup local in all cases.

## Delivery and privacy

- Keep [public issue reporting](../../../kiln/apps/kiln/src/report/ProblemDialog.tsx) separate. Never attach a
  file to a public issue or fall back to a public post. Leave the [live progress protocol](../../../kiln/apps/kiln/src/report/progress-rules.mjs)
  unchanged. A report grants no device access.
- Show the recipient, exact text, optional note and contact, file size and expiry before sending. Exclude raw
  exceptions, logs, network settings, identifiers, private paths and unrelated partition hashes. In the demo
  the owner can inspect a fictional checksum or simulate consenting to one unredacted file.
- A delivery needs a server-confirmed receipt. Check status after a lost reply. Resume only the same approved
  transfer. A cancellation discards partial data and clears image permission. An unfinished file stays
  inaccessible. No action on a submission changes an owner’s local copy.
- Enforce access on the server for the submitting owner and signed-in maintainers. A public link or receipt
  number cannot grant access. [Room files](../../../gather/README.md#who-can-do-what) have different readers,
  including a paired agent. Use a separate inbox with no observers, agent access or automatic archive. Reuse
  [upload checks](../../../gather/worker/src/artifacts.mjs) for size, integrity and type.
- Delete the report, attachments and replies 24 hours after the **first** receipt, even if opened or extended
  with another delivery. Allow early deletion, enforce expiry on access and clean up partial uploads on the
  server. Disclose that deletion cannot recall a copy someone already downloaded. Limit anonymous uploads and
  request rates. The demo simulates these outcomes in memory.
