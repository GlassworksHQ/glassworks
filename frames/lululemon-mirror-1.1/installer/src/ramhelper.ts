// Browser-built Magisk + RAM-only helper second initramfs archive for the lululemon Studio Mirror 1.1.
//
// Zero stock Mirror bytes are shipped or extracted before boot:
//   - U-Boot reads the Mirror's own stock `boot_a` gzip ramdisk into RAM right before `0x44800000`,
//     zeros the trailing alignment bytes, and hands `booti` one range covering both archives.
//   - Linux `init/initramfs.c` (`unpack_to_rootfs` + `clean_path`) unpacks the stock archive first,
//     skips the NUL padding, then unpacks this browser-built archive on top — replacing the stock
//     `/init -> /system/bin/init` symlink with `magiskinit` and adding `.backup/` + `overlay.d/`.
//   - Every script below uses `u:r:magisk:s0` (Mirror 1.1 is `buildvariant=user`, SELinux Enforcing),
//     mounts `/dev/block/ram0` on `/data` so eMMC `userdata` stays untouched during backup, opens
//     stock `adbd` with `ro.adb.secure=0` under `orange` boot, and serves `gw_ram_stage` / `gw_ram_ops`.
import { buildMagiskOverlayRamdisk, type OverlayFile } from '@glassworks/bootpatch';

const enc = new TextEncoder();

export const RAMHELPER_RC = `# Ephemeral RAM-only backup/flash helper for Kiln (Mirror 1.1, Android 10, SELinux Enforcing).
# Mounts /dev/block/ram0 on /data so eMMC userdata (mmcblk2p9) is never mounted or touched.

on early-fs
    exec u:r:magisk:s0 root root -- /system/bin/sh \${MAGISKTMP}/ramhelper_prep.sh \${MAGISKTMP}

on post-fs-data
    exec u:r:magisk:s0 root root -- \${MAGISKTMP}/magisk resetprop persist.sys.disable_rescue true
    exec u:r:magisk:s0 root root -- \${MAGISKTMP}/magisk resetprop persist.sys.rescue_level 0
    exec u:r:magisk:s0 root root -- \${MAGISKTMP}/magisk resetprop ro.adb.secure 0
    exec u:r:magisk:s0 root root -- /system/bin/sh \${MAGISKTMP}/ramhelper_adb.sh

service gw_ram_stage /system/bin/sh \${MAGISKTMP}/ramhelper_stage.sh
    user root
    group root system
    seclabel u:r:magisk:s0
    oneshot
    disabled

service gw_ram_ops /system/bin/sh \${MAGISKTMP}/ramhelper_ops.sh
    user root
    group root system
    seclabel u:r:magisk:s0
    disabled

on boot
    start gw_ram_stage
    start gw_ram_ops

on property:sys.boot_completed=1
    start gw_ram_stage
    start gw_ram_ops
`;

export const RAMHELPER_PREP_SH = `#!/system/bin/sh
set -f
TMP="$1"
/system/bin/mke2fs -F -t ext4 -b 4096 -O encrypt /dev/block/ram0 >/dev/kmsg 2>&1 || true
SRC=/vendor/etc/fstab.freescale
DST="$TMP/ramhelper.fstab"
: > "$DST"
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in
    \\#*|'') printf '%s\\n' "$line" >> "$DST" ;;
    *)
      # shellcheck disable=SC2086 -- intentional whitespace field splitting with set -f
      set -- $line
      if [ "$2" = "/data" ]; then
        printf '/dev/block/ram0 /data %s %s latemount,wait,formattable,fileencryption=software\\n' "$3" "$4" >> "$DST"
      else
        printf '%s\\n' "$line" >> "$DST"
      fi
      ;;
  esac
done < "$SRC"
chmod 0644 "$DST"
chcon u:object_r:vendor_configs_file:s0 "$DST" 2>/dev/null || true
mount -o bind "$DST" "$SRC"
`;

export const RAMHELPER_ADB_SH = `#!/system/bin/sh
setprop persist.sys.usb.config adb 2>/dev/null || true
setprop service.adb.tcp.port -1 2>/dev/null || true
`;

export const RAMHELPER_STAGE_SH = `#!/system/bin/sh
[ "$(getprop sys.glassworks.ramhelper.ready 2>/dev/null)" = "1" ] && exit 0
K=/data/local/tmp/kiln
i=0
while [ "$i" -lt 60 ]; do
  [ -d /data/local/tmp ] && [ -b /dev/block/by-name/boot_a ] && [ -b /dev/block/mmcblk2 ] && break
  sleep 1
  i=$((i + 1))
done
mkdir -p "$K"
chown 2000:2000 "$K" 2>/dev/null || true
chmod 0775 "$K" 2>/dev/null || true
chcon u:object_r:shell_data_file:s0 "$K" 2>/dev/null || true

label() {
  chown 2000:2000 "$1" 2>/dev/null || true
  chmod 0644 "$1" 2>/dev/null || true
  chcon u:object_r:shell_data_file:s0 "$1" 2>/dev/null || true
}

dump_part() {
  dd if="/dev/block/by-name/$1" of="$K/$2" bs=1048576 2>/dev/null || return 1
  label "$K/$2"
}

dump_part boot_a boot_1.img || exit 1
blockdev --flushbufs /dev/block/by-name/boot_a 2>/dev/null || true
echo 3 > /proc/sys/vm/drop_caches 2>/dev/null || true
dump_part boot_a boot_2.img || exit 1
dump_part boot_b boot_b.img || exit 1
dump_part dtbo_a dtbo_a.img || exit 1
dump_part vbmeta_a vbmeta_a.img || exit 1
dump_part misc misc.img || exit 1
dd if=/dev/block/mmcblk2 of="$K/uboot_env.img" bs=4096 skip=1024 count=1 2>/dev/null || exit 1
label "$K/uboot_env.img"

sz() { stat -c %s "$1" 2>/dev/null || wc -c < "$1" | tr -d ' '; }
{
  printf 'boot=%s\\n' "$(sz "$K/boot_1.img")"
  printf 'boot_b=%s\\n' "$(sz "$K/boot_b.img")"
  printf 'dtbo_a=%s\\n' "$(sz "$K/dtbo_a.img")"
  printf 'vbmeta_a=%s\\n' "$(sz "$K/vbmeta_a.img")"
  printf 'misc=%s\\n' "$(sz "$K/misc.img")"
  printf 'uboot_env=%s\\n' "$(sz "$K/uboot_env.img")"
} > "$K/sizes.txt.tmp"
label "$K/sizes.txt.tmp"
mv -f "$K/sizes.txt.tmp" "$K/sizes.txt"
setprop sys.glassworks.ramhelper.ready 1
`;

export const RAMHELPER_OPS_SH = `#!/system/bin/sh
K=/data/local/tmp/kiln
label() {
  chown 2000:2000 "$1" 2>/dev/null || true
  chmod 0644 "$1" 2>/dev/null || true
  chcon u:object_r:shell_data_file:s0 "$1" 2>/dev/null || true
}
done_msg() {
  printf '%s\\n' "$1" > "$K/op.done.tmp"
  label "$K/op.done.tmp"
  mv -f "$K/op.done.tmp" "$K/op.done"
}
sz() { stat -c %s "$1" 2>/dev/null || wc -c < "$1" | tr -d ' '; }
# Undo's look before it touches userdata: "" when /data is in RAM and nothing has userdata mounted, else why not.
userdata_busy() {
  dst=/dev/block/by-name/userdata
  real=$(readlink -f "$dst" 2>/dev/null)
  data=$(grep ' /data ' /proc/mounts 2>/dev/null | tail -n 1)
  if [ ! -b "$dst" ]; then echo "userdata block device missing"
  elif [ "\${data%% *}" != "/dev/block/ram0" ]; then echo "/data is not in RAM"
  elif [ -z "$real" ] || grep -q "^$real " /proc/mounts; then echo "userdata is in use"; fi
}

while true; do
  if [ -f "$K/op.req" ] && [ ! -L "$K/op.req" ]; then
    op=$(head -n 1 "$K/op.req" 2>/dev/null | tr -d '\\r\\n')
    rm -f "$K/op.req" 2>/dev/null || true
    case "$op" in
      write-boot-b)
        src="$K/write-boot_b.img"
        dst=/dev/block/by-name/boot_b
        if [ ! -f "$src" ] || [ -L "$src" ]; then
          done_msg "err: missing write-boot_b.img"
        else
          n=$(sz "$src")
          max=$(blockdev --getsize64 "$dst" 2>/dev/null || sz "$K/boot_b.img")
          if [ -z "$n" ] || [ "$n" -le 0 ] || [ -z "$max" ] || [ "$n" -gt "$max" ]; then
            done_msg "err: invalid boot_b size ($n / $max)"
          elif ! dd if="$src" of="$dst" bs=1048576 2>/dev/null; then
            done_msg "err: dd write boot_b failed"
          else
            sync
            blockdev --flushbufs "$dst" 2>/dev/null || true
            echo 3 > /proc/sys/vm/drop_caches 2>/dev/null || true
            secs=$(( (n + 511) / 512 ))
            if dd if="$dst" of="$K/verify-boot_b.img.tmp" bs=512 count="$secs" 2>/dev/null; then
              label "$K/verify-boot_b.img.tmp"
              mv -f "$K/verify-boot_b.img.tmp" "$K/verify-boot_b.img"
              rm -f "$src" 2>/dev/null || true
              done_msg "ok"
            else
              rm -f "$K/verify-boot_b.img.tmp" 2>/dev/null || true
              done_msg "err: read-back boot_b failed"
            fi
          fi
        fi
        ;;
      write-uboot-env)
        src="$K/write-uboot_env.img"
        dst=/dev/block/mmcblk2
        if [ ! -f "$src" ] || [ -L "$src" ]; then
          done_msg "err: missing write-uboot_env.img"
        else
          n=$(sz "$src")
          if [ "$n" != "4096" ]; then
            done_msg "err: uboot_env must be 4096 bytes (got $n)"
          elif ! dd if="$src" of="$dst" bs=4096 seek=1024 count=1 conv=notrunc 2>/dev/null; then
            done_msg "err: dd write uboot_env failed"
          else
            sync
            blockdev --flushbufs "$dst" 2>/dev/null || true
            echo 3 > /proc/sys/vm/drop_caches 2>/dev/null || true
            if dd if="$dst" of="$K/verify-uboot_env.img.tmp" bs=4096 skip=1024 count=1 2>/dev/null; then
              label "$K/verify-uboot_env.img.tmp"
              mv -f "$K/verify-uboot_env.img.tmp" "$K/verify-uboot_env.img"
              rm -f "$src" 2>/dev/null || true
              done_msg "ok"
            else
              rm -f "$K/verify-uboot_env.img.tmp" 2>/dev/null || true
              done_msg "err: read-back uboot_env failed"
            fi
          fi
        fi
        ;;
      format-userdata)
        dst=/dev/block/by-name/userdata
        if [ ! -b "$dst" ]; then
          done_msg "err: userdata block device missing"
        elif ! dd if=/dev/zero of="$dst" bs=1048576 count=4 2>/dev/null; then
          done_msg "err: userdata wipe failed"
        else
          sync
          blockdev --flushbufs "$dst" 2>/dev/null || true
          done_msg "ok"
        fi
        ;;
      # The three steps below are Undo's alone. The install's steps above have run on a real Mirror and stay as they are;
      # once a real Undo has shown these work, the install should empty userdata the same way.
      #
      # conv=fsync: Android 10's dd is toybox 0.8.0 (AOSP android-10.0.0_r1, toys/pending/dd.c). It takes notrunc,fsync,
      # fails when the flush fails, and refuses an option it doesn't know before it opens anything. sync alone doesn't
      # make the eMMC write out its own cache, and toybox's always answers 0.
      #
      # The first 4 MiB of userdata, for Kiln to keep before they are erased. Only a read.
      read-userdata)
        dst=/dev/block/by-name/userdata
        why=$(userdata_busy)
        rm -f "$K/userdata_start.img"
        if [ -n "$why" ]; then
          done_msg "err: not started: $why"
        elif ! dd if="$dst" of="$K/userdata_start.img.tmp" bs=1048576 count=4 2>/dev/null; then
          done_msg "err: not started: could not read userdata"
        else
          sum=$(sha256sum < "$K/userdata_start.img.tmp")
          label "$K/userdata_start.img.tmp"
          mv -f "$K/userdata_start.img.tmp" "$K/userdata_start.img"
          done_msg "ok \${sum%% *}"
        fi
        ;;
      # Android sets storage up fresh only when its first 4 KiB is all zero. So that goes first and is on the eMMC
      # before anything else is written: if the power goes any time after it, the next start still finds storage it can
      # set up. Then all 4 MiB, read back from the eMMC and compared with the SHA-256 of 4 MiB of zeros.
      erase-userdata)
        dst=/dev/block/by-name/userdata
        why=$(userdata_busy)
        zeros=bb9f8df61474d25e71fa00722318cd387396ca1736605e1248821cc0de3d3af8
        if [ -n "$why" ]; then
          done_msg "err: not started: $why"
        elif ! dd if=/dev/zero of="$K/flush.probe" bs=1 count=1 conv=notrunc,fsync 2>/dev/null; then
          done_msg "err: not started: dd can't flush here"
        elif ! dd if=/dev/zero of="$dst" bs=4096 count=1 conv=notrunc,fsync 2>/dev/null; then
          done_msg "err: userdata erase failed at the start"
        elif ! dd if=/dev/zero of="$dst" bs=1048576 count=4 conv=notrunc,fsync 2>/dev/null; then
          done_msg "err: userdata erase failed"
        else
          blockdev --flushbufs "$dst" 2>/dev/null || true
          echo 3 > /proc/sys/vm/drop_caches 2>/dev/null || true
          sum=$(dd if="$dst" bs=1048576 count=4 2>/dev/null | sha256sum)
          if [ "\${sum%% *}" = "$zeros" ]; then
            done_msg "ok $(cat /sys/block/mmcblk2/queue/write_cache 2>/dev/null)"
          else done_msg "err: userdata read-back is not empty"; fi
        fi
        rm -f "$K/flush.probe" 2>/dev/null || true
        ;;
      # After each of Undo's two restores (write-uboot-env and write-boot-b above, read back there): not one byte
      # written, only the flush those two steps don't ask for.
      flush-emmc)
        if dd if=/dev/null of=/dev/block/mmcblk2 bs=4096 conv=notrunc,fsync 2>/dev/null &&
           dd if=/dev/null of=/dev/block/by-name/boot_b bs=4096 conv=notrunc,fsync 2>/dev/null; then done_msg "ok"
        else done_msg "err: the eMMC did not confirm the write"; fi
        ;;
      reboot)
        done_msg "ok"
        sync
        sleep 1
        setprop sys.powerctl reboot 2>/dev/null || /system/bin/reboot 2>/dev/null || reboot 2>/dev/null || true
        ;;
      *)
        done_msg "err: unknown op $op"
        ;;
    esac
  fi
  sleep 1
done
`;

/** The overlay.d files packaged into Kiln's second initramfs archive for Mirror 1.1's RAM-only helper. */
export function mirror11RamHelperOverlayFiles(): OverlayFile[] {
  return [
    { path: 'overlay.d/gw_ramhelper.rc', mode: 0o644, data: enc.encode(RAMHELPER_RC) },
    { path: 'overlay.d/sbin/ramhelper_prep.sh', mode: 0o755, data: enc.encode(RAMHELPER_PREP_SH) },
    { path: 'overlay.d/sbin/ramhelper_adb.sh', mode: 0o755, data: enc.encode(RAMHELPER_ADB_SH) },
    { path: 'overlay.d/sbin/ramhelper_stage.sh', mode: 0o755, data: enc.encode(RAMHELPER_STAGE_SH) },
    { path: 'overlay.d/sbin/ramhelper_ops.sh', mode: 0o755, data: enc.encode(RAMHELPER_OPS_SH) },
  ];
}

/**
 * Builds the gzip-compressed second initramfs archive (~600 KiB) directly in the browser from the
 * pinned Magisk v31.1 APK (`arm64-v8a`), containing zero stock Mirror bytes.
 */
export async function buildMirror11RamHelperArchive(magiskApk: Uint8Array): Promise<Uint8Array> {
  return buildMagiskOverlayRamdisk({
    magiskApk,
    abi: 'arm64-v8a',
    initSymlinkTarget: '/system/bin/init',
    preinitDevice: 'metadata',
    overlay: mirror11RamHelperOverlayFiles(),
  });
}
