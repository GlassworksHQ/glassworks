#!/usr/bin/env bash
# Read-only Day-1 bring-up recon for the LinknLink Display iSG (iSG Display / iSG Display Max,
# Allwinner A523 / 64-bit Android). Plan and context: docs/research/linknlink-display-isg-bringup.md.
#
# What this touches:
#   - READ-ONLY on the panel. Never flashes, erases, remounts, or reboots it. No setprop.
#   - `backup` reads partitions with `dd` as root (adb root) and writes them to the HOST only.
#   - Writes output only under ./dumps/linknlink-isg-<timestamp>/ (gitignored; never commit dumps/).
#   - The commands that run on the panel live in panel/*.sh, shared with recon.ps1 (Windows).
#
# Usage:
#   tools/linknlink-isg/recon.sh usb                # USB/ADB/fastboot/Allwinner FEL visibility
#   tools/linknlink-isg/recon.sh adb [serial]       # Full read-only Android inventory over adb
#   tools/linknlink-isg/recon.sh backup [serial]    # adb root: dd non-userdata/cache partitions, SHA-256, double-read boot chain
#   tools/linknlink-isg/recon.sh fastboot [serial]  # Single-var fastboot queries (never `getvar all`)
#   tools/linknlink-isg/recon.sh fel                # Read-only sunxi-fel version & chip ID probe

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT_BASE="${OUT_DIR:-$REPO_ROOT/dumps/linknlink-isg-$STAMP}"
PANEL_DIR="$(cd "$(dirname "$0")" && pwd)/panel"

usage() {
  sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'
  exit 1
}

need() {
  command -v "$1" >/dev/null 2>&1 || { echo "error: '$1' not found in PATH" >&2; exit 1; }
}

sha256() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"; else shasum -a 256 "$@"; fi
}

adb_cmd=(adb)
set_serial() {
  if [ -n "${1:-}" ]; then
    adb_cmd=(adb -s "$1")
  fi
}

cmd_usb() {
  echo "=== USB (Allwinner 0x1f3a: FEL is 1f3a:efe8; Google 0x18d1; Rockchip 0x2207) ==="
  if command -v ioreg >/dev/null 2>&1; then
    ioreg -p IOUSB -l -w 0 | grep -E '(\+-o |idVendor|idProduct|USB Product Name|USB Vendor Name)' \
      | grep -B1 -A5 -iE '1f3a|18d1|2207|allwinner|sunxi|linknlink|isg|cpf1056|android' || echo "(none matched)"
  elif command -v lsusb >/dev/null 2>&1; then
    lsusb | grep -iE '1f3a|18d1|2207|allwinner|onda|google|rockchip' || echo "(none matched)"
  fi
  echo
  echo "=== sunxi-fel version ==="
  if command -v sunxi-fel >/dev/null 2>&1; then sunxi-fel version || true; else echo "(sunxi-fel not installed)"; fi
  echo
  echo "=== adb devices -l ==="
  if command -v adb >/dev/null 2>&1; then adb devices -l || true; else echo "(adb not installed)"; fi
  echo
  echo "=== fastboot devices ==="
  if command -v fastboot >/dev/null 2>&1; then env -u ANDROID_SERIAL fastboot devices || true; else echo "(fastboot not installed)"; fi
  echo
  echo "Reminder: USB serial numbers above are device-unique. Don't paste them into notes or PRs."
}

cmd_adb() {
  need adb
  set_serial "${1:-}"
  local dir="$OUT_BASE/adb"
  mkdir -p "$dir"
  echo "Writing read-only adb recon to: $dir"

  # Each panel/*.sh runs on the panel as `adb shell sh` with the script on stdin, the same way
  # recon.ps1 sends it, so both runners collect identical files.
  local f name
  for f in "$PANEL_DIR"/*.sh; do
    name="$(basename "$f" .sh).txt"
    echo "  -> $name"
    "${adb_cmd[@]}" shell sh < "$f" > "$dir/$name" 2>&1 || true
  done

  echo
  echo "Done. Summary:"
  head -n 50 "$dir/01-identity.txt"
  echo
  echo "Reminder: $dir contains serials, MACs and Wi-Fi names. Never commit dumps/; redact before quoting."
}

cmd_backup() {
  need adb
  set_serial "${1:-}"
  local dir="$OUT_BASE/backup"
  mkdir -p "$dir"

  # adb root must already be active. This script never runs `adb root` itself:
  # restarting adbd as root is a deliberate step you take and write down.
  if [ "$("${adb_cmd[@]}" shell id -u | tr -d '\r')" != "0" ]; then
    echo "error: adb shell is not root. Run 'adb root' yourself (and record that you did), then retry." >&2
    exit 1
  fi

  local byname
  byname="$("${adb_cmd[@]}" shell 'for d in /dev/block/by-name /dev/block/platform/*/by-name; do [ -d "$d" ] && { echo "$d"; break; }; done' | tr -d '\r')"
  [ -n "$byname" ] || { echo "error: no by-name directory on the panel" >&2; exit 1; }
  echo "Partitions from $byname -> $dir"

  # userdata holds the owner's data and cache is scratch: skip both.
  local parts
  parts="$("${adb_cmd[@]}" shell "ls $byname" | tr -d '\r' | grep -vE '^(userdata|cache)$')"

  for p in $parts; do
    echo "  -> $p"
    "${adb_cmd[@]}" exec-out "dd if=$byname/$p bs=1048576 2>/dev/null" > "$dir/$p.img"
  done

  # The boot chain is what a later write touches: read it a second time and compare.
  echo "Second read of the boot chain:"
  for p in bootloader uboot env bootlogo bootlogo_a bootlogo_b dtbo dtbo_a dtbo_b \
           vbmeta vbmeta_a vbmeta_b vbmeta_system vbmeta_system_a vbmeta_system_b \
           vbmeta_vendor vbmeta_vendor_a vbmeta_vendor_b \
           boot boot_a boot_b init_boot init_boot_a init_boot_b \
           vendor_boot vendor_boot_a vendor_boot_b recovery recovery_a recovery_b misc; do
    [ -f "$dir/$p.img" ] || continue
    "${adb_cmd[@]}" exec-out "dd if=$byname/$p bs=1048576 2>/dev/null" > "$dir/$p.img.read2"
    if cmp -s "$dir/$p.img" "$dir/$p.img.read2"; then
      echo "  $p: identical"
      rm "$dir/$p.img.read2"
    else
      echo "  $p: READS DIFFER — keep both, do not write anything until this is explained" >&2
    fi
  done

  # The panel's own hash of each partition, to compare with the host's.
  # shellcheck disable=SC2016  # $p and $(readlink) expand on the panel, not here
  printf 'exec 2>&1\ncd %s || exit 1\nfor p in %s; do sha256sum "$(readlink -f "$p")" | sed "s|  .*|  $p.img|"; done\n' \
    "$byname" "$(echo $parts)" | "${adb_cmd[@]}" shell sh > "$dir/sha256.panel.txt" || true
  (cd "$dir" && sha256 -- *.img > sha256.txt)
  echo
  if [ -s "$dir/sha256.panel.txt" ] && diff <(sort -k2 "$dir/sha256.txt") <(sort -k2 "$dir/sha256.panel.txt") >/dev/null; then
    echo "Host and panel SHA-256 agree for every partition."
  else
    echo "Compare sha256.txt with sha256.panel.txt by hand (the panel may lack sha256sum)."
  fi
  echo
  echo "Next: copy $dir to the off-repo archive before any write. Unit-unique partitions"
  echo "(private, frp, security, and any keys/serial-bearing ones) stay local only."
}

cmd_fastboot() {
  need fastboot
  local serial="${1:-}"
  local fb_cmd=(env -u ANDROID_SERIAL fastboot)
  [ -n "$serial" ] && fb_cmd+=(-s "$serial")
  local dir="$OUT_BASE/fastboot"
  mkdir -p "$dir"
  local out="$dir/getvar.txt"
  echo "Writing single-var fastboot inventory to: $out (never 'getvar all': it stalls some vendor U-Boots)"
  local vars=(product variant version version-bootloader secure unlocked max-download-size
    slot-count current-slot is-userspace
    partition-size:boot partition-size:boot_a partition-size:init_boot partition-size:init_boot_a
    partition-size:vendor_boot partition-size:recovery partition-size:misc
    partition-size:vbmeta partition-size:vbmeta_a partition-size:bootlogo partition-size:bootloader)
  {
    for v in "${vars[@]}"; do
      printf "%-28s -> " "$v"
      "${fb_cmd[@]}" getvar "$v" 2>&1 | tr '\n' ' '
      echo
    done
  } | tee "$out"
}

cmd_fel() {
  need sunxi-fel
  local dir="$OUT_BASE/fel"
  mkdir -p "$dir"
  local out="$dir/info.txt"
  echo "Writing read-only Allwinner FEL probe to: $out"
  {
    echo "=== sunxi-fel version ==="
    sunxi-fel version || true
    echo "=== sunxi-fel sid (chip-unique: REDACT before sharing) ==="
    sunxi-fel sid || true
  } | tee "$out"
  echo
  echo "Reminder: SID is chip-unique. Never commit dumps/ or paste SID values into notes or PRs."
}

[ $# -ge 1 ] || usage
sub="$1"
shift
case "$sub" in
  usb)      cmd_usb "$@" ;;
  adb)      cmd_adb "$@" ;;
  backup)   cmd_backup "$@" ;;
  fastboot) cmd_fastboot "$@" ;;
  fel)      cmd_fel "$@" ;;
  *)        usage ;;
esac
