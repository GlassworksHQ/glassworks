---
topic: hardware
evidence: verified
---

# Hardware: breaking open a stock Shelly Wall Display XL, from the box to a read-unlocked U-Boot

**Status (2026-11-30): working.** A real panel's identity, display, storage, exposed Android nodes
and GPT layout are all read and logged. Holding the external top bezel button on power-up drops
straight into Rockchip's RockUSB Loader — no case, no disassembly. Loader's reads over 32 MiB come
back filled with `0xCC`; a one-instruction patch to one of U-Boot's two on-flash copies removes
that cap, and the panel was booted on the patched copy, used to archive a byte-exact stock backup,
and restored to stock Copy A (verified byte-for-byte). In follow-up verification below, `boot` was
flashed with an `arm64-v8a` Magisk + boot-animation image (read-back verified, leaving the patched
`boot` installed on the dev unit; undo is `rkdeveloptool wl 51200 boot.img` from the stock backup);
nothing was written to `recovery`, `super`, or `userdata`.

Device: Shelly Wall Display XL (`SAWD-3A1XE10EU2`), codename **Blake**, Rockchip RK3566, stock
Android 11 (`Shelly/Blake/Blake:11/RD2A.211001.002/vBlake.7a04f24:user/release-keys`). Tools:
`rkdeveloptool` 1.3 (macOS) and a `pyusb` + `WinUSB` RockUSB client (Windows), `adb`, `fastboot`,
`dtc`, `llvm-mc`, [`tools/shelly-xl/recon.sh`](../../../tools/shelly-xl/recon.sh).

## Question

What is this panel, under the stock `cloud.shelly.stargate` launcher — its SoC, RAM, storage,
display, and which Android nodes a kiosk app could use? And is there a RAM-only, unsigned way to
reach code on it before Android boots, the way FEL does on the S1 — reachable without opening the
case, without a cold hardware short, and without any risk of bricking the panel?

## How we got here

The box ships with USB debugging already reachable: `ro.adb.secure=0` means `adbd` authorizes any
host key with no on-screen prompt, `ro.debuggable=0` and `ro.secure=1` otherwise look like a normal
`user` build, SELinux is `Permissive`, and `ro.boot.verifiedbootstate=orange` with
`ro.boot.flash.locked=0` says verified boot is present but not enforced, with the bootloader
unlocked. That's the S1's story all over again — a sealed-looking panel that is, underneath,
wide open. The first pass over `adb shell` (`tools/shelly-xl/recon.sh adb`) gave the hardware
identity, the display, the mounted partitions, and every exposed `/sys` and `/dev` node for free,
with no case opened.

Android-level access answers "what is this panel", but not "can we run our own code before Android
does". The S1's answer to that question was FEL, a mask-ROM USB mode with no authentication, no
button-free trigger, and nothing that touches flash until we tell it to. The Wall Display XL is
Rockchip, not Allwinner, so it doesn't have FEL — but RK3566 has the same shape of thing: a
boot-ROM **MaskROM** mode beneath everything, and a vendor **Loader** (RockUSB) stage that a
patched/unlocked U-Boot exposes once it's running. `fastboot` was the first thing we ruled out as
the way in: it enumerates, but it's stock AOSP fastboot with no partition read-back and no `fastboot
boot`, and `fastboot getvar all` is known to stall this panel's U-Boot outright (`recon.sh`'s
fastboot recon deliberately queries one variable at a time instead). So the question became how to
reach RockUSB without root and without opening the case.

It turned out there already *was* a button for it, just not a hidden PCB one: holding the panel's
**external top bezel button** while plugging in USB-C drops the panel straight into RockUSB Loader
mode (`2207:350a`), with zero ADB and zero disassembly needed. U-Boot's own embedded devicetree
confirms why — the only hardware key it knows about at all is `volumeup-key` on the SARADC, and
that's the physical button under the bezel. There's no separate fastboot key; the one key wired up
*is* the key that reaches Loader.

With cold, repeatable, no-disassembly access to Loader, the obvious next step was to try reading
the whole eMMC the way we read the whole S1 over FEL's `upload` extension. That's where we hit a
wall: `rid`/`rfi`/`rci`/`ppt` all answer fine, and reads below 32 MiB return real bytes, but any
read that crosses sector 65536 (32 MiB) comes back as **all `0xCC`**, with `status=0` — not an
error, just filler. This isn't a RockUSB protocol limit; it reads like a deliberate anti-dump guard
Shelly's own U-Boot build adds on top of stock RockUSB.

Two ways around a vendor U-Boot guard suggested themselves: drop *below* U-Boot into MaskROM, which
talks straight to the boot ROM and has no reason to carry the same guard, or find and patch the
guard itself. MaskROM first, since it's the more hardware-agnostic of the two and
`rkdeveloptool rd 3` claims to request exactly that — a *warm*, software-only re-entry into MaskROM,
no case needed. It failed identically on two machines, two different USB stacks (macOS
libusb/`rkdeveloptool` and Chrome WebUSB, across two different hubs), and a Windows box on a direct
root port with WinUSB — every attempt timed out re-enumerating the device right after the MaskROM
request. That rules out the obvious one-offs (a bad hub, something macOS- or WebUSB-specific) and
points at Shelly's own U-Boot wedging the USB controller when it's asked to reset into MaskROM.
We stopped there: the only remaining way into MaskROM is a *cold* one — shorting the eMMC clock
line on the PCB during power-on — and that means opening the case and risks exactly the kind of
permanent damage rule 1 exists to avoid, for a dump we don't strictly need, since the bezel button
already gets us a RAM-only entry point.

So, patch the guard. Rather than reversing it from nothing, the SPL — the chip's own first-stage
loader, which runs before U-Boot and so is itself unauthenticated and freely inspectable — gave the
shape of the fix away for free. Its FIT-image loader checks only a SHA-256 hash per sub-image, no
RSA signature, and on a bad magic or a bad hash it doesn't halt: it retries the **next copy** of
the same image at a fixed offset. `uboot.img`'s 4 MiB turned out to be exactly two 2 MiB FIT images,
Copy A then Copy B, byte-identical in a stock panel. That SPL fallback protects against corrupt
writes, bad FIT magic, and hash mismatches: if Copy A fails its magic or SHA-256 check, the SPL
falls through to the untouched Copy B automatically. (Note: a defective Copy A whose SHA-256 hash
*does* match will be accepted and executed by the SPL rather than falling back to Copy B, so any
Copy A patch must stay strictly minimal, verified offline against a real dump, and never alter
Loader entry; recovery from a valid-hash hang would require cold PCB MaskROM.) With that
understood, finding the actual 32 MiB guard
was a matter of searching U-Boot's own RockUSB read handler for a comparison against 65536 sectors
right before the real block read — and there it was, one conditional branch, with a sibling write
function nearby carrying no such check at all. One branch flipped from conditional to unconditional,
and one SHA-256 updated to match, is the entire patch: 36 bytes, in Copy A only.

## What we tried

1. **adb hardware + Android inventory** (2026-11-30, verified)
   ```
   $ tools/shelly-xl/recon.sh adb
   ro.product.model = Blake
   ro.product.brand = Shelly
   ro.board.platform = rk356x
   ro.build.fingerprint = Shelly/Blake/Blake:11/RD2A.211001.002/vBlake.7a04f24:user/release-keys
   ro.boot.verifiedbootstate = orange
   ro.boot.flash.locked = 0
   ro.adb.secure = 0
   Permissive
   Linux <redacted-hostname> 4.19.232 #66 SMP PREEMPT Wed Oct 15 09:55:57 Europe 2025 aarch64
   Physical size: 1280x800
   Physical density: 160
   ```
   Full output in `01-identity.txt`/`02-getprop.txt`/`03-cpu-mem-storage.txt`. The kernel's `uname -a`
   line embeds a hostname containing the panel's Wi-Fi MAC — redacted here and in every file this
   note quotes from. `Hardware: Rockchip RK3566 EVB2 LP4X V10 Board`, `Serial <redacted>` in
   `/proc/cpuinfo` — also redacted; never the real value in a commit or PR. Rules out needing a
   serial console for a basic inventory: `adb` alone gets the SoC, RAM, storage, display and stock
   build.

2. **USB power on a Mac over USB-A→USB-C** (2026-11-30, verified). Booting stock Android with the
   10.1" backlight on browns out a standard 0.5–1.5 A Mac USB port — the panel resets the moment the
   screen lights up. A USB-A→USB-C cable on a 5 V/3 A-capable powered USB chain holds steady; with
   the screen off (Loader/MaskROM), draw is only ~200–400 mA. Rules out a bad cable or a panel fault;
   it's a current budget problem specific to the backlight turning on.
   A person installing with Kiln hit the same restarts before the first boot finished (reported 2026-12-22), so Kiln's
   Connect step now names two ways out: a powered 5 V / 3 A USB hub, or the powered wall base with USB-C still connected.
   The USB-C port is meant for charging while the panel sits on its wall base (the maintainer's knowledge of the panel).
   All three Shelly Wall Displays (XL, X1i and X2i) work on their powered base with USB-C connected (the maintainer, who owns
   them, 2027-01-01), so Kiln names the base first. Curing the restarts that way is still **untested**.

3. **Exposed `/sys` and `/dev` nodes over adb** (2026-11-30, verified)
   ```
   $ tools/shelly-xl/recon.sh adb   # 06-hardware-nodes.txt
   -rw-rw-rw- 1 system system … /sys/class/strelay/relay1
   -rwxrwxrwx 1 system system … /sys/devices/platform/backlight/backlight/backlight/brightness
   crw-rw-rw- 1 system system 4, 69 … /dev/ttyS5
   crw-rw-r-- 1 input  system 13, 64 … /dev/input/event0   (… through event5)
   ```
   `cat /system/bin/rootcmd.sh` (`08-init-and-scripts.txt`) shows the LED/radar GPIOs the
   stock image exports at boot and chmods to `0666` (`value` files). Rules out needing root for
   the relay, backlight, input events or exported GPIO `value` files — all are world-accessible
   from a normal app's uid; a later audit of `Stargate.apk` in `super.img` also showed `/dev/ttyS5`
   is unused on `Blake` (used on the `Jenna` / X2i SKU instead).

4. **Input device inventory** (2026-11-30, verified)
   ```
   $ adb shell getevent -lp
   add device 1: /dev/input/event1   name: "jadard-touchscreen"   ABS_MT_POSITION_X: max 1280 …
   add device 2: /dev/input/event5   name: "relay detect"         KEY_F11 KEY_F12
   add device 4: /dev/input/event3   name: "adc-keys"              KEY_F1..KEY_F4
   add device 5: /dev/input/event4   name: "gpio_keys"             KEY_F5 KEY_F6
   add device 6: /dev/input/event0   name: "rk805 pwrkey"          KEY_F10
   ```
   Confirms a 10-point capacitive touchscreen at the panel's native `1280×800`, and that the
   external buttons and relay-detect line surface as ordinary function-key input events, not a
   vendor HAL.

5. **Fastboot recon, one variable at a time** (2026-11-30, verified)
   ```
   $ tools/shelly-xl/recon.sh fastboot
   product                      -> ...
   partition-size:boot          -> ...
   ```
   `fastboot getvar all` was not run — it's documented in `recon.sh` to stall this panel's U-Boot.
   Rules out stock fastboot as a partition-read path: there's no `fastboot boot` and no read-back
   extension here, unlike the S1's patched U-Boot.

6. **Cold entry into RockUSB Loader via the external bezel button** (2026-11-30, verified)
   ```
   $ tools/shelly-xl/recon.sh usb      # held while plugging in USB-C
   === rkdeveloptool ld ===
   DevNo=1  Vid=0x2207,Pid=0x350a,LocationID=...  Loader
   ```
   Confirmed on both macOS (`rkdeveloptool`) and Windows (`WinUSB` + `pyusb`). Rules out needing to
   open the case at all for a RAM-only bootloader session — the one physical step is holding the
   external button on power-up, the Wall Display XL's equivalent of the S1's FEL button, but with no
   disassembly required.

7. **Confirming the button in U-Boot's own devicetree** (2026-11-30, read). Extracted the `fdt`
   FIT sub-image from `uboot.img` (`data-position 0x1e4200`, `data-size 0x37cd`) and ran it through
   `dtc`:
   ```
   adc-keys {
       compatible = "adc-keys";
       io-channel-names = "buttons";
       volumeup-key {
           linux,code = <0x73>;              // KEY_VOLUMEUP
           press-threshold-microvolt = <0x09>;
       };
   };
   ```
   `volumeup-key` is the **only** key node in the whole devicetree — no separate fastboot key, no
   recovery key. Rules out a second hidden combo: the bezel button we already found *is* the one
   key U-Boot can see.

8. **Reading the low 32 MiB over RockUSB** (2026-11-30, verified)
   ```
   $ tools/shelly-xl/recon.sh rockusb --dump-low
   === ppt (partition table) ===
   00  00002000  security
   01  00004000  uboot
   ...
   14  00AEB000  userdata
   $ shasum -a 256 dumps/.../low32m/*.img
   28a34c4a697163c52aa64e77bc0bcd44302b6758398b046a52b9bf33dda5e119  uboot.img
   ```
   `gpt`, `security`, `uboot`, `trust`, `misc`, `dtbo`, `vbmeta`, and the first 7 MiB of `boot` all
   read clean. Gives the full GPT layout (below) with no partition-crossing read attempted yet.

9. **Finding the 32 MiB read wall** (2026-11-30, verified)
   ```
   $ rkdeveloptool rl 65536 16 probe_over32m.img   # LBA 65536 = exactly 32 MiB
   $ xxd -l 64 probe_over32m.img
   00000000: cccc cccc cccc cccc cccc cccc cccc cccc  ................
   $ rkdeveloptool rl 51200 14336 boot_head_7m.img # boot partition's own start, 7 MiB, < 32 MiB
   $ xxd -l 16 boot_head_7m.img
   00000000: 414e 4452 4f49 4421 08b0 e601 0080 0010  ANDROID!........
   ```
   Any read that starts at or crosses sector 65536 comes back `status=0`, filled with `0xCC`; a read
   entirely below it returns real bytes (here, `boot`'s own `ANDROID!` header). Rules out a flaky
   read or a flash-controller limit — it's a sector-indexed cutoff, exactly 32 MiB, independent of
   which partition the read starts in.

10. **Warm MaskROM re-entry — dead end** (2026-11-30, verified). From Loader:
    ```
    $ rkdeveloptool rd 3 && sleep 2 && rkdeveloptool ld
    ```
    On macOS: both `rkdeveloptool`/`libusb` and Chrome WebUSB timed out re-enumerating the device on
    the first `0x0471` control chunk, across two different hubs (an Anker VL822 and a GenesysLogic
    hub). On Windows, on a direct xHCI root port with a `WinUSB` driver bound to the device, the
    OS's own `SET_CONFIGURATION` call timed out (`STATUS_IO_TIMEOUT`, `0xC00000B5`, Device Manager
    Code 10). Four independent combinations of OS, USB stack and hub all failed the same way right
    after the MaskROM request, which rules out a hub fault, a macOS quirk, or a WebUSB-specific bug.
    It points at Shelly's own loader software wedging the USB controller when told to drop to
    MaskROM. Cold MaskROM (shorting the eMMC clock pin on the PCB at power-on) was not attempted —
    it needs the case open, and the bezel-button Loader path already gives RAM-only access with none
    of that risk.

11. **Locating the SPL's dual-copy fallback and U-Boot's read guard in disassembly** (2026-11-30,
    read). SPL (`idbloader-lba64.img`, 241,664 B) disassembled with `llvm-mc --triple=aarch64`
    around the FIT image loader:
    ```
    spl+0x323c: add  w27, w27, #1
    spl+0x3240: cmp  w27, #2
    spl+0x3244: b.ne #-92                 ; loop while w27 ∈ {0,1} — Copy A, then Copy B
    spl+0x3254: ldr  w0, [x28]            ; re-read FIT magic from the current copy
    spl+0x3268: b.eq #16                  ; bad magic -> fall through to the next copy
    spl+0x3370: cbnz w0, #-308            ; hash check failed -> fall through
    spl+0x338c: cbnz w0, #-336            ; second hash check failed -> fall through
    ```
    U-Boot's own RockUSB read path (`uboot_bin.bin`, the `uboot` FIT sub-image at
    `data-position 0x1000`, `data-size 0x135650`):
    ```
    ub+0x127d8: cmp  x4, #16, lsl #12     ; #16<<12 sectors = 65536 = 32 MiB
    ub+0x127dc: b.ls #40                  ; <= 32 MiB: branch down to the real read call
                                           ; (ub+0x12804, blk_dread) — else fall through to 0xCC fill
    ```
    and the write path at `ub+0x13e98` (`blk_dwrite`), reached with no comparison at all before it.
    Confirms the SPL's per-copy SHA-256-only check (no `CONFIG_SPL_FIT_SIGNATURE`, so no RSA), the
    non-bricking two-copy fallback, and that the 32 MiB cutoff is exactly one conditional branch,
    present only on reads.

12. **Patching Copy A only, offline, with a byte-diff proof before touching the panel**
    (2026-11-30, verified — dry run). Built both images from the same stock `uboot.img`:
    ```
    $ python3 make_patch.py
    uboot data-position = 0x1000
    uboot data-size     = 0x135650
    $ python3 verify.py
    total differing bytes: 35
      run: 0x18c..0x1ab    (32 bytes)   # FIT hash/value
      run: 0x137dc..0x137df (4 bytes)   # the branch word (1 byte is a no-op: 0x00 in both encodings)
    === per-image SHA-256 ===
      uboot   sha=768c1881... [MATCH] (updated)
      atf-1 … fdt   [MATCH]            # every other sub-image untouched and still verifies
    ALL CHECKS PASSED
    ```
    Confirms the patch changes exactly two regions totalling 36 bytes (35 of which change value) in
    Copy A, that every other FIT sub-image (ATF, OP-TEE, the board `fdt`) is untouched, and that the
    recomputed hash matches what the SPL will check.

13. **Live proof on the panel: patch, cold-boot, dump, restore** (2026-11-30, verified). Hashed both
    copies before touching anything, wrote only Copy A, read both back, cold-booted holding the
    bezel button, then restored Copy A and read both back again:
    ```
    live_pre_copyA  = live_pre_copyB  = 6c8b8134...   (stock, identical)
    $ rkdeveloptool wl 16384 uboot_copyA_patched.img     # Copy A only, 2 MiB
    live_post_copyA = 7de61967...     (patched)
    live_post_copyB = 6c8b8134...     (unchanged)
    # unplug USB-C, hold the external bezel button, replug — cold-boots into the patched Loader
    $ rkdeveloptool rl 65536 16 probe_65536.bin    && xxd -l 16 probe_65536.bin
    bf14 0071 e806 0054 bf10 0071 8200 0054          # real AArch64 instructions, not 0xCC
    $ rkdeveloptool rl 133120 16 probe_133120.bin   && xxd -l 16 probe_133120.bin
    414e 4452 4f49 4421 08b0 e601 0080 0010          # "ANDROID!" at the recovery partition
    $ rkdeveloptool rl 51200 81920 boot.img          # full boot partition, 40 MiB
    $ sha256sum boot.img      -> df705631d4e7adb4dd36386fc35a76a9491563f6a51d8eb12fca2c276f9c9af9
    $ rkdeveloptool rl 133120 262144 recovery.img    # full recovery partition, 128 MiB
    $ sha256sum recovery.img  -> 7edff6b84ef0831d90a337319e8bcdea717dde08cb81ad237fd6721399e8767c
    $ rkdeveloptool rl 5072896 2048 baseparameter.img  # 1 MiB
    $ sha256sum baseparameter.img -> b3ea054f37f20610cdb9d914287b24107d28ae0ae6e61a0134f462659506cb67
    $ rkdeveloptool wl 16384 uboot_copyA_stock.img   # restore Copy A
    live_restored_copyA = live_restored_copyB = 6c8b8134...   (both back to stock, byte-for-byte)
    ```
    Proves the patch works on real hardware (reads past 32 MiB return real data, a full `boot` and
    `recovery` were pulled and hashed), and that it is fully reversible: the panel now holds the
    identical stock `uboot.img` it shipped with, verified by reading it back after the restore, not
    just by writing the original bytes.

## Result

**Identity**

| Field | Value |
|---|---|
| Model / codename | Shelly Wall Display XL, `SAWD-3A1XE10EU2`, codename **Blake** |
| SoC | Rockchip RK3566 (`ro.board.platform=rk356x`, `ro.hardware=rk30board`) |
| RAM | 2 GB (`MemTotal 2004440 kB`) |
| eMMC | Samsung, 32 GB (`61079552` sectors × 512 B = 29,824 MB) |
| Display | 10.1", 1280×800, 160 dpi, 10-point capacitive touch (`jadard-touchscreen`) |
| Stock OS | Android 11, `Shelly/Blake/Blake:11/RD2A.211001.002/vBlake.7a04f24:user/release-keys` |
| Kernel | `4.19.232 #66 SMP PREEMPT`, built Oct 2025 |
| Stock launcher | `cloud.shelly.stargate` `2.5.0-579773b3` (pre-`2.8.4`/`2.8.5`) |
| Security posture | `ro.adb.secure=0`, `getenforce=Permissive`, `ro.boot.verifiedbootstate=orange`, `ro.boot.flash.locked=0`, `ro.boot.dynamic_partitions=true` |
| Serial / hostname | Device-unique — redacted; never commit the real values (rule 2) |

**Exposed Android nodes**

| Node | Perm | What |
|---|---|---|
| `/sys/class/strelay/relay1` | `0666` | Latching mains relay (`smatek-keep-relay`; inverted polarity `0` = on, `1` = off; verified live 2026-11-30) |
| `/sys/devices/platform/backlight/.../brightness` | `0777` | PWM backlight (0–255) |
| `/dev/ttyS5` | `0666` | Enabled UART, unused by `Stargate.apk` on `Blake` (used on `Jenna`/X2i) |
| `/dev/input/event0`–`event5` | `0664` | `rk805 pwrkey` (`KEY_F10`), touchscreen, light sensor (STK3A5x), `adc-keys` (`KEY_F1`–`F4`), `gpio_keys` (radar `KEY_F5`/`F6`), relay-detect (SW input `KEY_F11`/`F12`) |
| GPIO 147–150 (`rootcmd.sh`) | `0666` after boot | Button LEDs (driven `0` at boot; active-high, verified live 2026-11-30) |
| GPIO 153 (`rootcmd.sh`) | `0666` after boot | Radar/presence sensor enable (driven `1` at boot) |
| GPIO 126 (`rootcmd.sh`) | `0666` after boot | Template Zigbee reset line (no Zigbee chip/daemon referenced in `super.img`) |

**GPT partition layout** (from `rkdeveloptool ppt`, sizes from each entry's offset to the next)

| # | Name | LBA (hex) | Offset | Size |
|---|---|---|---|---|
| 0 | `security` | `0x2000` | 4 MiB | 4 MiB |
| 1 | `uboot` | `0x4000` | 8 MiB | 4 MiB |
| 2 | `trust` | `0x6000` | 12 MiB | 4 MiB |
| 3 | `misc` | `0x8000` | 16 MiB | 4 MiB |
| 4 | `dtbo` | `0xA000` | 20 MiB | 4 MiB |
| 5 | `vbmeta` | `0xC000` | 24 MiB | 1 MiB |
| 6 | `boot` | `0xC800` | 25 MiB | 40 MiB |
| 7 | `recovery` | `0x20800` | 65 MiB | 128 MiB |
| 8 | `backup` | `0x60800` | 193 MiB | 384 MiB |
| 9 | `cache` | `0x120800` | 577 MiB | 384 MiB |
| 10 | `metadata` | `0x1E0800` | 961 MiB | 16 MiB |
| 11 | `stback` | `0x1E8800` | 977 MiB | 1500 MiB |
| 12 | `baseparameter` | `0x4D6800` | 2477 MiB | 1 MiB |
| 13 | `super` | `0x4D7000` | 2478 MiB | 3112 MiB |
| 14 | `userdata` | `0xAEB000` | 5590 MiB | 24,234 MiB (to the end of the disk) |

The **32 MiB RockUSB read wall sits exactly at LBA 65536**, inside the `boot` partition — `boot`
itself spans LBA `0xC800`–`0x20800` (25–65 MiB), so only its first ~7 MiB is reachable without the
patch.

**U-Boot / SPL findings**

| What | Where | Finding |
|---|---|---|
| Dual-copy `uboot.img` | `LBA 0x4000`, 4 MiB | Two identical 2 MiB FIT images: Copy A (`0x000000`–`0x200000`), Copy B (`0x200000`–`0x400000`) |
| Per-image integrity | SPL FIT loader | SHA-256 only (`hw_fit_calculate_hash`); no `CONFIG_SPL_FIT_SIGNATURE`, no RSA value under `/configurations/conf/signature` |
| Non-bricking fallback | `spl+0x3194`–`spl+0x338c` | Loop over `w27 ∈ {0,1}`; bad magic (`spl+0x3268`) or bad hash (`spl+0x3370`, `spl+0x338c`) falls through to the other copy instead of halting |
| 32 MiB read guard | `ub+0x127d8`–`ub+0x127dc` | `cmp x4, #16, lsl #12` (65536 sectors); `b.ls` to the real `blk_dread` call, else fall through to the `0xCC` fill |
| Write path, no guard | `ub+0x13e98` | `blk_dwrite`, reached with no size comparison |
| The patch | Copy A only, 36 bytes | `0x137dc`: `49 01 00 54` (`b.ls`) → `0a 00 00 14` (`b`, unconditional); `0x18c`: FIT `images/uboot/hash/value` updated to the new SHA-256 |
| The one physical key | U-Boot's board `fdt` (FIT `data-position 0x1e4200`) | `/adc-keys/volumeup-key`, `linux,code=0x73`, `press-threshold-microvolt=9` — the external bezel button, and the only hardware key U-Boot knows about |

## How to reproduce

All of this is on the panel's raw storage; follow the read-only steps first every time, and never
skip straight to the write step.

1. **Read-only — Android inventory.** `tools/shelly-xl/recon.sh adb` (and `usb`, `fastboot`). Writes
   nothing on the device; output goes under `dumps/` (gitignored).
2. **Read-only — enter Loader and inventory RockUSB.** Hold the external top bezel button while
   plugging in USB-C, then `tools/shelly-xl/recon.sh rockusb`. No writes.
3. **Read-only, `< 32 MiB`.** `tools/shelly-xl/recon.sh rockusb --dump-low` dumps the GPT and every
   partition that starts below 32 MiB, plus the first 7 MiB of `boot`, and probes the 32 MiB cutoff.
   No writes.
4. **Writes storage — the patch, Copy A only, Copy B kept untouched.**
   - Read and hash **both** copies of `uboot.img` first (`rkdeveloptool rl 16384 4096 uboot_copyA_stock.img`
     for Copy A, `rkdeveloptool rl 20480 4096 uboot_copyB_stock.img` for Copy B) and keep the stock bytes.
   - Build the patched Copy A offline (the 36-byte diff above) and diff it against the stock copy
     before writing anything, the way `make_patch.py`/`verify.py` do.
   - Write only Copy A: `rkdeveloptool wl 16384 uboot_copyA_patched.img`. Copy B is never
     touched — it stays stock for SPL fallback on bad magic or hash mismatch.
   - Read Copy A back (`rkdeveloptool rl 16384 4096 check_a.img`) and confirm it matches the patched
     bytes; read Copy B back (`rkdeveloptool rl 20480 4096 check_b.img`) and confirm it still matches
     the original stock bytes.
   - Cold-boot (hold the bezel button, replug USB-C) into the now-patched Loader, and read whatever
     is needed past 32 MiB (`boot`, `recovery`, `baseparameter`, and so on).
   - **Undo (Copy A):** write the saved stock Copy A bytes back (`rkdeveloptool wl 16384
     uboot_copyA_stock.img`), then read both copies back again and confirm they match the original
     stock hash. Only then is `uboot` considered restored.
5. **Writes storage (follow-up below) — flashing a patched `boot.img`.**
   - While in unlocked Loader, write `boot`: `rkdeveloptool wl 51200 boot_patched.img`, read back
     all 40 MiB (`rkdeveloptool rl 51200 81920 boot_readback.img`) and verify SHA-256, then restore
     stock Copy A (`rkdeveloptool wl 16384 uboot_copyA_stock.img`) and verify both copies.
   - **Undo (`boot`):** in unlocked Loader, write the archived stock `boot.img` back
     (`rkdeveloptool wl 51200 boot.img`), read back all 40 MiB and verify SHA-256 against the stock
     backup, then restore stock Copy A.

Nothing in these steps writes `recovery`, `vbmeta`, `trust`, `security`, `misc`, `dtbo`, `super`, or
`userdata`. (Kiln's Undo briefly wrote a factory-reset message to `misc`, but that was removed after
testing showed it breaks Shelly Cloud provisioning: see
[Factory reset through misc](#factory-reset-through-misc-2026-12-02-read-2026-12-06-verified-dead-end--removed-from-kiln-undo).)

## Open questions

- **Fastboot read-only recon**, now that we can reach the whole image another way — worth rechecking
  whether any fastboot `getvar partition-*` or OEM command is actually safe to call in isolation
  (the `getvar all` stall is confirmed; narrower calls are not).
- **Clarity perf run and live hardware-toggle checks**: `generic-android-debug.apk` installed and
  launched cleanly at native `1280×800` on 2026-11-30 (verified; Stargate's floating
  `GoBackHomeService` overlay appeared until Stargate is disabled), `relay1` read `1` while off
  (consistent with Stargate's inverted `0 = on`, `1 = off`), `6-0040` showed `px30-cht8305` bound
  (with no `/sys/devices/platform/sht3x-user` node), and `SensorManager` exposed active `Light`,
  `Proximity`, and `Accelerometer` sensors. Still pending: live toggle of `/sys/class/strelay/relay1`
  and button LEDs GPIO 147–150, `fb0/blank` / `bl_power` blanking check, and a full Clarity run.

## Follow-up live verifications (2026-11-30, verified)

1. **Hands-free `autoLoader: true` Loader re-entry (`@glassworks/rockusb`):**
   Flashed Copy A produced by `patchUbootReadLimit(copyA, { autoLoader: true })` (flips `ub+0x127dc`
   `b.ls #40` → `b #40` and `ub+0x2e40` `b.ne #52` → `nop`, leaving Copy B untouched stock, sha256
   `35088340f96547da870947c6ed14eb09611b624b609e964fa4c89cdf5d279126`), verified Copy A & Copy B by
   read-back, and ran `rkdeveloptool rd` with no button press or cable replug. The panel
   automatically re-enumerated in unlocked Loader (`2207:350a`) in < 5 s and read `ANDROID!` at
   `LBA 133120` (`recovery`), then restored stock Copy A byte-for-byte (`6c8b8134…`).
2. **Live `arm64-v8a` Magisk v31.1 boot (`@glassworks/bootpatch`):**
   Flashed the 40 MiB boot image patched with `patchBoot({ abi: 'arm64-v8a', preinitDevice: 'cache' })`
   (`af762d16…91620`), verified all 40 MiB by read-back, and rebooted. Android booted cleanly in 12 s
   (`sys.boot_completed=1`) with `magiskd` running as root and `/debug_ramdisk` mounted.
3. **Live `1280×800` Glassworks boot animation bind-mount:**
   Generated `bootanimation.zip` (`7.3 MiB`) via `branding/boot/generate.py --frame shelly-wall-display-xl`,
   packed it with `arm64-v8a` `magisk-busybox` and an `overlay.d/glassworks.rc` (`on post-fs-data`
   `mount -o bind ${MAGISKTMP}/glassworks_bootanimation.zip /odm/media/bootanimation.zip`) into
   `boot.img` (`38.33 MiB` used / `1.67 MiB` free), flashed via the hands-free `autoLoader` cycle
   with 40 MiB read-back verify + stock Copy-A restore, and rebooted. Android booted in 13 s with
   `magisk on /odm/media/bootanimation.zip` live-mounted (`7.2M`).

## Factory reset through misc (2026-12-02, read; 2026-12-06, verified dead end — removed from Kiln Undo)

> **Dead end (2026-12-06, verified on a real panel + read from `Stargate.apk`).** Writing
> `boot-recovery` / `recovery\n--wipe_data\n` to `misc` **does** trigger stock recovery and erase
> `/data` on the Wall Display XL, **but erasing `/data` breaks stock Shelly software** by deleting
> Shelly's per-device cloud provisioning key (`shellyCloudDeviceKey`).
>
> Decompiling `/system/priv-app/Stargate/Stargate.apk` (`2.5.0-579773b3`, `jadx`) confirms:
> - `CloudSocket` loads `cloudKey` exclusively from Stargate's default `SharedPreferences` in
>   `/data` (`Constants.PREF_KEY_SHELLY_CLOUD_DEVICE_KEY = "shellyCloudDeviceKey"`, `CloudSocket.java:101`).
> - Stargate's own soft/factory reset (`SplashActivity.doPerformReset()` →
>   `Preferences.deleteSettingsForSoftReset()`) explicitly preserves `PREF_KEY_SHELLY_CLOUD_DEVICE_KEY`,
>   `PREF_KEY_DEVICE_ID`, `PREF_KEY_SERIAL_NUMBER`, and `PREF_KEY_WAS_ON_CLOUD` in
>   `Preferences.KEEP_THESE_PREFERENCES_ON_RESET` (`Preferences.java:35-44`).
> - When `/data` is wiped by Android recovery, `CloudSocket.isDeviceProvisioned()` returns `false`
>   (`cloudKey.isEmpty()`), and `MainActivity.checkProvisioning()` (`MainActivity.java:4370-4423`)
>   scans 10 times for Shelly's factory Wi-Fi SSID `ShellyProvisioning` and then blocks the screen
>   on a modal `"Device Provisioning Failed"` dialog with no Cancel button (unless Stargate debug
>   mode is enabled).
>
> **Decision:** `wayBack.wipe` (`misc`) is removed from `design/installer.json` and `misc` is
> removed from `XL_LAYOUT.writable` (`installer/src/layout.ts`). Kiln's Undo restores stock `boot`
> and `uboot_a` without wiping `/data`; users who want a clean Shelly reset afterward should use
> **Factory reset** inside Shelly's own settings so `shellyCloudDeviceKey` is preserved.

**The problem (2026-12-02, superseded above).** Kiln's Undo has two depths. "Keep its settings" gives the screen back to Stargate
over adb, then restores `boot` and Copy A. "As it came from Shelly" only restored them and told the
person to factory-reset from Shelly's settings. That last step couldn't be reached: the install turns
Stargate and its placeholder off for user 0 (`pm disable-user`), and Glassworks stays installed as
device owner and HOME, so the stock software started straight into a Glassworks with no root side.
The disabled state lives in `/data`, which the restore doesn't touch.

**What we weighed.** (a) Run the keep depth's adb give-back before the factory restore as well: it
needs a running Android, which a panel that won't start doesn't have, and a wipe undoes it anyway.
(b) Have the app wipe the panel as device owner (`wipeData`): it has no such call, and the app may be
what's broken. (c) Ask the panel's own recovery for the reset the way Android's Settings → Factory
reset does: write the bootloader message (`boot-recovery`, `recovery\n--wipe_data\n`) to `misc`
while Kiln still holds the panel in the Loader. It needs no Android, and nothing of ours runs during
it. We took (c), so the only question was **where in `misc` this panel's U-Boot reads that message.**
AOSP puts it at offset 0, while Rockchip's older U-Boot puts it at 16 KiB.

**What we read.** `misc` is GPT entry 3, LBA `0x8000`, 4 MiB (the table above): under the stock
loader's 32 MiB read wall, and clear of `uboot`. In the stock loader copy from a Kiln backup
(`uboot_a.img`, FIT built 2025-10-17, U-Boot image 0 loaded at `0xa00000`, 1,267,280 bytes):

```
$ dumpimage -T flat_dt -p 0 -o u-boot.bin uboot_a.img
$ strings -n 5 u-boot.bin | grep -n "boot mode: recovery (misc)\|android_bcb_write\|Could not read from misc"
boot mode: recovery (misc)          # at 0xaf8cfa
Could not read from misc partition  # at 0xae7c56 (android_bootloader_message_load)
```

Following the ADRP/ADD references to both strings (capstone, AArch64):

- `0xa02d10` (`rockchip_get_boot_mode`) calls `0xa28620` first and keeps its result as the block
  offset it adds to `misc`'s start before reading 2 KiB and comparing the command with
  `boot-recovery` (`0xa02c4c`, `0xa02c5c`).
- `0xa2a6a8` (the BCB loader behind `android_bcb_write`) adds the same helper's result
  (`0xa2a700`, `add x1, x21, w0, uxtw`).
- The helper:
  ```
  a28620: bl   0xa28610          ; ldr x0,[x18]; ldr w0,[x0,#0x88]; lsr w0,w0,#25  -> os_version major
  a2862c: cmp  w0, #9
  a28630: cset w0, ls
  a28634: lsl  w0, w0, #5        ; 32 blocks (16 KiB) for Android 9 and older, else 0
  ```
- That field (`gd + 0x88`) is set at `0xa06bd8` from the boot image header's `os_version` (header
  offset `0x2c`) just before `0xa02d10` runs (`0xa06bdc`). If the header can't be read, it stays 0 and
  the helper says 16 KiB.

The stock `boot` and `recovery` both say header v2, Android 11.0.0, patch level 2021-10, so this
loader reads the message at **offset 0**, where Kiln writes it (`kiln/packages/kiln-core/src/wipe.ts`).
Our patched `boot` keeps the stock header's `os_version` (bootpatch's `repackBootImage` copies the
stock header page and changes only the sizes and the id), and
Undo writes the message only after the stock `boot` is back, so both cases agree. The check is
scripted, read-only, for the next firmware:

```
$ python3 -I tools/shelly-xl/bcb-offset.py <backup>/uboot_a.img <backup>/boot.img
boot image: header v2, Android 11.0.0, patch level 2021-10
U-Boot: offset helper at 0xa2862c (16 KiB for Android 9 and older, else 0)
=> this loader reads the BCB at misc + 0 with this boot image (where Kiln writes it)
```

**What it rules out.** Writing the message at 16 KiB (the older Rockchip habit) would do nothing on
this firmware. Writing it at both offsets would leave a stale `boot-recovery` at the one recovery
doesn't clear.

**How Kiln does it.** First, while Android still runs, it tries the same give-back as "Keep its
settings" over adb: Shelly's launcher back, Glassworks' device admin dropped, the app removed. That
is only a fallback for a reset that doesn't run (wrong offset, a recovery that ignores the message),
so the panel would still come back on Stargate. Kiln goes on whatever comes of it, including no
device picked, so a panel that won't start can still be undone. Then it reads `misc` with the backup checks, before anything is written, and
refuses unless the first 2 KiB are all zero or already this request. Then it restores `boot` and
Copy A, writes the message (the rest of `misc` as it was read), reads all 4 MiB back, and restarts.
Recovery zeroes the message when it's done, so `misc` ends byte for byte as Kiln found it. A
read-back mismatch puts back what was read. The RockUSB layout lists `misc` (start and size checked
at connect) and allows writing it (`writable`).

**Real-panel test result (2026-12-06, verified):** Running Undo → "Reset to Shelly factory
settings" on a real Shelly Wall Display XL confirmed U-Boot reads offset 0 and stock recovery
erases `/data` without prompting, after which Stargate booted directly into the blocking
`ShellyProvisioning` error described above. Based on this result and the `Stargate.apk` audit,
`misc` wiping is disabled in Kiln (`wayBack.wipe` removed and `misc` no longer writable in
`XL_LAYOUT`).

### Shelly firmware `2.8.5` (`20261108-215335`) Device Owner lock (2026-12-06, verified)

**Observation.** Upgrading a stock Wall Display XL from `2.5.0-579773b3` to `2.8.5-b566114e7`
(`20261108-215335`, an app-only OTA in `/data/app/` — OS build stays `vBlake.7a04f24`) caused Kiln
installs to stall at "Copying the app to the panel": the panel showed Glassworks' boot splash and
boot animation, then booted to Shelly's homescreen with USB flipped back to MTP (`2207:0007`).

**Cause (`read` from `Stargate 2.8.5` and `services.jar`, `verified` on hardware).** Pulling the
updated APK and framework JAR from the panel and decompiling with `jadx 1.5.6`:

```text
$ adb shell pm path cloud.shelly.stargate
package:/data/app/~~.../cloud.shelly.stargate-.../base.apk
$ adb pull <apk-path> Stargate-2.8.5.apk && jadx -d stargate_285 Stargate-2.8.5.apk
$ adb pull /system/framework/services.jar services.jar
$ jadx --single-class com.android.server.pm.ProtectedPackages -d pms_src services.jar
$ jadx --single-class com.android.server.devicepolicy.Owners -d pms_src services.jar
```

`Stargate 2.8.5` added `DeviceAdminBridge.lockLauncher()` (`DeviceAdminBridge.java:19–77`, called
from `MainActivity.java:5329,5385–5392`) and `ShellyDeviceAdminReceiver`: on launch (with
`IGNORE_BOOT_COMPLETED` defaulting to `true` on `Blake`, `Constants.java:1121–1126`), Stargate
(running as `android.uid.system`) writes `/data/system/device_owner_2.xml` and
`/data/system/device_admins.xml` directly and reboots (`DeviceAdminBridge.java:41–43`) so
`DevicePolicyManagerService` loads `cloud.shelly.stargate` as Android Device Owner (`read`). Once
loaded (`verified` on hardware):

```text
$ adb shell dumpsys device_policy
  Device Owner:
    admin=ComponentInfo{cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver}
    package=cloud.shelly.stargate

$ adb shell pm disable-user --user 0 cloud.shelly.stargate
java.lang.SecurityException: Cannot disable a protected package: cloud.shelly.stargate
```

`ProtectedPackages.isPackageStateProtected()` (`ProtectedPackages.java:70–72`, checked in
`PackageManagerService.setEnabledSetting()`) rejects `pm disable-user` for any caller except
`Process.SYSTEM_UID` (including `root` in `glassworks_firstboot`), so `am force-stop` is immediately
undone by Android relaunching the HOME app, Stargate sets `adb_enabled=0`
(`MainActivity.java:5330`), and `dpm set-device-owner dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver`
also fails (`read`, `verified`).

**Fix and reproduction/undo (`verified` on authorized test hardware, `2.8.5-b566114e7`).**
`glassworks_loader.sh boot` invokes an optional `frame_boot()` hook at `post-fs-data` (before
`system_server` starts). On XL:
- **Writes at `post-fs-data` (`frame_boot`):** only when `/data/system/device_owner_2.xml` exists
  and names `cloud.shelly.stargate` (never touching `dev.glassworks.shelly_xl`), overwrites
  `/data/system/device_owner_2.xml` with valid empty XML (`<root />`, accepted by
  `Owners.DeviceOwnerReadWriter.readFromFileLocked()`, `Owners.java:633–668`), overwrites
  `/data/system/device_admins.xml` with `<admins />` if it names `cloud.shelly.stargate` (non-zero
  length so Stargate's `!exists || length==0` guard in `DeviceAdminBridge.java:26,35` does not
  trigger a reboot loop if it launches before `sys.boot_completed=1`), and removes
  `/data/system/users/0/device_policies.xml` if it names `cloud.shelly.stargate`.
- **Writes at `sys.boot_completed=1` (`frame_firstboot_pre_adb`):** disables and force-stops
  `cloud.shelly.stargate` and `cloud.shelly.placeholder`, and removes the empty `<root />` /
  `<admins />` placeholders only after `pm disable-user --user 0 cloud.shelly.stargate` succeeds.
- **Undo:** standard Kiln Undo (`remove_admin` + `pm uninstall dev.glassworks.shelly_xl` first, then `pm enable`
  for both Shelly packages and `CLASSPATH=/system/framework/dpm.jar app_process /system/bin com.android.commands.dpm.Dpm
  set-device-owner cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver` in the same last adb
  command — intentionally *without* `am start ... HOME` while Glassworks' `boot.img` is still flashed; see #2346 below),
  followed by read-back-verified restore of stock `boot.img` and `uboot` Copy A without wiping `/data`. On stock boot
  without Glassworks' `boot.img`, Stargate boots straight to its homescreen with provisioning and Device Owner intact.

Verified end-to-end on real `2.8.5` hardware: Shelly Device Owner cleared at `post-fs-data`, both
Shelly packages disabled, ADB stayed up (`sys.usb.config=adb`), `dpm set-device-owner
dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver` succeeded and persisted across reboot, and
Undo restored stock Shelly `2.8.5` cleanly.

**`Blake-Security` OTA (`2026-11-07-vBlake.6038126`, `read`).** Queried
`https://updates.shelly.cloud/update/Blake-Security` (endpoint from
`DeviceSettings.getSecurityUpdateApp()`, `DeviceSettings.java:5105–5107`, authenticated with
Stargate's bundled `res/raw/ca_roots` via Python `urllib`/`zipfile`), inspected the 7.11 MiB zip
central directory, `META-INF/com/android/metadata`, `manifest.json`, `dynamic_partitions_op_list`,
and `META-INF/com/google/android/updater-script`: it only patches the `odm` dynamic partition
(`odm.new.dat.br`, resized to `16,785,408` bytes) and does not touch `uboot`, `boot`, `recovery`,
`vbmeta`, `system`, or `vendor`.

### Stargate `2.8.6` on a newer Blake build: the owner is back after `frame_boot` (#2291, 2026-12-13)

**Status (2026-12-13): fix verified to install cleanly on the dev XL; the #2291 failure itself did not reproduce there.** A reporter's Wall Display XL
(OS build `vBlake.7d50f31`, Stargate `2.8.6`) stops after Kiln's loader stage: the Glassworks boot runs,
`frame_boot` logs `cleared Shelly Stargate device owner`, but four seconds later `dumpsys device_policy` names
`cloud.shelly.stargate` as Device Owner, `pm disable-user` is refused, and Stargate turns adb off. A factory reset
from Shelly's settings doesn't change it. Three units from an earlier batch installed fine the same day.

**What we read (`read` unless marked).**
- **Stargate `2.8.6-a461cb29b`** (pulled from our dev XL after it took the update, OS `vBlake.7a04f24`;
  `jadx 1.5.6`): `DeviceAdminBridge.lockLauncher()` writes the two owner files only when they are missing or
  empty, and reboots only if it wrote one *and* the panel is cloud-provisioned. Otherwise, including when it finds
  `frame_boot`'s non-empty placeholders, it runs `dpm set-device-owner cloud.shelly.stargate/...ShellyDeviceAdminReceiver`
  through `ProcessBuilder` as uid 1000. The callback only looks for `success:`.
- **`DevicePolicyManagerService.checkDeviceOwnerProvisioningPreConditionLocked`** (`services.jar` from the dev XL):
  `isAdb()` is uid 2000 or 0 only, so a uid-1000 caller takes the non-adb branch, which refuses with
  `CODE_USER_SETUP_COMPLETED` once `user_setup_complete` is set and allows it otherwise.
- **Our dev XL** (`verified`): `settings get secure user_setup_complete` = `1`, set by AOSP's
  `com.android.provision` (`/system_ext/priv-app/Provision`). So on our build Stargate's own `dpm` call is
  refused, which is why the 2.8.5 fix held here.
- **`Owners.load()`** (`services.jar`): a legacy `/data/system/device_owner.xml` is read first and wins over
  `device_owner_2.xml`; the files are read with `android.util.AtomicFile`, whose `openRead()` (`framework.jar`)
  renames a leftover `<file>.bak` over the file. A profile owner (`users/<n>/profile_owner.xml`) protects a
  package the same way (`ProtectedPackages.isPackageStateProtected`).
- **User 0's `device_policies.xml`** is `/data/system/device_policies.xml` on Android 11
  (`getPolicyFileDirectory(0)`), not `users/0/`, so `frame_boot`'s removal of `users/0/device_policies.xml`
  never matches on this panel. It's left as is: removing the real file while Glassworks is owner would leave an
  owner with no active admin.
- **Shelly's init on our build** (`verified`): `/system/etc/init/stargate.rc`, `/odm/etc/init/stargate_odm.rc` and
  `/odm/bin/check_stargate_update.sh` (the 2026-11-07 `Blake-Security` odm) don't touch device-owner files.
  `/smatekback` (`/dev/block/by-name/stback`) is in `fstab.rk30board` on our build too.

**Confirmed root cause on `vBlake.7d50f31` (`read` from reporter's panel, 2026-12-13).** Both mechanisms are
present on the May 2026 build:
1. `/system/etc/init/stargate.rc` (lines 64–75, `on post-fs-data`) unconditionally copies
   `/system/etc/stargate/device_owner_2.xml` and `/system/etc/stargate/device_admins.xml` into `/data/system/`
   on **every boot** (and sets `chown system system`, `chmod 0600`, `restorecon`). Because Magisk's injected
   `glassworks.rc` runs earlier in `on post-fs-data` (`6.07 s` vs `stargate.rc:64` at `8.47 s` on our dev XL),
   `stargate.rc` overwrote `frame_boot`'s placeholder before `zygote` started—and would also clobber Glassworks'
   own `/data/system/device_owner_2.xml` on every subsequent reboot! (Neither `/system/etc/stargate/` nor those
   `copy` lines exist on our older `vBlake.7a04f24` dev XL.)
2. `settings get secure user_setup_complete` is `0` and `device_provisioned` is `0` (even though
   `com.android.provision` is installed), so Stargate 2.8.6's fallback `dpm set-device-owner` would also succeed
   if Stargate ran before `firstboot` disabled it.

**Fix (boot frame `0.2.1`), addressing both confirmed mechanisms and hardening against fallbacks:**
0. **Mask `/system/etc/stargate` owner templates (`stargate_mask_templates` in `frame_boot`):** when
   `/system/etc/stargate` contains Stargate owner templates (`device_owner_2.xml`, `device_owner.xml`,
   `device_admins.xml`, `profile_owner.xml`), copies any unrelated files/dotfiles from `/system/etc/stargate`
   into tmpfs (`/dev/glassworks/stargate-etc`), omits the Stargate owner templates, and bind-mounts that tmpfs
   dir over `/system/etc/stargate` for the current boot. When `/system/etc/init/stargate.rc` runs seconds later,
   `init`'s `copy` builtin gets `ENOENT` on the source and leaves `/data/system` untouched—so **both** first
   installs and Glassworks' own Device Owner across every subsequent reboot are protected. Stock `boot.img` leaves
   `/system/etc/stargate` completely untouched for Undo.
1. **`frame_boot` owner clear (verified writes + full path set):** clears every file `Owners.load()` and `DPMS` read
   that names Stargate: `device_owner_2.xml` (placeholder `<root />`), `device_admins.xml` (`<admins />`),
   `device_owner_2.xml.bak`, legacy `device_owner.xml` and `.bak`, `users/*/profile_owner.xml` and `.bak`,
   `users/0/device_policies.xml(.tmp)`, and Android 11's `/data/system/device_policies.xml` + `.tmp` (`JournaledFile`)
   + `.bak` (only when Stargate is its sole `<admin` entry—preserving Glassworks and any unrelated admin; `DPMS`
   re-reads `USER_SETUP_COMPLETE` on boot via `updateUserSetupCompleteAndPaired`).
   Unmounts (in a loop), clears `chattr -i`, and unlinks symlinks before writing/removing, and verifies each path
   afterward so a symlink, immutable bit, or bind-mount cannot fail silently. Also seeds each missing or empty
   `<root />`/`<admins />` placeholder independently on legacy/backup-only clears and fresh pre-install/factory-reset
   boots without overwriting another owner or blocking recovery of a non-Stargate owner backup.
2. **Read-only placeholder pin + pre-`zygote` sweep (`glassworks.rc`):** on pre-install boots (no Glassworks app dir,
   no recoverable non-Stargate owner backup, and no older active bundle lacking `stargate_unpin`), `frame_boot`
   bind-mounts tmpfs `<root />` and `<admins />` placeholders read-only over `/data/system/device_owner_2.xml` and
   `device_admins.xml` (skipping if already mounted and unmounting immediately if `remount,ro,bind` fails, so no
   writable bind or stacked mount is ever left behind). `glassworks.rc` also runs `glassworks_frame.sh boot-late` at
   `on load_persist_props_action` (verified on the dev XL to run after all `/system`/`/vendor`/`/odm` `post-fs-data`
   actions including `stargate.rc`, and before `trigger zygote-start` launches `zygote` and `system_server`).
   `frame_firstboot_pre_adb` unmounts all layers in a loop once Stargate is disabled so Kiln's `dpm set-device-owner`
   writes cleanly.
3. **`dpm` guard:** `frame_boot` bind-mounts a copy of the stock `/system/bin/dpm` script with one guard added over
   the original, for that boot only: any `dpm` call naming `cloud.shelly.stargate` prints an error and exits 1.
   Everything else (Kiln's and the agent's `dpm set-device-owner dev.glassworks.shelly_xl/...`) runs the stock script
   unchanged. The stock boot image brings the plain `dpm` back.
4. **Stop-before-clear framework restart + `dmesg` diagnostics:** if `frame_firstboot_pre_adb` still hits a protected
   package (`pm disable-user` reports `protected package` or `dumpsys device_policy` mentions `cloud.shelly.stargate`),
   it logs redacted-safe diagnostics (`dumpsys device_policy` owner lines, `ls -la` of owner files, relevant `mount`
   entries, and `user_setup_complete`), stops `zygote` (`ctl.stop zygote`, service name `zygote` verified on the dev
   XL) with an `EXIT` trap that guarantees `zygote` is started again, waits for `system_server` to exit before clearing
   and re-pinning owner files (aborting cleanly without mutating live policy files on a stop timeout), starts `zygote`
   once (`ctl.start zygote`, re-checking `init.svc.zygote`), waits for a new `system_server` with `device_policy` and
   `pm` up, and retries. A tmpfs marker limits it to one restart per boot. `glassworks_agent.sh`'s
   `stargate_owner_cleanup` is synced with the same file list, `chattr -i`, `stargate_only_admin` check, and post-clear
   verification.

**Dev XL run (2026-12-13, `verified`).**
1. **Stand-in for the reporter's panel.** Root came from the Magisk app (see the root notes above) and was revoked
   afterwards. Glassworks dropped device owner (`am start -n dev.glassworks.shelly_xl/dev.glassworks.MainActivity --ez remove_admin true`;
   the `.shellyxl.Launcher` alias ignores extras) and was uninstalled. `setup-complete="true"` came out of
   `/data/system/device_policies.xml`, `user_setup_complete` went to `0`, and Stargate and the placeholder were
   enabled again. DPM keeps its own copy of the setup flag in that file and only ever turns it on
   (`updateUserSetupCompleteAndPaired`), so the `settings` value alone changes nothing.
2. **Old boot image (0.2.0), no repro.** With Stargate enabled it wrote its owner files and rebooted the panel
   (cloud-provisioned, so the reboot branch). The next boot logged `boot: cleared Shelly Stargate device owner`, and
   firstboot disabled Stargate before it ever ran, so Stargate never reached its own `dpm` call. adb stayed up.
   On this hardware firstboot wins the race. The reporter's Stargate was protected before it started, so their newer
   OS must bring the owner back some other way. That's the case layer 3 is for, and only their unit can test it.
3. **New boot image (0.2.1) from this branch's Kiln** (local, `localhost:5174`; Refract refuses a `127.0.0.1` origin):
   backup (double read-back check), patch, boot flashed and verified by read-back, app setup, Done in ~2 minutes.
   Verified on the final hardened build (with `on load_persist_props_action` `boot-late` sweep, RO bind-mount
   support, verified clears, stop-before-clear zygote restart, and `dmesg` diagnostics):
   ```
   [    7.862598] glassworks_loader: boot: dpm refuses cloud.shelly.stargate
   [    8.471680] init: processing action (post-fs-data) from (/system/etc/init/stargate.rc:64)
   [    8.785487] init: starting service 'exec 17 (/system/bin/sh /debug_ramdisk/glassworks_frame.sh boot-late)'...
   [    8.849067] init: Service 'exec 17 (/system/bin/sh /debug_ramdisk/glassworks_frame.sh boot-late)' (pid 456) exited with status 0 waiting took 0.061000 seconds
   [    8.923234] init: starting service 'zygote'...
   $ mount | grep dpm
   tmpfs on /system/bin/dpm type tmpfs (rw,seclabel,nosuid,relatime,...)
   $ dpm set-device-owner cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver; echo $?
   Error: Glassworks keeps cloud.shelly.stargate from becoming device owner
   1
   Device Owner:
     admin=ComponentInfo{dev.glassworks.shelly_xl/dev.glassworks.AdminReceiver}
     package=dev.glassworks.shelly_xl
   ```
   Kiln's own `dpm set-device-owner` for Glassworks went through the guarded script, and `boot-late` ran after
   `/system/etc/init/stargate.rc` and finished 74 ms *before* `zygote` started (61 ms, exit 0). (Because this dev XL
   keeps Glassworks installed and runs active bundle `1.1.0`, the pre-install RO placeholder pin and
   `frame_firstboot_pre_adb` stop-before-clear restart were verified in the off-device shell suite and `mksh -n`
   on-device rather than triggered on this panel.)
4. **Put back:** `user_setup_complete` set to `1` again, root revoked, the Magisk app removed, `/data/local/tmp` cleaned.
   Glassworks 1.1.4 is device owner and Stargate and the placeholder are disabled, as before the run.

**A frame bundle carries its own `services/frame.sh`**, and firstboot runs that copy. So on a panel with an older
bundle (the dev XL runs bundle 1.1.0), layer 3 only arrives with the next frame release. Layers 1 and 2 come from
the boot image and work either way. A first install has no bundle, and the reporter's panel showed
`sys.glassworks.bundle.state=none`, so it runs the boot image's copy with all three layers.

**Still to do.**
- From the reporter, in the five-second adb window: `settings get secure user_setup_complete`,
  `pm list packages com.android.provision`, `ls -la /data/system | grep -i owner`, and `dmesg | grep glassworks`
  after a run with the fixed boot image.

### Undo (*Keep your settings*) on Shelly `2.8.5`/`2.8.6`: Stargate left disabled or in a reboot loop (#2346, 2026-12-13)

**Observation.** On a Wall Display XL running Shelly `2.8.6`, running Kiln Undo (*Keep your settings*) left
`cloud.shelly.stargate` and `cloud.shelly.placeholder` disabled on stock `boot.img` (booting to `FallbackHome`), and
manually running `pm enable` on stock `boot.img` caused Stargate to reboot every 1–2 minutes with USB debugging
disabled.

**Cause (`read` from Stargate `2.8.6` `DeviceAdminBridge.java:19–77` and `frame-agent/glassworks_firstboot.sh`).**
1. **Why Undo left Stargate disabled:** Kiln's `unprovision()` ran `pm enable` followed immediately by
   `am start -a android.intent.action.MAIN -c android.intent.category.HOME` while Glassworks' `boot.img` was still
   flashed (Step 1 of Undo, before Step 2 restores stock `boot.img`). Because `dropAdmin()` had removed
   `/data/system/device_owner_2.xml`, a cloud-provisioned Stargate saw `!isDeviceOwnerApp()` and `!file2.exists()`
   and called `mainActivity.reboot()` (`DeviceAdminBridge.java:41–43`). That reboot booted back into Glassworks'
   `boot.img`, where `frame_boot` cleared Stargate's owner XMLs and `glassworks_firstboot` (`app_missing=1` after
   `pm uninstall`) ran `frame_firstboot_pre_adb` and re-disabled both `cloud.shelly.stargate` and
   `cloud.shelly.placeholder` before Step 2 flashed stock `boot.img`.
2. **Why `pm enable` alone looped on stock `boot.img`:** `DeviceAdminBridge.lockLauncher()` calls
   `FileHelper.writeToFile()` for `/data/system/device_admins.xml` and `/data/system/device_owner_2.xml`, ignores
   the `boolean` return value, sets its reboot flag unconditionally (`DeviceAdminBridge.java:25–43`), and turns USB
   debugging off (`adb_enabled=0`). When stock Android rejects direct writes into `/data/system/`, Stargate never
   becomes Device Owner and repeats the reboot on every boot.

**Fix (`frames/shelly-wall-display-xl/installer/src/provision.ts`, `verified` end-to-end on real Wall Display XL `2.8.6` hardware, 2026-12-14).**
- Drop `am start -a android.intent.action.MAIN -c android.intent.category.HOME` from `unprovision()` so Stargate is
  not launched while Glassworks' `boot.img` is still active.
- Immediately after `pm enable` (in the same adb shell command), run
  `CLASSPATH=/system/framework/dpm.jar app_process /system/bin com.android.commands.dpm.Dpm set-device-owner
  cloud.shelly.stargate/cloud.shelly.stargate.helpers.ShellyDeviceAdminReceiver` (best-effort, so pre-2.8.5 firmware
  without `ShellyDeviceAdminReceiver` still succeeds). Calling `dpm.jar` directly over adb (`uid 2000`, verified on
  the dev XL) bypasses boot frame `0.2.1`'s `/system/bin/dpm` guard and lets `DevicePolicyManagerService` write valid
  `/data/system/device_owner_2.xml` and `/data/system/device_policies.xml` before Step 2 restores stock `boot.img`.
  When stock Android boots, `isDeviceOwnerApp()` and `isAdminActive()` are already `true`, so `lockLauncher()` skips
  both file writes and the reboot.
- **Real-panel verification (2026-12-14, `verified`):** Reproduced #2346 on a Wall Display XL running Shelly `2.8.6`,
  then ran local Kiln Install → Undo (*Keep your settings*) with this fix; the panel booted straight back into stock
  Shelly `2.8.6` with no reboot loop.

### The panel shows as `localhost` in Home Assistant (2026-12-22)

**Question.** A person's freshly installed XL showed up in Home Assistant's Discovered list as `localhost-2`, not as
`shelly-wall-display-xl-<id>`. Our dev XL never did.

**How we got here.** The app names the mDNS *service* `shelly-wall-display-xl-<id>`, so the first suspects were our node
name and an NSD rename after a collision. Neither can print `localhost`. Home Assistant doesn't show the service name,
though: `async_step_zeroconf` in its ESPHome config flow takes the device name from the SRV record's *target*
(`discovery_info.hostname.removesuffix(".local.")`), and Android fills that with its own host name. So the question
became who names the panel.

1. **What goes out on the network** (verified, dev XL on 1.1.8; an mDNS PTR query for `_esphomelib._tcp.local` from a
   computer on the same network, IDs redacted):
   ```
   shelly-wall-display-xl-<id>._esphomelib._tcp.local  SRV  ShellyWallDisplay-<id>.local
   ```
   `getprop net.hostname`, `hostname` and `/proc/sys/kernel/hostname` all said `ShellyWallDisplay-<id>` too.
2. **Who sets it** (read, on the panel):
   ```
   /system/etc/init/hw/init.rc:839    hostname localhost
   /system/etc/init/stargate.rc       on property:persist.mdns.hostname=*
                                          hostname ${persist.mdns.hostname}
                                          setprop net.hostname ${persist.mdns.hostname}
   ```
   Nothing else in `/system/etc/init`, `/vendor/etc/init` or the shell scripts there sets a host name, and nothing in
   init sets `persist.mdns.hostname`. The likely writer is Stargate, Shelly's launcher (not read in its code).

**Result.** Stock Android calls the panel `localhost` until `persist.mdns.hostname` has a value. The dev XL ran
Stargate for days before Glassworks, so the property was already there. An install that disables Stargate before it has
set the property leaves the panel as `localhost`. The `-2` is mDNSResponder's own suffix for a host name another device
on the network already uses (its binary has `Local Hostname %#s.local already in use; will try %#s.local instead`).
That a panel without the property ends up as `localhost` is **read**, not reproduced on the reporter's panel.

**Fix.** At start the app sets `persist.mdns.hostname` to its ESPHome node name when the property is empty
(`ShellyXlAgent.nameHost`). A name Shelly gave the panel stays. mDNSResponder reads the host name when it starts, so a
panel whose `mdnsd` already runs shows the new name after its next restart.

**Other frames.** A host name only helps on Shelly's Android. AOSP's mDNSResponder ignores it: `mDNSPosix.c`,
`GetUserSpecifiedRFC1034ComputerName`, copies a fixed `"Android"` (read, `android10-release`, `android11-release` and
`android13-release`). Newer Android's own advertiser makes up `Android_<random>` (read, `MdnsAdvertiser.generateHostname`),
and `NsdServiceInfo.setHostname` is hidden from apps. The same PTR query on 2026-12-22 found (verified):

| Frame | SRV target |
|---|---|
| `aqara-s1-plus` | `Android.local` |
| `lululemon-mirror` | `mirror-<id>.local` |
| `sonoff-nspanel-pro-120` | `NSPanelPro.local` |
| `shelly-wall-display-xl` | `ShellyWallDisplay-<id>.local` |

The X1i has Shelly's Android 11 and a `stargate.rc` too, so its app sets the property the same way; that its
`stargate.rc` reads it is **untested**. A name for every frame needs an mDNS responder in the app.

**Doesn't matter for:** adding the panel. Home Assistant connects by address, keys the entry by the MAC, and takes the
node name from the API once connected.

### Another kiosk app comes back after an install (2026-12-22)

A person's panel had another kiosk app from before Glassworks. Kiln disables Shelly's launchers and sets Glassworks as
the home screen, but the other app has a `BOOT_COMPLETED` receiver and opened itself over Glassworks.

Kiln can't know whether that app is still wanted, so it doesn't disable it. It looks for apps like it with read-only
commands and names them on Done:

- `pm list packages -3 -e`: apps a person installed that are enabled. Shelly's launchers count as installed too, so
  they are left out by name.
- `cmd package query-activities --brief … HOME`: those that are a home screen.
- `cmd package query-receivers --brief … BOOT_COMPLETED` together with `cmd appops query-op SYSTEM_ALERT_WINDOW allow`:
  those that start at boot and may draw over other apps. Android 10 and later stop a boot receiver from opening a screen
  without that permission, so an app that only reschedules its alarms isn't named.

The commands and their output format are **verified** on the dev XL, which has no such app and gets no warning. Finding
one is tested against that format only, not with a second kiosk app installed.

### Shelly 2.8.7 compatibility

**Read, 2026-12-17.** We expect Kiln to install Glassworks and restore stock software on an XL running Shelly
`2.8.7`. Earlier updates changed how Shelly's launcher (Stargate) claimed Android device ownership,
which affected both operations. [Shelly's release notes](https://github.com/ShellyGroup/Wall-Display-Changelog#287)
don't cover that behavior, so we compared the update with the `2.8.6` build tested above.

**Verified on the XL, 2026-12-17.** Read-only checks with ADB 37.0.3 on the dev panel, with
`$t` set to the Blake transport. The Glassworks app and frame were both `1.1.8`.

```powershell
adb -t $t shell getprop ro.build.version.incremental
# vBlake.7a04f24
adb -t $t shell dumpsys package cloud.shelly.stargate | Select-String 'versionName='
# 2.8.6-a461cb29b (installed), 2.5.0-579773b3 (factory)
adb -t $t shell pm list packages -d | Select-String 'shelly'
# cloud.shelly.stargate, cloud.shelly.placeholder
adb -t $t shell dumpsys device_policy | Select-String 'Device Owner:|^    package='
# Device Owner, package=dev.glassworks.shelly_xl
```

**Package comparison (read).** The `WallDisplayV2` feed timed out and the old CDN URL returned
404. We used the archived [2.8.6 package](https://panel-assistant.io/hardware/firmware/builds/shelly-wall-display-xl/v2-8-6/)
and Shelly's [2.8.7 package](https://panel-assistant.io/hardware/firmware/builds/shelly-wall-display-xl/v2-8-7/)
(`20261215-133330/2.8.7-ae4f77ca9`). Both ZIPs matched the SHA-256 in their original vendor URLs.
The archived Stargate APK matched the installed APK byte for byte.

To repeat the comparison, extract each ZIP outside the checkout into `286` and `287`. With Android
SDK Build Tools 36.0.0 on the path, run these commands from their parent directory.

```sh
diff -qr 286 287
diff -u 286/META-INF/com/google/android/updater-script 287/META-INF/com/google/android/updater-script
for v in 286 287; do
  apk="$v/system/priv-app/Stargate/Stargate.apk"
  apksigner verify --print-certs "$apk"
  aapt dump xmltree "$apk" AndroidManifest.xml > "$v.manifest"
  aapt dump resources "$apk" > "$v.resources"
  unzip -p "$apk" classes.dex > "$v.dex"
  dexdump -d "$v.dex" > "$v.instructions"
done
```

- Neither ZIP contains a bootloader, boot image or recovery image. The device owner and admin
  templates are identical. Only Stargate changed among the APKs, and both versions have the same signer.
- The only change in `updater-script` (lines 36–40) skips forced app compilation. Lines 114–147
  still try to restore Stargate as device owner and reboot if another app owns the panel. Avoid
  applying the Shelly update over a running Glassworks installation.
- In `classes.dex`, the instruction listings for `BootCompletedReceiver`, `DeviceAdminBridge` and
  `ShellyDeviceAdminReceiver` match after accounting for offsets, reference indices and two
  renumbered string resources. The resources still resolve to the reboot and admin warning labels.
  The manifest still declares the same home activity and receivers.

**Untested on 2.8.7.** A full check needs Kiln install, a restart to confirm Glassworks keeps device
ownership, and Undo with settings preserved. The separate `Blake-Security` feed timed out, so this
comparison covers only the `WallDisplayV2` update.

### Android Recovery ("No command") when holding the bezel button (#4666)

**Read, 2026-12-26 (untested on XL with a charge-only cable).** A reporter held the top-right bezel
button while connecting USB-C and saw the Shelly splash screen followed by Android Recovery's robot
and `"No command"` instead of a dark RockUSB Loader screen.

In Rockchip's U-Boot boot-mode check (`rockchip_dnl_mode_check()`, also verified by disassembly on
the Shelly Wall Display X2i in [`frames/shelly-wall-display-x2i/research/hardware.md`](../../shelly-wall-display-x2i/research/hardware.md)),
holding the download/volume-up key triggers a USB PHY host/VBUS check (`rockchip_u2phy_vbus_detect()`,
via `rockchip_chg_get_type()`):
- When a USB data host (SDP/CDP) is detected, U-Boot runs `download` → RockUSB Loader (`2207:350a`,
  dark screen).
- When no USB data host is detected (for example, a charge-only cable, a charging-only port, a
  USB-C to USB-C cable that does not enumerate as a host, or wall-base power without a USB data
  link), U-Boot instead sets `reboot_mode=recovery-key` and boots Android's `recovery` partition,
  which displays the Shelly splash followed by the stock Android `"No command"` screen.

Kiln's Shelly XL Connect screen and [`README.md`](../README.md#troubleshooting) now call this out
explicitly and point Windows users to step-by-step Zadig WinUSB instructions (`2207` `350A`).
