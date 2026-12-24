---
topic: hardware
evidence: read
---

# Wi-Fi module on a stock 1.21.0 Mirror: a fourth kernel build, and a module that fails silently

**Status (2026-12-11): read, from one community bring-up report.** An owner rebuilt Android 6.0.1
on a stock `1.21.0` unit, kept the stock boot image and kernel, and got Wi-Fi working with a
`pronto_wlan.ko` built for that kernel. We ran nothing. Their kernel is a build our notes didn't
have, which matters for option C ([option-c.md](option-c.md)). The loader errors they saw back our
reading that only vermagic's flags and the symbol CRCs are checked. Their working module's
`module_layout`, `printk` and `__kmalloc` CRCs match ours, so option A on `1.21.0` very likely
gets Wi-Fi, but nobody has booted it there yet.

Every command, log line and value here is the owner's, quoted from the discussion. We didn't run
anything and hold no logs of our own, so this note has no "How to reproduce" section.

Device: one lululemon Mirror, board label `MIR63A0-00-P1 / PCA#500240 RevP18`, stock `1.21.0`,
proto `0.0.29` (the owner's report). Tools: Onemoremichael's build pipeline with the `RSB4760`
vendor tree; OrbStack for their copies.

## Question

Option C keeps the Mirror's own signed boot image and kernel, and puts our `system` beside it. The
Wi-Fi driver is a loadable module in `system` (`/system/lib/modules/pronto/pronto_wlan.ko`), so it
has to load on whatever kernel that unit shipped with. How many kernels are out there, and what goes
wrong when the module doesn't match?

## What we read

1. **Bring-up report**, [GlassworksHQ/glassworks discussion #1807](https://github.com/GlassworksHQ/glassworks/discussions/1807)
   (2026-12-09, verified by the owner on their unit). Read 2026-12-11. Their board report is
   [Onemoremichael/lulu-mirror-software-only#20](https://github.com/Onemoremichael/lulu-mirror-software-only/issues/20).
   - The rebuilt `system` and `userdata` ran under the **stock boot image and kernel**. Display,
     userdata, speakers, live camera preview and USB adb passed their checks. After reassembly and a
     cold boot, Mirror Home 2.2.0 started as HOME, Wi-Fi rejoined and the dashboard loaded.
   - The kernel was `3.10.49-perf-ga517f00fb8b`, built 2022-01-27.
   - The first boot had **no `wlan0`** because Wi-Fi was off in the fresh userdata, so the framework
     never tried to load the reference module (built for `-perf-gf46dad5260f`). They spotted the
     different suffix offline. **No kernel ever rejected that module** (owner's follow-up,
     2026-12-11).
   - A module whose vermagic had its flags cut off was refused, and the framework retried about ten
     times, five seconds apart:
     `wlan: version magic '3.10.49-perf-ga517f00fb8b' should be '3.10.49-perf-ga517f00fb8b SMP preempt mod_unload modversions aarch64'`.
   - A module built from the reference source with `CONFIG_LOCALVERSION=-perf-ga517f00fb8b` and its
     full vermagic logged `wlan: loading driver v3.0.10.085` then `wlan: driver loaded`. Its imported
     symbol CRCs passed, `wlan0` and `p2p0` registered, it reached the internet, and Wi-Fi rejoined
     after a cold boot.
   - One copy through OrbStack's virtiofs came out **one byte short**. That module failed to load
     and left **no line in `dmesg`**. They caught it only by comparing the byte count and hash at the
     destination with the source.
   - `/proc/config.gz` was readable on this kernel.
   - They never booted the Glass Panes image on this unit, and had no adb on stock `1.21.0`, so the
     stock module wasn't read.
   - The working module's `__versions` section imports `module_layout=0xa5b7f7dd`,
     `printk=0x27e1a049` and `__kmalloc=0xd2b09ce5`. Those passed this kernel's check, and they
     are the same three values as `gf46dad5260f` and `g4869d64961b`. The remaining imports weren't
     compared (owner's second follow-up, 2026-12-11).

## Result

| Claim | Evidence | Grade |
|---|---|---|
| Stock `1.21.0` units can run kernel `-perf-ga517f00fb8b` | Discussion #1807, one unit | read, 2026-12-11 |
| Kernel builds seen so far: `gf46dad5260f` (our dev unit), `g4869d64961b` (stock `1.24.0`), `g87fe01fd365` (shihanqu's module), `ga517f00fb8b` (`1.21.0`) | [mirror-root.md](mirror-root.md) §4, [stock-firmware-probe.md](stock-firmware-probe.md) §3, [community-root-and-network-adb.md](community-root-and-network-adb.md), #1807 | mixed: two verified, two read |
| Our own system on the stock boot image runs display, audio, camera preview, adb and Wi-Fi | #1807 (built from the same community pipeline option C reads) | read, 2026-12-11 |
| A truncated `.ko` can fail without any `dmesg` line | #1807 | read, 2026-12-11 |
| The `-perf-g…` suffix blocked the reference module | No. That module was never loaded on this kernel | read, 2026-12-11 (owner's follow-up) |
| The loader checks vermagic's flags (`SMP preempt mod_unload modversions aarch64`) and refuses a module without them | The `version magic … should be …` line above. Matches Linux 3.10's `same_magic()`, which skips the release under `CONFIG_MODVERSIONS=y` ([stock-firmware-probe.md](stock-firmware-probe.md) §3) | read, 2026-12-11 |
| The `ga517f00fb8b` kernel's symbol CRCs match `gf46dad5260f` and `g4869d64961b` | Three of them do (`module_layout`, `printk`, `__kmalloc`), read from a module that loaded on it; the rest weren't compared | read, 2026-12-11 |

## What this means for us

- **Option C (research only, [#334](https://github.com/GlassworksHQ/glassworks/issues/334)).** The
  plan's connect step checks the fingerprint, board and space, but not the kernel. When this is
  built, Kiln should record `/proc/version` on connect, check that Wi-Fi is up and stop before
  flashing if it isn't, carry over the `pronto_wlan.ko` the Mirror is loading today rather than a
  module we build, and confirm Wi-Fi actually joins after the first boot before calling the install
  done. When Wi-Fi is up, the running module is proven on that exact kernel. Pulling it off the unit also means we never ship the module, which is
  `Dual BSD/GPL` (hard rule 3). The steps are in [option-c.md](option-c.md) §4.
- **Byte checks.** No `wlan0` and a quiet `dmesg` doesn't prove a vermagic problem. Check the
  module's size and SHA-256 first. Every copy of a `.ko`, not only pushes to a device, gets a hash
  check.
- **Option A (shipping).** The image option A patches carries a module built for `gf46dad5260f`,
  with the full vermagic flags. Nothing in this report says it fails on `ga517f00fb8b`, and the
  three CRCs we can compare match. A `1.21.0` owner running option A would confirm it: Wi-Fi joins,
  or the loader logs `version magic` or `disagrees about version of symbol`.

## Open questions

1. Do all of `ga517f00fb8b`'s symbol CRCs match `gf46dad5260f`'s? Three do. A full diff of the
   working module's `__versions` against the Glass Panes module's would settle the rest.
2. Did every stock `1.21.0` unit ship the same kernel, or does the kernel vary within a version?
3. Does the option A image get Wi-Fi on a `ga517f00fb8b` kernel?
