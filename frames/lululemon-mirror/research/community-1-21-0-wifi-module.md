---
topic: wifi
evidence: read
---

# Wi-Fi module on a stock 1.21.0 Mirror: a fourth kernel build, and a module that fails silently

**Status (2026-12-11): read, from one community bring-up report.** An owner rebuilt Android 6.0.1
on a stock `1.21.0` unit, kept the stock boot image and kernel, and got Wi-Fi working after
rebuilding `pronto_wlan.ko` for that kernel. We ran nothing. Their kernel is a build our notes
didn't have, which matters for option C ([option-c.md](option-c.md)) and leaves one open question
for option A.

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
   - With the reference `pronto_wlan.ko`, built for `-perf-gf46dad5260f`, there was **no `wlan0`**.
   - A module rebuilt with `CONFIG_LOCALVERSION=-perf-ga517f00fb8b` and a repaired vermagic loaded
     with no symbol-version complaint, registered `wlan0` and reached the internet.
   - One copy through OrbStack's virtiofs came out **one byte short**. That module failed to load
     and left **no line in `dmesg`**. They caught it only by comparing the byte count and hash at the
     destination with the source.
   - `/proc/config.gz` was readable on this kernel.
   - They did not isolate whether the suffix change alone fixed Wi-Fi.

## Result

| Claim | Evidence | Grade |
|---|---|---|
| Stock `1.21.0` units can run kernel `-perf-ga517f00fb8b` | Discussion #1807, one unit | read, 2026-12-11 |
| Kernel builds seen so far: `gf46dad5260f` (our dev unit), `g4869d64961b` (stock `1.24.0`), `g87fe01fd365` (shihanqu's module), `ga517f00fb8b` (`1.21.0`) | [mirror-root.md](mirror-root.md) §4, [stock-firmware-probe.md](stock-firmware-probe.md) §3, [community-root-and-network-adb.md](community-root-and-network-adb.md), #1807 | mixed: two verified, two read |
| Our own system on the stock boot image runs display, audio, camera preview, adb and Wi-Fi | #1807 (built from the same community pipeline option C reads) | read, 2026-12-11 |
| A truncated `.ko` can fail without any `dmesg` line | #1807 | read, 2026-12-11 |
| The `-perf-g…` suffix is what blocked the reference module | Not shown. Under `CONFIG_MODVERSIONS=y`, Linux 3.10's `same_magic()` skips the release ([stock-firmware-probe.md](stock-firmware-probe.md) §3), so a symbol CRC mismatch or the truncated copy could explain the first failure just as well | untested |
| The `ga517f00fb8b` kernel's symbol CRCs match the other three | Nobody has compared them | untested |

## What this means for us

- **Option C (research only, [#334](https://github.com/GlassworksHQ/glassworks/issues/334)).** The
  plan's connect step checks the fingerprint, board and space, but not the kernel. When this is
  built, Kiln should record `/proc/version` on connect, carry over the `pronto_wlan.ko` the Mirror is
  loading today rather than a module we build, and confirm Wi-Fi actually joins after the first boot
  before calling the install done. Wi-Fi works under option A, so the running module is proven on
  that exact kernel. Pulling it off the unit also means we never ship the module, which is
  `Dual BSD/GPL` (hard rule 3). The steps are in [option-c.md](option-c.md) §4.
- **Byte checks.** No `wlan0` and a quiet `dmesg` doesn't prove a vermagic problem. Check the
  module's size and SHA-256 first. Every copy of a `.ko`, not only pushes to a device, gets a hash
  check.
- **Option A (shipping).** The image option A patches carries a module built for `gf46dad5260f`.
  Whether it loads on a `ga517f00fb8b` kernel is open: the report's first failure is consistent with
  a mismatch but doesn't prove one. A `1.21.0` owner running option A could answer it by reporting
  whether Wi-Fi comes up.

## Open questions

1. Do `ga517f00fb8b`'s symbol CRCs match `gf46dad5260f`'s? Diffing the `__versions` table of that
   unit's stock `pronto_wlan.ko` against ours would answer it without a kernel build.
2. Did every stock `1.21.0` unit ship the same kernel, or does the kernel vary within a version?
3. Does the option A image get Wi-Fi on a `ga517f00fb8b` kernel?
