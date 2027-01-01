# Restore a lululemon Studio Mirror 1.1 by hand

Use this guide to bring back the Mirror's own start-up software from a Linux computer when [Kiln](https://kiln.glassworks.dev/lululemon-mirror-1.1/undo) can't run.

> [!IMPORTANT]
> **Nobody has done this by hand on a real Mirror.** Kiln's own Undo, which writes the same things in the same order, worked on one real Mirror 1.1 on 2026-12-30. Every step here is marked (using the definitions in [the research template](research/TEMPLATE.md)):
> - **`verified`**: ran on a real Mirror 1.1, with a note in this repository.
> - **`untested`**: follows from our code and notes, but nobody has run it on a real Mirror.
>
> If anything looks different from what this page says, stop and [open an issue](https://github.com/GlassworksHQ/glassworks/issues).

This page is only for the Mirror 1.1 (NXP board). [Which Mirror do I have?](../frames/lululemon-mirror-1.1/README.md#which-mirror-do-i-have)

## Before you choose this

**Try Undo in Kiln on another computer first**, with desktop Chrome or Edge. It checks more than you can by hand, and it can be run again after it stopped partway. You need the same cables for both.

> [!WARNING]
> - **If Kiln refused your backup, don't write it by hand.** Look for the one made before Glassworks was first installed, or [open an issue](https://github.com/GlassworksHQ/glassworks/issues).
> - **This erases the Mirror's app storage:** Glassworks, its settings, and the Mirror's own apps' settings and Wi-Fi. The Mirror's own system can't open storage that Glassworks set up, so there is no way to keep it.

## What you need

- **Your backup `.zip`** from before Glassworks was first installed. Its folder name starts with `mirror11-backup-`.
- **A 1.8 V USB-TTL serial adapter** on `A53_UART` (115200 8N1). Never use 3.3 V or 5 V on these pads.
- **A USB data cable** from the Mirror to the computer.
- **A Linux computer** with a serial terminal program and desktop Chrome or Edge. We have no steps for macOS or Windows.

## What to never write

> [!CAUTION]
> - **Never write `boot0` or `boot1`.** They hold the signed bootloader, which is your way back in.
> - **Never write `boot_a`, `dtbo_a`, `vbmeta_a`, or `super`.** Glassworks doesn't change them, and the Mirror's own system starts from them.
> - **Never write `misc` from Linux.** Step 2 covers it.
> - **Never write a whole-disk image.** Nobody has tested that.
> - **Check the disk name in every command.** The wrong name overwrites a disk in your computer.

## Step 1: Check your backup

Unpack the `.zip`, open a terminal in its folder, and run these one at a time (`untested`):

```sh
sha256sum -c SHA256SUMS
stat -c '%n %s' uboot_env.img boot_b.img vbmeta_a.img
grep -a -c 'glassworks_frame=' uboot_env.img
```

Go on only if all of this is true:

1. Every file says `OK`.
2. The sizes are exactly those in the table in [Step 4](#step-4-find-the-mirrors-disk).
3. The last command prints `0`. Anything else means the backup was made with Glassworks already installed.

**These checks can't see everything.** Kiln also refuses a backup whose `boot_b` or `boot` is already patched, and you can't tell that here. So don't use a backup made after any install or Undo attempt, even one that stopped partway. `"bootWasPatched": false` in `backup.json` doesn't settle it: on this Mirror it describes `boot_a`, which Glassworks never changes.

## Step 2: Look for a waiting request

If `misc` holds a request for recovery, the Mirror's own system follows it and waits there. Follow [Clear a waiting request](../frames/lululemon-mirror-1.1/research/undo.md#clear-a-waiting-request) until the page says *No boot-recovery BCB* or *BCB cleared & verified*, but don't click **Disconnect** yet. (Clearing these bytes by hand is `verified`. The page's own buttons are `untested` on a real Mirror.)

The page only recognizes `boot-recovery`, so look for any other request yourself. If you cleared one, click **Inspect misc BCB (Read-Only)** again first. In the page's terminal, find `md.b 0x43000000 0x100` and the two lines under it that start with `43000000:` and `43000010:`. All 32 values in them must be `00`. If not, stop and [open an issue](https://github.com/GlassworksHQ/glassworks/issues).

Then click **Disconnect**. The Mirror now waits at `u-boot=>`. **Don't unplug or start it until Step 6.** A start can bring the request back.

## Step 3: Show the Mirror's storage to the computer

1. Turn off automatic mounting on the computer, so it doesn't write to the Mirror by itself.
2. Open the serial adapter in your terminal program at 115200 8N1 and press Enter. You should see `u-boot=>`.
3. List the partitions (`verified`). It only reads:

   ```text
   mmc dev 2
   mmc part
   ```

   You should see 12 partitions. Compare the names and start addresses with the table in Step 4. If one differs, stop.
4. Connect the USB cable and show the storage as a USB disk (`verified` for reading):

   ```text
   ums 0 mmc 2
   ```

   Leave this running.

There is no 32 MiB read limit here, unlike on the [Rockchip panels](restore-rockusb.md#about-the-32-mib-read-wall-0xcc-filler): all of the Mirror's storage was read this way and checked.

## Step 4: Find the Mirror's disk

On the computer (`untested`):

```sh
lsblk -o NAME,SIZE,PARTLABEL,MOUNTPOINTS
```

Find the disk of about 14.6 GiB (15.7 GB) with 12 partitions and the names below. **`sdX` on this page stands for its name: replace it every time.** Then show where its partitions start:

```sh
grep . /sys/class/block/sdX*/start
```

Check the number, name, and start of each of these:

| Partition | Name | Start (512-byte sectors) | Size in bytes | File |
|---|---|---:|---:|---|
| `sdX3` | `boot_a` | `32768` (`0x8000`) | `67108864` | never written |
| `sdX4` | `boot_b` | `163840` (`0x28000`) | `67108864` | `boot_b.img` |
| `sdX5` | `misc` | `294912` (`0x48000`) | `4194304` | never written |
| `sdX9` | `userdata` | not recorded | differs | only the start is erased |
| `sdX11` | `vbmeta_a` | `27250688` (`0x19fd000`) | `1048576` | `vbmeta_a.img`, only compared |
| none | U-Boot environment | `8192` (`0x2000`) | `4096` | `uboot_env.img` |

The environment has no partition of its own. It sits in front of the first one, `0x400000` bytes from the start of the disk.

If anything differs, stop. If a partition shows a mount point, unmount it first with `sudo umount`.

Then check that the backup fits this Mirror's firmware (`untested`, only reads):

```sh
sudo cmp vbmeta_a.img /dev/sdX11
```

**It must print nothing.** If it prints anything, the backup is from other firmware: stop. Nothing has been written.

## Step 5: Save, erase, and restore

Run one command at a time, in this order. Each check must print nothing. All of it is `untested` from a computer: nobody has written to a Mirror through `ums`.

`test -b` and `nocreat` keep a write from landing in an ordinary file when the disk is gone. **If a write shows an error, or prints nothing at all, it didn't happen:** go to [If it stops partway](#if-it-stops-partway).

1. **Keep what is there now.** These files can hold personal data, so don't share them. The sizes at the end must be `4194304`, `4096`, and `67108864`.

   ```sh
   sudo dd if=/dev/sdX9 of=before-userdata-start.img bs=1M count=4 conv=excl
   sudo dd if=/dev/sdX of=before-uboot_env.img bs=4096 skip=1024 count=1 conv=excl
   sudo dd if=/dev/sdX4 of=before-boot_b.img bs=1M conv=excl
   stat -c '%n %s' before-userdata-start.img before-uboot_env.img before-boot_b.img
   ```

   If it says `File exists`, you saved that one on an earlier try: **keep that file and go on.** It holds what was there before the first write. Only if a size is wrong and you haven't written anything yet, delete that file and save it again.

2. **Erase the first 4 KiB of `userdata`.** This is the first write.

   ```sh
   test -b /dev/sdX9 && sudo dd if=/dev/zero of=/dev/sdX9 bs=4096 count=1 conv=fsync,nocreat
   ```

3. **Erase the first 4 MiB of `userdata`, and check it.**

   ```sh
   test -b /dev/sdX9 && sudo dd if=/dev/zero of=/dev/sdX9 bs=1M count=4 conv=fsync,nocreat
   sudo dd if=/dev/sdX9 bs=1M count=4 iflag=direct status=none | cmp -n 4194304 - /dev/zero
   ```

4. **Restore the U-Boot environment, and check it.** This one goes to the whole disk, `sdX` without a number. `seek=1024` puts it at `0x400000`.

   ```sh
   test -b /dev/sdX && sudo dd if=uboot_env.img of=/dev/sdX bs=4096 seek=1024 count=1 conv=fsync,nocreat
   sudo dd if=/dev/sdX bs=4096 skip=1024 count=1 iflag=direct status=none | cmp - uboot_env.img
   ```

5. **Restore `boot_b`, and check it.**

   ```sh
   test -b /dev/sdX4 && sudo dd if=boot_b.img of=/dev/sdX4 bs=1M conv=fsync,nocreat
   sudo dd if=/dev/sdX4 bs=1M iflag=direct status=none | cmp - boot_b.img
   ```

Don't change the order. With the environment restored but the storage not erased, the Mirror's own system can't open its storage and waits in recovery.

## Step 6: Start the Mirror

Only after every check in Step 5 printed nothing (`untested`):

1. Run `sync` on the computer, then press Ctrl+C in the serial terminal to end `ums`.
2. Unplug the Mirror for 10 seconds and plug it in again.
3. Wait up to 15 minutes. Nobody has recorded how long the first start takes. The Mirror should show its own first setup.

## If it stops partway

**Don't unplug or start the Mirror.**

**If the USB disk disappeared,** press Ctrl+C in the serial terminal and run `ums 0 mmc 2` again. Then **repeat all of Step 4 before any write**: the Mirror can come back under another name, and the old name can now be another disk.

Then run the failed command again and go on from there. Writing the same thing twice does no harm. If it keeps failing, leave the Mirror at `u-boot=>` and [open an issue](https://github.com/GlassworksHQ/glassworks/issues) without serial numbers, addresses, or Wi-Fi names.

If the Mirror lost power, start again at Step 2 and keep the three `before-` files you already have. What it shows in the meantime, from [the research notes](../frames/lululemon-mirror-1.1/research/undo.md#how-we-got-here) (simulated, `untested` on a real Mirror):

| Stopped after | What the Mirror starts |
|---|---|
| part of the first 4 KiB | probably restarts again and again |
| erasing `userdata` | its own launcher without Glassworks, but **this isn't finished** |
| the U-Boot environment, or `boot_b` | its own first setup |

U-Boot should still answer over `A53_UART` in every case, because nothing here writes to `boot0`.
