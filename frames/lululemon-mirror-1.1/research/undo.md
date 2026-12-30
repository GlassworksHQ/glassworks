---
topic: boot
evidence: untested
---

# lululemon Studio Mirror 1.1: does Undo bring back a Mirror that starts?

**Status (2026-12-30): untested on a real Mirror.** Kiln's Undo was changed on this date. It now erases the app storage
first, then restores the U-Boot environment, then `boot_b`. It passes on a simulated Mirror that runs the RAM helper's
real script and loses power at every write. Nobody has run it on a real one yet.

Device: NXP i.MX8M Mini board (`mirror_v1_1`), stock Android 10. Tools: Kiln, Vitest, bash.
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
to be empty before the environment changes, and Glassworks also starts on empty storage: that is the state right after an
install. This gives the order.

| Undo stopped | U-Boot starts | App storage | Result |
|---|---|---|---|
| before the erase | Glassworks (`boot_b`) | Glassworks' | Glassworks, as before |
| after the first 4 KiB, or after all 4 MiB | Glassworks (`boot_b`) | empty | Glassworks, set up fresh |
| after `uboot_env` | stock (`boot_a`) | empty | the Mirror's own system, set up fresh |
| after `boot_b` | stock (`boot_a`) | empty | the same |
| inside the first 4 KiB | Glassworks (`boot_b`) | neither | may wait in recovery; running Undo again fixes it |

## What Undo writes, in order

1. `userdata`, bytes 0–4095: zeros, flushed on their own.
2. `userdata`, bytes 0–4 MiB: zeros, read back from the eMMC and compared by SHA-256.
3. `uboot_env`, 4 KiB at `0x400000`: from the backup (blank on a stock Mirror), read back whole.
4. `boot_b`: from the backup, read back whole.
5. Restart.

Before the first write, Kiln checks that the backup has `uboot_env` and `boot_b` in exactly the right sizes, that neither is
Glassworks' own, and that its `vbmeta_a` equals the Mirror's (the same firmware). The helper checks that `/data` is in RAM
(`/dev/block/ram0`) and that nothing has `userdata` mounted. `boot0`, `boot1`, `boot_a`, `dtbo_a`, `vbmeta_a`, `misc` and
`super` are never written.

The install has its own step for emptying the storage. It has run on a real Mirror, so it stays as it is. Once a real Undo has
shown that the new step works, the install should take it too.

## What we tried

1. **Undo on a simulated Mirror** (2026-12-30, untested on hardware): `installer/test/undo.test.ts` runs the helper's own
   script with bash over files. The power goes before, during and after each of the four writes, each read-back fails once,
   and the USB cable goes before the restart. Each time the simulated boot chain starts the Mirror, except inside the first
   4 KiB, and a second Undo always ends with the stock system.
2. **The same with Kiln's whole wizard** (2026-12-30, untested on hardware): `kiln/apps/kiln/test/faults`, cut at every adb
   command. Without the erase, or with `boot_b` first, this sweep fails.

The simulation knows only what this page says about keys and storage. It can't show that Android 10 on this board really sets
the storage up again with Trusty's keys.

## Recovery and handback

- Running Undo again is always possible: the RAM helper starts from `boot_a`, which nothing writes.
- Installing Glassworks again should also give a working Mirror (read, not tried): the install empties the storage itself,
  and its boot sets `androidboot.force_normal_boot=1`, so it shouldn't follow a request in `misc`.
- If a `boot-recovery` request was waiting in `misc` before Undo, the stock system goes to recovery. Kiln reads the request,
  logs it with its arguments and shows it on Done, and writes nothing. Clearing bytes `0x000–0x3FF` helped once by hand
  (hardware.md), but there are no written steps for it yet.

## Open questions

- Does the stock system start by itself after Undo, and how long does its first start take?
- Which arguments does the request in `misc` have on a real Mirror? Kiln can clear it once we know.
- Does Glassworks leave anything in `/metadata` that the stock system minds?
