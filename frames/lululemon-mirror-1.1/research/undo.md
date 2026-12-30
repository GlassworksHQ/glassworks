---
topic: boot
evidence: untested
---

# lululemon Studio Mirror 1.1: does Undo bring back a Mirror that starts?

**Status (2026-12-30): untested on a real Mirror.** Kiln's Undo was changed on this date. It now keeps and erases the start
of the app storage first, then restores the U-Boot environment, then `boot_b`, and has the eMMC write each step out before
the next. It passes on a simulated Mirror that runs the RAM helper's real script and loses power at every step. Nobody has
run it on a real one yet.

Device: NXP i.MX8M Mini board (`mirror_v1_1`), stock Android 10. Tools: Kiln, Vitest, bash, toybox 0.8.0 as in Android 10.
Starting state: Glassworks installed by Kiln, a backup from before that install, `A53_UART` and USB connected.

## Question

Undo put `boot_b` back and then cleared the U-Boot environment. Does the Mirror's own system start after that?

## How we got here

Reading the installer against [hardware.md](hardware.md) gave two problems, and neither needs a fault in Kiln to show up:

1. **The storage belongs to the other key store.** Glassworks starts Android with `androidboot.keystore=software`, and the
   install empties `userdata` so Android sets it up with those keys. Stock U-Boot starts Android with the hardware key
   store (Trusty), which can't open that storage. Android then writes `boot-recovery` to `misc` and waits in recovery
   (run 2 in hardware.md ended there on a real Mirror, when Trusty rejected the keys of the storage it found).
2. **The order left a gap.** With `boot_b` back but the environment still Glassworks', U-Boot starts a stock `boot_b` using
   the patched image's sizes. A power cut there left a Mirror that starts nothing.

Android sets storage up fresh only when its first 4 KiB is all zero (`formattable` in the stock `fstab`). So the storage has
to be empty before the environment changes. The patched Android starts on empty storage too: that is the state right after an
install, before Kiln adds the app. This gives the order.

| Undo stopped | U-Boot starts | App storage | What you see |
|---|---|---|---|
| before the erase | patched Android (`boot_b`) | Glassworks' | Glassworks, as before |
| after the first 4 KiB, or after all 4 MiB | patched Android (`boot_b`) | empty | the Mirror's own launcher, without Glassworks. **Undo isn't finished** |
| after `uboot_env` | stock Android (`boot_a`) | empty | the Mirror's own first setup |
| after `boot_b` | stock Android (`boot_a`) | empty | the same |
| inside the first 4 KiB | patched Android (`boot_b`) | neither | probably a restart loop |

The second row looks like a finished Undo and isn't: only Kiln's last page says that it is. Run Undo again from there. (The
patched boot image's own script turns five of the Mirror's background apps off again there, never the launcher. That goes into
the same storage, so the next Undo clears it.)

The last row is one 4 KiB write to the eMMC. Android can't open that storage, asks for recovery in `misc` and restarts, and
Glassworks' start command doesn't look at `misc`, so it probably goes round. U-Boot still answers over `A53_UART`. The way
out: [clear the request](#clear-a-waiting-request) it left in `misc`, then run Undo again **without starting the Mirror in
between**. Every start asks for recovery again after about 20 seconds.

A Mirror that ran Kiln's Undo from before 2026-12-30 can be in the same circle: its environment is stock, its storage still
Glassworks'. The way out is the same.

## What Undo reads and writes, in order

Kiln never uses Glassworks' own adb for this. The erase takes the app and all its settings along, so there is no *Remove
Glassworks* step, and until every check below has passed, nothing on the Mirror has changed.

That works because everything that turned the Mirror's apps off is in `/data`, which Android formats anew (read, 2026-12-30):
- which apps are off, in `/data/system/users/0/package-restrictions.xml` (AOSP `android-10.0.0_r1`, `pm/Settings.java`);
- the Magisk module that hides `co.mirror.elevator`, in `/data/adb/modules`.

In `/metadata`, Magisk v31.1 makes a folder of its own (`native/src/core/mount.rs`). None of our modules puts anything in it,
and the stock system starts without Magisk. `boot_b`, with our scripts in it, is written back and isn't what stock U-Boot starts.

1. Reads the partition sizes and `vbmeta_a`. The backup has to have `uboot_env` and `boot_b` in exactly the right sizes, neither
   may be Glassworks' own, and its `vbmeta_a` has to equal the Mirror's (the same firmware).
2. Reads `misc`. If a request is waiting there, or `misc` can't be read, Undo stops.
3. Checks in the helper that `/data` is in RAM (`/dev/block/ram0`) and that nothing has `userdata` mounted, before 4 and again
   before 6.
4. Reads the first 4 MiB of `userdata`, checks them against the helper's SHA-256, and keeps them in this browser next to the
   backups, read back. Kiln shows this as "Saving a copy". They can hold personal data (we haven't looked at what is readable
   in them), so they are never offered as a backup, sent or put in a report, and nothing writes them back by itself. A new
   copy takes the place of the earlier ones only when it is whole. If its file system header is already zeroed (an erase that
   stopped partway, and Undo again), Kiln keeps both. It says before Undo that it keeps a copy, and the last page and the
   Undo page can delete all of them.
5. Tries a flushed write on a file in RAM.
6. **Writes** `userdata`, bytes 0–4095: zeros, flushed.
7. **Writes** `userdata`, bytes 0–4 MiB: zeros, flushed, read back from the eMMC and compared by SHA-256.
8. **Writes** `uboot_env`, 4 KiB at `0x400000`, from the backup (blank on a stock Mirror), read back whole, flushed.
9. **Writes** `boot_b` from the backup, read back whole, flushed.
10. Restarts.

`boot0`, `boot1`, `boot_a`, `dtbo_a`, `vbmeta_a`, `misc` and `super` are never written.

The install's own steps for emptying `userdata` and writing `uboot_env` and `boot_b` have run on a real Mirror, so they stay as
they are. Once a real Undo has shown that the new ones work, the install should flush its writes the same way.

## The flush

`sync` and `blockdev --flushbufs` hand the data to the eMMC, but don't tell it to write out its own cache, and toybox's `sync`
always answers 0. `dd conv=fsync` does both. What we know about it (2026-12-30):

- **Read:** Android 10's `dd` is toybox 0.8.0 (`toys/pending/dd.c`, the same file in AOSP `android-10.0.0_r1` and `_r41`,
  SHA-256 `d8270ccf…`). It takes `conv=notrunc,fsync`, exits with an error when the flush fails, and refuses an option it
  doesn't know before it opens the target.
- **Verified off-device:** that toybox, built from the `android-10.0.0_r1` source, does all of this, and flushes without writing a
  byte with `if=/dev/null`. The simulated Mirror passes with it too.
- **Verified on another Android 10 panel:** the S1 wrote its boot partition with `dd conv=fsync`
  ([loader-keys-upgrade.md](../../aqara-s1-plus/research/loader-keys-upgrade.md)).
- **Against it:** PR #5005 calls `conv=fsync` "toybox-incompatible", without a log. Nobody has looked at this Mirror's own
  `dd`. If it doesn't take the option, step 5 fails and Undo stops with nothing written.
- **Read:** Linux 5.4 passes the flush on to the eMMC only if the card reports reliable writes (`drivers/mmc/core/block.c`).
  The helper reads `/sys/block/mmcblk2/queue/write_cache` and Kiln logs it: `write back` means it does.

## Clear a waiting request

Kiln stops Undo when `misc` holds a request for recovery, because the Mirror's own system would follow it and wait in recovery.
Glassworks' start doesn't look at `misc`, so a Mirror with Glassworks can carry one unnoticed. Kiln never writes `misc`.
[`tools/uart-booti-test.html`](../tools/uart-booti-test.html) can clear it. Clearing the same bytes by hand worked on a real
Mirror on 2026-12-12 ([hardware.md](hardware.md)); we have no record of a run with the tool's own button.

1. Download the file and open it in desktop Chrome or Edge. Connect the 1.8 V serial adapter to `A53_UART`.
2. Unplug the Mirror. Click **Connect Serial**, then **Catch U-Boot (power on now)**, and plug it in.
3. Click **Inspect misc BCB (Read-Only)**. It reads and changes nothing.
   - *No boot-recovery BCB*: nothing to clear. If Kiln still names a request, stop and ask for help.
   - *boot-recovery found in misc*: go on.
4. Click **Clear boot-recovery BCB**. It checks once more that the request is there, clears only bytes
   `0x000–0x3FF`, and reads them back. The slot data at `0x800` stays as it is.
5. The Mirror stays at `u-boot=>`. **Don't unplug, restart or start it**: a system that can't open its storage puts the request
   back about 20 seconds after it starts. Click **Disconnect**, then run Undo in Kiln right away and pick the same serial
   adapter. Kiln takes over from `u-boot=>`, so skip the step that powers the Mirror on.

If you stop anywhere before step 4, the Mirror also waits at `u-boot=>`. Nothing has changed: click **Disconnect**, unplug it
and plug it in again.

## What we tried

1. **Undo on a simulated Mirror** (2026-12-30, untested on hardware): `installer/test/undo.test.ts` runs the helper's own
   script over files. A write counts as kept only after a real flush. The power goes after each write, flush and `sync`, and the
   eMMC then keeps all, none, half or only the last of what nobody flushed. The Mirror starts every time, except after half of the
   first 4 KiB. From every state left, another Undo ends with the stock system. Without the flushes the same test finds a
   Mirror that waits in recovery. After a cleared request it also starts the Mirror once before Undo: the request comes back
   and Undo stops again.
2. **The same with Kiln's whole wizard** (2026-12-30, untested on hardware): `kiln/apps/kiln/test/faults`, cut at every adb
   command. Without the erase, or with `boot_b` first, this sweep fails.
3. **The tool's own page over a simulated U-Boot** (2026-12-30, untested on hardware):
   `kiln/apps/kiln/test/mirror11-serial-tool.test.ts` clears a request with the page's buttons, checks that no start command goes
   out, and has Kiln's Connect take over on the same port.

The simulation knows only what this page says about keys, storage and the eMMC. It can't show that Android 10 on this board really
sets the storage up again with Trusty's keys.

## Recovery and handback

- Running Undo again is possible from every row of the table: the RAM helper starts from `boot_a`, which nothing writes. If a
  request waits in `misc` by then, clear it first, and run Undo before the next start.
- If the Mirror stays black: U-Boot should still answer over `A53_UART`, because it starts from `boot0`, which Undo never
  writes. Then it is Undo again or installing again (last point). Neither has been tried from a black screen.
- While Undo runs, the RAM helper has started the Mirror's own system from memory, so its setup screen can show. That is not
  a finished Undo: only Kiln's last page is.
- Installing Glassworks again should also give a working Mirror (read, not tried): the install empties the storage itself,
  and its boot sets `androidboot.force_normal_boot=1`, so it shouldn't follow a request in `misc`.

## Open questions

- Does the stock system start by itself after Undo, and how long does its first start take?
- Does this Mirror's `dd` take `conv=fsync`, and does its eMMC get the flush (`write back`)?
- Does a real Mirror with Glassworks have a request waiting in `misc`, and with which arguments?
- Does the stock system mind Magisk's empty folder in `/metadata`? Nothing we read says so.
