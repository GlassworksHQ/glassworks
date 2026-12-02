#!/usr/bin/env bash
# Read-only Day-1 bring-up recon for Shelly Wall Display XL (SAWD-3A1XE10EU2 / Blake / RK3566)
# and X2i (SAWD-5A1XX10EU0 / Jenna / RK3326-S).
#
# What this touches:
#   - READ-ONLY on the device. Never flashes, erases, or reboots the panel.
#   - Writes output only under ./dumps/shelly-xl-<timestamp>/ (gitignored; never commit dumps/).
#
# Usage:
#   tools/shelly-xl/recon.sh usb                 # Check USB/ADB/fastboot/RockUSB visibility
#   tools/shelly-xl/recon.sh adb [serial]        # Full read-only Android inventory over ADB
#   tools/shelly-xl/recon.sh fastboot [serial]   # Safe single-var fastboot queries (skips getvar all)
#   tools/shelly-xl/recon.sh rockusb [--dump-low] # Read-only rkdeveloptool info (+ optional <32 MiB dump)

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT_BASE="${OUT_DIR:-$REPO_ROOT/dumps/shelly-xl-$STAMP}"

usage() {
  sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'
  exit 1
}

need() {
  command -v "$1" >/dev/null 2>&1 || { echo "error: '$1' not found in PATH" >&2; exit 1; }
}

cmd_usb() {
  echo "=== USB (Rockchip 0x2207 / Google fastboot 0x18d1) ==="
  if command -v ioreg >/dev/null 2>&1; then
    ioreg -p IOUSB -l -w 0 | grep -E '(\+-o |idVendor|idProduct|USB Product Name|USB Vendor Name|USB Serial Number)' | grep -B1 -A5 -iE '2207|8711|18d1|6353|rockchip|shelly|blake|jenna|android' || echo "(none matched)"
  elif command -v lsusb >/dev/null 2>&1; then
    lsusb | grep -iE '2207|18d1|rockchip|shelly|google' || echo "(none matched)"
  fi

  echo
  echo "=== rkdeveloptool ld ==="
  if command -v rkdeveloptool >/dev/null 2>&1; then
    rkdeveloptool ld || true
  else
    echo "(rkdeveloptool not installed)"
  fi

  echo
  echo "=== adb devices -l ==="
  if command -v adb >/dev/null 2>&1; then
    adb devices -l || true
  fi

  echo
  echo "=== fastboot devices ==="
  if command -v fastboot >/dev/null 2>&1; then
    env -u ANDROID_SERIAL fastboot devices || true
  fi
}

cmd_adb() {
  need adb
  local serial="${1:-}"
  local adb_cmd=(adb)
  if [ -n "$serial" ]; then
    adb_cmd+=(-s "$serial")
  fi

  local dir="$OUT_BASE/adb"
  mkdir -p "$dir"
  echo "Writing read-only ADB recon to: $dir"

  run_shell() {
    local file="$1"
    shift
    echo "  -> $file"
    "${adb_cmd[@]}" shell "$@" > "$dir/$file" 2>&1 || true
  }

  run_shell "01-identity.txt" '
    for p in \
      ro.product.model ro.product.device ro.product.name ro.product.brand ro.product.board \
      ro.board.platform ro.hardware ro.hardware.egl ro.hardware.vulkan \
      ro.build.fingerprint ro.build.type ro.build.tags ro.debuggable ro.secure ro.adb.secure \
      ro.build.version.release ro.build.version.sdk ro.build.version.security_patch \
      ro.product.cpu.abi ro.product.cpu.abilist ro.product.cpu.abilist64 ro.product.cpu.abilist32 \
      ro.boot.verifiedbootstate ro.boot.flash.locked ro.boot.oem_unlocked ro.oem_unlock_supported \
      ro.boot.vbmeta.device_state ro.boot.vbmeta.avb_version ro.boot.slot_suffix ro.boot.dynamic_partitions; do
      printf "%-32s = %s\n" "$p" "$(getprop "$p")"
    done
    echo "--- id / getenforce / uname ---"
    id
    getenforce
    uname -a
    cat /proc/version
    echo "--- su probe ---"
    which su 2>/dev/null || echo "no su in PATH"
    ls -la /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su 2>/dev/null || true
    echo "--- display ---"
    wm size
    wm density
  '

  run_shell "02-getprop.txt" 'getprop'
  run_shell "03-cpu-mem-storage.txt" '
    cat /proc/cpuinfo
    echo "=== meminfo ==="
    cat /proc/meminfo
    echo "=== df -h ==="
    df -h
    echo "=== mount ==="
    mount
    echo "=== /dev/block/by-name ==="
    ls -la /dev/block/by-name /dev/block/platform/*/by-name 2>/dev/null || true
    echo "=== /proc/partitions ==="
    cat /proc/partitions 2>/dev/null || true
    echo "=== /proc/cmdline ==="
    cat /proc/cmdline 2>/dev/null || true
  '

  echo "  -> 04-kernel-config.txt"
  "${adb_cmd[@]}" shell 'zcat /proc/config.gz 2>/dev/null' > "$dir/04-kernel-config.txt" || true

  run_shell "05-packages-stargate.txt" '
    echo "=== dumpsys package cloud.shelly.stargate ==="
    dumpsys package cloud.shelly.stargate
    echo "=== dumpsys package cloud.shelly.placeholder ==="
    dumpsys package cloud.shelly.placeholder
    echo "=== device policy ==="
    dumpsys device_policy
    echo "=== HOME activities ==="
    cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null || true
    cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null || true
    echo "=== webview ==="
    dumpsys webviewupdate
    echo "=== pm list packages -f ==="
    pm list packages -f
  '

  run_shell "06-hardware-nodes.txt" '
    echo "=== relays & gpio ==="
    ls -la /sys/class/strelay /sys/class/strelay/* /sys/devices/platform/leds /sys/devices/platform/leds/* 2>/dev/null || true
    echo "=== backlight ==="
    ls -la /sys/class/backlight /sys/class/backlight/* /sys/devices/platform/backlight/backlight/backlight/* 2>/dev/null || true
    echo "=== sht3x / i2c / thermal ==="
    ls -la /sys/devices/platform/sht3x-user /sys/devices/platform/sht3x-user/* 2>/dev/null || true
    for z in /sys/class/thermal/thermal_zone*; do
      [ -d "$z" ] && printf "%s: type=%s temp=%s\n" "$z" "$(cat "$z/type" 2>/dev/null)" "$(cat "$z/temp" 2>/dev/null)"
    done
    echo "=== UART / tty ==="
    ls -la /dev/ttyS* /dev/ttyFIQ* /dev/ttyACM* /dev/ttyUSB* 2>/dev/null || true
    echo "=== input devices ==="
    ls -la /dev/input/ 2>/dev/null || true
    cat /proc/bus/input/devices 2>/dev/null || true
    echo "=== getevent -lp ==="
    getevent -lp 2>/dev/null || true
  '

  run_shell "07-sensors-audio-bt.txt" '
    echo "=== sensors ==="
    dumpsys sensorservice
    echo "=== audio ==="
    dumpsys media.audio_flinger
    echo "=== bluetooth ==="
    dumpsys bluetooth_manager | head -n 120
    echo "=== wifi ==="
    dumpsys wifi | head -n 80
  '

  run_shell "08-init-and-scripts.txt" '
    echo "=== /system/bin/*.sh ==="
    ls -la /system/bin/*.sh /vendor/bin/*.sh 2>/dev/null || true
    for f in /system/bin/check_stargate_update.sh /system/bin/rootcmd.sh /system/bin/chown_file_as_dir.sh /system/bin/getbootmode.sh; do
      if [ -r "$f" ]; then
        echo "----- $f -----"
        cat "$f"
      fi
    done
    echo "=== shelly/relay/stargate init rules ==="
    grep -rnE "shelly|stargate|blake|jenna|relay|strelay|adb|usb" /system/etc/init /vendor/etc/init /init*.rc 2>/dev/null || true
  '

  run_shell "09-processes-dmesg.txt" '
    ps -A
    echo "=== dmesg (tail 300) ==="
    dmesg 2>/dev/null | tail -n 300 || true
  '

  echo
  echo "Done. Summary:"
  head -n 35 "$dir/01-identity.txt"
  echo
  echo "Reminder: $dir may contain serials/MACs/hostnames — never commit dumps/."
}

cmd_fastboot() {
  need fastboot
  local serial="${1:-}"
  local fb_cmd=(env -u ANDROID_SERIAL fastboot)
  if [ -n "$serial" ]; then
    fb_cmd+=(-s "$serial")
  fi

  local dir="$OUT_BASE/fastboot"
  mkdir -p "$dir"
  local out="$dir/getvar.txt"
  echo "Writing safe single-var fastboot inventory to: $out (skipping 'getvar all')"

  # Note: 'fastboot getvar all' is known to stall Shelly Rockchip U-Boot.
  local vars=(
    product
    variant
    version
    version-bootloader
    version-baseband
    secure
    unlocked
    max-download-size
    slot-count
    current-slot
    is-userspace
    partition-type:uboot
    partition-size:uboot
    partition-type:vbmeta
    partition-size:vbmeta
    partition-type:boot
    partition-size:boot
    partition-type:recovery
    partition-size:recovery
    partition-type:misc
    partition-size:misc
    partition-type:super
    partition-size:super
    partition-type:userdata
    partition-size:userdata
  )

  {
    echo "=== fastboot devices ==="
    env -u ANDROID_SERIAL fastboot devices
    echo
    for v in "${vars[@]}"; do
      printf "%-28s -> " "$v"
      "${fb_cmd[@]}" getvar "$v" 2>&1 | tr '\n' ' '
      echo
    done
  } | tee "$out"
}

cmd_rockusb() {
  need rkdeveloptool
  local dump_low=0
  if [ "${1:-}" = "--dump-low" ]; then
    dump_low=1
  fi

  local dir="$OUT_BASE/rockusb"
  mkdir -p "$dir"
  echo "Writing read-only RockUSB inventory to: $dir"

  {
    echo "=== ld (list devices) ==="
    rkdeveloptool ld || true
    echo "=== rid (flash id) ==="
    rkdeveloptool rid || true
    echo "=== rfi (flash info) ==="
    rkdeveloptool rfi || true
    echo "=== rci (chip info) ==="
    rkdeveloptool rci || true
    echo "=== ppt (partition table) ==="
    rkdeveloptool ppt || true
  } | tee "$dir/info.txt"

  if [ "$dump_low" = "1" ]; then
    echo
    echo "Dumping first 32 MiB (LBA 0..65535) in 4 MiB chunks to test RKUSB_READ_LIMIT_ADDR..."
    mkdir -p "$dir/low32m"
    # Dump GPT (LBA 0, 64 sectors = 32 KiB)
    rkdeveloptool rl 0 64 "$dir/low32m/gpt-32k.bin"
    # Standard Shelly XL low partitions (< 32 MiB):
    #   security: 8192 (4 MiB = 8192 sectors)
    #   uboot:    16384 (4 MiB = 8192 sectors)
    #   trust:    24576 (4 MiB = 8192 sectors)
    #   misc:     32768 (4 MiB = 8192 sectors)
    #   dtbo:     40960 (4 MiB = 8192 sectors)
    #   vbmeta:   49152 (1 MiB = 2048 sectors)
    #   boot_head: 51200 (7 MiB = 14336 sectors, stops at LBA 65536 = 32 MiB)
    #   probe_over32m: 65536 (16 sectors = 8 KiB, checks whether 0xCC cap applies)
    local specs=(
      "security:8192:8192"
      "uboot:16384:8192"
      "trust:24576:8192"
      "misc:32768:8192"
      "dtbo:40960:8192"
      "vbmeta:49152:2048"
      "boot_head_7m:51200:14336"
      "probe_over32m:65536:16"
    )
    for spec in "${specs[@]}"; do
      IFS=: read -r name start count <<< "$spec"
      echo "  -> $name (LBA $start, $count sectors)"
      rkdeveloptool rl "$start" "$count" "$dir/low32m/${name}.img" || true
    done
    (cd "$dir/low32m" && shasum -a 256 *.bin *.img > sha256.txt)
    echo
    echo "Checking probe_over32m (first 64 bytes — repeating 'cc' means 32 MiB read cap is active):"
    xxd -l 64 "$dir/low32m/probe_over32m.img" || true
    echo
    echo "Checking boot_head_7m magic (should start with ANDROID!):"
    xxd -l 32 "$dir/low32m/boot_head_7m.img" || true
  fi

  echo
  echo "Next manual test (if in Loader mode and you want to test entering MaskROM without opening the case):"
  echo "  rkdeveloptool rd 3 && sleep 2 && rkdeveloptool ld"
}

[ $# -ge 1 ] || usage
sub="$1"
shift
case "$sub" in
  usb)      cmd_usb "$@" ;;
  adb)      cmd_adb "$@" ;;
  fastboot) cmd_fastboot "$@" ;;
  rockusb)  cmd_rockusb "$@" ;;
  *)        usage ;;
esac
