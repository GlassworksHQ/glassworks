---
topic: install
evidence: untested
---

# Going back after installing twice: which restore point holds lululemon's own system?

**Status (2026-12-30): untested on a real Mirror.** After a second in-place install, Kiln goes back with the restore point that
holds lululemon's own `services.jar`. It passes on the simulated Mirror. The byte check below ran on a made-up jar, not yet on the
real stock 1.24.0 one.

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

1. **Every version of the patch** (2026-12-30, verified on a made-up jar, untested on the real one). Each version's own patcher and
   helpers changed the jar for one key; today's Kiln then compared the result with the original.

   | Patch | What it changes | Recognized |
   |---|---|---|
   | #827 | which adb key gets in, Device Owner | yes |
   | #864 | also turns stock's hotspot off | yes |
   | #919 to today (also after #1463 and #1668) | also USB debugging for the app, time zone and clock | yes |

   The same after a second install by today's Kiln over each of them. One changed byte is refused, in the code or in the padding.
2. **A patch from a later Kiln, which this one doesn't know** (2026-12-30, verified on the simulated Mirror): refused with nothing
   written. With that install's ZIP, Kiln knows what was written and goes back with the original.
3. **The way back on the simulated Mirror** (2026-12-30, untested on hardware), `kiln/apps/kiln/test/mirror-in-place.test.tsx`: two
   installs from one computer and from two, over USB and by hand; stock again, an update and a new install; a second install that
   stops at each write; a full browser; only a changed, unknown or damaged restore point.

## Result

| Claim | Evidence |
|---|---|
| The restore point with lululemon's own file is used, however many came later | `verified` on the simulated Mirror; `untested` on a real one |
| An install from another computer is recognized, for every version of the patch | `verified` on a made-up jar; `untested` on the real 1.24.0 one |
| A restore point is never replaced or deleted, also when the browser is full | `verified` with a simulated browser database |
| lululemon's system starts, with its setup hotspot | `untested` |

## How to reproduce

It writes storage: two installs and a restore, each with fresh app data. About an hour and a half. It needs a Mirror on lululemon's
own system and two computers (or two browser profiles).

1. **Install** Glassworks in place from computer A. Keep its restore point ZIP in two places. *See:* no note about the original system.
2. **Install again** from computer B. *See:* "This isn't the original system" on the restore point page. Keep that ZIP too.
3. **Try to go back on computer B** without the first ZIP: open *Restore the original system*. *See:* Kiln asks for the ZIP from the
   first install, and both restart buttons are off. Close the page.
4. **Go back on computer A**: *Restore the original system*, then *Restart over USB*. *See:* "Restore point found". In the technical
   log: `services.jar on the Mirror is what a later install wrote over the same original: the restore point fits`. If Kiln refuses
   instead, nothing is written: copy the log and stop.
5. **Connect and restore**, and wait up to 15 minutes. *See:* lululemon's first setup screen, and a Wi-Fi network named `mirror-…` on
   a phone (don't write its full name down: it holds the serial).

To undo it, install Glassworks again.

## Recovery and handback

The bootloader can't read a partition back, so everything is checked before the first write (`kiln-core/src/restore.ts`). A stop
partway leaves the Mirror in fastboot, or reachable there with **VOL−**; the same page goes on where it stopped. Actual startup:
untested.

## Open questions

- The byte check on the real 1.24.0 `services.jar`: `isPatchedFrom` with a stock copy and one an install changed.
- If the first install left the boot animation alone and a later one changed it, the first restore point can't put it back. Kiln
  says so in its log; the Mirror then starts lululemon's system with Glassworks' boot animation.
