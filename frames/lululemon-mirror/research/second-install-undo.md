---
topic: install
evidence: untested
---

# Going back after installing twice: which restore point holds lululemon's own system?

**Status (2026-12-30): untested on a real Mirror.** After a second in-place install, Kiln goes back with the restore point that
holds lululemon's own `services.jar`. It passes on the simulated Mirror, and the byte check below passes on a copy of the stock
1.24.0 file. Nobody has gone back this way on a real Mirror yet: [the steps](#test-it-on-a-real-mirror) are for you if you have one.

Device: lululemon Studio Mirror (MSM8916), stock software 1.24.0, Glassworks installed in place. Tools: the patcher in
[`installer/src/stock.ts`](../installer/src/stock.ts), Vitest, Android's `d8` 36.0.0.

## Question

Every in-place install saves a restore point of the blocks it is about to change. A second install saves one too, and by then
`services.jar` has Glassworks' changes. Kiln went back with the newest one, so lululemon's system didn't come back: its setup
hotspot stayed off, for one. How does Kiln tell the right one, also when the later install came from another computer?

## How we got here

- **Not by date or a new marker.** People already have restore points, and after going back to stock, an update and a new install,
  the oldest one is wrong. What is inside decides: the original still has a log line that every install replaces with the
  fingerprint of an adb key (`servicesJarOrigin`).
- **A file no restore point here knows.** The first computer never saw what a later install on another one wrote. The patch gives
  the same bytes for the same key, so Kiln patches both the saved original and the Mirror's file for one made-up key and compares
  every byte (`isPatchedFrom`). That key is never written.

## What we tried

1. **Every version of the patch** (2026-12-30, verified on a made-up jar and on a copy of the stock file; that copy stays out of
   this repo). Each version's own patcher and helpers changed the jar for one made-up key; today's Kiln then compared the result
   with the original.

   | Patch | What it changes | Recognized |
   |---|---|---|
   | #827 | which adb key gets in, Device Owner | yes |
   | #864 | also turns stock's hotspot off | yes |
   | #919 to today (also after #1463 and #1668) | also USB debugging for the app, time zone and clock | yes |

   The same after a second install by today's Kiln over each of them, and for the smaller patch of `tools/mirror`. One changed byte
   is refused: at 8 places in the jar (code, zip directory, another file, padding), and at 4 in the unpacked code, packed again with
   every checksum right.

   On the stock file the comparison takes about 3 seconds, so it runs in a worker: in Chromium the page never stood still for
   more than 28 ms, against 1.3 s without the worker.
2. **A patch from a later Kiln, which this one doesn't know** (2026-12-30, verified on the simulated Mirror): refused with nothing
   written. With that install's ZIP, Kiln knows what was written and goes back with the original.
3. **The way back on the simulated Mirror** (2026-12-30, untested on hardware), `kiln/apps/kiln/test/mirror-in-place.test.tsx`: two
   installs from one computer and from two, over USB and by hand; stock again, an update and a new install; a second install that
   stops at each write; a full browser; only a changed, unknown or damaged restore point.

## Result

| Claim | Evidence |
|---|---|
| The restore point with lululemon's own file is used, however many came later | `verified` on the simulated Mirror; `untested` on a real one |
| An install from another computer is recognized by its content, for every version of the patch | `verified` on a copy of the stock 1.24.0 file; `untested` on a real Mirror |
| A restore point is never replaced or deleted, also when the browser is full | `verified` with a simulated browser database |
| lululemon's system starts, with its setup hotspot | `untested` |

## Test it on a real Mirror

For anyone with an original lululemon Studio Mirror. You need no help from us along the way, and any result is useful.

**What it does to the Mirror:** it writes storage. Two installs and a restore, each with fresh app data, so accounts, Wi-Fi and
settings on it are gone. Kiln can't read the Mirror's system back after a restore, so it checks everything before it writes.
Nobody has done this on a real Mirror. Don't use one you can't do without.

**What you need**

- The Mirror on lululemon's own system 1.24.0, never changed by Glassworks. If Glassworks is on it already, stop here.
- About two and a half hours, mostly waiting.
- A Phillips screwdriver and a micro-USB data cable. The stand and the back cover come off and stay off until the end; Kiln shows how.
- A computer with Bluetooth and Chrome or Edge, and in it two browser profiles, called A and B here. They stand for two computers. On
  Windows and Linux, do the [USB step](../README.md#one-time-setup-for-your-computer) first.
- A phone, to look at Wi-Fi names.
- Two places to keep files, say the computer and a USB stick.

**Stop, change nothing and [ask for help](#if-something-is-different)** when a page says something other than *See*, or when the
Mirror shows the same dark screen or logo for 20 minutes. Leave it plugged in, and don't click *Try again* more than once.

1. **Install from profile A.** On Kiln's Mirror page choose *Glassworks on the stock software* and follow it to the end.
   *See:* on "Save a restore point", no note about the original system. Download its ZIP, name it `first.zip`, and keep it in both
   places. At the end Glassworks is on the Mirror.
   *Stop* if the page says "This isn't the original system": the Mirror was changed before, and this test can't say anything.
2. **Install again from profile B.** Two things differ: put the Mirror in fastboot with its button, as the Mirror doesn't let this
   profile in over USB, and at the copy step click *Use Bluetooth instead*, as lululemon's setup network is off by now. *See:* "This isn't the original system" on "Save a restore point". Download this
   ZIP too, and name it `second.zip`. At the end Glassworks is on the Mirror again.
3. **Ask profile B to go back, without the first ZIP.** Open *Restore the original system*. *See:* Kiln asks for the ZIP from the
   first install, and *Restart over USB* is off. Nothing was written. Close the page.
4. **Go back in profile A.** Open *Restore the original system*. *See:* "Restore point found". Pick `second.zip` in the field below
   it: it tells Kiln what profile B wrote. *See:* Kiln says that the ZIP is from a later install and that it restores the original.
   Click *Restart over USB*. *See:* "Check the restore point" for a few seconds, then the fastboot page.
   *Stop* if Kiln says it won't write this restore point. Nothing was written, and that is a result: copy its reason.
5. **Click *Connect and restore*,** then wait up to 15 minutes. *See:* lululemon's first setup screen, its own boot animation on the
   way there, and on the phone a Wi-Fi network whose name starts with `mirror-`. That network is the proof: it stays off as long as
   any Glassworks change is left in `services.jar`.
   Then switch the Mirror off and on once. *See:* the same screen again.

You're done: put the cover and the stand back on. To have Glassworks again, install it as in step 1.

**What to send:** for each step "as described", or what you saw instead; the minutes in step 5; and the *Technical log* of steps 4
and 5 as text. **Leave out** serial numbers, the rest of the `mirror-` network's name, your own Wi-Fi's name, addresses, and the ZIP
files: they hold parts of lululemon's software and data of your Mirror.

### If something is different

Ask in the pull request that brought this page, or on [Discord](https://discord.gg/hHpf77fBMj). Both are public, so leave out the
same things. Say which step, what the page says, and what the Mirror shows. While you wait:

- **The Mirror runs Glassworks:** nothing is broken. You can use it.
- **Its screen stays dark or it shows the logo again and again:** switch it off, hold **VOL−** and switch it on. It then waits in
  fastboot mode, a part that none of these steps writes. From there *Restore the original system* works with `first.zip`:
  choose *Use buttons instead*.
- **Kiln stopped while writing:** leave the Mirror plugged in. *Try again* writes everything once more from the start.

## Recovery and handback

The bootloader can't read a partition back, so everything is checked before the first write (`kiln-core/src/restore.ts`). A stop
partway leaves the Mirror in fastboot, or reachable there with **VOL−**; the same page goes on where it stopped. Actual startup:
untested.

## Open questions

- If the first install left the boot animation alone and a later one changed it, the first restore point can't put it back. Kiln
  says so in its log; the Mirror then starts lululemon's system with Glassworks' boot animation.
