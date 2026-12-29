# Send a stopped install to Gather

**Design proposal.** Try the [interactive prototype](handoff.html) in a browser. It uses sample data. It never opens
a device, reads a backup or sends a report.

An owner should be able to keep their own recovery copy and get a private receipt for exactly what they chose to
send. A maintainer can look later. Nobody has to arrange a call or open a room.

## Try the handoff

Open the [mockup](handoff.html) locally. Select **Choose what to send**, leave just the error checked and select
**Send privately**. Switch to **Maintainer in Gather**, open the report and ask for the boot image. Return to
**Owner in Kiln** to see how the owner can review the request or leave the file out.

Use **Go to** to try an unavailable backup, a dropped connection or an expired report. These are separate examples.
The controls reset the sample each time. Use fictional text in the note and contact fields.

## Why these three choices

On the [NSPanel Pro Gen 2 running 4.10.0](../../../frames/sonoff-nspanel-pro-gen2/research/hardware.md), Kiln had
already saved a backup. It stopped before writing the boot partition and put the original loader back. The owner had
to relay several different kinds of evidence.

| What the owner can share | What a maintainer learns                                                                                     | What stays local                                                        |
| ------------------------ | ------------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------- |
| Error summary            | Where the install stopped, what Kiln could confirm about writes and recovery, and which check failed         | Full log, arbitrary exception text, setup answers and browser history   |
| Checksums                | Whether two allowed files have the same contents, without transferring their bytes                           | File contents, local paths, private identifiers and excluded partitions |
| Original `boot.img`      | What Kiln encountered in the image. In this case it revealed a second incompatibility in the splash artwork. | The rest of the backup, including recovery data                         |

To compare the proposed screen with today's installer, open `/sonoff-nspanel-pro-gen2?demo=error-loader-put-back` in
a [Kiln demo build](../../../kiln/apps/kiln/README.md). The demo reproduces the restored loader message. The
proposed flow also assumes a verified backup is available.

An error alone can be enough to suggest a next step. A checksum can match a known file, but can't explain an
unfamiliar layout. An image is the most sensitive choice. Give each its own control. Start with the error summary
only and allow checksum-only reports. Never silently add a file to a report.

## What the owner needs to see

1. **The state of the panel comes first.** Use the
   [wizard's recovery assessment](../../../kiln/apps/kiln/src/wizard/truth.ts). A confirmed loader restoration and
   an uncertain write need different wording. Keep backup download, recovery guidance and Undo reachable. Reporting
   never starts a retry.
2. **Review locally.** Show the intended recipients, frame, selected fields, sizes and expiry before sending. Allow
   the owner to remove any optional item. Explain that a binary can't be redacted. Identify a boot image by its role
   in the current backup. A filename alone cannot establish that it came from this install.
3. **Send once.** Show progress and let the owner cancel. Show a receipt only after Gather confirms the selected
   items. If the reply is lost, check the submission's status before retrying. Never ask the owner to repeat the
   install to retry an upload.
4. **Keep the recovery copy.** Sending, canceling, expiry and deleting a report must leave the local backup alone. A
   receipt can help a maintainer find the report. Knowing its reference must never grant download access.

## What would have to change to ship it

- Kiln's [public problem report](../../../kiln/apps/kiln/src/report/ProblemDialog.tsx) opens a GitHub issue. Keep
  that choice separate. Never attach these files to an issue or fall back to a public post.
- Only the owner can initiate a transfer. Maintainers can reply or request a specific item, but the owner must
  review and send it separately. Keep the existing
  [live progress protocol](../../../kiln/apps/kiln/src/report/progress-rules.mjs) unchanged. A report grants no
  control of the device.
- Use only data already saved by [this wizard run](../../../kiln/apps/kiln/src/wizard/session.ts). A missing or
  stale backup, a checkpoint, a modified boot image or an unverified read must not be offered as a verified
  original. Check the selected file against its metadata again before sending. If it changed, stop and ask the owner
  to review the remaining choices.
- Gate access on the server. [Room files](../../../gather/README.md#who-can-do-what) are visible to a paired agent.
  A private inbox needs separate access rules for the submitting owner and signed-in maintainers. No observers,
  agent access, public links or automatic archive. Use the existing
  [upload checks](../../../gather/worker/src/artifacts.mjs) for size, integrity and file type as a baseline. Never
  forward arbitrary logs, device identifiers or vbmeta hashes.
- Expire submissions 24 hours after receipt even if opened, clean up incomplete transfers, and let the owner delete
  early. Say plainly that deleting the server copy cannot recall a copy someone already downloaded. Bound upload
  sizes and request rates before accepting anonymous reports.

## Review cases

- The owner sends just the error, just checksums, or a separately approved image. The receipt and the maintainer's
  view agree with the preview.
- No verified backup exists. The owner can still send an error without connecting the panel again.
- The owner changes their mind or the connection drops. No incomplete report appears in the inbox and no second
  upload starts on its own.
- A maintainer opens the report later, sees its source and expiry, and can distinguish receipt from successful
  installation. A follow-up upload inherits the original expiry. The server must enforce it even if the owner closes
  the tab.
