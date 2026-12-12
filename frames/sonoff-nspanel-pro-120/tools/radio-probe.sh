# radio-probe.sh: what drives the NSPanel Pro 120's Zigbee radio, read without touching it
# (research/hardware.md, "Radio probe"). Runs ON the panel as root, sent on stdin:
#
#   adb root && adb wait-for-device
#   adb shell sh < frames/sonoff-nspanel-pro-120/tools/radio-probe.sh > radio-probe.txt
#   adb unroot
#
# (or, where `adb root` is refused: adb shell "su -c sh" < frames/sonoff-nspanel-pro-120/tools/radio-probe.sh > radio-probe.txt)
#
# Read-only. It never opens /dev/ttyS5 (not even stty: opening a UART can move its RTS/DTR lines), never writes a
# file, property, setting or GPIO, never mounts anything, never talks to MQTT, and stops nothing. It reads /proc,
# /sys, the device tree, SONOFF's scripts and logs, and `logcat -d`. Output goes through a redaction filter (keys,
# EUI64s, MACs, PAN IDs, passwords, LAN addresses), but read the file before you share it.
# Toybox (Android 8.1) only: no python, no busybox, no awk.

{
TTY=/dev/ttyS5
say() { echo; echo "=== $* ==="; }
args() { { tr '\0' ' ' < "/proc/$1/cmdline"; } 2>/dev/null; echo; }   # a process can exit mid-scan
proc() { # pid: one line per fact
  [ -d "/proc/$1" ] || return 0
  echo "pid $1 comm $(cat /proc/$1/comm 2>/dev/null) ppid $(sed -n 's/^PPid:[[:space:]]*//p' /proc/$1/status 2>/dev/null) state $(sed -n 's/^State:[[:space:]]*//p' /proc/$1/status 2>/dev/null)"
  echo "  args: $(args "$1")"
  echo "  exe: $(readlink /proc/$1/exe 2>/dev/null)  cwd: $(readlink /proc/$1/cwd 2>/dev/null)  context: $(cat /proc/$1/attr/current 2>/dev/null)"
  for f in /proc/$1/fd/*; do
    t=$(readlink "$f" 2>/dev/null)
    case "$t" in socket:*|pipe:*|anon_inode:*|/dev/null|/dev/__properties__*|/dev/binder|/dev/hwbinder|/dev/ashmem) continue ;; esac
    echo "  fd ${f##*/} -> $t ($(sed -n 's/^flags:[[:space:]]*/flags /p' /proc/$1/fdinfo/${f##*/} 2>/dev/null))"
  done
}
strs() { if command -v strings >/dev/null; then strings -n 5 "$1"; else grep -a -o -E '[[:print:]]{5,}' "$1"; fi; }
named() { # program name -> pids, by the first word of the command line (or the second, after a shell)
  for p in /proc/[0-9]*; do
    set -- $(args "${p#/proc/}")
    w=${1##*/}; case "$w" in sh|mksh|bash) w=${2##*/} ;; esac
    [ "$w" = "$N" ] && echo "${p#/proc/}"
  done
}

say "1. identity"
id
for p in ro.product.version ro.build.type ro.build.version.sdk ro.board.platform; do echo "$p=$(getprop $p)"; done
getenforce
echo "ps format check (the agent parses this):"; ps -A -o pid= -o stat= -o args= 2>&1 | head -n 3

say "2. who holds the radio's UART ($TTY), and every other ttyS"
ls -la /dev/ttyS* 2>/dev/null
for p in /proc/[0-9]*; do
  for f in $p/fd/*; do
    case "$(readlink "$f" 2>/dev/null)" in /dev/ttyS*) echo "${p#/proc/} ($(cat $p/comm 2>/dev/null)) fd ${f##*/} -> $(readlink "$f")" ;; esac
  done
done

say "3. SONOFF's Zigbee processes, their parents and open files"
for N in zgateway guard_process.sh rootsudaemon.sh mosquitto daemonsu; do
  pids=$(named)
  echo "--- $N: ${pids:-not running}"
  for p in $pids; do proc "$p"; q=$(sed -n 's/^PPid:[[:space:]]*//p' /proc/$p/status); echo "  parent:"; proc "$q" | sed 's/^/  /'; done
done
echo "--- anything else with siliconlabs, zigbee or ezsp in its command line"
for p in /proc/[0-9]*; do
  case "$(args "${p#/proc/}")" in *siliconlabs*|*[Zz]igbee*|*[Ee][Zz][Ss][Pp]*) echo "${p#/proc/} $(args "${p#/proc/}")" ;; esac
done

say "4. init services"
getprop | grep -E '^\[init\.svc\.' | grep -i -E 'root|zig|mqtt|mosq|guard|gateway|sonoff|ewelink'
grep -n -A8 -E '^service (rootservice|.*zig.*|.*gateway.*)' /init*.rc /system/etc/init/*.rc /vendor/etc/init/*.rc 2>/dev/null

say "5. SONOFF's scripts: the lines about the radio (never the whole file)"
for s in $(find /system /vendor /oem -name 'rootsudaemon*' -o -name 'guard_process*' -o -name '*zgateway*' -o -name '*zigbee*.sh' 2>/dev/null); do
  echo "--- $s ($(stat -c %s "$s" 2>/dev/null) bytes)"
  [ -f "$s" ] && case "$s" in *.sh|*daemon*) grep -n -i -E 'zgateway|guard|ttyS|gpio|/sys/class|baud|flow|rtscts|-b |-f |-p |kill|pidof|sleep|while|restart|nohup|&$|mosquitto|clean_vendor_storage|\.gbl|\.ebl|ncp|bootload|update' "$s" ;; esac
done

say "6. zgateway's program: version, options and serial strings"
Z=$(for N in zgateway; do for p in $(named); do readlink /proc/$p/exe; break; done; done)
[ "${Z##*/}" = zgateway ] || Z=$(find /vendor /system /oem -name zgateway -type f 2>/dev/null | head -n 1)
echo "binary: ${Z:-not found}"
if [ -n "$Z" ]; then
  ls -l "$Z"; echo "sha256 $(sha256sum "$Z" | cut -d' ' -f1)"
  ls -la "${Z%/*}"
  strs "$Z" | grep -i -E 'emberznet|ezsp|stack ver|protocol ver|baud|rts|cts|flow|ttyS|/dev/|usage|-b |-f |-p |\.gbl|\.ebl|bootload|version|reset|gpio' | sort -u | head -n 80
fi

say "7. radio firmware images on the panel (names, sizes, hashes)"
find /system /vendor /oem /odm /product /data -xdev \( -iname '*.gbl' -o -iname '*.ebl' -o -iname '*.s37' -o -iname '*ncp*' -o -iname '*efr32*' -o -iname '*mg21*' \) 2>/dev/null |
  while read -r f; do echo "$(stat -c %s "$f" 2>/dev/null) $f"; case "$f" in *.gbl|*.ebl|*.s37) echo "sha256 $(sha256sum "$f" | cut -d' ' -f1)  $f" ;; esac; done

say "8. what zgateway logged about the radio (version lines only)"
for N in zgateway guard_process.sh; do
  for p in $(named); do
    for f in /proc/$p/fd/*; do
      t=$(readlink "$f" 2>/dev/null)
      case "$t" in /data/*|/cache/*|/sdcard/*|/mnt/*|/tmp/*) [ -f "$t" ] && { echo "--- $t"; grep -a -i -E 'ezsp|emberznet|stack ver|protocol|ncp|ash |rstack|reset|baud|version|error' "$t" | tail -n 30; } ;; esac
    done
  done
done
logcat -d -b all 2>/dev/null | grep -i -E 'zgateway|ezsp|emberznet|zigbee|ncp|ttyS5' | tail -n 60
# SONOFF's host data dir, read directly (zgateway needn't hold its log open). On a 3.7.0 dump the radio's stack
# version is in zgateway.log as `"software":"6.10.1-216"` and the firmware label as `"firmware":"FWGW-..."`.
# Names and sizes for the dir; never the device or network files (devices.*, device.db, netinfo).
ZH=${ZH:-/data/vendor/siliconlabs_host}
echo "--- $ZH (names and sizes)"
ls -la "$ZH" "$ZH/ota-files" 2>/dev/null
echo "--- $ZH/version"; cat "$ZH/version" 2>/dev/null; echo
echo "--- $ZH/zgateway.log: firmware, stack and radio update lines (last 25)"
grep -a -i -E 'software|firmware|version|ezsp|emberznet|stack ver|ncp|ota mode|bootload' "$ZH/zgateway.log" 2>/dev/null | tail -n 25
echo "--- $ZH/zgatewayStatus: guard_process.sh's restarts of zgateway (count, then the last 10)"
[ -f "$ZH/zgatewayStatus" ] && { wc -l < "$ZH/zgatewayStatus"; tail -n 10 "$ZH/zgatewayStatus"; }
echo "--- radio update files SONOFF downloaded (ota-files)"
for f in "$ZH"/ota-files/*; do [ -f "$f" ] && { echo "$(stat -c %s "$f" 2>/dev/null) $f"; echo "sha256 $(sha256sum "$f" | cut -d' ' -f1)  $f"; }; done
echo "--- run.sh's start stamp"; cat /data/vendor/run.log 2>/dev/null

say "9. the UART in the kernel and the device tree"
cat /proc/tty/driver/serial 2>/dev/null
cat /sys/class/tty/ttyS5/device/uevent 2>/dev/null
DT=/proc/device-tree
for a in serial2 serial5; do echo "alias $a -> $(cat $DT/aliases/$a 2>/dev/null)"; done
PH=$(find $DT -name phandle 2>/dev/null)
for n in $DT/serial@*; do
  echo "--- ${n##*/} status=$(cat $n/status 2>/dev/null) pinctrl-names=$(cat $n/pinctrl-names 2>/dev/null)"
  ls "$n" | tr '\n' ' '; echo
  h=$(od -An -tx1 "$n/pinctrl-0" 2>/dev/null | tr -d ' \n')
  while [ -n "$h" ]; do
    one=${h%"${h#????????}"}; h=${h#????????}
    for f in $PH; do [ "$(od -An -tx1 "$f" | tr -d ' \n')" = "$one" ] && echo "  pinctrl-0 -> ${f%/phandle}"; done
  done
done
echo "--- device-tree nodes or properties naming zigbee"
find $DT -iname '*zig*' 2>/dev/null
grep -l -r -i -a zigbee $DT 2>/dev/null | head -n 20

say "10. GPIO (read only, nothing exported)"
ls /sys/class/gpio 2>/dev/null
for g in /sys/class/gpio/gpio[0-9]*; do [ -d "$g" ] && echo "${g##*/} direction=$(cat $g/direction) value=$(cat $g/value) active_low=$(cat $g/active_low)"; done
cat /sys/kernel/debug/gpio 2>/dev/null || echo "(debugfs not mounted: not mounting it)"
cat /sys/kernel/debug/pinctrl/*/pinmux-pins 2>/dev/null | grep -i -E 'uart5|uart2' | head -n 20

say "11. listeners"
netstat -lntu 2>/dev/null | grep -E ':(1883|6638|5555|22|8081|8080) '
echo; echo "done"
} 2>&1 | sed -E \
  -e '/^sha256 /b' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2}:){15}[0-9A-Fa-f]{2}/\1<key>/g' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2}-){15}[0-9A-Fa-f]{2}/\1<key>/g' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2} ){15}[0-9A-Fa-f]{2}/\1<key>/g' \
  -e 's/[0-9A-Fa-f]{32}/<hex32>/g' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2}:){7}[0-9A-Fa-f]{2}/\1<eui64>/g' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2}-){7}[0-9A-Fa-f]{2}/\1<eui64>/g' \
  -e 's/(^|[^0-9A-Fa-f])([0-9A-Fa-f]{2} ){7}[0-9A-Fa-f]{2}/\1<eui64>/g' \
  -e 's/(0x)?[0-9A-Fa-f]{16}/<hex16>/g' \
  -e 's/([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}/<mac>/g' \
  -e 's/(-P|-u|--pw|--username|--password|-k)([ =])[^ ]+/\1\2<redacted>/g' \
  -e 's/([Pp]ass(word|wd)?|PASS(WORD|WD)?|[Tt]oken|[Ss]ecret)([=: ]+)[^ ,;"<]+/\1\4<redacted>/g' \
  -e 's/([Kk]ey)([=:] *)[^ ,;"<]+/\1\2<redacted>/g' \
  -e 's/([Pp][Aa][Nn][ _-]?([Ii][Dd])?[^0-9A-Za-z]{0,3})(0x)?[0-9A-Fa-f]{4}/\1<pan>/g' \
  -e 's/127\.0\.0\.1/LOOPBACK4/g' \
  -e 's/(^|[^0-9.])[0-9]{2,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}/\1<ip>/g' \
  -e 's/LOOPBACK4/127.0.0.1/g' \
  -e 's/(serialno|SERIAL|serial_number|sn)([=: ]+)[^ ,;"]+/\1\2<redacted>/g'
